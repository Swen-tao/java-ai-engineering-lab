package com.swentao.lab.w07;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.swentao.lab.w07.GoldenEvalRunner.Evaluation;
import com.swentao.lab.w07.GoldenEvalRunner.Metrics;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 用可复算的整数样本锁定退化、容差、零分母和可重复的原因顺序。 */
class SliceDriftDetectorTest {
    /** 质量以正确次数变化，落地率和引用精度固定为一，忽略成本与安全差异。 */
    private static Metrics accuracy(long hits, long tasks) {
        return new Metrics(tasks, hits, tasks, tasks, tasks, 10, BigDecimal.ZERO, 0, 0);
    }

    /** 单切片样本的总量等于切片量，便于单独改变指标或容差。 */
    private static Evaluation single(Metrics metrics) {
        return new Evaluation(metrics, Map.of("sample", metrics));
    }

    /** 默认比较只接受无下降的结果。 */
    private static List<String> strict(Evaluation baseline, Evaluation candidate, Set<String> slices) {
        return SliceDriftDetector.regressions(baseline, candidate, slices, BigDecimal.ZERO, 0L);
    }

    /** 改变各组权重后，总分逆转不能掩盖任一关键组的退化。 */
    @Test
    void catchesSimpsonsReversalWhenBothSlicesDeclineButGlobalAccuracyRises() {
        // 退款样本从九成降到一成，整体正确率从 54% 升到 76%，两个条件正确率却各降十个百分点。
        var baseline = new Evaluation(accuracy(54, 100),
                Map.of("refund", accuracy(45, 90), "faq", accuracy(9, 10)));
        var candidate = new Evaluation(accuracy(76, 100),
                Map.of("refund", accuracy(4, 10), "faq", accuracy(72, 90)));
        assertTrue(candidate.overall().correct() > baseline.overall().correct());
        assertEquals(List.of("slice/faq/accuracy", "slice/refund/accuracy"),
                strict(baseline, candidate, Set.of("refund", "faq")));
    }

    /** 相同构成下，全量增长仍须受退款切片的独立阈值约束。 */
    @Test
    void protectsRefundEvenWithFixedMixAndBetterOverallScore() {
        var baseline = new Evaluation(accuracy(68, 100),
                Map.of("refund", accuracy(8, 10), "faq", accuracy(60, 90)));
        var candidate = new Evaluation(accuracy(85, 100),
                Map.of("refund", accuracy(4, 10), "faq", accuracy(81, 90)));
        assertEquals(List.of("slice/refund/accuracy"), SliceDriftDetector.regressions(
                baseline, candidate, Set.of("refund"), new BigDecimal("0.1"), 0));
        assertEquals(List.of(), strict(baseline, candidate, Set.of("faq")));
    }

    /** 校验全量守卫和精确小数容差的两侧边界。 */
    @Test
    void globalRegressionAloneStillHoldsAndEqualityIsAllowed() {
        var before = single(accuracy(2, 4));
        var after = single(accuracy(1, 4));
        assertEquals(List.of(), SliceDriftDetector.regressions(before, after,
                Set.of("sample"), new BigDecimal("0.250"), 0));
        assertEquals(List.of("overall/accuracy"), SliceDriftDetector.regressions(before, after,
                Set.of(), new BigDecimal("0.249999999999999999999999999999"), 0));
    }

    /** 让多项指标各自变化，以发现分母误用和延迟边界错误。 */
    @Test
    void usesCitationCountForPrecisionAndScoresGroundingSeparatelyFromAccuracy() {
        var before = single(new Metrics(2, 2, 2, 3, 3, 8, BigDecimal.ZERO, 0, 0));
        var after = single(new Metrics(2, 2, 1, 4, 6, 10, BigDecimal.ZERO, 0, 0));
        // 支撑引用数增加到四条，精度仍从 3/3 降为 4/6；延迟刚好增加两毫秒。
        assertEquals(List.of("overall/citationPrecision", "overall/grounding"),
                SliceDriftDetector.regressions(before, after, Set.of(), BigDecimal.ZERO, 2));
        assertEquals(List.of("overall/citationPrecision", "overall/grounding", "overall/p95Millis",
                        "slice/sample/citationPrecision", "slice/sample/grounding", "slice/sample/p95Millis"),
                strict(before, after, Set.of("sample")));
    }

