package com.swentao.lab.w04;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * 语料中的一个可检索片段。
 * @param id 跨检索通道共享的不透明主键，非空白，按原值比较
 * @param text 非 null 的原始正文，可为空，位置规划使用原始字符
 */
public record Document(String id, String text) {
    public Document {
        requireId(id);
        Objects.requireNonNull(text, "text");
    }

    /** 拒绝空白主键，避免不同片段在融合或评测时无法区分。 */
    static void requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("文档主键不能为空");
        }
    }

    /** 固定本次索引的语料快照；重复主键会破坏名次与正文之间的一一映射。 */
    static List<Document> checkedCorpus(List<Document> documents) {
        var snapshot = List.copyOf(documents);
        var ids = new HashSet<String>();
        for (var doc : snapshot) {
            if (!ids.add(doc.id())) {
                throw new IllegalArgumentException("语料主键重复");
            }
        }
        return snapshot;
    }
}
