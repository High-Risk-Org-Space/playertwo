package dev.playertwo.core.nav;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * A voxel A* that gets the companion to within arm's reach of a target block the way a player
 * would: walk where walking works, dig a staircase or tunnel where it doesn't, and bridge or
 * pillar on placed blocks across gaps and up cliff faces. Nothing in Minecraft is unreachable
 * except through bedrock, lava or protected blocks, and those are the only cells this refuses:
 * a route that digs through ordinary stone always exists, so "can't get to it" stops being an
 * answer for ore in a cave wall, across a ravine, or overhead.
 *
 * <p>Nodes are feet positions. A node is standable when the feet and head cells can be cleared
 * (already open, or diggable at a cost) and the cell below either supports standing or can have
 * a scaffold block placed into it. Moves are the four horizontal neighbours one down, level, or
 * one up (a step or hop), drops of two or three through already-open cells onto a real
 * floor, and a pillar step straight up (jump and place underfoot) through already-open
 * headroom only. Basic mining safety is structural, not a cost preference: there is no
 * dig-straight-down move (descending is a diagonal staircase step, floor checked) and no
 * dig-straight-up move (a pillar never mines the roof over the companion's head, where
 * gravel or lava would fall/pour onto it; solid headroom routes as a diagonal staircase).
 */
public final class ApproachPath {
    private ApproachPath() {}

    /** The world as the pathfinder sees it. Costs are in rough "ticks of effort"; {@code INF} forbids. */
    public interface VoxelWorld {
        double INF = Double.POSITIVE_INFINITY;

        /** Cost to make this cell passable: 0 if already open, digging effort if solid, INF if it must not be broken. */
        double clearCost(int x, int y, int z);

        /** Cost of support under a feet cell: 0 if the floor is solid, placement effort if a block must be placed, INF if neither. */
        double supportCost(int x, int y, int z);

        /** True when standing at this feet cell needs a placed block below it. */
        boolean needsPlacement(int x, int y, int z);

        /** True when this cell is swimmable fluid (water): passable by swimming, no floor needed. Lava is never swimmable. */
        default boolean swimAt(int x, int y, int z) { return false; }

        /** True when this cell is climbable (ladder/vine/scaffolding, derived from block tags):
         *  vertical movement through it needs no placement and no digging. */
        default boolean climbAt(int x, int y, int z) { return false; }

        /** True when this cell is a portal (derived from block class): standing in it
         *  changes dimension. A portal cell is a priced move, never free passage:
         *  routes may end standing in one only when the route intent allows portal
         *  transit (target dimension differs), and never pass through one. */
        default boolean portalAt(int x, int y, int z) { return false; }

        /** True when standing at this cell exposes the companion to a burning hazard
         *  (fire, soul fire, lit campfire, or magma block underfoot). Priced heavily so
         *  A* routes around hazards whenever a safe detour exists, while still crossing
         *  if no safer route exists. */
        default boolean hazardAt(int x, int y, int z) { return false; }
    }

    /**
     * Nodes from start (inclusive) to a standable cell within reach of the target (inclusive).
     * A segmented plan that ran out of calculation budget before reaching the goal has
     * {@code reachedGoal=false} and ends at the best node found; the caller follows it and
     * splices the next segment on while moving, so long-range travel never waits for a
     * whole-route calculation and never falls back to greedy steering just because the
     * goal is far or the terrain between is not yet known.
     */
    public record Plan(List<int[]> nodes, int placements, double cost, boolean reachedGoal,
                       boolean portalTransit) {
        public Plan(List<int[]> nodes, int placements, double cost, boolean reachedGoal) {
            this(nodes, placements, cost, reachedGoal, false);
        }
        public Plan(List<int[]> nodes, int placements, double cost) { this(nodes, placements, cost, true); }
    }

    /** Priced consequence of a portal move: dimension change + cooldown wait, in effort ticks.
     *  High enough that a same-dimension route never prefers it; a cross-dimension
     *  route pays it once per transit leg. */
    public static final double PORTAL_COST = 400.0;

