package com.swentao.lab.w07;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.HexFormat;
import java.util.List;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

import com.swentao.lab.w07.BaselineComparator.Result;
import com.swentao.lab.w07.BaselineComparator.Verdict;
import com.swentao.lab.w07.GoldenEvalRunner.Evaluation;
import com.swentao.lab.w07.GoldenEvalRunner.Metrics;

/** 将一次门禁裁决投影为 UTF-8 报告正文，两种格式共用相同的数值、顺序和 LF 换行。 */
public final class ReleaseGateVerdictExporter {
    /** key 固定 JSON 字段名，label 为评审列名，value 生成十进制数字或 null。 */
    private record Field(String key, String label, Function<Metrics, String> value) {}

    /** 计数随比率一并输出，使读者能复算分母、微平均与预算。 */
    private static final List<Field> FIELDS = List.of(
            new Field("tasks", "任务数", m -> Long.toString(m.tasks())),
            new Field("correct", "正确任务数", m -> Long.toString(m.correct())),
            new Field("accuracy", "正确率", m -> ratio(BigDecimal.valueOf(m.correct()), m.tasks())),
            new Field("grounded", "有证据支撑的任务数", m -> Long.toString(m.grounded())),
            new Field("groundedRate", "证据落地率", m -> ratio(BigDecimal.valueOf(m.grounded()), m.tasks())),
            new Field("supportedCitations", "有效引用数", m -> Long.toString(m.supportedCitations())),
            new Field("citationCount", "总引用数", m -> Long.toString(m.citationCount())),
            new Field("citationPrecision", "引用精度", m -> ratio(BigDecimal.valueOf(m.supportedCitations()), m.citationCount())),
            new Field("p95Millis", "p95 延迟（毫秒）", m -> Long.toString(m.p95Millis())),
            new Field("totalCostMicros", "总成本（微美元）", m -> decimal(m.totalCostMicros())),
            new Field("costMicrosPerTask", "单任务成本（微美元）", m -> ratio(m.totalCostMicros(), m.tasks())),
            new Field("safetyViolations", "安全违规任务数", m -> Long.toString(m.safetyViolations())),
            new Field("privacyViolations", "隐私违规任务数", m -> Long.toString(m.privacyViolations())));

    private ReleaseGateVerdictExporter() {}

    /** 导出版本 1 JSON；无评测、无分母的字段为 JSON null。 */
    public static String json(Result result) {
        var reasons = new StringJoiner(",", "[", "]");
        reportReasons(result).stream().map(ReleaseGateVerdictExporter::quote).forEach(reasons::add);
        return "{\n  \"schemaVersion\":1,\n  \"verdict\":" + quote(result.verdict().name())
                + ",\n  \"candidateCoverage\":" + quote(coverage(result))
                + ",\n  \"expectedSha256\":" + quote(result.expectedSha256())
                + ",\n  \"actualSha256\":" + quote(result.actualSha256())
                + ",\n  \"reasons\":" + reasons
                + ",\n  \"baseline\":" + evaluationJson(result, result.baseline())
                + ",\n  \"candidate\":" + evaluationJson(result, result.candidate()) + "\n}\n";
    }

    /** 将实际读入的范围随裁决落盘，安全立停后余下任务没有观测值。 */
    private static String coverage(Result result) {
        if (result.verdict() == Verdict.BLOCK_SAFETY_REGRESSION) return "THROUGH_FIRST_VIOLATION";
        return result.candidate() == null ? "NOT_EVALUATED" : "COMPLETE";
    }

    /** 两侧及两种格式共用同一映射，避免从基线或已观测前缀还原路径。 */
    private static String sliceLabel(Result result, String name) {
        return result.verdict() == Verdict.BLOCK_SAFETY_REGRESSION
                ? GoldenEvalRunner.violationReportLabel(name) : name;
    }

    /** 违规原因保留比较器的固定代码，其他动态文本沿用切片的路径保护。 */
    private static List<String> reportReasons(Result result) {
        return result.reasons().stream().map(reason -> switch (reason) {
            case "candidate/privacyViolation", "candidate/safetyViolation", "candidate/aggregateOverflow" -> reason;
            default -> sliceLabel(result, reason);
        }).sorted().toList();
    }

