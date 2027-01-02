package dev.playertwo.mc.category.breaking;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.category.breaking.CastStateMachine;
import dev.playertwo.core.category.breaking.CastStateMachine.Cell;
import dev.playertwo.core.category.breaking.CastStateMachine.Phase;
import dev.playertwo.core.category.breaking.CastStateMachine.Transition;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.category.finding.DryShoreLocator;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Cohesive controller for {@code Source.Search.CAST} fluid-contact gathering
 * (obsidian from lava and water). Owns {@link CastStateMachine} and coordinates
 * {@link DryShoreLocator}, {@link dev.playertwo.core.nav.SkipRegistry} anchor
 * invalidation, {@link dev.playertwo.mc.category.placing.ScaffoldReservationAdapter},
 * and {@code Navigation} stair/branch primitives.
 */
public final class CastController {
    private static final double REACH_SQ = 3.6 * 3.6;
    private static final int FLUID_SEARCH_RADIUS_XZ = 12;
    private static final int FLUID_SEARCH_RADIUS_Y = 4;
    private static final int FLUID_TRACE_LIMIT = 96;

    private final CompanionEntity me;
    private final Breaking breaking;
    private final BreakingHost host;
    private final CastStateMachine state = new CastStateMachine();
    private BlockPos activeNavTarget;

    public CastController(CompanionEntity me, Breaking breaking, BreakingHost host) {
        this.me = me;
        this.breaking = breaking;
        this.host = host;
    }

    public void reset(String reason) {
        activeNavTarget = null;
        logTransition(state.reset(reason), null);
    }

    public boolean waitingForFluidTick(Source src, int tick) {
        if (src.search() != Source.Search.CAST || state.pourPos() == null) return false;
        BlockPos pour = toPos(state.pourPos());
        if (!pourValid(pour)) {
            logTransition(state.invalidatePour("poured water source missing or skipped"), pour);
            return false;
        }
        if (state.isWaitingFluidTick(tick, true)) {
            logTransition(state.transition(Phase.WAIT_FLUID_TICK, "waiting for fluid tick at " + pour.toShortString()), pour);
            return true;
        }
        if (!state.allowReclaim() && host.scanCooldown() > 0) {
            host.scanCooldown(0);
        }
        return false;
    }

    public void onTargetAcquired() {
        state.onTargetAcquired();
    }

    public boolean suppressDropApproach(Source src, boolean inWater) {
        return src.search() == Source.Search.CAST && state.suppressDropApproach(inWater);
    }

    public boolean ownsApproach(BlockPos approachTarget) {
        if (approachTarget == null) return false;
        if (host.prospectActive()) return true;
        return approachTarget.equals(activeNavTarget);
    }

    public Status step(Source src, boolean scan) {
        logTransition(state.ensureSource(src.id()), me.blockPosition());
        if (host.count("minecraft:water_bucket") == 0) {
            return stepWithoutWater(src, scan);
        }
        return stepWithWater(src, scan);
    }

