package com.swentao.lab.runtime;

import com.swentao.lab.agent.AgentService;
import com.swentao.lab.agent.RunResult;
import com.swentao.lab.tool.OrderLookupTool;
import java.io.PrintStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import tools.jackson.databind.json.JsonMapper;

/** W01 单次 CLI：默认直接工具检查；显式开启后才构造真实模型。 */
public final class LabRuntime {
    private static final String QUESTION = "请查询订单 A1001 当前状态，并用中文向用户解释。";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DateTimeFormatter RUN_TIME = DateTimeFormatter
            .ofPattern("uuuuMMdd'T'HHmmss.SSS'Z'").withZone(ZoneOffset.UTC);
    private final Function<OpenAiChatOptions, ChatModel> modelFactory;
    private final String enabledMode;

    public LabRuntime() {
        this.modelFactory = options -> OpenAiChatModel.builder().options(options)
                .httpClientBuilderCustomizer(builder -> builder.interceptor(chain -> {
                    var request = chain.request();
                    if ("POST".equals(request.method()) && request.body() != null) {
                        request = request.newBuilder().method("POST", new SingleUseRequestBody(request.body())).build();
                    }
                    return chain.proceed(request);
                })).build();
        this.enabledMode = "LIVE";
    }

    // 注入的模型只产生 SCRIPTED_TEST 证据，绝不冒充真实模型验收。
    LabRuntime(Function<OpenAiChatOptions, ChatModel> modelFactory) {
        this.modelFactory = modelFactory;
        this.enabledMode = "SCRIPTED_TEST";
    }

    public int run(String[] args, Function<String, String> environment, PrintStream out, PrintStream err) {
        Instant startedAt = Instant.now();
        long startedNanos = System.nanoTime();
        String traceId = UUID.randomUUID().toString();
        Arguments arguments;
        try {
            arguments = parse(args);
        }
        catch (IllegalArgumentException e) {
            log(err, "CONFIGURATION", traceId, false, 0, 0, "INVALID_ARGUMENTS");
            return 2;
        }

        String mode = arguments.live() ? enabledMode : "OFFLINE_TOOL_CHECK";
        String apiKey = null;
        String modelId = null;
        String configurationError = null;
        if (arguments.live()) {
            // 懒读取：未授权时连 API Key 和模型配置都不读取。
            if (!"true".equals(environment.apply("LAB_ALLOW_LIVE_API"))) {
                configurationError = "LIVE_NOT_AUTHORIZED";
            }
            else {
                apiKey = environment.apply("OPENAI_API_KEY");
                if (apiKey == null || apiKey.isBlank()) {
                    configurationError = "MISSING_OPENAI_API_KEY";
                }
                else {
                    modelId = environment.apply("OPENAI_MODEL");
                    if (modelId == null || modelId.isBlank()) {
                        configurationError = "MISSING_OPENAI_MODEL";
                    }
                    else { modelId = modelId.trim(); }
                }
            }
        }

        Path directory;
        try {
            Files.createDirectories(arguments.evidenceRoot());
            directory = Files.createDirectory(arguments.evidenceRoot()
                    .resolve(RUN_TIME.format(startedAt) + "-" + traceId));
            var start = new LinkedHashMap<String, Object>();
            start.put("mode", mode);
            start.put("runtimeTraceId", traceId);
            start.put("startedAt", startedAt.toString());
            start.put("model", modelId);
            start.put("state", "STARTED");
            // 在允许模型调用前先验证目录和文件确实可写。
            writeJson(directory.resolve("run-start.json"), start, apiKey);
        }
        catch (IOException | RuntimeException e) {
            log(err, mode, traceId, false, 0, 0, "EVIDENCE_WRITE_FAILED");
            return 3;
        }

        RunResult result;
        OrderLookupTool.OrderResult directToolResult = null;
        int exitCode;
        if (configurationError != null) {
            result = failed(traceId, configurationError, startedNanos);
            exitCode = 2;
        }
        else if (!arguments.live()) {
            try {
                directToolResult = new OrderLookupTool().lookup("A1001");
                result = new RunResult(traceId, true, null, null, 0, 1,
                        RunResult.Tokens.unavailable(), elapsed(startedNanos), List.of());
            }
            catch (RuntimeException e) {
                result = new RunResult(traceId, false, null, "OFFLINE_TOOL_ERROR", 0, 1,
                        RunResult.Tokens.unavailable(), elapsed(startedNanos), List.of());
            }
            exitCode = result.success() ? 0 : 1;
        }
        else {
            ChatModel model = null;
            OpenAiChatOptions options = null;
            try {
                options = OpenAiChatOptions.builder()
                        .apiKey(apiKey)
                        .baseUrl("https://api.openai.com/v1")
                        .model(modelId)
                        .maxRetries(0)
                        .timeout(Duration.ofSeconds(30))
                        .maxCompletionTokens(512)
                        .parallelToolCalls(false)
                        .toolCallbacks(ToolCallbacks.from(new OrderLookupTool()))
                        .build();
                model = modelFactory.apply(options);
                if (model == null) { throw new IllegalStateException(); }
            }
            catch (RuntimeException e) {
                // 不输出供应商异常正文、请求头或 options（其中含密钥）。
                model = null;
            }
            if (model == null) {
                result = failed(traceId, "MODEL_INIT_FAILED", startedNanos);
            }
            else {
                // 使用同一完整 options，防止每轮 Prompt 覆盖丢失模型/凭据/工具。
                result = new AgentService(model, options).ask(QUESTION, UUID.fromString(traceId));
            }
            exitCode = result.success() ? 0 : 1;
        }

        try {
            saveEvidence(directory, mode, modelId, apiKey, startedAt, result, directToolResult,
                    elapsed(startedNanos), arguments.live());
        }
        catch (IOException | RuntimeException e) {
            log(err, mode, result.traceId(), false, result.modelCalls(), result.toolCalls(),
                    "EVIDENCE_WRITE_FAILED");
            return 3;
        }
        log(result.success() ? out : err, mode, result.traceId(), result.success(),
                result.modelCalls(), result.toolCalls(), result.errorType());
        return exitCode;
    }

