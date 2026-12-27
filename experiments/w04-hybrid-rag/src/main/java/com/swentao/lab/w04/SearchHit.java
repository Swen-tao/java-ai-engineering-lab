package com.swentao.lab.w04;

/**
 * 一个通道给出的检索结果。
 * @param id 语料主键
 * @param score 有限的通道内分数，允许负余弦；不同通道的分数单位各异
 */
public record SearchHit(String id, double score) {
    public SearchHit {
        Document.requireId(id);
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("检索分数必须有限");
        }
        // 正负零表示相同相关性，统一后可按主键打破并列。
        if (score == 0.0) {
            score = 0.0;
        }
    }
}
