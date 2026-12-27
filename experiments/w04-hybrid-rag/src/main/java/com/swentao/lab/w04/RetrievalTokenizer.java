package com.swentao.lab.w04;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** 供索引和查询共享的离线词法规则，按 Unicode 码点处理汉字。 */
public final class RetrievalTokenizer {
    private RetrievalTokenizer() {
    }

    /** 统一全角、大小写与千分位；汉字同时索引单字与相邻双字，以匹配未分词的短语。 */
    public static List<String> tokenize(String text) {
        String normalized = Normalizer.normalize(Objects.requireNonNull(text, "text"), Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
        var terms = new ArrayList<String>();
        int numericUntil = 0;
        for (int start = 0; start < normalized.length();) {
            int cp = normalized.codePointAt(start);
            int end = start + Character.charCount(cp);
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) {
                while (end < normalized.length()
                        && Character.UnicodeScript.of(normalized.codePointAt(end)) == Character.UnicodeScript.HAN) {
                    end += Character.charCount(normalized.codePointAt(end));
                }
                addHanTerms(normalized.substring(start, end), terms);
            } else if (isIdentifierPart(cp)) {
                // 一次查看整个候选串。全数字连字符序列缓存终点，避免为每个数字重扫后缀。
                if (start >= numericUntil) {
                    end = identifierEnd(normalized, start);
                    String candidate = normalized.substring(start, end);
                    if (candidate.codePoints().anyMatch(RetrievalTokenizer::isLatin)) {
                        addExactTerm(candidate, terms);
                        start = end;
                        continue;
                    }
                    numericUntil = end;
                }
                end = amountEnd(normalized, start);
                addExactTerm(normalized.substring(start, end), terms);
            } else if ((cp == '-' || cp == '+') && hasDigit(normalized, end)) {
                end = amountEnd(normalized, end);
                addExactTerm(normalized.substring(start, end), terms);
            } else if (cp == '%' || Character.getType(cp) == Character.CURRENCY_SYMBOL) {
                terms.add(normalized.substring(start, end));
            }
            start = end;
        }
        return List.copyOf(terms);
    }

    /** 编号保留连接符；金额仅消去展示用的千分号，不改变小数位数。 */
    private static void addExactTerm(String token, List<String> terms) {
        terms.add(token.replace(",", ""));
    }

    /** 拉丁字母含重音及补充平面字符，避免依赖运行环境的默认语言。 */
    private static boolean isLatin(int cp) {
        return Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN;
    }

    /** 编号的内容字符由拉丁字母和 ASCII 十进制数字组成。 */
    private static boolean isIdentifierPart(int cp) {
        return (cp >= '0' && cp <= '9') || isLatin(cp);
    }

    /** 只接受两侧有内容字符的连字符和下划线，循环扫描不消耗递归栈。 */
    private static int identifierEnd(String text, int start) {
        int end = start;
        while (end < text.length()) {
            int cp = text.codePointAt(end);
            if (isIdentifierPart(cp)) {
                end += Character.charCount(cp);
            } else if ((cp == '-' || cp == '_') && end + 1 < text.length()
                    && isIdentifierPart(text.codePointAt(end + 1))) {
                end++;
            } else {
                break;
            }
        }
        return end;
    }

    /** 未越界且为 ASCII 数字；全角数字已在 NFKC 步骤转换。 */
    private static boolean hasDigit(String text, int index) {
        return index < text.length() && text.charAt(index) >= '0' && text.charAt(index) <= '9';
    }

    /** 从首个数字起消耗整数、完整三位分组与小数，紧贴金额的后续文字交还主循环。 */
    private static int amountEnd(String text, int start) {
        int end = start;
        while (hasDigit(text, end)) {
            end++;
        }
        while (text.length() - end >= 4 && text.charAt(end) == ',' && hasDigit(text, end + 1)
                && hasDigit(text, end + 2) && hasDigit(text, end + 3) && !hasDigit(text, end + 4)) {
            end += 4;
        }
        if (end < text.length() && text.charAt(end) == '.' && hasDigit(text, end + 1)) {
            end += 2;
            while (hasDigit(text, end)) {
                end++;
            }
        }
        return end;
    }

    /** 双字仅在同一连续汉字段内取，补充平面汉字占一个词位。 */
    private static void addHanTerms(String run, List<String> terms) {
        for (int start = 0; start < run.length();) {
            int end = run.offsetByCodePoints(start, 1);
            terms.add(run.substring(start, end));
            if (end < run.length()) {
                terms.add(run.substring(start, run.offsetByCodePoints(end, 1)));
            }
            start = end;
        }
    }
}
