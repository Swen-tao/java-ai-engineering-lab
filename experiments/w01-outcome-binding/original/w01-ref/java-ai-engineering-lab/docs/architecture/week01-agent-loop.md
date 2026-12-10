# W01：Java 订单查询闭环

## 范围与状态

本轮只实现 Issue #2 的 Java 最小实验：Java 17、Spring Boot、Spring AI、Maven、JUnit 5。
真实模型入口已经准备；是否真实运行必须以 evidence 中的 mode、命令和输出判断。
本轮执行授权不包含模型 API 调用，不包含原始 Python 真机实验与 W02 五组消融。

## 调用关系

```mermaid
flowchart TD
    A["显式 live 开关与环境校验"] --> B["AgentService.ask"]
    B --> C["System 与用户消息"]
    C --> D["ChatModel.call，最多 3 次"]
    D --> E{"模型请求工具？"}
    E -->|是| F["白名单与参数校验"]
    F --> G["ToolCallingManager 执行 OrderLookupTool"]
    G --> H["Assistant 请求与 Tool Result 追加上下文"]
    H --> D
    E -->|否| I["依据工具事实验收最终答复"]
    I --> J["保存成功或失败证据"]
```

Spring AI 2.x 的 ChatModel 不自动执行工具。这里使用官方的 ToolCallingManager，显式控制轮次，便于观察第二次模型请求中是否存在第一次工具执行结果。
没有重新实现 JSON Schema 生成或反射调用机制，也没有引入通用 Agent 基类。

## 事实来源与最终答复

工具唯一数据：`A1001 / SHIPPED / 已发货`。System Prompt 不预填订单状态。
Tool Definition 描述用途，Schema 定义必填的字符串 `orderId`；业务工具再次检查格式。

模型自行选择工具并给出参数。服务执行后保留 Tool Call ID，使用 Spring AI 返回的完整 history 构造下一次 Prompt。
没有实际使用工具的回答，即使碰巧包含正确状态，也不会通过验收。

最终答复采用 W01 固定中文格式：`订单 {orderId} 当前状态为 {status}（{description}）。`
expected 文本由已执行工具的结果生成，再与模型答复核对；程序不替模型制造成功回答。
这会拒绝包含额外事实的输出，也可能拒绝含义正确的自由改写。这是当前单场景的明确取舍，不是通用语义事实校验器。

## 退出与失败边界

- 最多 3 次模型调用，包含首次调用；第 3 次仍请求工具时直接失败。
- 每次响应最多一个工具请求，工具名仅允许 `lookupOrder`。
- 工具异常直接终止，不转换成普通成功数据回填。
- 配置错误、API 失败、空响应、参数错误、无工具答复与答复不符合事实契约分别记录错误码。
- SDK 自动重试关闭，并用一次性请求体阻止传输层重放模型 POST 正文；这不代表限制所有 TCP/TLS 交换。没有单独的 API 连通测试，避免一次验证产生额外模型请求。
- 未取得 token、成本等数据记为 null，不能用测试夹具推断真实模型用量。

## PAIOS 复用价值

可以复用的是四项工程方法：工具输入契约、模型请求与工具执行的分离、有限轮次、可追溯且区分真实/离线的证据。
本模块没有 PAIOS 的身份、长期记忆、授权契约或生命周期治理能力，不形成 PAIOS 的运行基线。
未来接入时，PAIOS 仍负责 AI 个体身份与行动治理；SWENTAO 的商业授权、ACPL 的支付职责不进入本实验。

## 原始 Python 部分

本轮没有分析或运行 `bojieli/ai-agent-book/chapter1/context`，所以不提供冒称实测的 Python 调用链。
对应 W01 条目保持未完成，不能据本模块关闭整个 W01 Issue。

## 官方依据

- [Spring AI ChatModel Tool Calling](https://docs.spring.io/spring-ai/reference/api/tools/chatmodel-tool-calling.html)
- [Spring AI Tool Calling](https://docs.spring.io/spring-ai/reference/api/tools.html)
- [W01 任务书](https://github.com/Swen-tao/java-ai-engineering-lab/issues/2)
