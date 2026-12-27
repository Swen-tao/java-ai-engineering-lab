# 合成报表调用的证据绑定

在 `experiments/w01-outcome-binding` 目录运行 `python -B tests/verify.py`。需要本机 JDK 17 的 `java`、`javac` 和 Python 3.10+。脚本在 `evidence/` 的临时目录编译、测试并回收临时文件，逐例输出退出码与判词。

## 直接判一条轨迹

以下 PowerShell 命令也在该模块目录运行。判卷器按工作目录读取冻结的账本，适配器只读轨迹并向终端输出。

```powershell
$root = (Get-Location).Path
$build = (New-Item -Force -ItemType Directory evidence/manual).FullName
javac --release 17 -encoding UTF-8 -d $build original/outcome-eval/OutcomeEval.java adapter/TraceBinder.java
Push-Location original/outcome-eval
try { java -cp $build TraceBinder "$root/tests/bound.tsv" } finally { Pop-Location }
```

## v1 合成轨迹

文件为 UTF-8 TSV，表头和样例见 `tests/bound.tsv`。每个文件恰好包含按顺序出现的一个调用、一条工具回填和一个最终回答。六列均保留，未使用的格子留空。单元格内不转义制表符、换行或逗号。

| event | run_id | call_id | tool_name | tool_result_payload | final_answer |
|---|---|---|---|---|---|
| call | 运行标识 | 本次调用标识 | quarterly_report | 空 | 空 |
| result | 原运行标识 | 原调用标识 | 原工具名 | 快照,总额,季度均值 | 空 |
| final | 原运行标识 | 空 | 空 | 空 | 币种,总额,季度均值 |

运行及调用标识为 1–64 个 ASCII 字母、数字、下划线或连字符，区分大小写。回填和回答各自提供三个位置字段，金额以原始十进制文本传入冻结规则。本工具契约固定 2025 年 USD 报表，季度范围和参照值取自 Outcome 账本。

输出依次为协议判定、业务判词、证据状态和三项来源标识。绑定成功返回 `PASS / <Outcome 判词> / BOUND`，可用三项标识定位原调用与回填。归属或结构有误返回 `FAIL / UNVERIFIED / <原因>`，来源标识为 `-`。退出码 0 表示三项均满足验收，1 表示轨迹被拒或业务判错，2 表示用法、文件或账本错误。

该格式以独立采集的合成事件为输入。键相符仅证明文件内的对应关系，无法鉴别三条记录同时被改写的情况。
