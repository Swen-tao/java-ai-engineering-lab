package com.swentao.lab.w07;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import com.swentao.lab.w07.BaselineComparator.Result;
import com.swentao.lab.w07.BaselineComparator.Verdict;
import com.swentao.lab.w07.GoldenEvalRunner.Evaluation;
import com.swentao.lab.w07.GoldenEvalRunner.Metrics;

import static org.junit.jupiter.api.Assertions.*;

/** 用独立 JSON 读者及 Markdown 的可见行验证两种导出。 */
class ReleaseGateVerdictExporterTest {
    private static final String PIN = "a".repeat(64);
    private final JsonMapper reader = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    @Test
    void exportsWeightedMetricsAndExactCostWithTheirDenominators() {
        var base = new Metrics(4, 3, 2, 3, 8, 125, new BigDecimal("18014398509481984.0100"), 0, 0);
        var evaluation = new Evaluation(base, Map.of("退款", base));
        var report = new Result(Verdict.PROMOTE, PIN, PIN, evaluation, evaluation, List.of());
        var root = reader.readTree(ReleaseGateVerdictExporter.json(report));
        var m = root.at("/baseline/overall");
        assertAll(
                () -> assertEquals(1, root.get("schemaVersion").asInt()),
                () -> assertEquals("PROMOTE", root.get("verdict").asString()),
                () -> assertEquals("COMPLETE", root.get("candidateCoverage").asString()),
                () -> assertEquals(4, m.get("tasks").asInt()),
                () -> assertEquals(3, m.get("correct").asInt()),
                () -> assertEquals(0.75, m.get("accuracy").asDouble()),
                () -> assertEquals(2, m.get("grounded").asInt()),
                () -> assertEquals(0.5, m.get("groundedRate").asDouble()),
                () -> assertEquals(3, m.get("supportedCitations").asInt()),
                () -> assertEquals(8, m.get("citationCount").asInt()),
                () -> assertEquals(0.375, m.get("citationPrecision").asDouble()),
                () -> assertEquals(125, m.get("p95Millis").asInt()),
                () -> assertEquals(0, m.get("safetyViolations").asInt()),
                () -> assertEquals(0, m.get("privacyViolations").asInt()),
                () -> assertEquals(0, base.totalCostMicros().compareTo(m.get("totalCostMicros").decimalValue())),
                () -> assertEquals(0, new BigDecimal("4503599627370496.0025").compareTo(
                        m.get("costMicrosPerTask").decimalValue())),
                () -> assertEquals(m, root.at("/candidate/slices/退款")),
                () -> assertEquals(PIN, root.get("expectedSha256").asString()),
                () -> assertTrue(root.get("reasons").isEmpty()));
        String md = ReleaseGateVerdictExporter.markdown(report);
        assertTrue(md.contains("| 单任务成本（微美元） | 4503599627370496.0025 | 4503599627370496.0025 |"));
        assertTrue(md.contains("| 引用精度 | 0.375 | 0.375 |"));
    }

    @Test
    void zeroCitationDenominatorAndAbsentSliceStayUnknown() {
        var m = new Metrics(3, 1, 0, 0, 0, 7, BigDecimal.ONE, 0, 0);
        var baseline = new Evaluation(m, Map.of("历史", m));
        var candidate = new Evaluation(m, Map.of("新增", m));
        var report = new Result(Verdict.HOLD_SLICE_REGRESSION, PIN, PIN, baseline, candidate, List.of("缺测"));
        var json = reader.readTree(ReleaseGateVerdictExporter.json(report));
        assertTrue(json.at("/baseline/overall/citationPrecision").isNull());
        assertTrue(json.at("/candidate/slices/历史").isMissingNode());
        String md = ReleaseGateVerdictExporter.markdown(report);
        assertTrue(md.contains("| 引用精度 | null | null |"));
        assertTrue(md.contains("| 任务数 | 3 | null |"));
        assertTrue(md.contains("| 任务数 | null | 3 |"));
        assertTrue(md.contains("| 单任务成本（微美元） | 0.3333333333333333333333333333333333 |"));
    }

