package com.swentao.lab.w07;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import com.swentao.lab.w07.GoldenEvalRunner.Evaluation;
import com.swentao.lab.w07.GoldenEvalRunner.Metrics;

/** 在全量样本和策略指定的每个关键切片内独立比较聚合指标。 */
public final class SliceDriftDetector {
    private SliceDriftDetector() {}

    /**
     * 返回按自然序排列的全部退化原因。切片名来自评测标签，任务 ID 和任务内容不进入原因。
     * @param baseline 已校验指纹的基线聚合
     * @param candidate 候选聚合，两个批次可以具有不同的切片样本数
     * @param criticalSlices 必须覆盖并比较的切片名，名称精确匹配
     * @param allowedRateDrop 三项比率允许的绝对降幅，范围 [0, 1]，等于上限时允许
     * @param allowedP95IncreaseMillis p95 延迟允许增加的毫秒数，等于上限时允许
     * @return 可直接导出的不可变原因列表，空列表表示各项均在容差内
     * @throws IllegalArgumentException 容差越界或策略切片名不符合观测标签约束时拒绝比较
     * @throws NullPointerException 缺少两侧聚合、关键切片集合或比率容差
     */
    public static List<String> regressions(Evaluation baseline, Evaluation candidate,
            Set<String> criticalSlices, BigDecimal allowedRateDrop, long allowedP95IncreaseMillis) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(criticalSlices, "criticalSlices");
        Objects.requireNonNull(allowedRateDrop, "allowedRateDrop");
        if (allowedRateDrop.signum() < 0 || allowedRateDrop.compareTo(BigDecimal.ONE) > 0
                || allowedP95IncreaseMillis < 0) {
            throw new IllegalArgumentException("退化容差超出范围");
        }
        Set<String> reasons = new TreeSet<>();
        compare("overall", baseline.overall(), candidate.overall(), allowedRateDrop,
                allowedP95IncreaseMillis, reasons);
        for (String slice : criticalSlices) {
            GoldenEvalRunner.validateLabel(slice);
            String scope = "slice/" + slice;
            Metrics before = baseline.slices().get(slice);
            Metrics after = candidate.slices().get(slice);
            if (before == null) {
                reasons.add(scope + "/missingBaseline");
            }
            if (after == null) {
                reasons.add(scope + "/missingCandidate");
            }
            if (before != null && after != null) {
                compare(scope, before, after, allowedRateDrop, allowedP95IncreaseMillis, reasons);
            }
        }
        return List.copyOf(reasons);
    }

    /** 在同一范围内检查四个指标。曾有引用而本次没有引用时，精度无法核实，须暂缓。 */
    private static void compare(String scope, Metrics before, Metrics after,
            BigDecimal rateDrop, long latencyIncrease, Set<String> reasons) {
        if (rateRegressed(before.correct(), before.tasks(), after.correct(), after.tasks(), rateDrop)) {
            reasons.add(scope + "/accuracy");
        }
        if (rateRegressed(before.grounded(), before.tasks(), after.grounded(), after.tasks(), rateDrop)) {
            reasons.add(scope + "/grounding");
        }
        if (before.citationCount() > 0 && (after.citationCount() == 0
                || rateRegressed(before.supportedCitations(), before.citationCount(),
                        after.supportedCitations(), after.citationCount(), rateDrop))) {
            reasons.add(scope + "/citationPrecision");
        }
        // 延迟为非负 long，两者之差总能表示；在基线上加容差则可能溢出。
        if (after.p95Millis() - before.p95Millis() > latencyIncrease) {
            reasons.add(scope + "/p95Millis");
        }
    }

    /** 正分母下用交叉乘积比较绝对降幅，保留循环小数边界及超出 long 的中间值。 */
    private static boolean rateRegressed(long beforeHits, long beforeCount, long afterHits,
            long afterCount, BigDecimal tolerance) {
        BigDecimal baselineSize = BigDecimal.valueOf(beforeCount);
        BigDecimal candidateSize = BigDecimal.valueOf(afterCount);
        BigDecimal loss = BigDecimal.valueOf(beforeHits).multiply(candidateSize)
                .subtract(BigDecimal.valueOf(afterHits).multiply(baselineSize));
        return loss.compareTo(tolerance.multiply(baselineSize).multiply(candidateSize)) > 0;
    }
}
