package com.swentao.lab.tool;

import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class OrderLookupToolTest {
    private final OrderLookupTool tool = new OrderLookupTool();
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void returnsOnlyTheKnownOrderFacts() {
        var order = tool.lookup("A1001");
        assertAll(
                () -> assertEquals("A1001", order.orderId()),
                () -> assertEquals("SHIPPED", order.status()),
                () -> assertEquals("已发货", order.description()));
    }

    @Test
    void rejectsUnknownOrderWithoutInventingStatus() {
        assertThrows(OrderLookupTool.OrderNotFoundException.class, () -> tool.lookup("A9999"));
    }

    @Test
    void rejectsMissingOrMalformedOrderIds() {
        for (String id : new String[]{null, "", " ", "../A1001", "A1001\n", "a1001"}) {
            assertThrows(IllegalArgumentException.class, () -> tool.lookup(id));
        }
    }

    @Test
    void registeredSchemaAndCallbackUseTheOrderIdContract() {
        var callbacks = ToolCallbacks.from(tool);
        assertEquals(1, callbacks.length);
        var definition = callbacks[0].getToolDefinition();
        assertEquals("lookupOrder", definition.name());
        var schema = json.readTree(definition.inputSchema());
        assertEquals("string", schema.at("/properties/orderId/type").asString());
        assertEquals("orderId", schema.at("/required/0").asString());
        var result = json.readTree(callbacks[0].call("{\"orderId\":\"A1001\"}"));
        assertEquals("SHIPPED", result.get("status").asString());
        assertEquals("已发货", result.get("description").asString());
        assertEquals(3, result.size());
    }
}
