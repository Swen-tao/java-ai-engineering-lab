package com.swentao.lab.runtime;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.Buffer;
import okio.BufferedSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/** All live-path checks inject an in-process model and fixed fake environment values. */
class RuntimeTest {
    private static final String FAKE_KEY = "sk-fixture-quote\"-slash\\-line\n-secret";
    private static final Map<String, String> ALLOWED_ENV = Map.of(
            "LAB_ALLOW_LIVE_API", "true", "OPENAI_API_KEY", FAKE_KEY,
            "OPENAI_MODEL", "configured-test-model");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ANSWER = "订单 A1001 当前状态为 SHIPPED（已发货）。";

    @TempDir Path temp;

    @Test
    void defaultRunDoesNotReadEnvironmentOrConstructAnyModel() throws Exception {
        var runtime = new LabRuntime(options -> fail("Default mode must not construct a model"));
        var captured = run(runtime, key -> fail("Default mode must not read any environment value"));
        assertEquals(0, captured.exitCode());
        assertTrue(captured.output().contains("mode=OFFLINE_TOOL_CHECK"));
        assertTrue(captured.output().contains("modelCalls=0"));
        JsonNode run = readOnlyRun("run.json");
        assertEquals("OFFLINE_TOOL_CHECK", run.path("mode").asString());
        assertFalse(run.path("realModelVerified").asBoolean());
        assertTrue(run.path("success").asBoolean());
        assertEquals(0, run.path("result").path("modelCalls").asInt());
        assertEquals(1, run.path("result").path("toolCalls").asInt());
        assertTrue(run.path("model").isNull());
        JsonNode metrics = readOnlyRun("metrics.json");
        assertTrue(metrics.path("inputTokens").isNull());
        assertTrue(metrics.path("costUsd").isNull());
        assertEquals("SHIPPED", readOnlyRun("request-response.json")
                .path("toolResult").path("status").asString());
    }

    @Test
    void environmentFlagAloneCannotEnableLiveMode() throws Exception {
        var runtime = new LabRuntime(options -> fail("Both live switches are required"));
        assertEquals(0, run(runtime, ALLOWED_ENV::get).exitCode());
        assertEquals("OFFLINE_TOOL_CHECK", readOnlyRun("run.json").path("mode").asString());
    }

    @Test
    void liveFlagWithoutPermissionStopsBeforeReadingCredentials() throws Exception {
        var runtime = new LabRuntime(options -> fail("Unauthorized mode must not construct a model"));
        var captured = run(runtime, key -> {
            assertEquals("LAB_ALLOW_LIVE_API", key);
            return null;
        }, "--lab.live=true");
        assertEquals(2, captured.exitCode());
        assertTrue(captured.output().contains("LIVE_NOT_AUTHORIZED"));
        assertEquals(0, readOnlyRun("metrics.json").path("modelCalls").asInt());
    }

    @Test
    void missingApiKeyIsAnExplicitConfigurationFailure() throws Exception {
        var runtime = new LabRuntime(options -> fail("Missing key must not construct a model"));
        var captured = run(runtime, Map.of("LAB_ALLOW_LIVE_API", "true", "OPENAI_MODEL", "fake")::get,
                "--lab.live=true");
        assertEquals(2, captured.exitCode());
        assertTrue(captured.output().contains("MISSING_OPENAI_API_KEY"));
        assertEquals("MISSING_OPENAI_API_KEY", readOnlyRun("run.json").path("errorType").asString());
    }

    @Test
    void missingModelHasNoImplicitModelFallback() throws Exception {
        var runtime = new LabRuntime(options -> fail("Missing model must not construct a model"));
        var captured = run(runtime, Map.of("LAB_ALLOW_LIVE_API", "true", "OPENAI_API_KEY", FAKE_KEY)::get,
                "--lab.live=true");
        assertEquals(2, captured.exitCode());
        assertTrue(captured.output().contains("MISSING_OPENAI_MODEL"));
        assertFalse(captured.output().contains(FAKE_KEY));
    }

