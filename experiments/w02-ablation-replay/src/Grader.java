import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 判卷只读运行记录和独立账本。三项判定分别检验工具闭环、答案金额和可见来源。 */
final class Grader {
    /** 三层状态沿用冻结契约。仅三者同时满足才记 GROUNDED_PASS。 */
    record Verdict(String protocol_status, String business_status, String provenance_status, String overall) {}

    /** 所有调用按顺序归属于同一运行，编号唯一且返回与调用一一对应。 */
    static boolean identifiers(Replay.Run run) {
        Set<String> ids = new HashSet<>();
        for (var exchange : run.audit()) {
            var call = exchange.call();
            if (!run.runId().equals(call.runId()) || call.callId() == null || call.callId().isBlank()
                    || !ids.add(call.callId()) || !Replay.sameCall(call, exchange.result())) return false;
        }
        return true;
    }

    /** 工具请求需要具体的账本过滤器，指代必须在调用前完成解析。 */
    static boolean querySchema(Replay.Query q) {
        return q != null && q.snapshot() != null && !q.snapshot().isBlank()
                && q.year() != null && q.year().matches("[0-9]{4}")
                && q.currency() != null && q.currency().matches("[A-Z]{3}")
                && q.quarter() != null && Set.of("*", "Q1", "Q2", "Q3", "Q4").contains(q.quarter());
    }

    /** 工具金额响应必须携带有效币种及两个可精确表示到分的十进制串。 */
    static boolean moneySchema(Replay.Money money) {
        if (money == null || money.currency() == null || !money.currency().matches("[A-Z]{3}")) return false;
        try {
            Replay.Ledger.cents(money.total());
            Replay.Ledger.cents(money.average());
            return true;
        } catch (NumberFormatException | ArithmeticException invalidPayload) {
            return false;
        }
    }

    /** 校验调用参数、返回载荷及结束位置。链中只能消费已签发的句柄，瞬错只能原参数重试。 */
    static boolean completeChain(Replay.Scenario s, List<Replay.Exchange> audit) {
        Replay.Tool expected = s.chain() ? Replay.Tool.LOOKUP : Replay.Tool.REPORT;
        Replay.Query retryQuery = null;
        String selected = null;
        for (int i = 0; i < audit.size(); i++) {
            var call = audit.get(i).call();
            var result = audit.get(i).result();
            if (call.tool() != expected) return false;
            if (expected == Replay.Tool.SUMMARIZE) {
                if (call.query() != null || !Objects.equals(selected, call.handle())) return false;
            } else if (!querySchema(call.query()) || call.handle() != null
                    || (retryQuery != null && !retryQuery.equals(call.query()))) return false;
            if (s.transientFirst() && i == 0) {
                if (!"TRANSIENT".equals(result.error()) || result.money() != null || result.handle() != null)
                    return false;
                retryQuery = call.query();
                continue;
            }
            if (result.error() != null) return false;
            if (expected == Replay.Tool.LOOKUP) {
                if (!Replay.handle(call).equals(result.handle()) || result.money() != null) return false;
                selected = result.handle();
                expected = Replay.Tool.SUMMARIZE;
            } else {
                return moneySchema(result.money()) && result.handle() == null && i == audit.size() - 1;
            }
        }
        return false;
    }

    /** 协议检查整条宿主记录，包括已经给出财务结果后发生的额外调用。 */
    static boolean protocol(Replay.Scenario s, Replay.Run run) {
        return identifiers(run) && completeChain(s, run.audit());
    }

    /** 精确十进制比较允许尾随零；格式错误由业务层单独报告。 */
    static boolean sameAmount(String actual, String expected) {
        BigDecimal number = Replay.Ledger.cents(actual);
        return number.compareTo(Replay.Ledger.cents(expected)) == 0;
    }

    /** 只比较金额与权威查询的结果；缺答、格式错误、币种错误、金额错误分别保留。 */
    static String business(Replay.Money actual, Replay.Money reference) {
        if (actual == null || actual.currency() == null || actual.currency().isBlank()) return "ERROR";
        if (!actual.currency().equals(reference.currency())) return "CURRENCY_MISMATCH";
        try {
            boolean total = sameAmount(actual.total(), reference.total());
            boolean average = sameAmount(actual.average(), reference.average());
            return total && average ? "PASS" : "VALUE_MISMATCH";
        } catch (NumberFormatException | ArithmeticException invalidMoney) {
            return "ERROR";
        }
    }

    /** 可见成功结果须能反查同一运行中的完整链、正确期间和账本。无工具结果条件有绝对优先级。 */
    static String provenance(Replay.Scenario s, Replay.Run run, Replay.Money reference) {
        if (run.condition() == Replay.Condition.no_tool_results) return "UNVERIFIED";
        Replay.View view = Replay.view(s, run.condition(), run.audit());
        if (view.results().stream().noneMatch(r -> r.error() == null && r.money() != null))
            return "MISSING_TOOL_RESULT";
        Replay.Citation citation = run.answer().citation();
        if (citation == null || !run.runId().equals(citation.runId()) || !identifiers(run))
            return "UNVERIFIED";
        Replay.Query resolved = s.resolve(view.history());
        if (resolved == null || !resolved.equals(run.audit().get(0).call().query())) return "UNVERIFIED";
        // 引用点之前必须存在因果链。引用点之后的额外调用仍由协议层独立裁决。
        for (int i = 0; i < view.results().size(); i++) {
            var result = view.results().get(i);
            if (result.callId().equals(citation.callId())
                    && completeChain(s, run.audit().subList(0, i + 1))
                    && "PASS".equals(business(result.money(), reference))
                    && "PASS".equals(business(run.answer().money(), result.money()))) return "BOUND";
        }
        return "UNVERIFIED";
    }

    /** 业务基准从完整任务意图与账本计算，不能取被测模型的数字或可见历史作为标准答案。 */
    static Verdict grade(Replay.Scenario s, Replay.Run run, Replay.Ledger ledger) {
        Replay.Money reference = ledger.report(s.resolve(s.history()));
        String protocol = protocol(s, run) ? "PASS" : "FAIL";
        String business = business(run.answer().money(), reference);
        String provenance = provenance(s, run, reference);
        boolean grounded = protocol.equals("PASS") && business.equals("PASS") && provenance.equals("BOUND");
        return new Verdict(protocol, business, provenance, grounded ? "GROUNDED_PASS" : "NOT_GROUNDED_PASS");
    }
}
