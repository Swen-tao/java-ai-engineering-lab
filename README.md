<div align="center">

# java-ai-engineering-lab

**如果模型猜对了金额，却没看到工具返回值，这个答案算有依据吗？**  
<sub>7 周可离线复现的 Java 17 / Spring AI 工程实验台：从证据绑定、消融回放、混合检索与 MCP 护栏，到 Saga 恢复、多模型路由与发布门禁。无需 API Key。</sub>

<p>
  <img src="https://img.shields.io/badge/Java-17-4E6E73?style=flat-square" alt="Java 17">
  <img src="https://img.shields.io/badge/Spring%20AI-Offline%20Lab-234E52?style=flat-square" alt="Spring AI Offline Lab">
  <img src="https://img.shields.io/badge/JUnit-429%20Pass-2A614B?style=flat-square" alt="JUnit 429 Pass">
  <img src="https://img.shields.io/badge/License-Apache--2.0-64748B?style=flat-square" alt="License Apache-2.0">
</p>

<p>
  <a href="#为什么做这个项目">为什么做</a> ·
  <a href="#效果与核心对照">核心对照</a> ·
  <a href="#和同类教程怎么选">对比</a> ·
  <a href="#支持范围与每周实验">7 周实验</a> ·
  <a href="#工作原理">架构演进</a> ·
  <a href="#隐私与边界">边界</a> ·
  <a href="#30-秒快速体验">快速体验</a> ·
  <a href="docs/operations.md">完整运维与命令</a>
</p>

</div>

---

## 为什么做这个项目？

- **“答对了”不等于“有依据”**：很多 AI 演示只核对输出数值或 JSON 格式，模型哪怕没看到工具返回值、纯靠猜测蒙对金额也能过关。
- **生产问题藏在边界里**：真正上线时最常翻车的不是 Prompt 写法，而是工具参数越界、中断后重复扣款/下单、模型故障盲目重试与关键切片悄悄退化。
- **教程跑不起来或依赖昂贵 API**：多数示例强绑定云端密钥且缺少可重复的离线回归套件，改完代码无法确认有没有引入退化。

---

## 效果与核心对照

以 [W02 季度报表消融用例](experiments/w02-ablation-replay/tests/test_replay.py) 为例：同一笔金额在两种条件下都能通过格式与数值校验，**但只有真正绑定工具返回值的答案才能通过整体验证**：

| S1 回放条件 / Condition | 协议 / Protocol | 金额 / Amount | 依据 / Evidence | 总判定 / Verdict |
| --- | --- | --- | --- | --- |
| `full` | PASS | PASS | BOUND | **`GROUNDED_PASS`** |
| `no_tool_results` | PASS | PASS | UNVERIFIED | **`NOT_GROUNDED_PASS`** |

> 上表来自确定性离线合成回放；历史真实调用的[公开摘要](experiments/w02-ablation-replay/original/w02-single-full/summary.md)保留原判词 `FAIL`。

---

## 和同类教程怎么选？

| 类型 | 核心强项 | 与本实验台的差异 |
| --- | --- | --- |
| **官方 Spring AI / LangChain4j 示例** | 快速演示单个 API 怎么接入调用 | 偏 API 用法展示；本仓聚焦**跨模块工程契约、故障恢复与发布判定** |
| **Notebook / Python 评测脚本** | 迭代快、生态丰富 | 本仓面向 **Java 17 后端工程落地**，提供 Maven 模块、JUnit 回归与离线验证脚本 |
| **`java-ai-engineering-lab`** | **全离线可复现 + 证据分离判分 + 变异反例守卫** | **适合想把 LLM 应用做成“有据可查、可恢复、可卡口”的 Java 工程师** |

---

## 支持范围与每周实验

各周实验彼此独立，也可按演进顺序推进：

