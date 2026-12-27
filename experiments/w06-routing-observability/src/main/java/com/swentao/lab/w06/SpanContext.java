package com.swentao.lab.w06;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 可跨调用传递的 W3C Trace Context v00。
 * @param traceId 整条链路共享的非零 128 位小写十六进制 ID
 * @param spanId 当前操作的非零 64 位小写十六进制 ID
 * @param flags 原样传递的一个字节标志，最低位表示采样
 */
public record SpanContext(String traceId, String spanId, int flags) {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern SPAN_ID = Pattern.compile("[0-9a-f]{16}");
    private static final Pattern HEADER = Pattern.compile("00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})");

    /** 独立构造与解析入站头使用同一组 ID 及标志位校验。 */
    public SpanContext {
        if (traceId == null || !TRACE_ID.matcher(traceId).matches() || traceId.equals("0".repeat(32))
                || spanId == null || !SPAN_ID.matcher(spanId).matches() || spanId.equals("0".repeat(16))
                || flags < 0 || flags > 255) {
            throw new IllegalArgumentException("Invalid span context");
        }
    }

    /** 创建启用采样的根上下文，分配新链路和新操作 ID。 */
    public static SpanContext root() {
        return new SpanContext(randomId(16), randomId(8), 1);
    }

    /** 分配本地操作 ID，继承父链路与采样标志。 */
    public SpanContext child() {
        return new SpanContext(traceId, randomId(8), flags);
    }

    /** 将当前操作作为下游调用的父节点写入 traceparent 头。 */
    public String traceparent() {
        return "00-" + traceId + "-" + spanId + "-" + HexFormat.of().toHexDigits((byte) flags);
    }

    /** 解析单个 v00 头，拒绝未知版本、非法长度和全零 ID；异常不回显输入。 */
    public static SpanContext parse(String header) {
        Matcher match = HEADER.matcher(header == null ? "" : header);
        if (!match.matches()) {
            throw new IllegalArgumentException("Invalid v00 traceparent");
        }
        return new SpanContext(match.group(1), match.group(2), Integer.parseInt(match.group(3), 16));
    }

    /** W3C 保留全零 ID；遇到该值时重新取样。 */
    private static String randomId(int bytes) {
        byte[] random = new byte[bytes];
        String id;
        do {
            RANDOM.nextBytes(random);
            id = HexFormat.of().formatHex(random);
        } while (id.equals("0".repeat(bytes * 2)));
        return id;
    }
}