    private Status stepWithoutWater(Source src, boolean scan) {
        host.prospectActive(false);
        clearDryTarget("refilling water bucket");
        if (host.count("minecraft:bucket") == 0) {
            reset("missing bucket");
            host.endJob();
            host.fail("I need a bucket to cast " + src.id() + " from lava and water");
            return Status.FAILED;
        }
        BlockPos pourPos = toPos(state.pourPos());
        if (pourPos != null) {
            if (!pourValid(pourPos)) {
                logTransition(state.invalidatePour("poured water source missing or skipped"), pourPos);
            } else if (state.isWaitingFluidTick(me.tickCount, true)) {
                logTransition(state.transition(Phase.WAIT_FLUID_TICK, "waiting for fluid tick at " + pourPos.toShortString()), pourPos);
                host.holdPosition();
                return Status.RUNNING;
            } else if (!state.allowReclaim()) {
                if (scan) {
                    logTransition(state.allowReclaimAfterScan("all water-quenched obsidian mined"), pourPos);
                } else {
                    host.scanCooldown(0);
                    host.holdPosition();
                    return Status.RUNNING;
                }
            }
            if (state.allowReclaim() && state.pourPos() != null) {
                if (withinReach(pourPos)) {
                    if (host.mayChange(pourPos)) {
                        host.level().setBlock(pourPos, Blocks.AIR.defaultBlockState(), 3);
                    }
                    host.removeItems("minecraft:bucket", 1);
                    host.giveItem("minecraft:water_bucket", 1);
                    host.event("gather", "cast", "reclaim", pourPos, "reclaimed poured water bucket for casting");
                    logTransition(state.onWaterReclaimed(), pourPos);
                    activeNavTarget = null;
                    host.scanCooldown(0);
                    return Status.RUNNING;
                }
                clearSearchLegAndApproach("reclaiming cast water");
                navigateWithinReach(pourPos, true);
                return Status.RUNNING;
            }
        }

        BlockPos rememberedWater = toPos(state.waterAnchor());
        if (rememberedWater != null && !validWaterSource(rememberedWater)) {
            String reason = host.isSkipped(rememberedWater)
                    ? "remembered water skipped in SkipRegistry"
                    : "remembered water no longer a source";
            logTransition(state.invalidateWaterAnchor(reason), rememberedWater);
        }
        if (scan || state.waterAnchor() == null) {
            BlockPos found = findFluidSource(Blocks.WATER, host.findBlock(Blocks.WATER));
            if (found != null) state.setWaterAnchor(cell(found));
        }
        BlockPos water = toPos(state.waterAnchor());
        if (water != null) {
            clearSearchLegAndApproach("water source known");
            if (withinReach(water)) {
                host.removeItems("minecraft:bucket", 1);
                host.giveItem("minecraft:water_bucket", 1);
                host.event("gather", "cast", "fill", water, "filled water bucket for casting");
                logTransition(state.transition(Phase.FIND_LAVA, "filled water bucket at " + water.toShortString()), water);
                activeNavTarget = null;
                host.scanCooldown(0);
                return Status.RUNNING;
            }
            logTransition(state.transition(Phase.MOVE_TO_WATER, "moving to water source " + water.toShortString()), water);
            navigateWithinReach(water, true);
            return Status.RUNNING;
        }
        activeNavTarget = null;
        logTransition(state.transition(Phase.FIND_WATER, "searching for water source"), me.blockPosition());
        return host.searchStep(src, false);
    }

    private Status stepWithWater(Source src, boolean scan) {
        BlockPos rememberedLava = toPos(state.lavaAnchor());
        if (rememberedLava != null && !validLavaAnchor(rememberedLava)) {
            String reason = host.isSkipped(rememberedLava)
                    ? "remembered lava skipped in SkipRegistry"
                    : "remembered lava consumed or blocked";
            logTransition(state.invalidateLavaAnchor(reason), rememberedLava);
        }
        if (scan || (state.lavaAnchor() == null && !host.prospectActive())) {
            BlockPos found = findFluidSource(Blocks.LAVA, host.findBlock(Blocks.LAVA));
            if (found != null) state.setLavaAnchor(cell(found));
        }
        BlockPos lava = toPos(state.lavaAnchor());
        if (lava != null) {
            host.prospectActive(false);
            clearSearchLegAndApproach("lava source known");
            clearDryTarget("lava source known");
            if (withinReach(lava)) {
                BlockPos pour = lava.above();
                if (host.mayChange(pour) && host.level().getBlockState(pour).canBeReplaced()) {
                    logTransition(state.transition(Phase.POUR_WATER, "pouring water onto lava at " + lava.toShortString()), lava);
                    host.level().setBlock(pour, Blocks.WATER.defaultBlockState(), 3);
                    // Crafter.removeItems already stows the empty bucket crafting remainder.
                    host.removeItems("minecraft:water_bucket", 1);
                    logTransition(state.notePour(cell(pour), me.tickCount), pour);
                    activeNavTarget = null;
                    host.event("gather", "cast", "pour", lava, "water on lava source, casting " + src.id());
                    host.scanCooldown(0);
                    return Status.RUNNING;
                }
                if (canOpenLavaCap(pour)) {
                    logTransition(state.transition(Phase.POUR_WATER, "opening cap above lava at " + pour.toShortString()), pour);
                    if (breaking.mineCell(pour)) host.scanCooldown(0);
                    return Status.RUNNING;
                }
                host.skipBlock(lava, "cannot pour water above lava");
                logTransition(state.invalidateLavaAnchor("cannot pour water above lava"), lava);
                return Status.RUNNING;
            }
            logTransition(state.transition(Phase.MOVE_TO_LAVA, "moving to lava source " + lava.toShortString()), lava);
            navigateWithinReach(lava, false);
            return Status.RUNNING;
        }

        if (host.prospectActive() && me.getAirSupply() > 60) {
            if (host.prospectMoveStep()) return Status.RUNNING;
            if (!host.prospectActive()) return failRelocateExhausted(src);
        }

        Status dryStatus = ensureDryFooting(src, scan);
        if (dryStatus != null) return dryStatus;

        return descendOrTunnelForLava(src);
    }