    /** Extra effort for stepping into a burning hazard cell (fire, soul fire, lit campfire,
     *  or magma block underfoot): high enough that A* takes a safe detour around fire
     *  whenever one exists, while remaining finite if no safer route exists. */
    public static final double HAZARD_COST = 100.0;

    private record Node(int x, int y, int z) {}

    /**
     * Plan from {@code start} (feet) to any standable cell whose eye (feet + 1.62) is within
     * {@code reach} of the target block's centre. The search box is the start/target box grown
     * by {@code margin} on every side, which is room to tunnel around lava or a protected wall.
     * Returns null only when no dig/bridge/pillar route exists inside that box.
     */
    public static Plan plan(VoxelWorld world, int[] start, int[] target, double reach, int margin, boolean allowPlacement) {
        return plan(world, start, target, reach, margin, allowPlacement, false);
    }

    /** Exact feet-cell goal (move to x,y,z): route ends standing in target cell, not within reach of it. */
    public static Plan planExact(VoxelWorld world, int[] start, int[] target, int margin, boolean allowPlacement) {
        return plan(world, start, target, 0, margin, allowPlacement, true);
    }

    /**
     * One segment of a long-range exact-goal route: same search as {@link #planExact}, but
     * bounded to {@code maxExpansions} node expansions. If the budget runs out before the
     * goal, the plan ends at the best node reached, chosen by incremental cost backoff --
     * the expanded node with the lowest estimated cost-to-go, ties broken by the cheaper
     * cost-so-far -- and is flagged {@code reachedGoal=false} for splicing. Returns null
     * only when no node beyond the start could be expanded at all.
     */
    public static Plan planSegment(VoxelWorld world, int[] start, int[] target, int margin,
                                   boolean allowPlacement, int maxExpansions) {
        return plan(world, start, target, 0, margin, allowPlacement, true, maxExpansions, true, false);
    }

    /** Exact-goal segment whose route may end standing in a portal cell (the transit
     *  leg of a cross-dimension Navigate route): entering the portal cell is priced
     *  {@link #PORTAL_COST} and the plan is flagged {@code portalTransit}. */
    public static Plan planSegmentViaPortal(VoxelWorld world, int[] start, int[] target, int margin,
                                           boolean allowPlacement, int maxExpansions) {
        return plan(world, start, target, 0, margin, allowPlacement, true, maxExpansions, true, true);
    }

    private static Plan plan(VoxelWorld world, int[] start, int[] target, double reach, int margin, boolean allowPlacement, boolean exact) {
        return plan(world, start, target, reach, margin, allowPlacement, exact, 60_000, false, false);
    }

