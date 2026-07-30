# code-review-graph PoC 结果

## 1. 执行摘要

- 审查日期：2026-07-30（Asia/Shanghai）。
- CLI PoC 状态：已完成。`code-review-graph` 2.3.7 已安装到仓库内独立虚拟环境，Aeviter 图谱已在外置数据目录中一次构建成功。
- 构建快照：Aeviter `main` 的 `bcaadc84e3623441e4436d2c87e4812654e2bdf5`。
- 构建结果：180 个文件进入解析流程；构建命令报告 1,296 个节点、10,720 条边，随后 `status` 报告 179 个有 File 节点的文件、1,291 个持久化节点、10,460 条持久化边。
- 核心能力结论：
  - Java 类、方法、Spring Controller、Endpoint、依赖注入、显式调用和测试关系有较好覆盖；
  - Vue / TypeScript 文件内与前端模块间调用关系可用；
  - SQL 能识别迁移文件和表，但未建立 Java Entity / Repository 与表之间的映射；
  - 前端 HTTP 调用与后端 Endpoint 之间没有自动连边；
  - 文件级影响分析能给出有用的一跳邻域，但两跳后迅速膨胀，且不能单独作为测试选择依据。
- 安全结论：核心 build/query 路径可纯本地运行；未发现遥测；未安装 Embedding 可选依赖；未使用 API Key；没有源码上传。平台安装会写用户级 Codex 配置和 Hooks，因此本轮仅执行了安全 dry-run。
- 污染结论：CRG 没有修改 Aeviter。数据、registry、日志和虚拟环境均位于 Lab 的 Git 忽略目录。构建完成后，Aeviter 被另一个外部流程于 16:19:19 fast-forward 到 `b5343328fef4ca8839d1ab0f39b6b05119fa8368`；该变化不是本 PoC 产生，且当前工作区仍干净。为避免混用快照，检测到该变化后未重建图谱。
- 最终决策：**需要与其他代码图谱工具进一步对比**。

## 2. PoC 背景与目标

本 PoC 对个人 Java + AI 工程学习仓库的第一个 Coding Agent 研究项进行真实验证。目标不是复述项目 README，而是回答：

1. 工具能否在不污染 Aeviter 的前提下扫描 Java、Vue、TypeScript 和 SQL；
2. 能否找出“成长记录创建”的真实业务链；
3. 能否对 `GrowthEntryService` 给出可信的调用者、依赖、测试和影响范围；
4. 相比 Codex 原生 `rg`、Git 搜索和文件阅读，是否带来实际增益；
5. 默认网络、遥测、源码外传、Embedding、MCP 安装和回滚边界是否满足本地优先要求。

本轮禁止云端 Embedding、API Key、watch、Git Hook、全局 MCP 注册、自动说明注入、自动重构、PR 评论和 Aeviter 源码修改。

## 3. 测试环境

| 项目 | 实测值 |
| --- | --- |
| 操作系统 | Windows，PowerShell |
| Python | 3.11.9 |
| 初始 pip | 24.0 |
| 虚拟环境 pip | 26.2 |
| Git | 2.44.0.windows.1 |
| uv | 未安装；按任务规则改用标准 `venv` |
| CPU | 18 个逻辑处理器 |
| 物理内存 | 约 31.61 GiB；构建前可用约 12.29 GiB |
| 磁盘 | 构建前目标盘可用约 380.72 GiB |
| Lab 分支 | `poc/code-review-graph` |
| Aeviter 扫描分支 | `main` |
| Aeviter 扫描 Commit | `bcaadc84e3623441e4436d2c87e4812654e2bdf5` |

为避免在报告中提交本机绝对用户路径，后续命令统一以 Lab 根目录为当前目录，并用 `..\aeviter` 表示相邻的 Aeviter 仓库。命令参数、版本和结果均来自真实执行，只对路径做了等价归一化。

环境检查命令及结果：

```powershell
python --version
python -m pip --version
git --version
uv --version
```

结果分别为 Python 3.11.9、pip 24.0、Git 2.44.0.windows.1；`uv` 不存在。

## 4. 项目版本与许可证

