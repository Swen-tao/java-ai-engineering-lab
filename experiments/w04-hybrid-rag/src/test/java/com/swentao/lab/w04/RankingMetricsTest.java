package com.swentao.lab.w04;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 以独立分数、等级交换和三十余位十进制预言值检查评测口径。 */
class RankingMetricsTest {
    /** 与 DECIMAL128 输出比较数值，忽略表示同一数值的末尾零。 */
    private static void decimal(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> "实际为 " + actual);
    }

    @Test
    void recallUsesAllRelevantJudgmentsAndHonorsCutoff() {
        var truth = Map.of("a", 3, "b", 1, "c", 1, "d", 0);
        var ranking = List.of("x", "a", "d", "b");
        decimal("0.3333333333333333333333333333333333", RankingMetrics.recallAtK(ranking, truth, 3));
        decimal("0.6666666666666666666666666666666667", RankingMetrics.recallAtK(ranking, truth, 8));
        decimal("0", RankingMetrics.recallAtK(ranking, truth, 0));
    }

    @Test
    void mrrUsesFirstPositiveRankAndCountsMissesInMacroMean() {
        var truth = Map.of("a", 1, "b", 2, "c", 0);
        var third = RankingMetrics.reciprocalRank(List.of("x", "c", "b", "a"), truth);
        var first = RankingMetrics.reciprocalRank(List.of("a", "b"), truth);
        var miss = RankingMetrics.reciprocalRank(List.of("c"), truth);
        decimal("0.3333333333333333333333333333333333", third);
        decimal("0.4444444444444444444444444444444444", RankingMetrics.mean(List.of(third, first, miss)));
    }

    @Test
    void exactMrrRoundsOnlyOnceAfterAddingAllReciprocals() {
        var sixth = new RankingMetrics.JudgedRanking(List.of("a", "b", "c", "d", "e", "f"), Map.of("f", 2));
        var fourth = new RankingMetrics.JudgedRanking(List.of("a", "b", "c", "d"), Map.of("d", 1));
        // (7/6 + 1/4)/8 = 17/96；逐条舍入 1/6 再求和会使最后一位变为 4。
        decimal("0.1770833333333333333333333333333333",
                RankingMetrics.meanReciprocalRank(List.of(sixth, sixth, sixth, sixth, sixth, sixth, sixth, fourth)));
    }

    @Test
    void mrrSnapshotsQueriesIncludesMissesAndRejectsEmptyEvaluation() {
        var ids = new java.util.ArrayList<>(List.of("a", "b"));
        var labels = new java.util.HashMap<>(Map.of("b", 3));
        var hit = new RankingMetrics.JudgedRanking(ids, labels);
        ids.clear();
        labels.clear();
        var miss = new RankingMetrics.JudgedRanking(List.of("x"), Map.of());
        decimal("0.25", RankingMetrics.meanReciprocalRank(List.of(miss, hit)));
        decimal("0", RankingMetrics.meanReciprocalRank(List.of(miss)));
        assertThrows(IllegalArgumentException.class, () -> RankingMetrics.meanReciprocalRank(List.of()));
        assertThrows(IllegalArgumentException.class, () -> new RankingMetrics.JudgedRanking(List.of("x", "x"), Map.of()));
    }

    @Test
    void ndcgUsesGradedExponentialGainAndHighPrecisionLogDiscount() {
        var truth = Map.of("high", 3, "medium", 2, "low", 1);
        // K=2，(3 + 7/log2(3)) / (7 + 3/log2(3))，十进制 70 位独立求值后舍入。
        decimal("0.8339912323981488138183623096345299",
                RankingMetrics.ndcgAtK(List.of("medium", "high", "low"), truth, 2));
        decimal("1", RankingMetrics.ndcgAtK(List.of("high", "medium", "low"), truth, 3));
    }

    @Test
    void idealIncludesUnretrievedDocumentsAndHandlesRankOffsets() {
        var truth = Map.of("x", 2, "y", 2);
        decimal("0", RankingMetrics.ndcgAtK(List.of("unjudged", "x"), truth, 1));
        decimal("0.5", RankingMetrics.ndcgAtK(List.of("n1", "n2", "x"), Map.of("x", 2), 3));
        // 理想排序含两个等级相同的标签，单条结果得分为 1/(1+1/log2(3))。
        decimal("0.6131471927654584131297538615321791", RankingMetrics.ndcgAtK(List.of("x"), truth, 5));
        decimal("0.6309297535714574370995271143427609",
                RankingMetrics.ndcgAtK(List.of("n", "x"), Map.of("x", 1), 16));
    }

    @Test
    void emptyRankingsAndNoRelevantDocumentsScoreZero() {
        decimal("0", RankingMetrics.reciprocalRank(List.of(), Map.of("a", 1)));
        decimal("0", RankingMetrics.recallAtK(List.of("a"), Map.of("a", 0), 10));
        decimal("0", RankingMetrics.ndcgAtK(List.of("a"), Map.of(), 3));
        decimal("0", RankingMetrics.ndcgAtK(List.of(), Map.of("a", 2), 3));
        decimal("0", RankingMetrics.ndcgAtK(List.of("a"), Map.of("a", 2), 0));
    }

    @Test
    void discountsIncludeLongerRankingsAndGainsAvoidIntegerOverflow() {
        var misses = new java.util.ArrayList<String>();
        for (int i = 1; i < 15; i++) {
            misses.add("miss-" + i);
        }
        misses.add("relevant"); // rank 15: log2(16) = 4
        decimal("0.25", RankingMetrics.ndcgAtK(misses, Map.of("relevant", 80), 15));
        // 极大且相邻的等级约为二倍收益，分母为理想榜首收益。
        decimal("0.5", RankingMetrics.ndcgAtK(List.of("second"),
                Map.of("best", Integer.MAX_VALUE, "second", Integer.MAX_VALUE - 1), 1));
        var tiny = RankingMetrics.ndcgAtK(List.of("second"), Map.of("best", Integer.MAX_VALUE, "second", 1), 1);
        assertTrue(tiny.signum() > 0);
        decimal("0.5", RankingMetrics.mean(List.of(tiny, BigDecimal.ONE)));
    }

    @Test
    void rejectsMalformedRankingEvenWhenFaultFallsBelowTheCutoff() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> RankingMetrics.ndcgAtK(List.of("a", "a"), Map.of(), 1)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> RankingMetrics.reciprocalRank(List.of("a", " "), Map.of("a", 1))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> RankingMetrics.recallAtK(List.of("a"), Map.of("b", -1), 1)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> RankingMetrics.ndcgAtK(Arrays.asList("a", null), Map.of("a", 1), 1)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> RankingMetrics.recallAtK(List.of(), Map.of(), -1)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> RankingMetrics.ndcgAtK(List.of(), Map.of(" ", 1), 1)),
                () -> assertThrows(IllegalArgumentException.class, () -> RankingMetrics.mean(List.of())));
    }
}
