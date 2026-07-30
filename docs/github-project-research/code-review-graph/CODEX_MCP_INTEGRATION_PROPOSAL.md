# code-review-graph Codex MCP 集成建议

## 结论

本文件仅是第二轮 PoC 建议，**本轮没有应用任何 Codex 全局或项目级配置**。

建议暂不直接运行 `code-review-graph install --platform codex`。先在冻结的测试仓库中验证 Windows STDIO 启动、外置数据目录、工具返回大小和 Hook 兼容性，再决定是否进入日常使用。

依据：

- code-review-graph 2.3.7 的实际 CLI 帮助、安装源码和安全 dry-run；
- 2026-07-30 获取的 [OpenAI Codex MCP 官方手册](https://learn.chatgpt.com/docs/extend/mcp)，其中确认 Codex 支持用户级 `~/.codex/config.toml` 和受信任项目的 `.codex/config.toml`，STDIO server 支持 `command`、`args`、`env`、`cwd`、超时和工具 allow/deny list。

## 推荐作用域

第二轮优先使用受信任测试项目中的：

```text
.codex/config.toml
```

而不是直接修改：

```text
%USERPROFILE%\.codex\config.toml
```

理由：

- 只对冻结测试仓库生效；
- 更容易通过 Git diff 和文件备份审计；
- 不会影响其他 Codex 仓库；
- 验收通过后再决定是否提升为用户级配置。

项目级配置是否允许提交，应由仓库维护者另行决定。包含本机绝对 venv 路径的配置不应提交。

## 推荐的最小 STDIO 配置

以下是建议草案，未执行。`LAB_REPO`、`AEVITER_REPO` 和 `DATA_DIR` 应替换为测试机上的绝对路径，并保持文件仅在本地：

```toml
[mcp_servers.code-review-graph]
command = "LAB_REPO\\.venv-crg\\Scripts\\python.exe"
args = ["-m", "code_review_graph", "serve", "--repo", "AEVITER_REPO"]
cwd = "AEVITER_REPO"
startup_timeout_sec = 20
tool_timeout_sec = 60
enabled = true
required = false
default_tools_approval_mode = "prompt"

[mcp_servers.code-review-graph.env]
CRG_DATA_DIR = "DATA_DIR"
```

注意：

- 使用当前虚拟环境的绝对 Python，避免依赖 PATH；
- `CRG_DATA_DIR` 将数据库放在仓库外；
- CRG 2.3.7 的 `Registry()` 构造仍可能创建用户级 `.code-review-graph` 目录。若第二轮要求绝对零用户级状态，需要先确认项目是否提供 registry path 配置；否则继续使用本轮的本地隔离启动器；
- 不启用任何 Embedding provider；
- `default_tools_approval_mode = "prompt"` 让 MCP 工具默认经过确认，后续可只对已验证的只读工具放宽。

## `install --platform codex` 的预计写入

CRG 2.3.7 源码显示，正式平台安装会触及：

1. `%USERPROFILE%\.codex\config.toml`
2. `%USERPROFILE%\.codex\hooks.json`
3. `%USERPROFILE%\.codex\hooks.json.bak`（已有 Hooks 时）
4. `AEVITER_REPO\.gitignore`
5. Aeviter 实际 Git hooks 目录中的 `pre-commit`

`--platform codex` 不会创建 `AGENTS.md`，也不会安装其他平台 Skills。

其中 Codex Hook 命令使用 `cat >/dev/null` 等 POSIX 片段，Windows 兼容性尚未验证；因此第二轮也应先禁用 Hooks。

## 备份方法

以下是正式变更前的建议步骤，未在本轮执行：

```powershell
git -C AEVITER_REPO status --short --branch
git -C AEVITER_REPO rev-parse HEAD
Copy-Item -LiteralPath "$env:USERPROFILE\.codex\config.toml" `
  -Destination "$env:USERPROFILE\.codex\config.toml.crg-backup"
```

如果 `hooks.json` 已存在：

```powershell
Copy-Item -LiteralPath "$env:USERPROFILE\.codex\hooks.json" `
  -Destination "$env:USERPROFILE\.codex\hooks.json.crg-backup"
```

还应分别保存配置文件 SHA-256：

```powershell
Get-FileHash -Algorithm SHA256 `
  -LiteralPath "$env:USERPROFILE\.codex\config.toml"
```

## 安装预览命令

该命令已在本轮真实执行并确认零写入：

```powershell
.\.venv-crg\Scripts\code-review-graph.exe install `
  --platform codex `
  --repo AEVITER_REPO `
  --dry-run
```

2.3.7 的 dry-run 只预览 MCP config 和 `.gitignore`，不会完整展示之后将安装的 Codex Hooks 和 Git pre-commit hook。因此正式前必须同时审查源码，不能只依赖 dry-run 输出。

## 建议的第二轮正式命令

下面两种方式只能二选一，均未在本轮执行。

首选：手工写入项目级 `.codex/config.toml` 的最小 STDIO 配置，不运行平台安装器。

备选：若必须验证安装器，先在 disposable worktree 或专用副本中运行：

```powershell
.\.venv-crg\Scripts\code-review-graph.exe install `
  --platform codex `
  --repo AEVITER_TEST_REPO `
  --no-hooks `
  --no-skills `
  --no-instructions
```

即使使用这些开关，安装器仍会修改 Codex MCP config 和测试仓库 `.gitignore`，所以不能在正式 Aeviter 工作区直接执行。

## 验证步骤

建议第二轮至少验证：

1. `codex mcp list` 能看到 server；
2. Codex 重启后 STDIO server 能在 20 秒内启动；
3. MCP status 返回的 commit 与冻结 commit 一致；
4. `query_graph` 对限定 `GrowthEntryService.create` 不混入其他 `create`；
5. raw Repository `save` / `saveAll` 能否通过 MCP 工具返回；
6. 只读 impact 不触发任何 Aeviter 写入；
7. 用户级、项目级配置和 Git Hooks 的 before/after hash 可解释；
8. 关闭 server 后 Codex 和仓库恢复原状态。

本机 `codex mcp --help` 在本轮因操作系统 `Access is denied` 未能执行；以上 Codex 命令语法以当前官方手册为准，第二轮开始时应先在可运行的 Codex CLI 中重新核对。

## 卸载与回滚

CRG 提供：

```powershell
.\.venv-crg\Scripts\code-review-graph.exe uninstall `
  --repo AEVITER_TEST_REPO `
  --dry-run
```

预览确认目标正确后，才可在第二轮执行无 `--dry-run` 的卸载。由于本轮没有正式安装，所以本轮没有执行 uninstall。

手工配置方案的回滚更直接：

1. 关闭 Codex；
2. 从项目 `.codex/config.toml` 删除整个 `[mcp_servers.code-review-graph]` 和对应 `.env` 表，或恢复备份；
3. 确认用户级 `config.toml` 与 `hooks.json` 未变化；
4. 删除仅由第二轮创建的外置图数据；
5. 重新启动 Codex；
6. 运行 `codex mcp list`，确认 server 已消失；
7. 运行 `git status --short`、`git diff --stat`、`git diff --check`。

任何删除前都必须确认目标是第二轮明确生成的数据目录，不能清理来源不明的文件。

## 是否建议进入第二轮 PoC

建议进入，但第二轮应是**受控 MCP 集成加同类工具对比**，不是直接长期启用。

进入门槛：

- 固定仓库 commit；
- 使用 disposable worktree 或副本；
- 默认关闭 Hooks、Skills、Instructions 和 Embedding；
- 保留配置和 Git 状态 before/after 证据；
- 以限定名 caller 精度、Repository 方法、测试选择、跨 HTTP/SQL 边界和 Windows 启动为验收重点。
