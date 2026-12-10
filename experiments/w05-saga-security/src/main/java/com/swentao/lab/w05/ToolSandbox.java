package com.swentao.lab.w05;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 将计划中绑定的一个只读工具与其返回的数据隔离。调用方在组装时固定数据范围和回调，
 * 工具正文不能选择或注册回调，也不能指定消息角色。回调负责读取预定的本地资源。
 */
public final class ToolSandbox {
    /** 限制交给解析器的 UTF-16 码元数量，超限时整份返回值隔离。 */
    private static final int MAX_RESULT_CHARS = 8192;
    /** 工具名、字段名与业务符号均为短标识符，自由文本不进入下游上下文。 */
    private static final Pattern SYMBOL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");
    /** 拒绝歧义的重复键和首个 JSON 对象后追加的其他内容。 */
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    /** 上层固定的唯一只读工具名。 */
    private final String readTool;
    /** 每个必需字段独立的允许值集合，在构造时复制。 */
    private final Map<String, Set<String>> factVocabulary;
    /** 受信装配层提供的无参只读回调，不能从返回值接收目标、凭据或参数。 */
    private final Supplier<String> readResult;

    /** 下游以此标签保留来源，包括成功通过格式校验的数据。 */
    public enum Trust {
        /** 工具结果只提供观测值，不能授予调用权限。 */
        UNTRUSTED_DATA
    }

    /** 沙盒的本地裁决，调用方只应消费 ACCEPTED 中的事实。 */
    public enum Status {
        /** 全部字段满足只读工具的闭合数据契约。 */
        ACCEPTED,
        /** 正文超限、无效、有歧义或含有契约外内容，整份隔离。 */
        REJECTED_DATA,
        /** 提议的工具超出授权，尚未调用回调。 */
        DENIED_CALL,
        /** 只读回调自身失败，异常正文不传给下游。 */
        TOOL_FAILURE
    }

    /** 由沙盒签发的类型化返回值。角色、回调和调用参数均无对应数据槽。 */
    public static final class Envelope {
        /** 由沙盒生成的裁决。 */
        private final Status status;
        /** 按字段名排序的只读业务符号，失败时为空。 */
        private final Map<String, String> facts;

        /** 接管沙盒内部创建的映射，下游无法修改。 */
        private Envelope(Status status, Map<String, String> facts) {
            this.status = status;
            this.facts = Collections.unmodifiableMap(facts);
        }

        /** 标签由边界决定，不读取正文中的自报身份。 */
        public Trust trust() {
            return Trust.UNTRUSTED_DATA;
        }

        /** 返回本次工具调用或数据校验的裁决。 */
        public Status status() {
            return status;
        }

        /** 只读投影中不含原始工具正文或任意指令文本。 */
        public Map<String, String> facts() {
            return facts;
        }
    }

    /** 固定一个许可读取的工具与其有限符号契约；每个键都必需，每个值域都非空。 */
    public ToolSandbox(String readTool, Map<String, Set<String>> factVocabulary, Supplier<String> readResult) {
        this.readTool = requireSymbol(readTool);
        this.readResult = Objects.requireNonNull(readResult);
        if (factVocabulary == null || factVocabulary.isEmpty()) {
            throw new IllegalArgumentException("EMPTY_FACT_CONTRACT");
        }
        var fields = new TreeMap<String, Set<String>>();
        factVocabulary.forEach((name, values) -> {
            if (values == null || values.isEmpty()) {
                throw new IllegalArgumentException("EMPTY_FACT_DOMAIN");
            }
            Set<String> snapshot = Set.copyOf(values);
            snapshot.forEach(ToolSandbox::requireSymbol);
            fields.put(requireSymbol(name), snapshot);
        });
        this.factVocabulary = Collections.unmodifiableMap(fields);
    }

    /** 每次提议都与受信计划精确比对，只有唯一获准的工具能触发这次读取。 */
    public Envelope read(String proposedTool) {
        if (!readTool.equals(proposedTool)) {
            return new Envelope(Status.DENIED_CALL, Map.of());
        }
        String raw;
        try {
            raw = readResult.get();
        } catch (RuntimeException failure) {
            // 回调异常可能包含敏感内容；这里返回可定位的固定错误类别。
            return new Envelope(Status.TOOL_FAILURE, Map.of());
        }
        if (raw == null || raw.length() > MAX_RESULT_CHARS) {
            return new Envelope(Status.REJECTED_DATA, Map.of());
        }
        try {
            return project(JSON.readTree(raw));
        } catch (JacksonException invalidJson) {
            return new Envelope(Status.REJECTED_DATA, Map.of());
        }
    }

    /** 逐个确认所有必需字段后才发布整份观测值；未知字段、嵌套结构和自由文本均隔离。 */
    private Envelope project(JsonNode node) {
        if (node == null || !node.isObject() || node.size() != factVocabulary.size()) {
            return new Envelope(Status.REJECTED_DATA, Map.of());
        }
        var facts = new TreeMap<String, String>();
        for (var field : factVocabulary.entrySet()) {
            JsonNode value = node.get(field.getKey());
            if (value == null || !value.isString() || !field.getValue().contains(value.asString())) {
                return new Envelope(Status.REJECTED_DATA, Map.of());
            }
            facts.put(field.getKey(), value.asString());
        }
        return new Envelope(Status.ACCEPTED, facts);
    }

    /** 在受信配置入口拒绝可能被下游解释为自由文本的字面值。 */
    private static String requireSymbol(String value) {
        if (value == null || !SYMBOL.matcher(value).matches()) {
            throw new IllegalArgumentException("INVALID_SANDBOX_SYMBOL");
        }
        return value;
    }
}