| 周次 | 实验 / Lab | 要验证的核心工程问题 | 代码与规格入口 |
| --- | --- | --- | --- |
| **W01** | 证据绑定 / Trace binding | 金额相同，引用另一轮的结果能通过吗？ | [轨迹格式](experiments/w01-outcome-binding/adapter/README.md) · [TraceBinder](experiments/w01-outcome-binding/adapter/TraceBinder.java) |
| **W02** | 消融回放 / Ablation replay | 隐藏工具结果后，猜对的答案如何计分？ | [5 × 4 矩阵](experiments/w02-ablation-replay/CONTRACT_LAB_W02.md) · [Grader](experiments/w02-ablation-replay/src/Grader.java) |
| **W03** | 引用与工具 / RAG and MCP | 引用支持结论吗？工具请求符合约束吗？ | [CitationGrader](experiments/w03-rag-mcp/src/main/java/com/swentao/lab/w03/CitationGrader.java) · [McpToolGuard](experiments/w03-rag-mcp/src/main/java/com/swentao/lab/w03/McpToolGuard.java) |
| **W04** | 混合检索 / Hybrid retrieval | BM25 与向量排名如何融合？如何分配上下文预算？ | [HybridRagEngine](experiments/w04-hybrid-rag/src/main/java/com/swentao/lab/w04/HybridRagEngine.java) · [ContextPlanner](experiments/w04-hybrid-rag/src/main/java/com/swentao/lab/w04/ContextPlanner.java) |
| **W05** | 工作流恢复 / Saga recovery | 进程中断后，如何避免重复执行已完成操作？ | [DurableSaga](experiments/w05-saga-security/src/main/java/com/swentao/lab/w05/DurableSaga.java) · [ToolSandbox](experiments/w05-saga-security/src/main/java/com/swentao/lab/w05/ToolSandbox.java) |
| **W06** | 路由与追踪 / Routing & tracing | 哪些故障允许切模型？追踪账本保留哪些脱敏字段？ | [MultiModelRouter](experiments/w06-routing-observability/src/main/java/com/swentao/lab/w06/MultiModelRouter.java) · [AgentTraceLedger](experiments/w06-routing-observability/src/main/java/com/swentao/lab/w06/AgentTraceLedger.java) |
| **W07** | 发布判定 / Release gate | 总体指标稳定但关键业务切片退化，还能放行吗？ | [BaselineComparator](experiments/w07-eval-ci-gate/src/main/java/com/swentao/lab/w07/BaselineComparator.java) · [ReleaseGateCli](experiments/w07-eval-ci-gate/src/main/java/com/swentao/lab/w07/ReleaseGateCli.java) |

---

## 工作原理

```mermaid
flowchart LR
  subgraph evidence["答案依据 · Evidence"]
    direction TB
    W01["W01 · 工具调用绑定<br/>核对运行、调用与返回值"]
    W02["W02 · 上下文消融<br/>分开判定协议、答案与依据"]
    W01 --> W02
  end
  subgraph retrieval["检索与工具 · Retrieval"]
    direction TB
    W03["W03 · RAG 与 MCP<br/>核对引用、工具参数与预算"]
    W04["W04 · 混合检索<br/>融合排名并分配上下文"]
    W03 --> W04
  end
  subgraph operations["运行与评测 · Operations"]
    direction TB
    W05["W05 · Saga 工作流<br/>从检查点恢复或执行补偿"]
    W06["W06 · 多模型路由<br/>按能力筛选，临时故障回退"]
    W07["W07 · 发布判定<br/>比较基线与关键切片"]
    W05 --> W06 --> W07
  end
  evidence --> retrieval --> operations
```

---

## 隐私与边界

| 维度 | 说明 |
| --- | --- |
| **会读取什么** | 仅读取仓库内合成测试夹具、本地离线数据与脚本化模型输出 |
| **绝不读取或提交什么** | 不需要真实 API Key；严禁提交本机 `evidence/` 产物、真实模型交互或个人凭据 |
| **数据存放在哪** | 验证产物仅写入本地被忽略的 `evidence/<周次>/` 目录，离线 CI 草案不上传制品 |
| **会不会越权联网** | 主验证全部离线运行（Maven `-o` 离线模式，默认 `modelCalls=0`） |

---

## 30 秒快速体验

只需本机 **JDK 17** 与 **Python 3.10+（仅标准库）**，无需 Maven 缓存、无需 API Key，即可在仓根跑通 W01 证据绑定（含反例）与 W02 消融回放（20 单元 + 8 变异）：

```powershell
python -B -X utf8 experiments/w01-outcome-binding/tests/verify.py; python -B -X utf8 -m unittest discover -s experiments/w02-ablation-replay/tests -p 'test_*.py' -v
```

| 使用场景 | 所需环境 | 详细命令 |
| --- | --- | --- |
| **W01 绑定 & W02 消融回放** | JDK 17 + Python 3.10+ | 上方命令即跑（含标识边界扩展检查见运维手册） |
| **W01 参考工程 & W03–W07 全量 429 JUnit** | + Maven 本地离线缓存 | [docs/operations.md](docs/operations.md) |

---

## 非目标与已知限制

- **非目标**：不提供开箱即用的生产聊天产品、前端 UI 或云端托管部署脚本。
- **已知限制**：W01 参考工程与 W03–W07 离线构建要求本机 Maven 仓库已预先缓存父 POM、依赖与插件；各周 `exercise/` 下为供手动练习的填空模板，初始自检允许失败。

## 深入文档与许可

- [实验设计与工程边界（DESIGN.md）](DESIGN.md) · [完整运行与离线 CI 手册（docs/operations.md）](docs/operations.md) · [CI 草案模板](docs/ci/offline-ci.yml.example) · [变更日志（CHANGELOG.md）](CHANGELOG.md)
- 基于 [LICENSE](LICENSE)（Apache License 2.0）开源。
