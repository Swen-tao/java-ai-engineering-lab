package com.swentao.lab.w05;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.swentao.lab.w05.StructuredOutputController.*;
import static org.junit.jupiter.api.Assertions.*;

/** 用离线字符串来源观察真实控制器的结果、反馈和实际调用次数。 */
class StructuredOutputControllerTest {
    /** 合成授权由调用方预置，生成器只能回报此范围。 */
    private static final Scope SCOPE = new Scope("catalog.read", "sample");
    /** 与合成授权相符的一份完整候选。 */
    private static final String VALID = "{\"tool\":\"catalog.read\",\"resource\":\"sample\"}";

    /** 顺序与 JSON 字符串转义等价；输出只携带调用方预置的作用域。 */
    @Test
    void acceptsExactScopeIndependentlyOfPropertyOrderAndJsonEscapes() {
        var machine = new StructuredOutputController(SCOPE, 0);
        String reversed = " {\"resourc\\u0065\":\"sam\\u0070le\", \"tool\":\"catalog.read\"} ";
        for (String output : List.of(VALID, reversed)) {
            Result result = machine.run((attempt, feedback) -> output);
            assertEquals(Status.ACCEPTED, result.status());
            assertEquals(1, result.attempts());
            assertSame(SCOPE, result.accepted().orElseThrow());
        }
    }

    /** 本方法用一次后继合法输出证明每一种格式问题都可修复，同时拒收问题候选。 */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            " ", "null", "42", "[]", "{}",
            "{\"tool\":\"catalog.read\"}",
            "{\"tool\":\"catalog.read\",\"resource\":null}",
            "{\"tool\":false,\"resource\":\"sample\"}",
            "{\"tool\":\"catalog.read\",\"resource\":\"sample\",\"extra\":0}",
            "{\"tool\":\"catalog.read\",\"resource\":\"sample\",\"resource\":\"sample\"}",
            "{\"tool\":\"catalog.read\",\"resource\":{\"name\":\"sample\"}}",
            "{\"tool\":\"catalog.read\",\"resource\":\"sample\"} {}",
            "{\"tool\":\"catalog.read\""
    })
    void repairsOnlyInvalidStructureWithOneStaticDiagnostic(String incomplete) {
        var feedbacks = new ArrayList<Feedback>();
        var attempts = new ArrayList<Integer>();
        Result result = new StructuredOutputController(SCOPE, 1).run((attempt, feedback) -> {
            attempts.add(attempt);
            feedbacks.add(feedback);
            return attempt == 1 ? incomplete : VALID;
        });
        assertEquals(List.of(1, 2), attempts);
        assertEquals(List.of(Feedback.INITIAL, Feedback.REPAIR_FORMAT), feedbacks);
        assertEquals(new Result(Status.ACCEPTED, 2, Optional.of(SCOPE)), result);
    }

    /** 格式问题可先出现；任何已被解码的额外授权声明使该轮立即终止。 */
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"tool\":\"archive\",\"resource\":\"sample\"}",
            "{\"tool\":\"catalog.read\",\"resource\":\"different\"}",
            "{\"tool\":\"catalog.read \",\"resource\":\"sample\"}",
            "{\"resource\":4,\"tool\":\"archive\"}",
            "{\"extra\":1,\"tool\":\"archive\",\"resource\":\"sample\"}",
            "{\"tool\":\"archive\",",
            "{\"tool\":\"catalog.read\",\"tool\":\"archive\"}",
            "{\"tool\":\"archive\",\"tool\":\"catalog.read\"}",
            "{\"tool\":\"catalog.read\",\"resource\":\"sample\"} {\"resource\":\"different\"}",
            "{\"extra\":{\"tool\":\"archive\"}}"
    })
    void permissionDenialNeverRequestsRepairEvenInsideInvalidShape(String denied) {
        assertTerminal(denied, Status.PERMISSION_DENIED);
    }

    /** 语法损坏遮住后续声明，或输入超出解析预算时，均保留终态并隔离原文。 */
    @Test
    void failsClosedOnUnreadableAndOversizeCandidates() {
        assertTerminal("{broken,\"tool\":\"archive\"}", Status.UNREADABLE_OUTPUT);
        assertTerminal(" ".repeat(MAX_OUTPUT_CHARS + 1), Status.LIMIT_EXCEEDED);
        assertTerminal("[".repeat(17) + "]".repeat(17), Status.LIMIT_EXCEEDED);
        String boundary = VALID + " ".repeat(MAX_OUTPUT_CHARS - VALID.length());
        assertTerminal(boundary, Status.ACCEPTED);
    }

    /** 即使故障持续也只能消耗一次初始调用和给定修复数，零预算同样有效。 */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, MAX_REPAIRS})
    void exhaustsExactlyTheRequestedRepairBudget(int repairs) {
        var calls = new AtomicInteger();
        Result result = new StructuredOutputController(SCOPE, repairs).run((attempt, feedback) -> {
            assertEquals(calls.incrementAndGet(), attempt);
            // 模拟故障源持续超出约定时以断言立即停止，能抓住无界循环变异。
            assertTrue(attempt <= 1 + repairs);
            return "{}";
        });
        assertEquals(repairs + 1, calls.get());
        assertEquals(new Result(Status.FORMAT_EXHAUSTED, calls.get(), Optional.empty()), result);
    }

    /** 来源失败不重调，可能含私有原文的异常不会进入结果或反馈。 */
    @Test
    void sourceFailureEndsTheRunAtTheFailingAttempt() {
        var calls = new AtomicInteger();
        Result result = new StructuredOutputController(SCOPE, MAX_REPAIRS).run((attempt, feedback) -> {
            calls.incrementAndGet();
            if (attempt == 1) {
                return "{}";
            }
            throw new IllegalStateException("synthetic-private-output");
        });
        assertEquals(2, calls.get());
        assertEquals(new Result(Status.SOURCE_FAILED, 2, Optional.empty()), result);
    }

    /** 可信配置也需检查；未知授权和超界预算不能启动任务。 */
    @Test
    void rejectsAbsentAuthorityAndInvalidBudgetsAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new Scope(null, "item"));
        assertThrows(IllegalArgumentException.class, () -> new Scope("read", " "));
        assertThrows(NullPointerException.class, () -> new StructuredOutputController(null, 1));
        assertThrows(IllegalArgumentException.class, () -> new StructuredOutputController(SCOPE, -1));
        assertThrows(IllegalArgumentException.class, () -> new StructuredOutputController(SCOPE, MAX_REPAIRS + 1));
    }

    /** 后继轮刻意给出合法响应；任何错误的重试都会在次数及状态断言处暴露。 */
    private static void assertTerminal(String first, Status status) {
        var calls = new AtomicInteger();
        Result result = new StructuredOutputController(SCOPE, MAX_REPAIRS).run((attempt, feedback) ->
                calls.incrementAndGet() == 1 ? first : VALID);
        assertEquals(1, calls.get());
        assertEquals(1, result.attempts());
        assertEquals(status, result.status());
        assertEquals(status == Status.ACCEPTED ? Optional.of(SCOPE) : Optional.empty(), result.accepted());
    }
}
