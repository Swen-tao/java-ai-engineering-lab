package com.swentao.lab.w07;

import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;

/** 离线 CI 入口。标准输出每次只写一种 UTF-8 报告，返回码可直接阻断发布步骤。 */
public final class ReleaseGateCli {
    private ReleaseGateCli() {}

    /** 位置参数依次为基线、独立指纹、候选、质量容差、延迟容差、平均预算、格式以及关键切片。 */
    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /** 返回 0 表示准入，1 表示有裁决且拦截，2 表示输入、配置或 I/O 失败。 */
    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length < 8 || !(args[6].equals("json") || args[6].equals("markdown"))) {
            err.println("Usage: ReleaseGateCli GOLDEN SHA256 CANDIDATE RATE_DROP P95_DELTA_MS "
                    + "MEAN_BUDGET_MICROS json|markdown CRITICAL_SLICE [CRITICAL_SLICE ...]");
            return 2;
        }
        try {
            var policy = new BaselineComparator.Policy(Set.copyOf(Arrays.asList(args).subList(7, args.length)),
                    decimal(args[3]), Long.parseLong(args[4]), decimal(args[5]));
            var result = BaselineComparator.compare(Path.of(args[0]), args[1], Path.of(args[2]), policy);
            String report = args[6].equals("json") ? ReleaseGateVerdictExporter.json(result)
                    : ReleaseGateVerdictExporter.markdown(result);
            out.write(report.getBytes(StandardCharsets.UTF_8));
            if (out.checkError()) throw new IOException("REPORT_WRITE_FAILED");
            return result.verdict() == BaselineComparator.Verdict.PROMOTE ? 0 : 1;
        } catch (IOException ex) {
            err.println("GATE_IO_ERROR");
            return 2;
        } catch (IllegalArgumentException | ArithmeticException ex) {
            // 文件路径、原始任务字段和候选行内容不会出现在 CI 日志。
            err.println("GATE_INVALID_INPUT_OR_POLICY");
            return 2;
        }
    }

    /** CI 配置采用非负普通十进制，不接受浮点特殊值或指数形式。 */
    private static BigDecimal decimal(String value) {
        if (!value.matches("[0-9]+(?:\\.[0-9]+)?")) {
            throw new IllegalArgumentException("INVALID_DECIMAL");
        }
        return new BigDecimal(value);
    }
}
