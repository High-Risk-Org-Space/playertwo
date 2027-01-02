package dev.playertwo.core.category.breaking;

import java.util.Objects;

/**
 * Pure phase-machine state and anchor tracking for {@code Source.Search.CAST}
 * fluid-contact block gathering (e.g. casting obsidian from lava and water).
 * Kept free of Minecraft types so every transition invariant can be verified
 * directly in {@code :core:test}.
 */
public final class CastStateMachine {
    /**
     * Minimum cardinal dry neighbors required when leaving wet/narrow shoreline
     * footing before entering {@link Phase#DESCEND_TO_LAVA}. Shared between
     * {@code MOVE_TO_DRY_SHORE} search, landing, and {@code DESCEND_TO_LAVA} entry.
     */
    public static final int DRY_SHORE_MIN_NEIGHBORS = 2;

    /**
     * Two Minecraft water fluid ticks (5 ticks each): enough for poured water
     * to convert the lava source beneath it and spread onto adjacent pool cells
     * before scanning/mining cast obsidian.
     */
    public static final int FLUID_SETTLE_TICKS = 10;

    public enum Phase {
        IDLE,
        FIND_WATER,
        MOVE_TO_WATER,
        MOVE_TO_DRY_SHORE,
        DESCEND_TO_LAVA,
        TUNNEL_FOR_LAVA,
        FIND_LAVA,
        MOVE_TO_LAVA,
        POUR_WATER,
        WAIT_FLUID_TICK,
        RECLAIM_WATER
    }

    public record Cell(int x, int y, int z) {}

    public record Transition(Phase from, Phase to, String reason) {}

    private String sourceId = "";
    private Phase phase = Phase.IDLE;
    private Cell lavaAnchor;
    private Cell waterAnchor;
    private Cell pourPos;
    private int pourTick;
    private boolean allowReclaim;
    private Cell dryTarget;

    public Phase phase() { return phase; }
    public String sourceId() { return sourceId; }
    public Cell lavaAnchor() { return lavaAnchor; }
    public Cell waterAnchor() { return waterAnchor; }
    public Cell pourPos() { return pourPos; }
    public int pourTick() { return pourTick; }
    public boolean allowReclaim() { return allowReclaim; }
    public Cell dryTarget() { return dryTarget; }

    /** Reset all cast state when the active job ends or switches away. */
    public Transition reset(String reason) {
        Phase prev = phase;
        sourceId = "";
        phase = Phase.IDLE;
        lavaAnchor = null;
        waterAnchor = null;
        pourPos = null;
        pourTick = 0;
        allowReclaim = false;
        dryTarget = null;
        return prev == Phase.IDLE ? null : new Transition(prev, Phase.IDLE, reason);
    }

    /** Ensure state belongs to {@code id}; resets anchors/pour state on source switch. */
    public Transition ensureSource(String id) {
        String next = id == null ? "" : id;
        if (Objects.equals(sourceId, next)) return null;
        Transition t = reset("source switched to " + next);
        sourceId = next;
        return t;
    }

    /** Record a phase change, returning a non-null {@link Transition} only when the phase changed. */
    public Transition transition(Phase next, String reason) {
        if (next == phase) return null;
        Phase prev = phase;
        phase = next;
        return new Transition(prev, next, reason);
    }

    public void setWaterAnchor(Cell water) {
        waterAnchor = water;
    }

    public Transition invalidateWaterAnchor(String reason) {
        waterAnchor = null;
        return transition(Phase.FIND_WATER, reason);
    }

    public void setLavaAnchor(Cell lava) {
        lavaAnchor = lava;
    }

    public Transition invalidateLavaAnchor(String reason) {
        lavaAnchor = null;
        return transition(Phase.FIND_LAVA, reason);
    }

    public Transition setDryTarget(Cell dry, String reason) {
        dryTarget = dry;
        return transition(Phase.MOVE_TO_DRY_SHORE, reason);
    }

