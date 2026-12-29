package dev.playertwo.mc.category.navigation;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.nav.ApproachPath;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.WorldData;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Navigation category owner: travel, voxel approach following, portal legs,
 * swimming, climbing/staircasing, escape ascent, and tidy-up.
 */
public final class Navigation {
    private static final double REACH_SQ = 3.6 * 3.6;
    private static final String OVERWORLD = "minecraft:overworld", NETHER = "minecraft:the_nether", END = "minecraft:the_end";
    private static final int RESTOCK = 8;

    private final CompanionEntity me;
    private final NavigationHost host;

    private BlockPos gotoReachTarget;
    private double gotoReachBest = Double.MAX_VALUE;
    private int gotoReachProgressAt;
    private BlockPos gotoEntityTarget;
    private BlockPos travelTo;
    private int travelSeen, travelProgress;
    private double travelBest;
    private BlockPos travelLastPos;
    private BlockPos baseReturnTarget;
    private boolean portalVanillaFailed;
    private BlockPos portalPricedFor;
    private int portalScanFailSince = -1;
    private int portalSteerStallTicks;
    private String navRouteKey;
    private BlockPos waterFrom;
    private int waterSince;
    private int approachSpliceAt;
    private int escapeBestY = Integer.MIN_VALUE, escapeProgressTick;
    private int escapeCooldownUntil;
    private BlockPos escapeCooldownAt;
    private boolean escapeStair; // pillaring gained no height: staircase out, and stay with it
    private int escapeRotations; // staircase directions tried at this height before giving up escaping
    private BlockPos branchStepPos; // cell branch() just dug and asked to step into

    public Navigation(CompanionEntity me, NavigationHost host) {
        this.me = me;
        this.host = host;
    }

    private ServerLevel level() { return (ServerLevel) me.level(); }

    private String dimensionId() { return level().dimension().location().toString(); }

    private String blockName(BlockPos p) { return dev.playertwo.mc.category.perception.Recognition.blockName(level(), p); }

    private boolean isScaffold(BlockPos p) { return dev.playertwo.mc.category.perception.Recognition.isScaffold(host.scaffold(), host.transitScaffold(), p); }

    private String cellState(BlockPos p) {
        var fluid = level().getFluidState(p);
        return fluid.isEmpty() ? blockName(p) : blockName(p) + (fluid.isSource() ? ":src" : ":flow");
    }

    public String cellFingerprint(BlockPos p) {
        return blockName(p.below()) + "/" + cellState(p) + "/" + blockName(p.above())
                + "|chunk=" + (me.getBlockX() >> 4) + "," + (me.getBlockZ() >> 4)
                + "|" + host.capabilityFingerprint();
    }

    public boolean skipBlocked(BlockPos p) { return host.skipRegistry().blocked(p.getX(),p.getY(),p.getZ(),cellFingerprint(p)) || host.skipRegistry().blocked(p.getX(),p.getY()+2,p.getZ(),cellFingerprint(p.above(2))) || navSkippedNear(p); }

    public void travel(BlockPos to) {
        host.markWork();
        if (travelTo == null || !travelTo.equals(to) || me.tickCount - travelSeen > 20) { travelTo = to; travelBest = Double.MAX_VALUE; travelProgress = me.tickCount; }
        travelSeen = me.tickCount;
        double d = me.blockPosition().distSqr(to);
        if (d < travelBest - 4) { travelBest = d; travelProgress = me.tickCount; }
        if (host.teleportEnabled() && me.tickCount - travelProgress > 300 && level().hasChunkAt(to)) {
            BlockPos spot = to;
            for (int up = 0; up < 5 && !open(spot); up++) spot = spot.above();
            host.event("nav", "travel", "teleport", spot, "no progress toward " + to.toShortString() + " for 300 ticks");
            me.teleportTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
            host.keepHere();
            host.scaffold().clear();
            travelProgress = me.tickCount;
            return;
        }
        // Unified navigation at any range (segmented goto): no 16-block vanilla hops.
        // Teleport-if-allowed above stays explicit pet policy on nav no-progress.
        travelNav(to);
    }

    public boolean navSkippedNear(BlockPos p) {
        BlockPos skip = host.navSkipTarget();
        if (skip == null) return false;
        if (!host.skipRegistry().blocked(skip.getX(), skip.getY() + 2, skip.getZ(), cellFingerprint(skip.above(2)))
                && !host.skipRegistry().blocked(skip.getX(), skip.getY(), skip.getZ(), cellFingerprint(skip))) {
            host.navSkipTarget(null);
            return false;
        }
        return skip.distSqr(p) <= 9;
    }

    public void travelNav(BlockPos to) { travelNav(to, false); }