    /** 证据分母消失时须暂缓，原本没有引用可比时可以继续。 */
    @Test
    void losingAllCitationsHoldsEvenWhenRateDropAllowanceIsOne() {
        var noCitations = single(new Metrics(2, 1, 0, 0, 0, 4, BigDecimal.ZERO, 0, 0));
        var ungroundedCitations = single(new Metrics(2, 1, 0, 0, 5, 4, BigDecimal.ZERO, 0, 0));
        assertEquals(List.of(), strict(noCitations, noCitations, Set.of("sample")));
        assertEquals(List.of(), strict(noCitations, ungroundedCitations, Set.of("sample")));
        assertEquals(List.of("overall/citationPrecision", "slice/sample/citationPrecision"),
                SliceDriftDetector.regressions(ungroundedCitations, noCitations, Set.of("sample"),
                        BigDecimal.ONE, 0));
    }

    /** 分辨基线、候选和双侧缺失，保证可复现且不可修改的导出顺序。 */
    @Test
    void missingCriticalSlicesIdentifyEachMissingSideInStableOrder() {
        var metric = accuracy(1, 1);
        var baseline = new Evaluation(metric, Map.of("z", metric));
        var candidate = new Evaluation(metric, Map.of("a", metric));
        var reasons = strict(baseline, candidate, Set.of("z", "b", "a"));
        assertEquals(List.of("slice/a/missingBaseline", "slice/b/missingBaseline",
                "slice/b/missingCandidate", "slice/z/missingCandidate"), reasons);
        assertThrows(UnsupportedOperationException.class, () -> reasons.add("new"));
    }

    /** 用接近 long 极限的样本数检测浮点舍入与交叉乘积溢出。 */
    @Test
    void exactProductsRetainOneHitLossBeyondFloatingPointAndLongPrecision() {
        long tasks = Long.MAX_VALUE;
        var before = single(accuracy(tasks, tasks));
        var after = single(accuracy(tasks - 1, tasks));
        assertEquals(List.of("overall/accuracy"), SliceDriftDetector.regressions(
                before, after, Set.of(), new BigDecimal("0.00000000000000000010"), 0));
        assertEquals(List.of(), SliceDriftDetector.regressions(
                before, after, Set.of(), new BigDecimal("0.00000000000000000011"), 0));
    }

    /** 极大延迟容差不得因加法溢出造成误判。 */
    @Test
    void latencyToleranceCanReachLongLimitWithoutWrapping() {
        var before = single(new Metrics(1, 1, 0, 0, 0, 4, BigDecimal.ZERO, 0, 0));
        var after = single(new Metrics(1, 1, 0, 0, 0, Long.MAX_VALUE, BigDecimal.ZERO, 0, 0));
        assertEquals(List.of(), SliceDriftDetector.regressions(before, after, Set.of(),
                BigDecimal.ZERO, Long.MAX_VALUE));
        assertEquals(List.of("overall/p95Millis"), SliceDriftDetector.regressions(
                before, after, Set.of(), BigDecimal.ZERO, Long.MAX_VALUE - 5));
    }

    /** 缺失输入或不在定义域内的阈值应立即报错。 */
    @Test
    void rejectsInvalidOrMissingComparisonPolicy() {
        var sample = single(accuracy(1, 1));
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> SliceDriftDetector.regressions(
                        sample, sample, Set.of(), new BigDecimal("-0.1"), 0)),
                () -> assertThrows(IllegalArgumentException.class, () -> SliceDriftDetector.regressions(
                        sample, sample, Set.of(), new BigDecimal("1.1"), 0)),
                () -> assertThrows(IllegalArgumentException.class, () -> SliceDriftDetector.regressions(
                        sample, sample, Set.of(), BigDecimal.ZERO, -1)),
                () -> assertThrows(IllegalArgumentException.class, () -> strict(sample, sample, Set.of(" "))),
                () -> assertThrows(IllegalArgumentException.class, () -> strict(sample, sample, Set.of("a\nb"))),
                () -> assertThrows(NullPointerException.class, () -> strict(null, sample, Set.of())),
                () -> assertThrows(NullPointerException.class, () -> strict(sample, null, Set.of())),
                () -> assertThrows(NullPointerException.class, () -> strict(sample, sample, null)),
                () -> assertThrows(NullPointerException.class, () -> SliceDriftDetector.regressions(
                        sample, sample, Set.of(), null, 0)));
    }
}
