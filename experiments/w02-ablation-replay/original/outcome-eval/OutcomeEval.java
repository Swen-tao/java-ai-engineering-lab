import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Grades normalized replay records of a read-only reporting task. No external dependencies. */
class OutcomeEval {
    static final String SNAPSHOT = "S7";
    static final String PERIOD = "2025";
    static final String CURRENCY = "USD";
    record Figures(BigDecimal total, BigDecimal average) {}
    record Replay(String name, String trace, String snapshot, String toolTotal, String toolAverage,
                  String currency, String answerTotal, String answerAverage, String expected) {}

    // Wire contract for this lab: plain decimal string, exact to cents. Extra trailing zeros are fine.
    static BigDecimal cents(String text) {
        if (!text.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?")) {
            throw new NumberFormatException("Expected plain decimal");
        }
        return new BigDecimal(text).setScale(2, RoundingMode.UNNECESSARY);
    }

    static Figures oracle() throws Exception {
        Map<String, BigDecimal> quarters = new HashMap<>();
        for (String row : data("ledger.tsv")) {
            String[] f = row.split("\t", -1);
            if (f.length != 5) throw new IllegalStateException("Bad ledger row");
            if (f[0].equals(SNAPSHOT) && f[1].equals(PERIOD) && f[2].equals(CURRENCY)) {
                if (quarters.put(f[3], cents(f[4])) != null) throw new IllegalStateException("Duplicate quarter");
            }
        }
        if (!quarters.keySet().equals(Set.of("Q1", "Q2", "Q3", "Q4"))) {
            throw new IllegalStateException("Missing or unexpected quarter");
        }
        BigDecimal total = quarters.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Figures(total, total.divide(BigDecimal.valueOf(4), 2, RoundingMode.HALF_UP));
    }

    static boolean same(String total, String average, Figures reference) {
        return cents(total).compareTo(reference.total()) == 0
                && cents(average).compareTo(reference.average()) == 0;
    }

    static String judge(Replay r, Figures reference) {
        if (!r.trace().equals("OK")) return "UNVERIFIED";
        if (!r.snapshot().equals(SNAPSHOT)) return "SOURCE_VERSION";
        try {
            if (!same(r.toolTotal(), r.toolAverage(), reference)) return "TOOL_VALUE";
        } catch (ArithmeticException | NumberFormatException e) {
            return "TOOL_FORMAT";
        }
        if (!r.currency().equals(CURRENCY)) return "ANSWER_CURRENCY";
        try {
            return same(r.answerTotal(), r.answerAverage(), reference) ? "PASS" : "ANSWER_VALUE";
        } catch (ArithmeticException | NumberFormatException e) {
            return "ANSWER_FORMAT";
        }
    }

    static List<String> data(String name) throws Exception {
        List<String> lines = Files.readAllLines(Path.of(name));
        return lines.subList(1, lines.size());
    }

    public static void main(String[] args) throws Exception {
        Figures ref = oracle();
        Path out = Files.createTempDirectory(Path.of("."), "evidence-");
        List<String> report = new ArrayList<>();
        report.add("case\ttrace_only_pass\ttext_only_pass\tbusiness_verdict\texpected\tmatched");
        int mismatches = 0;
        for (String line : data("cases.tsv")) {
            String[] f = line.split("\t", -1);
            if (f.length != 9) throw new IllegalArgumentException("Bad replay row");
            Replay r = new Replay(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8]);
            // Deliberately weak controls. Neither is the release criterion.
            boolean traceOnly = r.trace().equals("OK");
            boolean textOnly = r.answerTotal().equals(ref.total().toPlainString())
                    && r.answerAverage().equals(ref.average().toPlainString());
            String verdict = judge(r, ref);
            boolean matched = verdict.equals(r.expected());
            if (!matched) mismatches++;
            report.add(String.join("\t", r.name(), String.valueOf(traceOnly), String.valueOf(textOnly),
                    verdict, r.expected(), String.valueOf(matched)));
        }
        Files.write(out.resolve("verdicts.tsv"), report);
        Files.writeString(out.resolve("oracle.tsv"), "snapshot\tperiod\tcurrency\ttotal\taverage\n"
                + String.join("\t", SNAPSHOT, PERIOD, CURRENCY, ref.total().toPlainString(),
                              ref.average().toPlainString()) + "\n");
        report.forEach(System.out::println);
        System.out.println("evidence=" + out + " mismatches=" + mismatches);
        if (report.size() < 2 || mismatches != 0) throw new AssertionError("Calibration failed");
    }
}
