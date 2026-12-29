package dev.playertwo.mc.category.placing;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.mc.Compat;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.WorldData;
import dev.playertwo.mc.category.communication.Reporter;
import dev.playertwo.mc.category.perception.Memory;
import dev.playertwo.mc.category.perception.Recognition;
import dev.playertwo.mc.category.perception.Sight;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Placing category owner: block placement, scaffolding and teardown, multi-block
 * build anchoring/execution, shelter siting, station setup and room clearing.
 * Extracted from EntityBody with behaviour frozen.
 */
public final class Placer {
    private static final double REACH_SQ = 3.6 * 3.6;

    private final CompanionEntity me;
    private final Reporter reporter;
    private final Sight sight;
    private final Memory memory;
    private final PlacingHost host;
    /** Cells whose approach wedged recently; another cell is tried first, this one again later. */
    private final Map<BlockPos, Integer> buildSkipUntil = new HashMap<>();
    /** Last remaining count seen while the site was loaded; gathering may take it out of loaded chunks. */
    private Map<String, Integer> buildRemainingCache = Map.of();
    /** Clicks spent on one AE2 part cell, so a part AE2 refuses fails by name instead of looping. */
    private final Map<String, Integer> ae2PartAttempts = new HashMap<>();
    /** Stations we set down ourselves; picked back up when the job ends so a worker leaves nothing behind. */
    final Map<BlockPos, String> placedStations = new HashMap<>();
    public void removePlacedStation(BlockPos at) { placedStations.remove(at); }

    // ---- Placing-owned runtime state ----
    private BlockPos scaffoldTarget;
    private double scaffoldBestDist;
    private java.util.Set<BlockPos> teardownTargets;
    private int scaffoldProgressTick;

    private BlockPos buildTarget, buildExitTarget;
    private final java.util.Set<BlockPos> badShelterAnchors = new java.util.HashSet<>();
    private boolean buildUnderground, buildDeposited;
    private BlockPos buildPrepTarget;
    private int buildIdleTicks, buildExitTicks, buildNoPlaceTicks, buildTargetTicks, buildPrepIdleTicks, buildDepositTicks;
    private double buildPrepBestDist = Double.MAX_VALUE;
    private int buildFormAttempts;
    private String formVerifiedFor;
    private int buildSidesteps;
    private double buildBestDist = Double.MAX_VALUE;
    private String sideConfigFor;
    private int portalFluidPlugs;

    private BlockPos pairedCell;
    private final List<String> setupInstalls = new ArrayList<>();

    private int roomTries;
    private BlockPos roomTarget;
    private int roomUntil, roomCooldownUntil;

    public Placer(CompanionEntity me, Reporter reporter, Sight sight, Memory memory, PlacingHost host) {
        this.me = me;
        this.reporter = reporter;
        this.sight = sight;
        this.memory = memory;
        this.host = host;
    }

    private ServerLevel level() { return (ServerLevel) me.level(); }

