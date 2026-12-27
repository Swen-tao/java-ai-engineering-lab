# agent-context-lab

一个可独立构建的 W01 订单查询实验。固定业务事实：

```json
{"orderId":"A1001","status":"SHIPPED","description":"已发货"}
```

固定模型任务：`请查询订单 A1001 当前状态，并用中文向用户解释。`

**默认启动与普通测试均不调用真实模型。真实模型入口已实现，本次交付没有执行真实模型实验。**
完整 W01 Issue 中的 Python 实验、原书阅读与 W02 消融不属于本轮完成范围。

## 1. 版本锁定与兼容性

| 项目 | 本模块锁定值 | 依据与取舍 |
|---|---|---|
| Java | 17，compiler release=17 | 本次使用真实 Zulu JDK 17.0.17 编译/运行；不以 Java 21 编译结果冒充 Java 17 实测 |
| Spring Boot | 4.2.0 | 官方最低要求 Java 17 |
| Spring AI | 2.1.0 BOM | 2.1.x 对应 Boot 4.2.x；使用正式 Maven Central 构件 |
| JUnit Jupiter | 5.14.5 BOM | W01 指定 JUnit 5；显式覆盖 Boot 默认 JUnit 6，不引入完整 Boot test starter |
| Maven | 验证时 3.9.9 | 本地需安装 Maven；建议使用同版本或兼容的 3.9.x |
| JSON | 应用代码使用 Jackson 3 | 使用 tools.jackson 包；OpenAI SDK 内部仍传递 Jackson 2，包名分离，实际构件已记录 |

官方资料核对后还实际执行了依赖解析、Java 17 编译及测试，见交付证据。