    private static Plan plan(VoxelWorld world, int[] start, int[] target, double reach, int margin,
                             boolean allowPlacement, boolean exact, int maxExpansions, boolean allowPartial,
                             boolean allowPortal) {
        int minX = Math.min(start[0], target[0]) - margin, maxX = Math.max(start[0], target[0]) + margin;
        int minY = Math.min(start[1], target[1]) - margin, maxY = Math.max(start[1], target[1]) + margin;
        int minZ = Math.min(start[2], target[2]) - margin, maxZ = Math.max(start[2], target[2]) + margin;
        Node from = new Node(start[0], start[1], start[2]);
        Map<Node, Double> best = new HashMap<>();
        Map<Node, Node> parent = new HashMap<>();
        Map<Node, Integer> placed = new HashMap<>();
        Set<Node> pillared = new HashSet<>();
        Set<Node> placedFloor = new HashSet<>();
        // entries: [fScore, gScore, x, y, z]
        PriorityQueue<double[]> open = new PriorityQueue<>(Comparator.comparingDouble(a -> a[0]));
        best.put(from, 0.0);
        placed.put(from, 0);
        open.add(new double[]{heuristic(from, target, reach), 0, from.x(), from.y(), from.z()});
        int expansions = 0;
        Node bestPartial = null;
        double bestPartialH = Double.MAX_VALUE, bestPartialG = Double.MAX_VALUE;
        while (!open.isEmpty()) {
            double[] cur = open.poll();
            Node node = new Node((int) cur[2], (int) cur[3], (int) cur[4]);
            double g = cur[1];
            if (g > best.getOrDefault(node, VoxelWorld.INF) + 1e-9) continue;
            boolean goal = exact ? node.x() == target[0] && node.y() == target[1] && node.z() == target[2]
                    : withinReach(node, target, reach);
            // Runtime approach reach is 3.1, not the 3.3 used by the older unit test.
            // At 3.1 a cell level with a platform (6,-54) is just out of reach of a log
            // at (9,-54), while the cell one below (6,-55) is within reach, so the route
            // stepped down and mined from y=-55 (bridge across a gap, proof y > -55).
            // Do not finish an approach below the height we started at when the target
            // itself is not below us: keep going to a level cell within reach.
            if (goal && !exact && node.y() < start[1] && target[1] >= start[1]) goal = false;
            if (goal) {
                List<int[]> nodes = new ArrayList<>();
                for (Node n = node; n != null; n = parent.get(n)) nodes.add(0, new int[]{n.x(), n.y(), n.z()});
                return new Plan(nodes, placed.getOrDefault(node, 0), g, true,
                        allowPortal && world.portalAt(node.x(), node.y(), node.z()));
            }
            // A portal cell is terminal: standing in it transits, so a route never
            // passes through one to somewhere else in this dimension.
            if (world.portalAt(node.x(), node.y(), node.z()) && !node.equals(from)) continue;
            // Incremental cost backoff bookkeeping: remember the expanded node closest to
            // the goal, so a budget-exhausted segment still ends somewhere worth walking to.
            double h = heuristic(node, target, reach);
            if (!node.equals(from) && (h < bestPartialH - 1e-9
                    || (Math.abs(h - bestPartialH) <= 1e-9 && g < bestPartialG))) {
                bestPartial = node; bestPartialH = h; bestPartialG = g;
            }
            if (++expansions > maxExpansions) {
                if (!allowPartial || bestPartial == null) return null;
                List<int[]> nodes = new ArrayList<>();
                for (Node n = bestPartial; n != null; n = parent.get(n)) nodes.add(0, new int[]{n.x(), n.y(), n.z()});
                return new Plan(nodes, placed.getOrDefault(bestPartial, 0), bestPartialG, false);
            }
            // Horizontal neighbours: step down, level, step up, or drop through open air.
            // Diagonals are first-class costed moves (a player runs diagonally, not in a
            // staircase of cell centres), but only through an already-open corner: both
            // orthogonal columns beside the diagonal must be clear at feet and head, so a
            // diagonal never cuts a solid corner and never digs diagonally -- digging
            // stays cardinal, where support-before-dig and falling-column clearing apply.
            for (int[] d : DIRS) {
                for (int dy = -3; dy <= 1; dy++) {
                    Node next = new Node(node.x() + d[0], node.y() + dy, node.z() + d[1]);
                    if (!inside(next, minX, maxX, minY, maxY, minZ, maxZ)) continue;
                    if (d[0] != 0 && d[1] != 0 && !cornerOpen(world, node, next)) continue;
                    // Step-up only from standing ground (real/placed floor, pillar
                    // chain) or swimming (water exit): from an unsupported air node
                    // over water the placed floor top is above the surface and
                    // unmountable, body bobs beside it (arena 51260786688).
                    if (dy == 1 && !world.swimAt(node.x(), node.y(), node.z())
                            && !world.swimAt(node.x(), node.y() + 1, node.z())
                            && world.supportCost(node.x(), node.y(), node.z()) > 0
                            && !placedFloor.contains(node) && !pillared.contains(node)) continue;
                    double step = stepCost(world, node, next, dy, allowPlacement, allowPortal);
                    if (Double.isInfinite(step)) continue;
                    relax(world, node, next, g + step, target, reach, best, parent, placed, open, allowPlacement, false, pillared, placedFloor);
                }
            }
            // Pillar straight up: jump and place a block underfoot. The new feet cell is the old
            // head cell; support is the block just placed, so it always costs a placement.
            // Only through already-open headroom: mining the roof directly overhead is digging
            // straight up (gravel/lava above it lands on the companion), so solid headroom
            // must route as a diagonal staircase step instead.
            Node up = new Node(node.x(), node.y() + 1, node.z());
            // Pillar only from a real floor or an existing pillar chain: pillaring
            // from a swim/air node over water creates a scaffold top above the
            // surface the body cannot mount from swimming (nav seed2 shoreline,
            // arena 51258345676 bobbing beside scaffold). Exit/staircase first.
            if (allowPlacement && inside(up, minX, maxX, minY, maxY, minZ, maxZ)
                    && (world.supportCost(node.x(), node.y(), node.z()) == 0 || pillared.contains(node))) {
                double headroom = world.clearCost(node.x(), node.y() + 2, node.z());
                double feet = world.clearCost(up.x(), up.y(), up.z());
                if (headroom == 0 && feet == 0)
                    relax(world, node, up, g + 1 + PLACE_COST, target, reach, best, parent, placed, open, allowPlacement, true, pillared, placedFloor);
            }
            // Swim moves: in water the body moves vertically as freely as horizontally --
            // up toward air/the bank, down through a flooded cave. Only between cells that
            // are swimmable or already open, never digging: a solid cell overhead in water
            // still routes as a diagonal staircase, same as on land.
            if (world.swimAt(node.x(), node.y(), node.z()) || world.swimAt(node.x(), node.y() + 1, node.z())) {
                for (int dy : new int[]{1, -1}) {
                    Node vert = new Node(node.x(), node.y() + dy, node.z());
                    if (!inside(vert, minX, maxX, minY, maxY, minZ, maxZ)) continue;
                    double feet = world.clearCost(vert.x(), vert.y(), vert.z());
                    double head = world.clearCost(vert.x(), vert.y() + 1, vert.z());
                    if (feet > 0 || head > 0) continue; // open or water only, no digging while swimming
                    double support = support(world, vert, allowPlacement);
                    if (Double.isInfinite(support)) continue;
                    relax(world, node, vert, g + 1 + SWIM_COST + support, target, reach, best, parent, placed, open, allowPlacement, false, pillared, placedFloor);
                }
            }
            // Climb moves: ladder/vine/scaffolding cells are vertical routes in the
            // one costed plan, derived from climbable tags, never a caller fallback.
            if (world.climbAt(node.x(), node.y(), node.z()) || world.climbAt(node.x(), node.y() + 1, node.z())) {
                for (int dy : new int[]{1, -1}) {
                    Node vert = new Node(node.x(), node.y() + dy, node.z());
                    if (!inside(vert, minX, maxX, minY, maxY, minZ, maxZ)) continue;
                    if (!(world.climbAt(vert.x(), vert.y(), vert.z()) || world.climbAt(vert.x(), vert.y() + 1, vert.z())
                            || world.clearCost(vert.x(), vert.y(), vert.z()) == 0)) continue;
                    if (world.clearCost(vert.x(), vert.y() + 1, vert.z()) > 0
                            && !world.climbAt(vert.x(), vert.y() + 1, vert.z())) continue;
                    relax(world, node, vert, g + 1, target, reach, best, parent, placed, open, allowPlacement, false, pillared, placedFloor);
                }
            }
            // No dig-straight-down move: the floor under the companion is never mined and
            // dropped through (lava, cave, or a long fall may be under it). Descending is the
            // horizontal dy=-1 staircase step above, which digs ahead-and-down diagonally
            // with the landing floor checked as support.
        }
        return null;
    }

    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /** Both orthogonal columns beside a diagonal step already open at the landing feet/head. */
    private static boolean cornerOpen(VoxelWorld world, Node from, Node next) {
        return world.clearCost(next.x(), next.y(), from.z()) == 0
                && world.clearCost(next.x(), next.y() + 1, from.z()) == 0
                && world.clearCost(from.x(), next.y(), next.z()) == 0
                && world.clearCost(from.x(), next.y() + 1, next.z()) == 0;
    }
    private static final double PLACE_COST = 4.0;
    /** Extra effort per swum cell: slower than walking, cheaper than bridging over or tunnelling around. */
    private static final double SWIM_COST = 1.0;

