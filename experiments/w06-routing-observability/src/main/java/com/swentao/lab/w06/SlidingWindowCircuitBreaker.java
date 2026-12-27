package com.swentao.lab.w06;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * 按完成顺序统计最近 N 次调用。时间来自同一个单调纳秒时钟，可使用 System::nanoTime。
 * 所有状态读写持有本实例的锁；调用方在锁外执行模型请求，并用许可证报告结果。
 */
public final class SlidingWindowCircuitBreaker {
    /** 下游在当前采样轮次的可用状态。 */
    public enum State {
        /** 常规放行，累计有效样本。 */
        CLOSED,
        /** 冷却期内快速拒绝。 */
        OPEN,
        /** 冷却已满，同一时刻至多放行一个探针。 */
        HALF_OPEN
    }

    /** 调用结算的语义；中立结果不参与服务健康率统计。 */
    private enum Outcome {
        /** 下游成功响应。 */
        SUCCESS,
        /** 下游调用失败。 */
        FAILURE,
        /** 放弃本次采样。 */
        IGNORED
    }

    /** 单次完成可同时属于失败与慢调用，两类计数相互独立。 */
    private record Sample(boolean failed, boolean slow) {}

    private final int windowSize;
    private final int minimumCalls;
    private final int failureRatePercent;
    private final int slowRatePercent;
    private final long slowNanos;
    private final long cooldownNanos;
    private final LongSupplier nanoTime;
    /** 队首是最早完成的有效样本，队尾是最近一次。 */
    private final ArrayDeque<Sample> window = new ArrayDeque<>();
    private int failures;
    private int slowCalls;
    private State state = State.CLOSED;
    /** 最近一次进入 OPEN 的纳秒时刻。 */
    private long openedAt;
    /** 开路次数，也是当前准入轮代。 */
    private long generation;
    private boolean probeInFlight;

    /**
     * @param windowSize 最多保留的有效调用数
     * @param minimumCalls 触发比率判定的最少样本数，范围为 1 至窗口容量
     * @param failureRatePercent 失败率开路阈值，1 至 100，包含相等
     * @param slowRatePercent 慢调用率开路阈值，1 至 100，包含相等
     * @param slowCallThreshold 计入慢调用的最短耗时，正数
     * @param openDuration 进入半开前必须经过的冷却时长，正数
     * @param nanoTime 单调纳秒计时器，允许起点为负数
     */
    public SlidingWindowCircuitBreaker(int windowSize, int minimumCalls,
            int failureRatePercent, int slowRatePercent, Duration slowCallThreshold,
            Duration openDuration, LongSupplier nanoTime) {
        if (minimumCalls < 1 || minimumCalls > windowSize
                || failureRatePercent < 1 || failureRatePercent > 100
                || slowRatePercent < 1 || slowRatePercent > 100) {
            throw new IllegalArgumentException("Invalid window or percentage threshold");
        }
        this.windowSize = windowSize;
        this.minimumCalls = minimumCalls;
        this.failureRatePercent = failureRatePercent;
        this.slowRatePercent = slowRatePercent;
        this.slowNanos = slowCallThreshold.toNanos();
        this.cooldownNanos = openDuration.toNanos();
        if (slowNanos <= 0 || cooldownNanos <= 0) {
            throw new IllegalArgumentException("Durations must be positive");
        }
        this.nanoTime = Objects.requireNonNull(nanoTime);
    }

    /** 读取即时状态。到期仅允许竞争探针，成功探测前保持半开。 */
    public synchronized State state() {
        refresh(nanoTime.getAsLong());
        return state;
    }

    /** 原子地竞争执行许可。空值表示本次必须跳过该下游。 */
    public synchronized Optional<Permit> tryAcquire() {
        long now = nanoTime.getAsLong();
        refresh(now);
        if (state == State.OPEN || (state == State.HALF_OPEN && probeInFlight)) {
            return Optional.empty();
        }
        if (state == State.HALF_OPEN) {
            probeInFlight = true;
        }
        return Optional.of(new Permit(generation, now));
    }

    /** 一次准入对应一次结算。调用方即使在另一线程完成请求，也只能报告一次。 */
    public final class Permit {
        private final long admittedGeneration;
        private final long startedAt;
        private boolean completed;

        /** 记录准入轮代与开始时刻；仅由 tryAcquire 签发。 */
        private Permit(long admittedGeneration, long startedAt) {
            this.admittedGeneration = admittedGeneration;
            this.startedAt = startedAt;
        }

        /** 报告成功响应；慢成功仍反映下游过载。 */
        public void success() {
            complete(this, Outcome.SUCCESS);
        }

        /** 报告下游故障，可计入失败率和慢调用率。 */
        public void failure() {
            complete(this, Outcome.FAILURE);
        }

        /** 对本地取消、请求不合法等中立结果释放探针，允许下一次竞争。 */
        public void ignore() {
            complete(this, Outcome.IGNORED);
        }
    }

    /** 使用时间差判断冷却，支持纳秒计数器自然回绕。 */
    private void refresh(long now) {
        if (state == State.OPEN && now - openedAt >= cooldownNanos) {
            state = State.HALF_OPEN;
        }
    }

    /** 结算许可证。上轮遗留的慢请求不能破坏刚恢复的下游，也不能释放本轮探针。 */
    private synchronized void complete(Permit permit, Outcome outcome) {
        if (permit.completed) {
            throw new IllegalStateException("Permit already completed");
        }
        permit.completed = true;
        if (permit.admittedGeneration != generation) {
            return;
        }
        probeInFlight = false;
        if (outcome == Outcome.IGNORED) {
            return;
        }
        long now = nanoTime.getAsLong();
        Sample sample = new Sample(outcome == Outcome.FAILURE, now - permit.startedAt >= slowNanos);
        if (state == State.HALF_OPEN) {
            // 探针必须快速且成功；慢响应或失败从完成时刻重新冷却。
            if (sample.failed() || sample.slow()) {
                open(now);
            } else {
                state = State.CLOSED;
            }
            return;
        }
        record(sample);
        int count = window.size();
        if (count >= minimumCalls && (failures * 100L >= failureRatePercent * (long) count
                || slowCalls * 100L >= slowRatePercent * (long) count)) {
            open(now);
        }
    }

    /** 淘汰最早结算的样本并同步扣除它对两类计数的贡献。 */
    private void record(Sample sample) {
        if (window.size() == windowSize) {
            Sample oldest = window.removeFirst();
            if (oldest.failed()) {
                failures--;
            }
            if (oldest.slow()) {
                slowCalls--;
            }
        }
        window.addLast(sample);
        if (sample.failed()) {
            failures++;
        }
        if (sample.slow()) {
            slowCalls++;
        }
    }

    /** 开始新冷却期，丢弃旧窗口，提升轮代使尚未归来的许可证失效。 */
    private void open(long now) {
        state = State.OPEN;
        openedAt = now;
        generation++;
        window.clear();
        failures = 0;
        slowCalls = 0;
    }
}
