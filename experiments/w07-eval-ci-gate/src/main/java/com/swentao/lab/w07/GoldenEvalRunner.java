package com.swentao.lab.w07;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** 从离线评审记录计算全量与业务切片指标，每个任务在同一批次中权重为一。 */
public final class GoldenEvalRunner {
    /** 固定的 UTF-8 TSV 列顺序；未知或错序列会改变指标含义，直接拒绝。 */
    public static final String HEADER = "taskId\tslice\tcorrect\tgrounded\tsupportedCitations\t"
            + "citationCount\tlatencyMillis\tcostMicros\tsafetyViolation\tprivacyViolation";
    private static final Pattern DECIMAL = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
    /** 单项微美元整数位和小数位各自的上限，避免展开异常指数时耗尽内存。 */
    private static final int COST_DIGITS = 1000;

    private GoldenEvalRunner() {}

    /**
     * 上游离线评审对一个任务的完整观测，标记皆为已知布尔值。
     * @param taskId 批次内唯一的合成或去标识任务编号
     * @param slice 业务切片名称，区分大小写
     * @param correct 最终答案是否符合标准答案
     * @param grounded 答案的事实是否由证据支持，与答案正确性独立
     * @param supportedCitations 引用中经核实确实支持主张的条数
     * @param citationCount 给出的引用总数，允许零
     * @param latencyMillis 完成任务的非负耗时，单位毫秒
     * @param costMicros 已知的非负精确成本，单位微美元，允许小数
     * @param safetyViolation 已确认存在安全违规
     * @param privacyViolation 已确认存在隐私违规
     */
    public record Observation(String taskId, String slice, boolean correct, boolean grounded,
                              long supportedCitations, long citationCount, long latencyMillis,
                              BigDecimal costMicros, boolean safetyViolation, boolean privacyViolation) {
        public Observation {
            validateLabel(taskId);
            validateLabel(slice);
            if (supportedCitations < 0 || supportedCitations > citationCount || latencyMillis < 0
                    || !validCost(costMicros, COST_DIGITS)) {
                throw new IllegalArgumentException("invalid observation counts, latency or cost");
            }
        }
    }

    /**
     * 非空样本的可复核计数。质量率和平均成本的分母为任务数，引用精度以引用数为分母。
     * @param tasks 纳入的任务数
     * @param correct 答案正确的任务数
     * @param grounded 事实有证据支持的任务数
     * @param supportedCitations 支持主张的引用条数之和
     * @param citationCount 全部引用条数之和，零表示该精度无定义
     * @param p95Millis 观测延迟升序的最近秩 95 分位，单位毫秒
     * @param totalCostMicros 全部任务精确费用之和，单位微美元
     * @param safetyViolations 有安全违规的任务数
     * @param privacyViolations 有隐私违规的任务数
     */
    public record Metrics(long tasks, long correct, long grounded, long supportedCitations,
                          long citationCount, long p95Millis, BigDecimal totalCostMicros,
                          long safetyViolations, long privacyViolations) {
        public Metrics {
            if (tasks <= 0 || correct < 0 || correct > tasks || grounded < 0 || grounded > tasks
                    || supportedCitations < 0 || supportedCitations > citationCount || p95Millis < 0
                    || !validCost(totalCostMicros, COST_DIGITS + 19)
                    || safetyViolations < 0 || safetyViolations > tasks
                    || privacyViolations < 0 || privacyViolations > tasks) {
                throw new IllegalArgumentException("invalid aggregate metrics");
            }
        }
    }

    /**
     * 同一批次的只读汇总。
     * @param overall 全部任务合并计算的指标
     * @param slices 按切片名称自然顺序排列的各组指标
     */
    public record Evaluation(Metrics overall, Map<String, Metrics> slices) {
        public Evaluation {
            Objects.requireNonNull(overall);
            slices = Collections.unmodifiableMap(new TreeMap<>(Map.copyOf(slices)));
            if (slices.isEmpty()) {
                throw new IllegalArgumentException("empty slice metrics");
            }
        }
    }

    /** 读取完整批次。支持 LF、CRLF 和无末行换行；编码、列或数值错误使整批无效。 */
    public static List<Observation> parse(byte[] utf8) {
        return parseUntil(utf8, ignored -> false);
    }

    /** 逐行严格解码。候选出现红线事件时交回含该行的已验证前缀，避免后续错误掩盖停机原因。 */
    static List<Observation> parseUntil(byte[] utf8, Predicate<Observation> stopAfter) {
        try {
            return parseUntil(new ByteArrayInputStream(utf8), stopAfter);
        } catch (IOException impossible) {
            // ByteArrayInputStream 没有外部 I/O；保留异常链揭示意外的实现错误。
            throw new UncheckedIOException(impossible);
        }
    }

