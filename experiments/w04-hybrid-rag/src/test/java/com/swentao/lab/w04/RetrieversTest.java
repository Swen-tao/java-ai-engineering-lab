package com.swentao.lab.w04;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 用手算值、不同输入顺序和文档副本核验两路检索的真实入口。 */
class RetrieversTest {
    @Test
    void preservesExactIdentifiersAndAmountsAcrossScripts() {
        var tokens = RetrievalTokenizer.tokenize("查ＡＺ-００５_Ｘ，Refund ￥１,２３４.０５ 或 -0.50");
        assertEquals(List.of("查", "az-005_x", "refund", "¥", "1234.05", "或", "-0.50"), tokens);
        assertNotEquals(RetrievalTokenizer.tokenize("012.50"), RetrievalTokenizer.tokenize("12.05"));
        assertEquals(List.of("8q_7", "+0.01", "2", "%"), RetrievalTokenizer.tokenize("8Q_7 +0.01 2%"));
    }

    @Test
    void acceptsLongCompoundIdentifiersAndAmountsWithoutRegexRecursion() {
        String identifier = "ac" + "-007".repeat(10_000);
        String grouped = "1" + ",234".repeat(10_000) + ".05";
        assertEquals(List.of(identifier, "1" + "234".repeat(10_000) + ".05"),
                RetrievalTokenizer.tokenize(identifier + " " + grouped));
        var numbers = RetrievalTokenizer.tokenize("9" + "-1".repeat(10_000) + ".05USD");
        assertEquals(10_002, numbers.size());
        assertEquals(List.of("-1.05", "usd"), numbers.subList(10_000, 10_002));
    }

    @Test
    void separatesAmountSuffixesWithoutSplittingDigitLeadingIdentifiers() {
        assertEquals(List.of("32.05", "usd", "7001", "eur", "-0.09", "元", "001-02-x"),
                RetrievalTokenizer.tokenize("32.05USD 7,001EUR -0.09元 001-02-X"));
        assertEquals(List.of("1", "2345"), RetrievalTokenizer.tokenize("1,2345"));
    }

    @Test
    void indexesHanCodePointsAndOnlyAdjacentPairsWithinEachRun() {
        var tokens = RetrievalTokenizer.tokenize("𠀀订单，号");
        assertEquals(List.of("𠀀", "𠀀订", "订", "订单", "单", "号"), tokens);
        var index = new Bm25Retriever(List.of(new Document("z", "退款订单"), new Document("a", "收货")));
        assertEquals(List.of("z"), index.search("订单", 4).stream().map(SearchHit::id).toList());
    }

    @Test
    void bm25UsesDocumentFrequencySaturationAndAverageLength() {
        var index = new Bm25Retriever(List.of(new Document("one", "jade jade jade"),
                new Document("two", "jade opal"), new Document("three", "sand stone")));
        var hits = index.search("jade", 10);
        double idf = StrictMath.log(1.6);
        assertEquals(List.of("one", "two"), hits.stream().map(SearchHit::id).toList());
        // 平均长度 7/3；两条文档长度和词频分别为 (3,3)、(2,1)。
        assertEquals(idf * 6.6 / (3 + 1.2 * (0.25 + 0.75 * 9 / 7)), hits.get(0).score(), 1e-14);
        assertEquals(idf * 2.2 / (1 + 1.2 * (0.25 + 0.75 * 6 / 7)), hits.get(1).score(), 1e-14);
        assertEquals(hits, index.search("jade jade", 10));
        assertTrue(index.search("missing", 3).isEmpty());
    }

    @Test
    void exactCentsAndAlphanumericKeysSelectTheMatchingDocument() {
        var index = new Bm25Retriever(List.of(new Document("low", "付款 INV-023 ¥9,431.02"),
                new Document("high", "付款 INV-032 ¥9,431.20")));
        assertEquals(List.of("high"), index.search("inv-032", 10).stream().map(SearchHit::id).toList());
        assertEquals(List.of("low"), index.search("9431.02", 10).stream().map(SearchHit::id).toList());
    }

    @Test
    void cosineIsLengthInvariantWithUnitSelfSimilarityAndStableTies() {
        var docs = List.of(new Document("b", "maple amber"), new Document("a", "maple amber"),
                new Document("c", "maple amber maple amber"), new Document("d", "maple chalk"));
        var index = new DenseRetriever(docs);
        var hits = index.search("maple amber", 100);
        assertEquals(List.of("a", "b", "c", "d"), hits.stream().map(SearchHit::id).toList());
        for (var hit : hits.subList(0, 3)) {
            assertEquals(1.0, hit.score(), 1e-14);
        }
        assertTrue(hits.get(3).score() < 0.95);
        assertEquals(hits.subList(0, 2), index.search("maple amber", 2));
        assertEquals(hits, new DenseRetriever(List.of(docs.get(3), docs.get(2), docs.get(1), docs.get(0)))
                .search("maple amber", 100));
    }

    @Test
    void denseProjectionRetainsBothExactKeysAndCentDifferences() {
        for (var terms : List.of(List.of("q-002", "q-003"), List.of("519.40", "519.04"))) {
            var index = new DenseRetriever(List.of(new Document("z", terms.get(0)), new Document("a", terms.get(1))));
            var hits = index.search(terms.get(0), 2);
            assertEquals("z", hits.get(0).id());
            assertEquals(1.0, hits.get(0).score(), 1e-14);
            assertTrue(hits.get(1).score() < 0.95);
        }
    }

    @Test
    void handlesZeroVectorsEmptyCorporaBudgetsAndDefensiveSnapshot() {
        var docs = new ArrayList<>(List.of(new Document("z", "quartz"), new Document("a", "quartz"),
                new Document("punctuation", "!?")));
        var retrievers = List.of(new Bm25Retriever(docs), new DenseRetriever(docs));
        docs.clear();
        for (Retriever retriever : retrievers) {
            assertEquals(List.of("a", "z"), retriever.search("quartz", 3).stream().map(SearchHit::id).toList());
            assertTrue(retriever.search("quartz", 0).isEmpty());
            assertTrue(retriever.search("!?", 2).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> retriever.search("!?", -1));
            assertThrows(NullPointerException.class, () -> retriever.search(null, 1));
        }
        assertTrue(new DenseRetriever(List.of()).search("query", 1).isEmpty());
        assertTrue(new Bm25Retriever(List.of()).search("query", 1).isEmpty());
        var duplicates = List.of(new Document("same", "x"), new Document("same", "y"));
        assertThrows(IllegalArgumentException.class, () -> new DenseRetriever(duplicates));
        assertThrows(IllegalArgumentException.class, () -> new Bm25Retriever(duplicates));
    }
}
