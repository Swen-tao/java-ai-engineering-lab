package com.swentao.lab.w05;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static java.nio.file.StandardOpenOption.APPEND;
import static java.nio.file.StandardOpenOption.CREATE;

/** 独立 JVM 的合成效果接收端。每个唯一扣账键原子创建一张本地收据，收据数量即扣账次数。 */
public final class SagaCrashProbe {
    /** 仅供子进程按参数运行。 */
    private SagaCrashProbe() {}

    /** 在扣账收据落盘后、协调者收到回执前强制退出，跳过 finally 和关闭钩子。 */
    public static void main(String[] args) throws IOException {
        saga(Path.of(args[0]), true).run();
        throw new IllegalStateException("CRASH_POINT_NOT_REACHED");
    }

    /** 父子进程均从同一业务计划创建全新对象，重启后只共享磁盘数据。 */
    static DurableSaga saga(Path root, boolean haltAfterDebit) throws IOException {
        Path receipts = Files.createDirectories(root.resolve("receipts"));
        var steps = new ArrayList<DurableSaga.Step>();
        for (String name : List.of("reserve", "debit", "notify")) {
            steps.add(new DurableSaga.Step(name, key -> {
                Files.writeString(root.resolve("attempts"), name + "\n", CREATE, APPEND);
                Path receipt = receipts.resolve(UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString());
                try {
                    Files.createFile(receipt);
                } catch (FileAlreadyExistsException confirmed) {
                    return DurableSaga.Outcome.APPLIED;
                }
                if (haltAfterDebit && name.equals("debit")) {
                    Runtime.getRuntime().halt(23);
                }
                return DurableSaga.Outcome.APPLIED;
            }, key -> { throw new AssertionError("unexpected compensation"); }));
        }
        return new DurableSaga(root.resolve("coordinator"), "process-probe", steps);
    }
}