    @Test
    void rejectsAmbiguousOrUnknownCliArgumentsBeforeReadingEnvironment() {
        var runtime = new LabRuntime(options -> fail("Invalid CLI must not construct a model"));
        for (String[] options : List.of(new String[]{"--lab.live=yes"},
                new String[]{"--lab.live=true", "--lab.live=false"},
                new String[]{"--unknown=value"})) {
            var captured = run(runtime, key -> fail("Invalid CLI must not read environment"), options);
            assertEquals(2, captured.exitCode());
            assertTrue(captured.output().contains("INVALID_ARGUMENTS"));
        }
    }

    @Test
    void enabledPathUsesExplicitBoundedOptionsForModelAndEveryPrompt() throws Exception {
        var configuredOptions = new AtomicReference<OpenAiChatOptions>();
        var requests = new ArrayList<Prompt>();
        var runtime = new LabRuntime(options -> {
            configuredOptions.set(options);
            return completeFlow(requests, "");
        });
        var captured = run(runtime, ALLOWED_ENV::get, "--lab.live=true");
        assertEquals(0, captured.exitCode());
        var options = configuredOptions.get();
        assertNotNull(options);
        assertEquals(FAKE_KEY, options.getApiKey());
        assertEquals("configured-test-model", options.getModel());
        assertEquals("https://api.openai.com/v1", options.getBaseUrl());
        assertEquals(0, options.getMaxRetries());
        assertEquals(Duration.ofSeconds(30), options.getTimeout());
        assertEquals(512, options.getMaxCompletionTokens());
        assertFalse(options.getParallelToolCalls());
        assertEquals("lookupOrder", options.getToolCallbacks().get(0).getToolDefinition().name());
        assertEquals(2, requests.size());
        requests.forEach(request -> assertSame(options, request.getOptions()));
        JsonNode run = readOnlyRun("run.json");
        assertEquals("SCRIPTED_TEST", run.path("mode").asString());
        assertFalse(run.path("realModelVerified").asBoolean());
        assertEquals("configured-test-model", run.path("model").asString());
        assertEquals(2, readOnlyRun("metrics.json").path("modelCalls").asInt());
        assertEquals(readOnlyRun("run-start.json").path("runtimeTraceId").asString(),
                run.path("traceId").asString());
        assertTrue(onlyRun().getFileName().toString().endsWith(run.path("traceId").asString()));
    }

    @Test
    void modelPostBodyCannotBeWrittenTwiceByTransportRetries() throws Exception {
        var original = new RequestBody() {
            public MediaType contentType() { return MediaType.get("application/json"); }
            public long contentLength() { return 2; }
            public void writeTo(BufferedSink sink) throws IOException { sink.writeUtf8("{}"); }
        };
        var protectedBody = new SingleUseRequestBody(original);
        assertTrue(protectedBody.isOneShot());
        assertEquals(2, protectedBody.contentLength());
        assertEquals(original.contentType(), protectedBody.contentType());
        var first = new Buffer();
        protectedBody.writeTo(first);
        assertEquals("{}", first.readUtf8());
        var repeated = new Buffer();
        assertThrows(IOException.class, () -> protectedBody.writeTo(repeated));
        assertEquals(0, repeated.size());
    }

    @Test
    void secretInUntrustedModelTextIsRedactedWithoutBreakingJson() throws Exception {
        var runtime = new LabRuntime(options -> completeFlow(new ArrayList<>(), "provider text " + FAKE_KEY));
        var captured = run(runtime, ALLOWED_ENV::get, "--lab.live=true");
        assertEquals(0, captured.exitCode());
        assertFalse(captured.output().contains(FAKE_KEY));
        for (Path path : runFiles()) {
            String content = Files.readString(path);
            assertFalse(content.contains(FAKE_KEY), path.getFileName().toString());
            if (path.toString().endsWith(".json")) {
                JsonNode parsed = JSON.readTree(content);
                assertFalse(parsed.toString().contains("sk-fixture"), path.getFileName().toString());
            }
        }
        assertTrue(Files.readString(onlyRun().resolve("request-response.json")).contains("[REDACTED]"));
    }

