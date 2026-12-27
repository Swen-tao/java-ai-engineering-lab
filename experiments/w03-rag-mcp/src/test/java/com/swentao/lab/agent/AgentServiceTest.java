package com.swentao.lab.agent;

import com.swentao.lab.tool.OrderLookupTool;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.support.ToolCallbacks;

import static org.junit.jupiter.api.Assertions.*;

/** Only the remote model is scripted; Spring AI schema, callback, manager and service are real. */
class AgentServiceTest {
    private static final String QUESTION = "请查询订单 A1001 当前状态，并用中文向用户解释。";
    private static final String ANSWER = "订单 A1001 当前状态为 SHIPPED（已发货）。";

    @Test
    void executesTheRequestedToolAndReturnsItsResultToTheNextModelRequest() {
        var requests = new ArrayList<Prompt>();
        var model = scripted(requests, call("call-1", "lookupOrder", "{\"orderId\":\"A1001\"}"), answer(ANSWER));
        var result = service(model).ask(QUESTION);
        assertTrue(result.success(), result.errorType());
        assertEquals(ANSWER, result.answer());
        assertEquals(2, result.modelCalls());
        assertEquals(1, result.toolCalls());
        assertNotEquals("pending", result.traceId());
        var history = requests.get(1).getInstructions();
        assertEquals(4, history.size());
        var toolMessage = assertInstanceOf(ToolResponseMessage.class, history.get(3));
        assertEquals("call-1", toolMessage.getResponses().get(0).id());
        assertTrue(toolMessage.getResponses().get(0).responseData().contains("SHIPPED"));
        assertTrue(result.steps().get(1).request().get(3).toolResults().get(0).result().contains("已发货"));
    }

    @Test
    void rejectsEvenACorrectLookingAnswerWhenTheModelSkippedTheTool() {
        var result = service(scripted(new ArrayList<>(), answer(ANSWER))).ask(QUESTION);
        assertFalse(result.success());
        assertEquals("TOOL_NOT_USED", result.errorType());
        assertNull(result.answer());
    }

    @Test
    void rejectsFactsThatWereNotReturnedByTheTool() {
        var result = service(scripted(new ArrayList<>(),
                call("c1", "lookupOrder", "{\"orderId\":\"A1001\"}"),
                answer(ANSWER + "预计明天送达，快递单号 SF123456。"))).ask(QUESTION);
        assertEquals("ANSWER_NOT_GROUNDED", result.errorType());
        assertFalse(result.success());
        assertNull(result.answer());
    }

    @Test
    void toolFailureStopsTheLoopAndCannotBecomeASuccess() {
        var result = service(scripted(new ArrayList<>(),
                call("c1", "lookupOrder", "{\"orderId\":\"A9999\"}"), answer(ANSWER))).ask(QUESTION);
        assertFalse(result.success());
        assertEquals("TOOL_ERROR", result.errorType());
        assertEquals(1, result.modelCalls());
        assertEquals(1, result.toolCalls());
        assertNull(result.answer());
    }

    @Test
    void rejectsUnregisteredToolsBeforeExecution() {
        var result = service(scripted(new ArrayList<>(), call("c1", "deleteOrder", "{}"))).ask(QUESTION);
        assertEquals("TOOL_NOT_ALLOWED", result.errorType());
        assertEquals(0, result.toolCalls());
    }

    @Test
    void rejectsMalformedMissingExtraAndWrongTypeToolArguments() {
        for (String args : List.of("{", "{}", "{\"orderId\":17}",
                "{\"orderId\":\"A1001\",\"extra\":true}", "null",
                "{\"orderId\":\"A9999\",\"orderId\":\"A1001\"}")) {
            var result = service(scripted(new ArrayList<>(), call("c1", "lookupOrder", args))).ask(QUESTION);
            assertEquals("INVALID_TOOL_ARGUMENTS", result.errorType(), args);
            assertEquals(0, result.toolCalls(), args);
        }
    }

    @Test
    void stopsAtThreeModelCallsWithoutExecutingAnUnreportableThirdTool() {
        AtomicInteger requested = new AtomicInteger();
        ChatModel model = prompt -> call("loop-" + requested.incrementAndGet(), "lookupOrder", "{\"orderId\":\"A1001\"}");
        var result = service(model).ask(QUESTION);
        assertEquals("MODEL_CALL_LIMIT", result.errorType());
        assertEquals(3, requested.get());
        assertEquals(3, result.modelCalls());
        assertEquals(2, result.toolCalls());
    }

