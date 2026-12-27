package com.swentao.lab.w06;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 用合成维度和单调时钟核实线格式、因果链、隐私投影及统计的反例。 */
class AgentTraceLedgerTest {
    @Test
    void propagatesWireFlagsAndDirectParentAcrossLedgerBoundary() {
        String wire = "00-1234567890abcdef1234567890abcdef-0123456789abcdef-a2";
        SpanContext upstream = SpanContext.parse(wire);
        assertEquals(wire, upstream.traceparent());
        var ledger = new AgentTraceLedger();
        SpanContext parent = upstream;
        for (String name : List.of("router", "model", "fallback", "tool")) {
            SpanContext span = ledger.startChild(SpanContext.parse(parent.traceparent()), name, Map.of());
            assertEquals(upstream.traceId(), span.traceId());
            assertEquals(0xa2, span.flags());
            assertNotEquals(parent.spanId(), span.spanId());
            assertEquals(span, SpanContext.parse(span.traceparent()));
            ledger.end(span, "ok", BigDecimal.ZERO);
            var record = ledger.spans().get(ledger.spans().size() - 1);
            assertEquals(span, record.context());
            assertEquals(parent.spanId(), record.parentSpanId());
            assertEquals(name, record.name());
            parent = span;
        }
        SpanContext local = ledger.startRoot("router", Map.of());
        assertTrue(local.traceparent().matches("00-[0-9a-f]{32}-[0-9a-f]{16}-01"));
        assertNotEquals(local.traceId(), upstream.traceId());
        ledger.end(local, "ok", BigDecimal.ZERO);
        assertNull(ledger.spans().get(4).parentSpanId());
    }

    @Test
    void rejectsMalformedTraceparentAndZeroIdentifiers() {
        String trace = "a".repeat(32);
        String span = "b".repeat(16);
        String header = "00-" + trace + "-" + span + "-00";
        assertEquals(header, SpanContext.parse(header).traceparent());
        for (String malformed : List.of(
                header.replace(trace, "0".repeat(32)), header.replace(span, "0".repeat(16)),
                header.replace(trace, trace.substring(1)), header.replace(span, span + "a"),
                "ff" + header.substring(2), "01" + header.substring(2), header + "-extra",
                header.toUpperCase(java.util.Locale.ROOT), header + "\n", header.substring(0, 54),
                header.substring(0, 53) + "zx")) {
            assertThrows(IllegalArgumentException.class, () -> SpanContext.parse(malformed));
        }
        assertThrows(IllegalArgumentException.class, () -> SpanContext.parse(null));
        assertThrows(IllegalArgumentException.class, () -> new SpanContext(trace, span, -1));
        assertThrows(IllegalArgumentException.class, () -> new SpanContext(trace, span, 256));
    }

    @Test
    void scrubsSensitiveAttributesBeforeStorageAndReporting() {
        var ledger = new AgentTraceLedger();
        List<String> sensitive = List.of("Bearer fixtureOnly", "bEaReR.fixtureOnly", "sk-synthetic-key",
                "password=hunter", "pwd:hunter", "passphrase:fixture", "access_token:fixture",
                "appClientSecret:hunter", "C:\\fixture\\config", "D:/fixture/config",
                "\\\\node\\share\\fixture", "/private/fixture", "read /etc/fixture",
                "open-a7755aa5/etc/fixture", "\"/private/fixture\"", "密码:合成口令",
                "prefix.sk-synthetic-key", "ready\r\nX-Test");
        for (String value : sensitive) {
            Map<String, String> attrs = Map.of("model", value, "tenant", "lab",
                    "prompt", "PRIVATE_BODY", "response", "PRIVATE_RESPONSE", "db.password", "PRIVATE_PASSWORD",
                    value, "PRIVATE_KEY_NAME");
            SpanContext ctx = ledger.startRoot(value, attrs);
            ledger.end(ctx, value, BigDecimal.ONE);
        }
        for (var row : ledger.spans()) {
            assertEquals(Map.of("model", "[REDACTED]", "tenant", "lab"), row.attributes());
            assertEquals("[REDACTED]", row.name());
            assertEquals("[REDACTED]", row.outcome());
        }
        assertEquals(Set.of(new AgentTraceLedger.CostKey("lab", "[REDACTED]")),
                ledger.report().costByTenantModel().keySet());
        var attrs = new HashMap<>(Map.of("model", "vendor/task-small", "tenant", "ask-tools"));
        SpanContext clean = ledger.startRoot("mask-summary", attrs);
        attrs.put("model", "replaced");
        ledger.end(clean, "ok", BigDecimal.ONE);
        var safe = ledger.spans().get(sensitive.size());
        assertEquals(Map.of("model", "vendor/task-small", "tenant", "ask-tools"), safe.attributes());
        assertEquals("mask-summary", safe.name());
    }

