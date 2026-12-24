package dev.playertwo.core.plan;

import java.util.ArrayList;
import java.util.List;

/**
 * Systematic unseen-source search (docs/search-process-spec.md): coverage
 * rings around the ORIGINAL job anchor, eight bearings per ring in order.
 * One leg is one navigation goto to anchor + bearing * ringRadius; its
 * outcome (arrived / expired / nav-failed) is recorded and only then does
 * the bearing advance. Random or local legs never override a ring leg, and
 * the anchor never relocates to wherever a leg ended — three arena
 * failures (51508071991, 51510039764, 51512134569) came from exactly that.
 * Ring complete with target unseen expands to the next ring; the radius
 * budget (and the job hard cap in the executor) bounds give-up.
 */
public final class SearchPlan {
    public static final int FIRST_RADIUS = 40;
    public static final int RING_STEP = 32; // scan radius 20: chord coverage overlaps radially
    public static final int MAX_RADIUS = 264;
    public static final int BEARINGS = 8;

    private final int anchorX, anchorZ;
    private int ring;          // 0-based; radius = FIRST_RADIUS + ring * RING_STEP
    private int bearing;       // 0..7, east rotating through NE,N,NW,W,SW,S,SE
    private final List<String> outcomes = new ArrayList<>();

    public SearchPlan(int anchorX, int anchorZ) { this.anchorX = anchorX; this.anchorZ = anchorZ; }

    public int anchorX() { return anchorX; }
    public int anchorZ() { return anchorZ; }
    public int ring() { return ring; }
    public int bearing() { return bearing; }
    public int bearingDegrees() { return bearing * 45; }
    public int radius() { return FIRST_RADIUS + ring * RING_STEP; }
    public boolean exhausted() { return radius() > MAX_RADIUS; }
    public List<String> outcomes() { return List.copyOf(outcomes); }

    /** Leg target xz: ring edge on the current bearing from the original anchor. */
    public int[] legTarget() {
        double a = bearing * Math.PI / 4.0;
        return new int[]{anchorX + (int) Math.round(Math.cos(a) * radius()),
                         anchorZ - (int) Math.round(Math.sin(a) * radius())};
    }

    /** Record this leg's outcome and advance bearing, then ring. */
    public void advance(String outcome) {
        outcomes.add("ring" + ring + " bearing" + bearingDegrees() + " r" + radius() + " " + outcome);
        if (++bearing >= BEARINGS) { bearing = 0; ring++; }
    }

    public String describe() {
        return "anchor=" + anchorX + "," + anchorZ + " ring=" + ring + " bearing=" + bearingDegrees()
                + " radius=" + radius() + " legsDone=" + outcomes.size()
                + (outcomes.isEmpty() ? "" : " last=" + outcomes.get(outcomes.size() - 1));
    }
}
