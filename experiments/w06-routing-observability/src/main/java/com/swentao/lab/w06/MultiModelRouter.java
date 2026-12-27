package com.swentao.lab.w06;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeoutException;

import static java.math.BigDecimal.ZERO;

/** 进程内路由器。先筛选能力，再按单次费用上界、能力和稳定标识排序，每个候选最多调用一次。 */
public final class MultiModelRouter {
    /** 声明模型能力或任务最低能力，顺序从低到高。 */
    public enum Tier {
        /** 基础推理。 */ BASIC,
        /** 进阶任务。 */ STANDARD,
        /** 复杂推理。 */ ADVANCED
    }

    /** 稳定结果码。只有明确的临时供应故障允许再调用下一个模型。 */
    public enum Status {
        /** 获得结果。 */ OK,
        /** HTTP 429。 */ RATE_LIMITED,
        /** HTTP 502 或 503。 */ UNAVAILABLE,
        /** 传输超时或 HTTP 408、504。 */ TIMEOUT,
        /** HTTP 400。 */ BAD_REQUEST,
        /** HTTP 401 或 403。 */ PERMISSION_DENIED,
        /** 供应商内容策略拒绝。 */ SAFETY_REFUSAL,
        /** 适配器异常、费用越界或无法分类的供应商错误。 */ PROVIDER_ERROR,
        /** 调用线程收到中断。 */ INTERRUPTED,
        /** 该模型断路，本次未调用。 */ CIRCUIT_OPEN,
        /** 配置中没有符合层级的候选。 */ NO_CAPABLE_MODEL,
        /** 租户未登记预算。 */ UNKNOWN_TENANT,
        /** 费用回执超出合同范围，该租户停止新的外部调用。 */ BILLING_HOLD,
        /** 当前可用额度不足以覆盖此次调用的上界。 */ BUDGET_EXCEEDED;

        /** 临时错误参与失败率采样，允许余下候选继续。 */
        public boolean retryable() {
            return this == RATE_LIMITED || this == UNAVAILABLE || this == TIMEOUT;
        }
    }

    /** tenant 是租户标识，tier 是最低能力，prompt 仅交给已获准的适配器。 */
    public record Request(String tenant, Tier tier, String prompt) {
        public Request {
            requireName(tenant);
            Objects.requireNonNull(tier);
            Objects.requireNonNull(prompt);
        }

        /** 避免默认 record 文本意外包含完整提示。 */
        @Override public String toString() { return "Request[tier=" + tier + "]"; }
    }

    /** 单次成功响应；answer 仅返回调用方，costMicros 是实际微美元，null 表示未知。 */
    public record Answer(String answer, BigDecimal costMicros) {
        public Answer { Objects.requireNonNull(answer); }

        /** 普通文本表示只含计费信息。 */
        @Override public String toString() { return "Answer[costMicros=" + costMicros + "]"; }
    }

    /** 适配器执行一次有硬上界的调用，不自行重试；modelSpan 可向真实工具或下游传播。 */
    @FunctionalInterface
    public interface Provider {
        /** 返回成功响应；有供应商错误回执时用 ProviderFailure，传输超时允许降级。 */
        Answer invoke(Request request, SpanContext modelSpan)
                throws ProviderFailure, IOException, TimeoutException, InterruptedException;
    }

    /** id 标识路由目标，tier 为能力，maxCostMicros 为适配器承诺执行的每次计费上限。 */
    public record Model(String id, Tier tier, BigDecimal maxCostMicros,
                        SlidingWindowCircuitBreaker breaker, Provider provider) {
        public Model {
            requireName(id);
            Objects.requireNonNull(tier);
            requireAmount(maxCostMicros);
            Objects.requireNonNull(breaker);
            Objects.requireNonNull(provider);
        }
    }

    /** 供应商失败回执，仅持有稳定错误码及已知或未知的实际费用。 */
    public static final class ProviderFailure extends Exception {
        private final Status status;
        private final BigDecimal costMicros;

        private ProviderFailure(Status status, BigDecimal costMicros) {
            super(status.name());
            this.status = status;
            this.costMicros = costMicros;
        }

