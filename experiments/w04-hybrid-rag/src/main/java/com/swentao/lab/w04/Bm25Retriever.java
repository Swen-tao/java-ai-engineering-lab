package com.swentao.lab.w04;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 固定语料的 Okapi BM25 倒排索引，每个不同查询词按一次贡献计分。 */
public final class Bm25Retriever implements Retriever {
    /** K1 控制词频饱和速度，B 控制相对平均文长的惩罚。 */
    private static final double K1 = 1.2;
    private static final double B = 0.75;
    /** posting 的索引指向文档快照；frequency 为分词后该词在该文档中的出现次数。 */
    private record Posting(int documentIndex, int frequency) {}

    /** 文档快照和对应位置的词元计数，空文档也计入平均文长与总数。 */
    private final List<Document> documents;
    private final int[] lengths;
    private final double averageLength;
    /** 每个词的列表只收录命中文档，列表长度即文档频率。 */
    private final Map<String, List<Posting>> index = new HashMap<>();

    /** 扫描一次语料，冻结文档身份和词频，拒绝重复文档标识。 */
    public Bm25Retriever(List<Document> corpus) {
        documents = Document.checkedCorpus(corpus);
        lengths = new int[documents.size()];
        long totalLength = 0;
        for (int i = 0; i < documents.size(); i++) {
            List<String> terms = RetrievalTokenizer.tokenize(documents.get(i).text());
            lengths[i] = terms.size();
            totalLength += terms.size();
            var frequencies = new HashMap<String, Integer>();
            for (String term : terms) {
                frequencies.merge(term, 1, Integer::sum);
            }
            for (var entry : frequencies.entrySet()) {
                index.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                        .add(new Posting(i, entry.getValue()));
            }
        }
        averageLength = documents.isEmpty() ? 0 : (double) totalLength / documents.size();
    }

    /** 仅对命中文档累加正向 IDF；无倒排项时自然避开零平均文长的除法。 */
    @Override
    public List<SearchHit> search(String query, int limit) {
        Objects.requireNonNull(query, "query");
        if (limit < 0) {
            throw new IllegalArgumentException("limit 必须非负");
        }
        if (limit == 0 || index.isEmpty()) {
            return List.of();
        }
        var scores = new HashMap<Integer, Double>();
        for (String term : new LinkedHashSet<>(RetrievalTokenizer.tokenize(query))) {
            List<Posting> postings = index.get(term);
            if (postings == null) {
                continue;
            }
            int df = postings.size();
            double idf = StrictMath.log1p((documents.size() - df + 0.5) / (df + 0.5));
            for (Posting posting : postings) {
                int i = posting.documentIndex();
                int tf = posting.frequency();
                double norm = 1 - B + B * lengths[i] / averageLength;
                double contribution = idf * tf * (K1 + 1) / (tf + K1 * norm);
                scores.merge(i, contribution, Double::sum);
            }
        }
        var hits = new ArrayList<SearchHit>(scores.size());
        scores.forEach((i, score) -> hits.add(new SearchHit(documents.get(i).id(), score)));
        return Retriever.top(hits, limit);
    }
}
