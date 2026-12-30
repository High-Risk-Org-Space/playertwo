package dev.playertwo.core.category.perception;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Single coherent geometric contract for surface vs. underground/shaft state
 * across perception, state, planning, breaking, placing, and navigation.
 *
 * <p>Ceilinged dimensions ({@link WorldView#hasCeiling()}, e.g. the Nether) have
 * no sky surface to escape to, so {@link #undergroundHere}, {@link #inOpenShaft},
 * {@link #nearOpenSky}, and {@link #surfaceHere} all return {@code false} there.
 */
public final class SurfaceEscapeModel {
    private static final int[][] CARDINAL = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int WIDE_RADIUS = 16;
    private static final int WIDE_STEP = 4;
    private static final int NEAR_SKY_RADIUS = 6;
    private static final int NEAR_SKY_MAX_CELLS = 256;
    private static final int NEAR_SKY_MIN_COLS = 5;
    private static final int DEEP_CAVE_DEPTH = 8;
    private static final int ENCLOSED_CAVE_DEPTH = 4;

    private SurfaceEscapeModel() {}

    /** Pure column/voxel read interface so all geometric invariants are unit-tested in {@code :core:test}. */
    public interface WorldView {
        boolean hasCeiling();
        boolean isLoaded(int x, int z);
        boolean isOpen(int x, int y, int z);
        boolean canSeeSky(int x, int y, int z);
        int surfaceHeight(int x, int z);
    }

    /** Companion posture snapshot at block {@code (x, y, z)}. */
    public record BodyState(int x, int y, int z, double feetY, boolean onGround, boolean inWater) {}

    /** Median of the 8 horizontal neighbor heightmap values around {@code (x, z)}. */
    public static int localSurfaceY(WorldView world, int x, int z) {
        int[] heights = new int[8];
        int count = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int cx = x + dx;
                int cz = z + dz;
                if (!world.isLoaded(cx, cz)) continue;
                heights[count++] = world.surfaceHeight(cx, cz);
            }
        }
        if (count == 0) return world.surfaceHeight(x, z);
        Arrays.sort(heights, 0, count);
        return heights[count / 2];
    }

    /** Median terrain height across a 33x33 grid (step 4) to avoid cliff overhangs and tree trunks skewing depth. */
    public static int wideSurfaceY(WorldView world, int x, int z, int fallbackLocalSurface) {
        int[] heights = new int[81];
        int count = 0;
        for (int dx = -WIDE_RADIUS; dx <= WIDE_RADIUS; dx += WIDE_STEP) {
            for (int dz = -WIDE_RADIUS; dz <= WIDE_RADIUS; dz += WIDE_STEP) {
                int cx = x + dx;
                int cz = z + dz;
                if (!world.isLoaded(cx, cz)) continue;
                heights[count++] = world.surfaceHeight(cx, cz);
            }
        }
        if (count == 0) return fallbackLocalSurface;
        Arrays.sort(heights, 0, count);
        return heights[count / 2];
    }

    /**
     * Count horizontal sides that block walking or stepping out of {@code (x, y, z)}.
     * A 1-block curb ({@code !open(s) && open(s.above()) && open(s.above(2))}) is step-up
     * walkable and never counts as a wall; blocking requires {@code !open(s.above())} or
     * {@code !open(s) && !open(s.above(2))}.
     */
    public static int walledSides(WorldView world, int x, int y, int z) {
        int blocked = 0;
        for (int[] d : CARDINAL) {
            int sx = x + d[0];
            int sz = z + d[1];
            if (!world.isOpen(sx, y + 1, sz)
                    || (!world.isOpen(sx, y, sz) && !world.isOpen(sx, y + 2, sz))) {
                blocked++;
            }
        }
        return blocked;
    }

    /**
     * True when column {@code (x, y, z)} is open to the sky, ignoring high leaf canopy
     * above {@code y + 2} when ground/non-leaf heightmap is at or near standing height.
     */
    public static boolean isColumnSkyOpen(WorldView world, int x, int y, int z) {
        if (world.hasCeiling()) return false;
        if (world.canSeeSky(x, y + 1, z)) return true;
        return world.isOpen(x, y + 2, z) && world.surfaceHeight(x, z) <= y + 2;
    }

    /**
     * True when every cell in column {@code (x, y, z)} from {@code y + 1} through
     * {@code surfaceY + 1} is open and the mouth opens to sky (ignoring high leaves).
     */
    public static boolean isShaftColumnOpenToSky(WorldView world, int x, int y, int z, int surfaceY) {
        if (world.hasCeiling()) return false;
        for (int cy = y + 1; cy <= surfaceY + 1; cy++) {
            if (!world.isOpen(x, cy, z)) return false;
        }
        return world.canSeeSky(x, surfaceY, z) || world.surfaceHeight(x, z) <= surfaceY;
    }

    /** True when standing safely on the open surface (never in water, enclosed roof, deep pit, or ceilinged dim). */
    public static boolean surfaceHere(WorldView world, BodyState body) {
        int localSurface = localSurfaceY(world, body.x(), body.z());
        return surfaceHere(world, body, localSurface);
    }

    /** Overload sharing a precomputed {@code localSurface} for consistency across predicates. */
    public static boolean surfaceHere(WorldView world, BodyState body, int localSurface) {
        if (world.hasCeiling() || body.inWater()) return false;
        int x = body.x();
        int y = body.y();
        int z = body.z();
        if (!world.isOpen(x, y + 2, z)) return false;
        if (!isColumnSkyOpen(world, x, y, z)) return false;
        if (!body.onGround() && world.isOpen(x, y - 1, z)) return false;
        if (body.feetY() + 0.35 >= localSurface) return true;
        boolean walledIn = y <= localSurface - 2 && walledSides(world, x, y, z) >= 3;
        boolean hasOpenSide = false;
        for (int[] d : CARDINAL) {
            int sx = x + d[0];
            int sz = z + d[1];
            if (!world.isOpen(sx, y, sz) || !world.isOpen(sx, y + 1, sz)) {
                if (!walledIn && y >= localSurface - 1
                        && world.isOpen(sx, y + 1, sz) && world.isOpen(sx, y + 2, sz)
                        && world.surfaceHeight(sx, sz) <= y + 2) {
                    return true;
                }
                continue;
            }
            // A sheer drop (e.g. an empty shaft column) is not walkable surface ground.
            if (world.isOpen(sx, y - 1, sz) && world.isOpen(sx, y - 2, sz)) continue;
            hasOpenSide = true;
            if (walledIn) {
                if (isOpenSkyCell(world, sx, y, sz, y)) return true;
                continue;
            }
            if (world.surfaceHeight(sx, sz) <= y + 2) return true;
        }
        return !walledIn && y >= localSurface - 1 && hasOpenSide;
    }

    /**
     * True when standing in (or carved into the wall of) an open sky shaft below
     * surrounding ground. Mutually exclusive with {@link #surfaceHere} and always
     * {@code false} in {@code hasCeiling()} dimensions.
     */
    public static boolean inOpenShaft(WorldView world, BodyState body) {
        int localSurface = localSurfaceY(world, body.x(), body.z());
        return inOpenShaft(world, body, localSurface);
    }

    /** Overload sharing a precomputed {@code localSurface}. */
    public static boolean inOpenShaft(WorldView world, BodyState body, int localSurface) {
        if (world.hasCeiling() || body.inWater()) return false;
        if (surfaceHere(world, body, localSurface)) return false;
        if (body.feetY() + 0.35 >= localSurface) return false;
        int x = body.x();
        int y = body.y();
        int z = body.z();
        if (isShaftColumnOpenToSky(world, x, y, z, localSurface)
                && walledSides(world, x, y, z) >= 3) {
            return true;
        }
        if (y < localSurface - 2 && !isShaftColumnOpenToSky(world, x, y, z, localSurface)) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    int nx = x + dx;
                    int nz = z + dz;
                    if (!isShaftColumnOpenToSky(world, nx, y, nz, localSurface)) continue;
                    if (walledSides(world, nx, y, nz) < 3) continue;
                    if (hasShaftTopOrRim(world, nx, nz, localSurface)) return true;
                }
            }
        }
        return false;
    }

    /**
     * True when a walkable path within 6 blocks reaches open sky (cliff ledge,
     * overhang, or shallow valley), distinguishing surface overhangs from caves.
     */
    public static boolean nearOpenSky(WorldView world, BodyState body) {
        if (world.hasCeiling()) return false;
        int startX = body.x();
        int startY = body.y();
        int startZ = body.z();
        ArrayDeque<Cell> queue = new ArrayDeque<>();
        Set<Cell> visited = new HashSet<>();
        Set<Col> openSkyCols = new HashSet<>();
        recordOpenSkyColumn(world, startX, startY, startZ, startY, openSkyCols);
        Cell start = new Cell(startX, startY, startZ);
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty() && visited.size() < NEAR_SKY_MAX_CELLS) {
            Cell cur = queue.poll();
            int cx = cur.x();
            int cy = cur.y();
            int cz = cur.z();
            for (int[] d : CARDINAL) {
                for (int dy = -1; dy <= 1; dy++) {
                    int nx = cx + d[0];
                    int ny = cy + dy;
                    int nz = cz + d[1];
                    if (Math.abs(nx - startX) > NEAR_SKY_RADIUS || Math.abs(nz - startZ) > NEAR_SKY_RADIUS) continue;
                    if (!world.isLoaded(nx, nz)) continue;
                    if (!world.isOpen(nx, ny, nz) || !world.isOpen(nx, ny + 1, nz)) continue;
                    if (dy == 1 && !world.isOpen(cx, cy + 2, cz)) continue;
                    if (dy == -1 && !world.isOpen(nx, ny + 2, nz)) continue;
                    if (world.isOpen(nx, ny - 1, nz) && world.isOpen(nx, ny - 2, nz)) continue;
                    Cell next = new Cell(nx, ny, nz);
                    if (visited.add(next)) {
                        queue.add(next);
                    }
                    if (isOpenSkyCell(world, nx, ny, nz, startY)) return true;
                    recordOpenSkyColumn(world, nx, ny, nz, startY, openSkyCols);
                    if (openSkyCols.size() >= NEAR_SKY_MIN_COLS) return true;
                }
            }
        }
        return false;
    }

    /**
     * Single underground predicate used across State, Planning, Breaking, Placing,
     * Fighting, and Ranching. Ceilinged dimensions and open-sky water are never
     * underground looking for sky; cliff overhangs with walkable open sky nearby
     * are not underground unless trapped in an open shaft.
     */
    public static boolean undergroundHere(WorldView world, BodyState body) {
        if (world.hasCeiling()) return false;
        if (body.inWater() && world.canSeeSky(body.x(), body.y() + 1, body.z())) return false;
        int localSurface = localSurfaceY(world, body.x(), body.z());
        if (surfaceHere(world, body, localSurface)) return false;
        if (inOpenShaft(world, body, localSurface)) return true;
        if (nearOpenSky(world, body)) return false;
        int wideSurface = wideSurfaceY(world, body.x(), body.z(), localSurface);
        return undergroundDepth(world, body, localSurface, wideSurface);
    }

    /** Overload using precomputed {@code localSurface} and {@code wideSurface} (e.g. tick-cached wide median). */
    public static boolean undergroundHere(WorldView world, BodyState body, int localSurface, int wideSurface) {
        if (world.hasCeiling()) return false;
        if (body.inWater() && world.canSeeSky(body.x(), body.y() + 1, body.z())) return false;
        if (surfaceHere(world, body, localSurface)) return false;
        if (inOpenShaft(world, body, localSurface)) return true;
        if (nearOpenSky(world, body)) return false;
        return undergroundDepth(world, body, localSurface, wideSurface);
    }

    private static boolean undergroundDepth(WorldView world, BodyState body, int localSurface, int wideSurface) {
        boolean enclosed = !world.isOpen(body.x(), body.y() + 2, body.z());
        return body.y() <= wideSurface - DEEP_CAVE_DEPTH
                || (enclosed && body.y() <= localSurface - ENCLOSED_CAVE_DEPTH);
    }

    private static boolean hasShaftTopOrRim(WorldView world, int nx, int nz, int surfaceY) {
        if (!world.isOpen(nx, surfaceY, nz) || !world.isOpen(nx, surfaceY + 1, nz)) return false;
        if (!world.isOpen(nx, surfaceY - 1, nz)) return true;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (dx == 0 && dz == 0) continue;
                int rx = nx + dx;
                int rz = nz + dz;
                if (!world.isLoaded(rx, rz)) continue;
                for (int ry = surfaceY - 1; ry <= surfaceY + 1; ry++) {
                    if (world.isOpen(rx, ry, rz)
                            && world.isOpen(rx, ry + 1, rz)
                            && !world.isOpen(rx, ry - 1, rz)
                            && isColumnSkyOpen(world, rx, ry, rz)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void recordOpenSkyColumn(WorldView world, int x, int y, int z, int baseY, Set<Col> cols) {
        if (!world.isOpen(x, y + 2, z)) return;
        int colTop = world.surfaceHeight(x, z);
        if (colTop <= Math.max(baseY, y) + 2) {
            cols.add(new Col(x, z));
        }
    }

    private static boolean isOpenSkyCell(WorldView world, int x, int y, int z, int baseY) {
        if (world.surfaceHeight(x, z) > Math.max(baseY, y) + 2) return false;
        int openNeighbors = 0;
        for (int[] d : CARDINAL) {
            int ax = x + d[0];
            int az = z + d[1];
            if ((world.isOpen(ax, y, az) && world.isOpen(ax, y + 1, az))
                    || (world.isOpen(ax, y + 1, az) && world.isOpen(ax, y + 2, az))) {
                openNeighbors++;
            }
        }
        return openNeighbors >= 3;
    }

    private record Cell(int x, int y, int z) {}

    private record Col(int x, int z) {}
}
