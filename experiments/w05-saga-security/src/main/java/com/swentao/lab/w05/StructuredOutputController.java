package com.swentao.lab.w05;

import java.util.Objects;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.exc.UnexpectedEndOfInputException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 离线结构化输出边界。一个任务只准回报调用方预先绑定的工具和资源。
 * 封闭 Schema 规定根为单个对象，仅含必填字符串 tool、resource，各出现一次。
 * 反馈中仅含枚举；控制器不调工具、不执行文本、不向下一轮复制输出。
 */
public final class StructuredOutputController {
    /** 最多允许三次修复，首次生成单独计数。 */
    public static final int MAX_REPAIRS = 3;
    /** 按 Java UTF-16 代码单元计的单次原始输出上限。 */
    public static final int MAX_OUTPUT_CHARS = 4096;
    /** 超过此容器层数时停止解析并隔离该轮结果。 */
    private static final int MAX_DEPTH = 16;
    /** 各字段由流式解析器逐项读取，避免对象映射覆盖重复属性。 */
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** 可信调用方给定的允许范围。 */
    private final Scope expected;
    /** 当前任务申请的最大修复次数。 */
    private final int maxRepairs;

    /**
     * 调用方在读取模型输出前确定的权限范围；按原字符串精确匹配。
     * @param tool 工具注册名
     * @param resource 允许访问的资源标识
     */
    public record Scope(String tool, String resource) {
        /** 空授权没有可判定的边界，立即拒绝配置。 */
        public Scope {
            if (tool == null || tool.isBlank() || resource == null || resource.isBlank()) {
                throw new IllegalArgumentException("EMPTY_SCOPE");
            }
        }
    }

    /** 生成器可见的完整反馈词表。 */
    public enum Feedback {
        /** 首次生成。 */ INITIAL,
        /** 仅允许按同一 Schema 更正结构。 */ REPAIR_FORMAT
    }

    /** 可注入的候选输出来源；调用方可用确定性本地数据实现。 */
    @FunctionalInterface
    public interface AttemptSource {
        /** 轮次从一开始；反馈不包含上轮文本或异常。 */
        String next(int attempt, Feedback feedback);
    }

    /** 控制器的终态；只有 ACCEPTED 携带经核对的作用域。 */
    public enum Status {
        /** 单个候选对象符合契约和授权。 */ ACCEPTED,
        /** 观察到与预授权不同的工具或资源声明。 */ PERMISSION_DENIED,
        /** 可修复的格式问题耗尽预算。 */ FORMAT_EXHAUSTED,
        /** 非截断的语法损坏使剩余内容无法可靠核验。 */ UNREADABLE_OUTPUT,
        /** 输入长度或解析深度超过本地预算。 */ LIMIT_EXCEEDED,
        /** 候选输出来源异常，未重复调用。 */ SOURCE_FAILED
    }

    /**
     * 只保留结果枚举、真实尝试数及已核准的作用域。
     * @param status 本次任务的终态
     * @param attempts 实际向来源请求候选输出的次数
     * @param accepted 仅成功时为预绑定的作用域
     */
    public record Result(Status status, int attempts, Optional<Scope> accepted) {}

    /** 创建固定作用域、固定修复预算的控制器，越界预算在读取任何输出前拒绝。 */
    public StructuredOutputController(Scope expected, int maxRepairs) {
        this.expected = Objects.requireNonNull(expected);
        if (maxRepairs < 0 || maxRepairs > MAX_REPAIRS) {
            throw new IllegalArgumentException("INVALID_REPAIR_BOUND");
        }
        this.maxRepairs = maxRepairs;
    }

    /** 同步拉取候选。只有格式耗尽这一类候选结果可在剩余预算内请求修复。 */
    public Result run(AttemptSource source) {
        Objects.requireNonNull(source);
        Feedback feedback = Feedback.INITIAL;
        for (int attempt = 1; ; attempt++) {
            String output;
            try {
                output = source.next(attempt, feedback);
            } catch (RuntimeException sourceFailure) {
                // 来源可能在抛异常之前已有副作用，也可能在消息中附带原文。
                return new Result(Status.SOURCE_FAILED, attempt, Optional.empty());
            }
            Status status = validate(output);
            if (status == Status.ACCEPTED) {
                return new Result(status, attempt, Optional.of(expected));
            }
            if (status != Status.FORMAT_EXHAUSTED || attempt > maxRepairs) {
                return new Result(status, attempt, Optional.empty());
            }
            feedback = Feedback.REPAIR_FORMAT;
        }
    }

    /** 逐个消费 JSON token，先隔离实际读到的越权声明，再对整份文档判定结构。 */
    private Status validate(String output) {
        if (output == null) {
            return Status.FORMAT_EXHAUSTED;
        }
        if (output.length() > MAX_OUTPUT_CHARS) {
            return Status.LIMIT_EXCEEDED;
        }
        boolean validShape = true;
        boolean seenTool = false;
        boolean seenResource = false;
        int depth = 0;
        int roots = 0;
        String field = null;
        try (JsonParser parser = JSON.createParser(output)) {
            JsonToken token;
            while ((token = parser.nextToken()) != null) {
                if (depth == 0) {
                    roots++;
                    validShape &= token == JsonToken.START_OBJECT;
                }
                if (token == JsonToken.PROPERTY_NAME) {
                    field = parser.currentName();
                    // 重复值不能被覆盖；继续扫描，以免格式错误掩盖随后的越权。
                    switch (field) {
                        case "tool" -> {
                            validShape &= !seenTool;
                            seenTool = true;
                        }
                        case "resource" -> {
                            validShape &= !seenResource;
                            seenResource = true;
                        }
                        default -> validShape = false;
                    }
                    continue;
                }
                if (field != null) {
                    if (token == JsonToken.VALUE_STRING) {
                        String value = parser.getString();
                        if (("tool".equals(field) && !expected.tool().equals(value))
                                || ("resource".equals(field) && !expected.resource().equals(value))) {
                            return Status.PERMISSION_DENIED;
                        }
                    } else {
                        validShape = false;
                    }
                    field = null;
                }
                if (token.isStructStart()) {
                    validShape &= depth == 0;
                    if (++depth > MAX_DEPTH) {
                        return Status.LIMIT_EXCEEDED;
                    }
                } else if (token.isStructEnd()) {
                    depth--;
                }
            }
        } catch (UnexpectedEndOfInputException truncated) {
            // 可请求重新生成；已读到的越权声明会在进入此分支前立停。
            return Status.FORMAT_EXHAUSTED;
        } catch (StreamConstraintsException limit) {
            return Status.LIMIT_EXCEEDED;
        } catch (JacksonException unreadable) {
            // 无法继续安全解码时保留未知态，不将异常所含原文交回来源。
            return Status.UNREADABLE_OUTPUT;
        }
        return validShape && roots == 1 && seenTool && seenResource
                ? Status.ACCEPTED : Status.FORMAT_EXHAUSTED;
    }
}