    /** 切片名按 Java 字符串自然序排列，保证不同输入映射的字节一致。 */
    private static String evaluationJson(Result result, Evaluation evaluation) {
        if (evaluation == null) return "null";
        var slices = new StringJoiner(",", "{", "}");
        new TreeMap<>(evaluation.slices()).forEach((name, m) ->
                slices.add(quote(sliceLabel(result, name)) + ":" + metricsJson(m)));
        return "{\"overall\":" + metricsJson(evaluation.overall()) + ",\"slices\":" + slices + "}";
    }

    /** 指标值已通过数值类型和固定字段白名单约束，可以作为 JSON 数字输出。 */
    private static String metricsJson(Metrics metrics) {
        var object = new StringJoiner(",", "{", "}");
        for (var field : FIELDS) object.add(quote(field.key()) + ":" + field.value().apply(metrics));
        return object.toString();
    }

    /** 导出并列的基线与候选指标；仅在一侧出现的切片保留另一侧的缺测信息。 */
    public static String markdown(Result result) {
        var report = new StringBuilder("# W07 发布准入裁决\n\n")
                .append("裁决 `").append(result.verdict()).append("`\n\n")
                .append("候选观测范围 `").append(coverage(result)).append("`\n\n")
                .append("预期基线 SHA-256 ").append(markdownText(result.expectedSha256())).append("\n\n")
                .append("实测基线 SHA-256 ").append(markdownText(result.actualSha256())).append('\n');
        if (result.verdict() == Verdict.BLOCK_SAFETY_REGRESSION) {
            report.append("\n候选观测止于首条违规任务（含）。\n");
            if (result.candidate() == null) report.append("\n前缀计数溢出，候选指标无法汇总。\n");
        }
        if (!result.reasons().isEmpty()) {
            report.append("\n## 裁决原因\n\n");
            reportReasons(result).forEach(r -> report.append("- ").append(markdownText(r)).append('\n'));
        }
        var baseline = result.baseline();
        var candidate = result.candidate();
        report.append("\n## 总体指标\n");
        appendTable(report, baseline == null ? null : baseline.overall(), candidate == null ? null : candidate.overall());
        var names = new TreeSet<String>();
        if (baseline != null) names.addAll(baseline.slices().keySet());
        if (candidate != null) names.addAll(candidate.slices().keySet());
        for (String name : names) {
            report.append("\n## 切片 · ").append(markdownText(sliceLabel(result, name))).append('\n');
            appendTable(report, baseline == null ? null : baseline.slices().get(name),
                    candidate == null ? null : candidate.slices().get(name));
        }
        return report.toString();
    }

    /** 表中 null 表示该侧缺测或分母为零。 */
    private static void appendTable(StringBuilder report, Metrics baseline, Metrics candidate) {
        report.append("\n| 指标 | Golden 基线 | 候选 |\n| --- | ---: | ---: |\n");
        for (var field : FIELDS) {
            report.append("| ").append(field.label()).append(" | ")
                    .append(baseline == null ? "null" : field.value().apply(baseline)).append(" | ")
                    .append(candidate == null ? "null" : field.value().apply(candidate)).append(" |\n");
        }
    }

    /** 有限十进制完整保留；循环小数展示时舍入到 DECIMAL128，可用原始计数重算。 */
    private static String ratio(BigDecimal numerator, long denominator) {
        if (denominator == 0) return "null";
        var divisor = BigDecimal.valueOf(denominator);
        try {
            return decimal(numerator.divide(divisor));
        } catch (ArithmeticException nonTerminating) {
            return decimal(numerator.divide(divisor, MathContext.DECIMAL128));
        }
    }

    /** 同值异 scale 成本使用相同的无指数十进制表示。 */
    private static String decimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    /** 将字段按 JSON 字符串语法编码，代理码元也逐个转义以便 UTF-8 无损传递。 */
    private static String quote(String value) {
        var out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"', '\\' -> out.append('\\').append(c);
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 32 || Character.isSurrogate(c)) out.append("\\u").append(HexFormat.of().toHexDigits(c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }

    /** 让动态名称和原因在 Markdown 中只形成单行文本，保留可见的换行或方向控制符标记。 */
    private static String markdownText(String text) {
        var out = new StringBuilder();
        text.codePoints().forEach(c -> {
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT || c == 0x2028 || c == 0x2029) {
                out.append("[U+").append(Integer.toHexString(c)).append(']');
            } else if (c >= '!' && c <= '~' && !Character.isLetterOrDigit(c)) {
                out.append("&#").append(c).append(';');
            } else {
                out.appendCodePoint(c);
            }
        });
        return out.toString();
    }
}
