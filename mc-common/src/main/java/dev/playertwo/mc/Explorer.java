package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.category.finding.Exploration;
import dev.playertwo.core.category.finding.Exploration.Bearing;
import dev.playertwo.core.category.finding.Exploration.Point;
import dev.playertwo.core.category.finding.Locator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.projectile.EyeOfEnder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EndPortalFrameBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * Long-range exploration: finding a stronghold by throwing eyes of ender, finding a fortress by sweeping the
 * nether east-west, and plain cardinal travel far beyond the chunks that happen to be loaded.
 *
 * <p>Plays fair, in the same sense as the rest of the companion (it only targets blocks it could see): an eye is
 * thrown through the ordinary item use a player would make, and only the eye entity's flight is observed — its
 * bearing, never any structure position. Fortress/stronghold blocks are counted only when in line of
 * sight in already-loaded chunks, the same sensing rule as SeenIndex. Nothing here calls a structure lookup.
 *
 * <p>Travel is ordinary walking in hops, with the chunks ahead held by {@link AreaKeeper#keepAhead} so new
 * ground exists before it is walked into. No teleporting: a leg that cannot be walked is sidestepped a few
 * times, then reported, rather than skipped over.
 *
 * <p>Portal travel ("enter the nether" / "return to the overworld" / "enter the end") reuses the body's
 * nearby-portal trip (lighting an unlit frame with carried flint and steel). A successful nether trip
 * remembers roughly where the overworld portal is (a marked place, {@code nether_portal}), so a later
 * return walks back toward its scaled nether coordinates before looking for the portal itself, the way a
 * player navigates back. "Enter the end" additionally digs a staircase down from where it stands
 * (where "find the stronghold" left it), scanning loaded chunks for end portal frames as it goes, fills
 * empty frames with carried eyes of ender, and steps through. It never reads structure positions.
 */
final class Explorer {
    private static final int DEFAULT_LEG = 512;
    private static final int MAX_THROWS = 12;
    private static final double FIRST_FORWARD = 128, FIRST_SIDE = 192;
    private static final double MAX_LEG = 256, CHECK_LEG = 768, DIRECT_WALK_DIST = 900;
    private static final double CLOSE_ENOUGH = 40, AT_STRONGHOLD = 16;
    private static final Set<String> FORTRESS_BLOCKS = Set.of(
            "minecraft:nether_bricks", "minecraft:cracked_nether_bricks", "minecraft:chiseled_nether_bricks",
            "minecraft:nether_brick_fence", "minecraft:nether_brick_stairs", "minecraft:nether_brick_slab",
            "minecraft:nether_brick_wall", "minecraft:nether_wart");
    private static final Set<String> STRONGHOLD_BLOCKS = Set.of(
            "minecraft:mossy_stone_bricks", "minecraft:cracked_stone_bricks", "minecraft:end_portal_frame");

    private final CompanionEntity me;
    private final EntityBody body;

    private Goal.Explore task;
    private int lastCallTick = -10000;
    private String phase = "";
    private String afterLeg = "";
    private final List<Bearing> bearings = new ArrayList<>();
    private int throwsUsed;
    private boolean confirmed;
    private Point estimate;
    private Point walkTarget;
    private Point origin;
    private List<Point> sweep = List.of();
    private int sweepAt;
    private boolean headingToFound;
    private Locator.Target findTarget;
    private dev.playertwo.core.plan.SearchPlan findPlan;
    private boolean locatorUsed;
    private String findRouteLogged = "";

    // the eye currently in the air / on the ground
    private int eyeId = -1;
    private Vec3 throwAt, eyeLast;
    private int phaseUntil;

    // portal travel / end entry
    private boolean portalLegTried;
    private int endStartedAt, endProgressTick, digTurns, shaftRelocates, oceanProbes, endApproachFails;
    private boolean searchingDryLand, oceanFloorEntryTried;
    private BlockPos seafloorTarget;
    private int seafloorUntil;
    private double endBest;
    private int digDir; // 0 east, 1 south, 2 west, 3 north
    private int digY, lastDigY, lastDigMoveTick;
    private BlockPos lastDigMovePos, lastRoamFailPos;
    private Point endOrigin;
    private List<BlockPos> cachedEmptyFrames = new ArrayList<>();
    private BlockPos cachedPortal;
    private final Set<Long> visitedEndCells = new HashSet<>();
    private final Set<Long> skippedEndCells = new HashSet<>();
    private final List<Point> triedShafts = new ArrayList<>();
    private BlockPos roamTarget;
    private int roamUntil, roamProgressTick, roamFailsAtSpot, roamEscapeUntil, nextRoamScanTick, roamConsecutiveFails;
    private double roamBest;
    private boolean sawStronghold, ascendStair;
    private long lastMarkedEndCell = Long.MIN_VALUE;
    private Point pendingRelocate;
    private int relocateAscendTick, relocateBestY;

    // the leg currently being walked
    private Point legTo;
    private Point detourTo;
    private int legUntil, detourUntil, sidesteps;
    private double legBest;
    private int legProgressTick;

    Explorer(CompanionEntity me, EntityBody body) { this.me = me; this.body = body; }

    boolean active() { return task != null; }

    String describe() {
        return switch (phase) {
            case "watch" -> "watching which way the eye flies";
            case "retrieve" -> "fetching the eye back";
            case "portal" -> "getting through a portal";
            case "end" -> "looking for the end portal room";
            case "leg" -> task != null && task.kind().equals("fortress") ? "sweeping for a fortress"
                    : task != null && task.kind().equals("stronghold") ? "walking to the next eye throw"
                    : "exploring " + (task == null ? "" : task.kind());
            case "find" -> "searching for " + (findTarget == null ? "?" : findTarget.id());
            default -> "exploring";
        };
    }

    Status explore(Goal.Explore goal) {
        body.markWork();
        if (!goal.equals(task) || me.tickCount - lastCallTick > 1200) start(goal);
        lastCallTick = me.tickCount;
        Status st = step();
        if (st != Status.RUNNING) task = null; // the same order again starts afresh, it does not resume a finished search
        return st;
    }

    private void start(Goal.Explore goal) {
        task = goal;
        bearings.clear();
        throwsUsed = 0;
        confirmed = false;
        estimate = null;
        walkTarget = null;
        sweepAt = 0;
        origin = here();
        detourTo = null;
        sidesteps = 0;
        headingToFound = false;
        findTarget = null; findPlan = null; locatorUsed = false; findRouteLogged = "";
        portalLegTried = false;
        endStartedAt = me.tickCount;
        endProgressTick = me.tickCount;
        endBest = Double.MAX_VALUE;
        digDir = 0;
        digTurns = 0;
        shaftRelocates = 0;
        oceanProbes = 0;
        endApproachFails = 0;
        searchingDryLand = false;
        oceanFloorEntryTried = false;
        seafloorTarget = null;
        seafloorUntil = 0;
        cachedEmptyFrames = new ArrayList<>();
        cachedPortal = null;
        visitedEndCells.clear();
        skippedEndCells.clear();
        triedShafts.clear();
        roamTarget = null;
        roamUntil = 0;
        roamProgressTick = 0;
        roamFailsAtSpot = 0;
        roamEscapeUntil = 0;
        nextRoamScanTick = 0;
        roamConsecutiveFails = 0;
        roamBest = Double.MAX_VALUE;
        sawStronghold = false;
        ascendStair = false;
        lastMarkedEndCell = Long.MIN_VALUE;
        pendingRelocate = null;
        lastRoamFailPos = null;
        digY = me.getBlockY();
        lastDigY = me.getBlockY();
        lastDigMovePos = me.blockPosition();
        lastDigMoveTick = me.tickCount;
        endOrigin = here();
        body.dbg("explore " + goal.kind() + (goal.distance() > 0 ? " " + goal.distance() : "") + " from " + me.blockPosition().toShortString());
        double[] heading = Exploration.heading(goal.kind());
        if (heading != null) {
            int distance = goal.distance() > 0 ? goal.distance() : DEFAULT_LEG;
            beginLeg(origin.plus(heading[0] * distance, heading[1] * distance), "done");
        } else if (goal.kind().equals("fortress")) {
            sweep = Exploration.fortressSweep(origin, DEFAULT_LEG, 384, 6);
            beginLeg(sweep.get(sweepAt++), "sweep");
        } else if (goal.kind().equals("nether") || goal.kind().equals("overworld")) {
            phase = "portal";
        } else if (goal.kind().equals("end")) {
            if (!body.dimensionId().equals("minecraft:overworld")) {
                phase = "end";
                return;
            }
            Point sh = rememberedStronghold();
            if (sh != null) {
                endOrigin = sh;
                if (here().dist(sh) > 48) {
                    int surfY = surfaceYHere();
                    body.dbg("explore end: returning to remembered stronghold around "
                            + (int) sh.x() + ", " + (int) sh.z());
                    if (me.getBlockY() < surfY - 4) {
                        beginEndAscend(sh);
                    } else {
                        beginEndApproachHop();
                    }
                    return;
                }
            }
            phase = "end";
        } else if (goal.kind().startsWith("biome:") || goal.kind().startsWith("structure:")
                || goal.kind().startsWith("other:")) {
            findTarget = Locator.target(goal.kind());
            phase = "find";
        } else if (goal.kind().equals("stronghold")) {
            phase = "throw";
        } else {
            // Finding is biome/xyz-scoped: unknown kinds are excluded named,
            // never eye-thrown wandering (docs/finding-and-exploration.md).
            findTarget = Locator.target(goal.kind());
            phase = "find";
        }
    }

    private Status step() {
        if (task.kind().equals("nether") || task.kind().equals("overworld"))
            return portalStep(task.kind().equals("nether") ? "minecraft:the_nether" : "minecraft:overworld");
        if (task.kind().equals("end")) return endStep();
        // Structure blocks in already-loaded chunks end the search wherever in it we are.
        if (me.tickCount % 10 == 0 && Budget.heavy(body.level())) {
            if (task.kind().equals("fortress")) {
                BlockPos found = scan(FORTRESS_BLOCKS, 28, 6);
                if (found == null && !body.level().getEntitiesOfClass(Blaze.class, me.getBoundingBox().inflate(32)).isEmpty())
                    found = me.blockPosition();
                if (found != null && !headingToFound) {
                    headingToFound = true;
                    body.say("Nether brick this way - that should be the fortress, around " + found.getX() + ", " + found.getZ() + ".");
                    beginLeg(new Point(found.getX(), found.getZ()), "found");
                }
            } else if (task.kind().equals("stronghold") && throwsUsed > 0) {
                // Only stop early on an exposed end portal frame, or stronghold bricks underground near the
                // triangulated estimate; surface ruined portals and ocean ruins far away must not stop the walk.
                BlockPos found = scan(Set.of("minecraft:end_portal_frame"), 20, 1);
                if (found == null && estimate != null && here().dist(estimate) <= 128) {
                    BlockPos bricks = scan(STRONGHOLD_BLOCKS, 20, 4);
                    if (bricks != null && bricks.getY() < 50) found = bricks;
                }
                if (found != null) {
                    rememberStronghold(found);
                    body.say("Stronghold blocks here, around " + found.getX() + ", " + found.getZ() + " - this is it.");
                    me.getNavigation().stop();
                    return Status.SUCCESS;
                }
            }
        }
        return switch (phase) {
            case "find" -> findStep();
            case "throw" -> throwEye();
            case "watch" -> watchEye();
            case "retrieve" -> retrieveEye();
            case "leg" -> walkLeg();
            default -> Status.FAILED;
        };
    }

    // ---- finding: biome/structure via locator item or biome/xyz fallback -----------------------

    private Status findStep() {
        var decision = Locator.decide(findTarget, body.carriedLocators(), null);
        if (!findRouteLogged.equals(decision.route().name())) {
            findRouteLogged = decision.route().name();
            body.dbg("find: " + findTarget.kind() + " " + findTarget.id() + " route=" + decision.route()
                    + " " + decision.reason());
        }
        switch (decision.route()) {
            case EXCLUDED -> { body.fail(decision.reason()); return Status.FAILED; }
            case COMPASS -> {
                if (!locatorUsed) { locatorUsed = true; body.useLocator(decision.item()); return Status.RUNNING; }
                body.say("The compass puts " + findTarget.id() + " around "
                        + decision.x() + ", " + decision.z() + " - heading there.");
                beginLeg(new Point(decision.x(), decision.z()), "found");
                return Status.RUNNING;
            }
            default -> { return fallbackSearch(); }
        }
    }

    /** No usable locator: systematic ring/bearing legs, checking biome/structure at each. */
    private Status fallbackSearch() {
        if (findTarget.kind() == Locator.Kind.BIOME && body.biomeHere().equals(findTarget.id())) {
            body.say("This is " + findTarget.id() + ", around " + me.getBlockX() + ", " + me.getBlockZ() + ".");
            return Status.SUCCESS;
        }
        if (findPlan == null) {
            findPlan = new dev.playertwo.core.plan.SearchPlan(me.getBlockX(), me.getBlockZ(),
                    (x, z) -> KnowledgeLoader.habitatScore(body.level(), findTarget.id(), x, z));
            body.dbg("find: fallback biome/xyz search " + findPlan.describe());
        }
        if (findPlan.exhausted()) {
            body.fail("searched every ring/bearing around " + findPlan.describe()
                    + " without finding " + findTarget.id());
            return Status.FAILED;
        }
        int[] xz = findPlan.legTarget();
        findPlan.advance("leg");
        beginLeg(new Point(xz[0], xz[1]), "find");
        return Status.RUNNING;
    }

    // ---- stronghold: throw, watch, fetch back, triangulate ------------------------------------

    private Status throwEye() {
        if (body.count("minecraft:ender_eye") <= 0) {
            body.fail("I need an eye of ender to find the stronghold - give me one, or ask me to get one first");
            return Status.FAILED;
        }
        if (throwsUsed >= MAX_THROWS) {
            body.fail("I've thrown " + MAX_THROWS + " eyes and still only have a direction"
                    + (bearings.isEmpty() ? "" : " (" + bearings.get(bearings.size() - 1).compass() + ")"));
            return Status.FAILED;
        }
        me.getNavigation().stop();
        body.removeItems("minecraft:ender_eye", 1);
        ServerPlayer fake = body.fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        ItemStack hand = new ItemStack(Items.ENDER_EYE);
        fake.setItemInHand(InteractionHand.MAIN_HAND, hand);
        // The ordinary item use a player makes. Whatever it knows about the world stays inside it:
        // only the spawned eye's flight is observed below.
        fake.gameMode.useItem(fake, body.level(), hand, InteractionHand.MAIN_HAND);
        me.swing(InteractionHand.MAIN_HAND);
        ItemStack after = fake.getItemInHand(InteractionHand.MAIN_HAND);
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        EyeOfEnder eye = body.level().getEntitiesOfClass(EyeOfEnder.class, me.getBoundingBox().inflate(8))
                .stream().filter(e -> e.tickCount <= 2).findFirst().orElse(null);
        if (eye == null) {
            if (!after.isEmpty()) body.keepOrDrop(after); // not consumed: it never flew
            body.fail("the eye didn't fly - there's no stronghold to find from here (wrong dimension, or none generated)");
            body.dbg("explore: eye did not fly");
            return Status.FAILED;
        }
        // A consumed eye is the flying one (it may be picked back up); a hand still holding one in
        // creative-style use is the same eye, not a second one to hand back.
        throwsUsed++;
        eyeId = eye.getId();
        throwAt = me.position();
        eyeLast = eye.position();
        phase = "watch";
        phaseUntil = me.tickCount + 160;
        body.dbg("explore: eye thrown (#" + throwsUsed + ")");
        return Status.RUNNING;
    }

    private Status watchEye() {
        body.patient(); // standing still on purpose, watching
        me.getNavigation().stop();
        var eye = body.level().getEntity(eyeId);
        if (eye != null && eye.isAlive()) {
            eyeLast = eye.position();
            me.getLookControl().setLookAt(eyeLast.x, eyeLast.y, eyeLast.z);
            if (me.tickCount % 20 == 0 && !eye.chunkPosition().equals(me.chunkPosition())) {
                AreaKeeper.keepDestination(body.level().getServer(), body.dimensionId(), eye.blockPosition());
            }
            if (me.tickCount < phaseUntil) return Status.RUNNING;
        }
        double dx = eyeLast.x - throwAt.x, dz = eyeLast.z - throwAt.z;
        double flat = Math.hypot(dx, dz);
        boolean timedOutAlive = eye != null && eye.isAlive();
        if (timedOutAlive) {
            body.dbg("explore: eye watch timed out alive after 160 ticks (eyeTicks=" + eye.tickCount
                    + " eyeChunk=" + eye.chunkPosition() + " meChunk=" + me.chunkPosition() + ")");
        }
        body.dbg("explore: eye flew " + String.format(java.util.Locale.ROOT, "%.1f", flat) + " blocks, ending "
                + String.format(java.util.Locale.ROOT, "%.1f", eyeLast.y - throwAt.y) + " up");
        if (flat < 3.5 && !timedOutAlive) {
            // Straight up and down (or down): the stronghold is underfoot, as it is for a player.
            rememberStronghold(me.blockPosition());
            body.say("The eye went " + (eyeLast.y < throwAt.y - 1 ? "down" : "straight up and down") + " here, around "
                    + me.getBlockX() + ", " + me.getBlockZ() + " - the stronghold should be below.");
            return Status.SUCCESS;
        }
        if (flat < 0.25) {
            // Eye froze at the throw point with no usable direction: step slightly and throw again.
            beginLeg(here().plus(24, 24), "throw");
            return Status.RUNNING;
        }
        Bearing bearing = new Bearing(new Point(throwAt.x, throwAt.z), dx, dz);
        bearings.add(bearing);
        body.say("The eye flew " + bearing.compass() + ".");
        phase = "retrieve";
        phaseUntil = me.tickCount + 400;
        return Status.RUNNING;
    }

    private Status retrieveEye() {
        // Walk to where it came down and pick it up if it survived (about one throw in five shatters it).
        // eyeLast.y is ~9 blocks up in the air where the eye ended its flight; aim at the dropped ItemEntity
        // once landed (or the surface/water level beneath eyeLast) so we never pillar into midair.
        Point land = new Point(eyeLast.x, eyeLast.z);
        BlockPos surfaceDrop = waypoint(land);
        ItemEntity dropped = body.level().getEntitiesOfClass(ItemEntity.class,
                new net.minecraft.world.phys.AABB(eyeLast.x, eyeLast.y, eyeLast.z, eyeLast.x, eyeLast.y, eyeLast.z)
                        .inflate(16, 32, 16),
                e -> EntityBody.idOf(e.getItem()).equals("minecraft:ender_eye"))
                .stream().min(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(me))).orElse(null);
        BlockPos target = dropped != null && (dropped.onGround() || dropped.isInWater())
                ? dropped.blockPosition()
                : dropped != null ? waypoint(new Point(dropped.getX(), dropped.getZ())) : surfaceDrop;
        double dx = me.getX() - (target.getX() + 0.5), dz = me.getZ() - (target.getZ() + 0.5);
        boolean close = dx * dx + dz * dz <= 9;
        if ((close && dropped == null) || me.tickCount > phaseUntil || (dropped == null && me.tickCount > phaseUntil - 320)) {
            return decide();
        }
        body.travelNav(target);
        return Status.RUNNING;
    }

    /** After a bearing: where to throw from next, or that we are close enough to call it. */
    private Status decide() {
        if (bearings.size() == 1) {
            // Forward, but offset sideways: the baseline that makes triangulation possible.
            walkTarget = null;
            beginLeg(Exploration.offsetLeg(here(), bearings.get(0), FIRST_FORWARD, FIRST_SIDE), "throw");
            return Status.RUNNING;
        }
        Bearing last = bearings.get(bearings.size() - 1);
        Bearing prev = bearings.get(bearings.size() - 2);
        if (Exploration.overshot(prev, last)) {
            estimate = null;
            confirmed = false;
            walkTarget = null;
            double back = Math.min(MAX_LEG, Math.max(32, here().dist(prev.from()) * 0.5));
            double side = Math.min(96, back * 0.5);
            body.dbg("explore: overshot stronghold, stepping back (" + (int) back + ", side " + (int) side + ")");
            beginLeg(Exploration.offsetLeg(here(), last, back, side), "throw");
            return Status.RUNNING;
        }
        var hit = Exploration.bestIntersect(bearings.subList(0, bearings.size() - 1), last);
        if (hit.isPresent()) {
            estimate = hit.get();
        } else if (estimate != null && Exploration.agreesWithEstimate(here(), last, estimate)) {
            body.dbg("explore: bearing confirms stronghold estimate " + (int) estimate.x() + ", " + (int) estimate.z());
        } else {
            // Near-parallel with no valid prior estimate (or diverged): step sideways for a fresh baseline.
            estimate = null;
            confirmed = false;
            walkTarget = null;
            body.dbg("explore: bearings too parallel, sidestepping for a baseline");
            beginLeg(Exploration.offsetLeg(here(), last, 32, 128), "throw");
            return Status.RUNNING;
        }
        Point at = estimate;
        double away = here().dist(at);
        body.dbg("explore: triangulated stronghold estimate " + (int) at.x() + ", " + (int) at.z()
                + " (" + (int) away + " blocks away)");
        if (away <= 8 || (away <= AT_STRONGHOLD && confirmed)) {
            rememberStronghold(new BlockPos((int) Math.round(at.x()), me.getBlockY(), (int) Math.round(at.z())));
            body.say("Two eyes agree the stronghold is around " + (int) at.x() + ", " + (int) at.z() + " - dig down there.");
            return Status.SUCCESS;
        }
        if (away <= CLOSE_ENOUGH) {
            if (confirmed && here().dist(prev.from()) <= CLOSE_ENOUGH) {
                rememberStronghold(new BlockPos((int) Math.round(at.x()), me.getBlockY(), (int) Math.round(at.z())));
                body.say("Two eyes agree the stronghold is around " + (int) at.x() + ", " + (int) at.z() + " - dig down there.");
                return Status.SUCCESS;
            }
            confirmed = true;
            walkTarget = at;
            beginLeg(at, "throw"); // walk directly onto the estimate for a confirmation throw
            return Status.RUNNING;
        }
        body.say("The eyes put the stronghold about " + (int) away + " blocks " + last.compass() + ".");
        // Walk toward the estimate in MAX_LEG hops without wasting eyes at every hop: only re-throw
        // after CHECK_LEG blocks (when far) or upon arriving at the estimate itself.
        walkTarget = away <= DIRECT_WALK_DIST ? at : Exploration.cappedLeg(here(), at, CHECK_LEG, 0);
        beginWalkHop();
        return Status.RUNNING;
    }

    private void beginWalkHop() {
        double rem = here().dist(walkTarget);
        if (rem <= MAX_LEG) {
            beginLeg(walkTarget, "throw");
        } else {
            beginLeg(Exploration.cappedLeg(here(), walkTarget, MAX_LEG, 0), "walk");
        }
    }

    // ---- walking a leg -------------------------------------------------------------------------

    private void beginLeg(Point to, String after) {
        body.stuckAbort(); // discard any stale abort from a previous phase before starting this leg
        legTo = to;
        afterLeg = after;
        phase = "leg";
        detourTo = null;
        sidesteps = 0;
        legBest = here().dist(to);
        legProgressTick = me.tickCount;
        legUntil = me.tickCount + (int) (legBest * 10) + 1200;
        body.dbg("explore: leg to " + (int) to.x() + ", " + (int) to.z() + " (" + (int) legBest + " blocks), then " + after);
    }

    private Status walkLeg() {
        if (afterLeg.equals("end") && searchingDryLand && me.tickCount % 20 == 0) {
            Point dry = findDryShaftSite(endOrigin);
            if (dry != null) {
                searchingDryLand = false;
                triedShafts.add(dry);
                body.dbg("explore: spotted dry shaft site while probing at " + (int) dry.x() + ", " + (int) dry.z());
                beginLeg(dry, "end");
                return Status.RUNNING;
            }
        }
        if (afterLeg.equals("end") && me.getBlockY() < surfaceYHere() - 10
                && !body.level().canSeeSky(me.blockPosition().above())
                && !(me.isInWater() && body.level().canSeeSky(me.blockPosition().above()))) {
            body.dbg("explore: surface leg to " + (int) legTo.x() + ", " + (int) legTo.z()
                    + " still underground at y=" + me.getBlockY() + ", ascending first");
            beginEndAscend(legTo);
            return Status.RUNNING;
        }
        Point at = here();
        double away = at.dist(legTo);
        BlockPos legWp = waypoint(legTo);
        boolean surfaceLeg = afterLeg.equals("end") || afterLeg.equals("end_approach");
        if (away <= 6 && (!surfaceLeg || me.getBlockY() >= legWp.getY() - 8)) return legArrived();
        if (away < legBest - 4) { legBest = away; legProgressTick = me.tickCount; }
        Point aim = detourTo != null && me.tickCount < detourUntil && at.dist(detourTo) > 4 ? detourTo : legTo;
        if (detourTo != null && (me.tickCount >= detourUntil || at.dist(detourTo) <= 4)) {
            detourTo = null;
            aim = legTo;
        }
        BlockPos wp = waypoint(aim);
        boolean skipped = body.navSkippedNear(wp);
        if (skipped || body.stuckAbort() || me.tickCount - legProgressTick > 400) {
            // Blocked (cliff, lava, a wall of terrain, or skipped endpoint): sidestep and try again, a few times, then report.
            if (++sidesteps > 4 || me.tickCount > legUntil) return legFailed();
            double dx = (legTo.x() - at.x()) / Math.max(1, away), dz = (legTo.z() - at.z()) / Math.max(1, away);
            double side = sidesteps % 2 == 0 ? 32 : -32;
            if (skipped && detourTo == null && (afterLeg.equals("throw") || afterLeg.equals("walk") || afterLeg.equals("sweep"))) {
                // Exploratory leg endpoint is inside a skipped obstacle (e.g. tree canopy); shift the waypoint laterally.
                legTo = legTo.plus(-dz * 16 * (sidesteps % 2 == 0 ? 1 : -1), dx * 16 * (sidesteps % 2 == 0 ? 1 : -1));
            }
            detourTo = at.plus(-dz * side + dx * 16, dx * side + dz * 16);
            detourUntil = me.tickCount + 400;
            legProgressTick = me.tickCount;
            aim = detourTo;
            wp = waypoint(aim);
            body.dbg("explore: " + (skipped ? "waypoint skipped" : "blocked") + ", sidestepping (" + sidesteps + ")");
        }
        if (me.tickCount > legUntil) return legFailed();
        double dx = aim.x() - at.x(), dz = aim.z() - at.z();
        double len = Math.max(1, Math.hypot(dx, dz));
        if (me.tickCount % 20 == 0) AreaKeeper.keepAhead(me, dx / len, dz / len);
        // Never teleport on exploration legs: unified A* navigation with sidestepping on blockages.
        body.travelNav(wp);
        return Status.RUNNING;
    }

    private Status legArrived() {
        me.getNavigation().stop();
        return switch (afterLeg) {
            case "done" -> Status.SUCCESS;
            case "found" -> Status.SUCCESS;
            case "find" -> { phase = "find"; yield Status.RUNNING; }
            case "throw" -> { phase = "throw"; yield Status.RUNNING; }
            case "walk" -> {
                if (walkTarget == null || here().dist(walkTarget) <= 12) phase = "throw";
                else beginWalkHop();
                yield Status.RUNNING;
            }
            case "sweep" -> nextSweepLeg();
            case "portal" -> { phase = "portal"; yield Status.RUNNING; }
            case "end_approach" -> { beginEndApproachHop(); yield Status.RUNNING; }
            case "end" -> { phase = "end"; roamTarget = null; roamEscapeUntil = 0; nextRoamScanTick = 0; digTurns = 0; digY = me.getBlockY(); lastDigY = me.getBlockY(); lastDigMovePos = me.blockPosition(); lastDigMoveTick = me.tickCount; yield Status.RUNNING; }
            default -> Status.SUCCESS;
        };
    }

    private Status legFailed() {
        me.getNavigation().stop();
        if (afterLeg.equals("sweep")) return nextSweepLeg(); // one unwalkable leg does not end the sweep
        if (afterLeg.equals("portal")) { phase = "portal"; return Status.RUNNING; } // try the portal from here anyway
        if (afterLeg.equals("end_approach")) {
            if (endOrigin != null && here().dist(endOrigin) <= 48) {
                phase = "end";
                return Status.RUNNING;
            }
            if (endOrigin != null && ++endApproachFails <= 4) {
                Point hop = Exploration.cappedLeg(here(), endOrigin, MAX_LEG, 0);
                double dx = hop.x() - here().x(), dz = hop.z() - here().z();
                double len = Math.max(1, Math.hypot(dx, dz));
                double side = endApproachFails % 2 == 0 ? 48 : -48;
                beginLeg(hop.plus(-dz / len * side, dx / len * side), "end_approach");
                return Status.RUNNING;
            }
            body.fail("I couldn't walk back to the stronghold - the ground blocks it");
            return Status.FAILED;
        }
        if (afterLeg.equals("end") && (endOrigin == null || here().dist(endOrigin) <= 256)) {
            if (me.getBlockY() < surfaceYHere() - 8
                    && !body.level().canSeeSky(me.blockPosition().above())
                    && !(me.isInWater() && body.level().canSeeSky(me.blockPosition().above()))) {
                body.dbg("explore: surface leg blocked underground at " + me.blockPosition().toShortString() + ", ascending first");
                beginEndAscend(legTo);
                return Status.RUNNING;
            }
            phase = "end"; roamTarget = null; roamEscapeUntil = 0; nextRoamScanTick = 0; roamConsecutiveFails = 0;
            digTurns = 0; digY = me.getBlockY(); lastDigY = me.getBlockY(); lastDigMovePos = me.blockPosition(); lastDigMoveTick = me.tickCount;
            return Status.RUNNING;
        }
        if ((afterLeg.equals("throw") || afterLeg.equals("walk")) && body.count("minecraft:ender_eye") > 0) {
            phase = "throw"; // throw from wherever we got to; a bearing from here still counts
            return Status.RUNNING;
        }
        body.fail("I couldn't walk that way - the ground blocks it (cliff, lava or water I can't cross)");
        return Status.FAILED;
    }

    private void beginEndApproachHop() {
        double rem = endOrigin == null ? 0 : here().dist(endOrigin);
        if (rem <= MAX_LEG) {
            beginLeg(endOrigin, "end");
        } else {
            beginLeg(Exploration.cappedLeg(here(), endOrigin, MAX_LEG, 0), "end_approach");
        }
    }

    private Status nextSweepLeg() {
        if (sweepAt >= sweep.size()) {
            body.fail("no fortress found sweeping " + (int) origin.dist(here()) + " blocks from where I started - ask again and I'll sweep on from here");
            return Status.FAILED;
        }
        beginLeg(sweep.get(sweepAt++), "sweep");
        return Status.RUNNING;
    }

    /** Where to aim the walk: surface height where there is a sky and the chunk is loaded, else our own level. */
    private BlockPos waypoint(Point aim) {
        int x = (int) Math.floor(aim.x()), z = (int) Math.floor(aim.z());
        int y = me.getBlockY();
        if (body.level().dimensionType().hasSkyLight() && body.level().hasChunk(x >> 4, z >> 4))
            y = body.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        return new BlockPos(x, y, z);
    }

    // ---- portal travel and entering the end ----------------------------------------------------

    private Status portalStep(String targetDim) {
        if (phase.equals("leg")) return walkLeg();
        Status st = body.navigate(targetDim, null);
        if (st == Status.SUCCESS) { rememberPortal(targetDim); return Status.SUCCESS; }
        if (st == Status.FAILED && !portalLegTried) {
            portalLegTried = true;
            Point to = rememberedPortalLeg();
            if (to != null && here().dist(to) > 24) {
                body.dbg("portal: none nearby; walking back toward the remembered portal at "
                        + (int) to.x() + ", " + (int) to.z());
                body.say("No portal near me - heading back toward the one I remember.");
                beginLeg(to, "portal");
                return Status.RUNNING;
            }
        }
        return st;
    }

    /** Remember roughly where the overworld end of the nether portal is, for the walk back. */
    private void rememberPortal(String targetDim) {
        if (targetDim.equals("minecraft:the_end")) return;
        var spot = targetDim.equals("minecraft:the_nether")
                ? new dev.playertwo.core.work.Spot("minecraft:overworld", me.getBlockX() * 8, me.getBlockY(), me.getBlockZ() * 8)
                : WorldData.spot(body.level(), me.blockPosition());
        WorldData data = WorldData.get(body.level().getServer());
        data.orders(me.dataOwner()).place("nether_portal", spot);
        data.changed();
        body.dbg("portal: remembered the overworld portal around " + spot.x() + ", " + spot.z());
    }

    /** Where to walk to find the portal again, in this dimension's coordinates; null if none is remembered. */
    private Point rememberedPortalLeg() {
        var spot = WorldData.get(body.level().getServer()).orders(me.dataOwner()).place("nether_portal");
        if (spot.isEmpty() || !spot.get().dim().equals("minecraft:overworld")) return null;
        if (body.dimensionId().equals("minecraft:the_nether"))
            return new Point(spot.get().x() / 8.0, spot.get().z() / 8.0);
        if (body.dimensionId().equals("minecraft:overworld"))
            return new Point(spot.get().x(), spot.get().z());
        return null;
    }

    /** Persist the overworld stronghold coordinates so death/respawn during end entry walks back here. */
    private void rememberStronghold(BlockPos pos) {
        if (!body.dimensionId().equals("minecraft:overworld")) return;
        WorldData data = WorldData.get(body.level().getServer());
        data.orders(me.dataOwner()).place("stronghold", WorldData.spot(body.level(), pos));
        data.changed();
        body.dbg("end: remembered stronghold around " + pos.getX() + ", " + pos.getZ());
    }

    private Point rememberedStronghold() {
        if (!body.dimensionId().equals("minecraft:overworld")) return null;
        var spot = WorldData.get(body.level().getServer()).orders(me.dataOwner()).place("stronghold");
        if (spot.isEmpty() || !spot.get().dim().equals("minecraft:overworld")) return null;
        return new Point(spot.get().x(), spot.get().z());
    }

    private Status endStep() {
        if (body.dimensionId().equals("minecraft:the_end")) return Status.SUCCESS;
        if (phase.equals("leg")) return walkLeg();
        if (!body.dimensionId().equals("minecraft:overworld")) {
            body.fail("the end portal is in the overworld, and I'm not");
            return Status.FAILED;
        }
        if (me.tickCount - endStartedAt > 20 * 60 * 25) {
            body.fail("I couldn't reach the end portal room from here");
            return Status.FAILED;
        }
        // Frames and portal blocks in already-loaded chunks, sampled every 20 ticks.
        // Step 1 in X/Y/Z ensures a 1-block-tall 5x5 frame ring is never missed by even/odd parity,
        // and checking the block type first avoids raycasting stone/air cells.
        List<BlockPos> emptyFrames = new ArrayList<>();
        BlockPos portal = null, nearestFrame = null;
        if (me.tickCount % 20 != 0) {
            cachedEmptyFrames.removeIf(q -> {
                BlockState st = body.level().getBlockState(q);
                return !st.is(Blocks.END_PORTAL_FRAME) || st.getValue(EndPortalFrameBlock.HAS_EYE);
            });
            emptyFrames = cachedEmptyFrames;
            portal = cachedPortal;
            nearestFrame = emptyFrames.stream()
                    .min(java.util.Comparator.comparingDouble(q -> q.distSqr(me.blockPosition()))).orElse(null);
        } else {
            BlockPos c = me.blockPosition();
            BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
            for (int x = -32; x <= 32; x++) for (int z = -32; z <= 32; z++) {
                if (!body.level().hasChunk((c.getX() + x) >> 4, (c.getZ() + z) >> 4)) continue;
                for (int y = -20; y <= 20; y++) {
                    m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                    BlockState state = body.level().getBlockState(m);
                    boolean isPortal = state.is(Blocks.END_PORTAL);
                    boolean isFrame = !isPortal && state.is(Blocks.END_PORTAL_FRAME);
                    if (!isPortal && !isFrame) continue;
                    if (!body.visible(m)) continue; // one sensing rule: frames found when the room is exposed, not x-rayed
                    if (isPortal) portal = m.immutable();
                    else if (!state.getValue(EndPortalFrameBlock.HAS_EYE))
                        emptyFrames.add(m.immutable());
                }
            }
            // A sampled frame's neighbours may be empty too; collect the whole ring around the first hit.
            if (!emptyFrames.isEmpty()) {
                BlockPos first = emptyFrames.get(0);
                emptyFrames.clear();
                for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) for (int y = -2; y <= 2; y++) {
                    BlockPos p = first.offset(x, y, z);
                    BlockState state = body.level().getBlockState(p);
                    if (state.is(Blocks.END_PORTAL_FRAME) && !state.getValue(EndPortalFrameBlock.HAS_EYE))
                        emptyFrames.add(p);
                }
                nearestFrame = emptyFrames.stream()
                        .min(java.util.Comparator.comparingDouble(p -> p.distSqr(me.blockPosition()))).orElse(null);
                body.dbg("end: " + emptyFrames.size() + " empty frames near " + first.toShortString()
                        + ", nearest " + (nearestFrame == null ? "none" : nearestFrame.toShortString()));
            }
            cachedEmptyFrames = new ArrayList<>(emptyFrames);
            cachedPortal = portal;
            if (portal != null) rememberStronghold(portal);
            else if (nearestFrame != null) rememberStronghold(nearestFrame);
        }
        if (portal != null) {
            phase = "end"; pendingRelocate = null;
            if (me.blockPosition().distSqr(portal) > 30 * 30) { body.travelNav(portal); return Status.RUNNING; }
            return body.navigate("minecraft:the_end", null);
        }
        if (nearestFrame != null) {
            phase = "end"; pendingRelocate = null;
            double d = me.blockPosition().distSqr(nearestFrame);
            if (d < endBest - 4) { endBest = d; endProgressTick = me.tickCount; }
            if (d <= 25) {
                if (body.count("minecraft:ender_eye") <= 0) {
                    body.fail("the end portal frames need eyes of ender and I have none left");
                    return Status.FAILED;
                }
                if (me.tickCount % 10 == 0) {
                    body.dbg("end: filling frame at " + nearestFrame.toShortString());
                    body.useOn(nearestFrame, "minecraft:ender_eye");
                    endProgressTick = me.tickCount;
                    cachedEmptyFrames.removeIf(q -> {
                        BlockState st = body.level().getBlockState(q);
                        return !st.is(Blocks.END_PORTAL_FRAME) || st.getValue(EndPortalFrameBlock.HAS_EYE);
                    });
                    if (cachedEmptyFrames.isEmpty()) cachedPortal = findLitPortalNear(nearestFrame);
                }
                return Status.RUNNING;
            }
            if (me.tickCount - endProgressTick > 600 && nearestFrame.getY() < me.getBlockY() - 2) {
                // The room is below and walking isn't getting there: dig a staircase toward it.
                digDir = Math.abs(nearestFrame.getX() - me.getBlockX()) >= Math.abs(nearestFrame.getZ() - me.getBlockZ())
                        ? (nearestFrame.getX() >= me.getBlockX() ? 0 : 2)
                        : (nearestFrame.getZ() >= me.getBlockZ() ? 1 : 3);
                endProgressTick = me.tickCount;
                return digStair();
            }
            body.travelNav(nearestFrame);
            return Status.RUNNING;
        }
        if (phase.equals("end_ascend") && pendingRelocate != null) {
            BlockPos cur = me.blockPosition();
            int surfY = surfaceYHere();
            if (me.getBlockY() > relocateBestY + 1) {
                relocateBestY = me.getBlockY();
                relocateAscendTick = me.tickCount;
            }
            if (cur.getY() < 55) {
                for (BlockPos adj : List.of(cur.above(2), cur.offset(1, 1, 0), cur.offset(-1, 1, 0),
                        cur.offset(0, 1, 1), cur.offset(0, 1, -1))) {
                    if (!body.level().getFluidState(adj).isEmpty() && body.placeBlock(adj)) {
                        body.dbg("end: plugged fluid while ascending at " + adj.toShortString());
                        break;
                    }
                }
            }
            boolean inOpenSkyWater = me.isInWater() && body.level().canSeeSky(cur.above());
            boolean atSurf = me.getBlockY() >= surfY - 4 || inOpenSkyWater;
            if (!atSurf) {
                if (!ascendStair) {
                    if (me.tickCount - relocateAscendTick <= 400 && body.escapeIfUnderground()) return Status.RUNNING;
                    ascendStair = true;
                    digDir = dirToward(pendingRelocate);
                    lastDigMovePos = cur;
                    lastDigMoveTick = me.tickCount;
                    body.dbg("end: escape stalled at y=" + cur.getY() + ", carving staircase up toward "
                            + (int) pendingRelocate.x() + ", " + (int) pendingRelocate.z());
                }
                if (me.tickCount - relocateAscendTick <= 1200) return digStairUp();
                body.fail("I couldn't climb back out to relocate the stronghold shaft");
                return Status.FAILED;
            }
            if (body.escaping() && me.tickCount - relocateAscendTick <= 200) {
                // Let Navigation.ascend() observe surfaceHere() / open-sky water and clear escaping=false.
                if (body.escapeIfUnderground() && body.escaping()) return Status.RUNNING;
            }
            Point dest = pendingRelocate;
            pendingRelocate = null;
            ascendStair = false;
            if (dest.equals(endOrigin) && here().dist(endOrigin) > MAX_LEG) beginEndApproachHop();
            else beginLeg(dest, "end");
            return Status.RUNNING;
        }
        // Inside or adjacent to visible stronghold rooms/corridors: explore connected passages before digging past them.
        Status roamStatus = roamStronghold();
        if (roamStatus != null) return roamStatus;
        Status waterEntry = handleSurfaceWater();
        if (waterEntry != null) return waterEntry;
        // No frames or connected stronghold frontiers in loaded chunks: dig down from here, scanning as we go.
        if (me.getBlockY() <= -45) {
            if (roamEscapeUntil > 0) {
                roamEscapeUntil = 0;
                roamFailsAtSpot = 0;
                return Status.RUNNING;
            }
            if (relocateShaft("reached Y=" + me.getBlockY() + " with no portal room")) return Status.RUNNING;
            body.fail("I dug down to " + me.getBlockY() + " and found no end portal room - the stronghold estimate must be off");
            return Status.FAILED;
        }
        return digStair();
    }

    /** Avoid burning shaft relocations trying to dig open ocean water: find dry land or burrow under shallow seafloor. */
    private Status handleSurfaceWater() {
        if (sawStronghold) return null;
        if (seafloorTarget != null) return stepSeafloorEntry();
        BlockPos p = me.blockPosition();
        if (p.getY() < 52) return null;
        if (body.level().getFluidState(p).isEmpty() && body.level().getFluidState(p.above()).isEmpty()) return null;
        Point dry = findDryShaftSite(endOrigin);
        if (dry != null && here().dist(dry) >= 6) {
            triedShafts.add(dry);
            searchingDryLand = false;
            body.dbg("end: surface water at " + p.toShortString() + ", moving to dry site " + (int) dry.x() + ", " + (int) dry.z());
            beginLeg(dry, "end");
            return Status.RUNNING;
        }
        if (oceanProbes < 4) {
            int[][] probes = {{48, 0}, {-48, 0}, {0, 48}, {0, -48}};
            Point probe = endOrigin.plus(probes[oceanProbes][0], probes[oceanProbes][1]);
            oceanProbes++;
            searchingDryLand = true;
            body.dbg("end: surface ocean around " + p.toShortString() + ", probing #" + oceanProbes
                    + " -> " + (int) probe.x() + ", " + (int) probe.z());
            beginLeg(probe, "end");
            return Status.RUNNING;
        }
        if (!oceanFloorEntryTried) {
            oceanFloorEntryTried = true;
            BlockPos site = findSeafloorSite();
            if (site != null) {
                seafloorTarget = site;
                seafloorUntil = me.tickCount + 800;
                body.dbg("end: no dry land near ocean stronghold, entering via seafloor at " + site.toShortString());
                return stepSeafloorEntry();
            }
        }
        return null;
    }

    private BlockPos findSeafloorSite() {
        ServerLevel level = body.level();
        BlockPos best = null;
        int bestY = -1;
        for (int dx = -48; dx <= 48; dx += 4) for (int dz = -48; dz <= 48; dz += 4) {
            int bx = (int) Math.floor(endOrigin.x()) + dx, bz = (int) Math.floor(endOrigin.z()) + dz;
            if (!level.hasChunk(bx >> 4, bz >> 4)) continue;
            int sy = level.getHeight(Heightmap.Types.OCEAN_FLOOR, bx, bz);
            if (sy < 34 || sy >= 58 || sy <= bestY) continue;
            BlockPos top = new BlockPos(bx, sy - 1, bz);
            BlockState st = level.getBlockState(top);
            if (!st.isSolid() || st.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) continue;
            bestY = sy;
            best = new BlockPos(bx, sy, bz);
        }
        return best;
    }

    private Status stepSeafloorEntry() {
        if (me.tickCount > seafloorUntil) { seafloorTarget = null; return null; }
        ServerLevel level = body.level();
        if (me.getBlockY() > seafloorTarget.getY() - 3
                && me.blockPosition().distSqr(seafloorTarget) > 12) {
            body.travelNav(seafloorTarget);
            return Status.RUNNING;
        }
        BlockPos roof = seafloorTarget.below();
        for (int dy = 1; dy <= 3; dy++) {
            BlockPos c = seafloorTarget.below(dy);
            BlockState st = level.getBlockState(c);
            if (!st.isAir() && st.getFluidState().isEmpty() && !st.is(Blocks.BEDROCK)) {
                if (!body.mayChange(c)) { seafloorTarget = null; return null; }
                body.fakePlayer().gameMode.destroyBlock(c);
                return Status.RUNNING;
            }
        }
        if (me.getBlockY() > seafloorTarget.getY() - 3) {
            body.travelNav(seafloorTarget.below(3));
            return Status.RUNNING;
        }
        if (!level.getBlockState(roof).isSolid()) {
            body.placeBlock(roof);
        }
        seafloorTarget = null;
        return Status.RUNNING;
    }

    private Point findDryShaftSite(Point center) {
        ServerLevel level = body.level();
        Point originCenter = center != null ? center : endOrigin;
        Point best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -80; dx <= 80; dx += 8) {
            for (int dz = -80; dz <= 80; dz += 8) {
                double tx = originCenter.x() + dx, tz = originCenter.z() + dz;
                int bx = (int) Math.floor(tx), bz = (int) Math.floor(tz);
                if (!level.hasChunk(bx >> 4, bz >> 4)) continue;
                int sy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
                if (sy < 58) continue;
                BlockPos top = new BlockPos(bx, sy - 1, bz);
                if (!level.getFluidState(top).isEmpty() || !level.getFluidState(top.above()).isEmpty()) continue;
                Point cand = new Point(tx, tz);
                if (here().dist(cand) < 12) continue;
                if (triedShafts.stream().anyMatch(p -> p.dist(cand) < 24)) continue;
                double d = originCenter.dist(cand);
                if (d < bestDist) { bestDist = d; best = cand; }
            }
        }
        return best;
    }

    private int surfaceYHere() {
        ServerLevel level = body.level();
        int bx = me.getBlockX(), bz = me.getBlockZ();
        if (!level.hasChunk(bx >> 4, bz >> 4)) return 64;
        int[] h = new int[8];
        int i = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) {
            int cx = bx + dx, cz = bz + dz;
            h[i++] = level.hasChunk(cx >> 4, cz >> 4)
                    ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, cx, cz)
                    : 64;
        }
        java.util.Arrays.sort(h);
        return h[4];
    }

    private void beginEndAscend(Point dest) {
        pendingRelocate = dest;
        phase = "end_ascend";
        relocateAscendTick = me.tickCount;
        relocateBestY = me.getBlockY();
        ascendStair = false;
    }

    private int dirToward(Point dest) {
        if (dest == null) return digDir;
        double dx = dest.x() - me.getX(), dz = dest.z() - me.getZ();
        if (Math.abs(dx) >= Math.abs(dz)) return dx >= 0 ? 0 : 2;
        return dz >= 0 ? 1 : 3;
    }

    private boolean relocateShaft(String reason) {
        if (shaftRelocates >= 6 || endOrigin == null) return false;
        if (triedShafts.isEmpty()) triedShafts.add(endOrigin);
        int[][] dirs = {{64, 0}, {-64, 0}, {0, 64}, {0, -64}, {144, 0}, {-144, 0}};
        int[] d = dirs[shaftRelocates++];
        Point candidate = endOrigin.plus(d[0], d[1]);
        Point dest = reason.contains("flood") ? findDryShaftSite(candidate) : null;
        if (dest == null) dest = candidate;
        triedShafts.add(here());
        triedShafts.add(dest);
        digTurns = 0;
        roamTarget = null;
        roamFailsAtSpot = 0;
        roamConsecutiveFails = 0;
        roamEscapeUntil = 0;
        nextRoamScanTick = 0;
        lastMarkedEndCell = Long.MIN_VALUE;
        int surfY = surfaceYHere();
        if (me.getBlockY() < surfY - 4) {
            beginEndAscend(dest);
            body.dbg("end: " + reason + " at " + me.blockPosition().toShortString()
                    + ", ascending before relocating shaft #" + shaftRelocates + " -> " + (int) dest.x() + ", " + (int) dest.z());
        } else {
            body.dbg("end: " + reason + " at " + me.blockPosition().toShortString() + ", relocating shaft #" + shaftRelocates
                    + " -> " + (int) dest.x() + ", " + (int) dest.z());
            beginLeg(dest, "end");
        }
        return true;
    }

    private BlockPos findLitPortalNear(BlockPos center) {
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) for (int y = -2; y <= 2; y++) {
            BlockPos p = center.offset(x, y, z);
            if (body.level().getBlockState(p).is(Blocks.END_PORTAL)) return p;
        }
        return null;
    }

    private static long endCellKey(BlockPos p) {
        return BlockPos.asLong(p.getX() >> 2, p.getY() >> 1, p.getZ() >> 2);
    }

    private static boolean isStrongholdBlock(BlockState s) {
        return s.is(Blocks.STONE_BRICKS)
                || s.is(Blocks.MOSSY_STONE_BRICKS)
                || s.is(Blocks.CRACKED_STONE_BRICKS)
                || s.is(Blocks.CHISELED_STONE_BRICKS)
                || s.is(Blocks.INFESTED_STONE_BRICKS)
                || s.is(Blocks.INFESTED_MOSSY_STONE_BRICKS)
                || s.is(Blocks.INFESTED_CRACKED_STONE_BRICKS)
                || s.is(Blocks.INFESTED_CHISELED_STONE_BRICKS)
                || s.is(Blocks.STONE_BRICK_STAIRS)
                || s.is(Blocks.STONE_BRICK_SLAB)
                || s.is(Blocks.SMOOTH_STONE_SLAB)
                || s.is(Blocks.IRON_BARS);
    }

    private boolean hasVisibleStrongholdBlock(BlockPos around) {
        ServerLevel level = body.level();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -8; x <= 8; x++) for (int z = -8; z <= 8; z++) {
            if (!level.hasChunk((around.getX() + x) >> 4, (around.getZ() + z) >> 4)) continue;
            for (int y = -4; y <= 4; y++) {
                m.set(around.getX() + x, around.getY() + y, around.getZ() + z);
                if (isStrongholdBlock(level.getBlockState(m)) && body.visible(m)) return true;
            }
        }
        return false;
    }

    private static boolean hasNearbyStrongholdBlock(ServerLevel level, BlockPos around, int r) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -r; x <= r; x++) for (int z = -r; z <= r; z++) for (int y = -2; y <= 3; y++) {
            m.set(around.getX() + x, around.getY() + y, around.getZ() + z);
            if (isStrongholdBlock(level.getBlockState(m))) return true;
        }
        return false;
    }

    private static boolean corridorPassable(ServerLevel level, BlockPos p) {
        if (!level.getFluidState(p).isEmpty()) return false;
        BlockState s = level.getBlockState(p);
        if (s.getBlock() instanceof DoorBlock || s.getBlock() instanceof SlabBlock || s.getBlock() instanceof StairBlock)
            return true;
        return s.getCollisionShape(level, p).isEmpty();
    }

    private static boolean strongholdWalkable(ServerLevel level, BlockPos p) {
        if (!corridorPassable(level, p) || !corridorPassable(level, p.above())) return false;
        if (!level.getFluidState(p.below()).isEmpty()) return false;
        BlockState cur = level.getBlockState(p);
        if (cur.getBlock() instanceof SlabBlock || cur.getBlock() instanceof StairBlock) return true;
        return !level.getBlockState(p.below()).getCollisionShape(level, p.below()).isEmpty();
    }

    private BlockPos findStrongholdFrontier() {
        ServerLevel level = body.level();
        BlockPos originPos = me.blockPosition();
        ArrayDeque<BlockPos> q = new ArrayDeque<>();
        Set<Long> seenPos = new HashSet<>();
        q.add(originPos);
        seenPos.add(originPos.asLong());
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        int[] dys = {0, -1, 1};
        int expanded = 0;
        while (!q.isEmpty() && expanded < 6000) {
            BlockPos u = q.poll();
            expanded++;
            long ck = endCellKey(u);
            if (!visitedEndCells.contains(ck) && !skippedEndCells.contains(ck)
                    && !body.navSkippedNear(u)
                    && u.distSqr(originPos) >= 16 && hasNearbyStrongholdBlock(level, u, 3)) {
                return u;
            }
            for (int[] dir : dirs) {
                for (int dy : dys) {
                    BlockPos v = u.offset(dir[0], dy, dir[1]);
                    if (Math.abs(v.getX() - originPos.getX()) > 80 || Math.abs(v.getZ() - originPos.getZ()) > 80
                            || v.getY() < -56 || v.getY() > 55) continue;
                    long vl = v.asLong();
                    if (seenPos.contains(vl)) continue;
                    if (!level.hasChunk(v.getX() >> 4, v.getZ() >> 4)) continue;
                    if (!strongholdWalkable(level, v)) continue;
                    if (dy == 1 && !corridorPassable(level, u.above(2))) continue;
                    if (dy == -1 && !corridorPassable(level, v.above(2))) continue;
                    if (!hasNearbyStrongholdBlock(level, v, 5) && v.distSqr(originPos) > 100) continue;
                    seenPos.add(vl);
                    q.add(v);
                }
            }
        }
        return null;
    }

    /** Mark visible open-room cells around {@code around} visited so corridors advance past already-seen rooms. */
    private void markVisibleStrongholdCells(BlockPos around) {
        if (!sawStronghold || around.getY() > 55) return;
        long curKey = endCellKey(around);
        if (curKey == lastMarkedEndCell) return;
        lastMarkedEndCell = curKey;
        ServerLevel level = body.level();
        for (int dx = -8; dx <= 8; dx += 4) for (int dz = -8; dz <= 8; dz += 4) for (int dy = -2; dy <= 2; dy += 2) {
            BlockPos q = around.offset(dx, dy, dz);
            if (q.getY() < -56 || q.getY() > 55 || q.distSqr(around) > 64) continue;
            long k = endCellKey(q);
            if (visitedEndCells.contains(k)) continue;
            if (hasNearbyStrongholdBlock(level, q, 3) && strongholdWalkable(level, q) && body.visible(q.above())) {
                visitedEndCells.add(k);
            }
        }
    }

    private Status roamStronghold() {
        BlockPos pos = me.blockPosition();
        if (pos.getY() <= 55 && !sawStronghold && me.tickCount % 10 == 0 && hasVisibleStrongholdBlock(pos)) {
            sawStronghold = true;
            rememberStronghold(pos);
            nextRoamScanTick = 0;
            body.dbg("end: entered stronghold near " + pos.toShortString());
        }
        if (sawStronghold && pos.getY() <= 55 && hasNearbyStrongholdBlock(body.level(), pos, 4)) {
            visitedEndCells.add(endCellKey(pos));
            markVisibleStrongholdCells(pos);
        }
        if (roamEscapeUntil > 0) {
            if (me.tickCount >= roamEscapeUntil || (lastRoamFailPos != null && pos.distSqr(lastRoamFailPos) > 4)) {
                roamEscapeUntil = 0;
                roamFailsAtSpot = 0;
                nextRoamScanTick = 0;
            } else {
                return null; // digStair() steps out of the wedged cell
            }
        }
        boolean arrived = false;
        if (roamTarget != null) {
            double d = pos.distSqr(roamTarget);
            if (d <= 9) {
                visitedEndCells.add(endCellKey(roamTarget));
                roamTarget = null;
                roamFailsAtSpot = 0;
                roamConsecutiveFails = 0;
                arrived = true;
            } else if (body.navSkippedNear(roamTarget) || body.stuckAbort()
                    || me.tickCount - roamProgressTick > 220 || me.tickCount > roamUntil) {
                skippedEndCells.add(endCellKey(roamTarget));
                body.dbg("end: stronghold corridor blocked at " + roamTarget.toShortString() + ", trying another");
                roamTarget = null;
                boolean sameSpot = lastRoamFailPos != null && pos.distSqr(lastRoamFailPos) <= 4;
                if (sameSpot) {
                    if (++roamFailsAtSpot >= 2) {
                        skippedEndCells.add(endCellKey(pos));
                        roamFailsAtSpot = 0;
                        if (pos.getY() > -43) {
                            // Multiple targets wedged on the very same standing spot: step out before picking another.
                            roamEscapeUntil = me.tickCount + 30;
                            body.dbg("end: wedged at " + pos.toShortString() + ", stepping out before next frontier");
                            return null;
                        }
                        if (++roamConsecutiveFails >= 8 && relocateShaft("stronghold corridors unreachable")) {
                            return Status.RUNNING;
                        }
                    }
                } else {
                    lastRoamFailPos = pos;
                    roamFailsAtSpot = 1;
                    if (++roamConsecutiveFails >= 8 && relocateShaft("stronghold corridors unreachable")) {
                        return Status.RUNNING;
                    }
                }
                arrived = true;
            } else {
                if (d < roamBest - 4) { roamBest = d; roamProgressTick = me.tickCount; }
                body.travelNav(roamTarget);
                return Status.RUNNING;
            }
        }
        if (!sawStronghold || pos.getY() > 55) return null;
        if (!arrived && me.tickCount < nextRoamScanTick) return null;
        BlockPos next = findStrongholdFrontier();
        if (next == null) {
            nextRoamScanTick = me.tickCount + 20;
            return null;
        }
        roamTarget = next;
        roamBest = pos.distSqr(next);
        roamProgressTick = me.tickCount;
        roamUntil = me.tickCount + 600;
        body.dbg("end: exploring stronghold corridor toward " + next.toShortString());
        body.travelNav(next);
        return Status.RUNNING;
    }

    /** One staircase step down in the current dig direction; turns aside from fluids and every 16 blocks down. */
    private Status digStair() {
        BlockPos p = me.blockPosition();
        if (lastDigMovePos == null || p.distSqr(lastDigMovePos) > 1) {
            lastDigMovePos = p;
            lastDigMoveTick = me.tickCount;
        } else if (body.stuckAbort() || me.tickCount - lastDigMoveTick > 100) {
            digDir = (digDir + 1) % 4;
            digY = me.getBlockY();
            lastDigMoveTick = me.tickCount;
            body.dbg("end: staircase blocked at " + p.toShortString() + ", turning aside");
        }
        if (me.getBlockY() < lastDigY) { lastDigY = me.getBlockY(); digTurns = 0; }
        if (digY - me.getBlockY() >= 16) { digY = me.getBlockY(); digDir = (digDir + 1) % 4; digTurns = 0; }
        int dx = digDir == 0 ? 1 : digDir == 2 ? -1 : 0;
        int dz = digDir == 1 ? 1 : digDir == 3 ? -1 : 0;
        BlockPos feet = p.offset(dx, -1, dz), head = feet.above(), above = head.above();
        for (BlockPos cell : java.util.List.of(feet, head, above, feet.below())) {
            if (!body.level().getFluidState(cell).isEmpty()) {
                if (body.placeBlock(cell)) {
                    digTurns = 0;
                    body.dbg("end: plugged fluid in staircase at " + cell.toShortString());
                    return Status.RUNNING;
                }
                if (++digTurns > 4) {
                    if (relocateShaft("all directions flooded")) return Status.RUNNING;
                    body.fail("lava or water blocks the way down to the stronghold");
                    return Status.FAILED;
                }
                body.dbg("end: fluid in the staircase at " + cell.toShortString() + ", turning aside");
                digDir = (digDir + 1) % 4;
                digY = me.getBlockY();
                return Status.RUNNING;
            }
        }
        for (BlockPos cell : java.util.List.of(above, head, feet)) {
            var state = body.level().getBlockState(cell);
            if (state.isAir() || state.is(net.minecraft.world.level.block.Blocks.END_PORTAL_FRAME)
                    || state.is(net.minecraft.world.level.block.Blocks.BEDROCK)) continue;
            if (!body.mayChange(cell)) {
                body.fail("I'm not allowed to dig through " + cell.toShortString());
                return Status.FAILED;
            }
            body.fakePlayer().gameMode.destroyBlock(cell);
            return Status.RUNNING;
        }
        body.travelNav(feet); // goto(frameCell) through unified navigation, not a vanilla hop
        return Status.RUNNING;
    }

    /** Upward staircase step used when escapeIfUnderground() stalls or cools down while still below surface. */
    private Status digStairUp() {
        BlockPos p = me.blockPosition();
        if (lastDigMovePos == null || p.distSqr(lastDigMovePos) > 1) {
            lastDigMovePos = p;
            lastDigMoveTick = me.tickCount;
        } else if (me.tickCount - lastDigMoveTick > 100) {
            digDir = (digDir + 1) % 4;
            lastDigMoveTick = me.tickCount;
            body.dbg("end: upward staircase blocked at " + p.toShortString() + ", turning aside");
        }
        for (int rot = 0; rot < 4; rot++) {
            int dir = (digDir + rot) % 4;
            int dx = dir == 0 ? 1 : dir == 2 ? -1 : 0;
            int dz = dir == 1 ? 1 : dir == 3 ? -1 : 0;
            BlockPos step = p.offset(dx, 1, dz);
            BlockPos floor = p.offset(dx, 0, dz);
            boolean badDir = false;
            for (BlockPos cell : List.of(p.above(2), step, step.above(), step.above(2))) {
                if (!body.level().getFluidState(cell).isEmpty()) {
                    if (body.placeBlock(cell)) {
                        body.dbg("end: plugged fluid in upward staircase at " + cell.toShortString());
                        digDir = dir;
                        return Status.RUNNING;
                    }
                    badDir = true;
                    break;
                }
            }
            if (badDir) continue;
            if (body.level().getBlockState(floor).getCollisionShape(body.level(), floor).isEmpty()) {
                if (body.placeBlock(floor)) {
                    body.dbg("end: placed step in upward staircase at " + floor.toShortString());
                    digDir = dir;
                    return Status.RUNNING;
                }
                if (body.level().getBlockState(floor).getCollisionShape(body.level(), floor).isEmpty()) continue;
            }
            digDir = dir;
            for (BlockPos cell : List.of(p.above(2), step.above(), step)) {
                var state = body.level().getBlockState(cell);
                if (state.isAir() || !state.getFluidState().isEmpty()
                        || state.is(Blocks.END_PORTAL_FRAME) || state.is(Blocks.BEDROCK)) continue;
                if (!body.mayChange(cell)) { badDir = true; break; }
                body.fakePlayer().gameMode.destroyBlock(cell);
                return Status.RUNNING;
            }
            if (badDir) continue;
            body.travelNav(step);
            return Status.RUNNING;
        }
        // All 4 directions lacked a bridgeable floor (often out of carried scaffold in a cavern):
        // mine one nearby safe wall/ceiling block so placeBlock can build the next upward step.
        BlockPos harvest = findNearbyClimbBlock(p);
        if (harvest != null) {
            body.fakePlayer().gameMode.destroyBlock(harvest);
            return Status.RUNNING;
        }
        body.escapeIfUnderground();
        return Status.RUNNING;
    }

    private BlockPos findNearbyClimbBlock(BlockPos p) {
        ServerLevel level = body.level();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(p.offset(-3, 0, -3), p.offset(3, 2, 3))) {
            if (q.equals(p) || q.equals(p.above())) continue;
            var state = level.getBlockState(q);
            if (state.isAir() || !state.getFluidState().isEmpty()) continue;
            if (state.getDestroySpeed(level, q) < 0 || state.getCollisionShape(level, q).isEmpty()) continue;
            if (state.is(Blocks.END_PORTAL_FRAME) || state.is(Blocks.BEDROCK) || !body.mayChange(q)) continue;
            boolean fluidAdj = false;
            for (Direction d : Direction.values()) {
                if (!level.getFluidState(q.relative(d)).isEmpty()) { fluidAdj = true; break; }
            }
            if (fluidAdj) continue;
            double d = q.distSqr(p);
            if (d < bestDist) { bestDist = d; best = q.immutable(); }
        }
        return best;
    }

    /**
     * Sampled count of the wanted blocks in already-loaded chunks around the companion; the centroid when at
     * least {@code need} samples hit, else null. Sampling every second block keeps this to a few thousand
     * lookups, and a fortress/stronghold has far more of its blocks than the threshold.
     */
    private BlockPos scan(Set<String> wanted, int radius, int need) {
        BlockPos c = me.blockPosition();
        int hits = 0;
        long sx = 0, sy = 0, sz = 0;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -radius; x <= radius; x += 2) for (int z = -radius; z <= radius; z += 2) {
            if (!body.level().hasChunk((c.getX() + x) >> 4, (c.getZ() + z) >> 4)) continue;
            for (int y = -16; y <= 16; y += 2) {
                m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                String id = BuiltInRegistries.BLOCK.getKey(body.level().getBlockState(m).getBlock()).toString();
                // One sensing rule: only structure blocks in line of sight count,
                // same as SeenIndex. A fortress across a lava lake is visible; a
                // stronghold under stone is found by eyes + digging, not sampling.
                if (wanted.contains(id) && body.visible(m)) { hits++; sx += m.getX(); sy += m.getY(); sz += m.getZ(); }
            }
        }
        if (hits < need) return null;
        body.dbg("explore: " + hits + " structure-block samples nearby");
        return new BlockPos((int) (sx / hits), (int) (sy / hits), (int) (sz / hits));
    }

    private Point here() { return new Point(me.getX(), me.getZ()); }
}
