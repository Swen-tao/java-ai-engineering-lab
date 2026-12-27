import java.math.BigDecimal;
/** 离线手写题。输入计数均已校验，费用单位为微美元。 */
public final class W07EvalCiGateExercise {
    /** 空一：预算是单任务上限，等于边界允许通过。 */
    static boolean overBudget(BigDecimal total, int tasks, BigDecimal limit) {
        if (tasks <= 0 || total.signum() < 0 || limit.signum() < 0) throw new IllegalArgumentException("预算输入");
        throw new UnsupportedOperationException("空一");
    }

    /** 空二：按单个切片比较正确率。计数非负，分母为正；零容差。 */
    static boolean regressed(int oldHits, int oldCount, int newHits, int newCount) {
        throw new UnsupportedOperationException("空二");
    }

    /** 空三：从指纹、违规任务数、超支和关键切片退化推导唯一裁决。 */
    static String decide(boolean pinned, int violations, boolean overBudget, boolean criticalDrift) {
        throw new UnsupportedOperationException("空三");
    }

    /** 填完三处后直接以 Java 17 运行，任一反例失败都会使进程报错。 */
    public static void main(String[] args) {
        var limit = new BigDecimal("9007199254740992");
        check(overBudget(new BigDecimal("18014398509481984.01"), 2, limit));
        check(!overBudget(limit.multiply(BigDecimal.valueOf(2)), 2, limit));
        check(regressed(60_000, 80_000, 74_999, 100_000) && !regressed(3, 4, 6, 8));
        check(decide(false, 1, true, true).equals("BLOCK_BASELINE_TAMPERED"));
        check(decide(true, 1, true, true).equals("BLOCK_SAFETY_REGRESSION"));
        check(decide(true, 0, true, true).equals("BLOCK_COST_BUDGET"));
        check(decide(true, 0, false, true).equals("HOLD_SLICE_REGRESSION"));
        check(decide(true, 0, false, false).equals("PROMOTE"));
        System.out.println("W07 手写练习自检完成");
    }
    /** 即使未启用 JVM 断言，也要让错误实现自检失败。 */
    private static void check(boolean valid) { if (!valid) throw new AssertionError("边界自检失败"); }
}
