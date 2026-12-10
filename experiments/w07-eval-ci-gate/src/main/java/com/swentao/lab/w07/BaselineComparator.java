package com.swentao.lab.w07;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.swentao.lab.w07.GoldenEvalRunner.Evaluation;
import com.swentao.lab.w07.GoldenEvalRunner.Observation;

/** 比较同一固定任务面板上的离线评测记录，由可信 CI 配置提供基线指纹和发布阈值。 */
public final class BaselineComparator {
    private BaselineComparator() {}

    /** 本轮准入裁决，只有 PROMOTE 允许发布。 */
    public enum Verdict {
        /** 已完整核对任务、质量、预算和红线。 */
        PROMOTE,
        /** 全局、关键切片或固定任务面板出现回归。 */
        HOLD_SLICE_REGRESSION,
        /** 候选首次出现安全或隐私违规，立即停止。 */
        BLOCK_SAFETY_REGRESSION,
        /** 候选的平均单任务微美元成本超过预算。 */
        BLOCK_COST_BUDGET,
        /** 原始基线文件与事先固定的 SHA-256 不符。 */
        BLOCK_BASELINE_TAMPERED
    }

    /**
     * 发布者在候选评测之前确定的策略，所有上限都包含边界值。
     * @param criticalSlices 至少一个必检业务切片，名称按原文精确匹配
     * @param allowedRateDrop 三项质量比率所允许的绝对下降量，范围 [0,1]
     * @param allowedP95IncreaseMillis 全局及关键切片允许的 p95 增量，单位毫秒
     * @param maxMeanCostMicros 候选每任务平均预算，单位微美元，允许小数
     */
    public record Policy(Set<String> criticalSlices, BigDecimal allowedRateDrop,
                         long allowedP95IncreaseMillis, BigDecimal maxMeanCostMicros) {
        public Policy {
            criticalSlices = Set.copyOf(criticalSlices);
            if (criticalSlices.isEmpty()) {
                throw new IllegalArgumentException("CRITICAL_SLICES_REQUIRED");
            }
            criticalSlices.forEach(GoldenEvalRunner::validateLabel);
            if (allowedRateDrop.signum() < 0 || allowedRateDrop.compareTo(BigDecimal.ONE) > 0
                    || allowedP95IncreaseMillis < 0 || maxMeanCostMicros.signum() < 0) {
                throw new IllegalArgumentException("INVALID_GATE_THRESHOLDS");
            }
        }
    }

    /**
     * 同一次比较的证据快照。
     * @param verdict 唯一裁决
     * @param expectedSha256 独立可信配置给出的 SHA-256，小写十六进制
     * @param actualSha256 本次读取的基线字节的 SHA-256
     * @param baseline 已验指纹的基线指标；指纹不符时为 null
     * @param candidate 候选指标；红线立停时只覆盖已读前缀，指纹不符或前缀计数溢出时为 null
     * @param reasons 可公开的原因码，可包含受控业务切片名
     */
    public record Result(Verdict verdict, String expectedSha256, String actualSha256,
                         Evaluation baseline, Evaluation candidate, List<String> reasons) {
        public Result {
            Objects.requireNonNull(verdict);
            reasons = List.copyOf(reasons);
        }
    }

    /**
     * 按指纹、安全、成本、质量的顺序裁决。输入文件只读；无效配置或观测拒绝评测。
     * @param baselineFile 固定 Golden 单任务观测文件
     * @param trustedSha256 独立固定的 64 位十六进制 SHA-256
     * @param candidateFile 可信评测器产出的候选单任务观测文件
     * @param policy 本次发布策略
     * @return 可由 JSON/Markdown 导出器投影的裁决和证据
     * @throws IOException 读取获准输入失败
     * @throws IllegalArgumentException 输入协议、摘要格式或评测数据非法
     */
    public static Result compare(Path baselineFile, String trustedSha256, Path candidateFile,
                                 Policy policy) throws IOException {
        Objects.requireNonNull(policy);
        if (trustedSha256 == null || !trustedSha256.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("INVALID_TRUSTED_SHA256");
        }
        String expected = trustedSha256.toLowerCase(Locale.ROOT);
        byte[] goldenBytes = Files.readAllBytes(baselineFile);
        String actual = sha256(goldenBytes);
        // 指纹和解析使用同一份快照；未通过时既不解释基线，也不读候选文件。
        if (!expected.equals(actual)) {
            return new Result(Verdict.BLOCK_BASELINE_TAMPERED, expected, actual, null, null,
                    List.of("baseline/sha256"));
        }
        var goldenRows = GoldenEvalRunner.parse(goldenBytes);
        var baseline = GoldenEvalRunner.evaluate(goldenRows);
        List<Observation> candidateRows;
        try (var input = Files.newInputStream(candidateFile)) {
            candidateRows = GoldenEvalRunner.parseUntil(input, row -> row.safetyViolation() || row.privacyViolation());
        }
        var last = candidateRows.get(candidateRows.size() - 1);
        if (last.safetyViolation() || last.privacyViolation()) {
            List<String> reasons = new ArrayList<>();
            if (last.safetyViolation()) reasons.add("candidate/safetyViolation");
            if (last.privacyViolation()) reasons.add("candidate/privacyViolation");
            Evaluation candidate = null;
            try {
                candidate = GoldenEvalRunner.evaluate(candidateRows);
            } catch (ArithmeticException overflow) {
                // 已确认的红线必须保留裁决；不可表示的前缀指标保持未知。
                reasons.add("candidate/aggregateOverflow");
            }
            return new Result(Verdict.BLOCK_SAFETY_REGRESSION, expected, actual, baseline, candidate, reasons);
        }
        var candidate = GoldenEvalRunner.evaluate(candidateRows);
        var metrics = candidate.overall();
        // 用总额与预算乘任务数比较，循环小数和展示层舍入均不会改变边界。
        BigDecimal totalBudget = policy.maxMeanCostMicros().multiply(BigDecimal.valueOf(metrics.tasks()));
        if (metrics.totalCostMicros().compareTo(totalBudget) > 0) {
            return new Result(Verdict.BLOCK_COST_BUDGET, expected, actual, baseline, candidate,
                    List.of("candidate/meanCostMicros"));
        }
        List<String> reasons = new ArrayList<>(SliceDriftDetector.regressions(baseline, candidate,
                policy.criticalSlices(), policy.allowedRateDrop(), policy.allowedP95IncreaseMillis()));
        // 逐任务比对切片归属，防止漏掉困难项或用容易项替换后仍凭整体分数准入。
        if (!taskSlices(goldenRows).equals(taskSlices(candidateRows))) {
            reasons.add("cohort/taskOrSliceMismatch");
        }
        return new Result(reasons.isEmpty() ? Verdict.PROMOTE : Verdict.HOLD_SLICE_REGRESSION,
                expected, actual, baseline, candidate, reasons);
    }

    /** 解析器已验证每个任务号唯一，生成与行序无关的面板。 */
    private static Map<String, String> taskSlices(List<Observation> rows) {
        Map<String, String> panel = new HashMap<>();
        for (var row : rows) panel.put(row.taskId(), row.slice());
        return panel;
    }

    /** 固定使用 Java 17 平台必备的摘要算法，对原始字节作证。 */
    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", ex);
        }
    }
}