    private static Arguments parse(String[] args) {
        boolean live = false;
        boolean liveSeen = false;
        boolean evidenceSeen = false;
        Path evidenceRoot = Path.of("..", "evidence", "w01-agent-foundation");
        for (String arg : args) {
            if (arg.startsWith("--lab.live=")) {
                String value = arg.substring("--lab.live=".length());
                if (liveSeen || !("true".equals(value) || "false".equals(value))) {
                    throw new IllegalArgumentException();
                }
                liveSeen = true;
                live = Boolean.parseBoolean(value);
            }
            else if (arg.startsWith("--lab.evidence-dir=")) {
                String value = arg.substring("--lab.evidence-dir=".length());
                if (evidenceSeen || value.isBlank()) { throw new IllegalArgumentException(); }
                evidenceSeen = true;
                evidenceRoot = Path.of(value);
            }
            else { throw new IllegalArgumentException(); }
        }
        return new Arguments(live, evidenceRoot);
    }

    private static RunResult failed(String traceId, String error, long startedNanos) {
        return new RunResult(traceId, false, null, error, 0, 0, RunResult.Tokens.unavailable(),
                elapsed(startedNanos), List.of());
    }

    private static long elapsed(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    private static void saveEvidence(Path directory, String mode, String modelId, String apiKey,
                                     Instant startedAt, RunResult result,
                                     OrderLookupTool.OrderResult directToolResult,
                                     long wallDurationMillis, boolean liveRequested) throws IOException {
        var run = new LinkedHashMap<String, Object>();
        run.put("schemaVersion", 1);
        run.put("mode", mode);
        run.put("startedAt", startedAt.toString());
        run.put("finishedAt", Instant.now().toString());
        run.put("traceId", result.traceId());
        run.put("provider", liveRequested ? "OpenAI" : null);
        run.put("model", modelId);
        run.put("success", result.success());
        run.put("errorType", result.errorType());
        run.put("realModelVerified", "LIVE".equals(mode) && result.success());
        run.put("result", result);
        run.put("evidenceBoundary", switch (mode) {
            case "OFFLINE_TOOL_CHECK" -> "直接调用固定订单工具；未调用模型，未验证真实 Tool Calling。";
            case "SCRIPTED_TEST" -> "进程内脚本模型；未调用远端 API，不是真实模型验收证据。";
            default -> "保存业务层模型消息轨迹；不保存认证头或供应商异常正文。";
        });
        writeJson(directory.resolve("run.json"), run, apiKey);

        var metrics = new LinkedHashMap<String, Object>();
        metrics.put("mode", mode);
        metrics.put("traceId", result.traceId());
        metrics.put("modelCalls", result.modelCalls());
        metrics.put("toolCalls", result.toolCalls());
        metrics.put("iterations", result.modelCalls());
        metrics.put("inputTokens", result.tokens().input());
        metrics.put("outputTokens", result.tokens().output());
        metrics.put("totalTokens", result.tokens().total());
        metrics.put("durationMillis", result.durationMillis());
        metrics.put("wallDurationMillis", wallDurationMillis);
        metrics.put("costUsd", null);
        metrics.put("costNote", "未读取供应商账单或定价，成本未知。无 usage 时 token 也保持 null。");
        metrics.put("success", result.success());
        metrics.put("errorType", result.errorType());
        writeJson(directory.resolve("metrics.json"), metrics, apiKey);

        var trajectory = new LinkedHashMap<String, Object>();
        trajectory.put("mode", mode);
        trajectory.put("traceId", result.traceId());
        trajectory.put("question", QUESTION);
        trajectory.put("steps", result.steps());
        if ("OFFLINE_TOOL_CHECK".equals(mode)) {
            trajectory.put("toolRequest", Map.of("name", "lookupOrder", "arguments", Map.of("orderId", "A1001")));
            trajectory.put("toolResult", directToolResult);
        }
        writeJson(directory.resolve("request-response.json"), trajectory, apiKey);
        String environment = "# Runtime environment\n\n"
                + "- Started at (UTC): " + startedAt + "\n"
                + "- Mode: " + mode + "\n"
                + "- Java: " + System.getProperty("java.version") + "\n"
                + "- OS: " + System.getProperty("os.name") + " " + System.getProperty("os.version") + "\n"
                + "- Spring Boot: 4.2.0\n- Spring AI: 2.1.0\n"
                + "- Provider: " + (liveRequested ? "OpenAI" : "none") + "\n"
                + "- Configured model: " + (modelId == null ? "null" : modelId) + "\n"
                + "- Trace: " + result.traceId() + "\n"
                + "- Metrics scope: iterations count model call attempts; cost is unavailable.\n";
        writeText(directory.resolve("environment.md"), redact(environment, apiKey));
    }

    private static void writeJson(Path path, Object value, String apiKey) throws IOException {
        // 先转换为 JSON 值再逐值脱敏；不能对序列化后的 JSON 字符串盲目替换。
        Object plainValues = JSON.convertValue(value, Object.class);
        writeText(path, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(redactValues(plainValues, apiKey)) + "\n");
    }

    private static Object redactValues(Object value, String apiKey) {
        if (value instanceof String text) { return redact(text, apiKey); }
        if (value instanceof Map<?, ?> map) {
            var cleaned = new LinkedHashMap<String, Object>();
            map.forEach((key, item) -> cleaned.put(redact(key.toString(), apiKey), redactValues(item, apiKey)));
            return cleaned;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(item -> redactValues(item, apiKey)).toList();
        }
        return value;
    }

    private static String redact(String text, String apiKey) {
        return apiKey == null || apiKey.isEmpty() ? text : text.replace(apiKey, "[REDACTED]");
    }

    private static void writeText(Path path, String value) throws IOException {
        Files.writeString(path, value, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    }

    private static void log(PrintStream stream, String mode, String traceId, boolean success,
                            int modelCalls, int toolCalls, String error) {
        stream.printf("mode=%s traceId=%s success=%s modelCalls=%d toolCalls=%d error=%s%n",
                mode, traceId, success, modelCalls, toolCalls, error == null ? "NONE" : error);
    }

    private record Arguments(boolean live, Path evidenceRoot) {}
}