    private Status ensureDryFooting(Source src, boolean scan) {
        ServerLevel level = host.level();
        BlockPos p = me.blockPosition();
        boolean hasCeiling = level.dimensionType().hasCeiling();
        boolean nearSurface = !hasCeiling && (level.canSeeSky(p) || p.getY() >= host.surfaceAround() - 6);

        BlockPos dryTarget = toPos(state.dryTarget());
        boolean dryStandable = DryShoreLocator.isDryStandable(level, p);
        if (dryTarget != null && (host.isSkipped(dryTarget)
                || !DryShoreLocator.isDryStandable(level, dryTarget)
                || (!nearSurface && dryTarget.getY() >= host.surfaceAround() - 6))) {
            clearDryTarget("dry target invalidated");
            dryTarget = null;
        }

        boolean inland = dryStandable && DryShoreLocator.shoreSupport(level, p).isInland();
        boolean dryLanding = dryStandable
                && DryShoreLocator.isDryLanding(level, p, null, CastStateMachine.DRY_SHORE_MIN_NEIGHBORS);
        if (dryTarget != null && state.isDryTargetReached(
                me.onGround(), me.isInWater(), nearSurface, dryStandable,
                p.equals(dryTarget), inland, dryLanding)) {
            if (dryTarget.equals(host.approachTarget())) {
                host.completeApproach();
                activeNavTarget = null;
            }
            logTransition(state.completeDryTarget("landed on dry shore"), p);
            return null;
        }

        boolean wetUnderground = me.isInWater()
                || !level.getFluidState(p).isEmpty()
                || !level.getFluidState(p.above()).isEmpty()
                || !level.getFluidState(p.below()).isEmpty();
        if (!state.needsDryShore(me.isInWater(), dryStandable, nearSurface, dryLanding, wetUnderground)) return null;

        if (dryTarget == null && (scan || state.phase() != Phase.MOVE_TO_DRY_SHORE)) {
            Predicate<BlockPos> blocked = pos -> host.isSkipped(pos)
                    || !DryShoreLocator.isDryStandable(level, pos)
                    || pos.equals(p);
            DryShoreLocator.Result res = nearSurface
                    ? DryShoreLocator.findDryShore(level, p, 128, 48,
                            level.getMinBuildHeight() + 1, level.getMaxBuildHeight() - 2,
                            CastStateMachine.DRY_SHORE_MIN_NEIGHBORS, true, 0, blocked)
                    : DryShoreLocator.findLocalDry(level, p, 10, -3, 8, 0, true,
                            pos -> blocked.test(pos)
                                    || DryShoreLocator.shoreSupport(level, pos).feetWetEdge()
                                    || (!hasCeiling && pos.getY() >= host.surfaceAround() - 6));
            if (!res.found() && nearSurface) {
                res = DryShoreLocator.findLocalDry(level, p, 10, -3, 8, 0, false, blocked);
            }
            if (res.found()) {
                logTransition(state.setDryTarget(cell(res.pos()),
                        "relocating from " + p.toShortString() + " to " + res.pos().toShortString() + " (" + res.reason() + ")"),
                        res.pos());
                dryTarget = res.pos();
            } else if (nearSurface) {
                BlockPos stand = host.placeableStandCell();
                if (stand != null && !host.isSkipped(stand) && !stand.equals(p)) {
                    logTransition(state.setDryTarget(cell(stand), "relocating to placeable stand cell"), stand);
                    dryTarget = stand;
                }
            }
        }

        if (dryTarget != null) {
            host.prospectActive(false);
            clearSearchLegAndApproach("moving to dry shore");
            activeNavTarget = dryTarget;
            host.travelNav(dryTarget);
            return Status.RUNNING;
        }

        if (nearSurface && (me.isInWater() || !DryShoreLocator.isDryStandable(level, p))) {
            host.prospectActive(false);
            activeNavTarget = null;
            logTransition(state.transition(Phase.MOVE_TO_DRY_SHORE, "searching surface for dry shore"), p);
            return host.searchStep(src, false);
        }
        if (!nearSurface && me.isInWater()) {
            host.prospectActive(false);
            activeNavTarget = null;
            logTransition(state.transition(Phase.MOVE_TO_DRY_SHORE, "relocating out of flooded cave"), p);
            return host.searchStep(src, false);
        }
        return null;
    }

