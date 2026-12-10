package com.swentao.lab.w03;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 一个离线会话的 tools/call 入口。工具由宿主注册，仅接收严格验证过的标量。 */
public final class McpToolGuard implements AutoCloseable {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final Set<String> REQUEST_FIELDS = Set.of("jsonrpc", "method", "id", "params");
    private static final Set<String> CALL_FIELDS = Set.of("name", "arguments");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_-]{0,63}");
    /** 单个请求的 UTF-16 单元上限，在构造语法树前检查。 */
    private static final int MAX_REQUEST_LENGTH = 16_384;

    /** 工具参数允许的闭集。标识符只传递数据，宿主不得将其插入命令或模板执行。 */
    public enum Field {
        /** 1 至 64 位 ASCII 字母、数字、下划线或非首位连字符。 */ IDENTIFIER,
        /** JSON 有符号 64 位整数。 */ INTEGER,
        /** JSON 布尔值。 */ BOOLEAN;

        /** 按原生 JSON 类型判定，拒绝 null、嵌套结构及字符串到数字的隐式转换。 */
        private boolean accepts(JsonNode value) {
            return switch (this) {
                case IDENTIFIER -> value.isString() && TOKEN.matcher(value.stringValue()).matches();
                case INTEGER -> value.isIntegralNumber() && value.canConvertToLong();
                case BOOLEAN -> value.isBoolean();
            };
        }
    }

    /** 只读本地工具。耗时实现应响应中断，输出为纯文本。 */
    @FunctionalInterface
    public interface Handler {
        /** 使用本次调用的只读参数，失败可抛异常，消息不会出现在协议响应中。 */
        String run(Map<String, JsonNode> arguments) throws Exception;
    }

    /** @param schema 全部必填的字段及其类型；空表表示无参数
     * @param handler 宿主提供的只读实现 */
    public record Tool(Map<String, Field> schema, Handler handler) {
        /** 注册时冻结字段与处理器，只信任宿主配置。 */
        public Tool {
            schema = Map.copyOf(schema);
            Objects.requireNonNull(handler);
        }
    }

    private final Map<String, Tool> tools;
    private final long timeoutNanos;
    private final int maxOutputCodePoints;
    private final int maxIds;
    private final Set<JsonNode> seen = new HashSet<>();
    private final ThreadPoolExecutor workers;

    /** 建立会话级重放记录和有界执行池。
     * @param tools 工具名称白名单
     * @param timeout 单次工具等待时限，包含排队
     * @param maxOutputCodePoints 结果正文最多保留的 Unicode 码点数，可为零
     * @param parallelism 工作者上限，也用作等待队列容量
     * @param maxIds 会话可接收的不同请求号上限，满后关闭新准入 */
    public McpToolGuard(Map<String, Tool> tools, Duration timeout, int maxOutputCodePoints,
                        int parallelism, int maxIds) {
        this.tools = Map.copyOf(tools);
        this.timeoutNanos = timeout.toNanos();
        if (timeoutNanos <= 0 || maxOutputCodePoints < 0 || parallelism < 1 || maxIds < 1) {
            throw new IllegalArgumentException("guard limits");
        }
        this.maxOutputCodePoints = maxOutputCodePoints;
        this.maxIds = maxIds;
        workers = new ThreadPoolExecutor(parallelism, parallelism, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(parallelism), job -> {
                    Thread thread = new Thread(job, "w03-local-tool");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    /** 消费一条 JSON-RPC 消息；通知无响应且不能启动工具，其他结果为单条 JSON 响应。 */
    public Optional<String> handle(String wire) {
        if (wire == null || wire.length() > MAX_REQUEST_LENGTH) return error(null, -32600, "Invalid request");
        JsonNode request;
        try {
            request = JSON.readTree(wire);
        } catch (JacksonException malformed) {
            return error(null, -32700, "Parse error");
        }
        if (request == null || request.isMissingNode()) return error(null, -32700, "Parse error");
        if (!request.isObject() || !REQUEST_FIELDS.containsAll(request.propertyNames())
                || !"2.0".equals(request.path("jsonrpc").stringValue(null))
                || !request.path("method").isString()) return error(null, -32600, "Invalid request");

        JsonNode id = request.get("id");
        if (id == null) return Optional.empty();
        if (!(id.isString() && id.stringValue().length() <= 128) && !Field.INTEGER.accepts(id)) {
            return error(null, -32600, "Invalid request id");
        }
        // 一次受理占用一个会话 ID。失败、过载和超时后均保留记录，防止执行结果未知时重放。
        synchronized (seen) {
            if (seen.contains(id)) return error(id, -32001, "Duplicate id");
            if (seen.size() >= maxIds) return error(id, -32002, "Session capacity reached");
            seen.add(id);
        }
        if (!"tools/call".equals(request.get("method").stringValue())) return error(id, -32601, "Method not found");
        JsonNode params = request.path("params");
        if (!params.isObject() || !CALL_FIELDS.containsAll(params.propertyNames()) || !params.path("name").isString()) {
            return error(id, -32602, "Invalid tool parameters");
        }
        Tool tool = tools.get(params.get("name").stringValue());
        if (tool == null) return error(id, -32602, "Unknown tool");
        JsonNode arguments = params.get("arguments");
        // MCP 允许无参工具省略 arguments；显式 null 仍是类型错误。
        if (arguments == null) arguments = JSON.createObjectNode();
        if (!arguments.isObject() || !tool.schema().keySet().equals(Set.copyOf(arguments.propertyNames()))) {
            return error(id, -32602, "Invalid arguments");
        }
        Map<String, JsonNode> checked = new HashMap<>();
        for (var field : tool.schema().entrySet()) {
            JsonNode value = arguments.get(field.getKey());
            if (!field.getValue().accepts(value)) return error(id, -32602, "Invalid argument value");
            checked.put(field.getKey(), value);
        }
        return execute(id, tool.handler(), Map.copyOf(checked));
    }

    /** 只提交一次；超时或调用线程被中断时取消任务，并清除仍在等待队列中的副本。 */
    private Optional<String> execute(JsonNode id, Handler handler, Map<String, JsonNode> arguments) {
        Future<String> task;
        long start = System.nanoTime();
        try {
            task = workers.submit(() -> handler.run(arguments));
        } catch (RejectedExecutionException busy) {
            return error(id, -32003, "Tool unavailable");
        }
        try {
            String output = task.get(timeoutNanos - (System.nanoTime() - start), TimeUnit.NANOSECONDS);
            if (output == null) return error(id, -32603, "Missing tool result");
            return result(id, output);
        } catch (TimeoutException expired) {
            cancel(task);
            return error(id, -32004, "Tool timeout");
        } catch (InterruptedException interrupted) {
            cancel(task);
            Thread.currentThread().interrupt();
            return error(id, -32005, "Caller interrupted");
        } catch (java.util.concurrent.CancellationException closed) {
            return error(id, -32003, "Tool unavailable");
        } catch (ExecutionException failed) {
            return error(id, -32603, "Tool failure");
        }
    }

    /** 排队任务移出，正在运行的任务收到协作中断。 */
    private void cancel(Future<?> task) {
        task.cancel(true);
        workers.remove((Runnable) task);
    }

    /** 只遍历允许输出的前缀，完整保留代理对；元数据明示正文是否被截断。 */
    private Optional<String> result(JsonNode id, String output) {
        int end = 0;
        for (int count = 0; count < maxOutputCodePoints && end < output.length(); count++) {
            end += Character.charCount(output.codePointAt(end));
        }
        ObjectNode reply = envelope(id);
        ObjectNode result = reply.putObject("result");
        result.putArray("content").addObject().put("type", "text").put("text", output.substring(0, end));
        result.putObject("_meta").put("truncated", end < output.length());
        return Optional.of(JSON.writeValueAsString(reply));
    }

    /** 仅返回稳定错误及关联号，解析器、业务异常和参数正文不出现在诊断中。 */
    private static Optional<String> error(JsonNode id, int code, String message) {
        ObjectNode reply = envelope(id);
        reply.putObject("error").put("code", code).put("message", message);
        return Optional.of(JSON.writeValueAsString(reply));
    }

    /** 成功和错误都保留原始 ID 类型；无法关联的错误使用 JSON null。 */
    private static ObjectNode envelope(JsonNode id) {
        ObjectNode reply = JSON.createObjectNode().put("jsonrpc", "2.0");
        reply.set("id", id);
        return reply;
    }

    /** 终止会话对工具的准入，唤醒仍在等待排队任务的调用者。 */
    @Override
    public void close() {
        List<Runnable> queued = workers.shutdownNow();
        for (Runnable job : queued) ((Future<?>) job).cancel(false);
    }
}
