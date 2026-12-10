# java-ai-engineering-lab
Hands-on Java AI engineering lab for Spring AI, LangChain4j, RAG, Agents, MCP, evaluation, observability, and production-ready LLM application patterns.

## W01 本地实验交付（2026-11-30 新增）

[agent-context-lab](agent-context-lab/README.md) 是唯一新增模块：Java 17 + Spring Boot + Spring AI 订单查询实验。
默认运行不调用模型 API；确定性测试与真实模型入口分开。此交付是隔离工作副本，未提交 GitHub。

- [运行说明](agent-context-lab/README.md)
- [调用链与 PAIOS 复用边界](docs/architecture/week01-agent-loop.md)
- [Java 学习笔记](docs/learning-notes/week01-agent-foundation.md)
- [原始仓库基线](BASELINE.json)
- [实际证据](evidence/w01-agent-foundation/)

W01 整体仍有原始 Python 实验与真实模型验证未完成；不能据离线测试关闭 Issue #2。
