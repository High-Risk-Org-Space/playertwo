package dev.playertwo.core.nav;

import java.util.List;

/**
 * The Navigate component's route decision: reach (dimension, cell) as legs in
 * one costed plan. Same-dimension legs are {@link ApproachPath} routes (walk,
 * dig, bridge, pillar, swim, climb — swim priced per cell in that planner).
 * A dimension change is a portal transit leg: approach the portal cell
 * through ApproachPath with the portal move priced
 * ({@link ApproachPath#PORTAL_COST}), stand in it, then replan the next leg
 * on the other side. Callers (follow, come, goto) state dimension+cell and
 * nothing else: no teleport, no caller-side portal special.
 */
public final class Navigate {
    private Navigate() {}

    public enum LegKind { SAME_DIMENSION, PORTAL_TRANSIT }

    /** One leg: travel in {@code dim} to {@code cell}; a transit leg ends standing in the portal cell. */
    public record Leg(LegKind kind, String dim, int[] cell, double cost) {}

    public record Route(List<Leg> legs, double totalCost, String reason) {
        public boolean feasible() { return !legs.isEmpty(); }
    }

    /** A portal entry the platform found (remembered POI verified, or seen), with its approach cost. */
    public record PortalCandidate(int[] entryCell, double approachCost) {}

    /**
     * Plan legs from (startDim, start) to (targetDim, target).
     *
     * @param directCost   ApproachPath cost of the same-dimension leg when dimensions match
     *                     (INF when no route); ignored across dimensions
     * @param portals      portal entries toward targetDim with approach costs (empty: none known)
     * @param onwardCost   estimated ApproachPath cost from the portal exit to target
     */
    public static Route plan(String startDim, int[] start, String targetDim, int[] target,
                             double directCost, List<PortalCandidate> portals, double onwardCost) {
        if (startDim.equals(targetDim)) {
            if (Double.isInfinite(directCost))
                return new Route(List.of(), ApproachPath.VoxelWorld.INF,
                        "no same-dimension route to target cell");
            return new Route(List.of(new Leg(LegKind.SAME_DIMENSION, targetDim, target, directCost)),
                    directCost, "same dimension: one ApproachPath leg (swim/dig/bridge priced inside)");
        }
        PortalCandidate best = null;
        for (PortalCandidate c : portals) {
            if (Double.isInfinite(c.approachCost())) continue;
            if (best == null || c.approachCost() < best.approachCost()) best = c;
        }
        if (best == null)
            return new Route(List.of(), ApproachPath.VoxelWorld.INF,
                    "target in " + targetDim + " but no portal route known from " + startDim);
        double transit = best.approachCost() + ApproachPath.PORTAL_COST;
        double total = transit + Math.max(0, onwardCost);
        return new Route(List.of(
                new Leg(LegKind.PORTAL_TRANSIT, startDim, best.entryCell(), transit),
                new Leg(LegKind.SAME_DIMENSION, targetDim, target, Math.max(0, onwardCost))),
                total, "cross-dimension: portal transit leg priced " + ApproachPath.PORTAL_COST
                + " + approach " + best.approachCost() + ", then onward leg in " + targetDim);
    }
}
