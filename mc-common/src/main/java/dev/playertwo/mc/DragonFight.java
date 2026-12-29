package dev.playertwo.mc;

import dev.playertwo.core.brain.Status;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.projectile.DragonFireball;
import net.minecraft.world.entity.projectile.ThrownEnderpearl;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The ender dragon fight, and bringing it back afterwards.
 *
 * <p>Crystals first, because they heal it: uncaged ones are shot from the island (a crystal is not a living
 * thing, so the ordinary fight code never saw one), caged ones are pillared up to, their iron bars mined
 * open, and then shot from a safe distance on the way back down. Then the perch: arrows bounce off a
 * sitting dragon, so it waits by the exit portal, bows the dragon while it circles, and goes for the head
 * with a sword when it lands — from the side, out of the breath. Breath clouds, an incoming fireball, a
 * charge and the island edge are all stepped away from; an enderman that is actually angry is fought, a
 * neutral one is walked around and never stared at or shot (it would only teleport). A knock into the void
 * is answered with an ender pearl back to the portal, or a block clutched underneath.
 *
 * <p>Everything that has to hurt the dragon goes through the fake player. The dragon only takes damage
 * from players and explosions, so a companion's own arrows and sword — a mob's — would do nothing at all.
 * The game's fight also only runs while a player is in the arena: no player, no dragon, no exit portal,
 * no respawn sequence. So while it works and no real player is in the End, the companion stands its fake
 * player in the level at its own position, and the dragon fights that. The stand-in is taken back out
 * when the job ends or a real player arrives.
 *
 * <p>Respawning crafts any missing end crystals (glass, eye and ghast tear, by the loaded recipe) and
 * places four on the bedrock rim of the exit portal, one a side, through the real item use so the game's
 * own respawn sequence runs; then it gets clear and waits for the dragon.
 */
public final class DragonFight {
    private final CompanionEntity me;
    private final EntityBody body;

    DragonFight(CompanionEntity me, EntityBody body) { this.me = me; this.body = body; }

    private enum Mode { FIGHT, RESPAWN }

    private Mode mode;
    private int lastCall = -1000, startedAt, lastScan = -1000;
    private String activity = "fighting the dragon";
    private EnderDragon dragon;
    private List<EndCrystal> crystals = List.of();
    private BlockPos portal; // centre of the exit portal podium, at rim height
    private boolean seenDragon, saidPortal;
    private int lastDragonAt = -1000;
    private float lastDragonHealth;
    private int deadAt = -1, waitAt = -1;

    // crystal work
    private int crystalId = -1, crystalShots, crystalShotAt = -1000, crystalAngle;
    private final java.util.Map<Integer, Integer> crystalSkipUntil = new java.util.HashMap<>();
    private final java.util.Map<Integer, Integer> crystalFails = new java.util.HashMap<>();
    private int cageStage; // 0 approach/pillar, 1 mine bars, 2 climb down, 3 shoot
    private BlockPos cageStand;
    private int cageAwayX, cageAwayZ; // platform extends this way from the stand column, away from the pillar
    private int cageSideX, cageSideZ; // and sideways, toward whichever side we approached from
    private int cageTries, cagePearlTries, cagePearlAt = -1000;
    private int cageAngle;
    private boolean cageClimbing, cageGathering;
    private int cageAngleStartAt, cageBestY, cageGainYAt;
    private final Set<BlockPos> scaffoldSkip = new HashSet<>();
    private final MoveProgress cageMove = new MoveProgress();
    private final MoveProgress shotMove = new MoveProgress();
    private final MoveProgress gatherMove = new MoveProgress();

    private static final class MoveProgress {
        private BlockPos pos;
        private int tick;
        private int scaffold = -1;

        void reset(BlockPos cur, int now, int scaf) { pos = cur; tick = now; scaffold = scaf; }

        boolean stalled(BlockPos cur, int now, int scaf, int limitTicks) {
            if (pos == null || cur.distSqr(pos) > 2 || cur.getY() > pos.getY() || scaf != scaffold) {
                reset(cur, now, scaf);
                return false;
            }
            return now - tick > limitTicks;
        }
    }

    // respawn work
    private int placedAt = -1, respawnWaitAt = -1, craftFailSince = -1;

    private ServerPlayer standIn; // the fake player standing in the level so the game's fight runs

    private int meleeAt = -1000, pearlAt = -1000;
    private ThrownEnderpearl rescuePearl;
    private Vec3 rescuePearlPos;
    private int angryId = -1, angrySince, angryIgnoreUntil = -1000;

    boolean busy() { return mode != null && me.tickCount - lastCall <= 10; }
    String activity() { return activity; }

    private void begin(Mode m) {
        if (mode == m && me.tickCount - lastCall <= 10) return;
        mode = m;
        startedAt = me.tickCount;
        lastScan = -1000;
        dragon = null; crystals = List.of(); portal = null;
        seenDragon = false; saidPortal = false; deadAt = -1; waitAt = -1;
        crystalId = -1; crystalShots = 0; crystalAngle = 0; cageStage = 0; cageStand = null; cageTries = 0;
        cagePearlTries = 0; cageAngle = 0; scaffoldSkip.clear(); crystalSkipUntil.clear(); crystalFails.clear();
        resetCageClimbState();
        shotMove.reset(null, me.tickCount, -1); gatherMove.reset(null, me.tickCount, -1);
        placedAt = -1; respawnWaitAt = -1;
        body.dbg("dragon: " + (m == Mode.FIGHT ? "fight" : "respawn") + " started at " + me.blockPosition().toShortString()
                + " health=" + (int) me.getHealth() + " arrows=" + body.count("minecraft:arrow")
                + " scaffold=" + body.scaffoldCount() + " crystals=" + body.count("minecraft:end_crystal"));
    }

    private Status done(Status st, String why) {
        body.dbg("dragon: " + mode + " " + st + " " + why + " after " + (me.tickCount - startedAt) / 20 + "s health=" + (int) me.getHealth());
        if (st == Status.FAILED) body.fail(why);
        mode = null;
        removeStandIn();
        me.getNavigation().stop();
        return st;
    }