| 项目 | 审查结果 |
| --- | --- |
| 官方仓库 | [tirth8205/code-review-graph](https://github.com/tirth8205/code-review-graph) |
| PyPI | [code-review-graph 2.3.7](https://pypi.org/project/code-review-graph/2.3.7/) |
| 稳定版本 | 2.3.7，非预发布版 |
| 发布日期 | 2026-07-18 |
| Python 要求 | `>=3.10` |
| License | MIT |
| 实际安装版本 | 2.3.7 |

审查了 2.3.7 的英文 README、中文 README（含版本滞后警示）、LICENSE、SECURITY、CHANGELOG、`pyproject.toml`、CLI 帮助和已安装包源码。中文翻译明确说明基准与平台列表可能落后，因此安全与行为结论以英文 SECURITY、当前源码和实测为准。

基础依赖包括 MCP / FastMCP、tree-sitter、language pack、PyYAML、NetworkX 和 watchdog。`sentence-transformers`、NumPy、Google Embedding 和其他 Embedding extras 都不是基础安装的一部分，本环境也没有安装它们。

主要一手资料：

- [v2.3.7 Release](https://github.com/tirth8205/code-review-graph/releases/tag/v2.3.7)
- [SECURITY.md](https://github.com/tirth8205/code-review-graph/blob/v2.3.7/SECURITY.md)
- [pyproject.toml](https://github.com/tirth8205/code-review-graph/blob/v2.3.7/pyproject.toml)
- [CHANGELOG.md](https://github.com/tirth8205/code-review-graph/blob/v2.3.7/CHANGELOG.md)
- [FAQ](https://github.com/tirth8205/code-review-graph/blob/v2.3.7/docs/FAQ.md)

## 5. 安装与隔离方式

安装位置：

```text
.venv-crg/
```

图谱、registry、运行日志和本地审计脚本：

```text
.local/code-review-graph/
├── registry/registry.json
└── aeviter/
    ├── graph.db
    ├── build_metrics.json
    └── queries/
```

实际执行的核心安装命令：

```powershell
python -m venv .venv-crg
.\.venv-crg\Scripts\python.exe -m pip install --upgrade pip
.\.venv-crg\Scripts\python.exe -m pip install code-review-graph==2.3.7
.\.venv-crg\Scripts\python.exe -m pip show code-review-graph
.\.venv-crg\Scripts\python.exe -m pip check
.\.venv-crg\Scripts\code-review-graph.exe --version
```

结果：

- 首次前台安装在 124 秒命令窗口到期后中止；检查确认没有残留安装进程、包尚未安装、环境仍可用；
- 根据错误证据，将同一安装命令用 Windows 隐藏后台进程执行并轮询，不改包版本、不放宽依赖；
- 第二次从 15:47:52 到 15:59:15 完成，耗时约 11 分 23 秒；
- `pip show` 返回 2.3.7、MIT；
- `pip check` 返回 `No broken requirements found.`；
- `--version` 返回 `code-review-graph 2.3.7`。

实际执行并成功返回的帮助命令：

```powershell
.\.venv-crg\Scripts\code-review-graph.exe --help
.\.venv-crg\Scripts\code-review-graph.exe install --help
.\.venv-crg\Scripts\code-review-graph.exe build --help
.\.venv-crg\Scripts\code-review-graph.exe status --help
.\.venv-crg\Scripts\code-review-graph.exe query --help
.\.venv-crg\Scripts\code-review-graph.exe impact --help
.\.venv-crg\Scripts\code-review-graph.exe search --help
.\.venv-crg\Scripts\code-review-graph.exe flows --help
.\.venv-crg\Scripts\code-review-graph.exe flow --help
.\.venv-crg\Scripts\code-review-graph.exe serve --help
.\.venv-crg\Scripts\code-review-graph.exe uninstall --help
```

2.3.7 的 `--data-dir` 会把 repo 到数据目录的映射持久化到用户目录的 CRG registry；而后续 `query` 没有 `--data-dir` 参数。为满足本轮零用户级残留要求，使用了一个仅位于 `.local` 的进程内隔离启动器，将 `code_review_graph.registry` 的 registry 路径重定向到 Lab，再调用原始 `code_review_graph.cli:main`。没有修改已安装包源码。该启动器是 PoC 隔离措施，不是项目公开的 CLI 参数。

## 6. 安全与隐私审查

### 结论表

| 问题 | 结论 | 证据 |
| --- | --- | --- |
| 核心 build/query 是否默认联网 | 否 | 源码中构建路径只读仓库并写本地 SQLite；未传 Embedding 参数 |
| 是否默认启用遥测 | 否 | 官方 FAQ 声明 zero telemetry；源码搜索未发现遥测客户端或上报端点 |
| 是否默认上传源码 | 否 | 本轮没有网络模型调用；数据库只含本地代码结构和绝对路径 |
| 是否支持纯本地模式 | 是 | STDIO MCP、本地 CLI、本地 SQLite 均可用 |
| 是否默认强制 Embedding | 否 | build 只有同时提供 provider 和 model 才刷新 Embedding |
| 云端 Embedding 是否可能外传代码信息 | 是，显式选择时 | 源码会警告函数名、docstring、文件路径会发送到外部 API |
| 是否修改 Codex 全局配置 | CLI build/query 不会；平台 install 会 | `install --platform codex` 会写 Codex 配置和 Hooks |
| 是否向项目写配置或 Hooks | 正式平台 install 会 | 会处理 `.gitignore` 和 Git pre-commit hook；本轮未执行 |
| 默认数据库位置 | 仓库根目录下 `.code-review-graph/graph.db` | 源码 `get_data_dir` |
| 本轮数据库位置 | Lab 的 `.local/code-review-graph/aeviter/graph.db` | 构建参数及本地 registry |
| 是否使用 API Key | 否 | 未配置、未读取、未传入任何 Provider 参数 |

### 源码检查

对已安装包执行了关键词和调用点检查：

```powershell
rg -n -i "\b(telemetry|analytics|sentry|posthog|amplitude)\b" `
  .venv-crg/Lib/site-packages/code_review_graph --glob "*.py"
rg -n "urllib|requests|http|CRG_DATA_DIR|CRG_ACCEPT_CLOUD_EMBEDDINGS" `
  .venv-crg/Lib/site-packages/code_review_graph --glob "*.py"
```

结果：

- “telemetry” 仅出现在三个 resolver 的内部统计说明中，没有遥测发送实现；
- 外部请求实现集中在可选 Embedding provider；可视化可使用 D3 CDN；`serve --http` 默认绑定 localhost；
- `CRG_ALLOW_REMOTE_CODE` 默认关闭，只有显式设为真才允许 sentence-transformers 信任远端模型代码；
- 云 provider 需要显式 API Key 和 provider/model，并在非 localhost 情况下输出外传警告；
- build 未传 `--embedding-provider` 或 `--embedding-model`，安装环境也没有 Embedding extras。

### 平台安装 dry-run

实际执行：

```powershell
.\.venv-crg\Scripts\code-review-graph.exe install `
  --platform codex `
  --repo ..\aeviter `
  --dry-run
```

真实结果：

```text
[dry-run] Codex: would write %USERPROFILE%\.codex\config.toml
[dry-run] Would ensure .gitignore ignores .code-review-graph/.
[dry-run] No files were modified.
```

源码确认 dry-run 在 `.gitignore`、Skills、Hooks 和 Instructions 写入前返回。Codex 正式安装的额外行为包括：

- 合并用户级 `config.toml` 的 `mcp_servers.code-review-graph`；
- 合并用户级 `hooks.json`，存在旧文件时创建备份；
- 创建或追加目标仓库的 Git pre-commit hook；
- 确保目标仓库 `.gitignore` 忽略 `.code-review-graph/`；
- `--platform codex` 不会自动创建 `AGENTS.md`，也不会安装 Claude / Gemini / CodeBuddy Skills。

dry-run 前后 Codex 配置 SHA-256 均为 `cf8029a4ae961bc86352fe16d7d29d65d633ba453a669f49f374a1e040f44c4c`，用户目录中的 `.code-review-graph` 在构建前后都不存在。

## 7. Aeviter 基线信息

扫描开始时：

| 项目 | 值 |
| --- | --- |
| 分支 | `main` |
| HEAD | `bcaadc84e3623441e4436d2c87e4812654e2bdf5` |
| 工作区 | clean |
| `git diff --stat` | 空 |
| `git diff --check` | 通过 |
| 远程 | `https://github.com/Swen-tao/aeviter.git` |
| 跟踪文件 | 293 |
| Java | 122 |
| Vue | 18 |
| TypeScript | 32 |
| SQL | 4 |

选择的业务链是已实现、结构清晰且有测试覆盖的“成长记录创建”。

人工确认的主链：

```text
router /entries/new
→ EntryEditPage.vue::handleSubmit
→ entryApi.ts::createEntry
→ http.ts::post / request
→ POST /api/growth/entries
→ GrowthEntryController.create
→ CreateGrowthEntryRequest
→ GrowthEntryService.create
→ CurrentUserService
→ GrowthEntryRepository.save
→ GrowthEntryService.saveDimensions
→ GrowthEntryDimensionRepository.saveAll
→ GrowthEntry / GrowthEntryDimension
→ GrowthEntryResponse
```

数据库对应关系由 `V1__init_aeviter_growth_tables.sql` 中的 `growth_entry` 和 `growth_entry_dimension` 表承载。

相关测试主要位于：

- `GrowthEntryControllerTest`
- `GrowthEntryServiceTest`
- `SecurityBoundaryTest`
- 前端 `entryPresentation.test.ts` 只覆盖部分展示和草稿签名逻辑，不是创建请求的端到端测试。

## 8. Codex 默认搜索基线

### 实际搜索

```powershell
rg --files ..\aeviter | rg "entry|growth|Entry|Growth"
rg -n "createEntry|createGrowth|GrowthEntry|entryApi|/entries|saveEntry" `
  ..\aeviter\frontend ..\aeviter\src\main ..\aeviter\src\test
git -C ..\aeviter grep -n -E `
  "createEntry\(payload\)|service\.create\(request\)|entryRepository\.save\(entry\)"
```

测量结果：

| 操作 | 结果 | 墙钟时间 |
| --- | --- | --- |
| 候选文件名搜索 | 25 个候选文件 | 0.029 秒 |
| 关键词内容搜索 | 234 个匹配 | 0.646 秒 |
| 三个关键调用点 Git 搜索 | 找到前端、Controller 和 Service 保存点；也有通用 `service.create` 误匹配 | 0.548 秒 |
| 批量打开 14 个核心文件 | 14 个文件 | 0.019 秒 |

打开的 14 个核心文件覆盖路由、Vue 页面、前端 API、HTTP 封装、Controller、请求 DTO、Service、两个 Repository、两个 Entity、Flyway migration、Controller 测试和 Service 测试。

基线优点：

- 路由、URL 字符串、SQL 表和 inherited Spring Data 方法都能通过文本直接确认；
- 结合类型上下文后，完整链路准确；
- 不需要安装额外工具。

基线限制：

- `service.create` 这类通用名字产生跨业务误匹配；
- 类型分派、调用者、被调用者和测试关系需要人工拼接；
- 前端 `/growth/entries` 与后端 `/api/growth/entries` 的连接是根据 base URL 和字符串人工推断，不是编译器关系。

## 9. 图谱构建结果

### 实际命令

构建通过本地计量脚本调用隔离启动器，等价的 CRG 命令是：

```powershell
.\.venv-crg\Scripts\python.exe `
  .\.local\code-review-graph\isolated_cli.py `
  build `
  --repo ..\aeviter `
  --data-dir .\.local\code-review-graph\aeviter
```

没有传 Embedding、watch、hook、MCP install 或 refactor 参数。

### 结果

| 项目 | 值 |
| --- | --- |
| 开始 | 2026-07-30 16:10:18 +08:00 |
| 结束 | 2026-07-30 16:10:22 +08:00 |
| 返回码 | 0 |
| 构建命令摘要 | 180 files，1,296 nodes，10,720 edges |
| 持久化状态 | 179 files，1,291 nodes，10,460 edges |
| 解析错误 | 0 |
| 持久化语言 | Java、TypeScript、Vue、SQL、YAML、PowerShell |
| Spring DI resolver | 122 个 Java 文件中解析 36 条 CALLS |
| Spring event resolver | 0 event，0 条额外边 |
| Temporal resolver | 项目无对应 Workflow / Activity，跳过 |
| FTS | 1,291 条节点记录 |
| community | `igraph` 不可用，自动使用 file-based fallback |

构建摘要与随后持久化状态相差 5 个节点、260 条边。当前版本输出没有解释该记账差异；报告同时保留两组真实值，不把它们合并为一个数字。

持久化文件与节点：

| 语言 | File 节点 | 全部节点 |
| --- | ---: | ---: |
| Java | 122 | 999 |
| TypeScript | 32 | 148 |
| Vue | 18 | 79 |
| SQL | 4 | 13 |
| YAML | 2 | 51 |
| PowerShell | 1 | 1 |

主要边类型：

| 边 | 数量 |
| --- | ---: |
| CALLS | 5,517 |
| TESTED_BY | 2,460 |
| IMPORTS_FROM | 1,375 |
| CONTAINS | 1,038 |
| HANDLES | 30 |
| REFERENCES | 13 |
| INJECTS | 12 |
| INHERITS | 11 |
| DEPENDS_ON_CONFIG | 4 |

所有节点文件路径都位于 Aeviter 根目录之内，没有发现越界文件。图数据库位于 Lab `.local`，Aeviter 在构建后立即检查仍为 clean。

## 10. Java 支持情况

Java 是本 PoC 表现最好的部分：

- 122 个 Java 文件全部出现 File 节点；
- 识别 99 个 Class、628 个 Function、120 个 Test、30 个 Endpoint；
- `GrowthEntryController.create → GrowthEntryService.create` 是置信度 1.0 的精确 CALLS；
- `GrowthEntryService.create` 能识别请求 DTO accessor、权限检查、当前用户、Entity 构造与 setter、内部 helper；
- Spring resolver 成功补充依赖注入关系；
- `tests_for GrowthEntryService.create` 返回 10 个相关 Controller / Service 测试。

实际查询：

```powershell
.\.venv-crg\Scripts\python.exe .\.local\code-review-graph\isolated_cli.py `
  query callees_of GrowthEntryController.create --repo ..\aeviter
.\.venv-crg\Scripts\python.exe .\.local\code-review-graph\isolated_cli.py `
  query callers_of GrowthEntryService.create --repo ..\aeviter
.\.venv-crg\Scripts\python.exe .\.local\code-review-graph\isolated_cli.py `
  query callees_of GrowthEntryService.create --repo ..\aeviter
.\.venv-crg\Scripts\python.exe .\.local\code-review-graph\isolated_cli.py `
  query tests_for GrowthEntryService.create --repo ..\aeviter
```

准确性问题：

1. `callers_of GrowthEntryService.create` 返回 21 项。Controller 和 10 个相关测试有价值，但 plain-name fallback 还混入 10 个其他类中同名 `create` 的明显误报，包括 DeepSeek 和 Evidence 链路。
2. SQLite 原始 CALLS 边准确记录了：
   - `GrowthEntryService.create → GrowthEntryRepository.save`
   - `GrowthEntryService.saveDimensions → GrowthEntryDimensionRepository.saveAll`
3. 这两个 `save` / `saveAll` 是 Spring Data 继承方法，Repository 文件中没有对应方法节点。CLI `callees_of` 对带限定名但找不到节点的目标不会输出占位项，因此上述两条边在 CLI 结果中被隐藏。

结论：Java parser 和原始图边较强，但常见方法名的 callers fallback 会过度召回，继承 Repository 方法的 CLI 展示存在漏项。不能只看单条 CLI 摘要，需要结合限定名、`tests_for` 和必要的文件核对。

## 11. Vue / TypeScript 支持情况

覆盖结果：

- 18 个 Vue 文件全部出现 File 节点，包含 61 个 Function；
- 32 个 TypeScript 文件全部出现 File 节点，包含 93 个 Function、22 个 Test、1 个 Class；
- 跨 Vue / TypeScript 的精确边包括 Vue → TypeScript 142 条、TypeScript → Vue 14 条。

真实调用结果：

```text
EntryEditPage.vue::handleSubmit
→ entryApi.ts::createEntry
→ http.ts::post
→ http.ts::request
```

`callers_of createEntry` 精确返回一个调用者 `handleSubmit`；`callees_of createEntry` 精确返回 `post`。

Flow 16 的实际结果：

- 名称：`handleSubmit`
- 26 个节点
- 深度 5
- 5 个文件
- criticality 0.8231
- 覆盖表单校验、创建与更新 API、错误处理、HTTP headers、CSRF、body 序列化和响应解析。

限制：

- Flow 把 `handleSubmit` 内的创建和更新分支展平成同一个节点集合，不是严格的条件路径；
- `flows --kind Endpoint --limit 100` 返回 0，后端 Endpoint 没有生成独立执行流；
- 没有 Vue / TypeScript 到 Java 的边，因此前端 HTTP 请求无法自动连接到后端 Endpoint；
- router 中 `/entries/new` 到 `EntryEditPage` 的产品入口仍需人工搜索确认。

## 12. SQL 支持情况

4 个 migration 文件全部识别为 SQL File 节点，并从中识别 9 个表级 Class 节点，包括：

- `growth_dimension`
- `growth_entry`
- `growth_entry_dimension`
- `growth_evidence`
- `growth_weekly_review`
- `ai_analysis_result`
- `growth_score_snapshot`
- `ai_model_call_log`
- `app_user`

SQL 的价值主要是快速定位 migration 和表定义范围。当前图谱没有列级节点，也没有 Java Entity / JPA Repository 到 SQL 表的跨语言边。图中所有跨语言边仅发生在 Vue 与 TypeScript 之间。

结论：SQL 基础扫描可用，数据库 lineage 和 ORM 映射能力不足。

## 13. 业务调用链验证

### 图谱能直接证明的部分

```text
EntryEditPage.handleSubmit
→ createEntry
→ post
→ request
```

以及：

```text
POST /api/growth/entries Endpoint 节点
→ GrowthEntryController.create
→ GrowthEntryService.create
→ CurrentUserService / DTO / Entity / 内部 helper
```

原始边还能证明：

```text
GrowthEntryService.create
→ GrowthEntryRepository.save
→ saveDimensions
→ GrowthEntryDimensionRepository.saveAll
```

`tests_for` 返回 10 个直接相关的 Controller / Service 测试。

### 仍需人工连接的部分

1. router `/entries/new` 到 `EntryEditPage`；
2. 前端 `post('/growth/entries')` 与 HTTP base `/api` 的拼接；
3. 拼接后的 `/api/growth/entries` 与后端 Endpoint；
4. Repository / Entity 与 `growth_entry`、`growth_entry_dimension`；
5. `GrowthEntryResponse` 的最终响应语义。

### 与人工基线比较

- 前端内部链：匹配。
- Controller → Service：匹配。
- DTO、Entity 和业务 helper：匹配。
- Repository：原始边匹配，CLI 展示漏掉 inherited `save` / `saveAll`。
- 测试：`tests_for` 匹配人工选择的 Controller / Service 测试。
- 前后端边界：未自动连接。
- SQL：表可定位，但未进入业务调用图。

结论：工具提供了两个质量较好的子图，但没有自动形成真正端到端的产品调用链；完整链仍需 Codex 根据 URL 和持久化语义拼接。

## 14. 修改影响范围验证

选择的目标文件：

```text
src/main/java/com/shaonianyou/aeviter/entry/service/GrowthEntryService.java
```

实际命令：

```powershell
.\.venv-crg\Scripts\python.exe .\.local\code-review-graph\isolated_cli.py `
  impact `
  --files src/main/java/com/shaonianyou/aeviter/entry/service/GrowthEntryService.java `
  --depth 1 `
  --max-results 200 `
  --repo ..\aeviter
```

一跳结果：

- 18 个直接变更节点；
- 78 个影响节点；
- 20 个附加文件；
- 返回未截断。

20 个文件中包含合理的 Controller、两个 Repository、两个 Entity、请求/响应 DTO、枚举、CurrentUserService、GrowthEvidenceService、BizException 和日志辅助类。作为“紧邻架构地图”有实用价值。

继续扩大深度：

| 深度 | 结果 |
| --- | --- |
| 1 | 78 个影响节点，20 个附加文件，未截断 |
| 2 | 381 个总影响节点；显示 300 个，64 个附加文件 |
| 3 | 707 个总影响节点；显示 100 个，摘要只列出显示子集中的 28 个附加文件 |

人工核对后的问题：

- 深度 2/3 通过共享 HTTP、日志、认证和通用方法快速扩散，结果过宽；
- 深度 3 出现前端文件，但数据库中 Java 与 Vue / TypeScript 的直接跨语言边为 0，因此不能把这些结果理解为可靠的产品跨端影响；
- 影响命令的一跳结果没有列出相关 Service / Controller 测试；
- 深度 3 显示的两个测试是无关的前端 navigation 测试；
- `tests_for GrowthEntryService.create` 反而准确返回 10 个相关测试。

建议的使用方式：影响分析固定从 `depth=1` 开始，只把它当候选邻域；测试选择必须另跑 `tests_for` 并人工核对；不得将两跳以上结果直接用于自动改动或回归范围裁剪。

## 15. 默认搜索与图谱方案对比

| 比较项 | Codex 默认搜索 | code-review-graph |
| --- | --- | --- |
| 找到的关键文件 | 通过 14 个文件阅读覆盖完整链 | FTS 找到核心 Java、Vue、TS、SQL 文件；无需逐个先打开 |
| 找到的关键类/方法 | 准确，但需人工组合 | 类、方法、Endpoint、测试和大部分调用边结构化返回 |
| 调用链完整度 | 可人工拼成端到端链 | 前端与后端各自较完整，跨 HTTP 和 SQL 边界断开 |
| Java 关系准确度 | 文本加类型上下文后高 | 显式调用和 Spring DI 较强；同名 fallback 有误报 |
| Vue / TypeScript 准确度 | 文本定位可靠 | 前端内部调用可用，Flow 有帮助 |
| SQL 识别 | 可看到表、字段和 migration 语义 | 识别文件和表，缺少字段及 ORM 映射 |
| 相关测试识别 | 需搜索并阅读 | `tests_for` 对核心 create 返回 10 个相关测试 |
| 明显误报 | 通用 `service.create` 文本匹配 | `callers_of create` 混入 10 个其他业务同名调用 |
| 明显漏报 | 无自动关系，但源码可直接看到 | CLI 隐藏 inherited Repository 方法；无前后端和 Java-SQL 连边 |
| 首次耗时 | 搜索约 1.22 秒，另需人工阅读 | 构建约 4.55 秒；单条查询多为 0.5–0.9 秒 |
| 返回上下文 | 人工控制，14 个文件 | FTS 可返回约 10–15K 字符；影响结果可超过 195K 字符 |
| 使用复杂度 | 低 | 需要 venv、图数据库、registry、构建和结果过滤 |
| 重复探索价值 | 每次重新搜索 | 图构建后可快速重复查询、测试定位和一跳影响分析 |

本轮未测精确 Token 数，也没有采用项目宣传的 Token 节省比例。真实记录为：

- 基线使用 3 组主要搜索命令并打开 14 个核心文件；
- 结构化查询套件执行 21 个 CLI case，总墙钟约 13.77 秒，全部返回码 0；
- 图谱能减少“先打开哪些文件”的不确定性，但超宽影响 JSON 会反向增加上下文。

## 16. 工作区污染检查

### PoC 前

```text
Aeviter branch: main
Aeviter HEAD: bcaadc84e3623441e4436d2c87e4812654e2bdf5
git status --short: 空
git diff --stat: 空
git diff --check: 通过
```

### CRG 构建和查询后

- Aeviter `git status --short`、`git diff --stat`、`git diff --check` 立即复查均无变化；
- Aeviter 中没有生成 `.code-review-graph/`；
- Aeviter `.gitignore`、Git Hooks、AGENTS 和业务代码均未被 CRG 修改；
- 用户级 Codex 配置哈希不变；
- 用户目录没有生成 CRG registry；
- Lab 中的 `.venv-crg/`、`.local/`、`graph.db` 和日志均被 `.gitignore` 排除。

### 外部并发变化

16:19:19，Aeviter reflog 出现：

```text
merge origin/main: Fast-forward
```

HEAD 从扫描快照推进到 `b5343328fef4ca8839d1ab0f39b6b05119fa8368`。该范围新增 4 个文档文件、1,763 行，其中当前顶端 commit 是 `docs: add repository Codex instructions`。本 PoC 没有执行 fetch、pull、merge、rebase、checkout 或 Aeviter commit。

当前状态：

```text
Aeviter branch: main
Aeviter HEAD: b5343328fef4ca8839d1ab0f39b6b05119fa8368
git status --short: 空
git diff --stat: 空
git diff --check: 通过
```

因此：

- “CRG 是否污染工作区”：否；
- “PoC 前后 HEAD 是否完全相同”：否，原因是已留证的外部 fast-forward；
- 图谱是否代表当前最新 HEAD：否，它明确代表 `bcaadc84…` 快照；
- 是否应静默重建：否，避免把并发变化混入已完成实验。

## 17. 时间与资源消耗

| 项目 | 实测 |
| --- | --- |
| 首次安装失败窗口 | 124 秒，超时后确认环境完整 |
| 成功安装 | 约 11 分 23 秒 |
| 图谱构建墙钟 | 4.545 秒 |
| 进程树 CPU 时间 | 约 2.641 秒 |
| 进程树采样峰值 Working Set | 约 451.7 MiB |
| 进程树采样峰值 Private Bytes | 约 332.9 MiB |
| 峰值并发进程数 | 24 |
| 图数据目录构建后大小 | 17,303,145 bytes，约 16.50 MiB |
| `graph.db` | 17,301,504 bytes，约 16.50 MiB |
| 21 条查询套件 | 13.7664 秒，0 个失败 |

测量方法：

- Python `perf_counter` 记录墙钟；
- Windows Toolhelp API 每 0.2 秒枚举构建进程树；
- `GetProcessTimes` 汇总观察到的进程 CPU；
- `GetProcessMemoryInfo` 对进程树 Working Set / Private Bytes 做采样求和；
- 磁盘占用按数据目录文件大小求和。

采样可能漏掉寿命短于 0.2 秒的子进程，因此内存和 CPU 是近似值。

## 18. 遇到的问题与解决过程

1. Lab 初始 Markdown workflow 使用了行尾硬换行，`git diff --check` 报 trailing whitespace。定位到具体行后改为单行箭头表达，再次检查通过。
2. 首次 pip 安装超过前台命令窗口。检查进程、包状态和 `pip check` 后，确认根因是网络下载慢，不是依赖冲突；只重试同一锁定版本一次并成功。
3. 两个复杂的 PowerShell 只读命令分别遇到 `foreach` 管道语法和 Python 双层引号转义问题。均在执行目标操作前失败，没有写状态；随后改为本地 Python 审计脚本。
4. CRG 的 `--data-dir` 仍会持久化用户级 registry，且 query 不接受 `--data-dir`。用进程内 registry 路径重定向实现完整本地隔离，并把这一点记录为产品限制。
5. 构建时缺少 `igraph`，工具按设计自动使用 file-based community detection；不影响核心查询，因此未安装额外依赖。
6. `callers_of` 的 plain-name fallback 对 `create` 产生明显误报。改用限定目标、`tests_for` 和人工核对区分。
7. inherited Repository 方法存在原始边但没有目标节点，导致 CLI `callees_of` 隐藏结果。通过只读 SQLite 审计和源码核对确认。
8. 构建后 Aeviter 被外部流程 fast-forward。保留原始图谱和查询证据，停止新增扫描，不回退、不覆盖、不混用快照。
9. 读取当前 OpenAI Codex 手册成功；本机 `codex mcp --help` 即使在受控权限重试后仍因 `Access is denied` 无法运行。MCP 配置建议因此依据当前官方手册和 CRG 2.3.7 源码，不声称本地 Codex CLI 帮助已验证。

## 19. 已知限制

- 图谱对应旧于当前 Aeviter HEAD 的明确快照；
- 未进行全局或项目级 Codex MCP 正式安装；
- 未验证 Codex 生命周期 Hooks；
- CRG 生成的 Codex Hook 命令包含 POSIX `cat >/dev/null` 片段，Windows 执行兼容性未验证；
- 未启用本地或云端 Embedding，semantic search 实际使用 FTS；
- 未运行 watch、Git Hook、GitHub Action、PR 评论或写入式 refactor；
- 未在 Aeviter 正式工作区运行 Maven / 前端测试，以避免构建产物污染；测试建议来自图谱与源码核对；
- 未获得精确 Token 消耗；
- 影响分析两跳后噪音大，且没有给出可靠测试集合；
- 没有 HTTP 前后端连边、router 页面连边或 ORM / SQL lineage；
- CLI build 摘要与持久化 status 存在未解释的计数差异；
- 本地 CRG registry 没有公开的独立路径参数，本轮依赖隔离启动器；
- 当前稳定版中文文档可能落后于英文文档；
- 本机 Codex CLI MCP 帮助因系统拒绝访问而未实测。

## 20. 适合场景

- 中大型 Java / Spring 仓库的重复代码探索；
- 快速定位 Controller、Service、DTO、Entity、测试和一跳依赖；
- 私有代码必须留在本机的场景；
- 已构建图谱后反复回答 callers、callees、tests 和文件摘要；
- Vue / TypeScript 前端内部模块调用和执行流的快速浏览；
- 作为 Codex 搜索前的候选文件缩小器，而不是唯一事实来源。

## 21. 不适合场景

- 把两跳以上影响结果直接用于自动修改或回归裁剪；
- 要求完整前端 HTTP → 后端 Endpoint → Repository → SQL lineage；
- 仅靠一次短搜索即可解决的小仓库或单文件任务；
- 无法接受独立 Python 环境、图数据库和定期重建成本的环境；
- 需要零用户级状态、又不允许本地隔离 wrapper 的标准 CLI 工作流；
- 需要在 Windows 上立即启用未验证 Hooks 的日常开发环境；
- 把同名方法 caller 结果当成无需核对的精确事实。

## 22. 最终决策

**需要与其他代码图谱工具进一步对比**

理由：

- Java 支持：强，Spring DI、Endpoint、显式方法调用和测试关系有实际价值；
- Vue / TypeScript 支持：前端内部可用，但跨 HTTP 边界缺失；
- 调用链准确度：限定名的局部链准确，同名 fallback 和 inherited Repository CLI 展示有缺陷；
- 影响分析价值：一跳邻域有用，两跳后噪音过大，测试选择不可靠；
- 安全性：核心路径本地优先、无遥测、无默认源码上传，满足 PoC 安全要求；
- 安装复杂度：Python 包依赖较多，网络慢时安装时间明显；外置 registry 需要额外隔离；
- 维护成本：需要管理 venv、数据库、快照新鲜度和可能的 Hooks；
- 对 Codex 的实际增益：能加速重复结构化探索，但不能替代 `rg`、源码阅读和类型判断。

当前证据不足以“推荐长期使用”，但也明显优于“不建议采用”。需要用相同冻结 commit 和相同验收链，至少与一个替代代码图谱方案对比精度、输出大小、更新成本和 Windows 集成。

## 23. 后续行动

创建一个第二轮对比 Issue：在冻结的 Aeviter commit 上，用同一套“创建链、inherited Repository、测试选择、跨 HTTP/SQL 边界、Windows MCP 启动”验收项，对比 code-review-graph 与一个替代代码图谱工具，再决定是否进入日常 Codex 集成。
