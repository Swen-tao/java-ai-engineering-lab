package com.swentao.lab.w04;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 对同一语料分别运行 BM25 和稠密余弦检索，使用局部名次融合两路候选。 */
public final class HybridRagEngine implements Retriever {
    private final Bm25Retriever lexical;
    private final DenseRetriever dense;
    /** RRF 分母平滑常数，两路等权。 */
    private final int rankConstant;
    /** 各通道参与融合的最小候选深度。实际深度至少覆盖请求的结果条数。 */
    private final int candidateDepth;

    /** 默认平滑常数 60，每路至少检索前 100 条候选。 */
    public HybridRagEngine(List<Document> documents) {
        this(documents, 60, 100);
    }

    /** 使用同一不可变语料快照建索引；平滑常数与通道候选深度均须为正整数。 */
    public HybridRagEngine(List<Document> documents, int rankConstant, int candidateDepth) {
        requireConstant(rankConstant);
        if (candidateDepth <= 0) {
            throw new IllegalArgumentException("候选深度必须为正");
        }
        var snapshot = Document.checkedCorpus(documents);
        lexical = new Bm25Retriever(snapshot);
        dense = new DenseRetriever(snapshot);
        this.rankConstant = rankConstant;
        this.candidateDepth = candidateDepth;
    }

    @Override
    public List<SearchHit> search(String query, int limit) {
        Objects.requireNonNull(query, "query");
        if (limit < 0) {
            throw new IllegalArgumentException("检索条数不能为负");
        }
        if (limit == 0) {
            return List.of();
        }
        int depth = Math.max(candidateDepth, limit);
        return fuse(lexical.search(query, depth), dense.search(query, depth), rankConstant, limit);
    }

    /** 以列表顺序为名次（从 1 起），缺席通道贡献零。同一路出现重复主键时拒绝整个榜单。 */
    public static List<SearchHit> fuse(List<SearchHit> left, List<SearchHit> right, int rankConstant, int limit) {
        requireConstant(rankConstant);
        Map<String, Double> scores = new HashMap<>();
        addRanking(scores, left, rankConstant);
        addRanking(scores, right, rankConstant);
        var hits = new ArrayList<SearchHit>(scores.size());
        scores.forEach((id, score) -> hits.add(new SearchHit(id, score)));
        return Retriever.top(hits, limit);
    }

    /** 拒绝零或负平滑常数，保持可比较的正分母。 */
    private static void requireConstant(int rankConstant) {
        if (rankConstant <= 0) {
            throw new IllegalArgumentException("融合平滑常数必须为正");
        }
    }

    /** 每个主键在本通道仅投一票，转为 double 后加名次，避免 int 分母溢出。 */
    private static void addRanking(Map<String, Double> scores, List<SearchHit> ranking, int rankConstant) {
        var seen = new HashSet<String>();
        int rank = 0;
        for (var hit : ranking) {
            rank++;
            if (!seen.add(hit.id())) {
                throw new IllegalArgumentException("通道内部主键重复");
            }
            double vote = 1.0 / ((double) rankConstant + rank);
            scores.merge(hit.id(), vote, Double::sum);
        }
    }
}
