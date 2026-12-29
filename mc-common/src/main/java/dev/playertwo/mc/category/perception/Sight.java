package dev.playertwo.mc.category.perception;

import dev.playertwo.core.knowledge.SeenIndex;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.KnowledgeLoader;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Perception: Sight owner (docs/entitybody-topology-map.md): what the
 * companion sees right now — line-of-sight block and mob scanning, biome,
 * surface/enclosure checks, and nearby block lookup. Extracted from
 * EntityBody with identical semantics; EntityBody keeps delegating wrappers.
 */
public final class Sight {
    private final CompanionEntity me;
    private final SeenIndex seen;
    private final int scanRadius;
    private int wideCacheTick = Integer.MIN_VALUE;
    private BlockPos wideCachePos;
    private int wideCacheVal;

    public Sight(CompanionEntity me, SeenIndex seen, int scanRadius) {
        this.me = me;
        this.seen = seen;
        this.scanRadius = scanRadius;
    }

    private ServerLevel level() {
        return (ServerLevel) me.level();
    }

    private boolean open(BlockPos p) {
        return level().getBlockState(p).getCollisionShape(level(), p).isEmpty()
                && level().getFluidState(p).isEmpty();
    }

    public String biomeHere() {
        return level().getBiome(me.blockPosition()).unwrapKey()
                .map(k -> k.location().toString()).orElse("unknown");
    }

