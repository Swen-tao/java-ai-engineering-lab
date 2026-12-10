package com.swentao.lab.w04;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 给高名次证据优先分配空间，再将其摆在提示词的首尾位置。 */
public final class ContextPlanner {
    /** 按文档标识固定本次规划可引用的语料。 */
    private final Map<String, Document> documents;

    /**
     * 一段可追溯的上下文。
     * @param id 原文档标识
     * @param text 原文的非空前缀
     * @param truncated 正文是否因剩余预算不足而截短
     */
    public record Passage(String id, String text, boolean truncated) {
        public Passage {
            Document.requireId(id);
            if (text == null || text.isEmpty()) {
                throw new IllegalArgumentException("上下文片段必须包含正文");
            }
        }
    }

    /** 保存语料快照。重复标识会使引用有歧义，因此拒绝构建。 */
    public ContextPlanner(List<Document> corpus) {
        Map<String, Document> index = new HashMap<>();
        for (Document document : corpus) {
            if (index.putIfAbsent(document.id(), document) != null) {
                throw new IllegalArgumentException("语料包含重复文档标识");
            }
        }
        documents = Map.copyOf(index);
    }

    /**
     * 按输入榜单名次（含并列时的先后）依次取证，预算单位是最终正文的 Unicode 码点。
     * 相邻段落间的一个 LF 也占一个码点。预算允许时保留下一篇的非空前缀。
     * 即使预算已经耗尽，仍检查整份榜单的来源是否唯一且已知。
     */
    public List<Passage> plan(List<SearchHit> ranking, int maxCodePoints) {
        if (maxCodePoints < 0) {
            throw new IllegalArgumentException("上下文码点上限不能为负");
        }
        var selected = new ArrayList<Passage>();
        var seen = new HashSet<String>();
        int remaining = maxCodePoints;
        for (SearchHit hit : ranking) {
            Document document = documents.get(hit.id());
            if (document == null || !seen.add(hit.id())) {
                throw new IllegalArgumentException("榜单包含未知或重复的文档标识");
            }
            int available = remaining - (selected.isEmpty() ? 0 : 1);
            String text = document.text();
            if (available <= 0 || text.isEmpty()) {
                continue;
            }
            int length = text.codePointCount(0, text.length());
            int take = Math.min(length, available);
            boolean truncated = take < length;
            String prefix = truncated ? text.substring(0, text.offsetByCodePoints(0, take)) : text;
            selected.add(new Passage(hit.id(), prefix, truncated));
            remaining = available - take;
        }

        // 从最弱证据向外摆放，第一名最终在首部，第二名最终在尾部。
        var positioned = new ArrayDeque<Passage>(selected.size());
        for (int index = selected.size() - 1; index >= 0; index--) {
            if ((index & 1) == 0) {
                positioned.addFirst(selected.get(index));
            } else {
                positioned.addLast(selected.get(index));
            }
        }
        return List.copyOf(positioned);
    }

    /** 按展示顺序连接原文片段，不为文档标识、截短标记或末尾换行额外占用预算。 */
    public static String render(List<Passage> passages) {
        return passages.stream().map(Passage::text).collect(Collectors.joining("\n"));
    }
}
