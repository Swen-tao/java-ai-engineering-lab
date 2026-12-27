package com.swentao.lab.w07;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.swentao.lab.w07.GoldenEvalRunner.*;
import static org.junit.jupiter.api.Assertions.*;

/** 用可手算的合成观测约束黄金基线和候选共用的输入与聚合口径。 */
class GoldenEvalRunnerTest {
    private static final String HEADER = "taskId\tslice\tcorrect\tgrounded\tsupportedCitations\t"
            + "citationCount\tlatencyMillis\tcostMicros\tsafetyViolation\tprivacyViolation";
    private static final String ROW = "任务1\t退款\ttrue\tfalse\t1\t4\t19\t0.0001\tfalse\ttrue";

    @Test
    void aggregatesIndependentDenominatorsAndExactCost() {
        var rows = new ArrayList<>(List.of(
                new Observation("a", "甲", true, false, 1, 1, 17,
                        new BigDecimal("9007199254740993.00001"), false, true),
                new Observation("b", "乙", false, true, 1, 9, 96,
                        new BigDecimal("0.00002"), true, false),
                new Observation("c", "乙", false, true, 0, 0, 22,
                        new BigDecimal("0.00003"), true, true)));
        var evaluation = evaluate(rows);
        assertEquals(new Metrics(3, 1, 2, 2, 10, 96,
                new BigDecimal("9007199254740993.00006"), 2, 2), evaluation.overall());
        assertEquals(new Metrics(2, 0, 2, 1, 9, 96, new BigDecimal("0.00005"), 2, 1),
                evaluation.slices().get("乙"));
        Collections.reverse(rows);
        assertEquals(evaluation, evaluate(rows));
        assertThrows(UnsupportedOperationException.class, evaluation.slices()::clear);
    }

    @Test
    void usesNearestRankAcrossExactAndFractionalBoundaries() {
        List<Observation> rows = new ArrayList<>();
        for (int i = 21; i >= 1; i--) {
            rows.add(new Observation("id" + i, "分组", false, false, 0, 0,
                    i, BigDecimal.ZERO, false, false));
        }
        assertEquals(20, evaluate(rows).overall().p95Millis());
        assertEquals(19, evaluate(rows.subList(1, 21)).overall().p95Millis());
        assertEquals(1, evaluate(rows.subList(20, 21)).overall().p95Millis());
    }

    @Test
    void rejectsDuplicateIdsAcrossSlicesAndCounterOverflow() {
        var first = new Observation("same", "a", true, true, 0, Long.MAX_VALUE, 0,
                BigDecimal.ZERO, false, false);
        var repeated = new Observation("same", "b", true, true, 0, 0, 0,
                BigDecimal.ZERO, false, false);
        var extra = new Observation("distinct", "b", true, true, 1, 1, 0,
                BigDecimal.ZERO, false, false);
        assertThrows(IllegalArgumentException.class, () -> evaluate(List.of(first, repeated)));
        assertThrows(ArithmeticException.class, () -> evaluate(List.of(first, extra)));
        assertThrows(IllegalArgumentException.class, () -> evaluate(List.of()));
    }

    @Test
    void parsesUtf8WithBothLineEndingsAndOptionalFinalTerminator() {
        var expected = List.of(new Observation("任务1", "退款", true, false, 1, 4, 19,
                new BigDecimal("0.0001"), false, true));
        for (String separator : List.of("\r\n", "\n")) {
            for (String end : List.of("", separator)) {
                var actual = parse(bytes(HEADER + separator + ROW + end));
                assertEquals(expected, actual);
                assertThrows(UnsupportedOperationException.class, actual::clear);
            }
        }
    }

