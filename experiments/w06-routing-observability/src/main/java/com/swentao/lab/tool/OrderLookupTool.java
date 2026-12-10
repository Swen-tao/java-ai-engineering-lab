package com.swentao.lab.tool;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** W01 唯一业务工具：只读查询固定订单夹具。 */
public class OrderLookupTool {
    @Tool(name = "lookupOrder", description = "根据订单号查询订单真实状态；只返回订单号、状态和中文状态描述，不含物流或预计送达信息。")
    public OrderResult lookup(@ToolParam(description = "订单号，例如 A1001") String orderId) {
        if (orderId == null || !orderId.matches("A[0-9]{4}")) {
            throw new IllegalArgumentException("INVALID_ORDER_ID: 订单号必须是 A 加四位数字");
        }
        if (!"A1001".equals(orderId)) {
            throw new OrderNotFoundException();
        }
        return new OrderResult("A1001", "SHIPPED", "已发货");
    }

    public record OrderResult(String orderId, String status, String description) {}

    public static final class OrderNotFoundException extends IllegalArgumentException {
        public OrderNotFoundException() {
            super("ORDER_NOT_FOUND: 未查询到该订单");
        }
    }
}
