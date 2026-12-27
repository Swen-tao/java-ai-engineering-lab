package com.swentao.lab.w05;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.swentao.lab.w05.DurableSaga.Outcome.APPLIED;
import static com.swentao.lab.w05.DurableSaga.Outcome.REJECTED;
import static com.swentao.lab.w05.DurableSaga.Phase.COMPENSATED;
import static com.swentao.lab.w05.DurableSaga.Phase.COMPLETED;
import static org.junit.jupiter.api.Assertions.*;

/** 使用临时磁盘、实际文件锁和独立 JVM 核验恢复语义。所有效果与业务标识均为合成数据。 */
class DurableSagaTest {
    /** 每个测试独占目录，不共享真实业务状态。 */
    @TempDir Path root;

    /** 子进程缺失回执时，同键扣账只产生一次；此前确认过的步骤连回调也不能重入。 */
    @Test
    void processCrashAfterDebitReconcilesSameKeyAndSkipsConfirmedPrefix() throws Exception {
        String java = ProcessHandle.current().info().command().orElseThrow();
        String classpath = classDirectory(SagaCrashProbe.class) + File.pathSeparator + classDirectory(DurableSaga.class);
        Path log = root.resolve("child.log");
        Process child = new ProcessBuilder(java, "-cp", classpath, SagaCrashProbe.class.getName(), root.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(25, TimeUnit.SECONDS), "子进程未到达扣账中断点");
            assertEquals(23, child.exitValue(), () -> childOutput(log));
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor();
            }
        }
        assertEquals(List.of("reserve", "debit"), Files.readAllLines(root.resolve("attempts")));
        assertEquals(2, receiptCount());

        assertEquals(COMPLETED, SagaCrashProbe.saga(root, false).run());
        assertEquals(COMPLETED, SagaCrashProbe.saga(root, false).run());
        assertEquals(List.of("reserve", "debit", "debit", "notify"), Files.readAllLines(root.resolve("attempts")));
        assertEquals(3, receiptCount(), "重送同一扣账键不得增加一张扣账收据");
    }

    /** 确定拒绝后，沿提交顺序的逆序补偿；两种方向使用分开的操作键。 */
    @Test
    void rejectionCompensatesInReverseAndTerminalStateDoesNotReplay() throws IOException {
        var trace = new ArrayList<String>();
        List<DurableSaga.Step> plan = List.of(
                traced("a", APPLIED, trace), traced("b", APPLIED, trace),
                traced("c", REJECTED, trace), traced("d", APPLIED, trace));
        assertEquals(COMPENSATED, saga(plan).run());
        assertEquals(COMPENSATED, saga(plan).run());
        assertEquals(List.of("instance/a/apply", "instance/b/apply", "instance/c/apply",
                "instance/b/undo", "instance/a/undo"), trace);
    }

    /** 首步明确拒绝时，不能调用任何补偿或后续步骤。 */
    @Test
    void rejectionAtFirstStepCompensatesNothing() throws IOException {
        var trace = new ArrayList<String>();
        var plan = List.of(traced("first", REJECTED, trace), traced("later", APPLIED, trace));
        assertEquals(COMPENSATED, saga(plan).run());
        assertEquals(List.of("instance/first/apply"), trace);
    }

    /** 未知回执不允许越过该步或启动回滚；重启两次仍必须使用同一键。 */
    @Test
    void nullAndLostForwardReceiptsStopUntilReconciled() throws IOException {
        var trace = new ArrayList<String>();
        var attempts = new AtomicInteger();
        var uncertain = new DurableSaga.Step("second", key -> {
            trace.add(key);
            return switch (attempts.incrementAndGet()) {
                case 1 -> null;
                case 2 -> throw new IOException("lost acknowledgement");
                default -> APPLIED;
            };
        }, trace::add);
        var plan = List.of(traced("first", APPLIED, trace), uncertain, traced("third", APPLIED, trace));
        assertThrows(IOException.class, () -> saga(plan).run());
        assertThrows(IOException.class, () -> saga(plan).run());
        assertEquals(COMPLETED, saga(plan).run());
        assertEquals(List.of("instance/first/apply", "instance/second/apply", "instance/second/apply",
                "instance/second/apply", "instance/third/apply"), trace);
    }

    /** 某补偿回执丢失时保留逆序游标，重启不再触发已经确认的补偿。 */
    @Test
    void compensationRecoveryRetriesOnlyUnconfirmedKey() throws IOException {
        var trace = new ArrayList<String>();
        var refunds = new HashSet<String>();
        var uncertain = new DurableSaga.Step("b", key -> APPLIED, key -> {
            trace.add(key);
            if (refunds.add(key)) {
                throw new IOException("refund committed but acknowledgement lost");
            }
        });
        var plan = List.of(traced("a", APPLIED, trace), uncertain,
                traced("c", APPLIED, trace), traced("d", REJECTED, trace));
        assertThrows(IOException.class, () -> saga(plan).run());
        assertEquals(List.of("instance/a/apply", "instance/c/apply", "instance/d/apply",
                "instance/c/undo", "instance/b/undo"), trace);
        assertEquals(COMPENSATED, saga(plan).run());
        assertEquals(List.of("instance/a/apply", "instance/c/apply", "instance/d/apply",
                "instance/c/undo", "instance/b/undo", "instance/b/undo", "instance/a/undo"), trace);
        assertEquals(1, refunds.size());
    }

    /** 落盘失败保留旧确认点；重送产生同一键，可由接收端安全核对。 */
    @Test
    void failedCheckpointWriteResumesFromLastDurablePrefix() throws IOException {
        var keys = new ArrayList<String>();
        var blockOnce = new AtomicBoolean(true);
        var plan = List.of(new DurableSaga.Step("save", key -> {
            keys.add(key);
            if (blockOnce.getAndSet(false)) {
                Files.createDirectory(root.resolve("checkpoint.pending"));
            }
            return APPLIED;
        }, keys::add));
        assertThrows(IOException.class, () -> saga(plan).run());
        Files.move(root.resolve("checkpoint.pending"), root.resolve("simulated-obstruction"));
        assertEquals(COMPLETED, saga(plan).run());
        assertEquals(List.of("instance/save/apply", "instance/save/apply"), keys);
    }

    /** 另一个协调者在持锁时立即停止，不能调用效果端口或替换检查点。 */
    @Test
    void concurrentCoordinatorFailsBeforeEffects() throws IOException {
        var trace = new ArrayList<String>();
        var invocations = new AtomicInteger();
        var sameKey = List.of(traced("exclusive", APPLIED, trace));
        var running = new DurableSaga.Step("exclusive", key -> {
            invocations.incrementAndGet();
            IOException busy = assertThrows(IOException.class, () -> saga(sameKey).run());
            assertEquals("SAGA_BUSY", busy.getMessage());
            return APPLIED;
        }, trace::add);
        assertEquals(COMPLETED, saga(List.of(running)).run());
        assertEquals(1, invocations.get());
        assertTrue(trace.isEmpty());
    }

    /** 恢复时核对运行实例、步骤版本和顺序；不接受仅前缀长度相同的外来计划。 */
    @Test
    void changedInstanceOrPlanIsRefusedBeforeEffects() throws IOException {
        var trace = new ArrayList<String>();
        var first = traced("bind.v1", APPLIED, trace);
        var second = traced("post.v1", APPLIED, trace);
        assertEquals(COMPLETED, saga(List.of(first, second)).run());
        byte[] original = Files.readAllBytes(root.resolve("checkpoint"));
        var current = List.of(first, second);
        assertThrows(IOException.class, () -> new DurableSaga(root, "elsewhere", current).run());
        assertThrows(IOException.class, () -> saga(List.of(second, first)).run());
        assertThrows(IOException.class, () -> saga(List.of(first, traced("post.v2", APPLIED, trace))).run());
        assertThrows(IOException.class, () -> saga(List.of(first)).run());
        assertEquals(2, trace.size());
        assertArrayEquals(original, Files.readAllBytes(root.resolve("checkpoint")));
    }

    /** 校验和失效、截断和超长均原样保留，禁止把损坏进度当成首次运行。 */
    @Test
    void damagedCheckpointNeverResetsProgress() throws IOException {
        var trace = new ArrayList<String>();
        var plan = List.of(traced("one", APPLIED, trace));
        assertEquals(COMPLETED, saga(plan).run());
        Path path = root.resolve("checkpoint");
        String original = Files.readString(path);
        for (String corrupt : List.of("", original.substring(0, original.length() - 2),
                original.replace("COMPLETED", "RUNNING"), "X".repeat(257))) {
            Files.writeString(path, corrupt);
            assertThrows(IOException.class, () -> saga(plan).run());
            assertEquals(corrupt, Files.readString(path));
        }
        assertEquals(1, trace.size());
    }

    /** 即使校验和有效，也要拒绝不支持的版本、阶段和不可能的游标。 */
    @Test
    void checksummedButImpossibleStateFailsClosed() throws Exception {
        var trace = new ArrayList<String>();
        var plan = List.of(traced("one", APPLIED, trace));
        saga(plan).run();
        Path path = root.resolve("checkpoint");
        var original = Files.readAllLines(path);
        for (String state : List.of("RUNNING\n1", "COMPENSATING\n0", "COMPENSATING\n1", "COMPLETED\n0",
                "COMPENSATED\n1", "RUNNING\n-1", "RUNNING\n+0", "UNKNOWN\n0", "RUNNING\nnone")) {
            String body = original.get(0) + "\n" + original.get(1) + "\n" + state;
            String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(body.getBytes(StandardCharsets.US_ASCII)));
            Files.writeString(path, body + "\n" + checksum + "\n");
            assertThrows(IOException.class, () -> saga(plan).run());
        }
        Files.writeString(path, String.join("\n", original).replace(original.get(0), "future") + "\n");
        assertThrows(IOException.class, () -> saga(plan).run());
        // 仅版本不受支持，计划、阶段、游标和新校验和均有效。
        String future = String.join("\n", "future", original.get(1), original.get(2), original.get(3));
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(future.getBytes(StandardCharsets.US_ASCII)));
        String checkpoint = future + "\n" + digest + "\n";
        Files.writeString(path, checkpoint);
        var rejected = assertThrows(IOException.class, () -> saga(plan).run());
        assertEquals("INVALID_CHECKPOINT_OR_PLAN", rejected.getMessage());
        assertEquals(checkpoint, Files.readString(path));
        assertEquals(1, trace.size());
    }

    /** 构建计划时拒绝缺少幂等键、重复键、可能混淆分隔符及缺失端口。 */
    @Test
    void invalidOrDuplicateIdentitiesAndMissingPortsAreRejected() {
        var trace = new ArrayList<String>();
        var step = traced("step", APPLIED, trace);
        for (String invalid : new String[]{null, "", " ", "a/b", "a\nb", "k".repeat(129)}) {
            assertThrows(IllegalArgumentException.class, () -> traced(invalid, APPLIED, trace));
            assertThrows(IllegalArgumentException.class, () -> new DurableSaga(root, invalid, List.of(step)));
        }
        assertThrows(IllegalArgumentException.class, () -> saga(List.of(step, step)));
        assertThrows(IllegalArgumentException.class, () -> saga(List.of()));
        assertThrows(NullPointerException.class, () -> new DurableSaga.Step("step", null, trace::add));
        assertThrows(NullPointerException.class, () -> new DurableSaga.Step("step", key -> APPLIED, null));
    }

    /** 以稳定业务名打开测试目录，允许多次用新对象恢复。 */
    private DurableSaga saga(List<DurableSaga.Step> plan) {
        return new DurableSaga(root, "instance", plan);
    }

    /** 捕获端口实际收到的操作键，便于观察方向、顺序与重复调用。 */
    private static DurableSaga.Step traced(String name, DurableSaga.Outcome outcome, List<String> trace) {
        return new DurableSaga.Step(name, key -> {
            trace.add(key);
            return outcome;
        }, trace::add);
    }

    /** 仅计算独立接收端的真实落盘收据，不根据尝试次数推断效果。 */
    private long receiptCount() throws IOException {
        try (var receipts = Files.list(root.resolve("receipts"))) {
            return receipts.count();
        }
    }

    /** 按代码来源构造短类路径，子进程只需要测试夹具、Saga 及 Java 标准库。 */
    private static String classDirectory(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    /** 出错时保留子进程诊断的合成输出。 */
    private static String childOutput(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException failure) {
            throw new AssertionError("无法读取子进程诊断", failure);
        }
    }
}
