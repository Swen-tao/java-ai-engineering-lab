package com.swentao.lab.w03;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** 对照入库时建立的事实索引，逐项核验回答中的结构化断言。所有偏移均为 UTF-16 下标。 */
public final class CitationGrader {
    private static final Pattern DECIMAL = Pattern.compile("[+-]?[0-9]+(?:\\.[0-9]+)?");

    /** 判决按缺证、版本、原文、事实归属、值依次检查，返回首个失败原因。 */
    public enum Verdict {
        /** 引用与事实和值全部对应。 */ GROUNDED_PASS,
        /** 缺少断言、引用，或引用没有支持该事实。 */ UNGROUNDED_CLAIM,
        /** 引用的块已移除，或修订号与快照不同。 */ STALE_CHUNK,
        /** 区间无效，或摘录不是此处的原文。 */ SPAN_MISMATCH,
        /** 事实有据，但回答值错误或不能精确表示到分。 */ VALUE_MISMATCH
    }

    /** 入库时确定值类型，调用方不能通过改变断言类型降低校验要求。 */
    public enum Kind {
        /** 逐字比较。 */ TEXT,
        /** 同一事实约定币种下比较十进制金额。 */ MONEY
    }

    /** @param start 值在原文中的首下标
     * @param end 值的排他末下标
     * @param kind 该事实的权威值类型 */
    public record Fact(int start, int end, Kind kind) {}

    /** @param revision 内容或事实索引更新时必须更换的版本
     * @param text 未规范化的原文
     * @param facts 事实键到值所在区间的可信索引 */
    public record Chunk(String revision, String text, Map<String, Fact> facts) {
        /** 拷贝并校验索引，入库失败不会产生可判卷的半成品。 */
        public Chunk {
            if (revision == null || revision.isBlank()) throw new IllegalArgumentException("revision");
            Objects.requireNonNull(text);
            facts = Map.copyOf(facts);
            for (var entry : facts.entrySet()) {
                Fact fact = entry.getValue();
                if (entry.getKey().isBlank() || fact.kind() == null || !validSpan(text, fact.start(), fact.end())) {
                    throw new IllegalArgumentException("fact index");
                }
                if (fact.kind() == Kind.MONEY && money(text.substring(fact.start(), fact.end())) == null) {
                    throw new IllegalArgumentException("source money");
                }
            }
        }
    }

    /** @param chunkId 请求引用的块标识
     * @param revision 请求引用的修订号
     * @param start 引用首下标
     * @param end 引用排他末下标
     * @param quote 声称取自该位置的完整原文 */
    public record Citation(String chunkId, String revision, int start, int end, String quote) {}

    /** @param factKey 本断言所回答的事实
     * @param value 回答声称的值，金额采用普通十进制
     * @param citation 该项回答提供的依据，可缺失 */
    public record Claim(String factKey, String value, Citation citation) {}

    private final Map<String, Chunk> chunks;

    /** 接收由资料所有方提供的当前快照，块标识在快照内唯一。 */
    public CitationGrader(Map<String, Chunk> chunks) {
        this.chunks = Map.copyOf(chunks);
        if (this.chunks.keySet().stream().anyMatch(String::isBlank)) throw new IllegalArgumentException("chunk id");
    }

    /** 只查此断言指定的块和区间，从该原文取权威值。 */
    public Verdict grade(Claim claim) {
        if (claim == null || claim.factKey() == null || claim.factKey().isBlank()
                || claim.value() == null || claim.value().isBlank() || claim.citation() == null) {
            return Verdict.UNGROUNDED_CLAIM;
        }
        Citation cite = claim.citation();
        if (cite.chunkId() == null || cite.chunkId().isBlank() || cite.revision() == null
                || cite.revision().isBlank() || cite.quote() == null) return Verdict.UNGROUNDED_CLAIM;

        Chunk chunk = chunks.get(cite.chunkId());
        if (chunk == null || !chunk.revision().equals(cite.revision())) return Verdict.STALE_CHUNK;
        if (!validSpan(chunk.text(), cite.start(), cite.end())) return Verdict.SPAN_MISMATCH;
        String excerpt = chunk.text().substring(cite.start(), cite.end());
        if (!excerpt.equals(cite.quote())) return Verdict.SPAN_MISMATCH;

        Fact fact = chunk.facts().get(claim.factKey());
        if (fact == null || fact.start() < cite.start() || fact.end() > cite.end()) {
            return Verdict.UNGROUNDED_CLAIM;
        }
        // 引用可以带上下文；判值只能读被问事实自身的原文，不能从同句其他数字推断。
        String source = chunk.text().substring(fact.start(), fact.end());
        boolean matches = fact.kind() == Kind.MONEY
                ? money(source).equals(money(claim.value())) : source.equals(claim.value());
        return matches ? Verdict.GROUNDED_PASS : Verdict.VALUE_MISMATCH;
    }

    /** 区间必须非空且完整覆盖 Unicode 字符。 */
    private static boolean validSpan(String text, int start, int end) {
        return start >= 0 && start < end && end <= text.length()
                && !splitsPair(text, start) && !splitsPair(text, end);
    }

    /** 判断边界是否位于代理对的两个 UTF-16 单元之间。 */
    private static boolean splitsPair(String text, int offset) {
        return offset > 0 && offset < text.length()
                && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset));
    }

    /** 统一到两位小数，非十进制及有分以下非零尾数的金额均缺少合法值。 */
    private static BigDecimal money(String value) {
        if (!DECIMAL.matcher(value).matches()) return null;
        try {
            return new BigDecimal(value).setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException subCent) {
            return null;
        }
    }
}
