package com.swentao.lab.w06;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static com.swentao.lab.w06.SlidingWindowCircuitBreaker.State.CLOSED;
import static com.swentao.lab.w06.SlidingWindowCircuitBreaker.State.HALF_OPEN;
import static com.swentao.lab.w06.SlidingWindowCircuitBreaker.State.OPEN;
import static org.junit.jupiter.api.Assertions.*;

/** 用可控纳秒时钟覆盖比率边界、轮代和半开探针的线程竞争。 */
class SlidingWindowCircuitBreakerTest {
    private final AtomicLong now = new AtomicLong();

    /** 测试时钟中，10 纳秒即慢调用，冷却期为 40 纳秒。 */
    private SlidingWindowCircuitBreaker breaker(int window, int minimum, int failed, int slow) {
        return new SlidingWindowCircuitBreaker(window, minimum, failed, slow,
                Duration.ofNanos(10), Duration.ofNanos(40), now::get);
    }

    @Test
    void failureRateUsesMinimumSampleAndInclusiveBoundary() {
        var breaker = breaker(5, 2, 50, 100);
        breaker.tryAcquire().orElseThrow().failure();
        assertEquals(CLOSED, breaker.state());
        breaker.tryAcquire().orElseThrow().success();
        assertEquals(OPEN, breaker.state());
        assertTrue(breaker.tryAcquire().isEmpty());
    }

