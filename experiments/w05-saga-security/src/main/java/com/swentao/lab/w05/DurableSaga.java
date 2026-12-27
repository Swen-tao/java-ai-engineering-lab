package com.swentao.lab.w05;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * 单个业务实例的确定性 Saga。调用方为每个实例提供专用本地目录，并为每个步骤提供能持久去重的执行者。
 * 检查点保存有序计划摘要和已确认前缀长度；同一位置有不同业务含义时必须更换步骤键。
 * 支持进程退出后恢复。原子替换和独占文件锁是本地文件系统的必要条件。
 */
public final class DurableSaga {
    /** 执行者按同一个幂等键查询或完成业务操作后给出的确定回执。 */
    public enum Outcome {
        /** 副作用已经提交，收到重复键时也返回同一结果。 */
        APPLIED,
        /** 已确定拒绝且没有副作用；同一键再次查询时结论稳定。 */
        REJECTED
    }

    /** 持久化的业务阶段。 */
    public enum Phase {
        /** 正向执行，游标指向首个未确认步骤。 */
        RUNNING,
        /** 已经拒绝后续执行，游标之前仍有待回滚的步骤。 */
        COMPENSATING,
        /** 所有正向步骤均已确认。 */
        COMPLETED,
        /** 拒绝发生后所有已提交步骤都已回滚。 */
        COMPENSATED
    }

    /** 正向效果端口。业务副作用与该键的回执须由接收端原子绑定，未知结果用异常报告。 */
    @FunctionalInterface
    public interface Forward {
        /** 只对新键产生副作用；旧键返回原业务回执。 */
        Outcome apply(String operationKey) throws IOException;
    }

    /** 补偿端口，接收端也必须原子记录补偿键和效果。 */
    @FunctionalInterface
    public interface Compensation {
        /** 正常返回表示补偿已确认；异常时停在当前步骤，下次沿用原键核对。 */
        void undo(String operationKey) throws IOException;
    }

    /**
     * 一个按业务语义固定的步骤。步骤名、版本及会改变副作用的输入须绑定到幂等键。
     * @param idempotencyKey 计划内唯一的非敏感业务标识，可包含版本或输入摘要
     * @param forward 查询或提交正向效果
     * @param compensation 查询或提交反向效果
     */
    public record Step(String idempotencyKey, Forward forward, Compensation compensation) {
        /** 在加载计划时拒绝无键或无法执行/补偿的步骤。 */
        public Step {
            requireId(idempotencyKey);
            Objects.requireNonNull(forward);
            Objects.requireNonNull(compensation);
        }
    }

    /** 已持久化的确认点。prefix 是仍然有效的正向效果数量。 */
    private record Checkpoint(Phase phase, int prefix) {}

    /** 业务标识不含分隔符，限定长度以避免含糊的复合键。 */
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    /** 格式版本；未知版本需显式迁移。 */
    private static final String FORMAT = "saga-checkpoint-1";
    /** 每个实例独占目录，暂存文件和最终文件在同一文件系统。 */
    private final Path directory;
    /** 跨实例隔离的非敏感标识。 */
    private final String sagaId;
    /** 绑定顺序且不可变的执行计划。 */
    private final List<Step> steps;
    /** 标识与有序步骤键的摘要，恢复时防止套用不同计划。 */
    private final String planDigest;

    /** 固定当前业务实例与完整计划，创建对象时不调用业务端口。 */
    public DurableSaga(Path directory, String sagaId, List<Step> steps) {
        this.directory = Objects.requireNonNull(directory);
        requireId(sagaId);
        this.sagaId = sagaId;
        this.steps = List.copyOf(steps);
        if (this.steps.isEmpty()) {
            throw new IllegalArgumentException("EMPTY_SAGA");
        }
        var keys = new HashSet<String>();
        var plan = new StringBuilder(sagaId);
        for (Step step : this.steps) {
            if (!keys.add(step.idempotencyKey())) {
                throw new IllegalArgumentException("DUPLICATE_STEP_KEY");
            }
            plan.append('\n').append(step.idempotencyKey());
        }
        this.planDigest = digest(plan.toString());
    }

    /** 恢复或新建实例，运行至终态。未知回执或存储失败时交回调用方，磁盘进度供下一次核对。 */
    public Phase run() throws IOException {
        Files.createDirectories(directory);
        // 锁定跨原子替换仍保持不变的独立文件；持锁期间只允许一个协调者推进此实例。
        try (FileChannel channel = FileChannel.open(directory.resolve("saga.lock"), CREATE, WRITE);
             FileLock lock = channel.tryLock()) {
            if (lock == null) {
                throw new IOException("SAGA_BUSY");
            }
            Path path = directory.resolve("checkpoint");
            Checkpoint state;
            if (Files.notExists(path, NOFOLLOW_LINKS)) {
                state = new Checkpoint(Phase.RUNNING, 0);
                save(path, state);
            } else {
                state = read(path);
            }
            while (state.phase() == Phase.RUNNING || state.phase() == Phase.COMPENSATING) {
                state = advance(state);
                save(path, state);
            }
            return state.phase();
        } catch (OverlappingFileLockException busy) {
            throw new IOException("SAGA_BUSY", busy);
        }
    }

