package com.swentao.lab.w04;

import java.util.Comparator;
import java.util.List;

/** 在固定语料上运行的一路只读检索。 */
public interface Retriever {
    /** 查询不可为 null。返回至多 limit 条，0 返回空表，负上限非法。 */
    List<SearchHit> search(String query, int limit);

    /** 得分降序，同分按原始主键自然序。输入次序保持不变，结果只读。 */
    static List<SearchHit> top(List<SearchHit> hits, int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("检索条数不能为负");
        }
        return hits.stream()
                .sorted(Comparator.comparingDouble(SearchHit::score).reversed().thenComparing(SearchHit::id))
                .limit(limit)
                .toList();
    }
}