    @Test
    void modelExceptionKeepsFailureCountsAndEvidenceWithoutRawProviderMessage() throws Exception {
        var runtime = new LabRuntime(options -> prompt -> {
            throw new IllegalStateException("Provider response Authorization: Bearer " + FAKE_KEY);
        });
        var captured = run(runtime, ALLOWED_ENV::get, "--lab.live=true");
        assertEquals(1, captured.exitCode());
        assertTrue(captured.output().contains("MODEL_ERROR"));
        JsonNode run = readOnlyRun("run.json");
        assertFalse(run.path("success").asBoolean());
        assertEquals(1, readOnlyRun("metrics.json").path("modelCalls").asInt());
        assertTrue(run.path("result").path("answer").isNull());
        for (Path path : runFiles()) {
            String content = Files.readString(path);
            assertFalse(content.contains("Provider response"));
            assertFalse(content.contains("sk-fixture"));
        }
    }

    @Test
    void modelConstructionFailureProducesSafeFailureEvidence() throws Exception {
        var runtime = new LabRuntime(options -> { throw new IllegalStateException(FAKE_KEY); });
        var captured = run(runtime, ALLOWED_ENV::get, "--lab.live=true");
        assertEquals(1, captured.exitCode());
        assertTrue(captured.output().contains("MODEL_INIT_FAILED"));
        assertEquals(0, readOnlyRun("metrics.json").path("modelCalls").asInt());
        assertEquals("MODEL_INIT_FAILED", readOnlyRun("run.json").path("errorType").asString());
        assertFalse(captured.output().contains(FAKE_KEY));
    }

    @Test
    void unwritableEvidenceLocationStopsBeforeConstructingAnyModel() throws Exception {
        Path file = temp.resolve("not-a-directory");
        Files.writeString(file, "unchanged");
        var runtime = new LabRuntime(options -> fail("No model call if evidence cannot be saved"));
        var output = new ByteArrayOutputStream();
        try (var stream = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            int code = runtime.run(new String[]{"--lab.live=true", "--lab.evidence-dir=" + file},
                    ALLOWED_ENV::get, stream, stream);
            assertEquals(3, code);
        }
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("EVIDENCE_WRITE_FAILED"));
        assertEquals("unchanged", Files.readString(file));
    }

    @Test
    void eachRunGetsANewEvidenceDirectoryAndPreservesPreviousContent() throws Exception {
        var runtime = new LabRuntime(options -> fail("Offline check never constructs a model"));
        assertEquals(0, run(runtime, Map.<String, String>of()::get).exitCode());
        Path first = onlyRun();
        String saved = Files.readString(first.resolve("run.json"));
        assertEquals(0, run(runtime, Map.<String, String>of()::get).exitCode());
        try (var children = Files.list(temp)) { assertEquals(2, children.count()); }
        assertEquals(saved, Files.readString(first.resolve("run.json")));
    }

    private Captured run(LabRuntime runtime, Function<String, String> environment, String... options) {
        var args = new ArrayList<>(List.of(options));
        args.add("--lab.evidence-dir=" + temp);
        var output = new ByteArrayOutputStream();
        try (var stream = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            int code = runtime.run(args.toArray(String[]::new), environment, stream, stream);
            return new Captured(code, output.toString(StandardCharsets.UTF_8));
        }
    }

    private Path onlyRun() throws Exception {
        try (var paths = Files.list(temp)) {
            var directories = paths.filter(Files::isDirectory).toList();
            assertEquals(1, directories.size());
            return directories.get(0);
        }
    }

    private List<Path> runFiles() throws Exception {
        try (var paths = Files.list(onlyRun())) { return paths.toList(); }
    }

    private JsonNode readOnlyRun(String filename) throws Exception {
        return JSON.readTree(Files.readString(onlyRun().resolve(filename)));
    }

    private static ChatModel completeFlow(List<Prompt> requests, String toolRequestText) {
        return prompt -> {
            requests.add(prompt);
            AssistantMessage message;
            if (requests.size() == 1) {
                message = AssistantMessage.builder().content(toolRequestText).toolCalls(List.of(
                        new AssistantMessage.ToolCall("fixture-call-1", "function", "lookupOrder",
                                "{\"orderId\":\"A1001\"}"))).build();
            }
            else {
                assertEquals(2, requests.size(), "Unexpected extra model call");
                message = AssistantMessage.builder().content(ANSWER).build();
            }
            return new ChatResponse(List.of(new Generation(message)),
                    ChatResponseMetadata.builder().model("scripted-test")
                            .usage(new EmptyUsage()).build());
        };
    }

    private record Captured(int exitCode, String output) {}
}
