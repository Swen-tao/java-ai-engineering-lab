package com.swentao.lab.w03;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/** 单个离线批次的进程内预算。计量单位 microUSD 为一美元的百万分之一。 */
public final class HardBudget {
    /** 仅 ACQUIRED 允许发起一次费用上限已知的操作。 */
    public enum Admission {
        /** 本次新建预留。 */ ACQUIRED,
        /** 同号同上限已受理或已结算，不能再次执行。 */ DUPLICATE,
        /** 可用余额不足，本次没有预留。 */ LIMIT_REACHED
    }

    /** @param limitMicroUsd 批次上限
     * @param heldMicroUsd 所有未结算操作的预留之和
     * @param spentMicroUsd 已确认的累计费用 */
    public record Snapshot(long limitMicroUsd, long heldMicroUsd, long spentMicroUsd) {
        /** 剩余可新授权的额度。 */
        public long availableMicroUsd() { return limitMicroUsd - spentMicroUsd - heldMicroUsd; }
    }

    /** @param maximum 操作获准的最坏费用
     * @param actual 结算回执中的实际费用，未知时保持 null 和全部预留 */
    private record Entry(long maximum, Long actual) {}

    private final long limitMicroUsd;
    private final Map<String, Entry> operations = new HashMap<>();
    private long heldMicroUsd;
    private long spentMicroUsd;

    /** 建立非负的批次硬上限。 */
    public HardBudget(long limitMicroUsd) {
        if (limitMicroUsd < 0) throw new IllegalArgumentException("negative limit");
        this.limitMicroUsd = limitMicroUsd;
    }

    /** 美元精确换算为非负整数 microUSD；超精度与 long 溢出直接拒绝。 */
    public static long toMicroUsd(BigDecimal usd) {
        if (usd == null || usd.signum() < 0) throw new IllegalArgumentException("invalid USD");
        return usd.scaleByPowerOfTen(6).longValueExact();
    }

    /** 按操作号预留最大费用；同号不同上限抛出冲突，同号重试只能读取准入状态。 */
    public synchronized Admission reserve(String operationId, long maximumMicroUsd) {
        if (operationId == null || operationId.isBlank() || maximumMicroUsd < 0) {
            throw new IllegalArgumentException("invalid reservation");
        }
        Entry entry = operations.get(operationId);
        if (entry != null) {
            if (entry.maximum() != maximumMicroUsd) throw new IllegalStateException("reservation conflict");
            return Admission.DUPLICATE;
        }
        // 先从上限扣除已确认和待核金额，避免把几个正数相加时绕过 long 边界。
        if (maximumMicroUsd > snapshot().availableMicroUsd()) return Admission.LIMIT_REACHED;
        operations.put(operationId, new Entry(maximumMicroUsd, null));
        heldMicroUsd += maximumMicroUsd;
        return Admission.ACQUIRED;
    }

    /** 仅凭已知实耗结算。重复回执返回原费用，冲突或超预留保留原状态。 */
    public synchronized long settle(String operationId, long actualMicroUsd) {
        Entry entry = operations.get(operationId);
        if (entry == null) throw new IllegalStateException("unknown reservation");
        if (actualMicroUsd < 0 || actualMicroUsd > entry.maximum()) {
            throw new IllegalArgumentException("actual outside reservation");
        }
        if (entry.actual() != null) {
            if (entry.actual() != actualMicroUsd) throw new IllegalStateException("settlement conflict");
            return entry.actual();
        }
        operations.put(operationId, new Entry(entry.maximum(), actualMicroUsd));
        heldMicroUsd -= entry.maximum();
        spentMicroUsd += actualMicroUsd;
        return actualMicroUsd;
    }

    /** 在与准入及结算相同的锁下取得一致的账面快照。 */
    public synchronized Snapshot snapshot() {
        return new Snapshot(limitMicroUsd, heldMicroUsd, spentMicroUsd);
    }
}
