package com.swentao.lab.w06;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * 进程内结构化追踪账本。显式传递父上下文以支持线程切换；仅保留已筛选的观测维度。
 * 每次实验可独立建账，完成记录保留至账本释放。
 */
public final class AgentTraceLedger {
    private static final String REDACTED = "[REDACTED]";
    private static final Set<String> DIMENSIONS = Set.of(
            "tenant", "model", "tier", "task", "tool", "tool.name", "operation", "provider",
            "attempt", "route", "reason", "from", "to", "http.status_code", "error.type",
            "http.response.status_code", "gen_ai.operation.name", "gen_ai.request.model",
            "gen_ai.response.model", "gen_ai.provider.name", "gen_ai.tool.name");
    // 允许命名空间模型名。自由文本、引号、控制字符、绝对路径都不能作为观测维度。
    private static final String LABEL_PART = "[\\p{L}\\p{N}_][\\p{L}\\p{N}_.:-]*";
    private static final Pattern LABEL = Pattern.compile(LABEL_PART + "(?:/" + LABEL_PART + ")?");
    private static final String SECRET_NAME = "pwd|password|passwd|passphrase|authorization|api[_.-]?key"
            + "|(?:access|refresh)[_.-]?token|(?:client[_.-]?)?secret";
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:sk-|(?:bearer|" + SECRET_NAME + ")(?=$|[_.:/-]))"
                    // 只对显式赋值匹配通用 token 后缀，保留 token-count 等普通维度。
                    + "|(?:" + SECRET_NAME + "|token)[:=]|密码|口令", Pattern.CASE_INSENSITIVE);
    private static final Comparator<String> OPTIONAL_LABEL = Comparator.nullsFirst(Comparator.naturalOrder());
    private static final Comparator<CostKey> COST_ORDER = Comparator.comparing(CostKey::tenant, OPTIONAL_LABEL)
            .thenComparing(CostKey::model, OPTIONAL_LABEL);

    /** 单调纳秒来源，只用于本地耗时，起点没有日历时间含义。 */
    private final LongSupplier nanoTime;
    /** 在途记录始终在本实例锁内登记与完成；结束一次只能产生一条记录。 */
    private final Map<SpanContext, Started> active = new HashMap<>();
    private final List<SpanRecord> completed = new ArrayList<>();

    /** 使用本机单调时钟。 */
    public AgentTraceLedger() {
        this(System::nanoTime);
    }

    /** 注入单调纳秒时钟，可用离线脚本复现实验延迟。 */
    public AgentTraceLedger(LongSupplier nanoTime) {
        this.nanoTime = Objects.requireNonNull(nanoTime);
    }

    /**
     * 已完成、可导出的单次操作。
     * @param context 本地操作上下文
     * @param parentSpanId 直接父操作 ID，仅在根节点为 null
     * @param name 安全操作名
     * @param attributes 已脱敏且只读的观测维度
     * @param outcome 安全结果码
     * @param durationNanos 单调时钟计算的操作耗时，含子调用
     * @param costMicros 本操作自身已确认的微美元，不含子操作；null 表示费用待核
     */
    public record SpanRecord(SpanContext context, String parentSpanId, String name,
                             Map<String, String> attributes, String outcome, long durationNanos,
                             BigDecimal costMicros) {}

    /** 归因维度取自完成记录；tenant 或 model 为 null 表示该维度未提供。 */
    public record CostKey(String tenant, String model) {}

    /** 已确认的十进制微美元小计与费用未知的操作笔数，两个量分别累计。 */
    public record CostSummary(BigDecimal knownMicros, long unknownCount) {
        private static final CostSummary EMPTY = new CostSummary(BigDecimal.ZERO, 0);

        /** 将一条费用回执加入小计；没有回执只增加未知计数。 */
        private CostSummary add(BigDecimal costMicros) {
            if (costMicros == null) {
                return new CostSummary(knownMicros, unknownCount + 1);
            }
            return new CostSummary(knownMicros.add(costMicros), unknownCount);
        }
    }

    /** 同种操作的样本数及 nearest-rank 第 50、95、99 百分位，均以纳秒计。 */
    public record Latency(long count, long p50Nanos, long p95Nanos, long p99Nanos) {}

    /** 同一快照的操作耗时、全账费用小计、以及按租户和模型组合归属的费用小计。 */
    public record Report(Map<String, Latency> latencyByOperation, CostSummary total,
                         Map<CostKey, CostSummary> costByTenantModel) {}

    /** 开始时冻结名称、父 ID、观测维度和计时原点，避免调用者事后更改证据。 */
    private record Started(String name, String parentSpanId, Map<String, String> attributes, long startNanos) {}

    /** 建立新链路，在开始计时前筛选属性。 */
    public SpanContext startRoot(String name, Map<String, String> attrs) {
        return start(SpanContext.root(), null, name, attrs);
    }

    /** 承接本地或远端父节点；父操作允许已结束，以便追踪异步回退。 */
    public SpanContext startChild(SpanContext parent, String name, Map<String, String> attrs) {
        Objects.requireNonNull(parent);
        return start(parent.child(), parent.spanId(), name, attrs);
    }

    /** 把不含原始属性的在途记录与其上下文关联。 */
    private synchronized SpanContext start(SpanContext context, String parentId, String name,
                                           Map<String, String> attrs) {
        Map<String, String> dimensions = new TreeMap<>();
        Objects.requireNonNull(attrs).forEach((key, value) -> {
            if (key != null && DIMENSIONS.contains(key)) {
                dimensions.put(key, safeLabel(value));
            }
        });
        active.put(context, new Started(safeLabel(name), parentId, Collections.unmodifiableMap(dimensions),
                nanoTime.getAsLong()));
        return context;
    }

    /** 校验并完成一次操作。重复完成、负费用或时钟倒退均拒绝，新校验失败保留在途记录。 */
    public synchronized void end(SpanContext span, String outcome, BigDecimal costMicros) {
        Started started = active.get(span);
        if (started == null) {
            throw new IllegalStateException("Span is not active");
        }
        if (costMicros != null && costMicros.signum() < 0) {
            throw new IllegalArgumentException("Negative span cost");
        }
        long duration = nanoTime.getAsLong() - started.startNanos();
        if (duration < 0) {
            throw new IllegalStateException("Trace clock moved backwards");
        }
        completed.add(new SpanRecord(span, started.parentSpanId(), started.name(), started.attributes(),
                safeLabel(outcome), duration, costMicros));
        active.remove(span);
    }

    /** 返回按完成顺序排列的不可变快照，在途节点在完成后才进入报表。 */
    public synchronized List<SpanRecord> spans() {
        return List.copyOf(completed);
    }

    /** 在同一份完成快照上计算精确微美元与 nearest-rank 分位数，按维度排序便于复验。 */
    public Report report() {
        Map<String, List<Long>> durations = new TreeMap<>();
        Map<CostKey, CostSummary> groups = new TreeMap<>(COST_ORDER);
        CostSummary total = CostSummary.EMPTY;
        for (SpanRecord span : spans()) {
            durations.computeIfAbsent(span.name(), ignored -> new ArrayList<>()).add(span.durationNanos());
            CostKey key = new CostKey(span.attributes().get("tenant"), span.attributes().get("model"));
            groups.put(key, groups.getOrDefault(key, CostSummary.EMPTY).add(span.costMicros()));
            total = total.add(span.costMicros());
        }
        Map<String, Latency> latency = new TreeMap<>();
        durations.forEach((name, samples) -> {
            samples.sort(Long::compare);
            latency.put(name, new Latency(samples.size(), percentile(samples, 50), percentile(samples, 95),
                    percentile(samples, 99)));
        });
        return new Report(Collections.unmodifiableMap(latency), total, Collections.unmodifiableMap(groups));
    }

    /** 已升序的非空样本；整数上取整得到从 1 开始的 nearest-rank。 */
    private static long percentile(List<Long> samples, int percent) {
        long rank = (samples.size() * (long) percent + 99) / 100;
        return samples.get((int) rank - 1);
    }

    /** 列入白名单的维度也按值检查；整值遮蔽可避免泄露同一条凭据的后缀。 */
    private static String safeLabel(String value) {
        if (value == null || value.length() > 128 || !LABEL.matcher(value).matches() || value.contains(":/")
                || CREDENTIAL.matcher(value).find()) {
            return REDACTED;
        }
        return value;
    }
}
