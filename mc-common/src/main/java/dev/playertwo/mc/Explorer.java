package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.category.finding.Exploration;
import dev.playertwo.core.category.finding.Exploration.Bearing;
import dev.playertwo.core.category.finding.Exploration.Point;
import dev.playertwo.core.category.finding.Locator;
import dev.playertwo.core.category.finding.StrongholdFrontier;
import dev.playertwo.core.nav.ProgressGate;
import dev.playertwo.mc.category.finding.DryShoreLocator;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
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
import net.minecraft.world.level.block.state.BlockState;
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
    private static final int MAX_THROWS = 8;
    private static final double FIRST_FORWARD = 160, FIRST_SIDE = 96;
    private static final double MAX_LEG = 256, RETHROW_INTERVAL = 768, CLOSE_ENOUGH = 40;
    private static final Set<String> FORTRESS_BLOCKS = Set.of(
            "minecraft:nether_bricks", "minecraft:cracked_nether_bricks", "minecraft:chiseled_nether_bricks",
            "minecraft:nether_brick_fence", "minecraft:nether_brick_stairs", "minecraft:nether_brick_slab",
            "minecraft:nether_brick_wall", "minecraft:nether_wart");
    private static final Set<String> STRONGHOLD_BLOCKS = Set.of(
            "minecraft:mossy_stone_bricks", "minecraft:cracked_stone_bricks", "minecraft:end_portal_frame");
    private static final Set<String> STRONGHOLD_MASONRY = Set.of(
            "minecraft:stone_bricks", "minecraft:mossy_stone_bricks", "minecraft:cracked_stone_bricks",
            "minecraft:infested_stone_bricks", "minecraft:infested_mossy_stone_bricks", "minecraft:infested_cracked_stone_bricks",
            "minecraft:stone_brick_stairs", "minecraft:smooth_stone_slab",
            "minecraft:iron_bars", "minecraft:iron_door", "minecraft:oak_door", "minecraft:bookshelf");

    private final CompanionEntity me;
    private final EntityBody body;

    private Goal.Explore task;
    private int lastCallTick = -10000;
    private String phase = "";
    private String afterLeg = "";
    private final List<Bearing> bearings = new ArrayList<>();
    private int throwsUsed;
    private boolean confirmed;
    private Point strongholdTarget;
    private double strongholdWalked;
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
    private int endStartedAt, digTurns, digAirTicks, oceanProbes, seafloorUntil, seafloorDrainUntil;
    private boolean searchingDryLand, oceanFloorEntryTried, seafloorCapped;
    private BlockPos seafloorTarget;
    private Point endOrigin;
    private final List<Point> triedShafts = new ArrayList<>();
    private final ProgressGate endGate = new ProgressGate("distance to end portal frame");
    private final StrongholdFrontier frontier = new StrongholdFrontier();
    private final ProgressGate frontierGate = new ProgressGate("distance to stronghold frontier");
    private StrongholdFrontier.Target frontierTarget;
    private boolean strongholdEntered;
    private int lastFrontierScanTick = -10000;
    private int digDir; // 0 east, 1 south, 2 west, 3 north
    private int digY;
    private java.util.List<BlockPos> cachedEmptyFrames = java.util.List.of();
    private BlockPos cachedPortal;

    // the leg currently being walked
    private Point legTo;
    private Point detourTo;
    private int legUntil, detourUntil, sidesteps;
    private final ProgressGate legGate = new ProgressGate("distance to exploration leg");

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
        strongholdTarget = null;
        strongholdWalked = 0;
        sweepAt = 0;
        origin = here();
        detourTo = null;
        sidesteps = 0;
        headingToFound = false;
        findTarget = null; findPlan = null; locatorUsed = false; findRouteLogged = "";
        portalLegTried = false;
        endStartedAt = me.tickCount;
        endGate.reset(me.tickCount);
        frontier.reset();
        frontierGate.reset(me.tickCount);
        frontierTarget = null;
        strongholdEntered = false;
        lastFrontierScanTick = -10000;
        digDir = 0;
        digTurns = 0;
        digAirTicks = 0;
        oceanProbes = 0;
        searchingDryLand = false;
        oceanFloorEntryTried = false;
        clearSeafloorEntry();
        seafloorUntil = 0;
        endOrigin = goal.kind().equals("end") ? here() : null;
        boolean restoredStronghold = false;
        if (goal.kind().equals("end")) {
            var spot = WorldData.get(body.level().getServer()).orders(me.dataOwner()).place("stronghold");
            if (spot.isPresent() && spot.get().dim().equals("minecraft:overworld")) {
                Point saved = new Point(spot.get().x() + 0.5, spot.get().z() + 0.5);
                if (here().dist(saved) <= 256) {
                    endOrigin = saved;
                    restoredStronghold = true;
                }
            }
        }
        digDir = Exploration.chooseDigDir(me.getX(), me.getZ(), endOrigin, 0);
        triedShafts.clear();
        cachedEmptyFrames = java.util.List.of();
        cachedPortal = null;
        digY = me.getBlockY();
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
            if (restoredStronghold && here().dist(endOrigin) > 12) {
                body.dbg("end: closing " + (int) here().dist(endOrigin) + " blocks to remembered stronghold at "
                        + (int) endOrigin.x() + ", " + (int) endOrigin.z());
                beginLeg(endOrigin, "end");
            } else {
                phase = "end";
            }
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
                BlockPos found = scan(STRONGHOLD_BLOCKS, 20, 4);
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
            if (me.tickCount < phaseUntil) return Status.RUNNING;
        }
        double dx = eyeLast.x - throwAt.x, dz = eyeLast.z - throwAt.z;
        double flat = Math.hypot(dx, dz);
        body.dbg("explore: eye flew " + String.format(java.util.Locale.ROOT, "%.1f", flat) + " blocks, ending "
                + String.format(java.util.Locale.ROOT, "%.1f", eyeLast.y - throwAt.y) + " up");
        if (flat < 3.5) {
            // Straight up and down (or down): the stronghold is underfoot, as it is for a player.
            rememberStronghold(me.blockPosition());
            body.say("The eye went " + (eyeLast.y < throwAt.y - 1 ? "down" : "straight up and down") + " here, around "
                    + me.getBlockX() + ", " + me.getBlockZ() + " - the stronghold should be below.");
            return Status.SUCCESS;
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
        BlockPos drop = BlockPos.containing(eyeLast.x, eyeLast.y, eyeLast.z);
        boolean itemThere = body.level().getEntitiesOfClass(ItemEntity.class,
                new net.minecraft.world.phys.AABB(drop).inflate(16),
                e -> EntityBody.idOf(e.getItem()).equals("minecraft:ender_eye")).stream().findAny().isPresent();
        boolean close = me.blockPosition().distSqr(drop) <= 9;
        if ((close && !itemThere) || me.tickCount > phaseUntil || !itemThere && me.tickCount > phaseUntil - 320) {
            return decide();
        }
        body.travelNav(drop);
        return Status.RUNNING;
    }

    /** After a bearing: where to throw from next, or that we are close enough to call it. */
    private Status decide() {
        strongholdTarget = null;
        strongholdWalked = 0;
        if (bearings.size() == 1) {
            // Forward, but offset sideways: the baseline that makes triangulation possible.
            beginLeg(Exploration.offsetLeg(here(), bearings.get(0), FIRST_FORWARD, FIRST_SIDE), "throw");
            return Status.RUNNING;
        }
        Bearing last = bearings.get(bearings.size() - 1);
        var estimate = Exploration.triangulate(bearings);
        if (estimate.isEmpty()) {
            // Near-parallel (or overshot): step sideways for a better angle and throw again.
            body.dbg("explore: bearings too parallel, sidestepping for a baseline");
            beginLeg(Exploration.offsetLeg(here(), last, 32, 128), "throw");
            return Status.RUNNING;
        }
        Point at = estimate.get();
        double away = here().dist(at);
        body.dbg("explore: triangulated stronghold estimate " + (int) at.x() + ", " + (int) at.z()
                + " (" + (int) away + " blocks away)");
        if (away <= CLOSE_ENOUGH) {
            if (confirmed) {
                rememberStronghold(BlockPos.containing(at.x(), me.getY(), at.z()));
                body.say("Two eyes agree the stronghold is around " + (int) at.x() + ", " + (int) at.z() + " - dig down there.");
                return Status.SUCCESS;
            }
            confirmed = true;
            beginLeg(at, "throw"); // one confirmation throw from on top of the estimate
            return Status.RUNNING;
        }
        body.say("The eyes put the stronghold about " + (int) away + " blocks " + last.compass() + ".");
        strongholdTarget = at;
        strongholdWalked = 0;
        beginStrongholdApproach();
        return Status.RUNNING;
    }

    private void beginStrongholdApproach() {
        var step = Exploration.strongholdApproachStep(
                here(), strongholdTarget, strongholdWalked, MAX_LEG, RETHROW_INTERVAL);
        strongholdWalked = step.nextWalked();
        beginLeg(step.legTo(), step.throwNext() ? "throw" : "stronghold-hop");
    }

    // ---- walking a leg -------------------------------------------------------------------------

    private void beginLeg(Point to, String after) {
        legTo = to;
        afterLeg = after;
        phase = "leg";
        detourTo = null;
        sidesteps = 0;
        double legBest = here().dist(to);
        legGate.resetScalar(me.tickCount, legBest, "target=" + (int) to.x() + "," + (int) to.z());
        legUntil = me.tickCount + (int) (legBest * 10) + 1200;
        body.dbg("explore: leg to " + (int) to.x() + ", " + (int) to.z() + " (" + (int) legBest + " blocks), then " + after);
    }

    private Status walkLeg() {
        if (afterLeg.equals("end") && searchingDryLand && me.tickCount % 20 == 0) {
            DryShoreLocator.Result dryRes = findDryShaftSite();
            if (dryRes.found()) {
                searchingDryLand = false;
                Point dry = new Point(dryRes.pos().getX() + 0.5, dryRes.pos().getZ() + 0.5);
                triedShafts.add(dry);
                body.dbg("explore: spotted dry shaft site while probing at " + dryRes.pos().toShortString()
                        + " (" + dryRes.reason() + ")");
                beginLeg(dry, "end");
                return Status.RUNNING;
            }
        }
        Point at = here();
        double away = at.dist(legTo);
        if (away <= 6) return legArrived();
        legGate.observeMin(me.tickCount, away, 4.0,
                "target=" + (int) legTo.x() + "," + (int) legTo.z() + " dist=" + (int) away);
        var legTrip = legGate.trip(me.tickCount, 400);
        if (body.stuckAbort() || legTrip != null) {
            // Blocked (cliff, lava, a wall of terrain): sidestep and try again, a few times, then report.
            if (++sidesteps > 4 || me.tickCount > legUntil) return legFailed();
            double dx = (legTo.x() - at.x()) / Math.max(1, away), dz = (legTo.z() - at.z()) / Math.max(1, away);
            double side = sidesteps % 2 == 0 ? 32 : -32;
            detourTo = at.plus(-dz * side + dx * 16, dx * side + dz * 16);
            detourUntil = me.tickCount + 400;
            legGate.markProgress(me.tickCount, "sidestep " + sidesteps);
            body.dbg("explore: blocked (" + (legTrip != null ? legTrip.message() : "watchdog abort")
                    + "), sidestepping (" + sidesteps + ")");
        }
        if (me.tickCount > legUntil) return legFailed();
        Point aim = detourTo != null && me.tickCount < detourUntil && at.dist(detourTo) > 4 ? detourTo : legTo;
        if (detourTo != null && (me.tickCount >= detourUntil || at.dist(detourTo) <= 4)) detourTo = null;
        double dx = aim.x() - at.x(), dz = aim.z() - at.z();
        double len = Math.max(1, Math.hypot(dx, dz));
        if (me.tickCount % 20 == 0) AreaKeeper.keepAhead(me, dx / len, dz / len);
        body.travelNav(waypoint(aim));
        return Status.RUNNING;
    }

    private Status legArrived() {
        me.getNavigation().stop();
        return switch (afterLeg) {
            case "done" -> Status.SUCCESS;
            case "found" -> Status.SUCCESS;
            case "find" -> { phase = "find"; yield Status.RUNNING; }
            case "throw" -> { phase = "throw"; yield Status.RUNNING; }
            case "stronghold-hop" -> {
                if (strongholdTarget == null) { phase = "throw"; yield Status.RUNNING; }
                beginStrongholdApproach();
                yield Status.RUNNING;
            }
            case "sweep" -> nextSweepLeg();
            case "portal" -> { phase = "portal"; yield Status.RUNNING; }
            case "end" -> {
                digY = me.getBlockY();
                digTurns = 0;
                digDir = Exploration.chooseDigDir(me.getX(), me.getZ(), endOrigin, 0);
                phase = "end";
                yield Status.RUNNING;
            }
            default -> Status.SUCCESS;
        };
    }

    private Status legFailed() {
        me.getNavigation().stop();
        if (afterLeg.equals("sweep")) return nextSweepLeg(); // one unwalkable leg does not end the sweep
        if (afterLeg.equals("portal")) { phase = "portal"; return Status.RUNNING; } // try the portal from here anyway
        if (afterLeg.equals("end")) {
            phase = "end";
            if (seafloorTarget != null) {
                body.fail("couldn't reach seafloor entry at " + seafloorTarget.toShortString());
                clearSeafloorEntry();
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        if ((afterLeg.equals("throw") || afterLeg.equals("stronghold-hop")) && body.count("minecraft:ender_eye") > 0) {
            strongholdTarget = null;
            strongholdWalked = 0;
            phase = "throw"; // throw from wherever we got to; a bearing from here still counts
            return Status.RUNNING;
        }
        body.fail("I couldn't walk that way - the ground blocks it (cliff, lava or water I can't cross)");
        return Status.FAILED;
    }

    private Status nextSweepLeg() {
        if (sweepAt >= sweep.size()) {
            body.fail("no fortress found sweeping " + (int) origin.dist(here()) + " blocks from where I started - ask again and I'll sweep on from here");
            return Status.FAILED;
        }
        beginLeg(sweep.get(sweepAt++), "sweep");
        return Status.RUNNING;
    }

    /** Where to aim the walk: surface height where open-sky and loaded, else our own level (or ceilinged dry floor). */
    private BlockPos waypoint(Point aim) {
        int x = (int) Math.floor(aim.x()), z = (int) Math.floor(aim.z());
        return DryShoreLocator.resolveColumn(body.level(), x, z, me.getBlockY(), 0, false, null).pos();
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

    /** Remember where the stronghold was located, so "enter the end" closes any surface drift first. */
    private void rememberStronghold(BlockPos pos) {
        WorldData data = WorldData.get(body.level().getServer());
        data.orders(me.dataOwner()).place("stronghold", WorldData.spot(body.level(), pos));
        data.changed();
        body.dbg("explore: remembered stronghold around " + pos.getX() + ", " + pos.getZ());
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

    private Status endStep() {
        if (body.dimensionId().equals("minecraft:the_end")) return Status.SUCCESS;
        if (!body.dimensionId().equals("minecraft:overworld")) {
            body.fail("the end portal is in the overworld, and I'm not");
            return Status.FAILED;
        }
        if (me.tickCount - endStartedAt > 20 * 60 * 25) {
            body.fail("I couldn't reach the end portal room from here");
            return Status.FAILED;
        }
        if (phase.equals("leg")) return walkLeg();
        // Frames and portal blocks in already-loaded chunks, sampled like the fortress scan.
        java.util.List<BlockPos> emptyFrames = new ArrayList<>();
        BlockPos portal = null, nearestFrame = null;
        if (me.tickCount % 20 != 0) {
            emptyFrames = cachedEmptyFrames;
            portal = cachedPortal;
            nearestFrame = emptyFrames.stream()
                    .min(java.util.Comparator.comparingDouble(q -> q.distSqr(me.blockPosition()))).orElse(null);
        } else {
            BlockPos c = me.blockPosition();
            BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
            for (int x = -36; x <= 36; x += 2) for (int z = -36; z <= 36; z += 2) {
                if (!body.level().hasChunk((c.getX() + x) >> 4, (c.getZ() + z) >> 4)) continue;
                for (int y = -24; y <= 24; y++) {
                    m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                    var state = body.level().getBlockState(m);
                    boolean isPortal = state.is(net.minecraft.world.level.block.Blocks.END_PORTAL);
                    boolean isEmptyFrame = state.is(net.minecraft.world.level.block.Blocks.END_PORTAL_FRAME)
                            && !state.getValue(net.minecraft.world.level.block.EndPortalFrameBlock.HAS_EYE);
                    if (!isPortal && !isEmptyFrame) continue;
                    if (!body.visible(m)) continue; // one sensing rule: frames found when the room is exposed, not x-rayed
                    if (isPortal) portal = m.immutable();
                    else emptyFrames.add(m.immutable());
                }
            }
            // A sampled frame's neighbours may be empty too; collect the whole ring around the first hit.
            if (!emptyFrames.isEmpty()) {
                BlockPos first = emptyFrames.get(0);
                emptyFrames.clear();
                for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) for (int y = -2; y <= 2; y++) {
                    BlockPos p = first.offset(x, y, z);
                    var state = body.level().getBlockState(p);
                    if (state.is(net.minecraft.world.level.block.Blocks.END_PORTAL_FRAME)
                            && !state.getValue(net.minecraft.world.level.block.EndPortalFrameBlock.HAS_EYE))
                        emptyFrames.add(p);
                }
                nearestFrame = emptyFrames.stream()
                        .min(java.util.Comparator.comparingDouble(p -> p.distSqr(me.blockPosition()))).orElse(null);
                body.dbg("end: " + emptyFrames.size() + " empty frames near " + first.toShortString()
                        + ", nearest " + (nearestFrame == null ? "none" : nearestFrame.toShortString()));
            }
            cachedEmptyFrames = emptyFrames;
            cachedPortal = portal;
        }
        if (portal != null) {
            if (me.blockPosition().distSqr(portal) > 30 * 30) { body.travelNav(portal, true); return Status.RUNNING; }
            return body.navigate("minecraft:the_end", null);
        }
        if (nearestFrame != null) {
            double d = me.blockPosition().distSqr(nearestFrame);
            endGate.observeMin(me.tickCount, d, 4.0, "frame=" + nearestFrame.toShortString() + " distSq=" + (int) d);
            if (d <= 30) {
                if (body.count("minecraft:ender_eye") <= 0) {
                    body.fail("the end portal frames need eyes of ender and I have none left");
                    return Status.FAILED;
                }
                if (me.tickCount % 10 == 0) {
                    body.dbg("end: filling frame at " + nearestFrame.toShortString());
                    body.useOn(nearestFrame, "minecraft:ender_eye");
                }
                return Status.RUNNING;
            }
            var endTrip = endGate.trip(me.tickCount, 600);
            if (endTrip != null && nearestFrame.getY() < me.getBlockY() - 2) {
                // The room is below and walking isn't getting there: dig a staircase toward it.
                digDir = Math.abs(nearestFrame.getX() - me.getBlockX()) >= Math.abs(nearestFrame.getZ() - me.getBlockZ())
                        ? (nearestFrame.getX() >= me.getBlockX() ? 0 : 2)
                        : (nearestFrame.getZ() >= me.getBlockZ() ? 1 : 3);
                endGate.markProgress(me.tickCount, "digging staircase to frame");
                body.dbg("end: " + endTrip.message() + "; digging staircase toward frame");
                return digStair();
            }
            body.travelNav(nearestFrame, true);
            return Status.RUNNING;
        }
        // Fair-play stronghold interior exploration once below surface and masonry is visible.
        if (!strongholdEntered && me.getBlockY() < 45 && scan(STRONGHOLD_BLOCKS, 16, 4) != null) {
            strongholdEntered = true;
            lastFrontierScanTick = -10000;
            body.dbg("end: entered stronghold near " + me.blockPosition().toShortString() + ", switching to corridor frontier");
        }
        if (strongholdEntered) {
            Status explore = stepStrongholdFrontier();
            if (explore != null) return explore;
        }
        // No frames or pending stronghold frontier in loaded chunks: dig down from here, scanning as we go.
        if (me.getBlockY() <= -45) {
            if (strongholdEntered) {
                body.fail("I explored the stronghold down to " + me.getBlockY() + " (visited=" + frontier.visitedCount()
                        + ", failed=" + frontier.failedCount() + ") and found no end portal room");
            } else {
                body.fail("I dug down to " + me.getBlockY() + " and found no end portal room - the stronghold estimate must be off");
            }
            return Status.FAILED;
        }
        Status waterEntry = handleSurfaceWater();
        if (waterEntry != null) return waterEntry;
        return digStair();
    }

    private static boolean isStrongholdMasonry(BlockState st) {
        return STRONGHOLD_MASONRY.contains(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString());
    }

    private static boolean isStrongholdDoorway(BlockState st) {
        if (st.is(Blocks.IRON_BARS)) return true;
        if (st.is(Blocks.OAK_DOOR) || st.is(Blocks.IRON_DOOR)) {
            return st.getValue(net.minecraft.world.level.block.DoorBlock.HALF)
                    == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER
                    && !st.getValue(net.minecraft.world.level.block.DoorBlock.OPEN);
        }
        return false;
    }

    private static boolean hasMasonryWithin(ServerLevel level, BlockPos p, int radius) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    m.set(p.getX() + dx, p.getY() + dy, p.getZ() + dz);
                    if (isStrongholdMasonry(level.getBlockState(m))) return true;
                }
            }
        }
        return false;
    }

    private static boolean isWalkableStrongholdCell(ServerLevel level, BlockPos p) {
        BlockState feet = level.getBlockState(p);
        BlockState head = level.getBlockState(p.above());
        BlockState floor = level.getBlockState(p.below());
        if (!feet.getFluidState().isEmpty() || !head.getFluidState().isEmpty() || !floor.getFluidState().isEmpty()) {
            return false;
        }
        if (!feet.getCollisionShape(level, p).isEmpty() || !head.getCollisionShape(level, p.above()).isEmpty()) {
            return false;
        }
        return !floor.getCollisionShape(level, p.below()).isEmpty();
    }

    private void scanStrongholdFrontier() {
        lastFrontierScanTick = me.tickCount;
        ServerLevel level = body.level();
        BlockPos c = me.blockPosition();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = -14; x <= 14; x++) {
            for (int z = -14; z <= 14; z++) {
                if (!level.hasChunk((c.getX() + x) >> 4, (c.getZ() + z) >> 4)) continue;
                for (int y = -6; y <= 6; y++) {
                    m.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                    BlockState st = level.getBlockState(m);
                    if (isStrongholdDoorway(st)) {
                        if (frontier.isKnownDoorway(m.getX(), m.getY(), m.getZ())) continue;
                        if (!hasMasonryWithin(level, m, 1)) continue;
                        if (!body.visible(m)) continue;
                        frontier.addDoorway(m.getX(), m.getY(), m.getZ());
                    } else if (!frontier.isKnownCell(m.getX(), m.getY(), m.getZ())
                            && isWalkableStrongholdCell(level, m)
                            && hasMasonryWithin(level, m, 3)
                            && body.visible(m)) {
                        frontier.addCell(m.getX(), m.getY(), m.getZ());
                    }
                }
            }
        }
    }

    private Status stepStrongholdFrontier() {
        ServerLevel level = body.level();
        frontier.markVisited(me.getBlockX(), me.getBlockY(), me.getBlockZ());
        if (me.tickCount - lastFrontierScanTick >= 20 || frontierTarget == null) {
            scanStrongholdFrontier();
        }
        if (frontierTarget != null) {
            BlockPos targetPos = new BlockPos(frontierTarget.x(), frontierTarget.y(), frontierTarget.z());
            double dSq = me.blockPosition().distSqr(targetPos);
            frontierGate.observeMin(me.tickCount, dSq, 2.0, "frontier=" + targetPos.toShortString());
            if (frontierTarget.doorway()) {
                if (dSq <= 16) {
                    BlockState st = level.getBlockState(targetPos);
                    if (isStrongholdDoorway(st)) {
                        if (!body.mayChange(targetPos)) {
                            frontier.markFailed(frontierTarget);
                            body.dbg("end: stronghold doorway not modifiable at " + targetPos.toShortString()
                                    + " (visited=" + frontier.visitedCount() + ", pending=" + frontier.pendingCount()
                                    + ", failed=" + frontier.failedCount() + ")");
                            body.clearApproach("stronghold doorway not modifiable");
                            frontierTarget = null;
                        } else {
                            destroyAndAbsorb(targetPos, st);
                            return Status.RUNNING;
                        }
                    } else {
                        frontier.markDoorwayCleared(frontierTarget.x(), frontierTarget.y(), frontierTarget.z());
                        frontierTarget = null;
                        lastFrontierScanTick = -10000;
                        scanStrongholdFrontier();
                    }
                }
            } else if (dSq <= 9) {
                frontier.markVisited(frontierTarget.x(), frontierTarget.y(), frontierTarget.z());
                frontierTarget = null;
                lastFrontierScanTick = -10000;
                scanStrongholdFrontier();
            }
            if (frontierTarget != null && (body.stuckAbort() || frontierGate.trip(me.tickCount, 240) != null)) {
                frontier.markFailed(frontierTarget);
                body.dbg("end: stronghold frontier target failed at " + targetPos.toShortString()
                        + " (visited=" + frontier.visitedCount() + ", pending=" + frontier.pendingCount()
                        + ", failed=" + frontier.failedCount() + ")");
                body.clearApproach("stronghold frontier target failed");
                frontierTarget = null;
            }
        }
        if (frontierTarget == null) {
            frontierTarget = frontier.nextNearest(me.getBlockX(), me.getBlockY(), me.getBlockZ());
            if (frontierTarget == null) return null;
            frontierGate.reset(me.tickCount);
        }
        body.travelNav(new BlockPos(frontierTarget.x(), frontierTarget.y(), frontierTarget.z()), false);
        return Status.RUNNING;
    }

    private boolean isBlockedBySurfaceWater(ServerLevel level, BlockPos p) {
        if (!level.getFluidState(p).isEmpty()
                || !level.getFluidState(p.above()).isEmpty()
                || !level.getFluidState(p.below()).isEmpty()) return true;
        boolean adjFluid = false;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            if (!level.getFluidState(p.relative(d)).isEmpty()
                    || !level.getFluidState(p.below().relative(d)).isEmpty()) {
                adjFluid = true;
                break;
            }
        }
        if (!adjFluid) return false;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            if (DryShoreLocator.isSafeDryStairStep(level, p, d.getStepX(), d.getStepZ())) return false;
        }
        return true;
    }

    /** Avoid burning shaft starts in open ocean water: locate dry shore or shallow seafloor via DryShoreLocator. */
    private Status handleSurfaceWater() {
        if (seafloorTarget != null) return stepSeafloorEntry();
        BlockPos p = me.blockPosition();
        if (body.level().dimensionType().hasCeiling() || p.getY() < 52) return null;
        if (!isBlockedBySurfaceWater(body.level(), p)) return null;
        DryShoreLocator.Result dryRes = findDryShaftSite();
        if (dryRes.found()) {
            Point dry = new Point(dryRes.pos().getX() + 0.5, dryRes.pos().getZ() + 0.5);
            if (here().dist(dry) >= 6) {
                triedShafts.add(dry);
                searchingDryLand = false;
                body.dbg("end: surface water at " + p.toShortString() + ", moving to dry shaft site "
                        + dryRes.pos().toShortString() + " (" + dryRes.reason() + ")");
                beginLeg(dry, "end");
                return Status.RUNNING;
            }
        }
        Point originPt = endOrigin != null ? endOrigin : here();
        if (oceanProbes < 4) {
            int[][] probes = {{48, 0}, {-48, 0}, {0, 48}, {0, -48}};
            Point probe = originPt.plus(probes[oceanProbes][0], probes[oceanProbes][1]);
            oceanProbes++;
            searchingDryLand = true;
            body.dbg("end: surface ocean around " + p.toShortString() + " (" + dryRes.reason()
                    + "), probing #" + oceanProbes + " -> " + (int) probe.x() + ", " + (int) probe.z());
            beginLeg(probe, "end");
            return Status.RUNNING;
        }
        if (!oceanFloorEntryTried) {
            oceanFloorEntryTried = true;
            BlockPos originPos = new BlockPos((int) Math.floor(originPt.x()), p.getY(), (int) Math.floor(originPt.z()));
            DryShoreLocator.Result floorRes = DryShoreLocator.findSeafloorSite(
                    body.level(), originPos, 48, 34, 58, body::skipBlocked);
            if (floorRes.found()) {
                seafloorTarget = floorRes.pos();
                seafloorCapped = false;
                seafloorDrainUntil = 0;
                seafloorUntil = 0;
                searchingDryLand = false;
                Point targetPt = new Point(seafloorTarget.getX() + 0.5, seafloorTarget.getZ() + 0.5);
                body.dbg("end: no dry land near ocean stronghold, entering via seafloor at "
                        + seafloorTarget.toShortString() + " (" + floorRes.reason() + ")");
                if (here().dist(targetPt) > 6) {
                    beginLeg(targetPt, "end");
                    return Status.RUNNING;
                }
                return stepSeafloorEntry();
            }
            body.dbg("end: no dry land or shallow seafloor entry found (" + floorRes.reason() + ")");
        }
        return null;
    }

    private DryShoreLocator.Result findDryShaftSite() {
        Point originPt = endOrigin != null ? endOrigin : here();
        BlockPos originPos = new BlockPos((int) Math.floor(originPt.x()), me.getBlockY(), (int) Math.floor(originPt.z()));
        return DryShoreLocator.findDryShore(
                body.level(), originPos, 80, 48, 58, body.level().getMaxBuildHeight() - 2,
                2, true, 0, pos -> {
                    if (body.skipBlocked(pos)) return true;
                    Point cand = new Point(pos.getX() + 0.5, pos.getZ() + 0.5);
                    if (here().dist(cand) < 12) return true;
                    return triedShafts.stream().anyMatch(t -> t.dist(cand) < 24);
                });
    }

    private void clearSeafloorEntry() {
        seafloorTarget = null;
        seafloorCapped = false;
        seafloorDrainUntil = 0;
        seafloorUntil = 0;
        digAirTicks = 0;
    }

    private void destroyAndAbsorb(BlockPos c, BlockState st) {
        var fake = body.fakePlayer();
        fake.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, body.equipBestTool(st));
        fake.gameMode.destroyBlock(c);
        fake.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.ItemStack.EMPTY);
        body.absorbFresh(new net.minecraft.world.phys.AABB(c).inflate(3.0));
    }

    private Status abortSeafloorEntry(ServerLevel level, BlockPos entry, String reason) {
        boolean inWater = me.isInWater() || !level.getFluidState(me.blockPosition()).isEmpty();
        clearSeafloorEntry();
        if (inWater) {
            body.fail("couldn't complete seafloor entry at " + entry.toShortString() + " (" + reason + ")");
            return Status.FAILED;
        }
        return null;
    }

    private void diveToward(BlockPos target) {
        if (!me.isInWater()) {
            body.travelNav(target);
            return;
        }
        me.getNavigation().stop();
        double dx = (target.getX() + 0.5) - me.getX();
        double dz = (target.getZ() + 0.5) - me.getZ();
        double horiz = Math.hypot(dx, dz);
        if (horiz > 0.2 && me.getY() > target.getY() + 1.0) {
            double vx = dx / horiz * 0.14;
            double vz = dz / horiz * 0.14;
            double vy = Math.max(me.getDeltaMovement().y, 0.0);
            me.setDeltaMovement(vx, vy, vz);
            return;
        }
        me.suppressFloatThisTick();
        double vx = horiz > 0.1 ? dx / horiz * 0.08 : 0.0;
        double vz = horiz > 0.1 ? dz / horiz * 0.08 : 0.0;
        double vy = me.getY() > target.getY() + 0.1 ? -0.30 : me.getDeltaMovement().y;
        me.setDeltaMovement(vx, vy, vz);
    }

    private Status stepSeafloorEntry() {
        if (seafloorUntil == 0) seafloorUntil = me.tickCount + 2400;
        ServerLevel level = body.level();
        BlockPos entry = seafloorTarget;
        if (me.tickCount > seafloorUntil) return abortSeafloorEntry(level, entry, "timeout");
        if (!seafloorCapped) {
            if (me.getBlockY() > entry.getY() - 3 && me.blockPosition().distSqr(entry) > 12) {
                diveToward(entry);
                return Status.RUNNING;
            }
            for (int dy = 1; dy <= 3; dy++) {
                BlockPos c = entry.below(dy);
                BlockState st = level.getBlockState(c);
                if (!st.isAir() && st.getFluidState().isEmpty() && !st.is(Blocks.BEDROCK)) {
                    if (!body.mayChange(c)) return abortSeafloorEntry(level, entry, "cannot modify " + c.toShortString());
                    destroyAndAbsorb(c, st);
                    return Status.RUNNING;
                }
            }
            BlockPos roof = entry.below();
            if (me.getBlockY() > entry.getY() - 3
                    || me.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(roof))) {
                diveToward(entry.below(3));
                return Status.RUNNING;
            }
            if (!level.getBlockState(roof).isSolid() || !level.getFluidState(roof).isEmpty()) {
                String scaffold = body.scaffoldItem();
                if (scaffold == null) {
                    for (int dy = 4; dy <= 5; dy++) {
                        BlockPos c = entry.below(dy);
                        BlockState st = level.getBlockState(c);
                        if (!st.isAir() && st.getFluidState().isEmpty() && !st.is(Blocks.BEDROCK)) {
                            if (!body.mayChange(c)) return abortSeafloorEntry(level, entry, "cannot modify " + c.toShortString());
                            destroyAndAbsorb(c, st);
                            return Status.RUNNING;
                        }
                    }
                    return abortSeafloorEntry(level, entry, "no scaffold block to cap roof");
                }
                if (!body.mayChange(roof)) {
                    return abortSeafloorEntry(level, entry, "cannot modify " + roof.toShortString());
                }
                if (!body.placeScaffold(roof, scaffold)) {
                    return abortSeafloorEntry(level, entry, "placeScaffold failed at " + roof.toShortString());
                }
            }
            if (level.getBlockState(roof).isSolid() && level.getFluidState(roof).isEmpty()) {
                seafloorCapped = true;
                seafloorDrainUntil = me.tickCount + 40;
                body.dbg("end: capped seafloor shaft roof at " + roof.toShortString()
                        + ", waiting for shaft to drain");
            }
            return Status.RUNNING;
        }
        for (int dy = 2; dy <= 5; dy++) {
            if (!level.getFluidState(entry.below(dy)).isEmpty()) {
                if (me.tickCount > seafloorDrainUntil) {
                    body.dbg("end: seafloor shaft did not drain after capping roof");
                    return abortSeafloorEntry(level, entry, "shaft did not drain");
                }
                body.patient();
                return Status.RUNNING;
            }
        }
        for (int dy = 4; dy <= 5; dy++) {
            BlockPos c = entry.below(dy);
            BlockState st = level.getBlockState(c);
            if (!st.isAir() && st.getFluidState().isEmpty() && !st.is(Blocks.BEDROCK)) {
                if (!body.mayChange(c)) return abortSeafloorEntry(level, entry, "cannot modify " + c.toShortString());
                destroyAndAbsorb(c, st);
                return Status.RUNNING;
            }
        }
        if (me.getBlockY() > entry.getY() - 5 || !me.onGround()) {
            if (me.getBlockX() == entry.getX() && me.getBlockZ() == entry.getZ()) {
                me.getNavigation().stop();
                body.patient();
            } else {
                body.travelNav(entry.below(5));
            }
            return Status.RUNNING;
        }
        clearSeafloorEntry();
        digTurns = 0;
        digAirTicks = 0;
        digY = me.getBlockY();
        digDir = Exploration.chooseDigDir(me.getX(), me.getZ(), endOrigin, 0);
        return digStair();
    }

    /** One staircase step down in the current dig direction; turns aside from fluids and every 16 blocks down. */
    private Status digStair() {
        if (!me.onGround()) {
            if (++digAirTicks <= 40) return Status.RUNNING;
        } else {
            digAirTicks = 0;
        }
        if (digY - me.getBlockY() >= 16) {
            digY = me.getBlockY();
            digTurns = 0;
            digDir = Exploration.chooseDigDir(me.getX(), me.getZ(), endOrigin, (digDir + 1) % 4);
        }
        int dx = digDir == 0 ? 1 : digDir == 2 ? -1 : 0;
        int dz = digDir == 1 ? 1 : digDir == 3 ? -1 : 0;
        BlockPos p = me.blockPosition();
        BlockPos feet = p.offset(dx, -1, dz), head = feet.above(), above = head.above();
        if (!DryShoreLocator.isSafeDryStairStep(body.level(), p, dx, dz)) {
            if (++digTurns > 4) {
                body.fail("lava or water blocks the way down to the stronghold");
                return Status.FAILED;
            }
            body.dbg("end: fluid in the staircase near " + feet.toShortString() + ", turning aside");
            digDir = (digDir + 1) % 4;
            digY = me.getBlockY();
            return Status.RUNNING;
        }
        for (BlockPos cell : java.util.List.of(above, head, feet)) {
            var state = body.level().getBlockState(cell);
            if (state.isAir() || state.is(net.minecraft.world.level.block.Blocks.END_PORTAL_FRAME)
                    || state.is(net.minecraft.world.level.block.Blocks.BEDROCK)) continue;
            if (!body.mayChange(cell)) {
                body.fail("I'm not allowed to dig through " + cell.toShortString());
                return Status.FAILED;
            }
            String brokenId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            destroyAndAbsorb(cell, state);
            if (!strongholdEntered && me.getBlockY() < 45 && STRONGHOLD_BLOCKS.contains(brokenId)) {
                strongholdEntered = true;
                lastFrontierScanTick = -10000;
                body.dbg("end: broke " + brokenId + " at " + cell.toShortString() + ", switching to corridor frontier");
            }
            return Status.RUNNING;
        }
        body.travelNav(feet); // goto(frameCell) through unified navigation, not a vanilla hop
        return Status.RUNNING;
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
