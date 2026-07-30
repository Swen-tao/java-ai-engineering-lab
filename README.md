# java-ai-engineering-lab

Hands-on Java AI engineering lab for Spring AI, LangChain4j, RAG, Agents, MCP, evaluation, observability, and production-ready LLM application patterns.

## 项目定位

本仓库用于积累 **Java 优先的 AI 应用工程实验、技术调研和可验证作品**。所有内容以可复现的工程问题、隔离的 PoC 和有证据的结论为核心，不以堆叠空项目为目标。

## 学习目标

- 掌握 Java 生态中构建 AI 应用的核心框架与工程模式；
- 用独立实验验证架构、工具和第三方项目的真实能力；
- 沉淀可复现的测试过程、限制条件和技术决策；
- 形成面向企业级 LLM 应用的安全、可观测和成本意识。

## 当前关注方向

- Spring AI
- LangChain4j
- RAG
- Agent
- Tool Calling
- MCP
- LLM Evaluation
- Observability
- Cost Control
- Coding Agent
- 企业级 LLM 应用工程

## 目录结构

```text
java-ai-engineering-lab/
├── README.md
├── docs/
│   ├── github-project-research/
│   ├── architecture-notes/
│   └── learning-log/
├── spring-ai/
│   ├── tool-calling-demo/
│   ├── structured-output-demo/
│   └── advisor-demo/
├── rag/
│   ├── basic-rag/
│   ├── hybrid-search/
│   └── rag-evaluation/
├── agent/
│   ├── single-agent/
│   ├── multi-agent/
│   └── human-in-the-loop/
├── mcp/
│   ├── java-mcp-server/
│   └── spring-ai-mcp-client/
├── llmops/
│   ├── prompt-versioning/
│   ├── token-cost/
│   └── observability/
└── coding-agent/
    ├── repository-map-poc/
    └── code-review-poc/
```

## Demo README 规范

每个 Demo 先用统一 README 记录实验边界；在实际代码和运行证据出现前，不填写虚构结果。统一章节为：

1. 解决的问题
2. 技术架构
3. 启动方式
4. 关键代码
5. 测试方式
6. 实验结果
7. 已知限制
8. 适合场景
9. 不适合场景

## 实验工作流

发现问题 → 调研项目 → 建立独立 PoC → 运行验证 → 记录结论 → 决定采用、观察或放弃

## 安全边界

- 不提交公司代码；
- 不提交银行业务代码；
- 不提交用户隐私数据；
- 不提交 API Key、Token 和密码；
- 不直接复制许可证不兼容的第三方源码；
- 第三方项目先调研，再隔离验证。

## 当前 PoC

- `code-review-graph`：已完成 CLI 隔离验证；结论为“需要与其他代码图谱工具进一步对比”。详见 [PoC 结果](docs/github-project-research/code-review-graph/POC_RESULT.md) 与 [Codex MCP 集成建议](docs/github-project-research/code-review-graph/CODEX_MCP_INTEGRATION_PROPOSAL.md)。

## License

本项目采用 [Apache License 2.0](LICENSE)。
