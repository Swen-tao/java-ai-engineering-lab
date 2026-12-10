package com.swentao.lab.w03;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.swentao.lab.w03.McpToolGuard.*;
import static org.junit.jupiter.api.Assertions.*;

/** 通过原始 JSON 请求和实际本地线程池观察协议响应、执行次数和取消。 */
class McpToolGuardTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ARGS = "{\"key\":\"Shelf_9-a\"}";
    private final AtomicInteger calls = new AtomicInteger();

    /** 构造只允许一个标识符参数的工具。 */
    private McpToolGuard guard(Handler handler) {
        return new McpToolGuard(Map.of("read", new Tool(Map.of("key", Field.IDENTIFIER), args -> {
            calls.incrementAndGet();
            return handler.run(args);
        })), Duration.ofSeconds(3), 4, 1, 64);
    }

    /** 生成单个 tools/call 请求；测试负责显式提供 JSON 值。 */
    private static String call(String id, String arguments) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"read\",\"arguments\":" + arguments + "}}";
    }

    /** 从实际序列化响应读回互斥的 result/error 和同版本标志。 */
    private static JsonNode reply(McpToolGuard guard, String wire) {
        JsonNode node = JSON.readTree(guard.handle(wire).orElseThrow());
        assertEquals("2.0", node.path("jsonrpc").asString());
        assertNotEquals(node.has("result"), node.has("error"));
        assertTrue(node.has("id"));
        return node;
    }

    /** 对成功响应返回哨兵零，便于将错误分支缺失归因为断言失败。 */
    private static int code(JsonNode reply) { return reply.path("error").path("code").asInt(0); }

    @Test void dispatchesValidatedTypesAndPreservesIdType() {
        var schema = new HashMap<>(Map.of("key", Field.IDENTIFIER, "count", Field.INTEGER, "active", Field.BOOLEAN));
        var tool = new Tool(schema, args -> {
            assertEquals("Shelf_9-a", args.get("key").stringValue());
            assertEquals(Long.MIN_VALUE, args.get("count").longValue());
            assertFalse(args.get("active").booleanValue());
            return "好";
        });
        schema.clear();
        try (var g = new McpToolGuard(Map.of("read", tool), Duration.ofSeconds(2), 1, 1, 2)) {
            String args = "{\"key\":\"Shelf_9-a\",\"count\":-9223372036854775808,\"active\":false}";
            for (String id : new String[]{"17", "\"17\""}) {
                var r = reply(g, call(id, args));
                assertEquals(JSON.readTree(id), r.get("id"));
                assertEquals("text", r.at("/result/content/0/type").asString());
                assertEquals("好", r.at("/result/content/0/text").asString());
                assertFalse(r.at("/result/_meta/truncated").booleanValue());
            }
        }
    }

    @Test void rejectsUnknownArgument() {
        try (var g = guard(args -> "ok")) {
            assertEquals(-32602, code(reply(g, call("3", "{\"key\":\"K\",\"extra\":true}"))));
            assertEquals(0, calls.get());
        }
    }

    @Test void rejectsNonIdentifier() {
        try (var g = guard(args -> "ok")) {
            assertEquals(-32602, code(reply(g, call("4", "{\"key\":\"two words\"}"))));
            assertEquals(0, calls.get());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "{}", "{\"key\":false}", "{\"key\":null}", "{\"key\":{}}",
            "{\"key\":\"../doc\"}", "{\"key\":\"a;b\"}", "{\"key\":\"line\\nnext\"}"})
    void rejectsInvalidArgumentShapesWithoutDispatch(String args) {
        try (var g = guard(ignored -> "ok")) {
            assertEquals(-32602, code(reply(g, call("5", args))));
            assertEquals(0, calls.get());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.0", "\"42\"", "9223372036854775808", "null"})
    void rejectsIntegerCoercionAndOverflow(String value) {
        try (var g = new McpToolGuard(Map.of("read", new Tool(Map.of("n", Field.INTEGER), args -> "oops")),
                Duration.ofSeconds(1), 4, 1, 1)) {
            assertEquals(-32602, code(reply(g, call("1", "{\"n\":" + value + "}"))));
        }
    }

    @Test void rejectsDuplicateKeysMalformedOrTrailingJson() {
        try (var g = guard(args -> "ok")) {
            for (var invalid : new String[]{"{", "", call("1", "{\"key\":\"a\",\"key\":\"b\"}"),
                    call("1", ARGS) + " {}", call("1", ARGS).replace("\"id\":1", "\"id\":1,\"id\":2")}) {
                var r = reply(g, invalid);
                assertEquals(-32700, code(r));
                assertTrue(r.get("id").isNull());
            }
            assertEquals(0, calls.get());
        }
    }

    @Test void enforcesEnvelopeMethodAndToolSchema() {
        String valid = call("1", ARGS);
        try (var g = guard(args -> "ok")) {
            for (String invalid : new String[]{"null", "[]", "{}", valid.replace("2.0", "1.0"),
                    valid.replace("\"id\":1", "\"id\":null"), valid.replace("\"id\":1", "\"id\":1.2"),
                    valid.replace("\"id\":1", "\"id\":1,\"other\":true"), " ".repeat(16_385)}) {
                assertEquals(-32600, code(reply(g, invalid)));
            }
            assertEquals(-32601, code(reply(g, valid.replace("tools/call", "unknown"))));
            assertEquals(-32602, code(reply(g, call("2", ARGS).replace("\"read\"", "\"other\""))));
            assertEquals(-32602, code(reply(g, call("3", ARGS).replace("\"name\":", "\"x\":0,\"name\":"))));
            assertEquals(0, calls.get());
        }
    }

    @Test void notificationsNeverDispatchAndNoArgToolsCanOmitArguments() {
        var p = "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"params\":{\"name\":\"read\"}";
        try (var g = new McpToolGuard(Map.of("read", new Tool(Map.of(), args -> {
            calls.incrementAndGet();
            return "ok";
        })), Duration.ofSeconds(1), 4, 1, 2)) {
            assertTrue(g.handle(p + "}").isEmpty());
            assertEquals(0, calls.get());
            assertEquals("ok", reply(g, p + ",\"id\":9}").at("/result/content/0/text").asString());
            assertEquals(1, calls.get());
        }
    }

    @Test void oneIdCanDispatchOnlyOnce() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var g = guard(args -> {
            entered.countDown();
            return release.await(2, TimeUnit.SECONDS) ? "done" : "late";
        })) {
            var first = pool.submit(() -> reply(g, call("1", ARGS)));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            try {
                assertEquals(-32001, code(reply(g, call("1", ARGS))));
            } finally {
                release.countDown();
            }
            assertEquals("done", first.get(3, TimeUnit.SECONDS).at("/result/content/0/text").asString());
            assertEquals(-32001, code(reply(g, call("1", ARGS))));
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test void sessionFullPreservesPreviouslySeenIds() {
        try (var g = new McpToolGuard(Map.of("read", new Tool(Map.of(), a -> "ok")),
                Duration.ofSeconds(1), 2, 1, 1)) {
            assertEquals(-32602, code(reply(g, call("1", ARGS))));
            assertEquals(-32002, code(reply(g, call("2", "{}"))));
            assertEquals(-32001, code(reply(g, call("1", "{}"))));
        }
    }

    @Test void truncatesByCodePoint() {
        try (var g = guard(args -> "甲📚乙🚚丙")) {
            var r = reply(g, call("1", ARGS));
            assertEquals("甲📚乙🚚", r.at("/result/content/0/text").asString());
            assertTrue(r.at("/result/_meta/truncated").booleanValue());
        }
    }

    @Test void zeroOutputLimitAndEscapingKeepJsonValid() {
        try (var g = new McpToolGuard(Map.of("read", new Tool(Map.of(), a -> "📚")),
                Duration.ofSeconds(1), 0, 1, 1)) {
            var r = reply(g, call("1", "{}"));
            assertEquals("", r.at("/result/content/0/text").stringValue());
            assertTrue(r.at("/result/_meta/truncated").booleanValue());
        }
        try (var g = guard(args -> "\"\n🚚")) {
            var r = reply(g, call("2", ARGS));
            assertEquals("\"\n🚚", r.at("/result/content/0/text").stringValue());
            assertFalse(r.at("/result/_meta/truncated").booleanValue());
        }
    }

    @Test void timeoutCancelsAndBurnsId() throws Exception {
        var interrupted = new CountDownLatch(1);
        Tool tool = new Tool(Map.of(), args -> {
            try {
                Thread.sleep(1800);
                return "late";
            } catch (InterruptedException cancelled) {
                interrupted.countDown();
                throw cancelled;
            }
        });
        try (var g = new McpToolGuard(Map.of("read", tool), Duration.ofMillis(400), 4, 1, 2)) {
            assertEquals(-32004, code(reply(g, call("1", "{}"))));
            assertTrue(interrupted.await(2, TimeUnit.SECONDS));
            assertEquals(-32001, code(reply(g, call("1", "{}"))));
        }
    }

    @Test void redactsHandlerFailureAndRefusesClosedPool() {
        try (var g = guard(args -> { throw new IllegalStateException("private-fixture"); })) {
            var response = reply(g, call("1", ARGS));
            assertEquals(-32603, code(response));
            assertFalse(response.toString().contains("private-fixture"));
            g.close();
            assertEquals(-32003, code(reply(g, call("2", ARGS))));
            assertEquals(1, calls.get());
        }
    }

    @Test void callerInterruptionRemainsObservable() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        var caller = new java.util.concurrent.atomic.AtomicReference<Thread>();
        try (var g = guard(args -> {
            entered.countDown();
            release.await();
            return "done";
        })) {
            var result = pool.submit(() -> {
                caller.set(Thread.currentThread());
                var r = reply(g, call("1", ARGS));
                assertTrue(Thread.currentThread().isInterrupted());
                return code(r);
            });
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            caller.get().interrupt();
            assertEquals(-32005, result.get(2, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test void boundedQueueRejectsOverflowAndCloseCancelsWaitingWork() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var callers = Executors.newFixedThreadPool(3);
        var completed = new java.util.concurrent.ExecutorCompletionService<Integer>(callers);
        var tool = new Tool(Map.of(), args -> {
            calls.incrementAndGet();
            entered.countDown();
            release.await();
            return "done";
        });
        try (var g = new McpToolGuard(Map.of("read", tool), Duration.ofSeconds(15), 4, 1, 3)) {
            var running = callers.submit(() -> code(reply(g, call("1", "{}"))));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            completed.submit(() -> code(reply(g, call("2", "{}"))));
            completed.submit(() -> code(reply(g, call("3", "{}"))));
            assertEquals(-32003, completed.poll(5, TimeUnit.SECONDS).get());
            g.close();
            assertEquals(-32003, completed.poll(5, TimeUnit.SECONDS).get());
            assertEquals(-32603, running.get(5, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
            callers.shutdownNow();
        }
    }
}