    private static void relax(VoxelWorld world, Node from, Node next, double g, int[] target, double reach,
                              Map<Node, Double> best, Map<Node, Node> parent, Map<Node, Integer> placed,
                              PriorityQueue<double[]> open, boolean allowPlacement, boolean pillar,
                              Set<Node> pillared, Set<Node> placedFloor) {
        if (g >= best.getOrDefault(next, VoxelWorld.INF) - 1e-9) return;
        if (pillar) pillared.add(next);
        best.put(next, g);
        parent.put(next, from);
        int extra = pillar || (!world.portalAt(next.x(), next.y(), next.z()) && !world.swimAt(next.x(), next.y(), next.z()) && !world.swimAt(next.x(), next.y() + 1, next.z())
                && !world.climbAt(next.x(), next.y(), next.z()) && !world.climbAt(next.x(), next.y() + 1, next.z())
                && !world.climbAt(from.x(), from.y(), from.z()) && !world.climbAt(from.x(), from.y() + 1, from.z())
                && world.needsPlacement(next.x(), next.y(), next.z())) ? 1 : 0;
        placed.put(next, placed.getOrDefault(from, 0) + extra);
        if (extra > 0 && (pillar || from.x() != next.x() || from.z() != next.z())) placedFloor.add(next);
        open.add(new double[]{g + heuristic(next, target, reach), g, next.x(), next.y(), next.z()});
    }

