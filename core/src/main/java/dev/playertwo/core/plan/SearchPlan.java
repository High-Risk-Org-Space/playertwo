package dev.playertwo.core.plan;

import java.util.ArrayList;
import java.util.List;

/**
 * Systematic unseen-source search (docs/finding-and-exploration.md): coverage
 * rings around the ORIGINAL job anchor, eight bearings per ring. One leg
 * is one navigation goto to anchor + bearing * ringRadius; its outcome
 * (arrived / expired / nav-failed) is recorded and only then does the
 * bearing advance. Random or local legs never override a ring leg, and
 * the anchor never relocates to wherever a leg ended — three arena
 * failures (51508071991, 51510039764, 51512134569) came from exactly that.
 * Ring complete with target unseen expands to the next ring; the radius
 * budget (and the job hard cap in the executor) bounds give-up.
 *
 * Habitat targeting (primitive-components spec, Find): within a ring,
 * bearings are ordered by a leg score the platform derives from biome
 * habitat data (habitat biome at leg > unknown/unloaded > loaded
 * non-habitat). Ordering only: every bearing is still covered before the
 * ring expands, so coverage stays systematic and exhaustion still means
 * searched everywhere in budget.
 */
public final class SearchPlan {
    public static final int FIRST_RADIUS = 40;
    public static final int RING_STEP = 32; // scan radius 20: chord coverage overlaps radially
    /** Historical budget, kept for sources whose habitat fraction is unknown. */
    public static final int DEFAULT_MAX_RADIUS = 264;
    public static final int BEARINGS = 8;

    /** Scores a leg target xz; higher searched earlier within its ring. */
    @FunctionalInterface
    public interface LegScorer { int score(int x, int z); }

    private final int anchorX, anchorZ;
    private final LegScorer scorer;
    private final int maxRadius;
    private int ring;          // 0-based; radius = FIRST_RADIUS + ring * RING_STEP
    private int leg;           // 0..7 index into this ring's bearing order
    private int[] order;       // bearing order for current ring, scored once per ring
    private final List<String> outcomes = new ArrayList<>();

    public SearchPlan(int anchorX, int anchorZ) { this(anchorX, anchorZ, (x, z) -> 0); }

    public SearchPlan(int anchorX, int anchorZ, LegScorer scorer) {
        this(anchorX, anchorZ, scorer, DEFAULT_MAX_RADIUS);
    }

    /** Radius budget derived from habitat rarity (HabitatRarity), not one bound for every source. */
    public SearchPlan(int anchorX, int anchorZ, LegScorer scorer, int maxRadius) {
        this.anchorX = anchorX; this.anchorZ = anchorZ; this.scorer = scorer;
        this.maxRadius = maxRadius;
        this.order = ringOrder();
    }

    public int anchorX() { return anchorX; }
    public int anchorZ() { return anchorZ; }
    public int ring() { return ring; }
    public int bearing() { return order[leg]; }
    public int bearingDegrees() { return bearing() * 45; }
    public int radius() { return FIRST_RADIUS + ring * RING_STEP; }
    public int maxRadius() { return maxRadius; }
    public boolean exhausted() { return radius() > maxRadius; }
    public List<String> outcomes() { return List.copyOf(outcomes); }

    private int[] targetFor(int bearing) {
        double a = bearing * Math.PI / 4.0;
        return new int[]{anchorX + (int) Math.round(Math.cos(a) * radius()),
                         anchorZ - (int) Math.round(Math.sin(a) * radius())};
    }

    /** Bearings for this ring: habitat score descending, bearing order on ties. */
    private int[] ringOrder() {
        Integer[] bearings = new Integer[BEARINGS];
        for (int i = 0; i < BEARINGS; i++) bearings[i] = i;
        java.util.Arrays.sort(bearings, (a, b) -> {
            int[] ta = targetFor(a), tb = targetFor(b);
            int byScore = Integer.compare(scorer.score(tb[0], tb[1]), scorer.score(ta[0], ta[1]));
            return byScore != 0 ? byScore : Integer.compare(a, b);
        });
        int[] out = new int[BEARINGS];
        for (int i = 0; i < BEARINGS; i++) out[i] = bearings[i];
        return out;
    }

    /** Leg target xz: ring edge on the current bearing from the original anchor. */
    public int[] legTarget() { return targetFor(bearing()); }

    /** Record this leg's outcome and advance bearing, then ring. */
    public void advance(String outcome) {
        outcomes.add("ring" + ring + " bearing" + bearingDegrees() + " r" + radius() + " " + outcome);
        if (++leg >= BEARINGS) { leg = 0; ring++; order = ringOrder(); }
    }

    public String describe() {
        return "anchor=" + anchorX + "," + anchorZ + " ring=" + ring + " bearing=" + bearingDegrees()
                + " radius=" + radius() + "/" + maxRadius + " legsDone=" + outcomes.size()
                + (outcomes.isEmpty() ? "" : " last=" + outcomes.get(outcomes.size() - 1));
    }
}
