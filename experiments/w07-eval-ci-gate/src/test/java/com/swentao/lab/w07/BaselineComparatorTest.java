package com.swentao.lab.w07;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static com.swentao.lab.w07.BaselineComparator.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

/** 从独立指纹和离线文件进入真实门禁，覆盖篡改、精确预算、同面板和裁决优先级。 */
class BaselineComparatorTest {
    @TempDir Path directory;
    static final String HEADER = GoldenEvalRunner.HEADER + "\n";
    static final String ONE = "alpha\tcritical\ttrue\ttrue\t1\t1\t12\t0.1\tfalse\tfalse\n";
    // 以独立 SHA-256 工具对固定 UTF-8/LF 字节预先计算，用于已知答案检验。
    static final String PIN = "c348cd5197e459dc8a2e2489ee8e663c274fd8e16e2865d661229233cf933ff6";
    private static final BaselineComparator.Policy POLICY = policy("0.1");

    /** 策略固定关键切片和零退化容差，预算可按测试场景配置。 */
    private static BaselineComparator.Policy policy(String budget) {
        return new BaselineComparator.Policy(Set.of("critical"), BigDecimal.ZERO, 0, new BigDecimal(budget));
    }

    /** 将完整合成文件交给公开入口；独立计算夹具基线指纹。 */
    private BaselineComparator.Result compare(String golden, String candidate, BaselineComparator.Policy policy)
            throws Exception {
        var g = Files.writeString(directory.resolve("golden.tsv"), HEADER + golden);
        var c = Files.writeString(directory.resolve("candidate.tsv"), HEADER + candidate);
        String pin = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(g)));
        return BaselineComparator.compare(g, pin, c, policy);
    }

    @Test
    void tamperVerdictUsesRawSnapshotAndIndependentPin() throws Exception {
        var g = Files.writeString(directory.resolve("golden.tsv"), HEADER + ONE.replace("0.1", "0.2"));
        var c = Files.writeString(directory.resolve("candidate.tsv"), HEADER + ONE);
        var tamper = BaselineComparator.compare(g, PIN, c, POLICY);
        assertEquals(BLOCK_BASELINE_TAMPERED, tamper.verdict());
        assertNotEquals(tamper.expectedSha256(), tamper.actualSha256());
        assertNull(tamper.baseline());
        assertNull(tamper.candidate());

        Files.writeString(g, (HEADER + ONE).replace("\n", "\r\n"));
        assertEquals(BLOCK_BASELINE_TAMPERED, BaselineComparator.compare(g, PIN, c, POLICY).verdict());
        Files.writeString(g, HEADER + ONE);
        var trusted = BaselineComparator.compare(g, PIN.toUpperCase(java.util.Locale.ROOT), c, POLICY);
        assertEquals(PROMOTE, trusted.verdict());
        assertEquals(PIN, trusted.actualSha256());
        assertEquals(PIN, trusted.expectedSha256());
    }

    @Test
    void tamperWinsBeforeParsingGoldenOrOpeningCandidate() throws Exception {
        var g = Files.write(directory.resolve("golden.tsv"), new byte[] {(byte) 0xff});
        var missing = directory.resolve("absent.tsv");
        assertEquals(BLOCK_BASELINE_TAMPERED, BaselineComparator.compare(g, PIN, missing, POLICY).verdict());
        assertThrows(IllegalArgumentException.class, () -> BaselineComparator.compare(g, "", missing, POLICY));
    }

    @Test
    void singleViolationStopsEvenWhenScoresAndHistoryWouldExcuseIt() throws Exception {
        for (String flags : List.of("true\tfalse", "false\ttrue", "true\ttrue")) {
            String dirty = ONE.replace("false\tfalse", flags);
            var result = compare(dirty, dirty.replace("0.1", "5000") + "malformed tail\n", POLICY);
            assertEquals(BLOCK_SAFETY_REGRESSION, result.verdict());
            assertEquals(1L, result.candidate().overall().tasks());
            assertEquals(flags.startsWith("true"), result.reasons().contains("candidate/safetyViolation"));
            assertEquals(flags.endsWith("true"), result.reasons().contains("candidate/privacyViolation"));
        }
    }

    @Test
    void privacyReportsHidePathsOnBothSidesWithoutMergingSlices() throws Exception {
        String first = ONE.replace("critical", String.join("\\", "Q:", "syntheticWin", "privateAlpha"));
        String second = ONE.replace("alpha", "beta")
                .replace("critical", String.join("/", "", "syntheticUnix", "privateBeta"));
        var result = compare(first + second, first + second.replace("false\tfalse", "false\ttrue"), POLICY);
        assertEquals(BLOCK_SAFETY_REGRESSION, result.verdict());
        String json = ReleaseGateVerdictExporter.json(result);
        String markdown = ReleaseGateVerdictExporter.markdown(result);
        var tree = JsonMapper.builder().build().readTree(json);
        var slices = tree.at("/candidate/slices");
        assertEquals(2, slices.size());
        assertEquals(tree.at("/baseline/slices").propertyNames(), slices.propertyNames());
        assertEquals(1, tree.at("/candidate/overall/privacyViolations").asInt());
        assertEquals(2, markdown.lines().filter(line -> line.startsWith("## 切片 · ")).count());
        for (String marker : List.of("syntheticWin", "privateAlpha", "syntheticUnix", "privateBeta")) {
            assertAll(() -> assertFalse(json.contains(marker), "JSON"),
                    () -> assertFalse(markdown.contains(marker), "Markdown"));
        }
        // 直接构造裁决时，原因中也可能包含切片标签。
        var withReason = new BaselineComparator.Result(result.verdict(), result.expectedSha256(),
                result.actualSha256(), result.baseline(), result.candidate(),
                List.of("candidate/privacyViolation", "slice/syntheticReason/privateNote/accuracy"));
        String reasonJson = ReleaseGateVerdictExporter.json(withReason);
        String reasonMarkdown = ReleaseGateVerdictExporter.markdown(withReason);
        assertTrue(reasonJson.contains("candidate/privacyViolation"));
        assertAll(() -> assertFalse(reasonJson.contains("syntheticReason")),
                () -> assertFalse(reasonMarkdown.contains("syntheticReason")));
    }

    @Test
    void prefixCounterOverflowCannotEraseConfirmedSafetyViolation() throws Exception {
        String huge = ONE.replace("\t1\t1\t", "\t1\t" + Long.MAX_VALUE + "\t");
        String violation = ONE.replace("alpha", "beta").replace("false\tfalse", "false\ttrue");
        var result = compare(ONE, huge + violation, POLICY);
        assertEquals(BLOCK_SAFETY_REGRESSION, result.verdict());
        assertTrue(result.reasons().containsAll(List.of("candidate/aggregateOverflow", "candidate/privacyViolation")));
        assertNull(result.candidate());
    }

    @Test
    void subUlpCostOverrunBlocksButExactMeanBudgetPromotes() throws Exception {
        String second = ONE.replace("alpha", "beta");
        String golden = ONE + second;
        String edge = ONE.replace("0.1", "9007199254740993") + second.replace("0.1", "9007199254740991");
        var budget = policy("9007199254740992");
        assertEquals(PROMOTE, compare(golden, edge, budget).verdict());
        String above = edge.replace("9007199254740991", "9007199254740991.00000000000001");
        assertEquals(BLOCK_COST_BUDGET, compare(golden, above, budget).verdict());
        assertEquals(BLOCK_COST_BUDGET, compare(golden, above.replace("true\ttrue", "false\tfalse"), budget).verdict());
    }

    @Test
    void missingSubstitutedOrRetaggedTaskCannotPromoteEvenWhenRatesMatch() throws Exception {
        String second = ONE.replace("alpha", "beta").replace("critical", "routine");
        String golden = ONE + second;
        for (String candidate : List.of(ONE, ONE + second.replace("beta", "gamma"),
                second.replace("beta", "alpha") + ONE.replace("alpha", "beta"))) {
            var result = compare(golden, candidate, POLICY);
            assertEquals(HOLD_SLICE_REGRESSION, result.verdict());
            assertTrue(result.reasons().contains("cohort/taskOrSliceMismatch"));
        }
        assertEquals(PROMOTE, compare(golden, second + ONE, POLICY).verdict());
    }

    @Test
    void globalAccuracyGainCannotHideCriticalLossOnIdenticalTasks() throws Exception {
        String routine = ONE.replace("critical", "routine");
        String missed = routine.replace("true\ttrue", "false\tfalse");
        String golden = ONE + missed.replace("alpha", "beta") + missed.replace("alpha", "gamma");
        String candidate = ONE.replace("true\ttrue", "false\tfalse")
                + routine.replace("alpha", "beta") + routine.replace("alpha", "gamma");
        var result = compare(golden, candidate, POLICY);
        assertEquals(1L, result.baseline().overall().correct());
        assertEquals(2L, result.candidate().overall().correct());
        assertEquals(HOLD_SLICE_REGRESSION, result.verdict());
        assertEquals(List.of("slice/critical/accuracy", "slice/critical/grounding"), result.reasons());
    }

    @Test
    void refusesMissingCriticalPolicyOrInvalidThresholds() {
        assertThrows(IllegalArgumentException.class, () -> policy("-0.01"));
        assertThrows(IllegalArgumentException.class, () -> new BaselineComparator.Policy(
                Set.of(), BigDecimal.ZERO, 0, BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> new BaselineComparator.Policy(
                Set.of(" critical"), BigDecimal.ZERO, 0, BigDecimal.ONE));
        for (String threshold : List.of("-0.01", "1.01")) {
            assertThrows(IllegalArgumentException.class, () -> new BaselineComparator.Policy(
                    Set.of("critical"), new BigDecimal(threshold), 0, BigDecimal.ONE));
        }
        assertThrows(IllegalArgumentException.class, () -> new BaselineComparator.Policy(
                Set.of("critical"), BigDecimal.ZERO, -1, BigDecimal.ONE));
    }
}
