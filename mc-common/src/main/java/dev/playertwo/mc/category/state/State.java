package dev.playertwo.mc.category.state;

import dev.playertwo.core.brain.Status;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.Compat;
import dev.playertwo.mc.Survivor;
import java.util.Comparator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * State management owner (docs/entitybody-topology-map.md): the tick
 * lifecycle, body safety reflexes, follow/stay/come, idle escape to the
 * surface, fresh-drop and experience absorption, and own vitals/experience
 * readings. Extracted from EntityBody with identical semantics; EntityBody
 * keeps delegating wrappers. Body state and helpers that other owners still
 * share stay in EntityBody and are reached through {@link StateHost}.
 */
public final class State {
    private final StateHost host;
    private final CompanionEntity me;

    public State(StateHost host) {
        this.host = host;
        this.me = host.me();
    }

    public dev.playertwo.core.survival.Vitals vitals() { return host.survivorFeel(); }

    public Status react(dev.playertwo.core.survival.Instinct.Reflex r) { host.markWork(); return host.survivorReact(r); }

    public Survivor survivor() { return host.survivor(); }

    public long dayTime() { return host.level().getDayTime(); }

    /** Out of air and not getting out by swimming: to the nearest dry spot, if there is one. */
    public void teleportToAir() {
        BlockPos dry = host.nearestDrySpot();
        if (dry == null) return;
        host.diag("teleporting to " + dry.toShortString());
        me.teleportTo(dry.getX() + 0.5, dry.getY(), dry.getZ() + 0.5);
        host.clearScaffold();
        me.getNavigation().stop();
    }

