# java-ai-engineering-lab

**中文** · 如果模型猜对了金额，却没看到工具返回值，这个答案算有依据吗？这组 Java 17 与 Spring AI 实验从这个问题出发，用七周时间验证工具调用、检索、故障恢复、路由和发布判定。离线实验只用本地数据和脚本化模型，无需 API Key。

**English** · If a model guesses the right amount without seeing the tool result, what counts as evidence? Seven Java 17 and Spring AI labs start with that question and build up to retrieval, recovery, routing and release decisions. Run the checks offline with local data and scripted models. No API key is required.

[架构演进 / Architecture](#architecture) · [每周实验 / Weekly guide](#weekly-guide) · [离线运行 / Quickstart](#quickstart) · [CI 草案 / Offline CI](.github/workflows/offline-ci.yml)

## Architecture

箭头表示学习顺序，各周可独立运行。**Each lab runs independently.** Follow the arrows from evidence to retrieval to release decisions.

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

## Weekly guide

| 周次 | 实验 / Lab | 要验证的问题 | 入口 / Start here |
| --- | --- | --- | --- |
| W01 | 证据绑定 / Trace binding | 金额相同，引用另一轮的结果能通过吗？ | [轨迹格式](experiments/w01-outcome-binding/adapter/README.md) · [TraceBinder](experiments/w01-outcome-binding/adapter/TraceBinder.java) |
| W02 | 消融回放 / Ablation replay | 隐藏工具结果后，猜对的答案如何计分？ | [5 × 4 矩阵](experiments/w02-ablation-replay/CONTRACT_LAB_W02.md) · [Grader](experiments/w02-ablation-replay/src/Grader.java) |
| W03 | 引用与工具 / RAG and MCP | 引用支持结论吗？工具请求符合约束吗？ | [CitationGrader](experiments/w03-rag-mcp/src/main/java/com/swentao/lab/w03/CitationGrader.java) · [McpToolGuard](experiments/w03-rag-mcp/src/main/java/com/swentao/lab/w03/McpToolGuard.java) |
| W04 | 混合检索 / Hybrid retrieval | BM25 与向量检索的排名如何融合？哪些片段能放进上下文？ | [HybridRagEngine](experiments/w04-hybrid-rag/src/main/java/com/swentao/lab/w04/HybridRagEngine.java) · [ContextPlanner](experiments/w04-hybrid-rag/src/main/java/com/swentao/lab/w04/ContextPlanner.java) |
| W05 | 工作流恢复 / Saga recovery | 进程中断后，如何避免重复执行已完成的操作？ | [DurableSaga](experiments/w05-saga-security/src/main/java/com/swentao/lab/w05/DurableSaga.java) · [ToolSandbox](experiments/w05-saga-security/src/main/java/com/swentao/lab/w05/ToolSandbox.java) |
| W06 | 路由与追踪 / Routing and tracing | 哪些故障允许切换模型？追踪记录能保留哪些字段？ | [MultiModelRouter](experiments/w06-routing-observability/src/main/java/com/swentao/lab/w06/MultiModelRouter.java) · [AgentTraceLedger](experiments/w06-routing-observability/src/main/java/com/swentao/lab/w06/AgentTraceLedger.java) |
| W07 | 发布判定 / Release gate | 总体指标稳定，但关键业务切片退化时，还能放行吗？ | [BaselineComparator](experiments/w07-eval-ci-gate/src/main/java/com/swentao/lab/w07/BaselineComparator.java) · [ReleaseGateCli](experiments/w07-eval-ci-gate/src/main/java/com/swentao/lab/w07/ReleaseGateCli.java) |

## Quickstart

Run the PowerShell commands below from the repository root. The W01 binding check and W02 replay need only JDK 17 and Python 3.10+. The W01 reference project and W03–W07 also need Maven with all dependencies and plugins cached locally.

从仓库根目录运行。准备 JDK 17（`java`、`javac`）和 Python 3.10+（仅标准库）。运行第二组命令前，确认 Maven 使用 JDK 17，且本地仓库已缓存各 POM 的父项目、依赖和构建插件。离线模式不会下载缺件。若出现 `Cannot access ... in offline mode`，先核对本地仓库路径和缓存对应的仓库或镜像 ID。

### 1. W01 绑定与 W02 合成回放

以下命令都会调用 JDK 编译并执行 Java。W02 没有 POM，需用 `unittest discover` 收集测试。

```powershell
python -B -X utf8 experiments/w01-outcome-binding/tests/verify.py
if ($LASTEXITCODE -ne 0) { throw "W01 绑定检查失败" }
python -B -X utf8 -m unittest discover -s experiments/w01-outcome-binding/tests -p 'test_*.py' -v
if ($LASTEXITCODE -ne 0) { throw "W01 标识边界检查失败" }
python -B -X utf8 -m unittest discover -s experiments/w02-ablation-replay/tests -p 'test_*.py' -v
if ($LASTEXITCODE -ne 0) { throw "W02 回放检查失败" }
```

W01 第一条命令应通过 23 项检查，包含故意改错一分钱的反例。第二条单独检查运行和调用标识的 0、1、64、65 位边界，验证更换标识后回显旧值会被拒绝。当前 CI 草案只运行 W01 绑定的第一条命令。W02 应运行 4 项测试，逐行核对冻结判词，覆盖 20 个矩阵单元及答案引用，并检出 8 个变异。

**猜对金额算有依据吗？** 看 [W02 的季度报表用例](experiments/w02-ablation-replay/tests/test_replay.py)。同一笔金额在两种条件下都能通过数值校验，只有能追溯到工具返回值的答案才通过整体验证。

| S1 回放条件 / Condition | 协议 / Protocol | 金额 / Amount | 依据 / Evidence | 总判定 / Verdict |
| --- | --- | --- | --- | --- |
| `full` | PASS | PASS | BOUND | GROUNDED_PASS |
| `no_tool_results` | PASS | PASS | UNVERIFIED | NOT_GROUNDED_PASS |

上表来自合成回放。历史真实调用的[公开摘要](experiments/w02-ablation-replay/original/w02-single-full/summary.md)保留原判词 `FAIL`。

### 2. W01 参考工程与 W03–W07

六个 Maven 工程共用同一组坐标，按模块独立运行。每个 `scripts/verify.py` 先运行 Python 回归测试，再执行 `mvn -o -B -ntp clean verify`，最后启动打包好的 JAR 并检查离线订单结果。若工具或缓存不在默认位置，可将下方 `$options` 设为 `@('--maven', $mavenPath, '--repo', $cachePath)`，两个变量分别指向本机 Maven 启动文件和已有缓存目录。

```powershell
$options = @()
$modules = @(
    'w01-outcome-binding/original/w01-ref/java-ai-engineering-lab/agent-context-lab'
    'w03-rag-mcp'
    'w04-hybrid-rag'
    'w05-saga-security'
    'w06-routing-observability'
    'w07-eval-ci-gate'
)
foreach ($module in $modules) {
    $week = $module.Substring(0, 3)
    python -B -X utf8 "experiments/$module/scripts/verify.py" --evidence-dir "evidence/$week" @options
    if ($LASTEXITCODE -ne 0) { throw "$week 离线验证失败" }
}
```

本版 JUnit 执行数按 `$modules` 顺序为 **31、82、63、115、63、68**。每个模块都包含 31 项公共测试。W03–W07 还应在 `target/surefire-reports/` 中看到对应的 `com.swentao.lab.wXX` 专属套件，失败、错误和跳过数均应为 0。

每次验证在 `evidence/<周次>/<运行目录>/` 保存命令、报告和启动记录。默认启动检查订单 A1001 为 `SHIPPED`、`modelCalls=0`、`toolCalls=1`。各周功能由测试覆盖，`exercise/` 下的填空模板供手动练习，初始自检允许失败。请勿提交本机证据、模型交互或凭据。

### Offline CI

[工作流草案](.github/workflows/offline-ci.yml)仅手动触发。选择可信提交，使用带 `offline-lab` 标签的一次性自托管运行器，预装上述工具链和 Maven 缓存。GitHub Actions 调度和检出需要连接 GitHub，检出后的校验离线执行。工作流不上传运行证据，也不执行发布。

Dispatch manually on a trusted ref with an ephemeral `self-hosted` runner labeled `offline-lab`. Preinstall `python`, JDK 17 and Maven with its local cache. After checkout, the checks run offline and publish no artifacts.