    private Status descendOrTunnelForLava(Source src) {
        ServerLevel level = host.level();
        BlockPos p = me.blockPosition();
        int minY = level.getMinBuildHeight();
        int lavaY = level.dimensionType().hasCeiling() ? Math.max(minY + 10, 32) : minY + 10;

        host.prospectId(src.id());
        host.prospectY(lavaY);
        host.prospectActive(true);
        host.lastProspectTick(me.tickCount);
        if (host.prospectCursor() != null && host.prospectCursor().distSqr(p) > 24 * 24) {
            host.prospectCursor(null);
        }
        if (host.prospectMoveStep()) return Status.RUNNING;
        if (!host.prospectActive()) return failRelocateExhausted(src);

        clearSearchLegAndApproach("casting descent");
        activeNavTarget = null;

        if (p.getY() > lavaY + 1 || (p.getY() == lavaY + 1 && host.prospectBlocked() < 4)) {
            logTransition(state.transition(Phase.DESCEND_TO_LAVA, "descending to lava level y=" + lavaY), p);
            if (probeTunnelLava(p.relative(host.pdir()), true)) return Status.RUNNING;
            host.stairDown(p);
            if (host.prospectBlocked() >= 8) {
                host.relocateProspect("descent blocked");
                if (!host.prospectActive()) return failRelocateExhausted(src);
            }
            return Status.RUNNING;
        }
        if (p.getY() < lavaY - 1) {
            logTransition(state.transition(Phase.DESCEND_TO_LAVA, "ascending to lava level y=" + lavaY), p);
            host.stairUp(p);
            if (host.prospectBlocked() >= 8) {
                host.relocateProspect("ascent blocked");
                if (!host.prospectActive()) return failRelocateExhausted(src);
            }
            return Status.RUNNING;
        }

        logTransition(state.transition(Phase.TUNNEL_FOR_LAVA, "branch-tunneling for lava at y=" + p.getY()), p);
        Direction branchDir = currentBranchDir();
        if (branchDir != null && probeTunnelLava(p.relative(branchDir), false)) {
            return Status.RUNNING;
        }
        host.branch(p);
        if (host.prospectBlocked() >= 8 || host.prospectAdvances() >= 3000) {
            host.relocateProspect(host.prospectBlocked() >= 8 ? "branch blocked" : "branch exhausted");
            if (!host.prospectActive()) return failRelocateExhausted(src);
        }
        return Status.RUNNING;
    }

    private Status failRelocateExhausted(Source src) {
        reset("relocate exhausted");
        host.endJob();
        host.fail("I couldn't find a dry path to cast " + src.id());
        return Status.FAILED;
    }

    private Direction currentBranchDir() {
        int cyc = host.prospectCyc();
        if (cyc == 0) return host.pdir();
        if (cyc == 1) return host.pdir().getCounterClockWise();
        if (cyc == 3) return host.pdir().getClockWise();
        return null;
    }

    private boolean probeTunnelLava(BlockPos ahead, boolean checkBelow) {
        boolean unsafe = breaking.lavaUnsafe(ahead)
                || breaking.lavaUnsafe(ahead.above())
                || (checkBelow && breaking.lavaUnsafe(ahead.below()));
        if (!unsafe) return false;

        BlockPos lavaNear = nearLava(ahead);
        if (lavaNear == null) lavaNear = nearLava(ahead.above());
        if (lavaNear == null && checkBelow) lavaNear = nearLava(ahead.below());
        if (lavaNear != null) {
            BlockPos found = findFluidSource(Blocks.LAVA, lavaNear);
            if (found != null) {
                state.setLavaAnchor(cell(found));
                host.prospectActive(false);
                host.scanCooldown(0);
                logTransition(state.transition(Phase.MOVE_TO_LAVA, "exposed lava source beside tunnel at " + found.toShortString()), found);
                return true;
            }
        }

        ServerLevel level = host.level();
        BlockPos peek = ahead.above();
        if (breaking.lavaUnsafe(ahead)
                && !breaking.lavaUnsafe(peek)
                && !breaking.lavaUnsafe(peek.above())
                && !level.getBlockState(peek).isAir()
                && level.getFluidState(peek).isEmpty()
                && !isProtected(peek)
                && host.mayChange(peek)) {
            if (breaking.mineCell(peek)) host.scanCooldown(0);
            return true;
        }
        if (level.getBlockState(peek).isAir()
                && lavaOnlyBelow(ahead)
                && !level.getBlockState(ahead).isAir()
                && !isProtected(ahead)
                && host.mayChange(ahead)) {
            if (breaking.mineCell(ahead)) host.scanCooldown(0);
            return true;
        }
        if (level.getBlockState(peek).isAir()) {
            for (BlockPos probe : new BlockPos[]{ahead, peek}) {
                BlockPos adjLava = findHorizontalLava(probe);
                if (adjLava == null) continue;
                BlockPos hood = adjLava.above();
                if (withinReach(hood) && canOpenLavaCap(hood)) {
                    if (breaking.mineCell(hood)) host.scanCooldown(0);
                    return true;
                }
            }
        }
        return false;
    }

