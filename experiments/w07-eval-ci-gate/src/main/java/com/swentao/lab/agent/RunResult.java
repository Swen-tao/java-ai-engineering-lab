package com.swentao.lab.agent;

import java.util.List;

/** 一次调用的事实记录；未知 token 用 null，失败不提供成功答复。 */
public record RunResult(String traceId, boolean success, String answer, String errorType,
                        int modelCalls, int toolCalls, Tokens tokens, long durationMillis,
                        List<Step> steps) {
    public record Tokens(Integer input, Integer output, Integer total) {
        public static Tokens unavailable() { return new Tokens(null, null, null); }
    }

    public record MessageView(String role, String text, List<CallView> toolCalls,
                              List<ToolResultView> toolResults) {}

    public record CallView(String id, String name, String arguments) {}
    public record ToolResultView(String id, String name, String result) {}

    public record Step(int round, List<MessageView> request, MessageView response,
                       String responseId, String responseModel, Tokens tokens,
                       long durationMillis, String errorType) {}
}