    public Status place(String item) {
        if (host.count(item) == 0) { reporter.fail("I have no " + item + " to place"); return Status.FAILED; }
        BlockPos base = me.blockPosition();
        java.util.List<BlockPos> cells = new java.util.ArrayList<>();
        for (int dx = -3; dx <= 3; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -3; dz <= 3; dz++) {
            BlockPos q = base.offset(dx, dy, dz);
            if (!level().getBlockState(q).canBeReplaced() || !level().getFluidState(q).isEmpty()) continue;
            if (!level().getBlockState(q.below()).isSolid() || !level().getFluidState(q.below()).isEmpty()) continue;
            if (!host.mayChange(q) || new net.minecraft.world.phys.AABB(q).intersects(me.getBoundingBox())) continue;
            if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(q)) > REACH_SQ) continue;
            cells.add(q.immutable());
        }
        cells.sort(java.util.Comparator.comparingDouble(q -> q.distSqr(base) + Math.abs(q.getY() - base.getY()) * 2));
        for (BlockPos q : cells) if (placeCell(q, item, null)) {
            reporter.event("place", "placeNearby", "placed", q, item + " on dry reachable cell");
            return Status.SUCCESS;
        }
        reporter.fail("no dry reachable cell to place " + item);
        return Status.FAILED;
    }

    public boolean placeCell(BlockPos pos, String item, String stateSpec) {
        return placeCell(pos, item, stateSpec, true);
    }

    public boolean placeCell(BlockPos pos, String item, String stateSpec, boolean allowSupport) {
        if (item == null || !host.mayChange(pos)) { reporter.fail("I'm not allowed to place at " + pos.toShortString()); return false; }
        var itemObj = BuiltInRegistries.ITEM.get(Compat.id(item));
        Block block = itemObj instanceof net.minecraft.world.item.BlockItem bi ? bi.getBlock()
                : BuiltInRegistries.BLOCK.get(Compat.id(item));
        if (block == net.minecraft.world.level.block.Blocks.AIR) {
            reporter.fail(item + " isn't a block I can place"); return false;
        }
        BlockState wanted = stateSpec == null || stateSpec.isEmpty()
                ? block.defaultBlockState() : withState(block.defaultBlockState(), stateSpec);
        BlockState state = Recognition.survivableState(level(), pos, wanted);
        if (state == null && allowSupport) {
            String support = host.scaffoldItem();
            BlockPos below = pos.below();
            if (support != null && !support.equals(item)
                    && level().getBlockState(below).canBeReplaced()
                    && !me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(below))
                    && placeCell(below, support, null, false)) {
                host.scaffold().push(below.immutable());
                host.scaffoldJob(host.jobKey());
                reporter.event("place", "placeCell", "support", below, support + " under " + item);
                state = Recognition.survivableState(level(), pos, wanted);
            }
        }
        if (state == null) {
            reporter.fail(item + " needs support I can't give it at " + pos.toShortString());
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
            reporter.fail(item + " needs the cell at " + second.toShortString() + " too");
            return false;
        }
        level().setBlock(pos, state, 3);
        if (second != null) level().setBlock(second, secondState, 3);
        if (level().getBlockState(pos).getBlock() != block) {
            reporter.fail(item + " wouldn't stay placed at " + pos.toShortString());
            return false;
        }
        host.removeItems(item, 1);
        reporter.event("place", "placeCell", "placed", pos, item + " " + level().getBlockState(pos));
        return true;
    }

    public boolean placeScaffold(BlockPos pos, String id) {
        if (id == null || !host.mayChange(pos)) return false;
        // Never place into our own body: a pillar step placed at the head cell suffocated
        // the companion (inWall deaths, diamond run 50709466018).
        if (me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(pos))) return false;
        if (!placeCell(pos, id, null, false)) return false;
        reporter.dbg("scaffold: placed " + id + " at " + pos.toShortString());
        host.scaffold().push(pos.immutable());
        host.scaffoldJob(host.jobKey());
        return true;
    }

    public Status tearDownScaffold() {
        // Stale snapshot (scaffold cleared by escape/teleport since): start fresh.
        if (teardownTargets != null && host.scaffold().stream().noneMatch(teardownTargets::contains)) teardownTargets = null;
        if (teardownTargets == null) teardownTargets = new java.util.HashSet<>(host.scaffold());
        while (!host.scaffold().isEmpty()) {
            BlockPos top = host.scaffold().peek();
            if (!teardownTargets.contains(top)) {
                // Placed by navigation during this teardown (approach floor
                // to reach the stair top): transit infrastructure. Set it
                // aside abandoned; mining it reverted the top and approach
                // re-placed it, x7840 (segment 51425012327).
                host.scaffold().pop(); host.transitScaffold().add(top); continue;
            }
            if (host.skipBlocked(top)) {
                // Approach to this scaffold wedged and was skipped: abandon
                // it like other unreachable scaffold instead of re-approaching
                // unchanged after every skip (x52, segment 51425012327).
                reporter.dbg("scaffold: abandoning skip-blocked " + top.toShortString() + ", teardown moves on");
                host.scaffold().pop(); teardownTargets.remove(top); scaffoldTarget = null; continue;
            }
            if (!Recognition.isScaffoldBlock(level(), me.blockPosition(), BuiltInRegistries.BLOCK.getKey(level().getBlockState(top).getBlock()).toString())) { host.scaffold().pop(); teardownTargets.remove(top); continue; }
            // Never mine the support directly under the body: teardown after exact
            // arrival dropped the companion one cell short of the reached target.
            if (top.equals(me.blockPosition().below())) { host.scaffold().pop(); host.transitScaffold().add(top); teardownTargets.remove(top); continue; }
            // Station platform beside a pillar (stair-down pillar craft): makeRoom
            // places cobble at the adjacent feet-1 cell, then stationCraft tears
            // scaffold down before placing the station, and makeRoom places it
            // again. Leave that platform so the station can be set on it.
            BlockPos feet = me.blockPosition();
            if (top.getY() == feet.getY() - 1 && Math.abs(top.getX() - feet.getX()) + Math.abs(top.getZ() - feet.getZ()) == 1
                    && level().getBlockState(top.above()).isAir()) {
                reporter.dbg("scaffold: keeping station platform " + top.toShortString());
                host.scaffold().pop(); teardownTargets.remove(top); scaffoldTarget = null; continue;
            }
            if (top.distSqr(me.blockPosition()) > 24 * 24) { host.scaffold().clear(); teardownTargets = null; scaffoldTarget = null; return Status.SUCCESS; }
            // Already descended / fell off: scaffold far above a grounded body is
            // abandoned, never reclimbed to recover. Reclimb goto placements reset
            // the unreachable-pop timer below and looped place/mine at ground
            // level, blocking the goal for >6000 ticks (dragon run 51297137492:
            // stage3 teardown of cage-height scaffold from y64, mining air x1512).
            if (me.onGround() && top.getY() > me.getY() + 4
                    && !host.scaffold().contains(BlockPos.containing(me.getX(), me.getY() - 0.5, me.getZ()))) {
                reporter.dbg("scaffold: abandoning " + top.toShortString() + " above grounded body, teardown does not block goal");
                host.scaffold().pop(); teardownTargets.remove(top); scaffoldTarget = null; continue;
            }
            Vec3 c = Vec3.atCenterOf(top);
            double dist = me.getEyePosition().distanceToSqr(c);
            if (dist > REACH_SQ) {
                if (!top.equals(scaffoldTarget) || dist < scaffoldBestDist - 0.25) {
                    scaffoldTarget = top; scaffoldBestDist = dist; scaffoldProgressTick = me.tickCount;
                } else if (me.tickCount - scaffoldProgressTick > 60) {
                    host.scaffold().pop(); teardownTargets.remove(top); scaffoldTarget = null; continue; // out of reach (e.g. fell off the pillar)
                }
                host.gotoWithinReach(top);
                return Status.RUNNING;
            }
            scaffoldTarget = null;
            me.getNavigation().stop();
            // Never dig the end of a bridge from on top of it: step back first.
            if (top.equals(BlockPos.containing(me.getX(), me.getY() - 0.5, me.getZ())) && host.open(top.below()) && host.open(top.below(2)) && host.open(top.below(3))) {
                boolean stepped = false;
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    BlockPos back = top.relative(dir);
                    // Same-level landing, or step up onto a solid block beside
                    // the scaffold (the platform the bridge started from).
                    if (!host.open(back) && host.open(back.above()) && host.open(back.above(2))) {
                        me.getMoveControl().setWantedPosition(back.getX() + 0.5, back.getY() + 1, back.getZ() + 0.5, 0.6);
                    } else if (!host.open(back.above()) && host.open(back.above(2)) && host.open(back.above(3))) {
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
                host.scaffold().pop(); teardownTargets.remove(top);
                continue;
            }
            if (host.mineCell(top)) { host.scaffold().pop(); teardownTargets.remove(top); }
            return Status.RUNNING;
        }
        scaffoldTarget = null;
        teardownTargets = null;
        return Status.SUCCESS;
    }

    public static String buildKey(Goal.Build b) {
        StringBuilder k = new StringBuilder(b.name());
        for (Goal.Placement pl : b.placements()) {
            if (pl.optional()) continue;
            k.append('|').append(pl.x()).append(',').append(pl.y()).append(',').append(pl.z()).append(pl.exact() ? "!" : "").append(pl.state());
        }
        if (b.finish() != null) k.append("|form:").append(b.finish().formed());
        return k.toString();
    }

    public int blockedCells(Goal.Build build, BlockPos anchor) {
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

    public void beginBuild(Goal.Build build) {
        host.buildAnchor(me.blockPosition());
        var construction = WorldData.get(level().getServer()).pois(me.dataOwner())
                .named(dev.playertwo.core.work.Pois.Kind.CONSTRUCTION, build.name());
        if (construction.isPresent() && construction.get().assigned()
                && construction.get().at().dim().equals(host.dimensionId()))
            host.buildAnchor(WorldData.pos(construction.get().at()));
        buildUnderground = false;
        portalFluidPlugs = 0;
        if (build.name().equals("shelter")) chooseShelterSite();
        else if (build.name().equals("portal frame")) choosePortalSite();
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
            BlockPos at = sight.nearestBlock(supplyAnchor);
            if (at != null) host.buildAnchor(at);
            else reporter.dbg("build " + build.name() + ": no standing " + supplyAnchor + " to anchor on");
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
            BlockPos standing = host.findStation(BuiltInRegistries.BLOCK.get(Compat.id(pl.item())));
            if (standing != null && !standing.equals(host.buildAnchor())) {
                // Only in place when the layout is not already complete there or the
                // companion is not already standing on the centre cell.
                boolean complete = build.placements().stream().allMatch(q ->
                        buildCellDone(standing.offset(q.x(), q.y(), q.z()), q));
                if (!complete) {
                    host.buildAnchor(standing.immutable());
                    reporter.dbg("build " + build.name() + ": anchoring on standing " + pl.item()
                            + " at " + host.buildAnchor().toShortString() + " to complete it in place");
                }
            }
        }
        // A chained build anchors where the companion stands, which may be inside the
        // structure it just used (a smeltery ordered after casting its controller in the
        // melter beside it): shift to the nearest clear ground instead of failing on the
        // first occupied cell. Only when the standing spot is actually blocked.
        if (host.buildAnchor().equals(me.blockPosition()) && blockedCells(build, host.buildAnchor()) > 0) {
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
                reporter.dbg("build " + build.name() + ": standing spot blocked, anchoring at clear ground " + best.toShortString());
                host.buildAnchor(best.immutable());
            }
        }
        memory.registerPoi(build.name().equals("shelter") ? dev.playertwo.core.work.Pois.Kind.BASE
                : dev.playertwo.core.work.Pois.Kind.CONSTRUCTION, build.name(), host.buildAnchor(), 24, "");
        host.buildAnchorKey(buildKey(build));
        buildTarget = null; buildIdleTicks = 0; buildExitTicks = 0; buildNoPlaceTicks = 0; buildTargetTicks = 0; buildBestDist = Double.MAX_VALUE;
        buildPrepTarget = null; buildPrepIdleTicks = 0; buildPrepBestDist = Double.MAX_VALUE;
        buildDeposited = false; buildDepositTicks = 0;
        buildSkipUntil.clear(); host.clearApproach("build reset");
        buildTarget = null; buildIdleTicks = 0; buildExitTicks = 0; buildFormAttempts = 0; buildSidesteps = 0; buildBestDist = Double.MAX_VALUE;
        buildRemainingCache = Map.of();
        host.sparkAttempts(0);
        reporter.event("build", "beginBuild", build.name().equals("shelter") && !badShelterAnchors.isEmpty() ? "re-site" : "anchor",
                host.buildAnchor(), build.name() + (build.name().equals("shelter")
                        ? buildUnderground ? " underground site" : " dry ground site" : "")
                        + " placements=" + build.placements().size()
                        + (badShelterAnchors.isEmpty() ? "" : " badAnchors=" + badShelterAnchors));
        reporter.dbg("build " + build.name() + " anchored at " + host.buildAnchor().toShortString()
                + (build.name().equals("shelter") ? buildUnderground ? " (underground site)" : " (dry ground site)" : "")
                + " (" + build.placements().size() + " blocks)");
    }

    public void chooseShelterSite() {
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
        if (best != null && bestScore < 260) { host.buildAnchor(best); buildUnderground = false; return; }
        best = null; bestScore = Double.MAX_VALUE;
        for (int dy : new int[] {0, -1, -2, -3, -4, 1, 2})
            for (int dx = -8; dx <= 8; dx++) for (int dz = -8; dz <= 8; dz++) {
                BlockPos candidate = here.offset(dx, dy, dz);
                if (!level().hasChunkAt(candidate)) continue;
                double score = shelterSiteScore(candidate, true);
                if (score >= 0 && score < bestScore) { bestScore = score; best = candidate; }
            }
        if (best != null) { host.buildAnchor(best); buildUnderground = true; }
    }

    public double shelterSiteScore(BlockPos anchor, boolean underground) {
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
                if (!host.mayBreak(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString())) return -1;
                if (st.is(BlockTags.LOGS) || st.is(BlockTags.LEAVES)) score += 3; // chop/clear as required
                else if (interior || doorway) score += 2; // dig the room out / level the bump
            }
        }
        return score;
    }

    public List<BlockPos> shelterPrepCells() {
        List<BlockPos> out = new ArrayList<>();
        BlockPos chest = host.buildAnchor().offset(-1, 0, -1);
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int dy = -1; dy <= 2; dy++) {
            BlockPos cell = host.buildAnchor().offset(dx, dy, dz);
            if (!level().hasChunkAt(cell) || cell.equals(chest) && level().getBlockEntity(cell) != null) continue;
            BlockState st = level().getBlockState(cell);
            if (st.isAir() || !st.getFluidState().isEmpty()) continue;
            boolean interior = Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && dy >= 0 && dy <= 1;
            boolean doorway = dx == 0 && dz == 2 && dy >= 0 && dy <= 1;
            boolean tree = st.is(BlockTags.LOGS) || st.is(BlockTags.LEAVES);
            if ((tree || (interior || doorway) && !st.getCollisionShape(level(), cell).isEmpty()) && host.removable(cell))
                out.add(cell.immutable());
        }
        out.sort(Comparator.comparingDouble(p -> me.getEyePosition().distanceToSqr(Vec3.atCenterOf(p))));
        return out;
    }

    public List<BlockPos> portalPrepCells() {
        List<BlockPos> out = new ArrayList<>();
        BlockPos anchor = host.buildAnchor();
        boolean hasApproach = false;
        for (int dz : new int[] { -1, 1 }) {
            for (int dx = 0; dx <= 1; dx++) {
                BlockPos s = anchor.offset(dx, 0, dz);
                if (level().hasChunkAt(s) && host.open(s) && host.open(s.above())
                        && !level().getBlockState(s.below()).getCollisionShape(level(), s.below()).isEmpty()) {
                    hasApproach = true;
                    break;
                }
            }
            if (hasApproach) break;
        }
        for (int dy = 0; dy <= 2; dy++) {
            for (int dx = 0; dx <= 1; dx++) {
                BlockPos cell = anchor.offset(dx, dy, 0);
                if (!level().hasChunkAt(cell)) continue;
                BlockState st = level().getBlockState(cell);
                if (!st.isAir() && st.getFluidState().isEmpty() && host.removable(cell)) out.add(cell.immutable());
            }
        }
        if (!hasApproach) {
            for (int dy = 0; dy <= 1; dy++) {
                BlockPos cell = anchor.offset(0, dy, -1);
                if (!level().hasChunkAt(cell)) continue;
                BlockState st = level().getBlockState(cell);
                if (!st.isAir() && st.getFluidState().isEmpty() && host.removable(cell)) out.add(cell.immutable());
            }
        }
        out.sort(Comparator.comparingDouble(p -> me.getEyePosition().distanceToSqr(Vec3.atCenterOf(p))));
        return out;
    }

    /**
     * Keep a dry, non-fluid standing spot on flat ground; when standing in water, in lava,
     * bedrock-blocked, or underground under an open sky, relocate to the best dry open site.
     */
    public void choosePortalSite() {
        BlockPos cur = host.buildAnchor();
        if (portalFrameHasObsidian(cur)) return;
        boolean underground = host.below(8) && !level().dimensionType().hasCeiling();
        if (!underground && portalSiteScore(cur) >= 0 && !portalInteriorHasObstacles(cur)) return;
        BlockPos here = me.blockPosition();
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        if (!level().dimensionType().hasCeiling()) {
            for (int dx = -16; dx <= 16; dx++) for (int dz = -16; dz <= 16; dz++) {
                if (dx * dx + dz * dz > 16 * 16) continue;
                int x = here.getX() + dx, z = here.getZ() + dz;
                if (!level().hasChunkAt(new BlockPos(x, here.getY(), z))) continue;
                int y = level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                if (Math.abs(y - here.getY()) > 48) continue;
                BlockPos cand = new BlockPos(x, y, z);
                double score = portalSiteScore(cand);
                if (score >= 0 && score < bestScore) { bestScore = score; best = cand; }
            }
            if (best != null) {
                reporter.dbg("build portal frame: choosing dry surface site " + best.toShortString());
                host.buildAnchor(best);
                return;
            }
        }
        for (int dy : new int[] {0, -1, -2, -3, 1, 2}) {
            for (int dx = -12; dx <= 12; dx++) for (int dz = -12; dz <= 12; dz++) {
                BlockPos cand = here.offset(dx, dy, dz);
                if (!level().hasChunkAt(cand)) continue;
                double score = portalSiteScore(cand);
                if (score >= 0 && score < bestScore) { bestScore = score; best = cand; }
            }
        }
        if (best != null) {
            reporter.dbg("build portal frame: choosing dry site " + best.toShortString());
            host.buildAnchor(best);
        }
    }

    private boolean portalFrameHasObsidian(BlockPos anchor) {
        if (anchor == null || !level().hasChunkAt(anchor)) return false;
        for (int dy = -1; dy <= 3; dy++) for (int dx = -1; dx <= 2; dx++) {
            if (dx >= 0 && dx <= 1 && dy >= 0 && dy <= 2) continue;
            if (level().getBlockState(anchor.offset(dx, dy, 0)).is(net.minecraft.world.level.block.Blocks.OBSIDIAN)) return true;
        }
        return false;
    }

    private boolean portalHasFluid(BlockPos anchor) {
        if (anchor == null || !level().hasChunkAt(anchor)) return false;
        for (int dx = 0; dx <= 1; dx++) for (int dy = 0; dy <= 2; dy++) {
            if (!level().getFluidState(anchor.offset(dx, dy, 0)).isEmpty()) return true;
        }
        return false;
    }

    private boolean portalInteriorHasObstacles(BlockPos anchor) {
        if (anchor == null || !level().hasChunkAt(anchor)) return true;
        for (int dx = 0; dx <= 1; dx++) for (int dy = 0; dy <= 2; dy++) {
            BlockPos cell = anchor.offset(dx, dy, 0);
            BlockState st = level().getBlockState(cell);
            if (!st.getFluidState().isEmpty() || (!st.isAir() && !st.canBeReplaced())) return true;
        }
        return false;
    }

    private double portalSiteScore(BlockPos anchor) {
        double score = Math.sqrt(anchor.distSqr(me.blockPosition())) * 1.5
                + Math.abs(anchor.getY() - me.getBlockY()) * 0.25;
        for (int dx = -1; dx <= 2; dx++) for (int dy = -1; dy <= 3; dy++) {
            BlockPos cell = anchor.offset(dx, dy, 0);
            if (!level().hasChunkAt(cell)) return -1;
            BlockState st = level().getBlockState(cell);
            if (!st.getFluidState().isEmpty()) return -1;
            if (level().getBlockEntity(cell) != null) return -1;
            if (dy == -1) {
                if (st.isAir() || st.getCollisionShape(level(), cell).isEmpty()) score += (dx >= 0 && dx <= 1 ? 12 : 2);
                continue;
            }
            if (st.isAir() || st.canBeReplaced()) continue;
            String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
            if (!(dx >= 0 && dx <= 1 && dy >= 0 && dy <= 2) && id.equals("minecraft:obsidian")) continue;
            if (st.getDestroySpeed(level(), cell) < 0 || !host.mayBreak(id)) return -1;
            score += 2.0;
        }
        boolean approachOk = false;
        double bestSideCost = Double.MAX_VALUE;
        for (int dz : new int[] {-1, 1}) {
            boolean sideOk = true;
            double sideCost = 0;
            for (int dx = 0; dx <= 1 && sideOk; dx++) {
                BlockPos floor = anchor.offset(dx, -1, dz);
                if (!level().hasChunkAt(floor)) { sideOk = false; break; }
                BlockState fst = level().getBlockState(floor);
                if (!fst.getFluidState().isEmpty() || fst.getCollisionShape(level(), floor).isEmpty()) { sideOk = false; break; }
                for (int dy = 0; dy <= 1; dy++) {
                    BlockPos p = anchor.offset(dx, dy, dz);
                    BlockState st = level().getBlockState(p);
                    if (!st.getFluidState().isEmpty()) { sideOk = false; break; }
                    if (!st.isAir() && !st.canBeReplaced()) {
                        String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
                        if (st.getDestroySpeed(level(), p) < 0 || !host.mayBreak(id)) { sideOk = false; break; }
                        sideCost += 2.0;
                    }
                }
            }
            if (sideOk) { approachOk = true; bestSideCost = Math.min(bestSideCost, sideCost); }
        }
        return approachOk ? score + bestSideCost : -1;
    }

    public boolean clearPortalSite() {
        if (clearPrepCells(portalPrepCells(), false)) return true;
        if (portalFluidPlugs >= 12 || host.scaffoldItem() == null) return false;
        BlockPos anchor = host.buildAnchor();
        for (int dy = 0; dy <= 2; dy++) for (int dx = 0; dx <= 1; dx++) {
            BlockPos cell = anchor.offset(dx, dy, 0);
            if (!level().hasChunkAt(cell) || level().getFluidState(cell).isEmpty()) continue;
            if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(cell)) > REACH_SQ) return false;
            if (placeCell(cell, host.scaffoldItem(), null)) { portalFluidPlugs++; return true; }
        }
        return false;
    }

    /** True if {@code p} sits inside the active build's placement or prep-clear cells (so torches are not placed only to be cleared). */
    public boolean isBuildReservedCell(BlockPos p) {
        BlockPos anchor = host.buildAnchor();
        if (anchor == null || !(me.brain().goal() instanceof Goal.Build build)) return false;
        for (Goal.Placement pl : build.placements()) {
            if (anchor.offset(pl.x(), pl.y(), pl.z()).equals(p)) return true;
        }
        int dx = p.getX() - anchor.getX(), dy = p.getY() - anchor.getY(), dz = p.getZ() - anchor.getZ();
        if (build.name().equals("portal frame")) {
            return dx >= 0 && dx <= 1 && dy >= 0 && dy <= 2 && dz == 0;
        }
        if (build.name().equals("shelter")) {
            return (Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && dy >= 0 && dy <= 1)
                    || (dx == 0 && dz == 2 && dy >= 0 && dy <= 1);
        }
        return false;
    }

    public boolean clearShelterSite() {
        return clearPrepCells(shelterPrepCells(), true);
    }

    private boolean clearPrepCells(List<BlockPos> prep, boolean skipIntersecting) {
        if (prep.isEmpty()) { buildPrepTarget = null; return false; }
        if (++buildNoPlaceTicks > 4800) return false; // placement bounds take over and report the wedge
        for (BlockPos cell : prep) {
            Vec3 c = Vec3.atCenterOf(cell);
            if (me.getEyePosition().distanceToSqr(c) > REACH_SQ) continue;
            if (skipIntersecting && new net.minecraft.world.phys.AABB(cell).intersects(me.getBoundingBox())) continue;
            me.getLookControl().setLookAt(c.x, c.y, c.z);
            me.getNavigation().stop();
            boolean replaceable = level().getBlockState(cell).canBeReplaced();
            if (host.mineCell(cell)) {
                host.absorbFresh(new net.minecraft.world.phys.AABB(cell).inflate(3.0));
                if (!replaceable) buildNoPlaceTicks = 0;
                buildPrepIdleTicks = 0; buildPrepTarget = null;
            }
            return true;
        }
        if (me.blockPosition().distSqr(host.buildAnchor()) > 24 * 24) { host.travel(host.buildAnchor()); return true; }
        BlockPos cell = prep.get(0);
        Vec3 c = Vec3.atCenterOf(cell);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        double dist = me.getEyePosition().distanceToSqr(c);
        if (!cell.equals(buildPrepTarget)) { buildPrepTarget = cell; buildPrepBestDist = Double.MAX_VALUE; buildPrepIdleTicks = 0; }
        if (dist < buildPrepBestDist - 0.25) { buildPrepBestDist = dist; buildPrepIdleTicks = 0; }
        host.gotoWithinReach(cell); // dig/bridge/pillar/swim to the tree or dirt that has to go
        return true;
    }

    public void ensureBuildAnchor(Goal.Build build) {
        // A shelter anchor that already failed as unreachable is re-sited on retry, not
        // retried in place: the brain retries the same build key, so without this the
        // bad-anchor list was written but never consulted (run 50764279066).
        if (host.buildAnchor() == null || !buildKey(build).equals(host.buildAnchorKey())
                || (build.name().equals("shelter") && badShelterAnchors.contains(host.buildAnchor()))) beginBuild(build);
    }

    public boolean buildCellDone(BlockPos cell, Goal.Placement pl) {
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
        if (Recognition.isAe2Part(pl.item()))
            return BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString().equals("ae2:cable_bus")
                    && Compat.savedTag(level().getBlockEntity(cell)).contains("id:\"" + pl.item() + "\"");
        if (pl.exact()) return BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString().equals(pl.item()) && Recognition.stateMatches(st, pl.state());
        return !st.isAir() && (!st.getCollisionShape(level(), cell).isEmpty() || !st.canBeReplaced());
    }

    public static BlockState withState(BlockState st, String state) {
        for (String part : state.split(",")) {
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            for (var prop : st.getProperties())
                if (prop.getName().equals(part.substring(0, eq))) st = setProp(st, prop, part.substring(eq + 1));
        }
        return st;
    }

    public static <T extends Comparable<T>> BlockState setProp(BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop, String value) {
        return prop.getValue(value).map(v -> st.setValue(prop, v)).orElse(st);
    }

    public boolean buildFormed(Goal.Build build) {
        if (build.finish() == null || host.buildAnchor() == null) return false;
        BlockPos cell = host.buildAnchor().offset(build.finish().x(), build.finish().y(), build.finish().z());
        return level().hasChunkAt(cell)
                && BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString().equals(build.finish().formed());
    }

    public String formedMismatch(Goal.Build build) {
        for (Goal.Placement pl : build.formed()) {
            BlockPos cell = host.buildAnchor().offset(pl.x(), pl.y(), pl.z());
            if (!level().hasChunkAt(cell))
                return "formed cell " + pl.item() + " at " + cell.toShortString() + " is not loaded";
            BlockState st = level().getBlockState(cell);
            String found = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
            if (!found.equals(pl.item()) || !Recognition.stateMatches(st, pl.state()))
                return "formed pattern wants " + pl.item() + (pl.state().isEmpty() ? "" : "[" + pl.state() + "]")
                        + " at " + cell.toShortString() + " but found " + found + " " + st;
        }
        return null;
    }

    public boolean fitSideConfigs(Goal.Build build) {
        var configs = dev.playertwo.core.blueprint.Blueprints.sideConfigs(build);
        if (configs.isEmpty()) return true;
        String key = build.name() + "@" + host.buildAnchor();
        if (key.equals(sideConfigFor)) return true;
        Map<BlockPos, String> summary = new LinkedHashMap<>();
        for (var assignment : dev.playertwo.core.blueprint.Blueprints.mekanismAssignments(build)) {
            BlockPos cell = host.buildAnchor().offset(assignment.machine().at().x(),
                    assignment.machine().at().y(), assignment.machine().at().z());
            summary.merge(cell, assignment.need().id() + "=" + assignment.side().label()
                    + (assignment.need().active() ? "" : "(none)"), (a, b) -> a + " " + b);
        }
        for (var config : configs) {
            BlockPos cell = host.buildAnchor().offset(config.at().x(), config.at().y(), config.at().z());
            var be = level().getBlockEntity(cell);
            if (be == null) {
                reporter.fail("the " + config.block() + " at " + cell.toShortString() + " has no machine to configure");
                return false;
            }
            try {
                Object component = be.getClass().getMethod("getConfig").invoke(be);
                java.lang.reflect.Method getConfig = null;
                for (var m : component.getClass().getMethods())
                    if (m.getName().equals("getConfig") && m.getParameterCount() == 1) getConfig = m;
                Class<?> transmissionClass = getConfig.getParameterTypes()[0];
                Object transmission = Recognition.enumValue(transmissionClass, config.transmission().toUpperCase(Locale.ROOT));
                if (transmission == null && List.of("gas", "slurry", "infusion", "pigment").contains(config.transmission()))
                    transmission = Recognition.enumValue(transmissionClass, "CHEMICAL"); // newer Mekanism merges the chemicals
                boolean allNone = config.dataBySide().values().stream().allMatch("NONE"::equals);
                if (transmission == null) {
                    if (allNone) continue;
                    reporter.fail("the " + config.block() + " has no " + config.transmission() + " side configuration");
                    return false;
                }
                Object info = getConfig.invoke(component, transmission);
                if (info == null) {
                    if (allNone) continue;
                    reporter.fail("the " + config.block() + " does not configure " + config.transmission() + " sides");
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
                    Object relative = Recognition.enumValue(relativeClass, host.relativeSide(facing, e.getKey()));
                    Object sides = java.lang.reflect.Array.newInstance(relativeClass, 1);
                    java.lang.reflect.Array.set(sides, 0, relative);
                    setDataType.invoke(info, Recognition.enumValue(dataClass, e.getValue()), sides);
                }
                // Tell the machine each side changed, so capabilities and neighbours refresh:
                // a tube already standing against the face connects now, not on reload.
                try {
                    var sideChanged = component.getClass().getMethod("sideChanged", transmissionClass, relativeClass);
                    for (var side : config.dataBySide().keySet())
                        sideChanged.invoke(component, transmission,
                                Recognition.enumValue(relativeClass, host.relativeSide(facing, side)));
                } catch (NoSuchMethodException ignored) {
                    // Older/newer shape: the configuration itself is set and read back below.
                }
                var getDataType = info.getClass().getMethod("getDataType", relativeClass);
                for (var e : config.dataBySide().entrySet()) {
                    Object actual = getDataType.invoke(info,
                            Recognition.enumValue(relativeClass, host.relativeSide(facing, e.getKey())));
                    if (!String.valueOf(actual).equals(e.getValue())) {
                        reporter.fail("the " + config.block() + " kept " + actual + " on its "
                                + e.getKey().label() + " " + config.transmission() + " side, not " + e.getValue());
                        return false;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                reporter.dbg("build " + build.name() + ": side config failed for " + config.block()
                        + " " + config.transmission() + " at " + cell.toShortString() + ": " + e);
                reporter.fail("I couldn't configure the sides of the " + config.block());
                return false;
            }
        }
        sideConfigFor = key;
        summary.forEach((cell, sides) -> reporter.dbg("build " + build.name() + ": side config "
                + BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock())
                + " at " + cell.toShortString() + " " + sides));
        return true;
    }


    /** Defer optional interior placements until every required shell placement is standing,
     *  unless the optional item is already carried. */
    private boolean deferOptional(Goal.Build build, Goal.Placement pl, BlockPos anchor) {
        if (!pl.optional() || anchor == null) return false;
        if (host.count(pl.item()) > 0) return false;
        BlockPos cell = anchor.offset(pl.x(), pl.y(), pl.z());
        if (level().hasChunkAt(cell) && buildCellDone(cell, pl)) return false;
        for (Goal.Placement q : build.placements()) {
            if (q.optional()) continue;
            BlockPos qCell = anchor.offset(q.x(), q.y(), q.z());
            if (!level().hasChunkAt(qCell) || !buildCellDone(qCell, q)) return true;
        }
        return false;
    }

    public Map<String, Integer> remainingBuild(Goal.Build build) {
        ensureBuildAnchor(build);
        if (!level().hasChunkAt(host.buildAnchor())) return buildRemainingCache;
        if (buildFormed(build)) return buildRemainingCache = Map.of(); // its bricks are machine parts now, not missing
        Map<String, Integer> out = new TreeMap<>();
        // Drives with no cell fitted store nothing: one storage cell per such drive is gathered
        // with the build, less cells of another size already carried to fit instead (a carried
        // 1k counts through the brain's have-check against this total, as blocks do).
        int unfittedDrives = 0;
        for (Goal.Placement pl : build.placements())
            if (pl.item().equals("ae2:drive") && !host.cellHoldsAny(host.buildAnchor().offset(pl.x(), pl.y(), pl.z()),
                    "ae2:drive", id -> id.startsWith("ae2:") && id.contains("storage_cell"))) unfittedDrives++;
        int carriedOtherCells = host.inventory().entrySet().stream()
                .filter(e -> e.getKey().startsWith("ae2:") && e.getKey().contains("storage_cell")
                        && !e.getKey().equals("ae2:item_storage_cell_1k"))
                .mapToInt(Map.Entry::getValue).sum();
        if (unfittedDrives > carriedOtherCells)
            out.put("ae2:item_storage_cell_1k", unfittedDrives - carriedOtherCells);
        for (Goal.Placement pl : build.placements()) {
            BlockPos cell = host.buildAnchor().offset(pl.x(), pl.y(), pl.z());
            // A right block facing the wrong way needs turning, not another copy gathered.
            boolean reorientOnly = pl.exact() && BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString().equals(pl.item());
            if (level().hasChunkAt(cell) && !buildCellDone(cell, pl) && !reorientOnly && !deferOptional(build, pl, host.buildAnchor())) out.merge(pl.item(), 1, Integer::sum);
            // Fitted extras (generator charcoal, Ender IO capacitors) are gathered with the
            // blocks, unless the standing cell already holds them.
            if (dev.playertwo.core.blueprint.Blueprints.FUELLED_GENERATORS.contains(pl.item())
                    && !host.cellHolds(cell, pl.item(), "minecraft:coal", "minecraft:charcoal"))
                out.merge("minecraft:charcoal", dev.playertwo.core.blueprint.Blueprints.GENERATOR_CHARCOAL, Integer::sum);
            if (dev.playertwo.core.blueprint.Blueprints.CAPACITOR_BLOCKS.contains(pl.item())
                    && !host.cellHolds(cell, pl.item(), "enderio:basic_capacitor", "enderio:double_layer_capacitor", "enderio:octadic_capacitor"))
                out.merge("enderio:basic_capacitor", 1, Integer::sum);
            // A dry separator makes no oxygen: gather its water bucket unless it already
            // holds water (a bucket already carried is gathered-for by the count check).
            if (pl.item().equals("mekanism:electrolytic_separator")
                    && build.placements().stream().filter(q -> q.item().equals("mekanism:electrolytic_separator"))
                            .findFirst().filter(q -> q == pl).isPresent()
                    && host.tankContents(cell).getOrDefault("minecraft:water", 0) == 0)
                out.merge("minecraft:water_bucket", 1, Integer::sum);
            // A washer rinses an ore's slurry in 5,000 mB: gather the buckets it is short.
            if (pl.item().equals("mekanism:chemical_washer")) {
                int have = host.tankContents(cell).getOrDefault("minecraft:water", 0);
                if (have < 5000) out.merge("minecraft:water_bucket", (5000 - have + 999) / 1000, Integer::sum);
            }
            // The slurry chain's condensentrator vapourises a poured bucket of water.
            if (pl.item().equals("mekanism:rotary_condensentrator")
                    && build.placements().stream().anyMatch(q -> q.item().equals("mekanism:chemical_dissolution_chamber"))
                    && host.tankContents(cell).getOrDefault("minecraft:water", 0) == 0)
                out.merge("minecraft:water_bucket", 1, Integer::sum);
            // A cold alloyer gathers its lava bucket with the blocks, unless already poured.
            if (pl.item().equals("tconstruct:scorched_alloyer")
                    && host.tankContents(cell.below()).getOrDefault("minecraft:lava", 0) == 0)
                out.merge("minecraft:lava_bucket", 1, Integer::sum);
            // An ore laser base gathers its white lens, unless one is already fitted.
            if (pl.item().equals("industrialforegoing:ore_laser_base")
                    && !host.cellHoldsAny(cell, pl.item(), id -> id.startsWith("industrialforegoing:laser_lens")))
                out.merge("industrialforegoing:laser_lens15", 6, Integer::sum);
            // The latex line's unit gathers its water bucket, unless already poured.
            if (pl.item().equals("industrialforegoing:latex_processing_unit")
                    && build.placements().stream().anyMatch(q -> q.item().equals("mekanism:basic_mechanical_pipe"))
                    && host.tankContents(cell).getOrDefault("minecraft:water", 0) == 0)
                out.merge("minecraft:water_bucket", 1, Integer::sum);
            // A stonework factory gathers both buckets, unless its tanks already hold them.
            if (pl.item().equals("industrialforegoing:material_stonework_factory")) {
                if (host.tankContents(cell).getOrDefault("minecraft:water", 0) < 1000)
                    out.merge("minecraft:water_bucket", 1, Integer::sum);
                if (host.tankContents(cell).getOrDefault("minecraft:lava", 0) < 1000)
                    out.merge("minecraft:lava_bucket", 1, Integer::sum);
            }
        }
        // The charcoal a powered layout drop-feeds is gathered with the blocks too; it is
        // spent at completion, so there is no standing cell to check — but once it is on the
        // ground the build must not gather it again while it finishes (placing sparks).
        int dropFed = dev.playertwo.core.blueprint.Blueprints.dropFedCharcoal(build);
        if (dropFed > 0 && !(host.buildAnchorKey() + "@" + host.buildAnchor()).equals(host.dropFedFor()))
            out.merge("minecraft:charcoal", dropFed, Integer::sum);
        // A powered terra plate's sparks likewise, less any already hovering over the plate
        // or its pool.
        int sparks = dev.playertwo.core.blueprint.Blueprints.sparks(build);
        if (sparks > 0) {
            int standing = 0;
            if (build.name().equals("terra mana supply") && host.sparkOver(host.buildAnchor())) standing++;
            for (Goal.Placement pl : build.placements())
                if ((pl.item().equals("botania:terra_plate") || pl.item().equals("botania:mana_pool"))
                        && level().hasChunkAt(host.buildAnchor().offset(pl.x(), pl.y(), pl.z()))
                        && host.sparkOver(host.buildAnchor().offset(pl.x(), pl.y(), pl.z()))) standing++;
            if (sparks > standing) out.merge("botania:spark", sparks - standing, Integer::sum);
        }
        return buildRemainingCache = out;
    }

    public Status build(Goal.Build build) {
        host.markWork();
        ensureBuildAnchor(build);
        if (host.stuckAbort()) { reporter.fail("I got stuck building the " + build.name()); return Status.FAILED; }
        // Placement has its own bounds below (rotate cells at 60 idle ticks, give up after
        // 2400 ticks with nothing placed, exit in 200): the generic watchdog aborting at 200
        // ticks of no movement is what killed shelters whose last cells were on the far side
        // of their own walls/roof (segment runs 50601101492, 50601452447, 50604109711,
        // 50604314677: most cells placed, then "I got stuck building the shelter").
        host.noteProgress();
        if (build.name().equals("shelter") && clearShelterSite()) return Status.RUNNING;
        if (build.name().equals("portal frame")) {
            if (!portalFrameHasObsidian(host.buildAnchor()) && portalHasFluid(host.buildAnchor())) {
                BlockPos prev = host.buildAnchor();
                choosePortalSite();
                if (!host.buildAnchor().equals(prev)) {
                    memory.registerPoi(dev.playertwo.core.work.Pois.Kind.CONSTRUCTION, build.name(), host.buildAnchor(), 24, "");
                    host.clearApproach("portal site flooded: re-siting");
                }
            }
            if (clearPortalSite()) return Status.RUNNING;
        }
        List<Goal.Placement> left = new ArrayList<>();
        if (!buildFormed(build)) for (Goal.Placement pl : build.placements()) {
            BlockPos cell = host.buildAnchor().offset(pl.x(), pl.y(), pl.z());
            if ((!level().hasChunkAt(cell) || !buildCellDone(cell, pl)) && !deferOptional(build, pl, host.buildAnchor())) left.add(pl);
        }
        if (left.isEmpty() && build.finish() != null && !buildFormed(build)) {
            // Every brick is up; now hammer the marked cell into the machine it forms.
            Goal.Finish f = build.finish();
            BlockPos cell = host.buildAnchor().offset(f.x(), f.y(), f.z());
            if (host.count(f.tool()) == 0) { reporter.fail("I need " + f.tool() + " to form the " + build.name()); return Status.FAILED; }
            if (!host.walkTo(cell)) return Status.RUNNING;
            if (++buildFormAttempts > 20) { reporter.fail("hammering the " + build.name() + " didn't form it"); return Status.FAILED; }
            reporter.dbg("build " + build.name() + ": forming with " + f.tool() + " at " + cell.toShortString());
            host.useOn(cell, f.tool(), net.minecraft.core.Direction.byName(f.face()));
            return Status.RUNNING;
        }
        if (left.isEmpty()) {
            // A declared structure is built only when its formed pattern reads back as
            // declared; placed cells alone are regular building, not a formed structure.
            String mismatch = formedMismatch(build);
            if (mismatch != null) {
                reporter.event("build", "build", "not-formed", host.buildAnchor(), build.name() + ": " + mismatch);
                reporter.fail("the " + build.name() + " did not form: " + mismatch);
                return Status.FAILED;
            }
            if (!build.formed().isEmpty() && !(build.name() + "@" + host.buildAnchor()).equals(formVerifiedFor)) {
                formVerifiedFor = build.name() + "@" + host.buildAnchor();
                reporter.dbg("build " + build.name() + ": formed pattern verified (" + build.formed().size() + " cells)");
            }
            // The shelter chest is storage from the moment it stands: remember it, and put
            // surplus away in it before reporting done, so later work fetches from it instead
            // of gathering again. A full or unreachable chest never blocks the shelter itself.
            if (build.name().equals("shelter") && !buildDeposited) {
                BlockPos chest = host.buildAnchor().offset(-1, 0, -1);
                if (host.isStorage(chest)) {
                    host.observeStorage(chest);
                    if (!host.surplus().isEmpty() && ++buildDepositTicks <= 600) {
                        host.unloadAt(chest);
                        if (host.unload() == Status.RUNNING) return Status.RUNNING;
                        host.observeStorage(chest);
                    }
                    memory.registerPoi(dev.playertwo.core.work.Pois.Kind.STORAGE, "shelter chest", chest, 8, "");
                    reporter.dbg("shelter chest at " + chest.toShortString() + " is storage: " + host.storageCounts(chest));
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
            boolean inside = Math.abs(feet.getX() - host.buildAnchor().getX()) <= maxX && Math.abs(feet.getZ() - host.buildAnchor().getZ()) <= maxZ
                    && feet.getY() >= host.buildAnchor().getY() && feet.getY() <= host.buildAnchor().getY() + 1
                    && !level().getBlockState(feet.above(2)).getCollisionShape(level(), feet.above(2)).isEmpty();
            if (inside && ++buildExitTicks <= 200) {
                host.travelNav(host.buildAnchor().offset(0, 0, maxZ + 2)); // goto the doorway side, through unified navigation
                return Status.RUNNING;
            }
            // Fuel first: a vibration chamber must burn before its controller can boot.
            if (!host.fitGeneratorExtras(build)) return Status.FAILED;
            Status sparks = host.fitSparks(build);
            if (sparks != Status.SUCCESS) return sparks;
            // A controller network is not built until the controller comes online: it boots
            // for some ticks after the last block lands, and unloading into it before then
            // finds every container full. Wait for it, bounded, instead of reporting done.
            for (Goal.Placement pl : build.placements()) {
                if (!pl.item().equals("ae2:controller")) continue;
                BlockPos cell = host.buildAnchor().offset(pl.x(), pl.y(), pl.z());
                String state = null;
                for (var prop : level().getBlockState(cell).getProperties())
                    if (prop.getName().equals("state")) state = Recognition.propName(level().getBlockState(cell), prop);
                if (state != null && !state.equals("online")) {
                    if (++buildFormAttempts > 200) {
                        reporter.fail("the me controller didn't come online (" + state + ")");
                        return Status.FAILED;
                    }
                    return Status.RUNNING;
                }
            }
            host.linkSourceRelay(build);
            host.fitStorageCell(build);
            host.fitPatterns(build);
            if (!fitSideConfigs(build)) return Status.FAILED;
            if (!host.fitSeparatorWater(build)) return Status.FAILED;
            if (!host.fitAlloyerHeat(build)) return Status.FAILED;
            if (!host.fitIndustrialForegoing(build)) return Status.FAILED;
            host.buildAnchor(null); host.buildAnchorKey(null);
            host.nearbyUntil(0); // what we just built is a station now: look again before planning
            return Status.SUCCESS;
        }
        // Place (or clear, for an exact cell) the first unfinished cell within reach, in layout
        // order among those in reach: walls before roof, portal sides before its bottom row.
        // Fluid goes in last (nightly #139): water poured into a half-built channel flows into
        // the work area and traps the builder before the remaining channel cells are placed.
        boolean solidsLeft = left.stream().anyMatch(pl -> !pl.item().equals("minecraft:water_bucket"));
        for (Goal.Placement pl : left) {
            if (solidsLeft && pl.item().equals("minecraft:water_bucket")) continue;
            BlockPos cell = host.buildAnchor().offset(pl.x(), pl.y(), pl.z());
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
                if (!host.mayChange(cell)) { reporter.fail("I'm not allowed to build at " + cell.toShortString()); return Status.FAILED; }
                me.getNavigation().stop(); me.swing(InteractionHand.MAIN_HAND);
                level().setBlock(cell, withState(st, pl.state()), 3);
                host.nearbyUntil(0); // a turned machine is a working station now: look again before planning
                buildIdleTicks = 0;
                return Status.RUNNING;
            }
            if (pl.exact() && !Recognition.isAe2Part(pl.item()) && !st.isAir() && !st.canBeReplaced()) {
                if (!host.removable(cell)) { reporter.fail("there's a " + Recognition.blockName(level(), cell) + " in the way at " + cell.toShortString()); return Status.FAILED; }
                me.getNavigation().stop();
                if (host.mineCell(cell)) { host.absorbFresh(new net.minecraft.world.phys.AABB(cell).inflate(3.0)); buildNoPlaceTicks = 0; buildSkipUntil.clear(); }
                buildIdleTicks = 0;
                return Status.RUNNING;
            }
            if (host.count(pl.item()) == 0) { reporter.fail("I need " + pl.item() + " to build the " + build.name()); return Status.FAILED; }
            if (!host.mayChange(cell)) { reporter.fail("I'm not allowed to build at " + cell.toShortString()); return Status.FAILED; }
            if (Recognition.isAe2Part(pl.item())) {
                // An AE2 part is clicked into place as a player places it, never set down as a
                // block: a cable onto the face of the AE2 block or cable bus it connects to
                // (the controller first, then a cable bus already standing, then any other AE2
                // block — clicking the floor placed a part that left storage unreachable,
                // arena-proven), a terminal onto its cable bus's named face. A bus already in
                // the cell holding only other parts takes the cable into its centre the same
                // way; a bus holding a different cable is named and left alone.
                String here = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
                String tag = here.equals("ae2:cable_bus") ? Compat.savedTag(level().getBlockEntity(cell)) : "";
                BlockPos ae2Host = null; net.minecraft.core.Direction face = null;
                if (!Recognition.isAe2Cable(pl.item())) {
                    if (!here.equals("ae2:cable_bus")) continue; // its cable places first; other cells meanwhile
                    ae2Host = cell;
                    face = net.minecraft.core.Direction.byName(pl.facing());
                    if (face == null) face = net.minecraft.core.Direction.SOUTH;
                } else if (here.equals("ae2:cable_bus")) {
                    var m = java.util.regex.Pattern.compile("id:\"(ae2:[a-z0-9_]*_cable)\"").matcher(tag);
                    if (m.find()) {
                        reporter.fail("the cable bus at " + cell.toShortString() + " already holds " + m.group(1)
                                + ", not " + pl.item());
                        return Status.FAILED;
                    }
                    ae2Host = cell; face = net.minecraft.core.Direction.UP;
                } else if (!st.isAir() && !st.canBeReplaced()) {
                    if (!host.removable(cell)) { reporter.fail("there's a " + Recognition.blockName(level(), cell) + " in the way at " + cell.toShortString()); return Status.FAILED; }
                    me.getNavigation().stop();
                    if (host.mineCell(cell)) host.absorbFresh(new net.minecraft.world.phys.AABB(cell).inflate(3.0));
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
                                ae2Host = n; face = dir.getOpposite(); break;
                            }
                        }
                        if (ae2Host != null) break;
                    }
                    if (ae2Host == null) continue; // what it connects to is not standing yet; other cells place meanwhile
                }
                String attemptKey = host.buildAnchor() + "|" + cell + "|" + pl.item();
                if (ae2PartAttempts.merge(attemptKey, 1, Integer::sum) > 20) {
                    reporter.fail("the " + pl.item() + " won't go on at " + cell.toShortString()
                            + " (bus holds " + tag + ")");
                    return Status.FAILED;
                }
                me.getNavigation().stop();
                host.useOn(ae2Host, pl.item(), face,
                        !BuiltInRegistries.BLOCK.getKey(level().getBlockState(ae2Host).getBlock())
                                .toString().equals("ae2:cable_bus")); // takes the part out of our inventory itself
                reporter.dbg("built cell " + cell.toShortString() + " " + level().getBlockState(cell)
                        + " (" + pl.item() + " clicked onto " + ae2Host.toShortString() + " " + face
                        + ", bus holds " + Compat.savedTag(level().getBlockEntity(cell)) + ")");
                host.nearbyUntil(0);
                buildIdleTicks = 0; buildTarget = null; buildBestDist = Double.MAX_VALUE;
                return Status.RUNNING;
            }
            boolean pourWater = pl.item().equals("minecraft:water_bucket");
            Block block = pourWater ? net.minecraft.world.level.block.Blocks.WATER
                    : BuiltInRegistries.BLOCK.get(Compat.id(pl.item()));
            if (block == net.minecraft.world.level.block.Blocks.AIR) { reporter.fail(pl.item() + " isn't a block I can place"); return Status.FAILED; }
            me.getNavigation().stop();
            me.swing(InteractionHand.MAIN_HAND);
            if (pourWater) {
                level().setBlock(cell, block.defaultBlockState(), 3);
                host.removeItems(pl.item(), 1);
            } else if (!placeCell(cell, pl.item(), pl.state())) {
                // Support/shape refusal: another cell may place meanwhile; the
                // named reason stands if no cell can.
                buildSkipUntil.put(cell.immutable(), me.tickCount + 200);
                return Status.RUNNING;
            } else if (block instanceof net.minecraft.world.level.block.BedBlock) {
                me.setRespawnBed((net.minecraft.server.level.ServerLevel) level(), cell);
                reporter.dbg("shelter bed placed at " + cell.toShortString() + ": respawn point set");
                reporter.say("Bed placed; I'll respawn here if I die.");
            }
            if (pl.item().equals("minecraft:chest")) {
                host.observeStorage(cell);
                reporter.dbg("shelter chest placed at " + cell.toShortString());
            }
            buildIdleTicks = 0; buildNoPlaceTicks = 0; buildTargetTicks = 0; buildTarget = null; buildExitTarget = null; buildBestDist = Double.MAX_VALUE;
            buildSkipUntil.clear();
            if (cell.equals(host.approachTarget())) host.completeApproach();
            reporter.dbg("built cell " + cell.toShortString() + " " + level().getBlockState(cell));
            host.nearbyUntil(0); // what we just built is a station the next plan must see, not a stale scan
            if (pourWater) host.giveItem("minecraft:bucket", 1); // the emptied bucket comes back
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
        if (me.isInWater() || me.blockPosition().distSqr(host.buildAnchor()) > 24 * 24) buildNoPlaceTicks = 0;
        if (!me.isInWater() && me.blockPosition().distSqr(host.buildAnchor()) <= 24 * 24 && ++buildNoPlaceTicks > 2400) {
            reporter.event("build", "build", "give-up", buildTarget, "no cell placed for 2400 ticks near anchor " + host.buildAnchor().toShortString());
            if (build.name().equals("shelter")) badShelterAnchors.add(host.buildAnchor().immutable()); // retry re-sites, not same unreachable spot (run 50700834505)
            reporter.fail("I can't reach where the " + build.name() + " goes"
                    + (buildTarget == null ? "" : " at " + buildTarget.toShortString()));
            buildNoPlaceTicks = 0; buildIdleTicks = 0; buildTargetTicks = 0; buildExitTarget = null; // a brain retry gets a fresh bound
            return Status.FAILED;
        }
        if (host.restocking() && host.restock()) return Status.RUNNING; // approach asked for blocks to place
        // Gathering can take the companion far from the site; walk back to the anchor as one
        // stable travel target first. Rotating between cells every 60 ticks kept resetting
        // travel's progress/teleport fallback and stopped its navigation, so the return leg
        // wedged 40 blocks out (segment run 50605753480, stuck at 0,65,49 for the whole bound).
        if (me.blockPosition().distSqr(host.buildAnchor()) > 24 * 24) { host.travel(host.buildAnchor()); return Status.RUNNING; }
        List<BlockPos> cells = new ArrayList<>();
        for (Goal.Placement pl : left) {
            BlockPos cell = host.buildAnchor().offset(pl.x(), pl.y(), pl.z());
            if (level().hasChunkAt(cell)) cells.add(cell);
        }
        if (host.approachTarget() != null && !cells.contains(host.approachTarget())
                && !host.approachTarget().equals(buildExitTarget)) {
            host.clearApproach("build target no longer needed");
        }
        buildSkipUntil.values().removeIf(t -> t < me.tickCount);
        List<BlockPos> open = cells.stream()
                .filter(cell -> !buildSkipUntil.containsKey(cell)
                        && host.skipUntil().getOrDefault(cell, 0) < me.tickCount
                        && !host.skipBlocked(cell)
                        // A cell our own body occupies can't be placed from here; stepping aside
                        // for it while other cells wait oscillated on a shelter roof for the whole
                        // bound (segment run 50605431534). Only step aside when it's all that's left.
                        && !new net.minecraft.world.phys.AABB(cell).intersects(me.getBoundingBox()))
                .toList();
        if (open.isEmpty()) { // every cell wedged once (or under our feet): forget the skips and go round again
            buildSkipUntil.clear();
            cells.forEach(host.skipUntil()::remove);
            open = cells;
        }
        BlockPos cell = open.stream()
                .min(Comparator.comparingDouble(p -> me.getEyePosition().distanceToSqr(Vec3.atCenterOf(p))))
                .orElse(cells.isEmpty() ? host.buildAnchor() : cells.get(0));
        if (new net.minecraft.world.phys.AABB(cell).intersects(me.getBoundingBox())) {
            BlockPos here = me.blockPosition();
            if (!here.equals(cell) && !cells.contains(here) && host.open(here) && host.open(here.above())
                    && !level().getBlockState(here.below()).getCollisionShape(level(), here.below()).isEmpty()) {
                me.getNavigation().stop();
                me.getMoveControl().setWantedPosition(here.getX() + 0.5, here.getY(), here.getZ() + 0.5, 0.8);
                return Status.RUNNING;
            }
            for (boolean outsideAll : new boolean[] { true, false }) {
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    BlockPos side = here.relative(dir);
                    if (side.equals(cell) || (outsideAll && cells.contains(side))) continue;
                    if (host.open(side) && host.open(side.above()) && !level().getBlockState(side.below()).getCollisionShape(level(), side.below()).isEmpty()) {
                        me.getNavigation().stop();
                        me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY(), side.getZ() + 0.5, 0.8);
                        return Status.RUNNING;
                    }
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
                    host.buildAnchor().offset(minX - 2, 0, feet.getZ() - host.buildAnchor().getZ()),
                    host.buildAnchor().offset(maxX + 2, 0, feet.getZ() - host.buildAnchor().getZ()),
                    host.buildAnchor().offset(feet.getX() - host.buildAnchor().getX(), 0, minZ - 2),
                    host.buildAnchor().offset(feet.getX() - host.buildAnchor().getX(), 0, maxZ + 2))
                .min(Comparator.comparingDouble(feet::distSqr)).orElse(host.buildAnchor());
            reporter.dbg("build " + build.name() + ": standing in remaining cell " + cell.toShortString()
                    + ", navigating out of the footprint to " + exit.toShortString());
            buildExitTarget = exit.immutable();
            host.travelNav(exit);
            return Status.RUNNING;
        }
        buildExitTarget = null;
        Vec3 c = Vec3.atCenterOf(cell);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        double dist = me.getEyePosition().distanceToSqr(c);
        if (!cell.equals(buildTarget)) { buildTarget = cell.immutable(); buildBestDist = Double.MAX_VALUE; buildIdleTicks = 0; buildTargetTicks = 0; buildSidesteps = 0; }
        boolean approaching = cell.equals(host.approachTarget()) && host.approachNodes() != null;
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
                if (host.open(side) && host.open(side.above())
                        && !level().getBlockState(side.below()).getCollisionShape(level(), side.below()).isEmpty()) {
                    buildSidesteps++;
                    reporter.dbg("build " + build.name() + ": wedged at " + me.blockPosition().toShortString()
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
            if (!cell.equals(host.approachTarget()) && (me.onGround() || me.isInWater())) {
                reporter.event("build", "build", "approach", cell, "no walking progress toward cell, anchor=" + host.buildAnchor().toShortString());
                host.startApproach(cell, true);
                if (cell.equals(host.approachTarget()) && host.approachNodes() != null) { buildIdleTicks = 0; return Status.RUNNING; }
            }
            reporter.event("build", "build", "rotate-cell", cell, "no progress, trying another cell");
            reporter.dbg("build " + build.name() + ": no progress toward " + cell.toShortString() + ", trying another cell");
            buildSkipUntil.put(cell.immutable(), me.tickCount + 600);
            if (cell.equals(host.approachTarget())) host.clearApproach("build cell no progress, trying another");
            me.getNavigation().stop();
            buildTarget = null; buildIdleTicks = 0; buildTargetTicks = 0;
            return Status.RUNNING;
        }
        if (dist > 24 * 24) { host.travel(cell); return Status.RUNNING; }
        host.gotoWithinReach(cell); // walk/dig/bridge/pillar/swim to the cell, escalation inside the component
        return Status.RUNNING;
    }

    public boolean placeBlock(BlockPos p) {
        String id = host.scaffoldItem();
        return id != null && level().getBlockState(p).canBeReplaced() && placeScaffold(p, id);
    }

    public BlockPos placeBeside(BlockPos target, String itemId) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if (dx == 0 && dz == 0) continue;
            BlockPos q = target.offset(dx, 0, dz);
            if (level().getBlockState(q).isAir() && level().getBlockState(q.below()).isSolid() && host.mayChange(q)) {
                level().setBlock(q, BuiltInRegistries.BLOCK.get(Compat.id(itemId)).defaultBlockState(), 3);
                host.removeItems(itemId, 1);
                placedStations.put(q, itemId);
                return q.immutable();
            }
        }
        return null;
    }

    public void releaseStation() {
        if (host.station() != null) for (String installed : setupInstalls) {
            // The stack as it stands, data and all: a bound blood orb given back as a plain
            // fresh orb would lose the binding the alchemy table was using.
            ItemStack back = host.extractFrom(host.station(), Recognition.itemOf(installed), 1);
            if (back.isEmpty() && level().getBlockEntity(host.station()) instanceof net.minecraft.world.Container box)
                for (int i = 0; i < box.getContainerSize() && back.isEmpty(); i++)
                    if (Recognition.idOf(box.getItem(i)).equals(installed)) { back = box.removeItem(i, 1); box.setChanged(); }
            if (!back.isEmpty()) {
                if (host.orbTier(installed) > 0) reporter.dbg("released " + installed + (dev.playertwo.mc.category.interaction.Interaction.orbBound(back) ? " bound" : " unbound"));
                host.keepOrDrop(back);
            }
        }
        setupInstalls.clear();
        host.chosenSetup(null); host.chargeSeen(0); host.chargeSeenAt(0);
        for (int i = host.setupPlaced().size() - 1; i >= 0; i--) pickupPlaced(host.setupPlaced().get(i));
        host.setupPlaced().clear();
        if (host.station() != null) pickupPlaced(host.station());
        host.station(null);
        // The invisible half of a paired station we placed (an alchemy table) goes with it;
        // the mod usually deletes it on the neighbour change, this is the guarantee.
        if (pairedCell != null) {
            if (BuiltInRegistries.BLOCK.getKey(level().getBlockState(pairedCell).getBlock()).toString()
                    .equals("bloodmagic:alchemytable"))
                level().destroyBlock(pairedCell, false);
            pairedCell = null;
        }
    }

    public void pickupPlaced(BlockPos at) {
        String itemId = placedStations.remove(at);
        if (itemId == null) return;
        int before = host.count(itemId);
        BlockState state = level().getBlockState(at);
        ServerPlayer fake = host.fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setItemInHand(InteractionHand.MAIN_HAND, host.equipBestTool(state));
        fake.gameMode.destroyBlock(at);
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        host.absorbFresh(new net.minecraft.world.phys.AABB(at).inflate(3.0));
        if (host.count(itemId) <= before) host.giveItem(itemId, 1);
        host.nearbyUntil(0); // it's gone: look again before planning around it
    }

    public BlockPos setupCell(BlockPos stationPos, dev.playertwo.core.adapter.AdapterRegistry.Cell cell) {
        return setupCellFor(stationPos, level().getBlockState(stationPos), cell);
    }

    public BlockPos setupCellFor(BlockPos stationPos, BlockState state, dev.playertwo.core.adapter.AdapterRegistry.Cell cell) {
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

    public BlockPos placeStationWithSetup(Block block, String itemId, Recipe r, RecipeSupport sup,
                                           dev.playertwo.core.adapter.AdapterRegistry.Setup declared) {
        host.setupFailed(false);
        // Whole alternative arrangements: build the one whose pieces are carried (the
        // survival generator network, or a carried creative panel), never a mix.
        var setup = host.chooseVariant(declared, null);
        host.chosenSetup(setup);
        BlockPos base = me.blockPosition();
        List<BlockPos> candidates = new ArrayList<>();
        for (int dy = 0; dy <= 4; dy++) for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
            if (dx == 0 && dz == 0 && dy == 0) continue;
            candidates.add(base.offset(dx, dy, dz));
        }
        candidates.sort(Comparator.comparingInt((BlockPos c) -> c.getY()).thenComparingDouble(c -> c.distSqr(base)));
        for (BlockPos at : candidates) {
            if (!level().getBlockState(at).isAir() || !host.mayChange(at)) continue;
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
                if (new net.minecraft.world.phys.AABB(p).intersects(me.getBoundingBox().inflate(0.05)) || !host.mayChange(p)) fits = false;
            }
            // An alchemy table is two blocks: the table and an invisible half in the direction
            // it faces (north, as placed here), linked to each other. A lone table deletes
            // itself on the next neighbour change, so the pair goes down together, un-notified
            // until both halves know each other, as its item places them.
            boolean paired = itemId.equals("bloodmagic:alchemytable");
            BlockPos slave = at.north();
            if (paired && (!level().getBlockState(slave).isAir() || !host.mayChange(slave)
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
            host.removeItems(itemId, 1);
            placedStations.put(at, itemId);
            host.station(at);
            if (!ensureSetup(r, sup, true)) { host.setupFailed(true); releaseStation(); return null; }
            host.nearbyUntil(0);
            host.logBuiltWithSetup(sup.station(), at);
            return at;
        }
        return null;
    }

    public int standingCasingHeat(dev.playertwo.core.adapter.AdapterRegistry.Setup setup) {
        int best = -1;
        for (var place : setup.place()) {
            if (place.heat().isEmpty()) continue;
            int heat = setup.heatBonus();
            for (var cell : place.at()) {
                String there = BuiltInRegistries.BLOCK.getKey(
                        level().getBlockState(setupCell(host.station(), cell)).getBlock()).toString();
                heat += place.heatOf(there);
            }
            best = Math.max(best, heat);
        }
        return best;
    }

    public boolean ensureSetup(Recipe r, RecipeSupport sup, boolean builtHere) {
        var declared = host.adapterSetup(r.type());
        if (declared == null || host.station() == null) return true;
        var setup = builtHere && host.chosenSetup() != null ? host.chosenSetup() : host.chooseVariant(declared, host.station());
        if (host.chosenSetup() != setup) {
            host.chosenSetup(setup);
            host.chargeSeen(0); host.chargeSeenAt(0);
            if (declared.variants().size() > 1)
                reporter.dbg(sup.station() + " setup variant power=" + setup.powerPerTick() + "/t places="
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
                        BlockPos at = setupCell(host.station(), cell);
                        String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(at).getBlock()).toString();
                        if (!place.blocks().contains(there) || !host.mayChange(at)) continue;
                        String hot = place.items().stream()
                                .filter(i -> host.count(i) > 0 && place.heatOf(i) > place.heatOf(there))
                                .max(Comparator.comparingInt(place::heatOf)).orElse(null);
                        if (hot == null) continue;
                        level().setBlock(at, BuiltInRegistries.BLOCK.get(Compat.id(hot)).defaultBlockState(), 3);
                        host.removeItems(hot, 1);
                        host.giveItem(there, 1);
                        swapped++;
                    }
                }
                int after = standingCasingHeat(setup);
                reporter.dbg(sup.station() + " casing heat " + before + " -> " + after + " for recipe heat "
                        + r.heat() + " (" + swapped + " cells upgraded in place)");
                if (after < r.heat()) {
                    reporter.fail("the " + sup.station() + " casing reaches heat " + after + ", this needs " + r.heat()
                            + ": bring hotter casing");
                    return false;
                }
            }
        }
        for (var place : setup.place()) {
            for (var cell : place.at()) {
                BlockPos p = setupCell(host.station(), cell);
                String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString();
                if (place.blocks().contains(there)) {
                    // Standing but turned wrong (laser drill facing=down works the area
                    // above itself, never the base): turn it to the declared state.
                    if (place.state() != null && !Recognition.stateMatches(level().getBlockState(p), place.state())
                            && host.mayChange(p))
                        level().setBlock(p, withState(level().getBlockState(p), place.state()), 3);
                    continue;
                }
                // Tiered casing goes down hottest first, so the tier the planner gathered
                // for this recipe's heat is the tier that ends up around the station even
                // when a colder tier is also carried.
                String item = place.items().stream().filter(i -> host.count(i) > 0)
                        .max(Comparator.comparingInt(place::heatOf)).orElse(null);
                if (item == null || !level().getBlockState(p).isAir() || !host.mayChange(p)) {
                    if (builtHere) { reporter.fail("I can't build the setup for the " + sup.station() + ": no room or no " + place.items().get(0)); return false; }
                    continue;
                }
                String blockId = place.item() != null ? place.blocks().get(0) : item;
                BlockState state = BuiltInRegistries.BLOCK.get(Compat.id(blockId)).defaultBlockState();
                if (place.state() != null) state = withState(state, place.state());
                if (place.faceStation()) state = facingToward(state, p, host.station());
                level().setBlock(p, state, 3);
                host.removeItems(item, 1);
                placedStations.put(p, item);
                host.setupPlaced().add(p.immutable());
            }
            if (!place.fuel().isEmpty()) for (var cell : place.at()) {
                BlockPos p = setupCell(host.station(), cell);
                String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString();
                if (!place.blocks().contains(there)) continue;
                String fuel = place.fuel().stream().filter(f -> host.count(f) > 0).findFirst().orElse(null);
                if (fuel == null) continue;
                int in = host.insertInto(p, new ItemStack(Recognition.itemOf(fuel), Math.min(place.fuelCount(), host.count(fuel))));
                if (in == 0 && level().getBlockEntity(p) instanceof net.minecraft.world.Container box)
                    for (int i = 0; i < box.getContainerSize() && in == 0; i++)
                        if (box.getItem(i).isEmpty() && box.canPlaceItem(i, new ItemStack(Recognition.itemOf(fuel)))) {
                            box.setItem(i, new ItemStack(Recognition.itemOf(fuel), Math.min(place.fuelCount(), host.count(fuel))));
                            box.setChanged(); in = Math.min(place.fuelCount(), host.count(fuel));
                        }
                if (in == 0 && Compat.putSaved(level().getBlockEntity(p), fuel, Math.min(place.fuelCount(), host.count(fuel)), 0))
                    in = Math.min(place.fuelCount(), host.count(fuel));
                host.removeItems(fuel, in);
                if (in == 0 && builtHere) { reporter.fail("the " + there + " took no fuel"); return false; }
            }
            if (!place.install().isEmpty()) for (var cell : place.at()) {
                BlockPos p = setupCell(host.station(), cell);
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
            if (!installInto(host.station(), List.of(resolved), sup.station(), builtHere, true, evict, serving)) return false;
        }
        host.enableIfFacing(host.station());
        for (BlockPos p : host.setupPlaced()) { host.enableIfFacing(p); host.configurePipe(p); }
        for (String bucket : setup.pour()) {
            if (host.count(bucket) == 0 || !host.pour(bucket, 1)) {
                if (builtHere) { reporter.fail("I couldn't fill the " + sup.station() + " from a " + bucket); return false; }
            }
        }
        return true;
    }

    public void pairAlchemyTable(BlockPos master, BlockPos slave) {
        for (var e : List.of(Map.entry(master, slave), Map.entry(slave, master))) {
            var be = level().getBlockEntity(e.getKey());
            if (be == null) continue;
            try {
                be.getClass().getMethod("setInitialTableParameters",
                        net.minecraft.core.Direction.class, boolean.class, BlockPos.class)
                        .invoke(be, net.minecraft.core.Direction.NORTH, e.getKey().equals(slave), e.getValue());
            } catch (ReflectiveOperationException | RuntimeException ex) {
                reporter.dbg("alchemy table pairing failed at " + e.getKey().toShortString() + ": " + ex);
            }
        }
    }

    public boolean installInto(BlockPos target, List<List<String>> groups, String label, boolean builtHere, boolean trackOnStation,
                                List<String> evict, boolean required) {
        for (String wrong : evict) {
            ItemStack back = host.extractFrom(target, Recognition.itemOf(wrong), 64);
            if (!back.isEmpty()) host.keepOrDrop(back);
            if (level().getBlockEntity(target) instanceof net.minecraft.world.Container box)
                for (int i = 0; i < box.getContainerSize(); i++)
                    if (Recognition.idOf(box.getItem(i)).equals(wrong)) { host.keepOrDrop(box.removeItem(i, 64)); box.setChanged(); }
        }
        for (var group : groups) {
            // Already fitted (a standing table with its orb in, a capacitor in the machine):
            // installing a second copy would land it in an input or output slot instead.
            var held = host.blockContents(target);
            if (held != null && held.stream().anyMatch(s -> !s.isEmpty() && group.contains(Recognition.idOf(s)))) continue;
            if (level().getBlockEntity(target) instanceof net.minecraft.world.Container box) {
                boolean fitted = false;
                for (int i = 0; i < box.getContainerSize(); i++)
                    if (!box.getItem(i).isEmpty() && group.contains(Recognition.idOf(box.getItem(i)))) fitted = true;
                if (fitted) continue;
            }
            String item = group.stream().filter(i -> host.count(i) > 0).findFirst().orElse(null);
            // Among blood orbs a bound lower tier beats an unbound higher one: only a bound
            // orb connects the table to a soul network at all.
            if (group.stream().anyMatch(i -> host.orbTier(i) > 0))
                for (String id : group) {
                    boolean bound = false;
                    for (int i = 0; i < me.inventorySize() && !bound; i++) {
                        ItemStack heldStack = me.inventoryItem(i);
                        bound = !heldStack.isEmpty() && Recognition.idOf(heldStack).equals(id) && dev.playertwo.mc.category.interaction.Interaction.orbBound(heldStack);
                    }
                    if (bound) { item = id; break; }
                }
            if (item == null) {
                if (builtHere || required) { reporter.fail("I need a " + group.get(0) + " for the " + label); return false; }
                continue;
            }
            // The carried stack itself, data and all: a bound blood orb installed as a plain
            // fresh orb would arrive unbound and the alchemy table would refuse every recipe.
            // An unbound copy may sit ahead of the bound one; take them all, put the rest back.
            var chunks = host.takeStacks(item, host.orbTier(item) > 0 ? host.count(item) : 1);
            if (chunks.isEmpty()) {
                if (builtHere || required) { reporter.fail("I need a " + item + " for the " + label); return false; }
                continue;
            }
            ItemStack stack = chunks.stream().filter(Compat::boundOrb).findFirst().orElse(chunks.get(0));
            for (ItemStack chunk : chunks) if (chunk != stack) host.keepOrDrop(chunk);
            int in = 0;
            for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                in = host.insertThrough(target, Compat.copyWithCount(stack, 1), side);
                if (in > 0) break;
            }
            if (in == 0) in = host.insertInto(target, Compat.copyWithCount(stack, 1));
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
                host.keepOrDrop(stack);
                if (builtHere || required) { reporter.fail("the " + label + " took no " + item); return false; }
                continue;
            }
            if (trackOnStation) setupInstalls.add(item);
        }
        return true;
    }

    public BlockState facingToward(BlockState state, BlockPos from, BlockPos to) {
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

    public BlockPos placeableStandCell() {
        BlockPos c = me.blockPosition(), best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-24, -4, -24), c.offset(24, 8, 24))) {
            double d = p.distSqr(c);
            if (d >= bd || d <= 2) continue;
            if (host.skipBlocked(p)) continue; // skipped stand/work cell, state unchanged: pick another (key was stand, skip recorded at stand+2)
            if (!host.open(p) || !host.open(p.above()) || !host.solid(p.below()) || host.unsafe(p)) continue;
            boolean beside = false;
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos q = p.relative(dir);
                if (host.open(q) && host.solid(q.below()) && !host.unsafe(q)) { beside = true; break; }
            }
            if (beside) { bd = d; best = p.immutable(); }
        }
        return best;
    }

    public boolean makeRoom() {
        // General mechanism first, whatever the terrain: goto the nearest
        // standable cell that has an adjacent placeable station cell, through
        // unified navigation (travelNav dig/stair/bridge/pillar). The water/land
        // heuristics below only swim-move-control or dig beside us; in a river
        // that never moved the mob and the craft failed x67 in a replan loop
        // (iron kit build run 51187920025, pos -198,62,-58 inWater nav idle).
        if (me.isInWater() && host.scaffoldItem() != null) {
            for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos side = me.blockPosition().relative(d);
                if (host.scaffold().contains(side) && host.solid(side) && host.open(side.above())) {
                    me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY() + 1, side.getZ() + 0.5, 1.0);
                    if (me.horizontalCollision || me.getY() < side.getY() + 0.9) me.getJumpControl().jump();
                    host.noteProgress(); return true;
                }
                if (level().getBlockState(side).canBeReplaced() && host.mayChange(side)
                        && placeScaffold(side, host.scaffoldItem())) { host.noteProgress(); return true; }
            }
        }
        BlockPos stand = placeableStandCell();
        if (stand != null && me.blockPosition().distSqr(stand) > 2 && roomTries <= 600) { // then platform/dry fallthrough
            if (++roomTries > 2400) {
                roomTries = 0;
                reporter.fail("there's no room to set anything down here");
                return false;
            }
            host.noteProgress();
            reporter.event("craft", "makeRoom", "goto-placeable", stand,
                    "from " + me.blockPosition().toShortString() + " inWater=" + me.isInWater() + " tries=" + roomTries);
            host.travelNav(stand);
            return true;
        }
        if (me.isInWater() || !level().getFluidState(me.blockPosition()).isEmpty()) {
            BlockPos dry = host.nearestDrySpot();
            if (dry != null) {
                if (++roomTries > 1200) {
                    roomTries = 0;
                    reporter.fail("there's no room to set anything down here");
                    return false;
                }
                host.noteProgress(); // bounded above; swimming to shore is the work, not being stuck
                // Dry ground exists on paper but cannot be reached from this pool
                // (lush-cave water, diamond gear run 50939837490: escape placed and
                // mined the same dirt steps in the water for the whole cap). Make
                // dry ground: a scaffold platform at the surface to stand and set
                // the station on, the way a player bridges a cave pool.
                if (roomTries > 260 && host.scaffoldItem() != null) {
                    // Platform already beside us: climb onto it and set the station
                    // down from dry feet, instead of placing/mining more dirt.
                    for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                        BlockPos side = me.blockPosition().relative(d);
                        if (host.scaffold().contains(side) && host.solid(side) && host.open(side.above())) {
                            me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY() + 1, side.getZ() + 0.5, 1.0);
                            if (me.horizontalCollision || me.getY() < side.getY() + 0.9) me.getJumpControl().jump();
                            return true;
                        }
                    }
                    BlockPos side = me.blockPosition().relative(host.pdir());
                    if (level().getBlockState(side).canBeReplaced() && host.mayChange(side)) {
                        reporter.event("craft", "makeRoom", "platform", side, "unreachable dry spot " + dry.toShortString());
                        placeScaffold(side, host.scaffoldItem());
                        return true;
                    }
                    host.pdir(host.pdir().getClockWise());
                }
                host.travelNav(dry); // goto dry cell through unified navigation (swim/exit/dig)
                return true;
            }
        }
        // One-cell platform over water: extend it so a station cell exists beside us.
        if (host.scaffoldItem() != null) for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos q = me.blockPosition().relative(d);
            if (host.open(q) && level().getBlockState(q.below()).canBeReplaced() && host.mayChange(q.below())) {
                if (placeScaffold(q.below(), host.scaffoldItem())) { host.noteProgress(); return true; }
            }
        }
        BlockPos side = me.blockPosition().relative(host.pdir());
        BlockState s = level().getBlockState(side);
        if (s.isAir() || host.unsafe(side) || s.getDestroySpeed(level(), side) < 0 || !level().getBlockState(side.below()).isSolid()) {
            if (relocateForRoom()) return true;
            host.pdir(host.pdir().getClockWise());
            // No diggable side cell (a shaft/slope: air with air under it): failing the
            // craft in 40 ticks killed shield+bucket in the iron segment (run 50666762375).
            // Head for flat dry ground / up out first, bounded like the swim-out above.
            if (++roomTries > 1200) {
                roomTries = 0;
                reporter.fail("there's no room to set anything down here");
                return false;
            }
            if (roomTries > 8) {
                host.noteProgress();
                if (host.below(4) && host.ascend()) return true;
                BlockPos dry = host.nearestDrySpot();
                if (dry != null && dry.distSqr(me.blockPosition()) > 2) host.travelNav(dry);
            }
            return true;
        }
        roomTries = 0;
        roomTarget = null;
        host.mineCell(side);
        return true;
    }

    public boolean relocateForRoom() {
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
                        || !level().getBlockState(p.below()).isSolid() || host.unsafe(p)) continue;
                boolean beside = false;
                for (int bx = -2; bx <= 2 && !beside; bx++) for (int bz = -2; bz <= 2; bz++) {
                    if (bx == 0 && bz == 0) continue;
                    BlockPos q = p.offset(bx, 0, bz);
                    beside = level().getBlockState(q).isAir() && level().getBlockState(q.below()).isSolid() && !host.unsafe(q);
                }
                if (!beside) continue;
                double d = p.distSqr(c);
                if (d > 4 && d < bestDist) { bestDist = d; best = p.immutable(); }
            }
            if (best == null) return false;
            roomTarget = best;
            roomUntil = me.tickCount + 600;
            reporter.dbg("no room to set anything down here: heading for dry ground at " + best.toShortString());
        }
        if (me.blockPosition().distSqr(roomTarget) <= 4) { roomTarget = null; return false; }
        host.travelNav(roomTarget);
        return true;
    }

    public boolean placeBlockAt(BlockPos p, String itemId) {
        if (!level().getBlockState(p).isAir() || host.count(itemId) == 0) return false;
        if (!placeCell(p, itemId, null)) return false;
        placedStations.put(p.immutable(), itemId);
        return true;
    }

    public BlockPos placeStation(Block block, String itemId) {
        // Nearest dry cell with solid ground under it, a little up/down a slope as well as
        // beside us: on a bank or in the shallows the same-height ring can be all water or
        // all hillside while a usable cell stands a block higher (the caller walks to it).
        BlockPos base = me.blockPosition(), best = null;
        double bestD = Double.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -3; dz <= 3; dz++) {
            BlockPos p = base.offset(dx, dy, dz);
            if (dx == 0 && dz == 0 && dy == 0) continue;
            if (!level().getBlockState(p).isAir() || !level().getBlockState(p.below()).isSolid() || !host.mayChange(p)) continue;
            if (new net.minecraft.world.phys.AABB(p).intersects(me.getBoundingBox())) continue;
            // Only where it can be used from here: a station set down out of reach on a slope
            // cell can be impossible to walk back to (see walkTo).
            if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(p)) > REACH_SQ) continue;
            double d = p.distSqr(base) + Math.abs(dy) * 2;
            if (d < bestD) { bestD = d; best = p.immutable(); }
        }
        if (best == null) return null;
        level().setBlock(best, block.defaultBlockState(), 3);
        host.removeItems(itemId, 1);
        placedStations.put(best, itemId);
        host.nearbyUntil(0); // otherwise a plan made now would craft a second one
        roomTries = 0;
        return best;
    }
}