        /** 策略拒绝优先于 HTTP 错误；未列入允许清单的错误保守立停。 */
        public static ProviderFailure http(int httpStatus, boolean safetyRefusal, BigDecimal costMicros) {
            Status status = safetyRefusal ? Status.SAFETY_REFUSAL : switch (httpStatus) {
                case 400 -> Status.BAD_REQUEST;
                case 401, 403 -> Status.PERMISSION_DENIED;
                case 408, 504 -> Status.TIMEOUT;
                case 429 -> Status.RATE_LIMITED;
                case 502, 503 -> Status.UNAVAILABLE;
                default -> Status.PROVIDER_ERROR;
            };
            return new ProviderFailure(status, costMicros);
        }
    }

    /** status 为终态；modelId 为最后一个被考虑的模型（可能为空）；answer 仅成功时存在。 */
    public record Result(Status status, String modelId, String answer) {
        /** 保留终态，避免记录响应正文。 */
        @Override public String toString() { return "Result[status=" + status + "]"; }
    }

    /** 四个微美元字段为限额、已确认、调用中预留、待核上界；billingHold 表示上界失信后冻结。 */
    public record Budget(BigDecimal limitMicros, BigDecimal spentMicros,
                         BigDecimal reservedMicros, BigDecimal uncertainMicros, boolean billingHold) {
        /** 可接纳下一次调用的余额。 */
        public BigDecimal availableMicros() {
            return billingHold ? ZERO : limitMicros.subtract(spentMicros).subtract(reservedMicros).subtract(uncertainMicros);
        }
    }

    /** 单租户同步预留与结算；持锁期间只做金额运算。 */
    private static final class Account {
        private final BigDecimal limit;
        private BigDecimal spent = ZERO;
        private BigDecimal reserved = ZERO;
        private BigDecimal uncertain = ZERO;
        private boolean billingHold;

        private Account(BigDecimal limit) { this.limit = requireAmount(limit); }

        /** 先验最坏费用，比较忽略 BigDecimal 的小数位数。 */
        synchronized Status reserve(BigDecimal maximum) {
            if (billingHold) return Status.BILLING_HOLD;
            if (snapshot().availableMicros().compareTo(maximum) < 0) return Status.BUDGET_EXCEEDED;
            reserved = reserved.add(maximum);
            return Status.OK;
        }

        /** 回执校验、冻结与结算共用预留锁，越界费用按整笔上界待核。 */
        synchronized Attempt settle(BigDecimal maximum, Attempt response) {
            BigDecimal actual = response.cost();
            if (actual != null && (actual.signum() < 0 || actual.compareTo(maximum) > 0)) {
                billingHold = true;
                response = new Attempt(Status.PROVIDER_ERROR, null, null);
            }
            reserved = reserved.subtract(maximum);
            if (response.cost() == null) uncertain = uncertain.add(maximum);
            else spent = spent.add(response.cost());
            return response;
        }

        synchronized Budget snapshot() { return new Budget(limit, spent, reserved, uncertain, billingHold); }
    }

    /** 单次决策的结果，包含账本所需的可空实际费用。 */
    private record Attempt(Status status, String answer, BigDecimal cost) {}

    private final List<Model> models;
    private final Map<String, Account> accounts;
    private final AgentTraceLedger ledger;

    /** 固定候选和各租户的微美元限额；重复目标会违反单次尝试约束，初始化即拒绝。 */
    public MultiModelRouter(List<Model> models, Map<String, BigDecimal> limits, AgentTraceLedger ledger) {
        this.ledger = Objects.requireNonNull(ledger);
        var ids = new HashSet<String>();
        for (Model model : models) {
            if (!ids.add(model.id())) throw new IllegalArgumentException("duplicate model");
        }
        this.models = models.stream().sorted(Comparator.comparing(Model::maxCostMicros)
                .thenComparing(Model::tier).thenComparing(Model::id)).toList();
        var configured = new HashMap<String, Account>();
        limits.forEach((tenant, limit) -> configured.put(requireName(tenant), new Account(limit)));
        this.accounts = Map.copyOf(configured);
    }

    /** 返回指定租户本时点的预算快照；未登记租户没有可推断的额度。 */
    public Budget budget(String tenant) {
        Account account = accounts.get(tenant);
        if (account == null) throw new IllegalArgumentException("unknown tenant");
        return account.snapshot();
    }

    /** 新建 trace 执行路由。 */
    public Result route(Request request) { return route(request, null); }

