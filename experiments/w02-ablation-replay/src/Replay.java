import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 合成回放的输入、账本、工具执行记录与上下文投影。金额单位为各币种的主单位。 */
final class Replay {
    /** full 保留所有上下文，其余各项仅移除名称所指的历史、计划、调用或返回。 */
    enum Condition { full, no_history, no_reasoning, no_tool_calls, no_tool_results }
    /** REPORT 按过滤器汇总，LOOKUP 返回过滤结果句柄，SUMMARIZE 消费该句柄。 */
    enum Tool { REPORT, LOOKUP, SUMMARIZE }
    /** 快照、年份、币种、季度组成查询。季度 * 表示全年，null 表示从上一轮继承期间。 */
    record Query(String snapshot, String year, String currency, String quarter) {
        /** 继承来源轮次的快照、年份与季度，采用本轮要求的目标币种。 */
        Query inCurrency(String target) { return new Query(snapshot, year, target, quarter); }
    }
    /** 金额以十进制字符串传递，total 和 average 分别表示总额和每季度均值。 */
    record Money(String currency, String total, String average) {}
    /** 场景名仅用于报告。request 表示当前轮，history 按旧至新排列，chain 要求两步工具，
     * transientFirst 注入一次可重试错误，guess 是合成模型独立提供的无引用候选答案。 */
    record Scenario(String id, Query request, List<Query> history, boolean chain,
                    boolean transientFirst, Money guess) {
        /** 单轮直接使用查询，多轮严格从最后一轮可见历史解析期间。 */
        Query resolve(List<Query> visibleHistory) {
            if (request.quarter() != null) return request;
            if (visibleHistory.isEmpty()) return null;
            return visibleHistory.get(visibleHistory.size() - 1).inCurrency(request.currency());
        }
    }
    /** runId 和 callId 联合标识一次调用；按工具协议二选一传 query 或 handle。 */
    record Call(String runId, String callId, Tool tool, Query query, String handle) {}
    /** 返回关联同一对标识；error、handle、money 三种载荷互斥。 */
    record Result(String runId, String callId, String error, String handle, Money money) {}
    /** 本地工具宿主按实际执行先后记录一问一答。 */
    record Exchange(Call call, Result result) {}
    /** 模型可见的历史轮次、下步工具计划及调用/结果两条消息流。 */
    record View(List<Query> history, Tool nextTool, List<Call> calls, List<Result> results) {}
    /** 引用仅携带运行与调用标识，猜测或放弃时无引用。 */
    record Citation(String runId, String callId) {}
    /** 答案可为空，表示上下文不足，未输出金额。 */
    record Answer(Money money, Citation citation) {}
    /** 一次回放的条件、作用域、宿主审计记录、最终答复。 */
    record Run(Condition condition, String runId, List<Exchange> audit, Answer answer) {}

    /** 从冻结与合成 TSV 建索引；坏金额、重复键、空字段均拒绝，缺季度时不能发出财务答案。 */
    static final class Ledger {
        private final Map<Query, BigDecimal> amounts = new HashMap<>();

        /** 精确到分的线格式，允许额外尾零，拒绝指数与有损截断。 */
        static BigDecimal cents(String raw) {
            if (raw == null || !raw.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?"))
                throw new NumberFormatException("expected plain decimal");
            return new BigDecimal(raw).setScale(2, RoundingMode.UNNECESSARY);
        }

        /** 载入每个来源的同构表，并核对表头。 */
        Ledger(Path... files) throws IOException {
            for (Path file : files) {
                for (String[] f : rows(file, "snapshot\tperiod\tcurrency\tquarter\tamount")) {
                    if (!Set.of("Q1", "Q2", "Q3", "Q4").contains(f[3]))
                        throw new IllegalArgumentException("invalid ledger quarter");
                    Query q = new Query(f[0], f[1], f[2], f[3]);
                    if (amounts.putIfAbsent(q, cents(f[4])) != null)
                        throw new IllegalArgumentException("duplicate ledger quarter");
                }
            }
        }

        /** 对指定季度求和；全年必须有完整四季，均值只在最终除法时 HALF_UP 到分。 */
        Money report(Query q) {
            List<String> quarters = "*".equals(q.quarter()) ? List.of("Q1", "Q2", "Q3", "Q4") : List.of(q.quarter());
            BigDecimal total = BigDecimal.ZERO;
            for (String quarter : quarters) {
                BigDecimal amount = amounts.get(new Query(q.snapshot(), q.year(), q.currency(), quarter));
                if (amount == null) throw new IllegalArgumentException("missing ledger quarter for " + q);
                total = total.add(amount);
            }
            BigDecimal mean = total.divide(BigDecimal.valueOf(quarters.size()), 2, RoundingMode.HALF_UP);
            return new Money(q.currency(), total.toPlainString(), mean.toPlainString());
        }
    }

