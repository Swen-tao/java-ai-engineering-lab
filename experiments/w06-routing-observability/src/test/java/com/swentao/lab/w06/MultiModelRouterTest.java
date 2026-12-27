package com.swentao.lab.w06;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import static com.swentao.lab.w06.MultiModelRouter.*;
import static java.math.BigDecimal.ZERO;
import static org.junit.jupiter.api.Assertions.*;

/** 只替换模型适配器；路由、计费、熔断和 span 传播走实际组件。 */
class MultiModelRouterTest {
    private final AgentTraceLedger ledger = new AgentTraceLedger(() -> 1L);
    private final Request request = new Request("tenant-a", Tier.STANDARD, "synthetic private prompt");

    private static BigDecimal amount(String text) { return new BigDecimal(text); }

    /** 单样本触发，使用固定时间，便于验证拒绝是否污染供应健康度。 */
    private static SlidingWindowCircuitBreaker breaker() {
        return new SlidingWindowCircuitBreaker(1, 1, 100, 100,
                Duration.ofSeconds(1), Duration.ofSeconds(5), () -> 0L);
    }

    private static Model model(String id, Tier tier, String maximum, Provider provider) {
        return new Model(id, tier, amount(maximum), breaker(), provider);
    }

    private MultiModelRouter router(String limit, Model... models) {
        return new MultiModelRouter(List.of(models), Map.of(request.tenant(), amount(limit)), ledger);
    }

    private static Answer success(String cost) { return new Answer("synthetic response", amount(cost)); }

    private static void equalMoney(String expected, BigDecimal actual) {
        assertEquals(0, amount(expected).compareTo(actual), () -> expected + " versus " + actual);
    }

    @Test void selectionRespectsTierPriceAndStableId() {
        List<String> calls = new ArrayList<>();
        Model tooWeak = model("cheap", Tier.BASIC, "0", (req, span) -> {
            fail("below the minimum tier");
            return success("0");
        });
        Model first = model("a", Tier.STANDARD, "1.00", (req, span) -> {
            calls.add("a");
            throw ProviderFailure.http(429, false, amount("0.2"));
        });
        Model second = model("b", Tier.STANDARD, "1", (req, span) -> {
            calls.add("b");
            throw ProviderFailure.http(503, false, ZERO);
        });
        Model third = model("c", Tier.ADVANCED, "1.0", (req, span) -> {
            calls.add("c");
            return success("0.8");
        });
        Model expensive = model("expensive", Tier.STANDARD, "3", (req, span) -> {
            fail("cheaper suitable model exists");
            return success("0");
        });
        var router = router("4", third, expensive, second, tooWeak, first);
        assertEquals(new Result(Status.OK, "c", "synthetic response"), router.route(request));
        assertEquals(List.of("a", "b", "c"), calls);
        equalMoney("1", router.budget(request.tenant()).spentMicros());
        assertEquals(SlidingWindowCircuitBreaker.State.OPEN, first.breaker().state());
        assertEquals(SlidingWindowCircuitBreaker.State.OPEN, second.breaker().state());
        assertEquals(SlidingWindowCircuitBreaker.State.CLOSED, third.breaker().state());
    }

    @Test void permanentErrorsStopImmediately() {
        for (var item : Map.of(400, Status.BAD_REQUEST, 401, Status.PERMISSION_DENIED,
                403, Status.PERMISSION_DENIED, 404, Status.PROVIDER_ERROR).entrySet()) {
            AtomicInteger calls = new AtomicInteger();
            Model primary = model("primary", Tier.STANDARD, "1", (req, span) -> {
                calls.incrementAndGet();
                throw ProviderFailure.http(item.getKey(), false, amount("0.17"));
            });
            Model backup = model("backup", Tier.STANDARD, "2", (req, span) -> {
                calls.incrementAndGet();
                return success("0");
            });
            var router = router("4", primary, backup);
            assertEquals(item.getValue(), router.route(request).status());
            assertEquals(1, calls.get());
            equalMoney("0.17", router.budget(request.tenant()).spentMicros());
            if (item.getKey() != 404) {
                assertEquals(SlidingWindowCircuitBreaker.State.CLOSED, primary.breaker().state());
            }
        }
    }

    @Test void policyRefusalOverridesTransientEnvelope() {
        for (int status : List.of(200, 429, 503)) {
            Model denied = model("a", Tier.STANDARD, "1", (req, span) -> {
                throw ProviderFailure.http(status, true, ZERO);
            });
            var router = router("10", denied, model("b", Tier.STANDARD, "1", (req, span) -> success("1")));
            assertEquals(Status.SAFETY_REFUSAL, router.route(request).status());
            assertEquals(SlidingWindowCircuitBreaker.State.CLOSED, denied.breaker().state());
            equalMoney("10", router.budget(request.tenant()).availableMicros());
        }
    }