    /**
     * The game's dragon fight only ticks while a player is in the arena, so with nobody else in the End
     * the companion's fake player stands in the level where the companion stands. It cannot be hurt (the
     * companion takes the real hits) and it leaves the moment a real player is here or the job ends.
     */
    private void standIn() {
        ServerLevel level = body.level();
        if (level.dimension() != Level.END || level.players().stream().anyMatch(p -> p != standIn)) {
            removeStandIn();
            return;
        }
        if (standIn == null || standIn.level() != level) standIn = body.fakePlayer();
        // A stand-in taken back out is marked removed and the level will not take it again, and the
        // loader caches fake players by profile, so a later job stands in under a fresh profile.
        if (standIn.isRemoved())
            standIn = Platform.fakePlayer(level, new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "[PlayerTwo]"));
        standIn.setPos(me.getX(), me.getY(), me.getZ());
        standIn.setYRot(me.getYRot());
        standIn.setXRot(me.getXRot());
        standIn.setHealth(standIn.getMaxHealth());
        standIn.setInvulnerable(true);
        if (!level.players().contains(standIn)) {
            level.addNewPlayer(standIn);
            body.dbg("dragon: stand-in player in the level so the fight runs");
        }
    }

    private void removeStandIn() {
        if (standIn != null && standIn.level() instanceof ServerLevel level && level.players().contains(standIn)) {
            level.removePlayerImmediately(standIn, Entity.RemovalReason.DISCARDED);
            body.dbg("dragon: stand-in player taken back out");
        }
        standIn = null;
    }

    /** The order was replaced or dropped: no stand-in left standing in the End. */
    void abandon() {
        if (mode != null && me.tickCount - lastCall > 10) mode = null;
        if (mode == null) removeStandIn();
    }

    // ---- scanning -----------------------------------------------------------------------------

    private void scan() {
        if (me.tickCount - lastScan < 10) return;
        lastScan = me.tickCount;
        var level = body.level();
        if (portal == null) portal = findPortal();
        // The whole arena, centred on the portal: the dragon circles far wider than a companion-sized box.
        AABB box = portal != null ? new AABB(portal).inflate(170, 110, 170) : me.getBoundingBox().inflate(170, 110, 170);
        // By class, not by type: the dragon's parts share its entity type and are not dragons.
        dragon = level.getEntitiesOfClass(EnderDragon.class, box, e -> e.isAlive()).stream()
                .min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
        if (dragon != null) { seenDragon = true; lastDragonAt = me.tickCount; lastDragonHealth = dragon.getHealth(); }
        crystals = level.getEntities(EntityType.END_CRYSTAL, box, e -> e.isAlive() && !isRespawnCrystal(e));
    }

    /** The four crystals placed on the portal rim to bring the dragon back are not targets. */
    private boolean isRespawnCrystal(EndCrystal c) {
        return portal != null && Math.hypot(c.getX() - (portal.getX() + 0.5), c.getZ() - (portal.getZ() + 0.5)) < 8
                && Math.abs(c.getY() - (portal.getY() + 1)) < 4;
    }

    /**
     * The exit portal podium: bedrock rim at distance 3 on each cardinal side, a bedrock pillar in the
     * middle. In the End it is always at x=0, z=0; only its height follows the terrain.
     */
    private BlockPos findPortal() {
        var level = body.level();
        if (level.dimension() != Level.END) return null;
        for (int y = 140; y >= 0; y--) {
            if (rim(level.getBlockState(new BlockPos(3, y, 0))) && rim(level.getBlockState(new BlockPos(-3, y, 0)))
                    && rim(level.getBlockState(new BlockPos(0, y, 3))) && rim(level.getBlockState(new BlockPos(0, y, -3)))
                    && level.getBlockState(new BlockPos(0, y + 2, 0)).is(Blocks.BEDROCK)) {
                body.dbg("dragon: exit portal at 0, " + y + ", 0");
                return new BlockPos(0, y, 0);
            }
        }
        return null;
    }

    private static boolean rim(net.minecraft.world.level.block.state.BlockState s) {
        return s.is(Blocks.BEDROCK) || s.is(Blocks.OBSIDIAN);
    }

    private Vec3 portalCentre() {
        return portal == null ? new Vec3(0.5, me.getY(), 0.5) : new Vec3(portal.getX() + 0.5, portal.getY(), portal.getZ() + 0.5);
    }

    private boolean sitting() {
        return dragon != null && dragon.getPhaseManager().getCurrentPhase().isSitting();
    }

    private String phase() {
        return dragon == null ? "none" : dragon.getPhaseManager().getCurrentPhase().getPhase().toString();
    }

    // ---- safety: void, breath, fireballs, endermen --------------------------------------------

    /** True while this tick is spent not dying. */
    private boolean safety() {
        // A thrown pearl only teleports a player in vanilla, and the companion is a mob: follow the
        // rescue pearl and teleport the companion where it lands, pearl damage included.
        if (rescuePearl != null) {
            if (!rescuePearl.isRemoved()) {
                rescuePearlPos = rescuePearl.position();
            } else if (rescuePearlPos != null) {
                me.teleportTo(rescuePearlPos.x, rescuePearlPos.y, rescuePearlPos.z);
                me.fallDistance = 0;
                me.hurt(body.level().damageSources().fall(), 5);
                body.dbg("dragon: pearl rescue landed at " + me.blockPosition().toShortString());
                rescuePearl = null;
                rescuePearlPos = null;
            }
        }
        // Knocked off the island or a pillar (over void or a lethal island drop): pearl back, or clutch underneath.
        if (!me.onGround() && !me.isInWater() && me.getDeltaMovement().y < -0.25) {
            int ground = topSolidY(me.getBlockX(), me.getBlockZ(), me.getBlockY());
            boolean overVoid = ground == Integer.MIN_VALUE || me.getY() - ground > 24;
            boolean lethalDrop = ground != Integer.MIN_VALUE && me.getY() - ground > 14
                    && (me.fallDistance > 8 || me.getDeltaMovement().y < -0.55);
            boolean belowIsland = portal != null && me.getY() < portal.getY() - 6 && ground == Integer.MIN_VALUE;
            if (overVoid || belowIsland || lethalDrop) {
                activity = "getting back to the island";
                if (me.tickCount - pearlAt > 30 && body.count("minecraft:ender_pearl") > 0) {
                    pearlAt = me.tickCount;
                    Vec3 to = portalCentre().add(6, 2, 0);
                    ThrownEnderpearl pearl = new ThrownEnderpearl(body.level(), me);
                    pearl.setItem(new ItemStack(Items.ENDER_PEARL));
                    pearl.setPos(me.getX(), me.getEyeY() - 0.1, me.getZ());
                    Vec3 d = to.subtract(pearl.position());
                    pearl.shoot(d.x, d.y + d.horizontalDistance() * 0.35, d.z, 1.5f, 0f);
                    body.level().addFreshEntity(pearl);
                    rescuePearl = pearl;
                    rescuePearlPos = pearl.position();
                    body.removeItems("minecraft:ender_pearl", 1);
                    body.dbg("dragon: void rescue pearl from " + me.blockPosition().toShortString());
                } else if (body.scaffoldItem() != null) {
                    BlockPos feet = BlockPos.containing(me.getX(), me.getY() - 0.5, me.getZ());
                    if (body.level().getBlockState(feet).canBeReplaced()) body.placeScaffold(feet, body.scaffoldItem());
                }
                return true;
            }
        }
        // On the cage platform, stepping aside means falling off it: take the breath and keep climbing.
        boolean onCagePlatform = cageStand != null && cageStage <= 1 && me.getY() > cageStand.getY() + 2;
        // Dragon breath: a lingering cloud of harming. Step out of it, whichever way is clear ground.
        for (var cloud : body.level().getEntitiesOfClass(net.minecraft.world.entity.AreaEffectCloud.class,
                me.getBoundingBox().inflate(6, 3, 6),
                c -> c.getParticle().getType() == ParticleTypes.DRAGON_BREATH || c.getOwner() instanceof EnderDragon)) {
            double flat = Math.hypot(me.getX() - cloud.getX(), me.getZ() - cloud.getZ());
            if (!onCagePlatform && flat < cloud.getRadius() + 1.0 && me.getY() > cloud.getY() - 2 && me.getY() < cloud.getY() + 3) {
                activity = "getting out of the dragon's breath";
                Vec3 away = me.position().subtract(cloud.position());
                away = new Vec3(away.x, 0, away.z);
                if (away.lengthSqr() < 0.01) away = new Vec3(1, 0, 0);
                Vec3 to = me.position().add(away.normalize().scale(cloud.getRadius() + 3 - flat));
                steerToward(safePoint(to), 1.4);
                body.dbg("dragon: breath cloud at " + cloud.blockPosition().toShortString() + " r=" + cloud.getRadius());
                return true;
            }
        }
        // A fireball on its way here leaves the same cloud where it lands: don't be there.
        for (DragonFireball ball : body.level().getEntitiesOfClass(DragonFireball.class, me.getBoundingBox().inflate(24))) {
            Vec3 v = ball.getDeltaMovement();
            if (v.lengthSqr() < 0.01) continue;
            Vec3 rel = me.position().subtract(ball.position());
            double along = rel.dot(v.normalize());
            if (!onCagePlatform && along > 0 && along < 24 && rel.subtract(v.normalize().scale(along)).length() < 3.5) {
                activity = "dodging a dragon fireball";
                Vec3 side = new Vec3(-v.z, 0, v.x).normalize().scale(6);
                steerToward(safePoint(me.position().add(side)), 1.4);
                return true;
            }
        }
        return false;
    }

    /** An enderman that is actually angry at us (or the owner) is fought hand to hand; arrows only make it teleport. */
    private EnderMan angryEnderman() {
        ServerPlayer owner = me.ownerPlayer();
        return body.level().getEntitiesOfClass(EnderMan.class, me.getBoundingBox().inflate(20), e -> e.isAlive()
                && (e.getTarget() == me || owner != null && e.getTarget() == owner
                    || e.getRemainingPersistentAngerTime() > 0
                        && (me.getUUID().equals(e.getPersistentAngerTarget())
                            || owner != null && owner.getUUID().equals(e.getPersistentAngerTarget()))))
                .stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
    }

    /** Neutral endermen are walked around, never fought and never looked in the eye. True if stepping aside. */
    private boolean avoidEndermen() {
        if (!me.onGround() || body.scaffoldStanding()) return false;
        for (EnderMan e : body.level().getEntitiesOfClass(EnderMan.class, me.getBoundingBox().inflate(4), x -> x.isAlive())) {
            if (e.getTarget() == me) continue; // angry: handled by fighting it
            double d = Math.hypot(me.getX() - e.getX(), me.getZ() - e.getZ());
            if (d < 3.5) {
                Vec3 away = me.position().subtract(e.position());
                away = new Vec3(away.x, 0, away.z);
                if (away.lengthSqr() < 0.01) away = new Vec3(1, 0, 0);
                activity = "keeping clear of an enderman";
                steerToward(safePoint(me.position().add(away.normalize().scale(5))), 1.2);
                return true;
            }
        }
        return false;
    }

    // ---- movement ------------------------------------------------------------------------------

    /** Y to stand on in this column, searching down from {@code fromY}; MIN_VALUE over the void. */
    private int topSolidY(int x, int z, int fromY) { return topSolidY(x, z, fromY, false); }

    private int topSolidY(int x, int z, int fromY, boolean ignoreScaffold) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int y = fromY; y > fromY - 90 && y > body.level().getMinBuildHeight(); y--) {
            m.set(x, y, z);
            if (ignoreScaffold && body.isScaffold(m)) continue;
            var s = body.level().getBlockState(m);
            if (!s.getCollisionShape(body.level(), m).isEmpty() && !s.is(Blocks.END_PORTAL)) return y + 1;
        }
        return Integer.MIN_VALUE;
    }

    /** A point pulled back onto solid island: never a step into the void or the portal itself. */
    private Vec3 safePoint(Vec3 to) {
        Vec3 centre = portalCentre();
        double flat = Math.hypot(to.x - centre.x, to.z - centre.z);
        if (body.level().dimension() == Level.END && flat > 54) {
            to = centre.add(new Vec3(to.x - centre.x, 0, to.z - centre.z).normalize().scale(54)).add(0, to.y - centre.y, 0);
        }
        int searchFrom = portal != null
                ? Math.max((int) Math.ceil(to.y), portal.getY() + 32)
                : (int) Math.ceil(Math.max(to.y, me.getY())) + 4;
        int ground = topSolidY((int) Math.floor(to.x), (int) Math.floor(to.z), searchFrom);
        if (ground == Integer.MIN_VALUE) {
            // Nothing under there: head for the portal instead of off the edge.
            Vec3 back = centre.add(new Vec3(to.x - centre.x, 0, to.z - centre.z).normalize().scale(10));
            int g2 = topSolidY((int) Math.floor(back.x), (int) Math.floor(back.z), (int) me.getY() + 8);
            return new Vec3(back.x, g2 == Integer.MIN_VALUE ? me.getY() : g2, back.z);
        }
        return new Vec3(to.x, ground, to.z);
    }

    /**
     * Destination movement is unified navigation: submit the goal cell, travelNav owns
     * walk/dig/bridge/pillar/swim as costed moves in one plan. No vanilla-first hop,
     * no stuck timer, no pillar/dig escalation here.
     */
    private void gotoPoint(Vec3 to) {
        body.patient();
        me.getLookControl().setLookAt(to.x, to.y + 1, to.z);
        body.travelNav(BlockPos.containing(to));
    }

    /**
     * Combat steering only: breath exit, fireball/charge dodge, enderman avoidance,
     * perch positioning. Sub-second repositioning against a moving threat, not travel
     * to a destination, so it steers directly instead of submitting a goto cell.
     */
    private void steerToward(Vec3 to, double speed) {
        body.patient();
        me.getLookControl().setLookAt(to.x, to.y + 1, to.z);
        me.getNavigation().stop();
        me.getMoveControl().setWantedPosition(to.x, to.y, to.z, speed);
        if (me.onGround() && (to.y - me.getY() > 0.6 || me.horizontalCollision)) me.getJumpControl().jump();
    }

    private boolean arrived(Vec3 to, double within) {
        return Math.hypot(me.getX() - to.x, me.getZ() - to.z) <= within && Math.abs(me.getY() - to.y) <= 2.5;
    }

    // ---- the fight ------------------------------------------------------------------------------

    public Status fight() {
        begin(Mode.FIGHT);
        lastCall = me.tickCount;
        standIn();
        scan();
        if (me.tickCount - startedAt > 20 * 60 * 45) return done(Status.FAILED, "the dragon fight went on too long");
        if (safety()) return Status.RUNNING;

        EnderMan angry = angryEnderman();
        boolean perchWindow = dragon != null && (sitting() || phase().contains("LANDING"));
        if (angry != null && angry.getId() != angryId) { angryId = angry.getId(); angrySince = me.tickCount; }
        if (angry != null && me.tickCount - angrySince > 20 * 15 && me.distanceToSqr(angry) > 16) {
            // It keeps teleporting out of reach: stop chasing and get back to the crystals for a while.
            body.dbg("dragon: enderman keeps teleporting away, ignoring it for now");
            angryIgnoreUntil = me.tickCount + 20 * 30;
            angrySince = me.tickCount;
        }
        boolean onCagePlatform = cageStand != null && cageStage <= 1 && me.getY() > cageStand.getY() + 2;
        if (angry != null && me.tickCount >= angryIgnoreUntil && me.distanceToSqr(angry) < 14 * 14
                && (me.onGround() || me.distanceToSqr(angry) < 36)
                && (!onCagePlatform || me.distanceToSqr(angry) < 16)
                && (!perchWindow || me.distanceToSqr(angry) < 49)) {
            activity = "fighting off an enderman";
            body.fight(angry);
            return Status.RUNNING;
        }

        if (dragon == null || dragon.getHealth() <= 0 || phase().contains("DYING")) {
            if (!seenDragon) {
                // Nothing here yet: in the End the fight starts on its own; elsewhere there is no fight to join.
                if (body.level().dimension() != Level.END)
                    return done(Status.FAILED, "there's no dragon here");
                if (waitAt < 0) waitAt = me.tickCount;
                activity = "waiting for the dragon";
                Vec3 wait = safePoint(portalCentre().add(11, 0, 0));
                if (!arrived(wait, 2)) gotoPoint(wait); else me.getNavigation().stop();
                if (me.tickCount - waitAt > 20 * 60) return done(Status.FAILED, "no dragon appeared");
                return Status.RUNNING;
            }
            if (dragon == null && lastDragonHealth > 20 && me.tickCount - lastDragonAt < 20 * 15) {
                // A healthy dragon vanishing from one scan is out of sight, not dead. Don't declare victory.
                activity = "looking for the dragon";
                Vec3 wait = safePoint(portalCentre().add(11, 0, 0));
                if (body.scaffoldStanding() && tearDown()) return Status.RUNNING;
                if (!arrived(wait, 2)) gotoPoint(wait); else me.getNavigation().stop();
                return Status.RUNNING;
            }
            return exitPortal();
        }
        waitAt = -1;
        if (me.tickCount % 200 == 0)
            body.dbg("dragon: health=" + (int) dragon.getHealth() + " crystals=" + crystals.size() + " phase=" + phase()
                    + " at=" + me.blockPosition().toShortString() + " health=" + (int) me.getHealth()
                    + " doing=" + activity + " scaffold=" + body.scaffoldSize() + " cageStage=" + cageStage);

        if (!crystals.isEmpty()) {
            // A perch beside us is worth taking when on the island ground; never abandon an active cage climb.
            boolean onCageClimb = cageStand != null && (cageStage > 0 || cageClimbing);
            if (!onCageClimb && sitting() && portal != null && me.position().distanceToSqr(portalCentre()) < 36 * 36) return perch();
            return crystalWork();
        }
        if (body.scaffoldStanding() && tearDown()) return Status.RUNNING;
        if (sitting() || phase().contains("LANDING")) return perch();
        return circle();
    }

    /** Dragon circling with no crystals left: wait by the portal and bow it when it comes round. */
    private Status circle() {
        Vec3 centre = portalCentre();
        Vec3 out = me.position().subtract(centre);
        out = new Vec3(out.x, 0, out.z);
        if (out.lengthSqr() < 1) out = new Vec3(1, 0, 0);
        Vec3 wait = safePoint(centre.add(out.normalize().scale(11)));
        // A charge at us or the owner: step sideways out of its line.
        if (phase().contains("CHARGING")) {
            Vec3 v = dragon.getDeltaMovement();
            Vec3 rel = me.position().subtract(dragon.position());
            if (v.horizontalDistanceSqr() > 0.01 && rel.dot(new Vec3(v.x, 0, v.z).normalize()) > 0
                    && rel.subtract(new Vec3(v.x, 0, v.z).normalize().scale(rel.dot(new Vec3(v.x, 0, v.z).normalize()))).length() < 6) {
                activity = "dodging the dragon's charge";
                Vec3 side = new Vec3(-v.z, 0, v.x).normalize().scale(8);
                steerToward(safePoint(me.position().add(side)), 1.4);
                return Status.RUNNING;
            }
        }
        activity = "waiting for the dragon to perch";
        if (!arrived(wait, 2.5)) {
            if (!avoidEndermen()) gotoPoint(wait);
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        if (body.survivor().hasBow() && me.distanceTo(dragon) < 40) {
            Vec3 aim = dragon.getBoundingBox().getCenter();
            // Flat arc only: a lob at a moving dragon at long range almost never connects.
            if (body.survivor().shootAt(aim, dragon.getDeltaMovement(), true, true))
                body.dbg("dragon: bow shot at circling dragon, health=" + (int) dragon.getHealth() + " range=" + (int) me.distanceTo(dragon));
        }
        return Status.RUNNING;
    }

    /** Perched or landing: sword to the head, from the side, out of the breath in front of it. */
    private Status perch() {
        activity = "going for the dragon's head";
        Vec3 head = dragon.head.getBoundingBox().getCenter();
        double yaw = Math.toRadians(dragon.getYRot());
        Vec3 forward = new Vec3(-Math.sin(yaw), 0, Math.cos(yaw));
        Vec3 side = new Vec3(forward.z, 0, -forward.x);
        if (me.position().subtract(head).dot(side) < 0) side = side.scale(-1);
        boolean flaming = phase().contains("FLAMING");
        Vec3 stand = new Vec3(head.x, me.getY(), head.z).add(side.scale(flaming ? 3.2 : 2.3)).add(forward.scale(0.4));
        stand = safePoint(stand);
        double eyeToHead = me.getEyePosition().distanceTo(head);
        if (eyeToHead > 3.8 || Math.hypot(me.getX() - head.x, me.getZ() - head.z) > 3.4) {
            if (!avoidEndermen()) steerToward(stand, 1.35);
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        me.getLookControl().setLookAt(head.x, head.y, head.z);
        if (me.tickCount - meleeAt < 12) return Status.RUNNING;
        meleeAt = me.tickCount;
        int slot = me.inventory.find(s -> s.getItem() instanceof SwordItem || s.getItem() instanceof AxeItem);
        ItemStack weapon = slot >= 0 ? me.inventory.getItem(slot) : ItemStack.EMPTY;
        me.setItemSlot(EquipmentSlot.MAINHAND, weapon);
        float damage = weaponDamage(weapon) + (float) (me.progress().level(dev.playertwo.core.progress.Progress.Stat.DAMAGE) * 0.5);
        ServerPlayer fake = body.fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setItemInHand(InteractionHand.MAIN_HAND, weapon.copy());
        float before = dragon.getHealth();
        dragon.head.hurt(body.level().damageSources().playerAttack(fake), damage);
        me.swing(InteractionHand.MAIN_HAND);
        if (!weapon.isEmpty()) {
            weapon.setDamageValue(weapon.getDamageValue() + 1);
            if (weapon.getDamageValue() >= weapon.getMaxDamage()) weapon.shrink(1);
            body.cleanEmpty();
        }
        me.gain("combat", 2);
        body.dbg("dragon: perch melee " + (int) before + " -> " + (int) dragon.getHealth() + " phase=" + phase());
        return Status.RUNNING;
    }

    private static float weaponDamage(ItemStack weapon) {
        String id = EntityBody.idOf(weapon);
        if (id.contains("netherite")) return weapon.getItem() instanceof AxeItem ? 10 : 8;
        if (id.contains("diamond")) return weapon.getItem() instanceof AxeItem ? 9 : 7;
        if (id.contains("iron")) return weapon.getItem() instanceof AxeItem ? 9 : 6;
        if (id.contains("stone")) return weapon.getItem() instanceof AxeItem ? 9 : 5;
        if (weapon.getItem() instanceof SwordItem) return 4;
        if (weapon.getItem() instanceof AxeItem) return 7;
        return 3;
    }

    /** Dragon down: to the exit portal rim, and wait there rather than leaving the owner behind. */
    private Status exitPortal() {
        if (deadAt < 0) { deadAt = me.tickCount; body.dbg("dragon: down, heading for the exit portal"); }
        activity = "heading for the exit portal";
        if (body.scaffoldStanding() && tearDown()) return Status.RUNNING;
        if (portal == null) {
            if (me.tickCount - deadAt > 240) return done(Status.SUCCESS, "dragon down, no exit portal found");
            return Status.RUNNING;
        }
        Vec3 centre = portalCentre();
        Vec3 out = me.position().subtract(centre);
        out = new Vec3(out.x, 0, out.z);
        if (out.lengthSqr() < 1) out = new Vec3(1, 0, 0);
        Vec3 rimPoint = safePoint(centre.add(out.normalize().scale(8))); // well clear of the portal blocks themselves
        if (!arrived(rimPoint, 1.8)) {
            if (!avoidEndermen()) gotoPoint(rimPoint);
            // The death animation and the portal opening take a while; don't wait forever on a blocked path.
            if (me.tickCount - deadAt > 20 * 90) return done(Status.SUCCESS, "dragon down");
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        me.getLookControl().setLookAt(centre.x, centre.y + 1, centre.z);
        // The death animation runs ~200 ticks after health hits zero; only at its end does the game
        // register the kill, open the exit portal and accept respawn crystals. (The scan filters to
        // living dragons, so the dying entity is already invisible here; wait the animation out.)
        if (me.tickCount - deadAt < 300) return Status.RUNNING;
        if (!saidPortal) {
            saidPortal = true;
            boolean active = body.level().getBlockState(portal.offset(1, 0, 0)).is(Blocks.END_PORTAL)
                    || body.level().getBlockState(portal.offset(0, 0, 1)).is(Blocks.END_PORTAL);
            body.say(active ? "The exit portal is open. I'm waiting by it." : "I'm waiting by the exit portal.");
            body.dbg("dragon: at exit portal, active=" + active);
        }
        return done(Status.SUCCESS, "dragon down, at the exit portal");
    }

    private boolean tearDown() {
        activity = "climbing back down";
        return body.tearDownScaffold() == Status.RUNNING;
    }

    // ---- crystals ------------------------------------------------------------------------------

    private Status crystalWork() {
        EndCrystal target = crystals.stream().filter(c -> c.getId() == crystalId).findFirst().orElse(null);
        if (target == null) {
            if (crystalId != -1) body.dbg("dragon: crystal down, " + crystals.size() + " left, dragon health=" + (int) dragon.getHealth());
            target = crystals.stream()
                    .filter(c -> me.tickCount >= crystalSkipUntil.getOrDefault(c.getId(), 0))
                    .min(Comparator.comparingDouble(c -> Math.hypot(c.getX() - me.getX(), c.getZ() - me.getZ())))
                    .orElse(null);
            if (target == null) {
                // Every remaining crystal is temporarily skipped after repeated climb/shot failures:
                // keep fighting the dragon rather than spin-retrying skipped pillar cells every tick.
                return sitting() || phase().contains("LANDING") ? perch() : circle();
            }
            crystalId = target.getId(); crystalShots = 0; crystalAngle = 0; cageStage = 0; cageStand = null;
            cageTries = 0; cagePearlTries = 0; cageAngle = 0;
            resetCageClimbState();
            shotMove.reset(me.blockPosition(), me.tickCount, body.scaffoldCount());
            crystalShotAt = me.tickCount;
            body.dbg("dragon: crystal at " + target.blockPosition().toShortString() + " caged=" + caged(target)
                    + " (" + crystals.size() + " left)");
        }
        if (caged(target)) return cagedCrystal(target);
        if (body.scaffoldStanding() && tearDown()) return Status.RUNNING;
        return shootCrystal(target, 1);
    }

    private boolean caged(EndCrystal c) {
        BlockPos at = c.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(at.offset(-2, -1, -2), at.offset(2, 2, 2)))
            if (body.level().getBlockState(p).is(Blocks.IRON_BARS)) return true;
        return false;
    }

    /** Shooting point on the island, in toward the portal from the pillar, far enough from the blast. */
    private Vec3 crystalShotPoint(EndCrystal c, double scale) {
        Vec3 centre = portalCentre();
        Vec3 pillar = new Vec3(c.getX(), c.getY(), c.getZ());
        Vec3 inward = new Vec3(centre.x - pillar.x, 0, centre.z - pillar.z);
        if (inward.lengthSqr() < 1) inward = new Vec3(me.getX() - pillar.x, 0, me.getZ() - pillar.z);
        inward = inward.normalize();
        if (crystalAngle != 0) {
            double a = Math.toRadians(crystalAngle * 50);
            inward = new Vec3(inward.x * Math.cos(a) - inward.z * Math.sin(a), 0,
                    inward.x * Math.sin(a) + inward.z * Math.cos(a));
        }
        int ground = topSolidY((int) Math.floor(pillar.x + inward.x * 14), (int) Math.floor(pillar.z + inward.z * 14), c.getBlockY());
        double height = c.getY() - (ground == Integer.MIN_VALUE ? (portal != null ? portal.getY() : me.getY()) : ground);
        // Uncaged tall crystals shoot best from 20..36 blocks in via an 80-deg high lob falling
        // steeply onto the crystal top (above ~38 blocks a high lob cannot reach horizontally);
        // caged shots (scale > 1.1) and fallback angles (>= 4) stretch across the island.
        double pillarRadius = Math.hypot(pillar.x - centre.x, pillar.z - centre.z);
        double dist = scale <= 1.1 && crystalAngle < 4
                ? Math.max(20, Math.min(Math.max(20, pillarRadius - 10), Math.min(36, height * 1.2)))
                : Math.max(20, Math.min(82, height * 1.7 * scale));
        if (crystalAngle == 0 && Math.abs(dist - pillarRadius) < 10) {
            dist = scale <= 1.1 && crystalAngle < 4
                    ? Math.max(20, pillarRadius - 10)
                    : (height * 1.7 * scale > pillarRadius + 6 ? pillarRadius + 12 : Math.max(20, pillarRadius - 10));
        }
        double surfaceY = ground == Integer.MIN_VALUE ? (portal != null ? portal.getY() : me.getY()) : ground;
        Vec3 pt = new Vec3(pillar.x + inward.x * dist, surfaceY, pillar.z + inward.z * dist);
        if (Math.hypot(pt.x - centre.x, pt.z - centre.z) < 9) {
            Vec3 push = new Vec3(pt.x - centre.x, 0, pt.z - centre.z);
            push = push.lengthSqr() < 1e-4 ? inward : push.normalize();
            pt = new Vec3(centre.x + push.x * 11, surfaceY, centre.z + push.z * 11);
        }
        // If the far projection goes into the void, pull in along the centre ray until solid ground exists.
        Vec3 fromCentre = new Vec3(pt.x - centre.x, 0, pt.z - centre.z);
        double rCentre = fromCentre.length();
        if (rCentre > 54) {
            pt = new Vec3(centre.x + fromCentre.x / rCentre * 54, surfaceY, centre.z + fromCentre.z / rCentre * 54);
            rCentre = 54;
        }
        if (rCentre > 12) {
            Vec3 ray = fromCentre.scale(1.0 / rCentre);
            int maxFrom = portal != null ? portal.getY() + 32 : (int) Math.ceil(Math.max(surfaceY, me.getY())) + 16;
            for (double r = rCentre; r >= 12; r -= 4) {
                int gx = (int) Math.floor(centre.x + ray.x * r);
                int gz = (int) Math.floor(centre.z + ray.z * r);
                int gy = topSolidY(gx, gz, maxFrom, true);
                if (gy != Integer.MIN_VALUE) return new Vec3(centre.x + ray.x * r, gy, centre.z + ray.z * r);
            }
        }
        return safePoint(pt);
    }

    private Status shootCrystal(EndCrystal c, double scale) {
        activity = "shooting the end crystals";
        Vec3 aim = c.getBoundingBox().getCenter().add(0, 0.4, 0);
        double blast = me.getEyePosition().distanceTo(aim);
        Vec3 point = crystalShotPoint(c, scale);
        if (crystalAngle > 7) {
            // Every side tried. A caged crystal gets another climb to mine a wider opening; an uncaged
            // one is a plain failure rather than an endless walk around its pillar.
            if (cageStage == 3 && cageTries < 3) {
                cageTries++;
                cageStage = 0;
                cageStand = null;
                cageAngle++;
                resetCageClimbState();
                shotMove.reset(me.blockPosition(), me.tickCount, body.scaffoldCount());
                crystalAngle = 0;
                crystalShots = 0;
                crystalShotAt = me.tickCount;
                body.dbg("dragon: cage still blocks the shot, going up again (" + cageTries + ", angle " + cageAngle + ")");
                return Status.RUNNING;
            }
            // One crystal that won't fall shouldn't block the rest: back off exponentially so others go first.
            deferCrystal(c, "won't fall from shot angles");
            return Status.RUNNING;
        }
        // No straight-line clearance check: the shot is lobbed, and the straight line to a crystal
        // clips its pillar cap from every side even when the arc sails over it. Misses rotate the angle.
        boolean inPlace = arrived(point, 3.5) && me.onGround();
        if (!inPlace || blast < 13) {
            BlockPos wp = BlockPos.containing(point);
            if (body.skipBlocked(wp) || body.stuckAbort()
                    || shotMove.stalled(me.blockPosition(), me.tickCount, body.scaffoldCount(), 240)) {
                crystalShots = 0;
                crystalAngle++;
                shotMove.reset(me.blockPosition(), me.tickCount, body.scaffoldCount());
                crystalShotAt = me.tickCount;
                body.dbg("dragon: shot point " + wp.toShortString() + " unreachable, trying angle " + crystalAngle);
                return Status.RUNNING;
            }
            if (!avoidEndermen()) gotoPoint(point);
            return Status.RUNNING;
        }
        shotMove.reset(me.blockPosition(), me.tickCount, body.scaffoldCount());
        me.getNavigation().stop();
        if (!body.survivor().hasBow()) return done(Status.FAILED, "I need a bow and arrows for the crystals");
        String arcBlocked = body.survivor().shotArcBlocked(aim, cageStage == 3);
        if (arcBlocked != null) {
            // Simulate candidate angles before travelling: walking 50-degree increments to discover
            // each arc blocked burned the second fight's budget (run 51294341537, angles 0-8).
            int chosen = -1;
            for (int a = crystalAngle + 1; a <= 7; a++) {
                int saved = crystalAngle;
                crystalAngle = a;
                Vec3 cand = crystalShotPoint(c, scale);
                crystalAngle = saved;
                int ground = topSolidY((int) Math.floor(cand.x), (int) Math.floor(cand.z), c.getBlockY());
                Vec3 eye = new Vec3(cand.x, (ground == Integer.MIN_VALUE ? me.getY() : ground + 1) + 1.52, cand.z);
                if (body.survivor().shotArcBlockedFrom(eye, aim, cageStage == 3) == null) { chosen = a; break; }
            }
            body.dbg("dragon: arc blocked at " + arcBlocked + ", simulated angles -> "
                    + (chosen < 0 ? "none clear" : "angle " + chosen));
            crystalShots = 0;
            crystalAngle = chosen < 0 ? 8 : chosen;
            crystalShotAt = me.tickCount;
            return Status.RUNNING;
        }
        if (crystalShots >= 4 && me.tickCount - crystalShotAt <= 160) return Status.RUNNING; // volley in flight, wait
        if (crystalShots >= 4 && me.tickCount - crystalShotAt > 160) {
            // Four shots and it's still there: the angle is wrong, take another side of the pillar
            // rather than emptying the quiver into the obsidian.
            crystalShots = 0;
            crystalAngle++;
            crystalShotAt = me.tickCount;
            body.dbg("dragon: crystal still up, trying angle " + crystalAngle);
            return Status.RUNNING;
        }
        if (body.survivor().shootAt(aim, Vec3.ZERO, true, cageStage == 3)) {
            if (crystalShots == 0) crystalShotAt = me.tickCount; // volley start; the lob takes ~110 ticks to land
            crystalShots++;
            body.dbg("dragon: shot at crystal " + c.blockPosition().toShortString() + " range=" + (int) blast
                    + " shot=" + crystalShots + " from=" + me.blockPosition().toShortString()
                    + " point=" + BlockPos.containing(point).toShortString() + " angle=" + crystalAngle);
        }
        return Status.RUNNING;
    }

    /** Top of the solid run starting at the stand spot; floating remnants above a gap don't count. */
    private int contiguousTop(BlockPos stand) {
        int y = stand.getY();
        while (y < stand.getY() + 40
                && !body.level().getBlockState(new BlockPos(stand.getX(), y, stand.getZ())).canBeReplaced()) y++;
        return y - 1;
    }

    /** Throw an ender pearl at a point, arced for pearl drop; the safety tick teleports us where it lands. */
    private void pearlThrow(Vec3 target) {
        Vec3 start = new Vec3(me.getX(), me.getEyeY() - 0.1, me.getZ());
        Vec3 flat = new Vec3(target.x - start.x, 0, target.z - start.z);
        Vec3 ahead = flat.lengthSqr() < 0.01 ? new Vec3(1, 0, 0) : flat.normalize();
        double bestMiss = Double.MAX_VALUE, bestPitch = 45;
        for (double pitch = -10; pitch <= 85; pitch += 0.5) {
            double rad = Math.toRadians(pitch);
            Vec3 v = ahead.scale(Math.cos(rad) * 1.5).add(0, Math.sin(rad) * 1.5, 0);
            Vec3 pos = start;
            double miss = Double.MAX_VALUE;
            for (int t = 0; t < 120; t++) {
                pos = pos.add(v);
                miss = Math.min(miss, pos.distanceToSqr(target));
                v = v.scale(0.99).add(0, -0.03, 0);
                if (pos.y < target.y - 30) break;
            }
            if (miss < bestMiss) { bestMiss = miss; bestPitch = pitch; }
        }
        double rad = Math.toRadians(bestPitch);
        Vec3 dir = ahead.scale(Math.cos(rad)).add(0, Math.sin(rad), 0);
        ThrownEnderpearl pearl = new ThrownEnderpearl(body.level(), me);
        pearl.setItem(new ItemStack(Items.ENDER_PEARL));
        pearl.setPos(start.x, start.y, start.z);
        pearl.shoot(dir.x, dir.y, dir.z, 1.5f, 0f);
        body.level().addFreshEntity(pearl);
        rescuePearl = pearl;
        rescuePearlPos = pearl.position();
        body.removeItems("minecraft:ender_pearl", 1);
        body.dbg("dragon: pearl throw pitch=" + (int) bestPitch + " to " + BlockPos.containing(target).toShortString());
    }

    /**
     * Pick an unskipped ground stand column around {@code c} by rotating {@code cageAngle} in 22.5-degree
     * steps at {@code radius + 2.5}, staying clear of the 5x5 iron cage box while remaining within mining reach
     * and ignoring transient scaffold blocks when locating true island ground.
     */
    private boolean selectCageStand(EndCrystal c) {
        Vec3 centre = portalCentre();
        Vec3 inward = new Vec3(centre.x - c.getX(), 0, centre.z - c.getZ());
        inward = inward.lengthSqr() < 1e-4 ? new Vec3(1, 0, 0) : inward.normalize();
        BlockPos cPos = c.blockPosition();
        while (cageAngle < 16) {
            double rad = Math.toRadians(cageAngle * 22.5);
            Vec3 dir = new Vec3(inward.x * Math.cos(rad) - inward.z * Math.sin(rad), 0,
                    inward.x * Math.sin(rad) + inward.z * Math.cos(rad));
            int radius = 1;
            for (int r = 4; r >= 1; r--) {
                BlockPos p = BlockPos.containing(c.getX() + dir.x * r, c.getY() - 2, c.getZ() + dir.z * r);
                if (body.level().getBlockState(p).is(Blocks.OBSIDIAN)) { radius = r; break; }
            }
            double offset = radius + 2.5;
            int sx = (int) Math.floor(c.getX() + dir.x * offset);
            int sz = (int) Math.floor(c.getZ() + dir.z * offset);
            if (Math.abs(sx - cPos.getX()) <= 2 && Math.abs(sz - cPos.getZ()) <= 2) {
                sx = (int) Math.floor(c.getX() + dir.x * (offset + 0.8));
                sz = (int) Math.floor(c.getZ() + dir.z * (offset + 0.8));
            }
            int groundSearchFrom = portal != null
                    ? Math.min(c.getBlockY() - 4, portal.getY() + 10)
                    : Math.min(c.getBlockY() - 4, me.getBlockY() + 10);
            int ground = topSolidY(sx, sz, groundSearchFrom, true);
            if (ground == Integer.MIN_VALUE) { cageAngle++; continue; }
            BlockPos candTop = new BlockPos(sx, c.getBlockY() - 2, sz);
            if (body.skipBlocked(candTop)) { cageAngle++; continue; }
            cageStand = new BlockPos(sx, ground, sz);
            cageAwayX = (int) Math.round(dir.x);
            cageAwayZ = (int) Math.round(dir.z);
            cageSideX = -cageAwayZ;
            cageSideZ = cageAwayX;
            if ((me.getX() - sx) * cageSideX + (me.getZ() - sz) * cageSideZ < 0) { cageSideX = -cageSideX; cageSideZ = -cageSideZ; }
            resetCageClimbState();
            body.dbg("dragon: caged crystal stand at " + cageStand.toShortString() + " angle=" + cageAngle
                    + " crystal=" + c.blockPosition().toShortString());
            return true;
        }
        skipCagedCrystal(c, "all cage climb angles blocked or over void");
        return false;
    }

    private void resetCageClimbState() {
        cageClimbing = false;
        cageGathering = false;
        cageAngleStartAt = me.tickCount;
        cageGainYAt = me.tickCount;
        cageBestY = me.getBlockY();
        cageMove.reset(me.blockPosition(), me.tickCount, body.scaffoldCount());
    }

    /** Rotate to another side of the pillar after a skipped/wedged climb, or skip the crystal for a minute. */
    private void advanceCageAngle(EndCrystal c, String reason) {
        cageAngle++;
        cageStand = null;
        resetCageClimbState();
        if (cageAngle >= 16) {
            skipCagedCrystal(c, reason);
            return;
        }
        body.dbg("dragon: cage climb blocked (" + reason + "), rotating to angle " + cageAngle
                + " for crystal " + c.blockPosition().toShortString());
    }

    private void skipCagedCrystal(EndCrystal c, String reason) {
        deferCrystal(c, "caged climb unreachable: " + reason);
    }

    private void deferCrystal(EndCrystal c, String reason) {
        int fails = crystalFails.merge(c.getId(), 1, Integer::sum);
        int delay = Math.min(20 * 360, 20 * 60 * fails);
        body.dbg("dragon: crystal at " + c.blockPosition().toShortString() + " deferred " + (delay / 20) + "s ("
                + reason + "), trying others first");
        crystalSkipUntil.put(c.getId(), me.tickCount + delay);
        crystalId = -1;
        crystalAngle = 0;
        crystalShots = 0;
        cageAngle = 0;
        cageStand = null;
        cageTries = 0;
        cagePearlTries = 0;
        resetCageClimbState();
    }

    /**
     * Detect either a Navigation skip for {@code dest}, a watchdog abort, a local climb stall,
     * or prolonged failure to gain vertical height toward the cage top (not defeated by walking or
     * gather-bridge cycles around the pillar base).
     */
    private boolean climbBlocked(BlockPos dest) {
        boolean noHeightGain = cageClimbing && me.tickCount - cageGainYAt > 20 * 25
                || me.tickCount - cageAngleStartAt > 20 * 60;
        return body.skipBlocked(dest) || body.stuckAbort() || noHeightGain
                || cageMove.stalled(me.blockPosition(), me.tickCount, body.scaffoldCount(), 240);
    }

    /**
     * A caged crystal: pillar up the inside face of its obsidian pillar, mine the bars open, climb back
     * down the scaffold, and shoot it from blast-safe distance through the opening.
     */
    private Status cagedCrystal(EndCrystal c) {
        activity = "pillaring up to a caged crystal";
        if (cageStand == null && !selectCageStand(c)) return Status.RUNNING;
        if (me.getBlockY() > cageBestY) {
            cageBestY = me.getBlockY();
            cageGainYAt = me.tickCount;
        }
        int height = Math.max(1, c.getBlockY() - 2 - cageStand.getY());
        if (cageStage == 0) {
            Vec3 stand = new Vec3(cageStand.getX() + 0.5, cageStand.getY(), cageStand.getZ() + 0.5);
            BlockPos cageTop = new BlockPos(cageStand.getX(), c.getBlockY() - 2, cageStand.getZ());
            double hDist = Math.hypot(me.getX() - stand.x, me.getZ() - stand.z);
            // Knocked well clear of the pillar or back to ground with no progress: walk back onto the stand.
            if (cageClimbing && (hDist > 10.0 || me.getY() < cageStand.getY() - 3)) {
                cageClimbing = false;
            }
            // Pearl landed elevated (or already climbing up the pillar): continue straight to cageTop.
            if (me.getY() > cageStand.getY() + 4 && !me.isInWall() && hDist <= 8.0) {
                cageClimbing = true;
                cageGathering = false;
                boolean atTop = hDist <= 1.2 && me.getY() >= cageTop.getY() - 0.5;
                if (atTop) { cageStage = 1; cageClimbing = false; body.dbg("dragon: at cage height y=" + (int) me.getY()); }
                else if (climbBlocked(cageTop)) advanceCageAngle(c, "elevated approach to " + cageTop.toShortString());
                else body.travelNav(cageTop);
                return Status.RUNNING;
            }
            boolean wantPearl = !cageClimbing && cagePearlTries < 3 && body.count("minecraft:ender_pearl") > 0;
            // Gather with hysteresis: collect up to (height + 16) before climbing so placing a step block
            // or two never aborts the climb back into gathering; stay in gathering until target is met.
            int minNeed = cageClimbing ? Math.max(2, cageTop.getY() - me.getBlockY()) : height + 8;
            int gatherGoal = Math.min(64, height + 16);
            if (!wantPearl && body.scaffoldCount() < minNeed) {
                cageGathering = true;
                cageClimbing = false;
            }
            if (cageGathering) {
                if (me.getY() > cageStand.getY() + 2) {
                    if (body.scaffoldStanding() && tearDown()) return Status.RUNNING;
                    int gx = me.getBlockX(), gz = me.getBlockZ();
                    int gy = topSolidY(gx, gz, me.getBlockY(), true);
                    BlockPos down = gy != Integer.MIN_VALUE
                            ? new BlockPos(gx, gy, gz)
                            : (!body.skipBlocked(cageStand.above()) ? cageStand.above() : BlockPos.containing(safePoint(portalCentre().add(14, 0, 0))));
                    if (climbBlocked(down)) advanceCageAngle(c, "descend " + down.toShortString());
                    else body.travelNav(down);
                    return Status.RUNNING;
                }
                if (body.scaffoldCount() < gatherGoal && gatherScaffold(gatherGoal)) {
                    if (me.tickCount - cageAngleStartAt > 20 * 60) {
                        advanceCageAngle(c, "gather timeout at " + cageStand.toShortString());
                    }
                    return Status.RUNNING;
                }
                cageGathering = false;
                if (body.scaffoldCount() < height) {
                    body.dbg("dragon: scaffold fail count=" + body.scaffoldCount() + " need=" + gatherGoal
                            + " height=" + height + " at=" + me.blockPosition().toShortString());
                    return done(Status.FAILED, "I need more blocks to pillar up to the caged crystal");
                }
            }
            if (!cageClimbing && (!arrived(stand, wantPearl ? 1.6 : 1.4) || me.getY() < cageStand.getY() - 1)) {
                // Walk cleanly onto the stand ground before pearling or starting the pillar climb.
                if (climbBlocked(cageStand) || body.skipBlocked(cageTop)) {
                    advanceCageAngle(c, "stand approach " + cageStand.toShortString());
                    return Status.RUNNING;
                }
                if (!avoidEndermen()) gotoPoint(stand);
                return Status.RUNNING;
            }
            if (wantPearl) {
                if (me.getY() > c.getY() - 4 && !me.isInWall()) {
                    cageStage = 1;
                    body.dbg("dragon: pearled up to the cage y=" + (int) me.getY());
                    return Status.RUNNING;
                }
                if (me.tickCount - cagePearlAt < 100) return Status.RUNNING; // pearl in flight
                Vec3 centre = portalCentre();
                Vec3 inward = new Vec3(centre.x - c.getX(), 0, centre.z - c.getZ()).normalize();
                pearlThrow(new Vec3(c.getX() + inward.x * 1.0, c.getY() + 2.5, c.getZ() + inward.z * 1.0)); // arc over the cap onto the cage
                cagePearlTries++;
                cagePearlAt = me.tickCount;
                return Status.RUNNING;
            }
            // Climb is committed once started at the stand: keep submitting cageTop even if ApproachPath
            // staircases a few blocks laterally while rising, instead of yanking back to cageStand.
            if (!cageClimbing) {
                cageClimbing = true;
                cageGainYAt = me.tickCount;
                cageBestY = me.getBlockY();
                cageMove.reset(me.blockPosition(), me.tickCount, body.scaffoldCount());
            }
            boolean atCageTop = Math.hypot(me.getX() - (cageTop.getX() + 0.5), me.getZ() - (cageTop.getZ() + 0.5)) <= 1.0
                    && me.getY() >= cageTop.getY() - 0.5 && !me.isInWall();
            if (!atCageTop) {
                if (climbBlocked(cageTop)) advanceCageAngle(c, "climb target " + cageTop.toShortString());
                else body.travelNav(cageTop);
                return Status.RUNNING;
            }
            cageStage = 1;
            cageClimbing = false;
            body.dbg("dragon: at cage height y=" + (int) me.getY());
            return Status.RUNNING;
        }
        if (cageStage == 1) {
            if (me.isInWall()) { // displaced into the pillar: goto back out, don't mine bars while suffocating
                cageStage = 0;
                return Status.RUNNING;
            }
            activity = "mining the cage bars open";
            // Mine every bar in reach, not just until the line from up here is clear: that line slips
            // under the cage, but the shot from the ground goes through the bars themselves.
            BlockPos bars = null;
            double best = Double.MAX_VALUE;
            for (BlockPos p : BlockPos.betweenClosed(c.blockPosition().offset(-2, -1, -2), c.blockPosition().offset(2, 2, 2))) {
                if (!body.level().getBlockState(p).is(Blocks.IRON_BARS)) continue;
                double d = me.getEyePosition().distanceToSqr(Vec3.atCenterOf(p));
                if (d < best && d <= 4.2 * 4.2) { best = d; bars = p.immutable(); }
            }
            if (bars == null) {
                // No bars in reach from here: go back down and shoot through whatever opening there is.
                cageStage = 2;
                return Status.RUNNING;
            }
            me.getNavigation().stop();
            body.mineCell(bars);
            return Status.RUNNING;
        }
        if (cageStage == 2) {
            if (body.scaffoldStanding() && me.getY() > c.getY() - 11 && tearDown()) return Status.RUNNING;
            if (!body.scaffoldStanding() && me.getY() > c.getY() - 6 && body.count("minecraft:ender_pearl") > 0
                    && me.tickCount - cagePearlAt > 100) {
                pearlThrow(crystalShotPoint(c, 2.2).add(0, 1, 0));
                cagePearlAt = me.tickCount;
                return Status.RUNNING;
            }
            if (me.getY() > c.getY() - 6 && me.tickCount - cagePearlAt < 100) return Status.RUNNING;
            cageStage = 3;
            return Status.RUNNING;
        }
        // Down and clear: shoot it through the opening from well back, so the line clears the pillar top.
        if (body.scaffoldStanding() && tearDown()) return Status.RUNNING;
        return shootCrystal(c, 2.2);
    }

    /** Short of building blocks in the End: mine end stone away from the stand pad so climbing ground stays flat. */
    private boolean gatherScaffold(int need) {
        activity = "collecting blocks to climb with";
        BlockPos c = me.blockPosition(), best = null;
        double bestScore = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-10, -2, -10), c.offset(10, 2, 10))) {
            if (!body.level().getBlockState(p).is(Blocks.END_STONE) || body.isScaffold(p)) continue; // never mine own staircase
            if (Math.abs(p.getX() - c.getX()) <= 1 && Math.abs(p.getZ() - c.getZ()) <= 1 && p.getY() < c.getY()) continue; // never pit under feet
            if (cageStand != null && Math.abs(p.getX() - cageStand.getX()) <= 3 && Math.abs(p.getZ() - cageStand.getZ()) <= 3 && p.getY() < cageStand.getY()) continue; // keep stand pad intact
            if (body.level().getBlockState(p.below()).canBeReplaced()) continue; // never punch holes through to the void
            if (scaffoldSkip.contains(p) || body.skipBlocked(p)) continue;
            if (!body.visible(p)) continue;
            double score = p.distSqr(c) - (p.getY() >= c.getY() ? 64.0 : 0.0);
            if (score < bestScore) { bestScore = score; best = p.immutable(); }
        }
        if (best == null) return false;
        if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(best)) > 3.6 * 3.6) {
            Vec3 gatherTo = safePoint(Vec3.atBottomCenterOf(best));
            BlockPos wp = BlockPos.containing(gatherTo);
            if (body.skipBlocked(wp) || body.stuckAbort()
                    || gatherMove.stalled(me.blockPosition(), me.tickCount, body.scaffoldCount(), 160)) {
                scaffoldSkip.add(best);
                gatherMove.reset(me.blockPosition(), me.tickCount, body.scaffoldCount());
                return true;
            }
            gotoPoint(gatherTo);
            return true;
        }
        gatherMove.reset(me.blockPosition(), me.tickCount, body.scaffoldCount());
        me.getNavigation().stop();
        body.mineCell(best);
        return body.scaffoldCount() < need;
    }

    // ---- respawning ------------------------------------------------------------------------------

    Status respawn() {
        begin(Mode.RESPAWN);
        lastCall = me.tickCount;
        standIn();
        scan();
        if (safety()) return Status.RUNNING;
        if (body.level().dimension() != Level.END)
            return done(Status.FAILED, "the dragon can only be respawned in the End");
        if (placedAt < 0 && dragon != null && dragon.getHealth() > 0)
            return done(Status.FAILED, "the dragon is still alive");
        if (portal == null) {
            // The podium only appears once the game's fight has ticked with a player present; give it a moment.
            if (me.tickCount - startedAt > 20 * 15) return done(Status.FAILED, "I can't find the exit portal");
            activity = "looking for the exit portal";
            return Status.RUNNING;
        }
        if (me.tickCount - startedAt > 20 * 60 * 6) return done(Status.FAILED, "respawning the dragon took too long");

        EnderMan angry = angryEnderman();
        if (angry != null && angry.getId() != angryId) { angryId = angry.getId(); angrySince = me.tickCount; }
        if (angry != null && me.tickCount - angrySince > 20 * 15 && me.distanceToSqr(angry) > 16) {
            body.dbg("dragon: enderman keeps teleporting away, ignoring it for now");
            angryIgnoreUntil = me.tickCount + 20 * 30;
            angrySince = me.tickCount;
        }
        if (angry != null && me.tickCount >= angryIgnoreUntil && me.distanceToSqr(angry) < 256) {
            activity = "fighting off an enderman";
            body.fight(angry);
            return Status.RUNNING;
        }
        if (me.tickCount % 200 == 0)
            body.dbg("dragon: respawn at=" + me.blockPosition().toShortString() + " doing=" + activity
                    + " carried=" + body.count("minecraft:end_crystal") + " placed=" + portalCrystals());

        if (placedAt >= 0) {
            activity = "waiting for the dragon to return";
            Vec3 centre = portalCentre();
            Vec3 out = me.position().subtract(centre);
            out = new Vec3(out.x, 0, out.z);
            if (out.lengthSqr() < 1) out = new Vec3(1, 0, 0);
            Vec3 clear = safePoint(centre.add(out.normalize().scale(14)));
            if (!arrived(clear, 2.5)) gotoPoint(clear); else me.getNavigation().stop();
            if (dragon != null) return done(Status.SUCCESS, "dragon respawned");
            // The four crystals beam for about 30 seconds, then explode as the dragon appears. If they
            // vanish with no dragon, the sequence was cancelled and a fresh set is needed.
            int near = portalCrystals();
            if (near == 0 && me.tickCount - placedAt > 20 * 45)
                return done(Status.FAILED, "the respawn was cancelled; the crystals are gone");
            if (me.tickCount - placedAt > 20 * 90)
                return done(Status.FAILED, "the dragon didn't come back");
            return Status.RUNNING;
        }

        // Craft any missing crystals first, away from the rim so the table blocks nothing.
        if (body.count("minecraft:end_crystal") + portalCrystals() < 4) {
            Vec3 centre = portalCentre();
            Vec3 bench = safePoint(centre.add(9, 0, 0));
            if (!arrived(bench, 3)) {
                activity = "making end crystals";
                gotoPoint(bench);
                return Status.RUNNING;
            }
            activity = "making end crystals";
            var recipes = KnowledgeLoader.KNOWLEDGE.recipesFor("minecraft:end_crystal");
            if (recipes.isEmpty()) return done(Status.FAILED, "I don't know how to make an end crystal");
            var recipe = recipes.get(0);
            Status st = body.craft(recipe, 1, KnowledgeLoader.ADAPTERS.supportFor(recipe.type()));
            if (st == Status.FAILED) {
                // A watchdog abort from the fight can fail the first craft call outright; retry a while
                // before concluding the ingredients or table are really missing.
                if (craftFailSince < 0) craftFailSince = me.tickCount;
                if (me.tickCount - craftFailSince > 20 * 60)
                    return done(Status.FAILED, "I need end crystals, or glass, eyes of ender and ghast tears and a crafting table to make them");
                return Status.RUNNING;
            }
            craftFailSince = -1;
            return Status.RUNNING;
        }

        // One crystal a side, on the bedrock rim.
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos rimPos = portal.relative(dir, 3);
            if (sideCovered(dir)) continue;
            activity = "placing end crystals on the exit portal";
            BlockPos above = rimPos.above();
            var aboveState = body.level().getBlockState(above);
            if (!aboveState.isAir() && aboveState.getDestroySpeed(body.level(), above) >= 0) {
                // A torch or the egg where the crystal goes: step in and clear it first.
                if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(above)) > 4.2 * 4.2) {
                    gotoPoint(safePoint(portalCentre().add(dir.getStepX() * 5, 0, dir.getStepZ() * 5)));
                    return Status.RUNNING;
                }
                me.getNavigation().stop();
                body.mineCell(above);
                return Status.RUNNING;
            }
            if (!rim(body.level().getBlockState(rimPos))) {
                // A rim block gone: obsidian in its place is what the game accepts.
                if (body.count("minecraft:obsidian") == 0)
                    return done(Status.FAILED, "part of the exit portal rim is missing and I've no obsidian for it");
                if (me.getEyePosition().distanceToSqr(Vec3.atCenterOf(rimPos)) > 3.6 * 3.6) {
                    gotoPoint(safePoint(portalCentre().add(dir.getStepX() * 6, 0, dir.getStepZ() * 6)));
                    return Status.RUNNING;
                }
                if (body.mayChange(rimPos)) {
                    body.level().setBlock(rimPos, Blocks.OBSIDIAN.defaultBlockState(), 3);
                    body.removeItems("minecraft:obsidian", 1);
                }
                return Status.RUNNING;
            }
            Vec3 stand = safePoint(portalCentre().add(dir.getStepX() * 6, 0, dir.getStepZ() * 6));
            if (!arrived(stand, 1.6)) {
                if (!avoidEndermen()) gotoPoint(stand);
                return Status.RUNNING;
            }
            me.getNavigation().stop();
            me.getLookControl().setLookAt(rimPos.getX() + 0.5, rimPos.getY() + 1, rimPos.getZ() + 0.5);
            if (placeCrystal(rimPos)) {
                body.dbg("dragon: placed end crystal on " + dir + " rim at " + rimPos.toShortString()
                        + ", sides covered=" + portalCrystals());
                if (portalCrystals() >= 4) placedAt = me.tickCount;
            } else {
                // Something is standing where the crystal goes, or the rim is blocked: step back and retry.
                gotoPoint(safePoint(portalCentre().add(dir.getStepX() * 9, 0, dir.getStepZ() * 9)));
                if (me.tickCount - startedAt > 20 * 120)
                    return done(Status.FAILED, "I couldn't place the end crystals on the portal rim");
            }
            return Status.RUNNING;
        }
        placedAt = me.tickCount;
        body.dbg("dragon: four crystals placed, respawn sequence running");
        return Status.RUNNING;
    }

    /** Sides of the portal rim that already hold a crystal, as the game's own respawn check sees them. */
    private boolean sideCovered(Direction dir) {
        AABB box = new AABB(portal.above().relative(dir, 2));
        return !body.level().getEntitiesOfClass(EndCrystal.class, box, e -> e.isAlive()).isEmpty();
    }

    private int portalCrystals() {
        int n = 0;
        for (Direction dir : Direction.Plane.HORIZONTAL) if (sideCovered(dir)) n++;
        return n;
    }

    /** Place one carried end crystal on a rim block through the real item use, so the respawn triggers. */
    private boolean placeCrystal(BlockPos rimPos) {
        int slot = me.inventory.find(s -> s.is(Items.END_CRYSTAL));
        if (slot < 0) return false;
        ServerPlayer fake = body.fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        ItemStack held = Compat.copyWithCount(me.inventory.getItem(slot), 1);
        fake.setItemInHand(InteractionHand.MAIN_HAND, held);
        var hit = new BlockHitResult(Vec3.atCenterOf(rimPos).add(0, 0.5, 0), Direction.UP, rimPos, false);
        var result = held.useOn(new UseOnContext(fake, InteractionHand.MAIN_HAND, hit));
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        if (!result.consumesAction()) return false;
        me.inventory.removeItem(slot, 1);
        me.swing(InteractionHand.MAIN_HAND);
        body.cleanEmpty();
        return true;
    }
}
