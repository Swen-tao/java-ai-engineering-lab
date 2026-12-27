package com.swentao.lab.w05;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** 单个只读 Agent 的生产入口：先验证本轮提议，再通过固定能力读取预授权资源。 */
public final class GuardedAgentRead {
    /** 受信装配层预先指定的唯一工具和资源。 */
    private final StructuredOutputController.Scope scope;
    /** 该 Agent 的结构校验及修复预算。 */
    private final StructuredOutputController controller;
    /** 唯一可达的只读工具与字段契约。 */
    private final ToolSandbox sandbox;

    /**
     * 两个依次发生的裁决。未发起工具调用时 observation 为空。
     * @param proposal 结构与作用域校验结果
     * @param observation 工具读取及投影结果，包括读取失败与数据隔离
     */
    public record Result(StructuredOutputController.Result proposal,
                         Optional<ToolSandbox.Envelope> observation) {}

    /** 固定读取能力。资源参数仅来自受信配置，读取器由调用方保证只读。 */
    public GuardedAgentRead(StructuredOutputController.Scope scope, int maxRepairs,
                            Map<String, Set<String>> factVocabulary, Function<String, String> readResource) {
        this.scope = Objects.requireNonNull(scope);
        Objects.requireNonNull(readResource);
        this.controller = new StructuredOutputController(scope, maxRepairs);
        this.sandbox = new ToolSandbox(scope.tool(), factVocabulary, () -> readResource.apply(scope.resource()));
    }

    /** 即使提议遭拒也保留判定原因；没有核准的作用域时，读取回调的调用次数为零。 */
    public Result run(StructuredOutputController.AttemptSource source) {
        var proposal = controller.run(source);
        if (proposal.accepted().isEmpty()) {
            return new Result(proposal, Optional.empty());
        }
        return new Result(proposal, Optional.of(sandbox.read(scope.tool())));
    }
}