    public void travelNav(BlockPos to, boolean preempt) {
        host.markWork();
        if (!preempt && host.restocking() && host.restock()) { host.noProgress(0); return; }
        // A skipped work cell (to or to.above(2)) stays skipped until its
        // cell/capability fingerprint changes in SkipRegistry — no arbitrary clock.
        if (host.skipRegistry().blocked(to.getX(), to.getY() + 2, to.getZ(), cellFingerprint(to.above(2)))
                || host.skipRegistry().blocked(to.getX(), to.getY(), to.getZ(), cellFingerprint(to))) {
            host.navSkipTarget(to.immutable());
            return;
        }
        if (host.approachNodes() != null && host.commitment().active() && !to.equals(host.approachTarget())) {
            if (!preempt || host.approachPreemptive()) { followApproach(host.approachWork()); return; }
            host.clearApproach("survival preemption: target changed to " + to.toShortString());
            host.navPlanTarget(null);
        }
        if (me.blockPosition().distSqr(to) > 0 && me.tickCount >= host.navPlanFailedUntil()) { // exact plan even final cells; greedy west step stalled 1 short
            if (!to.equals(host.navPlanTarget()) || host.approachNodes() == null) {
                // Segmented calculation: bounded expansions per segment, partial segment
                // spliced with the next while moving (below), so a 500-block goto neither
                // waits on one whole-route search nor degrades to greedy steering when the
                // budget runs out. Short gotos finish inside one segment as before.
                var plan = dev.playertwo.core.nav.ApproachPath.planSegment(voxelWorld(null),
                        new int[]{me.blockPosition().getX(), me.blockPosition().getY(), me.blockPosition().getZ()},
                        new int[]{to.getX(), to.getY(), to.getZ()}, 8, host.scaffoldItem() != null, 25_000);
                if (plan == null) { host.navPlanFailedUntil(me.tickCount + 600); host.clearApproach("no route to exact target"); }
                else if (host.commitPath(to, to.above(2), plan.nodes(), plan.placements(), !plan.reachedGoal(),
                        "exact goto planned")) {
                    host.approachPreemptive(preempt);
                    host.navPlanTarget(to.immutable());
                    host.event("nav", "travelNav", "astar-route", to, plan.nodes().size() + " nodes, " + plan.placements()
                            + " placements" + (host.approachPartial() ? ", segment (more to splice)" : ""));
                }
            }
            if (host.approachNodes() != null && to.equals(host.approachTarget())) {
                // Precalculate the next segment once halfway through this one (or immediately at the segment end),
                // and splice it on: movement never pauses or wedges waiting at a segment boundary.
                boolean atSegmentEnd = host.approachIndex() >= host.approachNodes().size();
                if (host.approachPartial() && (atSegmentEnd
                        || (host.approachIndex() >= host.approachNodes().size() / 2 && me.tickCount >= approachSpliceAt))) {
                    int[] end = atSegmentEnd
                            ? new int[]{me.blockPosition().getX(), me.blockPosition().getY(), me.blockPosition().getZ()}
                            : host.approachNodes().get(host.approachNodes().size() - 1);
                    var next = dev.playertwo.core.nav.ApproachPath.planSegment(voxelWorld(null), end,
                            new int[]{to.getX(), to.getY(), to.getZ()}, 8, host.scaffoldItem() != null, 25_000);
                    if (next == null || next.nodes().size() < 2) {
                        if (atSegmentEnd) {
                            host.navPlanFailedUntil(me.tickCount + 100);
                            host.clearApproach("segment end: no continuation route found");
                            host.navPlanTarget(null);
                            return;
                        }
                        approachSpliceAt = me.tickCount + 200; // terrain unknown yet; retry while walking
                    } else {
                        String remainingBefore = dev.playertwo.mc.category.planning.Planning.remainingKey(host.approachNodes(), host.approachIndex());
                        host.approachNodes().addAll(next.nodes().subList(1, next.nodes().size()));
                        host.commitment().extend(host.planKey(host.approachNodes())); // same committed path, longer
                        host.addApproachPlacements(next.placements());
                        host.approachPartial(!next.reachedGoal());
                        host.event("nav", "travelNav", "astar-splice", to, "+" + (next.nodes().size() - 1) + " nodes"
                                + " remainingBefore=" + remainingBefore
                                + " remainingAfter=" + dev.playertwo.mc.category.planning.Planning.remainingKey(host.approachNodes(), host.approachIndex())
                                + (host.approachPartial() ? ", segment (more to splice)" : ", route complete"));
                    }
                }
                followApproach(to.above(2)); return;
            } // work cell above target: route may dig target feet/head
        }
        BlockPos p = me.blockPosition();
        if (p.equals(to)) {
            me.getNavigation().stop();
            return;
        }
        int hdx = to.getX() - p.getX(), hdz = to.getZ() - p.getZ();
        boolean vertical = Math.abs(hdx) + Math.abs(hdz) <= 2 && to.getY() - p.getY() > 3;
        if (!vertical && !me.getNavigation().isDone()) {
            if (!portalTravelling() && pathCrossesPortal(me.getNavigation().getPath())) me.getNavigation().stop();
            else return;
        }
        var navPath = !vertical ? me.getNavigation().createPath(to, 1) : null;
        if (navPath != null && (portalTravelling() || !pathCrossesPortal(navPath))
                && me.getNavigation().moveTo(navPath, 1.0)) return;
        if (to.getY() - p.getY() > 1) {
            // Climb before pillar/restock: adjacent climbable column is the route.
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                BlockPos cpos = p.offset(dx, 0, dz);
                if (level().getBlockState(cpos).is(BlockTags.CLIMBABLE)
                        || level().getBlockState(cpos.above()).is(BlockTags.CLIMBABLE)) {
                    me.getNavigation().stop();
                    me.getMoveControl().setWantedPosition(cpos.getX() + 0.5, to.getY(), cpos.getZ() + 0.5, 0.9);
                    me.getJumpControl().jump();
                    host.event("nav", "travelNav", "climb", to, "climbing climbable column " + cpos.toShortString());
                    return;
                }
            }
        }
        if (Math.abs(hdx) + Math.abs(hdz) <= 2 && to.getY() - p.getY() > 1) {
            if (me.isInWater() && !solid(p.above(2))) { // pillar jump cannot work swimming: swim up toward target
                me.getJumpControl().jump();
                me.getMoveControl().setWantedPosition(to.getX() + 0.5, to.getY(), to.getZ() + 0.5, 1.2);
                host.event("nav", "travelNav", "swim-up", to, "swim up toward exact target from " + p.toShortString());
                return;
            }
            // Below/near target with open headroom: reuse climbToward's centring and
            // fail-count. Enclosed/under terrain must stair-dig below instead:
            // climbToward pathfinding to the foot starved that and regressed nav
            // to 28/48 (seeds 2,3,6,9,18,19,24,43 standing hdist2-3 under target).
            // The duplicate pillar here bobbed -56/-55 on nav seed 19: off-centre jump
            // clipped the north column, then solid headroom switched to north dig and
            // it fell back, alternating pillar x202 / north x101 to the cap.
            BlockPos blocker = headroomBlocker();
            if (!me.isInWater() && blocker != null && (blocker.getX() != p.getX() || blocker.getZ() != p.getZ())) {
                // Off-centre overlap: centre above2 is air but bounding box clips the
                // neighbouring column (nav seed3 pos16,-55,6 exact16.66,6.07 target
                // 16,-46,5, north headroom 16,-53,5 stone, travelNav north x300).
                // Dig that headroom over the step, then step/pillar next tick.
                BlockPos step = new BlockPos(blocker.getX(), p.getY(), blocker.getZ());
                host.digCells(java.util.List.of(blocker), step);
                host.event("nav", "travelNav", "dig-headroom-blocker", to, "digging " + blocker.toShortString());
                return;
            }
            if (!me.isInWater() && !solid(p.above(2)) && blocker == null && climbToward(to)) {
                host.event("nav", "travelNav", "pillar", to, "pillar up toward exact target from " + p.toShortString());
                return;
            }
        }
        if (Math.abs(hdx) + Math.abs(hdz) <= 2 && to.getY() - p.getY() > 1 && solid(p.above(2))) {
            // Under the target column: step aside to an open column still inside pillar range, then pillar.
            for (var d : new net.minecraft.core.Direction[]{net.minecraft.core.Direction.SOUTH, net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.WEST}) {
                BlockPos side = p.relative(d);
                if (Math.abs(to.getX() - side.getX()) + Math.abs(to.getZ() - side.getZ()) <= 2
                        && !solid(side) && !solid(side.above()) && !solid(side.above(2))) {
                    me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY(), side.getZ() + 0.5, 1.2);
                    host.event("nav", "travelNav", "step-aside", to, "step aside to open column " + side.toShortString());
                    return;
                }
            }
            // No fully open side: dig the side column headroom, then step there next tick.
            for (var d : new net.minecraft.core.Direction[]{net.minecraft.core.Direction.SOUTH, net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.WEST, net.minecraft.core.Direction.EAST}) {
                BlockPos side = p.relative(d);
                if (!solid(side) && !solid(side.above())) { host.digCells(java.util.List.of(side.above(2)), side.above(2)); return; }
            }
            host.digCells(java.util.List.of(p.south().above(), p.south()), p.south());
            return;
        }
        var dir = net.minecraft.core.Direction.getNearest(hdx, 0, hdz);
        BlockPos a = p.relative(dir);
        int dy = to.getY() - p.getY();
        if (dy > 0 && solid(a)) { host.digCells(java.util.List.of(p.above(2), a.above(), a.above(2)), a.above()); return; }
        if (dy < 0) { host.digCells(java.util.List.of(a, a.above()), a.below()); return; }
        NavigationHost.Dig r = host.digCells(java.util.List.of(a, a.above()), a);
        boolean acted = r != NavigationHost.Dig.BLOCKED;
        if (r == NavigationHost.Dig.BLOCKED) {
            // Never walk blindly onto a cell digCells just blocked (cliff drop, lava, own floor):
            // bridge if safe ground is directly missing, or sidestep onto an open safe cell.
            if (!solid(a) && solid(a.below()) && !host.unsafe(a) && host.scaffoldItem() != null && host.mayChange(a)) {
                host.placeScaffold(a, host.scaffoldItem());
                acted = true;
            } else if (host.scaffoldItem() == null && !solid(a.below()) && harvestLocalScaffold(p)) {
                acted = true;
            } else {
                for (var side : new net.minecraft.core.Direction[]{dir.getClockWise(), dir.getCounterClockWise()}) {
                    BlockPos s = p.relative(side);
                    if (!s.equals(travelLastPos) && !solid(s) && !solid(s.above()) && solid(s.below())
                            && !host.unsafe(s) && level().getFluidState(s.below()).isEmpty()) {
                        travelLastPos = p.immutable();
                        me.getMoveControl().setWantedPosition(s.getX() + 0.5, s.getY(), s.getZ() + 0.5, 1.0);
                        acted = true;
                        break;
                    }
                }
                if (!acted && host.scaffoldItem() == null && !solid(a.below()) && harvestLocalScaffold(p)) {
                    acted = true;
                }
            }
        }
        if (acted) host.event("nav", "travelNav", dir.getName(), to, "dig/stair/bridge toward exact target from " + p.toShortString());
    }

    /** Mine one nearby safe terrain block when stranded at a drop with no bridge blocks carried. */
    private boolean harvestLocalScaffold(BlockPos p) {
        host.planksFromLogs();
        if (host.scaffoldItem() != null) {
            host.navPlanFailedUntil(0);
            return true;
        }
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dy : new int[]{0, 1, -1}) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dz == 0 && dy <= 0) continue; // never dig own feet/floor
                    BlockPos q = p.offset(dx, dy, dz);
                    if (!host.mayChange(q) || host.unsafe(q) || !solid(q)) continue;
                    double reach = me.getEyePosition().distanceToSqr(Vec3.atCenterOf(q));
                    if (reach > REACH_SQ) continue;
                    BlockState st = level().getBlockState(q);
                    float hardness = st.getDestroySpeed(level(), q);
                    if (hardness < 0 || hardness > 3.0f || host.fallingColumnAbove(q)) continue;
                    if (!level().getBlockState(q.above()).getFluidState().isEmpty()) continue;
                    if (st.requiresCorrectToolForDrops() && !host.bestToolFor(st).isCorrectToolForDrops(st)) continue;
                    String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
                    if (!dev.playertwo.mc.category.perception.Recognition.isScaffoldBlock(level(), q, id)) continue;
                    double score = reach + (dy < 0 ? 4.0 : 0.0);
                    if (score < bestDist) { bestDist = score; best = q.immutable(); }
                }
            }
        }
        if (best == null) return false;
        host.noteProgress();
        if (host.mineCell(best)) {
            host.navPlanFailedUntil(0);
            host.event("nav", "travelNav", "harvest-scaffold", best, "mined local block for chasm bridge");
        }
        return true;
    }

    public boolean gotoWithinReach(BlockPos work) {
        double dist = me.getEyePosition().distanceToSqr(Vec3.atCenterOf(work));
        if (dist <= REACH_SQ
                && !me.blockPosition().equals(work) && !me.blockPosition().below().equals(work)) {
            me.getNavigation().stop();
            gotoReachTarget = null;
            return true;
        }
        // In or on the work cell (standing on the crafting table, build
        // 51323070630): not "beside it", but an approach plan to a cell
        // already within reach is one node that completes with no movement,
        // so returning RUNNING here idled forever. Step off to an adjacent
        // standable cell within reach through unified navigation.
        if (me.blockPosition().equals(work) || me.blockPosition().below().equals(work)) {
            for (BlockPos spot : standSpotsFor(work)) {
                if (spot.equals(me.blockPosition()) || spot.below().equals(work)) continue;
                // A spot already wedged/skipped (segment 51331149527: step-off
                // re-picked 38,60,83 x1278 after skipApproach banned 38,62,83)
                // is not re-picked while state is unchanged; choose another side.
                if (skipBlocked(spot)) continue;
                host.event("nav", "gotoWithinReach", "step-off-work-cell", work,
                        "standing in/on work cell; stepping to " + spot.toShortString());
                travelNav(spot);
                return false;
            }
            // No standable spot in reach: step cardinally off regardless;
            // the next tick replans from beside the cell.
            BlockPos side = me.blockPosition().relative(
                    net.minecraft.core.Direction.Plane.HORIZONTAL.getRandomDirection(me.getRandom()));
            me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY(), side.getZ() + 0.5, 1.0);
            return false;
        }
        // A skipped approach is not re-picked unchanged: skipApproach
        // recorded the wedge, but this entry never read it, so teardown
        // re-approached -39,68,-20 x52 after every skip, placing/mining
        // the same floor cell (segment 51425012327). No churn while
        // skipped; callers that can abandon (teardown) or fail do so.
        if (skipBlocked(work)) return false;
        if (!work.equals(gotoReachTarget)) {
            gotoReachTarget = work.immutable(); gotoReachBest = dist; gotoReachProgressAt = me.tickCount;
        } else if (dist < gotoReachBest - 0.25) { gotoReachBest = dist; gotoReachProgressAt = me.tickCount; }
        if (host.approachNodes() != null && host.commitment().active()) { followApproach(work); return false; } // committed path continues
        // Walking but not closing (path ended under a cliff, circling a ravine):
        // the component escalates itself to a dig/bridge/pillar route. Callers
        // used to each watch their own stall timer and escalate by hand.
        if (me.tickCount - gotoReachProgressAt > 200 && (me.onGround() || me.isInWater() || me.onClimbable())) {
            me.getNavigation().stop();
            gotoReachProgressAt = me.tickCount;
            host.startApproach(work, !host.restocking());
            return false;
        }
        if (!me.getNavigation().isDone()) {
            if (!portalTravelling() && pathCrossesPortal(me.getNavigation().getPath())) me.getNavigation().stop();
            else return false; // walking route already owns movement
        }
        if (!me.onGround() && !me.isInWater() && !me.onClimbable()) return false; // plan from where we land
        var path = me.isInWater() ? null : pathTo(work);
        if (path != null && !portalTravelling() && pathCrossesPortal(path)) path = null;
        // If standing on the reach node itself but slightly off-center (> REACH_SQ), step to block center
        // instead of issuing a 0-step vanilla nav path that completes without moving.
        if (path != null && reachesBlock(path, work)
                && path.getEndNode() != null && path.getEndNode().asBlockPos().equals(me.blockPosition())) {
            BlockPos here = me.blockPosition();
            me.getMoveControl().setWantedPosition(here.getX() + 0.5, here.getY(), here.getZ() + 0.5, 1.0);
            return false;
        }
        // Walk when the path reaches, or at least ends much closer than we stand
        // (the foot of the cliff): digging starts from there, not across the valley.
        boolean walk = path != null && (reachesBlock(path, work)
                || path.getEndNode() != null && path.getEndNode().asBlockPos().distSqr(work) < me.blockPosition().distSqr(work) - 4);
        if (walk) me.getNavigation().moveTo(path, 1.0);
        else host.startApproach(work, !host.restocking()); // dig/bridge/pillar/swim the rest, costed in one plan
        return false;
    }

    public void gotoEntity(net.minecraft.world.entity.Entity e) {
        BlockPos cell = e.blockPosition();
        if (gotoEntityTarget == null || gotoEntityTarget.distSqr(cell) > 9
                || me.blockPosition().distSqr(gotoEntityTarget) <= 1) gotoEntityTarget = cell.immutable();
        if (me.distanceToSqr(e) > 6.0 && !me.blockPosition().equals(gotoEntityTarget)) travelNav(gotoEntityTarget);
    }

    public boolean awayFromBase() {
        BlockPos base = host.poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        if (base == null) base = host.poiAt(dev.playertwo.core.work.Pois.Kind.STORAGE);
        return base != null && me.blockPosition().distSqr(base) > 16;
    }

    public Status returnToBase(String reason) {
        BlockPos base = host.poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        if (base == null) base = host.poiAt(dev.playertwo.core.work.Pois.Kind.STORAGE);
        if (base == null) { host.event("nav", "returnToBase", "no-base-poi", null, reason); return Status.FAILED; }
        if (me.blockPosition().distSqr(base) <= 16) { baseReturnTarget = null; return Status.SUCCESS; }
        if (!base.equals(baseReturnTarget)) {
            baseReturnTarget = base.immutable();
            host.event("nav", "returnToBase", "goto-base", base, "state-check: " + reason + " from " + me.blockPosition().toShortString()
                    + " dist=" + Math.round(Math.sqrt(me.blockPosition().distSqr(base))));
        }
        travelNav(base);
        return Status.RUNNING;
    }

    public Status goTo(String place) {
        // Exact coordinates: move to x,y,z, nothing else (nav terrain requirement).
        var cm = java.util.regex.Pattern.compile("^(-?\\d+) (-?\\d+) (-?\\d+)$").matcher(place);
        if (cm.matches()) {
            BlockPos to = new BlockPos(Integer.parseInt(cm.group(1)), Integer.parseInt(cm.group(2)), Integer.parseInt(cm.group(3)));
            host.escaping(false); // exact nav goal owns movement; escape must not override it
            if (me.blockPosition().equals(to)) { me.getNavigation().stop(); host.event("nav","goTo","arrived",to,"exact target reached"); host.say("Arrived at " + to.toShortString() + " - exact target reached"); return Status.SUCCESS; }
            travelNav(to);
            return Status.RUNNING;
        }
        var spot = host.orderPlace(place);
        if (spot.isEmpty()) { host.fail("I don't know a place called " + place); return Status.FAILED; }
        BlockPos to = WorldData.pos(spot.get());
        // Navigate intent is (dimension, cell): portal transit is a leg inside
        // the route, not a caller-side special.
        Status st = navigate(spot.get().dim(), to);
        if (st != Status.SUCCESS) return st;
        if (me.blockPosition().distSqr(to) <= 6) { me.getNavigation().stop(); return Status.SUCCESS; }
        return Status.RUNNING;
    }

    public boolean portalTravelling() { return host.portalTargetDim() != null && !host.portalTargetDim().equals(dimensionId()); }

    private boolean pathCrossesPortal(net.minecraft.world.level.pathfinder.Path path) {
        if (path == null) return false;
        for (int i = 0; i < path.getNodeCount(); i++) {
            BlockPos np = path.getNode(i).asBlockPos();
            if (isPortalCell(np) || isPortalCell(np.above())) return true;
        }
        return false;
    }

    private boolean isPortalCell(BlockPos p) {
        BlockState s = level().getBlockState(p);
        return s.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL)
                || s.is(net.minecraft.world.level.block.Blocks.END_PORTAL);
    }

    public void clearPortal() {
        host.portalTargetDim(null); host.portalEntry(null); host.portalApproach(null); host.portalIgnite(null); host.portalAttempts(0);
        portalVanillaFailed = false;
        portalSteerStallTicks = 0;
    }

    public Status portalFailed(String why) {
        host.fail(why);
        clearPortal();
        host.portalRetryAt(me.tickCount + 200); // following retries later instead of rescanning (and re-failing) every tick
        return Status.FAILED;
    }

    public Status navigate(String targetDim, BlockPos cell) {
        host.markWork();
        if (!dimensionId().equals(targetDim)) {
            String key = dimensionId() + "->" + targetDim + "@" + (cell == null ? "-" : cell.toShortString());
            if (!key.equals(navRouteKey)) {
                navRouteKey = key;
                var route = dev.playertwo.core.nav.Navigate.plan(dimensionId(),
                        new int[]{me.getBlockX(), me.getBlockY(), me.getBlockZ()}, targetDim,
                        cell == null ? new int[]{me.getBlockX(), me.getBlockY(), me.getBlockZ()}
                                : new int[]{cell.getX(), cell.getY(), cell.getZ()},
                        Double.POSITIVE_INFINITY,
                        host.portalEntry() == null ? List.of()
                                : List.of(new dev.playertwo.core.nav.Navigate.PortalCandidate(
                                        new int[]{host.portalEntry().getX(), host.portalEntry().getY(), host.portalEntry().getZ()},
                                        Math.sqrt(me.blockPosition().distSqr(host.portalEntry())))),
                        cell == null ? 0 : 20);
                host.event("nav", "navigate", "route", cell,
                        route.reason() + " legs=" + route.legs().size()
                        + " totalCost=" + Math.round(route.totalCost()));
            }
            return portalLeg(targetDim);
        }
        navRouteKey = null;
        if (cell == null || me.blockPosition().distSqr(cell) <= 1) return Status.SUCCESS;
        travelNav(cell);
        return Status.RUNNING;
    }

    public Status portalLeg(String targetDim) {
        host.markWork();
        host.patient(); // waiting out a portal cooldown is standing still on purpose, not being stuck
        if (dimensionId().equals(targetDim)) { clearPortal(); return Status.SUCCESS; }
        if (me.tickCount < host.portalRetryAt()) return Status.RUNNING;
        boolean netherRoute = (dimensionId().equals(OVERWORLD) && targetDim.equals(NETHER))
                || (dimensionId().equals(NETHER) && targetDim.equals(OVERWORLD));
        boolean endRoute = (dimensionId().equals(OVERWORLD) && targetDim.equals(END))
                || (dimensionId().equals(END) && targetDim.equals(OVERWORLD));
        if (!netherRoute && !endRoute)
            return portalFailed("there's no portal route from " + host.shortDim(dimensionId()) + " to " + host.shortDim(targetDim));
        if (!targetDim.equals(host.portalTargetDim())) {
            if (host.escaping()) {
                host.escaping(false);
                if (host.approachTarget() != null) host.clearApproach("starting portal transit");
            }
            clearPortal();
            host.portalTargetDim(targetDim);
            host.portalStartedAt(me.tickCount);
            host.portalScanAt(0);
            host.portalCooldownSeen(me.getPortalCooldown()); // a cooldown carried in from arrival is not a failed touch
            host.dbg("portal: heading for " + host.shortDim(targetDim) + " through a nearby portal");
        }
        if (me.tickCount - host.portalStartedAt() > 20 * 180) return portalFailed("I couldn't get through a portal to " + host.shortDim(targetDim));
        if (me.tickCount % 20 == 0) {
            host.keepHere();
            // A stale copy of this companion left in another dimension -- chunk storage can resurrect
            // one after a dimension change, under its old UUID but the same roster number -- must not
            // be waiting at the destination: it ticks, tracks itself into the roster under a new
            // number, and on 1.20.1 the trip bounces off the portal cooldown instead of arriving.
            // The real companion is the one travelling; a different companion has a different number.
            for (ServerLevel other : level().getServer().getAllLevels()) {
                if (other == level()) continue;
                for (var e : other.getAllEntities()) {
                    if (e instanceof CompanionEntity stale && stale != me
                            && host.companionNumberIn(stale.getName().getString()) == host.companionNumber()
                            && java.util.Objects.equals(stale.ownerId(), me.ownerId())) {
                        host.dbg("portal: discarding a stale copy of me in " + host.shortDim(other.dimension().location().toString()));
                        stale.superseded = true;
                        stale.discard();
                    }
                }
            }
        }
        // Keep the destination ticking before we arrive, so arrival is not into a frozen chunk.
        if (me.tickCount % 20 == 0)
            host.keepDestination(targetDim, host.destinationGuess(host.portalEntry() == null ? me.blockPosition() : host.portalEntry()));

        // A cached frame that has lit (by us or anyone) is now an ordinary lit portal; a cached portal
        // that has gone out or been broken is forgotten and the search starts again.
        if (host.portalEntry() != null && host.portalIgnite() != null && host.isPortalBlock(host.portalEntry())) { host.portalIgnite(null); host.portalAttempts(0); }
        if (host.portalEntry() != null && host.portalIgnite() == null && !host.isPortalBlock(host.portalEntry())) { host.portalEntry(null); host.portalApproach(null); }
        if (host.portalEntry() != null && host.portalIgnite() == null && !host.portalEntry().equals(portalPricedFor)) {
            portalPricedFor = host.portalEntry();
            var legPlan = ApproachPath.planSegmentViaPortal(voxelWorld(null),
                    new int[]{me.getBlockX(), me.getBlockY(), me.getBlockZ()},
                    new int[]{host.portalEntry().getX(), host.portalEntry().getY(), host.portalEntry().getZ()},
                    8, host.scaffoldItem() != null, 25_000);
            host.event("nav", "navigate", "portal-leg", host.portalEntry(),
                    legPlan == null ? "no priced route to portal cell yet"
                            : "portal move priced in route: cost=" + Math.round(legPlan.cost())
                            + " nodes=" + legPlan.nodes().size() + " transit=" + legPlan.portalTransit());
        }
        if (host.portalEntry() == null) {
            if (me.tickCount < host.portalScanAt()) return Status.RUNNING;
            host.portalScanAt(me.tickCount + 60);
            String problem = host.scanPortal(netherRoute);
            if (host.portalEntry() == null) {
                // Finding the portal entry is part of the transit leg: a first
                // scan that sees no frame (chunks/sensing settling) retries
                // within the leg instead of failing the whole route at once.
                if (portalScanFailSince < 0) portalScanFailSince = me.tickCount;
                if (me.tickCount - portalScanFailSince < 600) {
                    host.dbg("portal: scan found no entry yet (" + problem + "), retrying leg scan");
                    return Status.RUNNING;
                }
                portalScanFailSince = -1;
                return portalFailed(problem);
            }
            portalScanFailSince = -1;
            host.dbg("portal: " + (host.portalIgnite() != null ? "unlit frame" : "lit portal") + " at " + host.portalEntry().toShortString()
                    + ", approach " + host.portalApproach().toShortString());
        }

        if (me.tickCount % 100 == 0)
            host.dbg("portal: at " + me.blockPosition().toShortString() + " in " + host.shortDim(dimensionId())
                    + ", entry " + host.portalEntry().toShortString() + ", cooldown " + me.getPortalCooldown()
                    + (host.portalIgnite() != null ? ", unlit" : ""));
        if (me.getPortalCooldown() > host.portalCooldownSeen() && host.portalEntry() != null && host.isPortalBlock(host.portalEntry())) {
            // Cooldown started while still on this side: vanilla tried to move us and did not.
            // Say what the destination looks like, so the next failure is diagnosable from the log.
            BlockPos guess = host.destinationGuess(host.portalEntry());
            String dest = "no destination level";
            for (ServerLevel other : level().getServer().getAllLevels()) {
                if (!other.dimension().location().toString().equals(targetDim)) continue;
                int portals = 0; BlockPos nearest = null;
                BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
                for (int x = -16; x <= 16; x++) for (int z = -16; z <= 16; z++) for (int y = -32; y <= 32; y++) {
                    m.set(guess.getX() + x, guess.getY() + y, guess.getZ() + z);
                    if (other.hasChunkAt(m) && host.isPortalBlockIn(other, m)) { portals++; if (nearest == null) nearest = m.immutable(); }
                }
                dest = "destination guess " + guess.toShortString() + ", chunk loaded " + other.hasChunkAt(guess)
                        + ", portal blocks near " + portals + (nearest == null ? "" : " first " + nearest.toShortString());
            }
            host.dbg("portal: cooldown started but still in " + host.shortDim(dimensionId()) + "; " + dest
                    + ", passenger " + me.isPassenger() + ", vehicle " + me.isVehicle()
                    + ", canUsePortal " + host.canUsePortal() + ", sleeping " + me.isSleeping()
                    + ", deadOrDying " + me.isDeadOrDying() + ", health " + me.getHealth());
            // Vanilla's portal touch started the cooldown without moving us (seen on 1.20.1 when the
            // destination has no exit portal yet). Once the cooldown is waited out beside the portal,
            // ask for the dimension change explicitly instead of bouncing off the portal for ever.
            portalVanillaFailed = true;
        }
        host.portalCooldownSeen(me.getPortalCooldown());
        // Just came through (or were pushed in): step out and wait the cooldown out beside the portal,
        // or a return trip would bounce off it. Vanilla sets the cooldown; we only honour it.
        if (me.isOnPortalCooldown()) {
            moveToApproach();
            return Status.RUNNING;
        }

        if (host.portalIgnite() != null) return host.ignitePortal();
        if (portalVanillaFailed && moveToApproach()) {
            portalVanillaFailed = false;
            for (ServerLevel other : level().getServer().getAllLevels()) {
                if (!other.dimension().location().toString().equals(targetDim)) continue;
                BlockPos guess = host.destinationGuess(host.portalEntry());
                var axis = host.portalAxis(host.portalEntry());
                BlockPos exit = host.createExitPortal(other, guess,
                        axis == null ? net.minecraft.core.Direction.Axis.X : axis);
                host.dbg("portal: exit portal in " + host.shortDim(targetDim) + " "
                        + (exit == null ? "could not be created" : "ready at " + exit.toShortString()));
                me.setPortalCooldown(); // carried to the recreated entity, so arrival does not bounce back
                boolean moved = host.changeDimension(other, exit == null ? guess : exit);
                host.dbg("portal: explicit dimension change to " + host.shortDim(targetDim) + " " + (moved ? "worked" : "failed"));
                return Status.RUNNING;
            }
        }
        if (host.portalApproach() != null && skipBlocked(host.portalApproach())) {
            BlockPos alt = approachFor(host.portalEntry(), host.portalAxis(host.portalEntry()));
            if (alt != null && !alt.equals(host.portalApproach())) {
                host.portalApproach(alt);
                host.dbg("portal: switched approach to " + alt.toShortString());
            }
        }
        return enterPortal();
    }

    public BlockPos approachFor(BlockPos entry, net.minecraft.core.Direction.Axis axis) {
        List<net.minecraft.core.Direction> sides = axis == net.minecraft.core.Direction.Axis.X
                ? List.of(net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.SOUTH)
                : axis == net.minecraft.core.Direction.Axis.Z
                ? List.of(net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.WEST)
                : List.of(net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.SOUTH,
                        net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.WEST);
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (var side : sides) for (int dy : new int[] {0, -1, 1, 2, -2}) {
            BlockPos p = entry.relative(side).offset(0, dy, 0);
            if (!open(p) || !open(p.above()) || host.isPortalBlock(p)) continue;
            if (level().getBlockState(p.below()).getCollisionShape(level(), p.below()).isEmpty()) continue;
            if (skipBlocked(p)) continue;
            double d = p.distSqr(me.blockPosition()) + Math.abs(dy) * 4;
            if (dy < 0 && !open(p.above(2))) d += 32;
            // Two blocks below the portal threshold exceeds a 1-block jump; prefer reachable sides first.
            if (dy < -1) d += 100;
            if (d < bestD) { bestD = d; best = p.immutable(); }
        }
        return best;
    }

    public boolean moveToApproach() {
        Vec3 at = Vec3.atBottomCenterOf(host.portalApproach());
        me.getLookControl().setLookAt(Vec3.atCenterOf(host.portalEntry()).x, Vec3.atCenterOf(host.portalEntry()).y, Vec3.atCenterOf(host.portalEntry()).z);
        double dist = me.position().distanceToSqr(at);
        if (dist <= 0.36) { me.getNavigation().stop(); return true; }
        if (dist <= 2.25) { // close: walk straight there, including stepping out of the portal to wait
            me.getNavigation().stop();
            me.getMoveControl().setWantedPosition(at.x, at.y, at.z, 1.0);
            return false;
        }
        // Getting to the approach cell is a goto through unified navigation
        // (the portal may sit in a cave/wall/water vanilla pathing can't
        // cross); only the final step through the plane is direct steering.
        travelNav(host.portalApproach());
        return false;
    }

    public Status enterPortal() {
        Vec3 centre = Vec3.atBottomCenterOf(host.portalEntry());
        Vec3 from = Vec3.atBottomCenterOf(host.portalApproach());
        if (host.isPortalBlock(me.blockPosition())) portalSteerStallTicks = 0;
        if (host.portalEntry().equals(host.portalApproach())) {
            portalSteerStallTicks = 0;
            me.getNavigation().stop();
            me.getLookControl().setLookAt(centre.x, centre.y + 1, centre.z);
            me.getMoveControl().setWantedPosition(centre.x, centre.y, centre.z, 1.0);
            return Status.RUNNING;
        }
        // A perched portal (>=2 blocks above standable ground, or blocked overhead/beside) cannot
        // be entered by horizontal steering + single jump; route in via unified A* navigation
        // which pillars/digs headroom directly into the portal cell.
        boolean activePortalRoute = host.portalEntry().equals(host.approachTarget()) && host.approachNodes() != null;
        if (!host.isPortalBlock(me.blockPosition())
                && (me.getY() < centre.y - 1.05 || activePortalRoute || ++portalSteerStallTicks > 80)) {
            travelNav(host.portalEntry());
            return Status.RUNNING;
        }
        Vec3 dir = new Vec3(centre.x - from.x, 0, centre.z - from.z).normalize();
        // Already past the portal plane without being moved (it lit late, or we were pushed through
        // during the cooldown): go back through it instead of pushing on away from it for ever.
        double side = (me.getX() - centre.x) * dir.x + (me.getZ() - centre.z) * dir.z;
        double offAxis = Math.abs((me.getX() - centre.x) * dir.z - (me.getZ() - centre.z) * dir.x);
        // Not lined up with the approach cell (knocked aside while lighting, say): path back to it
        // around the frame instead of pushing straight at the frame's side for ever.
        if (me.position().distanceToSqr(from) > 1.44 && offAxis > 0.75 && !host.isPortalBlock(me.blockPosition())) {
            moveToApproach();
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        me.getLookControl().setLookAt(centre.x, centre.y + 1, centre.z);
        Vec3 wanted = side > 0.75 ? from : centre.add(dir.scale(1.5));
        me.getMoveControl().setWantedPosition(wanted.x, centre.y, wanted.z, 1.0);
        if (me.horizontalCollision && me.onGround()) me.getJumpControl().jump(); // the frame's bottom row is a step up
        return Status.RUNNING;
    }

    public void swim() {
        if (!me.isInWater()) { waterFrom = null; return; }
        if (waterFrom == null || me.blockPosition().distSqr(waterFrom) > 9) { waterFrom = me.blockPosition(); waterSince = me.tickCount; return; }
        int held = me.tickCount - waterSince;
        if (held < 200) return;
        if (me.isUnderWater() && me.getAirSupply() < me.getMaxAirSupply() * 6 / 10) return; // Survivor.surface() is getting air
        boolean giveUp = held >= 600 && host.teleportEnabled();
        if (!giveUp && held < 260 && !me.getNavigation().isDone()) return; // already headed somewhere
        BlockPos dry = nearestDrySpot();
        if (dry == null) return;
        if (!giveUp) {
            travelNav(dry); // goto dry cell: swim/exit/dig-step costed in one plan
            return;
        }
        waterFrom = null;
        host.dbg("stuck in water: teleporting to " + dry.toShortString());
        me.teleportTo(dry.getX() + 0.5, dry.getY(), dry.getZ() + 0.5);
        host.keepHere();
        host.scaffold().clear();
        me.getNavigation().stop();
    }

    public boolean solid(BlockPos p) { return !level().getBlockState(p).getCollisionShape(level(), p).isEmpty(); }

    public BlockPos nearestDrySpot() {
        BlockPos c = me.blockPosition(), best = null; double bd = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-10, -3, -10), c.offset(10, 8, 10))) {
            double d = p.distSqr(c);
            if (d >= bd) continue;
            BlockState floor = level().getBlockState(p.below());
            if (floor.getCollisionShape(level(), p.below()).isEmpty()) continue;
            if (open(p) && open(p.above())) { bd = d; best = p.immutable(); }
        }
        return best;
    }

    public boolean open(BlockPos p) { return level().getBlockState(p).getCollisionShape(level(), p).isEmpty() && level().getFluidState(p).isEmpty(); }

    public net.minecraft.world.level.pathfinder.Path pathTo(BlockPos work) {
        var path = me.getNavigation().createPath(work, 2);
        if (path != null && reachesBlock(path, work)) return path;
        for (BlockPos stand : standSpotsFor(work)) {
            var alt = me.getNavigation().createPath(stand, 0);
            if (alt != null && reachesBlock(alt, work)) return alt;
            if (path == null) path = alt;
        }
        return path;
    }

    public boolean reachesBlock(net.minecraft.world.level.pathfinder.Path path, BlockPos work) {
        var end = path.getEndNode();
        if (end == null) return false;
        Vec3 eye = Vec3.atBottomCenterOf(end.asBlockPos()).add(0, me.getEyeHeight(), 0);
        return eye.distanceToSqr(Vec3.atCenterOf(work)) <= REACH_SQ;
    }

    public List<BlockPos> standSpotsFor(BlockPos work) {
        List<BlockPos> spots = new ArrayList<>();
        Vec3 target = Vec3.atCenterOf(work);
        double eyeH = me.getEyeHeight();
        BlockPos here = me.blockPosition();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dy = -3; dy <= 2; dy++) {
            BlockPos best = null; double bestD = Double.MAX_VALUE;
            for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
                m.set(work.getX() + dx, work.getY() + dy, work.getZ() + dz);
                if (!open(m) || !open(m.above()) || level().getBlockState(m.below()).getCollisionShape(level(), m.below()).isEmpty()) continue;
                Vec3 eye = new Vec3(m.getX() + 0.5, m.getY() + eyeH, m.getZ() + 0.5);
                if (eye.distanceToSqr(target) > REACH_SQ - 0.5) continue;
                double d = m.distSqr(here);
                if (d < bestD) { bestD = d; best = m.immutable(); }
            }
            if (best != null) spots.add(best);
        }
        spots.sort(Comparator.comparingDouble(p -> p.distSqr(here)));
        return spots;
    }

    public static void crouch(ServerPlayer fake, boolean down) {
        fake.setShiftKeyDown(down);
        fake.setPose(down ? net.minecraft.world.entity.Pose.CROUCHING : net.minecraft.world.entity.Pose.STANDING);
    }

    public void followApproach(BlockPos work) {
        if (host.restocking() && host.restock()) { host.noProgress(0); return; }
        if (host.approachNodes() == null) { host.startApproach(work, true); return; }
        // Execute the committed path, whatever cell the caller named: a
        // different work is a target change, not a silent path swap.
        if (host.approachWork() != null) work = host.approachWork();
        // World changed under the committed path: a block this path placed
        // for its current step was removed before the step was taken
        // (teardown mined the approach floor, segment 51425012327).
        // Invalidate with that reason; the identical replan is then banned
        // instead of re-placing the same cell forever.
        for (var e : host.approachPlaced().entrySet()) {
            if (e.getValue() == null || !e.getValue().endsWith(":" + blockName(e.getKey()))) {
                host.clearApproach("world changed under committed path: placed " + e.getValue()
                        + " at " + e.getKey().toShortString() + " removed before step taken");
                return;
            }
        }
        // Final node must be arrived at, not merely passed within radius: the
        // body trails the route by a node, and radius-advance ended the route
        // out of reach of the work cell (bridge-to-log run 51291878225).
        // String-pull execution can outrun the index: body passes nodes the
        // index never consumed, then wedge detector invalidates the remaining
        // path despite progress (audit 2: index node dist 12.6, body ahead).
        // Advance to the farthest passed clear node in the pull window first;
        // passedClearNode requires solid floor, so no placement is skipped.
        var nodes = host.approachNodes();
        int catchUp = -1;
        for (int j = host.approachIndex() + 1; j <= Math.min(nodes.size() - 2, host.approachIndex() + 12); j++) {
            // Stop at any vertical drop/step transition or walled turn so string-pull catch-up
            // never cuts across a corner wall or skips a drop takeoff cell.
            if (nodes.get(j)[1] != nodes.get(j - 1)[1] || nodes.get(j + 1)[1] != nodes.get(j)[1]
                    || isWalledTurn(j - 1) || isWalledTurn(j)) break;
            if (passedClearNode(nodes.get(j))) catchUp = j;
        }
        if (catchUp > host.approachIndex()) {
            while (host.approachIndex() <= catchUp) {
                int[] doneNode = nodes.get(host.approachIndex());
                host.incApproachIndex();
                host.event("nav", "path", "step", host.approachTarget(),
                        "executed=" + doneNode[0] + "," + doneNode[1] + "," + doneNode[2]
                                + " index=" + host.approachIndex() + "/" + nodes.size()
                                + " remaining=" + dev.playertwo.mc.category.planning.Planning.remainingKey(nodes, host.approachIndex())
                                + " caught-up");
            }
            host.approachStepSince(me.tickCount);
            host.approachBestDist(Double.MAX_VALUE);
            host.approachBestTick(me.tickCount);
            host.noteProgress();
        }
        while (host.approachIndex() < host.approachNodes().size()
                && (arrived(host.approachNodes().get(host.approachIndex()))
                    // Level nodes only, and never skip past the takeoff cell of a vertical drop/step
                    // or a walled turn: corner turns must center inside arrived() before advancing.
                    || (host.approachIndex() < host.approachNodes().size() - 1 // final node: arrived() only, radius counts adjacent cell
                        && !isWalledTurn(host.approachIndex())
                        && host.approachNodes().get(host.approachIndex())[1] == host.approachNodes().get(Math.max(0, host.approachIndex() - 1))[1]
                        && host.approachNodes().get(host.approachIndex() + 1)[1] == host.approachNodes().get(host.approachIndex())[1]
                        && passedClearNode(host.approachNodes().get(host.approachIndex()))))) {
            int[] doneNode = host.approachNodes().get(host.approachIndex());
            host.incApproachIndex();
            host.event("nav", "path", "step", host.approachTarget(),
                    "executed=" + doneNode[0] + "," + doneNode[1] + "," + doneNode[2]
                            + " index=" + host.approachIndex() + "/" + host.approachNodes().size()
                            + " remaining=" + dev.playertwo.mc.category.planning.Planning.remainingKey(host.approachNodes(), host.approachIndex()));
            host.approachStepSince(me.tickCount);
            host.approachBestDist(Double.MAX_VALUE);
            host.approachBestTick(me.tickCount);
            host.noteProgress();
        }
        if (host.approachIndex() >= host.approachNodes().size() && host.approachPartial()) return; // segment end: travelNav splices the next
        if (host.approachIndex() >= host.approachNodes().size()) {
            // Route walked: within reach now, or the world moved under us. Replanning is bounded,
            // and a block that still can't be reached after that is skipped, never looped on.
            boolean far = me.getEyePosition().distanceToSqr(Vec3.atCenterOf(work)) > REACH_SQ;
            int replans = host.approachReplans();
            if (far) host.clearApproach("route ended out of reach of work cell");
            else host.completeApproach();
            if (far && replans + 1 > 3) {
                host.skipApproach(work, "approach keeps ending out of reach");
            } else if (far) {
                host.approachTarget(work.immutable()); // keep the replan count for this block
                host.approachReplans(replans + 1);
                host.startApproach(work, true);
            }
            return;
        }
        // Progress-based wedge detection: a step whose distance-to-node has not improved
        // for 100 ticks (and is not a dig step, where progress is mining) is wedged --
        // replan from here instead of burning the full 600t step timeout against a wall.
        {
            int[] n0 = host.approachNodes().get(Math.min(host.approachIndex(), host.approachNodes().size() - 1));
            double dist = Math.hypot(me.getX() - (n0[0] + 0.5), me.getZ() - (n0[2] + 0.5))
                    + Math.abs(me.getY() - n0[1]);
            if (dist < host.approachBestDist() - 0.5) { host.approachBestDist(dist); host.approachBestTick(me.tickCount); }
            // Clearing a falling column over the next node is progress too: the body
            // holds position beside the step while the column is exhausted, so
            // distance does not improve. Without this the wedge detector replanned
            // the exact goto into a reach-approach over the column and the body
            // rode the fallen sand up suffocating (arena run 51223029050).
            boolean digging = solid(new BlockPos(n0[0], n0[1], n0[2])) || solid(new BlockPos(n0[0], n0[1] + 1, n0[2]))
                    || host.fallingColumnAbove(new BlockPos(n0[0], n0[1], n0[2]));
            if (!digging && host.approachIndex() < host.approachNodes().size() && me.tickCount - host.approachBestTick() > 100
                    && me.tickCount - host.approachStepSince() > 100) {
                if (host.incApproachReplans() > 6) { host.skipApproach(work, "approach step wedged repeatedly"); return; }
                int[] pv = host.approachNodes().get(Math.max(0, host.approachIndex() - 1));
                host.dbg("approach step no progress: replanning to " + work.toShortString()
                        + " node=" + n0[0] + "," + n0[1] + "," + n0[2] + " index=" + host.approachIndex() + "/" + host.approachNodes().size()
                        + " prev=" + pv[0] + "," + pv[1] + "," + pv[2]
                        + " dist=" + dist + " pos=" + me.blockPosition().toShortString()
                        + " exact=" + String.format("%.2f,%.2f,%.2f", me.getX(), me.getY(), me.getZ())
                        + " onGround=" + me.onGround() + " motion=" + me.getDeltaMovement() + " pillarBase=" + host.pillarBase()
                        + " floor=" + blockName(new BlockPos(n0[0], n0[1] - 1, n0[2]))
                        + " prevFloor=" + blockName(new BlockPos(pv[0], pv[1] - 1, pv[2]))
                        + " fallingAbove=" + host.fallingColumnAbove(new BlockPos(n0[0], n0[1], n0[2]))
                        + " feet=" + blockName(new BlockPos(n0[0], n0[1], n0[2]))
                        + " head=" + blockName(new BlockPos(n0[0], n0[1] + 1, n0[2]))
                        + " floor=" + blockName(new BlockPos(n0[0], n0[1] - 1, n0[2]))
                        + String.format(" exact=%.2f,%.2f,%.2f motion=%.2f,%.2f,%.2f ground=%s scaffold=%s",
                                me.getX(), me.getY(), me.getZ(), me.getDeltaMovement().x,
                                me.getDeltaMovement().y, me.getDeltaMovement().z, me.onGround(), host.scaffold())
                        + " route=" + host.approachNodes().stream().map(n -> n[0] + "," + n[1] + "," + n[2]).toList());
                BlockPos keep = host.approachTarget();
                int replans = host.approachReplans();
                boolean partial = host.approachPartial();
                host.clearApproach("step blocked: no distance improvement for 100 ticks at node "
                        + n0[0] + "," + n0[1] + "," + n0[2]);
                host.approachTarget(keep);
                host.approachReplans(replans);
                host.approachPartial(partial);
                host.approachBestDist(Double.MAX_VALUE);
                host.approachBestTick(me.tickCount);
                // Exact goto stays exact: replanning as a reach-approach to
                // work=target.above(2) routed over the sand column the exact
                // route was tunnelling through (arena run 51224304497).
                if (partial || (host.navPlanTarget() != null && host.navPlanTarget().equals(keep))) host.navPlanTarget(null);
                else host.startApproach(work, true);
                return;
            }
        }
        if (me.tickCount - host.approachStepSince() > 600
                && !(host.approachIndex() < host.approachNodes().size()
                        && host.fallingColumnAbove(new BlockPos(host.approachNodes().get(host.approachIndex())[0],
                                host.approachNodes().get(host.approachIndex())[1], host.approachNodes().get(host.approachIndex())[2])))) {
            if (host.incApproachReplans() > 3) {
                host.skipApproach(work, "approach step wedged repeatedly");
                return;
            }
            host.dbg("approach step wedged: replanning to " + work.toShortString());
            BlockPos keep = host.approachTarget();
            int replans = host.approachReplans();
            host.clearApproach("step blocked: 600 ticks on one step");
            host.approachTarget(keep);
            host.approachReplans(replans);
            if (host.navPlanTarget() != null && host.navPlanTarget().equals(keep)) host.navPlanTarget(null); // exact goto re-segments
            else host.startApproach(work, true);
            return;
        }
        int[] prev = host.approachNodes().get(Math.max(0, host.approachIndex() - 1));
        int[] next = host.approachNodes().get(host.approachIndex());
        BlockPos nextPos = new BlockPos(next[0], next[1], next[2]);
        Vec3 c = Vec3.atBottomCenterOf(nextPos);
        me.getLookControl().setLookAt(c.x, c.y + 1, c.z);
        if (next[0] == prev[0] && next[2] == prev[2] && Math.abs(next[1] - prev[1]) == 1
                && (level().getBlockState(new BlockPos(prev[0], prev[1], prev[2])).is(BlockTags.CLIMBABLE)
                    || level().getBlockState(nextPos).is(BlockTags.CLIMBABLE))) {
            // Climb move: clear any overhanging ceiling/head blocker before steering vertically.
            if (next[1] > prev[1]) {
                BlockPos blocker = headroomBlocker();
                if (blocker != null && !host.unsafe(blocker)) {
                    if (host.mineCell(blocker)) host.noteProgress();
                    return;
                }
                for (BlockPos cell : new BlockPos[] { nextPos.above(), nextPos }) {
                    if (!cell.equals(work) && !isScaffold(cell) && !level().getBlockState(cell).is(BlockTags.CLIMBABLE) && solid(cell)) {
                        if (host.mineCell(cell)) host.noteProgress();
                        return;
                    }
                }
            }
            me.getNavigation().stop();
            me.getMoveControl().setWantedPosition(next[0] + 0.5, next[1], next[2] + 0.5, 0.8);
            if (next[1] > prev[1]) me.getJumpControl().jump();
            return;
        }
        if (next[0] == prev[0] && next[2] == prev[2] && next[1] == prev[1] + 1
                && !me.isInWater()
                && level().getFluidState(nextPos).isEmpty()) {
            // Pillar step: clear headroom, jump, place a block underfoot. (In water the
            // same node delta is a swim-up move, steered below, not a pillar.)
            BlockPos headroom = new BlockPos(prev[0], prev[1] + 2, prev[2]);
            // Never dig straight up: mining the roof over our own head drops whatever is
            // above it (gravel, lava) onto us. The planner only pillars through open
            // headroom, so a blocked column means the world changed under the plan --
            // skip this target and let the scan pick another, or a diagonal staircase.
            if (host.fallingAbove(headroom) != null || solid(headroom)) {
                host.skipApproach(work, "pillar headroom blocked overhead at " + headroom.toShortString() + ": not digging straight up");
                return;
            }
            if (host.scaffoldItem() == null) { placementNeeded(work); return; }
            // Pillar from inside the 1x1 prev column, not overlapping an adjacent wall:
            // body half-width is 0.30, so >0.18 off-centre clips the neighbour's headroom
            // (shaft empty-handed run 51932747634: exact 5.71,5.56 clipped 6,-57,5 and
            // bonked every pillar jump, skipping 5,-50,5 and tunnelling out at y=-60).
            if (host.pillarBase() == null && me.onGround()
                    && (Math.abs(me.getX() - (prev[0] + 0.5)) > 0.08
                    || Math.abs(me.getZ() - (prev[2] + 0.5)) > 0.08
                    || Math.abs(me.getY() - prev[1]) > 0.6)) { // never centre mid-jump: cancels pillar place
                host.pillarBase(null);
                me.getNavigation().stop();
                me.getMoveControl().setWantedPosition(prev[0] + 0.5, prev[1], prev[2] + 0.5, 0.7);
                return;
            }
            BlockPos blocker = headroomBlocker();
            if (host.pillarBase() == null && blocker != null) {
                if (blocker.getX() == prev[0] && blocker.getZ() == prev[2]) {
                    host.skipApproach(work, "pillar headroom blocked at " + blocker.toShortString());
                    return;
                }
                if (me.onGround()) {
                    me.getNavigation().stop();
                    me.getMoveControl().setWantedPosition(prev[0] + 0.5, prev[1], prev[2] + 0.5, 0.6);
                    return;
                }
            }
            BlockPos feet = BlockPos.containing(me.getX(), me.getY() + 0.5, me.getZ());
            if (host.pillarBase() == null) {
                if (me.onGround()) {
                    me.setDeltaMovement(0, me.getDeltaMovement().y, 0);
                    host.pillarBase(feet); host.pillarSince(me.tickCount); me.getJumpControl().jump();
                    host.dbg("pillar jump base=" + feet.toShortString() + " y=" + me.getY() + " scaffold=" + host.scaffoldItem());
                }
            } else if (me.getY() >= host.pillarBase().getY() + 1.0 && level().getBlockState(host.pillarBase()).canBeReplaced()) {
                String id = host.scaffoldItem();
                boolean placed = host.placeScaffold(host.pillarBase(), id);
                if (placed && id != null) host.approachPlaced().put(host.pillarBase().immutable(), id);
                host.dbg("pillar place base=" + host.pillarBase().toShortString() + " y=" + me.getY() + " placed=" + placed);
                if (placed) { host.noteProgress(); host.pillarBase(null); }
                // Refused (body still overlaps base cell early in jump): keep base, retry higher.
            } else if (me.onGround() && me.getY() < host.pillarBase().getY() + 0.5 && me.tickCount - host.pillarSince() <= 30) {
                // Re-trigger jump while still grounded (e.g., vanilla 10-tick noJumpDelay after landing).
                me.getJumpControl().jump();
            } else if (me.tickCount - host.pillarSince() > 30) {
                host.dbg("pillar timeout base=" + host.pillarBase().toShortString() + " y=" + me.getY() + " onGround=" + me.onGround());
                host.pillarBase(null); // jump went nowhere
            }
            return;
        }
        if (next[0] == prev[0] && next[2] == prev[2] && next[1] == prev[1] - 1 && !me.isInWater()
                && solid(nextPos)) {
            // Never dig straight down through our own floor (lava/cave/long fall unseen
            // below). The planner has no such move on land; in water it is a dive.
            // A vertical step into an open/swimmable cell mines nothing: it is the
            // planner's swim-down node, and refusing it because the body at the
            // surface is not counted in water banned the retrieve target for 5m
            // (dev segment 51324405446, fingerprint water/water/andesite).
            host.skipApproach(work, "refusing dig-straight-down step to " + nextPos.toShortString());
            return;
        }
        // Step-up from off-centre: body drifted outside the prev cell (passedClearNode
        // radius) and hopping diagonally presses it into the scaffold corner forever
        // (dragon arena 51289659793 prev31,70,21 exact30.56,70,21.20). Centre on the
        // prev node first, as the pillar step does, then hop.
        if (next[1] == prev[1] + 1 && !me.isInWater()
                && Math.hypot(me.getX() - (prev[0] + 0.5), me.getZ() - (prev[2] + 0.5)) > 0.6
                && Math.abs(me.getY() - prev[1]) < 0.6) {
            me.getNavigation().stop();
            me.getMoveControl().setWantedPosition(prev[0] + 0.5, prev[1], prev[2] + 0.5, 0.7);
            return;
        }
        // Horizontal step: dig the cells the body passes through, place a floor if the step
        // crosses air, then walk (hopping up a step).
        List<BlockPos> dig = new ArrayList<>();
        dig.add(nextPos);
        dig.add(nextPos.above());
        if (next[1] == prev[1] + 1) dig.add(new BlockPos(prev[0], prev[1] + 2, prev[2]));
        if (next[1] == prev[1] - 1) dig.add(new BlockPos(next[0], prev[1] + 1, next[2]));
        if (me.onClimbable()) {
            BlockPos blocker = headroomBlocker();
            if (blocker != null && !blocker.equals(work) && !host.unsafe(blocker)) {
                if (host.mineCell(blocker)) host.noteProgress();
                return;
            }
        }
        // Support-before-dig, as in digCells: exhaust a falling column over the
        // next node from beside it before mining the cells supporting it or
        // stepping in. Clearing only after the dig loop let the column fall
        // into the head cell and the route climb the fallen sand, suffocating
        // en route (arena run 51219208696 health 20->14, inWallTicks=15).
        if (host.clearFalling(nextPos)) { host.holdPosition(); return; }
        for (BlockPos cell : dig) {
            if (cell.equals(work)) continue; // the plan never digs the target itself
            if (isScaffold(cell)) continue; // own scaffold: step on/over, never mine it back
            if (level().getBlockState(cell).is(BlockTags.CLIMBABLE)) continue; // climb through, never mine the ladder
            if (solid(cell)) {
                if (host.mineCell(cell)) host.noteProgress();
                // Press forward while mining, the way a player tunnels: collision holds
                // the body at the wall, and the step into the opened cell starts from
                // motion instead of a standstill. Falling columns already returned
                // above with holdPosition, so this never presses under a column.
                Vec3 aim = laneEntryTarget(prev, next, c);
                me.getMoveControl().setWantedPosition(aim.x, aim.y, aim.z, 0.6);
                return;
            }
        }
        BlockPos floor = nextPos.below();
        // Stepping/swimming into water is a planned swim move now, not a refusal:
        // the planner priced the swim cells and the executor steers through them.
        boolean swimStep = level().getFluidState(nextPos).is(net.minecraft.tags.FluidTags.WATER)
                || level().getFluidState(nextPos.above()).is(net.minecraft.tags.FluidTags.WATER);
        // Dry node over water floor: place scaffold into the water (never lava)
        // so the exit step has a floor top at surface level to mount. Excluding
        // fluid floors left the body bobbing under the node, scaffold unplaced
        // (swim-exit arena 51266205047 node 8,-57 floor 8,-58 water).
        if (!swimStep && !solid(floor) && level().getBlockState(floor).canBeReplaced()
                && (level().getFluidState(floor).isEmpty()
                    || level().getFluidState(floor).is(net.minecraft.tags.FluidTags.WATER))) {
            String id = host.scaffoldItem();
            if (id == null) { placementNeeded(work); return; }
            // Standing at the edge of the previous cell, our body overlaps the floor cell and
            // placeScaffold's own-body guard refuses it -- silently, every tick, so the step
            // wedged, replanned the same route, and the job timed out into the same replan
            // (7-log tree: exact x=3.80, floor at 4,-60,5, top two logs never reached).
            // Step back to the previous node's centre, then place.
            if (me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(floor))) {
                if (floor.getX() == prev[0] && floor.getY() == prev[1] && floor.getZ() == prev[2]) {
                    host.skipApproach(work, "scaffold floor overlaps previous node " + floor.toShortString());
                    return;
                }
                host.event("approach", "followApproach", "step-back", floor, "body overlaps scaffold floor cell");
                me.getNavigation().stop();
                // Fallen below route level: stepping back is a step up, needs the
                // hop -- without it the body presses against the scaffold floor
                // side until the wedge detector replans the same route
                // (bridge-to-log run 51284996740, body 69,-56 node 70,-55).
                if (prev[1] > me.getY() + 0.5 && me.onGround()) me.getJumpControl().jump();
                me.getMoveControl().setWantedPosition(prev[0] + 0.5, prev[1], prev[2] + 0.5, 0.7);
                return;
            }
            if (host.placeScaffold(floor, id)) { host.approachPlaced().put(floor.immutable(), id); host.noteProgress(); }
            else host.skipApproach(work, "scaffold placement refused at " + floor.toShortString());
            return;
        }
        if (host.clearFalling(nextPos)) return; // never step under a gravel/sand column
        me.getNavigation().stop();
        if (next[1] > me.getY() + 0.5 && me.onGround()) me.getJumpControl().jump();
        // Do not jump-float against overhanging 2-high ceilings or tunnel lips (including
        // diagonal corners above maxY), which pins the 1.8-tall hitbox in flooded caves.
        boolean swimStepForMove = level().getFluidState(nextPos).is(net.minecraft.tags.FluidTags.WATER)
                || level().getFluidState(nextPos.above()).is(net.minecraft.tags.FluidTags.WATER);
        if (me.isInWater()) {
            boolean wantUp = next[1] > me.getY() + 0.1;
            boolean duckCeiling = swimStepForMove && next[1] <= me.getY() - 0.15 && headroomBlocker() != null;
            if (duckCeiling) {
                me.setDeltaMovement(me.getDeltaMovement().x, Math.min(me.getDeltaMovement().y, -0.08), me.getDeltaMovement().z);
            } else if (wantUp || (!solid(nextPos.above(2)) && !solid(me.blockPosition().above(2))
                    && headroomBlocker() == null && next[1] >= me.getY() - 0.3)) {
                me.getJumpControl().jump();
            }
        }
        // Fluid execution: string-pull the route. Over clear nodes (no dig, no place,
        // solid floor -- read off the plan itself) steer for the farthest node whose
        // sampled corridor from the body is open, instead of stop-starting at every
        // cell centre. Turns and single steps are fine when the corridor proves the
        // line is clear; a blocked corridor shortens the pull, which replaces the old
        // straight-and-aligned restriction that wedged on corners (nav-perf
        // wall/traverse40). Sprint the run the way a player would, sprint-jumping
        // clear level stretches; the companion has no hunger to spend, so terrain
        // priced by the plan is what gates speed.
        int maxEnd = host.approachIndex();
        while (maxEnd + 1 < host.approachNodes().size() && maxEnd - host.approachIndex() < 12) {
            int[] a = host.approachNodes().get(maxEnd), b = host.approachNodes().get(maxEnd + 1);
            // Level only: string-pulling at speed across step-up bridge nodes
            // overshot the edge into lava beside the route (seed 63, died at
            // 13.87,-56.45,3.18). Steps keep the careful single-cell step.
            if (b[1] != a[1]) break;
            BlockPos bp = new BlockPos(b[0], b[1], b[2]);
            if (solid(bp) || solid(bp.above()) || !solid(bp.below())
                    || !level().getFluidState(bp).isEmpty()) break;
            maxEnd++;
        }
        int runEnd = host.approachIndex();
        // The step into the next node must itself be level to pull through it.
        for (int e = next[1] == prev[1] ? maxEnd : host.approachIndex(); e > host.approachIndex(); e--) {
            if (corridorClear(host.approachNodes().get(e))) { runEnd = e; break; }
        }
        int run = runEnd - host.approachIndex();
        boolean nextClear = !solid(nextPos) && !solid(nextPos.above()) && solid(nextPos.below());
        if (run >= 1) {
            int[] far = host.approachNodes().get(runEnd);
            boolean sprint = run >= 2 && !me.isInWater();
            host.setSprintWanted(sprint);
            // No sprint-jump: measured slower than grounded sprint in this executor
            // (long500 2154t jumping vs 1546t grounded, runs 51242113091/51209227655);
            // the arc plus move-control steering loses what the jump gains.
            me.getMoveControl().setWantedPosition(far[0] + 0.5, far[1], far[2] + 0.5, 1.0);
        } else {
            host.setSprintWanted(false);
            // Swim-exit: mounting a dry node whose floor top is above the water
            // surface needs momentum + swim jump, like a player exiting water.
            // At careful 0.7 the body bobs beside the scaffold/bank top forever
            // and replans the identical route (nav seed2, arena 51258345676).
            boolean swimExit = me.isInWater() && !swimStep && next[1] > me.getY() - 0.5;
            // Dry step-up onto a scaffold floor is the same mount: at 0.7 the
            // body jumps pressed against the scaffold side and never gets on
            // top (bridge-to-log run 51286127823, body 5,-56 node 6,-55).
            boolean stepUp = next[1] > me.getY() + 0.5;
            // Pressed against the step with no run-up, jump cycles in place with
            // zero horizontal motion (bridge-to-log run 51288644230, exact
            // 5.70,-55.98 pressed at scaffold edge x=6.0). Back to the previous
            // node's centre first, then charge the step like a player.
            double nodeFlat = Math.hypot(me.getX() - c.x, me.getZ() - c.z);
            double prevFlat = Math.hypot(me.getX() - (prev[0] + 0.5), me.getZ() - (prev[2] + 0.5));
            if (stepUp && !me.isInWater() && nodeFlat < 1.1 && prevFlat > 0.4) host.approachBackingUp(true);
            if (host.approachBackingUp()) {
                if (prevFlat < 0.35 || !stepUp) host.approachBackingUp(false);
                else {
                    if (prev[1] > me.getY() + 0.5 && me.onGround()) me.getJumpControl().jump();
                    me.getMoveControl().setWantedPosition(prev[0] + 0.5, prev[1], prev[2] + 0.5, 1.0);
                    return;
                }
            }
            boolean swimDown = swimStep && me.isInWater() && next[1] < me.getY() - 0.5;
            if (swimDown) {
                host.setSprintWanted(true); me.getLookControl().setLookAt(c.x, c.y, c.z);
                // Wanted-Y alone does not dive a buoyant fake player (audit 2
                // flooded pocket, body held at y=-52.80 over node -54);
                // Survivor's swim-down applies downward velocity directly.
                me.setDeltaMovement(me.getDeltaMovement().x, -0.15, me.getDeltaMovement().z);
            }
            Vec3 aim = laneEntryTarget(prev, next, c);
            double spd = !aim.equals(c) ? 1.0 : (swimExit || stepUp || swimDown ? 1.2 : nextClear || swimStep ? 1.0 : 0.7);
            me.getMoveControl().setWantedPosition(aim.x, aim.y, aim.z, spd);
        }
    }

    /**
     * When entering {@code next} cardinally while still on the {@code prev} side and laterally
     * overlapping a solid flank beside {@code next} (e.g. water current pushing into a tunnel corner),
     * align laterally into {@code next}'s lane on {@code prev} before pushing forward into the wall.
     */
    private Vec3 laneEntryTarget(int[] prev, int[] next, Vec3 c) {
        int mdx = next[0] - prev[0], mdz = next[2] - prev[2];
        if (mdx == 0 && mdz != 0 && me.getBlockZ() != next[2] && Math.abs(me.getX() - c.x) > 0.18) {
            int sx = me.getX() < c.x ? next[0] - 1 : next[0] + 1;
            BlockPos flank = new BlockPos(sx, next[1], next[2]);
            if (solid(flank) || solid(flank.above())) return new Vec3(c.x, prev[1], prev[2] + 0.5);
        }
        if (mdz == 0 && mdx != 0 && me.getBlockX() != next[0] && Math.abs(me.getZ() - c.z) > 0.18) {
            int sz = me.getZ() < c.z ? next[2] - 1 : next[2] + 1;
            BlockPos flank = new BlockPos(next[0], next[1], sz);
            if (solid(flank) || solid(flank.above())) return new Vec3(prev[0] + 0.5, prev[1], c.z);
        }
        return c;
    }

    public boolean corridorClear(int[] node) {
        double x0 = me.getX(), y0 = me.getY(), z0 = me.getZ();
        double x1 = node[0] + 0.5, y1 = node[1], z1 = node[2] + 0.5;
        double dist = Math.hypot(x1 - x0, z1 - z0);
        int steps = Math.max(1, (int) Math.ceil(dist / 0.25));
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            double x = x0 + (x1 - x0) * t, y = y0 + (y1 - y0) * t, z = z0 + (z1 - z0) * t;
            BlockPos feet = BlockPos.containing(x, y + 0.1, z);
            if (solid(feet) || solid(feet.above())) return false;
            // Floor within one step below the line: a drop or gap on the line means the
            // pull would steer over air the plan intended to bridge or step around.
            if (!solid(feet.below()) && !solid(feet.below(2))) return false;
            // No fluid under the line either: floor two below with lava between
            // steered the body over a lava canopy it then fell into (seed 63,
            // run 51243071554, died of lava at 12.40,-56.63,6.70).
            if (!level().getFluidState(feet).isEmpty()
                    || !level().getFluidState(feet.below()).isEmpty()
                    || !level().getFluidState(feet.below(2)).isEmpty()) return false;
        }
        return true;
    }

    private boolean isWalledTurn(int idx) {
        var nodes = host.approachNodes();
        if (nodes == null || idx <= 0 || idx + 1 >= nodes.size()) return false;
        int[] pv = nodes.get(idx - 1), node = nodes.get(idx), nx = nodes.get(idx + 1);
        int dx1 = node[0] - pv[0], dz1 = node[2] - pv[2];
        int dx2 = nx[0] - node[0], dz2 = nx[2] - node[2];
        if (dx1 * dz2 == dz1 * dx2) return false;
        BlockPos c1 = new BlockPos(pv[0], node[1], nx[2]);
        BlockPos c2 = new BlockPos(nx[0], node[1], pv[2]);
        return solid(c1) || solid(c1.above()) || solid(c2) || solid(c2.above());
    }

    public boolean arrived(int[] node) {
        // On the ground at the node: mid-jump the feet cell passes through the pillar node
        // before the block is placed, and counting that would abandon the pillar half-built.
        // In water there is no ground: closeness to the swim node is arrival.
        // Dry node: must actually stand on it. In-water closeness counted a dry
        // placed-floor node passed while bobbing beside it, advancing the route
        // to an unmountable next node (swim-exit arena 51262094614 index3).
        BlockPos np0 = new BlockPos(node[0], node[1], node[2]);
        boolean swimNode = level().getFluidState(np0).is(net.minecraft.tags.FluidTags.WATER)
                || level().getFluidState(np0.above()).is(net.minecraft.tags.FluidTags.WATER);
        boolean climbNode = level().getBlockState(np0).is(BlockTags.CLIMBABLE)
                || level().getBlockState(np0.below()).is(BlockTags.CLIMBABLE);
        if (!me.onGround() && !(swimNode && me.isInWater()) && !(climbNode && me.onClimbable())) return false;
        // Sand/gravel in feet or head is not arrival: the column is still falling
        // through the node and counting it steps the body into the pile.
        BlockPos np = new BlockPos(node[0], node[1], node[2]);
        if (level().getBlockState(np).getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                || level().getBlockState(np.above()).getBlock() instanceof net.minecraft.world.level.block.FallingBlock)
            return false;
        // Walled turn (e.g. 5,-52,2 -> 6,-52,2 -> 6,-52,3 with stone at 5,-52,3):
        // entering the cell only to x=6.01 leaves the 0.30 half-width overlapping the
        // wall beside the next node. Require 0.18 centering on walled turns first.
        if (isWalledTurn(host.approachIndex())) {
            return Math.abs(me.getY() - node[1]) < 0.6
                    && Math.abs(me.getX() - (node[0] + 0.5)) <= 0.18
                    && Math.abs(me.getZ() - (node[2] + 0.5)) <= 0.18;
        }
        BlockPos feet = BlockPos.containing(me.getX(), me.getY() + 0.5, me.getZ());
        if (feet.getX() == node[0] && feet.getY() == node[1] && feet.getZ() == node[2]) return true;
        return Math.abs(me.getY() - node[1]) < 0.6
                && Math.hypot(me.getX() - (node[0] + 0.5), me.getZ() - (node[2] + 0.5)) < 0.45;
    }

    public boolean passedClearNode(int[] node) {
        // Clear means clear: radius alone advanced past a node still full of
        // fallen sand (body at its edge), and the executor then only dug the
        // following node's cells while the body stayed blocked by this one
        // (arena run 51227517686 node=9 index7/17, x8 feet/head=sand).
        BlockPos np = new BlockPos(node[0], node[1], node[2]);
        boolean swimNode = level().getFluidState(np).is(net.minecraft.tags.FluidTags.WATER)
                || level().getFluidState(np.above()).is(net.minecraft.tags.FluidTags.WATER);
        // Floor must exist too: radius alone counted a bridge node passed from
        // the previous node, skipping its scaffold floor placement; the body
        // then fell through the missing floor and wedged against the next
        // node's floor (bridge-to-log run 51290834578, route 4,-55/5,-55/6,-55,
        // floors placed at 4 and 6 but never 5).
        BlockPos feet = me.blockPosition();
        if (feet.getX() != np.getX() && feet.getZ() != np.getZ()) {
            // Never skip across a blocked orthogonal corner when approaching diagonally.
            BlockPos cx = new BlockPos(np.getX(), np.getY(), feet.getZ());
            BlockPos cz = new BlockPos(feet.getX(), np.getY(), np.getZ());
            if (solid(cx) || solid(cx.above()) || solid(cz) || solid(cz.above())) return false;
        }
        return (me.onGround() || (swimNode && me.isInWater())) && Math.abs(me.getY() - node[1]) < 0.6
                && !solid(np) && !solid(np.above()) && (swimNode || solid(np.below()))
                && Math.hypot(me.getX() - (node[0] + 0.5), me.getZ() - (node[2] + 0.5)) < 0.70;
    }

    public void placementNeeded(BlockPos work) {
        if (host.restocking()) {
            // Walking to a scaffold source must never bridge or trigger nested restock; replan digging only.
            BlockPos keep = host.approachTarget();
            int replans = host.approachReplans();
            host.clearApproach("restocking: replanning digging only");
            host.approachTarget(keep);
            host.approachReplans(replans);
            host.approachRestockTried(true);
            host.startApproach(work, false);
            return;
        }
        if (!host.approachRestockTried() && me.tickCount >= host.restockBlockedUntil()) {
            host.approachRestockTried(true);
            host.restocking(true);
            host.restockWant(Math.min(64, Math.max(RESTOCK, host.approachPlacements() + 4)));
            host.dbg("approach needs blocks to place: collecting " + host.restockWant());
            host.clearApproach("restocking scaffold blocks");
            host.navPlanTarget(null);
            return;
        }
        host.dbg("no blocks to place and none to collect: replanning to " + work.toShortString() + " digging only");
        BlockPos keep = host.approachTarget();
        int replans = host.approachReplans();
        host.clearApproach("no scaffold blocks to place: replanning digging only");
        host.approachTarget(keep);
        host.approachReplans(replans);
        host.approachRestockTried(true);
        host.startApproach(work, false);
    }

    private boolean isBurnHazard(BlockPos p) {
        if (me.fireImmune() || me.hasEffect(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE)) return false;
        BlockState s = level().getBlockState(p);
        if (s.getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock) return true;
        if (s.getBlock() instanceof net.minecraft.world.level.block.CampfireBlock
                && s.getValue(net.minecraft.world.level.block.CampfireBlock.LIT)) return true;
        return level().getBlockState(p.below()).is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK);
    }

    public ApproachPath.VoxelWorld voxelWorld(BlockPos work) {
        Set<BlockPos> own = new HashSet<>(host.scaffold()); own.addAll(host.transitScaffold());
        Map<Long, Double> clearCache = new HashMap<>(), supportCache = new HashMap<>();
        BlockPos startPos = me.blockPosition();
        boolean standingInHazard = isBurnHazard(startPos);
        double mineSpeed = Math.max(0.1, host.miningSpeed());
        return new ApproachPath.VoxelWorld() {
            private long key(int x, int y, int z) { return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF); }

            @Override public double clearCost(int x, int y, int z) {
                return clearCache.computeIfAbsent(key(x, y, z), k -> {
                    BlockPos p = new BlockPos(x, y, z);
                    if (p.equals(work)) return INF; // never dig the target as a passage
                    BlockState s = level().getBlockState(p);
                    // Water is swimmable (priced by ApproachPath swim cost), lava never is.
                    // Fluid=INF forced escapePool/swim/wayToAir patches around every pool
                    // and flooded cave (audit rows 2/16/28/29).
                    if (s.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) return INF;
                    // Portal blocks teleport: never a free passage cell unless the
                    // goal is portal travel itself (dragon arena run 51283612736:
                    // goto route crossed exit portal, respawn failed in overworld).
                    if (!portalTravelling() && (s.is(net.minecraft.world.level.block.Blocks.END_PORTAL)
                            || s.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL))) return INF;
                    if (!s.getFluidState().isEmpty()) return 0.0;
                    if (s.is(BlockTags.CLIMBABLE)) return 0.0; // passable climb route, never dug as passage
                    var shape = s.getCollisionShape(level(), p);
                    if (shape.isEmpty()) return 0.0;
                    // Decor at or below step height (candle, carpet, pressure
                    // plate) is walked over, not dug or stepped onto as a
                    // node: segment 51351818595 routed step-up onto a candle
                    // node the executor could never centre on, replanning the
                    // identical approach x1336.
                    if (shape.bounds().maxY <= 0.6) return 0.0;
                    float hardness = s.getDestroySpeed(level(), p);
                    if (hardness < 0 || s.hasBlockEntity()) return INF;
                    if (!host.mayBreak(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString())) return INF;
                    if (host.unsafe(p)) return INF; // lava in or beside the cell would flow into the dig
                    // Own scaffold is route infrastructure, never a passage to
                    // dig through: pricing it +24 still routed through it and
                    // the executor placed/mined the same cell x78-3610
                    // (segments 51380627413, 51416434302). Forbid it; routes
                    // go over or around.
                    if (own.contains(p)) return INF;
                    // Price actual carried-tool destroySpeed in ticks; forbid unharvestable
                    // wrong-tool blocks that exceed the step timeout (e.g. obsidian without
                    // diamond pickaxe) so A* walks around rather than chewing into a detour.
                    net.minecraft.world.item.ItemStack tool = host.bestToolFor(s);
                    float speed = tool.isEmpty() ? 1.0f : Math.max(1.0f, tool.getDestroySpeed(s));
                    boolean correct = !s.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(s);
                    double perTick = hardness == 0 ? 1.0 : speed / hardness / (correct ? 30.0 : 100.0) * mineSpeed;
                    if (perTick <= 0) return INF;
                    double ticks = Math.max(1.0, 1.0 / perTick);
                    if (!correct && ticks > 600.0) return INF;
                    double cost = 2.0 + ticks;
                    // Mining adjacent blocks while standing in fire/magma keeps the body in
                    // the hazard cell for the mining duration: price HAZARD_COST per tick so
                    // exiting to an open safe cell always beats mining in place.
                    if (standingInHazard
                            && Math.abs(x - startPos.getX()) <= 2 && Math.abs(z - startPos.getZ()) <= 2
                            && y >= startPos.getY() - 1 && y <= startPos.getY() + 2) {
                        cost += ApproachPath.HAZARD_COST * ticks;
                    }
                    if (s.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
                        // Falling blocks refill the hole and suffocate: price the whole
                        // column above, not one block, so routes go around/under a
                        // sand/gravel column instead of climbing into it (segments
                        // run 51208549097: 5 inWall deaths; arena health 20->16).
                        int column = 0;
                        for (int dy = 1; dy <= 8; dy++)
                            if (level().getBlockState(p.above(dy)).getBlock() instanceof net.minecraft.world.level.block.FallingBlock) column++;
                            else break;
                        cost += 6 + 8.0 * column;
                    }
                    return cost;
                });
            }

            @Override public double supportCost(int x, int y, int z) {
                return supportCache.computeIfAbsent(key(x, y, z), k -> {
                    BlockPos floor = new BlockPos(x, y - 1, z);
                    BlockState s = level().getBlockState(floor);
                    var shape = s.getCollisionShape(level(), floor);
                    if (!shape.isEmpty()) {
                        // Fences/walls/gates are 1.5 blocks tall: cannot jump up onto y+1 over them.
                        if (shape.bounds().maxY > 1.0) return INF;
                        // Standing on sand/gravel: the floor itself can fall away.
                        return s.getBlock() instanceof net.minecraft.world.level.block.FallingBlock ? 12.0 : 0.0;
                    }
                    if (!s.canBeReplaced() || s.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) return INF;
                    for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values())
                        if (level().getFluidState(floor.relative(d)).is(net.minecraft.tags.FluidTags.LAVA)) return INF;
                    return 4.0; // bridge/pillar block placed into air (or water) beside no lava
                });
            }

            @Override public boolean needsPlacement(int x, int y, int z) {
                if (swimAt(x, y, z) || swimAt(x, y + 1, z)) return false; // buoyancy, not a placed block
                double support = supportCost(x, y, z);
                return support > 0 && !Double.isInfinite(support);
            }

            @Override public boolean swimAt(int x, int y, int z) {
                return level().getFluidState(new BlockPos(x, y, z)).is(net.minecraft.tags.FluidTags.WATER);
            }

            @Override public boolean climbAt(int x, int y, int z) {
                return level().getBlockState(new BlockPos(x, y, z)).is(BlockTags.CLIMBABLE);
            }

            @Override public boolean portalAt(int x, int y, int z) {
                Block b = level().getBlockState(new BlockPos(x, y, z)).getBlock();
                return b instanceof net.minecraft.world.level.block.NetherPortalBlock
                        || b instanceof net.minecraft.world.level.block.EndPortalBlock;
            }

            @Override public boolean hazardAt(int x, int y, int z) {
                return isBurnHazard(new BlockPos(x, y, z));
            }
        };
    }

    /** Nearest standable cell within reach of {@code target} with an unobstructed line of sight to it, or null. */
    public BlockPos unobstructedStandSpot(BlockPos target) {
        if (target == null) return null;
        double eyeH = me.getEyeHeight();
        Vec3 targetCenter = Vec3.atCenterOf(target);
        BlockPos here = me.blockPosition();
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dy = -3; dy <= 2; dy++) for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
            m.set(target.getX() + dx, target.getY() + dy, target.getZ() + dz);
            if (m.equals(here) || m.below().equals(target) || m.equals(target)) continue;
            if (!open(m) || !open(m.above()) || !solid(m.below())) continue;
            if (skipBlocked(m)) continue;
            Vec3 eye = new Vec3(m.getX() + 0.5, m.getY() + eyeH, m.getZ() + 0.5);
            if (eye.distanceToSqr(targetCenter) > REACH_SQ - 0.5) continue;
            var hit = level().clip(new net.minecraft.world.level.ClipContext(eye, targetCenter,
                    net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, me));
            if (hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK && !hit.getBlockPos().equals(target)) continue;
            double d = m.distSqr(here);
            if (d < bestD) { bestD = d; best = m.immutable(); }
        }
        return best;
    }

    public BlockPos obstruction(BlockPos t) {
        var hit = level().clip(new net.minecraft.world.level.ClipContext(me.getEyePosition(), Vec3.atCenterOf(t),
                net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, me));
        if (hit.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK || hit.getBlockPos().equals(t)) return null;
        BlockPos p = hit.getBlockPos(); BlockState st = level().getBlockState(p);
        if (st.isAir() || st.getDestroySpeed(level(), p) < 0 || !host.mayBreak(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString())) return null;
        return p;
    }


    private void preferRockStairHeading(BlockPos p) {
        BlockPos ahead = p.relative(host.pdir()).below();
        if (naturalFloor(ahead)) return;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos floor = p.relative(d).below();
            if (naturalFloor(floor)) { host.pdir(d); return; }
        }
        // Outside the rock on a scaffold stair: head back toward the highest nearby ground.
        net.minecraft.core.Direction toward = null;
        int best = Integer.MIN_VALUE;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            int h = Integer.MIN_VALUE;
            for (int step = 1; step <= 12; step++) {
                int x = p.getX() + d.getStepX() * step, z = p.getZ() + d.getStepZ() * step;
                if (!level().hasChunk(x >> 4, z >> 4)) break;
                h = Math.max(h, level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1);
            }
            if (h > best) { best = h; toward = d; }
        }
        if (toward != null && best > p.getY() + 2) host.pdir(toward);
    }

    private boolean naturalFloor(BlockPos floor) {
        return solid(floor) && !host.scaffold().contains(floor);
    }

    public boolean stairDown(BlockPos p) {
        // A descending scaffold stair built off the edge of raised ground walks
        // away from the rock (shoreline iron: bridge north to z=-8, then the
        // climb back up the stair wedges). Prefer a heading whose landing floor
        // is natural solid ground, so the stair goes down inside the massif.
        preferRockStairHeading(p);
        BlockPos a = p.relative(host.pdir());
        var cells = java.util.List.of(a.above(), a, a.below());
        NavigationHost.Dig r = host.digCells(cells, a.below());
        if (r == NavigationHost.Dig.DONE) { host.incProspectAdvances(); host.torchIfDark(p); host.stairBlockedDirs().clear(); host.stairDumped(false); }
        else if (r == NavigationHost.Dig.BLOCKED) { host.dbg("stair blocked at " + a.toShortString() + " heading " + host.pdir() + ": " + host.lastBlockedReason()); host.noteStairBlocked(p, host.pdir(), cells, a.below()); host.pdir(host.pdir().getClockWise()); host.incProspectBlocked(); }
        return true;
    }

    public boolean stairUp(BlockPos p) {
        BlockPos a = p.relative(host.pdir());
        // p.above(2) is the room our own head needs to hop onto the step: without clearing
        // it the hop bounces under the ceiling forever, wedged at one spot rotating
        // directions (diamond gear run 50743225561, 0,-42,-146, onGround bouncing).
        // The escape staircase already clears it; prospecting stair-up did not.
        var cells = java.util.List.of(p.above(2), a.above(), a.above(2));
        NavigationHost.Dig r = host.digCells(cells, a.above());
        if (r == NavigationHost.Dig.DONE) { host.incProspectAdvances(); host.torchIfDark(p); host.stairBlockedDirs().clear(); host.stairDumped(false); }
        else if (r == NavigationHost.Dig.BLOCKED && host.digBlockedOverhead()) {
            // Falling/fluid over our own head cell: rotating under the same
            // pocket changes nothing (segment 51368828185, relocate x105).
            // Tunnel sideways out from under it, as the escape staircase
            // does; only a blocked side tunnel turns the heading.
            NavigationHost.Dig side = host.digCells(java.util.List.of(a, a.above()), a);
            if (side == NavigationHost.Dig.DONE) { host.incProspectAdvances(); host.torchIfDark(p); }
            else if (side == NavigationHost.Dig.BLOCKED) { host.dbg("stair up blocked at " + a.toShortString() + " heading " + host.pdir() + ": " + host.lastBlockedReason()); host.noteStairBlocked(p, host.pdir(), cells, a.above()); host.pdir(host.pdir().getClockWise()); host.incProspectBlocked(); }
        }
        else if (r == NavigationHost.Dig.BLOCKED) { host.dbg("stair up blocked at " + a.toShortString() + " heading " + host.pdir() + ": " + host.lastBlockedReason()); host.noteStairBlocked(p, host.pdir(), cells, a.above()); host.pdir(host.pdir().getClockWise()); host.incProspectBlocked(); }
        return true;
    }

    public boolean branch(BlockPos p) {
        if (host.prospectCursor() == null) { host.prospectCursor(p); host.prospectCyc(0); host.prospectK(0); branchStepPos = null; }
        // p is me.blockPosition() and f is p.relative(d), so me.blockPosition().equals(f) was
        // always false; check arrival at the previously dug target cell instead.
        if (branchStepPos != null && p.equals(branchStepPos)) {
            branchStepPos = null;
            host.incProspectK();
            host.incProspectAdvances();
            host.torchIfDark(p);
        }
        boolean spine = host.prospectCyc() == 0, left = host.prospectCyc() == 1, right = host.prospectCyc() == 3, back = host.prospectCyc() == 2 || host.prospectCyc() == 4;
        net.minecraft.core.Direction d = spine ? host.pdir() : left ? host.pdir().getCounterClockWise() : host.pdir().getClockWise();
        int len = spine ? 3 : 12;
        if (back) {
            branchStepPos = null;
            Vec3 c = Vec3.atBottomCenterOf(host.prospectCursor());
            if (me.position().distanceToSqr(c) < 2.5) { host.prospectCyc((host.prospectCyc() + 1) % 5); host.prospectK(0); return true; }
            if (me.getNavigation().isDone() && !me.getNavigation().moveTo(c.x, c.y, c.z, 1.0)) me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 1.0);
            return true;
        }
        if (host.prospectK() >= len) {
            branchStepPos = null;
            if (spine) host.prospectCursor(p);
            host.prospectCyc((host.prospectCyc() + 1) % 5); host.prospectK(0); host.dbg("branch segment done; next " + host.prospectCyc());
            return true;
        }
        BlockPos f = p.relative(d);
        if (level().getBlockState(f).isAir() && level().getBlockState(f.above()).isAir()
                && level().canSeeSky(f)) {
            branchStepPos = null;
            me.getNavigation().stop();
            host.dbg("tunnel exited to open air at " + f.toShortString() + " heading " + d + " (segment " + host.prospectCyc() + ")");
            host.incProspectBlocked();
            if (spine) {
                net.minecraft.core.Direction next = host.pdir().getClockWise();
                for (net.minecraft.core.Direction cand : new net.minecraft.core.Direction[]{
                        host.pdir().getClockWise(), host.pdir().getCounterClockWise(), host.pdir().getOpposite()}) {
                    BlockPos c = p.relative(cand);
                    if (!level().getBlockState(c).isAir() || !level().canSeeSky(c)) { next = cand; break; }
                }
                host.pdir(next);
            } else host.prospectK(len);
            return true;
        }
        NavigationHost.Dig r = host.digCells(java.util.List.of(f, f.above()), f);
        if (r == NavigationHost.Dig.DONE) {
            // Already-air cave cells are DONE instantly: must actually step in,
            // else segments complete in place (diamond run 51023795278).
            branchStepPos = f;
            me.getMoveControl().setWantedPosition(f.getX() + 0.5, f.getY(), f.getZ() + 0.5, 1.2);
        }
        else if (r == NavigationHost.Dig.BLOCKED) {
            branchStepPos = null;
            host.dbg("tunnel blocked at " + f.toShortString() + " heading " + d + " (segment " + host.prospectCyc() + ")");
            host.incProspectBlocked();
            if (spine) host.pdir(host.pdir().getClockWise()); else host.prospectK(len); // a branch just ends; the spine turns
        }
        return true;
    }

    public boolean escapeCoolingDown() {
        return me.tickCount < escapeCooldownUntil && escapeCooldownAt != null
                && me.blockPosition().distSqr(escapeCooldownAt) <= 64;
    }

    public boolean ascend() {
        BlockPos p = me.blockPosition();
        // In water the way out is swimming, not pillaring: a walled stream reads as "below
        // ground" (the banks are the neighbouring columns), and escaping up pre-empts every
        // goal — the swim scenario sat in the current digging a staircase instead of delivering.
        // Only swim out when the water is open to the sky; an underground aquifer is not an
        // exit, and stopping escape there looped wander/escape at y=-11 forever (nether
        // branch run 50701169575, event ring escape/ascend stop in water).
        if (me.isInWater() && level().canSeeSky(me.blockPosition().above())) { host.escaping(false); escapeStair = false; host.pillarBase(null); host.detour(null); if (host.approachTarget() != null) host.clearApproach("escape ended in water"); host.event("escape", "ascend", "stop", null, "in water under sky: swimming out instead"); host.dbg("in water under sky: swimming out instead of escaping up"); return false; }
        int surface = host.surfaceAround();
        // Open sky and not enclosed is the escape goal met, whatever local heightmap
        // median says (inside a massif it reads the roof, so ground level outside
        // never counted as reached). But the bottom of an open shaft also sees sky
        // and is not enclosed overhead: walled in on every side well below the
        // surrounding ground is still underground (shaft arena run 51277802095,
        // ascend/mineStep looped x24, dirt never placed).
        if (host.surfaceHere()) { host.escaping(false); escapeStair = false; escapeRotations = 0; host.pillarBase(null); host.detour(null); host.scaffold().clear(); escapeBestY = Integer.MIN_VALUE; if (host.approachTarget() != null) host.clearApproach("escape reached surface"); host.event("escape", "ascend", "surface", null, "open sky at " + p.toShortString()); return false; }
        if (p.getY() >= surface && host.enclosedHere()) {
            // At surface height but roofed in (canopy/riverbank overhang, bow run
            // 50947131134): ascend declared surface, hunt re-entered escape, loop
            // x200 at one spot. Dig the roof out overhead like a player would.
            BlockPos roof = p.above(2);
            if (!level().getBlockState(roof).isAir() && host.mayChange(roof)) { host.noteProgress(); host.mineCell(roof); return true; }
            if (!level().canSeeSky(p.above()) && host.wanderLocal()) return true;
        }
        if (p.getY() > escapeBestY + 1) { escapeBestY = p.getY(); escapeProgressTick = me.tickCount; escapeRotations = 0; } // bobbing +1 is not progress
        else if (me.tickCount - escapeProgressTick > 2400 && escapeRotations < 4) {
            // One staircase direction wedged (blocked headroom, lava, a cave drop): turn and dig
            // the next way up instead of giving up escaping and wandering underground, which
            // re-entered the same wedge from a few blocks away for the whole milestone cap
            // (iron run 50623611546: escape give-up -> log wander -> escape, mining frozen).
            escapeRotations++;
            host.pdir(host.pdir().getClockWise());
            escapeStair = true; escapeProgressTick = me.tickCount; host.pillarBase(null); host.detour(null);
            host.event("escape", "ascend", "rotate", null, "no height for 2400 ticks; staircase rotation "
                    + escapeRotations + "/4 heading " + host.pdir() + " miningAt=" + host.miningAt());
            host.dbg("escape gained no height for 2400 ticks at " + p.toShortString() + ": rotating staircase " + host.pdir()
                    + " (" + escapeRotations + "/4)");
        }
        else if (me.tickCount - escapeProgressTick > 2400) {
            // Escaping pre-empts every goal; an escape that gains no height for two minutes
            // must not freeze the order for its whole cap. Give up escaping and let the
            // work proceed from here (prospecting digs its own way out anyway).
            host.dbg("escape gained no height for 2400 ticks at " + p.toShortString() + ": giving up escaping, resuming work"
                    + " pillarBase=" + host.pillarBase() + " miningAt=" + host.miningAt() + " mining=" + host.mining()
                    + " headroom=" + headroomBlocker() + " falling=" + host.fallingAbove(p.above(2))
                    + " scaffoldItem=" + host.scaffoldItem() + " station=" + host.station());
            host.event("escape", "ascend", "give-up", null, host.mining(), host.mining(),
                    "no height for 2400 ticks after " + escapeRotations + " rotations miningAt=" + host.miningAt()
                            + " headroom=" + headroomBlocker());
            host.escaping(false); escapeStair = false; escapeRotations = 0; host.pillarBase(null); host.detour(null); escapeBestY = Integer.MIN_VALUE;
            if (host.approachTarget() != null) host.clearApproach("escape gave up");
            escapeCooldownUntil = me.tickCount + 12000; escapeCooldownAt = p.immutable();
            return false;
        }
        else if (!escapeStair && me.tickCount - escapeProgressTick > 300) {
            // Pillaring in place (full nightly 50572617995: bouncing at one height until the server
            // watchdog killed the tick): dig a staircase out instead. Stay with the staircase until
            // the surface: alternating back to pillaring every 200 ticks switched the mining target
            // between the pillar roof and the stair cells, resetting mining progress each switch, so
            // neither ever finished and no height was ever gained (playthrough run 50595376330,
            // iron sword, 480s at y=49). Rotating direction on every completed step spiralled the
            // staircase back into its own shaft, so only a blocked step turns.
            host.event("escape", "ascend", "staircase", null, "pillaring gained no height for 300 ticks heading " + host.pdir());
            host.dbg("escape gained no height at y=" + p.getY() + ": digging a staircase " + host.pdir());
            escapeStair = true; escapeProgressTick = me.tickCount; host.pillarBase(null); host.detour(null);
        }
        // Escape movement is goto(surfaceCell) through unified navigation: the planner
        // costs pillar vs staircase vs tunnel vs swim in one plan. The hand staircase
        // remains only as fallback when no plan exists at all (bedrock/lava/protected),
        // proven per-arena before deletion (audit rows 16-17).
        BlockPos surfaceCell = escapeSurfaceCell(p, surface);
        if (surfaceCell != null && !skipBlocked(surfaceCell) && me.tickCount >= host.navPlanFailedUntil()) {
            host.detour(null);
            travelNav(surfaceCell, true); // escape preempts any committed path
            if (host.approachNodes() != null && host.approachPreemptive()
                    && host.approachTarget() != null && !skipBlocked(host.approachTarget())
                    && host.approachIndex() < host.approachNodes().size()) {
                host.noteProgress();
                return true;
            }
        }
        if (host.approachNodes() != null && !host.approachPreemptive()) {
            host.clearApproach("survival preemption: escape staircase");
            host.navPlanTarget(null);
        }
        if (escapeStair) { escapeStairStep(p); return true; }
        host.detour(null);
        escapeStairStep(p);
        return true;
    }

    public BlockPos escapeSurfaceCell(BlockPos p, int surface) {
        // Open shaft: the way out is up our own column to surrounding ground
        // level; the planner prices pillaring vs staircase in one plan. The
        // wide-median cell sent it tunnelling sideways through the dirt block,
        // wedging on the tunnel step (run 51281699069).
        if (surface > p.getY() + 2 && !shaftColumnOpenToSky(p, surface)) {
            BlockPos beside = shaftBesideRim(p, surface);
            if (beside != null && !skipBlocked(beside)) return beside;
        }
        if (surface > p.getY() && shaftColumnOpenToSky(p, surface)
                && (surface > p.getY() + 2 || shaftWallSides(p) >= 3)) {
            BlockPos top = new BlockPos(p.getX(), surface, p.getZ());
            if (open(top) && open(top.above())) {
                // Our own column top has no floor (the shaft is open beneath it): standing
                // there needs placed blocks, so empty-handed the exact goto had no route and
                // escape fell through to the outside cell at the bottom, tunnelling out
                // sideways at y=-59/-60 and never reaching the rim (shaft arenas, v2 sweep).
                // Aim at a standable rim cell beside the shaft mouth instead: pillaring up
                // the column with blocks, or a staircase carved up the wall without them.
                if ((solid(top.below()) || host.scaffoldItem() != null) && !skipBlocked(top)) return top;
                BlockPos rim = shaftRimCell(p, surface);
                if (rim != null && !skipBlocked(rim)) return rim;
                if (!skipBlocked(top)) return top;
            }
        }
        // Ground level from a wide heightmap median: inside a structure/canopy the
        // local median is the roof overhead, and goto(roof) mines through it for
        // thousands of ticks (water-headroom arena: surfaceAround=-53 inside a 5x5
        // massif, 4274t to surface). Wide median reads the terrain around it.
        int[] hs = new int[81]; int hi = 0;
        for (int dx = -16; dx <= 16; dx += 4) for (int dz = -16; dz <= 16; dz += 4)
            hs[hi++] = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    p.getX() + dx, p.getZ() + dz);
        Arrays.sort(hs);
        int ground = hs[hs.length / 2];
        BlockPos best = null; double bestD = Double.MAX_VALUE;
        for (int dx = -20; dx <= 20; dx++) for (int dz = -20; dz <= 20; dz++) {
            int x = p.getX() + dx, z = p.getZ() + dz;
            int y = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            if (y < ground - 2 || y > ground + 1) continue;
            BlockPos cell = new BlockPos(x, y, z);
            // The destination is somewhere else: in a shaft through a dirt block
            // the wide median is the flat ground around it and the nearest
            // in-band cell was the companion's own shaft cell -- goto nowhere,
            // staircase digs a side cell, ascend declares surface, loop
            // (run 51280101538). Tunnel out to a cell columns away instead.
            if (Math.abs(dx) + Math.abs(dz) < 3 && y <= p.getY() + 2) continue;
            if (!open(cell) || !open(cell.above()) || !level().canSeeSky(cell.above())) continue;
            if (skipBlocked(cell)) continue;
            double d = cell.distSqr(p);
            if (d < bestD) { bestD = d; best = cell; }
        }
        return best;
    }

    private int shaftWallSides(BlockPos p) {
        int blocked = 0;
        for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos s = p.relative(d);
            if (solid(s) || solid(s.above())) blocked++;
        }
        return blocked;
    }

    /** True when standing in (or carved into the wall of) an open shaft below surrounding ground. */
    public boolean inOpenShaft() {
        if (me.isInWater()) return false;
        BlockPos p = me.blockPosition();
        int surface = host.surfaceAround();
        // Partial-height blocks (mud 0.875, soul sand, farmland) put blockPosition() one below surface while feet stay at surface.
        if (me.getY() + 0.35 >= surface) return false;
        if (shaftColumnOpenToSky(p, surface) && shaftWallSides(p) >= 3) return true;
        return surface > p.getY() + 2 && !shaftColumnOpenToSky(p, surface) && shaftBesideRim(p, surface) != null;
    }

    /** Rim of an open shaft whose column is horizontally beside us, when we have dug into its wall. */
    private BlockPos shaftBesideRim(BlockPos p, int surface) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if (dx == 0 && dz == 0) continue;
            BlockPos n = new BlockPos(p.getX() + dx, p.getY(), p.getZ() + dz);
            if (!shaftColumnOpenToSky(n, surface) || shaftWallSides(n) < 3) continue;
            BlockPos top = new BlockPos(n.getX(), surface, n.getZ());
            if (!open(top) || !open(top.above())) continue;
            if (solid(top.below()) || host.scaffoldItem() != null) return top;
            BlockPos rim = shaftRimCell(n, surface);
            if (rim != null) return rim;
        }
        return null;
    }

    /** Open shaft: every cell of our own column from the head up past surrounding ground level is open. */
    private boolean shaftColumnOpenToSky(BlockPos p, int surface) {
        for (int y = p.getY() + 1; y <= surface + 1; y++)
            if (!open(new BlockPos(p.getX(), y, p.getZ()))) return false;
        return level().canSeeSky(new BlockPos(p.getX(), surface, p.getZ()));
    }

    /** Nearest standable cell on the rim of an open shaft, at surrounding ground level. */
    private BlockPos shaftRimCell(BlockPos p, int surface) {
        BlockPos best = null; double bestD = Double.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
            if (dx == 0 && dz == 0) continue;
            for (int y = surface - 1; y <= surface + 1; y++) {
                BlockPos cell = new BlockPos(p.getX() + dx, y, p.getZ() + dz);
                if (!open(cell) || !open(cell.above()) || !solid(cell.below())) continue;
                if (!level().canSeeSky(cell.above())) continue;
                double d = cell.distSqr(p);
                if (d < bestD) { bestD = d; best = cell; }
            }
        }
        return best;
    }

    public void escapeStairStep(BlockPos p) {
        if (me.onClimbable()) {
            BlockPos blocker = headroomBlocker();
            if (blocker != null && !host.unsafe(blocker)) {
                if (host.mineCell(blocker)) host.noteProgress();
                return;
            }
        }
        BlockPos a = p.relative(host.pdir());
        // The step is a itself: clear headroom over it (and over our own head to hop), never
        // mine a. Mining a left the landing floor air, so digCells blocked on "drop into cave
        // under landing" in every direction, rotating each tick, mining frozen at one
        // increment (iron run 50646696166, event ring: nav/digCells blocked x2400).
        // Over a cave opening there is no step block: place one from carried scaffold.
        // Not when tunnelling sideways under a falling/fluid pocket: the side tunnel digs
        // a itself, so placing a step there first loops place->mine->place at one cell for
        // the whole cap (diamond run 50664459808: dirt placed at 88,44,-17 every ~14 ticks,
        // mining cycling, position never changed).
        BlockState overHead = level().getBlockState(p.above(3));
        boolean pocketOverhead = solid(p.above(2)) && (overHead.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                || !overHead.getFluidState().isEmpty());
        if (!pocketOverhead && !host.lavaUnsafe(p.above(2)) && !solid(a) && level().getBlockState(a).canBeReplaced() && host.scaffoldItem() != null && host.mayChange(a)) { // headroom lava-blocked: side tunnel digs a, placing step there loops place-mine (lava arena 50994781586)
            host.event("escape", "escapeStairStep", "place-step", a, "no step block heading " + host.pdir());
            host.placeScaffold(a, host.scaffoldItem());
        }
        NavigationHost.Dig r = host.digCells(java.util.List.of(p.above(2), a.above(), a.above(2)), a.above()); // p.above(2): room to hop up the step
        if (r != NavigationHost.Dig.BLOCKED) return;
        if (host.digBlockedOverhead()) {
            host.event("escape", "escapeStairStep", "tunnel-sideways", p.above(2), "falling/fluid over headroom heading " + host.pdir());
            host.dbg("escape: falling/fluid over headroom at " + p.above(2).toShortString() + ": tunnelling sideways " + host.pdir() + " instead of digging straight up");
            NavigationHost.Dig side = host.digCells(java.util.List.of(a, a.above()), a);
            host.event("escape", "escapeStairStep", "side-result", a, "side=" + side + " overhead=" + blockName(p.above(2))
                    + " aboveOverhead=" + blockName(p.above(3)) + " sideCell=" + blockName(a) + " sideHead=" + blockName(a.above())
                    + " miningAt=" + host.miningAt() + " mining=" + host.mining());
            if (side == NavigationHost.Dig.BLOCKED) host.pdir(host.pdir().getClockWise());
            else if (open(a) && open(a.above())) {
                // Consume DONE: step into the side cell so staircase resumes beside
                // pocket. DONE repeated x193 without moving (run 51001424250).
                me.getMoveControl().setWantedPosition(a.getX() + 0.5, a.getY(), a.getZ() + 0.5, 1.2);
                host.noteProgress();
            }
        } else host.pdir(host.pdir().getClockWise());
    }

    public boolean climbToward(BlockPos t) {
        if (t.getY() - me.getY() < 2.0) return false;
        // Eyeball it before starting up (up, plus any reach out sideways at the top) and fetch half as much again:
        // there's nothing to dig from the top of a pillar.
        int out = (int) Math.max(0, Math.hypot(t.getX() + 0.5 - me.getX(), t.getZ() + 0.5 - me.getZ()) - 4);
        int baseY = Math.max(me.getBlockY(), host.groundUnder(t));
        int need = Math.max(1, Math.min(48, t.getY() - baseY - 3 + out));
        if (!host.escaping() && (host.scaffoldItem() == null || host.scaffold().isEmpty() && host.pillarBase() == null && host.scaffoldCount() < need)) { // down a hole there's nowhere to go fetching
            if (host.restocking()) return false;
            if (me.tickCount < host.restockBlockedUntil()) { host.restockWant(Math.max(RESTOCK, need)); host.planksFromLogs(); } // no ground to dig, but logs may have come in since
            if (me.tickCount >= host.restockBlockedUntil()) {
                host.restocking(true);
                host.restockWant(Math.min(64, Math.max(RESTOCK, (need * 3 + 1) / 2)));
                host.pillarBase(null);
                if (host.approachNodes() != null) { host.clearApproach("restocking climb blocks"); host.navPlanTarget(null); }
                return true;
            }
            if (host.scaffoldItem() == null) return false;
        }
        double h = Math.hypot(me.getX() - (t.getX() + 0.5), me.getZ() - (t.getZ() + 0.5));
        if (h > 2.6) {
            if (me.getNavigation().isDone()) {
                if (!me.onGround() && !me.isInWater()) return true;
                BlockPos best = null; double bd = Double.MAX_VALUE;
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    int nx = t.getX() + dir.getStepX(), nz = t.getZ() + dir.getStepZ();
                    BlockPos g = new BlockPos(nx, host.groundUnder(new BlockPos(nx, t.getY(), nz)), nz);
                    double d = g.distSqr(me.blockPosition());
                    if (d < bd) { bd = d; best = g; }
                }
                if (best == null || !me.getNavigation().moveTo(best.getX() + 0.5, best.getY(), best.getZ() + 0.5, 1.0)) return false;
            }
            return true;
        }
        me.getNavigation().stop();
        if (host.pillarBase() == null) {
            // Centre first: off-centre in a one-wide shaft the box overlaps the wall column,
            // so headroomBlocker sees the wall at y+2 as a roof and refuses a pillar that
            // would fit once centred (diamond segment 50614900442: frozen at -18,19,-14,
            // mining progress constant, escaping pre-empting the whole milestone).
            BlockPos feet = BlockPos.containing(me.getX(), me.getY() + 0.5, me.getZ());
            double ox = me.getX() - (feet.getX() + 0.5), oz = me.getZ() - (feet.getZ() + 0.5);
            boolean clipped = Math.abs(ox) > 0.18 && (solid(feet.offset(ox > 0 ? 1 : -1, 0, 0)) || solid(feet.offset(ox > 0 ? 1 : -1, 1, 0)))
                    || Math.abs(oz) > 0.18 && (solid(feet.offset(0, 0, oz > 0 ? 1 : -1)) || solid(feet.offset(0, 1, oz > 0 ? 1 : -1)));
            if (clipped && me.onGround()) { me.getMoveControl().setWantedPosition(feet.getX() + 0.5, me.getY(), feet.getZ() + 0.5, 0.6); return true; }
            // Never dig straight up: a falling column or solid roof overhead is not mined
            // from underneath. Refuse the pillar; callers staircase diagonally or approach
            // from the side instead (gravel suffocation, iron segment 50611815808).
            if (host.fallingAbove(me.blockPosition().above(2)) != null || headroomBlocker() != null) return false;
            // containing(y + 0.5): on farmland or a path we stand just inside the block below
            if (me.onGround()) { host.pillarBase(feet); host.pillarSince(me.tickCount); me.getJumpControl().jump(); }
        } else if (me.getY() >= host.pillarBase().getY() + 1.0 && level().getBlockState(host.pillarBase()).canBeReplaced()) { // grass and snow give way
            if (!host.placeScaffold(host.pillarBase(), host.scaffoldItem())) { host.pillarBase(null); return false; }
            host.pillarBase(null); host.pillarFails(0);
        } else if (me.tickCount - host.pillarSince() > 30) {
            host.pillarBase(null); // the jump went nowhere; try again, but not forever
            if (host.incPillarFails() >= 3) { host.pillarFails(0); return false; }
        }
        return true;
    }

    public boolean dropAhead(Vec3 to) {
        Vec3 d = new Vec3(to.x - me.getX(), 0, to.z - me.getZ()).normalize();
        BlockPos below = BlockPos.containing(me.getX() + d.x, me.getY() - 0.5, me.getZ() + d.z);
        return me.onGround() && open(below) && open(below.below()) && open(below.below(2));
    }

    public BlockPos headroomBlocker() {
        var box = me.getBoundingBox();
        for (BlockPos q : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.maxY, box.minZ), BlockPos.containing(box.maxX, box.maxY + 1.05, box.maxZ))) {
            BlockState s = level().getBlockState(q);
            if (!s.getCollisionShape(level(), q).isEmpty() && s.getDestroySpeed(level(), q) >= 0 && !host.unsafe(q)) return q.immutable();
        }
        return null;
    }

    public Status finishTidy() {
        host.endJob();
        host.scaffoldJob(null);
        host.clearProblem();
        host.tidyTicks(0);
        return Status.SUCCESS;
    }

    public Status tidyUp() {
        if (host.escaping() && ascend()) { host.pendingAbort(false); host.markWork(); return Status.RUNNING; } // the pillar is the way out, not tidying
        if (host.stuckAbort()) {
            // stuckAbort already ended the job (tree included); what remains is getting
            // down: tear the scaffold down over the next ticks instead of forgetting it
            // and stranding the companion on top of it.
            if (!host.scaffold().isEmpty()) return Status.RUNNING;
            return finishTidy();
        }
        if (host.veinModAt() != null) {
            host.absorbFresh(new net.minecraft.world.phys.AABB(host.veinModAt()).inflate(8.0));
            if (me.tickCount < host.veinModUntil()) return Status.RUNNING;
            if (host.nextOfVein() == null) host.dbg("nothing left of the vein at " + host.veinModAt().toShortString() + " after the vein mod");
            host.veinModAt(null);
        }
        if (host.postIncTidyTicks() > 20 * 90) {
            // Give up on the tree/vein, not on getting down: the scaffold teardown is the
            // descent from the canopy, and it bounds itself (unreachable blocks are popped).
            host.tree().clear(); host.veinAnchor(null);
            if (!host.scaffold().isEmpty() && host.tearDownScaffold() == Status.RUNNING) return Status.RUNNING;
            return finishTidy();
        }
        if (!host.tree().isEmpty() && host.finishTree() == Status.RUNNING) return Status.RUNNING;
        if (host.treeFoot() != null && host.replantTree()) return Status.RUNNING;
        if (host.veinAnchor() != null) {
            BlockPos next = host.nextOfVein();
            if (next != null) {
                if (!next.equals(host.target())) { host.target(next); host.detour(null); host.resetMining("vein", "next vein block"); host.bestDist(Double.MAX_VALUE); host.noProgress(0); }
                if (host.mineStep(new Source(Source.Kind.BLOCK, BuiltInRegistries.BLOCK.getKey(host.veinBlock()).toString(), 1, 1, null)) == Status.FAILED) host.veinAnchor(null);
                return Status.RUNNING;
            }
            host.veinAnchor(null);
        }
        if (!host.scaffold().isEmpty() && host.tearDownScaffold() == Status.RUNNING) return Status.RUNNING;
        return finishTidy();
    }

    public boolean unfinished() { return host.escaping() || !host.tree().isEmpty() || !host.scaffold().isEmpty(); }
}
