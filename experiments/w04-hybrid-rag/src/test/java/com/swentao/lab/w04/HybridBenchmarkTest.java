package com.swentao.lab.w04;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 在同一语料上比较三路完整榜单。人工真值来自合成单据中的精确业务键。 */
class HybridBenchmarkTest {
    /** 每组原始单据是一条相关记录，五条同主题短摘要各有不同的近似键。 */
    private record Case(String name, String topic, String exact, List<String> nearby, String detail) {
        String query() {
            return topic + " " + exact;
        }
    }

    private static final List<Case> CASES = List.of(
            new Case("order-cn", "订单", "A1001", List.of("A1002", "A1011", "A1007", "A1101", "A1009"),
                    "仓库复核，签收凭证已归档"),
            new Case("order-en", "dispatch", "RX-2047", List.of("RX-2041", "RX-2046", "RX-2048", "RX-2057", "RX-2147"),
                    "reconciled at depot with signed delivery receipt"),
            new Case("cents-cn", "总额", "267.05", List.of("267.01", "267.04", "267.06", "267.07", "267.50"),
                    "银行对账，复核后入账"),
            new Case("cents-en", "settlement", "812.40", List.of("812.04", "812.38", "812.39", "812.41", "812.42"),
                    "journal verified against the signed bank statement"));

    /** 按同一批单据生成两种可复算的文本：带类型表头的台账、带归档注记的单据。 */
    private enum Layout { REGISTER, ARCHIVE_NOTE }

    /** 语料主键和业务键独立；轮换长单据在组内的位置，兼查同分时的主键偏差。 */
    private static List<Document> corpus(Layout layout) {
        var docs = new ArrayList<Document>();
        for (int i = 0; i < CASES.size(); i++) {
            var c = CASES.get(i);
            var keys = new ArrayList<>(c.nearby());
            keys.add(i + 1, c.exact());
            for (int j = 0; j < keys.size(); j++) {
                String key = keys.get(j);
                String text = c.topic() + " " + key;
                if (layout == Layout.REGISTER) {
                    text = (i % 2 == 0 ? "单据：" : "register: ") + c.topic() + "\n" + text;
                } else {
                    // 简表的归档注记只记录类别；原始凭证在同一位置保留完整核验说明。
                    text += i % 2 == 0 ? "\n归档：" : "\narchive entry: ";
                    if (!key.equals(c.exact())) {
                        text += c.topic();
                    }
                }
                if (key.equals(c.exact())) {
                    text += " " + c.detail();
                }
                docs.add(new Document("doc-" + i + "-" + j, text));
            }
        }
        return List.copyOf(docs);
    }

    /** 收集全榜名次和按查询独立计算的指标；每条查询在宏平均中占同样权重。 */
    private record Observation(int rank, BigDecimal recall, RankingMetrics.JudgedRanking judged, BigDecimal ndcg) {
        static Observation measure(Retriever retriever, String query, String relevant, int corpusSize) {
            var ids = retriever.search(query, corpusSize).stream().map(SearchHit::id).toList();
            var qrels = Map.of(relevant, 1);
            return new Observation(ids.indexOf(relevant) + 1, RankingMetrics.recallAtK(ids, qrels, 3),
                    new RankingMetrics.JudgedRanking(ids, qrels), RankingMetrics.ndcgAtK(ids, qrels, 5));
        }
    }

    @Test
    void shortRecordControlsKeepTheirExactMatchAcrossAllChannels() {
        for (Layout layout : Layout.values()) {
            checkControls(layout);
        }
    }

    private static void checkControls(Layout layout) {
        var docs = corpus(layout);
        List<Retriever> retrievers = List.of(new DenseRetriever(docs), new Bm25Retriever(docs),
                new HybridRagEngine(docs));
        int controls = 0;
        for (int i = 0; i < CASES.size(); i++) {
            var c = CASES.get(i);
            for (int j = 0; j < c.nearby().size(); j++) {
                int slot = j < i + 1 ? j : j + 1;
                String id = "doc-" + i + "-" + slot;
                String query = c.topic() + " " + c.nearby().get(j);
                for (Retriever retriever : retrievers) {
                    assertEquals(id, retriever.search(query, 1).get(0).id(), c.name());
                }
                controls++;
            }
        }
        assertEquals(20, controls);
        System.out.printf("W04_CONTROLS %s %d queries; dense/bm25/rrf all rank 1%n", layout, controls);
    }

