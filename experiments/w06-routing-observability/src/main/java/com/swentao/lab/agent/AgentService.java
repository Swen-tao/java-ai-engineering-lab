package com.swentao.lab.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.execution.DefaultToolExecutionExceptionProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import static com.swentao.lab.agent.RunResult.*;

/** 仅服务 W01 订单查询，不是通用 Agent 框架。 */
public final class AgentService {
    private static final Logger LOG = LoggerFactory.getLogger(AgentService.class);
    private static final int MAX_MODEL_CALLS = 3;
    private static final String SYSTEM = """
            你是订单查询助手。订单事实只能来自 lookupOrder 工具，必须先调用工具，不能凭知识猜测状态。
            从用户问题中提取订单号调用工具；每次只请求一个工具，不得调用其他工具。
            取得工具结果后，用中文只输出这一句，替换大括号中的值：
            订单 {orderId} 当前状态为 {status}（{description}）。
            不添加引号、Markdown、快递单号、预计送达时间或任何其他内容。
            """;
    private final ChatModel model;
    private final ToolCallingChatOptions options;
    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();
    private final ToolCallingManager tools = ToolCallingManager.builder()
            .toolExecutionExceptionProcessor(DefaultToolExecutionExceptionProcessor.builder().alwaysThrow(true).build())
            .build();

    public AgentService(ChatModel model, ToolCallingChatOptions options) {
        this.model = Objects.requireNonNull(model);
        this.options = Objects.requireNonNull(options);
        if (options.getToolCallbacks().size() != 1
                || !"lookupOrder".equals(options.getToolCallbacks().get(0).getToolDefinition().name())) {
            throw new IllegalArgumentException("W01 requires exactly the lookupOrder tool");
        }
    }

    public RunResult ask(String question) {
        return ask(question, UUID.randomUUID());
    }

    /** CLI 可传入运行标识，让启动记录、目录、模型日志与最终证据使用同一 trace。 */
    public RunResult ask(String question, UUID runId) {
        long start = System.nanoTime();
        String traceId = Objects.requireNonNull(runId).toString();
        List<Step> steps = new ArrayList<>();
        int toolCalls = 0;
        String expectedAnswer = null;
        if (question == null || question.isBlank() || question.length() > 1000) {
            return finish(traceId, start, steps, toolCalls, null, "INVALID_QUESTION");
        }
        Prompt prompt = new Prompt(List.of(new SystemMessage(SYSTEM), new UserMessage(question)), options);
        for (int round = 1; round <= MAX_MODEL_CALLS; round++) {
            long callStart = System.nanoTime();
            LOG.info("traceId={} event=model_call round={}", traceId, round);
            ChatResponse response;
            try {
                response = model.call(prompt);
            } catch (RuntimeException ex) {
                // Provider 异常可能带请求头，保留错误码而不记录原始异常或堆栈。
                steps.add(step(round, prompt, null, callStart, "MODEL_ERROR"));
                return finish(traceId, start, steps, toolCalls, null, "MODEL_ERROR");
            }
            if (response == null || response.getResults().size() != 1 || response.getResult().getOutput() == null) {
                steps.add(step(round, prompt, response, callStart, "EMPTY_MODEL_RESPONSE"));
                return finish(traceId, start, steps, toolCalls, null, "EMPTY_MODEL_RESPONSE");
            }
            AssistantMessage assistant = response.getResult().getOutput();
            if (!assistant.hasToolCalls()) {
                String answer = assistant.getText() == null ? "" : assistant.getText().strip();
                String error = expectedAnswer == null ? "TOOL_NOT_USED"
                        : expectedAnswer.equals(answer) ? null : "ANSWER_NOT_GROUNDED";
                steps.add(step(round, prompt, response, callStart, error));
                return finish(traceId, start, steps, toolCalls, error == null ? answer : null, error);
            }
            String error = validateToolRequest(assistant, round);
            if (error != null) {
                steps.add(step(round, prompt, response, callStart, error));
                return finish(traceId, start, steps, toolCalls, null, error);
            }
            toolCalls++;
            try {
                var execution = tools.executeToolCalls(prompt, response);
                var history = execution.conversationHistory();
                var toolMessage = (ToolResponseMessage) history.get(history.size() - 1);
                var returned = toolMessage.getResponses().get(0);
                var requested = assistant.getToolCalls().get(0);
                JsonNode order = json.readTree(returned.responseData());
                String requestedOrderId = json.readTree(requested.arguments()).get("orderId").asString();
                if (!returned.id().equals(requested.id()) || !returned.name().equals("lookupOrder")
                        || !validOrderResult(order) || !order.get("orderId").asString().equals(requestedOrderId)) {
                    throw new IllegalStateException("Invalid tool result");
                }
                expectedAnswer = "订单 " + order.get("orderId").asString() + " 当前状态为 "
                        + order.get("status").asString() + "（" + order.get("description").asString() + "）。";
                steps.add(step(round, prompt, response, callStart, null));
                // history 已包含 assistant/tool 消息，不重复追加；同一完整 options 保留连接与模型设置。
                prompt = new Prompt(history, options);
            } catch (RuntimeException ex) {
                steps.add(step(round, prompt, response, callStart, "TOOL_ERROR"));
                return finish(traceId, start, steps, toolCalls, null, "TOOL_ERROR");
            }
        }
        throw new IllegalStateException("Unreachable: loop must stop at its bound");
    }

