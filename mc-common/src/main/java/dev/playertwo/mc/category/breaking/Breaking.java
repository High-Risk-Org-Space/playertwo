package dev.playertwo.mc.category.breaking;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.mc.Compat;
import dev.playertwo.mc.CompanionEntity;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Breaking owner (docs/entitybody-topology-map.md): mining and digging — gather
 * mining ({@code mineStep}, obsidian {@code castStep}), single-cell breaking
 * ({@code mineCell}, destroy progress, per-cell mining progress), staircase and
 * tunnel digging ({@code digCells}, falling-column checks), flattening, fluid
 * safety checks and sampled dig yield. Extracted from EntityBody with identical
 * semantics; EntityBody keeps delegating wrappers. Body state and helpers that
 * other owners still share are reached through {@link BreakingHost}.
 */
public final class Breaking {
    /** Result of one {@link #digCells} step. Was a private enum nested in EntityBody. */
    public enum Dig { DONE, WORKING, BLOCKED }

    private static final double REACH_SQ = 3.6 * 3.6;
    private static final int FLATTEN_HEIGHT = 32;

    private final CompanionEntity me;
    private final BreakingHost host;

    // Flatten state: only Breaking reads or writes it.
    private BlockPos flattenAt, flattenTarget;
    private int flattenSkipped;
    private int castDryTicks;
    private BlockPos castDryTarget;
    private int castDryScanTick;
    private BlockPos castPourPos;
    private int castPourTick;
    private boolean castPourReclaim;
    private BlockPos castLavaPos;
    private double castLavaBestDist = Double.MAX_VALUE;
    private int castLavaStallTicks;
    private BlockPos castWaterPos;
    private double castWaterBestDist = Double.MAX_VALUE;
    private int castWaterStallTicks;
    private BlockPos castTunnelStepPos;
    private int castTunnelSteps;
    private int castTunnelTurns;
    private int castTunnelWedges;
    private int castTunnelLegLimit = 32;
    private BlockPos castTunnelStallPos;
    private int castTunnelStallTicks;
    /** Sampled expected drop count per (block, tool, enchantments): loot derivation, cached. */
    private final Map<String, Double> digYieldCache = new HashMap<>();

    public Breaking(CompanionEntity me, BreakingHost host) {
        this.me = me;
        this.host = host;
    }

    private ServerLevel level() {
        return host.level();
    }

    /** Zero the live mining progress, recording who did it and how much was lost. Per-cell
     *  progress is kept, so returning to the cell resumes instead of starting over. */
    public void resetMining(String caller, String reason) {
        if (host.mining() > 0) {
            host.event("mining", caller, "reset", host.miningAt(), host.mining(), 0, reason);
            if (host.miningAt() != null) host.cellProgress().put(host.miningAt(), host.mining()); // resume this cell later
        }
        host.mining(0);
    }

    /** Switch the cell being mined: save the old cell's progress, restore the new cell's. */
    public void switchMiningCell(String caller, BlockPos cell) {
        if (cell.equals(host.miningAt())) return;
        if (host.miningAt() != null && host.mining() > 0) host.cellProgress().put(host.miningAt(), host.mining());
        float restored = host.cellProgress().getOrDefault(cell, 0f);
        host.event("mining", caller, "target-switch", cell, host.mining(), restored,
                "from " + (host.miningAt() == null ? "none" : host.miningAt().toShortString()));
        host.mining(restored);
        host.miningAt(cell.immutable());
    }

    public String digging(BlockPos p) { return p == null ? "" : ", digging " + host.blockName(p) + " at " + p.toShortString(); }