    @Test
    void exactKeyQueriesRecoverOrderAndCentMatchesAtThree() {
        var rows = measureCases(true);
        var denseRows = rows.dense();
        var bm25Rows = rows.bm25();
        var hybridRows = rows.rrf();
        var denseMean = report("ledger-dense", denseRows);
        report("ledger-bm25", bm25Rows);
        var hybridMean = report("ledger-rrf", hybridRows);
        // 逐题验证，防止订单收益掩盖财务查询倒退，宏平均门槛按绝对差值计算。
        for (int i = 0; i < denseRows.size(); i++) {
            String label = CASES.get(i % CASES.size()).name();
            assertTrue(denseRows.get(i).rank() > 3, label);
            assertEquals(1, bm25Rows.get(i).rank(), label);
            assertTrue(hybridRows.get(i).rank() >= 1 && hybridRows.get(i).rank() <= 3, label);
        }
        assertTrue(hybridMean.recall().subtract(denseMean.recall()).compareTo(new BigDecimal("0.50")) >= 0);
        assertTrue(hybridMean.ndcg().subtract(denseMean.ndcg()).compareTo(new BigDecimal("0.20")) >= 0);
    }

    @Test
    void pooledArchiveMeasuresTheEffectOfChangingDocumentFrequencies() {
        var rows = measureCases(false);
        var dense = report("archive-dense", rows.dense());
        report("archive-bm25", rows.bm25());
        var rrf = report("archive-rrf", rows.rrf());
        assertTrue(rrf.recall().subtract(dense.recall()).compareTo(new BigDecimal("0.50")) >= 0);
        assertTrue(rrf.ndcg().subtract(dense.ndcg()).compareTo(new BigDecimal("0.20")) >= 0);
    }

    private record Comparison(List<Observation> dense, List<Observation> bm25, List<Observation> rrf) {}

    /** 两种版式等权计入同一宏平均，单据和业务键不因版式而更换。 */
    private static Comparison measureCases(boolean withinLedger) {
        var rows = new Comparison(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (Layout layout : Layout.values()) {
            appendCases(layout, withinLedger, rows);
        }
        return rows;
    }

    /** 台账范围由查询入口给出，三种检索均使用同样的候选。整库对照保留所有其他台账。 */
    private static void appendCases(Layout layout, boolean withinLedger, Comparison rows) {
        var docs = corpus(layout);
        int offset = 0;
        for (int i = 0; i < CASES.size(); i++) {
            var c = CASES.get(i);
            int size = c.nearby().size() + 1;
            var candidates = withinLedger ? docs.subList(offset, offset + size) : docs;
            offset += size;
            var dense = new DenseRetriever(candidates);
            var bm25 = new Bm25Retriever(candidates);
            var hybrid = new HybridRagEngine(candidates);
            var reversed = new ArrayList<>(candidates);
            Collections.reverse(reversed);
            var reverseHybrid = new HybridRagEngine(reversed);
            String relevant = "doc-" + i + "-" + (i + 1);
            var d = Observation.measure(dense, c.query(), relevant, docs.size());
            var b = Observation.measure(bm25, c.query(), relevant, docs.size());
            var h = Observation.measure(hybrid, c.query(), relevant, docs.size());
            rows.dense().add(d);
            rows.bm25().add(b);
            rows.rrf().add(h);
            System.out.printf("W04_RANK %s %s %s %s %d %d %d%n", withinLedger ? "ledger" : "archive",
                    layout, c.name(), relevant, d.rank(), b.rank(), h.rank());
            assertEquals(hybrid.search(c.query(), 5), reverseHybrid.search(c.query(), 5));
        }
    }

    /** 同一口径下的三个宏平均值，全部按查询等权。 */
    private record Averages(BigDecimal recall, BigDecimal mrr, BigDecimal ndcg) {}

    /** 打印原始十进制宏平均值供离线回执逐项复算。 */
    private static Averages report(String method, List<Observation> rows) {
        var recall = RankingMetrics.mean(rows.stream().map(Observation::recall).toList());
        var mrr = RankingMetrics.meanReciprocalRank(rows.stream().map(Observation::judged).toList());
        var ndcg = RankingMetrics.mean(rows.stream().map(Observation::ndcg).toList());
        System.out.printf("W04_MACRO %s %s %s %s%n", method, recall, mrr, ndcg);
        return new Averages(recall, mrr, ndcg);
    }
}