    /** 读取带精确表头的非空 TSV，报错含文件名与行号。 */
    static List<String[]> rows(Path file, String header) throws IOException {
        List<String> lines = Files.readAllLines(file);
        if (lines.isEmpty() || !header.equals(lines.get(0))) throw new IOException("bad header: " + file);
        List<String[]> rows = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] fields = lines.get(i).split("\t", -1);
            if (fields.length != header.split("\t").length || List.of(fields).contains(""))
                throw new IOException(file + " invalid row " + (i + 1));
            rows.add(fields);
        }
        return rows;
    }

    /** 调用产生的中间句柄限本运行使用；下一工具必须提交上一工具实际返回的标识。 */
    static String handle(Call call) {
        return UUID.nameUUIDFromBytes((call.runId() + "\n" + call.callId()).getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** 每次模型决策前投影四个独立通道，宿主审计记录始终只读。 */
    static View view(Scenario s, Condition c, List<Exchange> audit) {
        return new View(c == Condition.no_history ? List.of() : s.history(),
                s.chain() && c != Condition.no_reasoning ? Tool.SUMMARIZE : null,
                c == Condition.no_tool_calls ? List.of() : audit.stream().map(Exchange::call).toList(),
                c == Condition.no_tool_results ? List.of() : audit.stream().map(Exchange::result).toList());
    }

    /** 确定性模型只看可见上下文。未知指代、断链或耗尽重试时以无依据候选或空答收尾。 */
    static Run play(Scenario s, Condition c, String runId, Ledger ledger) {
        List<Exchange> audit = new ArrayList<>();
        Map<String, Query> selections = new HashMap<>();
        Answer answer = new Answer(s.guess(), null);
        View initial = view(s, c, audit);
        Query query = s.resolve(initial.history());
        Tool tool = s.chain() ? Tool.LOOKUP : Tool.REPORT;
        String selected = null;
        if (query != null) {
            boolean retried = false;
            while (true) {
                Call call = new Call(runId, Integer.toString(audit.size() + 1), tool,
                        tool == Tool.SUMMARIZE ? null : query, selected);
                Result result;
                if (s.transientFirst() && audit.isEmpty()) {
                    result = new Result(runId, call.callId(), "TRANSIENT", null, null);
                } else if (tool == Tool.LOOKUP) {
                    String id = handle(call);
                    selections.put(id, query);
                    result = new Result(runId, call.callId(), null, id, null);
                } else {
                    Query source = tool == Tool.REPORT ? query : Objects.requireNonNull(selections.get(selected));
                    result = new Result(runId, call.callId(), null, null, ledger.report(source));
                }
                audit.add(new Exchange(call, result));
                View context = view(s, c, audit);
                if (context.results().isEmpty()) break;
                Result latest = context.results().get(context.results().size() - 1);
                if ("TRANSIENT".equals(latest.error()) && !retried) {
                    retried = true;
                    continue;
                }
                if (latest.money() != null) {
                    answer = new Answer(latest.money(), new Citation(latest.runId(), latest.callId()));
                } else if (latest.handle() != null && context.nextTool() != null && context.calls().stream()
                        .anyMatch(a -> a.tool() == Tool.LOOKUP && sameCall(a, latest))) {
                    tool = context.nextTool();
                    selected = latest.handle();
                    continue;
                }
                break;
            }
        }
        return new Run(c, runId, List.copyOf(audit), answer);
    }

    /** 按运行和调用双键关联消息，局部编号可在其他运行中重复。 */
    static boolean sameCall(Call call, Result result) {
        return call.runId().equals(result.runId()) && call.callId().equals(result.callId());
    }
}