    /** Effort of one horizontal move, or INF when the move cannot be made. */
    private static double stepCost(VoxelWorld world, Node from, Node next, int dy, boolean allowPlacement,
                                   boolean allowPortal) {
        boolean portal = world.portalAt(next.x(), next.y(), next.z())
                || world.portalAt(next.x(), next.y() + 1, next.z());
        // Portal move: priced by consequence, only when the route intent is a
        // transit leg; otherwise the cell is not passage at all.
        if (portal && !allowPortal) return VoxelWorld.INF;
        double feet = portal ? 0 : world.clearCost(next.x(), next.y(), next.z());
        double head = portal ? 0 : world.clearCost(next.x(), next.y() + 1, next.z());
        if (Double.isInfinite(feet) || Double.isInfinite(head)) return VoxelWorld.INF;
        double cost = Math.hypot(next.x() - from.x(), next.z() - from.z()) + feet + head
                + (portal ? PORTAL_COST : 0);
        if (world.hazardAt(next.x(), next.y(), next.z())
                || world.hazardAt(next.x(), next.y() + 1, next.z())) cost += HAZARD_COST;
        if (world.swimAt(next.x(), next.y(), next.z())) cost += SWIM_COST;
        if (world.swimAt(next.x(), next.y() + 1, next.z())) cost += SWIM_COST;
        if (dy == 1) {
            // Hopping up needs headroom over the cell we jump from, too.
            double headroom = world.clearCost(from.x(), from.y() + 2, from.z());
            if (Double.isInfinite(headroom)) return VoxelWorld.INF;
            cost += headroom;
        }
        if (dy == -1) {
            // Stepping down, our head still passes through the neighbour column at head height.
            double overhang = world.clearCost(next.x(), from.y() + 1, next.z());
            if (Double.isInfinite(overhang)) return VoxelWorld.INF;
            cost += overhang;
        }
        if (dy <= -2) {
            // A drop: the way down must already be open (nothing can be dug mid-fall), feet and
            // head at the landing included, the fall is at most three blocks (no damage), and
            // the landing must be a real floor -- never a placed block over a void, and never
            // fluid (clearCost/supportCost already refuse lava; water is refused as a cell).
            if (feet > 0 || head > 0) return VoxelWorld.INF;
            for (int y = next.y() + 2; y <= from.y() + 1; y++)
                if (world.clearCost(next.x(), y, next.z()) > 0) return VoxelWorld.INF;
            // ...unless the landing is water, which breaks any fall.
            if (!world.swimAt(next.x(), next.y(), next.z())
                    && world.supportCost(next.x(), next.y(), next.z()) != 0) return VoxelWorld.INF;
        }
        double support = support(world, next, allowPlacement);
        if (Double.isInfinite(support)) return VoxelWorld.INF;
        // Bridging below the level we stand on: a step down onto a floor that has to be
        // placed drops the companion under the platform/target height (bridge-across-gap:
        // route stepped 195,-54 -> 196,-55 and mined the log from y=-55, failing y > -55).
        if (dy < 0 && support > 0) cost += 3.0;
        return cost + support;
    }

