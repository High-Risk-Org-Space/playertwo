package dev.playertwo.core.category.finding;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure frontier tracker for stronghold interior exploration.
 *
 * <p>Corridor positions are deduplicated at coarse 4x4x4 cell resolution so the companion walks
 * room-to-room rather than visiting every floor block. Doorways are tracked separately at exact
 * block coordinates so a closed door 1-2 blocks from a visited floor cell is never aliased out.
 */
public final class StrongholdFrontier {
    public record Target(int x, int y, int z, boolean doorway) {}

    private final Set<Long> visitedCells = new HashSet<>();
    private final Set<Long> failedCells = new HashSet<>();
    private final Map<Long, int[]> pendingCells = new HashMap<>();

    private final Set<Long> clearedDoorways = new HashSet<>();
    private final Set<Long> failedDoorways = new HashSet<>();
    private final Map<Long, int[]> pendingDoorways = new HashMap<>();

    private static long cellKey(int x, int y, int z) {
        long cx = (x >> 2) & 0x1FFFFFL;
        long cz = (z >> 2) & 0x1FFFFFL;
        long cy = (y >> 2) & 0x1FFFFFL;
        return (cx << 42) | (cz << 21) | cy;
    }

    private static long blockKey(int x, int y, int z) {
        long bx = x & 0x3FFFFFFL;
        long bz = z & 0x3FFFFFFL;
        long by = y & 0xFFFL;
        return (bx << 38) | (bz << 12) | by;
    }

    public boolean isKnownCell(int x, int y, int z) {
        long k = cellKey(x, y, z);
        return visitedCells.contains(k) || failedCells.contains(k) || pendingCells.containsKey(k);
    }

    public boolean isKnownDoorway(int x, int y, int z) {
        long k = blockKey(x, y, z);
        return clearedDoorways.contains(k) || failedDoorways.contains(k) || pendingDoorways.containsKey(k);
    }

    public void markVisited(int x, int y, int z) {
        long k = cellKey(x, y, z);
        pendingCells.remove(k);
        visitedCells.add(k);
    }

    public void addCell(int x, int y, int z) {
        long k = cellKey(x, y, z);
        if (visitedCells.contains(k) || failedCells.contains(k) || pendingCells.containsKey(k)) return;
        pendingCells.put(k, new int[]{x, y, z});
    }

    public void addDoorway(int x, int y, int z) {
        long k = blockKey(x, y, z);
        if (clearedDoorways.contains(k) || failedDoorways.contains(k) || pendingDoorways.containsKey(k)) return;
        pendingDoorways.put(k, new int[]{x, y, z});
    }

    public void markDoorwayCleared(int x, int y, int z) {
        long k = blockKey(x, y, z);
        pendingDoorways.remove(k);
        clearedDoorways.add(k);
    }

    public void markFailed(Target target) {
        if (target == null) return;
        if (target.doorway()) {
            long k = blockKey(target.x(), target.y(), target.z());
            pendingDoorways.remove(k);
            failedDoorways.add(k);
        } else {
            long k = cellKey(target.x(), target.y(), target.z());
            pendingCells.remove(k);
            failedCells.add(k);
        }
    }

    public Target nextNearest(int x, int y, int z) {
        Target best = null;
        long bestDist = Long.MAX_VALUE;
        for (int[] p : pendingDoorways.values()) {
            long d = distSq(x, y, z, p[0], p[1], p[2]);
            if (d < bestDist) {
                bestDist = d;
                best = new Target(p[0], p[1], p[2], true);
            }
        }
        for (int[] p : pendingCells.values()) {
            long d = distSq(x, y, z, p[0], p[1], p[2]);
            if (d < bestDist) {
                bestDist = d;
                best = new Target(p[0], p[1], p[2], false);
            }
        }
        return best;
    }

    private static long distSq(int x1, int y1, int z1, int x2, int y2, int z2) {
        long dx = x1 - x2;
        long dy = y1 - y2;
        long dz = z1 - z2;
        return dx * dx + dy * dy + dz * dz;
    }

    public int visitedCount() { return visitedCells.size() + clearedDoorways.size(); }

    public int failedCount() { return failedCells.size() + failedDoorways.size(); }

    public int pendingCount() { return pendingCells.size() + pendingDoorways.size(); }

    public void reset() {
        visitedCells.clear();
        failedCells.clear();
        pendingCells.clear();
        clearedDoorways.clear();
        failedDoorways.clear();
        pendingDoorways.clear();
    }
}