    @Test
    void fractionalRateIsComparedWithoutRoundingUp() {
        var breaker = breaker(9, 3, 67, 100);
        breaker.tryAcquire().orElseThrow().failure();
        breaker.tryAcquire().orElseThrow().failure();
        breaker.tryAcquire().orElseThrow().success();
        assertEquals(CLOSED, breaker.state());
        breaker.tryAcquire().orElseThrow().failure();
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void slowSuccessesAloneCanOpenAtTheDurationAndRateBoundaries() {
        var breaker = breaker(2, 2, 100, 50);
        var fast = breaker.tryAcquire().orElseThrow();
        now.addAndGet(9);
        fast.success();
        assertEquals(CLOSED, breaker.state());
        var slow = breaker.tryAcquire().orElseThrow();
        now.addAndGet(10);
        slow.success();
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void evictionRemovesBothContributionsOfOldestCompletedCall() {
        var breaker = breaker(4, 4, 50, 50);
        var oldestCompletion = breaker.tryAcquire().orElseThrow();
        now.addAndGet(12);
        oldestCompletion.failure(); // 既失败又慢，稍后必须同时从两个分子中移走。
        for (int i = 0; i < 3; i++) {
            breaker.tryAcquire().orElseThrow().success();
        }
        assertEquals(CLOSED, breaker.state());
        var replacement = breaker.tryAcquire().orElseThrow();
        now.addAndGet(11);
        replacement.failure();
        assertEquals(CLOSED, breaker.state());
        breaker.tryAcquire().orElseThrow().failure();
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void requestsFinishingOutOfOrderAreEvictedByCompletionTime() {
        var breaker = breaker(3, 3, 66, 100);
        var delayed = breaker.tryAcquire().orElseThrow();
        breaker.tryAcquire().orElseThrow().success();
        breaker.tryAcquire().orElseThrow().success();
        delayed.failure();
        assertEquals(CLOSED, breaker.state());
        // 最早发起的失败刚刚结算，仍应留在窗口内与下一次失败共同触发开路。
        breaker.tryAcquire().orElseThrow().failure();
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void ignoredCallsNeverDiluteFailureRateOrCountTowardMinimum() {
        var breaker = breaker(2, 2, 100, 100);
        breaker.tryAcquire().orElseThrow().failure();
        breaker.tryAcquire().orElseThrow().ignore();
        assertEquals(CLOSED, breaker.state());
        breaker.tryAcquire().orElseThrow().failure();
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void halfOpenAdmitsExactlyOneConcurrentProbe() throws Exception {
        var breaker = breaker(2, 1, 100, 100);
        breaker.tryAcquire().orElseThrow().failure();
        now.addAndGet(39);
        assertEquals(OPEN, breaker.state());
        assertTrue(breaker.tryAcquire().isEmpty());
        now.incrementAndGet();
        int clients = 12;
        var ready = new CountDownLatch(clients);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(clients);
        try {
            var futures = new ArrayList<Future<Optional<SlidingWindowCircuitBreaker.Permit>>>();
            for (int i = 0; i < clients; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    return breaker.tryAcquire();
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            var admitted = new ArrayList<SlidingWindowCircuitBreaker.Permit>();
            for (var future : futures) {
                future.get(10, TimeUnit.SECONDS).ifPresent(admitted::add);
            }
            assertEquals(1, admitted.size());
            assertEquals(HALF_OPEN, breaker.state());
            assertTrue(breaker.tryAcquire().isEmpty());
            admitted.get(0).success();
            assertEquals(CLOSED, breaker.state());
            breaker.tryAcquire().orElseThrow().success();
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void staleCompletionsCannotReleaseProbeOrChangeRecoveredWindow() {
        var breaker = breaker(1, 1, 100, 100);
        var staleDuringProbe = breaker.tryAcquire().orElseThrow();
        var staleAfterProbe = breaker.tryAcquire().orElseThrow();
        breaker.tryAcquire().orElseThrow().failure();
        now.addAndGet(40);
        var probe = breaker.tryAcquire().orElseThrow();
        staleDuringProbe.ignore();
        assertEquals(HALF_OPEN, breaker.state());
        assertTrue(breaker.tryAcquire().isEmpty());
        probe.success();
        staleAfterProbe.failure();
        assertEquals(CLOSED, breaker.state());
        assertTrue(breaker.tryAcquire().isPresent());
    }

    @Test
    void cancelledProbeCanBeReplacedAndSlowProbeRestartsFullCooldown() {
        var breaker = breaker(1, 1, 100, 100);
        breaker.tryAcquire().orElseThrow().failure();
        now.addAndGet(40);
        breaker.tryAcquire().orElseThrow().ignore();
        assertEquals(HALF_OPEN, breaker.state());
        var probe = breaker.tryAcquire().orElseThrow();
        now.addAndGet(10);
        probe.success();
        now.addAndGet(39);
        assertEquals(OPEN, breaker.state());
        assertTrue(breaker.tryAcquire().isEmpty());
        now.incrementAndGet();
        breaker.tryAcquire().orElseThrow().failure();
        assertEquals(OPEN, breaker.state());
        now.addAndGet(40);
        breaker.tryAcquire().orElseThrow().success();
        assertEquals(CLOSED, breaker.state());
    }

    @Test
    void recoveredWindowStartsEmptyAndDuplicateCompletionIsRejected() {
        var breaker = breaker(4, 2, 50, 100);
        var first = breaker.tryAcquire().orElseThrow();
        first.failure();
        assertThrows(IllegalStateException.class, first::failure);
        assertEquals(CLOSED, breaker.state());
        breaker.tryAcquire().orElseThrow().success();
        now.addAndGet(40);
        breaker.tryAcquire().orElseThrow().success();
        breaker.tryAcquire().orElseThrow().failure();
        assertEquals(CLOSED, breaker.state());
        breaker.tryAcquire().orElseThrow().failure();
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void elapsedCooldownSurvivesSignedNanosecondWraparound() {
        var breaker = breaker(2, 1, 100, 100);
        now.set(Long.MAX_VALUE - 5);
        breaker.tryAcquire().orElseThrow().failure();
        now.addAndGet(39);
        assertEquals(OPEN, breaker.state());
        now.incrementAndGet();
        assertEquals(HALF_OPEN, breaker.state());
    }

    @Test
    void rejectsInvalidWindowRatesAndNonpositiveDurations() {
        assertThrows(IllegalArgumentException.class, () -> breaker(1, 2, 50, 50));
        assertThrows(IllegalArgumentException.class, () -> breaker(0, 0, 50, 50));
        assertThrows(IllegalArgumentException.class, () -> breaker(2, 1, 0, 50));
        assertThrows(IllegalArgumentException.class, () -> breaker(2, 1, 101, 50));
        assertThrows(IllegalArgumentException.class, () -> breaker(2, 1, 50, 0));
        assertThrows(IllegalArgumentException.class, () -> breaker(2, 1, 50, 101));
        assertThrows(IllegalArgumentException.class, () -> new SlidingWindowCircuitBreaker(
                1, 1, 50, 50, Duration.ZERO, Duration.ofNanos(1), now::get));
        assertThrows(IllegalArgumentException.class, () -> new SlidingWindowCircuitBreaker(
                1, 1, 50, 50, Duration.ofNanos(1), Duration.ofNanos(-1), now::get));
        assertThrows(NullPointerException.class, () -> new SlidingWindowCircuitBreaker(
                1, 1, 50, 50, Duration.ofNanos(1), Duration.ofNanos(1), null));
    }
}
