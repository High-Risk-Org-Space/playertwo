package dev.playertwo.mc;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.explore.Exploration;
import dev.playertwo.core.explore.Exploration.Bearing;
import dev.playertwo.core.explore.Exploration.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.projectile.EyeOfEnder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * Long-range exploration: finding a stronghold by throwing eyes of ender, finding a fortress by sweeping the
 * nether east-west, and plain cardinal travel far beyond the chunks that happen to be loaded.
 *
 * <p>Plays fair, in the same sense as the rest of the companion (it only targets blocks it could see): an eye is
 * thrown through the ordinary item use a player would make, and only the eye entity's flight is observed — its
 * bearing, never any structure position. Fortress/stronghold blocks are counted only in chunks already loaded
 * (the ones its own area tickets and walking have brought in), sampled the way a player scanning the horizon
 * would notice them. Nothing here calls a structure lookup.
 *
 * <p>Travel is ordinary walking in hops, with the chunks ahead held by {@link AreaKeeper#keepAhead} so new
 * ground exists before it is walked into. No teleporting: a leg that cannot be walked is sidestepped a few
 * times, then reported, rather than skipped over.
 */
final class Explorer {
    private static final int DEFAULT_LEG = 512;
    private static final int MAX_THROWS = 6;
    private static final double FIRST_FORWARD = 160, FIRST_SIDE = 96;
    private static final double MAX_LEG = 256, CLOSE_ENOUGH = 40;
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
    private Point origin;
    private List<Point> sweep = List.of();
    private int sweepAt;
    private boolean headingToFound;

    // the eye currently in the air / on the ground
    private int eyeId = -1;
    private Vec3 throwAt, eyeLast;
    private int phaseUntil;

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
            case "leg" -> task != null && task.kind().equals("fortress") ? "sweeping for a fortress"
                    : task != null && task.kind().equals("stronghold") ? "walking to the next eye throw"
                    : "exploring " + (task == null ? "" : task.kind());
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
        sweepAt = 0;
        origin = here();
        detourTo = null;
        sidesteps = 0;
        headingToFound = false;
        body.dbg("explore " + goal.kind() + (goal.distance() > 0 ? " " + goal.distance() : "") + " from " + me.blockPosition().toShortString());
        double[] heading = Exploration.heading(goal.kind());
        if (heading != null) {
            int distance = goal.distance() > 0 ? goal.distance() : DEFAULT_LEG;
            beginLeg(origin.plus(heading[0] * distance, heading[1] * distance), "done");
        } else if (goal.kind().equals("fortress")) {
            sweep = Exploration.fortressSweep(origin, DEFAULT_LEG, 384, 6);
            beginLeg(sweep.get(sweepAt++), "sweep");
        } else {
            phase = "throw";
        }
    }

    private Status step() {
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
                    body.say("Stronghold blocks here, around " + found.getX() + ", " + found.getZ() + " - this is it.");
                    me.getNavigation().stop();
                    return Status.SUCCESS;
                }
            }
        }
        return switch (phase) {
            case "throw" -> throwEye();
            case "watch" -> watchEye();
            case "retrieve" -> retrieveEye();
            case "leg" -> walkLeg();
            default -> Status.FAILED;
        };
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
        body.travel(drop);
        return Status.RUNNING;
    }

    /** After a bearing: where to throw from next, or that we are close enough to call it. */
    private Status decide() {
        if (bearings.size() == 1) {
            // Forward, but offset sideways: the baseline that makes triangulation possible.
            beginLeg(Exploration.offsetLeg(here(), bearings.get(0), FIRST_FORWARD, FIRST_SIDE), "throw");
            return Status.RUNNING;
        }
        Bearing last = bearings.get(bearings.size() - 1);
        var estimate = Exploration.intersect(bearings.get(bearings.size() - 2), last);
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
                body.say("Two eyes agree the stronghold is around " + (int) at.x() + ", " + (int) at.z() + " - dig down there.");
                return Status.SUCCESS;
            }
            confirmed = true;
            beginLeg(at, "throw"); // one confirmation throw from on top of the estimate
            return Status.RUNNING;
        }
        body.say("The eyes put the stronghold about " + (int) away + " blocks " + last.compass() + ".");
        beginLeg(Exploration.cappedLeg(here(), at, MAX_LEG, 0), "throw");
        return Status.RUNNING;
    }

    // ---- walking a leg -------------------------------------------------------------------------

    private void beginLeg(Point to, String after) {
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
        Point at = here();
        double away = at.dist(legTo);
        if (away <= 6) return legArrived();
        if (away < legBest - 4) { legBest = away; legProgressTick = me.tickCount; }
        if (body.stuckAbort() || me.tickCount - legProgressTick > 400) {
            // Blocked (cliff, lava, a wall of terrain): sidestep and try again, a few times, then report.
            if (++sidesteps > 4 || me.tickCount > legUntil) return legFailed();
            double dx = (legTo.x() - at.x()) / Math.max(1, away), dz = (legTo.z() - at.z()) / Math.max(1, away);
            double side = sidesteps % 2 == 0 ? 32 : -32;
            detourTo = at.plus(-dz * side + dx * 16, dx * side + dz * 16);
            detourUntil = me.tickCount + 400;
            legProgressTick = me.tickCount;
            body.dbg("explore: blocked, sidestepping (" + sidesteps + ")");
        }
        if (me.tickCount > legUntil) return legFailed();
        Point aim = detourTo != null && me.tickCount < detourUntil && at.dist(detourTo) > 4 ? detourTo : legTo;
        if (detourTo != null && (me.tickCount >= detourUntil || at.dist(detourTo) <= 4)) detourTo = null;
        double dx = aim.x() - at.x(), dz = aim.z() - at.z();
        double len = Math.max(1, Math.hypot(dx, dz));
        if (me.tickCount % 20 == 0) AreaKeeper.keepAhead(me, dx / len, dz / len);
        body.travel(waypoint(aim));
        return Status.RUNNING;
    }

    private Status legArrived() {
        me.getNavigation().stop();
        return switch (afterLeg) {
            case "done" -> Status.SUCCESS;
            case "found" -> Status.SUCCESS;
            case "throw" -> { phase = "throw"; yield Status.RUNNING; }
            case "sweep" -> nextSweepLeg();
            default -> Status.SUCCESS;
        };
    }

    private Status legFailed() {
        me.getNavigation().stop();
        if (afterLeg.equals("sweep")) return nextSweepLeg(); // one unwalkable leg does not end the sweep
        if (afterLeg.equals("throw") && body.count("minecraft:ender_eye") > 0) {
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

    /** Where to aim the walk: surface height where there is a sky and the chunk is loaded, else our own level. */
    private BlockPos waypoint(Point aim) {
        int x = (int) Math.floor(aim.x()), z = (int) Math.floor(aim.z());
        int y = me.getBlockY();
        if (body.level().dimensionType().hasSkyLight() && body.level().hasChunk(x >> 4, z >> 4))
            y = body.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        return new BlockPos(x, y, z);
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
                if (wanted.contains(id)) { hits++; sx += m.getX(); sy += m.getY(); sz += m.getZ(); }
            }
        }
        if (hits < need) return null;
        body.dbg("explore: " + hits + " structure-block samples nearby");
        return new BlockPos((int) (sx / hits), (int) (sy / hits), (int) (sz / hits));
    }

    private Point here() { return new Point(me.getX(), me.getZ()); }
}
