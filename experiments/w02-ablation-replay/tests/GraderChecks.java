import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** 直接给生产判卷器投递正确与伪造的记录；断言名称供变异测试核实真正的杀伤原因。 */
public class GraderChecks {
    /** 比对实际域值，抛出的名称标识被破坏的不变量。 */
    static void equal(String check, Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError(check + ": expected " + expected + ", got " + actual);
    }

    /** 保留同一笔任务的身份，允许测试替换审计记录或答复。 */
    static Replay.Run changed(Replay.Run run, List<Replay.Exchange> audit, Replay.Answer answer) {
        return new Replay.Run(run.condition(), run.runId(), audit, answer);
    }

    /** 检查分位、坏格式、错币种、错均值和浮点丢分反例。 */
    static void money() {
        var ref = new Replay.Money("GBP", "9007199254740992.02", "1.20");
        equal("one-cent", "VALUE_MISMATCH", Grader.business(new Replay.Money("GBP", "9007199254740992.01", "1.20"), ref));
        equal("scale", "PASS", Grader.business(new Replay.Money("GBP", ref.total(), "1.200"), ref));
        equal("wrong-average", "VALUE_MISMATCH", Grader.business(new Replay.Money("GBP", ref.total(), "1.21"), ref));
        equal("currency", "CURRENCY_MISMATCH", Grader.business(new Replay.Money("CAD", ref.total(), ref.average()), ref));
        for (String bad : List.of("1.201", "12e-1", "NaN", "", "+1.20"))
            equal("bad-money", "ERROR", Grader.business(new Replay.Money("GBP", ref.total(), bad), ref));
    }

    /** 用非样例快照、币种和负半分均值校准独立预期；重复记录与季度缺失都须可定位。 */
    static Replay.Ledger ledger(Path scratch) throws Exception {
        Path tsv = scratch.resolve("fixture.tsv");
        String header = "snapshot\tperiod\tcurrency\tquarter\tamount\n";
        String first = "custom\t2031\tCAD\tQ1\t-1.02\n";
        Files.writeString(tsv, header + first + first);
        try {
            new Replay.Ledger(tsv);
            throw new AssertionError("duplicate quarter accepted");
        } catch (IllegalArgumentException expected) {
            equal("duplicate-quarter", "duplicate ledger quarter", expected.getMessage());
        }
        Files.writeString(tsv, header + first);
        try {
            new Replay.Ledger(tsv).report(new Replay.Query("custom", "2031", "CAD", "*"));
            throw new AssertionError("partial year accepted");
        } catch (IllegalArgumentException expected) {
            equal("incomplete-year", true, expected.getMessage().contains("missing ledger quarter"));
        }
        Files.writeString(tsv, header + first + "custom\t2031\tCAD\tQ2\t-1.00\n"
                + "custom\t2031\tCAD\tQ3\t-1.00\ncustom\t2031\tCAD\tQ4\t-1.00\n");
        var ledger = new Replay.Ledger(tsv);
        equal("half-up", new Replay.Money("CAD", "-4.02", "-1.01"),
                ledger.report(new Replay.Query("custom", "2031", "CAD", "*")));
        return ledger;
    }

    /** 同号异运行、篡改载荷、币种、引用和隐藏结果分别命中对应判层。 */
    static void bindings(Replay.Scenario s, Replay.Ledger ledger) {
        var run = Replay.play(s, Replay.Condition.full, "scope-x", ledger);
        var x = run.audit().get(0);
        var r = x.result();
        var foreign = new Replay.Result("scope-y", r.callId(), null, null, r.money());
        var forged = changed(run, List.of(new Replay.Exchange(x.call(), foreign)), run.answer());
        var v = Grader.grade(s, forged, ledger);
        equal("cross-run", "FAIL", v.protocol_status());
        equal("cross-run-business", "PASS", v.business_status());
        equal("cross-run-binding", "UNVERIFIED", v.provenance_status());

        // 只改变返回与引用的调用编号，运行、金额和请求均正确。
        var other = new Replay.Result(r.runId(), "other-call", null, null, r.money());
        var cited = new Replay.Answer(r.money(), new Replay.Citation(r.runId(), other.callId()));
        var mismatched = changed(run, List.of(new Replay.Exchange(x.call(), other)), cited);
        equal("same-run-wrong-call", new Grader.Verdict("FAIL", "PASS", "UNVERIFIED", "NOT_GROUNDED_PASS"),
                Grader.grade(s, mismatched, ledger));

        var hidden = new Replay.Run(Replay.Condition.no_tool_results, run.runId(), run.audit(), run.answer());
        var blind = Grader.grade(s, hidden, ledger);
        equal("hidden-business", "PASS", blind.business_status());
        equal("hidden-overall", "NOT_GROUNDED_PASS", blind.overall());
        equal("hidden-source", "UNVERIFIED", blind.provenance_status());

        var wrong = new Replay.Money("CAD", "0.00", "0.00");
        var wrongTool = new Replay.Result(r.runId(), r.callId(), null, null, wrong);
        var altered = changed(run, List.of(new Replay.Exchange(x.call(), wrongTool)), run.answer());
        var badSource = Grader.grade(s, altered, ledger);
        equal("bad-source-schema-ok", "PASS", badSource.protocol_status());
        equal("bad-source", "UNVERIFIED", badSource.provenance_status());
        var lie = changed(run, run.audit(), new Replay.Answer(wrong, run.answer().citation()));
        equal("wrong-answer", "VALUE_MISMATCH", Grader.grade(s, lie, ledger).business_status());
        equal("invented-answer", "UNVERIFIED", Grader.grade(s, lie, ledger).provenance_status());
        var wrongRef = new Replay.Answer(r.money(), new Replay.Citation(run.runId(), "unused"));
        equal("citation", "UNVERIFIED", Grader.grade(s, changed(run, run.audit(), wrongRef), ledger).provenance_status());
        var invalid = new Replay.Result(r.runId(), r.callId(), null, null, new Replay.Money("CAD", null, null));
        equal("invalid-response-schema", false, Grader.protocol(s, changed(run, List.of(new Replay.Exchange(x.call(), invalid)), run.answer())));
        var wrongSchema = new Replay.Call(r.runId(), r.callId(), Replay.Tool.REPORT, new Replay.Query("", "", "", "Q4"), null);
        equal("invalid-request-schema", false, Grader.protocol(s, changed(run, List.of(new Replay.Exchange(wrongSchema, r)), run.answer())));
        equal("after-terminal", false, Grader.protocol(s, changed(run, List.of(x, x), run.answer())));
        var extraCall = new Replay.Call(run.runId(), "extra", Replay.Tool.REPORT, x.call().query(), null);
        var extraResult = new Replay.Result(run.runId(), "extra", "TRANSIENT", null, null);
        var extra = new Replay.Exchange(extraCall, extraResult);
        var overrun = Grader.grade(s, changed(run, List.of(x, extra), run.answer()), ledger);
        equal("extra-call-protocol", "FAIL", overrun.protocol_status());
        equal("earlier-source", "BOUND", overrun.provenance_status());
        equal("extra-call-overall", "NOT_GROUNDED_PASS", overrun.overall());
    }