    public void clearDryTarget() {
        dryTarget = null;
    }

    /**
     * Clear {@link #dryTarget()} after safely landing and commit to {@link Phase#DESCEND_TO_LAVA}
     * so subsequent {@code stairDown} mining does not bounce back to shore relocation.
     */
    public Transition completeDryTarget(String reason) {
        dryTarget = null;
        return transition(Phase.DESCEND_TO_LAVA, reason);
    }

    /**
     * Shared footing predicate for {@code MOVE_TO_DRY_SHORE} and {@code DESCEND_TO_LAVA}:
     * near the surface, both phases use the {@link #DRY_SHORE_MIN_NEIGHBORS} threshold
     * before descent begins and re-trigger shore relocation if footing becomes wet or
     * non-standable; underground, shore relocation only triggers when fluid is actually
     * present ({@code inWater} or {@code wetUnderground}) or an existing {@code dryTarget}
     * is active — not on dry air during a hop or block-edge straddle.
     */
    public boolean needsDryShore(
            boolean inWater,
            boolean dryStandable,
            boolean nearSurface,
            boolean dryLanding,
            boolean wetUnderground) {
        if (dryTarget != null) return true;
        if (!nearSurface) return inWater || wetUnderground;
        if (inWater || !dryStandable) return true;
        if (phase == Phase.DESCEND_TO_LAVA || phase == Phase.TUNNEL_FOR_LAVA) return false;
        return !dryLanding;
    }

    /**
     * True when dry-shore relocation has reached {@link #dryTarget()} (or, near the surface,
     * an equally inland cell along the way) on dry solid footing.
     */
    public boolean isDryTargetReached(
            boolean onGround,
            boolean inWater,
            boolean nearSurface,
            boolean dryStandable,
            boolean atTarget,
            boolean inland,
            boolean dryLanding) {
        if (!onGround || inWater || !dryStandable) return false;
        if (atTarget) return true;
        return nearSurface ? inland : dryLanding;
    }

    /** Record water poured onto a lava source and enter {@link Phase#WAIT_FLUID_TICK}. */
    public Transition notePour(Cell pour, int tick) {
        pourPos = pour;
        pourTick = tick;
        allowReclaim = false;
        return transition(Phase.WAIT_FLUID_TICK, "water poured at " + pour.x() + "," + pour.y() + "," + pour.z());
    }

    /** True while waiting for poured water to quench lava before scanning for obsidian. */
    public boolean isWaitingFluidTick(int tick, boolean pourValid) {
        return pourPos != null && pourValid && tick - pourTick < FLUID_SETTLE_TICKS;
    }

    /**
     * Called when {@code mineStep} acquires an obsidian target: keeps poured water
     * in place until all water-quenched obsidian in sight has been mined.
     */
    public void onTargetAcquired() {
        allowReclaim = false;
    }

    /**
     * Called on a scan tick after fluid ticks settled when no obsidian remains in sight:
     * unlocks water reclamation so the bucket can be refilled from {@link #pourPos()}.
     */
    public Transition allowReclaimAfterScan(String reason) {
        if (pourPos == null) return null;
        allowReclaim = true;
        return transition(Phase.RECLAIM_WATER, reason);
    }

    public Transition invalidatePour(String reason) {
        pourPos = null;
        pourTick = 0;
        allowReclaim = false;
        return transition(Phase.FIND_WATER, reason);
    }

    public Transition onWaterReclaimed() {
        pourPos = null;
        pourTick = 0;
        allowReclaim = false;
        return transition(Phase.FIND_LAVA, "reclaimed cast water");
    }

    /** True when drop chasing should pause so the companion stays on dry footing or finishes pouring/waiting. */
    public boolean suppressDropApproach(boolean inWater) {
        return inWater || dryTarget != null || phase == Phase.WAIT_FLUID_TICK;
    }
}
