# 今晚动手写 W05

打开同目录的 `W05AgentSagaSecurityExercise.java`。它有 35 行，三个空，使用 Java 17 标准库。在 PowerShell 中从仓库根运行，每填一处就看哪个字母变成 `true`。

```powershell
& 'C:\Program Files\Java\jdk-17\bin\java.exe' '-Dfile.encoding=UTF-8' exercise/W05AgentSagaSecurityExercise.java
```

| 空 | 亲手补上的规则 | 自查 |
|---|---|---|
| A | 拒绝 null、空白键；用回执集合判断是否第一次登记这个键。 | 连续传入同一业务键，只允许记一次账。 |
| B | 在副本上翻转已完成步骤的顺序。 | 三步完成后，第一个撤销最后完成的步骤；空计划返回空列表。 |
| C | 修复预算以剩余次数计。格式错误与越权同时出现时，越权优先。 | 尝试一个工具回复声称有新权限的情形。把 `denied` 设为 true，即使还有次数也必须停止。 |

空白模板预期打印 `A=false B=false C=false` 并以非零状态退出。完成时应得到 `A=true B=true C=true`，退出码 0。可以再把 C 中的预算条件故意写成允许零次，观察哪个检查先变红。

**思考题**　如果进程在记账成功、写 Checkpoint 之前退出，单靠内存中的 A 能否避免重启后再记一次？结合 `DurableSaga` 中传给步骤的键，指出下游需要把哪两项写入同一事务。
