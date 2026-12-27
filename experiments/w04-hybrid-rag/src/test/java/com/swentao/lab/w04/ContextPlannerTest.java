package com.swentao.lab.w04;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 用独立的摆放顺序和逐预算文本核验上下文，所有段落均为合成数据。 */
class ContextPlannerTest {
    @Test
    void rejectsPassagesWithoutIdentityOrText() {
        assertThrows(IllegalArgumentException.class, () -> new ContextPlanner.Passage(" ", "x", false));
        assertThrows(IllegalArgumentException.class, () -> new ContextPlanner.Passage("x", null, false));
        assertThrows(IllegalArgumentException.class, () -> new ContextPlanner.Passage("x", "", true));
        assertEquals(" ", ContextPlanner.render(List.of(new ContextPlanner.Passage("x", " ", false))));
    }

    /** 故意使用同分，让调用方给出的先后次序成为唯一名次依据。 */
    private static List<SearchHit> ranked(String... ids) {
        return java.util.Arrays.stream(ids).map(id -> new SearchHit(id, 1.0)).toList();
    }

    @Test
    void placesStrongestAtBothEndsForOddAndEvenCounts() {
        var planner = new ContextPlanner(List.of(new Document("b", "甲"), new Document("e", "乙"),
                new Document("d", "丙"), new Document("a", "丁"), new Document("c", "戊")));
        var hits = new ArrayList<>(ranked("e", "d", "c", "b", "a"));
        assertEquals("乙\n戊\n丁\n甲\n丙", ContextPlanner.render(planner.plan(hits, 9)));
        assertEquals("乙\n戊\n甲\n丙", ContextPlanner.render(planner.plan(hits.subList(0, 4), 7)));
        assertEquals(ranked("e", "d", "c", "b", "a"), hits);
    }

    @Test
    void budgetsInRelevanceOrderBeforeEdgePlacement() {
        var planner = new ContextPlanner(List.of(new Document("x", "top"), new Document("y", "next"),
                new Document("z", "第三"), new Document("w", "末")));
        var context = planner.plan(ranked("x", "y", "z", "w"), 10);
        assertEquals(List.of(new ContextPlanner.Passage("x", "top", false),
                new ContextPlanner.Passage("z", "第", true),
                new ContextPlanner.Passage("y", "next", false)), context);
        assertEquals("top\n第\nnext", ContextPlanner.render(context));
        assertThrows(UnsupportedOperationException.class, context::clear);
    }

    @Test
    void chargesLineFeedAndCutsOnlyOnUnicodeCodePointBoundaries() {
        var planner = new ContextPlanner(List.of(new Document("left", "𠀀猫"), new Document("right", "🍵九")));
        var hits = ranked("left", "right");
        var oracle = List.of("", "𠀀", "𠀀猫", "𠀀猫", "𠀀猫\n🍵", "𠀀猫\n🍵九");
        for (int budget = 0; budget < oracle.size(); budget++) {
            var passages = planner.plan(hits, budget);
            assertEquals(oracle.get(budget), ContextPlanner.render(passages), "码点上限 " + budget);
            assertEquals(budget == 1 || budget == 4,
                    passages.stream().anyMatch(ContextPlanner.Passage::truncated), "截短标记 " + budget);
        }
        assertEquals(oracle.get(5), ContextPlanner.render(planner.plan(hits, Integer.MAX_VALUE)));
        assertTrue(planner.plan(List.of(), 3).isEmpty());
    }

    @Test
    void skipsEmptyDocumentsAndPreservesWhitespaceFromSources() {
        var planner = new ContextPlanner(List.of(new Document("empty", ""), new Document("lines", "甲\n乙"),
                new Document("space", " ")));
        var hits = ranked("empty", "lines", "space");
        assertEquals(List.of(new ContextPlanner.Passage("lines", "甲\n乙", false)),
                planner.plan(hits, 4));
        assertEquals("甲\n乙\n ", ContextPlanner.render(planner.plan(hits, 5)));
        assertTrue(planner.plan(ranked("empty"), 3).isEmpty());
    }

    @Test
    void rejectsAmbiguousOrUnknownSourcesEvenAfterBudgetIsExhausted() {
        var doc = new Document("k", "文字");
        assertThrows(IllegalArgumentException.class, () -> new ContextPlanner(List.of(doc, doc)));
        var corpus = new ArrayList<>(List.of(doc));
        var planner = new ContextPlanner(corpus);
        corpus.clear();
        assertEquals("文", ContextPlanner.render(planner.plan(ranked("k"), 1)));
        assertThrows(IllegalArgumentException.class, () -> planner.plan(ranked("k"), -1));
        assertThrows(IllegalArgumentException.class, () -> planner.plan(ranked("k", "k"), 1));
        assertThrows(IllegalArgumentException.class, () -> planner.plan(ranked("unknown"), 0));
    }
}
