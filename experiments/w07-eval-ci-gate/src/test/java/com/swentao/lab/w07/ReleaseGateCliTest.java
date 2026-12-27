package com.swentao.lab.w07;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/** 验证离线 CI 消费者可依据退出码和 UTF-8 标准输出决策，保护原始行和路径。 */
class ReleaseGateCliTest {
    @TempDir Path directory;
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

    /** 为发布工具构造真实文件和固定的独立摘要。 */
    private String[] arguments(String row, String format) throws Exception {
        var golden = Files.writeString(directory.resolve("golden.tsv"), BaselineComparatorTest.HEADER + BaselineComparatorTest.ONE);
        var candidate = Files.writeString(directory.resolve("candidate.tsv"), BaselineComparatorTest.HEADER + row);
        return new String[] {golden.toString(), BaselineComparatorTest.PIN, candidate.toString(),
                "0", "0", "0.1", format, "critical"};
    }

    /** 捕获本次调用的两个输出通道；每次都从空流开始。 */
    private int run(String[] args) {
        stdout.reset();
        stderr.reset();
        return ReleaseGateCli.run(args, new PrintStream(stdout), new PrintStream(stderr));
    }

    @Test
    void holdIsMachineReadableAndReturnsNonzero() throws Exception {
        var args = arguments(BaselineComparatorTest.ONE.replace("true\ttrue", "false\ttrue"), "json");
        assertEquals(1, run(args));
        var json = JsonMapper.builder().build().readTree(stdout.toByteArray());
        assertEquals("HOLD_SLICE_REGRESSION", json.get("verdict").asString());
        assertEquals("COMPLETE", json.get("candidateCoverage").asString());
        assertEquals(0, stderr.size());
    }

    @Test
    void privacyBlockReportsOnlyTheObservedPrefixRegardlessOfTaskIdsAndTail() throws Exception {
        String first = BaselineComparatorTest.ONE;
        String violation = first.replace("alpha", "beta").replace("false\tfalse", "false\ttrue");
        String prefix = first + violation;
        for (String format : new String[] {"json", "markdown"}) {
            assertEquals(1, run(arguments(prefix, format)));
            assertEquals(0, stderr.size());
            byte[] expected = stdout.toByteArray();
            String report = stdout.toString(StandardCharsets.UTF_8);
            assertTrue(report.contains("BLOCK_SAFETY_REGRESSION"));
            assertTrue(report.contains("THROUGH_FIRST_VIOLATION"));
            if (format.equals("json")) {
                var total = JsonMapper.builder().build().readTree(expected).get("candidate").get("overall");
                assertEquals(2, total.get("tasks").asInt());
                assertEquals(1, total.get("privacyViolations").asInt());
            }

            String renamed = prefix.replace("alpha", "other-a").replace("beta", "other-b");
            for (String variant : new String[] {renamed, prefix + "malformed tail\n"}) {
                assertEquals(1, run(arguments(variant, format)));
                assertEquals(0, stderr.size());
                assertArrayEquals(expected, stdout.toByteArray(), format);
            }
        }
    }

    @Test
    void promoteWritesUtf8Markdown() throws Exception {
        assertEquals(0, run(arguments(BaselineComparatorTest.ONE, "markdown")));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("准入裁决"));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("PROMOTE"));
        assertEquals(0, stderr.size());
    }

    @Test
    void reportsOnlyStableCodesForInvalidDataConfigAndIo() throws Exception {
        var args = arguments("SENSITIVE-SYNTHETIC-MARKER\n", "json");
        assertEquals(2, run(args));
        assertEquals(0, stdout.size());
        assertEquals("GATE_INVALID_INPUT_OR_POLICY", stderr.toString(StandardCharsets.UTF_8).strip());
        args[2] = directory.resolve("private-file-name").toString();
        assertEquals(2, run(args));
        assertEquals("GATE_IO_ERROR", stderr.toString(StandardCharsets.UTF_8).strip());
        args[3] = "NaN";
        assertEquals(2, run(args));
        assertEquals("GATE_INVALID_INPUT_OR_POLICY", stderr.toString(StandardCharsets.UTF_8).strip());
        assertEquals(2, run(new String[0]));
        assertEquals(2, run(arguments(BaselineComparatorTest.ONE, "xml")));
    }

    @Test
    void brokenOutputCannotBeReportedAsSuccessfulRelease() throws Exception {
        var sink = new PrintStream(OutputStream.nullOutputStream());
        sink.close();
        assertEquals(2, ReleaseGateCli.run(arguments(BaselineComparatorTest.ONE, "json"), sink, new PrintStream(stderr)));
        assertEquals("GATE_IO_ERROR", stderr.toString(StandardCharsets.UTF_8).strip());
    }
}
