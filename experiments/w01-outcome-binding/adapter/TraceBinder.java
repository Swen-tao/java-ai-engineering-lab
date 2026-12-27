import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/** 将单次合成报表调用、回填和最终回答绑定为冻结判卷器的 Replay。 */
public final class TraceBinder {
    /** v1 固定表头；完整字段含义见同目录 README。 */
    private static final String HEADER = "event\trun_id\tcall_id\ttool_name\ttool_result_payload\tfinal_answer";
    /** 此适配器只接受本次报表任务约定的只读工具。 */
    private static final String REPORT_TOOL = "quarterly_report";
    /** 合成标识的允许字符，拒绝空白及日志控制字符。 */
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    /** 协议、冻结业务判词、证据原因及可回查的调用键（未绑定时键均为 -）。 */
    record Verdict(String protocol, String business, String evidence,
                   String runId, String callId, String toolName) {
        /** 绑定失败时没有可送入业务核验的可信回填。 */
        static Verdict rejected(String reason) {
            return new Verdict("FAIL", "UNVERIFIED", reason, "-", "-", "-");
        }

        /** CLI 三个判定维度在前，来源键在后。 */
        String tsv() {
            return String.join("\t", protocol, business, evidence, runId, callId, toolName);
        }
    }

    /** 验证事件顺序和归属，原样交付金额文本，由冻结规则核算精度和币种。 */
    static Verdict grade(List<String> lines, OutcomeEval.Figures oracle) {
        if (lines.size() != 4 || !lines.get(0).equals(HEADER)) {
            return Verdict.rejected("TRACE_SHAPE");
        }
        String[] call = lines.get(1).split("\t", -1);
        String[] result = lines.get(2).split("\t", -1);
        String[] answer = lines.get(3).split("\t", -1);
        if (call.length != 6 || result.length != 6 || answer.length != 6
                || !call[0].equals("call") || !result[0].equals("result") || !answer[0].equals("final")
                || !call[4].isEmpty() || !call[5].isEmpty() || !result[5].isEmpty()
                || !answer[2].isEmpty() || !answer[3].isEmpty() || !answer[4].isEmpty()) {
            return Verdict.rejected("TRACE_SHAPE");
        }
        if (!ID.matcher(call[1]).matches() || !call[1].equals(result[1]) || !call[1].equals(answer[1])) {
            return Verdict.rejected("RUN_ID");
        }
        if (!ID.matcher(call[2]).matches() || !call[2].equals(result[2])) {
            return Verdict.rejected("CALL_ID");
        }
        if (!REPORT_TOOL.equals(call[3]) || !call[3].equals(result[3])) {
            return Verdict.rejected("TOOL_NAME");
        }
        String[] payload = result[4].split(",", -1);
        String[] finalAnswer = answer[5].split(",", -1);
        if (payload.length != 3 || finalAnswer.length != 3) {
            return Verdict.rejected("PAYLOAD_SHAPE");
        }
        // 只有通过来源关联才合成 OK。expected 属于测试 oracle，适配器不替输入预测判词。
        var replay = new OutcomeEval.Replay(call[1], "OK", payload[0], payload[1], payload[2],
                finalAnswer[0], finalAnswer[1], finalAnswer[2], "");
        return new Verdict("PASS", OutcomeEval.judge(replay, oracle), "BOUND", call[1], call[2], call[3]);
    }

    /** 从工作目录读取账本，从参数文件读取合成轨迹；0 通过，1 拒绝，2 用法或输入环境错误。 */
    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("Usage: TraceBinder TRACE.tsv (cwd contains ledger.tsv)");
            System.exit(2);
        }
        try {
            Verdict verdict = grade(Files.readAllLines(Path.of(args[0])), OutcomeEval.oracle());
            System.out.println("protocol\tbusiness\tevidence\trun_id\tcall_id\ttool_name");
            System.out.println(verdict.tsv());
            if (!verdict.business().equals("PASS")) {
                System.exit(1);
            }
        } catch (Exception e) {
            // I/O 或账本异常无法给出业务结论；日志不回显输入内容。
            System.err.println("INPUT_OR_LEDGER_ERROR");
            System.exit(2);
        }
    }
}
