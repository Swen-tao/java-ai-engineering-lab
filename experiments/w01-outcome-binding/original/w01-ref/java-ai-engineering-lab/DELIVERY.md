# agent-context-lab 交付说明

## 结果

Java 17 的独立模块已实现，31项Java确定性测试及4项Python证据脚本回归已通过，Maven离线clean verify与默认Boot启动已通过。
本次真实模型API调用为0，未读真实Key、未提交GitHub。真实模型入口只准备，状态为NOT_RUN。

源码基于远端main：`17a2e953c938f5336e914a5a1c2a94cc2a2665f0`。开始与交付前复核远端SHA一致。
原仓库只有README、LICENSE和Java忽略规则，本轮只新增一个agent-context-lab模块及配套说明/证据。

## 快速运行

```bash
cd java-ai-engineering-lab/agent-context-lab
mvn -B -ntp clean verify
python scripts/verify.py
```

首次Maven命令需要下载依赖及插件；Python入口随后用`mvn -o`离线复验并保存证据。
使用JDK17、Maven3.9.x和Python3.10+；源码包不包含这些工具或依赖缓存。
不使用Python也可以`mvn -o test`及`java -jar target/agent-context-lab-0.1.0-SNAPSHOT.jar`。

默认模式`OFFLINE_TOOL_CHECK`只查询Java固定工具，不是模型实验。真实入口与密钥环境配置详见agent-context-lab/README.md。

## 测试与证据索引

- `evidence/w01-agent-foundation/20261129T161504Z_verify_044b939e/`：审查前29项测试与默认启动。
- `evidence/w01-agent-foundation/20261129T162147Z_verify_7e3d26e1/`：修订后31项Java、4项Python、离线构建和默认启动。
- `evidence/w01-agent-foundation/cli-gates/`：实际Java17 JAR子进程检查无授权、缺Key、缺模型、未知参数，均按预期退出2，模型调用为0。
- `evidence/w01-agent-foundation/preparation/`：环境负结果、先失败后通过记录、独立审查与修正决定。
- `evidence/w01-agent-foundation/resolved-runtime.txt`：实际jar内框架构件和应用class major=61（Java17）。

最终测试验证的是程序工具链与约束。远端模型工具选择、API权限、真实token/成本/延迟均未验证。

## 复用与范围

PAIOS可参考工具契约、受限循环、错误传播和证据分层方法。本次没有接入PAIOS身份、长期记忆、授权或支付功能。
固定中文输出格式是有意的W01验收约束；它会拒绝自由改写，不是通用语义事实校验器。
调用上限指最多3次ChatModel调用；SDK重试为0并禁止相同模型POST正文重放，不等于所有底层TCP/TLS交换均只发生一次。

W01整体仍未完成：原始Python实验、书籍/源码完整学习和真实模型验收需要后续执行；不应关闭Issue #2。

## 使用已有仓库

将此交付中的agent-context-lab、docs、evidence和BASELINE.json放入你的现有java-ai-engineering-lab仓库即可，无需新建仓库。
根README和忽略规则的新增内容可按本次变化合并。此ZIP不包含.git元数据，也不执行任何Git写操作。

## 源码包解压复验

已把候选源码ZIP解压到全新目录，从该目录执行离线clean verify、4项Python回归和默认JAR启动，结果全部通过：31项Java，0失败、0错误、0跳过。

证据：`evidence/w01-agent-foundation/archive-roundtrip/20261129T162633Z_verify_3527820a`。

`SOURCE-VERIFICATION.json`保存本次测试对应的源码哈希，已逐文件确认交付源码与解压验证件完全一致。封包后只补充证据和本文档，没有修改已测试代码。