    /** 每次最多确认一个效果；副作用后、落盘前中断时，恢复将携带相同操作键。 */
    private Checkpoint advance(Checkpoint state) throws IOException {
        int prefix = state.prefix();
        if (state.phase() == Phase.COMPENSATING) {
            Step step = steps.get(prefix - 1);
            step.compensation().undo(sagaId + "/" + step.idempotencyKey() + "/undo");
            return rollback(prefix - 1);
        }

        Step step = steps.get(prefix);
        Outcome outcome = step.forward().apply(sagaId + "/" + step.idempotencyKey() + "/apply");
        if (outcome == null) {
            throw new IOException("SAGA_OUTCOME_UNKNOWN");
        }
        if (outcome == Outcome.REJECTED) {
            // 仅在确定本步没有发生效果时回滚。拒绝后的方向先落盘，才调用第一个补偿。
            return rollback(prefix);
        }
        int next = prefix + 1;
        return new Checkpoint(next == steps.size() ? Phase.COMPLETED : Phase.RUNNING, next);
    }

    /** 将仍需补偿的前缀持久化；归零时永久进入补偿终态。 */
    private static Checkpoint rollback(int remaining) {
        return new Checkpoint(remaining == 0 ? Phase.COMPENSATED : Phase.COMPENSATING, remaining);
    }

    /** 读取并严格核对版本、校验和、实例计划及阶段游标，损坏时在任何业务回调前停止。 */
    private Checkpoint read(Path path) throws IOException {
        // 当前格式固定为 ASCII 且小于 256 字节。限制实际读取量以隔离损坏或超长文件。
        byte[] bytes;
        try (var input = Files.newInputStream(path)) {
            bytes = input.readNBytes(257);
        }
        if (bytes.length > 256) {
            throw new IOException("INVALID_CHECKPOINT");
        }
        String[] fields = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
        if (fields.length != 6 || !fields[5].isEmpty() || !FORMAT.equals(fields[0])
                || !planDigest.equals(fields[1])) {
            throw new IOException("INVALID_CHECKPOINT_OR_PLAN");
        }
        String body = String.join("\n", fields[0], fields[1], fields[2], fields[3]);
        if (!digest(body).equals(fields[4])) {
            throw new IOException("INVALID_CHECKPOINT_CHECKSUM");
        }
        try {
            Phase phase = Phase.valueOf(fields[2]);
            int prefix = Integer.parseInt(fields[3]);
            boolean valid = switch (phase) {
                case RUNNING -> prefix >= 0 && prefix < steps.size();
                case COMPENSATING -> prefix > 0 && prefix < steps.size();
                case COMPLETED -> prefix == steps.size();
                case COMPENSATED -> prefix == 0;
            };
            if (!valid || !Integer.toString(prefix).equals(fields[3])) {
                throw new IOException("INVALID_CHECKPOINT_CURSOR");
            }
            return new Checkpoint(phase, prefix);
        } catch (IllegalArgumentException malformed) {
            throw new IOException("INVALID_CHECKPOINT_STATE", malformed);
        }
    }

    /** 先刷写完整暂存文件，再原子替换检查点；不支持原子替换时抛错并保留上个确认点。 */
    private void save(Path path, Checkpoint state) throws IOException {
        String body = String.join("\n", FORMAT, planDigest, state.phase().name(), Integer.toString(state.prefix()));
        ByteBuffer content = StandardCharsets.US_ASCII.encode(body + "\n" + digest(body) + "\n");
        Path pending = directory.resolve("checkpoint.pending");
        try (FileChannel channel = FileChannel.open(pending, CREATE, WRITE, TRUNCATE_EXISTING)) {
            while (content.hasRemaining()) {
                channel.write(content);
            }
            channel.force(true);
        }
        Files.move(pending, path, ATOMIC_MOVE, REPLACE_EXISTING);
    }

    /** 检查调用方给出的稳定标识，避免空键、换行、分隔符和超长键。 */
    private static void requireId(String value) {
        if (value == null || !ID.matcher(value).matches()) {
            throw new IllegalArgumentException("INVALID_SAGA_IDENTIFIER");
        }
    }

    /** SHA-256 校验意外损坏和配置错配；目录的写权限由调用方限定。 */
    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", missing);
        }
    }
}
