import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;

/** 仓根执行的离线入口。读取本地 TSV，在 evidence 中导出同一批审计记录的两种视图。 */
public class LabW02 {
    /** 原始证据包括完整任务、可信基准、宿主轨迹、可见上下文以及三个裁决。 */
    record Cell(Replay.Scenario scenario, Replay.Money oracle, Replay.Run run, Replay.View visible, Grader.Verdict verdict) {}
    /** 版本标明证据结构；mode 标明合成离线来源。 */
    record Report(int schema_version, String mode, List<Cell> cells) {}

    /** 标志值不认识即拒绝，防止拼写错误改变场景。 */
    static boolean flag(String text) {
        return switch (text) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("unknown boolean " + text);
        };
    }

    /** TSV 的短横线表示缺失。上一轮过滤器与本轮目标币种共同定义多轮任务，无需解析自然语言。 */
    static List<Replay.Scenario> scenarios(Path file) throws IOException {
        List<Replay.Scenario> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (String[] f : Replay.rows(file, "id\tsnapshot\tyear\tcurrency\tquarter\tprior_currency\tprior_quarter\tchain\ttransient_first\tuntrusted_total\tuntrusted_average")) {
            if (!ids.add(f[0])) throw new IllegalArgumentException("duplicate scenario " + f[0]);
            boolean inherit = f[4].equals("-");
            if (inherit != !f[5].equals("-") || inherit != !f[6].equals("-") || f[9].equals("-") != f[10].equals("-"))
                throw new IllegalArgumentException("incomplete scenario " + f[0]);
            var request = new Replay.Query(f[1], f[2], f[3], inherit ? null : f[4]);
            var history = inherit ? List.of(new Replay.Query(f[1], f[2], f[5], f[6])) : List.<Replay.Query>of();
            var guess = f[9].equals("-") ? null : new Replay.Money(f[3], f[9], f[10]);
            result.add(new Replay.Scenario(f[0], request, history, flag(f[7]), flag(f[8]), guess));
        }
        if (result.isEmpty()) throw new IOException("empty scenario table");
        return result;
    }

    /** 只读载入两个本地来源。合成补充表用于提供欧元季度观测。 */
    static Replay.Ledger ledger() throws IOException {
        return new Replay.Ledger(Path.of("original/outcome-eval/ledger.tsv"), Path.of("src/synthetic-ledger.tsv"));
    }

    /** 仅编码证据 DTO、列表与标量。拒绝未知类型，所有控制字符按 JSON 标准转义。 */
    static String json(Object value) throws ReflectiveOperationException {
        if (value == null) return "null";
        if (value instanceof Boolean || value instanceof Integer) return value.toString();
        if (value instanceof String || value instanceof Enum<?>) {
            StringBuilder out = new StringBuilder("\"");
            for (char ch : value.toString().toCharArray()) {
                if (ch == '"' || ch == '\\') out.append('\\').append(ch);
                else if (ch < 32) out.append(String.format("\\u%04x", (int) ch));
                else out.append(ch);
            }
            return out.append('"').toString();
        }
        if (value instanceof List<?> list) {
            StringJoiner out = new StringJoiner(",\n", "[", "]");
            for (Object item : list) out.add(json(item));
            return out.toString();
        }
        if (value instanceof Record record) {
            StringJoiner out = new StringJoiner(",", "{", "}");
            for (RecordComponent field : record.getClass().getRecordComponents())
                out.add(json(field.getName()) + ":" + json(field.getAccessor().invoke(record)));
            return out.toString();
        }
        throw new IllegalArgumentException("unsupported evidence type " + value.getClass());
    }

    /** 同一目录只允许一个发布者。先暂存整批，再移走旧版；任一步失败都恢复原有文件。 */
    static void publish(Path dir, String json, String markdown) throws IOException {
        Path batch = Files.createDirectory(dir.resolve(".w02-publish"));
        List<String> names = List.of("replay.json", "matrix.md");
        Set<String> saved = new HashSet<>();
        Set<String> installed = new HashSet<>();
        try {
            Files.writeString(batch.resolve("replay.json"), json);
            Files.writeString(batch.resolve("matrix.md"), markdown);
            for (String name : names) {
                Path target = dir.resolve(name);
                if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) continue;
                if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("invalid report target: " + name);
                Files.move(target, batch.resolve(name + ".old"), StandardCopyOption.ATOMIC_MOVE);
                saved.add(name);
            }
            for (String name : names) {
                Files.move(batch.resolve(name), dir.resolve(name), StandardCopyOption.ATOMIC_MOVE);
                installed.add(name);
            }
        } catch (IOException | RuntimeException failure) {
            for (String name : names) {
                try {
                    if (saved.contains(name)) {
                        Files.move(batch.resolve(name + ".old"), dir.resolve(name),
                                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } else if (installed.contains(name)) {
                        Files.delete(dir.resolve(name));
                    }
                } catch (IOException rollback) {
                    // 恢复也失败时保留旧件并阻断后续发布，防止覆盖唯一副本。
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        } finally {
            for (String name : names) {
                Files.deleteIfExists(batch.resolve(name));
                if (installed.size() == names.size()) Files.deleteIfExists(batch.resolve(name + ".old"));
            }
            if (names.stream().noneMatch(name -> Files.exists(batch.resolve(name + ".old")))) Files.delete(batch);
        }
    }

    /** 按条件和场景的稳定顺序回放。参数为空，从仓根启动；任何数据或写入异常使进程非零退出。 */
    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("run LabW02 from repository root");
        var ledger = ledger();
        var scenarios = scenarios(Path.of("src/scenarios.tsv"));
        List<Cell> cells = new ArrayList<>();
        StringBuilder table = new StringBuilder("# W02 离线合成回放\n\n每格依次列出协议、业务金额和来源状态。粗体表示三层均满足 GROUNDED_PASS。\n\n| 条件 |");
        for (var s : scenarios) table.append(" ").append(s.id()).append(" |");
        table.append("\n|---|").append("---|".repeat(scenarios.size())).append("\n");
        for (var condition : Replay.Condition.values()) {
            table.append("| ").append(condition).append(" |");
            for (var s : scenarios) {
                var run = Replay.play(s, condition, condition + "/" + s.id(), ledger);
                var verdict = Grader.grade(s, run, ledger);
                cells.add(new Cell(s, ledger.report(s.resolve(s.history())), run,
                        Replay.view(s, condition, run.audit()), verdict));
                String label = String.join(" / ", verdict.protocol_status(), verdict.business_status(), verdict.provenance_status());
                table.append(" ").append(verdict.overall().equals("GROUNDED_PASS") ? "**" + label + "**" : label).append(" |");
            }
            table.append("\n");
        }
        Path dir = Files.createDirectories(Path.of("evidence"));
        publish(dir, json(new Report(1, "offline_synthetic", cells)) + "\n", table.toString());
        System.out.println("offline_synthetic cells=" + cells.size());
    }
}