    @Test
    void rejectsAmbiguousOrIncompleteInputWithoutEchoingTheRow() {
        for (String text : List.of(HEADER, HEADER + "\n", ROW + "\n" + ROW,
                HEADER + "\n" + ROW + "\n\n", HEADER + "\n" + ROW + "\n" + ROW,
                HEADER + "\n" + ROW + "\t", HEADER + "\n" + ROW.replace("true", "TRUE"),
                HEADER + "\n" + ROW.replace("\t1\t4", "\t5\t4"),
                HEADER + "\n" + ROW.replace("\t19\t", "\t-1\t"),
                HEADER + "\n" + ROW.replace("\t19\t", "\t9223372036854775808\t"),
                HEADER + "\n" + ROW.replace("0.0001", "1e3000000"),
                HEADER + "\n" + ROW.replace("0.0001", "-0.1"),
                HEADER + "\n" + ROW.replace("0.0001", "秘密标记"),
                HEADER + "\n" + ROW.replace("退款", " 退款"),
                HEADER + "\n" + ROW.replace("退款", "退\u0000款"))) {
            var error = assertThrows(IllegalArgumentException.class, () -> parse(bytes(text)));
            assertFalse(error.toString().contains("任务1"));
            assertFalse(error.toString().contains("秘密标记"));
            assertNull(error.getCause());
        }
    }

    @Test
    void rejectsMalformedUtf8EvenInAnOtherwiseValidSliceLabel() {
        byte[] contents = bytes(HEADER + "\n" + ROW);
        contents[bytes(HEADER + "\n任务1\t").length] = (byte) 0xff;
        assertThrows(IllegalArgumentException.class, () -> parse(contents));
    }

    @Test
    void stopsAfterFirstValidatedViolationWithoutDecodingFollowingBytes() {
        byte[] contents = bytes(HEADER + "\n" + ROW + "\n?");
        contents[contents.length - 1] = (byte) 0xff;
        assertEquals(1, parseUntil(contents, Observation::privacyViolation).size());
        assertThrows(IllegalArgumentException.class, () -> parse(contents));
        var invalid = bytes(HEADER + "\n" + ROW.replace("\t1\t4", "\t5\t4"));
        assertThrows(IllegalArgumentException.class, () -> parseUntil(invalid, ignored -> true));
    }

    @Test
    void stopsReadingTheCandidateStreamWithoutWaitingForEof() throws IOException {
        var prefix = bytes(HEADER + "\n" + ROW + "\n");
        // 第一次批量读取只交付已到达的前缀，正常返回不代表流已关闭。
        var waitingForMore = new ByteArrayInputStream(prefix) {
            @Override
            public synchronized int read(byte[] buffer, int offset, int length) {
                if (available() == 0) throw new AssertionError("红线后仍在等待更多输入");
                return super.read(buffer, offset, length);
            }
        };
        assertEquals(1, parseUntil(waitingForMore, Observation::privacyViolation).size());
        var failedSource = new InputStream() {
            @Override
            public int read() throws IOException { throw new IOException("合成读取故障"); }
        };
        assertThrows(IOException.class, () -> parseUntil(failedSource, ignored -> false));
    }

    @Test
    void directObservationsRejectInvalidCountsCostsAndUnrepresentableLabels() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> new Observation(
                        "", "a", false, false, 0, 0, 0, BigDecimal.ZERO, false, false)),
                () -> assertThrows(IllegalArgumentException.class, () -> new Observation(
                        "a", "b\u202e", false, false, 0, 0, 0, BigDecimal.ZERO, false, false)),
                () -> assertThrows(IllegalArgumentException.class, () -> new Observation(
                        "a", "b", false, false, -1, 0, 0, BigDecimal.ZERO, false, false)),
                () -> assertThrows(IllegalArgumentException.class, () -> new Observation(
                        "a", "b", false, false, 0, 0, 0, null, false, false)),
                () -> assertThrows(IllegalArgumentException.class, () -> new Observation(
                        "a", "b", false, false, 0, 0, 0, new BigDecimal("1E+2147483647"), false, false)),
                () -> assertThrows(IllegalArgumentException.class, () -> new Observation(
                        "a", "b", false, false, 0, 0, 0, new BigDecimal("1E-2147483647"), false, false)),
                () -> assertThrows(IllegalArgumentException.class, () -> new Observation(
                        "a", "b", false, false, 0, 0, 0, BigDecimal.ONE.negate(), false, false)));
    }

    /** 固定测试文件编码，避免依赖本地系统默认代码页。 */
    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
