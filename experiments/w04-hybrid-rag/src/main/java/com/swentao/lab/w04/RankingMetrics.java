package com.swentao.lab.w04;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 单查询排序评测与等权宏平均。标注键为文档编号，整数等级大于零代表相关；
 * 未标注的候选按零级计分，排名从一开始。每个指标返回 DECIMAL128 精度。
 * 空榜或无相关标注时该查询贡献零分；负 K、非法标注及重复上榜均拒绝。
 */
public final class RankingMetrics {
    /** 连续折扣和指数运算采用 60 位，最终输出统一舍入到 34 位。 */
    private static final MathContext WORK = new MathContext(60, RoundingMode.HALF_EVEN);
    private static final MathContext OUTPUT = MathContext.DECIMAL128;
    private static final BigDecimal TWO = BigDecimal.valueOf(2);
    /** atanh 级数在 |z|≤1/3 内求和；余项小于末项的 1/8。 */
    private static final BigDecimal SERIES_THRESHOLD = BigDecimal.ONE.scaleByPowerOfTen(-60);
    private static final BigDecimal LN_TWO = logFromRatio(BigDecimal.ONE.divide(BigDecimal.valueOf(3), WORK));

    private RankingMetrics() {}

    /**
     * 一条查询的不可变评测输入。
     * @param ranked 整份召回榜，文档标识唯一，顺序即名次
     * @param qrels 本条查询独有的文档相关性等级
     */
    public record JudgedRanking(List<String> ranked, Map<String, Integer> qrels) {
        public JudgedRanking {
            ranked = List.copyOf(ranked);
            qrels = Map.copyOf(qrels);
            validate(ranked, qrels, ranked.size());
        }
    }

    /** 前 K 条命中的不同相关文档数，除以所有正等级标注文档数，K 可为零。 */
    public static BigDecimal recallAtK(List<String> ranked, Map<String, Integer> qrels, int k) {
        validate(ranked, qrels, k);
        long totalRelevant = qrels.values().stream().filter(grade -> grade > 0).count();
        if (totalRelevant == 0) {
            return BigDecimal.ZERO;
        }
        long hits = ranked.stream().limit(k).filter(id -> qrels.getOrDefault(id, 0) > 0).count();
        return BigDecimal.valueOf(hits).divide(BigDecimal.valueOf(totalRelevant), OUTPUT);
    }

    /** 整榜首次命中的名次倒数，作为单查询分数单独舍入。 */
    public static BigDecimal reciprocalRank(List<String> ranked, Map<String, Integer> qrels) {
        validate(ranked, qrels, ranked.size());
        int rank = firstRelevantRank(ranked, qrels);
        return rank == 0 ? BigDecimal.ZERO : BigDecimal.ONE.divide(BigDecimal.valueOf(rank), OUTPUT);
    }

    /** 先统计每个首次命中名次的次数，再按最小公倍数通分；除以全部查询数时仅舍入一次。 */
    public static BigDecimal meanReciprocalRank(List<JudgedRanking> queries) {
        if (queries.isEmpty()) {
            throw new IllegalArgumentException("MRR 至少需要一条查询");
        }
        var frequencies = new HashMap<Integer, Integer>();
        for (var query : queries) {
            int rank = firstRelevantRank(query.ranked(), query.qrels());
            if (rank > 0) {
                frequencies.merge(rank, 1, Integer::sum);
            }
        }
        BigInteger numerator = BigInteger.ZERO;
        BigInteger denominator = BigInteger.ONE;
        for (var entry : frequencies.entrySet()) {
            var rank = BigInteger.valueOf(entry.getKey());
            var gcd = denominator.gcd(rank);
            var factor = rank.divide(gcd);
            // 已有分数和次数/rank 的共同分母为 denominator × rank/gcd。
            numerator = numerator.multiply(factor)
                    .add(denominator.divide(gcd).multiply(BigInteger.valueOf(entry.getValue())));
            denominator = denominator.multiply(factor);
        }
        var divisor = denominator.multiply(BigInteger.valueOf(queries.size()));
        return new BigDecimal(numerator).divide(new BigDecimal(divisor), OUTPUT);
    }

    /** 输入已校验；返回从一开始的首个正等级名次，零表示整榜未命中。 */
    private static int firstRelevantRank(List<String> ranked, Map<String, Integer> qrels) {
        int rank = 0;
        for (String id : ranked) {
            rank++;
            if (qrels.getOrDefault(id, 0) > 0) {
                return rank;
            }
        }
        return 0;
    }

