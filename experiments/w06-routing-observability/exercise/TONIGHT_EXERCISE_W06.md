# 今晚动手做一次模型回退

打开同目录的 `W06ModelRoutingTracingExercise.java`。它有 35 行和三处 `return blank(...)`。场景是主模型刚结束一次尝试，你要判断能否换模型、剩余预算是否足够，并把这次决策接入同一条 trace。三个空各写一条返回语句即可。

1. **决定是否再调用。** 安全策略拒绝优先立停。收到 HTTP 响应时，仅 408、429、502、503、504 可回退。没有响应时，`http == 0` 配合 `timedOut` 表示传输超时。写完后解释为什么一条带安全拒绝的 503 也必须停。
2. **守住最后一笔预算。** `occupied` 包含已确认支出、在途预留和未知账单的隔离额。三个输入均为非负的十进制微美元。请用 `BigDecimal` 原生运算判断加上下一笔上界后是否仍付得起。先预测 `0.10 + 0.20` 对限额 `0.300` 的结果，再测多出 `0.001` 的情况。
3. **保住因果关系。** 让账本从给定的 `model` 创建名为 `fallback` 的子 span，属性可用空映射。自己核对新旧 span 的 trace ID、span ID 和导出记录的父 ID。任选一个子 span，用 `SpanContext.parse(child.traceparent())` 复验传播往返。

在含有本补丁的项目根目录运行以下 PowerShell 命令。练习依赖 W06 生产类，位于 Maven 源目录之外，方便保留你自己的答案。

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
& 'E:\Codex\_tools\w01\apache-maven-3.9.9\bin\mvn.cmd' -o -B '-Dmaven.repo.local=E:\Codex\_tools\w01\maven-repository' test
& "$env:JAVA_HOME\bin\java.exe" '-Dfile.encoding=UTF-8' -ea --class-path target/classes exercise/W06ModelRoutingTracingExercise.java
```

初次运行会提示第一个待填空号。完成三空后，断言全部满足时进程静默退出，`$LASTEXITCODE` 为 0。再加一条反例，例如权限拒绝同时带有残留超时标记。回到路由器测试，找出并发请求竞争同一租户最后一笔预算的用例，解释练习中的纯算式需在哪个临界区内执行。
