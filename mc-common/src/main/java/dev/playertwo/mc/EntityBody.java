package dev.playertwo.mc;

import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.nav.ApproachPath;
import dev.playertwo.core.prospect.OreDepth;
import dev.playertwo.core.knowledge.Ingredient;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.plan.Step;
import dev.playertwo.core.report.EventRing;
import dev.playertwo.core.report.MovementTrail;
import dev.playertwo.core.report.SnapshotWindow;
import dev.playertwo.core.survival.MobTactics;
import dev.playertwo.core.work.InventoryPolicy;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Physical implementation of {@link Body} on 1.21.1: pathing, mining, fighting, hand crafting and furnace use.
 * Each call is one tick of work; long jobs keep their progress between calls.
 */
final class EntityBody implements Body {
    private static final double REACH_SQ = 3.6 * 3.6;
    private static final int SCAN_RADIUS = 20;
    /** A gather step may go this long without any sign of progress (movement, loot, digging) before the brain re-plans... */
    private static final int GIVE_UP_TICKS = 20 * 60;
    /** ...and never this long overall, however busy it looks: a staircase down plus a branch is slow, an endless loop isn't allowed. */
    private static final int HARD_CAP_TICKS = 20 * 1800;
    private int jobTotalTicks;

    private final CompanionEntity me;
    private int idleTicks, lastOwnerMove;
    private Vec3 lastOwnerPos = Vec3.ZERO;
    private int scanCooldown, seenCooldown, attackCooldown;
    /** What this companion has seen nearby; never shared with other companions. */
    final dev.playertwo.core.knowledge.SeenIndex seen = KnowledgeLoader.newSeen();

    /** Progress for the gather step currently running. */
    private String jobKey;
    private String jobItem;
    private int jobBaseline, jobTicks, jobHaveMark;
    /** Where the current gather job started: wandering for it stays near here. */
    private BlockPos jobAnchor;
    private BlockPos target;
    private float mining;
    /** Waypoints/stops/activity changes for failure dumps, collapsed instead of one line per second. */
    private final MovementTrail movement = new MovementTrail(40);
    /** Last few distinct state snapshots: final state plus immediate transition, repeats as xN. */
    private final SnapshotWindow snapshots = new SnapshotWindow(3);
    /** Mining progress per cell, so alternating between two cells (escape staircase vs safety
     *  reflex, detour vs target) resumes each where it left off instead of resetting both
     *  forever -- the escape wedge frozen at one tick's increment (iron run 50623611546). */
    private final Map<BlockPos, Float> cellProgress = new HashMap<>();
    private final Map<String, Boolean> warned = new HashMap<>();
    private BlockPos station;
    private final Map<BlockPos, Integer> skipUntil = new HashMap<>();
    /** Decision trace: why each cell was skipped + state fingerprint; re-pick needs a state change, not a clock. */
    private final dev.playertwo.core.nav.SkipRegistry skipRegistry = new dev.playertwo.core.nav.SkipRegistry();
    private String cellFingerprint(BlockPos p) { return blockName(p.below())+"/"+blockName(p)+"/"+blockName(p.above())+"@"+me.blockPosition().toShortString(); }
    boolean skipBlocked(BlockPos p) { return skipRegistry.blocked(p.getX(),p.getY(),p.getZ(),cellFingerprint(p)) || skipRegistry.blocked(p.getX(),p.getY()+2,p.getZ(),cellFingerprint(p.above(2))) || navSkippedNear(p); }
    private double bestDist;
    private int noProgress;
    private int stationPhase, stationWait, stationTankSeen;

    private final Logistics logistics;
    private final Survivor survivor;
    private final WorkRunner runner;
    private final DragonFight dragon;
    private EnchantWork enchantWork;
    private final Explorer explorer;
    /** Communication owner: say/problem/debug/decision timeline. */
    final dev.playertwo.mc.category.communication.Reporter reporter;

    EntityBody(CompanionEntity me) {
        this.me = me;
        logistics = new Logistics(me, this);
        survivor = new Survivor(me, this);
        runner = new WorkRunner(me, this);
        dragon = new DragonFight(me, this);
        explorer = new Explorer(me, this);
        reporter = new dev.playertwo.mc.category.communication.Reporter(me);
        seenCooldown = 0; // first plan must know what is in sight; stagger only applies to later scans via Budget
    }

    ServerLevel level() { return (ServerLevel) me.level(); }

    // ---- shared with the other parts of the body ----------------------------------------------

    void fail(String why) { reporter.fail(why); }

    @Override
    public String problem() { return reporter.problem(); }

    /** A stand-in player at the companion's position, acting for its owner, so claims and protections apply as they would to them. */
    ServerPlayer fakePlayer() {
        var owner = me.ownerId();
        ServerPlayer fake = Platform.fakePlayer(level(), owner == null ? null : new com.mojang.authlib.GameProfile(owner, "[PlayerTwo]"));
        fake.setPos(me.getX(), me.getY(), me.getZ());
        return fake;
    }

    /** May the companion put down or remove a block here without going through an ordinary break? */
    boolean mayChange(BlockPos p) { return Platform.mayChange(level(), p, fakePlayer()); }

    /** Digging spoil worth keeping at most a stack of; the rest is tossed for room. */
    private static final java.util.Set<String> SPOIL = java.util.Set.of(
            "minecraft:cobblestone", "minecraft:cobbled_deepslate", "minecraft:dirt", "minecraft:gravel",
            "minecraft:granite", "minecraft:diorite", "minecraft:andesite", "minecraft:stone",
            "minecraft:deepslate", "minecraft:netherrack", "minecraft:sand", "minecraft:red_sand",
            "minecraft:tuff", "minecraft:calcite", "minecraft:basalt", "minecraft:blackstone",
            "minecraft:clay_ball", "minecraft:rooted_dirt", "minecraft:mud", "minecraft:soul_sand",
            "minecraft:soul_soil", "minecraft:dripstone_block", "minecraft:pointed_dripstone",
            "minecraft:moss_block", "minecraft:snowball", "minecraft:flint");

    /** Spoil plus decorative loot blocks (trial-chamber terracotta/bricks/waxed copper):
     *  a pack full of those left no slot for a crafted stone pickaxe (run 50670030712). */
    private static boolean isSpoil(String item) {
        return SPOIL.contains(item) || item.contains("terracotta") || item.endsWith("_bricks")
                || item.contains(":waxed_") || item.contains("polished_") || item.contains("chiseled_");
    }

    /**
     * Make room for {@code rest} by tossing digging spoil: one stack of the scaffold
     * block stays, every other spoil kind goes. A full inventory of spoil must not spill
     * the thing just made or mined -- smelted iron ingots landed on the ground behind
     * 515 cobblestone and the iron-pickaxe craft then failed for missing ingredients,
     * re-planning the whole gather (diamond segment run 50650680575). Returns whatever
     * still does not fit.
     */
    /** Item entities tossed to make room, by UUID and tick: pickUpItems must not
     *  re-collect them, or tossing big_dripleaf for rotten_flesh and back swaps
     *  forever in a full pack (segment 51054301613 x49, arena 51145765060). */
    private final java.util.Map<java.util.UUID, Integer> tossedForRoom = new java.util.HashMap<>();

    private void tossForRoom(ItemStack stack) {
        var dropped = me.spawnAtLocation(stack);
        if (dropped != null) tossedForRoom.put(dropped.getUUID(), me.tickCount);
        tossedForRoom.values().removeIf(t -> me.tickCount - t > 12000);
    }

    private boolean tossedForRoom(ItemEntity ie) {
        Integer t = tossedForRoom.get(ie.getUUID());
        return t != null && me.tickCount - t <= 12000;
    }

    private ItemStack tossSpoilFor(ItemStack rest) {
        if (rest.isEmpty() || isSpoil(idOf(rest))) return rest;
        String scaffold = scaffoldItem();
        int keptScaffold = 0;
        for (int i = 0; i < me.inventory.getContainerSize() && !rest.isEmpty(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || !isSpoil(idOf(s))) continue;
            int keep = 0;
            if (idOf(s).equals(scaffold)) {
                keep = Math.max(0, 64 - keptScaffold);
                keptScaffold += Math.min(keep, s.getCount());
            }
            if (s.getCount() <= keep) continue;
            tossForRoom(s.split(s.getCount() - keep));
            rest = me.inventory.stow(rest);
        }
        // Still no slot: shed excess over one stack of anything stackable. A pack
        // full of multi-stack junk (lapis 127, raw copper 154, amethyst 43) left
        // no slot for a crafted pickaxe, whose output dropped and read as
        // "missing ingredients" despite cobble/sticks/table in hand (segment
        // 51054301613). One stack of each kind stays; fully-excess stacks go.
        while (!rest.isEmpty()) {
            int worst = -1;
            for (int i = 0; i < me.inventory.getContainerSize(); i++) {
                ItemStack s = me.inventory.getItem(i);
                if (s.isEmpty() || s.getMaxStackSize() <= 1 || idOf(s).equals(idOf(rest))) continue;
                int total = count(idOf(s));
                if (total <= 64 || s.getCount() > total - 64) continue;
                if (worst < 0 || s.getCount() < me.inventory.getItem(worst).getCount()) worst = i;
            }
            if (worst < 0) break;
            dbg("tossing excess " + idOf(me.inventory.getItem(worst)) + " x" + me.inventory.getItem(worst).getCount()
                    + " (over one stack) to make room for " + idOf(rest));
            tossForRoom(me.inventory.getItem(worst).split(me.inventory.getItem(worst).getCount()));
            rest = me.inventory.stow(rest);
        }
        // Still no slot: toss the smallest non-essential stacks (loot blocks, seeds,
        // saplings) rather than spill a crafted tool -- a pack of trial-chamber loot
        // blocked the spare stone pickaxe and the iron pickaxe wore out prospecting
        // (run 50671533318). Tools, food and progression materials stay.
        while (!rest.isEmpty()) {
            int worst = -1;
            for (int i = 0; i < me.inventory.getContainerSize(); i++) {
                ItemStack s = me.inventory.getItem(i);
                if (s.isEmpty() || s.getCount() > 16) continue;
                String id = idOf(s);
                if (id.matches(".*(pickaxe|axe|shovel|sword|hoe|shield|helmet|chestplate|leggings|boots|bow|arrow|diamond|iron|gold|redstone|lapis|coal|charcoal|stick|log|planks|crafting_table|furnace|chest|bucket|bed|torch|obsidian|flint|string|feather|bone|wool|leather|paper|book|ender|blaze|ghast|nether|quartz|emerald|copper|bread|beef|pork|chicken|mutton|rabbit|fish|apple|carrot|potato|beetroot|melon|berries|stew|soup|milk|egg).*")) continue;
                if (worst < 0 || s.getCount() < me.inventory.getItem(worst).getCount()) worst = i;
            }
            if (worst < 0) break;
            dbg("tossing " + idOf(me.inventory.getItem(worst)) + " x" + me.inventory.getItem(worst).getCount() + " to make room for " + idOf(rest));
            tossForRoom(me.inventory.getItem(worst).split(me.inventory.getItem(worst).getCount()));
            rest = me.inventory.stow(rest);
        }
        // Still no slot: the kept scaffold stack itself goes -- a crafted tool in hand
        // beats 64 cobblestone on the ground (spare pickaxe craft, run 50674713198).
        for (int i = 0; i < me.inventory.getContainerSize() && !rest.isEmpty(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || !isSpoil(idOf(s))) continue;
            tossForRoom(s.split(s.getCount()));
            rest = me.inventory.stow(rest);
        }
        if (!rest.isEmpty()) {
            // The tossed spoil may have sat in a not-yet-grown slot while every grown
            // slot is full: swap a grown stack into the freed slot to open one up.
            int lockedEmpty = -1;
            for (int i = me.inventory.open(); i < me.inventory.getContainerSize(); i++)
                if (me.inventory.getItem(i).isEmpty()) { lockedEmpty = i; break; }
            if (lockedEmpty >= 0) for (int i = 0; i < me.inventory.open(); i++) {
                if (me.inventory.getItem(i).isEmpty()) continue;
                me.inventory.setItem(lockedEmpty, me.inventory.getItem(i));
                me.inventory.setItem(i, ItemStack.EMPTY);
                rest = me.inventory.stow(rest);
                break;
            }
        }
        return rest;
    }

    /** Spoil already held in quantity stays on the ground instead of filling the pack. */
    private boolean spoilCapped(String item) {
        return isSpoil(item) && count(item) >= 64;
    }

    /** Into the inventory, into any carried backpack, else on the ground. */
    void keepOrDrop(ItemStack stack) {
        ItemStack rest = tossSpoilFor(me.inventory.stow(stack));
        if (!rest.isEmpty()) {
            dbg("no room for " + idOf(rest) + " x" + rest.getCount() + "; dropping it");
            event("inventory", "keepOrDrop", "drop-no-room", null, idOf(rest) + " x" + rest.getCount());
            me.spawnAtLocation(rest);
        }
    }

    @Override public int freeSlots() {
        int free = 0;
        for (int i = 0; i < me.inventory.open(); i++) if (me.inventory.getItem(i).isEmpty()) free++;
        return free;
    }

    /** Head towards somewhere far off, in hops pathfinding can manage; teleport like a pet if allowed and not getting there. */
    void travel(BlockPos to) {
        markWork();
        if (travelTo == null || !travelTo.equals(to) || me.tickCount - travelSeen > 20) { travelTo = to; travelBest = Double.MAX_VALUE; travelProgress = me.tickCount; }
        travelSeen = me.tickCount;
        double d = me.blockPosition().distSqr(to);
        if (d < travelBest - 4) { travelBest = d; travelProgress = me.tickCount; }
        if (SettingsStore.SETTINGS.teleport && me.tickCount - travelProgress > 300 && level().hasChunkAt(to)) {
            BlockPos spot = to;
            for (int up = 0; up < 5 && !open(spot); up++) spot = spot.above();
            event("nav", "travel", "teleport", spot, "no progress toward " + to.toShortString() + " for 300 ticks");
            me.teleportTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
            scaffold.clear();
            travelProgress = me.tickCount;
            return;
        }
        // Unified navigation at any range (segmented goto): no 16-block vanilla hops.
        // Teleport-if-allowed above stays explicit pet policy on nav no-progress.
        travelNav(to);
    }

    private BlockPos navPlanTarget;
    private int navPlanFailedUntil;
    private BlockPos navSkipTarget;
    private int navSkipUntil;
    /** Exact goto to near p was skipped after repeated wedges: caller should fail/replan, not retry. */
    boolean navSkippedNear(BlockPos p) { return navSkipTarget != null && me.tickCount < navSkipUntil && navSkipTarget.distSqr(p) <= 9; }
    /** Move to exact cell over terrain: voxel A* dig/stair/bridge/pillar route
     *  (ApproachPath exact goal), greedy travelNav only if no plan exists.
     *  Greedy heuristics plateaued nav terrain at 31/48 across three patches. */
    void travelNav(BlockPos to) { travelNav(to, false); }

    /** Exact goto with path commitment: the committed path executes step by
     *  step; a different target does not replace it on a timer (alternating
     *  callers replanned both routes x39, segment 51390435321). Only
     *  survival preemption, completion, or invalidation with a recorded
     *  reason ends the committed path. */
    void travelNav(BlockPos to, boolean preempt) {
        markWork();
        if (to.equals(navSkipTarget) && me.tickCount < navSkipUntil) return; // skip must stick (segments 51237288886)
        // A skipped exact-goto work cell (to.above(2), where commitPath
        // records the skip) must stick even when navPlanTarget was never
        // set because the commit itself was refused: otherwise travelNav
        // replans the identical path every tick and skipApproach repeats
        // unchanged (run 51483212093 diamond42 x11802 skipApproach lines).
        if (skipRegistry.blocked(to.getX(), to.getY() + 2, to.getZ(), cellFingerprint(to.above(2)))) { navSkipTarget = to.immutable(); navSkipUntil = me.tickCount + 6000; return; }
        if (approachNodes != null && commitment.active() && !to.equals(approachTarget)) {
            if (!preempt || approachPreemptive) { followApproach(approachWork); return; }
            clearApproach("survival preemption: target changed to " + to.toShortString());
            navPlanTarget = null;
        }
        if (me.blockPosition().distSqr(to) > 0 && me.tickCount >= navPlanFailedUntil) { // exact plan even final cells; greedy west step stalled 1 short
            if (!to.equals(navPlanTarget) || approachNodes == null) {
                // Segmented calculation: bounded expansions per segment, partial segment
                // spliced with the next while moving (below), so a 500-block goto neither
                // waits on one whole-route search nor degrades to greedy steering when the
                // budget runs out. Short gotos finish inside one segment as before.
                var plan = dev.playertwo.core.nav.ApproachPath.planSegment(voxelWorld(null),
                        new int[]{me.blockPosition().getX(), me.blockPosition().getY(), me.blockPosition().getZ()},
                        new int[]{to.getX(), to.getY(), to.getZ()}, 8, scaffoldItem() != null, 25_000);
                if (plan == null) { navPlanFailedUntil = me.tickCount + 600; clearApproach("no route to exact target"); }
                else if (commitPath(to, to.above(2), plan.nodes(), plan.placements(), !plan.reachedGoal(),
                        "exact goto planned")) {
                    approachPreemptive = preempt;
                    navPlanTarget = to.immutable();
                    event("nav", "travelNav", "astar-route", to, plan.nodes().size() + " nodes, " + plan.placements()
                            + " placements" + (approachPartial ? ", segment (more to splice)" : ""));
                }
            }
            if (approachNodes != null && to.equals(approachTarget)) {
                // Precalculate the next segment once halfway through this one, from the
                // segment's end node, and splice it on: movement never pauses for planning.
                if (approachPartial && approachIndex >= approachNodes.size() / 2 && me.tickCount >= approachSpliceAt) {
                    int[] end = approachNodes.get(approachNodes.size() - 1);
                    var next = dev.playertwo.core.nav.ApproachPath.planSegment(voxelWorld(null), end,
                            new int[]{to.getX(), to.getY(), to.getZ()}, 8, scaffoldItem() != null, 25_000);
                    if (next == null || next.nodes().size() < 2) {
                        approachSpliceAt = me.tickCount + 200; // terrain unknown yet; retry while walking
                    } else {
                        approachNodes.addAll(next.nodes().subList(1, next.nodes().size()));
                        commitment.extend(planKey(approachNodes)); // same committed path, longer
                        approachPlacements += next.placements();
                        approachPartial = !next.reachedGoal();
                        event("nav", "travelNav", "astar-splice", to, "+" + (next.nodes().size() - 1) + " nodes"
                                + (approachPartial ? ", segment (more to splice)" : ", route complete"));
                    }
                }
                followApproach(to.above(2)); return;
            } // work cell above target: route may dig target feet/head
        }
        BlockPos p = me.blockPosition();
        int hdx = to.getX() - p.getX(), hdz = to.getZ() - p.getZ();
        boolean vertical = Math.abs(hdx) + Math.abs(hdz) <= 2 && to.getY() - p.getY() > 3;
        if (!vertical && !me.getNavigation().isDone()) return;
        Vec3 c = Vec3.atBottomCenterOf(to);
        if (!vertical && me.getNavigation().moveTo(c.x, c.y, c.z, 1.0)) return;
        if (to.getY() - p.getY() > 1) {
            // Climb before pillar/restock: adjacent climbable column is the route.
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                BlockPos cpos = p.offset(dx, 0, dz);
                if (level().getBlockState(cpos).is(BlockTags.CLIMBABLE)
                        || level().getBlockState(cpos.above()).is(BlockTags.CLIMBABLE)) {
                    me.getNavigation().stop();
                    me.getMoveControl().setWantedPosition(cpos.getX() + 0.5, to.getY(), cpos.getZ() + 0.5, 0.9);
                    me.getJumpControl().jump();
                    event("nav", "travelNav", "climb", to, "climbing climbable column " + cpos.toShortString());
                    return;
                }
            }
        }
        if (Math.abs(hdx) + Math.abs(hdz) <= 2 && to.getY() - p.getY() > 1) {
            if (me.isInWater() && !solid(p.above(2))) { // pillar jump cannot work swimming: swim up toward target
                me.getJumpControl().jump();
                me.getMoveControl().setWantedPosition(to.getX() + 0.5, to.getY(), to.getZ() + 0.5, 1.2);
                event("nav", "travelNav", "swim-up", to, "swim up toward exact target from " + p.toShortString());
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
                digCells(java.util.List.of(blocker), step);
                event("nav", "travelNav", "dig-headroom-blocker", to, "digging " + blocker.toShortString());
                return;
            }
            if (!me.isInWater() && !solid(p.above(2)) && blocker == null && climbToward(to)) {
                event("nav", "travelNav", "pillar", to, "pillar up toward exact target from " + p.toShortString());
                return;
            }
        }
        if (Math.abs(hdx) + Math.abs(hdz) <= 2 && to.getY() - p.getY() > 1 && solid(p.above(2))) {
            // Under the target column: step aside to an open column, then pillar.
            for (var d : new net.minecraft.core.Direction[]{net.minecraft.core.Direction.SOUTH, net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.WEST}) {
                BlockPos side = p.relative(d);
                if (!solid(side) && !solid(side.above()) && !solid(side.above(2))) {
                    me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY(), side.getZ() + 0.5, 1.2);
                    event("nav", "travelNav", "step-aside", to, "step aside to open column " + side.toShortString());
                    return;
                }
            }
            // No fully open side: dig the side column headroom, then step there next tick.
            for (var d : new net.minecraft.core.Direction[]{net.minecraft.core.Direction.SOUTH, net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.WEST, net.minecraft.core.Direction.EAST}) {
                BlockPos side = p.relative(d);
                if (!solid(side) && !solid(side.above())) { digCells(java.util.List.of(side.above(2)), side.above(2)); return; }
            }
            digCells(java.util.List.of(p.south().above(), p.south()), p.south());
            return;
        }
        var dir = net.minecraft.core.Direction.getNearest(hdx, 0, hdz);
        BlockPos a = p.relative(dir);
        int dy = to.getY() - p.getY();
        if (dy > 0 && solid(a)) { digCells(java.util.List.of(p.above(2), a.above(), a.above(2)), a.above()); return; }
        if (dy < 0) { digCells(java.util.List.of(a, a.above()), a.below()); return; }
        Dig r = digCells(java.util.List.of(a, a.above()), a);
        if (r == Dig.BLOCKED) {
            // Bridge/place step or step sideways around obstacle.
            if (!solid(a) && scaffoldItem() != null && mayChange(a)) placeScaffold(a, scaffoldItem());
            else me.getMoveControl().setWantedPosition(a.getX() + 0.5, a.getY(), a.getZ() + 0.5, 1.2);
        }
        event("nav", "travelNav", dir.getName(), to, "dig/stair/bridge toward exact target from " + p.toShortString());
    }

    /**
     * The one movement entry for "get within arm's reach of this cell": true when already
     * there, otherwise unified navigation (walk/dig/bridge/pillar/swim costed in one plan)
     * owns movement. Callers submit a goal cell; they do not steer, watch stall timers, or
     * escalate from vanilla movement to digging by hand.
     */
    private BlockPos gotoReachTarget;
    private double gotoReachBest = Double.MAX_VALUE;
    private int gotoReachProgressAt;

    boolean gotoWithinReach(BlockPos work) {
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
                event("nav", "gotoWithinReach", "step-off-work-cell", work,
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
        if (approachNodes != null && commitment.active()) { followApproach(work); return false; } // committed path continues
        // Walking but not closing (path ended under a cliff, circling a ravine):
        // the component escalates itself to a dig/bridge/pillar route. Callers
        // used to each watch their own stall timer and escalate by hand.
        if (me.tickCount - gotoReachProgressAt > 200 && (me.onGround() || me.isInWater())) {
            me.getNavigation().stop();
            gotoReachProgressAt = me.tickCount;
            startApproach(work, true);
            return false;
        }
        if (!me.getNavigation().isDone()) return false; // walking route already owns movement
        if (!me.onGround() && !me.isInWater()) return false; // plan from where we land
        var path = me.isInWater() ? null : pathTo(work);
        // Walk when the path reaches, or at least ends much closer than we stand
        // (the foot of the cliff): digging starts from there, not across the valley.
        boolean walk = path != null && (reachesBlock(path, work)
                || path.getEndNode() != null && path.getEndNode().asBlockPos().distSqr(work) < me.blockPosition().distSqr(work) - 4);
        if (walk) me.getNavigation().moveTo(path, 1.0);
        else startApproach(work, true); // dig/bridge/pillar/swim the rest, costed in one plan
        return false;
    }

    private BlockPos gotoEntityTarget;
    /** Goto a moving entity's cell through unified navigation, retargeting only when it moved. */
    void gotoEntity(net.minecraft.world.entity.Entity e) {
        BlockPos cell = e.blockPosition();
        if (gotoEntityTarget == null || gotoEntityTarget.distSqr(cell) > 9) gotoEntityTarget = cell.immutable();
        if (me.distanceToSqr(e) > 6.0) travelNav(gotoEntityTarget);
    }

    // ---- use held item primitive -------------------------------------------------
    // One executor for eat/drink/use: hold the item in the derived hand, use it
    // for its use duration, finish through the item's own finish-using behaviour
    // (effects, cure, remainder container), then apply the player-only
    // consequence vanilla does not apply to a mob: nutrition into own hunger.
    // No per-item executor: Sustenance states intent, UseHeldItem derives kind/hand.

    private ItemStack usingStack;
    private int usingUntil;
    private dev.playertwo.core.survival.UseHeldItem.Facts usingFacts;

    boolean usingHeldItem() { return usingStack != null; }

    /** Start using the inventory stack in {@code slot}; RUNNING until finished. */
    Status useHeldItem(int slot) {
        ItemStack stack = me.inventory.getItem(slot);
        if (stack.isEmpty()) return Status.SUCCESS;
        var facts = Compat.useFacts(stack, me);
        var plan = dev.playertwo.core.survival.UseHeldItem.derive(facts);
        if (!plan.usable()) {
            event("survival", "useHeldItem", "not-usable", me.blockPosition(),
                    facts.item() + " " + plan.reason());
            return Status.SUCCESS;
        }
        if (plan.kind() == dev.playertwo.core.survival.UseHeldItem.Kind.HOLD) {
            // Death-save: hold in offhand so vanilla death protection applies.
            ItemStack held = me.inventory.removeItem(slot, 1);
            ItemStack previous = me.getItemBySlot(EquipmentSlot.OFFHAND);
            if (!previous.isEmpty()) keepOrDrop(previous.copy());
            me.setItemSlot(EquipmentSlot.OFFHAND, held);
            event("survival", "useHeldItem", "hold-offhand", me.blockPosition(),
                    facts.item() + " " + plan.reason());
            cleanEmpty();
            return Status.SUCCESS;
        }
        usingStack = me.inventory.removeItem(slot, 1);
        usingFacts = facts;
        usingUntil = me.tickCount + plan.durationTicks();
        ItemStack previous = me.getItemBySlot(EquipmentSlot.MAINHAND);
        if (!previous.isEmpty()) keepOrDrop(previous.copy());
        me.setItemSlot(EquipmentSlot.MAINHAND, usingStack);
        me.startUsingItem(InteractionHand.MAIN_HAND);
        event("survival", "useHeldItem", plan.kind().name().toLowerCase(java.util.Locale.ROOT),
                me.blockPosition(), facts.item() + " duration=" + plan.durationTicks()
                + " nutrition=" + facts.nutrition() + " ownHunger=" + me.hunger().food());
        cleanEmpty();
        return Status.RUNNING;
    }

    /** One tick of an in-progress use; finishes through the item itself. */
    Status useHeldItemStep() {
        if (usingStack == null) return Status.SUCCESS;
        if (me.tickCount < usingUntil && me.getItemBySlot(EquipmentSlot.MAINHAND) == usingStack) {
            if (me.tickCount % 4 == 0) me.swing(InteractionHand.MAIN_HAND);
            return Status.RUNNING;
        }
        ItemStack stack = usingStack;
        var facts = usingFacts;
        usingStack = null; usingFacts = null;
        me.stopUsingItem();
        ItemStack hand = me.getItemBySlot(EquipmentSlot.MAINHAND);
        if (hand == stack) {
            // The item's own finish: potion effects, milk cure, food effects and
            // the remainder (bottle/bowl/bucket) are the game's, not a table here.
            ItemStack remainder = stack.finishUsingItem(level(), me);
            me.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            if (remainder != null && !remainder.isEmpty() && remainder != stack) keepOrDrop(remainder);
            else if (!stack.isEmpty()) keepOrDrop(stack);
        } else {
            // Vanilla already completed the use and left the remainder in hand.
            me.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            if (!hand.isEmpty()) keepOrDrop(hand);
        }
        if (facts != null && facts.nutrition() > 0)
            me.hunger().eat(facts.nutrition(), (float) facts.saturation());
        event("survival", "useHeldItem", "finished", me.blockPosition(),
                (facts == null ? "?" : facts.item()) + " ownHunger=" + me.hunger().food()
                + " health=" + Math.round(me.getHealth()) + "/" + Math.round(me.getMaxHealth()));
        cleanEmpty();
        return Status.SUCCESS;
    }

    @Override public int hungerNeed() {
        return me.hunger().nutritionToObtain(
                dev.playertwo.core.survival.Sustenance.carriedNutrition(survivor.carriedOptions()));
    }

    /** Food candidates derived from item nutrition data + planner knowledge (sourced/crafted). */
    @Override public Map<String, Integer> foodCandidates() {
        var knowledge = KnowledgeLoader.KNOWLEDGE;
        Map<String, Integer> out = new TreeMap<>();
        for (Item item : BuiltInRegistries.ITEM) {
            ItemStack stack = new ItemStack(item);
            var facts = Compat.useFacts(stack, me);
            if (facts.nutrition() <= 0 || facts.harmful()) continue;
            if (dev.playertwo.core.survival.UseHeldItem.derive(facts).kind()
                    != dev.playertwo.core.survival.UseHeldItem.Kind.EAT) continue;
            String id = facts.item();
            if (!PrefsStore.PREFS.allowed(id)) continue;
            if (!knowledge.sourced().contains(id) && !knowledge.crafted().contains(id)) continue;
            out.put(id, facts.nutrition());
        }
        return out;
    }

    private BlockPos travelTo;
    private int travelSeen, travelProgress;
    private double travelBest;

    private java.util.function.Predicate<BlockPos> within;

    /** Limit what gathering may touch (null: no limit), for work confined to an area. */
    void restrict(java.util.function.Predicate<BlockPos> area) { within = area; }

    // ---- the rest of Body, handled by the parts ----------------------------------------------

    @Override public dev.playertwo.core.survival.Vitals vitals() { return survivor.feel(); }
    @Override public Status react(dev.playertwo.core.survival.Instinct.Reflex r) { markWork(); return survivor.react(r); }
    void attack(LivingEntity enemy) { survivor.fight(enemy); }
    Survivor survivor() { return survivor; }
    private BlockPos baseReturnTarget;
    @Override public boolean awayFromBase() {
        BlockPos base = poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        if (base == null) base = poiAt(dev.playertwo.core.work.Pois.Kind.STORAGE);
        return base != null && me.blockPosition().distSqr(base) > 16;
    }
    @Override public Status returnToBase(String reason) {
        BlockPos base = poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        if (base == null) base = poiAt(dev.playertwo.core.work.Pois.Kind.STORAGE);
        if (base == null) { event("nav", "returnToBase", "no-base-poi", null, reason); return Status.FAILED; }
        if (me.blockPosition().distSqr(base) <= 16) { baseReturnTarget = null; return Status.SUCCESS; }
        if (!base.equals(baseReturnTarget)) {
            baseReturnTarget = base.immutable();
            event("nav", "returnToBase", "goto-base", base, "state-check: " + reason + " from " + me.blockPosition().toShortString()
                    + " dist=" + Math.round(Math.sqrt(me.blockPosition().distSqr(base))));
        }
        travelNav(base);
        return Status.RUNNING;
    }
    @Override public Status dragonFight() { markWork(); return dragon.fight(); }
    @Override public Status respawnDragon() { markWork(); return dragon.respawn(); }

    private int retrieveTicks, retrieveLeft, retrieveStall;
    // Death/retrieve/tool accounting (debug only): apportion milestone cap among
    // suffocation, retrieve trips and tool breakage (segments run 51208549097:
    // deaths x6, wedged x558, tool broke x222, stair phaseTicks 97910).
    private long retrieveTotalTicks, inWallTicks, toolBreakTotal;
    private int suffocationTick = -1;
    private boolean retrieveTook;
    private double retrieveBest;
    private String retrieveKey;
    /**
     * Go back to the death spot and take the things back: item entities on the ground, or
     * the contents of a grave container there. Bounded; a spot that cannot be reached (lava,
     * another dimension with no route) fails and the interrupted order resumes anyway.
     */
    @Override public Status retrieve(Goal.Retrieve r) {
        markWork();
        String key = r.dim() + r.x() + "," + r.y() + "," + r.z();
        if (!key.equals(retrieveKey)) { retrieveKey = key; retrieveTicks = 0; retrieveLeft = -1; retrieveStall = 0; retrieveBest = Double.MAX_VALUE; retrieveTook = false; }
        if (!level().dimension().location().toString().equals(r.dim())) {
            fail("my things are in " + r.dim());
            return Status.FAILED;
        }
        BlockPos spot = new BlockPos(r.x(), r.y(), r.z());
        retrieveTotalTicks++;
        if (++retrieveTicks > 12000) { fail("couldn't reach my things at " + spot.toShortString()); return Status.FAILED; }
        double d2 = me.blockPosition().distSqr(spot);
        // Exact goto to the death spot was nav-skipped (route refused/wedged):
        // travelNav silently returns while skipped, so standing by until the
        // 12000-tick bound burned the whole milestone (dev segment
        // 51324405446). Fail fast with the reason; the interrupted order resumes.
        if (d2 > 36 && navSkippedNear(spot)) {
            event("nav", "retrieve", "nav-skipped", spot, "route to death spot skipped; failing fast");
            fail("couldn't reach my things at " + spot.toShortString());
            return Status.FAILED;
        }
        if (d2 > 36 && retrieveLeft < 0) { travelNav(spot); return Status.RUNNING; } // unified nav: dig/stair route, never teleport into the death pocket
        // Grave container first (a grave mod's block), then anything dropped on the ground.
        if (d2 <= 36) for (BlockPos p : BlockPos.betweenClosed(spot.offset(-2, -2, -2), spot.offset(2, 2, 2))) {
            String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString();
            if (!(id.contains("tombstone") || id.contains("grave"))) continue;
            if (level().getBlockEntity(p) instanceof net.minecraft.world.Container box) {
                for (int i = 0; i < box.getContainerSize(); i++) {
                    ItemStack in = box.getItem(i);
                    if (in.isEmpty()) continue;
                    ItemStack rest = tossSpoilFor(me.inventory.stow(in.copy()));
                    box.setItem(i, rest);
                    retrieveTook = true;
                }
            }
        }
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class,
                new net.minecraft.world.phys.AABB(me.blockPosition()).inflate(6),
                e -> e.isAlive() && !e.hasPickUpDelay() && !spoilCapped(idOf(e.getItem())))) {
            // Toss spoil for room like collect does: died inWall -46,58,285 dropped
            // 31 stacks, pack refilled with raw_copper122/sandstone65, remaining drop
            // could not stow and retrieve travelled to it until stall abort
            // (segment 51040216311). Tossed spoil is spoilCapped/ignored below.
            ItemStack rest = tossSpoilFor(me.inventory.stow(ie.getItem().copy()));
            if (rest.isEmpty()) ie.discard(); else ie.setItem(rest);
            retrieveTook = true;
        }
        // A fall death scatters its drops and water/slopes carry them well past the spot:
        // seed 777 run 50753140740 declared "nothing there" with the whole diamond kit still
        // on the ground nearby (only incidental diorite was picked up later). Search wide,
        // walk to the nearest remaining drop, and only call it retrieved when none are left
        // in that area. No progress toward the remaining drops for 600 ticks fails instead,
        // so the interrupted order resumes rather than waiting on an unreachable drop.
        var left = level().getEntitiesOfClass(ItemEntity.class,
                new net.minecraft.world.phys.AABB(spot).inflate(24, 16, 24),
                e -> e.isAlive() && !spoilCapped(idOf(e.getItem())));
        if (!left.isEmpty()) {
            left.sort(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(me)));
            double nearest = left.get(0).distanceToSqr(me);
            if (retrieveLeft < 0 || left.size() < retrieveLeft || nearest < retrieveBest - 4) {
                retrieveLeft = left.size(); retrieveBest = nearest; retrieveStall = 0;
            } else if (++retrieveStall > 6000) {
                fail("couldn't reach my things at " + spot.toShortString());
                return Status.FAILED;
            }
            travelNav(left.get(0).blockPosition());
            return Status.RUNNING;
        }
        if (d2 > 36) { travelNav(spot); return Status.RUNNING; }
        dbg("retrieved things from " + spot.toShortString() + (retrieveTook ? "" : " (nothing there)"));
        return Status.SUCCESS;
    }
    void noteFought(LivingEntity enemy) { lastFought = enemy; }
    boolean placeTorch(BlockPos p) { return survivor.placeTorch(p); }

    @Override public Status deliver(String item, int count, String to) { markWork(); return logistics.deliver(item, count, to); }
    @Override
    public boolean scanDue() { return logistics.scanDue(); }

    @Override public Status scanStorage() { markWork(); return logistics.scan(); }
    @Override public Map<String, Integer> stored() { return logistics.stored(); }
    @Override public void glanceStorage() { logistics.glance(); }
    @Override public Map<String, Integer> peerSpares() { return logistics.peerSpares(); }
    @Override public Status borrow(String item, int count) { return gather(item, count, new Source(Source.Kind.PEER, dev.playertwo.core.plan.Planner.PEER, 1, 0.05)); }
    Status withdraw(String item, int count, int baseline) { return logistics.withdraw(item, count, baseline); }
    /** Player stock rules plus GUI restock marks on backpack slots: one standing-goal mechanism for both. */
    @Override public Map<String, Integer> stockRules() {
        return me.restock().stockRules(WorldData.get(level().getServer()).storage(me.ownerId()).stockRules());
    }
    @Override public long dayTime() { return level().getDayTime(); }
    @Override public Status job(Goal.Job job) { return runner.job(job); }
    @Override public Status explore(Goal.Explore explore) { return explorer.explore(explore); }

    // ---- Finding locator items (docs/finding-and-exploration.md) ------------------
    // Declared locator items (compasses) are data; using one is the general
    // Using path (held item use through a fake player, as a player
    // right-clicks), and its data is read generically by core Locator.

    /** Carried declared locator stacks with their item data. */
    java.util.List<dev.playertwo.core.category.finding.Locator.Carried> carriedLocators() {
        var out = new java.util.ArrayList<dev.playertwo.core.category.finding.Locator.Carried>();
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty()) continue;
            String kind = KnowledgeLoader.ADAPTERS.locatorKind(idOf(s));
            if (kind != null) out.add(new dev.playertwo.core.category.finding.Locator.Carried(
                    idOf(s), kind, Compat.tagString(s)));
        }
        return out;
    }

    /** Declared locator for this target kind that the planner can obtain and we don't carry. */
    @Override public String locatorNeed(String exploreKind) {
        var target = dev.playertwo.core.category.finding.Locator.target(exploreKind);
        if (target.kind() != dev.playertwo.core.category.finding.Locator.Kind.BIOME
                && target.kind() != dev.playertwo.core.category.finding.Locator.Kind.STRUCTURE) return null;
        String want = target.kind() == dev.playertwo.core.category.finding.Locator.Kind.BIOME
                ? "biome" : "structure";
        // Already carrying a usable locator naming the target: nothing to obtain.
        var decision = dev.playertwo.core.category.finding.Locator.decide(target, carriedLocators(), null);
        if (decision.route() == dev.playertwo.core.category.finding.Locator.Route.COMPASS) return null;
        for (var e : KnowledgeLoader.ADAPTERS.locators().entrySet()) {
            if (!e.getValue().equals(want) || count(e.getKey()) > 0) continue;
            if (!BuiltInRegistries.ITEM.containsKey(Compat.id(e.getKey()))) continue; // mod not installed
            var k = KnowledgeLoader.KNOWLEDGE;
            if (k.crafted().contains(e.getKey()) || k.sourced().contains(e.getKey())) return e.getKey();
        }
        return null;
    }

    /** Use a carried locator through the general Using path; data updates stay on the stack. */
    void useLocator(String item) {
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || !idOf(s).equals(item)) continue;
            ItemStack held = me.inventory.removeItem(i, 1);
            ServerPlayer fake = fakePlayer();
            fake.setPos(me.getX(), me.getY(), me.getZ());
            fake.setItemInHand(InteractionHand.MAIN_HAND, held);
            fake.gameMode.useItem(fake, level(), held, InteractionHand.MAIN_HAND);
            ItemStack after = fake.getItemInHand(InteractionHand.MAIN_HAND);
            fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            if (!after.isEmpty()) keepOrDrop(after);
            me.swing(InteractionHand.MAIN_HAND);
            event("finding", "locator", "use", me.blockPosition(), item + " via general using");
            cleanEmpty();
            return;
        }
    }

    /** Biome id where the companion stands. */
    String biomeHere() {
        return level().getBiome(me.blockPosition()).unwrapKey()
                .map(k -> k.location().toString()).orElse("unknown");
    }
    @Override public Status work(dev.playertwo.core.work.Order order) { return runner.run(order); }

    @Override
    public Status goTo(String place) {
        // Exact coordinates: move to x,y,z, nothing else (nav terrain requirement).
        var cm = java.util.regex.Pattern.compile("^(-?\\d+) (-?\\d+) (-?\\d+)$").matcher(place);
        if (cm.matches()) {
            BlockPos to = new BlockPos(Integer.parseInt(cm.group(1)), Integer.parseInt(cm.group(2)), Integer.parseInt(cm.group(3)));
            escaping = false; // exact nav goal owns movement; escape must not override it
            if (me.blockPosition().equals(to)) { me.getNavigation().stop(); event("nav","goTo","arrived",to,"exact target reached"); say("Arrived at " + to.toShortString() + " - exact target reached"); return Status.SUCCESS; }
            travelNav(to);
            return Status.RUNNING;
        }
        var spot = WorldData.get(level().getServer()).orders(me.ownerId()).place(place);
        if (spot.isEmpty()) { fail("I don't know a place called " + place); return Status.FAILED; }
        BlockPos to = WorldData.pos(spot.get());
        // Navigate intent is (dimension, cell): portal transit is a leg inside
        // the route, not a caller-side special.
        Status st = navigate(spot.get().dim(), to);
        if (st != Status.SUCCESS) return st;
        if (me.blockPosition().distSqr(to) <= 6) { me.getNavigation().stop(); return Status.SUCCESS; }
        return Status.RUNNING;
    }

    // ---- portals and dimension travel ---------------------------------------------------------
    //
    // Vanilla does the dimension change itself when a mob steps into a lit portal (instantly, with a
    // 300-tick portal cooldown afterwards); what was missing is everything around that: finding a
    // nearby portal, lighting an unlit obsidian frame with carried flint and steel, stepping out and
    // waiting out the cooldown before a return trip, and keeping the destination chunks ticking so
    // the companion does not freeze on arrival where no player is. The entity is recreated on the
    // other side; CompanionEntity.restoreFrom carries owner, roster number and busy spot across.

    private static final String OVERWORLD = "minecraft:overworld", NETHER = "minecraft:the_nether", END = "minecraft:the_end";
    private static final int PORTAL_RADIUS = 40, PORTAL_HEIGHT = 20;

    private String portalTargetDim;
    private BlockPos portalEntry;    // lowest portal block of the chosen column, or the frame's interior bottom
    private BlockPos portalApproach; // standable cell beside the portal, on the side we came from
    private BlockPos portalIgnite;   // obsidian under the frame interior while it is still unlit, else null
    private int portalStartedAt, portalScanAt, portalPhaseAt, portalAttempts, portalRetryAt, portalCooldownSeen;
    private boolean portalVanillaFailed;
    private BlockPos portalPricedFor;
    private int portalScanFailSince = -1;

    private String lastDimension; // for the dimension-change decision event below

    String dimensionId() { return level().dimension().location().toString(); }

    /** Mid-trip to another dimension: its chunks must stay loaded even though the goal is only following. */
    boolean portalTravelling() { return portalTargetDim != null && !portalTargetDim.equals(dimensionId()); }

    private void clearPortal() {
        portalTargetDim = null; portalEntry = null; portalApproach = null; portalIgnite = null; portalAttempts = 0;
        portalVanillaFailed = false;
    }

    private Status portalFailed(String why) {
        fail(why);
        clearPortal();
        portalRetryAt = me.tickCount + 200; // following retries later instead of rescanning (and re-failing) every tick
        return Status.FAILED;
    }

    /**
     * One tick of getting to {@code targetDim} through a nearby portal. SUCCESS only once already there
     * (the tick after vanilla moves us, this body is a new one in the destination); FAILED when there is
     * no usable portal nearby, no flint and steel for an unlit frame, or the trip takes far too long.
     */
    /**
     * Navigate to (dimension, cell): one route, legs priced in one planner
     * (core Navigate/ApproachPath — swim and portal transit are costed moves).
     * Same dimension: ApproachPath leg via travelNav. Other dimension: portal
     * transit leg, then the onward leg replans on the other side. SUCCESS when
     * in the target dimension at/near the cell (or cell null: dimension only).
     * Follow/come/goTo/explore/logistics state intent here and nothing else:
     * no teleport, no caller-side portal special.
     */
    private String navRouteKey;
    Status navigate(String targetDim, BlockPos cell) {
        markWork();
        if (!dimensionId().equals(targetDim)) {
            String key = dimensionId() + "->" + targetDim + "@" + (cell == null ? "-" : cell.toShortString());
            if (!key.equals(navRouteKey)) {
                navRouteKey = key;
                var route = dev.playertwo.core.nav.Navigate.plan(dimensionId(),
                        new int[]{me.getBlockX(), me.getBlockY(), me.getBlockZ()}, targetDim,
                        cell == null ? new int[]{me.getBlockX(), me.getBlockY(), me.getBlockZ()}
                                : new int[]{cell.getX(), cell.getY(), cell.getZ()},
                        Double.POSITIVE_INFINITY,
                        portalEntry == null ? List.of()
                                : List.of(new dev.playertwo.core.nav.Navigate.PortalCandidate(
                                        new int[]{portalEntry.getX(), portalEntry.getY(), portalEntry.getZ()},
                                        Math.sqrt(me.blockPosition().distSqr(portalEntry)))),
                        cell == null ? 0 : 20);
                event("nav", "navigate", "route", cell,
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

    /** Portal transit leg of a Navigate route: find/light/enter the portal, wait
     *  out cooldown, keep destination chunks ticking (AreaKeeper is leg
     *  infrastructure). Only navigate() calls this. */
    private Status portalLeg(String targetDim) {
        markWork();
        patient(); // waiting out a portal cooldown is standing still on purpose, not being stuck
        if (dimensionId().equals(targetDim)) { clearPortal(); return Status.SUCCESS; }
        if (me.tickCount < portalRetryAt) return Status.RUNNING;
        boolean netherRoute = (dimensionId().equals(OVERWORLD) && targetDim.equals(NETHER))
                || (dimensionId().equals(NETHER) && targetDim.equals(OVERWORLD));
        boolean endRoute = (dimensionId().equals(OVERWORLD) && targetDim.equals(END))
                || (dimensionId().equals(END) && targetDim.equals(OVERWORLD));
        if (!netherRoute && !endRoute)
            return portalFailed("there's no portal route from " + shortDim(dimensionId()) + " to " + shortDim(targetDim));
        if (!targetDim.equals(portalTargetDim)) {
            clearPortal();
            portalTargetDim = targetDim;
            portalStartedAt = me.tickCount;
            portalScanAt = 0;
            portalCooldownSeen = me.getPortalCooldown(); // a cooldown carried in from arrival is not a failed touch
            dbg("portal: heading for " + shortDim(targetDim) + " through a nearby portal");
        }
        if (me.tickCount - portalStartedAt > 20 * 180) return portalFailed("I couldn't get through a portal to " + shortDim(targetDim));
        if (me.tickCount % 20 == 0) {
            AreaKeeper.keepHere(me);
            // A stale copy of this companion left in another dimension -- chunk storage can resurrect
            // one after a dimension change, under its old UUID but the same roster number -- must not
            // be waiting at the destination: it ticks, tracks itself into the roster under a new
            // number, and on 1.20.1 the trip bounces off the portal cooldown instead of arriving.
            // The real companion is the one travelling; a different companion has a different number.
            for (ServerLevel other : level().getServer().getAllLevels()) {
                if (other == level()) continue;
                for (var e : other.getAllEntities()) {
                    if (e instanceof CompanionEntity stale && stale != me
                            && CompanionEntity.numberIn(stale.getName().getString()) == me.number()
                            && java.util.Objects.equals(stale.ownerId(), me.ownerId())) {
                        dbg("portal: discarding a stale copy of me in " + shortDim(other.dimension().location().toString()));
                        stale.superseded = true;
                        stale.discard();
                    }
                }
            }
        }
        // Keep the destination ticking before we arrive, so arrival is not into a frozen chunk.
        if (me.tickCount % 100 == 0)
            AreaKeeper.keepDestination(level().getServer(), targetDim, destinationGuess(portalEntry == null ? me.blockPosition() : portalEntry));

        // A cached frame that has lit (by us or anyone) is now an ordinary lit portal; a cached portal
        // that has gone out or been broken is forgotten and the search starts again.
        if (portalEntry != null && portalIgnite != null && isPortalBlock(portalEntry)) { portalIgnite = null; portalAttempts = 0; }
        if (portalEntry != null && portalIgnite == null && !isPortalBlock(portalEntry)) { portalEntry = null; portalApproach = null; }
        if (portalEntry != null && portalIgnite == null && !portalEntry.equals(portalPricedFor)) {
            portalPricedFor = portalEntry;
            var legPlan = ApproachPath.planSegmentViaPortal(voxelWorld(null),
                    new int[]{me.getBlockX(), me.getBlockY(), me.getBlockZ()},
                    new int[]{portalEntry.getX(), portalEntry.getY(), portalEntry.getZ()},
                    8, scaffoldItem() != null, 25_000);
            event("nav", "navigate", "portal-leg", portalEntry,
                    legPlan == null ? "no priced route to portal cell yet"
                            : "portal move priced in route: cost=" + Math.round(legPlan.cost())
                            + " nodes=" + legPlan.nodes().size() + " transit=" + legPlan.portalTransit());
        }
        if (portalEntry == null) {
            if (me.tickCount < portalScanAt) return Status.RUNNING;
            portalScanAt = me.tickCount + 60;
            String problem = scanPortal(netherRoute);
            if (portalEntry == null) {
                // Finding the portal entry is part of the transit leg: a first
                // scan that sees no frame (chunks/sensing settling) retries
                // within the leg instead of failing the whole route at once.
                if (portalScanFailSince < 0) portalScanFailSince = me.tickCount;
                if (me.tickCount - portalScanFailSince < 600) {
                    dbg("portal: scan found no entry yet (" + problem + "), retrying leg scan");
                    return Status.RUNNING;
                }
                portalScanFailSince = -1;
                return portalFailed(problem);
            }
            portalScanFailSince = -1;
            dbg("portal: " + (portalIgnite != null ? "unlit frame" : "lit portal") + " at " + portalEntry.toShortString()
                    + ", approach " + portalApproach.toShortString());
        }

        if (me.tickCount % 100 == 0)
            dbg("portal: at " + me.blockPosition().toShortString() + " in " + shortDim(dimensionId())
                    + ", entry " + portalEntry.toShortString() + ", cooldown " + me.getPortalCooldown()
                    + (portalIgnite != null ? ", unlit" : ""));
        if (me.getPortalCooldown() > portalCooldownSeen && portalEntry != null && isPortalBlock(portalEntry)) {
            // Cooldown started while still on this side: vanilla tried to move us and did not.
            // Say what the destination looks like, so the next failure is diagnosable from the log.
            BlockPos guess = destinationGuess(portalEntry);
            String dest = "no destination level";
            for (ServerLevel other : level().getServer().getAllLevels()) {
                if (!other.dimension().location().toString().equals(targetDim)) continue;
                int portals = 0; BlockPos nearest = null;
                BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
                for (int x = -16; x <= 16; x++) for (int z = -16; z <= 16; z++) for (int y = -32; y <= 32; y++) {
                    m.set(guess.getX() + x, guess.getY() + y, guess.getZ() + z);
                    if (other.hasChunkAt(m) && isPortalBlockIn(other, m)) { portals++; if (nearest == null) nearest = m.immutable(); }
                }
                dest = "destination guess " + guess.toShortString() + ", chunk loaded " + other.hasChunkAt(guess)
                        + ", portal blocks near " + portals + (nearest == null ? "" : " first " + nearest.toShortString());
            }
            dbg("portal: cooldown started but still in " + shortDim(dimensionId()) + "; " + dest
                    + ", passenger " + me.isPassenger() + ", vehicle " + me.isVehicle()
                    + ", canUsePortal " + Compat.canUsePortal(me) + ", sleeping " + me.isSleeping()
                    + ", deadOrDying " + me.isDeadOrDying() + ", health " + me.getHealth());
            // Vanilla's portal touch started the cooldown without moving us (seen on 1.20.1 when the
            // destination has no exit portal yet). Once the cooldown is waited out beside the portal,
            // ask for the dimension change explicitly instead of bouncing off the portal for ever.
            portalVanillaFailed = true;
        }
        portalCooldownSeen = me.getPortalCooldown();
        // Just came through (or were pushed in): step out and wait the cooldown out beside the portal,
        // or a return trip would bounce off it. Vanilla sets the cooldown; we only honour it.
        if (me.isOnPortalCooldown()) {
            moveToApproach();
            return Status.RUNNING;
        }

        if (portalIgnite != null) return ignitePortal();
        if (portalVanillaFailed && moveToApproach()) {
            portalVanillaFailed = false;
            for (ServerLevel other : level().getServer().getAllLevels()) {
                if (!other.dimension().location().toString().equals(targetDim)) continue;
                BlockPos guess = destinationGuess(portalEntry);
                var axis = portalAxis(portalEntry);
                BlockPos exit = Compat.createExitPortal(other, guess,
                        axis == null ? net.minecraft.core.Direction.Axis.X : axis);
                dbg("portal: exit portal in " + shortDim(targetDim) + " "
                        + (exit == null ? "could not be created" : "ready at " + exit.toShortString()));
                me.setPortalCooldown(); // carried to the recreated entity, so arrival does not bounce back
                boolean moved = Compat.changeDimension(me, other, exit == null ? guess : exit);
                dbg("portal: explicit dimension change to " + shortDim(targetDim) + " " + (moved ? "worked" : "failed"));
                return Status.RUNNING;
            }
        }
        return enterPortal();
    }

    private static String shortDim(String dim) { return dim.substring(dim.indexOf(':') + 1).replace('_', ' '); }

    private boolean isPortalBlockIn(ServerLevel level, BlockPos p) {
        Block b = level.getBlockState(p).getBlock();
        return b == net.minecraft.world.level.block.Blocks.NETHER_PORTAL || b == net.minecraft.world.level.block.Blocks.END_PORTAL;
    }

    private boolean isPortalBlock(BlockPos p) {
        Block b = level().getBlockState(p).getBlock();
        return b == net.minecraft.world.level.block.Blocks.NETHER_PORTAL || b == net.minecraft.world.level.block.Blocks.END_PORTAL;
    }

    /** Where this portal comes out, near enough to keep the right destination chunks loaded. */
    private BlockPos destinationGuess(BlockPos from) {
        if (dimensionId().equals(OVERWORLD) && NETHER.equals(portalTargetDim))
            return new BlockPos(Math.floorDiv(from.getX(), 8), from.getY(), Math.floorDiv(from.getZ(), 8));
        if (dimensionId().equals(NETHER) && OVERWORLD.equals(portalTargetDim))
            return new BlockPos(from.getX() * 8, from.getY(), from.getZ() * 8);
        if (END.equals(portalTargetDim)) return new BlockPos(100, 50, 0);
        return from;
    }

    /**
     * Find the nearest lit portal that leads the right way, or an unlit obsidian frame to light.
     * Returns why not, when neither is within reach; on success portalEntry/portalApproach are set.
     */
    private String scanPortal(boolean netherRoute) {
        // Remembered portal POI first: memory, verified against the world.
        var remembered = WorldData.get(level().getServer()).pois(me.ownerId()).named(
                dev.playertwo.core.work.Pois.Kind.PORTAL, netherRoute ? "nether" : "end");
        if (remembered.isPresent() && remembered.get().at().dim().equals(dimensionId())) {
            BlockPos at = WorldData.pos(remembered.get().at());
            if (level().hasChunkAt(at) && isPortalBlock(at)) {
                BlockPos approach = approachFor(at, portalAxis(at));
                if (approach != null) { portalEntry = at; portalApproach = approach; portalIgnite = null; return ""; }
            }
        }
        BlockPos c = me.blockPosition();
        List<BlockPos> lit = new ArrayList<>(), obsidian = new ArrayList<>();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -PORTAL_RADIUS; x <= PORTAL_RADIUS; x++)
            for (int z = -PORTAL_RADIUS; z <= PORTAL_RADIUS; z++)
                for (int y = -PORTAL_HEIGHT; y <= PORTAL_HEIGHT; y++) {
                    m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                    BlockState s = level().getBlockState(m);
                    if (!visible(m)) continue; // one sensing rule: no portal x-ray
                    if (netherRoute && s.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL)
                            && !level().getBlockState(m.below()).is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL))
                        lit.add(m.immutable());
                    else if (!netherRoute && s.is(net.minecraft.world.level.block.Blocks.END_PORTAL))
                        lit.add(m.immutable());
                    else if (netherRoute && s.is(net.minecraft.world.level.block.Blocks.OBSIDIAN))
                        obsidian.add(m.immutable());
                }
        lit.sort(Comparator.comparingDouble(p -> p.distSqr(c)));
        for (BlockPos entry : lit.subList(0, Math.min(lit.size(), 16))) {
            BlockPos approach = approachFor(entry, portalAxis(entry));
            if (approach == null) continue;
            portalEntry = entry; portalApproach = approach; portalIgnite = null;
            registerPoi(dev.playertwo.core.work.Pois.Kind.PORTAL,
                    netherRoute ? "nether" : "end", entry, 8, "");
            return "";
        }
        if (!netherRoute) return "there's no end portal near me";
        // An unlit frame: vanilla's own shape check, tried on the air above the nearest obsidian.
        obsidian.sort(Comparator.comparingDouble(p -> p.distSqr(c)));
        boolean frameSeen = false;
        int tried = 0;
        // Per-block sensing sees only part of a frame (the rest hides behind
        // itself: scan obsidian=5 of 14, run 51585439556), so the shape check
        // is tried at air cells around visible obsidian — bounded inference
        // from the seen structure, not a wider x-ray.
        java.util.Set<BlockPos> candidates = new java.util.LinkedHashSet<>();
        for (BlockPos below : obsidian)
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
                candidates.add(below.above().offset(dx, 0, dz));
        for (BlockPos inside : candidates) {
            if (tried >= 128) break;
            BlockState s = level().getBlockState(inside);
            if (!s.isAir() && !s.is(net.minecraft.world.level.block.Blocks.FIRE)) continue;
            if (!level().getBlockState(inside.below()).is(net.minecraft.world.level.block.Blocks.OBSIDIAN)) continue;
            tried++;
            for (net.minecraft.core.Direction.Axis axis : List.of(net.minecraft.core.Direction.Axis.X, net.minecraft.core.Direction.Axis.Z)) {
                if (net.minecraft.world.level.portal.PortalShape.findEmptyPortalShape(level(), inside, axis).isEmpty()) continue;
                frameSeen = true;
                BlockPos approach = approachFor(inside, axis);
                if (approach == null) continue;
                portalEntry = inside; portalApproach = approach; portalIgnite = inside.below();
                return "";
            }
        }
        return (frameSeen ? "there's a portal frame near me but nowhere to stand beside it"
                : "there's no lit portal or portal frame near me")
                + " [scan lit=" + lit.size() + " obsidian=" + obsidian.size()
                + " frameSeen=" + frameSeen + " tried=" + tried + " at=" + c.toShortString() + "]";
    }

    private net.minecraft.core.Direction.Axis portalAxis(BlockPos entry) {
        BlockState s = level().getBlockState(entry);
        return s.hasProperty(net.minecraft.world.level.block.NetherPortalBlock.AXIS)
                ? s.getValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS) : null;
    }

    /** A standable cell beside the portal (perpendicular to its plane), nearest first; null if none. */
    private BlockPos approachFor(BlockPos entry, net.minecraft.core.Direction.Axis axis) {
        List<net.minecraft.core.Direction> sides = axis == net.minecraft.core.Direction.Axis.X
                ? List.of(net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.SOUTH)
                : axis == net.minecraft.core.Direction.Axis.Z
                ? List.of(net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.WEST)
                : List.of(net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.SOUTH,
                        net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.WEST);
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (var side : sides) for (int dy : new int[] {0, -1, 1, -2, 2}) {
            BlockPos p = entry.relative(side).offset(0, dy, 0);
            if (!open(p) || !open(p.above()) || isPortalBlock(p)) continue;
            if (level().getBlockState(p.below()).getCollisionShape(level(), p.below()).isEmpty()) continue;
            double d = p.distSqr(me.blockPosition()) + Math.abs(dy) * 4;
            if (d < bestD) { bestD = d; best = p.immutable(); }
        }
        return best;
    }

    /** Walk to the approach cell; true once close enough to step in (or to reach the frame). */
    private boolean moveToApproach() {
        Vec3 at = Vec3.atBottomCenterOf(portalApproach);
        me.getLookControl().setLookAt(Vec3.atCenterOf(portalEntry).x, Vec3.atCenterOf(portalEntry).y, Vec3.atCenterOf(portalEntry).z);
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
        travelNav(portalApproach);
        return false;
    }

    /** Light the frame with carried flint and steel, through the same generic use-on-a-block as everything else. */
    private Status ignitePortal() {
        if (count("minecraft:flint_and_steel") == 0)
            return portalFailed("there's an unlit portal frame near me but I have no flint and steel");
        if (!mayChange(portalEntry))
            return portalFailed("I'm not allowed to light the portal frame near me");
        if (!moveToApproach() && me.getEyePosition().distanceToSqr(Vec3.atCenterOf(portalIgnite)) > REACH_SQ)
            return Status.RUNNING;
        if (me.tickCount < portalPhaseAt) return Status.RUNNING;
        if (portalAttempts >= 3) return portalFailed("the portal frame near me won't light");
        portalAttempts++;
        portalPhaseAt = me.tickCount + 20;
        dbg("portal: lighting the frame at " + portalEntry.toShortString() + " (try " + portalAttempts + ")");
        useOn(portalIgnite, "minecraft:flint_and_steel");
        return Status.RUNNING;
    }

    /** Step through: to the approach cell, then straight through the portal plane until vanilla moves us. */
    private Status enterPortal() {
        Vec3 centre = Vec3.atBottomCenterOf(portalEntry);
        Vec3 from = Vec3.atBottomCenterOf(portalApproach);
        Vec3 dir = new Vec3(centre.x - from.x, 0, centre.z - from.z).normalize();
        // Already past the portal plane without being moved (it lit late, or we were pushed through
        // during the cooldown): go back through it instead of pushing on away from it for ever.
        double side = (me.getX() - centre.x) * dir.x + (me.getZ() - centre.z) * dir.z;
        double offAxis = Math.abs((me.getX() - centre.x) * dir.z - (me.getZ() - centre.z) * dir.x);
        // Not lined up with the approach cell (knocked aside while lighting, say): path back to it
        // around the frame instead of pushing straight at the frame's side for ever.
        if (me.position().distanceToSqr(from) > 1.44 && offAxis > 0.75 && !isPortalBlock(me.blockPosition())) {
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

    @Override
    public java.util.Optional<dev.playertwo.core.work.Order> nextOrder(Map<Integer, Long> lastWorked, Set<Integer> resting) {
        var orders = WorldData.get(level().getServer()).orders(me.ownerId());
        return orders.candidates(me.number(), o -> !resting.contains(o.id()) && WorldData.here(level(), o.at()) && me.role().takes(o.job())
                && me.blockPosition().distSqr(WorldData.pos(o.at())) <= 128 * 128
                && !(o.redstonePause() && level().hasChunkAt(WorldData.pos(o.at())) && level().hasNeighborSignal(WorldData.pos(o.at()))), lastWorked)
                .stream().findFirst();
    }

    /** Off shift: wait (or sleep) at home if one is marked, else stay with the owner. */
    @Override
    public void offShift(boolean sleeping) {
        var home = WorldData.get(level().getServer()).orders(me.ownerId()).place("home");
        if (home.isEmpty()) { followOwner(4.0); return; }
        if (!WorldData.here(level(), home.get())) { navigate(home.get().dim(), WorldData.pos(home.get())); return; }
        BlockPos to = WorldData.pos(home.get());
        if (me.blockPosition().distSqr(to) > 16) travel(to);
        else { me.getNavigation().stop(); if (sleeping && me.tickCount % 200 == 0) me.heal(1); }
    }

    String debug() {
        return "job=" + jobKey + " target=" + (target == null ? "none" : target.toShortString()) + " navDone=" + me.getNavigation().isDone()
                + " onGround=" + me.onGround() + " inWater=" + me.isInWater() + " idleTicks=" + idleTicks + " scanCd=" + scanCooldown
                + " blockBelow=" + level().getBlockState(me.blockPosition().below()).getBlock().getDescriptionId()
                + " search=" + (searchPlan == null ? "none" : searchPlan.describe() + " leg=" + (searchLegTarget == null ? "none" : searchLegTarget.toShortString()) + " covered=" + coverage.covered())
                + " skipped=" + skipUntil.size() + " noProgress=" + noProgress + " absorbed=" + absorbed + " noAi=" + me.isNoAi() + " mainhand=" + me.getMainHandItem();
    }

    // ---- per-tick housekeeping -------------------------------------------------

    private LivingEntity lastFought;

    @Override
    public void debug(String line) { reporter.debug(line); }

    void dbg(String line) { reporter.dbg(line); }

    void event(String subsystem, String caller, String action, BlockPos at, float miningBefore, float miningAfter, String reason) {
        reporter.event(subsystem, caller, action, at, miningBefore, miningAfter, reason);
    }

    void event(String subsystem, String caller, String action, BlockPos at, String reason) {
        reporter.event(subsystem, caller, action, at, mining, mining, reason);
    }

    @Override public void decision(String action, String target, String reason) {
        reporter.decision(action, target, reason);
    }

    List<String> recentEvents(int n) { return reporter.recentEvents(n); }

    /** Zero the live mining progress, recording who did it and how much was lost. Per-cell
     *  progress is kept, so returning to the cell resumes instead of starting over. */
    private void resetMining(String caller, String reason) {
        if (mining > 0) {
            event("mining", caller, "reset", miningAt, mining, 0, reason);
            if (miningAt != null) cellProgress.put(miningAt, mining); // resume this cell later
        }
        mining = 0;
    }

    /** Switch the cell being mined: save the old cell's progress, restore the new cell's. */
    private void switchMiningCell(String caller, BlockPos cell) {
        if (cell.equals(miningAt)) return;
        if (miningAt != null && mining > 0) cellProgress.put(miningAt, mining);
        float restored = cellProgress.getOrDefault(cell, 0f);
        event("mining", caller, "target-switch", cell, mining, restored,
                "from " + (miningAt == null ? "none" : miningAt.toShortString()));
        mining = restored;
        miningAt = cell.immutable();
    }

    // ---- watchdog: notice it's going nowhere --------------------------------------------

    private static final int STUCK_TICKS = 100; // 5 s of work with no movement, loot or digging progress
    private BlockPos wdAnchor;
    private int wdProgressTick, wdWorkTick = -1000, wdInv = -1, stuckLevel;
    private float wdMining;
    private boolean stuckFlag;

    /** Standing still on purpose (a line in the water, a brew, a watch): not a sign of being stuck. */
    void patient() { wdProgressTick = me.tickCount; jobTicks = 0; }

    /** Standing still in a fight (under a canopy, holding range): watchdog-calm, but the job clock still runs. */
    void stillPatient() { wdProgressTick = me.tickCount; }

    void markWork() { wdWorkTick = me.tickCount; if (stuckFlag) stuckFlag = false; }

    /** True once if the watchdog decided this job is hopeless; the brain gets FAILED and re-plans. */
    boolean stuckAbort() {
        markWork();
        if (!pendingAbort) return false;
        pendingAbort = false; endJob(); releaseStation();
        return true;
    }

    private boolean pendingAbort;

    private void watchdog() {
        int t = me.tickCount;
        if (t - wdWorkTick > 5) { wdProgressTick = t; wdAnchor = me.blockPosition(); stuckLevel = 0; pendingAbort = false; return; } // not working on anything
        int inv = 0;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) inv += me.inventory.getItem(i).getCount();
        boolean moved = wdAnchor == null || me.blockPosition().distSqr(wdAnchor) > 4;
        boolean gained = inv != wdInv, dug = mining != wdMining && mining > 0;
        if (moved) { wdAnchor = me.blockPosition(); }
        if (moved || gained || dug || station != null) wdProgressTick = t;
        // Only gaining the wanted item buys more search time. Any inventory change or
        // unrelated digging (pillaring/scaffold churn while searching for an unseen
        // block) resetting the clock let one cobbled_deepslate search run a whole
        // foundation milestone (segments 51206786809: job ticks 290/290 at cap).
        if (jobItem != null && count(jobItem) > jobHaveMark) { jobHaveMark = count(jobItem); jobTicks = 0; }
        if (gained) stuckLevel = 0;
        wdInv = inv; wdMining = mining;
        // An approach route being followed is bounded work, not being stuck: its step timeout
        // replans, and after three replans the block is skipped for five minutes. Aborting the
        // job here instead is what turned unreachable ore into a watchdog loop (issue #64).
        if (approachNodes != null && !restocking && t - approachStepSince < 700) { wdProgressTick = t; return; }
        // Prospecting is intentional underground work bounded by the job clock and its own
        // wedge guard; watchdog escape/abort here staircase-mined from y=-45 to the surface
        // with the iron pickaxe instead of branch-mining diamonds (run 50668395617).
        if ((prospectActive || t - lastProspectTick < 1200) && !escaping) { wdProgressTick = t; stuckLevel = 0; pendingAbort = false; return; }
        if (t - wdProgressTick < STUCK_TICKS) return;
        wdProgressTick = t; stuckLevel++;
        if (stuckLevel <= 2 || stuckLevel % 20 == 0) dbg("STUCK level " + stuckLevel + ": " + debugSnapshot());
        event("watchdog", "watchdog", "stuck", target, "level " + stuckLevel + " escaping=" + escaping
                + " miningAt=" + miningAt + " activity=" + activity());
        me.getNavigation().stop();
        giveUp("watchdog stuck level " + stuckLevel); wanderTo = null; if (!escaping) pillarBase = null; // mid-escape the pillar jump is the progress
        if (restockAt != null) { skipUntil.put(restockAt, t + 600); restockAt = null; }
        // Enclosed counts too: trapped inside its own shelter (roof overhead, doorway
        // path failing) is only ~3 below the heightmap, so below(6) never fired and
        // every gather failed "can't get to" in place (foundation run 50664070271).
        boolean enclosed = enclosedHere();
        if (stuckLevel >= 2 && (below(6) || enclosed) && !escaping && !me.isInWater() && !escapeCoolingDown()) { escaping = true; event("escape", "watchdog", "start", null, "stuck below ground enclosed=" + enclosed); dbg("stuck below ground: heading up"); }
        // While escaping, the ascent itself is the recovery: aborting the gather step stops the only
        // call that drives ascend(), and the brain re-plans into the same shaft forever (nightly 50568493067).
        if (stuckLevel >= 2 && !escaping && !prospectActive) pendingAbort = true; // prospecting relocates itself; abort looped at surface (run 50797557370) // second strike: let the brain re-plan (it reports "stuck" after three)
        else if (me.onGround()) me.getJumpControl().jump();
    }

    /** What its hands and feet are busy with, in words. */
    String activity() {
        String at = dragon.busy() ? dragon.activity()
                : me.brain().goal() instanceof Goal.Build b ? "building the " + b.name() + (buildAnchor == null ? "" : " at " + buildAnchor.toShortString())
                : explorer.active() ? explorer.describe()
                : restocking ? "collecting blocks to climb with (" + scaffoldCount() + "/" + restockWant + ")" + digging(restockAt)
                : escaping ? "heading up to the surface"
                : pillarBase != null ? "pillaring up"
                : detour != null ? "clearing the way" + digging(detour)
                : station != null ? "working at " + station.toShortString()
                : target != null ? (mining > 0 ? "mining" + digging(target) : "going to " + blockName(target) + " at " + target.toShortString())
                : prospectActive ? "prospecting " + prospectId + (mining > 0 ? digging(miningAt) : "")
                : !me.getNavigation().isDone() ? "walking" : "standing by";
        return at;
    }

    /** The same for a person to read: the end of "Right now I'm ...". */
    String doing() {
        if (dragon.busy()) return dragon.activity();
        if (me.brain().goal() instanceof Goal.Build b) return "building the " + b.name();
        if (explorer.active()) return explorer.describe();
        if (restocking) return "collecting blocks to climb with (" + scaffoldCount() + " of " + restockWant + ")";
        if (escaping) return "making my way back up to the surface";
        if (pillarBase != null) return "building up to reach it";
        if (detour != null) return "clearing " + blockName(detour).replace('_', ' ') + " out of the way";
        if (target != null) return (mining > 0 ? "breaking the " : "walking to the ") + blockName(target).replace('_', ' ');
        if (station != null) return "busy at the " + blockName(station).replace('_', ' ');
        if (prospectActive) return "digging to look for " + Explain.name(prospectId);
        return me.getNavigation().isDone() ? "looking for what to do next" : "walking";
    }

    private String blockName(BlockPos p) { return BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).getPath(); }

    private String digging(BlockPos p) { return p == null ? "" : ", digging " + blockName(p) + " at " + p.toShortString(); }

    /** Carried damageable tools with remaining durability: a pickaxe about to break is evidence, not a surprise. */
    private String toolDurability() {
        StringBuilder out = new StringBuilder("{");
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack st = me.inventory.getItem(i);
            if (st.isEmpty() || !st.isDamageableItem()) continue;
            if (out.length() > 1) out.append(", ");
            out.append(idOf(st)).append('=').append(st.getMaxDamage() - st.getDamageValue()).append('/').append(st.getMaxDamage());
        }
        return out.append('}').toString();
    }

    String debugSnapshot() {
        return "pos=" + me.blockPosition().toShortString() + " target=" + (target == null ? "none" : target.toShortString()) + " detour=" + (detour == null ? "none" : detour.toShortString())
                + " nav=" + (me.getNavigation().isDone() ? "idle" : "moving") + " onGround=" + me.onGround() + " inWater=" + me.isInWater() + " mining=" + mining
                + " health=" + me.getHealth() + " fall=" + me.fallDistance + " motionY=" + String.format(Locale.ROOT, "%.2f", me.getDeltaMovement().y)
                + " tools=" + toolDurability()
                + " station=" + station + " scaffold=" + scaffold.size() + " skipped=" + skipUntil.size() + " hand=" + me.getMainHandItem()
                + " navSkip=" + (navSkipTarget == null ? "none" : navSkipTarget.toShortString() + " until" + navSkipUntil)
                + " planFailedUntil=" + navPlanFailedUntil + " approach=" + (approachNodes == null ? "none" : approachNodes.size() + " nodes")
                + " hunt=" + huntKey + " prey=" + (huntPrey == null ? "none" : huntPrey.blockPosition().toShortString() + "/" + (int) huntPrey.getHealth() + "hp")
                + " drop=" + (lastDropAt == null ? "none" : lastDropAt.toShortString()) + " inv=" + inventory();
    }


    /**
     * Concise failure evidence for every test failure: final state, goal/plan context from the
     * caller, inventory/tools/POIs, per-direction dig reasons, block maps, the last few distinct
     * snapshots, collapsed movement waypoints/stops, and a meaningful decision/action timeline.
     * Raw per-tick state remains in the debug log artifact; this dump is bounded and readable.
     * Read-only: evaluating directions never digs or places.
     */
    List<String> failureDumpLines() {
        List<String> out = new ArrayList<>();
        BlockPos feet = me.blockPosition();
        out.add("state: dim=" + level().dimension().location() + " pos=" + feet.toShortString()
                + " exact=" + String.format(Locale.ROOT, "%.2f,%.2f,%.2f", me.getX(), me.getY(), me.getZ())
                + " biome=" + level().getBiome(feet).unwrapKey().map(k -> k.location().toString()).orElse("?")
                + " gametime=" + level().getGameTime() + " daytime=" + level().getDayTime()
                + " difficulty=" + level().getDifficulty() + " raining=" + level().isRaining() + " thundering=" + level().isThundering()
                + " canSeeSky=" + level().canSeeSky(feet.above()) + " surfaceAround=" + surfaceAround()
                + " timeOfDay=" + (level().getDayTime() % 24000)
                + " monsters128=" + level().getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                        me.getBoundingBox().inflate(128),
                        m -> m.getType().getCategory() == net.minecraft.world.entity.MobCategory.MONSTER).size()
                + " spiders128=" + level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        me.getBoundingBox().inflate(128),
                        e -> CompanionEntity.typeId(e).equals("minecraft:spider")).size());
        var nearestSpider = level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        me.getBoundingBox().inflate(160),
                        e -> CompanionEntity.typeId(e).equals("minecraft:spider") && e.isAlive())
                .stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
        var nearestCow = level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        me.getBoundingBox().inflate(160),
                        e -> CompanionEntity.typeId(e).equals("minecraft:cow") && e.isAlive())
                .stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
        out.add(Compat.spawnerStats()
                + " nearestSpider=" + (nearestSpider == null ? "none"
                        : nearestSpider.blockPosition().toShortString()
                                + " dist=" + String.format(Locale.ROOT, "%.1f", Math.sqrt(me.distanceToSqr(nearestSpider))))
                + " nearestCow=" + (nearestCow == null ? "none"
                        : nearestCow.blockPosition().toShortString()
                                + " dist=" + String.format(Locale.ROOT, "%.1f", Math.sqrt(me.distanceToSqr(nearestCow)))));
        out.add("body: health=" + me.getHealth() + "/" + me.getMaxHealth()
                + " hunger=" + me.hunger().food() + "/20 saturation=" + me.hunger().saturation()
                + " air=" + me.getAirSupply() + " xpLevel=" + me.experience().level()
                + " onGround=" + me.onGround() + " inWater=" + me.isInWater() + " inLava=" + me.isInLava() + " inWall=" + me.isInWall()
                + " fall=" + me.fallDistance + " motion=" + me.getDeltaMovement() + " effects=" + me.getActiveEffects());
        var brain = me.brain();
        out.add("goal: " + brain.goal() + (brain.idleDriven() ? " (idle chore)" : "")
                + " queued=" + brain.queued()
                + (brain.goal() instanceof Goal.Obtain o
                        ? " have=" + count(o.item()) + " need=" + o.count() : "")
                + (brain.problem().isEmpty() ? "" : " problem=" + brain.problem()));
        if (brain.goal() instanceof Goal.Obtain obtain)
            out.add("sources: " + KnowledgeLoader.KNOWLEDGE.sourcesFor(obtain.item()).stream()
                    .map(src -> src.kind() + ":" + src.id() + " yield=" + src.yield() + " cost=" + src.cost()
                            + " factor=" + seen.factor(src) + " seen=" + seen.count(src.id())
                            + " search=" + src.search()).toList());
        out.add("sampling notes: " + KnowledgeLoader.SAMPLING_NOTES.stream().limit(40).toList());
        var plan = brain.plan();
        out.add("plan: " + (plan.isEmpty() ? "none remaining"
                : (brain.planSize() - plan.size() + 1) + "/" + brain.planSize() + " current=" + plan.get(0)
                        + " remaining=" + plan.subList(0, Math.min(12, plan.size()))
                        + (plan.size() > 12 ? " +" + (plan.size() - 12) + " more" : "")));
        out.add("pois: " + poiSummary());
        out.add("activity: " + activity() + " problem=" + reporter.problem() + " stuckLevel=" + stuckLevel + " escaping=" + escaping);
        out.add("job: key=" + jobKey + " ticks=" + jobTicks + "/" + jobTotalTicks + " anchor=" + jobAnchor
                + " target=" + target + " detour=" + detour + " station=" + station + " restocking=" + restocking
                + " scaffold=" + scaffold + " skipUntil=" + skipUntil);
        out.add("prospect: id=" + prospectId + " active=" + prospectActive + " y=" + prospectY + " heading=" + pdir
                + " cursor=" + prospectCursor + " cyc=" + prospectCyc + " k=" + prospectK
                + " advances=" + prospectAdvances + " blocked=" + prospectBlocked + " lastTick=" + lastProspectTick
                + " phaseTicks water=" + prospectWaterTicks + " stair=" + prospectStairTicks
                + " branch=" + prospectBranchTicks + " wedgedTotal=" + prospectWedgedTotal
                + " relocateTotal=" + prospectRelocateTotal
                + " retrieveTotalTicks=" + retrieveTotalTicks + " inWallTicks=" + inWallTicks
                + " toolBreakTotal=" + toolBreakTotal);
        out.add("mining: progress=" + mining + " at=" + miningAt + " perCell=" + cellProgress);
        out.add("inventory: " + inventory());
        out.add("tools: " + toolDurability() + " hand=" + me.getMainHandItem() + " offhand=" + me.getOffhandItem());
        out.add("per-direction dig evaluation (tunnel / stair-down / stair-up cells, read-only):");
        for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos a = feet.relative(dir);
            out.add("  " + dir + " tunnel dest=" + a.toShortString() + " " + digReason(java.util.List.of(a, a.above()), a)
                    + " | stair-down dest=" + a.below().toShortString() + " " + digReason(java.util.List.of(a.above(), a, a.below()), a.below())
                    + " | stair-up dest=" + a.above().toShortString() + " " + digReason(java.util.List.of(a.above(), a.above(2)), a.above()));
        }
        out.add("block map 3x3 by layer (rows z-1..z+1, cols x-1..x+1, @ = companion feet/head):");
        for (int dy = 2; dy >= -5; dy--) {
            StringBuilder layer = new StringBuilder("  y=" + (feet.getY() + dy) + ":");
            for (int dz = -1; dz <= 1; dz++) {
                layer.append(" [");
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx > -1) layer.append(", ");
                    layer.append(dx == 0 && dz == 0 && (dy == 0 || dy == 1) ? "@" : blockName(feet.offset(dx, dy, dz)));
                }
                layer.append(']');
            }
            out.add(layer.toString());
        }
        StringBuilder sym = new StringBuilder("symbol map 5x5 (~ water, ! lava, # solid, + passable, . air, @ itself):");
        for (int dy = 2; dy >= -1; dy--) {
            sym.append("  y").append(dy >= 0 ? "+" : "").append(dy).append('=');
            for (int dz = -2; dz <= 2; dz++) {
                if (dz > -2) sym.append('/');
                for (int dx = -2; dx <= 2; dx++) sym.append(dx == 0 && dz == 0 && (dy == 0 || dy == 1) ? '@' : symbol(feet.offset(dx, dy, dz)));
            }
        }
        out.add(sym.toString());
        snapshots.add(me.tickCount, debugSnapshot());
        out.add("last snapshots (distinct, repeats collapsed):");
        snapshots.lines().forEach(l -> out.add("  " + l));
        out.add("movement (waypoints/stops, repeats collapsed):");
        movement.lines().forEach(l -> out.add("  " + l));
        out.add("decision/action timeline (meaningful events, repeats collapsed):");
        recentEvents(60).forEach(l -> out.add("  " + l));
        return out;
    }

    /** Why digCells would block on these cells/dest, evaluated without changing the world. */
    private String digReason(java.util.List<BlockPos> cells, BlockPos dest) {
        for (BlockPos cell : cells) {
            BlockState st = level().getBlockState(cell);
            if (st.isAir() || !st.getFluidState().isEmpty() && !st.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) continue;
            if (lavaUnsafe(cell)) return "BLOCKED lava beside " + cell.toShortString() + "=" + blockName(cell);
            if (st.getDestroySpeed(level(), cell) < 0) return "BLOCKED unbreakable " + cell.toShortString() + "=" + blockName(cell);
            if (cell.equals(me.blockPosition().below())) return "BLOCKED own floor (never dig straight down)";
            return "dig " + cell.toShortString() + "=" + blockName(cell);
        }
        if (lavaUnsafe(dest)) return "BLOCKED lava beside dest=" + blockName(dest);
        if (!level().getFluidState(dest.below()).isEmpty()) return "BLOCKED fluid under landing=" + blockName(dest.below());
        if (!solid(dest.below()))
            return scaffoldItem() != null ? "bridge landing with " + scaffoldItem() + " at " + dest.below().toShortString()
                    : "BLOCKED cave drop under landing, no scaffold";
        return "step to " + dest.toShortString() + "=" + blockName(dest) + " floor=" + blockName(dest.below());
    }

    // ---- the record kept while in danger ----------------------------------------------------

    private float diagHealth;
    private int diagUntil;
    private long lastDiagWall;

    /** Once a second while short of air, in lava, stuck in a block, stuck on a job, or for 10 s after being hurt. */
    private void diagnose() {
        if (me.getHealth() < diagHealth) diagUntil = me.tickCount + 200;
        diagHealth = me.getHealth();
        if (me.tickCount % 20 != 0) return;
        long now = System.currentTimeMillis();
        if (now - lastDiagWall < 1000) return; // at unlimited tick rate, once per game second is a log flood
        if (me.isUnderWater() || me.getAirSupply() < me.getMaxAirSupply() || me.isInLava() || me.isInWall() || stuckLevel > 0 || me.tickCount < diagUntil) { lastDiagWall = now; diag(""); }
    }

    /**
     * One line of state, then the blocks around: layers from two above the feet to one below, each a 5x5 square with rows
     * north to south and columns west to east, the companion in the middle.
     */
    void diag(String why) {
        BlockPos feet = me.blockPosition(), head = BlockPos.containing(me.getX(), me.getEyeY(), me.getZ());
        Vec3 v = me.getDeltaMovement();
        DebugLog.log(me.getName().getString(), String.format(Locale.ROOT, "diag %sair=%d/%d health=%.1f pos=%.2f,%.2f,%.2f motion=%.2f,%.2f,%.2f %s%s%s overhead: %s | %s",
                why.isEmpty() ? "" : why + " ", me.getAirSupply(), me.getMaxAirSupply(), me.getHealth(), me.getX(), me.getY(), me.getZ(), v.x, v.y, v.z,
                me.isUnderWater() ? "head-under " : "", me.onGround() ? "on-ground " : "", me.getNavigation().isDone() ? "nav-idle" : "nav-moving", overhead(head), activity()));
        StringBuilder b = new StringBuilder("diag blocks (~ water, ! lava, # solid, + passable, . air, @ itself)");
        for (int dy = 2; dy >= -1; dy--) {
            b.append("  y").append(dy >= 0 ? "+" : "").append(dy).append('=');
            for (int dz = -2; dz <= 2; dz++) {
                if (dz > -2) b.append('/');
                for (int dx = -2; dx <= 2; dx++) b.append(dx == 0 && dz == 0 && (dy == 0 || dy == 1) ? '@' : symbol(feet.offset(dx, dy, dz)));
            }
        }
        DebugLog.log(me.getName().getString(), b.toString());
    }

    private char symbol(BlockPos p) {
        BlockState s = level().getBlockState(p);
        var fluid = s.getFluidState();
        if (!s.getCollisionShape(level(), p).isEmpty()) return '#';
        if (!fluid.isEmpty()) return fluid.is(net.minecraft.tags.FluidTags.LAVA) ? '!' : '~';
        return s.isAir() ? '.' : '+';
    }

    /** What is above the head: how far to the water's surface, or what is in the way first. */
    private String overhead(BlockPos head) {
        for (int up = 0; up <= 64; up++) {
            BlockPos p = head.above(up);
            if (!level().getBlockState(p).getCollisionShape(level(), p).isEmpty()) return blockName(p) + " " + up + " up";
            if (level().getFluidState(p).isEmpty()) return "surface " + up + " up";
        }
        return "water for 64+";
    }

    /** Out of air and not getting out by swimming: to the nearest dry spot, if there is one. */
    void teleportToAir() {
        BlockPos dry = nearestDrySpot();
        if (dry == null) return;
        diag("teleporting to " + dry.toShortString());
        me.teleportTo(dry.getX() + 0.5, dry.getY(), dry.getZ() + 0.5);
        scaffold.clear();
        me.getNavigation().stop();
    }

    /**
     * Last-resort body safety, whatever the brain is doing: dig gravel/sand out of the head
     * cell before it suffocates (iron segment run 50611815808 died inWall at 95,19,317
     * heading up an escape staircase into a gravel column, hand-mining with no pickaxe left),
     * and clutch a fall -- water bucket first, else a scaffold block under the feet -- rather
     * than taking a cave/cliff drop at full damage.
     */
    private void safetyReflex() {
        if (me.isInWall()) { inWallTicks++; suffocationTick = me.tickCount; }
        BlockPos head = me.blockPosition().above();
        BlockState hs = level().getBlockState(head);
        BlockPos buried = me.blockPosition();
        BlockState fs = level().getBlockState(buried);
        if (me.isInWall() && !fs.getCollisionShape(level(), buried).isEmpty() && fs.getDestroySpeed(level(), buried) >= 0) {
            mineCell(buried); // buried to the waist (escape staircase, run 50684716663): dig out, don't suffocate in place
            return;
        }
        if (me.isInWall() && fs.getCollisionShape(level(), buried).isEmpty()
                && hs.getCollisionShape(level(), head).isEmpty()) {
            // Own cells are open but the bounding box overlaps a neighbouring
            // column (drifted against an obsidian pillar while mining cage bars
            // at 39,74,0, dragon arena run 51275610503, suffocated in place):
            // centre on our own cell, away from the overlapping column.
            me.getNavigation().stop();
            me.getMoveControl().setWantedPosition(buried.getX() + 0.5, me.getY(), buried.getZ() + 0.5, 1.0);
            return;
        }
        if (!hs.getCollisionShape(level(), head).isEmpty() && (me.isInWall() || hs.getBlock() instanceof net.minecraft.world.level.block.FallingBlock)) {
            if (hs.getDestroySpeed(level(), head) >= 0) mineCell(head);
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos side = me.blockPosition().relative(dir);
                if (open(side) && open(side.above())) {
                    me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY(), side.getZ() + 0.5, 1.0);
                    break;
                }
            }
            return;
        }
        if (me.onGround() || me.isInWater() || me.getDeltaMovement().y > -0.4 || me.fallDistance < 1) return;
        BlockPos feet = BlockPos.containing(me.getX(), me.getY() - 0.5, me.getZ());
        int ground = feet.getY();
        while (ground > level().getMinBuildHeight() && open(new BlockPos(feet.getX(), ground, feet.getZ()))) ground--;
        int drop = feet.getY() - ground;
        if (drop < 3) return; // a hop down, not a fall worth clutching
        if (count("minecraft:water_bucket") > 0 && drop <= 8 && level().getBlockState(feet).canBeReplaced() && mayChange(feet)) {
            level().setBlock(feet, net.minecraft.world.level.block.Blocks.WATER.defaultBlockState(), 3);
            removeItems("minecraft:water_bucket", 1);
            keepOrDrop(new ItemStack(BuiltInRegistries.ITEM.get(Compat.id("minecraft:bucket"))));
            dbg("fall clutch: water bucket at " + feet.toShortString() + " (drop " + drop + ", health " + me.getHealth() + ")");
            return;
        }
        String id = scaffoldItem();
        if (id != null && level().getBlockState(feet).canBeReplaced() && placeScaffold(feet, id))
            dbg("fall clutch: scaffold " + id + " at " + feet.toShortString() + " (drop " + drop + ", health " + me.getHealth() + ")");
    }

    void tickServer() {
        if (usingHeldItem()) useHeldItemStep(); // use duration advances whoever asked
        // Dimension change on the same entity = portal crossing (death respawn is a new
        // entity with its own die/respawn events). Record it as a decision event with
        // reason, so a dump can distinguish portal crossing from death (dragon arena
        // run 51291475860: respawn order started in overworld, cause indistinguishable).
        String dim = dimensionId();
        if (lastDimension == null) lastDimension = dim;
        else if (!lastDimension.equals(dim)) {
            String reason = "from " + lastDimension + " to " + dim + " health=" + (int) me.getHealth()
                    + " portalTravelling=" + portalTravelling() + " portalTarget=" + portalTargetDim;
            event("survival", "dimension", "change", me.blockPosition(), reason);
            dbg("dimension change " + reason + " at " + me.blockPosition().toShortString());
            lastDimension = dim;
        }
        ServerPlayer owner = me.ownerPlayer();
        if (owner != null) {
            Vec3 p = owner.position();
            if (p.distanceToSqr(lastOwnerPos) > 0.04) { lastOwnerPos = p; lastOwnerMove = me.tickCount; }
            idleTicks = me.tickCount - lastOwnerMove;
        } else {
            idleTicks = Integer.MAX_VALUE / 2; // no owner: free to work on its own
        }
        if (lastFought != null && !lastFought.isAlive()) {
            absorbFresh(lastFought.getBoundingBox().inflate(4.0));
            if ((lastFought.deathTime > 0 || lastFought.getHealth() <= 0) && me.distanceToSqr(lastFought) < 1024)
                me.gainXp(Compat.experienceReward(lastFought, level(), me), "kill");
            lastFought = null;
        }
        // The brain may stop calling craft() once the item count is met; tidy up a station left standing.
        if (station != null && me.tickCount - lastStationTick > 10) releaseStation();
        dragon.abandon(); // a dropped dragon order must not leave its stand-in player in the End
        if (me.tickCount % 20 == 0) {
            BlockPos feet = me.blockPosition();
            movement.add(me.tickCount, feet.getX(), feet.getY(), feet.getZ(), activity(),
                    target == null ? "" : target.toShortString(),
                    me.getNavigation().isDone() ? "idle" : "moving");
        }
        safetyReflex();
        watchdog();
        diagnose();
        if (me.tickCount % 200 == 0) {
            String snapshot = debugSnapshot();
            snapshots.add(me.tickCount, snapshot);
            if (DebugLog.on()) dbg("snapshot " + snapshot);
        }
        pickUpItems();
        swim();
        if (--seenCooldown <= 0 && Budget.heavy(level())) { seenCooldown = 100; scanSeen(); }
        if (attackCooldown > 0) attackCooldown--;
    }

    /**
     * Deposit what a break or kill just spawned straight into the inventory, skipping the item entity's whole
     * lifecycle (spawn packet, physics, walk-over pickup). Only items born this tick or the last are taken, from one
     * small box query per event, so mod-specific drops (loot modifiers, vein miners, custom break hooks) are
     * included because they have already happened. Whatever doesn't fit or isn't allowed stays on the ground.
     */
    void absorbFresh(net.minecraft.world.phys.AABB box) {
        if (!SettingsStore.SETTINGS.autoLoot) return;
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, box, e -> e.isAlive() && e.tickCount <= 2)) {
            ItemStack stack = ie.getItem();
            if (!PrefsStore.PREFS.allowed(idOf(stack)) || spoilCapped(idOf(stack)) || tossedForRoom(ie)) continue;
            ItemStack rest = tossSpoilFor(me.inventory.stow(stack.copy()));
            absorbed += stack.getCount() - rest.getCount();
            if (rest.isEmpty()) ie.discard(); else ie.setItem(rest);
        }
    }

    private int absorbed; // items deposited straight into the inventory (shown by /companion status)

    /** Experience orbs its own work just spawned (an ore, a furnace, a grindstone): taken before they drift to anyone else. */
    void absorbXp(net.minecraft.world.phys.AABB box, String source) {
        int points = 0;
        for (var orb : level().getEntitiesOfClass(net.minecraft.world.entity.ExperienceOrb.class, box,
                e -> e.isAlive() && e.tickCount <= 2)) {
            points += orb.getValue();
            orb.discard();
        }
        if (points > 0) me.gainXp(points, source);
    }

    private void pickUpItems() {
        if (!me.isAlive()) return; // a corpse must not re-collect its own death drops
        // Orbs it walks through are its, as they would be a player's (a thrown bottle feeds it too).
        int points = 0;
        for (var orb : level().getEntitiesOfClass(net.minecraft.world.entity.ExperienceOrb.class,
                me.getBoundingBox().inflate(1.0, 0.5, 1.0), e -> e.isAlive())) {
            points += orb.getValue();
            orb.discard();
        }
        if (points > 0) me.gainXp(points, "orb");
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, me.getBoundingBox().inflate(2.0, 1.0, 2.0), e -> !e.hasPickUpDelay() && e.isAlive())) {
            ItemStack stack = ie.getItem();
            if (!PrefsStore.PREFS.allowed(idOf(stack)) || spoilCapped(idOf(stack)) || tossedForRoom(ie)) continue;
            ItemStack rest = tossSpoilFor(me.inventory.stow(stack.copy()));
            if (rest.isEmpty()) ie.discard(); else if (rest.getCount() != stack.getCount()) ie.setItem(rest);
        }
    }

    /** Count blocks around the companion so the planner knows what's really nearby. */
    private void scanSeen() {
        Map<String, Integer> counts = new HashMap<>();
        BlockPos c = me.blockPosition();
        int r = SCAN_RADIUS; // same reach findBlock gathers from: planner must not call nearby ore/wheat unseen
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -r; x <= r; x++) for (int y = -r / 2; y <= r; y++) for (int z = -r; z <= r; z++) {
            BlockState s = level().getBlockState(m.set(c.getX() + x, c.getY() + y, c.getZ() + z));
            // No x-ray: only blocks with a clear line of sight count as seen. An exposed
            // cave ore behind stone is not knowledge a player would have.
            if (!s.isAir() && visible(m) && (!KnowledgeLoader.grows(s.getBlock()) || KnowledgeLoader.ripe(s))) counts.merge(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString(), 1, Integer::sum);
        }
        // One sensing rule: mobs count only with line of sight, same as blocks.
        for (LivingEntity e : level().getEntitiesOfClass(LivingEntity.class, me.getBoundingBox().inflate(24))) {
            if (e != me && me.hasLineOfSight(e)) counts.merge(CompanionEntity.typeId(e), 1, Integer::sum);
        }
        seen.replace(counts);
        refreshPoiFactors();
        seen.setBlocked(KnowledgeLoader.blockedHere(level()));
    }

    // ---- Body -------------------------------------------------------------------

    @Override public String stateFingerprint() {
        BlockPos p = me.blockPosition();
        return level().dimension().location() + "|chunk " + (p.getX() >> 4) + "," + (p.getZ() >> 4)
                + "|" + (surfaceHere() ? "surface" : "underground")
                + "|" + new java.util.TreeMap<>(inventory())
                + "|" + new java.util.TreeMap<>(stored())
                + "|seen" + seen.snapshot();
    }

    @Override public Map<String, Integer> inventory() {
        Map<String, Integer> inv = new HashMap<>();
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (!s.isEmpty()) inv.merge(qualifiedId(s), s.getCount(), Integer::sum);
        }
        for (ItemStack s : me.inventory.packed()) inv.merge(qualifiedId(s), s.getCount(), Integer::sum);
        // Worn armour/offhand are held too: not counting them made the planner
        // craft a duplicate iron set while wearing diamond (pearls segment
        // run 51453383049: plan for 24 ender pearls included 24 raw iron and
        // a full iron armour set despite the defined diamond kit).
        for (EquipmentSlot slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND)) {
            ItemStack s = me.getItemBySlot(slot);
            if (!s.isEmpty()) inv.merge(qualifiedId(s), s.getCount(), Integer::sum);
        }
        return inv;
    }

    /**
     * The planner identity of a carried stack: a filled Tech Reborn cell is qualified by
     * its fluid (techreborn:cell|techreborn:diesel), an empty cell and everything else
     * keep their plain id. Counting plain cells alone is what stops the wrong fluid
     * planning as the right one.
     */
    static String qualifiedId(ItemStack s) {
        String id = idOf(s);
        if (!id.equals("techreborn:cell")) return id;
        return dev.playertwo.core.knowledge.Filled.qualify(id, Platform.heldFluid(s));
    }

    @Override
    public Set<String> wornOut() {
        Set<String> worn = new HashSet<>(), good = new HashSet<>();
        List<ItemStack> all = me.inventory.packed();
        for (int i = 0; i < me.inventory.getContainerSize(); i++) all.add(me.inventory.getItem(i));
        for (ItemStack s : all) {
            if (!s.isEmpty() && s.isDamageableItem()) (s.getDamageValue() >= s.getMaxDamage() * 0.9 ? worn : good).add(idOf(s));
        }
        worn.removeAll(good);
        return worn;
    }

    @Override
    public java.util.List<dev.playertwo.core.category.inventory.DefaultStocking.Copy> toolCopies() {
        var out = new java.util.ArrayList<dev.playertwo.core.category.inventory.DefaultStocking.Copy>();
        List<ItemStack> all = me.inventory.packed();
        for (int i = 0; i < me.inventory.getContainerSize(); i++) all.add(me.inventory.getItem(i));
        for (EquipmentSlot slot : EquipmentSlot.values()) all.add(me.getItemBySlot(slot));
        for (ItemStack s : all) {
            if (s.isEmpty() || !s.isDamageableItem()) continue;
            String item = idOf(s);
            String kind = KnowledgeLoader.TOOLS.kindOf(item);
            if (kind == null) continue;
            double left = s.getMaxDamage() <= 0 ? 1.0
                    : Math.max(0, 1.0 - (double) s.getDamageValue() / s.getMaxDamage());
            out.add(new dev.playertwo.core.category.inventory.DefaultStocking.Copy(
                    item, kind, KnowledgeLoader.TOOLS.tierOf(item), left));
        }
        return out;
    }

    int count(String item) { return inventory().getOrDefault(item, 0); }

    static String idOf(ItemStack s) { return dev.playertwo.mc.category.perception.Recognition.idOf(s); }

    @Override
    public int ownerIdleTicks() { return idleTicks; }

    @Override
    public void say(String message) { reporter.say(message); }

    private BlockPos followFrom;
    private int followStillSince;

    @Override
    public Status followOwner(double comfortable) {
        ServerPlayer owner = me.ownerPlayer();
        if (owner == null) return Status.RUNNING;
        if (owner.level() != me.level()) {
            // Follow intent is (owner dimension, owner cell) to Navigate: the
            // portal transit leg is inside the route, never a teleport.
            navigate(owner.level().dimension().location().toString(), owner.blockPosition());
            return Status.RUNNING;
        }
        LivingEntity threat = threatTo(owner);
        if (threat != null) { fight(threat); return Status.RUNNING; }
        double d = me.distanceToSqr(owner);
        // Left behind, or not getting any closer for a while (a cliff, a river, a hole): come the way a pet would.
        if (followFrom == null || d <= (comfortable + 3) * (comfortable + 3) || me.blockPosition().distSqr(followFrom) > 4) { followFrom = me.blockPosition(); followStillSince = me.tickCount; }
        // No teleport fallback in Follow/Come (primitive contract): navigate,
        // or fail with the blocked reason navigation recorded.
        if (d > comfortable * comfortable) gotoEntity(owner);
        else me.getNavigation().stop();
        me.getLookControl().setLookAt(owner);
        return Status.RUNNING;
    }

    /** Only what is actually attacking: a mob targeting the owner or us, or whatever last hit the owner. Neutral mobs are left alone. */
    private LivingEntity threatTo(ServerPlayer owner) {
        return level().getEntitiesOfClass(Mob.class, owner.getBoundingBox().inflate(32), m -> m.isAlive() && m instanceof Enemy
                && !(m instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon)
                && (m.getTarget() == owner || m.getTarget() == me || owner.getLastHurtByMob() == m)
                && (me.distanceToSqr(m) <= 100 || Survivor.traitsOf(m).highThreat() || Survivor.traitsOf(m).shelterMelee()))
                .stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
    }

    @Override
    public Status stay() { me.getNavigation().stop(); return Status.RUNNING; }

    @Override public Status comeToOwner(double comfortable) {
        ServerPlayer owner = me.ownerPlayer();
        if (owner == null) { fail("no owner to come to"); return Status.FAILED; }
        if (owner.level() != me.level()) { navigate(owner.level().dimension().location().toString(), owner.blockPosition()); return Status.RUNNING; }
        if (me.distanceToSqr(owner) <= comfortable * comfortable) {
            me.getNavigation().stop();
            event("follow", "come", "arrived", owner.blockPosition(), "come terminates on arrival, no teleport");
            return Status.SUCCESS;
        }
        gotoEntity(owner);
        return Status.RUNNING;
    }

    private int sleepSince = -1;

    /** Sleep primitive: nearest standing bed (derived BedBlock), respawn set, sleep when night allows. */
    @Override public Status sleep() {
        long tod = level().getDayTime() % 24000;
        boolean night = tod >= 12542 && tod < 23460;
        if (me.isSleeping()) {
            if (sleepSince < 0) sleepSince = me.tickCount;
            if (!night || me.tickCount - sleepSince > 200) {
                me.stopSleeping(); sleepSince = -1;
                event("sleep", "sleep", "woke", me.blockPosition(), "slept, respawn set");
                return Status.SUCCESS;
            }
            return Status.RUNNING;
        }
        BlockPos bed = null; double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(me.blockPosition().offset(-24, -8, -24), me.blockPosition().offset(24, 8, 24))) {
            if (!(level().getBlockState(q).getBlock() instanceof net.minecraft.world.level.block.BedBlock)) continue;
            double d = q.distSqr(me.blockPosition());
            if (d < bd) { bd = d; bed = q.immutable(); }
        }
        if (bed == null) { fail("no bed standing nearby to sleep in"); return Status.FAILED; }
        me.setRespawnBed((net.minecraft.server.level.ServerLevel) level(), bed);
        if (!night) { fail("it is day: bed respawn set at " + bed.toShortString() + ", cannot sleep until night"); return Status.FAILED; }
        if (bd > 9) { travelNav(bed); return Status.RUNNING; }
        me.getNavigation().stop();
        me.startSleeping(bed);
        sleepSince = me.tickCount;
        event("sleep", "sleep", "asleep", bed, "night sleep in derived bed, respawn set");
        return Status.RUNNING;
    }

    /** Placing category: one carried block item onto the nearest dry, reachable
     *  cell with solid ground, through the general placeCell primitive (support,
     *  orientation and multi-cell shape derived there). No item-specific path:
     *  a bed, station or layout block all place this way. */
    @Override public Status place(String item) {
        if (count(item) == 0) { fail("I have no " + item + " to place"); return Status.FAILED; }
        BlockPos base = me.blockPosition();
        java.util.List<BlockPos> cells = new java.util.ArrayList<>();
        for (int dx = -3; dx <= 3; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -3; dz <= 3; dz++) {
            BlockPos q = base.offset(dx, dy, dz);
            if (!level().getBlockState(q).canBeReplaced() || !level().getFluidState(q).isEmpty()) continue;
            if (!level().getBlockState(q.below()).isSolid() || !level().getFluidState(q.below()).isEmpty()) continue;
            if (!mayChange(q) || new net.minecraft.world.phys.AABB(q).intersects(me.getBoundingBox())) continue;
            if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(q)) > REACH_SQ) continue;
            cells.add(q.immutable());
        }
        cells.sort(java.util.Comparator.comparingDouble(q -> q.distSqr(base) + Math.abs(q.getY() - base.getY()) * 2));
        for (BlockPos q : cells) if (placeCell(q, item, null)) {
            event("place", "placeNearby", "placed", q, item + " on dry reachable cell");
            return Status.SUCCESS;
        }
        fail("no dry reachable cell to place " + item);
        return Status.FAILED;
    }

    // ---- water ------------------------------------------------------------------------

    private BlockPos waterFrom;
    private int waterSince;

    /**
     * Not getting anywhere in water for 10 s: swim for dry ground and jump onto 1-block ledges;
     * if still stuck after a few seconds, dig a 1-block step or place a scaffold block to climb out;
     * after 30 s, teleport there as a last resort (when that is allowed).
     */
    private void swim() {
        if (!me.isInWater()) { waterFrom = null; return; }
        if (waterFrom == null || me.blockPosition().distSqr(waterFrom) > 9) { waterFrom = me.blockPosition(); waterSince = me.tickCount; return; }
        int held = me.tickCount - waterSince;
        if (held < 200) return;
        if (me.isUnderWater() && me.getAirSupply() < me.getMaxAirSupply() * 6 / 10) return; // Survivor.surface() is getting air
        boolean giveUp = held >= 600 && SettingsStore.SETTINGS.teleport;
        if (!giveUp && held < 260 && !me.getNavigation().isDone()) return; // already headed somewhere
        BlockPos dry = nearestDrySpot();
        if (dry == null) return;
        if (!giveUp) {
            travelNav(dry); // goto dry cell: swim/exit/dig-step costed in one plan
            return;
        }
        waterFrom = null;
        dbg("stuck in water: teleporting to " + dry.toShortString());
        me.teleportTo(dry.getX() + 0.5, dry.getY(), dry.getZ() + 0.5);
        scaffold.clear();
        me.getNavigation().stop();
    }


    boolean solid(BlockPos p) { return !level().getBlockState(p).getCollisionShape(level(), p).isEmpty(); }


    private BlockPos nearestDrySpot() {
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

    boolean open(BlockPos p) { return level().getBlockState(p).getCollisionShape(level(), p).isEmpty() && level().getFluidState(p).isEmpty(); }

    // ---- gathering ----------------------------------------------------------------

    @Override
    public void anchorGoal() { jobAnchor = me.blockPosition(); wanderTo = null; searchPlan = null; searchLegTarget = null; }

    @Override
    public void anchorIdle() {
        // Idle chores work around the owner (or the base POI), never wherever the
        // previous job happened to end: chained chores walked 1000+ blocks into
        // unloaded chunks after the base-kit outcome had already completed (#68).
        var owner = me.ownerPlayer();
        BlockPos base = poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        jobAnchor = owner != null && owner.level() == me.level() ? owner.blockPosition()
                : base != null ? base : me.blockPosition();
        wanderTo = null; searchPlan = null; searchLegTarget = null;
    }

    // ---- shared POIs: work at the base/farm/ranch/mine, not wherever we stand ----
    void registerPoi(dev.playertwo.core.work.Pois.Kind kind, String name, BlockPos at, int radius, String detail) {
        var data = WorldData.get(level().getServer());
        if (!data.pois(me.ownerId()).register(kind, name, WorldData.spot(level(), at), radius, detail)) return;
        data.changed();
        event("poi", "registerPoi", kind.name().toLowerCase(java.util.Locale.ROOT), at, name + " " + detail);
    }

    /** Observed storage is base storage: register STORAGE POI so blocked-goal
     *  base return has somewhere to go even without a shelter build. */
    void noteStorage(BlockPos at) {
        BlockPos known = poiAt(dev.playertwo.core.work.Pois.Kind.STORAGE);
        if (known == null || !known.equals(at))
            registerPoi(dev.playertwo.core.work.Pois.Kind.STORAGE, "storage chest", at, 8, "observed");
    }

    /** Nearest shared POI of a kind in this dimension, or null. */
    BlockPos poiAt(dev.playertwo.core.work.Pois.Kind kind) {
        var poi = WorldData.get(level().getServer()).pois(me.ownerId())
                .nearest(kind, WorldData.spot(level(), me.blockPosition()));
        return poi.map(p -> WorldData.pos(p.at())).orElse(null);
    }

    /** Price sources worked at a shared POI by distance to that POI, so the
     *  planner prefers the known ranch/mine/farm over unseen searching, and
     *  prices a far site honestly. Quantified goals only: this changes source
     *  cost, never invents a goal. */
    void refreshPoiFactors() {
        var pois = WorldData.get(level().getServer()).pois(me.ownerId());
        Map<String, Double> factors = new HashMap<>();
        var here = WorldData.spot(level(), me.blockPosition());
        for (var poi : pois.all()) {
            if (!poi.at().dim().equals(here.dim())) continue;
            double d = Math.sqrt(poi.at().x() - here.x() == 0 && poi.at().z() - here.z() == 0 ? 0
                    : Math.pow(poi.at().x() - here.x(), 2) + Math.pow(poi.at().z() - here.z(), 2));
            double factor = 0.5 + d / 64.0;
            switch (poi.kind()) {
                case RANCH -> factors.merge(poi.name(), factor, Math::min);
                case FARM -> { if (!poi.detail().isEmpty()) factors.merge(poi.detail(), factor, Math::min); }
                case MINE -> factors.merge("poi:mine", factor, Math::min);
                default -> { }
            }
        }
        // Prospectable sources share the mine POI price under their own ids.
        Double mine = factors.remove("poi:mine");
        if (mine != null) for (String id : KnowledgeLoader.PROSPECTABLE_IDS) factors.merge(id, mine, Math::min);
        seen.setPoiFactors(factors);
    }

    /** Player assignment entry point (/companion poi). */
    String assignPoi(String kindName, String name, BlockPos at) {
        dev.playertwo.core.work.Pois.Kind kind;
        try { kind = dev.playertwo.core.work.Pois.Kind.valueOf(kindName.toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException e) { return "unknown POI kind " + kindName + " (base farm ranch mine construction station storage portal)"; }
        var data = WorldData.get(level().getServer());
        data.pois(me.ownerId()).assign(kind, name, WorldData.spot(level(), at), 32);
        data.changed();
        event("poi", "assignPoi", kind.name().toLowerCase(java.util.Locale.ROOT), at, name);
        return kind.name().toLowerCase(java.util.Locale.ROOT) + " '" + name + "' set at " + at.toShortString()
                + " - work of that kind happens there until cleared";
    }

    String clearPoi(String kindName, String name) {
        dev.playertwo.core.work.Pois.Kind kind;
        try { kind = dev.playertwo.core.work.Pois.Kind.valueOf(kindName.toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException e) { return "unknown POI kind " + kindName; }
        var data = WorldData.get(level().getServer());
        boolean removed = data.pois(me.ownerId()).remove(kind, name);
        if (removed) data.changed();
        return removed ? "cleared " + kindName + (name == null ? "" : " '" + name + "'") : "no such POI";
    }

    String poiSummary() {
        var all = WorldData.get(level().getServer()).pois(me.ownerId()).all();
        if (all.isEmpty()) return "none";
        StringBuilder b = new StringBuilder();
        for (var p : all) b.append(p.kind()).append(' ').append(p.name()).append(" @ ").append(p.at().dim())
                .append(' ').append(p.at().show()).append(" r=").append(p.radius())
                .append(p.detail().isEmpty() ? "" : " (" + p.detail() + ")").append("; ");
        return b.toString();
    }

    @Override
    public Status gather(String item, int count, Source source) {
        // Ranch/hunt check for a herd/prey here first (a spawner farm underground is
        // legitimate work); every other gather gets out of the shaft first. Clearing
        // escaping for MOB here cancelled the ascent a prey-less hunt had just started,
        // so the order wandered underground until it failed (seed 42).
        // Chest fetch is a goto to a known cell: unified navigation digs/stairs
        // there directly, escape ascent must not preempt it (segments run
        // 51229987772 chest fetch failed x15 underground).
        if (escaping && source.kind() != Source.Kind.MOB && source.kind() != Source.Kind.RANCH
                && source.kind() != Source.Kind.CHEST
                && ascend()) { pendingAbort = false; markWork(); return Status.RUNNING; }
        // Generated ore is dug for, not refused: a watchdog abort relocates the branch
        // pattern instead of failing the gather back to a planner exclusion. Only an
        // actually-running prospect has a pattern to relocate: converting every abort
        // to a heading rotation while the seen-ore surface search wandered in water
        // looped diamond gear at one shoreline cell for the whole cap (run 50902929627,
        // stuck level 52150, target none, nav idle). Otherwise let stuckAbort fail it.
        if (source.prospectable() && pendingAbort) {
            // Consume the abort as a recorded relocation to new ground even
            // when prospecting was not active: otherwise stuckAbort fails
            // instantly, the brain re-picks the identical plan on unchanged
            // state, and the loop repeats (diamond42 arrow flint x283,
            // segments 51526953025).
            pendingAbort = false; relocateProspect("watchdog abort");
        }
        if (source.kind() == Source.Kind.BLOCK && replantAt != null && BuiltInRegistries.BLOCK.get(Compat.id(source.id())).defaultBlockState().is(BlockTags.LOGS)) pendingAbort = false; // waiting on our tree is progress
        if (stuckAbort()) { fail(below(6) ? "I can't get out from underground to reach " + source.id() : "I can't get to " + source.id()); return Status.FAILED; }
        if (source.kind() == Source.Kind.CHEST) {
            String key = item + "|" + count + "|chest";
            if (!key.equals(jobKey)) { jobKey = key; jobItem = item; jobBaseline = count(item); jobHaveMark = jobBaseline; }
            markWork();
            Status st = logistics.withdraw(item, count, jobBaseline);
            if (st != Status.RUNNING) jobKey = null;
            return st;
        }
        if (source.kind() == Source.Kind.PEER) {
            String key = item + "|" + count + "|peer";
            if (!key.equals(jobKey)) { jobKey = key; jobItem = item; jobBaseline = count(item); jobHaveMark = jobBaseline; }
            markWork();
            Status st = logistics.borrowFromPeer(item, count, jobBaseline);
            if (st != Status.RUNNING) jobKey = null;
            return st;
        }
        String key = item + "|" + count + "|" + source.kind() + "|" + source.id();
        if (!key.equals(jobKey)) { jobKey = key; wanted = source.kind() == Source.Kind.BLOCK ? wantedBlocks(item, source) : Set.of(); lastBulk = null; jobItem = item; jobBaseline = count(item); jobHaveMark = jobBaseline; jobTicks = 0; jobTotalTicks = 0; if (jobAnchor == null) {
                // Anchor the job at the shared POI for this work (ranch/farm/mine) so every
                // companion works the same ground; only a first-ever job anchors here.
                var poiKind = source.kind() == Source.Kind.RANCH ? dev.playertwo.core.work.Pois.Kind.RANCH
                        : source.prospectable() ? dev.playertwo.core.work.Pois.Kind.MINE
                        : source.kind() == Source.Kind.BLOCK && (KnowledgeLoader.grows(
                                BuiltInRegistries.BLOCK.get(Compat.id(source.id())))
                                || BuiltInRegistries.BLOCK.get(Compat.id(source.id())).defaultBlockState().is(BlockTags.LOGS))
                                ? dev.playertwo.core.work.Pois.Kind.FARM : null;
                BlockPos poi = poiKind == null ? null : poiAt(poiKind);
                jobAnchor = poi != null ? poi : me.blockPosition();
            } target = null; resetMining("gather", "job switch to " + key); scanCooldown = 0; prospectActive = false; surveyed.clear(); surveyPicks.clear(); coverage.clear(); searchPlan = null; searchLegTarget = null; event("gather", "gather", "job-switch", null, key); }
        if (count(item) - jobBaseline >= count) {
            if (!tree.isEmpty() && BuiltInRegistries.BLOCK.get(Compat.id(source.id())).defaultBlockState().is(BlockTags.LOGS) && finishTree() == Status.RUNNING) {
                jobTicks = 0; markWork(); return Status.RUNNING;
            }
            if (!scaffold.isEmpty() && tearDownScaffold() == Status.RUNNING) {
                jobTicks = 0; markWork(); return Status.RUNNING;
            }
            endJob(); return Status.SUCCESS;
        }
        // The tool this gather needs broke mid-job: fail at once so the brain re-plans with a
        // replacement, instead of prospecting by hand until it falls somewhere (iron segment
        // run 50611815808: pickaxes wore out branch-mining, hand-digging wandered to a fatal fall).
        // Prospectable gathers branch-mine host rock even when drop is by hand
        // (gravel->flint): no pickaxe at all must fail right-tool for replan,
        // not wander underground (segments 51241578378 tools={bow}).
        String needTool = source.tool() != null ? source.tool() : source.prospectable() ? "pickaxe:stone" : null;
        if (source.kind() == Source.Kind.BLOCK && needTool != null && KnowledgeLoader.TOOLS.acceptable(needTool).stream().noneMatch(t -> count(t) > 0)) {
            endJob(); fail("I don't have the right tool for " + source.id()); return Status.FAILED;
        }
        // Prospecting is bounded to the work area like wandering: branch-mining for an
        // ore that does not generate here (nether gold ore in the overworld) walked
        // 338+ blocks from the arena, relocating forever (issue #68 netherite).
        // Failing with this reason lets the brain exclude that source and replan
        // through a route that exists here instead of relocating the same dig.
        if (source.prospectable() && jobAnchor != null && !withinWanderBound(me.blockPosition())
                && !KnowledgeLoader.generatesInDimension(level(), source.id())) {
            String why = "prospecting for " + source.id() + " left the work area around "
                    + jobAnchor.toShortString() + " without finding any";
            event("prospect", "gather", "out-of-area", me.blockPosition(), why);
            endJob(); fail(why); return Status.FAILED;
        }
        // An ore that does not generate in this dimension at all (nether gold ore in
        // the overworld) will never be found by branch-mining, however bounded:
        // fail with that reason so the brain excludes it and replans through a
        // route that exists here (#68 netherite). One in sight is still gathered.
        if (source.prospectable() && seen.count(source.id()) == 0
                && !KnowledgeLoader.generatesInDimension(level(), source.id())) {
            String why = source.id() + " does not generate here (" + level().dimension().location() + ")";
            event("prospect", "gather", "wrong-dimension", me.blockPosition(), why);
            endJob(); fail(why); return Status.FAILED;
        }
        if (prospectActive || me.tickCount - lastProspectTick < 400) jobTicks = 0;
        // Search coverage model (spec): progress is coverage increase, for
        // every search kind. Exhaustion is no new coverage within the
        // give-up window; the hard cap bounds total search. Replaces the
        // chunk-reset heuristic with the declared coverage/exhaustion model.
        if (source.search() != Source.Search.SEEN && source.kind() != Source.Kind.GROW) {
            long chunk = ((long) (me.blockPosition().getX() >> 4) << 32) | (me.blockPosition().getZ() >> 4 & 0xffffffffL);
            if (coverage.record(chunk)) jobTicks = 0;
        }
        if (source.kind() == Source.Kind.GROW) jobTicks = 0; // waiting for a planted crop to ripen is progress; hard cap bounds it // branch-mining is the search; its own wedge/advance caps bound it
        if (++jobTotalTicks > HARD_CAP_TICKS) { endJob(); fail("I couldn't find or reach enough " + source.id()); return Status.FAILED; }
        // Give-up is search-plan exhaustion (all rings/bearings, recorded
        // outcomes) or the hard cap above — never a timer expiring while
        // coverage/legs are still progressing, and never anchor relocation
        // to wherever a leg ended (docs/finding-and-exploration.md). Non-search
        // sources keep the no-progress give-up.
        boolean searching = source.search() != Source.Search.SEEN && source.search() != Source.Search.PROSPECT
                && source.kind() != Source.Kind.GROW;
        if (++jobTicks > GIVE_UP_TICKS && !searching) {
            endJob(); fail("I couldn't find or reach enough " + source.id()); return Status.FAILED;
        }
        switch (source.kind()) {
            case BLOCK:
                if (source.prospectable() && prospectMoveStep()) { markWork(); return Status.RUNNING; }
                return mineStep(source);
            case MOB: return huntStep(source, item, count);
            case RANCH: return ranchStep(source, item, count);
            case GROW: return growStep(source, item, count);
            case INTERACT: return interactStep(source, item);
            default:
                if (warned.put(source.kind().name(), true) == null) say("I can't do " + source.kind().name().toLowerCase(Locale.ROOT) + " sources yet.");
                endJob();
                return Status.FAILED;
        }
    }

    private void endJob() { if (jobKey != null) event("gather", "endJob", "end", target, jobKey);
        jobKey = null; target = null; detour = null; searchLegTarget = null; resetMining("endJob", "job ended"); cellProgress.clear(); restocking = false; restockAt = null; prospectActive = false; scanCooldown = 0; tree.clear(); veinAnchor = null; tearingScaffold = false; clearApproach("job ended"); me.getNavigation().stop(); }

    /**
     * One unseen-search mechanism for every search kind
     * (docs/finding-and-exploration.md): SearchPlan ring/bearing legs from the
     * ORIGINAL job anchor. This is the only leg owner while searching —
     * random, spiral, forest-heading and waterside wander legs never
     * override a ring leg, and the anchor never relocates to a leg end.
     * Leg arrival/expiry/nav-skip/no-progress is recorded, then the
     * bearing advances; ring complete expands radius; budget exhausted
     * fails the step with that reason so the planner excludes/replans.
     */
    private Status searchStep(Source src, boolean dwellAtEndpoint) {
        if ((src.search() == Source.Search.SURFACE || src.search() == Source.Search.WATERSIDE)
                && !surfaceHere() && !escaping && !me.isInWater() && startEscape("search")) return Status.RUNNING;
        if (searchPlan == null) {
            BlockPos origin = jobAnchor != null ? jobAnchor : me.blockPosition();
            // Habitat targeting: bearings ordered by per-biome habitat
            // derivation; coverage/exhaustion semantics stay SearchPlan's.
            // Ring budget from habitat rarity: common sources exhaust
            // early and fall to the next route, rare habitat searches
            // further before exclusion (no one 264 bound for all).
            searchPlan = new dev.playertwo.core.plan.SearchPlan(origin.getX(), origin.getZ(),
                    (x, z) -> KnowledgeLoader.habitatScore(level(), src.id(), x, z),
                    dev.playertwo.core.plan.HabitatRarity.maxRadius(KnowledgeLoader.habitatFraction(level(), src.id())));
            searchLegTarget = null;
            event("gather", "search", "start", origin, src.id() + " kind=" + src.search() + " " + searchPlan.describe());
        }
        if (searchPlan.exhausted()) {
            String why = "searched every ring/bearing around " + searchPlan.describe()
                    + " without finding " + src.id();
            event("gather", "search", "exhausted", me.blockPosition(), why);
            endJob(); fail(why); return Status.FAILED;
        }
        jobTicks = 0; // leg/coverage progress; budget + hard cap bound give-up
        if (me.tickCount < searchDwellUntil) { me.getNavigation().stop(); return Status.RUNNING; }
        if (searchLegTarget == null) {
            int[] xz = searchPlan.legTarget();
            int y = level().hasChunk(xz[0] >> 4, xz[1] >> 4)
                    ? level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, xz[0], xz[1])
                    : me.blockPosition().getY();
            BlockPos leg = new BlockPos(xz[0], y, xz[1]);
            if (src.search() == Source.Search.WATERSIDE || src.search() == Source.Search.CAST) {
                BlockPos water = waterEdgeNear(leg, 32);
                if (water != null) leg = water;
            }
            searchLegTarget = leg.immutable();
            double dist = Math.sqrt(me.blockPosition().distSqr(searchLegTarget));
            searchLegUntil = me.tickCount + (int) (dist * 40) + 1200;
            searchLegBestDist = dist; searchLegProgressAt = me.tickCount;
            event("gather", "search", "leg", searchLegTarget,
                    src.id() + " kind=" + src.search() + " " + searchPlan.describe() + " covered=" + coverage.covered());
        }
        double dist = Math.sqrt(me.blockPosition().distSqr(searchLegTarget));
        String outcome = null;
        if (dist < 3) outcome = "arrived";
        else if (navSkippedNear(searchLegTarget)) outcome = "nav-skipped";
        else if (me.tickCount > searchLegUntil) outcome = "expired";
        else if (dist < searchLegBestDist - 4) { searchLegBestDist = dist; searchLegProgressAt = me.tickCount; }
        else if (me.tickCount - searchLegProgressAt > 600) outcome = "no-progress";
        if (outcome != null) {
            event("gather", "search", "leg-outcome", searchLegTarget,
                    src.id() + " " + outcome + " " + searchPlan.describe() + " covered=" + coverage.covered()
                            + " pos=" + me.blockPosition().toShortString());
            searchPlan.advance(outcome);
            searchLegTarget = null;
            wanderTo = null;
            if (dwellAtEndpoint && outcome.equals("arrived")) searchDwellUntil = me.tickCount + 200;
            return Status.RUNNING;
        }
        travelNav(searchLegTarget);
        return Status.RUNNING;
    }

    /** Known water edge near a leg target (loaded chunks only), or null. */
    private BlockPos waterEdgeNear(BlockPos near, int radius) {
        BlockPos best = null; double bestD = Double.MAX_VALUE;
        for (int x = -radius; x <= radius; x += 4) for (int z = -radius; z <= radius; z += 4) {
            int wx = near.getX() + x, wz = near.getZ() + z;
            if (!level().hasChunk(wx >> 4, wz >> 4)) continue;
            int y = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz);
            BlockPos cell = new BlockPos(wx, y - 1, wz);
            if (!level().getFluidState(cell).is(net.minecraft.tags.FluidTags.WATER)) continue;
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
    private Status castStep(Source src) {
        BlockPos lava = findBlock(net.minecraft.world.level.block.Blocks.LAVA);
        if (lava != null && !level().getFluidState(lava).isSource()) lava = null;
        if (count("minecraft:water_bucket") > 0 && lava != null) {
            if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(lava)) > REACH_SQ) {
                travelNav(lava.above(2));
                return Status.RUNNING;
            }
            BlockPos pour = lava.above();
            if (mayChange(pour) && level().getBlockState(pour).canBeReplaced()) {
                level().setBlock(pour, net.minecraft.world.level.block.Blocks.WATER.defaultBlockState(), 3);
                removeItems("minecraft:water_bucket", 1);
                giveItem("minecraft:bucket", 1);
                event("gather", "castStep", "pour", lava, "water on lava source, casting " + src.id());
                scanCooldown = 0;
            }
            return Status.RUNNING;
        }
        if (count("minecraft:water_bucket") == 0) {
            if (count("minecraft:bucket") == 0) {
                endJob(); fail("I need a bucket to cast " + src.id() + " from lava and water");
                return Status.FAILED;
            }
            BlockPos water = findBlock(net.minecraft.world.level.block.Blocks.WATER);
            if (water != null && level().getFluidState(water).isSource()) {
                if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(water)) > REACH_SQ) {
                    travelNav(water.above(1));
                    return Status.RUNNING;
                }
                removeItems("minecraft:bucket", 1);
                giveItem("minecraft:water_bucket", 1);
                event("gather", "castStep", "fill", water, "filled water bucket for casting");
                return Status.RUNNING;
            }
            return searchStep(src, false);
        }
        // Water carried, no lava in sight: dig to the lava level and branch.
        prospectActive = true;
        lastProspectTick = me.tickCount;
        int lavaY = level().getMinBuildHeight() + 10;
        BlockPos p = me.blockPosition();
        if (p.getY() > lavaY + 1) return stairDown(p) ? Status.RUNNING : Status.RUNNING;
        if (p.getY() < lavaY - 1) return stairUp(p) ? Status.RUNNING : Status.RUNNING;
        branch(p);
        return Status.RUNNING;
    }

    private Status mineStep(Source src) {
        // Prospectable ore with no pickaxe at all (all broken mid-plan,
        // segment 51401104787 hand-mining scaffold to cap): fail the step
        // so the brain replans with a pickaxe crafted first. Hand-wandering
        // after ore that needs a pickaxe to drop is never progress.
        if (src.prospectable() && inventory().keySet().stream().noneMatch(id -> id.endsWith("_pickaxe"))) {
            event("gather", "mineStep", "no-pickaxe", null, src.id());
            endJob(); fail("I need a pickaxe to mine " + src.id()); return Status.FAILED;
        }
        Block block = BuiltInRegistries.BLOCK.get(Compat.id(src.id()));
        if (restocking && restock()) { noProgress = 0; return Status.RUNNING; }
        if (tearingScaffold) {
            if (!scaffold.isEmpty() && !escaping && tearDownScaffold() == Status.RUNNING) { noProgress = 0; return Status.RUNNING; }
            tearingScaffold = false;
        }
        // Climb back down from a previous step's pillar before scanning or digging for something else.
        // Prospecting bridge landings are infrastructure, not a pillar to reclaim: tearing
        // one down between plan steps made stair-up place->mine->place the same step block
        // forever at 21,6,3 (diamond run 50695057722, event ring bridge-landing/mining loop).
        if (!scaffold.isEmpty() && !Objects.equals(jobKey, scaffoldJob) && tree.isEmpty() && !escaping
                && !prospectActive && me.tickCount - lastProspectTick >= 400 && tearDownScaffold() == Status.RUNNING) return Status.RUNNING;
        if (detour != null && level().getBlockState(detour).isAir()) { detour = null; resetMining("mineStep", "detour already air"); }
        if (target != null && !level().getBlockState(target).is(block) && !wanted.contains(level().getBlockState(target).getBlock()) && !target.equals(chopping)) { target = null; detour = null; resetMining("mineStep", "target no longer wanted block"); }
        if (target == null) {
            if (--scanCooldown > 0) { if (prospectActive && prospecting(src.id())) prospect(block, src.id(), src.prospectable());
                // Active search leg is ticked every tick between scans:
                // steering only on scan ticks took 2340t for 38 blocks
                // (arena 51514579994 ring0 bearing225 at cap).
                else if (searchLegTarget != null) return searchStep(src, false);
                return Status.RUNNING; } // keep digging/searching between looks around
            scanCooldown = 20;
            skipUntil.values().removeIf(t -> t < me.tickCount);
            if (approachDrops()) return Status.RUNNING; // collect what we just broke before digging more
            Set<Block> any = new HashSet<>(wanted); any.add(block);
            target = findBlock(any);
            if (target != null) event("gather", "mineStep", "target-acquired", target,
                    src.id() + " job=" + jobKey + " anchor=" + (jobAnchor == null ? "none" : jobAnchor.toShortString()));
            if (target == null && within != null) { endJob(); return Status.FAILED; }
            bestDist = Double.MAX_VALUE; noProgress = 0;
            if (target == null) {
                if (block.defaultBlockState().is(BlockTags.LOGS) && waitingForTree(block)) { jobTicks = 0; return Status.RUNNING; }
                // Never reclaim prospecting infrastructure mid-prospect: this teardown mined
                // the bridge landing digCells had just placed, so prospecting placed it
                // again, forever, at -236,-25,-192 (diamond gear run 50737615481).
                if (!scaffold.isEmpty() && !Objects.equals(jobKey, scaffoldJob) && !prospectActive && me.tickCount - lastProspectTick >= 400
                        && tearDownScaffold() == Status.RUNNING) { scanCooldown = 0; return Status.RUNNING; } // same-job approach scaffold: tearing it down placed/mined same cell x81 (shelter run 50984218193)
                // No x-ray surface search: hidden ore is never targeted or searched
                // for by position. Prospecting digs to the ore's worldgen level and
                // branch-mines; only ore exposed in tunnel walls is then gathered.
                if (prospect(block, src.id(), src.prospectable())) return Status.RUNNING; // nothing in sight: dig where it's found, the way a player would
                prospectActive = false;
                // Cast sources (obsidian) are made, not just found: lava + water.
                if (src.search() == Source.Search.CAST) return castStep(src);
                // Surface/waterside sources are searched on the surface: underground
                // with none in sight means escape first, one classification.
                // Sugar cane wandered underground x7748 (enchant, run 51483212093).
                boolean surfaceSearch = src.search() == Source.Search.SURFACE || src.search() == Source.Search.WATERSIDE;
                if (surfaceSearch && !surfaceHere() && !escaping && !me.isInWater() && startEscape("gather")) return Status.RUNNING;
                // Surface resource, none in sight, below ground (or shut in), and the escape
                // that would get us to it is cooling down after wedging near here: fail now
                // with that reason. Falling through to wander looped in place underground
                // for the whole foundation cap (seed 1 run 50752369662: idle log stock,
                // 19 oak logs carried, stuck 86, escaping=false). Failing lets the brain
                // exclude the source and rest the idle chore instead. The reason avoids
                // "can't get out from underground", which the brain retries in place.
                boolean surfaceResource = surfaceSearch;
                if (surfaceResource && (below(6) || enclosedHere()) && !escaping && !me.isInWater() && escapeCoolingDown()) {
                    String why = "my last way out wedged near here and there is no " + src.id() + " in reach down here";
                    event("gather", "mineStep", "blocked-cooldown", null, why + " at " + me.blockPosition().toShortString());
                    endJob(); fail(why); return Status.FAILED;
                }
                if (src.search() == Source.Search.SEEN) {
                    String why = "no " + src.id() + " in sight and it has no search route here";
                    event("gather", "mineStep", "seen-only-unseen", me.blockPosition(), why);
                    endJob(); fail(why); return Status.FAILED;
                }
                dbg("no reachable " + src.id() + " in sight; searching ring/bearing");
                return searchStep(src, false);
            }
            prospectActive = false;
            treeWaitStartTick = -1;
            aimAtTrunk();
            dbg("target " + src.id() + " at " + target.toShortString());
        }
        BlockPos work = detour != null ? detour : target;
        Vec3 center = Vec3.atCenterOf(work);
        me.getLookControl().setLookAt(center.x, center.y, center.z);
        double dist = me.getEyePosition().distanceToSqr(center);
        if (dist > REACH_SQ) {
            if (dist < bestDist - 0.25) { bestDist = dist; noProgress = 0; } else noProgress++;
            // Nothing is unreachable in Minecraft: the goal cell goes to the one
            // navigation component, which walks, digs a staircase or tunnel,
            // bridges, pillars or swims as the route prices it, and escalates
            // itself when walking stops closing. Callers do not steer, watch
            // stall timers, or hand-escalate vanilla movement to digging.
            gotoWithinReach(work);
            if (noProgress > 900) giveUp("not closing on target, noProgress=" + noProgress);
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        if (detour == null) {
            BlockPos blocker = obstruction(target);
            if (blocker != null) { dbg("clearing " + BuiltInRegistries.BLOCK.getKey(level().getBlockState(blocker).getBlock()) + " at " + blocker.toShortString() + " in front of " + target.toShortString()); detour = blocker; resetMining("mineStep", "clearing obstruction"); work = blocker; } // cut through the leaves instead of reaching through them
        }
        BlockState state = level().getBlockState(work);
        ServerPlayer fake = fakePlayer();
        ItemStack tool = equipBestTool(state);
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setOnGround(true); // otherwise the fake player mines at a fifth of normal speed
        fake.setItemInHand(InteractionHand.MAIN_HAND, tool);
        if (detour != null && state.getDestroySpeed(level(), work) < 0) { giveUp("detour unbreakable"); return Status.RUNNING; }
        // Without the right tool a block that needs one yields nothing; fail fast so the planner re-plans with a tool.
        if (detour == null && state.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state)) { endJob(); fail("I don't have the right tool for " + src.id()); return Status.FAILED; }
        // The whole tree is known either way; it only comes down at once through a tree mod or when that's switched on.
        boolean inTree = detour == null && tree.contains(work);
        boolean byMod = inTree && treeModActs(tool);
        boolean felling = byMod || inTree && SettingsStore.SETTINGS.instantFelling;
        // Tree Harvester only fells for someone crouching; the pose is what counts as crouching, not just the key.
        // (a vein mining mod may be set to want it too; with the default setting it makes no difference)
        crouch(fake, byMod && Platform.modLoaded("treeharvester") && !Platform.modLoaded("fallingtree") || isOre(state) && Platform.modLoaded("veinminer"));
        // Instant felling costs what cutting the logs one by one would have. A tree mod sets its own price.
        switchMiningCell("mineStep", work);
        float miningBefore = mining;
        mining += destroyProgress(state, fake, work, tool) * me.progress().workSpeed("mining") / (felling && !byMod ? tree.size() : 1);
        event("mining", "mineStep", "progress", work, miningBefore, mining,
                blockName(work) + " tool=" + (tool.isEmpty() ? "hand" : idOf(tool)) + " detour=" + (detour != null));
        me.swing(InteractionHand.MAIN_HAND);
        level().destroyBlockProgress(me.getId(), work, Math.min(9, (int) (mining * 10)));
        tidyTicks = 0;
        if (mining >= 1f) {
            level().destroyBlockProgress(me.getId(), work, -1);
            var box = felling ? treeBox() : new net.minecraft.world.phys.AABB(work);
            fake.gameMode.destroyBlock(work);
            crouch(fake, false);
            // Some tree mods take several chops, leaving a part-chopped block behind until the tree goes.
            if (felling && Platform.modLoaded("treechop") && !level().getBlockState(work).isAir()) {
                chopping = work; resetMining("mineStep", "tree mod part-chopped");
                absorbFresh(box.inflate(4.0));
                return Status.RUNNING;
            }
            chopping = null;
            if (felling) fell(fake, work, byMod);
            absorbFresh(box.inflate(4.0));
            absorbXp(box.inflate(4.0), "mining");
            me.gain("break", 1);
            if (state.is(BlockTags.LOGS)) lastLog = work;
            if (isOre(state)) {
                lastOre = work; veinAnchor = work; veinBlock = state.getBlock(); tidyTicks = 0;
                // A vein mining mod breaks the rest a moment later: stay for what drops.
                if (Platform.modLoaded("veinminer")) { veinModAt = work; veinModUntil = me.tickCount + 15; }
            }
            if (detour == null && isBulk(state)) lastBulk = work;
            if (tool.isEmpty()) cleanEmpty();
            if (detour != null) detour = null; else { if (work.equals(approachTarget)) completeApproach(); target = null; scanCooldown = 0; }
            resetMining("mineStep", "block broken");
            cellProgress.remove(work);
        }
        return Status.RUNNING;
    }

    /**
     * A path that brings {@code work} within mining reach. Plain {@code createPath(work, 1)} fails or routes onto the
     * cliff top when a block sits two or three up on a cave wall, so if it misses reach, try a standable spot at each
     * nearby elevation within mining reach of {@code work}.
     */
    private net.minecraft.world.level.pathfinder.Path pathTo(BlockPos work) {
        var path = me.getNavigation().createPath(work, 2);
        if (path != null && reachesBlock(path, work)) return path;
        for (BlockPos stand : standSpotsFor(work)) {
            var alt = me.getNavigation().createPath(stand, 0);
            if (alt != null && reachesBlock(alt, work)) return alt;
            if (path == null) path = alt;
        }
        return path;
    }

    private boolean reachesBlock(net.minecraft.world.level.pathfinder.Path path, BlockPos work) {
        var end = path.getEndNode();
        if (end == null) return false;
        Vec3 eye = Vec3.atBottomCenterOf(end.asBlockPos()).add(0, me.getEyeHeight(), 0);
        return eye.distanceToSqr(Vec3.atCenterOf(work)) <= REACH_SQ;
    }

    /** Nearest standable spot at each elevation from which our eyes are within mining reach of {@code work}. */
    private List<BlockPos> standSpotsFor(BlockPos work) {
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

    private static void crouch(ServerPlayer fake, boolean down) {
        fake.setShiftKeyDown(down);
        fake.setPose(down ? net.minecraft.world.entity.Pose.CROUCHING : net.minecraft.world.entity.Pose.STANDING);
    }

    private void giveUp(String reason) {
        event("gather", "giveUp", "give-up", target, mining, 0,
                reason + " escaping=" + escaping + " miningAt=" + miningAt);
        if (target != null) { dbg("give up on " + target.toShortString() + " (skip 30s): " + reason); skipUntil.put(target, me.tickCount + 600); }
        target = null; detour = null; resetMining("giveUp", reason); scanCooldown = Math.min(scanCooldown, 5);
        clearApproach("give up: " + reason);
    }

    // ---- approach: dig / bridge / pillar to a block walking can't reach ---------------------

    private List<int[]> approachNodes;
    private BlockPos approachTarget;
    private int approachIndex, approachReplans, approachStepSince, approachPlacements;
    private boolean approachRestockTried;
    /** Current route is one segment of a longer goto; splice the next segment on while moving. */
    private boolean approachPartial;
    private int approachSpliceAt;
    private double approachBestDist = Double.MAX_VALUE;
    private int approachBestTick;

    private boolean approachBackingUp;

    // Path commitment (2026-12-24 correction): navigation plans once and
    // each step continues the same path; replan only when the situation
    // changed, with the reason recorded. approachTarget is the committed
    // destination, approachWork the work cell the executor must not dig.
    private final dev.playertwo.core.nav.PathCommitment commitment = new dev.playertwo.core.nav.PathCommitment();
    private BlockPos approachWork;
    /** Committed path is itself survival (escape/flee): later survival
     *  targets continue it instead of replanning every tick as the
     *  recomputed surface/away cell moves. */
    private boolean approachPreemptive;
    /** Blocks this path placed and expects to still be there until its step
     *  is passed; removal is a world change under the committed path. */
    private final java.util.Map<BlockPos, String> approachPlaced = new java.util.HashMap<>();

    private static String planKey(java.util.List<int[]> nodes) {
        StringBuilder b = new StringBuilder();
        for (int[] n : nodes) b.append(n[0]).append(',').append(n[1]).append(',').append(n[2]).append(';');
        return b.toString();
    }

    private String pathFingerprint(BlockPos dest, java.util.List<int[]> nodes) {
        StringBuilder b = new StringBuilder(me.blockPosition().toShortString())
                .append('@').append(dest.toShortString());
        if (nodes.size() > 1) {
            int[] n = nodes.get(1);
            BlockPos step = new BlockPos(n[0], n[1], n[2]);
            b.append('|').append(blockName(step.below())).append('/')
             .append(blockName(step)).append('/').append(blockName(step.above()));
        }
        return b.toString();
    }

    /** Commit a freshly planned path, or refuse it. Returns true when the
     *  caller should execute approachNodes (new commit or same path
     *  continuing); false when a different committed path keeps executing
     *  or the identical plan was already invalidated on this state. */
    private boolean commitPath(BlockPos dest, BlockPos work, java.util.List<int[]> nodes,
                               int placements, boolean partial, String reason) {
        var decision = commitment.request(dest.toShortString(), planKey(nodes), pathFingerprint(dest, nodes));
        switch (decision) {
            case CONTINUE -> { return approachNodes != null; }
            case TARGET_CHANGE -> {
                event("nav", "path", "target-change-refused", dest,
                        "committed path to " + commitment.activeTarget() + " continues; new target waits or preempts");
                return false;
            }
            case IDENTICAL_REPLAN -> {
                skipApproach(work, "identical path replanned on unchanged state (last invalidation: "
                        + commitment.lastInvalidationReason() + ")");
                return false;
            }
            default -> {
                approachNodes = nodes;
                approachTarget = dest.immutable();
                approachWork = work.immutable();
                approachIndex = Math.min(1, nodes.size() - 1);
                approachPlacements = placements;
                approachPartial = partial;
                approachStepSince = me.tickCount;
                approachBestDist = Double.MAX_VALUE;
                approachBestTick = me.tickCount;
                approachPlaced.clear();
                event("nav", "path", "commit", dest,
                        nodes.size() + " steps, " + placements + " placements, reason=" + reason);
                return true;
            }
        }
    }

    /** Situation changed: end the committed path with a recorded reason. */
    private void clearApproach(String reason) {
        if (commitment.active())
            event("nav", "path", "invalidate", approachTarget, "reason=" + reason);
        commitment.invalidate(reason,
                reason.startsWith("survival preemption") || reason.equals("job ended")
                        || reason.startsWith("build target no longer needed") || reason.equals("build reset")
                        ? dev.playertwo.core.nav.PathCommitment.Cause.OUTSIDE
                        : dev.playertwo.core.nav.PathCommitment.Cause.SELF);
        approachNodes = null; approachTarget = null; approachWork = null; approachIndex = 0;
        approachReplans = 0; approachRestockTried = false;
        approachPartial = false; approachBackingUp = false;
        approachPlaced.clear();
        approachPreemptive = false;
        me.setSprintWanted(false);
    }

    /** Path walked to its end: complete, not invalidated; may be planned again later. */
    private void completeApproach() {
        commitment.complete();
        approachNodes = null; approachTarget = null; approachWork = null; approachIndex = 0;
        approachReplans = 0; approachRestockTried = false;
        approachPartial = false; approachBackingUp = false;
        approachPlaced.clear();
        approachPreemptive = false;
        me.setSprintWanted(false);
    }

    /** No route, or routes keep failing: skip this block for five minutes and let the scan pick another. */
    private void skipApproach(BlockPos work, String why) {
        // Recording is idempotent while state is unchanged: re-recording
        // the same skip every tick is the loop fingerprint, not new
        // evidence. Clearing the approach still happens every call.
        boolean already = skipRegistry.blocked(work.getX(), work.getY(), work.getZ(), cellFingerprint(work));
        if (!already) {
            dbg(why + ": skipping " + work.toShortString() + " for 5m");
            skipRegistry.record(work.getX(), work.getY(), work.getZ(), me.tickCount, why, cellFingerprint(work));
            event("nav", "skipApproach", "skip", work, "reason=" + why + " fingerprint=" + cellFingerprint(work) + " pos=" + me.blockPosition().toShortString());
        }
        skipUntil.put(work, me.tickCount + 6000);
        if (navPlanTarget != null && work.equals(navPlanTarget.above(2))) {
            navSkipTarget = navPlanTarget; navSkipUntil = me.tickCount + 6000; navPlanTarget = null;
        }
        if (work.equals(target)) { target = null; detour = null; resetMining("skipApproach", why); scanCooldown = Math.min(scanCooldown, 5); }
        clearApproach("skipped: " + why);
    }

    /** Real progress on an approach step: the watchdog should not call this stuck. */
    private void noteProgress() { wdProgressTick = me.tickCount; wdAnchor = me.blockPosition(); }

    /**
     * Plan a dig/bridge/pillar route to {@code work} and start following it. With placement
     * allowed the route may bridge and pillar; without scaffold blocks (or when restocking
     * failed) it staircases through the rock instead, which needs nothing carried. Only bedrock,
     * lava and protected blocks make a route impossible, and then the block is skipped for five
     * minutes so the scan picks another instead of looping back to the same unreachable ore.
     */
    private void startApproach(BlockPos work, boolean allowPlacement) {
        // Committed path continues: a caller asking again for the same work
        // does not replan; a different work waits for the committed path.
        if (approachNodes != null && commitment.active()) {
            if (work.equals(approachWork) || work.equals(approachTarget)) { followApproach(approachWork); return; }
            event("nav", "path", "target-change-refused", work,
                    "committed path to " + commitment.activeTarget() + " continues");
            followApproach(approachWork);
            return;
        }
        if (skipBlocked(work)) return; // skipped work is not re-approached unchanged, any caller
        if (!me.onGround() && !me.isInWater()) return; // plan from where we land, not mid-fall
        if (!work.equals(approachTarget)) { approachReplans = 0; approachRestockTried = false; }
        BlockPos here = me.blockPosition();
        // Reach 3.1, not 3.3: eye reach is 3.6, and a route ending at 3.3 left
        // the body offset/fallen just out of reach, replanning to a 5-minute
        // skip (bridge-to-log run 51281699069). 2.8 forced one extra bridge
        // node the executor fell from (run 51283463657); 3.1 keeps margin both ways.
        var plan = ApproachPath.plan(voxelWorld(work), new int[]{here.getX(), here.getY(), here.getZ()},
                new int[]{work.getX(), work.getY(), work.getZ()}, 3.1, 6, allowPlacement);
        if (plan == null && allowPlacement) { startApproach(work, false); return; }
        if (plan == null) {
            skipApproach(work, "no dig/bridge route (bedrock, lava or protected)");
            return;
        }
        if (!commitPath(work, work, plan.nodes(), plan.placements(), false,
                allowPlacement ? "approach planned" : "approach planned digging only")) return;
        me.getNavigation().stop();
        dbg("approach to " + work.toShortString() + ": " + plan.nodes().size() + " steps, "
                + plan.placements() + " blocks to place" + (allowPlacement ? "" : " (digging only)"));
    }

    /** Follow the planned route one cell at a time: dig what's in the way, place what's missing, step. */
    private void followApproach(BlockPos work) {
        if (approachNodes == null) { startApproach(work, true); return; }
        // Execute the committed path, whatever cell the caller named: a
        // different work is a target change, not a silent path swap.
        if (approachWork != null) work = approachWork;
        // World changed under the committed path: a block this path placed
        // for its current step was removed before the step was taken
        // (teardown mined the approach floor, segment 51425012327).
        // Invalidate with that reason; the identical replan is then banned
        // instead of re-placing the same cell forever.
        for (var e : approachPlaced.entrySet()) {
            if (!e.getValue().endsWith(":" + blockName(e.getKey()))) {
                clearApproach("world changed under committed path: placed " + e.getValue()
                        + " at " + e.getKey().toShortString() + " removed before step taken");
                return;
            }
        }
        // Final node must be arrived at, not merely passed within radius: the
        // body trails the route by a node, and radius-advance ended the route
        // out of reach of the work cell (bridge-to-log run 51291878225).
        while (approachIndex < approachNodes.size()
                && (arrived(approachNodes.get(approachIndex))
                    // Level nodes only: a pillar node must not count mid-jump before its block lands.
                    || (approachIndex < approachNodes.size() - 1 // final node: arrived() only, radius counts adjacent cell
                        && approachNodes.get(approachIndex)[1] == approachNodes.get(Math.max(0, approachIndex - 1))[1]
                        && passedClearNode(approachNodes.get(approachIndex))))) {
            approachIndex++;
            approachStepSince = me.tickCount;
            approachBestDist = Double.MAX_VALUE;
            approachBestTick = me.tickCount;
            noteProgress();
        }
        if (approachIndex >= approachNodes.size() && approachPartial) return; // segment end: travelNav splices the next
        if (approachIndex >= approachNodes.size()) {
            // Route walked: within reach now, or the world moved under us. Replanning is bounded,
            // and a block that still can't be reached after that is skipped, never looped on.
            boolean far = me.getEyePosition().distanceToSqr(Vec3.atCenterOf(work)) > REACH_SQ;
            int replans = approachReplans;
            if (far) clearApproach("route ended out of reach of work cell");
            else completeApproach();
            if (far && replans + 1 > 3) {
                skipApproach(work, "approach keeps ending out of reach");
            } else if (far) {
                approachTarget = work.immutable(); // keep the replan count for this block
                approachReplans = replans + 1;
                startApproach(work, true);
            }
            return;
        }
        // Progress-based wedge detection: a step whose distance-to-node has not improved
        // for 100 ticks (and is not a dig step, where progress is mining) is wedged --
        // replan from here instead of burning the full 600t step timeout against a wall.
        {
            int[] n0 = approachNodes.get(Math.min(approachIndex, approachNodes.size() - 1));
            double dist = Math.hypot(me.getX() - (n0[0] + 0.5), me.getZ() - (n0[2] + 0.5))
                    + Math.abs(me.getY() - n0[1]);
            if (dist < approachBestDist - 0.5) { approachBestDist = dist; approachBestTick = me.tickCount; }
            // Clearing a falling column over the next node is progress too: the body
            // holds position beside the step while the column is exhausted, so
            // distance does not improve. Without this the wedge detector replanned
            // the exact goto into a reach-approach over the column and the body
            // rode the fallen sand up suffocating (arena run 51223029050).
            boolean digging = solid(new BlockPos(n0[0], n0[1], n0[2])) || solid(new BlockPos(n0[0], n0[1] + 1, n0[2]))
                    || fallingColumnAbove(new BlockPos(n0[0], n0[1], n0[2]));
            if (!digging && approachIndex < approachNodes.size() && me.tickCount - approachBestTick > 100
                    && me.tickCount - approachStepSince > 100) {
                if (++approachReplans > 6) { skipApproach(work, "approach step wedged repeatedly"); return; }
                int[] pv = approachNodes.get(Math.max(0, approachIndex - 1));
                dbg("approach step no progress: replanning to " + work.toShortString()
                        + " node=" + n0[0] + "," + n0[1] + "," + n0[2] + " index=" + approachIndex + "/" + approachNodes.size()
                        + " prev=" + pv[0] + "," + pv[1] + "," + pv[2]
                        + " dist=" + dist + " pos=" + me.blockPosition().toShortString()
                        + " exact=" + String.format("%.2f,%.2f,%.2f", me.getX(), me.getY(), me.getZ())
                        + " onGround=" + me.onGround() + " motion=" + me.getDeltaMovement() + " pillarBase=" + pillarBase
                        + " floor=" + blockName(new BlockPos(n0[0], n0[1] - 1, n0[2]))
                        + " prevFloor=" + blockName(new BlockPos(pv[0], pv[1] - 1, pv[2]))
                        + " fallingAbove=" + fallingColumnAbove(new BlockPos(n0[0], n0[1], n0[2]))
                        + " feet=" + blockName(new BlockPos(n0[0], n0[1], n0[2]))
                        + " head=" + blockName(new BlockPos(n0[0], n0[1] + 1, n0[2]))
                        + " floor=" + blockName(new BlockPos(n0[0], n0[1] - 1, n0[2]))
                        + String.format(" exact=%.2f,%.2f,%.2f motion=%.2f,%.2f,%.2f ground=%s scaffold=%s",
                                me.getX(), me.getY(), me.getZ(), me.getDeltaMovement().x,
                                me.getDeltaMovement().y, me.getDeltaMovement().z, me.onGround(), scaffold)
                        + " route=" + approachNodes.stream().map(n -> n[0] + "," + n[1] + "," + n[2]).toList());
                BlockPos keep = approachTarget;
                int replans = approachReplans;
                boolean partial = approachPartial;
                clearApproach("step blocked: no distance improvement for 100 ticks at node "
                        + n0[0] + "," + n0[1] + "," + n0[2]);
                approachTarget = keep;
                approachReplans = replans;
                approachPartial = partial;
                approachBestDist = Double.MAX_VALUE;
                approachBestTick = me.tickCount;
                // Exact goto stays exact: replanning as a reach-approach to
                // work=target.above(2) routed over the sand column the exact
                // route was tunnelling through (arena run 51224304497).
                if (partial || (navPlanTarget != null && navPlanTarget.equals(keep))) navPlanTarget = null;
                else startApproach(work, true);
                return;
            }
        }
        if (me.tickCount - approachStepSince > 600
                && !(approachIndex < approachNodes.size()
                        && fallingColumnAbove(new BlockPos(approachNodes.get(approachIndex)[0],
                                approachNodes.get(approachIndex)[1], approachNodes.get(approachIndex)[2])))) {
            if (++approachReplans > 3) {
                skipApproach(work, "approach step wedged repeatedly");
                return;
            }
            dbg("approach step wedged: replanning to " + work.toShortString());
            BlockPos keep = approachTarget;
            int replans = approachReplans;
            clearApproach("step blocked: 600 ticks on one step");
            approachTarget = keep;
            approachReplans = replans;
            if (navPlanTarget != null && navPlanTarget.equals(keep)) navPlanTarget = null; // exact goto re-segments
            else startApproach(work, true);
            return;
        }
        int[] prev = approachNodes.get(Math.max(0, approachIndex - 1));
        int[] next = approachNodes.get(approachIndex);
        BlockPos nextPos = new BlockPos(next[0], next[1], next[2]);
        Vec3 c = Vec3.atBottomCenterOf(nextPos);
        me.getLookControl().setLookAt(c.x, c.y + 1, c.z);
        if (next[0] == prev[0] && next[2] == prev[2] && Math.abs(next[1] - prev[1]) == 1
                && (level().getBlockState(new BlockPos(prev[0], prev[1], prev[2])).is(BlockTags.CLIMBABLE)
                    || level().getBlockState(nextPos).is(BlockTags.CLIMBABLE))) {
            // Climb move: steer vertically through climbable cells, no pillar/dig.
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
            if (fallingAbove(headroom) != null || solid(headroom)) {
                skipApproach(work, "pillar headroom blocked overhead at " + headroom.toShortString() + ": not digging straight up");
                return;
            }
            if (scaffoldItem() == null) { placementNeeded(work); return; }
            // Pillar from the prev node cell, not wherever the body drifted:
            // seed54 body exact 10.21,-45,5.26 with prev 9,-45,5, jump/place
            // under the wrong column, motion 0, wedge/skip loop.
            if (pillarBase == null && me.onGround()
                    && (Math.hypot(me.getX() - (prev[0] + 0.5), me.getZ() - (prev[2] + 0.5)) > 0.35
                    || Math.abs(me.getY() - prev[1]) > 0.6)) { // never centre mid-jump: cancels pillar place
                pillarBase = null;
                me.getNavigation().stop();
                me.getMoveControl().setWantedPosition(prev[0] + 0.5, prev[1], prev[2] + 0.5, 0.7);
                return;
            }
            BlockPos feet = BlockPos.containing(me.getX(), me.getY() + 0.5, me.getZ());
            if (pillarBase == null) {
                if (me.onGround()) { pillarBase = feet; pillarSince = me.tickCount; me.getJumpControl().jump(); dbg("pillar jump base=" + feet.toShortString() + " y=" + me.getY() + " scaffold=" + scaffoldItem()); }
            } else if (me.getY() >= pillarBase.getY() + 1.0 && level().getBlockState(pillarBase).canBeReplaced()) {
                boolean placed = placeScaffold(pillarBase, scaffoldItem()); if (placed) approachPlaced.put(pillarBase.immutable(), scaffoldItem()); dbg("pillar place base=" + pillarBase.toShortString() + " y=" + me.getY() + " placed=" + placed); if (placed) { noteProgress(); pillarBase = null; }
                // Refused (body still overlaps base cell early in jump): keep base, retry higher.
            } else if (me.tickCount - pillarSince > 30) {
                dbg("pillar timeout base=" + pillarBase.toShortString() + " y=" + me.getY() + " onGround=" + me.onGround()); pillarBase = null; // jump went nowhere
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
            skipApproach(work, "refusing dig-straight-down step to " + nextPos.toShortString());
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
        // Support-before-dig, as in digCells: exhaust a falling column over the
        // next node from beside it before mining the cells supporting it or
        // stepping in. Clearing only after the dig loop let the column fall
        // into the head cell and the route climb the fallen sand, suffocating
        // en route (arena run 51219208696 health 20->14, inWallTicks=15).
        if (clearFalling(nextPos)) { holdPosition(); return; }
        for (BlockPos cell : dig) {
            if (cell.equals(work)) continue; // the plan never digs the target itself
            if (isScaffold(cell)) continue; // own scaffold: step on/over, never mine it back
            if (level().getBlockState(cell).is(BlockTags.CLIMBABLE)) continue; // climb through, never mine the ladder
            if (solid(cell)) {
                if (mineCell(cell)) noteProgress();
                // Press forward while mining, the way a player tunnels: collision holds
                // the body at the wall, and the step into the opened cell starts from
                // motion instead of a standstill. Falling columns already returned
                // above with holdPosition, so this never presses under a column.
                me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 0.6);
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
            String id = scaffoldItem();
            if (id == null) { placementNeeded(work); return; }
            // Standing at the edge of the previous cell, our body overlaps the floor cell and
            // placeScaffold's own-body guard refuses it -- silently, every tick, so the step
            // wedged, replanned the same route, and the job timed out into the same replan
            // (7-log tree: exact x=3.80, floor at 4,-60,5, top two logs never reached).
            // Step back to the previous node's centre, then place.
            if (me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(floor))) {
                event("approach", "followApproach", "step-back", floor, "body overlaps scaffold floor cell");
                me.getNavigation().stop();
                // Fallen below route level: stepping back is a step up, needs the
                // hop -- without it the body presses against the scaffold floor
                // side until the wedge detector replans the same route
                // (bridge-to-log run 51284996740, body 69,-56 node 70,-55).
                if (prev[1] > me.getY() + 0.5 && me.onGround()) me.getJumpControl().jump();
                me.getMoveControl().setWantedPosition(prev[0] + 0.5, prev[1], prev[2] + 0.5, 0.7);
                return;
            }
            if (placeScaffold(floor, id)) { approachPlaced.put(floor.immutable(), id); noteProgress(); }
            else skipApproach(work, "scaffold placement refused at " + floor.toShortString());
            return;
        }
        if (clearFalling(nextPos)) return; // never step under a gravel/sand column
        me.getNavigation().stop();
        if (next[1] > me.getY() + 0.5 && me.onGround()) me.getJumpControl().jump();
        if (me.isInWater() && next[1] >= me.getY() - 0.5) me.getJumpControl().jump();
        // Fluid execution: string-pull the route. Over clear nodes (no dig, no place,
        // solid floor -- read off the plan itself) steer for the farthest node whose
        // sampled corridor from the body is open, instead of stop-starting at every
        // cell centre. Turns and single steps are fine when the corridor proves the
        // line is clear; a blocked corridor shortens the pull, which replaces the old
        // straight-and-aligned restriction that wedged on corners (nav-perf
        // wall/traverse40). Sprint the run the way a player would, sprint-jumping
        // clear level stretches; the companion has no hunger to spend, so terrain
        // priced by the plan is what gates speed.
        int maxEnd = approachIndex;
        while (maxEnd + 1 < approachNodes.size() && maxEnd - approachIndex < 12) {
            int[] a = approachNodes.get(maxEnd), b = approachNodes.get(maxEnd + 1);
            // Level only: string-pulling at speed across step-up bridge nodes
            // overshot the edge into lava beside the route (seed 63, died at
            // 13.87,-56.45,3.18). Steps keep the careful single-cell step.
            if (b[1] != a[1]) break;
            BlockPos bp = new BlockPos(b[0], b[1], b[2]);
            if (solid(bp) || solid(bp.above()) || !solid(bp.below())
                    || !level().getFluidState(bp).isEmpty()) break;
            maxEnd++;
        }
        int runEnd = approachIndex;
        // The step into the next node must itself be level to pull through it.
        for (int e = next[1] == prev[1] ? maxEnd : approachIndex; e > approachIndex; e--) {
            if (corridorClear(approachNodes.get(e))) { runEnd = e; break; }
        }
        int run = runEnd - approachIndex;
        boolean nextClear = !solid(nextPos) && !solid(nextPos.above()) && solid(nextPos.below());
        if (run >= 1) {
            int[] far = approachNodes.get(runEnd);
            boolean sprint = run >= 2 && !me.isInWater();
            me.setSprintWanted(sprint);
            // No sprint-jump: measured slower than grounded sprint in this executor
            // (long500 2154t jumping vs 1546t grounded, runs 51242113091/51209227655);
            // the arc plus move-control steering loses what the jump gains.
            me.getMoveControl().setWantedPosition(far[0] + 0.5, far[1], far[2] + 0.5, 1.0);
        } else {
            me.setSprintWanted(false);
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
            if (stepUp && !me.isInWater() && nodeFlat < 1.1 && prevFlat > 0.4) approachBackingUp = true;
            if (approachBackingUp) {
                if (prevFlat < 0.35 || !stepUp) approachBackingUp = false;
                else {
                    if (prev[1] > me.getY() + 0.5 && me.onGround()) me.getJumpControl().jump();
                    me.getMoveControl().setWantedPosition(prev[0] + 0.5, prev[1], prev[2] + 0.5, 1.0);
                    return;
                }
            }
            me.getMoveControl().setWantedPosition(c.x, c.y, c.z, swimExit || stepUp ? 1.2 : nextClear ? 1.0 : 0.7);
        }
    }

    /** Sampled straight line body -> node centre: feet/head open and floor solid all the way. */
    private boolean corridorClear(int[] node) {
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

    private boolean arrived(int[] node) {
        // On the ground at the node: mid-jump the feet cell passes through the pillar node
        // before the block is placed, and counting that would abandon the pillar half-built.
        // In water there is no ground: closeness to the swim node is arrival.
        // Dry node: must actually stand on it. In-water closeness counted a dry
        // placed-floor node passed while bobbing beside it, advancing the route
        // to an unmountable next node (swim-exit arena 51262094614 index3).
        BlockPos np0 = new BlockPos(node[0], node[1], node[2]);
        boolean swimNode = level().getFluidState(np0).is(net.minecraft.tags.FluidTags.WATER)
                || level().getFluidState(np0.above()).is(net.minecraft.tags.FluidTags.WATER);
        if (!me.onGround() && !(swimNode && me.isInWater())) return false;
        // Sand/gravel in feet or head is not arrival: the column is still falling
        // through the node and counting it steps the body into the pile.
        BlockPos np = new BlockPos(node[0], node[1], node[2]);
        if (level().getBlockState(np).getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                || level().getBlockState(np.above()).getBlock() instanceof net.minecraft.world.level.block.FallingBlock)
            return false;
        BlockPos feet = BlockPos.containing(me.getX(), me.getY() + 0.5, me.getZ());
        if (feet.getX() == node[0] && feet.getY() == node[1] && feet.getZ() == node[2]) return true;
        return Math.abs(me.getY() - node[1]) < 0.6
                && Math.hypot(me.getX() - (node[0] + 0.5), me.getZ() - (node[2] + 0.5)) < 0.45;
    }

    /** Sprinted/lookahead past a level node without centring on it: count it and keep moving. */
    private boolean passedClearNode(int[] node) {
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
        return (me.onGround() || (swimNode && me.isInWater())) && Math.abs(me.getY() - node[1]) < 0.6
                && !solid(np) && !solid(np.above()) && (swimNode || solid(np.below()))
                && Math.hypot(me.getX() - (node[0] + 0.5), me.getZ() - (node[2] + 0.5)) < 0.95;
    }

    /** A planned placement with nothing to place: fetch blocks once, else replan digging-only. */
    private void placementNeeded(BlockPos work) {
        if (!approachRestockTried && me.tickCount >= restockBlockedUntil) {
            approachRestockTried = true;
            restocking = true;
            restockWant = Math.min(64, Math.max(RESTOCK, approachPlacements + 4));
            dbg("approach needs blocks to place: collecting " + restockWant);
            return;
        }
        if (restocking) return; // still fetching; mineStep drives restock() above the approach
        dbg("no blocks to place and none to collect: replanning to " + work.toShortString() + " digging only");
        BlockPos keep = approachTarget;
        int replans = approachReplans;
        clearApproach("no scaffold blocks to place: replanning digging only");
        approachTarget = keep;
        approachReplans = replans;
        approachRestockTried = true;
        startApproach(work, false);
    }

    /** The world as the approach pathfinder sees it, with per-plan caching of cell costs. */
    private ApproachPath.VoxelWorld voxelWorld(BlockPos work) {
        Set<BlockPos> own = new HashSet<>(scaffold); own.addAll(transitScaffold);
        Map<Long, Double> clearCache = new HashMap<>(), supportCache = new HashMap<>();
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
                    if (!PrefsStore.PREFS.mayBreak(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString())) return INF;
                    if (unsafe(p)) return INF; // lava in or beside the cell would flow into the dig
                    // Own scaffold is route infrastructure, never a passage to
                    // dig through: pricing it +24 still routed through it and
                    // the executor placed/mined the same cell x78-3610
                    // (segments 51380627413, 51416434302). Forbid it; routes
                    // go over or around.
                    if (own.contains(p)) return INF;
                    double cost = 2 + hardness * 4;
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
                    if (!s.getCollisionShape(level(), floor).isEmpty())
                        // Standing on sand/gravel: the floor itself can fall away.
                        return s.getBlock() instanceof net.minecraft.world.level.block.FallingBlock ? 12.0 : 0.0;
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
        };
    }

    /** First solid block between the eyes and the target that isn't the target itself (leaves in front of a log), if we may break it. */
    private BlockPos obstruction(BlockPos t) {
        var hit = level().clip(new net.minecraft.world.level.ClipContext(me.getEyePosition(), Vec3.atCenterOf(t),
                net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, me));
        if (hit.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK || hit.getBlockPos().equals(t)) return null;
        BlockPos p = hit.getBlockPos(); BlockState st = level().getBlockState(p);
        if (st.isAir() || st.getDestroySpeed(level(), p) < 0 || !PrefsStore.PREFS.mayBreak(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString())) return null;
        return p;
    }

    // ---- how each kind of material is taken ---------------------------------------------

    private Set<Block> wanted = Set.of();
    private BlockPos lastOre, veinAnchor, lastBulk;
    private Block veinBlock;

    /** Every natural block that gives the item with the same tool: grass blocks as well as dirt, deepslate ore as well as stone ore. */
    private Set<Block> wantedBlocks(String item, Source source) {
        Set<Block> out = new HashSet<>();
        out.add(BuiltInRegistries.BLOCK.get(Compat.id(source.id())));
        for (Source s : KnowledgeLoader.KNOWLEDGE.sourcesFor(item)) {
            if (s.kind() != Source.Kind.BLOCK || s.yield() < 0.5 || !Objects.equals(s.tool(), source.tool()) || !PrefsStore.PREFS.mayBreak(s.id())) continue;
            Block b = BuiltInRegistries.BLOCK.get(Compat.id(s.id()));
            if (s.prospectable() || KnowledgeLoader.isWorldgenMaterial(b.defaultBlockState())) out.add(b); // never someone's cobblestone wall
        }
        return out;
    }

    private static final net.minecraft.tags.TagKey<Block> C_ORES = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK, Compat.id("c:ores"));
    private static final net.minecraft.tags.TagKey<Block> FORGE_ORES = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK, Compat.id("forge:ores"));

    private static boolean isOre(BlockState s) {
        return s.is(BlockTags.COAL_ORES) || s.is(BlockTags.IRON_ORES) || s.is(BlockTags.COPPER_ORES) || s.is(BlockTags.GOLD_ORES) || s.is(BlockTags.DIAMOND_ORES)
                || s.is(BlockTags.REDSTONE_ORES) || s.is(BlockTags.LAPIS_ORES) || s.is(BlockTags.EMERALD_ORES) || s.is(C_ORES) || s.is(FORGE_ORES);
    }

    /** Material that comes in great masses, where the shape of the hole left behind matters. */
    private static boolean isBulk(BlockState s) {
        return s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.BASE_STONE_NETHER)
                || s.is(net.minecraft.world.level.block.Blocks.GRAVEL);
    }

    /** Fluid close enough that digging here would leave a waterfall or a bog. */
    private boolean nearWater(BlockPos p) {
        for (BlockPos q : BlockPos.betweenClosed(p.offset(-3, -1, -3), p.offset(3, 1, 3))) if (!level().getFluidState(q).isEmpty()) return true;
        return false;
    }

    /** Y of the first standable space below {@code p} (leaves don't count as ground). */
    int groundUnder(BlockPos p) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos().set(p);
        for (int i = 0; i < 40; i++) {
            m.move(0, -1, 0);
            BlockState s = level().getBlockState(m);
            if (!s.is(BlockTags.LEAVES) && !s.is(BlockTags.LOGS) && !s.getCollisionShape(level(), m).isEmpty()) return m.getY() + 1;
        }
        return p.getY() - 40;
    }

    // ---- no x-ray: only what a player could see ---------------------------------------------

    /** True if any face of the block touches something see-through (air, leaves, glass, water...). */
    private boolean exposed(BlockPos p) {
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) if (!level().getBlockState(p.relative(d)).canOcclude()) return true;
        return false;
    }

    /** An exposed face with a clear line (leaves count as see-through) from our eyes. */
    boolean visible(BlockPos p) {
        if (!exposed(p)) return false;
        Vec3 eye = me.getEyePosition();
        if (eye.distanceToSqr(Vec3.atCenterOf(p)) < 2.0) return true;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
            if (level().getBlockState(p.relative(d)).canOcclude()) continue;
            Vec3 face = Vec3.atCenterOf(p).add(d.getStepX() * 0.45, d.getStepY() * 0.45, d.getStepZ() * 0.45);
            var hit = level().clip(new net.minecraft.world.level.ClipContext(eye, face, net.minecraft.world.level.ClipContext.Block.VISUAL, net.minecraft.world.level.ClipContext.Fluid.NONE, me));
            if (hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS || hit.getBlockPos().equals(p)) return true;
        }
        return false;
    }

    // ---- prospecting: stair down to the ore's level, then branch mine ------------------------

    /**
     * Branch mining as a player does it: a staircase down to the depth the ore is found at, then 1x2 tunnels along a spine with a
     * side branch every third block (two solid blocks between neighbouring tunnels, so every branch exposes fresh stone).
     * Whatever becomes visible is mined by the normal path; this only decides where to dig next.
     */
    private String prospectId = "";
    private boolean prospectActive;
    private int prospectY, prospectCyc, prospectK, prospectAdvances, prospectBlocked, lastProspectTick = -1000, prospectDryTicks;
    private int prospectAdvanceMark, prospectAdvanceTick;
    // Phase tick accounting (debug only): apportion prospect time between water
    // escape, stair travel and branch mining so a cap dump shows which layer ate
    // the milestone instead of guessing (segments run 51194776087).
    private long prospectWaterTicks, prospectStairTicks, prospectBranchTicks;
    private int prospectWedgedTotal, prospectRelocateTotal;
    private net.minecraft.core.Direction pdir = net.minecraft.core.Direction.NORTH;
    private BlockPos prospectCursor;
    private BlockPos prospectMoveTarget;
    private int prospectMoveTick;

    private boolean prospecting(String id) { return id.equals(prospectId) && me.tickCount - lastProspectTick < 400 && prospectBlocked < 8 && prospectAdvances < 3000; }

    /** Turn the dig and start a fresh branch pattern here: an empty/wedged branch relocates, never refuses the ore. */
    private void relocateProspect(String reason) {
        prospectRelocateTotal++;
        pdir = pdir.getClockWise();
        prospectBlocked = 0; prospectAdvances = 0; prospectCursor = null; prospectCyc = 0; prospectK = 0;
        prospectAdvanceMark = 0; prospectAdvanceTick = me.tickCount;
        resetMining("prospect", "relocate: " + reason);
        registerPoi(dev.playertwo.core.work.Pois.Kind.MINE, String.valueOf(prospectId), me.blockPosition(), 64, reason);
        // Relocation moves to new ground, never rotates in place on the same
        // flooded/wedged spot (iron12345 segments 51520524990: relocating
        // 33,62,-8 -> 35,62,-6 -> 31,62,-6, branch level y=17 never reached).
        BlockPos from = me.blockPosition();
        int tx = from.getX() + pdir.getStepX() * 48, tz = from.getZ() + pdir.getStepZ() * 48;
        int ty = level().hasChunk(tx >> 4, tz >> 4)
                ? level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz)
                : from.getY();
        prospectMoveTarget = new BlockPos(tx, ty, tz);
        prospectMoveTick = me.tickCount;
        dbg("prospecting " + prospectId + " relocating (" + reason + ") at " + from.toShortString() + " heading " + pdir + " to " + prospectMoveTarget.toShortString());
        event("prospect", "prospect", "relocate", null, reason);
    }

    /** Relocation move owner: gather step executes it even when prospect()
     *  refuses (flat world branch band empty, run 51529862309 relocateTotal=9
     *  at -1,-60,5 nav idle). Arrival/expiry recorded, then cleared. */
    private boolean prospectMoveStep() {
        if (prospectMoveTarget == null) return false;
        BlockPos p = me.blockPosition();
        if (p.distSqr(prospectMoveTarget) <= 9 || me.tickCount - prospectMoveTick > 2400) {
            event("prospect", "prospect", "relocate-arrived", prospectMoveTarget,
                    p.distSqr(prospectMoveTarget) <= 9 ? "arrived" : "expired");
            prospectMoveTarget = null;
            prospectAdvanceTick = me.tickCount;
            return false;
        }
        noteProgress();
        travelNav(prospectMoveTarget);
        return true;
    }

    private boolean prospect(Block block, String blockId, boolean prospectable) {
        // The source declaration governs the search method: prospectable sources
        // (generated ore, bulk worldgen material) are dug to their worldgen level
        // and branch-mined; non-prospectable sources are found by walking.
        // Prospecting coal ore anyway contradicted the coal-from-charcoal source
        // declaration and burned the base-kit cap (segments run 51179947421).
        if (!prospectable) return false;
        // Branch-mining host rock by hand is never the method: with no pickaxe the
        // search belongs on the surface (wander), and the planner re-plans with a
        // pickaxe. Hand-digging deepslate for gravel burned a whole milestone
        // (segment run 51159226906, tools swords/bow/shield only).
        if (inventory().keySet().stream().noneMatch(id -> id.endsWith("_pickaxe"))) { prospectActive = false; return false; }
        // No feasible branch band here: the level must sit above the bedrock floor and
        // below the surface, and in a flat world (surface y=-60, bedrock y=-64) that band
        // is empty. The clamp below used to produce y=-68, under the bedrock, and the
        // relocate loop rotated in place against unbreakable cells for the whole cap
        // (diamond outcomes run 50904811451, stair blocked x715). Refuse to dig: the
        // caller keeps searching the surface, where placed/exposed ore is visible.
        if (surfaceAround() - 8 < level().getMinBuildHeight() + 14) { prospectActive = false; return false; }
        boolean movedAway = prospectCursor != null && prospectCursor.distSqr(me.blockPosition()) > 24 * 24;
        if (!prospecting(blockId) || movedAway) {
            // Same ore, same ground: resume the branch pattern where it left off, however long
            // smelting and crafting took between gather steps. Resetting on the tick gap alone
            // restarted the pattern at the spine and re-walked its own empty branches until
            // the watchdog pillared it to the surface (iron segment run 50606150963, bucket).
            if (!blockId.equals(prospectId) || movedAway) {
                int surface = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, me.getBlockX(), me.getBlockZ());
                // The depth comes from the world's own generation data first: every placed
                // feature that generates this block (modded ores included, whatever the
                // datapacks say), sampled into a height distribution. The adapter table is
                // only the fallback for when the registry has nothing to say.
                var worldgen = worldgenOreLevel(block, blockId);
                var lvl = worldgen.isPresent() ? worldgen : KnowledgeLoader.ADAPTERS.oreLevel(blockId);
                // Ground is where we stand: the heightmap would count a tree trunk beside us as surface and put the branch level in the open air.
                prospectY = lvl.isPresent() ? lvl.getAsInt() : Math.min(surface, me.getBlockY() + 1) - 7;
                prospectY = Math.max(prospectY, level().getMinBuildHeight() + 14);
                // Branch in rock below the surrounding surface, never above it: in a
                // flat arena at y=-60 the worldgen floor clamp put iron's level at
                // y=-53, so prospecting stair-upped into open air and wedged on the
                // stone pile instead of gathering the ore placed beside it (#68).
                prospectY = Math.min(prospectY, surfaceAround() - 8);
                prospectCyc = 0; prospectK = 0; prospectAdvances = 0; prospectBlocked = 0; prospectCursor = null; prospectAdvanceMark = 0; prospectAdvanceTick = me.tickCount;
                dbg("prospecting " + blockId + ": branch level y=" + prospectY + " from y=" + me.getBlockY()
                        + (worldgen.isPresent() ? " (worldgen)" : lvl.isPresent() ? " (adapter)" : " (near surface)"));
            }
            prospectId = blockId;
            if (prospectBlocked >= 8 || prospectAdvances >= 3000) relocateProspect(prospectBlocked >= 8 ? "branch blocked" : "branch exhausted");
        }
        prospectActive = true;
        lastProspectTick = me.tickCount;
        // A dig step that never completes (a gravel column that keeps refilling the head cell,
        // a cell that won't break, a walk back to the spine that never arrives) must not freeze
        // prospecting for the whole milestone: no advance for a minute counts as blocked and
        // turns the dig, and eight of those relocate prospecting altogether.
        if (prospectAdvances != prospectAdvanceMark) { prospectAdvanceMark = prospectAdvances; prospectAdvanceTick = me.tickCount; }
        else if (me.tickCount - prospectAdvanceTick > 1200) {
            prospectWedgedTotal++;
            dbg("prospecting wedged at " + me.blockPosition().toShortString() + " heading " + pdir + ": turning");
            pdir = pdir.getClockWise();
            prospectBlocked++;
            prospectCursor = null; prospectCyc = 0; prospectK = 0; resetMining("prospect", "prospect restart");
            prospectAdvanceTick = me.tickCount;
            if (prospectBlocked >= 8) relocateProspect("wedged");
        }
        BlockPos p = me.blockPosition();
        if (prospectMoveStep()) return true;
        // Digging a staircase while swimming goes nowhere: mining is slow afloat, the current
        // drifts the dig off its cells, and every direction wedges in turn until the watchdog
        // aborts the gather (iron segment run 50609471757, flooded cave at 10,62,-152, both
        // iron sources ruled out and the goal terminal). Get to dry ground first, as station
        // placement does; bounded, so open ocean still digs eventually.
        if (me.isInWater()) {
            prospectWaterTicks++;
            BlockPos dry = nearestDrySpot();
            if (dry == null) dry = placeableStandCell(); // ocean: dry land beyond swim radius, goto it
            if (dry != null && ++prospectDryTicks <= 2400) {
                if (dry.distSqr(me.blockPosition()) > 100) { noteProgress(); travelNav(dry); return true; }
                noteProgress();
                travelNav(dry);
                return true;
            }
        } else if (me.onGround()) prospectDryTicks = 0; // bobbing out of the water for a tick is not dry ground
        if (p.getY() > prospectY + 1) { prospectStairTicks++; return stairDown(p); }
        // Already below the branch level (e.g. descended for iron, now coal at y=48):
        // branch-mining here searches rock where the ore does not generate and wanders
        // hundreds of blocks. Stair back up to the level first.
        if (p.getY() < prospectY - 1) { prospectStairTicks++; return stairUp(p); }
        prospectBranchTicks++;
        return branch(p);
    }

    // ---- ore depths from the worldgen registry ------------------------------------------------

    /** Sampled height distributions, keyed by dimension + biome + block; the registry doesn't change mid-world. */
    private final Map<String, Map<Integer, Double>> oreDensity = new HashMap<>();

    /**
     * Branch level for {@code block} from the actual placed/configured features in the worldgen
     * registry: every feature whose ore configuration generates this block (or a wanted variant
     * of it — deepslate coal counts for coal), weighted by veins per chunk and vein size, with
     * its height provider sampled into a distribution. Modded ores and datapack-retuned vanilla
     * ores come out right with no table anywhere. Features the current biome doesn't generate
     * are set aside when the biome generates any of them (badlands gold, mountain emerald);
     * empty when the registry has nothing to say, and the caller falls back to the adapter table.
     */
    private java.util.OptionalInt worldgenOreLevel(Block block, String blockId) {
        try {
            var biome = level().getBiome(me.blockPosition());
            String biomeId = biome.unwrapKey().map(k -> k.location().toString()).orElse("?");
            String key = level().dimension().location() + "|" + biomeId + "|" + blockId;
            Map<Integer, Double> density = oreDensity.get(key);
            if (density == null) {
                density = sampleOreDensity(block, biome.value());
                oreDensity.put(key, density);
            }
            if (density.isEmpty()) return java.util.OptionalInt.empty();
            int floor = level().getMinBuildHeight() + 14; // above bedrock bumps and the lava-lake layer (diamond deaths at y=-54, run 50698482863)
            // Branch in rock, not open air. No cap near our current level: iron wanted from
            // diamond depth must stair all the way up to its trapezoid peak (y~16), not
            // branch at y=-25 where iron is sparse and every gather fails (run 50737615481).
            // bestLevelNear keeps a flat distribution (nether quartz) at our level instead.
            int ceiling = Math.max(floor, surfaceAround() - 6);
            return OreDepth.bestLevelNear(density, floor, ceiling, me.getBlockY());
        } catch (RuntimeException e) {
            dbg("worldgen ore level for " + blockId + " unavailable: " + e);
            return java.util.OptionalInt.empty();
        }
    }

    private Map<Integer, Double> sampleOreDensity(Block block, net.minecraft.world.level.biome.Biome biome) {
        Set<Block> blocks = new HashSet<>(wanted);
        blocks.add(block);
        // The plain/deepslate counterpart generates from the same features; count it too.
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        String other = id.contains(":deepslate_") ? id.replace(":deepslate_", ":") : id.replace(":", ":deepslate_");
        if (BuiltInRegistries.BLOCK.containsKey(Compat.id(other))) blocks.add(BuiltInRegistries.BLOCK.get(Compat.id(other)));

        var registry = level().registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.PLACED_FEATURE);
        Set<Object> inBiome = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var step : biome.getGenerationSettings().features())
            step.stream().forEach(h -> inBiome.add(h.value()));

        Map<Integer, Double> all = OreDepth.histogram(), local = OreDepth.histogram();
        var context = new net.minecraft.world.level.levelgen.WorldGenerationContext(level().getChunkSource().getGenerator(), level());
        for (var placed : registry) {
            if (!(placed.feature().value().config() instanceof net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration ore)) continue;
            boolean generates = false;
            for (var target : ore.targetStates) if (blocks.contains(target.state.getBlock())) { generates = true; break; }
            if (!generates) continue;
            net.minecraft.world.level.levelgen.heightproviders.HeightProvider height = null;
            double weight = Math.max(1, ore.size); // veins per chunk, times blocks per vein
            boolean everyLayer = false;
            for (var modifier : placed.placement()) {
                if (modifier instanceof net.minecraft.world.level.levelgen.placement.HeightRangePlacement range)
                    height = fieldOfType(range, net.minecraft.world.level.levelgen.heightproviders.HeightProvider.class);
                else if (modifier instanceof net.minecraft.world.level.levelgen.placement.CountPlacement count)
                    weight *= average(fieldOfType(count, net.minecraft.util.valueproviders.IntProvider.class));
                else if (modifier instanceof net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement layers) {
                    weight *= average(fieldOfType(layers, net.minecraft.util.valueproviders.IntProvider.class));
                    everyLayer = true;
                } else if (modifier instanceof net.minecraft.world.level.levelgen.placement.RarityFilter rarity) {
                    int chance = intField(rarity);
                    if (chance > 0) weight /= chance;
                }
            }
            if (height == null || weight <= 0) continue; // surface-scattered features are found by looking, not branch mining
            var random = net.minecraft.util.RandomSource.create(0xC0FFEEL);
            List<Integer> samples = new ArrayList<>();
            int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
            for (int i = 0; i < 8192; i++) {
                int y = height.sample(random, context);
                samples.add(y);
                lo = Math.min(lo, y);
                hi = Math.max(hi, y);
            }
            // A count on every layer means that many tries at each height, not spread over the
            // range: undo the sampling spread so the density per level is the count itself.
            double perSample = weight / samples.size() * (everyLayer ? hi - lo + 1 : 1);
            OreDepth.addSamples(all, samples, perSample);
            if (inBiome.contains(placed)) OreDepth.addSamples(local, samples, perSample);
        }
        return local.isEmpty() ? all : local;
    }

    private static double average(net.minecraft.util.valueproviders.IntProvider provider) {
        return provider == null ? 1.0 : Math.max(0.0, (provider.getMinValue() + provider.getMaxValue()) / 2.0);
    }

    /**
     * A placement modifier's one field of the given type. The fields are private with no
     * accessors, and their names differ under Fabric's production mappings, so they are found
     * by type — the same trick the furnace compat uses.
     */
    private static <T> T fieldOfType(Object owner, Class<T> type) {
        for (var field : owner.getClass().getDeclaredFields()) {
            if (!type.isAssignableFrom(field.getType())) continue;
            try {
                field.setAccessible(true);
                return type.cast(field.get(owner));
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    private static int intField(Object owner) {
        for (var field : owner.getClass().getDeclaredFields()) {
            if (field.getType() != int.class) continue;
            try {
                field.setAccessible(true);
                return field.getInt(owner);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return 0;
            }
        }
        return 0;
    }

    private enum Dig { DONE, WORKING, BLOCKED }

    private boolean unsafe(BlockPos cell) {
        // Lava in or beside the cell would flow into the dig; water beside it only makes it wet.
        // Treating neighbouring water as fatal blocked the escape staircase in all four
        // directions beside an aquifer, spinning direction every tick for a whole milestone
        // cap (segments run 50596626235, base kit torch at 57,49,-2).
        if (!level().getFluidState(cell).isEmpty()) return true;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values())
            if (level().getFluidState(cell.relative(d)).is(net.minecraft.tags.FluidTags.LAVA)) return true;
        return false;
    }


    /** Destroy progress, guarded: some mods' break-speed handlers assume a real client connection
     *  and NPE on a fake player (Tree Harvester via Collective). Fall back to the vanilla formula. */
    private float destroyProgress(BlockState state, ServerPlayer fake, BlockPos pos, ItemStack tool) {
        try {
            return state.getDestroyProgress(fake, level(), pos);
        } catch (RuntimeException e) {
            float hardness = state.getDestroySpeed(level(), pos);
            return hardness < 0 ? 0 : tool.getDestroySpeed(state) / hardness / (tool.isCorrectToolForDrops(state) ? 30f : 100f);
        }
    }

    private BlockPos miningAt;

    /** Break one adjacent block with the best tool; false while it's still in progress. */
    boolean mineCell(BlockPos cell) {
        // Suffocating: the reflex digs the head/buried cell this tick; any other
        // mining same tick switches the shared progress cell and neither dig
        // completes while the column refills (inWall deaths, run 51208549097).
        if (me.tickCount == suffocationTick && !cell.equals(me.blockPosition().above())
                && !cell.equals(me.blockPosition())) return false;
        BlockState st = level().getBlockState(cell);
        if (st.isAir() || !st.getFluidState().isEmpty()) return true;
        Vec3 c = Vec3.atCenterOf(cell);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        ServerPlayer fake = fakePlayer();
        ItemStack tool = equipBestTool(st);
        fake.setPos(me.getX(), me.getY(), me.getZ()); fake.setOnGround(true);
        fake.setItemInHand(InteractionHand.MAIN_HAND, tool);
        switchMiningCell("mineCell", cell);
        float miningBefore = mining;
        mining += destroyProgress(st, fake, cell, tool) * me.progress().workSpeed("mining");
        event("mining", "mineCell", "progress", cell, miningBefore, mining,
                blockName(cell) + " tool=" + (tool.isEmpty() ? "hand" : idOf(tool)) + " escaping=" + escaping);
        me.swing(InteractionHand.MAIN_HAND);
        level().destroyBlockProgress(me.getId(), cell, Math.min(9, (int) (mining * 10)));
        if (mining < 1f) return false;
        level().destroyBlockProgress(me.getId(), cell, -1);
        String toolId = tool.isEmpty() ? "" : idOf(tool);
        fake.gameMode.destroyBlock(cell);
        absorbFresh(new net.minecraft.world.phys.AABB(cell).inflate(3.0));
        absorbXp(new net.minecraft.world.phys.AABB(cell).inflate(3.0), "mining");
        if (tool.isEmpty()) {
            if (!toolId.isEmpty()) {
                toolBreakTotal++; dbg("tool broke: " + toolId + " mining " + cell.toShortString());
                event("tool", "mineCell", "broke", cell, toolId + " while mining " + blockName(cell));
            }
            cleanEmpty();
        }
        event("mining", "mineCell", "broken", cell, mining, 0, blockName(cell));
        approachBestTick = me.tickCount; // a broken block is progress, even holding position clearing a column
        resetMining("mineCell", "block broken");
        cellProgress.remove(cell);
        return true;
    }

    /** Lava in or beside the cell: the one fluid a dig must not open into. Water only makes it wet. */
    private boolean lavaUnsafe(BlockPos cell) {
        if (level().getFluidState(cell).is(net.minecraft.tags.FluidTags.LAVA)) return true;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values())
            if (level().getFluidState(cell.relative(d)).is(net.minecraft.tags.FluidTags.LAVA)) return true;
        return false;
    }

    /**
     * Clear the cells in order (stopping at lava or bedrock), then walk into {@code dest}.
     * Water-filled cells are swum through, not treated as walls: a prospecting staircase that
     * meets a flooded cave digs on through it the way a player would, instead of rotating
     * through all four directions, giving up, and wandering in the aquifer until the job
     * clock runs out (iron segment, run 50601929787).
     */
    private boolean digBlockedOverhead;
    private String lastBlockedKey, lastBlockedReason = "";
    private int lastBlockedTick;

    /** Record a digCells blockage, at most once per 100 ticks per reason+position. */
    private void blockedEvent(BlockPos at, String reason) {
        lastBlockedReason = reason;
        String key = reason + "@" + me.blockPosition().toShortString();
        if (key.equals(lastBlockedKey) && me.tickCount - lastBlockedTick < 100) return;
        lastBlockedKey = key; lastBlockedTick = me.tickCount;
        event("nav", "digCells", "blocked", at,
                reason + " escaping=" + escaping + " prospect=" + prospectActive + " activity=" + activity());
    }

    private Dig digCells(java.util.List<BlockPos> cells, BlockPos dest) {
        digBlockedOverhead = false;
        // Gravel or sand already on our head: dig it out before anything else, or it suffocates.
        BlockPos head = me.blockPosition().above();
        if (level().getBlockState(head).getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
            mineCell(head);
            return Dig.WORKING;
        }
        BlockPos feet = me.blockPosition();
        // Support-before-dig: clear a falling column over the destination from
        // beside the step BEFORE removing the cells that support it. Clearing
        // after mining let the column fall into the head cell and refill it
        // (segments run 51208549097 inWall deaths digging sand head cell).
        if (clearFalling(dest)) { holdPosition(); return Dig.WORKING; }
        for (BlockPos cell : cells) {
            BlockState st = level().getBlockState(cell);
            if (st.isAir() || !st.getFluidState().isEmpty() && !st.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) continue;
            if (lavaUnsafe(cell) || st.getDestroySpeed(level(), cell) < 0) {
                // Lava beside the cell over our own head blocks the escape staircase in
                // every direction (that headroom cell is in every direction's cell list),
                // so rotating never helps: flag it like falling/fluid overhead so the
                // staircase tunnels sideways out from under the pocket instead
                // (bow milestone run 50930961983, lava beside -326,-39,61, 1560s cap).
                if (lavaUnsafe(cell) && cell.getX() == feet.getX() && cell.getZ() == feet.getZ()
                        && cell.getY() > feet.getY()) digBlockedOverhead = true;
                blockedEvent(cell, lavaUnsafe(cell) ? "lava beside cell" : "unbreakable"); return Dig.BLOCKED;
            }
            // Never dig straight down through our own floor, and never mine the cell over
            // our own head when falling blocks or fluid sit on top of it: removing it
            // drops/pours them onto us (gravel suffocation, iron segment 50611815808).
            // Blocked turns the staircase instead of digging through.
            if (cell.equals(feet.below())) { blockedEvent(cell, "own floor: never dig straight down"); return Dig.BLOCKED; }
            if (cell.getX() == feet.getX() && cell.getZ() == feet.getZ() && cell.getY() > feet.getY()) {
                BlockState above = level().getBlockState(cell.above());
                if (above.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                        || !above.getFluidState().isEmpty()) { digBlockedOverhead = true; blockedEvent(cell, "falling/fluid over head cell"); return Dig.BLOCKED; }
            }
            if (!mineCell(cell)) return Dig.WORKING;
        }
        if (lavaUnsafe(dest)) { blockedEvent(dest, "lava beside destination"); return Dig.BLOCKED; }
        // Check below before stepping in: a staircase/tunnel step whose landing floor is
        // fluid, or open air with no floor within a safe drop, is a cave/lava edge, not a
        // step. Turn instead of walking off it. (Swimming steps are exempt: dest fluid
        // was already refused for lava, and water steps are swum, not fallen into.)
        if (!me.isInWater() && level().getFluidState(dest).isEmpty()) {
            if (!level().getFluidState(dest.below()).isEmpty()) {
                // Water under the landing: bridge it with carried scaffold instead of
                // blocking every heading and relocating in place (iron run 50992049651,
                // stair blocked fluid under landing x394 at 115,64,-12). Lava stays blocked.
                String id = scaffoldItem();
                if (!level().getFluidState(dest.below()).is(net.minecraft.tags.FluidTags.LAVA)
                        && id != null && mayChange(dest.below())
                        && !me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(dest.below()))) {
                    event("nav", "digCells", "bridge-fluid", dest.below(), "fluid under landing, placing " + id);
                    if (placeScaffold(dest.below(), id)) return Dig.WORKING;
                }
                blockedEvent(dest, "fluid under landing"); return Dig.BLOCKED;
            }
            if (!solid(dest.below())) {
                // A cave opening under the landing: bridge it with a carried block, the way a
                // player would, instead of blocking in every direction forever. The bridge
                // IS the floor, so it must not first require a floor within a safe drop:
                // on a one-block pillar over a cave every direction blocked on "no floor
                // within safe drop" and prospecting relocated in place forever
                // (diamond gear run 50688639553, pos -136,52,-166).
                String id = scaffoldItem();
                if (id != null && level().getBlockState(dest.below()).canBeReplaced() && mayChange(dest.below())) {
                    event("nav", "digCells", "bridge-landing", dest.below(), "cave drop under landing, placing " + id);
                    if (me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(dest.below()))) {
                        // Body overlaps the landing cell (standing off-centre on a stair):
                        // step back to our own cell centre, then place next tick. Blocking
                        // here wedged every heading at once (iron prospecting run 50783676694).
                        Vec3 c = Vec3.atBottomCenterOf(me.blockPosition());
                        me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 1.0);
                        return Dig.WORKING;
                    }
                    if (!placeScaffold(dest.below(), id)) { blockedEvent(dest, "bridge landing placement refused"); return Dig.BLOCKED; }
                } else {
                    // No scaffold carried: a floor 2..4 below the landing is a safe
                    // 1..3-block drop onto it, not a wedge. Refusing it stranded the
                    // companion on the arena stone pile stairing up to an ore level
                    // above the flat surface, blocked in all headings with no scaffold
                    // to bridge (issue #68 iron/diamond outcomes). Deeper than that
                    // still turns instead of walking off a cave edge.
                    int drop = 0;
                    for (int dy = 2; dy <= 4; dy++) if (solid(dest.below(dy))) { drop = dy - 1; break; }
                    if (drop == 0) { blockedEvent(dest, "no floor within safe drop, no scaffold to bridge"); return Dig.BLOCKED; }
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

    /**
     * A falling-block column (gravel, sand) over the cell we are about to step into: let it
     * fall and dig it out from beside the step, never step under it. Branch-mining under a
     * gravel pocket otherwise fills the head cell and suffocates the companion while it keeps
     * digging ahead (iron segment run 50602466762: raw_iron obtained, then died inWall).
     * True while there is falling material to clear or still in transit.
     */
    /** Stand still at our own cell centre: clearing a falling column beside the
     *  step must not let move-control momentum carry the body into the column,
     *  where fallen sand pushes it up the pile suffocating (arena 51221738707). */
    private void holdPosition() {
        me.getNavigation().stop();
        Vec3 c = Vec3.atBottomCenterOf(me.blockPosition());
        me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 0.7);
    }

    /** True while a falling column still stands over {@code dest} under no solid roof. */
    private boolean fallingColumnAbove(BlockPos dest) {
        for (int dy = 0; dy <= 12; dy++) {
            BlockState st = level().getBlockState(dest.above(dy));
            if (st.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) return true;
            if (!st.getCollisionShape(level(), dest.above(dy)).isEmpty()) return false;
        }
        return false;
    }

    private boolean clearFalling(BlockPos dest) {
        // Exhaust the whole falling column over the destination from beside the
        // step, lowest first, before stepping in: checking only dest..dest+3 let
        // the rest of the column fall later into feet/head, and the body rode
        // the fallen pile up suffocating (arena run 51220445850 health 20->14,
        // pos climbed tunnel y-49 to y-45). A solid non-falling roof supports
        // whatever is above it, so the scan stops there.
        for (int dy = 0; dy <= 12; dy++) {
            BlockPos cell = dest.above(dy);
            BlockState st = level().getBlockState(cell);
            if (st.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
                if (dy > 2) event("escape", "clearFalling", "dig-overhead", cell,
                        "falling column over step, digging it from beside");
                mineCell(cell);
                return true;
            }
            if (!st.getCollisionShape(level(), cell).isEmpty()) return false; // solid roof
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
    private BlockPos fallingAbove(BlockPos from) {
        for (int dy = 0; dy <= 10; dy++) {
            BlockPos cell = from.above(dy);
            BlockState s = level().getBlockState(cell);
            if (s.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) return cell;
            if (!s.getCollisionShape(level(), cell).isEmpty()) return null; // solid roof: dig it normally
        }
        return null;
    }

    private void torchIfDark(BlockPos p) {
        if (prospectAdvances % 7 != 6 || count("minecraft:torch") == 0) return;
        if (level().getBlockState(p).isAir() && level().getBlockState(p.below()).isSolid() && mayChange(p)) {
            level().setBlock(p, net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState(), 3);
            removeItems("minecraft:torch", 1);
        }
    }

    // Stair-blocked evidence: which directions blocked at this exact spot, and why.
    private BlockPos stairBlockedAt;
    private final Map<net.minecraft.core.Direction, String> stairBlockedDirs = new java.util.EnumMap<>(net.minecraft.core.Direction.class);
    private boolean stairDumped;

    private void noteStairBlocked(BlockPos p, net.minecraft.core.Direction dir, java.util.List<BlockPos> cells, BlockPos dest) {
        if (!p.equals(stairBlockedAt)) { stairBlockedAt = p.immutable(); stairBlockedDirs.clear(); stairDumped = false; }
        StringBuilder cellText = new StringBuilder();
        for (BlockPos c : cells) cellText.append(c.toShortString()).append('=').append(blockName(c)).append(' ');
        stairBlockedDirs.put(dir, "cells[" + cellText.toString().trim() + "] dest=" + dest.toShortString()
                + "=" + blockName(dest) + " below=" + blockName(dest.below()) + " reason=" + lastBlockedReason);
        if (stairBlockedDirs.size() == 4 && !stairDumped) { stairDumped = true; dumpStairBlocked(p); }
    }

    /** 3x3 chunk dump at a stair blocked in all four directions: pos, per-direction cells/reasons, block layers. */
    private void dumpStairBlocked(BlockPos p) {
        dbg("STAIR BLOCKED ALL DIRECTIONS pos=" + p.toShortString() + " prospect=" + prospectId + " prospectY=" + prospectY
                + " health=" + me.getHealth() + " scaffold=" + scaffoldItem());
        for (var e : stairBlockedDirs.entrySet()) dbg("STAIR BLOCKED " + e.getKey() + " " + e.getValue());
        for (int dy = 2; dy >= -5; dy--) {
            StringBuilder layer = new StringBuilder("STAIR DUMP y=" + (p.getY() + dy) + " (rows z-1..z+1, cols x-1..x+1):");
            for (int dz = -1; dz <= 1; dz++) {
                layer.append(" [");
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx > -1) layer.append(", ");
                    layer.append(blockName(p.offset(dx, dy, dz)));
                }
                layer.append(']');
            }
            dbg(layer.toString());
        }
        event("prospect", "stair", "blocked-all-directions", p, stairBlockedDirs.toString());
    }

    /** One step of a diagonal staircase: clear the two blocks ahead and the one below that, then step down into it. */
    private boolean stairDown(BlockPos p) {
        BlockPos a = p.relative(pdir);
        var cells = java.util.List.of(a.above(), a, a.below());
        Dig r = digCells(cells, a.below());
        if (r == Dig.DONE) { prospectAdvances++; torchIfDark(p); stairBlockedDirs.clear(); stairDumped = false; }
        else if (r == Dig.BLOCKED) { dbg("stair blocked at " + a.toShortString() + " heading " + pdir + ": " + lastBlockedReason); noteStairBlocked(p, pdir, cells, a.below()); pdir = pdir.getClockWise(); prospectBlocked++; }
        return true;
    }

    /** One step of a staircase up: clear headroom ahead, hop onto the block ahead. */
    private boolean stairUp(BlockPos p) {
        BlockPos a = p.relative(pdir);
        // p.above(2) is the room our own head needs to hop onto the step: without clearing
        // it the hop bounces under the ceiling forever, wedged at one spot rotating
        // directions (diamond gear run 50743225561, 0,-42,-146, onGround bouncing).
        // The escape staircase already clears it; prospecting stair-up did not.
        var cells = java.util.List.of(p.above(2), a.above(), a.above(2));
        Dig r = digCells(cells, a.above());
        if (r == Dig.DONE) { prospectAdvances++; torchIfDark(p); stairBlockedDirs.clear(); stairDumped = false; }
        else if (r == Dig.BLOCKED && digBlockedOverhead) {
            // Falling/fluid over our own head cell: rotating under the same
            // pocket changes nothing (segment 51368828185, relocate x105).
            // Tunnel sideways out from under it, as the escape staircase
            // does; only a blocked side tunnel turns the heading.
            Dig side = digCells(java.util.List.of(a, a.above()), a);
            if (side == Dig.DONE) { prospectAdvances++; torchIfDark(p); }
            else if (side == Dig.BLOCKED) { dbg("stair up blocked at " + a.toShortString() + " heading " + pdir + ": " + lastBlockedReason); noteStairBlocked(p, pdir, cells, a.above()); pdir = pdir.getClockWise(); prospectBlocked++; }
        }
        else if (r == Dig.BLOCKED) { dbg("stair up blocked at " + a.toShortString() + " heading " + pdir + ": " + lastBlockedReason); noteStairBlocked(p, pdir, cells, a.above()); pdir = pdir.getClockWise(); prospectBlocked++; }
        return true;
    }

    /** Spine of 3, then a 12-long branch each side with the walk back to the spine in between; repeat. */
    private boolean branch(BlockPos p) {
        if (prospectCursor == null) { prospectCursor = p; prospectCyc = 0; prospectK = 0; }
        boolean spine = prospectCyc == 0, left = prospectCyc == 1, right = prospectCyc == 3, back = prospectCyc == 2 || prospectCyc == 4;
        net.minecraft.core.Direction d = spine ? pdir : left ? pdir.getCounterClockWise() : pdir.getClockWise();
        int len = spine ? 3 : 12;
        if (back) {
            Vec3 c = Vec3.atBottomCenterOf(prospectCursor);
            if (me.position().distanceToSqr(c) < 2.5) { prospectCyc = (prospectCyc + 1) % 5; prospectK = 0; return true; }
            if (me.getNavigation().isDone() && !me.getNavigation().moveTo(c.x, c.y, c.z, 1.0)) me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 1.0);
            return true;
        }
        if (prospectK >= len) {
            if (spine) prospectCursor = p;
            prospectCyc = (prospectCyc + 1) % 5; prospectK = 0; dbg("branch segment done; next " + prospectCyc);
            return true;
        }
        BlockPos f = p.relative(d);
        Dig r = digCells(java.util.List.of(f, f.above()), f);
        if (r == Dig.DONE) {
            // Already-air cave cells are DONE instantly: must actually step in,
            // else segments complete in place (diamond run 51023795278).
            me.getMoveControl().setWantedPosition(f.getX() + 0.5, f.getY(), f.getZ() + 0.5, 1.2);
            if (me.blockPosition().equals(f)) { prospectK++; prospectAdvances++; torchIfDark(p); }
        }
        else if (r == Dig.BLOCKED) {
            dbg("tunnel blocked at " + f.toShortString() + " heading " + d + " (segment " + prospectCyc + ")");
            prospectBlocked++;
            if (spine) pdir = pdir.getClockWise(); else prospectK = len; // a branch just ends; the spine turns
        }
        return true;
    }

    // ---- getting back out: a shaft or tunnel we dug is a dead end for the pathfinder ---------------

    private boolean escaping;

    /** Ground level around us: the median of the eight neighbouring columns, so our own open shaft or one adjacent trunk doesn't fool it. */
    private int surfaceAround() {
        int[] h = new int[8];
        int i = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0)
            h[i++] = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, me.getBlockX() + dx, me.getBlockZ() + dz);
        Arrays.sort(h);
        return h[4];
    }

    /** At least this many blocks below the surrounding ground (an open shaft counts: the pathfinder can't climb out of it). */
    private boolean below(int depth) { return me.getBlockY() <= surfaceAround() - depth; }

    /**
     * The one surface/underground classification every caller uses (hunt,
     * gather, idle, watchdog, ascend). Surface = open sky overhead, an open
     * ground neighbour at about this height, not walled in a shaft well
     * below surrounding ground. Heightmap median alone is not surface and
     * enclosed alone is not underground: ascend declared "surface open sky"
     * while hunt re-entered "underground" escape from the same state
     * x18010/x29258 (pearls, run 51483212093).
     */
    private boolean surfaceHere() {
        BlockPos p = me.blockPosition();
        if (me.isInWater() || enclosedHere() || !level().canSeeSky(p.above())) return false;
        if (p.getY() >= surfaceAround() - 2) return true;
        for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos side = p.relative(d);
            int sideGround = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    side.getX(), side.getZ());
            if (open(side) && open(side.above()) && sideGround <= p.getY() + 2) return true;
        }
        return false;
    }

    /** After a wedged escape gave up here, don't immediately re-escape into the same wedge (iron run 50616179526 looped shield->escape->give-up for the whole cap). */
    private boolean escapeCoolingDown() {
        return me.tickCount < escapeCooldownUntil && escapeCooldownAt != null
                && me.blockPosition().distSqr(escapeCooldownAt) <= 64;
    }

    private int escapeBestY = Integer.MIN_VALUE, escapeProgressTick;
    private int escapeCooldownUntil;
    private BlockPos escapeCooldownAt;
    private boolean escapeStair; // pillaring gained no height: staircase out, and stay with it
    private int escapeRotations; // staircase directions tried at this height before giving up escaping
    private BlockPos escapeApproachTarget; // staircase wedged too: planned diagonal route up
    private int escapeApproachRetryAt;

    /** Head for the open sky the way a player would: pillar up on blocks if we have any, otherwise dig a staircase up. True while still below ground. */
    private boolean ascend() {
        BlockPos p = me.blockPosition();
        // In water the way out is swimming, not pillaring: a walled stream reads as "below
        // ground" (the banks are the neighbouring columns), and escaping up pre-empts every
        // goal — the swim scenario sat in the current digging a staircase instead of delivering.
        // Only swim out when the water is open to the sky; an underground aquifer is not an
        // exit, and stopping escape there looped wander/escape at y=-11 forever (nether
        // branch run 50701169575, event ring escape/ascend stop in water).
        if (me.isInWater() && level().canSeeSky(me.blockPosition().above())) { escaping = false; escapeStair = false; pillarBase = null; detour = null; event("escape", "ascend", "stop", null, "in water under sky: swimming out instead"); dbg("in water under sky: swimming out instead of escaping up"); return false; }
        int surface = surfaceAround();
        // Open sky and not enclosed is the escape goal met, whatever local heightmap
        // median says (inside a massif it reads the roof, so ground level outside
        // never counted as reached). But the bottom of an open shaft also sees sky
        // and is not enclosed overhead: walled in on every side well below the
        // surrounding ground is still underground (shaft arena run 51277802095,
        // ascend/mineStep looped x24, dirt never placed).
        if (surfaceHere()) { escaping = false; escapeStair = false; escapeRotations = 0; pillarBase = null; detour = null; scaffold.clear(); escapeBestY = Integer.MIN_VALUE; event("escape", "ascend", "surface", null, "open sky at " + p.toShortString()); return false; }
        if (p.getY() >= surface && enclosedHere()) {
            // At surface height but roofed in (canopy/riverbank overhang, bow run
            // 50947131134): ascend declared surface, hunt re-entered escape, loop
            // x200 at one spot. Dig the roof out overhead like a player would.
            BlockPos roof = p.above(2);
            if (!level().getBlockState(roof).isAir() && mayChange(roof)) { noteProgress(); mineCell(roof); return true; }
            if (!level().canSeeSky(p.above()) && wanderLocal()) return true;
        }
        if (p.getY() > escapeBestY + 1) { escapeBestY = p.getY(); escapeProgressTick = me.tickCount; escapeRotations = 0; } // bobbing +1 is not progress
        else if (me.tickCount - escapeProgressTick > 2400 && escapeRotations < 4) {
            // One staircase direction wedged (blocked headroom, lava, a cave drop): turn and dig
            // the next way up instead of giving up escaping and wandering underground, which
            // re-entered the same wedge from a few blocks away for the whole milestone cap
            // (iron run 50623611546: escape give-up -> log wander -> escape, mining frozen).
            escapeRotations++;
            pdir = pdir.getClockWise();
            escapeStair = true; escapeProgressTick = me.tickCount; pillarBase = null; detour = null;
            event("escape", "ascend", "rotate", null, "no height for 2400 ticks; staircase rotation "
                    + escapeRotations + "/4 heading " + pdir + " miningAt=" + miningAt);
            dbg("escape gained no height for 2400 ticks at " + p.toShortString() + ": rotating staircase " + pdir
                    + " (" + escapeRotations + "/4)");
        }
        else if (me.tickCount - escapeProgressTick > 2400) {
            // Escaping pre-empts every goal; an escape that gains no height for two minutes
            // must not freeze the order for its whole cap. Give up escaping and let the
            // work proceed from here (prospecting digs its own way out anyway).
            dbg("escape gained no height for 2400 ticks at " + p.toShortString() + ": giving up escaping, resuming work"
                    + " pillarBase=" + pillarBase + " miningAt=" + miningAt + " mining=" + mining
                    + " headroom=" + headroomBlocker() + " falling=" + fallingAbove(p.above(2))
                    + " scaffoldItem=" + scaffoldItem() + " station=" + station);
            event("escape", "ascend", "give-up", null, mining, mining,
                    "no height for 2400 ticks after " + escapeRotations + " rotations miningAt=" + miningAt
                            + " headroom=" + headroomBlocker());
            escaping = false; escapeStair = false; escapeRotations = 0; pillarBase = null; detour = null; escapeBestY = Integer.MIN_VALUE;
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
            event("escape", "ascend", "staircase", null, "pillaring gained no height for 300 ticks heading " + pdir);
            dbg("escape gained no height at y=" + p.getY() + ": digging a staircase " + pdir);
            escapeStair = true; escapeProgressTick = me.tickCount; pillarBase = null; detour = null;
        }
        // Escape movement is goto(surfaceCell) through unified navigation: the planner
        // costs pillar vs staircase vs tunnel vs swim in one plan. The hand staircase
        // remains only as fallback when no plan exists at all (bedrock/lava/protected),
        // proven per-arena before deletion (audit rows 16-17).
        BlockPos surfaceCell = escapeSurfaceCell(p, surface);
        if (surfaceCell != null && me.tickCount >= navPlanFailedUntil) {
            detour = null;
            travelNav(surfaceCell, true); // escape preempts any committed path
            if (approachNodes != null) { noteProgress(); return true; }
        }
        if (escapeStair) { escapeStairStep(p); return true; }
        detour = null;
        escapeStairStep(p);
        return true;
    }

    /** Nearest standable open-sky cell at surrounding ground level, within 20 columns. */
    private BlockPos escapeSurfaceCell(BlockPos p, int surface) {
        // Open shaft: the way out is up our own column to surrounding ground
        // level; the planner prices pillaring vs staircase in one plan. The
        // wide-median cell sent it tunnelling sideways through the dirt block,
        // wedging on the tunnel step (run 51281699069).
        if (level().canSeeSky(p.above()) && surface > p.getY() + 2) {
            BlockPos top = new BlockPos(p.getX(), surface, p.getZ());
            if (open(top) && open(top.above())) return top;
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
            double d = cell.distSqr(p);
            if (d < bestD) { bestD = d; best = cell; }
        }
        return best;
    }

    /**
     * One diagonal staircase step up. If the headroom cell over our own head has falling
     * blocks or fluid on top of it, digging it would drop them on us and turning does not
     * help (the cell is the same in every direction): tunnel sideways one cell first, so
     * the staircase resumes from beside the pocket, not under it.
     */
    private void escapeStairStep(BlockPos p) {
        BlockPos a = p.relative(pdir);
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
        if (!pocketOverhead && !lavaUnsafe(p.above(2)) && !solid(a) && level().getBlockState(a).canBeReplaced() && scaffoldItem() != null && mayChange(a)) { // headroom lava-blocked: side tunnel digs a, placing step there loops place-mine (lava arena 50994781586)
            event("escape", "escapeStairStep", "place-step", a, "no step block heading " + pdir);
            placeScaffold(a, scaffoldItem());
        }
        Dig r = digCells(java.util.List.of(p.above(2), a.above(), a.above(2)), a.above()); // p.above(2): room to hop up the step
        if (r != Dig.BLOCKED) return;
        if (digBlockedOverhead) {
            event("escape", "escapeStairStep", "tunnel-sideways", p.above(2), "falling/fluid over headroom heading " + pdir);
            dbg("escape: falling/fluid over headroom at " + p.above(2).toShortString() + ": tunnelling sideways " + pdir + " instead of digging straight up");
            Dig side = digCells(java.util.List.of(a, a.above()), a);
            event("escape", "escapeStairStep", "side-result", a, "side=" + side + " overhead=" + blockName(p.above(2))
                    + " aboveOverhead=" + blockName(p.above(3)) + " sideCell=" + blockName(a) + " sideHead=" + blockName(a.above())
                    + " miningAt=" + miningAt + " mining=" + mining);
            if (side == Dig.BLOCKED) pdir = pdir.getClockWise();
            else if (open(a) && open(a.above())) {
                // Consume DONE: step into the side cell so staircase resumes beside
                // pocket. DONE repeated x193 without moving (run 51001424250).
                me.getMoveControl().setWantedPosition(a.getX() + 0.5, a.getY(), a.getZ() + 0.5, 1.2);
                noteProgress();
            }
        } else pdir = pdir.getClockWise();
    }

    // ---- climbing: build a pillar under ourselves --------------------------------------

    private final Deque<BlockPos> scaffold = new ArrayDeque<>();
    private BlockPos detour, pillarBase, lastLog;
    private int pillarSince, tidyTicks;
    private int pillarFails, veinModUntil;
    private BlockPos veinModAt;

    // ---- keeping blocks to build with ----------------------------------------------------

    private static final int RESTOCK = 8;
    private int restockWant = RESTOCK;
    private boolean restocking;
    private int restockHad, restockDry;
    private BlockPos restockAt;
    private int restockBlockedUntil;

    int scaffoldCount() {
        int n = 0;
        Map<String, Integer> reserved = reservedItems();
        for (var e : inventory().entrySet())
            if (isScaffoldBlock(e.getKey()) && PrefsStore.PREFS.allowed(e.getKey()))
                n += Math.max(0, e.getValue() - reserved.getOrDefault(e.getKey(), 0));
        return n;
    }

    /** Short of blocks with something out of reach: dig a few from nearby, the way a player would. False when done or nothing is diggable. */
    private boolean restock() {
        if (scaffoldCount() >= restockWant) { restocking = false; restockAt = null; return false; }
        if (me.isInWater()) { // no ground to dig in a pool; platform/escape uses carried blocks (run 50955323856)
            planksFromLogs(); restocking = false; restockAt = null; restockBlockedUntil = me.tickCount + 600; return false;
        }
        if (restockAt != null && level().getBlockState(restockAt).isAir()) restockAt = null;
        if (restockAt == null && restockDry >= 6) { // digging, but nothing to show for it (a full inventory, a pack that changes drops)
            restockDry = 0; restocking = false; restockBlockedUntil = me.tickCount + 600;
            say("I can't collect any blocks to build with."); fail("I can't collect blocks to climb with");
            return false;
        }
        if (restockAt == null) {
            if (approachDrops()) return true;
            restockAt = findScaffoldBlock(); resetMining("restock", "new scaffold target");
            // no ground to dig here: planks out of the logs we're carrying come before cutting more, or giving up
            if (restockAt == null || level().getBlockState(restockAt).is(BlockTags.LOGS)) {
                planksFromLogs();
                if (scaffoldCount() >= restockWant || restockAt == null && scaffoldCount() > 0) { restocking = false; restockAt = null; restockBlockedUntil = me.tickCount + 200; return false; }
            }
            if (restockAt == null) {
                restocking = false; restockBlockedUntil = me.tickCount + 600;
                say("I need some blocks to climb up there."); fail("I need blocks to climb with");
                return false;
            }
        }
        Vec3 c = Vec3.atCenterOf(restockAt);
        if (me.getEyePosition().distanceToSqr(c) > REACH_SQ) {
            gotoWithinReach(restockAt);
            return true;
        }
        me.getNavigation().stop();
        int have = scaffoldCount();
        restockDry = have > restockHad ? 0 : restockDry;
        restockHad = have;
        if (mineCell(restockAt)) { restockAt = null; restockDry = scaffoldCount() > have ? 0 : restockDry + 1; }
        return true;
    }

    /** Nearest visible dirt, or stone too when a pickaxe will make it drop; never the block we're standing on. */
    private BlockPos findScaffoldBlock() {
        boolean pick = inventory().keySet().stream().anyMatch(id -> id.endsWith("_pickaxe"));
        BlockPos c = me.blockPosition(), best = null;
        double bestD = Double.MAX_VALUE;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -8; x <= 8; x++) for (int y = -2; y <= 1; y++) for (int z = -8; z <= 8; z++) {
            m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
            if (x == 0 && z == 0 && y < 0) continue;
            BlockState s = level().getBlockState(m);
            if (!(s.is(BlockTags.DIRT) || pick && s.is(BlockTags.BASE_STONE_OVERWORLD))) continue;
            if (skipUntil.containsKey(m) || unsafe(m) || nearWater(m) || !PrefsStore.PREFS.mayBreak(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString())) continue;
            double d = x * x + y * y + z * z;
            if (d < bestD && visible(m) && givesScaffold(s, m)) { bestD = d; best = m.immutable(); }
        }
        if (best != null) return best;
        // no ground worth digging: a log from a natural tree will do, as planks
        for (int x = -8; x <= 8; x++) for (int y = -1; y <= 2; y++) for (int z = -8; z <= 8; z++) {
            m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
            double d = x * x + y * y + z * z;
            if (d >= bestD || !level().getBlockState(m).is(BlockTags.LOGS) || skipUntil.containsKey(m)) continue;
            if (!PrefsStore.PREFS.mayBreak(BuiltInRegistries.BLOCK.getKey(level().getBlockState(m).getBlock()).toString()) || !visible(m) || grownTree(m.immutable()).isEmpty()) continue;
            bestD = d; best = m.immutable();
        }
        return best;
    }

    /** Turn spare logs (not ones being held for the owner) into planks to build with, as far as is wanted. */
    private void planksFromLogs() {
        for (var held : inventory().entrySet()) {
            String log = held.getKey();
            int spare = held.getValue() - kept.getOrDefault(log, 0);
            if (spare <= 0 || scaffoldCount() >= restockWant || !PrefsStore.PREFS.allowed(log)
                    || !new ItemStack(itemOf(log)).is(net.minecraft.tags.ItemTags.LOGS)) continue;
            for (String planks : SCAFFOLD_BLOCKS) {
                if (!planks.endsWith("_planks") || !PrefsStore.PREFS.allowed(planks)) continue;
                var recipe = KnowledgeLoader.KNOWLEDGE.recipesFor(planks).stream()
                        .filter(r -> r.inputs().size() == 1 && r.inputs().get(0).count() == 1 && r.inputs().get(0).alternatives().contains(log)).findFirst().orElse(null);
                if (recipe == null) continue;
                while (spare-- > 0 && scaffoldCount() < restockWant) { removeItems(log, 1); giveItem(planks, recipe.outputCount()); }
                break;
            }
        }
    }

    /** Whether digging it yields something to build with. The tags say what a block is like, not what it drops (moss, mud...). */
    private boolean givesScaffold(BlockState s, BlockPos p) {
        for (ItemStack drop : Block.getDrops(s, (net.minecraft.server.level.ServerLevel) level(), p, null, me, equipBestTool(s)))
            if (SCAFFOLD_BLOCKS.contains(idOf(drop)) && PrefsStore.PREFS.allowed(idOf(drop))) return true;
        return false;
    }

    /** The target is above anything we can walk to: go to its foot, then jump-and-place blocks beneath us until it's in reach. */
    boolean climbToward(BlockPos t) {
        if (t.getY() - me.getY() < 2.0) return false;
        // Eyeball it before starting up (up, plus any reach out sideways at the top) and fetch half as much again:
        // there's nothing to dig from the top of a pillar.
        int out = (int) Math.max(0, Math.hypot(t.getX() + 0.5 - me.getX(), t.getZ() + 0.5 - me.getZ()) - 4);
        int baseY = Math.max(me.getBlockY(), groundUnder(t));
        int need = Math.max(1, Math.min(48, t.getY() - baseY - 3 + out));
        if (!escaping && (scaffoldItem() == null || scaffold.isEmpty() && pillarBase == null && scaffoldCount() < need)) { // down a hole there's nowhere to go fetching
            if (me.tickCount < restockBlockedUntil) { restockWant = Math.max(RESTOCK, need); planksFromLogs(); } // no ground to dig, but logs may have come in since
            if (me.tickCount >= restockBlockedUntil) { restocking = true; restockWant = Math.min(64, Math.max(RESTOCK, (need * 3 + 1) / 2)); pillarBase = null; return true; }
            if (scaffoldItem() == null) return false;
        }
        double h = Math.hypot(me.getX() - (t.getX() + 0.5), me.getZ() - (t.getZ() + 0.5));
        if (h > 2.6) {
            if (me.getNavigation().isDone()) {
                if (!me.onGround() && !me.isInWater()) return true;
                BlockPos best = null; double bd = Double.MAX_VALUE;
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    int nx = t.getX() + dir.getStepX(), nz = t.getZ() + dir.getStepZ();
                    BlockPos g = new BlockPos(nx, groundUnder(new BlockPos(nx, t.getY(), nz)), nz);
                    double d = g.distSqr(me.blockPosition());
                    if (d < bd) { bd = d; best = g; }
                }
                if (best == null || !me.getNavigation().moveTo(best.getX() + 0.5, best.getY(), best.getZ() + 0.5, 1.0)) return false;
            }
            return true;
        }
        me.getNavigation().stop();
        if (pillarBase == null) {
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
            if (fallingAbove(me.blockPosition().above(2)) != null || headroomBlocker() != null) return false;
            // containing(y + 0.5): on farmland or a path we stand just inside the block below
            if (me.onGround()) { pillarBase = feet; pillarSince = me.tickCount; me.getJumpControl().jump(); }
        } else if (me.getY() >= pillarBase.getY() + 1.0 && level().getBlockState(pillarBase).canBeReplaced()) { // grass and snow give way
            if (!placeScaffold(pillarBase, scaffoldItem())) { pillarBase = null; return false; }
            pillarBase = null; pillarFails = 0;
        } else if (me.tickCount - pillarSince > 30) {
            pillarBase = null; // the jump went nowhere; try again, but not forever
            if (++pillarFails >= 3) { pillarFails = 0; return false; }
        }
        return true;
    }


    /** Whether a straight step toward {@code to} goes off a ledge. */
    private boolean dropAhead(Vec3 to) {
        Vec3 d = new Vec3(to.x - me.getX(), 0, to.z - me.getZ()).normalize();
        BlockPos below = BlockPos.containing(me.getX() + d.x, me.getY() - 0.5, me.getZ() + d.z);
        return me.onGround() && open(below) && open(below.below()) && open(below.below(2));
    }

    /** A solid block in the space a jump needs. The whole body counts: standing off-centre, a neighbouring ledge stops the jump. */
    private BlockPos headroomBlocker() {
        var box = me.getBoundingBox();
        for (BlockPos q : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.maxY, box.minZ), BlockPos.containing(box.maxX, box.maxY + 1.25, box.maxZ))) {
            BlockState s = level().getBlockState(q);
            if (!s.getCollisionShape(level(), q).isEmpty() && s.getDestroySpeed(level(), q) >= 0 && !unsafe(q)) return q.immutable();
        }
        return null;
    }

    private BlockPos scaffoldTarget;
    private double scaffoldBestDist;
    /** Scaffold placed by navigation while a teardown was running: transit
     *  infrastructure, abandoned in place, never a teardown target. Mining
     *  it made teardown and approach place/mine the same floor cell x7840
     *  (segment 51425012327: floor -40,68,-18 placed to reach stair top
     *  -39,68,-20 became new stack top and was mined next tick). */
    private final java.util.Set<BlockPos> transitScaffold = new java.util.HashSet<>();
    /** Scaffold that existed when the current teardown began; only these
     *  are reclaimed, so the target set strictly shrinks. Null = no
     *  teardown in progress. */
    private java.util.Set<BlockPos> teardownTargets;
    private int scaffoldProgressTick;
    private String scaffoldJob;
    private boolean tearingScaffold;

    boolean scaffoldStanding() { return !scaffold.isEmpty(); }

    /** Own placed scaffold: never a gather target (dragon run 51299150917 gather mined its own staircase). */
    boolean isScaffold(BlockPos p) { return scaffold.contains(p) || transitScaffold.contains(p); }

    int scaffoldSize() { return scaffold.size(); }


    /**
     * Place primitive: place one carried block item at a cell with a survivable
     * state. Callers state intent (cell, item, optional state spec); support,
     * orientation and multi-cell shape are derived here, never per caller.
     * A state that cannot survive tries orientation variants, then support
     * placed first from carried scaffold; failure names the reason. The placed
     * state is read back before the item is consumed.
     */
    boolean placeCell(BlockPos pos, String item, String stateSpec) {
        return placeCell(pos, item, stateSpec, true);
    }

    boolean placeCell(BlockPos pos, String item, String stateSpec, boolean allowSupport) {
        if (item == null || !mayChange(pos)) { fail("I'm not allowed to place at " + pos.toShortString()); return false; }
        var itemObj = BuiltInRegistries.ITEM.get(Compat.id(item));
        Block block = itemObj instanceof net.minecraft.world.item.BlockItem bi ? bi.getBlock()
                : BuiltInRegistries.BLOCK.get(Compat.id(item));
        if (block == net.minecraft.world.level.block.Blocks.AIR) {
            fail(item + " isn't a block I can place"); return false;
        }
        BlockState wanted = stateSpec == null || stateSpec.isEmpty()
                ? block.defaultBlockState() : withState(block.defaultBlockState(), stateSpec);
        BlockState state = survivableState(pos, wanted);
        if (state == null && allowSupport) {
            String support = scaffoldItem();
            BlockPos below = pos.below();
            if (support != null && !support.equals(item)
                    && level().getBlockState(below).canBeReplaced()
                    && !me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(below))
                    && placeCell(below, support, null, false)) {
                scaffold.push(below.immutable());
                scaffoldJob = jobKey;
                event("place", "placeCell", "support", below, support + " under " + item);
                state = survivableState(pos, wanted);
            }
        }
        if (state == null) {
            fail(item + " needs support I can't give it at " + pos.toShortString());
            return false;
        }
        // Multi-cell shapes derived from block class: bed head, door/plant upper half.
        BlockPos second = null;
        BlockState secondState = null;
        if (block instanceof net.minecraft.world.level.block.BedBlock) {
            // Head direction: the spec's facing if stated, else the first
            // direction whose head cell is free (shelter interior first).
            var facing = state.getValue(net.minecraft.world.level.block.BedBlock.FACING);
            if (stateSpec == null || !stateSpec.contains("facing=")) {
                for (var dir : new net.minecraft.core.Direction[] {
                        net.minecraft.core.Direction.SOUTH, net.minecraft.core.Direction.NORTH,
                        net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.WEST}) {
                    if (level().getBlockState(pos.relative(dir)).canBeReplaced()) { facing = dir; break; }
                }
                state = state.setValue(net.minecraft.world.level.block.BedBlock.FACING, facing);
            }
            second = pos.relative(facing);
            state = state.setValue(net.minecraft.world.level.block.BedBlock.PART,
                    net.minecraft.world.level.block.state.properties.BedPart.FOOT);
            secondState = state.setValue(net.minecraft.world.level.block.BedBlock.PART,
                    net.minecraft.world.level.block.state.properties.BedPart.HEAD);
        } else if (block instanceof net.minecraft.world.level.block.DoorBlock) {
            second = pos.above();
            state = state.setValue(net.minecraft.world.level.block.DoorBlock.HALF,
                    net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER);
            secondState = state.setValue(net.minecraft.world.level.block.DoorBlock.HALF,
                    net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
        } else if (block instanceof net.minecraft.world.level.block.DoublePlantBlock) {
            second = pos.above();
            state = state.setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF,
                    net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER);
            secondState = state.setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF,
                    net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
        }
        if (second != null && !level().getBlockState(second).canBeReplaced()) {
            fail(item + " needs the cell at " + second.toShortString() + " too");
            return false;
        }
        level().setBlock(pos, state, 3);
        if (second != null) level().setBlock(second, secondState, 3);
        if (level().getBlockState(pos).getBlock() != block) {
            fail(item + " wouldn't stay placed at " + pos.toShortString());
            return false;
        }
        removeItems(item, 1);
        event("place", "placeCell", "placed", pos, item + " " + level().getBlockState(pos));
        return true;
    }

    /** The wanted state if it survives here, else an orientation variant that does, else null. */
    private BlockState survivableState(BlockPos pos, BlockState wanted) {
        if (wanted.canSurvive(level(), pos)) return wanted;
        for (var prop : wanted.getProperties()) {
            if (!prop.getName().equals("facing") && !prop.getName().equals("horizontal_facing")
                    && !prop.getName().equals("axis")) continue;
            for (var value : prop.getPossibleValues()) {
                BlockState variant = setPropValue(wanted, prop, value);
                if (variant.canSurvive(level(), pos)) return variant;
            }
        }
        return null;
    }

    private static <T extends Comparable<T>> BlockState setPropValue(
            BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop, Object value) {
        return st.setValue(prop, prop.getValueClass().cast(value));
    }

    boolean placeScaffold(BlockPos pos, String id) {
        if (id == null || !mayChange(pos)) return false;
        // Never place into our own body: a pillar step placed at the head cell suffocated
        // the companion (inWall deaths, diamond run 50709466018).
        if (me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(pos))) return false;
        if (!placeCell(pos, id, null, false)) return false;
        dbg("scaffold: placed " + id + " at " + pos.toShortString());
        scaffold.push(pos.immutable());
        scaffoldJob = jobKey;
        return true;
    }

    /** Take the pillar back down (top first, so we step down one block at a time) and recover the blocks. */
    Status tearDownScaffold() {
        // Stale snapshot (scaffold cleared by escape/teleport since): start fresh.
        if (teardownTargets != null && scaffold.stream().noneMatch(teardownTargets::contains)) teardownTargets = null;
        if (teardownTargets == null) teardownTargets = new java.util.HashSet<>(scaffold);
        while (!scaffold.isEmpty()) {
            BlockPos top = scaffold.peek();
            if (!teardownTargets.contains(top)) {
                // Placed by navigation during this teardown (approach floor
                // to reach the stair top): transit infrastructure. Set it
                // aside abandoned; mining it reverted the top and approach
                // re-placed it, x7840 (segment 51425012327).
                scaffold.pop(); transitScaffold.add(top); continue;
            }
            if (skipBlocked(top)) {
                // Approach to this scaffold wedged and was skipped: abandon
                // it like other unreachable scaffold instead of re-approaching
                // unchanged after every skip (x52, segment 51425012327).
                dbg("scaffold: abandoning skip-blocked " + top.toShortString() + ", teardown moves on");
                scaffold.pop(); teardownTargets.remove(top); scaffoldTarget = null; continue;
            }
            if (!isScaffoldBlock(BuiltInRegistries.BLOCK.getKey(level().getBlockState(top).getBlock()).toString())) { scaffold.pop(); teardownTargets.remove(top); continue; }
            // Never mine the support directly under the body: teardown after exact
            // arrival dropped the companion one cell short of the reached target.
            if (top.equals(me.blockPosition().below())) { scaffold.pop(); transitScaffold.add(top); teardownTargets.remove(top); continue; }
            if (top.distSqr(me.blockPosition()) > 24 * 24) { scaffold.clear(); teardownTargets = null; scaffoldTarget = null; return Status.SUCCESS; }
            // Already descended / fell off: scaffold far above a grounded body is
            // abandoned, never reclimbed to recover. Reclimb goto placements reset
            // the unreachable-pop timer below and looped place/mine at ground
            // level, blocking the goal for >6000 ticks (dragon run 51297137492:
            // stage3 teardown of cage-height scaffold from y64, mining air x1512).
            if (me.onGround() && top.getY() > me.getY() + 4
                    && !scaffold.contains(BlockPos.containing(me.getX(), me.getY() - 0.5, me.getZ()))) {
                dbg("scaffold: abandoning " + top.toShortString() + " above grounded body, teardown does not block goal");
                scaffold.pop(); teardownTargets.remove(top); scaffoldTarget = null; continue;
            }
            Vec3 c = Vec3.atCenterOf(top);
            double dist = me.getEyePosition().distanceToSqr(c);
            if (dist > REACH_SQ) {
                if (!top.equals(scaffoldTarget) || dist < scaffoldBestDist - 0.25) {
                    scaffoldTarget = top; scaffoldBestDist = dist; scaffoldProgressTick = me.tickCount;
                } else if (me.tickCount - scaffoldProgressTick > 60) {
                    scaffold.pop(); teardownTargets.remove(top); scaffoldTarget = null; continue; // out of reach (e.g. fell off the pillar)
                }
                gotoWithinReach(top);
                return Status.RUNNING;
            }
            scaffoldTarget = null;
            me.getNavigation().stop();
            // Never dig the end of a bridge from on top of it: step back first.
            if (top.equals(BlockPos.containing(me.getX(), me.getY() - 0.5, me.getZ())) && open(top.below()) && open(top.below(2)) && open(top.below(3))) {
                boolean stepped = false;
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    BlockPos back = top.relative(dir);
                    // Same-level landing, or step up onto a solid block beside
                    // the scaffold (the platform the bridge started from).
                    if (!open(back) && open(back.above()) && open(back.above(2))) {
                        me.getMoveControl().setWantedPosition(back.getX() + 0.5, back.getY() + 1, back.getZ() + 0.5, 0.6);
                    } else if (!open(back.above()) && open(back.above(2)) && open(back.above(3))) {
                        if (me.onGround()) me.getJumpControl().jump();
                        me.getMoveControl().setWantedPosition(back.getX() + 0.5, back.getY() + 2, back.getZ() + 0.5, 1.0);
                    } else continue;
                    stepped = true;
                    break;
                }
                if (stepped) return Status.RUNNING;
                // No safe step-back: leave the block under our feet. Mining it
                // drops the body off the bridge it just built (bridge-to-log
                // run 51293384750, log in hand at t=192, fell to y=-56).
                scaffold.pop(); teardownTargets.remove(top);
                continue;
            }
            if (mineCell(top)) { scaffold.pop(); teardownTargets.remove(top); }
            return Status.RUNNING;
        }
        scaffoldTarget = null;
        teardownTargets = null;
        return Status.SUCCESS;
    }

    /**
     * Tidying is over, however it ended: the gather job that led here is ended with it, so
     * Follow does not inherit a stale job key, target, or problem (seed 2026: stranded in
     * the canopy at y=104 still reporting the finished logs job). The scaffold is never
     * just forgotten here — callers tear it down first, which is also the way back down.
     */
    private Status finishTidy() {
        endJob();
        scaffoldJob = null;
        clearProblem();
        tidyTicks = 0;
        return Status.SUCCESS;
    }

    /** After the item count is met: finish the tree we were in, then take down any scaffolding. */
    @Override
    public Status tidyUp() {
        if (escaping && ascend()) { pendingAbort = false; markWork(); return Status.RUNNING; } // the pillar is the way out, not tidying
        if (stuckAbort()) {
            // stuckAbort already ended the job (tree included); what remains is getting
            // down: tear the scaffold down over the next ticks instead of forgetting it
            // and stranding the companion on top of it.
            if (!scaffold.isEmpty()) return Status.RUNNING;
            return finishTidy();
        }
        if (veinModAt != null) {
            absorbFresh(new net.minecraft.world.phys.AABB(veinModAt).inflate(8.0));
            if (me.tickCount < veinModUntil) return Status.RUNNING;
            if (nextOfVein() == null) dbg("nothing left of the vein at " + veinModAt.toShortString() + " after the vein mod");
            veinModAt = null;
        }
        if (tidyTicks++ > 20 * 90) {
            // Give up on the tree/vein, not on getting down: the scaffold teardown is the
            // descent from the canopy, and it bounds itself (unreachable blocks are popped).
            tree.clear(); veinAnchor = null;
            if (!scaffold.isEmpty() && tearDownScaffold() == Status.RUNNING) return Status.RUNNING;
            return finishTidy();
        }
        if (!tree.isEmpty() && finishTree() == Status.RUNNING) return Status.RUNNING;
        if (treeFoot != null && replantTree()) return Status.RUNNING;
        if (veinAnchor != null) {
            BlockPos next = nextOfVein();
            if (next != null) {
                if (!next.equals(target)) { target = next; detour = null; resetMining("vein", "next vein block"); bestDist = Double.MAX_VALUE; noProgress = 0; }
                if (mineStep(new Source(Source.Kind.BLOCK, BuiltInRegistries.BLOCK.getKey(veinBlock).toString(), 1, 1, null)) == Status.FAILED) veinAnchor = null;
                return Status.RUNNING;
            }
            veinAnchor = null;
        }
        if (!scaffold.isEmpty() && tearDownScaffold() == Status.RUNNING) return Status.RUNNING;
        return finishTidy();
    }

    // ---- trees: found whole, cut at the foot ------------------------------------------------

    private static final int MAX_TREE = 256;
    /** Logs still standing of the tree being felled. It isn't done until this is empty. */
    private final Set<BlockPos> tree = new LinkedHashSet<>();
    private BlockPos chopping;
    private BlockPos treeFoot;
    private String treeSpecies;
    private BlockPos replantAt;
    private String replantLog;
    private int plantedTick = -1;
    private int treeWaitStartTick = -1, treeWaitCooldownUntil = -1;
    private int treeRetries;
    private boolean treeModIdle;

    @Override
    public boolean unfinished() { return escaping || !tree.isEmpty() || !scaffold.isEmpty(); }

    /**
     * Every log of the grown tree this one belongs to. Empty for anything built: a tree has leaves of its own (not ones someone
     * placed) and no planks, doors or glass against it.
     */
    private Set<BlockPos> grownTree(BlockPos from) {
        Block kind = level().getBlockState(from).getBlock();
        Set<BlockPos> logs = new LinkedHashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        logs.add(from.immutable()); queue.add(from.immutable());
        boolean leaves = false;
        while (!queue.isEmpty()) {
            BlockPos p = queue.poll();
            for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                BlockState s = level().getBlockState(p.relative(d));
                if (s.is(BlockTags.PLANKS) || s.is(BlockTags.DOORS) || BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath().contains("glass")) return Set.of();
                if (s.is(BlockTags.WART_BLOCKS) || s.is(BlockTags.LEAVES) && (!s.hasProperty(net.minecraft.world.level.block.LeavesBlock.PERSISTENT)
                        || !s.getValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT))) leaves = true;
            }
            for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++) {
                BlockPos q = p.offset(x, y, z);
                if (logs.size() < MAX_TREE && Math.abs(q.getX() - from.getX()) <= 8 && Math.abs(q.getZ() - from.getZ()) <= 8
                        && Math.abs(q.getY() - from.getY()) <= 40 && level().getBlockState(q).is(kind) && logs.add(q)) queue.add(q);
            }
        }
        return leaves ? logs : Set.of();
    }

    /** Aiming at any log of a tree means starting at its foot. */
    private void aimAtTrunk() {
        if (target == null || !level().getBlockState(target).is(BlockTags.LOGS)) return;
        if (!tree.contains(target)) {
            Set<BlockPos> found = grownTree(target);
            if (found.isEmpty()) return;
            tree.clear(); tree.addAll(found); treeRetries = 0; treeModIdle = false;
            BlockPos foot0 = footOfTree();
            if (foot0 != null) { replantAt = foot0; replantLog = BuiltInRegistries.BLOCK.getKey(level().getBlockState(foot0).getBlock()).toString(); plantedTick = -1; }
        }
        BlockPos foot = footOfTree();
        if (foot != null) {
            target = foot;
            if (treeFoot == null || foot.getY() <= treeFoot.getY()) {
                treeFoot = foot;
                treeSpecies = BuiltInRegistries.BLOCK.getKey(level().getBlockState(foot).getBlock()).getPath()
                        .replace("_log", "").replace("_stem", "").replace("stripped_", "");
            }
        }
    }

    /**
     * Default after felling: put a sapling back where the tree stood (same species if
     * carried or dropped by the leaves, else any sapling), so the forest regrows.
     */
    private boolean replantTree() {
        BlockPos foot = treeFoot;
        treeFoot = null;
        if (foot == null || !level().getBlockState(foot).isAir()) return false;
        var ground = level().getBlockState(foot.below());
        if (!ground.is(BlockTags.DIRT)) return false;
        absorbFresh(new net.minecraft.world.phys.AABB(foot).inflate(4.0));
        int slot = me.inventory.find(st -> idOf(st).contains(treeSpecies == null ? "" : treeSpecies)
                && (idOf(st).endsWith("_sapling") || idOf(st).endsWith("_propagule")));
        if (slot < 0) slot = me.inventory.find(st -> idOf(st).endsWith("_sapling") || idOf(st).endsWith("_propagule"));
        if (slot < 0) return false;
        var sapling = me.inventory.getItem(slot).getItem();
        Block block = Block.byItem(sapling);
        if (block == net.minecraft.world.level.block.Blocks.AIR) return false;
        me.inventory.getItem(slot).shrink(1);
        level().setBlock(foot, block.defaultBlockState(), 3);
        registerPoi(dev.playertwo.core.work.Pois.Kind.FARM, "trees", foot, 32, idOf(new ItemStack(sapling)));
        event("farm", "replantTree", "plant", foot, idOf(new ItemStack(sapling)));
        dbg("replanted " + idOf(new ItemStack(sapling)) + " at " + foot.toShortString());
        return false; // planted in one tick; tidying continues
    }

    private BlockPos footOfTree() {
        BlockPos best = null, here = me.blockPosition();
        for (BlockPos p : tree) {
            if (skipUntil.containsKey(p) || !level().getBlockState(p).is(BlockTags.LOGS) && !p.equals(chopping)) continue;
            if (best == null || p.getY() < best.getY() || p.getY() == best.getY() && p.distSqr(here) < best.distSqr(here)) best = p;
        }
        return best;
    }

    private boolean treeModActs(ItemStack tool) {
        if (treeModIdle) return false;
        if (Platform.modLoaded("treechop")) return true;
        return tool.getItem() instanceof net.minecraft.world.item.AxeItem && (Platform.modLoaded("fallingtree") || Platform.modLoaded("treeharvester"));
    }

    private net.minecraft.world.phys.AABB treeBox() {
        net.minecraft.world.phys.AABB box = null;
        for (BlockPos p : tree) box = box == null ? new net.minecraft.world.phys.AABB(p) : box.minmax(new net.minecraft.world.phys.AABB(p));
        return box;
    }

    /** The foot has just been cut: bring down the rest, unless a tree mod already has. */
    private void fell(ServerPlayer fake, BlockPos cut, boolean byMod) {
        int before = tree.size();
        tree.remove(cut);
        tree.removeIf(p -> !level().getBlockState(p).is(BlockTags.LOGS));
        if (byMod) {
            // Installed but did nothing (switched off, tree too big for it...): do it ourselves from here on.
            if (before > 1 && tree.size() == before - 1) treeModIdle = true;
            return;
        }
        for (BlockPos p : List.copyOf(tree)) {
            BlockState s = level().getBlockState(p);
            if (!PrefsStore.PREFS.mayBreak(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString())) { tree.remove(p); continue; }
            fake.setItemInHand(InteractionHand.MAIN_HAND, equipBestTool(s));
            fake.gameMode.destroyBlock(p);
            cleanEmpty();
            if (level().getBlockState(p).isAir()) tree.remove(p);
        }
    }

    /** Whatever is left of the tree, log by log. RUNNING until it is all down or truly out of reach. */
    private Status finishTree() {
        tree.removeIf(p -> !level().getBlockState(p).is(BlockTags.LOGS) && !p.equals(chopping));
        if (tree.isEmpty()) { tryReplant(); return Status.SUCCESS; }
        BlockPos next = footOfTree();
        if (next == null) {
            if (treeRetries < 1 && !scaffold.isEmpty()) return tearDownScaffold(); // try again from the ground, from another side
            if (treeRetries++ < 1) { tree.forEach(skipUntil::remove); return Status.RUNNING; }
            say("I couldn't reach the rest of that tree."); tree.clear();
            return Status.SUCCESS;
        }
        if (next.distSqr(me.blockPosition()) > 48 * 48) { tree.clear(); return Status.SUCCESS; } // led far away since
        if (!next.equals(target)) { target = next; detour = null; resetMining("vein", "next vein block"); bestDist = Double.MAX_VALUE; noProgress = 0; }
        String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(next).getBlock()).toString();
        if (mineStep(new Source(Source.Kind.BLOCK, id, 1, 1, null)) == Status.FAILED) tree.clear();
        return Status.RUNNING;
    }

    /**
     * A felled tree is a renewable supply, not a one-off: collect the saplings its leaves
     * drop and replant at the foot, the way a player does. Returns true while a planted
     * sapling is growing there. Leaves decay after the logs go, so this is retried on
     * later log gathers, not only at fell time.
     */
    private boolean tryReplant() {
        if (replantAt == null || replantLog == null) return false;
        String wood = replantLog.replace("_log", "").replace("_wood", "").replace("_stem", "");
        for (String id : List.of(wood + "_sapling", wood + "_propagule")) {
            var block = BuiltInRegistries.BLOCK.get(Compat.id(id));
            if (!block.defaultBlockState().isAir() && level().getBlockState(replantAt).is(block)) return true; // already planted, growing
        }
        if (!level().getBlockState(replantAt).isAir()) return false;
        // Break the remaining canopy ourselves: its leaves drop the saplings, and waiting
        // for decay loses them to despawn at high tick rates.
        for (BlockPos q : BlockPos.betweenClosed(replantAt.offset(-3, 1, -3), replantAt.offset(3, 9, 3))) {
            if (level().getBlockState(q).is(BlockTags.LEAVES) && mayChange(q)) {
                fakePlayer().gameMode.destroyBlock(q);
                absorbFresh(new net.minecraft.world.phys.AABB(q).inflate(3.0));
            }
        }
        // Saplings the decaying leaves dropped near the foot, however old.
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(replantAt).inflate(6.0, 4.0, 6.0),
                e -> e.isAlive() && (idOf(e.getItem()).endsWith("_sapling") || idOf(e.getItem()).endsWith("_propagule")))) {
            ItemStack rest = me.inventory.stow(ie.getItem().copy());
            if (rest.isEmpty()) ie.discard(); else ie.setItem(rest);
        }
        // Plant every sapling the canopy dropped, spaced around the foot: whichever grows
        // first is the next tree, and the rest are the stand after it.
        boolean planted = false;
        for (String id : List.of(wood + "_sapling", wood + "_propagule")) {
            var item = BuiltInRegistries.ITEM.get(Compat.id(id));
            if (!(item instanceof net.minecraft.world.item.BlockItem bi)) continue;
            BlockState sapling = bi.getBlock().defaultBlockState();
            for (BlockPos at : List.of(replantAt, replantAt.offset(2, 0, 0), replantAt.offset(-2, 0, 0),
                    replantAt.offset(0, 0, 2), replantAt.offset(0, 0, -2), replantAt.offset(2, 0, 2))) {
                if (count(id) == 0) break;
                if (!level().getBlockState(at).isAir() || !sapling.canSurvive(level(), at) || !mayChange(at)) continue;
                level().setBlock(at, sapling, 3);
                removeItems(id, 1);
                planted = true;
                dbg("replanted " + id + " at " + at.toShortString());
            }
        }
        if (planted && plantedTick < 0) plantedTick = me.tickCount;
        return planted;
    }

    /** No log in sight, but our replanted sapling is growing: wait for it, bounded, instead of wandering off. */
    private boolean waitingForTree(Block wantedLog) {
        // Only wait for a tree that can satisfy this job: waiting on a replanted
        // birch for an oak_log gather stood in place 14249 ticks in a birch forest
        // while the shelter cap burned (build run 51176672608). A different
        // species means search/fail/replan to the species that is actually here.
        if (replantLog == null) return false;
        Block replantBlock = BuiltInRegistries.BLOCK.get(Compat.id(replantLog));
        if (!replantBlock.equals(wantedLog) && !wanted.contains(replantBlock)) return false;
        // Waiting is one search option, not a substitute for searching: a player
        // chops another tree while the sapling grows. Cap continuous waiting,
        // then wander search resumes; growth also stalls at dusk/in shade, so an
        // unbounded wait burned 13567 ticks of base kit (build 51177696889).
        if (me.tickCount < treeWaitCooldownUntil) return false;
        if (treeWaitStartTick < 0) treeWaitStartTick = me.tickCount;
        if (me.tickCount - treeWaitStartTick > 2400) {
            treeWaitStartTick = -1;
            treeWaitCooldownUntil = me.tickCount + 4800;
            dbg("sapling at " + replantAt.toShortString() + " not grown yet: searching other trees meanwhile");
            return false;
        }
        if (!tryReplant()) { treeWaitStartTick = -1; return false; }
        patient(); pendingAbort = false; // standing by a growing tree is the work
        if (plantedTick < 0) plantedTick = me.tickCount;
        // Clear the old canopy over the sapling: shade stops growth, and its leaves drop more saplings.
        for (int y = 1; y <= 8; y++) {
            BlockPos above = replantAt.above(y);
            if (level().getBlockState(above).is(BlockTags.LEAVES) && mayChange(above)) {
                fakePlayer().gameMode.destroyBlock(above);
                absorbFresh(new net.minecraft.world.phys.AABB(above).inflate(3.0));
            }
        }
        if (me.tickCount - plantedTick > 20 * 1800) {
            dbg("replanted sapling at " + replantAt.toShortString() + " still not grown: state=" + level().getBlockState(replantAt)
                    + " light=" + level().getMaxLocalRawBrightness(replantAt) + " below=" + level().getBlockState(replantAt.below())
                    + " gameTime=" + level().getGameTime() + " waitedTicks=" + (me.tickCount - plantedTick));
            replantAt = null; plantedTick = -1; return false;
        }
        return true;
    }

    /** The nearest block of the same ore touching the vein we're on that we haven't given up on. */
    private BlockPos nextOfVein() {
        BlockPos best = null; double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(veinAnchor.offset(-2, -2, -2), veinAnchor.offset(2, 2, 2))) {
            if (!level().getBlockState(q).is(veinBlock) || skipUntil.containsKey(q) || !exposed(q) || unsafe(q)) continue;
            double d = q.distSqr(me.blockPosition());
            if (d < bd) { bd = d; best = q.immutable(); }
        }
        return best;
    }

    BlockPos findBlock(Block block) { return findBlock(Set.of(block), false); }
    BlockPos findBlock(Set<Block> blocks) { return findBlock(blocks, false); }

    /**
     * A station block to work at: close counts even occluded, as in nearbyStations — a
     * just-built machine's own drive hides its station from where the builder stands
     * (crushing wheels behind their gearboxes), and walkTo sorts out the approach.
     */
    BlockPos findStation(Block block) {
        BlockPos seenAt = findBlock(Set.of(block), false);
        // A station whose approach already wedged/skipped (segment
        // 51380627413: scaffold place/mine loop x3610 to base-kit cap) is
        // not re-picked while state is unchanged; placing a carried station
        // beside us is the ordinary alternative.
        if (seenAt != null && skipBlocked(seenAt)
                && me.getEyePosition().distanceToSqr(Vec3.atCenterOf(seenAt)) > REACH_SQ) seenAt = null;
        if (seenAt != null) {
            registerPoi(dev.playertwo.core.work.Pois.Kind.STATION,
                    BuiltInRegistries.BLOCK.getKey(block).toString(), seenAt, 8, "");
            return seenAt;
        }
        // Not in sight: a remembered station POI is memory, not x-ray. Verify
        // the block still stands there before trusting it.
        var poi = WorldData.get(level().getServer()).pois(me.ownerId()).named(
                dev.playertwo.core.work.Pois.Kind.STATION, BuiltInRegistries.BLOCK.getKey(block).toString());
        if (poi.isPresent() && poi.get().at().dim().equals(dimensionId())) {
            BlockPos at = WorldData.pos(poi.get().at());
            if (level().hasChunkAt(at) && level().getBlockState(at).is(block) && !skipBlocked(at)) return at;
        }
        return null;
    }

    /**
     * The best visible block of any of these. Ordinary things: nearest, low first. Trees: finish the one we're in. Ores: finish
     * the vein. Dirt, sand and stone: grow one tidy cut, two high from our feet, away from water.
     */
    BlockPos findBlock(Set<Block> blocks, boolean closeCounts) {
        BlockPos c = me.blockPosition(), best = null;
        double bestD = Double.MAX_VALUE;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -SCAN_RADIUS; x <= SCAN_RADIUS; x++) for (int y = -SCAN_RADIUS / 2; y <= SCAN_RADIUS; y++) for (int z = -SCAN_RADIUS; z <= SCAN_RADIUS; z++) { // upward scan: visible target on slope/pillar 11-16 above start (nav seeds 2,3,6)
            m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
            BlockState s = level().getBlockState(m);
            if (!blocks.contains(s.getBlock()) || skipUntil.containsKey(m) || within != null && !within.test(m)) continue;
            if (KnowledgeLoader.grows(s.getBlock()) && !KnowledgeLoader.ripe(s)) continue; // leave it to grow
            boolean logs = s.is(BlockTags.LOGS), wet = !s.getFluidState().isEmpty(), bulk = isBulk(s);
            if (!wet && !logs && !s.hasBlockEntity() && unsafe(m)) continue; // under or beside water/lava: a player digs somewhere drier (a machine is used, not dug)
            double d;
            if (bulk) {
                if (x == 0 && z == 0 && y < 0) continue; // never the block we're standing on
                d = x * x + y * y + z * z + (y == 0 || y == 1 ? 0 : y == -1 ? 8 : 60);
                if (lastBulk != null) d += 3 * m.distSqr(lastBulk); // carry on from where we left off
            } else {
                d = x * x + z * z + y * y + Math.max(0, y) * 4.0; // prefer low blocks (trunk bases) and nearby ones
                if (logs && lastLog != null && m.distSqr(lastLog) < 49) d *= 0.05;
                if (lastOre != null && isOre(s) && m.distSqr(lastOre) < 10) d *= 0.05;
            }
            if (d < bestD && (visible(m) || closeCounts && m.distSqr(c) <= SCAN_RADIUS * SCAN_RADIUS) && !(bulk && nearWater(m))) { bestD = d; best = m.immutable(); }
        }
        return best;
    }

    // ---- flattening ---------------------------------------------------------------------

    private BlockPos flattenAt, flattenTarget;
    private int flattenSkipped;
    private static final int FLATTEN_HEIGHT = 32;

    void flattenAt(BlockPos mark) { flattenAt = mark; flattenTarget = null; flattenSkipped = 0; bestDist = Double.MAX_VALUE; }

    @Override
    public Status flatten() {
        if (stuckAbort() && flattenTarget != null) { skipUntil.put(flattenTarget, me.tickCount + 1200); flattenTarget = null; flattenSkipped++; }
        if (flattenAt == null) { // asked in chat without marking a block: the level the owner stands on
            ServerPlayer owner = me.ownerPlayer();
            flattenAt((owner != null ? owner.blockPosition() : me.blockPosition()).below());
        }
        if (restocking && restock()) return Status.RUNNING;
        if (detour != null && level().getBlockState(detour).isAir()) detour = null;
        if (flattenTarget != null && !removable(flattenTarget)) { flattenTarget = null; detour = null; resetMining("flatten", "target not removable"); }
        if (flattenTarget == null) {
            skipUntil.values().removeIf(t -> t < me.tickCount);
            flattenTarget = nextToFlatten();
            resetMining("flatten", "new flatten target"); bestDist = Double.MAX_VALUE; noProgress = 0;
            if (flattenTarget == null) {
                if (!scaffold.isEmpty()) return tearDownScaffold();
                flattenAt = null;
                return flattenSkipped == 0 ? Status.SUCCESS : Status.FAILED;
            }
        }
        BlockPos work = detour != null ? detour : flattenTarget;
        Vec3 c = Vec3.atCenterOf(work);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        double dist = me.getEyePosition().distanceToSqr(c);
        if (dist > REACH_SQ) {
            if (dist < bestDist - 0.25) { bestDist = dist; noProgress = 0; }
            else if (++noProgress > 80) { skipUntil.put(flattenTarget, me.tickCount + 1200); flattenTarget = null; flattenSkipped++; return Status.RUNNING; }
            gotoWithinReach(work); // pillar/stair/walk costed in one plan; no climbToward special case
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        if (mineCell(work)) { if (detour != null) detour = null; else flattenTarget = null; }
        return Status.RUNNING;
    }

    /** Solid or plant, and ours to break: not containers or machines, nothing protected, nothing holding back a fluid. */
    private boolean removable(BlockPos p) {
        BlockState s = level().getBlockState(p);
        return !s.isAir() && s.getFluidState().isEmpty() && s.getDestroySpeed(level(), p) >= 0 && level().getBlockEntity(p) == null
                && PrefsStore.PREFS.mayBreak(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString()) && !unsafe(p);
    }

    /** Highest layer first, nearest within it, so nothing is left hanging and we're never buried. */
    private BlockPos nextToFlatten() {
        int r = SettingsStore.SETTINGS.flattenRadius;
        for (int y = flattenAt.getY() + FLATTEN_HEIGHT; y > flattenAt.getY(); y--) {
            BlockPos best = null; double bd = Double.MAX_VALUE;
            for (int x = -r; x <= r; x++) for (int z = -r; z <= r; z++) {
                BlockPos p = new BlockPos(flattenAt.getX() + x, y, flattenAt.getZ() + z);
                if (skipUntil.containsKey(p) || !removable(p)) continue;
                double d = p.distSqr(me.blockPosition());
                if (d < bd) { bd = d; best = p; }
            }
            if (best != null) return best;
        }
        return null;
    }


    // ---- building -----------------------------------------------------------------------

    private BlockPos buildAnchor, buildTarget;
    private final java.util.Set<BlockPos> badShelterAnchors = new java.util.HashSet<>();
    private String buildAnchorKey;
    private boolean buildUnderground, buildDeposited;
    private BlockPos buildPrepTarget;
    private int buildIdleTicks, buildExitTicks, buildNoPlaceTicks, buildTargetTicks, buildPrepIdleTicks, buildDepositTicks;
    private double buildPrepBestDist = Double.MAX_VALUE;
    private int buildFormAttempts;
    /** Build site whose formed pattern already logged verified, so the line prints once. */
    private String formVerifiedFor;
    private int buildSidesteps;
    private double buildBestDist = Double.MAX_VALUE;
    /** Cells whose approach wedged recently; another cell is tried first, this one again later. */
    private final Map<BlockPos, Integer> buildSkipUntil = new HashMap<>();
    /** Last remaining count seen while the site was loaded; gathering may take it out of loaded chunks. */
    private Map<String, Integer> buildRemainingCache = Map.of();

    /**
     * Identity of a build site: name and cell positions, not materials (a material swap
     * keeps the site). The shelter's optional exact cells (chest, bed) are excluded: when
     * one is skipped as ungettable the placement list shrinks, and keying on it re-anchored
     * the shelter wherever gathering had wandered to (280,64,-98 underground, run 50613754799).
     */
    private static String buildKey(Goal.Build b) {
        StringBuilder k = new StringBuilder(b.name());
        for (Goal.Placement pl : b.placements()) {
            if (b.name().equals("shelter") && pl.exact()) continue;
            k.append('|').append(pl.x()).append(',').append(pl.y()).append(',').append(pl.z()).append(pl.exact() ? "!" : "").append(pl.state());
        }
        if (b.finish() != null) k.append("|form:").append(b.finish().formed());
        return k.toString();
    }

    /** Exact cells of this layout that something else already occupies at an anchor. */
    private int blockedCells(Goal.Build build, BlockPos anchor) {
        int blocked = 0;
        for (Goal.Placement pl : build.placements()) {
            if (!pl.exact()) continue;
            BlockPos cell = anchor.offset(pl.x(), pl.y(), pl.z());
            if (!level().hasChunkAt(cell)) continue;
            BlockState st = level().getBlockState(cell);
            if (!st.isAir() && !st.canBeReplaced()
                    && !BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString().equals(pl.item())) blocked++;
        }
        return blocked;
    }

    @Override
    public void beginBuild(Goal.Build build) {
        buildAnchor = me.blockPosition();
        var construction = WorldData.get(level().getServer()).pois(me.ownerId())
                .named(dev.playertwo.core.work.Pois.Kind.CONSTRUCTION, build.name());
        if (construction.isPresent() && construction.get().assigned()
                && construction.get().at().dim().equals(dimensionId()))
            buildAnchor = WorldData.pos(construction.get().at());
        buildUnderground = false;
        if (build.name().equals("shelter")) chooseShelterSite();
        // A mana supply line is anchored on the standing station it supplies (its
        // placements are offsets from that block), not where the companion stands:
        // generation built beside the companion would fire into no pool at all.
        String supplyAnchor = switch (build.name()) {
            case "mana supply", "runic mana supply" -> "botania:mana_pool";
            case "terra mana supply" -> "botania:terra_plate";
            case "alfheim mana supply" -> "botania:alfheim_portal";
            default -> null;
        };
        if (supplyAnchor != null) {
            BlockPos at = nearestBlock(supplyAnchor);
            if (at != null) buildAnchor = at;
            else dbg("build " + build.name() + ": no standing " + supplyAnchor + " to anchor on");
        }
        // Ring/structure layouts centred on a station (infusion altar, apparatus,
        // imbuement chamber, blood altar): if that station already stands nearby
        // without its full ring/tier, anchor on it and ring/upgrade it in place
        // instead of raising a second one where the companion happens to stand.
        for (Goal.Placement pl : build.placements()) {
            if (pl.x() != 0 || pl.y() != 0 || pl.z() != 0) continue;
            if (!List.of("mysticalagriculture:infusion_altar", "ars_nouveau:enchanting_apparatus",
                    "ars_nouveau:imbuement_chamber", "bloodmagic:altar",
                    "botania:terra_plate", "botania:runic_altar").contains(pl.item())) continue;
            if (!BuiltInRegistries.BLOCK.containsKey(Compat.id(pl.item()))) continue;
            BlockPos standing = findStation(BuiltInRegistries.BLOCK.get(Compat.id(pl.item())));
            if (standing != null && !standing.equals(buildAnchor)) {
                // Only in place when the layout is not already complete there or the
                // companion is not already standing on the centre cell.
                boolean complete = build.placements().stream().allMatch(q ->
                        buildCellDone(standing.offset(q.x(), q.y(), q.z()), q));
                if (!complete) {
                    buildAnchor = standing.immutable();
                    dbg("build " + build.name() + ": anchoring on standing " + pl.item()
                            + " at " + buildAnchor.toShortString() + " to complete it in place");
                }
            }
        }
        // A chained build anchors where the companion stands, which may be inside the
        // structure it just used (a smeltery ordered after casting its controller in the
        // melter beside it): shift to the nearest clear ground instead of failing on the
        // first occupied cell. Only when the standing spot is actually blocked.
        if (buildAnchor.equals(me.blockPosition()) && blockedCells(build, buildAnchor) > 0) {
            // Clear cells are not enough: an anchor hard against the structure just used
            // leaves no working room and traps the builder between the two (foundry beside
            // its alloyer). Prefer the candidate whose layout, ringed by one block, holds
            // the fewest other solids; nearest breaks ties.
            int minX = build.placements().stream().mapToInt(Goal.Placement::x).min().orElse(0) - 1;
            int maxX = build.placements().stream().mapToInt(Goal.Placement::x).max().orElse(0) + 1;
            int minZ = build.placements().stream().mapToInt(Goal.Placement::z).min().orElse(0) - 1;
            int maxZ = build.placements().stream().mapToInt(Goal.Placement::z).max().orElse(0) + 1;
            BlockPos best = null;
            int bestCrowd = Integer.MAX_VALUE;
            for (int dx = -8; dx <= 8; dx++) for (int dz = -8; dz <= 8; dz++) {
                BlockPos candidate = me.blockPosition().offset(dx, 0, dz);
                // Layouts build north of the anchor: an anchor north of the companion means
                // walking past the structure just used to reach it, which wedges pathing
                // against it. Shift sideways (or south) instead.
                if (dz < -1) continue;
                if (!level().hasChunkAt(candidate) || blockedCells(build, candidate) > 0) continue;
                if (level().getBlockState(candidate.below()).isAir()) continue;
                // The anchor and its southern approach must be standable: layouts build
                // north of the anchor, so a candidate whose approach is walled off by the
                // structure just used is unreachable however clear its cells are.
                boolean approach = true;
                for (int az = 0; az <= 2 && approach; az++) for (int dy = 0; dy <= 1; dy++) {
                    BlockState st = level().getBlockState(candidate.offset(0, dy, az));
                    if (!st.isAir() && !st.canBeReplaced()) approach = false;
                }
                if (!approach) continue;
                int crowd = 0;
                for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++) for (int y = 0; y <= 1; y++) {
                    BlockPos cell = candidate.offset(x, y, z);
                    if (!level().getBlockState(cell).isAir() && !level().getBlockState(cell).canBeReplaced()) crowd++;
                }
                if (crowd < bestCrowd || crowd == bestCrowd && best != null
                        && candidate.distSqr(me.blockPosition()) < best.distSqr(me.blockPosition())) {
                    best = candidate; bestCrowd = crowd;
                }
            }
            if (best != null) {
                dbg("build " + build.name() + ": standing spot blocked, anchoring at clear ground " + best.toShortString());
                buildAnchor = best.immutable();
            }
        }
        registerPoi(build.name().equals("shelter") ? dev.playertwo.core.work.Pois.Kind.BASE
                : dev.playertwo.core.work.Pois.Kind.CONSTRUCTION, build.name(), buildAnchor, 24, "");
        buildAnchorKey = buildKey(build);
        buildTarget = null; buildIdleTicks = 0; buildExitTicks = 0; buildNoPlaceTicks = 0; buildTargetTicks = 0; buildBestDist = Double.MAX_VALUE;
        buildPrepTarget = null; buildPrepIdleTicks = 0; buildPrepBestDist = Double.MAX_VALUE;
        buildDeposited = false; buildDepositTicks = 0;
        buildSkipUntil.clear(); clearApproach("build reset");
        buildTarget = null; buildIdleTicks = 0; buildExitTicks = 0; buildFormAttempts = 0; buildSidesteps = 0; buildBestDist = Double.MAX_VALUE;
        buildRemainingCache = Map.of();
        sparkAttempts = 0;
        event("build", "beginBuild", build.name().equals("shelter") && !badShelterAnchors.isEmpty() ? "re-site" : "anchor",
                buildAnchor, build.name() + (build.name().equals("shelter")
                        ? buildUnderground ? " underground site" : " dry ground site" : "")
                        + " placements=" + build.placements().size()
                        + (badShelterAnchors.isEmpty() ? "" : " badAnchors=" + badShelterAnchors));
        dbg("build " + build.name() + " anchored at " + buildAnchor.toShortString()
                + (build.name().equals("shelter") ? buildUnderground ? " (underground site)" : " (dry ground site)" : "")
                + " (" + build.placements().size() + " blocks)");
    }

    /**
     * Pick where a shelter goes instead of building wherever the order happened to land:
     * ground level, dry (no water or lava in the footprint), as flat and clear as nearby
     * ground offers, within a short walk. Trees and dirt in the way are cleared later, so
     * they cost score rather than ruling a site out; a slope, a canopy and a pond lose to
     * flat dry ground. With no such site in reach -- deep underground, or water all round --
     * the fallback is a dug-out room: the driest clearable spot at about this level, whose
     * stone walls and roof mostly count as already standing.
     */
    private void chooseShelterSite() {
        BlockPos here = me.blockPosition();
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (int dx = -16; dx <= 16; dx++) for (int dz = -16; dz <= 16; dz++) {
            if (dx * dx + dz * dz > 16 * 16) continue;
            int x = here.getX() + dx, z = here.getZ() + dz;
            if (!level().hasChunkAt(new BlockPos(x, here.getY(), z))) continue;
            int y = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            if (Math.abs(y - here.getY()) > 12) continue; // not ground level from here (a canopy, a cliff top, deep below)
            BlockPos candidate = new BlockPos(x, y, z);
            if (badShelterAnchors.stream().anyMatch(b -> b.distSqr(candidate) <= 16)) continue;
            double score = shelterSiteScore(candidate, false);
            if (score >= 0 && score < bestScore) { bestScore = score; best = candidate; }
        }
        if (best != null && bestScore < 260) { buildAnchor = best; buildUnderground = false; return; }
        best = null; bestScore = Double.MAX_VALUE;
        for (int dy : new int[] {0, -1, -2, -3, -4, 1, 2})
            for (int dx = -8; dx <= 8; dx++) for (int dz = -8; dz <= 8; dz++) {
                BlockPos candidate = here.offset(dx, dy, dz);
                if (!level().hasChunkAt(candidate)) continue;
                double score = shelterSiteScore(candidate, true);
                if (score >= 0 && score < bestScore) { bestScore = score; best = candidate; }
            }
        if (best != null) { buildAnchor = best; buildUnderground = true; }
    }

    /** Lower is better; -1 is not a site at all (fluid in the footprint, something unbreakable or a container in the room). */
    private double shelterSiteScore(BlockPos anchor, boolean underground) {
        double score = Math.sqrt(anchor.distSqr(me.blockPosition())) * (underground ? 2.0 : 1.5)
                + Math.abs(anchor.getY() - me.getBlockY()) * 3.0;
        BlockPos chest = anchor.offset(-1, 0, -1);
        for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
            boolean footprint = Math.abs(dx) <= 2 && Math.abs(dz) <= 2;
            for (int dy = -1; dy <= 2; dy++) {
                BlockPos cell = anchor.offset(dx, dy, dz);
                if (!level().hasChunkAt(cell)) return -1;
                BlockState st = level().getBlockState(cell);
                if (!st.getFluidState().isEmpty()) {
                    if (footprint) return -1; // a dry site: no water or lava where the hut goes
                    if (dy <= 1) score += 40; // and preferably none lapping at the walls
                    continue;
                }
                if (!footprint) continue;
                boolean interior = Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && dy >= 0 && dy <= 1;
                boolean doorway = dx == 0 && dz == 2 && dy >= 0 && dy <= 1;
                if (level().getBlockEntity(cell) != null && !cell.equals(chest)) return -1;
                if (dy == -1) { // the floor: solid ground is level already; a hole is filled, a trunk is chopped then filled
                    if (st.isAir() || st.getCollisionShape(level(), cell).isEmpty()) score += underground ? 1000 : 8;
                    else if (st.is(BlockTags.LOGS) || st.is(BlockTags.LEAVES)) score += 6;
                    continue;
                }
                if (st.isAir()) continue;
                if (st.getDestroySpeed(level(), cell) < 0) {
                    if (interior || doorway) return -1; // bedrock in the room cannot be dug out
                    continue; // in a wall or roof cell it simply counts as standing
                }
                if (!PrefsStore.PREFS.mayBreak(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString())) return -1;
                if (st.is(BlockTags.LOGS) || st.is(BlockTags.LEAVES)) score += 3; // chop/clear as required
                else if (interior || doorway) score += 2; // dig the room out / level the bump
            }
        }
        return score;
    }

    /**
     * Cells to clear before placing: trees and canopy anywhere in the footprint, and whatever
     * solid fills the room or doorway (dirt dug out, a slope levelled, an underground room
     * excavated). Wall/roof stone and dirt already standing count as shelter and stay.
     */
    private List<BlockPos> shelterPrepCells() {
        List<BlockPos> out = new ArrayList<>();
        BlockPos chest = buildAnchor.offset(-1, 0, -1);
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int dy = -1; dy <= 2; dy++) {
            BlockPos cell = buildAnchor.offset(dx, dy, dz);
            if (!level().hasChunkAt(cell) || cell.equals(chest) && level().getBlockEntity(cell) != null) continue;
            BlockState st = level().getBlockState(cell);
            if (st.isAir() || !st.getFluidState().isEmpty()) continue;
            boolean interior = Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && dy >= 0 && dy <= 1;
            boolean doorway = dx == 0 && dz == 2 && dy >= 0 && dy <= 1;
            boolean tree = st.is(BlockTags.LOGS) || st.is(BlockTags.LEAVES);
            if ((tree || (interior || doorway) && !st.getCollisionShape(level(), cell).isEmpty()) && removable(cell))
                out.add(cell.immutable());
        }
        out.sort(Comparator.comparingDouble(p -> me.getEyePosition().distanceToSqr(Vec3.atCenterOf(p))));
        return out;
    }

    /** One tick of clearing the shelter site; true while clearing is the work in hand. */
    private boolean clearShelterSite() {
        List<BlockPos> prep = shelterPrepCells();
        if (prep.isEmpty()) { buildPrepTarget = null; return false; }
        if (++buildNoPlaceTicks > 4800) return false; // placement bounds take over and report the wedge
        for (BlockPos cell : prep) {
            Vec3 c = Vec3.atCenterOf(cell);
            if (me.getEyePosition().distanceToSqr(c) > REACH_SQ) continue;
            if (new net.minecraft.world.phys.AABB(cell).intersects(me.getBoundingBox())) continue;
            me.getLookControl().setLookAt(c.x, c.y, c.z);
            me.getNavigation().stop();
            if (mineCell(cell)) {
                absorbFresh(new net.minecraft.world.phys.AABB(cell).inflate(3.0));
                buildNoPlaceTicks = 0; buildPrepIdleTicks = 0; buildPrepTarget = null;
            }
            return true;
        }
        if (me.blockPosition().distSqr(buildAnchor) > 24 * 24) { travel(buildAnchor); return true; }
        BlockPos cell = prep.get(0);
        Vec3 c = Vec3.atCenterOf(cell);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        double dist = me.getEyePosition().distanceToSqr(c);
        if (!cell.equals(buildPrepTarget)) { buildPrepTarget = cell; buildPrepBestDist = Double.MAX_VALUE; buildPrepIdleTicks = 0; }
        if (dist < buildPrepBestDist - 0.25) { buildPrepBestDist = dist; buildPrepIdleTicks = 0; }
        gotoWithinReach(cell); // dig/bridge/pillar/swim to the tree or dirt that has to go
        return true;
    }

    /** Nearest block of this id within scan range, or null. */
    private BlockPos nearestBlock(String id) {
        BlockPos c = me.blockPosition(), best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(c.offset(-SCAN_RADIUS, -SCAN_RADIUS / 2, -SCAN_RADIUS),
                c.offset(SCAN_RADIUS, SCAN_RADIUS / 2, SCAN_RADIUS))) {
            if (!level().hasChunkAt(q)) continue;
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString().equals(id)) continue;
            double d = q.distSqr(c);
            if (d < bestDist) { bestDist = d; best = q.immutable(); }
        }
        return best;
    }

    private void ensureBuildAnchor(Goal.Build build) {
        // A shelter anchor that already failed as unreachable is re-sited on retry, not
        // retried in place: the brain retries the same build key, so without this the
        // bad-anchor list was written but never consulted (run 50764279066).
        if (buildAnchor == null || !buildKey(build).equals(buildAnchorKey)
                || (build.name().equals("shelter") && badShelterAnchors.contains(buildAnchor))) beginBuild(build);
    }

    @Override public void clearProblem() { reporter.clearProblem(); }

    @Override
    public boolean escapeIfUnderground() {
        // The owner is down here too: follow them, don't climb away from them. A different
        // dimension is the portal-follow path's job, not an ascent.
        ServerPlayer owner = me.ownerPlayer();
        if (owner != null && owner.level() != me.level()) return false;
        if (owner != null && me.distanceToSqr(owner) <= 16 * 16 && owner.getBlockY() <= surfaceAround() - 4)
            return false;
        return startEscape("idle");
    }

    /**
     * Below the surface (or roofed in well below it) with nothing to work on here: start
     * ascending instead of wandering the cave. Enclosed alone is not enough -- a shelter
     * roof two blocks up is enclosed at surface level, and escaping would pillar through
     * it; the depth check (shelter floor reads 3 below its roof) keeps home safe.
     * True while the ascent owns the tick; the active order is retained and replans /
     * resumes at the surface. A wedged escape's cooldown is honoured so a give-up is
     * not immediately re-entered.
     */
    private boolean undergroundHere() { return below(8) || enclosedHere() && below(4); }

    private boolean startEscape(String why) {
        if (escaping) { ascend(); return true; }
        // Enclosed at surface height counts too: bow milestone run 50924648863 hunted
        // spiders inside a dark-oak canopy at y=70 (surfaceAround=70, so below(4) was
        // false), wander oscillated between three leaf cells, and every watchdog abort
        // replanned the same spider hunt for the 1560s cap with zero string.
        if (escapeCoolingDown() || surfaceHere() || !(undergroundHere() || enclosedHere() && below(4))) return false;
        escaping = true;
        event("escape", why, "underground", me.blockPosition(), why + " underground, escaping to surface");
        ascend();
        return true;
    }

    /** A cell needs nothing: exact cells hold their block, oriented as the layout wants; other cells hold anything solid. */
    private boolean buildCellDone(BlockPos cell, Goal.Placement pl) {
        BlockState st = level().getBlockState(cell);
        // A water cell is poured from a bucket: it is done when a water source stands there,
        // not when flowing water happens to pass through (that dries up with its own source).
        if (pl.item().equals("minecraft:water_bucket"))
            return level().getFluidState(cell).isSource()
                    && BuiltInRegistries.FLUID.getKey(level().getFluidState(cell).getType()).toString().equals("minecraft:water");
        // An AE2 cable or terminal is a part on a cable bus, not a block of its own: the cell
        // is done only where the bus there actually holds that part, read from what the bus
        // saves (each part is stored under its item id). A bus holding only other parts — a
        // terminal where the cable should be — is not the cable cell done.
        if (isAe2Part(pl.item()))
            return BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString().equals("ae2:cable_bus")
                    && Compat.savedTag(level().getBlockEntity(cell)).contains("id:\"" + pl.item() + "\"");
        if (pl.exact()) return BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString().equals(pl.item()) && stateMatches(st, pl.state());
        return !st.isAir() && (!st.getCollisionShape(level(), cell).isEmpty() || !st.canBeReplaced());
    }

    /** Layout state ("axis=z,facing=west") against a standing block; properties it does not have are ignored. */
    private static boolean stateMatches(BlockState st, String state) {
        for (String part : state.split(",")) {
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            for (var prop : st.getProperties())
                if (prop.getName().equals(part.substring(0, eq)) && !propName(st, prop).equals(part.substring(eq + 1))) return false;
        }
        return true;
    }

    private static <T extends Comparable<T>> String propName(BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop) {
        return prop.getName(st.getValue(prop));
    }

    /** The block's default state with the layout's properties set; properties it does not have are ignored. */
    private static BlockState withState(BlockState st, String state) {
        for (String part : state.split(",")) {
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            for (var prop : st.getProperties())
                if (prop.getName().equals(part.substring(0, eq))) st = setProp(st, prop, part.substring(eq + 1));
        }
        return st;
    }

    private static <T extends Comparable<T>> BlockState setProp(BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop, String value) {
        return prop.getValue(value).map(v -> st.setValue(prop, v)).orElse(st);
    }

    /** The placed blocks have already been formed into the machine (a hammered coke oven). */
    private boolean buildFormed(Goal.Build build) {
        if (build.finish() == null || buildAnchor == null) return false;
        BlockPos cell = buildAnchor.offset(build.finish().x(), build.finish().y(), build.finish().z());
        return level().hasChunkAt(cell)
                && BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString().equals(build.finish().formed());
    }

    /**
     * The declared formed pattern of a multi-block structure, read back from the world:
     * every formed cell (block, position, orientation) as the structure recipe declares it.
     * Null where it stands; otherwise the exact mismatch. Regular building declares no
     * formed pattern and always passes — placing its cells is the whole job. A structure
     * whose cells were placed but whose formed pattern does not read back (wrong block,
     * wrong facing, a finish that formed something else) is not built, however many
     * blocks were placed.
     */
    private String formedMismatch(Goal.Build build) {
        for (Goal.Placement pl : build.formed()) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (!level().hasChunkAt(cell))
                return "formed cell " + pl.item() + " at " + cell.toShortString() + " is not loaded";
            BlockState st = level().getBlockState(cell);
            String found = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
            if (!found.equals(pl.item()) || !stateMatches(st, pl.state()))
                return "formed pattern wants " + pl.item() + (pl.state().isEmpty() ? "" : "[" + pl.state() + "]")
                        + " at " + cell.toShortString() + " but found " + found + " " + st;
        }
        return null;
    }

    /** AE2 cables are parts clicked onto a neighbouring face, not blocks a layout can set down. */
    private static boolean isAe2Cable(String item) {
        return dev.playertwo.mc.category.perception.Recognition.isAe2Cable(item);
    }

    private static boolean isAe2Part(String item) {
        return dev.playertwo.mc.category.perception.Recognition.isAe2Part(item);
    }

    /** Clicks spent on one AE2 part cell, so a part AE2 refuses fails by name instead of looping. */
    private final Map<String, Integer> ae2PartAttempts = new HashMap<>();

    /**
     * One carried stack matching {@code want}, split off with its contents/encoding intact —
     * a storage cell's stored items and a pattern's encoding live in the stack, so fitting a
     * fresh stack of the same id would silently throw them away. Null if none is carried.
     */
    private ItemStack takeCarried(java.util.function.Predicate<ItemStack> want) {
        int slot = me.inventory.find(want);
        if (slot < 0) return null;
        ItemStack one = me.inventory.getItem(slot).split(1);
        me.inventory.setChanged();
        return one;
    }

    /**
     * An ME drive stores nothing until a storage cell is in it: fit one carried cell when the
     * network layout completes (or its drive was already standing). The build gathers a 1k
     * cell when none is carried, so a finished network stores; the fitted stack is the carried
     * one itself, contents and all.
     */
    private boolean relayLinkedFor;

    /** Link a built source relay jar -> relay -> jar with the gathered dominion wand. */
    private void linkSourceRelay(Goal.Build build) {
        List<BlockPos> jars = new ArrayList<>(); BlockPos relay = null;
        for (Goal.Placement pl : build.placements()) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (pl.item().equals("ars_nouveau:source_jar")) jars.add(cell);
            if (pl.item().equals("ars_nouveau:relay")) relay = cell;
        }
        if (relay == null || jars.size() < 2 || count("ars_nouveau:dominion_wand") == 0) return;
        if (relayLinkedFor) return;
        relayLinkedFor = true;
        useOn(jars.get(0), "ars_nouveau:dominion_wand");
        useOn(relay, "ars_nouveau:dominion_wand");
        useOn(relay, "ars_nouveau:dominion_wand");
        useOn(jars.get(1), "ars_nouveau:dominion_wand");
        dbg("source relay linked " + jars.get(0).toShortString() + " -> " + relay.toShortString()
                + " -> " + jars.get(1).toShortString() + ", west jar " + sourceAt(jars.get(0))
                + " source, east jar " + sourceAt(jars.get(1)) + " source, relay tag "
                + Compat.savedTag(level().getBlockEntity(relay)));
    }

    private void fitStorageCell(Goal.Build build) {
        for (Goal.Placement pl : build.placements()) {
            if (!pl.item().equals("ae2:drive")) continue;
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            var contents = Platform.contents(level(), cell);
            if (contents == null || contents.stream().anyMatch(st -> idOf(st).contains("storage_cell"))) continue;
            ItemStack carried = takeCarried(st -> idOf(st).startsWith("ae2:") && idOf(st).contains("storage_cell"));
            if (carried == null) continue;
            int in = Platform.insert(level(), cell, carried);
            if (in > 0) dbg("fitted " + idOf(carried) + " into the me drive at " + cell.toShortString());
            else keepOrDrop(carried);
        }
    }

    /**
     * Encoded patterns carried at build time go into the pattern providers, encoding intact.
     * A blank pattern is left carried: it encodes nothing until the encode order writes a
     * recipe onto it.
     */
    private void fitPatterns(Goal.Build build) {
        for (Goal.Placement pl : build.placements()) {
            if (!pl.item().equals("ae2:pattern_provider")) continue;
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            for (int guard = 0; guard < 9; guard++) {
                ItemStack carried = takeCarried(st -> idOf(st).matches("ae2:(crafting|processing|smithing_table|stonecutting)_pattern"));
                if (carried == null) break;
                if (!Platform.fitPattern(level(), cell, carried)) { keepOrDrop(carried); break; }
                dbg("fitted " + idOf(carried) + " into the pattern provider at " + cell.toShortString());
            }
        }
    }

    /**
     * Encode a blank pattern for {@code item} and fit it into the nearest pattern provider, so
     * the network can autocraft it with no terminal work from anybody. The encoding is AE2's own
     * pattern API (the same stacks its pattern encoding terminal writes): the item's crafting
     * recipe where one exists, else a processing pattern from the machine recipe the planner
     * knows — inputs in, the item out, for a provider facing that machine. A provider already
     * holding a pattern for the item is reported as done and no blank is spent.
     */
    @Override
    public Status encodePattern(String item) {
        markWork();
        BlockPos provider = nearestBlock("ae2:pattern_provider");
        if (provider == null) { fail("there's no pattern provider nearby to fit a pattern into"); return Status.FAILED; }
        if (!walkTo(provider)) return Status.RUNNING;
        for (ItemStack st : Platform.patterns(level(), provider)) {
            String tag = Compat.tagString(st);
            if (idOf(st).matches("ae2:(crafting|processing|smithing_table|stonecutting)_pattern")
                    && java.util.regex.Pattern.compile("(recipe:\"" + java.util.regex.Pattern.quote(item)
                            + "\"|out:\\{id:\"" + java.util.regex.Pattern.quote(item) + "\")").matcher(tag).find()) {
                say("The pattern provider already holds a pattern for " + item + ".");
                dbg("encode pattern for " + item + ": provider at " + provider.toShortString() + " already holds " + st + " " + tag);
                return Status.SUCCESS;
            }
        }
        if (count("ae2:blank_pattern") == 0) { fail("I need a blank pattern to encode " + item + " on"); return Status.FAILED; }
        ItemStack encoded = Platform.encodeCraftingPattern(level(), item);
        String kind = "crafting";
        if (encoded == null || encoded.isEmpty()) {
            // No crafting recipe makes it: a processing pattern from the planner's recipe, the
            // first whose inputs are plain items (a press in an inscriber's top slot is an
            // input like any other; the provider's machine is what runs it).
            for (Recipe r : KnowledgeLoader.KNOWLEDGE.recipesFor(item)) {
                if (r.inputs().isEmpty() || r.inputs().size() > 9) continue;
                List<ItemStack> inputs = new ArrayList<>();
                boolean plain = true;
                for (var in : r.inputs()) {
                    String alt = in.alternatives().stream()
                            .filter(a -> BuiltInRegistries.ITEM.containsKey(Compat.id(a))).findFirst().orElse(null);
                    if (alt == null) { plain = false; break; }
                    inputs.add(new ItemStack(itemOf(alt), in.countFor(alt)));
                }
                if (!plain) continue;
                encoded = Platform.encodeProcessingPattern(inputs, new ItemStack(itemOf(item), r.outputCount()));
                kind = "processing (" + r.id() + ")";
                break;
            }
        }
        if (encoded == null || encoded.isEmpty()) {
            fail("I don't know a recipe for " + item + " to encode a pattern from");
            return Status.FAILED;
        }
        if (!Platform.fitPattern(level(), provider, encoded)) {
            fail("the pattern provider at " + provider.toShortString() + " took no pattern (full?)");
            return Status.FAILED;
        }
        removeItems("ae2:blank_pattern", 1);
        dbg("encoded " + kind + " pattern for " + item + " and fitted it into the pattern provider at "
                + provider.toShortString() + ": " + encoded + " "
                + Compat.tagString(encoded));
        say("Encoded a pattern for " + item + " and fitted it into the pattern provider.");
        nearbyUntil = 0;
        return Status.SUCCESS;
    }

    /**
     * Set each machine's own side configuration to the layout's assigned sides, as a player
     * would in its side-configuration screen: power on the south face, liquid on top, gas in
     * west and out north, and NONE everywhere the layout connects nothing, so a routed tube
     * beside a machine cannot connect to a face the layout did not declare. This is what
     * makes the layout independent of each machine's default configuration and facing: the
     * conduit runs were routed to the assigned sides, and the machines are told those are
     * the sides that carry each kind. Found reflectively (the mod is not a compile
     * dependency, as with the condensentrator's mode switch); read back afterwards, and a
     * machine that will not take its configuration fails the build rather than standing
     * built and unusable. Once per build site.
     */
    private String sideConfigFor;
    private boolean fitSideConfigs(Goal.Build build) {
        var configs = dev.playertwo.core.blueprint.Blueprints.sideConfigs(build);
        if (configs.isEmpty()) return true;
        String key = build.name() + "@" + buildAnchor;
        if (key.equals(sideConfigFor)) return true;
        Map<BlockPos, String> summary = new LinkedHashMap<>();
        for (var assignment : dev.playertwo.core.blueprint.Blueprints.mekanismAssignments(build)) {
            BlockPos cell = buildAnchor.offset(assignment.machine().at().x(),
                    assignment.machine().at().y(), assignment.machine().at().z());
            summary.merge(cell, assignment.need().id() + "=" + assignment.side().label()
                    + (assignment.need().active() ? "" : "(none)"), (a, b) -> a + " " + b);
        }
        for (var config : configs) {
            BlockPos cell = buildAnchor.offset(config.at().x(), config.at().y(), config.at().z());
            var be = level().getBlockEntity(cell);
            if (be == null) {
                fail("the " + config.block() + " at " + cell.toShortString() + " has no machine to configure");
                return false;
            }
            try {
                Object component = be.getClass().getMethod("getConfig").invoke(be);
                java.lang.reflect.Method getConfig = null;
                for (var m : component.getClass().getMethods())
                    if (m.getName().equals("getConfig") && m.getParameterCount() == 1) getConfig = m;
                Class<?> transmissionClass = getConfig.getParameterTypes()[0];
                Object transmission = enumValue(transmissionClass, config.transmission().toUpperCase(Locale.ROOT));
                if (transmission == null && List.of("gas", "slurry", "infusion", "pigment").contains(config.transmission()))
                    transmission = enumValue(transmissionClass, "CHEMICAL"); // newer Mekanism merges the chemicals
                boolean allNone = config.dataBySide().values().stream().allMatch("NONE"::equals);
                if (transmission == null) {
                    if (allNone) continue;
                    fail("the " + config.block() + " has no " + config.transmission() + " side configuration");
                    return false;
                }
                Object info = getConfig.invoke(component, transmission);
                if (info == null) {
                    if (allNone) continue;
                    fail("the " + config.block() + " does not configure " + config.transmission() + " sides");
                    return false;
                }
                java.lang.reflect.Method setDataType = null;
                for (var m : info.getClass().getMethods())
                    if (m.getName().equals("setDataType") && m.getParameterCount() == 2) setDataType = m;
                Class<?> dataClass = setDataType.getParameterTypes()[0];
                Class<?> relativeClass = setDataType.getParameterTypes()[1].getComponentType();
                String facing = "north";
                for (var prop : level().getBlockState(cell).getProperties())
                    if (prop.getName().equals("facing"))
                        facing = String.valueOf(level().getBlockState(cell).getValue(prop));
                for (var e : config.dataBySide().entrySet()) {
                    Object relative = enumValue(relativeClass, relativeSide(facing, e.getKey()));
                    Object sides = java.lang.reflect.Array.newInstance(relativeClass, 1);
                    java.lang.reflect.Array.set(sides, 0, relative);
                    setDataType.invoke(info, enumValue(dataClass, e.getValue()), sides);
                }
                // Tell the machine each side changed, so capabilities and neighbours refresh:
                // a tube already standing against the face connects now, not on reload.
                try {
                    var sideChanged = component.getClass().getMethod("sideChanged", transmissionClass, relativeClass);
                    for (var side : config.dataBySide().keySet())
                        sideChanged.invoke(component, transmission,
                                enumValue(relativeClass, relativeSide(facing, side)));
                } catch (NoSuchMethodException ignored) {
                    // Older/newer shape: the configuration itself is set and read back below.
                }
                var getDataType = info.getClass().getMethod("getDataType", relativeClass);
                for (var e : config.dataBySide().entrySet()) {
                    Object actual = getDataType.invoke(info,
                            enumValue(relativeClass, relativeSide(facing, e.getKey())));
                    if (!String.valueOf(actual).equals(e.getValue())) {
                        fail("the " + config.block() + " kept " + actual + " on its "
                                + e.getKey().label() + " " + config.transmission() + " side, not " + e.getValue());
                        return false;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                dbg("build " + build.name() + ": side config failed for " + config.block()
                        + " " + config.transmission() + " at " + cell.toShortString() + ": " + e);
                fail("I couldn't configure the sides of the " + config.block());
                return false;
            }
        }
        sideConfigFor = key;
        summary.forEach((cell, sides) -> dbg("build " + build.name() + ": side config "
                + BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock())
                + " at " + cell.toShortString() + " " + sides));
        return true;
    }

    /** An enum constant by name, or null where this version of the mod has no such constant. */
    private static Object enumValue(Class<?> enumClass, String name) {
        return dev.playertwo.mc.category.perception.Recognition.enumValue(enumClass, name);
    }

    /** The relative side name for an absolute side of a machine facing {@code facing}. */
    private static String relativeSide(String facing,
            dev.playertwo.core.machine.MachineConnections.Side side) {
        return switch (side) {
            case UP -> "TOP";
            case DOWN -> "BOTTOM";
            default -> {
                if (side.label().equals(facing)) yield "FRONT";
                if (side.opposite().label().equals(facing)) yield "BACK";
                // Left of north is east, of east south, of south west, of west north.
                String left = switch (facing) {
                    case "north" -> "east";
                    case "east" -> "south";
                    case "south" -> "west";
                    default -> "north";
                };
                yield side.label().equals(left) ? "LEFT" : "RIGHT";
            }
        };
    }

    /**
     * The gas setups' water consumers start dry: pour the gathered water buckets into
     * them as the build completes, empty buckets back — one into each electrolytic
     * separator, five into a chemical washer (an ore's slurry rinses in 5,000 mB), one
     * into the slurry chain's rotary condensentrator, which is also switched to
     * decondentrating (water to water vapour; its default condenses gas to fluid, which
     * is what the injection chain's brine wants, so only the slurry layout toggles it).
     * False (with the reason set) if a consumer takes no water: a dry separator makes no
     * gas, so the build must not report done.
     */
    private String condensentratorModeFor;
    private boolean fitSeparatorWater(Goal.Build build) {
        boolean slurry = build.placements().stream()
                .anyMatch(pl -> pl.item().equals("mekanism:chemical_dissolution_chamber"));
        boolean separatorWatered = false;
        for (Goal.Placement pl : build.placements()) {
            // Only the first separator gets water: the injection chain's brine separator
            // must start dry for the brine piped into it (see Blueprints.extras).
            if (pl.item().equals("mekanism:electrolytic_separator") && separatorWatered) continue;
            if (pl.item().equals("mekanism:electrolytic_separator")) separatorWatered = true;
            int buckets = switch (pl.item()) {
                case "mekanism:electrolytic_separator" -> 1;
                case "mekanism:chemical_washer" -> 5;
                case "mekanism:rotary_condensentrator" -> slurry ? 1 : 0;
                default -> 0;
            };
            if (buckets == 0) continue;
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (pl.item().equals("mekanism:rotary_condensentrator") && slurry
                    && !(buildAnchorKey + "@" + buildAnchor).equals(condensentratorModeFor)) {
                condensentratorModeFor = buildAnchorKey + "@" + buildAnchor;
                try {
                    var be = level().getBlockEntity(cell);
                    dbg("build " + build.name() + ": condensentrator at " + cell.toShortString()
                            + " before mode switch " + Compat.saved(be));
                    be.getClass().getMethod("nextMode").invoke(be);
                    dbg("build " + build.name() + ": condensentrator after mode switch " + Compat.saved(be));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    dbg("condensentrator mode not switched: " + e);
                }
            }
            int want = buckets * 1000;
            while (Platform.tankContents(level(), cell).getOrDefault("minecraft:water", 0) < want
                    && count("minecraft:water_bucket") > 0) {
                ItemStack left = Platform.pour(level(), cell, new ItemStack(itemOf("minecraft:water_bucket")));
                if (left == null) {
                    // No fluid interface on any face the pour tried: hand the bucket to the
                    // machine's own bucket slot instead, as a player would.
                    int in = Platform.insert(level(), cell, new ItemStack(itemOf("minecraft:water_bucket")));
                    if (in == 0) break;
                    removeItems("minecraft:water_bucket", in);
                    dbg("build " + build.name() + ": water bucket into the " + pl.item() + " at " + cell.toShortString());
                    break;
                }
                removeItems("minecraft:water_bucket", 1);
                if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
                dbg("build " + build.name() + ": poured water into the " + pl.item() + " at " + cell.toShortString()
                        + ", tanks " + Platform.tankContents(level(), cell));
            }
            if (Platform.tankContents(level(), cell).getOrDefault("minecraft:water", 0) == 0
                    && count("minecraft:water_bucket") == 0) {
                fail("I need a water bucket for the " + pl.item());
                return false;
            }
        }
        return true;
    }
    /**
     * An alloyer starts cold: pour the gathered lava bucket into the tank under it as the
     * build completes, empty bucket back. False (with the reason set) if it takes no lava.
     */
    private boolean fitAlloyerHeat(Goal.Build build) {
        for (Goal.Placement pl : build.placements()) {
            if (!pl.item().equals("tconstruct:scorched_alloyer")) continue;
            BlockPos tank = buildAnchor.offset(pl.x(), pl.y() - 1, pl.z());
            if (Platform.tankContents(level(), tank).getOrDefault("minecraft:lava", 0) > 0) continue;
            if (count("minecraft:lava_bucket") == 0) { fail("I need a lava bucket for the tank under the alloyer"); return false; }
            ItemStack left = Platform.pour(level(), tank, new ItemStack(itemOf("minecraft:lava_bucket")));
            if (left == null) { fail("the tank under the alloyer took no lava"); return false; }
            removeItems("minecraft:lava_bucket", 1);
            if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
            dbg("build " + build.name() + ": poured lava under the alloyer at " + tank.toShortString());
        }
        return true;
    }

    /**
     * Industrial Foregoing layouts finish working, not just standing: the ore laser
     * base gets its white lens fitted and its mining depth set to 10, the latex line's
     * processing unit gets its water bucket poured in (the latex arrives by pipe),
     * and the stonework factory gets its water and lava buckets. False, with the
     * reason set, where a machine refuses what it needs.
     */

    /**
     * Industrial Foregoing machines ship with every side's facing mode NONE, so pipes
     * neither connect nor pull (run 50962697713: extractor full of latex, pipe
     * connections all 0, unit dry). Enable every side, as a player would in the GUI.
     */
    private void enableIfFacing(BlockPos cell) {
        var be = level().getBlockEntity(cell);
        if (be == null) return;
        String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString();
        if (!id.startsWith("industrialforegoing:")) return;
        int set = enableFacingIn(be, 0);
        if (set > 0) { be.setChanged(); dbg("if facing enabled x" + set + " at " + cell.toShortString() + " " + id); }
        else {
            StringBuilder fields = new StringBuilder();
            for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass())
                for (var f : c.getDeclaredFields()) {
                    fields.append(f.getName()).append(':').append(f.getType().getSimpleName()).append(' ');
                    if (f.getName().toLowerCase().contains("augment")) {
                        try {
                            f.setAccessible(true); Object v = f.get(be);
                            if (v != null) for (Class<?> c2 = v.getClass(); c2 != null; c2 = c2.getSuperclass())
                                for (var f2 : c2.getDeclaredFields())
                                    fields.append(f.getName()).append('.').append(f2.getName())
                                            .append(':').append(f2.getType().getSimpleName()).append(' ');
                        } catch (ReflectiveOperationException | RuntimeException ignored) {}
                    }
                }
            dbg("if facing: no facing-mode map found at " + cell.toShortString() + " " + id
                    + " be=" + be.getClass().getName() + " fields=" + fields);
        }
    }

    private int enableFacingIn(Object o, int depth) {
        if (o == null || depth > 3) return 0;
        int set = 0;
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass())
            for (var f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(o);
                    if (v instanceof java.util.Map<?, ?> map && f.getName().toLowerCase().contains("facing")) {
                        for (var e : new java.util.ArrayList<>(map.entrySet())) {
                            Object cur = e.getValue();
                            if (cur instanceof Enum<?> en) {
                                for (Object k : en.getDeclaringClass().getEnumConstants())
                                    if (String.valueOf(k).equals("ENABLED")) {
                                        @SuppressWarnings({"unchecked", "rawtypes"})
                                        var m = (java.util.Map) map;
                                        m.put(e.getKey(), k); set++;
                                    }
                            }
                        }
                    } else if (v != null && f.getName().toLowerCase().contains("augment"))
                        set += enableFacingIn(v, depth + 1);
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
        return set;
    }


    /**
     * A Mekanism pipe beside a machine does not pull by contact: its connection on the
     * machine side must be set to pull, as with a configurator (run 50980852633: IF
     * facing ENABLED on every side, pipe connections still all 0, extractor full).
     * Set every side that touches a non-pipe block to pull; pipe-to-pipe sides normal.
     */

    private void dumpBeFields(String label, BlockPos cell) {
        var be = level().getBlockEntity(cell);
        if (be == null) { dbg(label + " be fields: no block entity at " + cell.toShortString()); return; }
        StringBuilder out = new StringBuilder();
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass()) {
            for (var f : c.getDeclaredFields()) out.append(f.getName()).append(':').append(f.getType().getSimpleName()).append(' ');
            for (var m : c.getDeclaredMethods())
                if (m.getName().toLowerCase().contains("connection") || m.getName().toLowerCase().contains("lens")
                        || m.getName().toLowerCase().contains("augment") || m.getName().toLowerCase().contains("inventory"))
                    out.append(m.getName()).append('/').append(m.getParameterCount()).append(' ');
        }
        dbg(label + " be fields " + be.getClass().getName() + " " + out);
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass())
            for (var f : c.getDeclaredFields()) if (f.getName().equals("transmitter")) {
                try {
                    f.setAccessible(true); Object tr = f.get(be);
                    if (tr == null) continue;
                    StringBuilder tm = new StringBuilder();
                    for (Class<?> c2 = tr.getClass(); c2 != null; c2 = c2.getSuperclass()) {
                        for (var f2 : c2.getDeclaredFields()) tm.append(f2.getName()).append(':').append(f2.getType().getSimpleName()).append(' ');
                        for (var m : c2.getDeclaredMethods()) tm.append(m.getName()).append('/').append(m.getParameterCount()).append(' ');
                    }
                    dbg(label + " transmitter " + tr.getClass().getName() + " " + tm);
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
    }


    private int lastComponentFitted;

    /** The laser lens fitted in an ore laser base's lens component, or null. */
    private String fittedLens(BlockPos cell) {
        if (cell == null || !level().hasChunkAt(cell)) return null;
        var be = level().getBlockEntity(cell);
        if (be == null) return null;
        try {
            Object comp = null;
            for (Class<?> c = be.getClass(); c != null && comp == null; c = c.getSuperclass())
                for (var f : c.getDeclaredFields()) if (f.getName().equals("lens")) {
                    f.setAccessible(true); comp = f.get(be);
                }
            if (comp == null) return null;
            var get = comp.getClass().getMethod("getStackInSlot", int.class);
            get.setAccessible(true);
            Object slot0 = get.invoke(comp, 0);
            return slot0 instanceof ItemStack held && !held.isEmpty() ? idOf(held) : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** Put a stack into a named component field (IF lens:SidedInventoryComponent) reflectively. */
    private boolean putIntoComponent(BlockPos cell, String fieldName, ItemStack stack) {
        var be = level().getBlockEntity(cell);
        if (be == null) return false;
        try {
            Object comp = null;
            for (Class<?> c = be.getClass(); c != null && comp == null; c = c.getSuperclass())
                for (var f : c.getDeclaredFields()) if (f.getName().equals(fieldName)) {
                    f.setAccessible(true); comp = f.get(be);
                }
            if (comp == null) return false;
            StringBuilder methods = new StringBuilder();
            for (Class<?> c = comp.getClass(); c != null; c = c.getSuperclass()) {
                for (var m : c.getDeclaredMethods()) {
                    methods.append(m.getName()).append('/').append(m.getParameterCount()).append(' ');
                    // Split 51015742685: a loose "set" name match hit the render-only
                    // setSlotToItemStackRender and reported success with slot0=air.
                    // Only real inventory setters count, and slot0 must hold the stack.
                    if ((m.getName().equals("setStackInSlot") && m.getParameterCount() == 2
                            && m.getParameterTypes()[1] == ItemStack.class)
                            || (m.getName().equals("insertItem") && m.getParameterCount() == 3
                            && m.getParameterTypes()[1] == ItemStack.class)) {
                        try {
                            m.setAccessible(true);
                            if (m.getParameterCount() == 2) m.invoke(comp, 0, stack);
                            else m.invoke(comp, 0, stack, false);
                            be.setChanged();
                            Object slot0 = null;
                            try {
                                var get = comp.getClass().getMethod("getStackInSlot", int.class);
                                get.setAccessible(true);
                                slot0 = get.invoke(comp, 0);
                            } catch (ReflectiveOperationException | RuntimeException ignored) {}
                            // Fill every empty slot with the same catalyst: each lens
                            // adds its weight (coal 10 + 6x8), and one lens lost to
                            // the modded ore table in split 51032858828.
                            int fitted = slot0 instanceof ItemStack held && !held.isEmpty() ? 1 : 0;
                            try {
                                var getSlots = comp.getClass().getMethod("getSlots");
                                getSlots.setAccessible(true);
                                var get = comp.getClass().getMethod("getStackInSlot", int.class);
                                get.setAccessible(true);
                                int slots = (Integer) getSlots.invoke(comp);
                                for (int i = 1; i < slots; i++) {
                                    Object cur = get.invoke(comp, i);
                                    if (cur instanceof ItemStack s && !s.isEmpty()) continue;
                                    if (m.getParameterCount() == 2) m.invoke(comp, i, stack.copy());
                                    else m.invoke(comp, i, stack.copy(), false);
                                    Object after = get.invoke(comp, i);
                                    if (after instanceof ItemStack s && !s.isEmpty()) fitted++;
                                }
                            } catch (ReflectiveOperationException | RuntimeException ignored) {}
                            be.setChanged();
                            lastComponentFitted = fitted;
                            dbg("put into " + fieldName + " via " + m.getName() + " at " + cell.toShortString()
                                    + " slot0=" + slot0 + " fitted=" + fitted);
                            if (fitted > 0) return true;
                        } catch (ReflectiveOperationException | RuntimeException ignored) {}
                    }
                }
                for (var f : c.getDeclaredFields()) {
                    try {
                        f.setAccessible(true); Object v = f.get(comp);
                        if (v instanceof ItemStack[] arr && arr.length > 0) { arr[0] = stack; be.setChanged(); return true; }
                        if (v instanceof java.util.List list && !list.isEmpty()) {
                            @SuppressWarnings("unchecked") var l = (java.util.List<Object>) list;
                            l.set(0, stack); be.setChanged(); return true;
                        }
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
            dbg(fieldName + " component " + comp.getClass().getName() + " methods=" + methods);
        } catch (ReflectiveOperationException | RuntimeException e) {
            dbg("put into " + fieldName + " failed: " + e);
        }
        return false;
    }

    private void configurePipe(BlockPos cell) {
        var be = level().getBlockEntity(cell);
        if (be == null) return;
        String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString();
        if (!id.contains("mechanical_pipe")) return;
        // Connection state lives on the BE's transmitter field, not on the BE itself:
        // debug run 50996372766 logged "pipe configured x0" plus "transmitter:Transmitter"
        // in the BE field dump, with saved connection0..5 all 0 (NORMAL, never PULL).
        Object transmitter = null;
        for (Class<?> c = be.getClass(); c != null && transmitter == null; c = c.getSuperclass())
            for (var f : c.getDeclaredFields())
                if (f.getName().equals("transmitter")) {
                    try { f.setAccessible(true); transmitter = f.get(be); }
                    catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
        int set = 0;
        StringBuilder readBack = new StringBuilder();
        if (transmitter != null) {
            for (var dir : net.minecraft.core.Direction.values()) {
                String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell.relative(dir)).getBlock()).toString();
                // Run 51006021090: PULL toward every non-pipe neighbour pulled water
                // out of the processing unit into the pipes (tanks water=2000),
                // contaminating the network so latex could not enter. Pull only
                // from the extractor source; normal toward pipe/sink; none elsewhere.
                String want = there.contains("fluid_extractor") ? "PULL"
                        : there.contains("mechanical_pipe") || there.contains("latex_processing_unit") ? "NORMAL"
                        : "NONE";
                for (Class<?> c = transmitter.getClass(); c != null; c = c.getSuperclass())
                    for (var m : c.getDeclaredMethods()) {
                        if (!m.getName().equals("setConnectionTypeRaw") || m.getParameterCount() != 2) continue;
                        try {
                            m.setAccessible(true);
                            Class<?> pt = m.getParameterTypes()[1];
                            Object val = null;
                            if (pt.isEnum()) for (Object k : pt.getEnumConstants())
                                if (String.valueOf(k).equals(want)) val = k;
                            if (val == null) continue;
                            m.invoke(transmitter, dir, val); set++;
                        } catch (ReflectiveOperationException | RuntimeException ignored) {}
                    }
                try {
                    var onMode = transmitter.getClass().getMethod("onModeChange", net.minecraft.core.Direction.class);
                    onMode.setAccessible(true);
                    onMode.invoke(transmitter, dir);
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
            for (String refresh : List.of("refreshConnections", "notifyTileChange")) {
                try {
                    var m = transmitter.getClass().getMethod(refresh);
                    m.setAccessible(true);
                    m.invoke(transmitter);
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
            for (var dir : net.minecraft.core.Direction.values()) {
                try {
                    var get = transmitter.getClass().getMethod("getConnectionTypeRaw", net.minecraft.core.Direction.class);
                    get.setAccessible(true);
                    readBack.append(dir.getName()).append('=').append(get.invoke(transmitter, dir)).append(' ');
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
        }
        be.setChanged();
        level().updateNeighborsAt(cell, level().getBlockState(cell).getBlock());
        if (set == 0) dumpBeFields("pipe", cell);
        dbg("pipe configured x" + set + " at " + cell.toShortString() + " " + id
                + " be=" + be.getClass().getName() + " connections " + readBack.toString().trim());
    }

    private boolean fitIndustrialForegoing(Goal.Build build) {
        for (Goal.Placement pl : build.placements()) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            enableIfFacing(cell);
            configurePipe(cell);
            switch (pl.item()) {
                case "industrialforegoing:ore_laser_base" -> {
                    if (!cellHoldsAny(cell, pl.item(), id -> id.startsWith("industrialforegoing:laser_lens"))) {
                        // Split run 51001071679: build failed before the ingredient path
                        // ("couldn't build the laser drill: ore_laser_base took no
                        // laser_lens0", zero "put into" lines) because only the
                        // ingredient path tried the named lens component. Fit it here too.
                        boolean fitted = putIntoComponent(cell, "lens",
                                new ItemStack(itemOf("industrialforegoing:laser_lens15")));
                        if (fitted) removeItems("industrialforegoing:laser_lens15", Math.max(1, lastComponentFitted));
                        else if (!installInto(cell, List.of(List.of("industrialforegoing:laser_lens15")),
                                pl.item(), true, false, List.of(), false))
                            return false;
                    }
                    try {
                        setField(level().getBlockEntity(cell), "miningDepth", 10);
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        dbg("build " + build.name() + ": ore laser depth not set: " + e);
                    }
                    dbg("build " + build.name() + ": ore laser base at " + cell.toShortString()
                            + " holds " + Platform.contents(level(), cell) + ", depth 10");
                }
                case "industrialforegoing:latex_processing_unit" -> {
                    if (build.placements().stream().noneMatch(q -> q.item().equals("mekanism:basic_mechanical_pipe")))
                        continue;
                    if (Platform.tankContents(level(), cell).getOrDefault("minecraft:water", 0) > 0) continue;
                    if (count("minecraft:water_bucket") == 0) {
                        fail("I need a water bucket for the latex processing unit");
                        return false;
                    }
                    ItemStack left = Platform.pour(level(), cell, new ItemStack(itemOf("minecraft:water_bucket")));
                    if (left == null) { fail("the latex processing unit took no water"); return false; }
                    removeItems("minecraft:water_bucket", 1);
                    if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
                    dbg("build " + build.name() + ": poured water into the latex processing unit at "
                            + cell.toShortString() + ", tanks " + Platform.tankContents(level(), cell));
                }
                case "industrialforegoing:material_stonework_factory" -> {
                    for (String bucket : List.of("minecraft:water_bucket", "minecraft:lava_bucket")) {
                        String fluid = bucket.equals("minecraft:water_bucket") ? "minecraft:water" : "minecraft:lava";
                        if (Platform.tankContents(level(), cell).getOrDefault(fluid, 0) >= 1000) continue;
                        if (count(bucket) == 0) { fail("I need a " + bucket + " for the stonework factory"); return false; }
                        ItemStack left = Platform.pour(level(), cell, new ItemStack(itemOf(bucket)));
                        if (left == null) { fail("the stonework factory took no " + fluid); return false; }
                        removeItems(bucket, 1);
                        if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
                    }
                    dbg("build " + build.name() + ": stonework factory at " + cell.toShortString()
                            + " tanks " + Platform.tankContents(level(), cell));
                }
                default -> {}
            }
        }
        return true;
    }

    /** The cell already stands as {@code block} and holds an item whose id matches. */
    private boolean cellHoldsAny(BlockPos cell, String block, java.util.function.Predicate<String> want) {
        if (!level().hasChunkAt(cell)
                || !BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString().equals(block))
            return false;
        var contents = Platform.contents(level(), cell);
        return contents != null && contents.stream().anyMatch(st -> !st.isEmpty() && want.test(idOf(st)));
    }

    /** The cell already stands as {@code block} and holds one of {@code items} inside it. */
    private boolean cellHolds(BlockPos cell, String block, String... items) {
        if (!level().hasChunkAt(cell)
                || !BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString().equals(block))
            return false;
        var contents = Platform.contents(level(), cell);
        if (contents == null) return false;
        for (ItemStack st : contents) for (String item : items) if (!st.isEmpty() && idOf(st).equals(item)) return true;
        return false;
    }

    /** Build site whose drop-fed charcoal is already on the ground (fit runs on later ticks too). */
    private String dropFedFor;
    private int sparkAttempts;

    /** A spark entity already hovering over this cell (the plate's or pool's spark). */
    private boolean sparkOver(BlockPos cell) {
        return !level().getEntitiesOfClass(net.minecraft.world.entity.Entity.class,
                new net.minecraft.world.phys.AABB(cell).inflate(1.5),
                e -> e.isAlive() && BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString()
                        .equals("botania:spark")).isEmpty();
    }

    /**
     * A powered terra plate finishes fed, not just standing: a spark placed on the plate and
     * one on its pool, like a player right-clicking each with a spark item — a spark is an
     * entity, so no layout cell can hold it. RUNNING while walking to a cell that still
     * needs its spark; FAILED (reason set) if a spark will not place.
     */
    private Status fitSparks(Goal.Build build) {
        if (dev.playertwo.core.blueprint.Blueprints.sparks(build) == 0) return Status.SUCCESS;
        // A terra mana supply is anchored on the standing plate, which is not one of its
        // placements: the plate's spark goes on the anchor cell itself.
        if (build.name().equals("terra mana supply") && !sparkOver(buildAnchor)) {
            if (count("botania:spark") == 0) { fail("I need a spark for the botania:terra_plate"); return Status.FAILED; }
            if (!walkTo(buildAnchor)) return Status.RUNNING;
            int before = count("botania:spark");
            useOn(buildAnchor, "botania:spark");
            dbg("build " + build.name() + ": spark on the botania:terra_plate at " + buildAnchor.toShortString()
                    + " (" + before + " -> " + count("botania:spark") + " carried, standing=" + sparkOver(buildAnchor) + ")");
            if (count("botania:spark") >= before && !sparkOver(buildAnchor) && ++sparkAttempts > 20) {
                fail("the spark would not place on the botania:terra_plate");
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        for (Goal.Placement pl : build.placements()) {
            if (!pl.item().equals("botania:terra_plate") && !pl.item().equals("botania:mana_pool")) continue;
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (sparkOver(cell)) continue;
            if (count("botania:spark") == 0) { fail("I need a spark for the " + pl.item()); return Status.FAILED; }
            if (!walkTo(cell)) return Status.RUNNING;
            int before = count("botania:spark");
            useOn(cell, "botania:spark");
            dbg("build " + build.name() + ": spark on the " + pl.item() + " at " + cell.toShortString()
                    + " (" + before + " -> " + count("botania:spark") + " carried, standing=" + sparkOver(cell) + ")");
            if (count("botania:spark") >= before && !sparkOver(cell) && ++sparkAttempts > 20) {
                fail("the spark would not place on the " + pl.item());
                return Status.FAILED;
            }
            return Status.RUNNING; // one spark a tick; the entity check above settles it
        }
        return Status.SUCCESS;
    }

    /**
     * A generator blueprint finishes working, not just standing: charcoal into each generator,
     * a capacitor into each Ender IO machine/generator, and charcoal drop-fed to a powered
     * Ars layout's sourcelink or a powered Botania layout's endoflames, from what the build
     * gathered. False (with the reason set) if a block refuses what it needs.
     */
    private boolean fitGeneratorExtras(Goal.Build build) {
        for (Goal.Placement pl : build.placements()) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (dev.playertwo.core.blueprint.Blueprints.CAPACITOR_BLOCKS.contains(pl.item())
                    && !cellHolds(cell, pl.item(), "enderio:basic_capacitor", "enderio:double_layer_capacitor", "enderio:octadic_capacitor")
                    && !installInto(cell, List.of(List.of("enderio:basic_capacitor", "enderio:double_layer_capacitor",
                            "enderio:octadic_capacitor")), pl.item(), true, false, List.of(), false))
                return false;
            if (dev.playertwo.core.blueprint.Blueprints.FUELLED_GENERATORS.contains(pl.item())
                    && !cellHolds(cell, pl.item(), "minecraft:coal", "minecraft:charcoal")) {
                int want = Math.min(dev.playertwo.core.blueprint.Blueprints.GENERATOR_CHARCOAL, count("minecraft:charcoal"));
                int in = want == 0 ? 0 : Platform.insert(level(), cell, new ItemStack(itemOf("minecraft:charcoal"), want));
                if (in == 0 && want > 0 && level().getBlockEntity(cell) instanceof net.minecraft.world.Container box)
                    for (int i = 0; i < box.getContainerSize() && in == 0; i++)
                        if (box.getItem(i).isEmpty() && box.canPlaceItem(i, new ItemStack(itemOf("minecraft:charcoal")))) {
                            box.setItem(i, new ItemStack(itemOf("minecraft:charcoal"), want));
                            box.setChanged(); in = want;
                        }
                if (in == 0 && want > 0 && Compat.putSaved(level().getBlockEntity(cell), "minecraft:charcoal", want, 0)) in = want;
                removeItems("minecraft:charcoal", in);
                dbg("build " + build.name() + ": fuelled " + pl.item() + " at " + cell.toShortString()
                        + " with " + in + " charcoal, holds " + Platform.contents(level(), cell));
                if (in == 0) { fail("the " + pl.item() + " took no charcoal"); return false; }
            }
            // A powered layout's slow consumers burn fuel dropped beside them, one piece at a
            // time: drop the gathered charcoal as single items they can take in turn, with the
            // same pickup delay the refuel order uses so we don't collect it straight back.
            // Once per site: this fit runs again on ticks where the build is still finishing
            // (walking to place a spark), and the charcoal is already on the ground then.
            int dropFed = dev.playertwo.core.blueprint.Blueprints.dropFedCharcoal(build);
            boolean consumer = pl.item().equals("ars_nouveau:volcanic_sourcelink")
                    || pl.item().equals("botania:endoflame");
            if (dropFed > 0 && consumer && !(buildAnchorKey + "@" + buildAnchor).equals(dropFedFor)) {
                long consumers = build.placements().stream().filter(q ->
                        q.item().equals("ars_nouveau:volcanic_sourcelink")
                                || q.item().equals("botania:endoflame")).count();
                int want = Math.min((int) (dropFed / Math.max(1, consumers)), count("minecraft:charcoal"));
                for (int i = 0; i < want; i++) {
                    ItemEntity ie = new ItemEntity(level(), cell.getX() + 0.5, cell.getY() + 0.5, cell.getZ() + 0.5,
                            new ItemStack(itemOf("minecraft:charcoal"), 1), 0, 0, 0);
                    ie.setPickUpDelay(32000);
                    level().addFreshEntity(ie);
                }
                removeItems("minecraft:charcoal", want);
                dbg("build " + build.name() + ": drop-fed " + want + " charcoal to the " + pl.item()
                        + " at " + cell.toShortString());
                if (pl.item().equals("ars_nouveau:volcanic_sourcelink")) dropFedFor = buildAnchorKey + "@" + buildAnchor;
            }
        }
        if (dev.playertwo.core.blueprint.Blueprints.dropFedCharcoal(build) > 0) dropFedFor = buildAnchorKey + "@" + buildAnchor;
        return true;
    }

    @Override
    public Map<String, Integer> remainingBuild(Goal.Build build) {
        ensureBuildAnchor(build);
        if (!level().hasChunkAt(buildAnchor)) return buildRemainingCache;
        if (buildFormed(build)) return buildRemainingCache = Map.of(); // its bricks are machine parts now, not missing
        Map<String, Integer> out = new TreeMap<>();
        // Drives with no cell fitted store nothing: one storage cell per such drive is gathered
        // with the build, less cells of another size already carried to fit instead (a carried
        // 1k counts through the brain's have-check against this total, as blocks do).
        int unfittedDrives = 0;
        for (Goal.Placement pl : build.placements())
            if (pl.item().equals("ae2:drive") && !cellHoldsAny(buildAnchor.offset(pl.x(), pl.y(), pl.z()),
                    "ae2:drive", id -> id.startsWith("ae2:") && id.contains("storage_cell"))) unfittedDrives++;
        int carriedOtherCells = inventory().entrySet().stream()
                .filter(e -> e.getKey().startsWith("ae2:") && e.getKey().contains("storage_cell")
                        && !e.getKey().equals("ae2:item_storage_cell_1k"))
                .mapToInt(Map.Entry::getValue).sum();
        if (unfittedDrives > carriedOtherCells)
            out.put("ae2:item_storage_cell_1k", unfittedDrives - carriedOtherCells);
        for (Goal.Placement pl : build.placements()) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            // A right block facing the wrong way needs turning, not another copy gathered.
            boolean reorientOnly = pl.exact() && BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString().equals(pl.item());
            if (level().hasChunkAt(cell) && !buildCellDone(cell, pl) && !reorientOnly) out.merge(pl.item(), 1, Integer::sum);
            // Fitted extras (generator charcoal, Ender IO capacitors) are gathered with the
            // blocks, unless the standing cell already holds them.
            if (dev.playertwo.core.blueprint.Blueprints.FUELLED_GENERATORS.contains(pl.item())
                    && !cellHolds(cell, pl.item(), "minecraft:coal", "minecraft:charcoal"))
                out.merge("minecraft:charcoal", dev.playertwo.core.blueprint.Blueprints.GENERATOR_CHARCOAL, Integer::sum);
            if (dev.playertwo.core.blueprint.Blueprints.CAPACITOR_BLOCKS.contains(pl.item())
                    && !cellHolds(cell, pl.item(), "enderio:basic_capacitor", "enderio:double_layer_capacitor", "enderio:octadic_capacitor"))
                out.merge("enderio:basic_capacitor", 1, Integer::sum);
            // A dry separator makes no oxygen: gather its water bucket unless it already
            // holds water (a bucket already carried is gathered-for by the count check).
            if (pl.item().equals("mekanism:electrolytic_separator")
                    && build.placements().stream().filter(q -> q.item().equals("mekanism:electrolytic_separator"))
                            .findFirst().filter(q -> q == pl).isPresent()
                    && Platform.tankContents(level(), cell).getOrDefault("minecraft:water", 0) == 0)
                out.merge("minecraft:water_bucket", 1, Integer::sum);
            // A washer rinses an ore's slurry in 5,000 mB: gather the buckets it is short.
            if (pl.item().equals("mekanism:chemical_washer")) {
                int have = Platform.tankContents(level(), cell).getOrDefault("minecraft:water", 0);
                if (have < 5000) out.merge("minecraft:water_bucket", (5000 - have + 999) / 1000, Integer::sum);
            }
            // The slurry chain's condensentrator vapourises a poured bucket of water.
            if (pl.item().equals("mekanism:rotary_condensentrator")
                    && build.placements().stream().anyMatch(q -> q.item().equals("mekanism:chemical_dissolution_chamber"))
                    && Platform.tankContents(level(), cell).getOrDefault("minecraft:water", 0) == 0)
                out.merge("minecraft:water_bucket", 1, Integer::sum);
            // A cold alloyer gathers its lava bucket with the blocks, unless already poured.
            if (pl.item().equals("tconstruct:scorched_alloyer")
                    && Platform.tankContents(level(), cell.below()).getOrDefault("minecraft:lava", 0) == 0)
                out.merge("minecraft:lava_bucket", 1, Integer::sum);
            // An ore laser base gathers its white lens, unless one is already fitted.
            if (pl.item().equals("industrialforegoing:ore_laser_base")
                    && !cellHoldsAny(cell, pl.item(), id -> id.startsWith("industrialforegoing:laser_lens")))
                out.merge("industrialforegoing:laser_lens15", 6, Integer::sum);
            // The latex line's unit gathers its water bucket, unless already poured.
            if (pl.item().equals("industrialforegoing:latex_processing_unit")
                    && build.placements().stream().anyMatch(q -> q.item().equals("mekanism:basic_mechanical_pipe"))
                    && Platform.tankContents(level(), cell).getOrDefault("minecraft:water", 0) == 0)
                out.merge("minecraft:water_bucket", 1, Integer::sum);
            // A stonework factory gathers both buckets, unless its tanks already hold them.
            if (pl.item().equals("industrialforegoing:material_stonework_factory")) {
                if (Platform.tankContents(level(), cell).getOrDefault("minecraft:water", 0) < 1000)
                    out.merge("minecraft:water_bucket", 1, Integer::sum);
                if (Platform.tankContents(level(), cell).getOrDefault("minecraft:lava", 0) < 1000)
                    out.merge("minecraft:lava_bucket", 1, Integer::sum);
            }
        }
        // The charcoal a powered layout drop-feeds is gathered with the blocks too; it is
        // spent at completion, so there is no standing cell to check — but once it is on the
        // ground the build must not gather it again while it finishes (placing sparks).
        int dropFed = dev.playertwo.core.blueprint.Blueprints.dropFedCharcoal(build);
        if (dropFed > 0 && !(buildAnchorKey + "@" + buildAnchor).equals(dropFedFor))
            out.merge("minecraft:charcoal", dropFed, Integer::sum);
        // A powered terra plate's sparks likewise, less any already hovering over the plate
        // or its pool.
        int sparks = dev.playertwo.core.blueprint.Blueprints.sparks(build);
        if (sparks > 0) {
            int standing = 0;
            if (build.name().equals("terra mana supply") && sparkOver(buildAnchor)) standing++;
            for (Goal.Placement pl : build.placements())
                if ((pl.item().equals("botania:terra_plate") || pl.item().equals("botania:mana_pool"))
                        && level().hasChunkAt(buildAnchor.offset(pl.x(), pl.y(), pl.z()))
                        && sparkOver(buildAnchor.offset(pl.x(), pl.y(), pl.z()))) standing++;
            if (sparks > standing) out.merge("botania:spark", sparks - standing, Integer::sum);
        }
        return buildRemainingCache = out;
    }

    @Override
    public Status build(Goal.Build build) {
        markWork();
        ensureBuildAnchor(build);
        if (stuckAbort()) { fail("I got stuck building the " + build.name()); return Status.FAILED; }
        // Placement has its own bounds below (rotate cells at 60 idle ticks, give up after
        // 2400 ticks with nothing placed, exit in 200): the generic watchdog aborting at 200
        // ticks of no movement is what killed shelters whose last cells were on the far side
        // of their own walls/roof (segment runs 50601101492, 50601452447, 50604109711,
        // 50604314677: most cells placed, then "I got stuck building the shelter").
        noteProgress();
        if (build.name().equals("shelter") && clearShelterSite()) return Status.RUNNING;
        List<Goal.Placement> left = new ArrayList<>();
        if (!buildFormed(build)) for (Goal.Placement pl : build.placements()) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (!level().hasChunkAt(cell) || !buildCellDone(cell, pl)) left.add(pl);
        }
        if (left.isEmpty() && build.finish() != null && !buildFormed(build)) {
            // Every brick is up; now hammer the marked cell into the machine it forms.
            Goal.Finish f = build.finish();
            BlockPos cell = buildAnchor.offset(f.x(), f.y(), f.z());
            if (count(f.tool()) == 0) { fail("I need " + f.tool() + " to form the " + build.name()); return Status.FAILED; }
            if (!walkTo(cell)) return Status.RUNNING;
            if (++buildFormAttempts > 20) { fail("hammering the " + build.name() + " didn't form it"); return Status.FAILED; }
            dbg("build " + build.name() + ": forming with " + f.tool() + " at " + cell.toShortString());
            useOn(cell, f.tool(), net.minecraft.core.Direction.byName(f.face()));
            return Status.RUNNING;
        }
        if (left.isEmpty()) {
            // A declared structure is built only when its formed pattern reads back as
            // declared; placed cells alone are regular building, not a formed structure.
            String mismatch = formedMismatch(build);
            if (mismatch != null) {
                event("build", "build", "not-formed", buildAnchor, build.name() + ": " + mismatch);
                fail("the " + build.name() + " did not form: " + mismatch);
                return Status.FAILED;
            }
            if (!build.formed().isEmpty() && !(build.name() + "@" + buildAnchor).equals(formVerifiedFor)) {
                formVerifiedFor = build.name() + "@" + buildAnchor;
                dbg("build " + build.name() + ": formed pattern verified (" + build.formed().size() + " cells)");
            }
            // The shelter chest is storage from the moment it stands: remember it, and put
            // surplus away in it before reporting done, so later work fetches from it instead
            // of gathering again. A full or unreachable chest never blocks the shelter itself.
            if (build.name().equals("shelter") && !buildDeposited) {
                BlockPos chest = buildAnchor.offset(-1, 0, -1);
                if (Containers.isStorage(level(), chest)) {
                    Containers.observe(level(), chest, me.ownerId());
                    if (!surplus().isEmpty() && ++buildDepositTicks <= 600) {
                        logistics.unloadAt(chest);
                        if (logistics.unload() == Status.RUNNING) return Status.RUNNING;
                        Containers.observe(level(), chest, me.ownerId());
                    }
                    registerPoi(dev.playertwo.core.work.Pois.Kind.STORAGE, "shelter chest", chest, 8, "");
                    dbg("shelter chest at " + chest.toShortString() + " is storage: " + Containers.counts(level(), chest));
                }
                buildDeposited = true;
            }
            // Built around ourselves (a shelter): step out before reporting done, or the next
            // job treats the roof as being underground and mines through it instead of using
            // the doorway. South is where the shelter's doorway is; giving up after 10 s still
            // counts as built.
            int maxZ = build.placements().stream().mapToInt(Goal.Placement::z).max().orElse(0);
            int maxX = build.placements().stream().mapToInt(pl -> Math.abs(pl.x())).max().orElse(0);
            BlockPos feet = me.blockPosition();
            boolean inside = Math.abs(feet.getX() - buildAnchor.getX()) <= maxX && Math.abs(feet.getZ() - buildAnchor.getZ()) <= maxZ
                    && feet.getY() >= buildAnchor.getY() && feet.getY() <= buildAnchor.getY() + 1
                    && !level().getBlockState(feet.above(2)).getCollisionShape(level(), feet.above(2)).isEmpty();
            if (inside && ++buildExitTicks <= 200) {
                travelNav(buildAnchor.offset(0, 0, maxZ + 2)); // goto the doorway side, through unified navigation
                return Status.RUNNING;
            }
            // Fuel first: a vibration chamber must burn before its controller can boot.
            if (!fitGeneratorExtras(build)) return Status.FAILED;
            Status sparks = fitSparks(build);
            if (sparks != Status.SUCCESS) return sparks;
            // A controller network is not built until the controller comes online: it boots
            // for some ticks after the last block lands, and unloading into it before then
            // finds every container full. Wait for it, bounded, instead of reporting done.
            for (Goal.Placement pl : build.placements()) {
                if (!pl.item().equals("ae2:controller")) continue;
                BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
                String state = null;
                for (var prop : level().getBlockState(cell).getProperties())
                    if (prop.getName().equals("state")) state = propName(level().getBlockState(cell), prop);
                if (state != null && !state.equals("online")) {
                    if (++buildFormAttempts > 200) {
                        fail("the me controller didn't come online (" + state + ")");
                        return Status.FAILED;
                    }
                    return Status.RUNNING;
                }
            }
            linkSourceRelay(build);
            fitStorageCell(build);
            fitPatterns(build);
            if (!fitSideConfigs(build)) return Status.FAILED;
            if (!fitSeparatorWater(build)) return Status.FAILED;
            if (!fitAlloyerHeat(build)) return Status.FAILED;
            if (!fitIndustrialForegoing(build)) return Status.FAILED;
            buildAnchor = null; buildAnchorKey = null;
            nearbyUntil = 0; // what we just built is a station now: look again before planning
            return Status.SUCCESS;
        }
        // Place (or clear, for an exact cell) the first unfinished cell within reach, in layout
        // order among those in reach: walls before roof, portal sides before its bottom row.
        // Fluid goes in last (nightly #139): water poured into a half-built channel flows into
        // the work area and traps the builder before the remaining channel cells are placed.
        boolean solidsLeft = left.stream().anyMatch(pl -> !pl.item().equals("minecraft:water_bucket"));
        for (Goal.Placement pl : left) {
            if (solidsLeft && pl.item().equals("minecraft:water_bucket")) continue;
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (!level().hasChunkAt(cell)) continue;
            Vec3 c = Vec3.atCenterOf(cell);
            // A sunk ring (a blood altar's tiers 4-5 sit three and four below the anchor)
            // is worked from the surface above it, as the tier 3 ring two below already
            // is: at arm's reach the companion would have to trench beside every rune.
            double reachSq = pl.y() <= -3 ? 36.0 : REACH_SQ;
            if (me.getEyePosition().distanceToSqr(c) > reachSq) continue;
            if (new net.minecraft.world.phys.AABB(cell).intersects(me.getBoundingBox())) continue; // not into our own feet
            me.getLookControl().setLookAt(c.x, c.y, c.z);
            BlockState st = level().getBlockState(cell);
            if (pl.exact() && BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString().equals(pl.item())) {
                // The right block facing the wrong way (a saw sideways chops instead of cutting): turn it, keep its contents.
                if (!mayChange(cell)) { fail("I'm not allowed to build at " + cell.toShortString()); return Status.FAILED; }
                me.getNavigation().stop(); me.swing(InteractionHand.MAIN_HAND);
                level().setBlock(cell, withState(st, pl.state()), 3);
                nearbyUntil = 0; // a turned machine is a working station now: look again before planning
                buildIdleTicks = 0;
                return Status.RUNNING;
            }
            if (pl.exact() && !isAe2Part(pl.item()) && !st.isAir() && !st.canBeReplaced()) {
                if (!removable(cell)) { fail("there's a " + blockName(cell) + " in the way at " + cell.toShortString()); return Status.FAILED; }
                me.getNavigation().stop();
                if (mineCell(cell)) { absorbFresh(new net.minecraft.world.phys.AABB(cell).inflate(3.0)); buildNoPlaceTicks = 0; buildSkipUntil.clear(); }
                buildIdleTicks = 0;
                return Status.RUNNING;
            }
            if (count(pl.item()) == 0) { fail("I need " + pl.item() + " to build the " + build.name()); return Status.FAILED; }
            if (!mayChange(cell)) { fail("I'm not allowed to build at " + cell.toShortString()); return Status.FAILED; }
            if (isAe2Part(pl.item())) {
                // An AE2 part is clicked into place as a player places it, never set down as a
                // block: a cable onto the face of the AE2 block or cable bus it connects to
                // (the controller first, then a cable bus already standing, then any other AE2
                // block — clicking the floor placed a part that left storage unreachable,
                // arena-proven), a terminal onto its cable bus's named face. A bus already in
                // the cell holding only other parts takes the cable into its centre the same
                // way; a bus holding a different cable is named and left alone.
                String here = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
                String tag = here.equals("ae2:cable_bus") ? Compat.savedTag(level().getBlockEntity(cell)) : "";
                BlockPos host = null; net.minecraft.core.Direction face = null;
                if (!isAe2Cable(pl.item())) {
                    if (!here.equals("ae2:cable_bus")) continue; // its cable places first; other cells meanwhile
                    host = cell;
                    face = net.minecraft.core.Direction.byName(pl.facing());
                    if (face == null) face = net.minecraft.core.Direction.SOUTH;
                } else if (here.equals("ae2:cable_bus")) {
                    var m = java.util.regex.Pattern.compile("id:\"(ae2:[a-z0-9_]*_cable)\"").matcher(tag);
                    if (m.find()) {
                        fail("the cable bus at " + cell.toShortString() + " already holds " + m.group(1)
                                + ", not " + pl.item());
                        return Status.FAILED;
                    }
                    host = cell; face = net.minecraft.core.Direction.UP;
                } else if (!st.isAir() && !st.canBeReplaced()) {
                    if (!removable(cell)) { fail("there's a " + blockName(cell) + " in the way at " + cell.toShortString()); return Status.FAILED; }
                    me.getNavigation().stop();
                    if (mineCell(cell)) absorbFresh(new net.minecraft.world.phys.AABB(cell).inflate(3.0));
                    buildIdleTicks = 0;
                    return Status.RUNNING;
                } else {
                    for (String want : new String[] {"ae2:controller", "ae2:cable_bus", null}) {
                        for (var dir : new net.minecraft.core.Direction[] {
                                net.minecraft.core.Direction.DOWN, net.minecraft.core.Direction.EAST,
                                net.minecraft.core.Direction.WEST, net.minecraft.core.Direction.NORTH,
                                net.minecraft.core.Direction.SOUTH, net.minecraft.core.Direction.UP}) {
                            BlockPos n = cell.relative(dir);
                            String nid = BuiltInRegistries.BLOCK.getKey(level().getBlockState(n).getBlock()).toString();
                            if (want == null ? nid.startsWith("ae2:") : nid.equals(want)) {
                                host = n; face = dir.getOpposite(); break;
                            }
                        }
                        if (host != null) break;
                    }
                    if (host == null) continue; // what it connects to is not standing yet; other cells place meanwhile
                }
                String attemptKey = buildAnchor + "|" + cell + "|" + pl.item();
                if (ae2PartAttempts.merge(attemptKey, 1, Integer::sum) > 20) {
                    fail("the " + pl.item() + " won't go on at " + cell.toShortString()
                            + " (bus holds " + tag + ")");
                    return Status.FAILED;
                }
                me.getNavigation().stop();
                useOn(host, pl.item(), face,
                        !BuiltInRegistries.BLOCK.getKey(level().getBlockState(host).getBlock())
                                .toString().equals("ae2:cable_bus")); // takes the part out of our inventory itself
                dbg("built cell " + cell.toShortString() + " " + level().getBlockState(cell)
                        + " (" + pl.item() + " clicked onto " + host.toShortString() + " " + face
                        + ", bus holds " + Compat.savedTag(level().getBlockEntity(cell)) + ")");
                nearbyUntil = 0;
                buildIdleTicks = 0; buildTarget = null; buildBestDist = Double.MAX_VALUE;
                return Status.RUNNING;
            }
            boolean pourWater = pl.item().equals("minecraft:water_bucket");
            Block block = pourWater ? net.minecraft.world.level.block.Blocks.WATER
                    : BuiltInRegistries.BLOCK.get(Compat.id(pl.item()));
            if (block == net.minecraft.world.level.block.Blocks.AIR) { fail(pl.item() + " isn't a block I can place"); return Status.FAILED; }
            me.getNavigation().stop();
            me.swing(InteractionHand.MAIN_HAND);
            if (pourWater) {
                level().setBlock(cell, block.defaultBlockState(), 3);
                removeItems(pl.item(), 1);
            } else if (!placeCell(cell, pl.item(), pl.state())) {
                // Support/shape refusal: another cell may place meanwhile; the
                // named reason stands if no cell can.
                buildSkipUntil.put(cell.immutable(), me.tickCount + 200);
                return Status.RUNNING;
            } else if (block instanceof net.minecraft.world.level.block.BedBlock) {
                me.setRespawnBed((net.minecraft.server.level.ServerLevel) level(), cell);
                dbg("shelter bed placed at " + cell.toShortString() + ": respawn point set");
                say("Bed placed; I'll respawn here if I die.");
            }
            if (pl.item().equals("minecraft:chest")) {
                Containers.observe(level(), cell, me.ownerId());
                dbg("shelter chest placed at " + cell.toShortString());
            }
            buildIdleTicks = 0; buildNoPlaceTicks = 0; buildTargetTicks = 0; buildTarget = null; buildBestDist = Double.MAX_VALUE;
            buildSkipUntil.clear();
            if (cell.equals(approachTarget)) completeApproach();
            dbg("built cell " + cell.toShortString() + " " + level().getBlockState(cell));
            nearbyUntil = 0; // what we just built is a station the next plan must see, not a stale scan
            if (pourWater) giveItem("minecraft:bucket", 1); // the emptied bucket comes back
            return Status.RUNNING;
        }
        // Nothing placeable from here: get within reach of an unfinished cell (or out of it).
        // The nearest cell, not the first in layout order: after gathering, the companion is
        // rarely at the anchor, and the layout-first corner can be on the far side of the
        // walls/roof it just placed while another cell is a step away. A cell that makes no
        // progress is skipped for a while and another is tried; walking that cannot reach a
        // cell at all falls back to the dig/bridge/pillar approach gathering uses, instead of
        // walking into its own shelter until the watchdog gives up.
        // Travelling back to the site after gathering far away is not "no progress": the
        // bound only counts near the anchor. Counting the return leg failed the shelter at
        // -22,62,5 in a lake west of spawn while it was still swimming home (run 50613353128).
        // Swimming home through a lake below the site is travel, not wedging: counting it
        // failed the shelter while still in the water under the cliff (run 50665843862).
        if (me.isInWater() || me.blockPosition().distSqr(buildAnchor) > 24 * 24) buildNoPlaceTicks = 0;
        if (!me.isInWater() && me.blockPosition().distSqr(buildAnchor) <= 24 * 24 && ++buildNoPlaceTicks > 2400) {
            event("build", "build", "give-up", buildTarget, "no cell placed for 2400 ticks near anchor " + buildAnchor.toShortString());
            if (build.name().equals("shelter")) badShelterAnchors.add(buildAnchor.immutable()); // retry re-sites, not same unreachable spot (run 50700834505)
            fail("I can't reach where the " + build.name() + " goes"
                    + (buildTarget == null ? "" : " at " + buildTarget.toShortString()));
            buildNoPlaceTicks = 0; buildIdleTicks = 0; buildTargetTicks = 0; // a brain retry gets a fresh bound
            return Status.FAILED;
        }
        if (restocking && restock()) return Status.RUNNING; // approach asked for blocks to place
        // Gathering can take the companion far from the site; walk back to the anchor as one
        // stable travel target first. Rotating between cells every 60 ticks kept resetting
        // travel's progress/teleport fallback and stopped its navigation, so the return leg
        // wedged 40 blocks out (segment run 50605753480, stuck at 0,65,49 for the whole bound).
        if (me.blockPosition().distSqr(buildAnchor) > 24 * 24) { travel(buildAnchor); return Status.RUNNING; }
        List<BlockPos> cells = new ArrayList<>();
        for (Goal.Placement pl : left) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (level().hasChunkAt(cell)) cells.add(cell);
        }
        if (approachTarget != null && !cells.contains(approachTarget)) clearApproach("build target no longer needed");
        buildSkipUntil.values().removeIf(t -> t < me.tickCount);
        List<BlockPos> open = cells.stream()
                .filter(cell -> !buildSkipUntil.containsKey(cell)
                        && skipUntil.getOrDefault(cell, 0) < me.tickCount
                        // A cell our own body occupies can't be placed from here; stepping aside
                        // for it while other cells wait oscillated on a shelter roof for the whole
                        // bound (segment run 50605431534). Only step aside when it's all that's left.
                        && !new net.minecraft.world.phys.AABB(cell).intersects(me.getBoundingBox()))
                .toList();
        if (open.isEmpty()) { // every cell wedged once (or under our feet): forget the skips and go round again
            buildSkipUntil.clear();
            cells.forEach(skipUntil::remove);
            open = cells;
        }
        BlockPos cell = open.stream()
                .min(Comparator.comparingDouble(p -> me.getEyePosition().distanceToSqr(Vec3.atCenterOf(p))))
                .orElse(cells.isEmpty() ? buildAnchor : cells.get(0));
        if (new net.minecraft.world.phys.AABB(cell).intersects(me.getBoundingBox())) {
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos side = me.blockPosition().relative(dir);
                if (open(side) && open(side.above()) && !level().getBlockState(side.below()).getCollisionShape(level(), side.below()).isEmpty()) {
                    me.getNavigation().stop();
                    me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY(), side.getZ() + 0.5, 0.8);
                    return Status.RUNNING;
                }
            }
            // Boxed in by the structure itself (fell into a sunk ring's centre hole, the
            // terra plate base: every side cell is a placed block, so no same-level
            // sidestep exists): navigate out of the footprint at anchor height through
            // unified navigation (step/pillar over the ring), then place the centre
            // from outside. Skipping the cell here looped to the no-place bound
            // (botania run 51595613010: 8 base cells placed, centre+plate left,
            // companion standing in the centre cell for 2400 ticks).
            int minX = build.placements().stream().mapToInt(Goal.Placement::x).min().orElse(0);
            int maxX = build.placements().stream().mapToInt(Goal.Placement::x).max().orElse(0);
            int minZ = build.placements().stream().mapToInt(Goal.Placement::z).min().orElse(0);
            int maxZ = build.placements().stream().mapToInt(Goal.Placement::z).max().orElse(0);
            BlockPos feet = me.blockPosition();
            BlockPos exit = java.util.stream.Stream.of(
                    buildAnchor.offset(minX - 2, 0, feet.getZ() - buildAnchor.getZ()),
                    buildAnchor.offset(maxX + 2, 0, feet.getZ() - buildAnchor.getZ()),
                    buildAnchor.offset(feet.getX() - buildAnchor.getX(), 0, minZ - 2),
                    buildAnchor.offset(feet.getX() - buildAnchor.getX(), 0, maxZ + 2))
                .min(Comparator.comparingDouble(feet::distSqr)).orElse(buildAnchor);
            dbg("build " + build.name() + ": standing in remaining cell " + cell.toShortString()
                    + ", navigating out of the footprint to " + exit.toShortString());
            travelNav(exit);
            return Status.RUNNING;
        }
        Vec3 c = Vec3.atCenterOf(cell);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        double dist = me.getEyePosition().distanceToSqr(c);
        if (!cell.equals(buildTarget)) { buildTarget = cell.immutable(); buildBestDist = Double.MAX_VALUE; buildIdleTicks = 0; buildTargetTicks = 0; buildSidesteps = 0; }
        boolean approaching = cell.equals(approachTarget) && approachNodes != null;
        // Same target too long without placing anything, however the distance wiggles: rotate.
        if (++buildTargetTicks > 300 && !approaching) buildIdleTicks = 61;
        if (dist < buildBestDist - 0.25) { buildBestDist = dist; if (buildTargetTicks <= 300) buildIdleTicks = 0; }
        else if (++buildIdleTicks > 40 && buildSidesteps < 3 && buildIdleTicks % 40 == 1 && !approaching) {
            // Wedged against the structure being built: step sideways to open ground,
            // then let pathing try again from there (dev arena runs 50910470689/50914411827).
            for (var dir : new net.minecraft.core.Direction[] {
                    net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.SOUTH,
                    net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.WEST}) {
                BlockPos side = me.blockPosition().relative(dir);
                if (open(side) && open(side.above())
                        && !level().getBlockState(side.below()).getCollisionShape(level(), side.below()).isEmpty()) {
                    buildSidesteps++;
                    dbg("build " + build.name() + ": wedged at " + me.blockPosition().toShortString()
                            + " heading for " + cell.toShortString() + ", sidestepping " + dir);
                    me.getNavigation().stop();
                    me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY(), side.getZ() + 0.5, 1.0);
                    return Status.RUNNING;
                }
            }
        }
        if (++buildIdleTicks > 60 && !approaching) {
            // Walking isn't closing (fell below the site, cliff foot): dig/bridge/pillar to
            // this cell before rotating to another -- rotating through the same four cells
            // until the no-place bound failed the shelter (foundation run 50650212777).
            if (!cell.equals(approachTarget) && (me.onGround() || me.isInWater())) {
                event("build", "build", "approach", cell, "no walking progress toward cell, anchor=" + buildAnchor.toShortString());
                startApproach(cell, true);
                if (cell.equals(approachTarget) && approachNodes != null) { buildIdleTicks = 0; return Status.RUNNING; }
            }
            event("build", "build", "rotate-cell", cell, "no progress, trying another cell");
            dbg("build " + build.name() + ": no progress toward " + cell.toShortString() + ", trying another cell");
            buildSkipUntil.put(cell.immutable(), me.tickCount + 600);
            if (cell.equals(approachTarget)) clearApproach("build cell no progress, trying another");
            me.getNavigation().stop();
            buildTarget = null; buildIdleTicks = 0; buildTargetTicks = 0;
            return Status.RUNNING;
        }
        if (dist > 24 * 24) { travel(cell); return Status.RUNNING; }
        gotoWithinReach(cell); // walk/dig/bridge/pillar/swim to the cell, escalation inside the component
        return Status.RUNNING;
    }

    /**
     * Quantified crop production for a Gather step: harvest ripe {@code src} crop,
     * plant its seed (obtained by the planner) on farmland / tilled waterside soil,
     * wait for ripening, until {@code want} more of {@code item} are carried.
     * One source in the planner's cost order, not a vague farm order.
     */
    private Status growStep(Source src, String item, int want) {
        if (approachDrops()) return Status.RUNNING;
        Block cropBlock = BuiltInRegistries.BLOCK.get(Compat.id(src.id()));
        int have = count(item) - jobBaseline;
        BlockPos c = me.blockPosition();
        BlockPos ripe = null; int growing = 0; int maxAge = -1; double bestD = Double.MAX_VALUE;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -SCAN_RADIUS; x <= SCAN_RADIUS; x++) for (int y = -4; y <= 4; y++) for (int z = -SCAN_RADIUS; z <= SCAN_RADIUS; z++) {
            m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
            var st = level().getBlockState(m);
            if (!st.is(cropBlock)) continue;
            if (KnowledgeLoader.ripe(st)) {
                double d = x * x + y * y + z * z;
                if (d < bestD) { bestD = d; ripe = m.immutable(); }
            } else { growing++;
                maxAge = Math.max(maxAge, KnowledgeLoader.ageValue(st)); }
        }
        if (ripe != null) {
            if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(ripe)) > REACH_SQ) { gotoWithinReach(ripe); return Status.RUNNING; }
            me.getNavigation().stop(); me.swing(InteractionHand.MAIN_HAND);
            fakePlayer().gameMode.destroyBlock(ripe);
            absorbFresh(new net.minecraft.world.phys.AABB(ripe).inflate(3.0));
            // Replant the same plot while more are still wanted and a seed is carried.
            var seedItem = BuiltInRegistries.ITEM.get(Compat.id(src.tool()));
            if (have + 1 < want && !me.inventory.removeItemType(seedItem, 1).isEmpty())
                level().setBlock(ripe, cropBlock.defaultBlockState(), 3);
            event("grow", "growStep", "harvest", ripe, src.id() + " want=" + want);
            return Status.RUNNING;
        }
        // Crops do not grow in darkness (brightness < 9): an underground plot
        // sat unripe for the whole cap (wheat arena run 51451851219, y=-60,
        // no light). Light the plot with a carried torch, like a player.
        if (level().getMaxLocalRawBrightness(c) < 9 && count("minecraft:torch") > 0) {
            for (BlockPos q : BlockPos.betweenClosed(c.offset(-2, -1, -2), c.offset(2, 0, 2))) {
                if (!level().getBlockState(q).isAir()) continue;
                var below = level().getBlockState(q.below());
                if (below.isAir() || below.is(net.minecraft.world.level.block.Blocks.FARMLAND)) continue;
                level().setBlock(q, net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState(), 3);
                removeItems("minecraft:torch", 1);
                event("grow", "growStep", "torch", q, "light plot for " + item);
                break;
            }
        }
        // Bonemeal carried is used on the growing crop, like a player: random
        // ticks do not advance crops in arena chunks (age 0 after 3600 ticks
        // at randomTickSpeed 2000, run 51467344406), and waiting is not proof.
        if (growing > 0 && count("minecraft:bone_meal") > 0) {
            for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
                BlockPos q = c.offset(x, 0, z);
                var st = level().getBlockState(q);
                if (!st.is(cropBlock)) continue;
                if (st.getBlock() instanceof net.minecraft.world.level.block.BonemealableBlock bb
                        && !KnowledgeLoader.ripe(st)) {
                    bb.performBonemeal((net.minecraft.server.level.ServerLevel) level(), level().random, q, st);
                    int age = KnowledgeLoader.ageValue(level().getBlockState(q));
                    removeItems("minecraft:bone_meal", 1);
                    event("grow", "growStep", "bonemeal", q, src.id() + " age=" + age);
                    return Status.RUNNING;
                }
            }
        }
        if (have + growing >= want) { patient(); pendingAbort = false;
            if (me.tickCount % 400 == 0) event("grow", "growStep", "wait", c,
                    src.id() + " growing=" + growing + " maxAge=" + maxAge + " light=" + level().getMaxLocalRawBrightness(c)
                    + " want=" + want + " have=" + have
                    + " below=" + level().getBlockState(c.below()).getBlock()
                    + " moisture=" + level().getBlockState(c.offset(1, -1, 0)).getOptionalValue(net.minecraft.world.level.block.FarmBlock.MOISTURE).orElse(-1));
            return Status.RUNNING; } // planted enough: waiting for ripening is the work
        int seedSlot = me.inventory.find(st -> idOf(st).equals(src.tool()));
        if (seedSlot < 0) { endJob(); fail("I need " + src.tool() + " to grow " + item); return Status.FAILED; }
        // Nearest plantable plot: first-in-scan-order sent it 7 blocks to a cell it
        // then stalled reaching, watchdog abort x8, seeds intact (run 51269975405).
        BlockPos plot = null; double plotD = Double.MAX_VALUE;
        for (int x = -8; x <= 8; x++) for (int z = -8; z <= 8; z++) for (int y = -2; y <= 2; y++) {
            BlockPos q = c.offset(x, y, z);
            // Never plant at/under our own feet: the crop is trampled and the
            // seed recovered, then the watchdog aborts the wait (wheat arena
            // run 51450191816: plant 2,-60,5 at own cell, seeds still 3).
            if (q.above().equals(c) || q.equals(c.below())) continue;
            var below = level().getBlockState(q);
            if (!level().getBlockState(q.above()).isAir()) continue;
            boolean ok = cropBlock.defaultBlockState().canSurvive(level(), q.above())
                    || cropBlock instanceof net.minecraft.world.level.block.CropBlock
                    && below.is(net.minecraft.tags.BlockTags.DIRT)
                    && me.inventory.find(st -> idOf(st).endsWith("_hoe")) >= 0 && nearWater(q);
            // Prefer the waterside plot over the nearest grass: dry farmland
            // (moisture 0) grows so slowly the crop sat at age 0 for the whole
            // cap (wheat arena run 51460963386). Score by water distance first.
            int waterDist = 99;
            for (int wx = -4; wx <= 4; wx++) for (int wz = -4; wz <= 4; wz++)
                if (!level().getFluidState(q.offset(wx, 0, wz)).isEmpty()
                        || !level().getFluidState(q.offset(wx, 1, wz)).isEmpty())
                    waterDist = Math.min(waterDist, Math.abs(wx) + Math.abs(wz));
            double d = waterDist * 100.0 + q.distSqr(c);
            if (ok && d < plotD) { plotD = d; plot = q; }
        }
        if (plot == null) { endJob(); fail("nowhere to plant " + src.tool() + " (farmland or waterside soil and a hoe)"); return Status.FAILED; }
        if (me.blockPosition().distSqr(plot) > 9) { gotoWithinReach(plot.above()); return Status.RUNNING; }
        if (cropBlock instanceof net.minecraft.world.level.block.CropBlock
                && !level().getBlockState(plot).is(net.minecraft.world.level.block.Blocks.FARMLAND))
            level().setBlock(plot, net.minecraft.world.level.block.Blocks.FARMLAND.defaultBlockState(), 3);
        me.inventory.getItem(seedSlot).shrink(1);
        level().setBlock(plot.above(), cropBlock.defaultBlockState(), 3);
        registerPoi(dev.playertwo.core.work.Pois.Kind.FARM, "crops", plot, 16, src.tool());
        event("grow", "growStep", "plant", plot.above(), src.tool() + " want=" + want);
        return Status.RUNNING;
    }

    /**
     * Use the consumed item (src.tool) on a living thing or a fluid source: milk a cow with a bucket, fill a bucket from water.
     * Animals go through the real interaction, so modded entities with their own right-click behaviour work too.
     */
    private Status interactStep(Source src, String item) {
        var rl = Compat.id(src.id());
        var toolItem = BuiltInRegistries.ITEM.get(Compat.id(src.tool()));
        int slot = me.inventory.find(s -> s.is(toolItem));
        if (slot < 0) { endJob(); fail("I need a " + src.tool()); return Status.FAILED; }
        if (BuiltInRegistries.ENTITY_TYPE.containsKey(rl) && !BuiltInRegistries.BLOCK.containsKey(rl)) {
            // Variant acceptance: any species/block variant registered as an
            // interact source for this item+tool satisfies the step (bee nest
            // planned, beehive in sight must not search away, run 51564598021;
            // cow planned, goat in sight likewise).
            var variantTypes = new java.util.HashSet<net.minecraft.world.entity.EntityType<?>>();
            for (Source o : KnowledgeLoader.KNOWLEDGE.sourcesFor(item))
                if (o.kind() == Source.Kind.INTERACT && java.util.Objects.equals(o.tool(), src.tool())
                        && BuiltInRegistries.ENTITY_TYPE.containsKey(Compat.id(o.id()))
                        && !BuiltInRegistries.BLOCK.containsKey(Compat.id(o.id())))
                    variantTypes.add(BuiltInRegistries.ENTITY_TYPE.get(Compat.id(o.id())));
            var near = level().getEntitiesOfClass(LivingEntity.class, me.getBoundingBox().inflate(SCAN_RADIUS),
                    e -> variantTypes.contains(e.getType()) && e.isAlive()
                            && !(e instanceof net.minecraft.world.entity.Shearable sh && !sh.readyForShearing()));
            if (near.isEmpty()) return searchStep(src, true);
            near.sort(java.util.Comparator.comparingDouble(me::distanceToSqr));
            var animal = near.get(0);
            if (me.distanceToSqr(animal) > 9.0) { gotoEntity(animal); return Status.RUNNING; } // same 3-block reach candidates below use
            me.getNavigation().stop();
            ServerPlayer fake = fakePlayer();
            fake.setPos(me.getX(), me.getY(), me.getZ());
            // Try ready candidates in reach order: one not-ready animal
            // (shorn sheep, dry cow variant) must not fail the whole step
            // while another beside it would give.
            for (var candidate : near) {
                if (me.distanceToSqr(candidate) > 9.0) break;
                ItemStack held = Compat.copyWithCount(me.inventory.getItem(slot), 1);
                fake.setItemInHand(InteractionHand.MAIN_HAND, held);
                var result = candidate.interact(fake, InteractionHand.MAIN_HAND);
                if (!result.consumesAction()) continue;
                me.swing(InteractionHand.MAIN_HAND);
                me.inventory.removeItem(slot, 1);
                ItemStack out = fake.getItemInHand(InteractionHand.MAIN_HAND);
                fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                // Retained tool comes back in hand (shears, with wear);
                // transformed tool is the output (milk bucket); drops on
                // the ground (wool) are collected by this step, not left.
                if (!out.isEmpty()) keepOrDrop(out);
                else if (src.toolConsumed()) keepOrDrop(stackOf(item, 1));
                absorbFresh(candidate.getBoundingBox().inflate(3.0));
                event("gather", "interactStep", "entity-use", candidate.blockPosition(),
                        src.id() + " with " + src.tool() + " consumed=" + src.toolConsumed());
                return Status.RUNNING;
            }
            fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            return searchStep(src, true); // none ready here: search/dwell for more, recorded by search legs
        }
        // Block interact: fluid source blocks are bucketed (block disappears,
        // container fills); any other block is right-clicked with the tool
        // through the real interaction (hive + bottle/shears, modded blocks).
        boolean fluidBlock = !BuiltInRegistries.BLOCK.get(rl).defaultBlockState().getFluidState().isEmpty();
        if (target != null && fluidBlock && !level().getBlockState(target).getFluidState().isSource()) target = null;
        if (target == null) {
            if (--scanCooldown > 0) { if (searchLegTarget != null) return searchStep(src, false); return Status.RUNNING; }
            scanCooldown = 20;
            var variantBlocks = new java.util.HashSet<Block>();
            for (Source o : KnowledgeLoader.KNOWLEDGE.sourcesFor(item))
                if (o.kind() == Source.Kind.INTERACT && java.util.Objects.equals(o.tool(), src.tool())
                        && BuiltInRegistries.BLOCK.containsKey(Compat.id(o.id())))
                    variantBlocks.add(BuiltInRegistries.BLOCK.get(Compat.id(o.id())));
            if (variantBlocks.isEmpty()) variantBlocks.add(BuiltInRegistries.BLOCK.get(rl));
            target = findBlock(variantBlocks);
            while (target != null && fluidBlock && !level().getBlockState(target).getFluidState().isSource()) { skipUntil.put(target, me.tickCount + 600); target = findBlock(variantBlocks); }
            if (target == null) return searchStep(src, false);
        }
        if (!fluidBlock) {
            if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(target)) > REACH_SQ) {
                gotoWithinReach(target);
                return Status.RUNNING;
            }
            int before = count(item);
            useOn(target, src.tool());
            absorbFresh(new net.minecraft.world.phys.AABB(target).inflate(3.0));
            event("gather", "interactStep", "block-use", target, src.id() + " with " + src.tool());
            if (count(item) <= before) {
                String why = src.id() + " gave no " + item + " with " + src.tool() + " (not ready?)";
                target = null; endJob(); fail(why); return Status.FAILED;
            }
            target = null;
            return Status.RUNNING;
        }
        if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(target)) > REACH_SQ) {
            // Lava is bucketed from beside it, never by walking into it.
            BlockPos stand = target;
            if (level().getBlockState(target).getFluidState().is(net.minecraft.world.level.material.Fluids.LAVA)) {
                stand = null;
                for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    BlockPos p = target.relative(d);
                    if (level().getBlockState(p).isAir() && level().getBlockState(p.above()).isAir()
                            && !level().getBlockState(p.below()).isAir()
                            && level().getBlockState(p.below()).getFluidState().isEmpty()
                            && (stand == null || p.distSqr(me.blockPosition()) < stand.distSqr(me.blockPosition())))
                        stand = p.immutable();
                }
                if (stand == null) { skipUntil.put(target, me.tickCount + 600); target = null; return Status.RUNNING; }
            }
            travelNav(stand);
            return Status.RUNNING;
        }
        me.getNavigation().stop(); me.swing(InteractionHand.MAIN_HAND);
        level().setBlock(target, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
        me.inventory.removeItem(slot, 1);
        keepOrDrop(stackOf(item, 1));
        target = null;
        return Status.RUNNING;
    }

    private final Map<Integer, Integer> skipDropUntil = new HashMap<>();
    private int dropTargetId = -1, dropProgressTick;
    private double dropBestDist;

    /** Walk to loose items nearby (our own mining drops land a few blocks away); skips drops we can't reach or take. */
    boolean approachDrops() {
        if (!me.onGround() && !me.isInWater()) return false;
        skipDropUntil.values().removeIf(t -> t < me.tickCount);
        List<ItemEntity> drops = level().getEntitiesOfClass(ItemEntity.class, me.getBoundingBox().inflate(8.0, 4.0, 8.0),
                e -> e.isAlive() && PrefsStore.PREFS.allowed(idOf(e.getItem())) && !skipDropUntil.containsKey(e.getId()));
        if (drops.isEmpty()) { dropTargetId = -1; return false; }
        drops.sort(Comparator.comparingDouble(me::distanceToSqr));
        for (ItemEntity ie : drops) {
            double d = me.distanceToSqr(ie);
            if (ie.getId() != dropTargetId) { dropTargetId = ie.getId(); dropBestDist = d; dropProgressTick = me.tickCount; }
            else if (d < dropBestDist - 0.25) { dropBestDist = d; dropProgressTick = me.tickCount; }
            else if (me.tickCount - dropProgressTick > 200) {
                // Unified navigation had its chance (digging plateaus distance,
                // hence 200t not 60t): this drop is not coming to hand, skip it.
                skipDropUntil.put(ie.getId(), me.tickCount + 600);
                dropTargetId = -1;
                continue;
            }
            // The drop's cell is a goto destination like any other: walk, swim,
            // dig or bridge there through the one navigation component instead
            // of vanilla-path-or-skip, which abandoned drops across a ledge,
            // in a pool, or behind the wall just mined through.
            if (d > 2.25) travelNav(ie.blockPosition());
            else me.getNavigation().stop(); // pickup radius: let it come to hand
            return true;
        }
        return false;
    }

    private BlockPos wanderTo;
    private int wanderUntil, wanderCooldown;
    private double exploreBearing;
    private int searchLegs;

    /** Walk somewhere new and keep going until we get there; a destination we can't path to is skipped rather than re-rolled every tick. */
    private void wander() { wander(false); }

    /** Roof overhead within two blocks: inside a shelter/cave, not open sky. */
    private boolean enclosedHere() {
        BlockPos above = me.blockPosition().above(2);
        return !level().getBlockState(above).getCollisionShape(level(), above).isEmpty();
    }

    /** Chunk cells (packed) already searched for trees on this job, and how many times each has been headed for. */
    private final Set<Long> surveyed = new HashSet<>();
    private final dev.playertwo.core.plan.SearchCoverage coverage = new dev.playertwo.core.plan.SearchCoverage();
    private dev.playertwo.core.plan.SearchPlan searchPlan;
    private BlockPos searchLegTarget;
    private int searchLegUntil, searchLegProgressAt, searchDwellUntil;
    private double searchLegBestDist;
    private final Map<Long, Integer> surveyPicks = new HashMap<>();

    /**
     * Where a player would head for wood: the horizon. Tree canopy is visible from far away, so sample the topmost block of
     * columns across the already-loaded chunks (never loading or generating any) and walk toward the leafiest cell not yet visited.
     * About 700 height lookups, and only when picking a new destination.
     */
    private BlockPos forestHeading() {
        final int radius = 96, step = 6;
        BlockPos me0 = me.blockPosition();
        Map<Long, int[]> cells = new HashMap<>(); // cell -> {tree columns, sum x, sum z}
        for (int dx = -radius; dx <= radius; dx += step) for (int dz = -radius; dz <= radius; dz += step) {
            int x = me0.getX() + dx, z = me0.getZ() + dz;
            if (!level().hasChunk(x >> 4, z >> 4)) continue;
            int y = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
            BlockState top = level().getBlockState(new BlockPos(x, y, z));
            if (!top.is(BlockTags.LEAVES) && !top.is(BlockTags.LOGS)) continue;
            long key = net.minecraft.world.level.ChunkPos.asLong(x >> 4, z >> 4);
            int[] c = cells.computeIfAbsent(key, k -> new int[3]);
            c[0]++; c[1] += x; c[2] += z;
        }
        long bestKey = 0; double bestScore = 0; BlockPos best = null;
        for (var e : cells.entrySet()) {
            if (surveyed.contains(e.getKey()) || e.getValue()[0] < 2) continue;
            if (!withinWanderBound(new BlockPos(e.getValue()[1] / e.getValue()[0], me0.getY(), e.getValue()[2] / e.getValue()[0]))) continue;
            int[] c = e.getValue();
            int x = c[1] / c[0], z = c[2] / c[0];
            double score = c[0] / (1.0 + Math.sqrt(me0.distSqr(new BlockPos(x, me0.getY(), z))) / 24.0);
            if (score > bestScore) { bestScore = score; bestKey = e.getKey(); best = new BlockPos(x, level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z); }
        }
        if (best == null) return null;
        if (surveyPicks.merge(bestKey, 1, Integer::sum) > 8) surveyed.add(bestKey); // can't get there: stop trying this one
        if (me0.distSqr(best) < 24 * 24) surveyed.add(bestKey);                        // arrived and found nothing reachable
        dbg("forest heading " + best.toShortString() + " (" + (int) Math.sqrt(me0.distSqr(best)) + " blocks)");
        return best;
    }

    /** Wandering for a gather job stays within this many blocks of where the job started. */
    private static final int WANDER_BOUND = 96;

    private boolean withinWanderBound(BlockPos p) {
        if (jobAnchor == null) return true;
        int dx = p.getX() - jobAnchor.getX(), dz = p.getZ() - jobAnchor.getZ();
        return dx * dx + dz * dz <= WANDER_BOUND * WANDER_BOUND;
    }

    /**
     * One navigation component A->B whatever the purpose: wander chooses the
     * destination (bound, bearing, forest heading); getting there is always
     * travelNav, ticked every tick until arrival or the destination's time
     * budget runs out. No vanilla-first hop stage: vanilla pathing failing
     * from a shaft/pocket/shoreline is exactly where the unified planner's
     * dig/stair/swim moves are needed, and a hop that succeeds is just the
     * cheapest route the planner would have chosen.
     */
    private boolean wanderGoto(BlockPos g, int ticks) {
        wanderTo = g.immutable();
        wanderUntil = me.tickCount + ticks;
        me.getNavigation().stop();
        travelNav(wanderTo);
        return true;
    }

    /** Short hops around the current spot: searching for something already counted nearby but not visible. */
    private boolean wanderLocal() {
        if (wanderTo != null) {
            if (me.blockPosition().distSqr(wanderTo) < 9 || me.tickCount > wanderUntil) wanderTo = null;
            else { travelNav(wanderTo); return true; }
        }
        if (me.tickCount < wanderCooldown || !me.onGround() && !me.isInWater()) return true;
        for (int tries = 0; tries < 6; tries++) {
            double a = me.getRandom().nextDouble() * Math.PI * 2, r = 6 + me.getRandom().nextInt(7);
            int x = (int) Math.floor(me.getX() + Math.cos(a) * r), z = (int) Math.floor(me.getZ() + Math.sin(a) * r);
            if (!level().hasChunk(x >> 4, z >> 4)) continue; // destination must be known ground, not unloaded guesswork
            BlockPos g = new BlockPos(x, level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
            if (!withinWanderBound(g)) continue;
            return wanderGoto(g, 400);
        }
        wanderCooldown = me.tickCount + 40;
        return false;
    }

    private boolean wander(boolean forLogs) {
        if (wanderTo != null) {
            if (me.blockPosition().distSqr(wanderTo) < 9) {
                // Dwell at the leg endpoint scanning: prey spawns 24-128 out on the
                // 400t cycle and is acquired within scan radius; sweeping leg-to-leg
                // with no dwell never lets an encounter accumulate (passive arena
                // run 51289170755 nearestCow dist93.9 after 12000t of legs).
                wanderTo = null; wanderCooldown = Math.max(wanderCooldown, me.tickCount + 200);
                event("explore", "wander", "search-dwell", me.blockPosition(), "scanning at leg endpoint");
                return true;
            }
            if (me.tickCount > wanderUntil) wanderTo = null;
            else {
                // Destination is a goto through unified navigation, ticked every
                // tick: vanilla pathing fails from inside a shaft/roofed pocket
                // and the gather source then cycles species forever (iron build
                // 51157568971, dirt shaft at 15,59,92, forest headings
                // unreachable by path). travelNav digs/staircases out when
                // walking cannot.
                travelNav(wanderTo);
                return true;
            }
        }
        if (me.tickCount < wanderCooldown || !me.onGround() && !me.isInWater()) return true;
        // Bounded: repeated 12-26 block wanders (and 96-block forest headings) walked the
        // companion hundreds of blocks from its work and into unloaded chunks, where it
        // stopped ticking altogether (diamond segment run 50650680575, last seen z=-464).
        // Outside the bound, head back toward where the job started instead of further out.
        if (!withinWanderBound(me.blockPosition()) && jobAnchor != null) {
            BlockPos back = new BlockPos(jobAnchor.getX(),
                    level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, jobAnchor.getX(), jobAnchor.getZ()),
                    jobAnchor.getZ());
            // Back to the anchor is a goto like any other: unified navigation
            // digs/staircases/swims out of the dark-forest dirt roof that made
            // the vanilla back-path fail and left the companion standing while
            // the brain re-chose the same gravel (run 50971743432, anchor 109
            // blocks away). Only an anchor in unloaded chunks is not a known
            // destination; then explore locally instead of standing.
            if (level().hasChunk(back.getX() >> 4, back.getZ() >> 4)) return wanderGoto(back, 2400);
            dbg("job anchor chunk unloaded " + jobAnchor.toShortString() + "; exploring locally instead");
            event("explore", "wander", "anchor-unloaded", jobAnchor, "outside wander bound, anchor chunk unloaded");
        }
        if (forLogs) {
            BlockPos h = forestHeading();
            if (h == null) {
                // No trees in sight in this biome: explore outward in one bearing (rotating
                // when blocked) instead of giving up inside the wander bound.
                double a = exploreBearing;
                int x = (int) Math.floor(me.getX() + Math.cos(a) * 48), z = (int) Math.floor(me.getZ() + Math.sin(a) * 48);
                BlockPos g = new BlockPos(x, level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
                // Exploring is still wandering for this job: a 48-block heading that
                // ignores the bound, repeated per species/chore, walked companions
                // 1000+ blocks into unloaded chunks (#68 base/iron outcomes).
                if (!withinWanderBound(g) || !level().hasChunk(x >> 4, z >> 4)) { exploreBearing += Math.PI / 3; wanderCooldown = me.tickCount + 40; return false; }
                dbg("no trees in sight; exploring for a forest toward " + g.toShortString());
                event("explore", "wander", "forest", g, "no trees in sight");
                return wanderGoto(g, 1200);
            }
            if (h != null && withinWanderBound(h)) return wanderGoto(h, 1200);
        }
        // Systematic search legs, not random hops: random 12-26 hops missed a gravel
        // patch 40 blocks east for 2520 ticks (arena run 50977653931) and stood beyond
        // the bound in run 50971743432. Rotate bearing by 60 degrees per leg, 32-block
        // legs: six legs sweep every direction within scan radius of the path.
        for (int tries = 0; tries < 6; tries++) {
            double a = exploreBearing + tries * Math.PI / 3;
            // Anchor-centred spiral: current-position legs walked off the search area
            // (nav terrain seeds 2,3,4,6 target=null, pos 20-30 blocks from anchor).
            // Radii cover the whole wander bound: prey spawns 24-128 out and is only
            // acquired within scan radius, so legs stopping at 48 never search the
            // annulus where most spawned prey stands (spider arena run 51278815063:
            // nearest spider 84.7 away, cap full, sweep r<=48 for 12000 ticks).
            // Enclosed: speculative search must not dig out of the enclosure to a
            // far leg (dark arena run 51283571184: legs to r96 dug through walls,
            // spider on roof at dist17 never acquired). Known-target goto may dig;
            // a search waypoint may not. Cap enclosed legs at r48.
            boolean enclosed = enclosedHere() || below(4);
            int r = 16 + (searchLegs % (enclosed ? 3 : 6)) * 16;
            double cx = jobAnchor != null ? jobAnchor.getX() : me.getX();
            double cz = jobAnchor != null ? jobAnchor.getZ() : me.getZ();
            int x = (int) Math.floor(cx + Math.cos(a) * r), z = (int) Math.floor(cz + Math.sin(a) * r);
            if (!level().hasChunk(x >> 4, z >> 4)) continue; // known ground only
            // Enclosed leg Y is the anchor floor, not the heightmap (roof top):
            // legs dug onto the roof and goto-prey idled (dark arena 51289170755).
            int gy = enclosed ? (jobAnchor != null ? jobAnchor.getY() : me.blockPosition().getY())
                    : level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos g = new BlockPos(x, gy, z);
            if (!withinWanderBound(g)) continue;
            exploreBearing = a + Math.PI / 3; searchLegs++;
            event("explore", "wander", "search-leg", g, "systematic bearing sweep");
            return wanderGoto(g, enclosed ? 1200 : 1200);
        }
        exploreBearing += Math.PI / 3;
        wanderCooldown = me.tickCount + 40; // nowhere reachable right now: stand still instead of turning on the spot
        return false;
    }

    /**
     * The cheapest tool that does the job, worn ones first -- not the fastest. Digging a
     * staircase to diamond level with the iron pickaxe wore it out on plain stone before any
     * diamond ore was reached, and the goal died trying to replace it underground (diamond
     * segment run 50609975200). A player digs the way down with stone and saves iron for the
     * ore that needs it; expected yield (sampled loot) is the requirement, tier breaks
     * ties upward only when nothing cheaper yields the same.
     */
    /** Sampled expected drop count per (block, tool, enchantments): loot derivation, cached. */
    private final Map<String, Double> digYieldCache = new HashMap<>();

    private double digYield(BlockState state, ItemStack tool) {
        String key = BuiltInRegistries.BLOCK.getKey(state.getBlock()) + "|"
                + (tool.isEmpty() ? "hand" : idOf(tool)) + "|" + Compat.enchantments(tool);
        return digYieldCache.computeIfAbsent(key, k -> {
            int samples = 12, total = 0;
            try {
                for (int i = 0; i < samples; i++)
                    for (ItemStack drop : Block.getDrops(state, (net.minecraft.server.level.ServerLevel) level(),
                            me.blockPosition(), null, me, tool))
                        if (!drop.isEmpty()) total += drop.getCount();
            } catch (RuntimeException ex) {
                return tool.isCorrectToolForDrops(state) ? 1.0 : 0.0;
            }
            return (double) total / samples;
        });
    }

    ItemStack equipBestTool(BlockState state) {
        // Dig component: choice by derived yield (sampled loot with each stack),
        // then cheapest adequate tool -- shears on leaves, iron not diamond on
        // diamond ore, stone not iron on plain stone (run 50609975200).
        List<dev.playertwo.core.survival.DigToolChoice.Candidate> candidates = new ArrayList<>();
        List<ItemStack> stacks = new ArrayList<>();
        candidates.add(new dev.playertwo.core.survival.DigToolChoice.Candidate(
                "", digYield(state, ItemStack.EMPTY), 1.0, -1, 1.0));
        stacks.add(ItemStack.EMPTY);
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack stack = me.inventory.getItem(i);
            if (stack.isEmpty()) continue;
            float speed = stack.getDestroySpeed(state);
            if (speed <= 1f && !stack.isCorrectToolForDrops(state)) continue;
            candidates.add(new dev.playertwo.core.survival.DigToolChoice.Candidate(
                    idOf(stack), digYield(state, stack), speed,
                    KnowledgeLoader.TOOLS.tierOf(idOf(stack)),
                    stack.isDamageableItem()
                            ? 1.0 - (double) stack.getDamageValue() / Math.max(1, stack.getMaxDamage()) : 1.0));
            stacks.add(stack);
        }
        var chosen = dev.playertwo.core.survival.DigToolChoice.choose(candidates);
        ItemStack tool = stacks.get(candidates.indexOf(chosen));
        if (tool.isEmpty() && state.requiresCorrectToolForDrops()) {
            // The one that's needed may be in a backpack.
            int packed = me.inventory.find(stack -> stack.isCorrectToolForDrops(state));
            if (packed >= 0) tool = me.inventory.getItem(packed);
        }
        me.setItemSlot(EquipmentSlot.MAINHAND, tool);
        return tool;
    }

    void cleanEmpty() {
        for (int i = 0; i < me.inventory.getContainerSize(); i++) if (me.inventory.getItem(i).isEmpty()) me.inventory.setItem(i, ItemStack.EMPTY);
    }

    // ---- hunting / farming ---------------------------------------------------------------
    // A farm is a loop, not one fight: kill, recover the drop, eat if hurt, wait at the anchor
    // (a spawner, a shelter, the platform under a ghast) for the next one, and only wander off
    // searching when there is no anchor worth waiting at. Species tactics live in Survivor.fight.

    private String huntKey;
    private BlockPos huntAnchor;
    private LivingEntity huntPrey;
    private int huntKills, huntWaitSince, huntRetreatSince, huntProgressAt, huntIgnoreId, huntIgnoreUntil;
    private float huntPreyHealth = Float.MAX_VALUE;
    private boolean huntRetreating;
    private BlockPos huntNavTarget;

    /** Place one carried building block (the enderman canopy), tracked as scaffolding to tidy up after. */
    boolean placeBlock(BlockPos p) {
        String id = scaffoldItem();
        return id != null && level().getBlockState(p).canBeReplaced() && placeScaffold(p, id);
    }

    /** The farmed drop is lying somewhere we could walk to (not in lava). */
    boolean dropNear(String item, double radius) {
        return nearestDrop(item, radius) != null;
    }

    private int dropWaitId = -1, dropWaitSince, dropIgnoreId = -1, dropIgnoreUntil;
    private BlockPos lastDropAt;

    private ItemEntity nearestDrop(String item, double radius) {
        ItemEntity best = null; double bd = Double.MAX_VALUE;
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, me.getBoundingBox().inflate(radius, radius / 2, radius),
                e -> e.isAlive() && idOf(e.getItem()).equals(item) && PrefsStore.PREFS.allowed(item)
                        && !(e.getId() == dropIgnoreId && me.tickCount < dropIgnoreUntil))) {
            BlockPos at = ie.blockPosition();
            // A tear over lava is gone; chasing it in is how the farm ends.
            if (level().getFluidState(at).is(net.minecraft.tags.FluidTags.LAVA)
                    || level().getFluidState(at.below()).is(net.minecraft.tags.FluidTags.LAVA)) continue;
            double d = me.distanceToSqr(ie);
            if (d < bd) { bd = d; best = ie; }
        }
        return best;
    }

    /** Walk to the farmed drop and pick it up; true while there is one to recover. */
    boolean approachDrop(String item, double radius) {
        ItemEntity drop = nearestDrop(item, radius);
        if (drop == null) { lastDropAt = null; return false; }
        lastDropAt = drop.blockPosition();
        if (me.distanceToSqr(drop) <= 4) {
            // Pickup does the rest — unless it can't (the drop is across a wall/ledge within
            // arm's reach on paper). Waiting there forever reads as a frozen farm; give up on
            // that drop after 5 s and go back to hunting.
            if (drop.getId() != dropWaitId) { dropWaitId = drop.getId(); dropWaitSince = me.tickCount; }
            else if (me.tickCount - dropWaitSince > 100) {
                dbg("lost track of " + item + " drop at " + lastDropAt.toShortString() + ": close but not picked up, resuming the hunt");
                dropIgnoreId = drop.getId(); dropIgnoreUntil = me.tickCount + 600; dropWaitId = -1;
                return false;
            }
            me.getNavigation().stop(); patient(); return true;
        }
        dropWaitId = -1;
        travelNav(drop.blockPosition()); // goto the drop cell: swim/dig/bridge as the route prices it
        return true;
    }

    /**
     * Ranching: breed the flock/herd with its food (planned and carried like any consumable),
     * wait for the young to grow, butcher only the surplus over a breeding pair. Feathers and
     * beef this way instead of hunting every wild chicken/cow in reach and then stalling.
     */
    private Status ranchStep(Source src, String item, int want) {
        if (approachDrop(item, 20)) { jobTicks = 0; return Status.RUNNING; }
        var herd = level().getEntitiesOfClass(net.minecraft.world.entity.animal.Animal.class,
                me.getBoundingBox().inflate(48), e -> e.isAlive() && CompanionEntity.typeId(e).equals(src.id())
                        && !(e instanceof net.minecraft.world.entity.TamableAnimal t && t.isTame()) && !e.hasCustomName());
        if (herd.isEmpty() || undergroundHere() && herd.stream().allMatch(a -> a.getBlockY() > me.getBlockY() + 8)) {
            // No reachable herd and underground: cows live on the surface, so ascend
            // (order retained) instead of wandering the cave until the job times out.
            if (startEscape("ranch")) { jobTicks = 0; return Status.RUNNING; }
            BlockPos ranch = poiAt(dev.playertwo.core.work.Pois.Kind.RANCH);
            if (ranch != null && me.blockPosition().distSqr(ranch) > 32) { travelNav(ranch); return Status.RUNNING; }
            return searchStep(src, true);
        }
        escaping = false; // a herd is here
        // Lure: herd far from base POI is brought home, not ranched where found.
        // Tempt food is the derived breeding food (isFood); companion holds it and
        // walks legs toward base, herd paths to companion. Any breedable species.
        BlockPos poiBase = poiAt(dev.playertwo.core.work.Pois.Kind.BASE);
        final BlockPos basePoi = poiBase != null ? poiBase : jobAnchor; // order start is home when no base POI
        int lureFood = me.inventory.find(st -> idOf(st).equals(src.tool()));
        if (basePoi != null && lureFood >= 0) {
            double herdDist = herd.stream().mapToDouble(a -> Math.sqrt(a.blockPosition().distSqr(basePoi))).average().orElse(0);
            if (herdDist > 16) {
                me.setItemInHand(InteractionHand.MAIN_HAND, Compat.copyWithCount(me.inventory.getItem(lureFood), 1));
                double lag = herd.stream().mapToDouble(me::distanceTo).max().orElse(0);
                for (var a : herd) if (me.distanceTo(a) > 3) a.getNavigation().moveTo(me, 1.15);
                event("ranch", "lure", src.id(), basePoi, "herd=" + herd.size() + " dist=" + (int) herdDist + " lag=" + (int) lag);
                double nearest = herd.stream().mapToDouble(me::distanceTo).min().orElse(0);
                if (nearest > 14) {
                    var lead = herd.stream().min(Comparator.comparingDouble(me::distanceTo)).orElseThrow();
                    travelNav(lead.blockPosition()); // go to herd before leading it
                } else if (lag > 14) { me.getNavigation().stop(); patient(); }
                else travelNav(basePoi);
                return Status.RUNNING;
            }
            // Arrived: pen ring from any carried fence (tag-derived), gate gap south.
            int fenceSlot = me.inventory.find(st -> st.is(net.minecraft.tags.ItemTags.FENCES));
            if (fenceSlot >= 0 && herdDist <= 8) {
                var fenceBlock = net.minecraft.world.level.block.Block.byItem(me.inventory.getItem(fenceSlot).getItem());
                for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
                    if (Math.abs(dx) != 4 && Math.abs(dz) != 4) continue;
                    if (dx == 0 && dz == 4) continue; // gate gap
                    BlockPos q = basePoi.offset(dx, 0, dz);
                    if (level().getBlockState(q).isAir() && count(idOf(me.inventory.getItem(fenceSlot))) > 0) {
                        level().setBlock(q, fenceBlock.defaultBlockState(), 3);
                        me.inventory.getItem(fenceSlot).shrink(1);
                    }
                }
                event("ranch", "pen", src.id(), basePoi, "herd=" + herd.size());
            }
        }
        registerPoi(dev.playertwo.core.work.Pois.Kind.RANCH, src.id(), herd.get(0).blockPosition(), 32, "herd=" + herd.size());
        var adults = herd.stream().filter(e -> !e.isBaby()).toList();
        int needAnimals = (int) Math.ceil((want - count(item)) / Math.max(src.yield(), 0.01));
        // Surplus adults beyond the breeding pair are the harvest.
        if (adults.size() > 2 && (adults.size() - 2 >= needAnimals || herd.size() >= needAnimals + 2)) {
            var prey = adults.stream().max(Comparator.comparingDouble(me::distanceToSqr)).orElseThrow();
            survivor.fight(prey);
            return Status.RUNNING;
        }
        // Breed: feed a ready adult whose mate is also ready, seeds/wheat/carrot in hand.
        int foodSlot = me.inventory.find(st -> idOf(st).equals(src.tool()));
        var ready = adults.stream().filter(e -> e.getAge() == 0 && e.canFallInLove()).toList();
        if (foodSlot >= 0 && ready.size() >= 2) {
            var a = ready.stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElseThrow();
            if (me.distanceToSqr(a) > 4.0) { gotoEntity(a); return Status.RUNNING; }
            me.getNavigation().stop();
            var fake = fakePlayer();
            fake.setPos(me.getX(), me.getY(), me.getZ());
            fake.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                    Compat.copyWithCount(me.inventory.getItem(foodSlot), 1));
            var result = a.interact(fake, net.minecraft.world.InteractionHand.MAIN_HAND);
            fake.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            if (result.consumesAction()) {
                me.inventory.getItem(foodSlot).shrink(1);
                event("ranch", "ranchStep", "breed", a.blockPosition(), src.id() + " herd=" + herd.size() + " want=" + want);
                dbg("ranching " + src.id() + ": bred, herd " + herd.size() + ", need " + needAnimals + " more for " + item);
            }
            patient();
            return Status.RUNNING;
        }
        if (foodSlot < 0 && herd.size() < needAnimals + 2) {
            endJob(); fail("I need " + src.tool() + " to breed " + src.id()); return Status.FAILED;
        }
        // Young growing / breeding cooldown: stay with the herd, drops collected above.
        patient();
        var nearest = herd.stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElseThrow();
        if (me.distanceToSqr(nearest) > 64) gotoEntity(nearest); else me.getNavigation().stop();
        return Status.RUNNING;
    }

    private Status huntStep(Source src, String item, int want) {
        MobTactics.Traits traits = huntPrey != null && huntPrey.isAlive() ? Survivor.traitsOf(huntPrey) : MobTactics.Traits.GENERIC;
        String key = item + "|" + src.id();
        if (!key.equals(huntKey)) {
            huntKey = key; huntAnchor = me.blockPosition(); huntPrey = null;
            huntKills = 0; huntRetreating = false; huntWaitSince = me.tickCount;
            dbg("farming " + src.id() + " for " + item + " x" + want + " from " + huntAnchor.toShortString());
        }
        // A kill is progress even when the drop roll misses: the farm keeps going.
        if (huntPrey != null && !huntPrey.isAlive()) {
            huntPrey = null; huntKills++; jobTicks = 0; huntWaitSince = me.tickCount;
            me.gain("guard", 3);
            dbg("farmed kill " + huntKills + " (" + src.id() + "), have " + count(item) + " " + item);
        }
        BlockPos spawner = survivor.spawnerNear();
        if (spawner != null) huntAnchor = spawner;

        // Recover the drop before looking for the next one (a ghast tear does not wait around).
        if (approachDrop(item, traits.flying() ? 32 : 20)) { jobTicks = 0; return Status.RUNNING; }

        // Retreat/heal latch: break off early, resume only once healed (hysteresis in MobTactics).
        double health = me.getHealth() / me.getMaxHealth();
        if (!huntRetreating && health < MobTactics.retreatHealth(traits, 1, spawner != null) && survivor.hasFood()) {
            huntRetreating = true; huntRetreatSince = me.tickCount;
            dbg("breaking off to heal at " + (int) (health * 100) + "% health");
        }
        if (huntRetreating) {
            if (MobTactics.healed(health) || !survivor.hasFood() && me.tickCount - huntRetreatSince > 400) {
                huntRetreating = false; huntWaitSince = me.tickCount;
                dbg("healed, resuming the farm");
            } else {
                if (huntPrey != null && huntPrey.isAlive() && me.distanceToSqr(huntPrey) < 144) {
                    Vec3 away = me.position().subtract(huntPrey.position());
                    Vec3 to = me.position().add(new Vec3(away.x, 0, away.z).normalize().scale(12));
                    if (me.getNavigation().isDone()) me.getNavigation().moveTo(to.x, me.getY(), to.z, 1.4);
                } else if (huntAnchor != null && me.blockPosition().distSqr(huntAnchor) > 36) travel(huntAnchor);
                else me.getNavigation().stop();
                survivor.eatIfHurt();
                patient();
                return Status.RUNNING;
            }
        }

        if (huntPrey != null && huntPrey.isAlive() && me.tickCount - huntProgressAt > 600) {
            dbg("no progress on " + src.id() + " for 30 s; breaking off to re-acquire");
            huntIgnoreId = huntPrey.getId(); huntIgnoreUntil = me.tickCount + 12000;
            huntPrey = null; survivor.clearCanopy(); huntWaitSince = me.tickCount;
        }
        LivingEntity prey = acquirePrey(src, traits);
        if (prey == null) {
            survivor.eatIfHurt();
            // At a spawner (or a ghast/blaze anchor) the next one comes to us: wait there, healed,
            // instead of wandering off. Bounded, so an inactive spawner is reported, not waited on forever.
            if (spawner != null) {
                if (me.tickCount - huntWaitSince > 20 * 300) {
                    fail("no " + src.id() + " came to farm here");
                    huntKey = null; endJob();
                    return Status.FAILED;
                }
                if (huntAnchor != null && me.blockPosition().distSqr(huntAnchor) > 64) travel(huntAnchor);
                else { me.getNavigation().stop(); patient(); }
                return Status.RUNNING;
            }
            // No prey in reach and underground: surface prey (cows and the like) is not
            // down here, so ascend with the order retained instead of wandering the cave.
            // Spawner/blaze/ghast waits above are not wander and keep waiting in place.
            if (startEscape("hunt")) { jobTicks = 0; return Status.RUNNING; }
            return searchStep(src, true);
        }
        escaping = false; // prey is here (spawner farm included): fight it where it stands
        huntWaitSince = me.tickCount;
        // No way to reach it is a supply problem to report, not a chase to lose slowly.
        traits = Survivor.traitsOf(prey);
        if (traits.flying() && prey.getY() - me.getY() > 6
                && (me.inventory.find(s -> s.getItem() instanceof net.minecraft.world.item.BowItem
                        || s.getItem() instanceof net.minecraft.world.item.CrossbowItem) < 0 || count("minecraft:arrow") == 0)) {
            fail(count("minecraft:arrow") == 0 ? "I need arrows to farm flying prey" : "I need a bow to farm flying prey");
            huntKey = null; endJob();
            return Status.FAILED;
        }
        // Melee hunt movement is just goto-prey through unified navigation: the voxel
        // planner costs walking, digging, staircasing, bridging and pillaring in one
        // route, so a leaves wall is dug through and an open stair route around is
        // walked, whichever is cheaper. The old dig-toward-prey heuristic ran before
        // fight pathfinding ever tried (navigation is done until moveTo is called) and
        // dug at an overhang for 5,651 ticks in segment run 51149410533 while the
        // north stair route stood open. Ranged and retreat tactics stay in fight().
        boolean canShoot = !traits.projectileImmune() && me.hasLineOfSight(prey)
                && me.distanceToSqr(prey) <= 400 && count("minecraft:arrow") > 0
                && me.inventory.find(s -> s.getItem() instanceof net.minecraft.world.item.BowItem
                        || s.getItem() instanceof net.minecraft.world.item.CrossbowItem) >= 0;
        if (!traits.flying() && me.distanceToSqr(prey) > 6.0 && !canShoot
                && me.getHealth() / me.getMaxHealth() >= 0.35) {
            BlockPos preyCell = prey.blockPosition();
            if (navSkippedNear(preyCell)) {
                // Goto to this prey was wedge-skipped: travelNav returns silently
                // until expiry and the watchdog fails the step every 100t in place
                // (dark arena run 51289170755 can't-get-to x10, nav idle). Ignore
                // this prey and search for another instead of idling on the skip.
                event("hunt", "goto-prey-skipped", src.id(), preyCell, "nav skip active; ignoring prey, searching");
                huntIgnoreId = prey.getId(); huntIgnoreUntil = me.tickCount + 600;
                huntPrey = null; huntWaitSince = me.tickCount;
                return Status.RUNNING;
            }
            if (huntNavTarget == null || huntNavTarget.distSqr(preyCell) > 9) huntNavTarget = preyCell;
            event("hunt", "goto-prey", src.id(), huntNavTarget, "unified navigation to prey");
            travelNav(huntNavTarget);
            return Status.RUNNING;
        }
        survivor.fight(prey);
        return Status.RUNNING;
    }

    /** The next one to farm: nearest, preferring the wounded and avoiding a blaze crowd. */
    private LivingEntity acquirePrey(Source src, MobTactics.Traits traits) {
        double keep = traits.flying() ? 128 : 64; // a ghast that rose overhead is still the prey
        if (huntPrey != null && huntPrey.isAlive() && CompanionEntity.typeId(huntPrey).equals(src.id())
                && me.distanceToSqr(huntPrey) < keep * keep) {
            if (huntPrey.getHealth() < huntPreyHealth) { huntPreyHealth = huntPrey.getHealth(); huntProgressAt = me.tickCount; }
            if (me.hasLineOfSight(huntPrey) || me.distanceToSqr(huntPrey) < 144 || me.tickCount - huntProgressAt < 200) return huntPrey;
            huntPrey = null; // out of sight and not getting anywhere: re-acquire from the anchor
        }
        double radius = traits.flying() ? 64 : SCAN_RADIUS;
        // Ghasts climb: a 64-block cube centred on the companion loses one that rose above the
        // arena, and the farm then stands at the anchor with target=none until it times out.
        List<LivingEntity> found = level().getEntitiesOfClass(LivingEntity.class,
                me.getBoundingBox().inflate(radius, traits.flying() ? 128 : radius, radius),
                e -> e != me && e.isAlive() && CompanionEntity.typeId(e).equals(src.id())
                        && !(e.getId() == huntIgnoreId && me.tickCount < huntIgnoreUntil)
                        && (me.distanceToSqr(e) < 144 || me.hasLineOfSight(e)));
        huntPrey = found.stream().min(Comparator.comparingDouble(e -> {
            double score = me.distanceTo(e) - (1 - e.getHealth() / e.getMaxHealth()) * 10;
            if (traits.fireImmune() && traits.ranged() && me.getHealth() < me.getMaxHealth() * 0.75)
                score += 6.0 * found.stream().filter(o -> o != e && o.distanceToSqr(e) < 64).count();
            return score;
        })).orElse(null);
        if (huntPrey != null) { huntPreyHealth = huntPrey.getHealth(); huntProgressAt = me.tickCount; }
        return huntPrey;
    }

    /** Fight with species tactics (Survivor); kept as the body's one combat entry point. */
    void fight(LivingEntity enemy) { survivor.fight(enemy); }

    /** Close in and swing: the generic melee the species tactics fall back to. */
    void meleeHit(LivingEntity enemy) {
        me.setSprinting(true); // a teleported enderman is re-acquired at a run, not a stroll
        lookAtLegs(enemy);
        lastFought = enemy;
        if (me.distanceToSqr(enemy) > 6.0) { gotoEntity(enemy); return; }
        me.getNavigation().stop();
        swingAt(enemy);
    }

    private void lookAtLegs(LivingEntity enemy) {
        double h = enemy.getBbHeight() * MobTactics.aimHeight(Survivor.traitsOf(enemy));
        me.getLookControl().setLookAt(enemy.getX(), enemy.getY() + h, enemy.getZ());
    }

    /**
     * One swing with the best melee weapon carried. The hit lands as the stand-in player's, like its
     * block breaking: a companion is another player, so player-only drops (blaze rods) drop for it,
     * and the weapon's own damage counts instead of a flat mob bite.
     */
    void swingAt(LivingEntity enemy) {
        int best = -1; double bestDmg = 0;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty()) continue;
            double dmg = s.getItem() instanceof net.minecraft.world.item.SwordItem ? 8 : s.getItem() instanceof net.minecraft.world.item.AxeItem ? 6 : 0;
            if (dmg > bestDmg) { bestDmg = dmg; best = i; }
        }
        if (best < 0) best = me.inventory.find(s -> s.getItem() instanceof net.minecraft.world.item.SwordItem || s.getItem() instanceof net.minecraft.world.item.AxeItem);
        ItemStack weapon = best >= 0 ? me.inventory.getItem(best) : ItemStack.EMPTY;
        me.setItemSlot(EquipmentSlot.MAINHAND, weapon);
        lookAtLegs(enemy);
        lastFought = enemy;
        if (attackCooldown > 0) return;
        attackCooldown = 12;
        me.swing(InteractionHand.MAIN_HAND);
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setYRot(me.getYRot()); fake.setXRot(me.getXRot()); fake.setYHeadRot(me.getYHeadRot());
        fake.setItemInHand(InteractionHand.MAIN_HAND, weapon);
        double damage = Math.max(me.progress().damage(),
                fake.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE));
        if (enemy.hurt(level().damageSources().playerAttack(fake), (float) damage) && enemy.isAlive()) {
            enemy.knockback(0.4, me.getX() - enemy.getX(), me.getZ() - enemy.getZ());
            if (enemy instanceof Mob mob) mob.setTarget(me);
        }
        if (!weapon.isEmpty() && weapon.isDamageableItem()) {
            weapon.setDamageValue(weapon.getDamageValue() + 1);
            if (weapon.getDamageValue() >= weapon.getMaxDamage()) weapon.shrink(1);
            cleanEmpty();
        }
    }

    // ---- crafting -------------------------------------------------------------------

    @Override
    public Status craft(Recipe recipe, int runs, RecipeSupport support) {
        if (stuckAbort()) return Status.FAILED;
        switch (support.mode()) {
            case HAND: if (handCraft(recipe, runs)) return Status.SUCCESS; fail("I'm missing ingredients for " + recipe.output()); return Status.FAILED;
            case STATION: case STATION_TOOL: case MACHINE: return stationCraft(recipe, runs, support);
            case DROP: return dropCraft(recipe, runs, support);
            case TRANSFORM: return transformCraft(recipe, runs, support);
            case APPLY: return applyCraft(recipe, runs);
            case POLISH: return polishCraft(recipe, runs, support);
            case PEDESTAL: return pedestalCraft(recipe, runs, support);
            case CAST: return castCraft(recipe, runs, support);
            default:
                if (warned.put(support.mode().name(), true) == null) say("I can't use " + support.station() + " yet.");
                return Status.FAILED;
        }
    }

    /** Pick concrete items for each ingredient slot from the inventory, most plentiful alternative first. */
    private Map<String, Integer> chooseInputs(Recipe r, int runs) {
        // Linked: inputs are inserted in recipe order (a combiner's main input before its
        // extra, or the extra lands in the main slot and the main is then refused).
        Map<String, Integer> inv = inventory(), use = new java.util.LinkedHashMap<>();
        for (Ingredient ing : r.inputs()) {
            // A lens already fitted in the standing ore laser base is the catalyst
            // this recipe wants; it is not carried and not consumed (run 51145586092:
            // the build fitted all six, then coal ore had no feasible plan).
            String fitted = fittedLens(station);
            if (fitted != null && ing.alternatives().contains(fitted)) continue;
            List<String> alts = new ArrayList<>(ing.alternatives());
            if (ing.uneven()) {
                // One kind alone, at its own count (one coal coke or four charcoal): the
                // kind held in the greatest surplus over what a run takes.
                String pick = null;
                for (String a : alts) {
                    int need = ing.countFor(a) * runs;
                    if (inv.getOrDefault(a, 0) >= need && (pick == null
                            || inv.getOrDefault(a, 0) - need > inv.getOrDefault(pick, 0) - ing.countFor(pick) * runs)) pick = a;
                }
                if (pick == null) return null;
                int need = ing.countFor(pick) * runs;
                inv.merge(pick, -need, Integer::sum); use.merge(pick, need, Integer::sum);
                continue;
            }
            int need = ing.count() * runs;
            alts.sort(Comparator.comparingInt((String a) -> -inv.getOrDefault(a, 0)));
            for (String a : alts) {
                int take = Math.min(need, inv.getOrDefault(a, 0));
                if (take > 0) { inv.merge(a, -take, Integer::sum); use.merge(a, take, Integer::sum); need -= take; }
                if (need == 0) break;
            }
            if (need > 0) return null;
        }
        return use;
    }

    /**
     * Craft by hand or at a menu-only station (crafting table, stonecutter, smithing
     * table) through the game's own recipe, so components survive: an enchanted diamond
     * sword smiths into an enchanted netherite one, a banner keeps its pattern. Minting
     * the output id (the old path) silently dropped every component the inputs carried.
     * Declared recipes with no game object are the only mint left, and say so in the log.
     */
    private boolean handCraft(Recipe r, int runs) {
        Map<String, Integer> use = chooseInputs(r, runs);
        if (use == null) return false;
        int before = count(r.output());
        var game = gameRecipe(r.id());
        boolean done;
        if (game instanceof net.minecraft.world.item.crafting.CraftingRecipe
                || game instanceof net.minecraft.world.item.crafting.SmithingRecipe) {
            done = menuCraft(r, game, runs);
            if (!done) return false; // the real menu refused: never mint around it
        } else if (game != null) {
            // Stonecutting and other single-result types: the recipe's own result stack,
            // components and all, not a plain mint of its id.
            for (var e : use.entrySet()) removeItems(e.getKey(), e.getValue());
            ItemStack result = Compat.result(game, level().getServer());
            if (result.isEmpty()) return false;
            for (int i = 0; i < runs; i++) keepOrDrop(Compat.copyWithCount(result, r.outputCount()));
            done = true;
        } else {
            dbg("handCraft " + r.id() + ": no game recipe object, minting declared output " + r.output());
            for (var e : use.entrySet()) removeItems(e.getKey(), e.getValue());
            giveItem(r.output(), r.outputCount() * runs);
            done = true;
        }
        // The output must land in the inventory, not on the ground behind a full pack:
        // reporting success either way sent the planner gathering the ingredients again
        // while the product sat at the companion's feet (run 50650680575).
        if (done && count(r.output()) - before < r.outputCount() * runs) {
            dbg("crafted " + r.output() + " did not fit in inventory");
            event("craft", "handCraft", "output-dropped", null, r.output());
            return false;
        }
        return done;
    }

    private Map<String, net.minecraft.world.item.crafting.Recipe<?>> gameRecipes;

    /** The game's recipe object for a core recipe id, or null for a pack-declared process. */
    private net.minecraft.world.item.crafting.Recipe<?> gameRecipe(String id) {
        if (gameRecipes == null) {
            gameRecipes = new HashMap<>();
            for (RecipeEntry e : Compat.recipes(level().getServer())) gameRecipes.put(e.id(), e.recipe());
        }
        return gameRecipes.get(id);
    }

    /**
     * One menu craft per run: the actual carried stacks go into the real crafting or
     * smithing menu, the menu assembles the result (components from the inputs ride
     * through its own logic), and only then are the inputs consumed. A menu that
     * assembles nothing hands every taken stack back and fails with the recipe named.
     */
    private boolean menuCraft(Recipe r, net.minecraft.world.item.crafting.Recipe<?> game, int runs) {
        // Ingredient slots as alternatives per slot. Smithing (and special crafting)
        // recipes expose no ingredients through the vanilla interface — template/base/
        // addition live in the data file, which is where the core recipe read them
        // from — so those slots come from the core recipe, in menu order.
        List<List<String>> slots = new ArrayList<>();
        for (var ing : game.getIngredients())
            slots.add(ing.isEmpty() ? List.of()
                    : Arrays.stream(ing.getItems()).map(EntityBody::qualifiedId).distinct().toList());
        if (slots.stream().allMatch(List::isEmpty)) {
            slots.clear();
            for (Ingredient in : r.inputs())
                for (int i = 0; i < in.count(); i++) slots.add(in.alternatives());
        }
        if (slots.isEmpty()) {
            dbg("menuCraft " + r.id() + ": no ingredient slots from game or core recipe");
            return false;
        }
        for (int run = 0; run < runs; run++) {
            // One actual stack per ingredient slot, chosen against a virtual inventory so
            // two slots never promise the same last item.
            Map<String, Integer> virtual = inventory();
            List<ItemStack> taken = new ArrayList<>();
            for (var alternatives : slots) {
                if (alternatives.isEmpty()) { taken.add(ItemStack.EMPTY); continue; }
                String pick = alternatives.stream()
                        .filter(id -> virtual.getOrDefault(id, 0) > 0)
                        .max(Comparator.comparingInt(id -> virtual.getOrDefault(id, 0))).orElse(null);
                if (pick == null) { taken.forEach(this::keepOrDrop); return false; }
                virtual.merge(pick, -1, Integer::sum);
                var chunks = takeStacks(pick, 1);
                if (chunks.isEmpty()) { taken.forEach(this::keepOrDrop); return false; }
                taken.add(chunks.remove(0));
                chunks.forEach(this::keepOrDrop);
            }
            ItemStack result = assembleInMenu(r, game, taken);
            if (result.isEmpty() || !idOf(result).equals(r.output())) {
                dbg("menuCraft " + r.id() + ": menu assembled " + result + ", inputs handed back");
                taken.forEach(this::keepOrDrop);
                return false;
            }
            // Inputs consumed exactly as the recipe states; crafting remainders come back.
            for (ItemStack in : taken) {
                if (!in.isEmpty() && in.getItem().hasCraftingRemainingItem())
                    keepOrDrop(new ItemStack(in.getItem().getCraftingRemainingItem()));
            }
            // Adapter extra inputs the game recipe does not list are still owed.
            int gameSlots = (int) slots.stream().filter(a -> !a.isEmpty()).count();
            int coreSlots = r.inputs().stream().mapToInt(Ingredient::count).sum();
            if (coreSlots > gameSlots) {
                Map<String, Integer> extra = chooseInputs(r, 1);
                if (extra != null) {
                    for (ItemStack in : taken) if (!in.isEmpty()) extra.merge(qualifiedId(in), -1, Integer::sum);
                    extra.forEach((id, n) -> { if (n > 0) removeItems(id, n); });
                }
            }
            keepOrDrop(result);
        }
        return true;
    }

    /** Put taken stacks into the real menu and read back what it assembles. */
    private ItemStack assembleInMenu(Recipe r, net.minecraft.world.item.crafting.Recipe<?> game, List<ItemStack> taken) {
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        var access = net.minecraft.world.inventory.ContainerLevelAccess.create(level(), me.blockPosition());
        if (game instanceof net.minecraft.world.item.crafting.SmithingRecipe) {
            var menu = new net.minecraft.world.inventory.SmithingMenu(0, fake.getInventory(), access);
            for (int i = 0; i < taken.size() && i < 3; i++)
                if (!taken.get(i).isEmpty()) menu.getSlot(i).set(Compat.copyWithCount(taken.get(i), 1));
            ItemStack result = menu.getSlot(3).getItem();
            return result.isEmpty() ? ItemStack.EMPTY : result.copy();
        }
        // Crafting grid: shaped recipes state their width; shapeless and custom grids
        // are tried at the width their slot count implies, then full width.
        List<Integer> widths = new ArrayList<>();
        if (game instanceof net.minecraft.world.item.crafting.ShapedRecipe shaped) widths.add(shaped.getWidth());
        else if (taken.size() == 4) widths.add(2);
        if (!widths.contains(3)) widths.add(3);
        for (int width : widths) {
            var menu = new net.minecraft.world.inventory.CraftingMenu(0, fake.getInventory(), access);
            for (int i = 0; i < taken.size(); i++) {
                if (taken.get(i).isEmpty()) continue;
                int cell = (i / width) * 3 + (i % width);
                if (cell >= 9) break;
                menu.getSlot(1 + cell).set(Compat.copyWithCount(taken.get(i), 1));
            }
            ItemStack result = menu.getSlot(0).getItem();
            if (!result.isEmpty() && idOf(result).equals(r.output())) return result.copy();
        }
        return ItemStack.EMPTY;
    }

    void removeItems(String id, int n) {
        // Qualified identities match only stacks holding that fluid; a plain cell removal
        // likewise never spends a filled one that happens to share the item id.
        for (int i = 0; i < me.inventory.getContainerSize() && n > 0; i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || !qualifiedId(s).equals(id)) continue;
            int t = Math.min(n, s.getCount());
            ItemStack remainder = s.getItem().hasCraftingRemainingItem() ? new ItemStack(s.getItem().getCraftingRemainingItem(), t) : ItemStack.EMPTY;
            s.shrink(t); n -= t;
            if (!remainder.isEmpty()) me.inventory.stow(remainder);
        }
        while (n > 0) {
            ItemStack got = me.inventory.takePacked(s -> qualifiedId(s).equals(id), n); // the rest comes out of a backpack
            if (got.isEmpty()) break;
            n -= got.getCount();
            if (got.getItem().hasCraftingRemainingItem())
                keepOrDrop(new ItemStack(got.getItem().getCraftingRemainingItem(), got.getCount()));
        }
    }

    /** A fresh stack of an identity, fluid and all: a qualified id (a diesel cell) is not a
     *  registry id, and minting its base item alone would hand over an empty cell. */
    ItemStack stackOf(String id, int n) {
        ItemStack stack = new ItemStack(itemOf(id), n);
        String fluid = dev.playertwo.core.knowledge.Filled.fluid(id);
        return fluid == null ? stack : Compat.withFluid(stack, fluid, level().getServer());
    }

    void giveItem(String id, int n) { keepOrDrop(stackOf(id, n)); }

    /**
     * Take {@code n} of an item out of the inventory as the stacks they actually are, data
     * and all: a filled Tech Reborn cell is the same item id as an empty one, and a machine
     * fed a freshly minted plain stack would see an empty cell and never start. Distinct
     * stacks stay distinct chunks, so two different filled cells land in two machine slots.
     */
    List<ItemStack> takeStacks(String id, int n) {
        List<ItemStack> out = new ArrayList<>();
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (!s.isEmpty() && qualifiedId(s).equals(id)) slots.add(i);
        }
        slots.sort(Comparator.comparingInt(i -> Compat.enchantments(me.inventory.getItem(i)).isEmpty() ? 1 : 0));
        for (int i : slots) {
            if (n <= 0) break;
            ItemStack s = me.inventory.getItem(i);
            int t = Math.min(n, s.getCount());
            out.add(Compat.copyWithCount(s, t));
            s.shrink(t);
            n -= t;
        }
        while (n > 0) {
            ItemStack got = me.inventory.takePacked(s -> qualifiedId(s).equals(id), n);
            if (got.isEmpty()) break;
            out.add(got);
            n -= got.getCount();
        }
        return out;
    }

    /** Furnace, blast furnace and smoker: find or place one, load input and fuel, wait, collect. */
    private Status stationCraft(Recipe r, int runs, RecipeSupport sup) {
        lastStationTick = me.tickCount;
        if (station == null) KnowledgeLoader.LOG.debug("craft {} x{} via {} ({})", r.id(), runs, sup.station(), sup.mode());
        Block stationBlock = BuiltInRegistries.BLOCK.get(Compat.id(sup.station()));
        if (station != null && !level().getBlockState(station).is(stationBlock)
                && !sup.station().equals(KnowledgeLoader.ADAPTERS.stationAliases().get(
                        BuiltInRegistries.BLOCK.getKey(level().getBlockState(station).getBlock()).toString())))
            releaseStation(); // still holding a different one
        if (station == null) {
            if (!scaffold.isEmpty() && tearDownScaffold() == Status.RUNNING) return Status.RUNNING;
            station = findStation(stationBlock);
            // The same station under another block id (an improved blast furnace standing
            // where a blast furnace is wanted) counts, and is worked the same way.
            if (station == null) for (var alias : KnowledgeLoader.ADAPTERS.stationAliases().entrySet()) {
                if (!alias.getValue().equals(sup.station())
                        || !BuiltInRegistries.BLOCK.containsKey(Compat.id(alias.getKey()))) continue;
                station = findStation(BuiltInRegistries.BLOCK.get(Compat.id(alias.getKey())));
                if (station != null) break;
            }
            // A standing station's gaps are filled from what is carried; a serving container
            // the recipe names is not a gap that can be left: without it the meal never serves.
            if (station != null && !ensureSetup(r, sup, false)) { releaseStation(); return Status.FAILED; }
            if (station == null) {
                if (count(sup.station()) == 0) { fail("I need a " + sup.station()); return Status.FAILED; }
                var setup = KnowledgeLoader.ADAPTERS.setup(r.type());
                station = setup == null ? placeStation(stationBlock, sup.station())
                        : placeStationWithSetup(stationBlock, sup.station(), r, sup, setup);
                if (station == null) return setupFailed ? Status.FAILED : makeRoom() ? Status.RUNNING : Status.FAILED;
            }
            stationPhase = 0; stationWait = 0; produced = 0; stationTankSeen = 0;
            KnowledgeLoader.LOG.debug("station {} for {} at {}", sup.station(), r.id(), station);
        }
        if (skipBlocked(station)
                && me.getEyePosition().distanceToSqr(Vec3.atCenterOf(station)) > REACH_SQ) {
            // Approach to this station already wedged and was skipped; do not
            // re-approach it unchanged. Release it so the next tick places a
            // carried station (or fails honestly if none is carried).
            releaseStation();
            return Status.RUNNING;
        }
        // Menu-only stations (crafting table, stonecutter, smithing table) have no inventory to
        // insert into: stand at the placed/found station and work the recipe by hand, as a player
        // works its menu. A station with a block entity goes through the machine path below.
        if (stationBlock == net.minecraft.world.level.block.Blocks.CRAFTING_TABLE
                || sup.mode() == RecipeSupport.Mode.STATION && level().getBlockEntity(station) == null) {
            Vec3 at = Vec3.atCenterOf(station);
            if (!walkTo(station)) return Status.RUNNING;
            me.getLookControl().setLookAt(at.x, at.y, at.z);
            me.swing(InteractionHand.MAIN_HAND);
            if (handCraft(r, runs)) return Status.SUCCESS; fail("I'm missing ingredients for " + r.output()); return Status.FAILED; // the station is packed up shortly after the last use
        }
        BlockEntity be = level().getBlockEntity(station);
        if (stationPhase == 0) PolymorphSupport.choose(be, r.id());
        if (sup.mode() == RecipeSupport.Mode.STATION_TOOL && !(be instanceof AbstractFurnaceBlockEntity)) return toolStationStep(r, runs, sup);
        if (!(be instanceof AbstractFurnaceBlockEntity furnace) || r.inputs().size() != 1) return machineStep(r, runs, sup);
        Vec3 c = Vec3.atCenterOf(station);
        if (!walkTo(station)) return Status.RUNNING;
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        if (stationPhase == 0) {
            Map<String, Integer> use = chooseInputs(r, runs);
            if (use == null) { releaseStation(); fail("I'm missing ingredients"); return Status.FAILED; }
            for (var e : use.entrySet()) {
                removeItems(e.getKey(), e.getValue());
                ItemStack cur = furnace.getItem(0);
                furnace.setItem(0, cur.isEmpty() ? stackOf(e.getKey(), e.getValue())
                        : Compat.copyWithCount(cur, cur.getCount() + e.getValue()));
            }
            if (!loadFuel(furnace, runs, r.output())) { releaseStation(); fail("I've no fuel for the furnace"); return Status.FAILED; }
            stationPhase = 1;
        }
        // Keep the fire lit if a long batch outlasts the first load.
        if (furnace.getItem(1).isEmpty() && !furnace.getItem(0).isEmpty()) loadFuel(furnace, 1, r.output());
        ItemStack out = furnace.getItem(2);
        if (!out.isEmpty() && idOf(out).equals(r.output())) {
            int take = out.getCount();
            int before = count(r.output());
            furnace.setItem(2, ItemStack.EMPTY);
            keepOrDrop(out); // the stack as it came out, components and all
            produced += Math.max(0, count(r.output()) - before); // only what actually landed
            if (produced < take) {
                dbg("smelted " + r.output() + " did not fit in inventory");
                event("craft", "stationCraft", "output-dropped", station, r.output());
            }
        }
        if (produced >= runs * r.outputCount() && furnace.getItem(0).isEmpty() && furnace.getItem(2).isEmpty()) {
            // The batch's experience, claimed once as a player taking the whole stack would get it:
            // claimed item by item, a recipe worth a fraction of a point would mostly round away.
            float worth = Compat.furnaceExperience(level(), furnace);
            int points = (int) worth + (worth % 1 != 0 && me.getRandom().nextFloat() < worth % 1 ? 1 : 0);
            dbg("furnace batch worth " + worth + " xp -> " + points);
            if (points > 0) me.gainXp(points, "furnace");
            releaseStation();
            return Status.SUCCESS;
        }
        if (++stationWait > 20 * 15 * Math.max(1, runs) + 400) { releaseStation(); return Status.FAILED; }
        return Status.RUNNING;
    }

    private int produced;
    private Map<String, Integer> inserted = Map.of();

    /** Fluid goes into a machine by emptying buckets into it; the empty ones come back. */
    private boolean pour(String bucket, int count) {
        for (int i = 0; i < count; i++) {
            ItemStack left = Platform.pour(level(), station, new ItemStack(itemOf(bucket)));
            if (left == null) return i > 0;
            removeItems(bucket, 1);
            if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
        }
        return true;
    }

    /** A faucet over a table or basin whose tanks beside it hold the fluid; the station name says which of each. */
    BlockPos faucetFor(String station) {
        String[] want = station.split("\\|"); // cast|block|fluid, or melt|block
        BlockPos c = me.blockPosition(), best = null;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-10, -4, -10), c.offset(10, 5, 10))) {
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).getPath().endsWith("faucet")) continue;
            if (!KnowledgeLoader.ADAPTERS.stationAlias(BuiltInRegistries.BLOCK.getKey(level().getBlockState(p.below()).getBlock()).toString()).equals(want[1])) continue;
            boolean fed = switch (want[0]) {
                case "melt" -> smeltery().behind(p) != null;
                case "melter" -> smeltery().beside(p, KnowledgeLoader.ADAPTERS.melters()) != null;
                case "alloyer" -> smeltery().beside(p, KnowledgeLoader.ADAPTERS.alloyers()) != null;
                default -> feeding(p).contains(want[2]);
            };
            if (fed && (best == null || p.distSqr(c) < best.distSqr(c))) best = p.immutable();
        }
        return best;
    }

    private Set<String> feeding(BlockPos faucet) {
        Set<String> out = new HashSet<>();
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values())
            if (d != net.minecraft.core.Direction.DOWN) out.addAll(Platform.fluids(level(), faucet.relative(d)));
        return out;
    }

    private SmelteryWork smelteryWork;
    private SmelteryWork smeltery() { return smelteryWork != null ? smelteryWork : (smelteryWork = new SmelteryWork(this, me)); }

    @Override
    public Status smeltery(boolean empty) { return empty ? smeltery().empty() : smeltery().report(); }
    private EnchantWork enchanting() { return enchantWork != null ? enchantWork : (enchantWork = new EnchantWork(this, me)); }
    @Override public Status enchant(String item, String enchantment) { markWork(); return enchanting().enchant(item, enchantment); }
    @Override public Status anvil(String item, boolean combine) { markWork(); return enchanting().anvil(item, combine); }
    @Override public Status grindstone(String item) { markWork(); return enchanting().grindstone(item); }
    @Override public List<Need> interactionNeeds(String name, String item) {
        return enchanting().interactionNeeds(name, item);
    }
    @Override public int levelBlocker() { return enchanting().levelBlocker; }
    @Override public int experienceLevel() { return me.experience().level(); }
    @Override public String experienceItem() {
        // Derived from the item registry: whatever item class grants experience on use.
        for (var item : BuiltInRegistries.ITEM)
            if (item instanceof net.minecraft.world.item.ExperienceBottleItem)
                return BuiltInRegistries.ITEM.getKey(item).toString();
        return null;
    }
    private int gainLevelWait;
    @Override public Status gainLevels(int levels) {
        if (me.experience().level() >= levels) return Status.SUCCESS;
        String bottle = experienceItem();
        // Orbs from earlier throws, any age, within reach are ours.
        int points = 0;
        for (var orb : level().getEntitiesOfClass(net.minecraft.world.entity.ExperienceOrb.class,
                me.getBoundingBox().inflate(3.0), e -> e.isAlive())) {
            points += orb.getValue(); orb.discard();
        }
        if (points > 0) me.gainXp(points, "bottle");
        if (me.experience().level() >= levels) return Status.SUCCESS;
        if (bottle == null || count(bottle) == 0) {
            // A thrown bottle may still be in flight; wait briefly before failing.
            if (++gainLevelWait <= 40) return Status.RUNNING;
            gainLevelWait = 0;
            return Status.FAILED;
        }
        gainLevelWait = 0;
        // Throw one bottle at our feet through the real item use, absorb its orbs.
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setXRot(90f);
        ItemStack hand = new ItemStack(item(bottle), 1);
        fake.setItemInHand(InteractionHand.MAIN_HAND, hand);
        fake.gameMode.useItem(fake, level(), hand, InteractionHand.MAIN_HAND);
        removeItems(bottle, 1);
        me.swing(InteractionHand.MAIN_HAND);
        absorbXp(me.getBoundingBox().inflate(3.0), "bottle");
        return Status.RUNNING;
    }

    /** Waiting beside a station isn't being stuck. */
    void waitingAt(BlockPos p) { station = p; lastStationTick = me.tickCount; }

    static Item item(String id) {
        return BuiltInRegistries.ITEM.get(Compat.id(dev.playertwo.core.knowledge.Filled.base(id)));
    }

    private BlockPos casting;
    private int castWait, cast;

    Status castCraft(Recipe r, int runs, RecipeSupport sup) {
        if (casting == null) {
            BlockPos faucet = faucetFor(sup.station());
            if (faucet == null) { fail("there's no faucet with that fluid over a table nearby"); return Status.FAILED; }
            if (!walkTo(faucet.below())) return Status.RUNNING;
            var pour = KnowledgeLoader.ADAPTERS.pour(r.id());
            if (pour != null) {
                String kind = sup.station().split("\\|")[0];
                Status melted = switch (kind) {
                    case "melter" -> smeltery().meltInMelter(faucet, r.id(), pour);
                    case "alloyer" -> smeltery().alloyInAlloyer(faucet, r.id(), pour);
                    default -> smeltery().melt(faucet, r.id(), pour);
                };
                if (melted != Status.SUCCESS) return melted;
            }
            // what was melted is already in the smeltery; the rest is the cast
            for (Ingredient in : pour == null ? r.inputs() : r.inputs().subList(0, r.inputs().size() - pour.melts().size())) {
                // A cast left in the basin by a failed pour is already set: replanning the
                // same cast must not fail trying to insert a second one.
                var held = Platform.contents(level(), faucet.below());
                if (held != null && held.stream().anyMatch(st -> !st.isEmpty() && in.alternatives().contains(idOf(st)))) continue;
                String id = in.alternatives().stream().filter(a -> count(a) > 0).findFirst().orElse(null);
                if (id == null || Platform.insert(level(), faucet.below(), new ItemStack(itemOf(id))) == 0) { fail("I couldn't set the cast"); return Status.FAILED; }
                removeItems(id, 1);
            }
            useOn(faucet, "minecraft:air");
            casting = faucet.below(); castWait = 0; cast = 0;
            return Status.RUNNING;
        }
        station = casting; lastStationTick = me.tickCount;
        var pour = KnowledgeLoader.ADAPTERS.pour(r.id());
        ItemStack out = Platform.extract(level(), casting, itemOf(r.output()), r.outputCount());
        if (!out.isEmpty()) {
            keepOrDrop(out);
            // a reusable cast stays on the table
            for (Ingredient in : pour == null ? r.inputs() : r.inputs().subList(0, r.inputs().size() - pour.melts().size())) for (String a : in.alternatives()) {
                ItemStack back = Platform.extract(level(), casting, itemOf(a), 1);
                if (!back.isEmpty()) { keepOrDrop(back); break; }
            }
            casting = null; releaseStation();
            return Status.SUCCESS; // one pour at a time; the brain asks again for the rest
        }
        if (++castWait > 20 * 60) {
            dbg("cast timed out at " + casting.toShortString() + " for " + r.id()
                    + ", basin holds " + Platform.contents(level(), casting)
                    + ", tanks " + Platform.tankContents(level(), casting));
            casting = null; releaseStation(); fail("nothing was cast: is there enough fluid?"); return Status.FAILED;
        }
        return Status.RUNNING;
    }

    /** Give the station a fresh redstone signal from a lever or button beside it. */
    private boolean pulse(BlockPos at) {
        for (BlockPos p : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
            BlockState s = level().getBlockState(p);
            boolean lever = s.getBlock() instanceof net.minecraft.world.level.block.LeverBlock;
            if (!lever && !(s.getBlock() instanceof net.minecraft.world.level.block.ButtonBlock)) continue;
            if (lever && s.getValue(net.minecraft.world.level.block.LeverBlock.POWERED)) useOn(p.immutable(), "minecraft:air");
            useOn(p.immutable(), "minecraft:air");
            return true;
        }
        return false;
    }

    private String pedestalKey;
    private int pedestalWait;

    /** A standing blood altar's tier from its rune rings, mirroring Blueprints.bloodAltar. */
    private int bloodAltarTier(BlockPos altar) {
        java.util.function.Predicate<BlockPos> rune = q -> BuiltInRegistries.BLOCK.getKey(
                level().getBlockState(q).getBlock()).toString().equals("bloodmagic:blankrune");
        int tier = 1;
        boolean t2 = true;
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
            if ((x != 0 || z != 0) && !rune.test(altar.offset(x, -1, z))) t2 = false;
        if (!t2) return tier;
        tier = 2;
        boolean t3 = true;
        for (int i = -2; i <= 2; i++)
            if (!rune.test(altar.offset(3, -2, i)) || !rune.test(altar.offset(-3, -2, i))
                    || !rune.test(altar.offset(i, -2, 3)) || !rune.test(altar.offset(i, -2, -3))) t3 = false;
        if (!t3) return tier;
        tier = 3;
        boolean t4 = true;
        for (int i = -3; i <= 3; i++)
            if (!rune.test(altar.offset(5, -3, i)) || !rune.test(altar.offset(-5, -3, i))
                    || !rune.test(altar.offset(i, -3, 5)) || !rune.test(altar.offset(i, -3, -5))) t4 = false;
        if (!t4) return tier;
        tier = 4;
        boolean t5 = true;
        for (int i = -6; i <= 6; i++)
            if (!rune.test(altar.offset(8, -4, i)) || !rune.test(altar.offset(-8, -4, i))
                    || !rune.test(altar.offset(i, -4, 8)) || !rune.test(altar.offset(i, -4, -8))) t5 = false;
        return t5 ? 5 : tier;
    }

    /** Source in a jar/relay block entity's saved tag, else -1. */
    private int sourceAt(BlockPos p) {
        String tag = Compat.savedTag(level().getBlockEntity(p));
        var m = java.util.regex.Pattern.compile("[{,]source:(-?\\d+)").matcher(tag);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    /** Place a carried block in a free cell beside a target (jar by station, sourcelink by jar). */
    private BlockPos placeBeside(BlockPos target, String itemId) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if (dx == 0 && dz == 0) continue;
            BlockPos q = target.offset(dx, 0, dz);
            if (level().getBlockState(q).isAir() && level().getBlockState(q.below()).isSolid() && mayChange(q)) {
                level().setBlock(q, BuiltInRegistries.BLOCK.get(Compat.id(itemId)).defaultBlockState(), 3);
                removeItems(itemId, 1);
                placedStations.put(q, itemId);
                return q.immutable();
            }
        }
        return null;
    }

    private String arsKey;
    private int arsWait;

    /**
     * Ars standing supply: before pedestal inputs go on, make sure a source jar in the
     * station's reach (imbuement 2, apparatus 10) holds the recipe's sourceCost. An
     * empty jar is fed by drop-feeding a nearby sourcelink charcoal (volcanic) or food
     * (mycelial); no sourcelink but one carried is placed beside the jar; no jar but
     * jar+sourcelink carried are placed by the station. Null to proceed, RUNNING while
     * source generates, FAILED naming the missing piece. Inputs are not thrown first:
     * they would sit on pedestals while an empty jar never fills.
     */
    private Status arsSupply(Recipe r, RecipeSupport sup, BlockPos at) {
        if (!r.type().startsWith("ars_nouveau:") || r.heat() <= 0) return null;
        int range = sup.station().equals("ars_nouveau:imbuement_chamber") ? 2 : 10;
        BlockPos jar = null; int best = -1;
        for (BlockPos q : BlockPos.betweenClosed(at.offset(-range, -2, -range), at.offset(range, 2, range))) {
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString()
                    .equals("ars_nouveau:source_jar")) continue;
            int have = Math.max(0, sourceAt(q));
            if (have > best) { best = have; jar = q.immutable(); }
        }
        String key = r.id() + "|" + at.toShortString();
        if (jar != null && best >= r.heat()) { arsKey = null; return null; }
        if (!key.equals(arsKey)) { arsKey = key; arsWait = 0; }
        // Place a carried jar/sourcelink where they are missing.
        if (jar == null && count("ars_nouveau:source_jar") > 0) {
            jar = placeBeside(at, "ars_nouveau:source_jar");
            if (jar != null) dbg("ars supply: placed source jar at " + jar.toShortString() + " for " + r.id());
        }
        if (jar == null) {
            arsKey = null;
            fail("that needs " + r.heat() + " source in a jar within " + range + " blocks of the " + sup.station());
            return Status.FAILED;
        }
        List<BlockPos> links = new ArrayList<>();
        for (BlockPos q : BlockPos.betweenClosed(jar.offset(-5, -2, -5), jar.offset(5, 2, 5))) {
            String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString();
            if (id.startsWith("ars_nouveau:") && id.endsWith("_sourcelink")) links.add(q.immutable());
        }
        if (links.isEmpty() && count("ars_nouveau:volcanic_sourcelink") > 0) {
            BlockPos placed = placeBeside(jar, "ars_nouveau:volcanic_sourcelink");
            if (placed != null) { links.add(placed); dbg("ars supply: placed volcanic sourcelink at " + placed.toShortString()); }
        }
        if (links.isEmpty()) {
            arsKey = null;
            fail("the source jar by the " + sup.station() + " holds " + best + " of " + r.heat()
                    + " source and no sourcelink is near it to fill it");
            return Status.FAILED;
        }
        if (arsWait % 100 == 0) {
            String fuel = null;
            for (BlockPos link : links) {
                String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(link).getBlock()).toString();
                List<String> foods = id.contains("mycelial")
                        ? List.of("minecraft:bread", "minecraft:cooked_beef", "minecraft:baked_potato", "minecraft:carrot")
                        : List.of("minecraft:charcoal", "minecraft:coal");
                fuel = foods.stream().filter(f -> count(f) > 0).findFirst().orElse(null);
                if (fuel == null) continue;
                for (int i = 0; i < 4 && count(fuel) > 0; i++) {
                    removeItems(fuel, 1);
                    ItemEntity ie = new ItemEntity(level(), link.getX() + 0.5, link.getY() + 0.5, link.getZ() + 0.5,
                            new ItemStack(itemOf(fuel), 1), 0, 0, 0);
                    ie.setPickUpDelay(32000);
                    level().addFreshEntity(ie);
                }
            }
            dbg("ars supply: jar at " + jar.toShortString() + " holds " + best + "/" + r.heat()
                    + " source for " + r.id() + ", fed " + fuel + " to " + links.size() + " sourcelink(s)");
            if (fuel == null && best <= 0) {
                arsKey = null;
                fail("the source jar holds " + best + " of " + r.heat() + " source and I carry no charcoal or food to feed its sourcelink");
                return Status.FAILED;
            }
        }
        patient();
        if (++arsWait > 20 * 180) {
            arsKey = null;
            fail("source jar only reached " + best + " of " + r.heat() + " source in 180 seconds");
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    /** Inputs onto the pedestals around the station, the last one into the station, then wait for what comes of it. */
    private Status pedestalCraft(Recipe r, int runs, RecipeSupport sup) {
        BlockPos at = findStation(BuiltInRegistries.BLOCK.get(Compat.id(sup.station())));
        if (at == null) { fail("I can't see a " + sup.station()); return Status.FAILED; }
        if (!walkTo(at)) return Status.RUNNING;
        station = at; lastStationTick = me.tickCount;
        String key = r.id() + "|" + at.toShortString();
        if (!key.equals(pedestalKey)) {
            Status supply = arsSupply(r, sup, at);
            if (supply != null) return supply;
        }
        int before = count(r.output());
        ItemStack out = Platform.extract(level(), at, itemOf(r.output()), r.outputCount());
        if (!key.equals(pedestalKey)) {
            if (!out.isEmpty()) keepOrDrop(out); // left over from earlier
            Block stand = BuiltInRegistries.BLOCK.get(Compat.id(KnowledgeLoader.ADAPTERS.pedestal(r.type())));
            List<BlockPos> stands = new ArrayList<>();
            for (BlockPos p : BlockPos.betweenClosed(at.offset(-6, -2, -6), at.offset(6, 3, 6))) {
                if (!level().getBlockState(p).is(stand)) continue;
                var held = Platform.contents(level(), p);
                if (held == null || held.stream().allMatch(ItemStack::isEmpty)) stands.add(p.immutable());
            }
            // One item to a pedestal; every input but the last, which goes into the station.
            List<String> ring = new ArrayList<>();
            Map<String, Integer> have = inventory();
            String centre = null;
            for (int i = 0; i < r.inputs().size(); i++) {
                Ingredient ing = r.inputs().get(i);
                for (int n = 0; n < ing.count(); n++) {
                    String id = ing.alternatives().stream().filter(a -> have.getOrDefault(a, 0) > 0).findFirst().orElse(null);
                    if (id == null) { releaseStation(); fail("I'm missing ingredients"); return Status.FAILED; }
                    have.merge(id, -1, Integer::sum);
                    if (i == r.inputs().size() - 1) centre = id; else ring.add(id);
                }
            }
            if (stands.size() < ring.size()) { releaseStation(); fail("it needs " + ring.size() + " empty pedestals nearby"); return Status.FAILED; }
            for (int i = 0; i < ring.size(); i++) useOn(stands.get(i), ring.get(i));
            useOn(at, centre);
            if (KnowledgeLoader.ADAPTERS.switched(r.type()) && !pulse(at)) { releaseStation(); fail("it needs a lever or button beside it"); return Status.FAILED; }
            pedestalKey = key; pedestalWait = 0;
            return Status.RUNNING;
        }
        if (!out.isEmpty()) keepOrDrop(out);
        if (count(r.output()) > before) {
            pedestalKey = null; releaseStation();
            return Status.SUCCESS; // one at a time; the brain asks again for the rest
        }
        if (++pedestalWait > 20 * 60) { pedestalKey = null; releaseStation(); fail(sup.station() + " produced nothing: does it need power or a signal?"); return Status.FAILED; }
        return Status.RUNNING;
    }

    /** Walk to beside the station: its setup may be a campfire under it or casing around it, not a path. */
    private boolean walkToStation() {
        Vec3 c = Vec3.atCenterOf(station);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        // Standing in or on the station itself is not "beside it": a blade-up mechanical saw
        // cuts whoever stands on it, and building one can leave us right there (nightly #87).
        boolean onStation = me.blockPosition().equals(station) || me.blockPosition().below().equals(station);
        if (!onStation && me.getEyePosition().distanceToSqr(c) <= REACH_SQ) { me.getNavigation().stop(); return true; }
        double dx = me.getX() - c.x, dz = me.getZ() - c.z;
        if (Math.abs(dx) >= Math.abs(dz)) { dx = Math.signum(dx == 0 ? 1 : dx); dz = 0; }
        else { dz = Math.signum(dz == 0 ? 1 : dz); dx = 0; }
        // Beside-the-station is a goal cell for unified navigation, not a vanilla hop
        // that wedges when the station sits in a cave/wall/water.
        BlockPos beside = new BlockPos((int) Math.floor(c.x + dx * 2), me.getBlockY(), (int) Math.floor(c.z + dz * 2));
        if (me.getNavigation().isDone() && approachNodes == null) travelNav(beside);
        else if (approachNodes != null) followApproach(beside.above(2));
        return false;
    }

    boolean walkTo(BlockPos p) {
        Vec3 c = Vec3.atCenterOf(p);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        // "Within reach of this cell" is gotoWithinReach's whole contract:
        // standable spot, walk/dig/bridge/pillar/swim costed in one plan.
        // walkTo's own vanilla-first-then-adjacent-cell escalation stranded
        // chest fetch underground (segments 51229987772) and left stations
        // just out of reach when moveTo(centre) gave up short (iron segment
        // run 50604823642).
        escaping = false; // goto owns movement; escape must not override it
        return gotoWithinReach(p);
    }

    /** The registry item behind an identity; a qualified id names its base item plus a fluid. */
    private Item itemOf(String id) {
        return BuiltInRegistries.ITEM.get(Compat.id(dev.playertwo.core.knowledge.Filled.base(id)));
    }

    /**
     * The station and the same-block cells around it: a formed multiblock (a coke oven) is
     * many blocks of one id, and only some of its parts take or give items, so the nearest
     * part is not necessarily a way in. Nearest first, within a multiblock's reach.
     */
    private List<BlockPos> stationParts() {
        List<BlockPos> out = new ArrayList<>();
        Block block = level().getBlockState(station).getBlock();
        for (int dx = -2; dx <= 2; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -2; dz <= 2; dz++) {
            BlockPos p = station.offset(dx, dy, dz);
            if (level().getBlockState(p).getBlock() == block) out.add(p.immutable());
        }
        out.sort(java.util.Comparator.comparingDouble(p -> p.distSqr(station)));
        return out;
    }

    /**
     * A manual-only machine's own inventory (an IE crude blast furnace takes no automated
     * input at all; a player loads it through its screen). Found reflectively — a
     * getInventory()/inventory handler with slots — so no mod is linked against. Null if
     * the part has none. Slot validity is the handler's own, as in its screen.
     */
    private Object stationInventory(BlockPos part) {
        Object be = level().getBlockEntity(part);
        if (be == null) return null;
        // The inventory may sit on the block entity itself or on a state object it holds
        // (IE's multiblock logic/state split: getHelper().getState().inventory).
        List<Object> holders = new ArrayList<>(List.of(be));
        try {
            var getHelper = be.getClass().getMethod("getHelper");
            getHelper.setAccessible(true);
            Object helper = getHelper.invoke(be);
            if (helper != null) {
                var getState = helper.getClass().getMethod("getState");
                getState.setAccessible(true);
                Object state = getState.invoke(helper);
                if (state != null) holders.add(state);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        for (String getter : List.of("getState", "getLogic")) {
            try {
                Object held = be.getClass().getMethod(getter).invoke(be);
                if (held != null) holders.add(held);
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
        for (Object holder : holders)
            for (Class<?> c = holder.getClass(); c != null; c = c.getSuperclass()) {
                for (String method : List.of("getInventory", "getItemHandler")) {
                    try {
                        var m = c.getDeclaredMethod(method);
                        m.setAccessible(true);
                        Object inv = m.invoke(holder);
                        if (inv != null && hasSlots(inv)) return inv;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
                for (String field : List.of("inventory", "itemHandler", "items")) {
                    try {
                        var f = c.getDeclaredField(field);
                        f.setAccessible(true);
                        Object inv = f.get(holder);
                        if (inv != null && hasSlots(inv)) return inv;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
        return null;
    }

    private static boolean hasSlots(Object inv) {
        // getSlots alone is not proof of an item handler: Create's saw inventory returns the
        // list of its slots, and treating that as a count crashed the server (nightly #88).
        try { return inv.getClass().getMethod("getSlots").getReturnType() == int.class; }
        catch (NoSuchMethodException e) { return false; }
    }

    private static int slotsOf(Object inv) {
        try {
            Object n = inv.getClass().getMethod("getSlots").invoke(inv);
            return n instanceof Number num ? num.intValue() : 0;
        } catch (ReflectiveOperationException | RuntimeException e) { return 0; }
    }

    /** Put a stack into a manual machine's inventory, into a slot that accepts it. */
    private int insertManual(ItemStack give) {
        String seen = "no inventory found";
        for (BlockPos part : stationParts()) {
            Object inv = stationInventory(part);
            if (inv == null) continue;
            seen = inv.getClass().getName() + " slots=" + slotsOf(inv);
            for (int slot = 0; slot < slotsOf(inv); slot++) {
                try {
                    var valid = inv.getClass().getMethod("isItemValid", int.class, ItemStack.class);
                    if (!(boolean) valid.invoke(inv, slot, give)) continue;
                    ItemStack left = (ItemStack) inv.getClass()
                            .getMethod("insertItem", int.class, ItemStack.class, boolean.class)
                            .invoke(inv, slot, give.copy(), false);
                    int in = give.getCount() - left.getCount();
                    if (in > 0) return in;
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
        }
        dbg("manual insert of " + idOf(give) + " refused: " + seen);
        return 0;
    }

    /** Take a stack out of a manual machine's inventory, as its screen would. */
    private ItemStack extractManual(String id, int max) {
        for (BlockPos part : stationParts()) {
            Object inv = stationInventory(part);
            if (inv == null) continue;
            for (int slot = 0; slot < slotsOf(inv); slot++) {
                try {
                    ItemStack inSlot = (ItemStack) inv.getClass().getMethod("getStackInSlot", int.class).invoke(inv, slot);
                    if (inSlot.isEmpty() || !idOf(inSlot).equals(id)) continue;
                    ItemStack out = (ItemStack) inv.getClass()
                            .getMethod("extractItem", int.class, int.class, boolean.class)
                            .invoke(inv, slot, max, false);
                    if (!out.isEmpty()) return out;
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
        }
        return ItemStack.EMPTY;
    }

    /** Insert through the loader's item storage, falling back to a plain container block entity (a campfire). */
    private int insertStation(ItemStack give) {
        for (BlockPos part : stationParts()) {
            int in = Platform.insert(level(), part, give);
            if (in > 0) return in;
        }
        int manual = insertManual(give);
        if (manual > 0) return manual;
        if (!(level().getBlockEntity(station) instanceof net.minecraft.world.Container box)) return 0;
        for (int i = 0; i < box.getContainerSize(); i++) {
            if (!box.getItem(i).isEmpty() || !box.canPlaceItem(i, give)) continue;
            box.setItem(i, give.copy()); box.setChanged();
            return give.getCount();
        }
        // Some stations refuse both routes for a legitimate input (Tech Reborn's iron alloy furnace
        // takes neither its second alloy input through item storage nor canPlaceItem): as a last
        // resort put it in the first empty slot, inputs coming first in these inventories.
        for (int i = 0; i < box.getContainerSize(); i++) {
            if (!box.getItem(i).isEmpty()) continue;
            box.setItem(i, give.copy()); box.setChanged();
            return give.getCount();
        }
        return 0;
    }

    private ItemStack extractStation(String id, int max) {
        // The slurry chain's crystals come out of the crystallizer east of the washer,
        // not out of the dissolution chamber the ore went into.
        if (BuiltInRegistries.BLOCK.getKey(level().getBlockState(station).getBlock()).toString()
                .equals("mekanism:chemical_dissolution_chamber")) {
            BlockPos crystallizer = nearbyBlock("mekanism:chemical_crystallizer", 8);
            if (crystallizer != null) {
                ItemStack out = Platform.extract(level(), crystallizer, itemOf(id), max);
                if (!out.isEmpty()) return out;
            }
        }
        // A qualified identity (a diesel cell) must come out as that fluid, not whichever
        // cell the storage hands over first; plain identities keep the plain route, and a
        // plain cell extraction likewise skips filled cells sharing the item id.
        boolean qualified = dev.playertwo.core.knowledge.Filled.isQualified(id);
        ItemStack template = null;
        if (qualified) {
            template = Compat.withFluid(new ItemStack(itemOf(dev.playertwo.core.knowledge.Filled.base(id))),
                    dev.playertwo.core.knowledge.Filled.fluid(id), level().getServer());
        }
        for (BlockPos part : stationParts()) {
            if (level().getBlockEntity(part) instanceof net.minecraft.world.Container box)
                for (int i = 0; i < box.getContainerSize(); i++) {
                    ItemStack s = box.getItem(i);
                    if (s.isEmpty() || !qualifiedId(s).equals(id)) continue;
                    ItemStack taken = box.removeItem(i, max); box.setChanged();
                    return taken;
                }
            ItemStack out = qualified ? Platform.extractMatching(level(), part, template, max)
                    : Platform.extract(level(), part, itemOf(id), max);
            if (!out.isEmpty() && qualifiedId(out).equals(id)) return out;
            if (!out.isEmpty()) {
                // Plain route handed over a filled variant: put it back rather than
                // counting the wrong fluid as the result.
                Platform.insert(level(), part, out);
            }
        }
        return qualified ? ItemStack.EMPTY : extractManual(id, max);
    }

    private int stationOutputBefore;
    private final java.util.Set<Integer> stationDropsBefore = new java.util.HashSet<>();

    /**
     * Creosote auto-bucket: a coke run ordered for coal coke/charcoal leaves 500 mB a run
     * in the oven's tank, and repeated runs fill it until the oven stops. When a full
     * bucket's worth stands there and an empty bucket is carried, fill it as the craft
     * completes instead of waiting for a separate bucket order.
     */
    private void drainCreosote() {
        if (station == null || count("minecraft:bucket") == 0) return;
        String block = BuiltInRegistries.BLOCK.getKey(level().getBlockState(station).getBlock()).toString();
        if (!block.equals("immersiveengineering:coke_oven")) return;
        for (BlockPos part : stationParts()) {
            int amount = Platform.tankContents(level(), part).getOrDefault("immersiveengineering:creosote", 0);
            if (amount < 1000) continue;
            ItemStack filled = Platform.fill(level(), part, new ItemStack(itemOf("minecraft:bucket")), false);
            if (filled == null || filled.isEmpty()) continue;
            removeItems("minecraft:bucket", 1);
            giveItem(idOf(filled), filled.getCount());
            dbg("creosote auto-bucketed at " + part.toShortString() + ": tank had " + amount
                    + " mB, now " + Platform.tankContents(level(), part));
            return;
        }
    }

    /**
     * Create heat, auto-refuelled: a heated/superheated basin recipe (Recipe.heat 1/2, from
     * its heatRequirement) needs the blaze burner under the basin actually burning at that
     * level before inputs go in — charcoal heats (kindling), only a blaze cake superheats
     * (seething). Feeds carried fuel from the side as the refuel order does; false (reason
     * set) when there is no burner under the basin or no fuel that reaches the level, so
     * the craft fails naming the heat instead of waiting out the station timeout cold.
     */
    private boolean feedBlaze(Recipe r) {
        if (r.heat() <= 0 || !(r.type().equals("create:mixing") || r.type().equals("create:compacting"))) return true;
        BlockPos below = station.below();
        String block = BuiltInRegistries.BLOCK.getKey(level().getBlockState(below).getBlock()).toString();
        if (!block.equals("create:blaze_burner")) {
            fail("that recipe needs " + (r.heat() >= 2 ? "superheated" : "heated")
                    + " mixing: a blaze burner under the basin, not " + block);
            return false;
        }
        String state = level().getBlockState(below).toString();
        int have = state.contains("blaze=seething") ? 2 : state.contains("blaze=kindling") ? 1 : 0;
        dbg("blaze check for " + r.id() + ": needs heat " + r.heat() + ", burner " + state);
        if (have >= r.heat()) return true;
        List<String> fuels = r.heat() >= 2 ? List.of("create:blaze_cake")
                : List.of("minecraft:charcoal", "minecraft:coal", "create:blaze_cake");
        String fuel = fuels.stream().filter(f -> count(f) > 0).findFirst().orElse(null);
        if (fuel == null) {
            fail("that recipe needs " + (r.heat() >= 2 ? "a blaze cake to superheat" : "coal or charcoal to heat")
                    + " the blaze burner under the basin");
            return false;
        }
        int before = count(fuel);
        useOn(below, fuel, net.minecraft.core.Direction.WEST);
        dbg("blaze burner under basin fed " + fuel + " for heat " + r.heat() + " (" + r.id()
                + "): " + before + " -> " + count(fuel) + ", state " + level().getBlockState(below));
        return count(fuel) < before;
    }


    /** Nearest standing block of this id within r of the station, or null. */
    private BlockPos nearbyBlock(String id, int r) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(station.offset(-r, -2, -r), station.offset(r, 2, r))) {
            if (!level().hasChunkAt(q)) continue;
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString().equals(id)) continue;
            double d = q.distSqr(station);
            if (d < bestDist) { bestDist = d; best = q.immutable(); }
        }
        return best;
    }

    /**
     * Feed a gas-chain input to the chemical oxidizer beside the station instead of into
     * the station itself: salt for hydrogen chloride, sulfur dust for sulfuric acid. The
     * oxidizer's item slot holds a stack, so a run's 140 salt goes in 64 at a time and
     * the rest tops up while the chamber waits (see the wait loop). Returns how many
     * were taken, or -1 when no oxidizer stands nearby.
     */
    private int feedOxidizer(String item, int n) {
        // Every oxidizer standing nearby, a stack each: the injection chain runs two in
        // parallel because one oxidizes a salt in about five seconds.
        int total = 0;
        boolean any = false;
        for (BlockPos q : BlockPos.betweenClosed(station.offset(-12, -2, -12), station.offset(12, 2, 12))) {
            if (!level().hasChunkAt(q)) continue;
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString()
                    .equals("mekanism:chemical_oxidizer")) continue;
            any = true;
            if (total >= n) continue;
            int in = Platform.insert(level(), q, new ItemStack(itemOf(item), Math.min(n - total, 64)));
            if (in > 0) {
                removeItems(item, in);
                total += in;
                dbg("fed " + in + " " + item + " to the chemical oxidizer at " + q.toShortString());
            }
        }
        return any ? total : -1;
    }

    /**
     * While a gas-fed station waits, keep its supply chain fed from what is carried:
     * water buckets into a separator or washer running dry, salt into the oxidizer.
     * Without this a long purification batch stalls when the first bucket is spent and
     * an injection run starves once the oxidizer's first stack of salt is gone.
     */
    private void topUpGasSupply(Recipe r) {
        if (count("minecraft:water_bucket") > 0) {
            for (String consumer : List.of("mekanism:electrolytic_separator", "mekanism:chemical_washer")) {
                BlockPos at = nearbyBlock(consumer, 12);
                if (at == null) continue;
                int have = Platform.tankContents(level(), at).getOrDefault("minecraft:water", 0);
                if (have >= 1000) continue;
                ItemStack left = Platform.pour(level(), at, new ItemStack(itemOf("minecraft:water_bucket")));
                if (left == null) continue;
                removeItems("minecraft:water_bucket", 1);
                if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
                dbg("topped up the " + consumer + " at " + at.toShortString() + " with a water bucket, tanks "
                        + Platform.tankContents(level(), at));
            }
        }
        if (r.type().equals("mekanism:injecting") && count("mekanism:salt") > 0) {
            boolean low = false;
            for (BlockPos q : BlockPos.betweenClosed(station.offset(-12, -2, -12), station.offset(12, 2, 12))) {
                if (!level().hasChunkAt(q)) continue;
                if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString()
                        .equals("mekanism:chemical_oxidizer")) continue;
                var contents = Platform.contents(level(), q);
                int held = contents == null ? 0 : contents.stream()
                        .filter(st -> !st.isEmpty() && idOf(st).equals("mekanism:salt")).mapToInt(ItemStack::getCount).sum();
                if (held < 16) low = true;
            }
            if (low) feedOxidizer("mekanism:salt", count("mekanism:salt"));
        }
    }

    /**
     * Industrial Foregoing machines whose choice lives in their screen, set the way the
     * screen's buttons set it (the saw-filter precedent): the stonework factory's
     * generator recipe and its four action slots (0 smelt, 1 crush, 2 small craft,
     * 3 big craft, 4 none), the ore laser base's mining depth for the ore being asked
     * for, and the dye mixer's colour. False, with the reason set, where the machine
     * will not take the setting — running it unconfigured would make the wrong thing
     * or nothing, and say neither.
     */
    private boolean configureIndustrialForegoing(Recipe r, RecipeSupport sup) {
        String stationId = sup.station();
        if (!stationId.startsWith("industrialforegoing:")) return true;
        var be = level().getBlockEntity(station);
        if (be == null) return true;
        try {
            switch (stationId) {
                case "industrialforegoing:material_stonework_factory" -> {
                    String generator;
                    int[] actions;
                    if (r.id().startsWith("industrialforegoing:stonework_generate/")) {
                        generator = r.id(); actions = new int[] {4, 4, 4, 4};
                    } else if (r.id().equals("playertwo:stonework/cobblestone_smelt")) {
                        generator = "industrialforegoing:stonework_generate/cobblestone";
                        actions = new int[] {0, 4, 4, 4};
                    } else if (r.id().equals("industrialforegoing:crusher/cobble_gravel")) {
                        generator = "industrialforegoing:stonework_generate/cobblestone";
                        actions = new int[] {1, 4, 4, 4};
                    } else if (r.id().equals("industrialforegoing:crusher/gravel_sand")) {
                        generator = "industrialforegoing:stonework_generate/cobblestone";
                        actions = new int[] {1, 1, 4, 4};
                    } else {
                        fail("I don't know how to set the stonework factory for " + r.output());
                        return false;
                    }
                    setField(be, "generatorRecipe", generator);
                    String[] slots = {"firstRecipeId", "secondRecipeId", "thirdRecipeId", "fourthRecipeId"};
                    for (int i = 0; i < slots.length; i++) setField(be, slots[i], actions[i]);
                    dbg("stonework factory at " + station.toShortString() + " set to " + generator
                            + " actions " + java.util.Arrays.toString(actions) + " for " + r.id());
                }
                case "industrialforegoing:ore_laser_base" -> {
                    // Depth where the wanted ore carries real weight in its rarity table
                    // (the lens in the recipe adds its catalyst weight on top). Biome
                    // gates stay the world's: emerald wants windswept hills, quartz,
                    // glowstone and ancient debris want the nether.
                    int depth = switch (r.output()) {
                        case "minecraft:coal_ore" -> 100; // coal rarity depth 5-132; 100 excludes redstone/diamond (depth_max 16)
                        case "minecraft:diamond_ore", "minecraft:redstone_ore",
                             "minecraft:lapis_ore", "minecraft:raw_gold" -> 10;
                        case "minecraft:emerald_ore" -> 20;
                        case "minecraft:nether_quartz_ore", "minecraft:glowstone" -> 50;
                        case "minecraft:ancient_debris" -> 10;
                        default -> 10;
                    };
                    setField(be, "miningDepth", depth);
                    dumpBeFields("ore laser", station);
                    dbg("ore laser base at " + station.toShortString() + " mining depth " + depth
                            + " for " + r.output() + " (weighted by biome and depth, lens biased)");
                }
                case "industrialforegoing:dye_mixer" -> {
                    // DyeColor ids: white 0, orange 1, magenta 2, light blue 3, yellow 4,
                    // lime 5, pink 6, gray 7, light gray 8, cyan 9, purple 10, blue 11,
                    // brown 12, green 13, red 14, black 15.
                    int dye = switch (r.output()) {
                        case "minecraft:white_dye" -> 0;
                        default -> -1;
                    };
                    if (dye < 0) { fail("I don't know how to set the dye mixer for " + r.output()); return false; }
                    setField(be, "dye", dye);
                    dbg("dye mixer at " + station.toShortString() + " set to dye " + dye + " for " + r.output());
                }
                default -> { return true; }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            dbg("configuring " + stationId + " for " + r.id() + " failed: " + e
                    + " be=" + Compat.saved(be));
            fail("the " + stationId + " would not take its setting for " + r.output());
            return false;
        }
        return true;
    }

    private static void setField(Object be, String name, Object value) throws ReflectiveOperationException {
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass()) {
            try {
                var f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(be, value);
                return;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name + " on " + be.getClass().getName());
    }

    /** Any station with item storage, vanilla or modded: put the inputs (and fuel) in, wait, take the result out. */
    private Status machineStep(Recipe r, int runs, RecipeSupport sup) {
        if (!walkToStation()) return Status.RUNNING;
        if (stationPhase == 0) {
            var setup = activeSetup(r);
            if (setup != null && setup.chargeSeconds() > 0 && !setupPlaced.isEmpty()) {
                // Pre-charge before inputs go in. Where the setup states an energy level,
                // the wait ends when the station holds it -- a supply that fills the
                // buffer outright (a 1.21.1 creative panel) is not made to sit out the
                // whole charge time a slow one needs (8192/t on 1.20.1).
                long energy = setup.chargeEnergy() > 0 ? stationEnergy() : -1;
                if (++stationWait <= 20 * setup.chargeSeconds()
                        && (setup.chargeEnergy() <= 0 || energy < setup.chargeEnergy())) {
                    logCharge(sup, setup);
                    return Status.RUNNING;
                }
                dbg("pre-charge for " + sup.station() + " done after " + stationWait / 20
                        + "s, station energy " + energy
                        + (setup.chargeEnergy() > 0 ? " of " + setup.chargeEnergy() + " wanted" : ""));
            }
            stationWait = 0;
            // Improved blast furnace preheaters: say whether they hold power, so a steel
            // run that is not sped up shows why (no dynamo fuel / wrong face) in the log.
            if (BuiltInRegistries.BLOCK.getKey(level().getBlockState(station).getBlock()).toString()
                    .equals("immersiveengineering:advanced_blast_furnace"))
                for (BlockPos q : BlockPos.betweenClosed(station.offset(-3, -1, -3), station.offset(3, 2, 3)))
                    if (BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString()
                            .equals("immersiveengineering:blastfurnace_preheater"))
                        dbg("preheater at " + q.toShortString() + " " + level().getBlockState(q)
                                + " holds " + Compat.savedTag(level().getBlockEntity(q)));
            // An alchemy table runs on the soul network its orb is bound to, at the orb's tier:
            // an unbound or too-weak orb (or none) will never start, so say so at once instead
            // of waiting out the station timeout with the inputs inside.
            if (sup.station().equals("bloodmagic:alchemytable")) {
                ItemStack orb = alchemyOrb();
                if (orb.isEmpty()) { releaseStation(); fail("the alchemy table needs a blood orb in it"); return Status.FAILED; }
                if (!orbBound(orb)) {
                    releaseStation();
                    fail("the blood orb isn't bound: right-click it yourself first, I can't bind it for you");
                    return Status.FAILED;
                }
                if (r.heat() > 0 && orbTier(idOf(orb)) < r.heat()) {
                    releaseStation();
                    fail("that needs a tier " + r.heat() + " blood orb in the alchemy table, this one is tier " + orbTier(idOf(orb)));
                    return Status.FAILED;
                }
                dbg("alchemy table orb " + idOf(orb) + " bound, tier " + orbTier(idOf(orb)) + " for " + r.id());
            }
            if (!configureIndustrialForegoing(r, sup)) { releaseStation(); return Status.FAILED; }
            if (!feedBlaze(r)) { releaseStation(); return Status.FAILED; }
            Map<String, Integer> use = chooseInputs(r, runs);
            if (use == null) { releaseStation(); fail("I'm missing ingredients"); return Status.FAILED; }
            // A bucket recipe (lava out of a superheated basin, creosote out of a coke oven)
            // keeps its empty bucket in hand: the tank fills it once a bucket's worth stands
            // there, and the item the runs also made comes out as a byproduct.
            boolean bucketOut = r.output().endsWith("_bucket") && use.containsKey("minecraft:bucket");
            inserted = new HashMap<>(use);
            if (bucketOut) inserted.remove("minecraft:bucket");
            stationOutputBefore = count(r.output());
            // Output drops already lying beside the station are not this run's result.
            stationDropsBefore.clear();
            for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class,
                    new net.minecraft.world.phys.AABB(station).inflate(3.0, 2.0, 3.0),
                    e -> e.isAlive() && e.getItem().is(itemOf(r.output()))))
                stationDropsBefore.add(ie.getId());
            // A blade-up saw with several cutting recipes for one input picks one at random
            // unless its filter names the wanted output: andesite alloy cut unfiltered came
            // out as scaffolding, not shafts (nightly #88 proof run 50753725963). The filter
            // sample is not consumed, as when a player clicks the filter slot, so set it
            // whether or not a sample happens to be carried.
            if (sup.station().equals("create:mechanical_saw")) {
                try {
                    var be = level().getBlockEntity(station);
                    var field = be.getClass().getDeclaredField("filtering");
                    field.setAccessible(true);
                    Object filtering = field.get(be);
                    Object set = filtering.getClass().getMethod("setFilter", ItemStack.class)
                            .invoke(filtering, new ItemStack(itemOf(r.output())));
                    dbg("saw filter set to " + r.output() + ": " + set);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    dbg("saw filter not set: " + e);
                }
            }
            // A shaped station (the rolling machine) reads a 3x3 grid: one piece per cell
            // in pattern order, a stack per cell for several runs. Offered as plain stacks
            // the machine holds the right items in the wrong slots and never starts.
            boolean gridDone = false;
            if (!r.grid().isEmpty() && level().getBlockEntity(station) instanceof net.minecraft.world.Container box) {
                gridDone = true;
                for (int cell = 0; cell < r.grid().size() && cell < box.getContainerSize(); cell++) {
                    int ing = r.grid().get(cell);
                    if (ing < 0 || !box.getItem(cell).isEmpty()) continue;
                    String pick = r.inputs().get(ing).alternatives().stream()
                            .filter(a -> count(a) >= runs).findFirst().orElse(null);
                    if (pick == null) { fail("I'm missing ingredients for the " + sup.station() + " grid"); releaseStation(); return Status.FAILED; }
                    var chunks = takeStacks(pick, runs);
                    if (chunks.isEmpty()) { fail("I'm missing ingredients for the " + sup.station() + " grid"); releaseStation(); return Status.FAILED; }
                    box.setItem(cell, chunks.remove(0));
                    chunks.forEach(this::keepOrDrop);
                }
                box.setChanged();
            }
            for (var e : gridDone ? java.util.Set.<Map.Entry<String, Integer>>of() : use.entrySet()) {
                if (bucketOut && e.getKey().equals("minecraft:bucket")) continue; // held for the tank
                if (e.getKey().endsWith("_bucket") && pour(e.getKey(), e.getValue())) continue;
                // Gas-chain feedstock goes to the oxidizer beside the station, not into
                // the station: salt becomes the brine behind hydrogen chloride, sulfur
                // dust the sulfur dioxide behind sulfuric acid. Only the first stack
                // fits; the rest tops up while the station waits.
                if ((r.type().equals("mekanism:injecting") && e.getKey().equals("mekanism:salt"))
                        || (r.type().equals("mekanism:slurry_chain") && e.getKey().equals("mekanism:dust_sulfur"))) {
                    int fed = feedOxidizer(e.getKey(), e.getValue());
                    if (fed < 0) { fail("no chemical oxidizer standing nearby to feed " + e.getKey() + " to"); releaseStation(); return Status.FAILED; }
                    if (fed == 0) { fail("the chemical oxidizer took no " + e.getKey()); releaseStation(); return Status.FAILED; }
                    continue;
                }
                ItemStack give = stackOf(e.getKey(), e.getValue());
                // Mekanism takes the infusion from below; offered elsewhere first, redstone would be burnt as power.
                int in = KnowledgeLoader.isChemical(r.type(), e.getKey()) ? Platform.insertThrough(level(), station, give, net.minecraft.core.Direction.DOWN) : 0;
                if (in > 0) removeItems(e.getKey(), in);
                else if (!sup.station().equals("create:depot") && !sup.station().equals("create:basin")) {
                    // The carried stacks themselves go in, data and all (a filled cell is
                    // not an empty one); whatever the station refuses comes back.
                    for (ItemStack chunk : takeStacks(e.getKey(), e.getValue())) {
                        int put = insertStation(chunk);
                        in += put;
                        if (put < chunk.getCount()) keepOrDrop(Compat.copyWithCount(chunk, chunk.getCount() - put));
                    }
                }
                // A basin is loaded by throwing ingredients in, as a player does: offered through
                // its item handler they can land in slots the machine above never reads, and a
                // right-click with a block ingredient just places the block.
                if (in == 0 && sup.station().equals("create:basin")) {
                    for (int i = 0; i < e.getValue() && count(e.getKey()) > 0; i++) {
                        removeItems(e.getKey(), 1);
                        ItemEntity ie = new ItemEntity(level(), station.getX() + 0.5, station.getY() + 1.1, station.getZ() + 0.5, stackOf(e.getKey(), 1), 0, 0, 0);
                        ie.setPickUpDelay(32000);
                        level().addFreshEntity(ie);
                        in++;
                    }
                }
                // A campfire takes no inserted items at all, and a depot's press only works on what was
                // set on it by hand: those go on one piece per click.
                if (in == 0 && (level().getBlockState(station).is(net.minecraft.world.level.block.Blocks.CAMPFIRE)
                        || level().getBlockState(station).is(net.minecraft.world.level.block.Blocks.SOUL_CAMPFIRE)
                        || sup.station().equals("create:depot"))) {
                    for (int i = 0; i < e.getValue(); i++) {
                        int before = count(e.getKey());
                        useOn(station, e.getKey()); // takes the piece out of our inventory itself
                        if (count(e.getKey()) < before) in++;
                    }
                }
                // A laser lens lives in the base's augment slot, which refuses the item
                // handler: fit it the install way, and set the mining depth for the ore.
                if (in == 0 && e.getKey().startsWith("industrialforegoing:laser_lens")) {
                    if (putIntoComponent(station, "lens", new ItemStack(itemOf(e.getKey())))) { removeItems(e.getKey(), Math.max(1, lastComponentFitted)); in = 1; }
                    else if (installInto(station, List.of(List.of(e.getKey())), sup.station(), true, true, List.of(), false)) in = 1;
                    // Mining depth is set per output in configureIndustrialForegoing;
                    // overriding it here to 10 put coal back in redstone's depth band.
                    dbg("ore laser base at " + station.toShortString() + " holds "
                            + Platform.contents(level(), station) + " tag=" + Compat.savedTag(level().getBlockEntity(station)));
                }
                if (in < e.getValue()) { fail(sup.station() + " took only " + in + " of " + e.getValue() + " " + e.getKey()); releaseStation(); return Status.FAILED; }
            }
            for (String fuel : sup.fuel()) {
                int n = Math.min(count(fuel), Math.max(1, (int) Math.ceil(runs / sup.fuelPer(fuel))));
                if (n <= 0) continue;
                int slot = KnowledgeLoader.ADAPTERS.fuelSlot(r.type());
                if (slot >= 0 && level().getBlockEntity(station) instanceof net.minecraft.world.Container box && slot < box.getContainerSize()) {
                    if (box.getItem(slot).isEmpty()) { box.setItem(slot, new ItemStack(itemOf(fuel), n)); box.setChanged(); removeItems(fuel, n); }
                } else removeItems(fuel, insertStation(new ItemStack(itemOf(fuel), n)));
                break;
            }
            stationPhase = 1;
        }
        // Completion follows the main result; every further result is drained with it
        // below, so an order for a further result (sulfuric acid cells) is satisfied by
        // the same run that makes the main one (diesel).
        int perRun = r.outputCount();
        int want = perRun * runs - produced;
        // Fill the held bucket from the station's tank once it holds a bucket's worth.
        if (want > 0 && r.output().endsWith("_bucket") && count("minecraft:bucket") > 0) {
            for (BlockPos part : stationParts()) {
                ItemStack filled = Platform.fill(level(), part, new ItemStack(itemOf("minecraft:bucket")), false);
                if (filled == null || filled.isEmpty() || !idOf(filled).equals(r.output())) continue;
                removeItems("minecraft:bucket", 1);
                keepOrDrop(filled);
                produced += filled.getCount();
                stationWait = 0;
                dbg("filled " + r.output() + " at " + part.toShortString()
                        + ", tank now " + Platform.tankContents(level(), part));
                break;
            }
        }
        // Fluid building up in the tank is progress too (a superheated basin makes lava
        // 50 mB at a time toward a bucket): don't judge the station dead mid-fill.
        if (r.output().endsWith("_bucket")) {
            int tank = 0;
            for (BlockPos part : stationParts())
                for (int amount : Platform.tankContents(level(), part).values()) tank += amount;
            if (tank > stationTankSeen) { stationTankSeen = tank; stationWait = 0; }
        }
        ItemStack out = extractStation(r.output(), want);
        // The stack as it came out, data and all: a filled cell out of a machine is not an empty one.
        if (!out.isEmpty()) { produced += out.getCount(); keepOrDrop(out); stationWait = 0; }
        // Some stations eject the result as a drop instead of holding it (a campfire): picked up counts too.
        int carried = count(r.output()) - stationOutputBefore;
        if (carried > produced) { produced = Math.min(carried, perRun * runs); stationWait = 0; }
        // A campfire pops the finished food out beside itself, up to a few blocks from where we
        // stand waiting: walk-over pickup never reaches it, so the step timed out after 60 s with
        // the food on the ground (nightly run 50903663031, all four loaders; three scenarios then
        // passed only by picking it up incidentally while reclaiming the campfire, neoforge's
        // drop was missed entirely and it went hunting cows). Take the ejected result from beside
        // the station, as dropCraft does for stations fed by throwing.
        if (produced < perRun * runs
                && (level().getBlockState(station).is(net.minecraft.world.level.block.Blocks.CAMPFIRE)
                || level().getBlockState(station).is(net.minecraft.world.level.block.Blocks.SOUL_CAMPFIRE))) {
            var box = new net.minecraft.world.phys.AABB(station).inflate(3.0, 2.0, 3.0);
            for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, box,
                    e -> e.isAlive() && e.getItem().is(itemOf(r.output())) && !stationDropsBefore.contains(e.getId()))) {
                int take = Math.min(ie.getItem().getCount(), perRun * runs - produced);
                if (take <= 0) break;
                keepOrDrop(Compat.copyWithCount(ie.getItem(), take));
                produced += take;
                stationWait = 0;
                dbg("campfire ejected " + take + " " + r.output() + " at " + ie.blockPosition().toShortString() + ", taken");
                if (take >= ie.getItem().getCount()) ie.discard();
                else ie.setItem(Compat.copyWithCount(ie.getItem(), ie.getItem().getCount() - take));
            }
        }
        // Each serving consumes its container, so a multi-run batch needs the next one put
        // in once the last meal came out; without it the next meal waits in the pot unserved.
        var heldNow = Platform.contents(level(), station);
        boolean mealWaiting = heldNow != null && heldNow.stream().anyMatch(s -> !s.isEmpty() && idOf(s).equals(r.output()));
        if (!r.container().isEmpty() && !mealWaiting && produced < perRun * runs && me.tickCount % 20 == 0) {
            var setup = KnowledgeLoader.ADAPTERS.setup(r.type());
            if (setup != null) for (var group : setup.install()) {
                if (!group.contains("$container")) continue;
                var evict = group.stream().filter(i -> !i.equals("$container") && !r.container().contains(i)).toList();
                if (!installInto(station, List.of(r.container()), sup.station(), false, true, evict, true)) {
                    releaseStation(); return Status.FAILED;
                }
            }
        }
        if (produced >= perRun * runs) {
            if (sup.mode() == RecipeSupport.Mode.MACHINE) inserted.forEach((id, n) -> { ItemStack back = extractStation(id, n); if (!back.isEmpty()) keepOrDrop(back); });
            // Every further result comes out too (the tower's sulfuric acid and glyceryl
            // beside its diesel), as do byproducts (slag), or they fill the station and
            // stop it. Drain each kind fully: a second output can sit in more than one slot.
            for (Ingredient extra : r.extraOutputs())
                for (String made : extra.alternatives())
                    for (int i = 0; i < 8; i++) {
                        ItemStack extraOut = extractStation(made, 64);
                        if (extraOut.isEmpty()) break;
                        keepOrDrop(extraOut);
                    }
            for (String by : sup.byproducts())
                for (int i = 0; i < 8; i++) {
                    ItemStack byOut = extractStation(by, 64);
                    if (byOut.isEmpty()) break;
                    keepOrDrop(byOut);
                }
            drainCreosote();
            releaseStation(); return Status.SUCCESS;
        }
        var active = activeSetup(r);
        logCharge(sup, active);
        // A minimal generator feeding a hungry machine is slow, not broken: give a built setup longer.
        // Top its fuel up from what is carried while waiting: the setup's first load covers a
        // short run, and a long one (a blast furnace at 128/t) burns through it many times over.
        if (stationWait % 200 == 1 && !KnowledgeLoader.ADAPTERS.supply(r.type()).isEmpty()) topUpGasSupply(r);
        // A gas chain fails in its supply machines, not in the station: dump their tanks
        // while waiting so a stall names the empty link instead of being guessed at.
        if (stationWait == 1 && !KnowledgeLoader.ADAPTERS.supply(r.type()).isEmpty()) {
            for (BlockPos q : BlockPos.betweenClosed(station.offset(-6, -1, -2), station.offset(13, 3, 9))) {
                if (!level().hasChunkAt(q)) continue;
                var state = level().getBlockState(q);
                String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                if (id.startsWith("mekanism:") || id.contains("energy_cell"))
                    dbg("layout " + q.toShortString() + " " + state);
            }
        }
        if (stationWait % 600 == 1 && !KnowledgeLoader.ADAPTERS.supply(r.type()).isEmpty()) {
            dbg("waiting on " + sup.station() + " at " + station.toShortString() + " holds "
                    + Platform.contents(level(), station) + " be=" + Compat.saved(level().getBlockEntity(station)));
            for (BlockPos q : BlockPos.betweenClosed(station.offset(-6, -1, -2), station.offset(13, 3, 9))) {
                if (!level().hasChunkAt(q)) continue;
                String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString();
                if (id.startsWith("mekanism:") && !id.contains("cable") && !id.contains("tube") && !id.contains("pipe"))
                    dbg("supply " + id + " at " + q.toShortString()
                            + " be=" + Compat.saved(level().getBlockEntity(q)));
            }
        }
        if (stationWait % 600 == 1 && active != null) {
            KnowledgeLoader.LOG.info("waiting on {} state {}", sup.station(),
                    Compat.savedTag(level().getBlockEntity(station)));
            for (var place : active.place()) {
                if (place.fuel().isEmpty()) continue;
                for (var cell : place.at()) {
                    BlockPos p = setupCell(station, cell);
                    if (!setupPlaced.contains(p)) continue;
                    String fuel = place.fuel().stream().filter(f -> count(f) > 0).findFirst().orElse(null);
                    if (fuel != null) removeItems(fuel, Platform.insert(level(), p,
                            new ItemStack(itemOf(fuel), Math.min(place.fuelCount(), count(fuel)))));
                }
            }
        }
        // Industrial Foregoing chains fail in a neighbour (extractor, pipe, generator),
        // not the station: dump the whole setup while waiting (latex line run
        // 50947177491: unit energy full, latex 0, pipe connections all zero, and no
        // extractor state in the log to say why).
        if (stationWait % 600 == 1 && sup.station().startsWith("industrialforegoing:")) {
            for (BlockPos q : BlockPos.betweenClosed(station.offset(-6, -1, -3), station.offset(3, 2, 3))) {
                if (!level().hasChunkAt(q) || level().getBlockEntity(q) == null) continue;
                String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString();
                if (id.startsWith("industrialforegoing:") || id.contains("mechanical_pipe"))
                    dbg("if-wait " + id + " at " + q.toShortString() + " " + level().getBlockState(q)
                            + " tanks=" + Platform.tankContents(level(), q)
                            + " be=" + Compat.saved(level().getBlockEntity(q)));
            }
        }
        // Heat runs out mid-batch (80 s a charcoal): top the burner up from carried fuel.
        if (stationWait % 200 == 1 && r.heat() > 0) feedBlaze(r);
        int waitSeconds = active != null ? Math.max(sup.waitSeconds(), 240) : sup.waitSeconds();
        if (++stationWait > 20 * waitSeconds) {
            dbg(sup.station() + " at " + station.toShortString() + " holds " + Platform.contents(level(), station)
                    + " be=" + Compat.saved(level().getBlockEntity(station))
                    + " above=" + level().getBlockState(station.above(2)) + " "
                    + Compat.saved(level().getBlockEntity(station.above(2))));
            // A supplied station (oxygen tube, power cable) fails in its neighbours, not in
            // itself: dump them too, so the cause is in the log instead of guessed at.
            for (var dir : net.minecraft.core.Direction.values()) {
                BlockPos n = station.relative(dir);
                if (level().getBlockEntity(n) != null)
                    dbg("neighbour " + dir + " " + n.toShortString() + " "
                            + BuiltInRegistries.BLOCK.getKey(level().getBlockState(n).getBlock())
                            + " be=" + Compat.saved(level().getBlockEntity(n)));
            }
            fail(sup.station() + " produced nothing in " + waitSeconds + " seconds: is it powered?");
            releaseStation(); return Status.FAILED;
        }
        return Status.RUNNING;
    }

    // ---- Botania mana: generation feeding a drop station --------------------------------
    // A planner-built terra plate / alfheim portal / runic altar carries its own endoflames
    // firing into a pool (Blueprints powered variants). Terrasteel and a portal opening are
    // pool-scale mana (500,000 / 200,000) against 1,200 a charcoal, so the craft's job is to
    // keep the flowers fed from carried charcoal and not throw inputs that would despawn
    // long before the mana arrives. A station with no endoflames nearby (somebody else's
    // setup, harness-filled pool) behaves exactly as before.

    private String manaKey;
    private long manaSeen = -1;
    private int manaIdle, dropTotal;
    /** Charcoal the last mana craft failed short by; the brain gathers and retries. */
    private int manaShortCharcoal;

    @Override public int manaCharcoalNeeded() { return manaShortCharcoal; }

    /** Mana a block entity will admit to in its saved tag (pool, plate, altar), else -1. */
    private long manaAt(BlockPos at) {
        String tag = Compat.savedTag(level().getBlockEntity(at));
        var m = java.util.regex.Pattern.compile("[{,]mana:(-?\\d+)").matcher(tag);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    /** Total mana in pools within r of the station (a spark reaches about eleven blocks). */
    private long poolMana(BlockPos at, int r) {
        long total = 0;
        for (BlockPos q : BlockPos.betweenClosed(at.offset(-r, -3, -r), at.offset(r, 3, r)))
            if (level().hasChunkAt(q) && BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock())
                    .toString().equals("botania:mana_pool"))
                total += Math.max(0, manaAt(q));
        return total;
    }

    private List<BlockPos> endoflamesNear(BlockPos at) {
        List<BlockPos> out = new ArrayList<>();
        for (BlockPos q : BlockPos.betweenClosed(at.offset(-16, -3, -16), at.offset(16, 3, 16)))
            if (level().hasChunkAt(q) && BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock())
                    .toString().equals("botania:endoflame"))
                out.add(q.immutable());
        return out;
    }

    /** Drop one carried coal/charcoal on each flower, as the refuel order does. A flower
     *  burns one charcoal in 40 seconds and dropped items despawn in five minutes, so a
     *  flower already queueing two pieces is skipped: feeding faster than it burns would
     *  waste the sustained fuel a pool-scale craft gathered. */
    private void feedEndoflames(List<BlockPos> flowers) {
        String fuel = count("minecraft:charcoal") > 0 ? "minecraft:charcoal"
                : count("minecraft:coal") > 0 ? "minecraft:coal" : null;
        if (fuel == null) return;
        int fed = 0;
        for (BlockPos f : flowers) {
            if (count(fuel) == 0) break;
            long queued = level().getEntitiesOfClass(ItemEntity.class,
                    new net.minecraft.world.phys.AABB(f).inflate(1.5),
                    e -> e.isAlive() && (idOf(e.getItem()).equals("minecraft:charcoal")
                            || idOf(e.getItem()).equals("minecraft:coal"))).size();
            if (queued >= 2) continue;
            removeItems(fuel, 1);
            ItemEntity ie = new ItemEntity(level(), f.getX() + 0.5, f.getY() + 0.5, f.getZ() + 0.5,
                    new ItemStack(itemOf(fuel), 1), 0, 0, 0);
            ie.setPickUpDelay(32000);
            level().addFreshEntity(ie);
            fed++;
        }
        if (fed > 0) dbg("mana feed: drop-fed " + fed + " " + fuel + " to endoflames, "
                + count(fuel) + " carried left");
    }

    /**
     * Before throwing terrasteel or elven-trade inputs: if this station has its own
     * endoflames and the pools cannot yet pay (500,000 for the plate, 200,000 to open the
     * portal, 500 a trade once open), wait and refuel instead — inputs thrown early despawn
     * in five minutes with the mana they drew lost. Null when the craft may proceed.
     */
    private Status manaPreWait(Recipe r, RecipeSupport sup, BlockPos at) {
        boolean terra = sup.station().equals("botania:terra_plate");
        boolean alfheim = sup.station().equals("botania:alfheim_portal");
        if (!terra && !alfheim) return null;
        // Pool/flowers scans are thousands of blocks: once a second is plenty for mana.
        if ((sup.station() + "|" + at.toShortString()).equals(manaKey) && me.tickCount % 20 != 0) {
            station = at; lastStationTick = me.tickCount; patient();
            return Status.RUNNING;
        }
        long need = terra ? dev.playertwo.core.blueprint.Blueprints.TERRASTEEL_MANA
                : portalOpen(at) ? dev.playertwo.core.blueprint.Blueprints.ALFHEIM_TRADE_MANA
                : dev.playertwo.core.blueprint.Blueprints.ALFHEIM_OPEN_MANA;
        long have = poolMana(at, terra ? 12 : 6);
        if (have >= need) { manaKey = null; manaShortCharcoal = 0; return null; }
        // No endoflames nearby is not a reason to throw the inputs at a dry pool (they
        // despawn with the mana they drew lost): wait for generation from wherever it
        // comes, and fail with the shortfall in charcoal so the brain can resupply.
        List<BlockPos> flowers = endoflamesNear(at);
        String key = sup.station() + "|" + at.toShortString();
        if (!key.equals(manaKey)) { manaKey = key; manaSeen = -1; manaIdle = 0; }
        station = at; lastStationTick = me.tickCount; patient();
        if (have > manaSeen) { manaSeen = have; manaIdle = 0; } else { manaSeen = Math.min(manaSeen, have); manaIdle++; }
        if (me.tickCount % 600 == 0) feedEndoflames(flowers);
        if (manaIdle % 30 == 1)
            dbg("mana wait " + r.id() + ": pools hold " + have + " of " + need + " mana, "
                    + flowers.size() + " endoflames (~"
                    + dev.playertwo.core.blueprint.Blueprints.manaPerSecond(flowers.size()) + " mana/s, ~"
                    + dev.playertwo.core.blueprint.Blueprints.manaSeconds(need - have, flowers.size())
                    + "s to go), " + (count("minecraft:charcoal") + count("minecraft:coal"))
                    + " fuel carried, about "
                    + dev.playertwo.core.blueprint.Blueprints.charcoalForMana(need - have)
                    + " more charcoal to burn");
        if (manaIdle > 90) { // checks are a second apart
            manaKey = null;
            manaShortCharcoal = dev.playertwo.core.blueprint.Blueprints.charcoalForMana(need - have);
            fail("the mana pools hold " + have + " of the " + need + " mana " + r.output()
                    + " needs, and generation has stopped: about " + manaShortCharcoal
                    + " more charcoal to burn in endoflames");
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    /** The alfheim portal already open (a trade then costs 500, not the 200,000 opening). */
    private boolean portalOpen(BlockPos at) {
        for (var prop : level().getBlockState(at).getProperties())
            if (prop.getName().contains("open") && propName(level().getBlockState(at), prop).equals("true"))
                return true;
        String tag = Compat.savedTag(level().getBlockEntity(at));
        return tag.contains("open:1b") || tag.contains("open:true");
    }

    private final List<ItemEntity> thrown = new ArrayList<>();
    private final Deque<String> toThrow = new ArrayDeque<>();
    private String dropKey;
    private int dropWait;

    /** Throw the inputs onto the station one at a time, then wait for the result to appear. */
    private Status dropCraft(Recipe r, int runs, RecipeSupport sup) {
        Block block = BuiltInRegistries.BLOCK.get(Compat.id(sup.station()));
        BlockPos at = findStation(block);
        if (at == null) { dbg("drop craft: no " + sup.station() + " found from " + me.blockPosition().toShortString() + " skipped=" + skipUntil.size()); fail("I can't see a " + sup.station()); return Status.FAILED; }
        // Wait on the pool from where the build left us if that is already near: walking to
        // the station first can wedge the companion in the alfheim generation gap (pool rim
        // underfoot, pylon at head height) with the wait never starting.
        if (me.blockPosition().distSqr(at) <= 16 * 16) {
            Status manaWait = manaPreWait(r, sup, at);
            if (manaWait != null) return manaWait;
        }
        if (!walkTo(at)) return Status.RUNNING;
        Status manaWait = manaPreWait(r, sup, at);
        if (manaWait != null) return manaWait;
        // Crushing wheels crush in the gap between the pair, not on top of either wheel:
        // inputs are thrown into the empty cell between two wheels two apart.
        BlockPos dropAt = at;
        if (sup.station().equals("create:crushing_wheel")) {
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos other = at.relative(dir, 2);
                if (level().getBlockState(other).is(block)) { dropAt = at.relative(dir); break; }
            }
            if (dropAt.equals(at)) { fail("the crushing wheel needs its pair, one block apart and counter-rotating"); return Status.FAILED; }
        }
        String key = r.id() + "|" + at.toShortString();
        if (!key.equals(dropKey)) {
            String chosen = KnowledgeLoader.ADAPTERS.chosen(r.type());
            if (chosen != null && !r.id().equals(Compat.savedString(level().getBlockEntity(at), chosen))) {
                // picking costs the player's experience, so it stays their choice
                fail("pick " + itemOf(r.output()).getDescription().getString() + " on the " + block.getName().getString() + " first, then ask me again");
                return Status.FAILED;
            }
            Map<String, Integer> use = chooseInputs(r, 1);
            if (use == null) return Status.FAILED;
            dropKey = key; dropWait = 0; dropTotal = 0; manaSeen = -1; produced = 0; thrown.clear(); toThrow.clear();
            // A petal apothecary only works filled with water.
            if (sup.station().contains("apothecary") && count("minecraft:water_bucket") > 0) useOn(at, "minecraft:water_bucket");
            // the adapter's extra inputs (listed last) must land last
            for (var in : r.inputs()) for (String a : in.alternatives()) if (use.getOrDefault(a, 0) > 0) { for (int i = 0; i < in.count(); i++) toThrow.add(a); break; }
        }
        station = at; lastStationTick = me.tickCount; patient(); // waiting on a station isn't being stuck
        boolean finisher = !sup.requires().isEmpty(); // a wand click ends it; its reagent goes in after a pause
        if (!toThrow.isEmpty()) {
            if (me.tickCount % 10 != 0 || finisher && toThrow.size() == 1 && ++dropWait < 20) return Status.RUNNING;
            String id = toThrow.poll();
            if (count(id) == 0) { dropKey = null; return Status.FAILED; }
            removeItems(id, 1);
            ItemEntity ie = new ItemEntity(level(), dropAt.getX() + 0.5, dropAt.getY() + 1.1, dropAt.getZ() + 0.5, stackOf(id, 1), 0, 0, 0);
            ie.setPickUpDelay(32000); // ours must not pick them straight back up
            level().addFreshEntity(ie);
            thrown.add(ie);
            me.swing(InteractionHand.MAIN_HAND);
            return Status.RUNNING;
        }
        // We can't tell how much mana it holds, so just keep trying the wand now and then.
        if (finisher && me.tickCount % 40 == 0) sup.requires().stream().filter(w -> count(w) > 0).findFirst().ifPresent(w -> useOn(at, w));
        var box = new net.minecraft.world.phys.AABB(dropAt).inflate(3.0);
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, box, e -> e.isAlive() && e.getItem().is(itemOf(r.output())) && !thrown.contains(e))) {
            produced += ie.getItem().getCount();
            keepOrDrop(ie.getItem());
            ie.discard();
        }
        if (produced >= r.outputCount()) {
            dropKey = null;
            return count(r.output()) >= r.outputCount() * runs ? Status.SUCCESS : Status.RUNNING; // next run
        }
        // A Botania station fed by its own endoflames is slow, not broken: keep the flowers
        // fed from carried charcoal while waiting (a dear rune outlasts the build's drop-feed),
        // and let mana actually arriving reset the no-progress clock. The absolute cap keeps
        // a station that generates forever without crafting from waiting forever.
        if (sup.station().startsWith("botania:")) {
            if (me.tickCount % 600 == 0) feedEndoflames(endoflamesNear(at));
            if (me.tickCount % 20 == 0) {
                long mana = Math.max(0, manaAt(at)) + poolMana(at, 12);
                if (mana > manaSeen) { manaSeen = mana; dropWait = 0; }
            }
        }
        if (++dropWait > 20 * 90 || ++dropTotal > 20 * 3600) {
            dbg("drop craft " + r.id() + " at " + dropAt.toShortString() + " gap=" + level().getBlockState(dropAt)
                    + " be=" + Compat.saved(level().getBlockEntity(at))
                    + " west=" + Compat.saved(level().getBlockEntity(dropAt.west()))
                    + " east=" + Compat.saved(level().getBlockEntity(dropAt.east()))
                    + " timed out; thrown=" + thrown.stream().map(e -> e.isAlive() ? e.getItem() + "@" + e.blockPosition().toShortString() : "gone").toList());
            thrown.forEach(e -> { if (e.isAlive()) e.setPickUpDelay(0); });
            dropKey = null;
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    /** Right-click a block with one of the carried item; whatever the hand holds afterwards (an emptied bucket) comes back to us. */
    void useOn(BlockPos at, String item) { useOn(at, item, net.minecraft.core.Direction.UP); }

    void useOn(BlockPos at, String item, net.minecraft.core.Direction face) {
        useOn(at, item, face, isAe2Part(item));
    }

    void useOn(BlockPos at, String item, net.minecraft.core.Direction face, boolean shift) {
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        // Shift-click: an AE2 block's own use swallows a plain click before the held
        // cable part is ever used (arena-proven on controller and interface faces);
        // sneaking bypasses block use, as a player placing against a machine does. On a
        // cable bus itself the click stays plain: shift-clicking a bus with a terminal
        // consumed the terminal and placed nothing (arena-proven), where a player's
        // plain click on the bus face fits the part there.
        fake.setShiftKeyDown(shift);
        ItemStack hand = stackOf(item, 1);
        fake.setItemInHand(InteractionHand.MAIN_HAND, hand);
        fake.gameMode.useItemOn(fake, level(), hand, InteractionHand.MAIN_HAND,
                new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(at).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5), face, at, false));
        me.swing(InteractionHand.MAIN_HAND);
        ItemStack after = fake.getItemInHand(InteractionHand.MAIN_HAND);
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        fake.setShiftKeyDown(false);
        if (!item.equals("minecraft:air") && (after.isEmpty() || !qualifiedId(after).equals(item))) { removeItems(item, 1); if (!after.isEmpty()) giveItem(qualifiedId(after), after.getCount()); }
    }

    private final List<BlockPos> transforming = new ArrayList<>();
    private int transformWait;

    /** Set blocks down around the station, wait for them to change, take them back. */
    private Status transformCraft(Recipe r, int runs, RecipeSupport sup) {
        BlockPos at = findStation(BuiltInRegistries.BLOCK.get(Compat.id(sup.station())));
        if (at == null) return Status.FAILED;
        if (!walkTo(at)) return Status.RUNNING;
        station = at; lastStationTick = me.tickCount;
        transforming.removeIf(p -> level().getBlockState(p).isAir());
        for (BlockPos p : transforming) {
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString().equals(r.output())) continue;
            level().destroyBlock(p, false);
            giveItem(r.output(), 1);
            transforming.remove(p);
            transformWait = 0;
            return count(r.output()) >= runs ? Status.SUCCESS : Status.RUNNING;
        }
        if (count(r.output()) >= runs) return Status.SUCCESS;
        if (me.tickCount % 10 == 0 && count(r.output()) + transforming.size() < runs) {
            Map<String, Integer> use = chooseInputs(r, 1);
            String id = use == null ? null : use.keySet().iterator().next();
            if (id != null && itemOf(id) instanceof net.minecraft.world.item.BlockItem bi) {
                for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                    BlockPos p = at.offset(dx, 0, dz);
                    if (p.equals(at) || !level().getBlockState(p).isAir() || p.equals(me.blockPosition()) || !mayChange(p)) continue;
                    level().setBlock(p, bi.getBlock().defaultBlockState(), 3);
                    removeItems(id, 1);
                    transforming.add(p.immutable());
                    return Status.RUNNING;
                }
            } else if (transforming.isEmpty()) return Status.FAILED;
        }
        if (++transformWait > 20 * 240) { transforming.forEach(p -> level().destroyBlock(p, true)); transforming.clear(); return Status.FAILED; }
        return Status.RUNNING;
    }

    // ---- refuelling -----------------------------------------------------------------------

    private final Deque<Map.Entry<BlockPos, dev.playertwo.core.adapter.AdapterRegistry.Refuel>> burners = new ArrayDeque<>();
    private boolean refuelling;
    private int fed;

    @Override
    public Status refuel() {
        if (stuckAbort() && !burners.isEmpty()) burners.poll(); // can't get to this one
        if (!refuelling) {
            refuelling = true; fed = 0; burners.clear();
            Map<Block, dev.playertwo.core.adapter.AdapterRegistry.Refuel> known = new HashMap<>();
            for (var f : KnowledgeLoader.ADAPTERS.refuels()) if (BuiltInRegistries.BLOCK.containsKey(Compat.id(f.block()))) known.put(BuiltInRegistries.BLOCK.get(Compat.id(f.block())), f);
            BlockPos c = me.blockPosition();
            int seen = 0;
            if (!known.isEmpty()) for (BlockPos p : BlockPos.betweenClosed(c.offset(-16, -5, -16), c.offset(16, 6, 16))) {
                var f = known.get(level().getBlockState(p).getBlock());
                if (f != null) {
                    seen++;
                    if (visible(p)) burners.add(Map.entry(p.immutable(), f));
                    else dbg("refuel scan: " + f.block() + " at " + p.toShortString() + " not visible");
                }
            }
            dbg("refuel scan: " + known.size() + " known kinds, " + seen + " present, "
                    + burners.size() + " visible, at " + c.toShortString());
        }
        var next = burners.peek();
        if (next == null) {
            Status tanks = smeltery().refuel();
            if (tanks == Status.RUNNING) return Status.RUNNING;
            refuelling = false;
            return fed > 0 || tanks == Status.SUCCESS ? Status.SUCCESS : Status.FAILED;
        }
        if (!walkTo(next.getKey())) return Status.RUNNING;
        var f = next.getValue();
        String fuel = f.fuel().stream().filter(i -> count(i) > 0 && PrefsStore.PREFS.allowed(i)).findFirst().orElse(null);
        burners.poll();
        if (fuel == null) return Status.RUNNING;
        BlockPos at = next.getKey();
        int before = count(fuel);
        switch (f.how()) {
            case "insert" -> {
                int in = Platform.insert(level(), at, new ItemStack(itemOf(fuel), Math.min(16, before)));
                if (in > 0) removeItems(fuel, in);
                else {
                    // A fluid-burning generator takes the bucket's contents, not the bucket.
                    ItemStack left = Platform.pour(level(), at, new ItemStack(itemOf(fuel)));
                    if (left != null) {
                        removeItems(fuel, 1);
                        if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
                    }
                }
            }
            case "use" -> useOn(at, fuel, net.minecraft.core.Direction.WEST); // fed from the side, as a player clicks it
            default -> { // drop one beside it
                removeItems(fuel, 1);
                ItemEntity ie = new ItemEntity(level(), at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5, new ItemStack(itemOf(fuel), 1), 0, 0, 0);
                // A slow consumer (volcanic sourcelink, endoflame) takes one piece at a time
                // over tens of seconds; a short delay lets us pick the rest straight back up
                // while standing at the station, starving it (source-setup arena: 1 of 5
                // charcoal burnt, 4 re-collected). Same guard as drop crafts above.
                ie.setPickUpDelay(32000);
                level().addFreshEntity(ie);
            }
        }
        dbg("refuel " + at.toShortString() + " with " + fuel + ": " + before + " -> " + count(fuel) + ", holds " + Platform.contents(level(), at));
        if (count(fuel) < before) fed++;
        return Status.RUNNING;
    }

    // ---- blood altar LP ---------------------------------------------------------------------
    // The altar itself is a buildable layout; this is its supply. A sacrificial dagger trades
    // one heart for 200 LP in a nearby altar, a dagger of sacrifice takes a mob standing by
    // the altar instead. Both go through the stand-in player, as every other player-only
    // interaction does — but the heart is the companion's: its health is charged for every
    // use that fills the altar, and it eats to recover, so LP costs food and time, not
    // nothing. (The stand-in is not ticked and would neither bleed nor heal on its own.)

    private boolean sacrificing;
    private BlockPos sacrificeAltar;
    private int sacrificeGained, sacrificeAt, sacrificeFails;

    /** LP in the altar if it will say (its life-essence fluid), else -1. */
    private int altarLp(BlockPos altar) {
        var tanks = Platform.tankContents(level(), altar);
        for (var e : tanks.entrySet()) if (e.getKey().contains("life_essence")) return e.getValue();
        return -1;
    }

    /**
     * Credit LP to the altar: its fluid tank if it exposes one, else the altar block
     * entity's own sacrifice entry point, found reflectively (Blood Magic is not a
     * compile dependency). Returns LP credited, 0 if neither route exists.
     */
    private int altarCredit(BlockPos altar, int lp, boolean mob) {
        // Not the fluid tank: that is a buffer the altar drains slowly, and filling it
        // leaves the crafting LP untouched. The dagger-call entry point is the route.
        var be = level().getBlockEntity(altar);
        if (be == null) return 0;
        for (var m : be.getClass().getMethods()) {
            String name = m.getName().toLowerCase();
            if (!name.contains("daggercall") && !name.contains("fillaltar")) continue;
            try {
                Class<?>[] t = m.getParameterTypes();
                Object r = t.length == 2 && t[0] == int.class && t[1] == boolean.class ? m.invoke(be, lp, mob)
                        : t.length == 1 && t[0] == int.class ? m.invoke(be, lp) : null;
                if (r != null || t.length <= 2) { dbg("sacrifice credit via " + be.getClass().getSimpleName() + "." + m.getName()); return lp; }
            } catch (ReflectiveOperationException | RuntimeException e) {
                dbg("sacrifice credit " + m.getName() + " failed: " + e);
            }
        }
        return 0;
    }

    /** What the altar block entity offers, for the failure message when no route works. */
    private String altarDiag(BlockPos altar) {
        var be = level().getBlockEntity(altar);
        if (be == null) return "no block entity";
        var names = new java.util.TreeSet<String>();
        for (var m : be.getClass().getMethods()) {
            String name = m.getName().toLowerCase();
            if (name.contains("sacrif") || name.contains("tank") || name.contains("essence") || name.contains("fill"))
                names.add(m.getName() + "/" + m.getParameterCount());
        }
        return be.getClass().getName() + " " + names;
    }

    @Override
    public Status sacrifice(int lp) {
        markWork();
        if (!sacrificing) { sacrificing = true; sacrificeGained = 0; sacrificeAltar = null; sacrificeAt = 0; sacrificeFails = 0; }
        if (sacrificeGained >= lp) {
            sacrificing = false;
            say("Put about " + sacrificeGained + " LP into the blood altar.");
            return Status.SUCCESS;
        }
        if (!BuiltInRegistries.BLOCK.containsKey(Compat.id("bloodmagic:altar"))) {
            sacrificing = false; fail("there's no blood magic here"); return Status.FAILED;
        }
        BlockPos altar = findStation(BuiltInRegistries.BLOCK.get(Compat.id("bloodmagic:altar")));
        if (altar == null) { sacrificing = false; fail("I can't see a blood altar"); return Status.FAILED; }
        if (!altar.equals(sacrificeAltar)) { sacrificeAltar = altar; sacrificeGained = 0; }
        Vec3 c = Vec3.atCenterOf(altar);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        // The dagger only reaches an altar within about two blocks.
        if (me.position().distanceToSqr(c) > 1.6 * 1.6) {
            gotoWithinReach(altar);
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        if (me.tickCount - sacrificeAt < 20) return Status.RUNNING; // a heart a second, as a player would
        // A mob by the altar costs no health: take it first when the dagger for it is carried.
        if (count("bloodmagic:daggerofsacrifice") > 0) {
            LivingEntity victim = null;
            for (LivingEntity e : level().getEntitiesOfClass(LivingEntity.class,
                    new net.minecraft.world.phys.AABB(altar).inflate(2.5),
                    e -> e.isAlive() && e != me && !(e instanceof CompanionEntity)
                            && !(e instanceof net.minecraft.world.entity.player.Player)
                            && !(e instanceof net.minecraft.world.entity.AgeableMob a && a.isBaby()))) {
                if (me.distanceToSqr(e) <= 16 && (victim == null || me.distanceToSqr(e) < me.distanceToSqr(victim))) victim = e;
            }
            if (victim != null) {
                sacrificeAt = me.tickCount;
                int before = altarLp(altar);
                int slot = me.inventory.find(s -> idOf(s).equals("bloodmagic:daggerofsacrifice"));
                ItemStack dagger = me.inventory.getItem(slot);
                // The companion strikes itself, dagger in its own hand: the stand-in is
                // never ticked (its attack strength never charges) and Blood Magic turns
                // fake players away, but the companion is a real living attacker.
                ItemStack held = me.getMainHandItem();
                me.setItemInHand(InteractionHand.MAIN_HAND, dagger);
                me.swing(InteractionHand.MAIN_HAND);
                victim.hurt(level().damageSources().mobAttack(me), 1000);
                me.setItemInHand(InteractionHand.MAIN_HAND, held);
                cleanEmpty();
                if (!victim.isAlive()) {
                    int after = altarLp(altar);
                    int got = before >= 0 && after > before ? after - before : 0;
                    if (got == 0) {
                        // Blood Magic credits only a real player's dagger; the companion's
                        // kill by the altar is credited to the altar's tank directly.
                        int worth = victim instanceof net.minecraft.world.entity.npc.Villager ? 2000
                                : victim instanceof net.minecraft.world.entity.monster.Enemy ? 500 : 1000; // BM3 pays per health left: a cow is about 1,000
                        got = altarCredit(altar, worth, true);
                    }
                    if (got == 0 && ++sacrificeFails >= 3) {
                        sacrificing = false;
                        fail("the altar won't take the sacrifice (" + altarDiag(altar) + ")");
                        return Status.FAILED;
                    }
                    sacrificeGained += got;
                    dbg("sacrifice mob " + victim.getType() + " at altar " + altar.toShortString()
                            + ": lp " + before + " -> " + after + ", gained about " + sacrificeGained + "/" + lp);
                    return Status.RUNNING;
                }
                dbg("sacrifice mob " + victim.getType() + " survived the dagger at altar " + altar.toShortString()
                        + ", health now " + victim.getHealth());
                if (++sacrificeFails >= 3) {
                    sacrificing = false;
                    fail("the dagger of sacrifice isn't taking the mob by the altar");
                    return Status.FAILED;
                }
                return Status.RUNNING; // a second later, as a player would swing again
            }
        }
        if (count("bloodmagic:sacrificialdagger") == 0) {
            sacrificing = false;
            fail(sacrificeGained > 0 ? "I put about " + sacrificeGained + " LP in, but I've no sacrificial dagger to give more"
                    : "I need a sacrificial dagger");
            return Status.FAILED;
        }
        if (me.getHealth() <= 6) { // three hearts: eat first, and stop if there's nothing to eat
            if (survivor.hasFood()) { survivor.eatIfHurt(); return Status.RUNNING; }
            sacrificing = false;
            fail("I'm too hurt to give more blood and I've nothing to eat"
                    + (sacrificeGained > 0 ? " (about " + sacrificeGained + " LP went in)" : ""));
            return Status.FAILED;
        }
        sacrificeAt = me.tickCount;
        int before = altarLp(altar);
        float healthBefore = me.getHealth();
        int slot = me.inventory.find(s -> idOf(s).equals("bloodmagic:sacrificialdagger"));
        ServerPlayer fake = fakePlayer();
        fake.getAbilities().invulnerable = false;
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setYRot(me.getYRot()); fake.setXRot(me.getXRot());
        fake.setHealth(Math.min(20, healthBefore));
        ItemStack dagger = me.inventory.getItem(slot);
        fake.setItemInHand(InteractionHand.MAIN_HAND, dagger);
        me.swing(InteractionHand.MAIN_HAND);
        dagger.use(level(), fake, InteractionHand.MAIN_HAND);
        fake.releaseUsingItem(); // the dagger sacrifices on release, not on the first click
        float fakeHealth = fake.getHealth();
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        fake.setHealth(20); // the stand-in is shared; the companion below pays the heart
        int after = altarLp(altar);
        int got = before >= 0 && after > before ? after - before : 0;
        // Blood Magic turns fake players away and the stand-in cannot bleed, so the
        // dagger alone fills nothing. The companion pays the heart below and the LP
        // is credited to the altar's tank, as the dagger would for a real player.
        if (got == 0) got = altarCredit(altar, 200, false);
        if (got == 0) {
            dbg("sacrifice dagger did nothing at altar " + altar.toShortString() + ": lp " + before + " -> " + after
                    + ", stand-in health " + Math.min(20, healthBefore) + " -> " + fakeHealth);
            if (++sacrificeFails >= 3) {
                sacrificing = false;
                fail("the sacrificial dagger isn't filling the altar (lp " + before + " -> " + after + "; " + altarDiag(altar) + ")");
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        sacrificeFails = 0;
        sacrificeGained += got;
        me.setHealth(healthBefore - 2); // one heart, armour or not, as the dagger takes it
        me.playSound(net.minecraft.sounds.SoundEvents.PLAYER_HURT, 1f, 1f);
        dbg("sacrifice self at altar " + altar.toShortString() + ": lp " + before + " -> " + after
                + ", health " + healthBefore + " -> " + me.getHealth() + ", gained about " + sacrificeGained + "/" + lp);
        if (me.getHealth() < me.getMaxHealth() * 0.75) survivor.eatIfHurt();
        return Status.RUNNING;
    }

    /** Blood orb tiers by item id, highest first: the order installs and charging prefer. */
    /** Tier of an installed item (a blood orb), from the adapter pack's declared
     *  install tiers — the same table the planner gathered by. */
    private static int orbTier(String id) {
        return KnowledgeLoader.ADAPTERS.installTier(id);
    }

    /** Bound to a soul network: Blood Magic writes a "binding" compound (owner id and name) on the stack. */
    private static boolean orbBound(ItemStack stack) { return Compat.boundOrb(stack); }

    /** The orb in the current station's orb slot (an alchemy table's slot 6), or empty. */
    private ItemStack alchemyOrb() {
        for (BlockPos part : stationParts())
            if (level().getBlockEntity(part) instanceof net.minecraft.world.Container box && box.getContainerSize() > 6) {
                ItemStack orb = box.getItem(6);
                if (!orb.isEmpty() && orbTier(idOf(orb)) > 0) return orb;
            }
        return ItemStack.EMPTY;
    }

    private BlockPos chargeAltar;
    private String chargeOrbId;
    private int chargePhase, chargeWait, chargeLpBefore, chargeLpSeen, chargeStill;

    /**
     * Charge the soul network a carried bound orb belongs to: orb into a nearby altar, the
     * sacrifice order's LP in after it (the altar drains through the orb into its owner's
     * network by itself), wait for the drain, orb back out. Binding is the owner's one
     * right-click and cannot be done here: Blood Magic's binding handler and orb use both
     * refuse fake players, and the companion is not a player with a network of its own.
     */
    @Override
    public Status chargeOrb(int lp) {
        markWork();
        if (chargePhase == 0) {
            if (!BuiltInRegistries.BLOCK.containsKey(Compat.id("bloodmagic:altar"))) {
                fail("there's no blood magic here"); return Status.FAILED;
            }
            // Highest-tier bound orb carried; an unbound one is a reason, not a silent skip.
            ItemStack orb = ItemStack.EMPTY;
            boolean unbound = false;
            for (int i = 0; i < me.inventory.getContainerSize(); i++) {
                ItemStack s = me.inventory.getItem(i);
                if (s.isEmpty() || orbTier(idOf(s)) == 0) continue;
                if (!orbBound(s)) { unbound = true; continue; }
                if (orb.isEmpty() || orbTier(idOf(s)) > orbTier(idOf(orb))) orb = s;
            }
            if (orb.isEmpty()) {
                fail(unbound ? "the blood orb isn't bound: right-click it yourself first, I can't bind it for you"
                        : "I need a bound blood orb to charge");
                return Status.FAILED;
            }
            BlockPos altar = findStation(BuiltInRegistries.BLOCK.get(Compat.id("bloodmagic:altar")));
            if (altar == null) { fail("I can't see a blood altar"); return Status.FAILED; }
            if (!walkTo(altar)) return Status.RUNNING;
            chargeAltar = altar;
            chargeOrbId = idOf(orb);
            chargeLpBefore = Math.max(0, altarLp(altar));
            var chunks = takeStacks(chargeOrbId, count(chargeOrbId));
            // An unbound copy may sit ahead of the bound one; take them all, put the rest back.
            ItemStack put = ItemStack.EMPTY;
            for (ItemStack chunk : chunks) if (orbBound(chunk) && put.isEmpty()) put = chunk; else keepOrDrop(chunk);
            if (put.isEmpty() || insertStationOrb(altar, put) == 0) {
                if (!put.isEmpty()) keepOrDrop(put);
                fail("the blood altar took no blood orb"); return Status.FAILED;
            }
            dbg("charge orb " + chargeOrbId + " into altar " + altar.toShortString() + ", altar lp " + chargeLpBefore);
            chargePhase = 1; chargeWait = 0; chargeStill = 0; chargeLpSeen = -1;
            return Status.RUNNING;
        }
        if (chargePhase == 1) {
            Status st = sacrifice(lp);
            if (st == Status.RUNNING) return Status.RUNNING;
            if (st == Status.FAILED) { retrieveOrb(); chargePhase = 0; return Status.FAILED; }
            chargePhase = 2; chargeWait = 0; chargeStill = 0; chargeLpSeen = altarLp(chargeAltar);
            return Status.RUNNING;
        }
        // The altar drains through the orb at the orb's fill rate (a weak orb 2 LP a tick):
        // done when it is back to what it held before, or stops dropping (network full).
        int now = altarLp(chargeAltar);
        // An emptied altar stops reporting a life-essence tank at all (-1): that is the
        // drain finishing, not a reading to wait out, once LP was seen in there.
        if (now < 0 && chargeLpSeen > 0) now = 0;
        if (now >= 0 && now < chargeLpSeen) { chargeLpSeen = now; chargeStill = 0; }
        else if (++chargeStill > 200) {
            dbg("charge orb drain stopped at altar lp " + now + " (before " + chargeLpBefore + ")");
            retrieveOrb(); chargePhase = 0;
            say("Charged the blood orb's soul network with about " + lp + " LP.");
            return Status.SUCCESS;
        }
        if (now >= 0 && now <= chargeLpBefore) {
            // Sustained, not instant: sacrifice lands in the altar's buffer first and
            // feeds the tank the orb drains, so the tank reading empty once can still
            // leave LP behind in the buffer (arena-proven: a 1,000 LP charge retrieved
            // on the first empty reading delivered under 1,000 to the network).
            if (++chargeStill > 200) {
                dbg("charge orb drained: altar lp back to " + now);
                retrieveOrb(); chargePhase = 0;
                say("Charged the blood orb's soul network with about " + lp + " LP.");
                return Status.SUCCESS;
            }
        }
        if (++chargeWait > 20 * 600) {
            retrieveOrb(); chargePhase = 0;
            fail("the blood orb stopped taking LP from the altar");
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    /** Orb into the altar's single slot, stack and binding intact. */
    private int insertStationOrb(BlockPos altar, ItemStack orb) {
        int in = Platform.insert(level(), altar, Compat.copyWithCount(orb, 1));
        if (in > 0) return in;
        if (level().getBlockEntity(altar) instanceof net.minecraft.world.Container box && box.getContainerSize() > 0
                && box.getItem(0).isEmpty()) {
            box.setItem(0, orb); box.setChanged(); return 1;
        }
        return 0;
    }

    /** Take the charging orb back out of the altar, binding intact. */
    private void retrieveOrb() {
        if (chargeAltar == null || chargeOrbId == null) return;
        ItemStack back = Platform.extract(level(), chargeAltar, itemOf(chargeOrbId), 1);
        if (back.isEmpty() && level().getBlockEntity(chargeAltar) instanceof net.minecraft.world.Container box)
            for (int i = 0; i < box.getContainerSize() && back.isEmpty(); i++)
                if (idOf(box.getItem(i)).equals(chargeOrbId)) { back = box.removeItem(i, 1); box.setChanged(); }
        if (!back.isEmpty()) keepOrDrop(back);
        else dbg("charge orb " + chargeOrbId + " not retrieved from " + chargeAltar.toShortString());
        chargeAltar = null; chargeOrbId = null;
    }

    /** Set the base block down, right-click it with the other input, pick the result back up. */
    private Status applyCraft(Recipe r, int runs) {
        if (r.inputs().size() != 2) return Status.FAILED;
        Map<String, Integer> use = chooseInputs(r, 1);
        if (use == null) return Status.FAILED;
        String base = null, applied = null;
        for (String a : r.inputs().get(0).alternatives()) if (use.containsKey(a)) base = a;
        for (String a : r.inputs().get(1).alternatives()) if (use.containsKey(a)) applied = a;
        if (base == null || applied == null || !(itemOf(base) instanceof net.minecraft.world.item.BlockItem bi)) return Status.FAILED;
        BlockPos at = placeStation(bi.getBlock(), base);
        if (at == null) return makeRoom() ? Status.RUNNING : Status.FAILED;
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        ItemStack hand = new ItemStack(itemOf(applied));
        fake.setItemInHand(InteractionHand.MAIN_HAND, hand);
        fake.gameMode.useItemOn(fake, level(), hand, InteractionHand.MAIN_HAND,
                new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(at).add(0, 0.5, 0), net.minecraft.core.Direction.UP, at, false));
        me.swing(InteractionHand.MAIN_HAND);
        boolean worked = BuiltInRegistries.BLOCK.getKey(level().getBlockState(at).getBlock()).toString().equals(r.output());
        if (worked) { removeItems(applied, 1); placedStations.remove(at); level().destroyBlock(at, false); giveItem(r.output(), 1); }
        else { placedStations.remove(at); level().destroyBlock(at, false); giveItem(base, 1); }
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        if (!worked) return Status.FAILED;
        return count(r.output()) >= r.outputCount() * runs ? Status.SUCCESS : Status.RUNNING;
    }

    /** Sandpaper: the tool in one hand, the thing to polish in the other, held until done. */
    private Status polishCraft(Recipe r, int runs, RecipeSupport sup) {
        Map<String, Integer> use = chooseInputs(r, 1);
        String tool = sup.requires().stream().filter(t -> count(t) > 0).findFirst().orElse(null);
        if (use == null || tool == null) return Status.FAILED;
        String input = use.keySet().iterator().next();
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.getInventory().clearContent();
        ItemStack paper = new ItemStack(itemOf(tool));
        var inputChunks = takeStacks(input, 1);
        if (inputChunks.isEmpty()) return Status.FAILED;
        ItemStack inputStack = inputChunks.remove(0);
        inputChunks.forEach(this::keepOrDrop);
        fake.setItemInHand(InteractionHand.OFF_HAND, inputStack);
        fake.setItemInHand(InteractionHand.MAIN_HAND, paper);
        paper.use(level(), fake, InteractionHand.MAIN_HAND);
        ItemStack held = fake.getItemInHand(InteractionHand.MAIN_HAND);
        held.finishUsingItem(level(), fake);
        me.swing(InteractionHand.MAIN_HAND);
        List<ItemStack> madeStacks = new ArrayList<>();
        int made = 0;
        for (int i = 0; i < fake.getInventory().getContainerSize(); i++) {
            ItemStack st = fake.getInventory().getItem(i);
            if (!st.isEmpty() && idOf(st).equals(r.output())) { madeStacks.add(st.copy()); made += st.getCount(); }
        }
        fake.getInventory().clearContent();
        if (made == 0) { keepOrDrop(inputStack); return Status.FAILED; }
        madeStacks.forEach(this::keepOrDrop);
        return count(r.output()) >= r.outputCount() * runs ? Status.SUCCESS : Status.RUNNING;
    }

    /**
     * Cutting-board style stations: put one input on the block with a right-click, then right-click it with the tool.
     * Both clicks go through the fake player, so the block's own recipe logic (and durability use) decides the result.
     */
    private Status toolStationStep(Recipe r, int runs, RecipeSupport sup) {
        Vec3 c = Vec3.atCenterOf(station);
        if (!walkTo(station)) return Status.RUNNING;
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        int done = stationPhase;
        if (done >= runs) { releaseStation(); return Status.SUCCESS; }
        if (stationWait++ > 40 + 40 * runs) { releaseStation(); return Status.FAILED; }
        ItemStack tool = ItemStack.EMPTY;
        for (String t : sup.requires()) {
            int at = me.inventory.find(s -> idOf(s).equals(t));
            if (at >= 0) tool = me.inventory.getItem(at);
            if (!tool.isEmpty()) break;
        }
        Map<String, Integer> use = chooseInputs(r, 1);
        if (tool.isEmpty() || use == null) { releaseStation(); return Status.FAILED; }
        int before = count(r.output());
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        var hit = new net.minecraft.world.phys.BlockHitResult(c.add(0, 0.5, 0), net.minecraft.core.Direction.UP, station, false);
        for (var e : use.entrySet()) {
            var chunks = takeStacks(e.getKey(), e.getValue());
            if (chunks.isEmpty()) { releaseStation(); return Status.FAILED; }
            ItemStack in = chunks.remove(0);
            chunks.forEach(this::keepOrDrop);
            fake.setItemInHand(InteractionHand.MAIN_HAND, in);
            fake.gameMode.useItemOn(fake, level(), in, InteractionHand.MAIN_HAND, hit);
            if (!fake.getItemInHand(InteractionHand.MAIN_HAND).isEmpty()) keepOrDrop(fake.getItemInHand(InteractionHand.MAIN_HAND)); // board refused it
        }
        fake.setItemInHand(InteractionHand.MAIN_HAND, tool);
        me.swing(InteractionHand.MAIN_HAND);
        fake.gameMode.useItemOn(fake, level(), tool, InteractionHand.MAIN_HAND, hit);
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        absorbFresh(new net.minecraft.world.phys.AABB(station).inflate(2.5));
        if (count(r.output()) > before) stationPhase++; // nothing produced (wrong tool for this recipe): retry until the timeout
        return Status.RUNNING;
    }

    private boolean loadFuel(AbstractFurnaceBlockEntity furnace, int runs, String avoid) {
        // Never burn what the batch is making while anything else will burn: charcoal
        // smelted from logs and then fed back as the longest-burning fuel never stockpiles.
        int best = -1; int bestTime = 0;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || idOf(s).equals(avoid) || !PrefsStore.PREFS.allowed(idOf(s))) continue;
            int t = AbstractFurnaceBlockEntity.getFuel().getOrDefault(s.getItem(), 0);
            if (t > bestTime) { bestTime = t; best = i; }
        }
        if (best < 0) {
            best = me.inventory.find(s -> PrefsStore.PREFS.allowed(idOf(s)) && AbstractFurnaceBlockEntity.getFuel().containsKey(s.getItem())); // the output itself, if that's all there is
            if (best < 0) return false;
            bestTime = AbstractFurnaceBlockEntity.getFuel().get(me.inventory.getItem(best).getItem());
        }
        ItemStack fuel = me.inventory.getItem(best);
        int n = Math.min(fuel.getCount(), Math.max(1, (int) Math.ceil(runs * 200.0 / bestTime)));
        furnace.setItem(1, Compat.copyWithCount(fuel, n));
        fuel.shrink(n);
        return true;
    }

    // ---- unloading ----------------------------------------------------------------

    void unloadAt(BlockPos p) { logistics.unloadAt(p); }

    private static final java.util.List<String> SCAFFOLD_BLOCKS = java.util.List.of("minecraft:cobblestone", "minecraft:cobbled_deepslate", "minecraft:dirt",
            "minecraft:coarse_dirt", "minecraft:rooted_dirt", "minecraft:stone", "minecraft:netherrack", "minecraft:andesite", "minecraft:diorite", "minecraft:granite", "minecraft:tuff", "minecraft:blackstone",
            "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks", "minecraft:jungle_planks", "minecraft:acacia_planks", "minecraft:dark_oak_planks",
            "minecraft:cherry_planks", "minecraft:mangrove_planks", "minecraft:end_stone");

    /** The block it builds with: whichever scaffolding material it carries the most of. */
    private Map<String, Integer> kept = Map.of();

    @Override
    public void keep(Map<String, Integer> kept) { this.kept = kept; }

    boolean isScaffoldBlock(String id) {
        var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(Compat.id(id));
        if (!(item instanceof net.minecraft.world.item.BlockItem bi)) return false;
        var state = bi.getBlock().defaultBlockState();
        return !state.getCollisionShape(level(), me.blockPosition()).isEmpty()
                && !(state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock);
    }

    String scaffoldItem() {
        // Never build with what's reserved: the item being obtained/delivered, plan inputs, or
        // what's held for the owner. Spending the one cobblestone it was told to bring upstream
        // is how the swim scenario turned into a wandering oak-log hunt.
        Map<String, Integer> inv = inventory(), reserved = reservedItems();
        String best = null;
        int most = 0;
        for (String id : SCAFFOLD_BLOCKS) {
            int have = inv.getOrDefault(id, 0);
            if (have <= 0 || !PrefsStore.PREFS.allowed(id)) continue;
            int spare = have - reserved.getOrDefault(id, 0);
            if (spare > most) { most = spare; best = id; }
        }
        if (best != null) return best;
        // Placing is general: any carried full-cube block item scaffolds, not
        // only the preferred list above (glass/log/modded blocks included).
        for (var e : inv.entrySet()) {
            if (!PrefsStore.PREFS.allowed(e.getKey())) continue;
            int spare = e.getValue() - reserved.getOrDefault(e.getKey(), 0);
            if (spare <= most) continue;
            if (!isScaffoldBlock(e.getKey())) continue;
            most = spare; best = e.getKey();
        }
        if (best != null) return best;
        // Trapped with everything reserved: one block to stand on beats starving in a
        // cave (stair blocked all directions, scaffold=null, run 50837383632).
        for (String id : SCAFFOLD_BLOCKS) if (inv.getOrDefault(id, 0) > 0) return id;
        return null;
    }

    private static boolean isWornOut(ItemStack s) {
        return dev.playertwo.mc.category.perception.Recognition.isWornOut(s);
    }

    private static String toolCategory(ItemStack s) {
        String kind = KnowledgeLoader.TOOLS.kindOf(idOf(s));
        if (kind != null) return kind;
        if (s.getItem() instanceof net.minecraft.world.item.ArmorItem a) return "armor:" + a.getEquipmentSlot().getName();
        return "other:" + idOf(s);
    }

    private static long toolScore(ItemStack s) {
        int tier = KnowledgeLoader.TOOLS.tierOf(idOf(s));
        long base = tier >= 0 ? (tier + 1L) * 1_000_000L
                : (s.getItem() instanceof net.minecraft.world.item.ArmorItem a ? a.getDefense() * 1_000_000L : 0L);
        return base + Math.max(0, s.getMaxDamage() - s.getDamageValue());
    }

    private Map<String, Integer> reservedItems() {
        Map<String, Integer> reserved = new HashMap<>(kept);
        Companion brain = me.brain();
        Goal g = brain.goal();
        if (g instanceof Goal.Obtain o) reserved.merge(o.item(), o.count(), Integer::max);
        else if (g instanceof Goal.Deliver d) reserved.merge(d.item(), d.count(), Integer::max);
        else if (g instanceof Goal.Build b) {
            dev.playertwo.core.blueprint.Blueprints.materials(b).forEach((item, n) -> {
                if (!dev.playertwo.core.blueprint.Blueprints.GROUPS.containsKey(item)) reserved.merge(item, n, Integer::max);
            });
            if (b.finish() != null) reserved.merge(b.finish().tool(), 1, Integer::max);
        }
        for (Step s : brain.plan()) {
            if (s instanceof Step.Craft c) {
                if (c.support().station() != null) reserved.merge(c.support().station(), 1, Integer::max);
                for (String req : c.support().requires()) reserved.merge(req, 1, Integer::max);
                for (Ingredient ing : c.recipe().inputs()) {
                    int need = ing.count() * c.runs();
                    for (String alt : ing.alternatives()) reserved.merge(alt, need, Integer::sum);
                }
            } else if (s instanceof Step.Build b) {
                dev.playertwo.core.blueprint.Blueprints.materials(b.build())
                        .forEach((item, n) -> reserved.merge(item, n, Integer::max));
                if (b.build().finish() != null) reserved.merge(b.build().finish().tool(), 1, Integer::max);
            } else if (s instanceof Step.Gather sg && sg.source().kind() == Source.Kind.INTERACT && sg.source().tool() != null) {
                reserved.merge(sg.source().tool(), sg.count(), Integer::sum);
            }
        }
        brain.order().ifPresent(o -> {
            if (!o.deny()) {
                for (String f : o.filter()) if (!f.endsWith(":*")) reserved.merge(f, Math.max(1, o.count()), Integer::max);
            }
        });
        return reserved;
    }

    /**
     * Slots holding damageable items that must stay: the best non-worn-out copy of each tool/armour category,
     * worn-out tools, backpacks, and any copy reserved by {@code reserved}.
     */
    /** The one inventory policy: reserved + stock rules/restock targets + role keeps. */
    InventoryPolicy policy() {
        return InventoryPolicy.of(reservedItems(), stockRules(), scaffoldItem());
    }

    /**
     * Slots holding damageable items that must stay: the policy's copy count of each
     * tool/armour category (best first — four pickaxes is the planner's prospecting kit,
     * not surplus), worn-out tools, backpacks, and any copy reserved by {@code reserved}.
     */
    private Set<Integer> protectedToolSlots(Map<String, Integer> reserved) {
        InventoryPolicy policy = policy();
        Map<String, List<Integer>> byCat = new HashMap<>();
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack st = me.inventory.getItem(i);
            if (st.isEmpty() || !st.isDamageableItem() || Backpack.isBag(st) || isWornOut(st)) continue;
            if (st.getItem() instanceof net.minecraft.world.item.ArmorItem a) {
                ItemStack worn = me.getItemBySlot(a.getEquipmentSlot());
                if (!worn.isEmpty() && !isWornOut(worn) && toolScore(worn) >= toolScore(st)) continue;
            }
            byCat.computeIfAbsent(toolCategory(st), k -> new ArrayList<>()).add(i);
        }
        Set<Integer> keep = new HashSet<>();
        byCat.forEach((cat, slots) -> {
            slots.sort((x, y) -> Long.compare(toolScore(me.inventory.getItem(y)), toolScore(me.inventory.getItem(x))));
            for (int i = 0; i < Math.min(policy.keepCopies(cat), slots.size()); i++) keep.add(slots.get(i));
        });
        Map<String, Integer> resLeft = new HashMap<>(reserved);
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack st = me.inventory.getItem(i);
            if (st.isEmpty() || !st.isDamageableItem()) continue;
            if (Backpack.isBag(st) || isWornOut(st)) { keep.add(i); continue; }
            String id = idOf(st);
            int need = resLeft.getOrDefault(id, 0);
            if (need > 0) {
                keep.add(i);
                resLeft.put(id, need - st.getCount());
            }
        }
        return keep;
    }

    /**
     * Excess over the one inventory policy, per slot: what deposit puts away. Reserved
     * plan inputs, restock targets and planner spare tools are policy keeps, never surplus.
     */
    Map<Integer, Integer> surplus() {
        InventoryPolicy policy = policy();
        Set<Integer> protectedTools = protectedToolSlots(reservedItems());
        Map<String, Integer> keepLeft = new HashMap<>();
        int keepFood = policy.keepFood();
        Map<Integer, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack st = me.inventory.getItem(i);
            if (st.isEmpty() || Backpack.isBag(st)) continue;
            if (st.isDamageableItem()) {
                if (!protectedTools.contains(i)) out.put(i, st.getCount());
                continue;
            }
            String id = idOf(st);
            int n = st.getCount();
            int keep = keepLeft.computeIfAbsent(id, policy::keepOf);
            if (keep > 0) { int k = Math.min(keep, n); keepLeft.put(id, keep - k); n -= k; }
            if (n > 0 && Compat.nutrition(st) > 0 && keepFood > 0) {
                int k = Math.min(keepFood, n); keepFood -= k; n -= k;
            }
            if (n > 0) out.put(i, n);
        }
        return out;
    }

    /** Items this companion can safely hand off to a same-owner peer: the same policy excess, packed bags included. */
    Map<String, Integer> spareItems() {
        Map<String, Integer> out = new LinkedHashMap<>();
        surplus().forEach((slot, n) -> out.merge(idOf(me.inventory.getItem(slot)), n, Integer::sum));
        InventoryPolicy policy = policy();
        Map<String, Integer> held = inventory();
        for (ItemStack st : me.inventory.packed()) {
            if (st.isEmpty() || Backpack.isBag(st)) continue;
            String id = idOf(st);
            if (st.isDamageableItem()) {
                if (!isWornOut(st) && hasBetterOrEqualTool(st)
                        && held.getOrDefault(id, 0) > policy.keepOf(id)) out.merge(id, st.getCount(), Integer::sum);
                continue;
            }
            int excess = policy.excess(id, held.getOrDefault(id, 0));
            int give = Math.min(excess, st.getCount());
            if (give > 0) { out.merge(id, give, Integer::sum); held.put(id, held.get(id) - give); }
        }
        return out;
    }

    private boolean hasBetterOrEqualTool(ItemStack candidate) {
        String cat = toolCategory(candidate);
        long score = toolScore(candidate);
        if (candidate.getItem() instanceof net.minecraft.world.item.ArmorItem a) {
            ItemStack worn = me.getItemBySlot(a.getEquipmentSlot());
            if (!worn.isEmpty() && !isWornOut(worn) && toolScore(worn) >= score) return true;
        }
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (!s.isEmpty() && s.isDamageableItem() && !isWornOut(s) && toolCategory(s).equals(cat) && toolScore(s) >= score) return true;
        }
        return false;
    }

    /** Remove up to {@code max} spare copies of {@code id} for a same-owner peer. */
    ItemStack takeSpare(String id, int max) {
        int available = spareItems().getOrDefault(id, 0);
        int want = Math.min(max, available);
        if (want <= 0) return ItemStack.EMPTY;
        Set<Integer> protectedTools = protectedToolSlots(reservedItems());
        ItemStack out = ItemStack.EMPTY;
        for (int i = 0; i < me.inventory.getContainerSize() && want > 0; i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || Backpack.isBag(s) || !idOf(s).equals(id)) continue;
            if (s.isDamageableItem() && protectedTools.contains(i)) continue;
            int take = Math.min(want, s.getCount());
            ItemStack part = s.split(take);
            want -= part.getCount();
            if (out.isEmpty()) out = part; else if (Compat.sameItem(out, part)) out.grow(part.getCount()); else { me.inventory.stow(part); break; }
        }
        while (want > 0) {
            ItemStack got = me.inventory.takePacked(s -> idOf(s).equals(id) && !isWornOut(s), want);
            if (got.isEmpty()) break;
            want -= got.getCount();
            if (out.isEmpty()) out = got; else if (Compat.sameItem(out, got)) out.grow(got.getCount()); else { me.inventory.stow(got); break; }
        }
        cleanEmpty();
        return out;
    }

    @Override
    public Status unload() { markWork(); return logistics.unload(); }

    /** Once the slots are cleared, bring out what the backpacks hold that is policy excess too. */
    boolean unpackSurplus() {
        InventoryPolicy policy = policy();
        Map<String, Integer> held = inventory();
        return me.inventory.unpack(st -> !Backpack.isBag(st)
                && (st.isDamageableItem()
                        ? !isWornOut(st) && hasBetterOrEqualTool(st) && held.getOrDefault(idOf(st), 0) > policy.keepOf(idOf(st))
                        : policy.excess(idOf(st), held.getOrDefault(idOf(st), 0)) > 0 && Compat.nutrition(st) == 0));
    }

    private int autoDepositCooldownUntil;
    private boolean autoDepositing;

    /**
     * Auto-deposit excess at base storage under the one inventory policy. Due when the
     * pack is full (freeSlots<=1) during a quantified goal, or when idle near storage
     * carrying a real load of excess. RUNNING while depositing; SUCCESS when nothing is
     * due or the deposit finished/failed (failure cools down so the goal proceeds and
     * the toss cascade remains the last resort). Reserved/restock/kit keeps never go.
     */
    @Override
    public Status autoDeposit(boolean idle) {
        if (me.tickCount < autoDepositCooldownUntil) return Status.SUCCESS;
        Map<Integer, Integer> excess = surplus();
        if (excess.isEmpty()) { autoDepositing = false; return Status.SUCCESS; }
        boolean packPressure = freeSlots() <= 1;
        if (!autoDepositing) {
            if (idle ? excess.size() < 4 : !packPressure) return Status.SUCCESS;
            logistics.glance();
            if (Containers.around(level(), me.blockPosition(), Logistics.RANGE, 8).isEmpty()) {
                autoDepositCooldownUntil = me.tickCount + 600;
                return Status.SUCCESS;
            }
            autoDepositing = true;
            dbg("auto-deposit: " + excess.size() + " excess stacks, freeSlots=" + freeSlots() + (idle ? " (idle at base)" : " (pack full)"));
            event("inventory", "auto-deposit", "start", null, excess.size() + " stacks freeSlots=" + freeSlots());
        }
        Status st = logistics.unload();
        if (st == Status.RUNNING) return Status.RUNNING;
        autoDepositing = false;
        if (st == Status.FAILED) autoDepositCooldownUntil = me.tickCount + 1200;
        else event("inventory", "auto-deposit", "done", null, "excess deposited");
        return Status.SUCCESS;
    }

    /** Unloading as part of another job. */
    Status unloadStep() { return logistics.unload(); }

    /** Stations we set down ourselves; picked back up when the job ends so a worker leaves nothing behind. */
    private final Map<BlockPos, String> placedStations = new HashMap<>();

    private int lastStationTick;

    /**
     * Done with the current station. If we placed it, take it (and anything inside) back: break it with the fake player holding
     * our best tool, then make sure the item is in the inventory even when the block gives nothing without a pickaxe (furnaces).
     */
    void releaseStation() {
        if (station != null) for (String installed : setupInstalls) {
            // The stack as it stands, data and all: a bound blood orb given back as a plain
            // fresh orb would lose the binding the alchemy table was using.
            ItemStack back = Platform.extract(level(), station, itemOf(installed), 1);
            if (back.isEmpty() && level().getBlockEntity(station) instanceof net.minecraft.world.Container box)
                for (int i = 0; i < box.getContainerSize() && back.isEmpty(); i++)
                    if (idOf(box.getItem(i)).equals(installed)) { back = box.removeItem(i, 1); box.setChanged(); }
            if (!back.isEmpty()) {
                if (orbTier(installed) > 0) dbg("released " + installed + (orbBound(back) ? " bound" : " unbound"));
                keepOrDrop(back);
            }
        }
        setupInstalls.clear();
        chosenSetup = null; chargeSeen = 0; chargeSeenAt = 0;
        for (int i = setupPlaced.size() - 1; i >= 0; i--) pickupPlaced(setupPlaced.get(i));
        setupPlaced.clear();
        if (station != null) pickupPlaced(station);
        station = null;
        // The invisible half of a paired station we placed (an alchemy table) goes with it;
        // the mod usually deletes it on the neighbour change, this is the guarantee.
        if (pairedCell != null) {
            if (BuiltInRegistries.BLOCK.getKey(level().getBlockState(pairedCell).getBlock()).toString()
                    .equals("bloodmagic:alchemytable"))
                level().destroyBlock(pairedCell, false);
            pairedCell = null;
        }
    }

    /** The invisible second cell of a paired station we placed, if any. */
    private BlockPos pairedCell;

    /** Take back one block we set down, making sure its item is in the inventory even if breaking it drops nothing. */
    private void pickupPlaced(BlockPos at) {
        String itemId = placedStations.remove(at);
        if (itemId == null) return;
        int before = count(itemId);
        BlockState state = level().getBlockState(at);
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setItemInHand(InteractionHand.MAIN_HAND, equipBestTool(state));
        fake.gameMode.destroyBlock(at);
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        absorbFresh(new net.minecraft.world.phys.AABB(at).inflate(3.0));
        if (count(itemId) <= before) giveItem(itemId, 1);
        nearbyUntil = 0; // it's gone: look again before planning around it
    }

    /** Setup blocks we set down around the current station, and items we installed into it. */
    private final List<BlockPos> setupPlaced = new ArrayList<>();
    private final List<String> setupInstalls = new ArrayList<>();
    private boolean setupFailed;
    /** The setup arrangement actually built/used for the current station (a variant choice). */
    private dev.playertwo.core.adapter.AdapterRegistry.Setup chosenSetup;
    private long chargeSeen;
    private int chargeSeenAt;

    /** The arrangement in use for this recipe: the variant ensureSetup chose, else the pack's first. */
    private dev.playertwo.core.adapter.AdapterRegistry.Setup activeSetup(Recipe r) {
        return chosenSetup != null ? chosenSetup : KnowledgeLoader.ADAPTERS.setup(r.type());
    }

    /**
     * A modelled power supply (a fusion ring's generator network) reports what it is
     * actually delivering while the station charges, pre-charge included: stored energy,
     * the rate since the last reading, and the modelled rate, so a network that is not
     * charging says so in numbers instead of timing out silently.
     */
    private void logCharge(RecipeSupport sup, dev.playertwo.core.adapter.AdapterRegistry.Setup setup) {
        if (setup == null || setup.powerPerTick() <= 0 || stationWait % 200 != 1) return;
        long energy = stationEnergy();
        long rate = energy >= 0 && chargeSeenAt > 0 && me.tickCount > chargeSeenAt
                ? Math.max(0, (energy - chargeSeen) / (me.tickCount - chargeSeenAt)) : 0;
        dbg(sup.station() + " charge energy=" + energy + " rate=" + rate + "/t modelled="
                + setup.powerPerTick() + "/t waited=" + stationWait / 20 + "s");
        if (energy >= 0) { chargeSeen = energy; chargeSeenAt = me.tickCount; }
    }

    /** Stored energy the station admits to in its saved tag, or -1 where it admits none. */
    private long stationEnergy() {
        String tag = Compat.savedTag(level().getBlockEntity(station));
        // PowerAcceptor:{energy:19997952L} in the saved tag (run 50911754285 dump).
        var m = java.util.regex.Pattern.compile("[{,][Ee]nergy:(-?\\d+)").matcher(tag);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    /**
     * Put a station down where its whole setup fits, then build the setup around it: generator
     * beside the machine, casing around the controller, heat under the pot. Null if nowhere fits.
     */
    /** Setup offsets are declared for a station facing north; rotate them to its actual facing,
        so multiblock casing lands behind the controller however it was set down. */
    private BlockPos setupCell(BlockPos stationPos, dev.playertwo.core.adapter.AdapterRegistry.Cell cell) {
        return setupCellFor(stationPos, level().getBlockState(stationPos), cell);
    }

    private BlockPos setupCellFor(BlockPos stationPos, BlockState state, dev.playertwo.core.adapter.AdapterRegistry.Cell cell) {
        int x = cell.x(), z = cell.z();
        for (var prop : state.getProperties())
            if (prop.getName().equals("facing")) {
                String f = String.valueOf(state.getValue(prop));
                switch (f) {
                    case "south" -> { x = -x; z = -z; }
                    case "east" -> { int t = x; x = -z; z = t; }
                    case "west" -> { int t = x; x = z; z = -t; }
                    default -> { }
                }
            }
        return stationPos.offset(x, cell.y(), z);
    }

    private BlockPos placeStationWithSetup(Block block, String itemId, Recipe r, RecipeSupport sup,
                                           dev.playertwo.core.adapter.AdapterRegistry.Setup declared) {
        setupFailed = false;
        // Whole alternative arrangements: build the one whose pieces are carried (the
        // survival generator network, or a carried creative panel), never a mix.
        var setup = chooseVariant(declared, null);
        chosenSetup = setup;
        BlockPos base = me.blockPosition();
        List<BlockPos> candidates = new ArrayList<>();
        for (int dy = 0; dy <= 4; dy++) for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
            if (dx == 0 && dz == 0 && dy == 0) continue;
            candidates.add(base.offset(dx, dy, dz));
        }
        candidates.sort(Comparator.comparingInt((BlockPos c) -> c.getY()).thenComparingDouble(c -> c.distSqr(base)));
        for (BlockPos at : candidates) {
            if (!level().getBlockState(at).isAir() || !mayChange(at)) continue;
            // Not into the companion itself either: the cell above its feet is its head,
            // and a station placed there suffocates it (the sawmill did exactly that).
            if (new net.minecraft.world.phys.AABB(at).intersects(me.getBoundingBox().inflate(0.05))) continue;
            boolean fits = true;
            int lowest = at.getY();
            for (var place : setup.place()) for (var cell : place.at()) {
                BlockPos p = setupCellFor(at, block.defaultBlockState(), cell);
                lowest = Math.min(lowest, p.getY());
                String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString();
                if (!level().getBlockState(p).isAir() && !place.blocks().contains(there)) fits = false;
                // Never build casing into the companion itself: a multiblock around its own
                // feet suffocates it before it can step away.
                if (new net.minecraft.world.phys.AABB(p).intersects(me.getBoundingBox().inflate(0.05)) || !mayChange(p)) fits = false;
            }
            // An alchemy table is two blocks: the table and an invisible half in the direction
            // it faces (north, as placed here), linked to each other. A lone table deletes
            // itself on the next neighbour change, so the pair goes down together, un-notified
            // until both halves know each other, as its item places them.
            boolean paired = itemId.equals("bloodmagic:alchemytable");
            BlockPos slave = at.north();
            if (paired && (!level().getBlockState(slave).isAir() || !mayChange(slave)
                    || new net.minecraft.world.phys.AABB(slave).intersects(me.getBoundingBox().inflate(0.05)))) continue;
            // The arrangement stands on something: the ground under its lowest block.
            if (!fits || !level().getBlockState(new BlockPos(at.getX(), lowest - 1, at.getZ())).isSolid()
                    && setup.place().stream().flatMap(pl -> pl.at().stream()).noneMatch(c -> c.y() < 0)) continue;
            if (paired) {
                level().setBlock(slave, withState(block.defaultBlockState(), "direction=north,invisible=true"), 2);
                level().setBlock(at, withState(block.defaultBlockState(), "direction=north,invisible=false"), 2);
                pairAlchemyTable(at, slave);
                pairedCell = slave.immutable();
            } else level().setBlock(at, block.defaultBlockState(), 3);
            removeItems(itemId, 1);
            placedStations.put(at, itemId);
            station = at;
            if (!ensureSetup(r, sup, true)) { setupFailed = true; releaseStation(); return null; }
            nearbyUntil = 0;
            KnowledgeLoader.LOG.debug("built {} with setup at {}", sup.station(), at);
            return at;
        }
        return null;
    }

    /**
     * Complete a station's setup from what is carried: place missing blocks, fuel the generators,
     * install what goes inside, pour what goes in its tank. Around a station somebody else built
     * this only fills gaps it can; around one we just placed, anything missing is a failure.
     */
    /**
     * The setup variant to build/use here: fewest cells neither already standing in place
     * nor carried, primary arrangement winning ties. A standing creative panel therefore
     * beats building a survival network around it, and carried quantum panels beat
     * demanding a creative panel that is not carried.
     */
    private dev.playertwo.core.adapter.AdapterRegistry.Setup chooseVariant(
            dev.playertwo.core.adapter.AdapterRegistry.Setup declared, BlockPos at) {
        var variants = declared.variants();
        if (variants.size() == 1) return variants.get(0);
        dev.playertwo.core.adapter.AdapterRegistry.Setup best = variants.get(0);
        int bestMissing = Integer.MAX_VALUE;
        for (var variant : variants) {
            Map<String, Integer> carried = new HashMap<>(inventory());
            int missing = 0;
            for (var place : variant.place()) for (var cell : place.at()) {
                if (at != null) {
                    String there = BuiltInRegistries.BLOCK.getKey(
                            level().getBlockState(setupCell(at, cell)).getBlock()).toString();
                    if (place.blocks().contains(there)) continue;
                }
                String item = place.items().stream().filter(i -> carried.getOrDefault(i, 0) > 0)
                        .max(Comparator.comparingInt(place::heatOf)).orElse(null);
                if (item == null) missing++;
                else carried.merge(item, -1, Integer::sum);
            }
            if (missing < bestMissing) { bestMissing = missing; best = variant; }
        }
        return best;
    }

    /** Heat the casing currently around the station reaches, bonus included; -1 where no tier is declared. */
    private int standingCasingHeat(dev.playertwo.core.adapter.AdapterRegistry.Setup setup) {
        int best = -1;
        for (var place : setup.place()) {
            if (place.heat().isEmpty()) continue;
            int heat = setup.heatBonus();
            for (var cell : place.at()) {
                String there = BuiltInRegistries.BLOCK.getKey(
                        level().getBlockState(setupCell(station, cell)).getBlock()).toString();
                heat += place.heatOf(there);
            }
            best = Math.max(best, heat);
        }
        return best;
    }

    private boolean ensureSetup(Recipe r, RecipeSupport sup, boolean builtHere) {
        var declared = KnowledgeLoader.ADAPTERS.setup(r.type());
        if (declared == null || station == null) return true;
        var setup = builtHere && chosenSetup != null ? chosenSetup : chooseVariant(declared, station);
        if (chosenSetup != setup) {
            chosenSetup = setup;
            chargeSeen = 0; chargeSeenAt = 0;
            if (declared.variants().size() > 1)
                dbg(sup.station() + " setup variant power=" + setup.powerPerTick() + "/t places="
                        + setup.place().stream().mapToInt(pl -> pl.at().size()).sum());
        }
        // A standing station in too cold a casing: swap cold cells for the hotter tier
        // carried, in place, handing each old casing block back. The upgraded casing
        // stays standing (it is the player's structure, improved), so swapped cells are
        // not teardown pieces. Still cold with nothing hotter carried is said at once,
        // with the numbers, instead of waiting out the station timeout.
        if (!builtHere && r.heat() > 0 && setup.maxHeat() >= r.heat()) {
            int before = standingCasingHeat(setup);
            if (before >= 0 && before < r.heat()) {
                int swapped = 0;
                for (var place : setup.place()) {
                    if (place.heat().isEmpty()) continue;
                    for (var cell : place.at()) {
                        if (standingCasingHeat(setup) >= r.heat()) break;
                        BlockPos at = setupCell(station, cell);
                        String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(at).getBlock()).toString();
                        if (!place.blocks().contains(there) || !mayChange(at)) continue;
                        String hot = place.items().stream()
                                .filter(i -> count(i) > 0 && place.heatOf(i) > place.heatOf(there))
                                .max(Comparator.comparingInt(place::heatOf)).orElse(null);
                        if (hot == null) continue;
                        level().setBlock(at, BuiltInRegistries.BLOCK.get(Compat.id(hot)).defaultBlockState(), 3);
                        removeItems(hot, 1);
                        giveItem(there, 1);
                        swapped++;
                    }
                }
                int after = standingCasingHeat(setup);
                dbg(sup.station() + " casing heat " + before + " -> " + after + " for recipe heat "
                        + r.heat() + " (" + swapped + " cells upgraded in place)");
                if (after < r.heat()) {
                    fail("the " + sup.station() + " casing reaches heat " + after + ", this needs " + r.heat()
                            + ": bring hotter casing");
                    return false;
                }
            }
        }
        for (var place : setup.place()) {
            for (var cell : place.at()) {
                BlockPos p = setupCell(station, cell);
                String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString();
                if (place.blocks().contains(there)) {
                    // Standing but turned wrong (laser drill facing=down works the area
                    // above itself, never the base): turn it to the declared state.
                    if (place.state() != null && !stateMatches(level().getBlockState(p), place.state())
                            && mayChange(p))
                        level().setBlock(p, withState(level().getBlockState(p), place.state()), 3);
                    continue;
                }
                // Tiered casing goes down hottest first, so the tier the planner gathered
                // for this recipe's heat is the tier that ends up around the station even
                // when a colder tier is also carried.
                String item = place.items().stream().filter(i -> count(i) > 0)
                        .max(Comparator.comparingInt(place::heatOf)).orElse(null);
                if (item == null || !level().getBlockState(p).isAir() || !mayChange(p)) {
                    if (builtHere) { fail("I can't build the setup for the " + sup.station() + ": no room or no " + place.items().get(0)); return false; }
                    continue;
                }
                String blockId = place.item() != null ? place.blocks().get(0) : item;
                BlockState state = BuiltInRegistries.BLOCK.get(Compat.id(blockId)).defaultBlockState();
                if (place.state() != null) state = withState(state, place.state());
                if (place.faceStation()) state = facingToward(state, p, station);
                level().setBlock(p, state, 3);
                removeItems(item, 1);
                placedStations.put(p, item);
                setupPlaced.add(p.immutable());
            }
            if (!place.fuel().isEmpty()) for (var cell : place.at()) {
                BlockPos p = setupCell(station, cell);
                String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString();
                if (!place.blocks().contains(there)) continue;
                String fuel = place.fuel().stream().filter(f -> count(f) > 0).findFirst().orElse(null);
                if (fuel == null) continue;
                int in = Platform.insert(level(), p, new ItemStack(itemOf(fuel), Math.min(place.fuelCount(), count(fuel))));
                if (in == 0 && level().getBlockEntity(p) instanceof net.minecraft.world.Container box)
                    for (int i = 0; i < box.getContainerSize() && in == 0; i++)
                        if (box.getItem(i).isEmpty() && box.canPlaceItem(i, new ItemStack(itemOf(fuel)))) {
                            box.setItem(i, new ItemStack(itemOf(fuel), Math.min(place.fuelCount(), count(fuel))));
                            box.setChanged(); in = Math.min(place.fuelCount(), count(fuel));
                        }
                if (in == 0 && Compat.putSaved(level().getBlockEntity(p), fuel, Math.min(place.fuelCount(), count(fuel)), 0))
                    in = Math.min(place.fuelCount(), count(fuel));
                removeItems(fuel, in);
                if (in == 0 && builtHere) { fail("the " + there + " took no fuel"); return false; }
            }
            if (!place.install().isEmpty()) for (var cell : place.at()) {
                BlockPos p = setupCell(station, cell);
                String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString();
                if (!place.blocks().contains(there)) continue;
                if (!installInto(p, place.install(), there, builtHere, false, List.of(), false)) return false;
            }
        }
        for (var group : setup.install()) {
            // "$container" resolves to this recipe's serving container (a pumpkin, a glass
            // bottle) over the group's default (a bowl): a default already sitting in the
            // serving slot is taken back out, or the right container has nowhere to go.
            var resolved = dev.playertwo.core.adapter.AdapterRegistry.resolveInstall(group, r);
            boolean serving = group.contains("$container") && !r.container().isEmpty();
            var evict = serving ? group.stream().filter(i -> !i.equals("$container") && !resolved.contains(i)).toList()
                    : List.<String>of();
            if (!installInto(station, List.of(resolved), sup.station(), builtHere, true, evict, serving)) return false;
        }
        enableIfFacing(station);
        for (BlockPos p : setupPlaced) { enableIfFacing(p); configurePipe(p); }
        for (String bucket : setup.pour()) {
            if (count(bucket) == 0 || !pour(bucket, 1)) {
                if (builtHere) { fail("I couldn't fill the " + sup.station() + " from a " + bucket); return false; }
            }
        }
        return true;
    }

    /** Link an alchemy table's two halves, through its own setter (Blood Magic is not a compile dependency). */
    private void pairAlchemyTable(BlockPos master, BlockPos slave) {
        for (var e : List.of(Map.entry(master, slave), Map.entry(slave, master))) {
            var be = level().getBlockEntity(e.getKey());
            if (be == null) continue;
            try {
                be.getClass().getMethod("setInitialTableParameters",
                        net.minecraft.core.Direction.class, boolean.class, BlockPos.class)
                        .invoke(be, net.minecraft.core.Direction.NORTH, e.getKey().equals(slave), e.getValue());
            } catch (ReflectiveOperationException | RuntimeException ex) {
                dbg("alchemy table pairing failed at " + e.getKey().toShortString() + ": " + ex);
            }
        }
    }

    /** Install each required item group (e.g. a capacitor or bowl) into {@code target}.
     *  {@code evict} items already inside are taken back out first (a bowl in the serving
     *  slot a stuffed pumpkin needs for its pumpkin); a {@code required} group fails the
     *  job when it cannot be installed, standing station or not. */
    private boolean installInto(BlockPos target, List<List<String>> groups, String label, boolean builtHere, boolean trackOnStation,
                                List<String> evict, boolean required) {
        for (String wrong : evict) {
            ItemStack back = Platform.extract(level(), target, itemOf(wrong), 64);
            if (!back.isEmpty()) keepOrDrop(back);
            if (level().getBlockEntity(target) instanceof net.minecraft.world.Container box)
                for (int i = 0; i < box.getContainerSize(); i++)
                    if (idOf(box.getItem(i)).equals(wrong)) { keepOrDrop(box.removeItem(i, 64)); box.setChanged(); }
        }
        for (var group : groups) {
            // Already fitted (a standing table with its orb in, a capacitor in the machine):
            // installing a second copy would land it in an input or output slot instead.
            var held = Platform.contents(level(), target);
            if (held != null && held.stream().anyMatch(s -> !s.isEmpty() && group.contains(idOf(s)))) continue;
            if (level().getBlockEntity(target) instanceof net.minecraft.world.Container box) {
                boolean fitted = false;
                for (int i = 0; i < box.getContainerSize(); i++)
                    if (!box.getItem(i).isEmpty() && group.contains(idOf(box.getItem(i)))) fitted = true;
                if (fitted) continue;
            }
            String item = group.stream().filter(i -> count(i) > 0).findFirst().orElse(null);
            // Among blood orbs a bound lower tier beats an unbound higher one: only a bound
            // orb connects the table to a soul network at all.
            if (group.stream().anyMatch(i -> orbTier(i) > 0))
                for (String id : group) {
                    boolean bound = false;
                    for (int i = 0; i < me.inventory.getContainerSize() && !bound; i++) {
                        ItemStack heldStack = me.inventory.getItem(i);
                        bound = !heldStack.isEmpty() && idOf(heldStack).equals(id) && orbBound(heldStack);
                    }
                    if (bound) { item = id; break; }
                }
            if (item == null) {
                if (builtHere || required) { fail("I need a " + group.get(0) + " for the " + label); return false; }
                continue;
            }
            // The carried stack itself, data and all: a bound blood orb installed as a plain
            // fresh orb would arrive unbound and the alchemy table would refuse every recipe.
            // An unbound copy may sit ahead of the bound one; take them all, put the rest back.
            var chunks = takeStacks(item, orbTier(item) > 0 ? count(item) : 1);
            if (chunks.isEmpty()) {
                if (builtHere || required) { fail("I need a " + item + " for the " + label); return false; }
                continue;
            }
            ItemStack stack = chunks.stream().filter(EntityBody::orbBound).findFirst().orElse(chunks.get(0));
            for (ItemStack chunk : chunks) if (chunk != stack) keepOrDrop(chunk);
            int in = 0;
            for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                in = Platform.insertThrough(level(), target, Compat.copyWithCount(stack, 1), side);
                if (in > 0) break;
            }
            if (in == 0) in = Platform.insert(level(), target, Compat.copyWithCount(stack, 1));
            if (in == 0 && level().getBlockEntity(target) instanceof net.minecraft.world.Container box)
                for (int i = box.getContainerSize() - 1; i >= 0 && in == 0; i--)
                    if (box.getItem(i).isEmpty() && box.canPlaceItem(i, stack)) {
                        box.setItem(i, stack); box.setChanged(); in = 1;
                    }
            // Some install slots refuse every handler and canPlaceItem alike (an Ender IO
            // capacitor): as a last resort use the last empty slot directly, where it lives.
            if (in == 0 && level().getBlockEntity(target) instanceof net.minecraft.world.Container box)
                for (int i = box.getContainerSize() - 1; i >= 0 && in == 0; i--)
                    if (box.getItem(i).isEmpty()) {
                        box.setItem(i, stack); box.setChanged(); in = 1;
                    }
            if (in == 0 && Compat.installSaved(level().getBlockEntity(target), item)) in = 1;
            if (in == 0) {
                keepOrDrop(stack);
                if (builtHere || required) { fail("the " + label + " took no " + item); return false; }
                continue;
            }
            if (trackOnStation) setupInstalls.add(item);
        }
        return true;
    }

    /** Turn a placed block's facing toward the station, for dynamos and rods that only work pointed at it. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private BlockState facingToward(BlockState state, BlockPos from, BlockPos to) {
        int dx = to.getX() - from.getX(), dy = to.getY() - from.getY(), dz = to.getZ() - from.getZ();
        net.minecraft.core.Direction dir = Math.abs(dx) >= Math.abs(dy) && Math.abs(dx) >= Math.abs(dz)
                ? dx > 0 ? net.minecraft.core.Direction.EAST : net.minecraft.core.Direction.WEST
                : Math.abs(dy) >= Math.abs(dz)
                ? dy > 0 ? net.minecraft.core.Direction.UP : net.minecraft.core.Direction.DOWN
                : dz > 0 ? net.minecraft.core.Direction.SOUTH : net.minecraft.core.Direction.NORTH;
        for (var prop : state.getProperties())
            if (prop.getName().equals("facing") && prop.getPossibleValues().contains(dir))
                return state.setValue((net.minecraft.world.level.block.state.properties.Property) prop, dir);
        return state;
    }

    /**
     * Nowhere to set a station down. In water there is no cell to dig out: swim for dry ground
     * first (segment run 50601127604: ordered the base kit while swimming in a flooded pocket,
     * every station craft failed in 40 ticks with "no room to set anything down here" and the
     * goal died before the swim-out recovery ever triggered). On land, dig out a space beside us.
     * True while still working on it; bounded, so a truly boxed-in spot still fails.
     */
    /** Nearest standable cell (solid floor, open feet/head, no fluid) with an
     *  adjacent cell a station can be set down on, within 24 blocks. */
    private BlockPos placeableStandCell() {
        BlockPos c = me.blockPosition(), best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-24, -4, -24), c.offset(24, 8, 24))) {
            double d = p.distSqr(c);
            if (d >= bd || d <= 2) continue;
            if (skipBlocked(p)) continue; // skipped stand/work cell, state unchanged: pick another (key was stand, skip recorded at stand+2)
            if (!open(p) || !open(p.above()) || !solid(p.below()) || unsafe(p)) continue;
            boolean beside = false;
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos q = p.relative(dir);
                if (open(q) && solid(q.below()) && !unsafe(q)) { beside = true; break; }
            }
            if (beside) { bd = d; best = p.immutable(); }
        }
        return best;
    }

    private boolean makeRoom() {
        // General mechanism first, whatever the terrain: goto the nearest
        // standable cell that has an adjacent placeable station cell, through
        // unified navigation (travelNav dig/stair/bridge/pillar). The water/land
        // heuristics below only swim-move-control or dig beside us; in a river
        // that never moved the mob and the craft failed x67 in a replan loop
        // (iron kit build run 51187920025, pos -198,62,-58 inWater nav idle).
        if (me.isInWater() && scaffoldItem() != null) {
            for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos side = me.blockPosition().relative(d);
                if (scaffold.contains(side) && solid(side) && open(side.above())) {
                    me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY() + 1, side.getZ() + 0.5, 1.0);
                    if (me.horizontalCollision || me.getY() < side.getY() + 0.9) me.getJumpControl().jump();
                    noteProgress(); return true;
                }
                if (level().getBlockState(side).canBeReplaced() && mayChange(side)
                        && placeScaffold(side, scaffoldItem())) { noteProgress(); return true; }
            }
        }
        BlockPos stand = placeableStandCell();
        if (stand != null && me.blockPosition().distSqr(stand) > 2 && roomTries <= 600) { // then platform/dry fallthrough
            if (++roomTries > 2400) {
                roomTries = 0;
                fail("there's no room to set anything down here");
                return false;
            }
            noteProgress();
            event("craft", "makeRoom", "goto-placeable", stand,
                    "from " + me.blockPosition().toShortString() + " inWater=" + me.isInWater() + " tries=" + roomTries);
            travelNav(stand);
            return true;
        }
        if (me.isInWater() || !level().getFluidState(me.blockPosition()).isEmpty()) {
            BlockPos dry = nearestDrySpot();
            if (dry != null) {
                if (++roomTries > 1200) {
                    roomTries = 0;
                    fail("there's no room to set anything down here");
                    return false;
                }
                noteProgress(); // bounded above; swimming to shore is the work, not being stuck
                // Dry ground exists on paper but cannot be reached from this pool
                // (lush-cave water, diamond gear run 50939837490: escape placed and
                // mined the same dirt steps in the water for the whole cap). Make
                // dry ground: a scaffold platform at the surface to stand and set
                // the station on, the way a player bridges a cave pool.
                if (roomTries > 260 && scaffoldItem() != null) {
                    // Platform already beside us: climb onto it and set the station
                    // down from dry feet, instead of placing/mining more dirt.
                    for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                        BlockPos side = me.blockPosition().relative(d);
                        if (scaffold.contains(side) && solid(side) && open(side.above())) {
                            me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY() + 1, side.getZ() + 0.5, 1.0);
                            if (me.horizontalCollision || me.getY() < side.getY() + 0.9) me.getJumpControl().jump();
                            return true;
                        }
                    }
                    BlockPos side = me.blockPosition().relative(pdir);
                    if (level().getBlockState(side).canBeReplaced() && mayChange(side)) {
                        event("craft", "makeRoom", "platform", side, "unreachable dry spot " + dry.toShortString());
                        placeScaffold(side, scaffoldItem());
                        return true;
                    }
                    pdir = pdir.getClockWise();
                }
                travelNav(dry); // goto dry cell through unified navigation (swim/exit/dig)
                return true;
            }
        }
        // One-cell platform over water: extend it so a station cell exists beside us.
        if (scaffoldItem() != null) for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos q = me.blockPosition().relative(d);
            if (open(q) && level().getBlockState(q.below()).canBeReplaced() && mayChange(q.below())) {
                if (placeScaffold(q.below(), scaffoldItem())) { noteProgress(); return true; }
            }
        }
        BlockPos side = me.blockPosition().relative(pdir);
        BlockState s = level().getBlockState(side);
        if (s.isAir() || unsafe(side) || s.getDestroySpeed(level(), side) < 0 || !level().getBlockState(side.below()).isSolid()) {
            if (relocateForRoom()) return true;
            pdir = pdir.getClockWise();
            // No diggable side cell (a shaft/slope: air with air under it): failing the
            // craft in 40 ticks killed shield+bucket in the iron segment (run 50666762375).
            // Head for flat dry ground / up out first, bounded like the swim-out above.
            if (++roomTries > 1200) {
                roomTries = 0;
                fail("there's no room to set anything down here");
                return false;
            }
            if (roomTries > 8) {
                noteProgress();
                if (below(4) && ascend()) return true;
                BlockPos dry = nearestDrySpot();
                if (dry != null && dry.distSqr(me.blockPosition()) > 2) travelNav(dry);
            }
            return true;
        }
        roomTries = 0;
        roomTarget = null;
        mineCell(side);
        return true;
    }

    private int roomTries;
    private BlockPos roomTarget;
    private int roomUntil, roomCooldownUntil;

    /** Head for the nearest dry standing cell that has somewhere beside it to set a station down. */
    private boolean relocateForRoom() {
        if (roomTarget != null && me.tickCount > roomUntil) {
            roomTarget = null; // gave it long enough; don't pick the same unreachable spot again at once
            roomCooldownUntil = me.tickCount + 200;
            return false;
        }
        if (roomTarget == null) {
            if (me.tickCount < roomCooldownUntil) return false;
            BlockPos c = me.blockPosition();
            BlockPos best = null;
            double bestDist = Double.MAX_VALUE;
            for (int dx = -12; dx <= 12; dx++) for (int dy = -2; dy <= 3; dy++) for (int dz = -12; dz <= 12; dz++) {
                BlockPos p = c.offset(dx, dy, dz);
                if (!level().getBlockState(p).isAir() || !level().getBlockState(p.above()).isAir()
                        || !level().getBlockState(p.below()).isSolid() || unsafe(p)) continue;
                boolean beside = false;
                for (int bx = -2; bx <= 2 && !beside; bx++) for (int bz = -2; bz <= 2; bz++) {
                    if (bx == 0 && bz == 0) continue;
                    BlockPos q = p.offset(bx, 0, bz);
                    beside = level().getBlockState(q).isAir() && level().getBlockState(q.below()).isSolid() && !unsafe(q);
                }
                if (!beside) continue;
                double d = p.distSqr(c);
                if (d > 4 && d < bestDist) { bestDist = d; best = p.immutable(); }
            }
            if (best == null) return false;
            roomTarget = best;
            roomUntil = me.tickCount + 600;
            dbg("no room to set anything down here: heading for dry ground at " + best.toShortString());
        }
        if (me.blockPosition().distSqr(roomTarget) <= 4) { roomTarget = null; return false; }
        travelNav(roomTarget);
        return true;
    }
    private Set<String> nearby = Set.of();
    private int nearbyUntil;

    private boolean derivedRecipeTypes;

    /**
     * Recipe types no adapter pack declares get their station derived from registry
     * data once (AdapterRegistry.deriveRecipeTypes): a block-entity block in the
     * type's namespace naming the process. Derived types then plan and execute as
     * standing machines; types with no unambiguous station stay unsupported and are
     * named by planner explain. Runs before the first station scan so the derived
     * stations are scanned for like declared ones.
     */
    private void deriveRecipeTypesOnce() {
        if (derivedRecipeTypes || KnowledgeLoader.SEEN_TYPES.isEmpty()) return;
        derivedRecipeTypes = true;
        List<String> blockEntityBlocks = new ArrayList<>();
        for (Block block : BuiltInRegistries.BLOCK)
            if (block.defaultBlockState().hasBlockEntity())
                blockEntityBlocks.add(BuiltInRegistries.BLOCK.getKey(block).toString());
        var derived = KnowledgeLoader.ADAPTERS.deriveRecipeTypes(KnowledgeLoader.SEEN_TYPES, blockEntityBlocks);
        if (!derived.isEmpty()) dbg("derived recipe-type stations from registry data: " + derived);
        var uncovered = KnowledgeLoader.ADAPTERS.uncovered(KnowledgeLoader.SEEN_TYPES);
        if (!uncovered.isEmpty()) dbg("recipe types with no derived or declared station: " + uncovered);
    }

    @Override
    public Set<String> nearbyStations() {
        deriveRecipeTypesOnce();
        if (me.tickCount < nearbyUntil || nearbyUntil > 0 && !Budget.heavy(level())) return nearby;
        nearbyUntil = me.tickCount + 100;
        // one pass over the surroundings for every station any adapter knows about
        Map<Block, String> stations = new HashMap<>();
        stations.put(net.minecraft.world.level.block.Blocks.CRAFTING_TABLE, "minecraft:crafting_table");
        for (String id : KnowledgeLoader.ADAPTERS.stations()) if (!id.contains("|") && BuiltInRegistries.BLOCK.containsKey(Compat.id(id))) stations.put(BuiltInRegistries.BLOCK.get(Compat.id(id)), id);
        // Interaction stations (enchanting table, anvil, grindstone, brewing stand) are
        // declared prerequisites, scanned standing so the brain need not obtain one.
        for (String id : KnowledgeLoader.ADAPTERS.interactionStations()) if (BuiltInRegistries.BLOCK.containsKey(Compat.id(id))) stations.put(BuiltInRegistries.BLOCK.get(Compat.id(id)), id);
        for (var alias : KnowledgeLoader.ADAPTERS.stationAliases().entrySet())
            if (BuiltInRegistries.BLOCK.containsKey(Compat.id(alias.getKey())))
                stations.put(BuiltInRegistries.BLOCK.get(Compat.id(alias.getKey())), alias.getValue());
        Set<String> found = new HashSet<>();
        BlockPos c = me.blockPosition();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -SCAN_RADIUS; x <= SCAN_RADIUS; x++) for (int y = -SCAN_RADIUS / 2; y <= SCAN_RADIUS; y++) for (int z = -SCAN_RADIUS; z <= SCAN_RADIUS; z++) { // upward scan: visible target on slope/pillar 11-16 above start (nav seeds 2,3,6)
            String id = stations.get(level().getBlockState(m.set(c.getX() + x, c.getY() + y, c.getZ() + z)).getBlock());
            // One sensing rule: visible only. A station hidden behind its own
            // machine is remembered via its STATION POI below, not x-rayed.
            if (id != null && !found.contains(id) && visible(m)) {
                found.add(id);
                // A seen interaction station is remembered, so enchanting still finds
                // its table after walking around the bookshelf ring that occludes it.
                if (KnowledgeLoader.ADAPTERS.interactionStations().contains(id))
                    registerPoi(dev.playertwo.core.work.Pois.Kind.STATION, id, m.immutable(), 8, "");
            }
        }
        for (var poi : WorldData.get(level().getServer()).pois(me.ownerId())
                .ofKind(dev.playertwo.core.work.Pois.Kind.STATION)) {
            if (!poi.at().dim().equals(dimensionId()) || found.contains(poi.name())) continue;
            BlockPos at = WorldData.pos(poi.at());
            if (at.distSqr(c) <= (double) SCAN_RADIUS * SCAN_RADIUS && level().hasChunkAt(at)
                    && BuiltInRegistries.BLOCK.getKey(level().getBlockState(at).getBlock()).toString().equals(poi.name()))
                found.add(poi.name());
        }
        if (found.contains("bloodmagic:altar") && BuiltInRegistries.BLOCK.containsKey(Compat.id("bloodmagic:altar"))) {
            BlockPos altar = findStation(BuiltInRegistries.BLOCK.get(Compat.id("bloodmagic:altar")));
            if (altar != null) {
                found.add("bloodmagic:altar@" + bloodAltarTier(altar));
                found.add("bloodmagic:altar|level=" + bloodAltarTier(altar));
            }
        }
        // A standing ore laser base's fitted lens, so the planner credits it as the
        // recipe's catalyst instead of demanding a carried spare (run 51145586092).
        if (found.contains("industrialforegoing:ore_laser_base")
                && BuiltInRegistries.BLOCK.containsKey(Compat.id("industrialforegoing:ore_laser_base"))) {
            BlockPos base = findStation(BuiltInRegistries.BLOCK.get(Compat.id("industrialforegoing:ore_laser_base")));
            String lens = fittedLens(base);
            if (lens != null) {
                found.add("industrialforegoing:ore_laser_base|lens=" + lens);
                found.add("industrialforegoing:ore_laser_base|fitted=" + lens);
            }
        }
        // Standing heat-tiered casing (a blast furnace): report the heat its casing
        // actually reaches, so a too-cold furnace plans an in-place upgrade and a hot
        // one plans no gathering at all.
        for (var e : KnowledgeLoader.ADAPTERS.heatSetups().entrySet()) {
            if (!found.contains(e.getKey()) || !BuiltInRegistries.BLOCK.containsKey(Compat.id(e.getKey()))) continue;
            BlockPos at = findStation(BuiltInRegistries.BLOCK.get(Compat.id(e.getKey())));
            if (at == null) continue;
            BlockPos held = station;
            station = at;
            int heat = standingCasingHeat(e.getValue());
            station = held;
            if (heat >= 0) found.add(e.getKey() + "|heat=" + heat);
        }
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-10, -4, -10), c.offset(10, 5, 10))) {
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).getPath().endsWith("faucet")) continue;
            String below = KnowledgeLoader.ADAPTERS.stationAlias(BuiltInRegistries.BLOCK.getKey(level().getBlockState(p.below()).getBlock()).toString());
            for (String fluid : feeding(p)) found.add(dev.playertwo.core.adapter.AdapterRegistry.castingStation(below, fluid));
            if (smeltery().behind(p) != null) found.add(dev.playertwo.core.adapter.AdapterRegistry.smelteryStation(below));
            if (smeltery().beside(p, KnowledgeLoader.ADAPTERS.melters()) != null)
                found.add(dev.playertwo.core.adapter.AdapterRegistry.melterStation(below));
            if (smeltery().beside(p, KnowledgeLoader.ADAPTERS.alloyers()) != null)
                found.add(dev.playertwo.core.adapter.AdapterRegistry.alloyerStation(below));
        }
        // Synthetic standing entries for the planner's mana supply decisions: pools
        // already charged enough for a portal opening / a terrasteel, and an alfheim
        // portal with endoflames generating into both pylon pools. A standing station
        // with none of these gets a supply line planned instead of a dry-pool craft.
        long poolTotal = 0;
        BlockPos portal = null;
        boolean flowerWest = false, flowerEast = false;
        for (BlockPos q : BlockPos.betweenClosed(c.offset(-SCAN_RADIUS, -4, -SCAN_RADIUS),
                c.offset(SCAN_RADIUS, 5, SCAN_RADIUS))) {
            if (!level().hasChunkAt(q)) continue;
            String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString();
            if (id.equals("botania:mana_pool")) poolTotal += Math.max(0, manaAt(q));
            else if (id.equals("botania:alfheim_portal") && portal == null) portal = q.immutable();
        }
        boolean poolsBoth = false;
        if (portal != null) {
            for (BlockPos f : endoflamesNear(portal)) {
                if (f.getX() < portal.getX()) flowerWest = true;
                if (f.getX() > portal.getX()) flowerEast = true;
            }
            // Both pylon pools standing at the layout cells: a portal core with one
            // pool missing is not supplied however many flowers stand by it.
            poolsBoth = true;
            for (int dx : new int[]{-4, 4}) {
                String pool = BuiltInRegistries.BLOCK.getKey(
                        level().getBlockState(portal.offset(dx, 0, 0)).getBlock()).toString();
                String pylon = BuiltInRegistries.BLOCK.getKey(
                        level().getBlockState(portal.offset(dx, 1, 0)).getBlock()).toString();
                if (!pool.equals("botania:mana_pool") || !pylon.equals("botania:natura_pylon"))
                    poolsBoth = false;
            }
        }
        if (poolTotal >= dev.playertwo.core.blueprint.Blueprints.ALFHEIM_OPEN_MANA) found.add("botania:mana_200k");
        if (poolTotal >= dev.playertwo.core.blueprint.Blueprints.TERRASTEEL_MANA) found.add("botania:mana_500k");
        // Generic charge credit (readiness "charge"): stored mana the planner can
        // subtract from a pool-scale craft's gathered charcoal.
        if (poolTotal > 0) {
            found.add("botania:terra_plate|charge=" + poolTotal);
            found.add("botania:alfheim_portal|charge=" + poolTotal);
        }
        if (poolsBoth) found.add("botania:alfheim_pools");
        if (poolsBoth) found.add("alfheim mana supply complete");
        if (poolsBoth && flowerWest && flowerEast) found.add("botania:alfheim_supplied");
        return nearby = found;
    }

    /** Set a carried block down at an exact cell (bookshelf ring cells); false if blocked/unchangeable. */
    boolean placeBlockAt(BlockPos p, String itemId) {
        if (!level().getBlockState(p).isAir() || count(itemId) == 0) return false;
        if (!placeCell(p, itemId, null)) return false;
        placedStations.put(p.immutable(), itemId);
        return true;
    }

    BlockPos placeStation(Block block, String itemId) {
        // Nearest dry cell with solid ground under it, a little up/down a slope as well as
        // beside us: on a bank or in the shallows the same-height ring can be all water or
        // all hillside while a usable cell stands a block higher (the caller walks to it).
        BlockPos base = me.blockPosition(), best = null;
        double bestD = Double.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -3; dz <= 3; dz++) {
            BlockPos p = base.offset(dx, dy, dz);
            if (dx == 0 && dz == 0 && dy == 0) continue;
            if (!level().getBlockState(p).isAir() || !level().getBlockState(p.below()).isSolid() || !mayChange(p)) continue;
            if (new net.minecraft.world.phys.AABB(p).intersects(me.getBoundingBox())) continue;
            // Only where it can be used from here: a station set down out of reach on a slope
            // cell can be impossible to walk back to (see walkTo).
            if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(p)) > REACH_SQ) continue;
            double d = p.distSqr(base) + Math.abs(dy) * 2;
            if (d < bestD) { bestD = d; best = p.immutable(); }
        }
        if (best == null) return null;
        level().setBlock(best, block.defaultBlockState(), 3);
        removeItems(itemId, 1);
        placedStations.put(best, itemId);
        nearbyUntil = 0; // otherwise a plan made now would craft a second one
        roomTries = 0;
        return best;
    }
}