    private void navigateWithinReach(BlockPos target, boolean swimmable) {
        if (activeNavTarget != null && !activeNavTarget.equals(target)
                && activeNavTarget.equals(host.approachTarget()) && !host.isSkipped(activeNavTarget)) {
            host.travelNav(activeNavTarget);
            return;
        }
        if (me.blockPosition().distSqr(target) > 16.0 * 16.0) {
            BlockPos stand = host.unobstructedStandSpot(target);
            if (stand != null && !host.isSkipped(stand)) {
                activeNavTarget = stand;
                host.travelNav(stand);
                return;
            }
            if (swimmable) {
                BlockPos above = target.above();
                if (!host.isSkipped(above)) {
                    activeNavTarget = above;
                    host.travelNav(above);
                    return;
                }
            }
        }
        activeNavTarget = target;
        host.gotoWithinReach(target);
    }

    private boolean pourValid(BlockPos pour) {
        if (pour == null) return false;
        ServerLevel level = host.level();
        return level.hasChunkAt(pour)
                && !host.isSkipped(pour)
                && level.getFluidState(pour).is(FluidTags.WATER)
                && level.getFluidState(pour).isSource();
    }

    private boolean validWaterSource(BlockPos water) {
        ServerLevel level = host.level();
        return level.hasChunkAt(water)
                && !host.isSkipped(water)
                && level.getFluidState(water).is(FluidTags.WATER)
                && level.getFluidState(water).isSource();
    }

    private boolean validLavaAnchor(BlockPos lava) {
        ServerLevel level = host.level();
        if (!level.hasChunkAt(lava) || host.isSkipped(lava)) return false;
        var fs = level.getFluidState(lava);
        if (!fs.is(FluidTags.LAVA) || !fs.isSource()) return false;
        BlockPos above = lava.above();
        return (host.mayChange(above) && level.getBlockState(above).canBeReplaced())
                || canOpenLavaCap(above);
    }