参考：[Boot 系统要求](https://docs.spring.io/spring-boot/system-requirements.html)、[AI 2.1 系列兼容说明](https://docs.spring.io/spring-ai/reference/2.1-SNAPSHOT/get-started/project-setup.html)、[AI 2.1 升级说明](https://docs.spring.io/spring-ai/reference/2.1-SNAPSHOT/upgrading/spring-ai-2-1.html)、[JUnit 5.14.5](https://docs.junit.org/5.14.5/release-notes.html)。
其中 AI 系列说明位于后续 Snapshot 文档，描述整个 2.1.x 系列；实际依赖锁定的是正式 2.1.0，不使用 Snapshot。

## 2. 先运行离线基线

要求 JDK 17、Maven、可选 Python 3.10+（用于自动收集证据）。`JAVA_HOME` 应指向 JDK 17。
在解压目录进入本模块：

```bash
cd java-ai-engineering-lab/agent-context-lab
java -version
mvn -version
```

首次构建需要下载 Maven 依赖及插件，这些下载不调用模型 API：

```bash
mvn -B -ntp clean verify
```

依赖缓存就绪后，可以真正离线重复构建、测试并启动默认程序：

```bash
python scripts/verify.py
```

脚本实际执行 Python 证据校验回归测试、`mvn -o -B -ntp clean verify` 和默认 `java -jar`，记录命令、退出码、耗时、测试报告及启动输出。
除退出码外，还检查没有跳过测试、启动证据确为零模型调用，并核对 A1001 的实际工具结果。
它从子进程环境中移除 `OPENAI_*`、`SPRING_AI_*` 和 `LAB_ALLOW_LIVE_API*`，不会启用真实模型。
若依赖或插件尚未缓存，离线构建会失败并保留错误；请先执行前面的首次构建命令。

如无需自动收集证据，普通命令为：

```bash
mvn -o -B -ntp test
java -jar target/agent-context-lab-0.1.0-SNAPSHOT.jar
```

默认启动输出一行摘要，关键字段应为：

```text
mode=OFFLINE_TOOL_CHECK ... success=true modelCalls=0 toolCalls=1 error=NONE
```

这是直接调用真实 Java 工具的检查。实际订单 JSON 保存在本次运行的 `request-response.json` 中，不能把这行输出理解为已完成真实模型 Tool Calling。

默认保存到仓库根的 `evidence/w01-agent-foundation/<UTC时间>-<UUID>/`。需自定义位置时：

```bash
java -jar target/agent-context-lab-0.1.0-SNAPSHOT.jar --lab.evidence-dir=./my-evidence
```

`scripts/verify.py --maven <Maven启动文件> --repo <已有缓存目录>` 可指定工具路径和缓存。
此源码包不包含本次机器的 JDK、Maven、代理设置或依赖缓存。

## 3. 真实模型入口：以后明确授权时再执行

本次交付没有调用这个真实路径，也没有替你查询账号可用模型、余额或实际用量。
模型 ID 必须由你显式指定，并在账号中可用、支持 Chat Completions 工具调用。
没有默认模型，也不会另做一次计费的“连通性测试”。

必须同时满足四项：

1. 命令带 `--lab.live=true`。
2. 环境变量 `LAB_ALLOW_LIVE_API=true`。
3. 环境变量 `OPENAI_API_KEY` 非空。
4. 环境变量 `OPENAI_MODEL` 非空。

在 IDE 中把后三项配置为进程环境变量，再运行：

```bash
java -jar target/agent-context-lab-0.1.0-SNAPSHOT.jar --lab.live=true
```

也可在 Windows/Linux 的模块目录执行 `python`，粘贴下面的代码，以隐藏输入方式提供密钥。**这段代码会启用并调用真实 API，仅在准备进行真实实验时运行。**

```python
import getpass
import os
import subprocess

env = os.environ.copy()
env["OPENAI_API_KEY"] = getpass.getpass("OpenAI API Key: ")
env["OPENAI_MODEL"] = input("可用且支持工具调用的模型 ID: ").strip()
env["LAB_ALLOW_LIVE_API"] = "true"
completed = subprocess.run(
    ["java", "-jar", "target/agent-context-lab-0.1.0-SNAPSHOT.jar", "--lab.live=true"],
    env=env,
)
print("exit_code =", completed.returncode)
env.pop("OPENAI_API_KEY", None)
```

`env.example` 仅供参考，不会自动读取 `.env`。不要把密钥放进源码、配置文件或命令行参数。

入口固定为 OpenAI 官方 `/v1`，没有代理 Provider 扩展。SDK 自动重试为 0，单次超时 30 秒，输出上限 512 token，关闭并行工具调用。
另以一次性请求体阻止底层传输重放同一个模型 POST 正文；离线测试验证了第二次写入会被拒绝。连接建立和不带该请求体的网络交换不计作此处的模型调用，也没有做真实网络故障注入实验。
服务最多发起 3 次模型请求，通常完成本任务需要 2 次。最大请求数不是美元预算；真实 token 与计费仍取决于模型和供应商。
有些推理模型会把输出预算用于内部推理，可能无法在此小预算内完成格式要求；失败会记录，程序不自动增大预算或重新运行。

## 4. Java 调用链与设计取舍

`Boot CLI → 环境校验 → 完整 OpenAiChatOptions → AgentService.ask(question) → ChatModel.call → Tool Call 校验 → ToolCallingManager → OrderLookupTool → conversationHistory → 下一次 ChatModel.call → 验收答复 → 证据`

- `@Tool(name="lookupOrder")` 和 `@ToolParam` 生成 JSON Schema；必填字段为字符串 `orderId`。
- `OrderLookupTool` 只接受 `A` 加四位数字；未知订单明确抛 `ORDER_NOT_FOUND`，不编造状态。
- 模型决定是否调用工具；程序不会伪造 Tool Call。没有使用工具的答复一律失败。
- Spring AI 2.x 的 ChatModel 本身不执行工具；官方 ToolCallingManager 完成调用及消息回填。
- 每轮最多一个 `lookupOrder`；第 3 次模型响应还请求工具时停止，不再执行无法回填的第三批工具。
- 工具异常直接抛出并记为 `TOOL_ERROR`，不会当普通结果转成成功。
- JSON 中的重复参数名直接拒绝，避免同一 `orderId` 出现歧义。
- 同一个完整 options 贯穿模型构造和每次 Prompt，保留模型 ID、连接、重试、工具等配置。

模型最后必须输出：

```text
订单 A1001 当前状态为 SHIPPED（已发货）。
```

这句话由模型输出；应用根据已执行工具返回的字段构造 expected 并做精确核对。多余的预计送达时间、快递单号或自由改写都会失败。
这样能确定性验收单一场景，代价是拒绝部分含义正确的自由表达；不应宣传成通用语义事实校验器。

## 5. 测试证明什么

| 层次 | 实际执行对象 | 可以证明 | 不能证明 |
|---|---|---|---|
| 工具测试 | 真实 OrderLookupTool、Schema 与回调 | 成功数据、未知/错误输入、注册契约 | 真实模型会选择该工具 |
| AgentService 测试 | 真实服务与 Spring AI 管理器；只替换远端模型 | 回填、循环上限、失败拒绝、输出事实契约、usage累计 | 真实模型质量或线上连通 |
| Runtime 测试 | 真实配置校验与 JSON 保存；注入脚本模型 | 双开关、缺密钥、无默认模型、脱敏、退出码、证据隔离 | 账号权限、赠额或真实计费 |
| 默认 jar 启动 | 真实 Boot 应用及业务工具 | 独立启动与工具结果、默认零模型调用 | 真实 Tool Calling |
| 未来 live 入口 | 真实 OpenAiChatModel | 只有真正运行后才能判断 | 本次未运行，因此保持 NOT_RUN |

普通 `mvn test` 没有真实模型测试，另排除了 `live` tag。Runtime 注入模型的测试构造器只能产生 `SCRIPTED_TEST` 标记。
用量累计测试中的数字是显式合成夹具，只验证求和；真实实验缺失 usage 时记 `null`，不会借用夹具数字。
Python 收集脚本另有 8 项回归测试，覆盖相对路径、测试漏收集或跳过、报告损坏或重复、Maven 版本检查失败、启动证据缺失或矛盾、错误订单事实。测试使用模拟的外部进程响应，独立统计。脚本按本模块的测试布局核对每个 `*Test.java` 对应的 Surefire 套件及套件内唯一的用例名。

## 6. 证据与失败定位

应用每次运行创建新目录，不覆盖已有结果：

| 文件 | 内容 |
|---|---|
| `run-start.json` | 模式、开始时间与已写入的启动记录 |
| `run.json` | 成败、错误码、最终答复、逐轮业务消息轨迹 |
| `metrics.json` | 模型调用尝试数、工具执行尝试数、各类 token、耗时；成本未知为 null |
| `request-response.json` | 各轮请求、模型响应、Tool Call ID 与 Tool Result；离线模式为直接工具输入输出 |
| `environment.md` | Java、OS、框架版本、模型配置 |

`verify.py` 还保存 `commands.txt/json`、`java-test-output.txt`、去除宿主系统属性的 Surefire 报告、Java/Maven 版本、默认启动输出和结论。
SDK 请求头、API Key、原始供应商异常正文不会进入证据。业务响应中意外回显配置密钥时也会脱敏。
基础日志只含 traceId、轮次、计数和安全错误码；不输出模型正文或 options。
同一次 CLI 运行的目录、启动记录、模型日志及最终证据使用同一 traceId。

| 退出码 | 含义 |
|---:|---|
| 0 | 当前模式检查成功；需同时检查 mode 才能知道是不是 live |
| 1 | 模型或业务验收失败 |
| 2 | 参数/授权/密钥/模型配置不满足 |
| 3 | 无法写证据；如果发生在启动前，不会调用模型 |

典型错误：`LIVE_NOT_AUTHORIZED`、`MISSING_OPENAI_API_KEY`、`MISSING_OPENAI_MODEL`、`MODEL_ERROR`、`TOOL_ERROR`、`TOOL_NOT_USED`、`MODEL_CALL_LIMIT`、`ANSWER_NOT_GROUNDED`。
`modelCalls` 计入失败尝试，不是成功响应数；没有响应的调用缺少 token 数据，不能由失败推断零计费。

## 7. 明确不扩展的部分

没有 Controller、前端、数据库、Redis、MCP 服务、长期记忆、通用 Agent 框架或其他周次模块。
没有修改 PAIOS、SWENTAO、ACPL 或 Aeviter。对 PAIOS 的价值仅为工具契约、受限循环和证据方法，详见[架构说明](../docs/architecture/week01-agent-loop.md)。

原始仓库与任务依据见 [BASELINE.json](../BASELINE.json) 和 [W01 Issue #2](https://github.com/Swen-tao/java-ai-engineering-lab/issues/2)。
本次本地代码没有 Git commit、push、PR 或远端 Issue 更新。整个 W01 仍需后续真实模型与 Python 部分验收。