    /**
     * Last-resort body safety, whatever the brain is doing: dig gravel/sand out of the head
     * cell before it suffocates (iron segment run 50611815808 died inWall at 95,19,317
     * heading up an escape staircase into a gravel column, hand-mining with no pickaxe left),
     * and clutch a fall -- water bucket first, else a scaffold block under the feet -- rather
     * than taking a cave/cliff drop at full damage.
     */
    public void safetyReflex() {
        if (me.isInWall()) { host.setInWallTicks(host.inWallTicks() + 1); host.setSuffocationTick(me.tickCount); }
        BlockPos head = me.blockPosition().above();
        BlockState hs = host.level().getBlockState(head);
        BlockPos buried = me.blockPosition();
        BlockState fs = host.level().getBlockState(buried);
        if (me.isInWall() && !fs.getCollisionShape(host.level(), buried).isEmpty() && fs.getDestroySpeed(host.level(), buried) >= 0) {
            host.mineCell(buried); // buried to the waist (escape staircase, run 50684716663): dig out, don't suffocate in place
            return;
        }
        if (me.isInWall() && fs.getCollisionShape(host.level(), buried).isEmpty()
                && hs.getCollisionShape(host.level(), head).isEmpty()) {
            // Own cells are open but the bounding box overlaps a neighbouring
            // column (drifted against an obsidian pillar while mining cage bars
            // at 39,74,0, dragon arena run 51275610503, suffocated in place):
            // centre on our own cell, away from the overlapping column.
            me.getNavigation().stop();
            me.getMoveControl().setWantedPosition(buried.getX() + 0.5, me.getY(), buried.getZ() + 0.5, 1.0);
            return;
        }
        if (!hs.getCollisionShape(host.level(), head).isEmpty() && (me.isInWall() || hs.getBlock() instanceof net.minecraft.world.level.block.FallingBlock)) {
            if (hs.getDestroySpeed(host.level(), head) >= 0) host.mineCell(head);
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos side = me.blockPosition().relative(dir);
                if (host.open(side) && host.open(side.above())) {
                    me.getMoveControl().setWantedPosition(side.getX() + 0.5, side.getY(), side.getZ() + 0.5, 1.0);
                    break;
                }
            }
            return;
        }
        if (me.onGround() || me.isInWater() || me.getDeltaMovement().y > -0.4 || me.fallDistance < 1) return;
        BlockPos feet = BlockPos.containing(me.getX(), me.getY() - 0.5, me.getZ());
        int ground = feet.getY();
        while (ground > host.level().getMinBuildHeight() && host.open(new BlockPos(feet.getX(), ground, feet.getZ()))) ground--;
        int drop = feet.getY() - ground;
        if (drop < 3) return; // a hop down, not a fall worth clutching
        if (host.count("minecraft:water_bucket") > 0 && drop <= 8 && host.level().getBlockState(feet).canBeReplaced() && host.mayChange(feet)) {
            host.level().setBlock(feet, net.minecraft.world.level.block.Blocks.WATER.defaultBlockState(), 3);
            host.removeItems("minecraft:water_bucket", 1);
            host.keepOrDrop(new ItemStack(BuiltInRegistries.ITEM.get(Compat.id("minecraft:bucket"))));
            host.dbg("fall clutch: water bucket at " + feet.toShortString() + " (drop " + drop + ", health " + me.getHealth() + ")");
            return;
        }
        String id = host.scaffoldItem();
        if (id != null && host.level().getBlockState(feet).canBeReplaced() && host.placeScaffold(feet, id))
            host.dbg("fall clutch: scaffold " + id + " at " + feet.toShortString() + " (drop " + drop + ", health " + me.getHealth() + ")");
    }

    public void tickServer() {
        if (host.usingHeldItem()) host.useHeldItemStep(); // use duration advances whoever asked
        // Dimension change on the same entity = portal crossing (death respawn is a new
        // entity with its own die/respawn events). Record it as a decision event with
        // reason, so a dump can distinguish portal crossing from death (dragon arena
        // run 51291475860: respawn order started in overworld, cause indistinguishable).
        String dim = host.dimensionId();
        if (host.lastDimension() == null) host.setLastDimension(dim);
        else if (!host.lastDimension().equals(dim)) {
            String reason = "from " + host.lastDimension() + " to " + dim + " health=" + (int) me.getHealth()
                    + " portalTravelling=" + host.portalTravelling() + " portalTarget=" + host.portalTargetDim();
            host.event("survival", "dimension", "change", me.blockPosition(), reason);
            host.dbg("dimension change " + reason + " at " + me.blockPosition().toShortString());
            host.setLastDimension(dim);
        }
        ServerPlayer owner = me.ownerPlayer();
        if (owner != null) {
            Vec3 p = owner.position();
            if (p.distanceToSqr(host.lastOwnerPos()) > 0.04) { host.setLastOwnerPos(p); host.setLastOwnerMove(me.tickCount); }
            host.setIdleTicks(me.tickCount - host.lastOwnerMove());
        } else {
            host.setIdleTicks(Integer.MAX_VALUE / 2); // no owner: free to work on its own
        }
        if (host.lastFought() != null && !host.lastFought().isAlive()) {
            absorbFresh(host.lastFought().getBoundingBox().inflate(4.0));
            if ((host.lastFought().deathTime > 0 || host.lastFought().getHealth() <= 0) && me.distanceToSqr(host.lastFought()) < 1024)
                host.gainXp(Compat.experienceReward(host.lastFought(), host.level(), me), "kill");
            host.setLastFought(null);
        }
        // The brain may stop calling craft() once the item count is met; tidy up a station left standing.
        if (host.station() != null && me.tickCount - host.lastStationTick() > 10) host.releaseStation();
        host.dragonAbandon(); // a dropped dragon order must not leave its stand-in player in the End
        if (me.tickCount % 20 == 0) {
            BlockPos feet = me.blockPosition();
            host.recordMovement(me.tickCount, feet.getX(), feet.getY(), feet.getZ(), host.activity(),
                    host.target() == null ? "" : host.target().toShortString(),
                    me.getNavigation().isDone() ? "idle" : "moving");
        }
        safetyReflex();
        host.watchdog();
        host.diagnose();
        if (me.tickCount % 200 == 0) {
            String snapshot = host.debugSnapshot();
            host.recordSnapshot(me.tickCount, snapshot);
            if (host.debugOn()) host.dbg("snapshot " + snapshot);
        }
        host.pickUpItems();
        host.swim();
        if (host.setSeenCooldown(host.seenCooldown() - 1) <= 0 && host.budgetHeavy(host.level())) { host.setSeenCooldown(100); host.scanSeen(); }
        if (host.attackCooldown() > 0) host.setAttackCooldown(host.attackCooldown() - 1);
    }

    /**
     * Deposit what a break or kill just spawned straight into the inventory, skipping the item entity's whole
     * lifecycle (spawn packet, physics, walk-over pickup). Only items born this tick or the last are taken, from one
     * small box query per event, so mod-specific drops (loot modifiers, vein miners, custom break hooks) are
     * included because they have already happened. Whatever doesn't fit or isn't allowed stays on the ground.
     */
    public void absorbFresh(net.minecraft.world.phys.AABB box) {
        if (!host.autoLoot()) return;
        for (ItemEntity ie : host.level().getEntitiesOfClass(ItemEntity.class, box, e -> e.isAlive() && e.tickCount <= 2)) {
            ItemStack stack = ie.getItem();
            if (!host.prefsAllowed(dev.playertwo.mc.category.perception.Recognition.idOf(stack)) || host.spoilCapped(dev.playertwo.mc.category.perception.Recognition.idOf(stack)) || host.tossedForRoom(ie)) continue;
            ItemStack rest = host.tossSpoilFor(host.stow(stack.copy()));
            host.setAbsorbed(host.absorbed() + stack.getCount() - rest.getCount());
            if (rest.isEmpty()) ie.discard(); else ie.setItem(rest);
        }
    }

    /** Experience orbs its own work just spawned (an ore, a furnace, a grindstone): taken before they drift to anyone else. */
    public void absorbXp(net.minecraft.world.phys.AABB box, String source) {
        int points = 0;
        for (var orb : host.level().getEntitiesOfClass(net.minecraft.world.entity.ExperienceOrb.class, box,
                e -> e.isAlive() && e.tickCount <= 2)) {
            points += orb.getValue();
            orb.discard();
        }
        if (points > 0) host.gainXp(points, source);
    }

    public int ownerIdleTicks() { return host.idleTicks(); }

    public Status followOwner(double comfortable) {
        ServerPlayer owner = me.ownerPlayer();
        if (owner == null) return Status.RUNNING;
        if (owner.level() != me.level()) {
            // Follow intent is (owner dimension, owner cell) to Navigate: the
            // portal transit leg is inside the route, never a teleport.
            host.navigate(owner.level().dimension().location().toString(), owner.blockPosition());
            return Status.RUNNING;
        }
        LivingEntity threat = threatTo(owner);
        if (threat != null) { host.fight(threat); return Status.RUNNING; }
        double d = me.distanceToSqr(owner);
        // Left behind, or not getting any closer for a while (a cliff, a river, a hole): come the way a pet would.
        if (host.followFrom() == null || d <= (comfortable + 3) * (comfortable + 3) || me.blockPosition().distSqr(host.followFrom()) > 4) { host.setFollowFrom(me.blockPosition()); host.setFollowStillSince(me.tickCount); }
        // No teleport fallback in Follow/Come (primitive contract): navigate,
        // or fail with the blocked reason navigation recorded.
        if (d > comfortable * comfortable) host.gotoEntity(owner);
        else me.getNavigation().stop();
        me.getLookControl().setLookAt(owner);
        return Status.RUNNING;
    }

    /** Only what is actually attacking: a mob targeting the owner or us, or whatever last hit the owner. Neutral mobs are left alone. */
    public LivingEntity threatTo(ServerPlayer owner) {
        return host.level().getEntitiesOfClass(Mob.class, owner.getBoundingBox().inflate(32), m -> m.isAlive() && m instanceof Enemy
                && !(m instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon)
                && (m.getTarget() == owner || m.getTarget() == me || owner.getLastHurtByMob() == m)
                && (me.distanceToSqr(m) <= 100 || host.highThreat(m) || host.shelterMelee(m)))
                .stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
    }

    public Status stay() { me.getNavigation().stop(); return Status.RUNNING; }

    public Status comeToOwner(double comfortable) {
        ServerPlayer owner = me.ownerPlayer();
        if (owner == null) { host.fail("no owner to come to"); return Status.FAILED; }
        if (owner.level() != me.level()) { host.navigate(owner.level().dimension().location().toString(), owner.blockPosition()); return Status.RUNNING; }
        if (me.distanceToSqr(owner) <= comfortable * comfortable) {
            me.getNavigation().stop();
            host.event("follow", "come", "arrived", owner.blockPosition(), "come terminates on arrival, no teleport");
            return Status.SUCCESS;
        }
        host.gotoEntity(owner);
        return Status.RUNNING;
    }

    /** Stand still at our own cell centre: clearing a falling column beside the
     *  step must not let move-control momentum carry the body into the column,
     *  where fallen sand pushes it up the pile suffocating (arena 51221738707). */
    public void holdPosition() {
        me.getNavigation().stop();
        Vec3 c = Vec3.atBottomCenterOf(me.blockPosition());
        me.getMoveControl().setWantedPosition(c.x, c.y, c.z, 0.7);
    }

    public boolean escapeIfUnderground() {
        // The owner is down here too: follow them, don't climb away from them. A different
        // dimension is the portal-follow path's job, not an ascent.
        ServerPlayer owner = me.ownerPlayer();
        if (owner != null && owner.level() != me.level()) return false;
        if (owner != null && me.distanceToSqr(owner) <= 16 * 16 && owner.getBlockY() <= host.surfaceAround() - 4)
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
    public boolean undergroundHere() {
        return (host.belowWide(8) || host.enclosedHere() && host.below(4) || host.inOpenShaft())
                && !(me.isInWater() && host.level().canSeeSky(me.blockPosition().above()));
    }

    public boolean startEscape(String why) {
        if (host.level().dimensionType().hasCeiling()) return false;
        if (host.escaping()) return host.ascend();
        // Enclosed at surface height counts too: bow milestone run 50924648863 hunted
        // spiders inside a dark-oak canopy at y=70 (surfaceAround=70, so below(4) was
        // false), wander oscillated between three leaf cells, and every watchdog abort
        // replanned the same spider hunt for the 1560s cap with zero string.
        if (host.escapeCoolingDown() || (!me.onGround() && !me.isInWater()) || host.surfaceHere() || !undergroundHere()) return false;
        // Walkable open sky within reach (canopy/overhang edge) is not a cave to escape from unless walled in a shaft.
        if (!host.inOpenShaft() && host.nearOpenSky()) return false;
        // Keep active search legs moving past surface overhangs/shallow valleys unless deep below local terrain or in an open shaft.
        if (host.walkingCommittedSearchLeg()) {
            if (!(host.belowWide(14) && host.below(8) && !host.nearOpenSky()) && !(host.inOpenShaft() && host.below(10))) return false;
        } else if (host.walkingSearchLeg() && !(host.belowWide(8) && host.below(4) && !host.nearOpenSky()) && !(host.inOpenShaft() && host.below(5))) {
            return false;
        }
        host.setEscaping(true);
        host.event("escape", why, "underground", me.blockPosition(), why + " underground, escaping to surface");
        return host.ascend();
    }

    public int levelBlocker() { return host.enchantLevelBlocker(); }

    public int experienceLevel() { return host.experienceLevel(); }
}
