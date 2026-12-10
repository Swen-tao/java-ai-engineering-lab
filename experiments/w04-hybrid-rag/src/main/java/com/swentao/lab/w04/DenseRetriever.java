package com.swentao.lab.w04;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;

/**
 * 以确定性随机投影构建 128 维稠密词袋向量，穷举余弦相似度，作为无需模型的离线基线。
 * 每个词元（包括编号和金额）拥有同权的正负投影；词频与文档中的其他词会影响方向。
 * 该表示未学习同义关系，有限维投影也会引入偶然相关性。
 */
public final class DenseRetriever implements Retriever {
    /** 每个词投影到所有坐标，按 64 位一组从固定种子读取符号。 */
    private static final int DIMENSIONS = 128;
    /** 记录可定义余弦的文档标识与仅内部持有的单位向量。 */
    private record EmbeddedDocument(String id, double[] direction) {}
    private final List<EmbeddedDocument> documents;

    /** 预计算非零文档方向；无可识别词元的文档没有可用于余弦排序的方向。 */
    public DenseRetriever(List<Document> corpus) {
        var embedded = new ArrayList<EmbeddedDocument>();
        for (Document document : Document.checkedCorpus(corpus)) {
            double[] direction = unitVector(document.text());
            if (direction.length > 0) {
                embedded.add(new EmbeddedDocument(document.id(), direction));
            }
        }
        documents = List.copyOf(embedded);
    }

    /** 输出最大余弦的若干文档，保留负相关结果；零查询向量对应空排名。 */
    @Override
    public List<SearchHit> search(String query, int limit) {
        Objects.requireNonNull(query, "query");
        if (limit < 0) {
            throw new IllegalArgumentException("limit 必须非负");
        }
        if (limit == 0 || documents.isEmpty()) {
            return List.of();
        }
        double[] queryDirection = unitVector(query);
        if (queryDirection.length == 0) {
            return List.of();
        }
        var hits = new ArrayList<SearchHit>(documents.size());
        for (var document : documents) {
            double dot = 0;
            for (int i = 0; i < DIMENSIONS; i++) {
                dot += queryDirection[i] * document.direction()[i];
            }
            // 点积累加可能将单位方向的余弦推过数学上下界几个 ULP。
            hits.add(new SearchHit(document.id(), Math.max(-1.0, Math.min(1.0, dot))));
        }
        return Retriever.top(hits, limit);
    }

    /** 按词频累加稠密投影，零向量以空数组表示，避免除零生成 NaN。 */
    private static double[] unitVector(String text) {
        double[] coordinates = new double[DIMENSIONS];
        for (String term : RetrievalTokenizer.tokenize(text)) {
            var generator = new SplittableRandom(seed(term));
            for (int base = 0; base < DIMENSIONS; base += Long.SIZE) {
                long signs = generator.nextLong();
                for (int bit = 0; bit < Long.SIZE; bit++) {
                    coordinates[base + bit] += (signs & 1L) == 0 ? -1.0 : 1.0;
                    signs >>>= 1;
                }
            }
        }
        double sumSquares = 0;
        for (double coordinate : coordinates) {
            sumSquares += coordinate * coordinate;
        }
        if (sumSquares == 0) {
            return new double[0];
        }
        double norm = StrictMath.sqrt(sumSquares);
        for (int i = 0; i < coordinates.length; i++) {
            coordinates[i] /= norm;
        }
        return coordinates;
    }

    /** 对规范化 UTF-16 码元应用固定 64 位 FNV 混合；跨索引与查询复现同一组投影。 */
    private static long seed(String term) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < term.length(); i++) {
            hash ^= term.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }
}
