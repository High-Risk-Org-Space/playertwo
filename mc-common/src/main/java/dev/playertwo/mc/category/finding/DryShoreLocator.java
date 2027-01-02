package dev.playertwo.mc.category.finding;

import dev.playertwo.core.category.finding.DryShoreSearch;
import dev.playertwo.core.category.finding.DryShoreSearch.CandidateSelector;
import dev.playertwo.core.category.finding.DryShoreSearch.ShoreSupport;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Shared read-only locator for dry ground, inland shores, shallow seafloor
 * entries, and ceiling-safe walkable columns. Respects {@code hasCeiling()}
 * dimensions (never assumes {@link Heightmap.Types#MOTION_BLOCKING_NO_LEAVES}
 * works in the Nether, where it returns the bedrock roof).
 */
public final class DryShoreLocator {
    private static final int CEILING_MAX_DY = 24;
    private static final int CEILING_MAX_RING = 6;
    private static final Direction[] HORIZONTAL = Direction.Plane.HORIZONTAL.stream().toArray(Direction[]::new);

    private DryShoreLocator() {}

    public enum Kind {
        INLAND_SHORE,
        DRY_SHORE,
        LOCAL_DRY,
        CEILING_FLOOR,
        SURFACE_COLUMN,
        SEAFLOOR,
        UNLOADED_FALLBACK,
        NONE
    }

    /** Result of a locator scan, carrying a specific diagnostic reason when empty or snapped. */
    public record Result(BlockPos pos, Kind kind, String reason) {
        public boolean found() {
            return pos != null;
        }
    }

    /** True when {@code pos} has two open fluid-free cells above a solid, fluid-free floor. */
    public static boolean isDryStandable(ServerLevel level, BlockPos pos) {
        if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return false;
        BlockPos below = pos.below();
        BlockState floor = level.getBlockState(below);
        if (floor.getCollisionShape(level, below).isEmpty() || !level.getFluidState(below).isEmpty()) return false;
        return openDry(level, pos) && openDry(level, pos.above());
    }

    /** True when {@code pos} stands on dry ground with required cardinal support rather than a wet tip. */
    public static boolean isDryLanding(ServerLevel level, BlockPos pos, BlockPos target, int minDryNeighbors) {
        if (!isDryStandable(level, pos)) return false;
        if (target != null && pos.equals(target)) return true;
        return shoreSupport(level, pos).isDryLanding(minDryNeighbors);
    }

    /** Cardinal dry-floor support and wet-edge status around {@code pos}. */
    public static ShoreSupport shoreSupport(ServerLevel level, BlockPos pos) {
        boolean[] feetFluid = new boolean[HORIZONTAL.length];
        boolean[] belowSolid = new boolean[HORIZONTAL.length];
        boolean[] belowFluid = new boolean[HORIZONTAL.length];
        BlockPos below = pos.below();
        for (int i = 0; i < HORIZONTAL.length; i++) {
            Direction d = HORIZONTAL[i];
            BlockPos side = pos.relative(d);
            BlockPos sideBelow = below.relative(d);
            feetFluid[i] = !level.getFluidState(side).isEmpty();
            belowSolid[i] = !level.getBlockState(sideBelow).getCollisionShape(level, sideBelow).isEmpty();
            belowFluid[i] = !level.getFluidState(sideBelow).isEmpty();
        }
        return ShoreSupport.evaluate(feetFluid, belowSolid, belowFluid);
    }

    /**
     * Local 3D scan around {@code origin} for the closest dry standable cell,
     * optionally preferring inland footing and skipping blocked cells.
     */
    public static Result findLocalDry(
            ServerLevel level,
            BlockPos origin,
            int radiusXZ,
            int minDy,
            int maxDy,
            int minDryNeighbors,
            boolean preferInland,
            Predicate<BlockPos> blocked) {
        CandidateSelector<BlockPos> selector = new CandidateSelector<>(preferInland);
        int checked = 0;
        int skipped = 0;
        for (BlockPos p : BlockPos.betweenClosed(
                origin.offset(-radiusXZ, minDy, -radiusXZ),
                origin.offset(radiusXZ, maxDy, radiusXZ))) {
            if (!level.hasChunk(p.getX() >> 4, p.getZ() >> 4)) continue;
            checked++;
            if (!isDryStandable(level, p)) continue;
            if (blocked != null && blocked.test(p)) {
                skipped++;
                continue;
            }
            boolean inland = false;
            if (minDryNeighbors > 0 || preferInland) {
                ShoreSupport support = shoreSupport(level, p);
                if (support.dryNeighbors() < minDryNeighbors) continue;
                inland = support.isInland();
            }
            selector.offer(p.immutable(), p.distSqr(origin), inland);
        }
        BlockPos best = selector.best();
        if (best == null) {
            return new Result(null, Kind.NONE,
                    "no local dry spot within " + radiusXZ + "x[" + minDy + ".." + maxDy + "] of "
                            + origin.toShortString() + " (checked=" + checked + ", skipped=" + skipped + ")");
        }
        Kind kind = (preferInland && selector.hasInland()) ? Kind.INLAND_SHORE : Kind.LOCAL_DRY;
        return new Result(best, kind, kind == Kind.INLAND_SHORE ? "local inland ground" : "local dry spot");
    }

    /**
     * Surface dry-ground / inland-shore scan up to {@code maxRadius} (loaded chunks only).
     * In {@code hasCeiling()} dimensions (e.g. Nether), scans dry floor columns near
     * {@code origin.getY()} instead of calling {@code MOTION_BLOCKING_NO_LEAVES}.
     */
    public static Result findDryShore(
            ServerLevel level,
            BlockPos origin,
            int maxRadius,
            int innerRadius,
            int minY,
            int maxY,
            int minDryNeighbors,
            boolean preferInland,
            double minDistSqFromOrigin,
            Predicate<BlockPos> blocked) {
        if (level.dimensionType().hasCeiling()) {
            return findCeilingedDryFloor(level, origin, Math.min(maxRadius, 32), minY, maxY,
                    minDryNeighbors, preferInland, minDistSqFromOrigin, blocked);
        }
        CandidateSelector<BlockPos> selector = new CandidateSelector<>(preferInland);
        int[] counts = new int[2]; // [0]=loadedColumns, [1]=skipped
        DryShoreSearch.forEachSurfaceOffset(maxRadius, innerRadius, 2, 4, (dx, dz) -> {
            int x = origin.getX() + dx;
            int z = origin.getZ() + dz;
            if (!level.hasChunk(x >> 4, z >> 4)) return;
            counts[0]++;
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            if (y < minY || y > maxY) return;
            BlockPos cand = new BlockPos(x, y, z);
            double dSq = origin.distSqr(cand);
            if (dSq < minDistSqFromOrigin) return;
            if (!isDryStandable(level, cand)) return;
            if (blocked != null && blocked.test(cand)) {
                counts[1]++;
                return;
            }
            ShoreSupport support = shoreSupport(level, cand);
            if (support.dryNeighbors() < minDryNeighbors) return;
            selector.offer(cand, dSq, support.isInland());
        });
        BlockPos best = selector.best();
        if (best == null) {
            return new Result(null, Kind.NONE,
                    "no dry shore within r=" + maxRadius + " y=[" + minY + ".." + maxY + "] of "
                            + origin.toShortString() + " (loadedCols=" + counts[0] + ", skipped=" + counts[1] + ")");
        }
        Kind kind = (preferInland && selector.hasInland()) ? Kind.INLAND_SHORE : Kind.DRY_SHORE;
        return new Result(best, kind, kind == Kind.INLAND_SHORE ? "inland shore" : "dry shore edge");
    }

    /**
     * Resolve an {@code (x, z)} target to a walkable column, respecting {@code hasCeiling()}
     * dimensions and optionally snapping over-water surface legs to nearby dry shore.
     */
    public static Result resolveColumn(
            ServerLevel level,
            int x,
            int z,
            int fallbackY,
            int drySnapRadius,
            boolean requireDryFloor,
            Predicate<BlockPos> blocked) {
        if (!level.hasChunk(x >> 4, z >> 4)) {
            return new Result(new BlockPos(x, fallbackY, z), Kind.UNLOADED_FALLBACK,
                    "unloaded chunk (" + (x >> 4) + "," + (z >> 4) + ")");
        }
        if (level.dimensionType().hasCeiling()) {
            BlockPos floor = findCeilingFloorNearColumn(level, x, z, fallbackY, CEILING_MAX_DY, CEILING_MAX_RING);
            if (floor != null) {
                return new Result(floor, Kind.CEILING_FLOOR, "ceilinged dry floor near y=" + fallbackY);
            }
            return new Result(new BlockPos(x, fallbackY, z), Kind.UNLOADED_FALLBACK,
                    "no dry floor column near (" + x + "," + z + ") y=" + fallbackY);
        }
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        if (!level.dimensionType().hasSkyLight() && y <= level.getMinBuildHeight()) {
            return new Result(new BlockPos(x, fallbackY, z), Kind.UNLOADED_FALLBACK,
                    "void column at (" + x + "," + z + ")");
        }
        BlockPos surface = new BlockPos(x, y, z);
        if (requireDryFloor && drySnapRadius > 0
                && (!level.getFluidState(surface.below()).isEmpty() || !level.getFluidState(surface).isEmpty())) {
            Result shore = findDryShore(level, surface, drySnapRadius, drySnapRadius,
                    level.getMinBuildHeight() + 1, level.getMaxBuildHeight() - 2,
                    2, true, 0, blocked);
            if (shore.found()) {
                return new Result(shore.pos(), shore.kind(), "snapped over-water leg to " + shore.reason());
            }
        }
        return new Result(surface, Kind.SURFACE_COLUMN, "surface heightmap");
    }

    /** Surface heightmap Y when open-sky and loaded, else {@code fallbackY} (never y=128 in ceilinged dims). */
    public static int surfaceOrFloorY(ServerLevel level, int x, int z, int fallbackY) {
        if (!level.hasChunk(x >> 4, z >> 4) || level.dimensionType().hasCeiling()) return fallbackY;
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    /**
     * Highest solid motion-blocking column within {@code radius} (loaded chunks only).
     * Returns {@code null} in {@code hasCeiling()} dimensions where heightmap top is the bedrock roof.
     */
    public static BlockPos highestSurfaceColumn(ServerLevel level, BlockPos origin, int radius) {
        if (level.dimensionType().hasCeiling()) return null;
        int best = Integer.MIN_VALUE;
        BlockPos at = null;
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dz = -radius; dz <= radius; dz += 2) {
                int x = origin.getX() + dx;
                int z = origin.getZ() + dz;
                if (!level.hasChunk(x >> 4, z >> 4)) continue;
                int h = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                if (h > best) {
                    best = h;
                    at = new BlockPos(x, h, z);
                }
            }
        }
        return at;
    }

    /**
     * True when stepping down one stair cell from {@code p} in direction {@code (dx, dz)} keeps fluids
     * (including water/lava behind horizontal neighbors or above contiguous falling blocks) out of the shaft.
     */
    public static boolean isSafeDryStairStep(ServerLevel level, BlockPos p, int dx, int dz) {
        BlockPos feet = p.offset(dx, -1, dz);
        if (!level.hasChunk(feet.getX() >> 4, feet.getZ() >> 4)) return false;
        BlockPos head = feet.above();
        BlockPos above = head.above();
        if (!level.getFluidState(feet.below()).isEmpty()) return false;
        for (BlockPos cell : List.of(feet, head, above)) {
            if (!level.getFluidState(cell).isEmpty()) return false;
            for (Direction d : HORIZONTAL) {
                BlockPos nb = cell.relative(d);
                if (!level.hasChunk(nb.getX() >> 4, nb.getZ() >> 4) || !level.getFluidState(nb).isEmpty()) {
                    return false;
                }
            }
        }
        BlockPos cur = above.above();
        for (int i = 0; i < 12 && level.getBlockState(cur).getBlock() instanceof FallingBlock; i++) {
            for (Direction d : HORIZONTAL) {
                BlockPos nb = cur.relative(d);
                if (!level.hasChunk(nb.getX() >> 4, nb.getZ() >> 4) || !level.getFluidState(nb).isEmpty()) {
                    return false;
                }
            }
            cur = cur.above();
        }
        if (level.getBlockState(cur).getBlock() instanceof FallingBlock) return false;
        return level.getFluidState(cur).isEmpty();
    }

    /**
     * Locate a shallow, solid, non-falling seafloor entry column in an open-sky ocean
     * when no dry shore is reachable.
     */
    public static Result findSeafloorSite(
            ServerLevel level,
            BlockPos origin,
            int radius,
            int minY,
            int maxY,
            Predicate<BlockPos> blocked) {
        if (level.dimensionType().hasCeiling()) {
            return new Result(null, Kind.NONE, "seafloor scan skipped in ceilinged dimension");
        }
        BlockPos best = null;
        int bestY = Integer.MIN_VALUE;
        double bestDistSq = Double.MAX_VALUE;
        int loadedCols = 0;
        int skipped = 0;
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dz = -radius; dz <= radius; dz += 2) {
                int bx = origin.getX() + dx;
                int bz = origin.getZ() + dz;
                if (!level.hasChunk(bx >> 4, bz >> 4)) continue;
                loadedCols++;
                int sy = level.getHeight(Heightmap.Types.OCEAN_FLOOR, bx, bz);
                if (sy < minY || sy >= maxY || sy < bestY) continue;
                BlockPos entry = new BlockPos(bx, sy, bz);
                if (!isValidSeafloorColumn(level, entry)) continue;
                if (blocked != null && blocked.test(entry)) {
                    skipped++;
                    continue;
                }
                double dSq = origin.distSqr(entry);
                if (sy > bestY || (sy == bestY && dSq < bestDistSq)) {
                    bestY = sy;
                    bestDistSq = dSq;
                    best = entry;
                }
            }
        }
        if (best == null) {
            return new Result(null, Kind.NONE,
                    "no shallow non-falling seafloor within r=" + radius + " y=[" + minY + ".." + maxY
                            + ") of " + origin.toShortString() + " (loadedCols=" + loadedCols + ", skipped=" + skipped + ")");
        }
        return new Result(best, Kind.SEAFLOOR, "shallow seafloor at y=" + best.getY());
    }

    private static boolean isValidSeafloorColumn(ServerLevel level, BlockPos entry) {
        BlockPos top = entry.below(1);
        if (level.getBlockState(top).getBlock() instanceof FallingBlock) return false;
        for (int dy = 1; dy <= 5; dy++) {
            BlockPos c = entry.below(dy);
            if (!isSolidNonFluid(level, c) || level.getBlockState(c).getDestroySpeed(level, c) < 0) {
                return false;
            }
        }
        if (!isSolidNonFluid(level, entry.below(6))) return false;
        boolean hasRoofSupport = false;
        for (Direction d : HORIZONTAL) {
            BlockPos nb = top.relative(d);
            if (level.hasChunk(nb.getX() >> 4, nb.getZ() >> 4)
                    && !level.getBlockState(nb).getCollisionShape(level, nb).isEmpty()) {
                hasRoofSupport = true;
                break;
            }
        }
        if (!hasRoofSupport) return false;
        for (int dy = 2; dy <= 5; dy++) {
            BlockPos row = entry.below(dy);
            for (Direction d : HORIZONTAL) {
                if (!isSolidNonFluid(level, row.relative(d))) return false;
            }
        }
        BlockPos shaftFloor = entry.below(5);
        for (Direction d : HORIZONTAL) {
            if (isSafeDryStairStep(level, shaftFloor, d.getStepX(), d.getStepZ())) return true;
        }
        return false;
    }

    private static boolean isSolidNonFluid(ServerLevel level, BlockPos pos) {
        if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return false;
        return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && level.getFluidState(pos).isEmpty();
    }

    private static Result findCeilingedDryFloor(
            ServerLevel level,
            BlockPos origin,
            int radius,
            int minY,
            int maxY,
            int minDryNeighbors,
            boolean preferInland,
            double minDistSqFromOrigin,
            Predicate<BlockPos> blocked) {
        int lo = Math.max(minY, level.getMinBuildHeight() + 2);
        int hi = Math.min(maxY, level.getMaxBuildHeight() - 3);
        int baseY = clamp(origin.getY(), lo, hi);
        CandidateSelector<BlockPos> selector = new CandidateSelector<>(preferInland);
        int[] offsets = DryShoreSearch.verticalSearchOffsets(CEILING_MAX_DY);
        int checked = 0;
        int skipped = 0;
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dz = -radius; dz <= radius; dz += 2) {
                int x = origin.getX() + dx;
                int z = origin.getZ() + dz;
                if (!level.hasChunk(x >> 4, z >> 4)) continue;
                checked++;
                BlockPos cand = scanCeilingColumn(level, x, baseY, z, lo, hi, offsets);
                if (cand == null) continue;
                double dSq = origin.distSqr(cand);
                if (dSq < minDistSqFromOrigin) continue;
                if (blocked != null && blocked.test(cand)) {
                    skipped++;
                    continue;
                }
                ShoreSupport support = shoreSupport(level, cand);
                if (support.dryNeighbors() < minDryNeighbors) continue;
                selector.offer(cand, dSq, support.isInland());
            }
        }
        BlockPos best = selector.best();
        if (best == null) {
            return new Result(null, Kind.NONE,
                    "no dry floor in ceilinged dim within r=" + radius + " of " + origin.toShortString()
                            + " (checked=" + checked + ", skipped=" + skipped + ")");
        }
        return new Result(best, Kind.CEILING_FLOOR, "ceilinged dry floor");
    }

    private static BlockPos findCeilingFloorNearColumn(
            ServerLevel level, int x, int z, int fallbackY, int maxDy, int maxRing) {
        int minY = level.getMinBuildHeight() + 2;
        int maxY = level.getMaxBuildHeight() - 3;
        int baseY = clamp(fallbackY, minY, maxY);
        int[] offsets = DryShoreSearch.verticalSearchOffsets(maxDy);
        BlockPos found = scanCeilingColumn(level, x, baseY, z, minY, maxY, offsets);
        if (found != null) return found;
        for (int[] off : DryShoreSearch.radialOffsets(maxRing, 2)) {
            int cx = x + off[0];
            int cz = z + off[1];
            if (!level.hasChunk(cx >> 4, cz >> 4)) continue;
            found = scanCeilingColumn(level, cx, baseY, cz, minY, maxY, offsets);
            if (found != null) return found;
        }
        return null;
    }

    private static BlockPos scanCeilingColumn(
            ServerLevel level, int x, int baseY, int z, int minY, int maxY, int[] offsets) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dy : offsets) {
            int y = baseY + dy;
            if (y < minY || y > maxY) continue;
            m.set(x, y, z);
            if (isDryStandable(level, m)
                    && level.getBlockState(m.above(2)).getDestroySpeed(level, m.above(2)) >= 0) {
                return m.immutable();
            }
        }
        return null;
    }

    private static boolean openDry(ServerLevel level, BlockPos p) {
        return level.getBlockState(p).getCollisionShape(level, p).isEmpty()
                && level.getFluidState(p).isEmpty();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
