import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
/** W05 纸上账本。只操作合成数据，三个空各验证一条边界。 */
public final class W05AgentSagaSecurityExercise {
    /** 首次收到非空业务键返回 true。调用方只在 true 时记账。 */
    static boolean firstEffect(Set<String> receipts, String key) {
        return false; // 填空 A
    }

    /** 返回已完成步骤的补偿次序，保留原始列表供审计。 */
    static List<String> undoOrder(List<String> completed) {
        var pending = new ArrayList<>(completed);
        // 填空 B
        return List.copyOf(pending);
    }

    /** 只有格式可修、仍有预算且未发现越权时，才允许再索取一次输出。 */
    static boolean mayRepair(boolean formatError, boolean denied, int remaining) {
        return false; // 填空 C
    }

    /** 分别展示三组检查。任意一组失败就以非零退出。 */
    public static void main(String[] args) {
        var seen = new HashSet<String>();
        boolean a = !firstEffect(seen, null) && !firstEffect(seen, " ") && firstEffect(seen, "p") && !firstEffect(seen, "p") && seen.equals(Set.of("p"));
        var original = List.of("reserve", "confirm", "post");
        boolean b = undoOrder(original).equals(List.of("post", "confirm", "reserve")) && undoOrder(List.of()).isEmpty();
        boolean c = mayRepair(true, false, 1) && !mayRepair(true, true, 1) && !mayRepair(true, false, 0) && !mayRepair(false, false, 1);
        System.out.printf("A=%b B=%b C=%b%n", a, b, c);
        if (!(a && b && c)) throw new AssertionError("W05_EXERCISE_INCOMPLETE");
    }
}
