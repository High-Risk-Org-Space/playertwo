package dev.playertwo.core.nav;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
 * one up (a step or hop), drops of two or three through already-open cells, a pillar step
 * straight up (jump and place underfoot), and digging straight down through the floor.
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
    }

    /** Nodes from start (inclusive) to a standable cell within reach of the target (inclusive). */
    public record Plan(List<int[]> nodes, int placements, double cost) {}

    private record Node(int x, int y, int z) {}

    /**
     * Plan from {@code start} (feet) to any standable cell whose eye (feet + 1.62) is within
     * {@code reach} of the target block's centre. The search box is the start/target box grown
     * by {@code margin} on every side, which is room to tunnel around lava or a protected wall.
     * Returns null only when no dig/bridge/pillar route exists inside that box.
     */
    public static Plan plan(VoxelWorld world, int[] start, int[] target, double reach, int margin, boolean allowPlacement) {
        int minX = Math.min(start[0], target[0]) - margin, maxX = Math.max(start[0], target[0]) + margin;
        int minY = Math.min(start[1], target[1]) - margin, maxY = Math.max(start[1], target[1]) + margin;
        int minZ = Math.min(start[2], target[2]) - margin, maxZ = Math.max(start[2], target[2]) + margin;
        Node from = new Node(start[0], start[1], start[2]);
        Map<Node, Double> best = new HashMap<>();
        Map<Node, Node> parent = new HashMap<>();
        Map<Node, Integer> placed = new HashMap<>();
        // entries: [fScore, gScore, x, y, z]
        PriorityQueue<double[]> open = new PriorityQueue<>(Comparator.comparingDouble(a -> a[0]));
        best.put(from, 0.0);
        placed.put(from, 0);
        open.add(new double[]{heuristic(from, target, reach), 0, from.x(), from.y(), from.z()});
        int expansions = 0;
        while (!open.isEmpty()) {
            double[] cur = open.poll();
            Node node = new Node((int) cur[2], (int) cur[3], (int) cur[4]);
            double g = cur[1];
            if (g > best.getOrDefault(node, VoxelWorld.INF) + 1e-9) continue;
            if (withinReach(node, target, reach)) {
                List<int[]> nodes = new ArrayList<>();
                for (Node n = node; n != null; n = parent.get(n)) nodes.add(0, new int[]{n.x(), n.y(), n.z()});
                return new Plan(nodes, placed.getOrDefault(node, 0), g);
            }
            if (++expansions > 60_000) return null;
            // Horizontal neighbours: step down, level, step up, or drop through open air.
            for (int[] d : DIRS) {
                for (int dy = -3; dy <= 1; dy++) {
                    Node next = new Node(node.x() + d[0], node.y() + dy, node.z() + d[1]);
                    if (!inside(next, minX, maxX, minY, maxY, minZ, maxZ)) continue;
                    double step = stepCost(world, node, next, dy, allowPlacement);
                    if (Double.isInfinite(step)) continue;
                    relax(world, node, next, g + step, target, reach, best, parent, placed, open, allowPlacement);
                }
            }
            // Pillar straight up: jump and place a block underfoot. The new feet cell is the old
            // head cell; support is the block just placed, so it always costs a placement.
            Node up = new Node(node.x(), node.y() + 1, node.z());
            if (allowPlacement && inside(up, minX, maxX, minY, maxY, minZ, maxZ)) {
                double headroom = world.clearCost(node.x(), node.y() + 2, node.z());
                double feet = world.clearCost(up.x(), up.y(), up.z());
                if (!Double.isInfinite(headroom) && !Double.isInfinite(feet))
                    relax(world, node, up, g + 1 + headroom + feet + PLACE_COST, target, reach, best, parent, placed, open, allowPlacement, true);
            }
            // Dig straight down through the floor (or drop if it is already open).
            Node down = new Node(node.x(), node.y() - 1, node.z());
            if (inside(down, minX, maxX, minY, maxY, minZ, maxZ)) {
                double floor = world.clearCost(down.x(), down.y(), down.z());
                double support = support(world, down, allowPlacement);
                if (!Double.isInfinite(floor) && !Double.isInfinite(support))
                    relax(world, node, down, g + 1 + floor + support, target, reach, best, parent, placed, open, allowPlacement);
            }
        }
        return null;
    }

    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final double PLACE_COST = 4.0;

    private static void relax(VoxelWorld world, Node from, Node next, double g, int[] target, double reach,
                              Map<Node, Double> best, Map<Node, Node> parent, Map<Node, Integer> placed,
                              PriorityQueue<double[]> open, boolean allowPlacement) {
        relax(world, from, next, g, target, reach, best, parent, placed, open, allowPlacement, false);
    }

    private static void relax(VoxelWorld world, Node from, Node next, double g, int[] target, double reach,
                              Map<Node, Double> best, Map<Node, Node> parent, Map<Node, Integer> placed,
                              PriorityQueue<double[]> open, boolean allowPlacement, boolean pillar) {
        if (g >= best.getOrDefault(next, VoxelWorld.INF) - 1e-9) return;
        best.put(next, g);
        parent.put(next, from);
        int extra = pillar || world.needsPlacement(next.x(), next.y(), next.z()) ? 1 : 0;
        placed.put(next, placed.getOrDefault(from, 0) + extra);
        open.add(new double[]{g + heuristic(next, target, reach), g, next.x(), next.y(), next.z()});
    }

    /** Effort of one horizontal move, or INF when the move cannot be made. */
    private static double stepCost(VoxelWorld world, Node from, Node next, int dy, boolean allowPlacement) {
        double feet = world.clearCost(next.x(), next.y(), next.z());
        double head = world.clearCost(next.x(), next.y() + 1, next.z());
        if (Double.isInfinite(feet) || Double.isInfinite(head)) return VoxelWorld.INF;
        double cost = 1 + feet + head;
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
            // head at the landing included, and the fall is at most three blocks (no damage).
            if (feet > 0 || head > 0) return VoxelWorld.INF;
            for (int y = next.y() + 2; y <= from.y() + 1; y++)
                if (world.clearCost(next.x(), y, next.z()) > 0) return VoxelWorld.INF;
        }
        double support = support(world, next, allowPlacement);
        if (Double.isInfinite(support)) return VoxelWorld.INF;
        return cost + support;
    }

    private static double support(VoxelWorld world, Node node, boolean allowPlacement) {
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

    private static double heuristic(Node n, int[] target, double reach) {
        double dx = n.x() - target[0], dy = n.y() + 1.62 - (target[1] + 0.5), dz = n.z() - target[2];
        return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - reach);
    }
}