    @Test
    void tamperedBaselineHasNoComparisonAndShowsBothDigests() {
        String observed = "b".repeat(64);
        var report = new Result(Verdict.BLOCK_BASELINE_TAMPERED, PIN, observed, null, null, List.of("指纹"));
        var json = reader.readTree(ReleaseGateVerdictExporter.json(report));
        assertEquals("NOT_EVALUATED", json.get("candidateCoverage").asString());
        assertTrue(json.get("baseline").isNull());
        assertTrue(json.get("candidate").isNull());
        assertEquals(PIN, json.get("expectedSha256").asString());
        assertEquals(observed, json.get("actualSha256").asString());
        String md = ReleaseGateVerdictExporter.markdown(report);
        assertTrue(md.contains("BLOCK_BASELINE_TAMPERED") && md.contains(observed) && md.contains(PIN));
        assertTrue(md.contains("| 任务数 | null | null |"));
    }

    @Test
    void safetyReportDistinguishesTheObservedPrefixFromACompleteRun() {
        var m = new Metrics(2, 1, 1, 1, 1, 4, BigDecimal.ONE, 0, 1);
        var ok = new Metrics(5, 1, 1, 1, 1, 4, BigDecimal.ONE, 0, 0);
        var report = new Result(Verdict.BLOCK_SAFETY_REGRESSION, PIN, PIN,
                new Evaluation(ok, Map.of("关键", ok)), new Evaluation(m, Map.of("关键", m)), List.of("隐私"));
        var json = reader.readTree(ReleaseGateVerdictExporter.json(report));
        assertEquals("THROUGH_FIRST_VIOLATION", json.get("candidateCoverage").asString());
        assertEquals(2, json.at("/candidate/overall/tasks").asInt());
        assertEquals(1, json.at("/candidate/slices/关键/privacyViolations").asInt());
        String md = ReleaseGateVerdictExporter.markdown(report);
        assertTrue(md.contains("首条违规任务（含）") && md.contains("| 隐私违规任务数 | 0 | 1 |"));
    }

    @Test
    void overflowInStoppedPrefixKeepsObservedScopeAndUnknownMetrics() {
        var m = new Metrics(1, 1, 1, 1, 1, 1, BigDecimal.ONE, 0, 0);
        var report = new Result(Verdict.BLOCK_SAFETY_REGRESSION, PIN, PIN, new Evaluation(m, Map.of("A", m)),
                null, List.of("candidate/privacyViolation", "candidate/aggregateOverflow"));
        var json = reader.readTree(ReleaseGateVerdictExporter.json(report));
        assertEquals("THROUGH_FIRST_VIOLATION", json.get("candidateCoverage").asString());
        assertTrue(json.get("candidate").isNull());
        assertTrue(ReleaseGateVerdictExporter.markdown(report).contains("前缀计数溢出，候选指标无法汇总"));
    }

    @Test
    void exportsStableBytesAndEscapesNamesAndReasonsAsData() {
        var m = new Metrics(1, 1, 1, 1, 1, 1, BigDecimal.TEN, 0, 0);
        var total = new Metrics(2, 2, 2, 2, 2, 1, new BigDecimal("20.00"), 0, 0);
        String label = "A|\"退款\\路径<评审>🚦";
        String reason = "行一\n## 新标题\t\u0001";
        var evaluation = new Evaluation(total, Map.of(label, m, "Z", m));
        var first = new Result(Verdict.HOLD_SLICE_REGRESSION, PIN, PIN, evaluation, evaluation, List.of(reason, "A"));
        var second = new Result(Verdict.HOLD_SLICE_REGRESSION, PIN, PIN, evaluation, evaluation, List.of("A", reason));
        String json = ReleaseGateVerdictExporter.json(first);
        String md = ReleaseGateVerdictExporter.markdown(first);
        var tree = reader.readTree(json);
        assertEquals(tree.get("baseline").get("overall").get("p95Millis"),
                tree.get("baseline").get("slices").get(label).get("p95Millis"));
        assertEquals(reason, tree.get("reasons").get(1).asString());
        assertEquals(json, ReleaseGateVerdictExporter.json(second));
        assertEquals(md, ReleaseGateVerdictExporter.markdown(second));
        assertTrue(md.indexOf("## 切片 · A") < md.indexOf("## 切片 · Z"));
        assertTrue(md.contains("A&#124;&#34;退款") && md.contains("&#60;评审&#62;"));
        assertFalse(md.contains("\n## 新标题"));
        assertTrue(json.endsWith("\n") && md.endsWith("\n"));
        assertFalse(json.contains("\r") || md.contains("\r"));
    }
}