    private String validateToolRequest(AssistantMessage message, int round) {
        if (message.getToolCalls().size() != 1) { return "TOOL_BATCH_LIMIT"; }
        if (round == MAX_MODEL_CALLS) { return "MODEL_CALL_LIMIT"; }
        var call = message.getToolCalls().get(0);
        if (!"lookupOrder".equals(call.name())) { return "TOOL_NOT_ALLOWED"; }
        if (call.id() == null || call.id().isBlank() || !"function".equals(call.type())) {
            return "INVALID_TOOL_ARGUMENTS";
        }
        try {
            JsonNode arguments = json.readTree(call.arguments());
            if (!arguments.isObject() || arguments.size() != 1 || arguments.get("orderId") == null
                    || !arguments.get("orderId").isString()) { return "INVALID_TOOL_ARGUMENTS"; }
        } catch (RuntimeException ex) {
            return "INVALID_TOOL_ARGUMENTS";
        }
        return null;
    }

    private boolean validOrderResult(JsonNode result) {
        if (result == null || !result.isObject() || result.size() != 3) { return false; }
        for (String name : List.of("orderId", "status", "description")) {
            if (result.get(name) == null || !result.get(name).isString() || result.get(name).asString().isBlank()) {
                return false;
            }
        }
        return true;
    }

    private Step step(int round, Prompt prompt, ChatResponse response, long start, String error) {
        var metadata = response == null ? null : response.getMetadata();
        var usage = metadata == null ? null : metadata.getUsage();
        Tokens tokens = usage == null || usage instanceof EmptyUsage ? Tokens.unavailable()
                : new Tokens(usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
        MessageView output = response == null || response.getResult() == null || response.getResult().getOutput() == null
                ? null : view(response.getResult().getOutput());
        return new Step(round, prompt.getInstructions().stream().map(this::view).toList(), output,
                metadata == null ? null : metadata.getId(), metadata == null ? null : metadata.getModel(),
                tokens, elapsed(start), error);
    }

    private MessageView view(Message message) {
        var calls = message instanceof AssistantMessage assistant ? assistant.getToolCalls().stream()
                .map(c -> new CallView(c.id(), c.name(), c.arguments())).toList() : List.<CallView>of();
        var results = message instanceof ToolResponseMessage tool ? tool.getResponses().stream()
                .map(r -> new ToolResultView(r.id(), r.name(), r.responseData())).toList() : List.<ToolResultView>of();
        return new MessageView(message.getMessageType().name().toLowerCase(java.util.Locale.ROOT), message.getText(), calls, results);
    }

    private RunResult finish(String traceId, long start, List<Step> steps, int toolCalls, String answer, String error) {
        Tokens tokens = Tokens.unavailable();
        if (!steps.isEmpty() && steps.stream().allMatch(s -> s.tokens().input() != null
                && s.tokens().output() != null && s.tokens().total() != null)) {
            tokens = new Tokens(steps.stream().mapToInt(s -> s.tokens().input()).sum(),
                    steps.stream().mapToInt(s -> s.tokens().output()).sum(), steps.stream().mapToInt(s -> s.tokens().total()).sum());
        }
        LOG.info("traceId={} event=finished success={} modelCalls={} toolCalls={} error={}",
                traceId, error == null, steps.size(), toolCalls, error);
        return new RunResult(traceId, error == null, answer, error, steps.size(), toolCalls, tokens, elapsed(start), List.copyOf(steps));
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