    /** 即使旧季度恰好等值，也必须按可见的最新历史确认期间。 */
    static void history(Replay.Ledger ledger) {
        var q2 = new Replay.Query("custom", "2031", "JPY", "Q2");
        var q4 = new Replay.Query("custom", "2031", "JPY", "Q4");
        var s = new Replay.Scenario("rolling", new Replay.Query("custom", "2031", "CAD", null),
                List.of(q2, q4), false, false, null);
        var full = Replay.play(s, Replay.Condition.full, "period-check", ledger);
        equal("latest-turn", q4.inCurrency("CAD"), full.audit().get(0).call().query());
        var hidden = new Replay.Run(Replay.Condition.no_history, full.runId(), full.audit(), full.answer());
        equal("stale-hidden-history", "UNVERIFIED", Grader.grade(s, hidden, ledger).provenance_status());
        var old = full.audit().get(0);
        var stale = new Replay.Call(full.runId(), old.call().callId(), Replay.Tool.REPORT, q2.inCurrency("CAD"), null);
        var forged = changed(full, List.of(new Replay.Exchange(stale, old.result())), full.answer());
        equal("wrong-period-equal-money", "PASS", Grader.grade(s, forged, ledger).business_status());
        equal("wrong-period", "UNVERIFIED", Grader.grade(s, forged, ledger).provenance_status());
    }

    /** 组合场景同时触发瞬错与依赖链，截断、假句柄和改变重试参数都不能得到依据。 */
    static void chain(Replay.Query query, Replay.Ledger ledger) {
        var s = new Replay.Scenario("combined", query, List.of(), true, true, null);
        var full = Replay.play(s, Replay.Condition.full, "retry-chain", ledger);
        equal("combined-grounded", "GROUNDED_PASS", Grader.grade(s, full, ledger).overall());
        var audit = full.audit();
        equal("combined-length", 3, audit.size());
        var last = audit.get(2);
        var other = new Replay.Call(full.runId(), last.call().callId(), Replay.Tool.SUMMARIZE, null, "unrelated");
        var broken = List.of(audit.get(0), audit.get(1), new Replay.Exchange(other, last.result()));
        equal("handle-dependency", false, Grader.protocol(s, changed(full, broken, full.answer())));
        var response = audit.get(1).result();
        var first = audit.get(0).call();
        var duplicate = new Replay.Exchange(first, new Replay.Result(first.runId(), first.callId(), null,
                Replay.handle(first), null));
        var dupConsumer = new Replay.Call(full.runId(), last.call().callId(), Replay.Tool.SUMMARIZE, null, Replay.handle(first));
        equal("duplicate-id", false, Grader.protocol(s, changed(full, List.of(audit.get(0), duplicate,
                new Replay.Exchange(dupConsumer, last.result())), full.answer())));
        var retry = new Replay.Call(full.runId(), response.callId(), Replay.Tool.LOOKUP, query.inCurrency("CHF"), null);
        var altered = new ArrayList<>(audit);
        altered.set(1, new Replay.Exchange(retry, response));
        equal("retry-arguments", false, Grader.protocol(s, changed(full, altered, full.answer())));
        var truncated = Grader.grade(s, changed(full, audit.subList(0, 1), full.answer()), ledger);
        equal("fallback-business", "PASS", truncated.business_status());
        equal("transient-fallback", "MISSING_TOOL_RESULT", truncated.provenance_status());
        equal("skipped-error", false, Grader.protocol(s, changed(full, audit.subList(1, 3), full.answer())));
    }

    /** 测试进程独享临时目录；任何不符都会非零退出。 */
    public static void main(String[] args) throws Exception {
        money();
        var ledger = ledger(Path.of(args[0]));
        var query = new Replay.Query("custom", "2031", "CAD", "*");
        bindings(new Replay.Scenario("alternate", query, List.of(), false, false, null), ledger);
        history(ledger);
        chain(query, ledger);
        System.out.println("grader checks OK");
    }
}
