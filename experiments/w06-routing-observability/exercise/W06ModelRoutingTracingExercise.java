import com.swentao.lab.w06.AgentTraceLedger;
import com.swentao.lab.w06.SpanContext;
import java.math.BigDecimal;
import java.util.Map;
/** 亲手完成一次回退的准入判定和下游追踪。金额单位均为微美元。 */
public class W06ModelRoutingTracingExercise {
    /** 按已分类的供应商结果决定能否换模型。策略拒绝拥有最高优先级。 */
    static boolean retryable(int http, boolean timedOut, boolean policyDenied) {
        return blank(1);
    }
    /** 所有输入非负。当前占用包含已确认、隔离及在途金额，允许恰好用尽。 */
    static boolean fits(BigDecimal occupied, BigDecimal next, BigDecimal limit) {
        return blank(2);
    }
    /** 从上一个模型的上下文派生回退 span，供下游传递 traceparent。 */
    static SpanContext fallback(AgentTraceLedger ledger, SpanContext model) {
        return blank(3);
    }

    private static <T> T blank(int number) { throw new UnsupportedOperationException("请完成第 " + number + " 空"); }

    /** 用 -ea 启用边界断言。请再自行补充一个会拒绝调用的反例。 */
    public static void main(String[] args) {
        assert retryable(429, false, false) && retryable(503, false, false) && retryable(0, true, false);
        assert !retryable(503, false, true) && !retryable(403, false, false) && !retryable(400, false, false);
        assert fits(new BigDecimal("0.10"), new BigDecimal("0.20"), new BigDecimal("0.300"));
        assert !fits(new BigDecimal("0.10"), new BigDecimal("0.201"), new BigDecimal("0.300"));
        var ledger = new AgentTraceLedger();
        var model = ledger.startRoot("model", Map.of());
        var child = fallback(ledger, model);
        assert model.traceId().equals(child.traceId()) && !model.spanId().equals(child.spanId());
        ledger.end(child, "ok", BigDecimal.ZERO);
        assert ledger.spans().get(0).parentSpanId().equals(model.spanId());
    }
}
