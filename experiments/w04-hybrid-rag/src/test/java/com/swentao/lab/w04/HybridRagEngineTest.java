package com.swentao.lab.w04;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 验证局部名次的合并、候选窗口的作用域以及检索结果对调用者的边界。 */
class HybridRagEngineTest {
    private static SearchHit hit(String id, double score) {
        return new SearchHit(id, score);
    }

    @Test
    void addsOneBasedReciprocalsWithoutMixingRawScores() {
        var first = List.of(hit("left", 999), hit("both", 0.001));
        var second = List.of(hit("right", -0.2), hit("both", -0.9));
        var result = HybridRagEngine.fuse(first, second, 60, 3);
        assertEquals(List.of("both", "left", "right"), result.stream().map(SearchHit::id).toList());
        assertEquals(2.0 / 62.0, result.get(0).score(), 1e-15);
        assertEquals(1.0 / 61.0, result.get(1).score(), 1e-15);
        assertEquals(result, HybridRagEngine.fuse(second, first, 60, 3));
        assertEquals(1.0 / (Integer.MAX_VALUE + 1.0),
                HybridRagEngine.fuse(first, List.of(), Integer.MAX_VALUE, 1).get(0).score());
    }

    @Test
    void configurableConstantChangesTheHeadToAgreementTradeoff() {
        var left = List.of(hit("l", 1), hit("x", 1), hit("y", 1), hit("shared", 1));
        var right = List.of(hit("r", 1), hit("z", 1), hit("w", 1), hit("shared", 1));
        assertEquals("l", HybridRagEngine.fuse(left, right, 1, 1).get(0).id());
        assertEquals("shared", HybridRagEngine.fuse(left, right, 60, 1).get(0).id());
        assertEquals(List.of(), HybridRagEngine.fuse(left, right, 1, 0));
    }

    @Test
    void searchesBothChannelsBeforeCuttingToRequestedSize() {
        var docs = List.of(new Document("n", "blue"),
                new Document("m", "blue green green"), new Document("k", "orange"));
        var hybrid = new HybridRagEngine(docs, 12, 2);
        for (int limit : List.of(1, 2, 3, 100)) {
            int depth = Math.max(2, limit);
            var expected = HybridRagEngine.fuse(new Bm25Retriever(docs).search("green", depth),
                    new DenseRetriever(docs).search("green", depth), 12, limit);
            assertEquals(expected, hybrid.search("green", limit));
        }
        var single = List.of(new Document("p", "配送地址"));
        var ranked = new HybridRagEngine(single).search("配送地址", 1);
        assertEquals(2.0 / 61.0, ranked.get(0).score());
        assertEquals("配送地址", ContextPlanner.render(new ContextPlanner(single).plan(ranked, 4)));
    }

    @Test
    void rejectsAmbiguousRanksAndInvalidConfiguration() {
        var one = hit("a", 0);
        assertThrows(IllegalArgumentException.class,
                () -> HybridRagEngine.fuse(List.of(one, one), List.of(), 60, 1));
        assertThrows(IllegalArgumentException.class, () -> HybridRagEngine.fuse(List.of(), List.of(), 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new HybridRagEngine(List.of(), 60, 0));
        var empty = new HybridRagEngine(List.of());
        assertEquals(List.of(), empty.search("天气", 9));
        assertThrows(IllegalArgumentException.class, () -> empty.search("", -1));
        assertThrows(NullPointerException.class, () -> empty.search(null, 1));
    }

    @Test
    void commonTypesValidateIdentityAndSortWithoutChangingInputs() {
        assertThrows(NullPointerException.class, () -> new Document("x", null));
        assertThrows(IllegalArgumentException.class, () -> new Document("  ", "text"));
        assertThrows(IllegalArgumentException.class, () -> hit(" ", 1));
        assertThrows(IllegalArgumentException.class, () -> hit("x", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> hit("x", Double.NEGATIVE_INFINITY));
        assertEquals("a", Retriever.top(List.of(hit("z", 0.0), hit("a", -0.0)), 1).get(0).id());
        var doc = new Document("a", "");
        assertThrows(IllegalArgumentException.class, () -> Document.checkedCorpus(List.of(doc, doc)));
        var corpus = new ArrayList<>(List.of(doc));
        var snapshot = Document.checkedCorpus(corpus);
        corpus.clear();
        assertEquals(List.of(doc), snapshot);
        var input = List.of(hit("z", -1), hit("b", 0.5), hit("a", 0.5));
        var top = Retriever.top(input, 2);
        assertEquals(List.of(hit("a", 0.5), hit("b", 0.5)), top);
        assertThrows(UnsupportedOperationException.class, top::clear);
        assertThrows(IllegalArgumentException.class, () -> Retriever.top(input, -1));
    }
}