    private BlockPos findFluidSource(Block fluid, BlockPos near) {
        if (near == null) return null;
        ServerLevel level = host.level();
        boolean needPourHeadroom = fluid == Blocks.LAVA;
        if (level.getFluidState(near).isSource() && !host.isSkipped(near)
                && (!needPourHeadroom
                        || (host.mayChange(near.above()) && level.getBlockState(near.above()).canBeReplaced())
                        || canOpenLavaCap(near.above()))) {
            return near;
        }
        BlockPos bestOpen = null;
        double bestOpenDist = Double.MAX_VALUE;
        BlockPos bestCap = null;
        double bestCapDist = Double.MAX_VALUE;
        for (int dx = -FLUID_SEARCH_RADIUS_XZ; dx <= FLUID_SEARCH_RADIUS_XZ; dx++) {
            for (int dz = -FLUID_SEARCH_RADIUS_XZ; dz <= FLUID_SEARCH_RADIUS_XZ; dz++) {
                for (int dy = -FLUID_SEARCH_RADIUS_Y; dy <= FLUID_SEARCH_RADIUS_Y; dy++) {
                    BlockPos cand = near.offset(dx, dy, dz);
                    if (!level.hasChunkAt(cand)) continue;
                    if (!level.getBlockState(cand).is(fluid)) continue;
                    if (!level.getFluidState(cand).isSource()) continue;
                    if (host.isSkipped(cand)) continue;
                    double d = me.blockPosition().distSqr(cand);
                    boolean openAbove = !needPourHeadroom
                            || (host.mayChange(cand.above()) && level.getBlockState(cand.above()).canBeReplaced());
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
        if (!needPourHeadroom) return null;

        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> visited = new HashSet<>();
        BlockPos start = near.immutable();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty() && visited.size() < FLUID_TRACE_LIMIT) {
            BlockPos cur = queue.poll();
            for (Direction dir : Direction.values()) {
                BlockPos next = cur.relative(dir);
                if (!visited.add(next) || !level.hasChunkAt(next)) continue;
                var fs = level.getFluidState(next);
                if (!fs.is(FluidTags.LAVA)) continue;
                if (fs.isSource() && !host.isSkipped(next)) {
                    boolean openAbove = host.mayChange(next.above()) && level.getBlockState(next.above()).canBeReplaced();
                    if (openAbove) return next;
                    if (bestCap == null && canOpenLavaCap(next.above())) bestCap = next;
                }
                queue.add(next);
            }
        }
        return bestCap;
    }

    private boolean canOpenLavaCap(BlockPos cap) {
        ServerLevel level = host.level();
        if (!level.hasChunkAt(cap) || !host.mayChange(cap) || isProtected(cap)) return false;
        if (me.blockPosition().equals(cap.above())) return false;
        BlockState capState = level.getBlockState(cap);
        if (capState.isAir() || capState.getDestroySpeed(level, cap) < 0) return false;
        if (!lavaOnlyBelow(cap) || breaking.lavaUnsafe(cap.above())) return false;
        BlockState roof = level.getBlockState(cap.above());
        return roof.getFluidState().isEmpty() && !(roof.getBlock() instanceof FallingBlock);
    }

    private boolean lavaOnlyBelow(BlockPos cell) {
        ServerLevel level = host.level();
        if (!level.getFluidState(cell).isEmpty()) return false;
        if (!level.getFluidState(cell.below()).is(FluidTags.LAVA)) return false;
        for (Direction d : Direction.values()) {
            if (d != Direction.DOWN && level.getFluidState(cell.relative(d)).is(FluidTags.LAVA)) {
                return false;
            }
        }
        return true;
    }

    private BlockPos nearLava(BlockPos cell) {
        ServerLevel level = host.level();
        BlockPos[] checks = {
                cell, cell.below(), cell.above(),
                cell.north(), cell.south(), cell.east(), cell.west(),
                cell.above().north(), cell.above().south(), cell.above().east(), cell.above().west()
        };
        BlockPos flowing = null;
        for (BlockPos q : checks) {
            var fs = level.getFluidState(q);
            if (!fs.is(FluidTags.LAVA)) continue;
            if (fs.isSource()) return q;
            if (flowing == null) flowing = q;
        }
        return flowing;
    }

    private BlockPos findHorizontalLava(BlockPos cell) {
        ServerLevel level = host.level();
        BlockPos flowing = null;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos adj = cell.relative(dir);
            var fs = level.getFluidState(adj);
            if (!fs.is(FluidTags.LAVA)) continue;
            if (fs.isSource()) return adj;
            if (flowing == null) flowing = adj;
        }
        return flowing;
    }

    private boolean isProtected(BlockPos p) {
        return host.scaffoldReservation().isOwnScaffold(p)
                || host.scaffoldReservation().isBuildReservedCell(p);
    }

    private boolean withinReach(BlockPos target) {
        return me.getEyePosition().distanceToSqr(Vec3.atCenterOf(target)) <= REACH_SQ;
    }

    private void clearSearchLegAndApproach(String reason) {
        if (host.searchLegTarget() != null && host.searchLegTarget().equals(host.approachTarget())) {
            host.clearApproach(reason);
        }
        host.clearSearchLeg();
    }

    private void clearDryTarget(String reason) {
        BlockPos dryTarget = toPos(state.dryTarget());
        if (dryTarget != null && dryTarget.equals(host.approachTarget())) {
            host.clearApproach(reason);
        }
        if (dryTarget != null && dryTarget.equals(activeNavTarget)) {
            activeNavTarget = null;
        }
        state.clearDryTarget();
    }

    private void logTransition(Transition t, BlockPos at) {
        if (t == null) return;
        String detail = t.from() + " -> " + t.to() + ": " + t.reason();
        host.event("gather", "cast", "phase", at, detail);
        host.dbg("cast " + state.sourceId() + ": " + detail);
    }

    private static Cell cell(BlockPos pos) {
        return new Cell(pos.getX(), pos.getY(), pos.getZ());
    }

    private static BlockPos toPos(Cell cell) {
        return cell == null ? null : new BlockPos(cell.x(), cell.y(), cell.z());
    }
}