    @Test void decimalBudgetHasExactBoundary() {
        Model primary = model("a", Tier.STANDARD, "0.10", (req, span) -> success("0.1"));
        var router = router("0.300", primary);
        for (int i = 0; i < 3; i++) assertEquals(Status.OK, router.route(request).status());
        assertEquals(Status.BUDGET_EXCEEDED, router.route(request).status());
        equalMoney("0.3", router.budget(request.tenant()).spentMicros());
        equalMoney("0", router.budget(request.tenant()).availableMicros());
        assertEquals(3, ledger.spans().stream()
                .filter(s -> s.name().equals("model") && s.outcome().equals("OK")).count());
    }

    @Test void concurrentCallsShareOneHardCap() throws Exception {
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var firstTenantCalls = new AtomicInteger();
        Model primary = model("a", Tier.STANDARD, "0.7", (req, span) -> {
            if (req.tenant().equals(request.tenant()) && firstTenantCalls.incrementAndGet() == 1) {
                entered.countDown();
                assertTrue(finish.await(10, TimeUnit.SECONDS));
            }
            return success("0.5");
        });
        var other = new Request("tenant-b", Tier.STANDARD, "private");
        var router = new MultiModelRouter(List.of(primary),
                Map.of(request.tenant(), amount("1"), other.tenant(), amount("0.7")), ledger);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = pool.submit(() -> router.route(request));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            equalMoney("0.7", router.budget(request.tenant()).reservedMicros());
            assertEquals(Status.BUDGET_EXCEEDED, router.route(request).status());
            assertEquals(1, firstTenantCalls.get());
            assertEquals(Status.OK, router.route(other).status());
            equalMoney("0.5", router.budget(other.tenant()).spentMicros());
            finish.countDown();
            assertEquals(Status.OK, pending.get(10, TimeUnit.SECONDS).status());
            equalMoney("0", router.budget(request.tenant()).reservedMicros());
            equalMoney("0.5", router.budget(request.tenant()).availableMicros());
        } finally {
            finish.countDown();
            pool.shutdownNow();
        }
    }

    @Test void timeoutQuarantinesMaximumAndPreservesFallbackTree() {
        Model primary = model("a", Tier.STANDARD, "1", (req, span) -> {
            throw new SocketTimeoutException("synthetic private diagnostics");
        });
        Model backup = model("b", Tier.STANDARD, "2", (req, span) -> {
            SpanContext propagated = SpanContext.parse(span.traceparent());
            SpanContext tool = ledger.startChild(propagated, "tool", Map.of("tool", "lookup"));
            ledger.end(tool, "OK", ZERO);
            return success("0.7");
        });
        var router = router("3", backup, primary);
        SpanContext upstream = ledger.startRoot("upstream", Map.of());
        assertEquals(Status.OK, router.route(request, SpanContext.parse(upstream.traceparent())).status());
        ledger.end(upstream, "OK", ZERO);
        var budget = router.budget(request.tenant());
        equalMoney("0.7", budget.spentMicros());
        equalMoney("1", budget.uncertainMicros());
        equalMoney("1.3", budget.availableMicros());
        var root = span("router", "OK");
        var failed = span("model", "TIMEOUT");
        var retry = span("fallback", "OK");
        var succeeded = span("model", "OK");
        var tool = span("tool", "OK");
        assertEquals(upstream.spanId(), root.parentSpanId());
        assertEquals(root.context().spanId(), failed.parentSpanId());
        assertEquals(failed.context().spanId(), retry.parentSpanId());
        assertEquals(retry.context().spanId(), succeeded.parentSpanId());
        assertEquals(succeeded.context().spanId(), tool.parentSpanId());
        assertTrue(ledger.spans().stream().allMatch(s -> s.context().traceId().equals(upstream.traceId())));
        assertNull(failed.costMicros());
        equalMoney("0.7", succeeded.costMicros());
        equalMoney("0", retry.costMicros());
        equalMoney("0", root.costMicros());
        assertFalse(ledger.spans().toString().contains("synthetic private"));
        assertFalse(ledger.spans().toString().contains("synthetic response"));
    }

    private AgentTraceLedger.SpanRecord span(String name, String outcome) {
        return ledger.spans().stream().filter(s -> s.name().equals(name) && s.outcome().equals(outcome))
                .findFirst().orElseThrow();
    }

    @Test void lateTimeoutNeverFinancesBackupWithUnknownFees() {
        for (int httpStatus : List.of(408, 502, 504)) {
            AtomicInteger calls = new AtomicInteger();
            var router = router("1.5", model("a", Tier.STANDARD, "1", (req, span) -> {
                calls.incrementAndGet();
                throw ProviderFailure.http(httpStatus, false, null);
            }), model("b", Tier.STANDARD, "1", (req, span) -> {
                calls.incrementAndGet();
                return success("1");
            }));
            assertEquals(Status.BUDGET_EXCEEDED, router.route(request).status());
            assertEquals(1, calls.get());
            equalMoney("1", router.budget(request.tenant()).uncertainMicros());
            equalMoney("0", router.budget(request.tenant()).spentMicros());
        }
    }

    @Test void openModelSkippedAndBudgetReleased() {
        var modelCalls = new AtomicInteger();
        Model primary = model("a", Tier.STANDARD, "1", (req, span) -> {
            modelCalls.incrementAndGet();
            throw ProviderFailure.http(503, false, ZERO);
        });
        Model backup = model("b", Tier.STANDARD, "1", (req, span) -> success("0.5"));
        var router = router("1.5", primary, backup);
        assertEquals(Status.OK, router.route(request).status());
        assertEquals(Status.OK, router.route(request).status());
        assertEquals(1, modelCalls.get());
        equalMoney("1.0", router.budget(request.tenant()).spentMicros());
        equalMoney("0", span("model", "CIRCUIT_OPEN").costMicros());
        equalMoney("0", router.budget(request.tenant()).reservedMicros());
    }

    @Test void invalidInvoicesAndUnexpectedFailuresStopAndQuarantine() {
        List<Provider> malformed = List.of((req, span) -> success("-0.1"),
                (req, span) -> success("1.01"), (req, span) -> null,
                (req, span) -> { throw new IOException("private body"); },
                (req, span) -> { throw new IllegalStateException("private body"); });
        for (Provider provider : malformed) {
            var router = router("3", model("a", Tier.STANDARD, "1", provider),
                    model("b", Tier.STANDARD, "1", (req, span) -> success("0")));
            assertEquals(Status.PROVIDER_ERROR, router.route(request).status());
            equalMoney("1", router.budget(request.tenant()).uncertainMicros());
            equalMoney("0", router.budget(request.tenant()).spentMicros());
        }
    }

    /** 第一次取时签发许可，第二次取时已收到回执。用屏障固定两种先后顺序。 */
    private static SlidingWindowCircuitBreaker pausedBreaker(int tick, CountDownLatch paused, CountDownLatch resume) {
        var ticks = new AtomicInteger();
        return new SlidingWindowCircuitBreaker(1, 1, 100, 100,
                Duration.ofSeconds(1), Duration.ofSeconds(5), () -> {
                    if (ticks.incrementAndGet() == tick) {
                        paused.countDown();
                        try {
                            assertTrue(resume.await(10, TimeUnit.SECONDS));
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(interrupted);
                        }
                    }
                    return 0L;
                });
    }

    @RepeatedTest(5)
    void invalidInvoiceBlocksOtherModelBeforeBreakerCompletion() throws Exception {
        var completing = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var circuit = pausedBreaker(2, completing, resume);
        var primary = new Model("a", Tier.STANDARD, amount("1"), circuit, (req, span) -> success("1.01"));
        var calls = new AtomicInteger();
        var other = model("b", Tier.ADVANCED, "2", (req, span) -> {
            calls.incrementAndGet();
            return success("1");
        });
        var router = router("10", primary, other);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var first = pool.submit(() -> router.route(request));
            assertTrue(completing.await(10, TimeUnit.SECONDS));
            var second = router.route(new Request(request.tenant(), Tier.ADVANCED, "synthetic"));
            var during = router.budget(request.tenant());
            resume.countDown();
            assertEquals(Status.PROVIDER_ERROR, first.get(10, TimeUnit.SECONDS).status());
            assertAll(
                    () -> assertEquals(Status.BILLING_HOLD, second.status()),
                    () -> assertEquals(0, calls.get()),
                    () -> assertTrue(during.billingHold()),
                    () -> equalMoney("0", during.reservedMicros()),
                    () -> equalMoney("1", during.uncertainMicros()),
                    () -> equalMoney("1", router.budget(request.tenant()).uncertainMicros()));
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }

    @Test void waitingPermitRechecksHoldAndReleasesOnlyItsOwnReservation() throws Exception {
        var waiting = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var primary = model("a", Tier.STANDARD, "1", (req, span) -> {
            throw ProviderFailure.http(503, false, amount("-0.1"));
        });
        var calls = new AtomicInteger();
        var other = new Model("b", Tier.ADVANCED, amount("2"), pausedBreaker(1, waiting, resume), (req, span) -> {
            calls.incrementAndGet();
            return success("1");
        });
        var router = new MultiModelRouter(List.of(primary, other),
                Map.of(request.tenant(), amount("10"), "tenant-b", amount("10")), ledger);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = pool.submit(() -> router.route(new Request(request.tenant(), Tier.ADVANCED, "synthetic")));
            assertTrue(waiting.await(10, TimeUnit.SECONDS));
            equalMoney("2", router.budget(request.tenant()).reservedMicros());
            assertEquals(Status.PROVIDER_ERROR, router.route(request).status());
            resume.countDown();
            assertEquals(Status.BILLING_HOLD, pending.get(10, TimeUnit.SECONDS).status());
            assertEquals(0, calls.get());
            equalMoney("0", router.budget(request.tenant()).reservedMicros());
            equalMoney("1", router.budget(request.tenant()).uncertainMicros());
            assertEquals(Status.OK, router.route(new Request("tenant-b", Tier.ADVANCED, "synthetic")).status());
            assertEquals(1, calls.get());
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }

    @Test void impossibleInvoiceFreezesTenantAndFatalProbeCanRecover() {
        var clock = new AtomicLong();
        var circuit = new SlidingWindowCircuitBreaker(1, 1, 100, 100,
                Duration.ofSeconds(1), Duration.ofNanos(5), clock::get);
        var calls = new AtomicInteger();
        var fatal = new AssertionError("synthetic provider failure");
        var model = new Model("a", Tier.STANDARD, amount("1"), circuit, (req, span) -> {
            return switch (calls.incrementAndGet()) {
                case 1 -> throw ProviderFailure.http(503, false, ZERO);
                case 2 -> throw fatal;
                case 3 -> success("0.5");
                default -> success("10");
            };
        });
        var router = router("10", model);
        assertEquals(Status.UNAVAILABLE, router.route(request).status());
        clock.addAndGet(5);
        assertSame(fatal, assertThrows(AssertionError.class, () -> router.route(request)));
        equalMoney("1", router.budget(request.tenant()).uncertainMicros());
        assertEquals(SlidingWindowCircuitBreaker.State.OPEN, circuit.state());
        clock.addAndGet(5);
        assertEquals(Status.OK, router.route(request).status());
        assertEquals(SlidingWindowCircuitBreaker.State.CLOSED, circuit.state());
        assertEquals(Status.PROVIDER_ERROR, router.route(request).status());
        assertTrue(router.budget(request.tenant()).billingHold());
        equalMoney("0", router.budget(request.tenant()).availableMicros());
        clock.addAndGet(5);
        assertEquals(Status.BILLING_HOLD, router.route(request).status());
        assertEquals(4, calls.get());
    }

    @Test void unbilledSuccessAndOtherTimeoutTypesKeepTheirSemantics() {
        List<Provider> timeouts = List.of((req, span) -> { throw new TimeoutException(); },
                (req, span) -> { throw new HttpTimeoutException("synthetic"); });
        for (Provider timeout : timeouts) {
            var router = router("2", model("a", Tier.STANDARD, "1", timeout),
                    model("b", Tier.STANDARD, "1", (req, span) -> new Answer("ok", null)));
            assertEquals(new Result(Status.OK, "b", "ok"), router.route(request));
            equalMoney("2", router.budget(request.tenant()).uncertainMicros());
        }
    }

    @Test void interruptionPreservesFlagAndStops() throws Exception {
        var pool = Executors.newSingleThreadExecutor();
        try {
            var router = router("3", model("a", Tier.STANDARD, "1", (req, span) -> {
                throw new InterruptedException();
            }), model("b", Tier.STANDARD, "1", (req, span) -> success("0")));
            var outcome = pool.submit(() -> {
                assertEquals(Status.INTERRUPTED, router.route(request).status());
                return Thread.currentThread().isInterrupted();
            });
            assertTrue(outcome.get(10, TimeUnit.SECONDS));
            equalMoney("1", router.budget(request.tenant()).uncertainMicros());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void unknownTenantAndUnsupportedTierCannotDispatch() {
        AtomicInteger calls = new AtomicInteger();
        Model basic = model("a", Tier.BASIC, "0", (req, span) -> {
            calls.incrementAndGet();
            return success("0");
        });
        var router = router("0", basic);
        assertEquals(Status.NO_CAPABLE_MODEL, router.route(request).status());
        assertEquals(Status.UNKNOWN_TENANT, router.route(new Request("other", Tier.BASIC, "")).status());
        assertEquals(0, calls.get());
        assertThrows(IllegalArgumentException.class, () -> router.budget("other"));
        assertThrows(IllegalArgumentException.class, () -> router("1", basic, basic));
        assertThrows(IllegalArgumentException.class, () -> router("-1", basic));
        assertThrows(IllegalArgumentException.class, () -> model("a", Tier.BASIC, "-1", basic.provider()));
        assertThrows(IllegalArgumentException.class, () -> new Request(" ", Tier.BASIC, ""));
    }
}