    /** Known water edge near a leg target (loaded chunks only), or null. */
    public BlockPos waterEdgeNear(BlockPos near, int radius) {
        BlockPos best = null; double bestD = Double.MAX_VALUE;
        for (int x = -radius; x <= radius; x += 4) for (int z = -radius; z <= radius; z += 4) {
            int wx = near.getX() + x, wz = near.getZ() + z;
            if (!host.level().hasChunk(wx >> 4, wz >> 4)) continue;
            int y = host.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz);
            BlockPos cell = new BlockPos(wx, y - 1, wz);
            if (!host.level().getFluidState(cell).is(net.minecraft.tags.FluidTags.WATER)) continue;
            double d = near.distSqr(cell);
            if (d < bestD) { bestD = d; best = cell.above(); }
        }
        return best;
    }

    /**
     * Cast source (obsidian): seen block is mined by mineStep; unseen, make it.
     * Fill a water bucket at seen water, find lava (seen, or branch-dig to the
     * lava level), pour water onto a lava source, mine the cast obsidian.
     * No bucket and no lava/water route fails with that reason instead of
     * "couldn't find or reach" with no route (nether, run 51483212093).
     */
    private void clearSearchLegAndApproach(String reason) {
        if (host.searchLegTarget() != null && host.searchLegTarget().equals(host.approachTarget())) {
            host.clearApproach(reason);
        }
        host.clearSearchLeg();
    }

    private boolean wetCoast(BlockPos p) {
        if (!host.solid(p.below()) || !host.level().getFluidState(p.below()).isEmpty()) return true;
        for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            if (!host.level().getFluidState(p.relative(dir)).isEmpty()
                    || !host.level().getFluidState(p.below().relative(dir)).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public Status castStep(Source src) {
        return castStep(src, true);
    }

    private void resetCastRemembered() {
        castPourPos = null;
        castPourTick = 0;
        castPourReclaim = false;
        castLavaPos = null;
        castLavaBestDist = Double.MAX_VALUE;
        castLavaStallTicks = 0;
        castWaterPos = null;
        castWaterBestDist = Double.MAX_VALUE;
        castWaterStallTicks = 0;
    }

    private Status castStep(Source src, boolean scan) {
        if (!src.id().equals(host.prospectId())) {
            host.prospectId(src.id());
            host.prospectCursor(null);
            clearCastTunnel(true);
            resetCastRemembered();
        }
        BlockPos lava = (!scan && host.prospectActive()) ? null
                : findFluidSource(net.minecraft.world.level.block.Blocks.LAVA,
                        host.findBlock(net.minecraft.world.level.block.Blocks.LAVA));
        if (lava == null && castLavaPos != null && host.level().hasChunkAt(castLavaPos)
                && !host.isSkipped(castLavaPos)
                && host.level().getFluidState(castLavaPos).is(net.minecraft.tags.FluidTags.LAVA)
                && host.level().getFluidState(castLavaPos).isSource()
                && ((host.mayChange(castLavaPos.above()) && host.level().getBlockState(castLavaPos.above()).canBeReplaced())
                        || canOpenLavaCap(castLavaPos.above()))) {
            lava = castLavaPos;
        }
        if (lava != null && !lava.equals(castLavaPos)) {
            castLavaPos = lava.immutable();
            castLavaBestDist = Double.MAX_VALUE;
            castLavaStallTicks = 0;
        }
        if (host.count("minecraft:water_bucket") > 0 && lava != null) {
            host.prospectActive(false);
            clearSearchLegAndApproach("lava source in sight");
            clearCastDryApproach("lava source in sight");
            clearCastTunnel(true);
            double reachDist = me.getEyePosition().distanceToSqr(Vec3.atCenterOf(lava));
            if (reachDist > REACH_SQ) {
                double d = me.blockPosition().distSqr(lava);
                if (d < castLavaBestDist - 2.0) { castLavaBestDist = d; castLavaStallTicks = 0; }
                else if (++castLavaStallTicks > 400) {
                    host.skipBlock(lava, "lava source unreachable");
                    if (lava.equals(castLavaPos)) castLavaPos = null;
                    castLavaBestDist = Double.MAX_VALUE;
                    castLavaStallTicks = 0;
                    return Status.RUNNING;
                }
                host.travelNav(lava.above(2));
                return Status.RUNNING;
            }
            castLavaBestDist = Double.MAX_VALUE;
            castLavaStallTicks = 0;
            BlockPos pour = lava.above();
            if (host.mayChange(pour) && host.level().getBlockState(pour).canBeReplaced()) {
                host.level().setBlock(pour, net.minecraft.world.level.block.Blocks.WATER.defaultBlockState(), 3);
                castPourPos = pour.immutable();
                castPourTick = me.tickCount;
                castPourReclaim = false;
                // removeItems already yields the empty bucket crafting remainder for water_bucket.
                host.removeItems("minecraft:water_bucket", 1);
                host.event("gather", "castStep", "pour", lava, "water on lava source, casting " + src.id());
                host.scanCooldown(0);
            } else if (canOpenLavaCap(pour)) {
                if (mineCell(pour)) host.scanCooldown(0);
            } else {
                host.skipBlock(lava, "cannot pour water above lava");
                if (lava.equals(castLavaPos)) castLavaPos = null;
            }
            return Status.RUNNING;
        }
        if (host.count("minecraft:water_bucket") == 0) {
            host.prospectActive(false);
            clearCastDryApproach("refilling water bucket");
            clearCastTunnel(false);
            if (host.count("minecraft:bucket") == 0) {
                host.endJob(); host.fail("I need a bucket to cast " + src.id() + " from lava and water");
                return Status.FAILED;
            }
            if (castPourPos != null) {
                boolean pourValid = host.level().hasChunkAt(castPourPos)
                        && !host.isSkipped(castPourPos)
                        && host.level().getFluidState(castPourPos).is(net.minecraft.tags.FluidTags.WATER)
                        && host.level().getFluidState(castPourPos).isSource();
                if (pourValid) {
                    // Let scheduled fluid ticks finish converting lava below, and let mineStep
                    // harvest cast obsidian under water protection before reclaiming.
                    if (me.tickCount - castPourTick < 10) {
                        host.holdPosition();
                        return Status.RUNNING;
                    }
                    if (scan) castPourReclaim = true;
                    if (!castPourReclaim) return Status.RUNNING;
                    double d = me.getEyePosition().distanceToSqr(Vec3.atCenterOf(castPourPos));
                    if (d <= REACH_SQ) {
                        if (host.mayChange(castPourPos)) {
                            host.level().setBlock(castPourPos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                        }
                        host.removeItems("minecraft:bucket", 1);
                        host.giveItem("minecraft:water_bucket", 1);
                        host.event("gather", "castStep", "reclaim", castPourPos, "reclaimed poured water bucket for casting");
                        castPourPos = null;
                        castPourReclaim = false;
                        castWaterBestDist = Double.MAX_VALUE;
                        castWaterStallTicks = 0;
                        host.scanCooldown(0);
                        return Status.RUNNING;
                    }
                    if (d < castWaterBestDist - 2.0) { castWaterBestDist = d; castWaterStallTicks = 0; }
                    else if (++castWaterStallTicks > 200) {
                        host.skipBlock(castPourPos, "cast pour water unreachable");
                        castPourPos = null;
                        castPourReclaim = false;
                        castWaterBestDist = Double.MAX_VALUE;
                        castWaterStallTicks = 0;
                    } else {
                        clearSearchLegAndApproach("reclaiming cast water");
                        host.lastProspectTick(me.tickCount);
                        host.travelNav(castPourPos.above(1));
                        return Status.RUNNING;
                    }
                } else {
                    castPourPos = null;
                    castPourReclaim = false;
                    castWaterBestDist = Double.MAX_VALUE;
                    castWaterStallTicks = 0;
                }
            }
            BlockPos water = findFluidSource(net.minecraft.world.level.block.Blocks.WATER,
                    host.findBlock(net.minecraft.world.level.block.Blocks.WATER));
            if (water != null) {
                castWaterPos = water.immutable();
                castWaterBestDist = Double.MAX_VALUE;
                castWaterStallTicks = 0;
                clearSearchLegAndApproach("water source in sight");
                if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(water)) > REACH_SQ) {
                    host.travelNav(water.above(1));
                    return Status.RUNNING;
                }
                host.removeItems("minecraft:bucket", 1);
                host.giveItem("minecraft:water_bucket", 1);
                host.event("gather", "castStep", "fill", water, "filled water bucket for casting");
                host.scanCooldown(0);
                return Status.RUNNING;
            }
            if (castWaterPos != null) {
                if (!host.level().hasChunkAt(castWaterPos) || host.isSkipped(castWaterPos)
                        || !host.level().getFluidState(castWaterPos).is(net.minecraft.tags.FluidTags.WATER)
                        || !host.level().getFluidState(castWaterPos).isSource()) {
                    castWaterPos = null;
                } else {
                    double d = me.getEyePosition().distanceToSqr(Vec3.atCenterOf(castWaterPos));
                    if (d <= REACH_SQ) {
                        host.removeItems("minecraft:bucket", 1);
                        host.giveItem("minecraft:water_bucket", 1);
                        host.event("gather", "castStep", "fill", castWaterPos, "filled water bucket at remembered source");
                        castWaterBestDist = Double.MAX_VALUE;
                        castWaterStallTicks = 0;
                        host.scanCooldown(0);
                        return Status.RUNNING;
                    }
                    if (d < castWaterBestDist - 4.0) { castWaterBestDist = d; castWaterStallTicks = 0; host.noteProgress(); }
                    else if (++castWaterStallTicks > 400) {
                        host.skipBlock(castWaterPos, "remembered water unreachable");
                        castWaterPos = null;
                        castWaterBestDist = Double.MAX_VALUE;
                        castWaterStallTicks = 0;
                    } else {
                        clearSearchLegAndApproach("returning to remembered water");
                        host.lastProspectTick(me.tickCount);
                        host.travelNav(castWaterPos.above(1));
                        return Status.RUNNING;
                    }
                }
            }
            return host.searchStep(src, false);
        }
        // Water carried, no immediate lava in sight: return to a previously discovered lava pool
        // before excavating a brand-new tunnel elsewhere (e.g. after leaving briefly to refill).
        if (castLavaPos != null) {
            if (!host.level().hasChunkAt(castLavaPos) || host.isSkipped(castLavaPos)) {
                castLavaPos = null;
                castLavaBestDist = Double.MAX_VALUE;
                castLavaStallTicks = 0;
            } else {
                double d = me.blockPosition().distSqr(castLavaPos);
                if (d <= 14.0 * 14.0) {
                    BlockPos visibleLava = host.findBlock(net.minecraft.world.level.block.Blocks.LAVA);
                    BlockPos nearLava = findFluidSource(net.minecraft.world.level.block.Blocks.LAVA,
                            visibleLava != null ? visibleLava : castLavaPos);
                    if (nearLava != null) {
                        castLavaPos = nearLava.immutable();
                        castLavaBestDist = Double.MAX_VALUE;
                        castLavaStallTicks = 0;
                        host.scanCooldown(0);
                        return Status.RUNNING;
                    }
                    // Pool was fully consumed or covered within scan range; resume local tunneling.
                    castLavaPos = null;
                    castLavaBestDist = Double.MAX_VALUE;
                    castLavaStallTicks = 0;
                } else {
                    if (d < castLavaBestDist - 4.0) { castLavaBestDist = d; castLavaStallTicks = 0; host.noteProgress(); }
                    else if (++castLavaStallTicks > 400) {
                        host.skipBlock(castLavaPos, "remembered lava pool unreachable");
                        castLavaPos = null;
                        castLavaBestDist = Double.MAX_VALUE;
                        castLavaStallTicks = 0;
                    } else {
                        host.prospectActive(false);
                        clearSearchLegAndApproach("returning to cast lava pool");
                        host.lastProspectTick(me.tickCount);
                        host.travelNav(castLavaPos.above(2));
                        return Status.RUNNING;
                    }
                }
            }
        }
        // Water carried, no lava in sight: get onto dry land before digging down to the lava level and branching.
        if (host.prospectCursor() != null && host.prospectCursor().distSqr(me.blockPosition()) > 24 * 24) {
            host.prospectCursor(null);
        }
        host.prospectActive(true);
        host.lastProspectTick(me.tickCount);
        BlockPos p = me.blockPosition();
        boolean nearSurface = host.level().canSeeSky(p);
        if (me.isInWater() || (castDryTarget != null && !host.isDryLanding(p, castDryTarget)) || (nearSurface && wetCoast(p))) {
            if (!nearSurface && castDryTarget != null && castDryTarget.getY() >= host.level().getSeaLevel() - 6) {
                clearCastDryApproach("already underground; ignoring surface dry target");
                castDryScanTick = 0;
            }
            if (castDryTarget != null && !host.isValidDryTarget(castDryTarget)) {
                castDryTarget = null;
                castDryScanTick = 0;
            }
            if (castDryTarget == null && (castDryScanTick == 0 || me.tickCount - castDryScanTick >= 20)) {
                castDryScanTick = me.tickCount;
                castDryTarget = nearSurface
                        ? host.findDrySpot(true)
                        : host.findDrySpot(false);
                if (!nearSurface && castDryTarget != null && castDryTarget.getY() >= host.level().getSeaLevel() - 6) {
                    castDryTarget = null;
                }
            }
            int maxDryTicks = nearSurface ? 2400 : 200;
            if (castDryTarget != null && ++castDryTicks <= maxDryTicks) {
                clearSearchLegAndApproach("cast dry relocation");
                if (castDryTarget.equals(host.approachTarget())) host.noteProgress();
                host.travelNav(castDryTarget);
                return Status.RUNNING;
            }
            if (castDryTarget != null && !castDryTarget.equals(p)) {
                host.skipBlock(castDryTarget, "cast dry spot unreachable");
            }
            // Near surface with no reachable inland spot yet: swim/search on surface instead of stairDown into water.
            if (nearSurface && (me.isInWater() || !host.solid(p.below()) || !host.level().getFluidState(p.below()).isEmpty() || wetCoast(p))) {
                clearCastDryApproach("casting relocation on surface");
                castDryScanTick = me.tickCount;
                return host.searchStep(src, false);
            }
            // Flooded deep cave aquifer with no reachable dry ledge: escape/relocate instead of stairing into water.
            if (!nearSurface && me.isInWater() && !host.solid(p.below())
                    && !host.level().getFluidState(p.below()).isEmpty()
                    && (!host.solid(p.below(2)) || host.prospectBlocked() >= 4)) {
                clearCastDryApproach("cast in flooded cave");
                castDryScanTick = me.tickCount;
                return host.searchStep(src, false);
            }
            // Shallow cave water with solid floor below: continue stairDown/lavaTunnelStep directly.
            clearCastDryApproach("dry relocation ended");
            if (!nearSurface && me.isInWater()) castDryScanTick = me.tickCount + 200;
        } else if (castDryTarget != null) {
            if (castDryTarget.equals(host.approachTarget())) {
                host.completeApproach();
            }
            castDryTicks = 0;
            castDryTarget = null;
            castDryScanTick = 0;
        } else {
            castDryTicks = 0;
        }
        clearSearchLegAndApproach("casting descent");
        int minY = host.level().getMinBuildHeight();
        int lavaY = minY < 0 ? minY + 10 : minY + 11;
        if (p.getY() > lavaY + 1 || (p.getY() == lavaY + 1 && host.prospectBlocked() < 4)) {
            clearCastTunnel(false); host.stairDown(p); return Status.RUNNING;
        }
        if (p.getY() < lavaY - 1) { clearCastTunnel(false); host.stairUp(p); return Status.RUNNING; }
        return lavaTunnelStep(p);
    }

    private void clearCastTunnel(boolean resetProgress) {
        castTunnelStepPos = null;
        castTunnelStallPos = null;
        castTunnelStallTicks = 0;
        if (resetProgress) {
            castTunnelSteps = 0;
            castTunnelTurns = 0;
            castTunnelWedges = 0;
            castTunnelLegLimit = 32;
        }
    }

    private boolean lavaOnlyBelow(BlockPos cell) {
        if (!host.level().getFluidState(cell).isEmpty()) return false;
        if (!host.level().getFluidState(cell.below()).is(net.minecraft.tags.FluidTags.LAVA)) return false;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
            if (d != net.minecraft.core.Direction.DOWN
                    && host.level().getFluidState(cell.relative(d)).is(net.minecraft.tags.FluidTags.LAVA)) {
                return false;
            }
        }
        return true;
    }

    private boolean canOpenLavaCap(BlockPos cap) {
        if (!host.level().hasChunkAt(cap) || !host.mayChange(cap)) return false;
        if (me.blockPosition().equals(cap.above())) return false;
        BlockState capState = host.level().getBlockState(cap);
        if (capState.isAir() || capState.getDestroySpeed(host.level(), cap) < 0) return false;
        if (!lavaOnlyBelow(cap) || lavaUnsafe(cap.above())) return false;
        BlockState roof = host.level().getBlockState(cap.above());
        return roof.getFluidState().isEmpty()
                && !(roof.getBlock() instanceof net.minecraft.world.level.block.FallingBlock);
    }

    private BlockPos nearLava(BlockPos cell) {
        BlockPos[] checks = {
                cell, cell.below(), cell.above(),
                cell.north(), cell.south(), cell.east(), cell.west(),
                cell.above().north(), cell.above().south(), cell.above().east(), cell.above().west()
        };
        BlockPos flowing = null;
        for (BlockPos q : checks) {
            var fs = host.level().getFluidState(q);
            if (!fs.is(net.minecraft.tags.FluidTags.LAVA)) continue;
            if (fs.isSource()) return q;
            if (flowing == null) flowing = q;
        }
        return flowing;
    }

    private BlockPos findHorizontalLava(BlockPos cell) {
        BlockPos flowing = null;
        for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos adj = cell.relative(dir);
            var fs = host.level().getFluidState(adj);
            if (!fs.is(net.minecraft.tags.FluidTags.LAVA)) continue;
            if (fs.isSource()) return adj;
            if (flowing == null) flowing = adj;
        }
        return flowing;
    }

    private Status lavaTunnelStep(BlockPos p) {
        if (castTunnelStepPos != null && p.equals(castTunnelStepPos)) {
            castTunnelStepPos = null;
            castTunnelStallPos = null;
            castTunnelStallTicks = 0;
            castTunnelWedges = 0;
            host.incProspectAdvances();
            host.torchIfDark(p);
            if (++castTunnelSteps >= castTunnelLegLimit) {
                castTunnelSteps = 0;
                castTunnelTurns++;
                castTunnelLegLimit = Math.min(128, 32 + 24 * (castTunnelTurns / 2));
                host.pdir(host.pdir().getClockWise());
            }
        }
        net.minecraft.core.Direction d = host.pdir();
        BlockPos f = p.relative(d);
        if (host.level().getBlockState(f).isAir() && host.level().getBlockState(f.above()).isAir()
                && host.level().canSeeSky(f)) {
            clearCastTunnel(false);
            castTunnelSteps = 0;
            me.getNavigation().stop();
            host.pdir(d.getClockWise());
            host.prospectBlocked(host.prospectBlocked() + 1);
            return Status.RUNNING;
        }
        Dig r = digCells(java.util.List.of(f, f.above()), f);
        if (r == Dig.DONE) {
            castTunnelStepPos = f.immutable();
            me.getMoveControl().setWantedPosition(f.getX() + 0.5, f.getY(), f.getZ() + 0.5, 1.2);
            if (!p.equals(castTunnelStallPos)) {
                castTunnelStallPos = p.immutable();
                castTunnelStallTicks = 0;
            } else if (++castTunnelStallTicks >= 60) {
                clearCastTunnel(false);
                castTunnelSteps = 0;
                host.pdir(d.getClockWise());
                host.prospectBlocked(host.prospectBlocked() + 1);
            }
            return Status.RUNNING;
        }
        if (r == Dig.BLOCKED) {
            // If lava triggered the block, inspect connected lava immediately before turning
            // clockwise behind a solid wall where Sight.visible() loses the exposed pool.
            if ((lavaUnsafe(f) || lavaUnsafe(f.above())) && host.count("minecraft:water_bucket") > 0) {
                BlockPos lavaNear = nearLava(f);
                if (lavaNear == null) lavaNear = nearLava(f.above());
                if (lavaNear != null) {
                    BlockPos found = findFluidSource(net.minecraft.world.level.block.Blocks.LAVA, lavaNear);
                    if (found != null) {
                        castLavaPos = found.immutable();
                        castLavaBestDist = Double.MAX_VALUE;
                        castLavaStallTicks = 0;
                        host.prospectActive(false);
                        clearSearchLegAndApproach("lava source in tunnel");
                        clearCastDryApproach("lava source in tunnel");
                        clearCastTunnel(true);
                        host.scanCooldown(0);
                        host.event("gather", "castStep", "tunnel-lava", found, "exposed lava source on blocked tunnel step");
                        return Status.RUNNING;
                    }
                }
            }
            // Lava at f.below() or behind f stops digCells before exposing it: clear f.above()
            // first, and if lava is safely only underneath f, uncover f too so sight exposes it.
            BlockPos peek = f.above();
            if (lavaUnsafe(f) && !lavaUnsafe(peek) && !lavaUnsafe(peek.above())
                    && !host.level().getBlockState(peek).isAir()
                    && host.level().getFluidState(peek).isEmpty()) {
                if (mineCell(peek)) host.scanCooldown(0);
                return Status.RUNNING;
            }
            if (host.level().getBlockState(peek).isAir() && lavaOnlyBelow(f)
                    && !host.level().getBlockState(f).isAir()) {
                if (mineCell(f)) host.scanCooldown(0);
                return Status.RUNNING;
            }
            if (host.level().getBlockState(peek).isAir()) {
                for (BlockPos probe : new BlockPos[]{f, peek}) {
                    BlockPos adjLava = findHorizontalLava(probe);
                    if (adjLava != null) {
                        BlockPos hood = adjLava.above();
                        if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(hood)) <= REACH_SQ
                                && canOpenLavaCap(hood)) {
                            if (mineCell(hood)) host.scanCooldown(0);
                            return Status.RUNNING;
                        }
                    }
                }
            }
            if (lavaUnsafe(f) || lavaUnsafe(peek)) host.scanCooldown(0);
            clearCastTunnel(false);
            castTunnelSteps = 0;
            host.pdir(d.getClockWise());
            host.prospectBlocked(host.prospectBlocked() + 1);
            if (host.prospectBlocked() >= 8) {
                host.prospectBlocked(0);
                resetMining("castStep", "tunnel blocked");
                if (++castTunnelWedges >= 8) {
                    host.endJob();
                    host.fail("I couldn't find reachable lava at the casting level");
                    return Status.FAILED;
                }
                host.pdir(d.getOpposite());
            }
        }
        return Status.RUNNING;
    }

    private BlockPos findFluidSource(net.minecraft.world.level.block.Block fluid, BlockPos near) {
        if (near == null) return null;
        boolean needPourHeadroom = fluid == net.minecraft.world.level.block.Blocks.LAVA;
        if (host.level().getFluidState(near).isSource() && !host.isSkipped(near)
                && (!needPourHeadroom || (host.mayChange(near.above()) && host.level().getBlockState(near.above()).canBeReplaced()) || canOpenLavaCap(near.above()))) {
            return near;
        }
        BlockPos bestOpen = null;
        double bestOpenDist = Double.MAX_VALUE;
        BlockPos bestCap = null;
        double bestCapDist = Double.MAX_VALUE;
        for (int dx = -12; dx <= 12; dx++) {
            for (int dz = -12; dz <= 12; dz++) {
                for (int dy = -4; dy <= 4; dy++) {
                    BlockPos cand = near.offset(dx, dy, dz);
                    if (!host.level().hasChunkAt(cand)) continue;
                    if (!host.level().getBlockState(cand).is(fluid)) continue;
                    if (!host.level().getFluidState(cand).isSource()) continue;
                    if (host.isSkipped(cand)) continue;
                    double d = me.blockPosition().distSqr(cand);
                    boolean openAbove = !needPourHeadroom
                            || (host.mayChange(cand.above()) && host.level().getBlockState(cand.above()).canBeReplaced());
                    if (openAbove) {
                        if (d < bestOpenDist) {
                            bestOpenDist = d;
                            bestOpen = cand;
                        }
                    } else if (Math.abs(dx) <= 6 && Math.abs(dz) <= 6 && Math.abs(dy) <= 2
                            && canOpenLavaCap(cand.above()) && d < bestCapDist) {
                        bestCapDist = d;
                        bestCap = cand;
                    }
                }
            }
        }
        if (bestOpen != null || bestCap != null) return bestOpen != null ? bestOpen : bestCap;
        // Fallback for flowing lavafalls/streams whose source lies beyond +-12/+-4 (e.g. >4y up a cavern):
        // follow connected fluid blocks up to 96 cells so only the actual pool/stream is traced.
        if (!needPourHeadroom) return null;
        java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
        Set<BlockPos> visited = new HashSet<>();
        BlockPos start = near.immutable();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty() && visited.size() < 96) {
            BlockPos cur = queue.poll();
            for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
                BlockPos next = cur.relative(dir);
                if (!visited.add(next) || !host.level().hasChunkAt(next)) continue;
                var fs = host.level().getFluidState(next);
                if (!fs.is(net.minecraft.tags.FluidTags.LAVA)) continue;
                if (fs.isSource() && !host.isSkipped(next)) {
                    boolean openAbove = host.mayChange(next.above())
                            && host.level().getBlockState(next.above()).canBeReplaced();
                    if (openAbove) return next;
                    if (bestCap == null && canOpenLavaCap(next.above())) bestCap = next;
                }
                queue.add(next);
            }
        }
        return bestCap;
    }

    private void clearCastDryApproach(String reason) {
        if (castDryTarget != null && castDryTarget.equals(host.approachTarget())) {
            host.clearApproach(reason);
        }
        castDryTicks = 0;
        castDryTarget = null;
        castDryScanTick = 0;
    }

    public Status mineStep(Source src) {
        // Prospectable ore with no pickaxe at all (all broken mid-plan,
        // segment 51401104787 hand-mining scaffold to cap): fail the step
        // so the brain replans with a pickaxe crafted first. Hand-wandering
        // after ore that needs a pickaxe to drop is never progress.
        if (src.prospectable() && host.inventory().keySet().stream().noneMatch(id -> id.endsWith("_pickaxe"))) {
            host.event("gather", "mineStep", "no-pickaxe", null, src.id());
            host.endJob(); host.fail("I need a pickaxe to mine " + src.id()); return Status.FAILED;
        }
        Block block = BuiltInRegistries.BLOCK.get(Compat.id(src.id()));
        if (host.restocking() && host.restock()) { host.noProgress(0); return Status.RUNNING; }
        if (host.tearingScaffold()) {
            if (!host.scaffold().isEmpty() && !host.escaping() && host.tearDownScaffold() == Status.RUNNING) { host.noProgress(0); return Status.RUNNING; }
            host.tearingScaffold(false);
        }
        // Climb back down from a previous step's pillar before scanning or digging for something else.
        // Prospecting bridge landings are infrastructure, not a pillar to reclaim: tearing
        // one down between plan steps made stair-up place->mine->place the same step block
        // forever at 21,6,3 (diamond run 50695057722, event ring bridge-landing/mining loop).
        if (!host.scaffold().isEmpty() && !Objects.equals(host.jobKey(), host.scaffoldJob()) && host.tree().isEmpty() && !host.escaping()
                && !host.prospectActive() && me.tickCount - host.lastProspectTick() >= 400 && host.tearDownScaffold() == Status.RUNNING) return Status.RUNNING;
        if (host.detour() != null && host.level().getBlockState(host.detour()).isAir()) { host.detour(null); resetMining("mineStep", "detour already air"); }
        if (host.target() != null && !host.level().getBlockState(host.target()).is(block) && !host.wanted().contains(host.level().getBlockState(host.target()).getBlock()) && !host.target().equals(host.chopping())) { host.target(null); host.detour(null); resetMining("mineStep", "target no longer wanted block"); }
        if (host.target() == null) {
            if (src.search() == Source.Search.CAST && castPourPos != null
                    && host.count("minecraft:water_bucket") == 0 && me.tickCount - castPourTick < 10) {
                host.holdPosition();
                return Status.RUNNING;
            }
            if (host.scanCooldown(host.scanCooldown() - 1) > 0) {
                if (host.prospectActive() && host.prospecting(src.id()) && host.prospect(block, src.id(), src.prospectable())) return Status.RUNNING;
                // Active search leg is ticked every tick between scans:
                // steering only on scan ticks took 2340t for 38 blocks
                // (arena 51514579994 ring0 bearing225 at cap).
                else if (host.searchLegTarget() != null) return host.searchStep(src, false);
                // Active drop/approach route must also be ticked every tick between scans:
                // running followApproach only when scanCooldown hits 0 gave 1 tick of
                // movement per 20 ticks, timing out pillar jumps and firing the 100-tick
                // step-blocked detector on flat air (Wave 3 run 51865214227 s9/s11).
                else if (host.approachTarget() != null && host.approachingDrop() && host.approachDrops()) return Status.RUNNING;
                else if (src.search() == Source.Search.CAST) return castStep(src, false);
                return Status.RUNNING; } // keep digging/searching between looks around
            host.scanCooldown(20);
            host.skipUntil().values().removeIf(t -> t < me.tickCount);
            Set<Block> any = new HashSet<>(host.wanted()); any.add(block);
            if (src.prospectable()) {
                // Check exposed wall/floor ore before chasing stray rock drops even after
                // the first ore block clears prospectActive: otherwise cobblestone dropped
                // while branch-mining starves findBlock/floorOre right over an exposed vein
                // (run 51936007561 & 51946183097 shoreline 2068,-48,4).
                host.target(host.findBlock(any));
                if (host.target() == null) host.target(floorOre(any));
            }
            if (host.target() == null && !(src.search() == Source.Search.CAST && (me.isInWater() || castDryTarget != null))
                    && host.approachDrops()) return Status.RUNNING; // collect what we just broke before digging more
            if (host.target() == null) {
                host.target(host.findBlock(any));
                // Branch tunnels at y=-47 walk on the diamond/iron band at y=-48.
                // The floor ore is exposed upward, but it was never acquired
                // (flooded diamond: standing on deepslate_diamond_ore, target=none).
                if (host.target() == null && src.prospectable()) host.target(floorOre(any));
            }
            if (host.target() != null) {
                castPourReclaim = false;
                host.event("gather", "mineStep", "target-acquired", host.target(),
                        src.id() + " job=" + host.jobKey() + " anchor=" + (host.jobAnchor() == null ? "none" : host.jobAnchor().toShortString()));
            }
            if (host.target() == null && host.within() != null) { host.endJob(); return Status.FAILED; }
            host.bestDist(Double.MAX_VALUE); host.noProgress(0);
            if (host.target() == null) {
                if (block.defaultBlockState().is(BlockTags.LOGS) && host.waitingForTree(block)) { host.jobTicks(0); return Status.RUNNING; }
                // Never reclaim prospecting infrastructure mid-prospect: this teardown mined
                // the bridge landing digCells had just placed, so prospecting placed it
                // again, forever, at -236,-25,-192 (diamond gear run 50737615481).
                if (!host.scaffold().isEmpty() && !Objects.equals(host.jobKey(), host.scaffoldJob()) && !host.prospectActive() && me.tickCount - host.lastProspectTick() >= 400
                        && host.tearDownScaffold() == Status.RUNNING) { host.scanCooldown(0); return Status.RUNNING; } // same-job approach scaffold: tearing it down placed/mined same cell x81 (shelter run 50984218193)
                // No x-ray surface search: hidden ore is never targeted or searched
                // for by position. Prospecting digs to the ore's worldgen level and
                // branch-mines; only ore exposed in tunnel walls is then gathered.
                if (host.prospect(block, src.id(), src.prospectable())) return Status.RUNNING; // nothing in sight: dig where it's found, the way a player would
                host.prospectActive(false);
                // Cast sources (obsidian) are made, not just found: lava + water.
                if (src.search() == Source.Search.CAST) return castStep(src);
                // Surface/waterside sources are searched on the surface: underground
                // with none in sight means escape first, one classification.
                // Sugar cane wandered underground x7748 (enchant, run 51483212093).
                boolean surfaceSearch = src.search() == Source.Search.SURFACE || src.search() == Source.Search.WATERSIDE;
                if (surfaceSearch && !host.surfaceHere() && !host.escaping() && !me.isInWater() && host.startEscape("gather")) return Status.RUNNING;
                // Surface resource, none in sight, below ground (or shut in), and the escape
                // that would get us to it is cooling down after wedging near here: fail now
                // with that reason. Falling through to wander looped in place underground
                // for the whole foundation cap (seed 1 run 50752369662: idle log stock,
                // 19 oak logs carried, stuck 86, escaping=false). Failing lets the brain
                // exclude the source and rest the idle chore instead. The reason avoids
                // "can't get out from underground", which the brain retries in place.
                boolean surfaceResource = surfaceSearch;
                if (surfaceResource && !host.level().dimensionType().hasCeiling() && (host.below(6) || host.enclosedHere()) && !host.escaping() && !me.isInWater() && host.escapeCoolingDown()) {
                    String why = "my last way out wedged near here and there is no " + src.id() + " in reach down here";
                    host.event("gather", "mineStep", "blocked-cooldown", null, why + " at " + me.blockPosition().toShortString());
                    host.endJob(); host.fail(why); return Status.FAILED;
                }
                if (src.search() == Source.Search.SEEN) {
                    String why = "no " + src.id() + " in sight and it has no search route here";
                    host.event("gather", "mineStep", "seen-only-unseen", me.blockPosition(), why);
                    host.endJob(); host.fail(why); return Status.FAILED;
                }
                host.dbg("no reachable " + src.id() + " in sight; searching ring/bearing");
                return host.searchStep(src, false);
            }
            host.prospectActive(false);
            host.treeWaitStartTick(-1);
            host.aimAtTrunk();
            host.dbg("target " + src.id() + " at " + host.target().toShortString());
        }
        BlockPos work = host.detour() != null ? host.detour() : host.target();
        Vec3 center = Vec3.atCenterOf(work);
        me.getLookControl().setLookAt(center.x, center.y, center.z);
        double dist = me.getEyePosition().distanceToSqr(center);
        if (dist > REACH_SQ) {
            if (dist < host.bestDist() - 0.25) { host.bestDist(dist); host.noProgress(0); } else host.noProgress(host.noProgress() + 1);
            // Nothing is unreachable in Minecraft: the goal cell goes to the one
            // navigation component, which walks, digs a staircase or tunnel,
            // bridges, pillars or swims as the route prices it, and escalates
            // itself when walking stops closing. Callers do not steer, watch
            // stall timers, or hand-escalate vanilla movement to digging.
            host.gotoWithinReach(work);
            if (host.noProgress() > 900) host.giveUp("not closing on target, noProgress=" + host.noProgress());
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        if (host.detour() == null) {
            BlockPos blocker = host.obstruction(host.target());
            if (blocker != null) { host.dbg("clearing " + BuiltInRegistries.BLOCK.getKey(host.level().getBlockState(blocker).getBlock()) + " at " + blocker.toShortString() + " in front of " + host.target().toShortString()); host.detour(blocker); resetMining("mineStep", "clearing obstruction"); work = blocker; } // cut through the leaves instead of reaching through them
        }
        BlockState state = host.level().getBlockState(work);
        ServerPlayer fake = host.fakePlayer();
        ItemStack tool = host.equipBestTool(state);
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setOnGround(true); // otherwise the fake player mines at a fifth of normal speed
        fake.setItemInHand(InteractionHand.MAIN_HAND, tool);
        if (host.detour() != null) {
            boolean unbreakable = state.getDestroySpeed(host.level(), work) < 0;
            boolean wrongTool = state.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state);
            double perTick = unbreakable ? 0 : destroyProgress(state, fake, work, tool) * host.miningSpeed();
            if (unbreakable || wrongTool || perTick < 0.01) {
                BlockPos alt = host.unobstructedStandSpot(host.target());
                if (alt != null) {
                    host.detour(null);
                    resetMining("mineStep", "routing to unobstructed side of target");
                    host.travelNav(alt);
                    return Status.RUNNING;
                }
                if (unbreakable) { host.giveUp("detour unbreakable: " + host.blockName(work)); return Status.RUNNING; }
                if (wrongTool) {
                    host.giveUp("detour requires tool for " + host.blockName(work) + " (have " + (tool.isEmpty() ? "hand" : host.idOf(tool)) + ")");
                    return Status.RUNNING;
                }
            }
        }
        // Without the right tool a block that needs one yields nothing; fail fast so the planner re-plans with a tool.
        if (host.detour() == null && state.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state)) { host.endJob(); host.fail("I don't have the right tool for " + src.id()); return Status.FAILED; }
        // The whole tree is known either way; it only comes down at once through a tree mod or when that's switched on.
        boolean inTree = host.detour() == null && host.tree().contains(work);
        boolean byMod = inTree && host.treeModActs(tool);
        boolean felling = byMod || inTree && host.instantFelling();
        // Tree Harvester only fells for someone crouching; the pose is what counts as crouching, not just the key.
        // (a vein mining mod may be set to want it too; with the default setting it makes no difference)
        host.crouch(fake, byMod && host.modLoaded("treeharvester") && !host.modLoaded("fallingtree") || host.isOre(state) && host.modLoaded("veinminer"));
        // Instant felling costs what cutting the logs one by one would have. A tree mod sets its own price.
        switchMiningCell("mineStep", work);
        float miningBefore = host.mining();
        host.mining((float) (host.mining() + (destroyProgress(state, fake, work, tool) * host.miningSpeed() / (felling && !byMod ? host.tree().size() : 1))));
        host.event("mining", "mineStep", "progress", work, miningBefore, host.mining(),
                host.blockName(work) + " tool=" + (tool.isEmpty() ? "hand" : host.idOf(tool)) + " detour=" + (host.detour() != null));
        me.swing(InteractionHand.MAIN_HAND);
        host.level().destroyBlockProgress(me.getId(), work, Math.min(9, (int) (host.mining() * 10)));
        host.tidyTicks(0);
        if (host.mining() >= 1f) {
            host.level().destroyBlockProgress(me.getId(), work, -1);
            var box = felling ? host.treeBox() : new net.minecraft.world.phys.AABB(work);
            fake.gameMode.destroyBlock(work);
            host.crouch(fake, false);
            // Some tree mods take several chops, leaving a part-chopped block behind until the tree goes.
            if (felling && host.modLoaded("treechop") && !host.level().getBlockState(work).isAir()) {
                host.chopping(work); resetMining("mineStep", "tree mod part-chopped");
                host.absorbFresh(box.inflate(4.0));
                return Status.RUNNING;
            }
            host.chopping(null);
            if (felling) host.fell(fake, work, byMod);
            host.absorbFresh(box.inflate(4.0));
            host.absorbXp(box.inflate(4.0), "mining");
            host.gain("break", 1);
            if (state.is(BlockTags.LOGS)) host.lastLog(work);
            if (host.isOre(state)) {
                host.lastOre(work); host.veinAnchor(work); host.veinBlock(state.getBlock()); host.tidyTicks(0);
                // A vein mining mod breaks the rest a moment later: stay for what drops.
                if (host.modLoaded("veinminer")) { host.veinModAt(work); host.veinModUntil(me.tickCount + 15); }
            }
            if (host.detour() == null && host.isBulk(state)) host.lastBulk(work);
            if (tool.isEmpty()) host.cleanEmpty();
            if (host.detour() != null) host.detour(null); else { if (work.equals(host.approachTarget())) host.completeApproach(); host.target(null); host.scanCooldown(0); }
            resetMining("mineStep", "block broken");
            host.cellProgress().remove(work);
        }
        return Status.RUNNING;
    }

    public boolean unsafe(BlockPos cell) {
        // Lava in or beside the cell would flow into the dig; water beside it only makes it wet.
        // Treating neighbouring water as fatal blocked the escape staircase in all four
        // directions beside an aquifer, spinning direction every tick for a whole milestone
        // cap (segments run 50596626235, base kit torch at 57,49,-2).
        if (!host.level().getFluidState(cell).isEmpty()) return true;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values())
            if (host.level().getFluidState(cell.relative(d)).is(net.minecraft.tags.FluidTags.LAVA)) return true;
        return false;
    }

    /** Destroy progress, guarded: some mods' break-speed handlers assume a real client connection
     *  and NPE on a fake player (Tree Harvester via Collective). Fall back to the vanilla formula. */
    public float destroyProgress(BlockState state, ServerPlayer fake, BlockPos pos, ItemStack tool) {
        try {
            return state.getDestroyProgress(fake, host.level(), pos);
        } catch (RuntimeException e) {
            float hardness = state.getDestroySpeed(host.level(), pos);
            return hardness < 0 ? 0 : tool.getDestroySpeed(state) / hardness / (tool.isCorrectToolForDrops(state) ? 30f : 100f);
        }
    }

    /** Break one adjacent block with the best tool; false while it's still in progress. */
    public boolean mineCell(BlockPos cell) {
        // Suffocating: the reflex digs the head/buried cell this tick; any other
        // mining same tick switches the shared progress cell and neither dig
        // completes while the column refills (inWall deaths, run 51208549097).
        if (me.tickCount == host.suffocationTick() && !cell.equals(me.blockPosition().above())
                && !cell.equals(me.blockPosition())) return false;
        BlockState st = host.level().getBlockState(cell);
        if (st.isAir() || !st.getFluidState().isEmpty()) return true;
        Vec3 c = Vec3.atCenterOf(cell);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        ServerPlayer fake = host.fakePlayer();
        ItemStack tool = host.equipBestTool(st);
        fake.setPos(me.getX(), me.getY(), me.getZ()); fake.setOnGround(true);
        fake.setItemInHand(InteractionHand.MAIN_HAND, tool);
        switchMiningCell("mineCell", cell);
        float miningBefore = host.mining();
        host.mining((float) (host.mining() + (destroyProgress(st, fake, cell, tool) * host.miningSpeed())));
        host.event("mining", "mineCell", "progress", cell, miningBefore, host.mining(),
                host.blockName(cell) + " tool=" + (tool.isEmpty() ? "hand" : host.idOf(tool)) + " escaping=" + host.escaping());
        me.swing(InteractionHand.MAIN_HAND);
        host.level().destroyBlockProgress(me.getId(), cell, Math.min(9, (int) (host.mining() * 10)));
        if (host.mining() < 1f) return false;
        host.level().destroyBlockProgress(me.getId(), cell, -1);
        String toolId = tool.isEmpty() ? "" : host.idOf(tool);
        fake.gameMode.destroyBlock(cell);
        host.absorbFresh(new net.minecraft.world.phys.AABB(cell).inflate(3.0));
        host.absorbXp(new net.minecraft.world.phys.AABB(cell).inflate(3.0), "mining");
        if (tool.isEmpty()) {
            if (!toolId.isEmpty()) {
                host.toolBreakTotal(host.toolBreakTotal() + 1); host.dbg("tool broke: " + toolId + " mining " + cell.toShortString());
                host.event("tool", "mineCell", "broke", cell, toolId + " while mining " + host.blockName(cell));
            }
            host.cleanEmpty();
        }
        host.event("mining", "mineCell", "broken", cell, host.mining(), 0, host.blockName(cell));
        host.approachBestTick(me.tickCount); // a broken block is progress, even holding position clearing a column
        resetMining("mineCell", "block broken");
        host.cellProgress().remove(cell);
        return true;
    }

    /** Lava in or beside the cell: the one fluid a dig must not open into. Water only makes it wet. */
    public boolean lavaUnsafe(BlockPos cell) {
        if (host.level().getFluidState(cell).is(net.minecraft.tags.FluidTags.LAVA)) return true;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values())
            if (host.level().getFluidState(cell.relative(d)).is(net.minecraft.tags.FluidTags.LAVA)) return true;
        return false;
    }

    public Dig digCells(java.util.List<BlockPos> cells, BlockPos dest) {
        host.digBlockedOverhead(false);
        // Gravel or sand already on our head: dig it out before anything else, or it suffocates.
        BlockPos head = me.blockPosition().above();
        if (host.level().getBlockState(head).getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
            mineCell(head);
            return Dig.WORKING;
        }
        BlockPos feet = me.blockPosition();
        // Support-before-dig: clear a falling column over the destination from
        // beside the step BEFORE removing the cells that support it. Clearing
        // after mining let the column fall into the head cell and refill it
        // (segments run 51208549097 inWall deaths digging sand head cell).
        if (clearFalling(dest)) { host.holdPosition(); return Dig.WORKING; }
        for (BlockPos cell : cells) {
            BlockState st = host.level().getBlockState(cell);
            if (st.isAir() || !st.getFluidState().isEmpty() && !st.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) continue;
            // Our own scaffold below our feet is a bridge landing / floor we placed to
            // stand on, not rock to clear. Stair-down lists the landing cell a.below(),
            // so it mined the bridge digCells had just placed, the landing lost its
            // floor again, and the bridge was re-placed and re-mined until the body
            // dropped into the cave (shoreline iron branch mine, sweep 51787646076).
            if (cell.getY() < feet.getY() && host.scaffold().contains(cell)) continue;
            // A bridge landing placed as the floor of the next step can sit at
            // feet level (stair-up landing a = dest.below()). Mining it drops
            // the landing and the same cell is placed again (empty branch mine
            // place/mine loop at 9265,-57,2).
            if (dest != null && cell.equals(dest.below()) && host.scaffold().contains(cell)) continue;
            if (lavaUnsafe(cell) || st.getDestroySpeed(host.level(), cell) < 0) {
                // Lava beside the cell over our own head blocks the escape staircase in
                // every direction (that headroom cell is in every direction's cell list),
                // so rotating never helps: flag it like falling/fluid overhead so the
                // staircase tunnels sideways out from under the pocket instead
                // (bow milestone run 50930961983, lava beside -326,-39,61, 1560s cap).
                if (lavaUnsafe(cell) && cell.getX() == feet.getX() && cell.getZ() == feet.getZ()
                        && cell.getY() > feet.getY()) host.digBlockedOverhead(true);
                host.blockedEvent(cell, lavaUnsafe(cell) ? "lava beside cell" : "unbreakable"); return Dig.BLOCKED;
            }
            // Never dig straight down through our own floor, and never mine the cell over
            // our own head when falling blocks or fluid sit on top of it: removing it
            // drops/pours them onto us (gravel suffocation, iron segment 50611815808).
            // Blocked turns the staircase instead of digging through.
            if (cell.equals(feet.below())) { host.blockedEvent(cell, "own floor: never dig straight down"); return Dig.BLOCKED; }
            if (cell.getX() == feet.getX() && cell.getZ() == feet.getZ() && cell.getY() > feet.getY()) {
                BlockState above = host.level().getBlockState(cell.above());
                if (above.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                        || !above.getFluidState().isEmpty()) { host.digBlockedOverhead(true); host.blockedEvent(cell, "falling/fluid over head cell"); return Dig.BLOCKED; }
            }
            if (!mineCell(cell)) return Dig.WORKING;
        }
        if (lavaUnsafe(dest)) { host.blockedEvent(dest, "lava beside destination"); return Dig.BLOCKED; }
        // Check below before stepping in: a staircase/tunnel step whose landing floor is
        // fluid, or open air with no floor within a safe drop, is a cave/lava edge, not a
        // step. Turn instead of walking off it. (Swimming steps are exempt: dest fluid
        // was already refused for lava, and water steps are swum, not fallen into.)
        if (!me.isInWater() && host.level().getFluidState(dest).isEmpty()) {
            if (!host.level().getFluidState(dest.below()).isEmpty()) {
                // Water under the landing: bridge it with carried scaffold instead of
                // blocking every heading and relocating in place (iron run 50992049651,
                // stair blocked fluid under landing x394 at 115,64,-12). Lava stays blocked.
                String id = host.scaffoldItem();
                if (!host.level().getFluidState(dest.below()).is(net.minecraft.tags.FluidTags.LAVA)
                        && id != null && host.mayChange(dest.below())
                        && !me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(dest.below()))) {
                    host.event("nav", "digCells", "bridge-fluid", dest.below(), "fluid under landing, placing " + id);
                    if (host.placeScaffold(dest.below(), id)) return Dig.WORKING;
                }
                host.blockedEvent(dest, "fluid under landing"); return Dig.BLOCKED;
            }
            if (!host.solid(dest.below())) {
                // A cave opening under the landing: bridge it with a carried block, the way a
                // player would, instead of blocking in every direction forever. The bridge
                // IS the floor, so it must not first require a floor within a safe drop:
                // on a one-block pillar over a cave every direction blocked on "no floor
                // within safe drop" and prospecting relocated in place forever
                // (diamond gear run 50688639553, pos -136,52,-166).
                String id = host.scaffoldItem();
                if (id != null && host.level().getBlockState(dest.below()).canBeReplaced() && host.mayChange(dest.below())) {
                    host.event("nav", "digCells", "bridge-landing", dest.below(), "cave drop under landing, placing " + id);
                    if (me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(dest.below()))) {
                        // Body overlaps the landing cell (standing off-centre on a stair):
                        // step back to our own cell centre, then place next tick. Blocking
                        // here wedged every heading at once (iron prospecting run 50783676694).
                        Vec3 c = Vec3.atBottomCenterOf(me.blockPosition());
                        me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 1.0);
                        return Dig.WORKING;
                    }
                    if (!host.placeScaffold(dest.below(), id)) { host.blockedEvent(dest, "bridge landing placement refused"); return Dig.BLOCKED; }
                } else {
                    // No scaffold carried: a floor 2..4 below the landing is a safe
                    // 1..3-block drop onto it, not a wedge. Refusing it stranded the
                    // companion on the arena stone pile stairing up to an ore level
                    // above the flat surface, blocked in all headings with no scaffold
                    // to bridge (issue #68 iron/diamond outcomes). Deeper than that
                    // still turns instead of walking off a cave edge.
                    int drop = 0;
                    for (int dy = 2; dy <= 4; dy++) if (host.solid(dest.below(dy))) { drop = dy - 1; break; }
                    if (drop == 0) { host.blockedEvent(dest, "no floor within safe drop, no scaffold to bridge"); return Dig.BLOCKED; }
                    dest = dest.below(drop);
                }
            }
        }
        if (clearFalling(dest)) return Dig.WORKING;
        Vec3 c = Vec3.atBottomCenterOf(dest);
        if (me.position().distanceToSqr(c) < 0.6) return Dig.DONE;
        if (c.y > me.getY() + 0.5 && me.onGround()) me.getJumpControl().jump(); // a staircase step is a hop, not a walk
        if (me.isInWater()) me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 1.0); // swim the step; ground navigation won't
        else if (me.getNavigation().isDone() && !me.getNavigation().moveTo(c.x, c.y, c.z, 1.0)) me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 1.0);
        return Dig.WORKING;
    }

    /** True while a falling column still stands over {@code dest} under no solid roof. */
    public boolean fallingColumnAbove(BlockPos dest) {
        for (int dy = 0; dy <= 12; dy++) {
            BlockState st = host.level().getBlockState(dest.above(dy));
            if (st.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) return true;
            if (!st.getCollisionShape(host.level(), dest.above(dy)).isEmpty()) return false;
        }
        return false;
    }

    public boolean clearFalling(BlockPos dest) {
        // Exhaust the whole falling column over the destination from beside the
        // step, lowest first, before stepping in: checking only dest..dest+3 let
        // the rest of the column fall later into feet/head, and the body rode
        // the fallen pile up suffocating (arena run 51220445850 health 20->14,
        // pos climbed tunnel y-49 to y-45). A solid non-falling roof supports
        // whatever is above it, so the scan stops there.
        for (int dy = 0; dy <= 12; dy++) {
            BlockPos cell = dest.above(dy);
            BlockState st = host.level().getBlockState(cell);
            if (st.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
                if (dy > 2) host.event("escape", "clearFalling", "dig-overhead", cell,
                        "falling column over step, digging it from beside");
                mineCell(cell);
                return true;
            }
            if (!st.getCollisionShape(host.level(), cell).isEmpty()) return false; // solid roof
        }
        return false;
    }

    /**
     * The lowest falling block in the column over {@code from} that would drop into it once
     * the cell under it is cleared, or null if a solid roof supports whatever is up there.
     * Pillaring up a shaft into a gravel pocket otherwise jumps the head into the gravel as
     * it falls and suffocates there (iron segment run 50604823642: escape pillar to y=44,
     * died inWall with gravel overhead, health already 2 from an earlier pocket).
     */
    public BlockPos fallingAbove(BlockPos from) {
        for (int dy = 0; dy <= 10; dy++) {
            BlockPos cell = from.above(dy);
            BlockState s = host.level().getBlockState(cell);
            if (s.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) return cell;
            if (!s.getCollisionShape(host.level(), cell).isEmpty()) return null; // solid roof: dig it normally
        }
        return null;
    }

    public void flattenAt(BlockPos mark) { flattenAt = mark; flattenTarget = null; flattenSkipped = 0; host.bestDist(Double.MAX_VALUE); }

    public Status flatten() {
        if (host.stuckAbort() && flattenTarget != null) { host.skipBlock(flattenTarget, "flatten stuck abort"); flattenTarget = null; flattenSkipped++; }
        if (flattenAt == null) { // asked in chat without marking a block: the level the owner stands on
            ServerPlayer owner = me.ownerPlayer();
            flattenAt((owner != null ? owner.blockPosition() : me.blockPosition()).below());
        }
        if (host.restocking() && host.restock()) return Status.RUNNING;
        if (host.detour() != null && host.level().getBlockState(host.detour()).isAir()) host.detour(null);
        if (flattenTarget != null && !host.removable(flattenTarget)) { flattenTarget = null; host.detour(null); resetMining("flatten", "target not removable"); }
        if (flattenTarget == null) {
            host.skipUntil().values().removeIf(t -> t < me.tickCount);
            flattenTarget = nextToFlatten();
            resetMining("flatten", "new flatten target"); host.bestDist(Double.MAX_VALUE); host.noProgress(0);
            if (flattenTarget == null) {
                if (!host.scaffold().isEmpty()) return host.tearDownScaffold();
                flattenAt = null;
                return flattenSkipped == 0 ? Status.SUCCESS : Status.FAILED;
            }
        }
        BlockPos work = host.detour() != null ? host.detour() : flattenTarget;
        Vec3 c = Vec3.atCenterOf(work);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        double dist = me.getEyePosition().distanceToSqr(c);
        if (dist > REACH_SQ) {
            if (dist < host.bestDist() - 0.25) { host.bestDist(dist); host.noProgress(0); }
            else if (host.noProgress(host.noProgress() + 1) > 80) { host.skipBlock(flattenTarget, "flatten no progress"); flattenTarget = null; flattenSkipped++; return Status.RUNNING; }
            host.gotoWithinReach(work); // pillar/stair/walk costed in one plan; no climbToward special case
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        if (mineCell(work)) { if (host.detour() != null) host.detour(null); else flattenTarget = null; }
        return Status.RUNNING;
    }

    /** Highest layer first, nearest within it, so nothing is left hanging and we're never buried. */
    public BlockPos nextToFlatten() {
        int r = host.flattenRadius();
        for (int y = flattenAt.getY() + FLATTEN_HEIGHT; y > flattenAt.getY(); y--) {
            BlockPos best = null; double bd = Double.MAX_VALUE;
            for (int x = -r; x <= r; x++) for (int z = -r; z <= r; z++) {
                BlockPos p = new BlockPos(flattenAt.getX() + x, y, flattenAt.getZ() + z);
                if (host.isSkipped(p) || !host.removable(p)) continue;
                double d = p.distSqr(me.blockPosition());
                if (d < bd) { bd = d; best = p; }
            }
            if (best != null) return best;
        }
        return null;
    }

    /** Wanted ore directly underfoot or under a neighbouring floor cell, with air above it. */
    private BlockPos floorOre(Set<Block> any) {
        BlockPos feet = me.blockPosition();
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            BlockPos ore = feet.offset(dx, -1, dz);
            BlockState st = level().getBlockState(ore);
            if (!any.contains(st.getBlock()) || host.isSkipped(ore)) continue;
            if (!level().getBlockState(ore.above()).isAir() && !ore.above().equals(feet)) continue;
            double d = ore.distSqr(feet);
            if (d < bestD) { bestD = d; best = ore.immutable(); }
        }
        return best;
    }

    public double digYield(BlockState state, ItemStack tool) {
        String key = BuiltInRegistries.BLOCK.getKey(state.getBlock()) + "|"
                + (tool.isEmpty() ? "hand" : host.idOf(tool)) + "|" + Compat.enchantments(tool);
        return digYieldCache.computeIfAbsent(key, k -> {
            int samples = 12, total = 0;
            try {
                for (int i = 0; i < samples; i++)
                    for (ItemStack drop : Block.getDrops(state, (net.minecraft.server.level.ServerLevel) host.level(),
                            me.blockPosition(), null, me, tool))
                        if (!drop.isEmpty()) total += drop.getCount();
            } catch (RuntimeException ex) {
                return tool.isCorrectToolForDrops(state) ? 1.0 : 0.0;
            }
            return (double) total / samples;
        });
    }
}