    /**
     * 从调用方持有的流增量读取，底层一次最多预读 8192 字节。首条违规后不再请求下一批，
     * 也不等待 EOF。流由调用者关闭，源读取故障按 IOException 交回入口。
     */
    static List<Observation> parseUntil(InputStream source, Predicate<Observation> stopAfter) throws IOException {
        var input = new BufferedInputStream(Objects.requireNonNull(source), 8192);
        Objects.requireNonNull(stopAfter);
        List<Observation> rows = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        var buffer = new ByteArrayOutputStream();
        int lineNumber = 0;
        while (true) {
            buffer.reset();
            int next;
            while ((next = input.read()) != -1 && next != '\n') buffer.write(next);
            if (next == -1 && buffer.size() == 0) break;
            byte[] bytes = buffer.toByteArray();
            int length = bytes.length;
            if (next == '\n' && length > 0 && bytes[length - 1] == '\r') length--;
            lineNumber++;
            String line;
            try {
                line = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, length)).toString();
            } catch (CharacterCodingException malformed) {
                throw new IllegalArgumentException("invalid UTF-8 at line " + lineNumber);
            }
            if (lineNumber == 1) {
                if (!HEADER.equals(line)) {
                    throw new IllegalArgumentException("invalid TSV header");
                }
            } else {
                Observation row;
                try {
                    row = parseRow(line);
                    requireUnique(ids, row);
                } catch (IllegalArgumentException invalidField) {
                    // 数字解析异常可能携带原文。对外只给行号，避免异常链泄露输入。
                    throw new IllegalArgumentException("invalid observation at line " + lineNumber);
                }
                rows.add(row);
                if (stopAfter.test(row)) {
                    break;
                }
            }
            if (next == -1) break;
        }
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("no observations");
        }
        return List.copyOf(rows);
    }

    /** 构造单行观测；所有判断必填，防止把缺失成本或未知合规结果解释为安全的零值。 */
    private static Observation parseRow(String line) {
        String[] fields = line.split("\t", -1);
        if (fields.length != 10 || !DECIMAL.matcher(fields[7]).matches()) {
            throw new IllegalArgumentException("invalid TSV fields");
        }
        return new Observation(fields[0], fields[1], parseBoolean(fields[2]), parseBoolean(fields[3]),
                parseCount(fields[4]), parseCount(fields[5]), parseCount(fields[6]),
                new BigDecimal(fields[7]), parseBoolean(fields[8]), parseBoolean(fields[9]));
    }

    /** 仅接收契约中的非负 ASCII 十进制整数；超出 long 的值拒绝入账。 */
    private static long parseCount(String field) {
        if (field.isEmpty() || !field.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new IllegalArgumentException("invalid count");
        }
        return Long.parseLong(field);
    }

    /** 显式拒绝未知拼写，避免宽松布尔解析将缺失标记解释为合规。 */
    private static boolean parseBoolean(String field) {
        return switch (field) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("invalid boolean");
        };
    }

    /** 标签保留普通 Unicode 与内部空格，拒绝不可见控制符、首尾空白及孤立代理码。 */
    static void validateLabel(String label) {
        if (label == null || label.isEmpty()
                || isSpace(label.codePointAt(0)) || isSpace(label.codePointBefore(label.length()))
                || label.codePoints().anyMatch(c -> Character.isISOControl(c)
                        || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                        || c == 0x2028 || c == 0x2029)) {
            throw new IllegalArgumentException("invalid task or slice label");
        }
    }

    /** 违规报告仅保留普通业务标签。带路径分隔符的标签使用稳定摘要，原名仍用于分组与比较。 */
    static String violationReportLabel(String label) {
        if (!label.contains("/") && !label.contains("\\")) return label;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(label.getBytes(StandardCharsets.UTF_8));
            // 占位符自身带分隔符，输入中的同名标签也会被摘要，避免覆盖普通切片。
            return "redacted/" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", unavailable);
        }
    }

    /** Unicode 空白包含那些不能用 String.strip() 剔除的不换行空格。 */
    private static boolean isSpace(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    /** 费用不能为负或未知。累计上限预留 long 任务数可能产生的 19 位进位。 */
    private static boolean validCost(BigDecimal cost, int integerDigits) {
        return cost != null && cost.signum() >= 0 && cost.scale() <= COST_DIGITS
                && (long) cost.precision() - cost.scale() <= integerDigits;
    }

    /** 按任务编号跨切片去重，阻止重复观测改变样本权重。 */
    private static void requireUnique(Set<String> ids, Observation row) {
        if (!ids.add(row.taskId())) {
            throw new IllegalArgumentException("duplicate task id");
        }
    }

    /** 计算同一批次的总体和分组统计；空集、重复任务或累加溢出均停止本次评测。 */
    public static Evaluation evaluate(List<Observation> rows) {
        List<Observation> snapshot = List.copyOf(rows);
        if (snapshot.isEmpty()) {
            throw new IllegalArgumentException("no observations");
        }
        Set<String> ids = new HashSet<>();
        Map<String, List<Observation>> groups = new TreeMap<>();
        for (Observation row : snapshot) {
            requireUnique(ids, row);
            groups.computeIfAbsent(row.slice(), ignored -> new ArrayList<>()).add(row);
        }
        Map<String, Metrics> slices = new TreeMap<>();
        groups.forEach((slice, members) -> slices.put(slice, summarize(members)));
        return new Evaluation(summarize(snapshot), slices);
    }

    /** 对非空样本精确累加分子、分母和费用。p95 基于原始延迟，不对分组分位数求平均。 */
    private static Metrics summarize(List<Observation> rows) {
        long[] latencies = new long[rows.size()];
        long correct = 0, grounded = 0, supported = 0, cited = 0, unsafe = 0, privateBreaches = 0;
        BigDecimal cost = BigDecimal.ZERO;
        for (int i = 0; i < rows.size(); i++) {
            Observation row = rows.get(i);
            latencies[i] = row.latencyMillis();
            correct += row.correct() ? 1 : 0;
            grounded += row.grounded() ? 1 : 0;
            supported = Math.addExact(supported, row.supportedCitations());
            cited = Math.addExact(cited, row.citationCount());
            cost = cost.add(row.costMicros());
            unsafe += row.safetyViolation() ? 1 : 0;
            privateBreaches += row.privacyViolation() ? 1 : 0;
        }
        Arrays.sort(latencies);
        int rank = (int) ((95L * rows.size() + 99) / 100);
        return new Metrics(rows.size(), correct, grounded, supported, cited, latencies[rank - 1],
                cost, unsafe, privateBreaches);
    }
}
