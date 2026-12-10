# W01 Java 实验学习笔记

本文件是 Java 订单查询模块的学习说明；原书阅读、原始 Python 源码分析与真实模型结论没有在本轮完成。

## 三个组成

LLM 决定是否调用查询工具，并把工具结果转为用户可读答复。上下文携带当前问题、已发生的工具调用和结果。工具从业务数据中提供订单事实。
模型“说订单已发货”和工具“返回该订单已发货”不是同一层证据。

## Tool Calling 四步

1. 应用把工具名称、用途和参数 Schema 发给模型。
2. 模型返回包含工具名与参数的 Tool Call。
3. 应用校验请求并执行工具，得到 Tool Result。
4. 应用把结果连同调用 ID 回填，模型再给出最终回答。

在 Spring AI 中，`@Tool` 与 `@ToolParam` 经 `ToolCallbacks.from(...)` 产生定义和执行回调；`ToolCallingManager` 负责执行并返回 conversationHistory。

## 静态前缀与动态轨迹

静态前缀是本轮固定的 System Prompt、工具定义和约束；动态轨迹是用户消息、模型 Tool Call、工具结果及最终答复。
第二轮缺失 Tool Result 时，模型就没有收到业务事实。离线测试明确检查该边界，但不证明真实模型必定选择工具。

## ReAct、工作流与 Harness

可观察的循环为请求模型、执行动作、读入观察结果、继续请求或退出。实验不记录或要求模型内部思维链。
本例的工具、轮次、任务和验收规则均固定，属于范围受限的 Agent 执行流程，不是开放式自主系统。

Harness 的 Context 对应消息构建；Tools 对应 OrderLookupTool；Constrain 对应白名单和调用上限；Verify 对应测试与答复验收；Correct 在本轮没有实现自动修复循环，错误直接保留证据并停止。

## 尚未验证的问题

- 指定真实模型能否在此 Prompt 下自动选择工具并正确填写 A1001。
- 模型是否稳定遵守最终答复格式，以及实际 token、延迟、成本。
- 原始 Python 实验是否可复现，及五组上下文消融是否支持原作者结论。
- 未来真实订单系统的用户身份、租户隔离和查询权限如何接入；本轮固定夹具不代表这些能力已具备。

## 参考

- [W01 任务书](https://github.com/Swen-tao/java-ai-engineering-lab/issues/2)
- [Spring AI 工具调用](https://docs.spring.io/spring-ai/reference/api/tools.html)
- [Java 实验架构说明](../architecture/week01-agent-loop.md)
