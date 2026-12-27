package com.swentao.lab.w03;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.swentao.lab.w03.CitationGrader.*;
import static com.swentao.lab.w03.CitationGrader.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

/** 使用带重值、补充平面字符和不同版本的合成文档，检查证据能否支持指定事实。 */
class CitationGraderTest {
    private final String text = "📦 运费=12.30 税=12.30 状态=已收";
    private final int start = text.indexOf("12.30");
    private final int end = start + "12.30".length();
    private final int status = text.indexOf("已收");
    private final Chunk chunk = new Chunk("v7", text, Map.of(
            "shipping", new Fact(start, end, Kind.MONEY),
            "status", new Fact(status, text.length(), Kind.TEXT)));
    private final CitationGrader grader = new CitationGrader(Map.of("doc", chunk));
    private final Citation citation = new Citation("doc", "v7", start, end, "12.30");

    @Test void comparesMoneyExactlyAtCentScale() {
        assertEquals(GROUNDED_PASS, grader.grade(new Claim("shipping", "12.3000", citation)));
        assertEquals(VALUE_MISMATCH, grader.grade(new Claim("shipping", "12.31", citation)));
    }

    @Test void rejectsSubCent() {
        assertEquals(VALUE_MISMATCH, grader.grade(new Claim("shipping", "12.301", citation)));
    }

    @Test void passageMayIncludeContextButMustCoverWholeFact() {
        var passage = new Citation("doc", "v7", 0, text.length(), text);
        assertEquals(GROUNDED_PASS, grader.grade(new Claim("shipping", "12.3", passage)));
        assertEquals(GROUNDED_PASS, grader.grade(new Claim("status", "已收", passage)));
        assertEquals(VALUE_MISMATCH, grader.grade(new Claim("status", "12.30", passage)));
        for (int[] partial : new int[][]{{start + 1, end}, {start, end - 1}}) {
            var clip = new Citation("doc", "v7", partial[0], partial[1], text.substring(partial[0], partial[1]));
            assertEquals(UNGROUNDED_CLAIM, grader.grade(new Claim("shipping", "12.30", clip)));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.23e1", "12,30", "NaN", " 12.30", "十二"})
    void rejectsUnsupportedMoneySyntax(String value) {
        assertEquals(VALUE_MISMATCH, grader.grade(new Claim("shipping", value, citation)));
    }

    @Test void rejectsOldRevision() {
        var old = new Citation("doc", "v6", start, end, "12.30");
        assertEquals(STALE_CHUNK, grader.grade(new Claim("shipping", "12.30", old)));
    }

    @Test void removedChunkAndWrongSourceCannotBorrowCurrentText() {
        assertEquals(STALE_CHUNK, grader.grade(new Claim("shipping", "12.30",
                new Citation("removed", "v7", start, end, "12.30"))));
        var another = new CitationGrader(Map.of("other", new Chunk("v7", text, Map.of()), "doc", chunk));
        assertEquals(UNGROUNDED_CLAIM, another.grade(new Claim("shipping", "12.30",
                new Citation("other", "v7", start, end, "12.30"))));
    }

    @Test void rejectsForgedExcerpt() {
        assertEquals(SPAN_MISMATCH, grader.grade(new Claim("shipping", "12.30",
                new Citation("doc", "v7", start, end, "12.3"))));
    }

    @Test void rejectsSameValueAtAnotherLocation() {
        int tax = text.lastIndexOf("12.30");
        assertEquals(UNGROUNDED_CLAIM, grader.grade(new Claim("shipping", "12.30",
                new Citation("doc", "v7", tax, tax + 5, "12.30"))));
    }

    @Test void missingEvidenceAndUnindexedClaimsCannotPass() {
        assertAll(
                () -> assertEquals(UNGROUNDED_CLAIM, grader.grade(null)),
                () -> assertEquals(UNGROUNDED_CLAIM, grader.grade(new Claim("shipping", "0", null))),
                () -> assertEquals(UNGROUNDED_CLAIM, grader.grade(new Claim("shipping", null, citation))),
                () -> assertEquals(UNGROUNDED_CLAIM, grader.grade(new Claim("tax", "12.30", citation))),
                () -> assertEquals(UNGROUNDED_CLAIM, grader.grade(new Claim("shipping", "0",
                        new Citation(null, "v7", 0, 1, "?")))));
    }

    @Test void enforcesHalfOpenUnicodeBoundariesBeforeReading() {
        for (int[] span : new int[][]{{-1, 2}, {2, 2}, {6, 5}, {0, Integer.MAX_VALUE}, {0, 1}, {1, 2}}) {
            assertEquals(SPAN_MISMATCH, grader.grade(new Claim("status", "已收",
                    new Citation("doc", "v7", span[0], span[1], ""))));
        }
        var cite = new Citation("doc", "v7", status, text.length(), "已收");
        assertEquals(GROUNDED_PASS, grader.grade(new Claim("status", "已收", cite)));
        assertEquals(VALUE_MISMATCH, grader.grade(new Claim("status", "已收 ", cite)));
    }

    @Test void preservesLargeSignedCentAndRejectsOneCentDifference() {
        String amount = "-9007199254740993.47";
        var g = new CitationGrader(Map.of("b", new Chunk("r", amount,
                Map.of("adjustment", new Fact(0, amount.length(), Kind.MONEY)))));
        var cite = new Citation("b", "r", 0, amount.length(), amount);
        assertEquals(GROUNDED_PASS, g.grade(new Claim("adjustment", amount, cite)));
        assertEquals(VALUE_MISMATCH, g.grade(new Claim("adjustment", "-9007199254740993.46", cite)));
    }

    @Test void freezesChunkAndFactSnapshots() {
        var facts = new HashMap<>(chunk.facts());
        var docs = new HashMap<>(Map.of("doc", new Chunk("v7", text, facts)));
        var snapshot = new CitationGrader(docs);
        facts.clear();
        docs.clear();
        assertEquals(GROUNDED_PASS, snapshot.grade(new Claim("shipping", "12.3", citation)));
    }

    @Test void rejectsInvalidTrustedIndexAtIngestion() {
        assertThrows(IllegalArgumentException.class, () -> new Chunk("r", text,
                Map.of("k", new Fact(0, 1, Kind.TEXT))));
        assertThrows(IllegalArgumentException.class, () -> new Chunk("r", "1.011",
                Map.of("k", new Fact(0, 5, Kind.MONEY))));
        assertThrows(IllegalArgumentException.class, () -> new Chunk(" ", text, Map.of()));
    }
}