    public void scanSeen(Runnable refreshPoiFactors) {
        Map<String, Integer> counts = new HashMap<>();
        BlockPos c = me.blockPosition();
        int r = scanRadius; // same reach findBlock gathers from: planner must not call nearby ore/wheat unseen
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -r; x <= r; x++) for (int y = -r / 2; y <= r; y++) for (int z = -r; z <= r; z++) {
            BlockState s = level().getBlockState(m.set(c.getX() + x, c.getY() + y, c.getZ() + z));
            // No x-ray: only blocks with a clear line of sight count as seen. An exposed
            // cave ore behind stone is not knowledge a player would have.
            if (!s.isAir() && visible(m) && (!KnowledgeLoader.grows(s.getBlock()) || KnowledgeLoader.ripe(s)))
                counts.merge(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString(), 1, Integer::sum);
        }
        // One sensing rule: mobs count only with line of sight, same as blocks, across pasture range.
        for (LivingEntity e : level().getEntitiesOfClass(LivingEntity.class, me.getBoundingBox().inflate(Math.max(40, scanRadius * 2)))) {
            if (e != me && me.hasLineOfSight(e)) counts.merge(CompanionEntity.typeId(e), 1, Integer::sum);
        }
        seen.replace(counts);
        refreshPoiFactors.run();
        seen.setBlocked(KnowledgeLoader.blockedHere(level()));
    }

    public boolean exposed(BlockPos p) {
        for (Direction d : Direction.values()) if (!level().getBlockState(p.relative(d)).canOcclude()) return true;
        return false;
    }

    public boolean visible(BlockPos p) {
        if (!exposed(p)) return false;
        Vec3 eye = me.getEyePosition();
        if (eye.distanceToSqr(Vec3.atCenterOf(p)) < 2.0) return true;
        for (Direction d : Direction.values()) {
            if (level().getBlockState(p.relative(d)).canOcclude()) continue;
            Vec3 face = Vec3.atCenterOf(p).add(d.getStepX() * 0.45, d.getStepY() * 0.45, d.getStepZ() * 0.45);
            var hit = level().clip(new ClipContext(eye, face, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, me));
            if (hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(p)) return true;
        }
        return false;
    }

    public int surfaceAround() {
        int[] h = new int[8];
        int i = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0)
            h[i++] = level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, me.getBlockX() + dx, me.getBlockZ() + dz);
        Arrays.sort(h);
        return h[4];
    }

    /** Terrain height across a 33x33 grid around the companion; avoids cliff overhangs and tree trunks
     *  immediately adjacent to the body making surface terrain look deep underground. */
    public int wideSurfaceAround() {
        BlockPos p = me.blockPosition();
        if (me.tickCount == wideCacheTick && p.equals(wideCachePos)) return wideCacheVal;
        int[] hs = new int[81];
        int hi = 0;
        for (int dx = -16; dx <= 16; dx += 4) for (int dz = -16; dz <= 16; dz += 4) {
            int x = p.getX() + dx, z = p.getZ() + dz;
            if (!level().hasChunk(x >> 4, z >> 4)) continue;
            hs[hi++] = level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        }
        wideCacheTick = me.tickCount;
        wideCachePos = p.immutable();
        if (hi == 0) { wideCacheVal = surfaceAround(); return wideCacheVal; }
        Arrays.sort(hs, 0, hi);
        wideCacheVal = hs[hi / 2];
        return wideCacheVal;
    }

    public boolean belowWide(int depth) {
        return me.getBlockY() <= wideSurfaceAround() - depth;
    }

    public boolean belowColumn(int depth) {
        BlockPos p = me.blockPosition();
        return level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ()) >= p.getY() + depth;
    }

    /** True when a walkable open column within 6 blocks sees open sky (cliff ledge/overhang, not a shaft). */
    public boolean nearOpenSky() {
        BlockPos start = me.blockPosition();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> seenCells = new HashSet<>();
        Set<Long> openSkyCols = new HashSet<>();
        recordOpenSkyColumn(start, start.getY(), openSkyCols);
        queue.add(start);
        seenCells.add(start);
        while (!queue.isEmpty() && seenCells.size() < 256) {
            BlockPos cur = queue.poll();
            for (var d : Direction.Plane.HORIZONTAL) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos next = cur.relative(d).above(dy);
                    if (Math.abs(next.getX() - start.getX()) > 6 || Math.abs(next.getZ() - start.getZ()) > 6) continue;
                    if (!open(next) || !open(next.above())) continue;
                    if (dy == 1 && !open(cur.above(2))) continue;
                    if (dy == -1 && !open(next.above(2))) continue;
                    if (open(next.below()) && open(next.below(2))) continue;
                    if (seenCells.add(next)) queue.add(next);
                    if (isOpenSkyCell(next, start.getY())) return true;
                    recordOpenSkyColumn(next, start.getY(), openSkyCols);
                    if (openSkyCols.size() >= 5) return true;
                }
            }
        }
        return false;
    }

    private void recordOpenSkyColumn(BlockPos cell, int baseY, Set<Long> cols) {
        if (!open(cell.above(2))) return;
        int colTop = level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, cell.getX(), cell.getZ());
        if (colTop <= Math.max(baseY, cell.getY()) + 2) {
            cols.add(((long) cell.getX() << 32) | (cell.getZ() & 0xFFFFFFFFL));
        }
    }

    private boolean isOpenSkyCell(BlockPos cell, int baseY) {
        if (level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, cell.getX(), cell.getZ())
                > Math.max(baseY, cell.getY()) + 2) return false;
        int openNeighbors = 0;
        for (var n : Direction.Plane.HORIZONTAL) {
            BlockPos adj = cell.relative(n);
            if ((open(adj) && open(adj.above())) || (open(adj.above()) && open(adj.above(2)))) openNeighbors++;
        }
        return openNeighbors >= 3;
    }

    private int walledSides(BlockPos p) {
        int blocked = 0;
        for (var d : Direction.Plane.HORIZONTAL) {
            BlockPos s = p.relative(d);
            // A 1-block curb with open headroom is a normal step, not a shaft wall.
            if (!open(s.above()) || (!open(s) && !open(s.above(2)))) blocked++;
        }
        return blocked;
    }

    public boolean surfaceHere() {
        BlockPos p = me.blockPosition();
        if (me.isInWater() || enclosedHere()) return false;
        int colTop = level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ());
        if (!level().canSeeSky(p.above()) && colTop > p.getY() + 2) return false;
        if (!me.onGround() && open(p.below())) return false;
        int surface = surfaceAround();
        // Partial-height blocks (mud 0.875, soul sand, farmland) put blockPosition() one below surface while feet stay at surface.
        if (me.getY() + 0.35 >= surface) return true;
        // Walled in on 3+ sides well below surrounding ground (e.g. a 2x1 pit or dead-end trench):
        // the one open cell is the other half of the pit, not the surface, unless it opens onto wide sky.
        boolean deepWalled = p.getY() < surface - 2 && walledSides(p) >= 3;
        boolean hasOpenSide = false;
        for (var d : Direction.Plane.HORIZONTAL) {
            BlockPos side = p.relative(d);
            if (!open(side) || !open(side.above())) continue;
            hasOpenSide = true;
            if (deepWalled) {
                if (isOpenSkyCell(side, p.getY())) return true;
                continue;
            }
            int sideGround = level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    side.getX(), side.getZ());
            if (sideGround <= p.getY() + 2) return true;
        }
        return p.getY() >= surface - 2 && hasOpenSide;
    }

    public BlockPos nearestBlock(String id) {
        BlockPos c = me.blockPosition(), best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(c.offset(-scanRadius, -scanRadius / 2, -scanRadius),
                c.offset(scanRadius, scanRadius / 2, scanRadius))) {
            if (!level().hasChunkAt(q)) continue;
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString().equals(id)) continue;
            double d = q.distSqr(c);
            if (d < bestDist) { bestDist = d; best = q.immutable(); }
        }
        return best;
    }

    public boolean enclosedHere() {
        BlockPos above = me.blockPosition().above(2);
        return !level().getBlockState(above).getCollisionShape(level(), above).isEmpty();
    }

    public BlockPos nearbyBlock(BlockPos center, String id, int r) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(center.offset(-r, -2, -r), center.offset(r, 2, r))) {
            if (!level().hasChunkAt(q)) continue;
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString().equals(id)) continue;
            double d = q.distSqr(center);
            if (d < bestDist) { bestDist = d; best = q.immutable(); }
        }
        return best;
    }
}