    @Test
    void rejectsMultipleToolCallsInOneTurn() {
        var message = AssistantMessage.builder().content("").toolCalls(List.of(
                new AssistantMessage.ToolCall("a", "function", "lookupOrder", "{\"orderId\":\"A1001\"}"),
                new AssistantMessage.ToolCall("b", "function", "lookupOrder", "{\"orderId\":\"A1001\"}"))).build();
        var result = service(scripted(new ArrayList<>(), new ChatResponse(List.of(new Generation(message))))).ask(QUESTION);
        assertEquals("TOOL_BATCH_LIMIT", result.errorType());
        assertEquals(0, result.toolCalls());
    }

    @Test
    void recordsFailedModelAttemptWithoutReturningRawExceptionOrKey() {
        ChatModel model = prompt -> { throw new IllegalStateException("Authorization: Bearer sk-test-DO-NOT-LOG"); };
        var result = service(model).ask(QUESTION);
        assertEquals("MODEL_ERROR", result.errorType());
        assertEquals(1, result.modelCalls());
        assertEquals(1, result.steps().size());
        assertFalse(result.toString().contains("sk-test"));
        assertNull(result.tokens().total());
    }

    @Test
    void missingUsageRemainsUnknownRatherThanZero() {
        var result = service(scripted(new ArrayList<>(),
                call("c1", "lookupOrder", "{\"orderId\":\"A1001\"}"), answer(ANSWER))).ask(QUESTION);
        assertTrue(result.success());
        assertNull(result.tokens().input());
        assertNull(result.tokens().output());
        assertNull(result.tokens().total());
    }

    @Test
    void aggregatesUsageAcrossBothResponsesUsingExplicitSyntheticFixtures() {
        var first = withUsage(call("c1", "lookupOrder", "{\"orderId\":\"A1001\"}"), 12, 5, 17);
        var second = withUsage(answer(ANSWER), 31, 7, 38);
        var result = service(scripted(new ArrayList<>(), first, second)).ask(QUESTION);
        assertEquals(43, result.tokens().input());
        assertEquals(12, result.tokens().output());
        assertEquals(55, result.tokens().total());
    }

    @Test
    void emptyModelResponseIsAnError() {
        var result = service(scripted(new ArrayList<>(), new ChatResponse(List.of()))).ask(QUESTION);
        assertEquals("EMPTY_MODEL_RESPONSE", result.errorType());
        assertFalse(result.success());
    }

    @Test
    void nullGenerationOutputRetainsTheFailedAttemptAndEvidence() {
        var response = new ChatResponse(List.of(new Generation(null)));
        var result = service(scripted(new ArrayList<>(), response)).ask(QUESTION);
        assertEquals("EMPTY_MODEL_RESPONSE", result.errorType());
        assertFalse(result.success());
        assertEquals(1, result.modelCalls());
        assertEquals(1, result.steps().size());
        assertNull(result.steps().get(0).response());
    }

    @Test
    void missingQuestionFailsBeforeAnyModelRequest() {
        ChatModel neverCall = prompt -> { fail("Model must not be called"); return null; };
        for (String question : new String[]{null, "", " "}) {
            var result = service(neverCall).ask(question);
            assertEquals("INVALID_QUESTION", result.errorType());
            assertEquals(0, result.modelCalls());
        }
    }

    private AgentService service(ChatModel model) {
        var options = ToolCallingChatOptions.builder()
                .model("scripted-offline")
                .toolCallbacks(ToolCallbacks.from(new OrderLookupTool())).build();
        return new AgentService(model, options);
    }

    private static ChatModel scripted(List<Prompt> requests, ChatResponse... responses) {
        return prompt -> {
            int index = requests.size();
            requests.add(prompt);
            if (index >= responses.length) { fail("Unexpected extra model request"); }
            return responses[index];
        };
    }

    private static ChatResponse call(String id, String name, String arguments) {
        return response(AssistantMessage.builder().content("").toolCalls(List.of(
                new AssistantMessage.ToolCall(id, "function", name, arguments))).build());
    }

    private static ChatResponse answer(String text) {
        return response(AssistantMessage.builder().content(text).build());
    }

    private static ChatResponse response(AssistantMessage message) {
        return new ChatResponse(List.of(new Generation(message)),
                ChatResponseMetadata.builder().model("scripted-offline").usage(new EmptyUsage()).build());
    }

    private static ChatResponse withUsage(ChatResponse response, int input, int output, int total) {
        return new ChatResponse(response.getResults(), ChatResponseMetadata.builder()
                .model("scripted-offline").usage(new DefaultUsage(input, output, total)).build());
    }
}
