# java-ai-engineering-lab 运维与全量复验手册

> 本文承接从根 [README.md](../README.md) 下沉的全部 W01–W07 离线验证命令、Maven 本地缓存参数与离线 CI 草案说明。设计原则见 [DESIGN.md](../DESIGN.md)。

## 1. 环境准备

- **W01 绑定检查与 W02 消融回放**：仅需 JDK 17（`java` / `javac`）与 Python 3.10+（仅标准库）。
- **W01 参考工程与 W03–W07 全量模块**：额外需要 Maven（使用 JDK 17），且本地 Maven 仓库已提前缓存各 POM 的父项目、依赖与构建插件。离线模式（`-o`）不会联网下载缺件；若出现 `Cannot access ... in offline mode`，请先检查本地仓库路径及镜像 ID。

## 2. W01 证据绑定与 W02 消融回放

在仓库根目录执行（W02 无 POM，使用 `unittest discover` 收集）：

```powershell
python -B -X utf8 experiments/w01-outcome-binding/tests/verify.py
if ($LASTEXITCODE -ne 0) { throw "W01 绑定检查失败" }

python -B -X utf8 -m unittest discover -s experiments/w01-outcome-binding/tests -p 'test_*.py' -v
if ($LASTEXITCODE -ne 0) { throw "W01 标识边界检查失败" }

python -B -X utf8 -m unittest discover -s experiments/w02-ablation-replay/tests -p 'test_*.py' -v
if ($LASTEXITCODE -ne 0) { throw "W02 回放检查失败" }
```

预期结果：
- W01 `verify.py` 通过 **23 项检查**（含故意改错一分钱的反例）。
- W01 `unittest` 覆盖运行/调用标识的 `0 / 1 / 64 / 65` 位边界，验证更换标识后回显旧值会被拒绝。
- W02 `unittest` 运行 **4 项测试**，逐行核对冻结判词，覆盖 20 个矩阵单元及答案引用，并检出 8 个变异。

## 3. W01 参考工程与 W03–W07（全量 429 项 JUnit）

六个 Maven 工程共用坐标并按模块独立运行。每个 `scripts/verify.py` 依次执行 Python 回归测试、`mvn -o -B -ntp clean verify`，以及启动打包 JAR 检查离线订单结果（默认检查订单 `A1001` 为 `SHIPPED`、`modelCalls=0`、`toolCalls=1`）。

若 Maven 或本地缓存不在默认位置，可将 `$options` 设为 `@('--maven', $mavenPath, '--repo', $cachePath)`：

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

各模块预期 JUnit 执行数（按 `$modules` 顺序）：**31、82、63、115、63、68**（合计 **422**；加上 W01/W02 独立校验即发布基线，其中每个模块含 31 项公共测试，W03–W07 在 `target/surefire-reports/` 下有 `com.swentao.lab.wXX` 专属套件，失败/错误/跳过数均应为 `0`）。

每次运行会在本地 `evidence/<周次>/<运行目录>/` 保存命令、报告与启动记录。**请勿将 `evidence/`、模型交互或本机凭据提交 Git。**

## 4. 练习模板说明

各周 `exercise/` 下为供读者手动练习的填空模板，初始自检允许失败，不计入主仓回归失败。

## 5. 离线 CI 草案

- 模板路径：[docs/ci/offline-ci.yml.example](ci/offline-ci.yml.example)（复制到 `.github/workflows/offline-ci.yml` 后按需启用）。
- 仅手动触发（`workflow_dispatch`），建议使用带 `offline-lab` 标签的一次性自托管运行器，预装 `python`、JDK 17 与本地 Maven 缓存；检出后全程离线校验，不上传运行证据、不执行发布。
