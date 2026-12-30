package dev.playertwo.core.nav;

import java.util.Objects;

/**
 * Deterministic, tick-clock progress/stall detector keyed by observable progress
 * (distance closure, height gain, discrete state/counter changes, or explicit
 * multi-signal activity) rather than wall-clock resets.
 *
 * <p>When a gate trips, {@link Trip#message()} states which metric did not
 * advance and for how many ticks.
 */
public final class ProgressGate {
    public record Trip(String metric, long stalledTicks, String detail) {
        public String message() {
            return metric + " did not advance for " + stalledTicks + " ticks"
                    + (detail == null || detail.isEmpty() ? "" : " (" + detail + ")");
        }
    }

    private final String metric;
    private Object key;
    private long lastProgressTick = Long.MIN_VALUE;
    private long lastSeenTick = Long.MIN_VALUE;
    private double bestScalar = Double.NaN;
    private boolean hasDiscrete;
    private long lastDiscrete;
    private String detail = "";

    public ProgressGate(String metric) {
        this.metric = Objects.requireNonNull(metric, "metric");
    }

    public String metric() { return metric; }

    public boolean active() { return lastProgressTick != Long.MIN_VALUE; }

    /** Clear all recorded baselines and the stall clock. */
    public void reset() {
        key = null;
        lastProgressTick = Long.MIN_VALUE;
        lastSeenTick = Long.MIN_VALUE;
        bestScalar = Double.NaN;
        hasDiscrete = false;
        lastDiscrete = 0;
        detail = "";
    }

    /** Reset baselines and anchor the stall clock at {@code tick}. */
    public void reset(long tick) {
        reset();
        lastProgressTick = tick;
        lastSeenTick = tick;
    }

    /**
     * Reset baselines when {@code nextKey} differs from the active key.
     *
     * @return {@code true} when the key changed and the gate was reset
     */
    public boolean resetIfKeyChanged(Object nextKey, long tick) {
        if (Objects.equals(key, nextKey)) return false;
        reset(tick);
        key = nextKey;
        return true;
    }

    /**
     * Reset baselines when more than {@code maxGapTicks} elapsed since the gate
     * was last polled (e.g. a task paused for survival/restock), then record
     * {@code tick} as seen.
     *
     * @return {@code true} when a gap reset occurred
     */
    public boolean resetIfGap(long tick, long maxGapTicks) {
        boolean gap = lastSeenTick != Long.MIN_VALUE && tick - lastSeenTick > maxGapTicks;
        if (gap) {
            Object keepKey = key;
            reset(tick);
            key = keepKey;
        }
        lastSeenTick = tick;
        return gap;
    }

    /**
     * Observe a scalar metric where smaller values mean progress (e.g. distance to target).
     * Advances the clock on the first sample or when {@code value < bestScalar - minImprovement}.
     */
    public boolean observeMin(long tick, double value, double minImprovement, String detail) {
        if (Double.isNaN(value)) return false;
        if (detail != null) this.detail = detail;
        if (Double.isNaN(bestScalar) || value < bestScalar - minImprovement) {
            bestScalar = value;
            lastProgressTick = tick;
            return true;
        }
        if (lastProgressTick == Long.MIN_VALUE) lastProgressTick = tick;
        return false;
    }

    /**
     * Observe a scalar metric where larger values mean progress (e.g. climb height).
     * Advances the clock on the first sample or when {@code value >= bestScalar + minImprovement}.
     */
    public boolean observeMax(long tick, double value, double minImprovement, String detail) {
        if (Double.isNaN(value)) return false;
        if (detail != null) this.detail = detail;
        if (Double.isNaN(bestScalar) || value >= bestScalar + minImprovement) {
            bestScalar = value;
            lastProgressTick = tick;
            return true;
        }
        if (lastProgressTick == Long.MIN_VALUE) lastProgressTick = tick;
        return false;
    }

    /**
     * Observe a discrete counter or state value (e.g. prospect advances).
     * Advances the clock on the first sample or whenever {@code value} changes.
     */
    public boolean observeChange(long tick, long value, String detail) {
        if (detail != null) this.detail = detail;
        if (!hasDiscrete || value != lastDiscrete) {
            hasDiscrete = true;
            lastDiscrete = value;
            lastProgressTick = tick;
            return true;
        }
        if (lastProgressTick == Long.MIN_VALUE) lastProgressTick = tick;
        return false;
    }

    /** Reset the scalar baseline to {@code value} and advance the clock to {@code tick}. */
    public void resetScalar(long tick, double value, String detail) {
        if (!Double.isNaN(value)) bestScalar = value;
        lastProgressTick = tick;
        lastSeenTick = tick;
        if (detail != null) this.detail = detail;
    }

    /** Advance the stall clock without wiping scalar/discrete baselines. */
    public void markProgress(long tick, String detail) {
        lastProgressTick = tick;
        lastSeenTick = tick;
        if (detail != null) this.detail = detail;
    }

    /** Ticks elapsed since the last observed or acknowledged progress. */
    public long stalledTicks(long tick) {
        return lastProgressTick == Long.MIN_VALUE ? 0 : Math.max(0, tick - lastProgressTick);
    }

    /** Return a {@link Trip} when {@code stalledTicks(tick) > thresholdTicks}, else {@code null}. */
    public Trip trip(long tick, long thresholdTicks) {
        long stalled = stalledTicks(tick);
        return stalled > thresholdTicks ? new Trip(metric, stalled, detail) : null;
    }

    /** Return a {@link Trip} when {@code stalledTicks(tick) >= thresholdTicks}, else {@code null}. */
    public Trip tripAtOrAbove(long tick, long thresholdTicks) {
        long stalled = stalledTicks(tick);
        return stalled >= thresholdTicks ? new Trip(metric, stalled, detail) : null;
    }

    /** Return a {@link Trip} when stalled (> threshold) and advance the clock to avoid per-tick re-trips. */
    public Trip tripAndAcknowledge(long tick, long thresholdTicks) {
        Trip t = trip(tick, thresholdTicks);
        if (t != null) lastProgressTick = tick;
        return t;
    }

    /** Return a {@link Trip} when stalled (>= threshold) and advance the clock to avoid per-tick re-trips. */
    public Trip tripAndAcknowledgeAtOrAbove(long tick, long thresholdTicks) {
        Trip t = tripAtOrAbove(tick, thresholdTicks);
        if (t != null) lastProgressTick = tick;
        return t;
    }
}