    private static double support(VoxelWorld world, Node node, boolean allowPlacement) {
        // A portal node stands in the frame; transit, not support, is the point.
        if (world.portalAt(node.x(), node.y(), node.z())) return 0;
        // A swimming node needs no floor and no placed block: buoyancy is the support.
        if (world.swimAt(node.x(), node.y(), node.z()) || world.swimAt(node.x(), node.y() + 1, node.z())) return 0;
        double support = world.supportCost(node.x(), node.y(), node.z());
        if (!allowPlacement && world.needsPlacement(node.x(), node.y(), node.z())) return VoxelWorld.INF;
        return support;
    }

    private static boolean inside(Node n, int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        return n.x() >= minX && n.x() <= maxX && n.y() >= minY && n.y() <= maxY && n.z() >= minZ && n.z() <= maxZ;
    }

    private static boolean withinReach(Node n, int[] target, double reach) {
        double dx = n.x() - target[0], dy = n.y() + 1.62 - (target[1] + 0.5), dz = n.z() - target[2];
        return dx * dx + dy * dy + dz * dz <= reach * reach;
    }

    /** Predicate for testing whether a corridor cell is clear of solid walls, supported, and fluid-free. */
    public interface CorridorChecker {
        boolean isSolid(int x, int y, int z);
        boolean hasFluid(int x, int y, int z);
    }

    /**
     * Sample the horizontal corridor from {@code (x0, y0, z0)} to the center of {@code node}
     * with lateral bounding-box clearance {@code halfWidth} so string-pulling never drives
     * the companion's shoulder into a solid corner block.
     */
    public static boolean corridorClear(
            double x0,
            double y0,
            double z0,
            int[] node,
            double halfWidth,
            CorridorChecker checker) {
        double x1 = node[0] + 0.5, y1 = node[1], z1 = node[2] + 0.5;
        double dist = Math.hypot(x1 - x0, z1 - z0);
        int steps = Math.max(1, (int) Math.ceil(dist / 0.25));
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            double x = x0 + (x1 - x0) * t, y = y0 + (y1 - y0) * t, z = z0 + (z1 - z0) * t;
            int fx = (int) Math.floor(x);
            int fy = (int) Math.floor(y + 0.1);
            int fz = (int) Math.floor(z);
            int minX = (int) Math.floor(x - halfWidth);
            int maxX = (int) Math.floor(x + halfWidth);
            int minZ = (int) Math.floor(z - halfWidth);
            int maxZ = (int) Math.floor(z + halfWidth);
            for (int bx = minX; bx <= maxX; bx++) {
                for (int bz = minZ; bz <= maxZ; bz++) {
                    if (checker.isSolid(bx, fy, bz) || checker.isSolid(bx, fy + 1, bz)) {
                        return false;
                    }
                }
            }
            if (!checker.isSolid(fx, fy - 1, fz) && !checker.isSolid(fx, fy - 2, fz)) return false;
            if (checker.hasFluid(fx, fy, fz)
                    || checker.hasFluid(fx, fy - 1, fz)
                    || checker.hasFluid(fx, fy - 2, fz)) return false;
        }
        return true;
    }

    private static double heuristic(Node n, int[] target, double reach) {
        double dx = n.x() - target[0], dy = n.y() + 1.62 - (target[1] + 0.5), dz = n.z() - target[2];
        return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - reach);
    }
}
