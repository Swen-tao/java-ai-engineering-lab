package com.swentao.lab.w03;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static com.swentao.lab.w03.HardBudget.Admission.*;
import static org.junit.jupiter.api.Assertions.*;

/** 验证授权前预留、已知费用结算以及并发竞争对同一额度的影响。 */
class HardBudgetTest {
    private final HardBudget budget = new HardBudget(100);

    @Test void outstandingReservationsConsumeCapacity() {
        assertEquals(ACQUIRED, budget.reserve("one", 75));
        assertEquals(LIMIT_REACHED, budget.reserve("two", 26));
        assertEquals(ACQUIRED, budget.reserve("two", 25));
        assertEquals(0, budget.snapshot().availableMicroUsd());
    }

    @Test void duplicateSettlementIsIdempotent() {
        assertEquals(ACQUIRED, budget.reserve("key", 80));
        assertEquals(57, budget.settle("key", 57));
        assertEquals(57, budget.settle("key", 57));
        assertEquals(new HardBudget.Snapshot(100, 0, 57), budget.snapshot());
        assertEquals(DUPLICATE, budget.reserve("key", 80));
        assertThrows(IllegalStateException.class, () -> budget.settle("key", 56));
        assertEquals(43, budget.snapshot().availableMicroUsd());
    }

    @Test void overLimitReceiptPreservesHold() {
        budget.reserve("r", 25);
        assertThrows(IllegalArgumentException.class, () -> budget.settle("r", 26));
        assertThrows(IllegalArgumentException.class, () -> budget.settle("r", -1));
        assertThrows(IllegalStateException.class, () -> budget.reserve("r", 24));
        assertEquals(new HardBudget.Snapshot(100, 25, 0), budget.snapshot());
        assertEquals(0, budget.settle("r", 0));
        assertEquals(ACQUIRED, budget.reserve("next", 100));
    }

    @Test void rejectsUnknownOrInvalidOperations() {
        assertThrows(IllegalArgumentException.class, () -> new HardBudget(-1));
        assertThrows(IllegalStateException.class, () -> budget.settle("absent", 0));
        assertThrows(IllegalArgumentException.class, () -> budget.reserve("  ", 0));
        assertThrows(IllegalArgumentException.class, () -> budget.reserve("x", -1));
        assertEquals(100, budget.snapshot().availableMicroUsd());
        assertEquals(ACQUIRED, new HardBudget(0).reserve("free", 0));
    }

    @Test void exactConversionAndLongBoundary() {
        assertEquals(1, HardBudget.toMicroUsd(new BigDecimal("0.0000010")));
        assertEquals(Long.MAX_VALUE, HardBudget.toMicroUsd(new BigDecimal("9223372036854.775807")));
        assertThrows(ArithmeticException.class, () -> HardBudget.toMicroUsd(new BigDecimal("9223372036854.775808")));
        assertThrows(ArithmeticException.class, () -> HardBudget.toMicroUsd(new BigDecimal("0.0000001")));
        assertThrows(IllegalArgumentException.class, () -> HardBudget.toMicroUsd(new BigDecimal("-0.01")));
        var large = new HardBudget(Long.MAX_VALUE);
        assertEquals(ACQUIRED, large.reserve("a", Long.MAX_VALUE - 1));
        large.settle("a", Long.MAX_VALUE - 1);
        assertEquals(LIMIT_REACHED, large.reserve("b", Long.MAX_VALUE));
        assertEquals(ACQUIRED, large.reserve("b", 1));
        large.settle("b", 1);
        assertEquals(new HardBudget.Snapshot(Long.MAX_VALUE, 0, Long.MAX_VALUE), large.snapshot());
    }

    @Test void concurrentAdmissionsAndSettlementsNeverOverdraw() throws Exception {
        int threads = 16;
        var shared = new HardBudget(1_000);
        var pool = Executors.newFixedThreadPool(threads);
        var ready = new CountDownLatch(threads);
        var start = new CountDownLatch(1);
        try {
            var jobs = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int worker = 0; worker < threads; worker++) {
                int shard = worker;
                jobs.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    int admitted = 0;
                    for (int i = 0; i < 128; i++) {
                        String id = shard + "-" + i;
                        if (shared.reserve(id, 7) == ACQUIRED) {
                            assertEquals(7, shared.settle(id, 7));
                            admitted++;
                        }
                        var snapshot = shared.snapshot();
                        assertTrue(snapshot.availableMicroUsd() >= 0);
                        assertTrue(snapshot.heldMicroUsd() >= 0);
                    }
                    return admitted;
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            int admitted = 0;
            for (var job : jobs) admitted += job.get(15, TimeUnit.SECONDS);
            assertEquals(142, admitted);
            assertEquals(new HardBudget.Snapshot(1_000, 0, 994), shared.snapshot());
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }

    @Test void concurrentSameKeyAuthorizesAndChargesOnce() throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<HardBudget.Admission>> attempts = new ArrayList<>();
            for (int i = 0; i < 64; i++) attempts.add(() -> budget.reserve("shared", 80));
            int winners = 0;
            for (var future : pool.invokeAll(attempts)) if (future.get() == ACQUIRED) winners++;
            assertEquals(1, winners);
            List<Callable<Long>> receipts = new ArrayList<>();
            for (int i = 0; i < 64; i++) receipts.add(() -> budget.settle("shared", 50));
            for (var future : pool.invokeAll(receipts)) assertEquals(50L, future.get().longValue());
            assertEquals(new HardBudget.Snapshot(100, 0, 50), budget.snapshot());
        } finally {
            pool.shutdownNow();
        }
    }
}