    /**
     * NDCG@K 的每一项为 (2^grade−1)/log2(rank+1)。分母按所有正等级标注降序取前 K 条，
     * 即使某个相关文档没有召回，也计入理想榜单。
     */
    public static BigDecimal ndcgAtK(List<String> ranked, Map<String, Integer> qrels, int k) {
        validate(ranked, qrels, k);
        var ideal = qrels.values().stream().filter(grade -> grade > 0).sorted(Comparator.reverseOrder())
                .limit(k).toList();
        if (ideal.isEmpty()) {
            return BigDecimal.ZERO;
        }
        // 顺序遍历候选也支持链表；空缺的位置按零收益处理。
        var candidates = ranked.iterator();
        BigDecimal actual = BigDecimal.ZERO;
        BigDecimal best = BigDecimal.ZERO;
        int ranks = Math.max(Math.min(k, ranked.size()), ideal.size());
        for (int index = 0; index < ranks; index++) {
            int retrievedGrade = candidates.hasNext() ? qrels.getOrDefault(candidates.next(), 0) : 0;
            int idealGrade = index < ideal.size() ? ideal.get(index) : 0;
            if (retrievedGrade > 0 || idealGrade > 0) {
                BigDecimal logarithm = log2(index + 2L);
                actual = actual.add(gain(retrievedGrade).divide(logarithm, WORK), WORK);
                best = best.add(gain(idealGrade).divide(logarithm, WORK), WORK);
            }
        }
        return actual.signum() == 0 ? BigDecimal.ZERO : actual.divide(best, OUTPUT);
    }

    /** 等权平均每条查询的得分，保留未命中的零分。空查询集没有宏平均值。 */
    public static BigDecimal mean(List<BigDecimal> scores) {
        if (scores.isEmpty()) {
            throw new IllegalArgumentException("宏平均至少需要一条查询");
        }
        // 极大等级差可产生数亿位负指数；按工作精度累加，避免为相距甚远的尾数分配巨量空间。
        BigDecimal total = scores.stream().reduce(BigDecimal.ZERO, (sum, score) -> sum.add(score, WORK));
        return total.divide(BigDecimal.valueOf(scores.size()), OUTPUT);
    }

    /** 验证整个榜单，防止截断或首次命中掩盖重复文档、空编号和无效标注。 */
    private static void validate(List<String> ranked, Map<String, Integer> qrels, int k) {
        Objects.requireNonNull(ranked, "排序列表不能为空");
        Objects.requireNonNull(qrels, "相关性标注不能为空");
        if (k < 0) {
            throw new IllegalArgumentException("K 必须为非负整数");
        }
        var seen = new HashSet<String>();
        for (String id : ranked) {
            if (id == null || id.isBlank() || !seen.add(id)) {
                throw new IllegalArgumentException("排序中含空编号或重复文档");
            }
        }
        qrels.forEach((id, grade) -> {
            if (id == null || id.isBlank() || grade == null || grade < 0) {
                throw new IllegalArgumentException("标注必须具有有效编号与非负等级");
            }
        });
    }

    /** 十进制定精度的平方求幂；即使等级接近 int 上限也只需对数量级的运算。 */
    private static BigDecimal gain(int grade) {
        BigDecimal result = BigDecimal.ONE;
        BigDecimal factor = TWO;
        while (grade > 0) {
            if ((grade & 1) == 1) {
                result = result.multiply(factor, WORK);
            }
            grade >>>= 1;
            if (grade > 0) {
                factor = factor.multiply(factor, WORK);
            }
        }
        return result.subtract(BigDecimal.ONE, WORK);
    }

    /** 先提取二进制整数指数 e，再用 ln(n/2^e)/ln(2) 计算小数部分。 */
    private static BigDecimal log2(long n) {
        long power = Long.highestOneBit(n);
        var exponent = BigDecimal.valueOf(Long.numberOfTrailingZeros(power));
        if (n == power) {
            return exponent;
        }
        var ratio = BigDecimal.valueOf(n - power).divide(BigDecimal.valueOf(n + power), WORK);
        return exponent.add(logFromRatio(ratio).divide(LN_TWO, WORK), WORK);
    }

    /** ln(x)=2·Σ z^(2j+1)/(2j+1)，其中 z=(x−1)/(x+1)。 */
    private static BigDecimal logFromRatio(BigDecimal z) {
        BigDecimal square = z.multiply(z, WORK);
        BigDecimal power = z;
        BigDecimal sum = BigDecimal.ZERO;
        for (int denominator = 1; ; denominator += 2) {
            BigDecimal term = power.divide(BigDecimal.valueOf(denominator), WORK);
            sum = sum.add(term, WORK);
            if (term.compareTo(SERIES_THRESHOLD) <= 0) {
                return sum.multiply(TWO, WORK);
            }
            power = power.multiply(square, WORK);
        }
    }
}