    /** 有上游上下文时挂接其 trace；只记录租户、层级、模型等结构化元数据。 */
    public Result route(Request request, SpanContext upstream) {
        Map<String, String> attrs = Map.of("tenant", request.tenant(), "tier", request.tier().name());
        SpanContext root = upstream == null ? ledger.startRoot("router", attrs)
                : ledger.startChild(upstream, "router", attrs);
        Result result = null;
        try {
            Account account = accounts.get(request.tenant());
            result = account == null ? new Result(Status.UNKNOWN_TENANT, null, null)
                    : dispatch(request, root, account);
            return result;
        } finally {
            ledger.end(root, result == null ? Status.PROVIDER_ERROR.name() : result.status().name(), ZERO);
        }
    }

    /** 每个 fallback 以触发它的 model 为因果父节点，只有 model span 记实际调用费用。 */
    private Result dispatch(Request request, SpanContext root, Account account) {
        Result last = new Result(Status.NO_CAPABLE_MODEL, null, null);
        SpanContext previous = null;
        for (Model model : models) {
            if (model.tier().compareTo(request.tier()) < 0) continue;
            Map<String, String> attrs = Map.of("tenant", request.tenant(), "model", model.id());
            SpanContext fallback = previous == null ? null : ledger.startChild(previous, "fallback", attrs);
            SpanContext span = ledger.startChild(fallback == null ? root : fallback, "model", attrs);
            Attempt attempt = null;
            try {
                attempt = tryModel(request, model, span, account);
            } finally {
                String outcome = attempt == null ? Status.PROVIDER_ERROR.name() : attempt.status().name();
                ledger.end(span, outcome, attempt == null ? null : attempt.cost());
                if (fallback != null) ledger.end(fallback, outcome, ZERO);
            }
            last = new Result(attempt.status(), model.id(), attempt.answer());
            if (!attempt.status().retryable() && attempt.status() != Status.CIRCUIT_OPEN) return last;
            previous = span;
        }
        return last;
    }

    /** 未开始传输的拒绝结算为零；已进入适配器且费用不明，按完整上界待核。 */
    private Attempt tryModel(Request request, Model model, SpanContext span, Account account) {
        BigDecimal maximum = model.maxCostMicros();
        Status admission = account.reserve(maximum);
        if (admission != Status.OK) return new Attempt(admission, null, ZERO);
        SlidingWindowCircuitBreaker.Permit permit = null;
        Attempt response = new Attempt(Status.CIRCUIT_OPEN, null, ZERO);
        try {
            permit = model.breaker().tryAcquire().orElse(null);
            if (permit == null) return response;
            if (account.snapshot().billingHold()) {
                // 等待许可期间其他调用可能已经冻结了该租户。
                response = new Attempt(Status.BILLING_HOLD, null, ZERO);
            } else {
                // 适配器抛出 Error 时保留未知费用并归还探针，原异常继续传播。
                response = new Attempt(Status.PROVIDER_ERROR, null, null);
                response = invoke(request, model, span);
            }
        } finally {
            // 熔断器回调可能等待时钟或其他线程。先完成账务，锁外再通知熔断器。
            response = account.settle(maximum, response);
            if (permit != null) {
                if (response.status() == Status.OK) permit.success();
                else if (response.status().retryable() || response.status() == Status.PROVIDER_ERROR) permit.failure();
                else permit.ignore();
            }
        }
        return response;
    }

    /** 只从受支持的异常类型判断传输语义；中断恢复标志，原始供应商正文不出边界。 */
    private static Attempt invoke(Request request, Model model, SpanContext span) {
        try {
            Answer answer = Objects.requireNonNull(model.provider().invoke(request, span));
            return new Attempt(Status.OK, answer.answer(), answer.costMicros());
        } catch (ProviderFailure failure) {
            return new Attempt(failure.status, null, failure.costMicros);
        } catch (SocketTimeoutException | HttpTimeoutException | TimeoutException timeout) {
            return new Attempt(Status.TIMEOUT, null, null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Attempt(Status.INTERRUPTED, null, null);
        } catch (IOException | RuntimeException failure) {
            return new Attempt(Status.PROVIDER_ERROR, null, null);
        }
    }

    /** 验证配置中的业务标识。 */
    private static String requireName(String name) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("missing identifier");
        return name;
    }

    /** 预算与每次报价均须为已知非负十进制微美元，允许小数。 */
    private static BigDecimal requireAmount(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) throw new IllegalArgumentException("invalid amount");
        return amount;
    }
}
