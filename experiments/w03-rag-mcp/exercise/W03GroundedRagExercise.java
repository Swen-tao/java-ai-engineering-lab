import java.math.BigDecimal;
import java.math.RoundingMode;

/** 练习：只用可信金额所在区间核对回答；三个空格独立于主判卷器。 */
public final class W03GroundedRagExercise {
    /** 文本已由上游确定块与修订，start/end 是金额值在原文内的 UTF-16 半开区间。 */
    static boolean grounded(String text, int start, int end, String quote, String answer) {
        if (text == null || quote == null || answer == null) return false;
        boolean inBounds = false; // TODO 1：区间非空且没有越界
        if (!inBounds) return false;
        String source = text.substring(start, end);
        boolean exactQuote = false; // TODO 2：摘录逐字等于此处原文
        if (!exactQuote) return false;
        try {
            BigDecimal expected = new BigDecimal(source).setScale(2, RoundingMode.UNNECESSARY);
            BigDecimal actual = new BigDecimal(answer).setScale(2, RoundingMode.UNNECESSARY);
            return false; // TODO 3：比较已按分对齐的两个金额
        } catch (IllegalArgumentException | ArithmeticException invalidAmount) {
            return false;
        }
    }

    /** 独立自检；每个用例都在 Java 未启用 -ea 时照常执行。 */
    public static void main(String[] args) {
        String text = "运费=9.40；税=1.20";
        check("同额异标度", grounded(text, 3, 7, "9.40", "9.400"));
        check("错一分", !grounded(text, 3, 7, "9.40", "9.41"));
        check("别处有同样摘录", !grounded(text, 3, 7, "1.20", "9.40"));
        check("越过末尾", !grounded(text, 3, 90, "9.40", "9.40"));
        check("空区间", !grounded(text, 3, 3, "", "0"));
        check("不足一分", !grounded(text, 3, 7, "9.40", "9.401"));
        System.out.println("6/6");
    }

    /** 条件不成立时报告首个失败的业务场景。 */
    private static void check(String name, boolean passed) {
        if (!passed) throw new AssertionError(name);
    }
}