    @Test
    void tokenAssignmentsCannotPartitionReportsOrReachCompletedSpans() {
        var ledger = new AgentTraceLedger(() -> 0L);
        var fields = List.of("token", "ID_TOKEN", "X-Auth-Token", "appSessionToken");
        for (String field : fields) {
            String value = field + ":fixture";
            var ctx = ledger.startRoot(value, Map.of("tenant", value, "model", value));
            ledger.end(ctx, value, BigDecimal.ONE);
        }
        String masked = "[REDACTED]";
        for (var span : ledger.spans()) {
            assertEquals(masked, span.name());
            assertEquals(masked, span.outcome());
            assertEquals(Map.of("tenant", masked, "model", masked), span.attributes());
        }
        var report = ledger.report();
        assertEquals(Map.of(masked, new AgentTraceLedger.Latency(fields.size(), 0, 0, 0)),
                report.latencyByOperation());
        assertEquals(Map.of(new AgentTraceLedger.CostKey(masked, masked),
                new AgentTraceLedger.CostSummary(BigDecimal.valueOf(fields.size()), 0)), report.costByTenantModel());

        var clean = ledger.startRoot("token-count", Map.of("model", "vendor/token-small"));
        ledger.end(clean, "ok", BigDecimal.ZERO);
        assertEquals("token-count", ledger.spans().get(fields.size()).name());
        assertEquals("vendor/token-small", ledger.spans().get(fields.size()).attributes().get("model"));
    }

    @Test
    void usesNearestRankForUnorderedDurationsAndSeparatesOperations() {
        var clock = new AtomicLong();
        var ledger = new AgentTraceLedger(clock::get);
        for (int duration = 101; duration > 0; duration--) {
            var model = ledger.startRoot("model", Map.of());
            clock.addAndGet(duration);
            ledger.end(model, "ok", BigDecimal.ZERO);
        }
        var tool = ledger.startRoot("tool", Map.of());
        ledger.end(tool, "ok", BigDecimal.ZERO);
        ledger.startRoot("pending", Map.of());
        var report = ledger.report();
        assertEquals(new AgentTraceLedger.Latency(101, 51, 96, 100), report.latencyByOperation().get("model"));
        assertEquals(new AgentTraceLedger.Latency(1, 0, 0, 0), report.latencyByOperation().get("tool"));
        assertEquals(List.of("model", "tool"), new ArrayList<>(report.latencyByOperation().keySet()));
    }

    @Test
    void attributesExactDecimalCostsAndCountsUnknownReceipts() {
        var ledger = new AgentTraceLedger();
        cost(ledger, "b", "alpha", "0.1");
        cost(ledger, "a", "alpha", "9007199254740993.00001");
        cost(ledger, "b", "beta", "2");
        cost(ledger, "b", "alpha", "0.2");
        cost(ledger, "b", "alpha", null);
        var report = ledger.report();
        assertEquals(new AgentTraceLedger.CostSummary(new BigDecimal("9007199254740995.30001"), 1), report.total());
        var aAlpha = new AgentTraceLedger.CostKey("a", "alpha");
        var bAlpha = new AgentTraceLedger.CostKey("b", "alpha");
        var bBeta = new AgentTraceLedger.CostKey("b", "beta");
        assertEquals(List.of(aAlpha, bAlpha, bBeta), new ArrayList<>(report.costByTenantModel().keySet()));
        assertEquals(new AgentTraceLedger.CostSummary(new BigDecimal("0.3"), 1), report.costByTenantModel().get(bAlpha));
        assertEquals(new AgentTraceLedger.CostSummary(new BigDecimal("2"), 0), report.costByTenantModel().get(bBeta));
        assertNull(ledger.spans().get(4).costMicros());
    }

    /** 给一个本地模型操作登记已知或未知的合成费用。 */
    private void cost(AgentTraceLedger ledger, String tenant, String model, String decimal) {
        var ctx = ledger.startRoot("model", Map.of("tenant", tenant, "model", model));
        ledger.end(ctx, "done", decimal == null ? null : new BigDecimal(decimal));
    }

    @Test
    void refusesDuplicateAndInvalidCompletionsWithoutChangingSnapshots() {
        var clock = new AtomicLong(15);
        var ledger = new AgentTraceLedger(clock::get);
        SpanContext ctx = ledger.startRoot("model", Map.of("model", "stable"));
        var before = ledger.spans();
        var empty = ledger.report();
        assertTrue(empty.latencyByOperation().isEmpty());
        assertTrue(empty.costByTenantModel().isEmpty());
        assertEquals(new AgentTraceLedger.CostSummary(BigDecimal.ZERO, 0), empty.total());
        assertThrows(IllegalArgumentException.class, () -> ledger.end(ctx, "ok", new BigDecimal("-0.1")));
        clock.set(13);
        assertThrows(IllegalStateException.class, () -> ledger.end(ctx, "ok", BigDecimal.ONE));
        assertTrue(ledger.spans().isEmpty());
        clock.set(20);
        ledger.end(ctx, "ok", BigDecimal.ONE);
        assertThrows(IllegalStateException.class, () -> ledger.end(ctx, "again", BigDecimal.TEN));
        assertThrows(IllegalStateException.class, () -> ledger.end(SpanContext.root(), "unknown", BigDecimal.TEN));
        assertTrue(before.isEmpty());
        var after = ledger.spans();
        assertEquals(1, after.size());
        assertEquals(5, after.get(0).durationNanos());
        assertEquals(BigDecimal.ONE, after.get(0).costMicros());
        assertThrows(UnsupportedOperationException.class, after::clear);
        assertThrows(UnsupportedOperationException.class, after.get(0).attributes()::clear);
        assertThrows(UnsupportedOperationException.class, ledger.report().latencyByOperation()::clear);
    }
}
