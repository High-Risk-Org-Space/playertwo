package dev.playertwo.mc.category.fighting;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.survival.MobTactics;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.Compat;
import dev.playertwo.mc.DragonFight;
import dev.playertwo.mc.Survivor;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Fighting owner (docs/entitybody-topology-map.md): the body's combat entry
 * points (attack, fight, meleeHit, swingAt, lookAtLegs, noteFought), the
 * dragon fight entry, and mob farming (huntStep, acquirePrey) with its hunt
 * state. Species tactics stay in Survivor; the dragon composition stays in
 * DragonFight. Extracted from EntityBody with identical semantics; EntityBody
 * keeps delegating wrappers. Body services owned elsewhere are reached
 * through {@link FightingHost}.
 */
public final class Fighting {
    /** Same reach EntityBody scans from (EntityBody.SCAN_RADIUS). */
    private static final int SCAN_RADIUS = 20;

    private final CompanionEntity me;
    private final Survivor survivor;
    private final DragonFight dragon;
    private FightingHost host;

    // ---- hunting state (moved from EntityBody) ------------------------------------------
    private String huntKey;
    private BlockPos huntAnchor;
    private BlockPos huntSpawner;
    private LivingEntity huntPrey;
    private int huntKills, huntWaitSince, huntRetreatSince, huntProgressAt;
    private final java.util.Map<Integer, String> stalledPrey = new java.util.HashMap<>();
    private double huntBestDistSq = Double.MAX_VALUE;
    private float huntPreyHealth = Float.MAX_VALUE;
    private boolean huntRetreating;
    private BlockPos huntNavTarget;
    private int lastHuntLogPreyId = -1;
    private BlockPos lastHuntLogTarget;

    public Fighting(CompanionEntity me, Survivor survivor, DragonFight dragon) {
        this.me = me;
        this.survivor = survivor;
        this.dragon = dragon;
    }

    public void bind(FightingHost host) { this.host = host; }

    private ServerLevel level() {
        return (ServerLevel) me.level();
    }

    /** Read by Communication through the body's adapter (debug snapshot). */
    public String huntKey() { return huntKey; }

    /** Read by Communication through the body's adapter (debug snapshot). */
    public LivingEntity huntPrey() { return huntPrey; }

    public void attack(LivingEntity enemy) { survivor.fight(enemy); }

    public Status dragonFight() { host.markWork(); return dragon.fight(); }

    public void noteFought(LivingEntity enemy) { host.lastFought(enemy); }

    public Status huntStep(Source src, String item, int want) {
        MobTactics.Traits traits = huntPrey != null && huntPrey.isAlive() ? Survivor.traitsOf(huntPrey) : MobTactics.Traits.GENERIC;
        String key = item + "|" + src.id();
        if (!key.equals(huntKey)) {
            huntKey = key; huntAnchor = me.blockPosition(); huntSpawner = null; huntPrey = null;
            huntKills = 0; huntRetreating = false; huntWaitSince = me.tickCount;
            huntBestDistSq = Double.MAX_VALUE; stalledPrey.clear();
            host.dbg("farming " + src.id() + " for " + item + " x" + want + " from " + huntAnchor.toShortString());
        }
        // A kill is progress even when the drop roll misses: the farm keeps going.
        if (huntPrey != null && !huntPrey.isAlive()) {
            stalledPrey.remove(huntPrey.getId());
            huntPrey = null; huntBestDistSq = Double.MAX_VALUE; huntKills++; host.jobTicks(0); huntWaitSince = me.tickCount;
            host.clearSearchLeg();
            me.gain("guard", 3);
            host.dbg("farmed kill " + huntKills + " (" + src.id() + "), have " + host.count(item) + " " + item);
        }
        BlockPos spawner = survivor.spawnerNear();
        if (spawner != null && !spawnerMatches(spawner, src.id())) spawner = null;
        if (spawner != null) { huntSpawner = spawner; huntAnchor = spawner; }
        else if (huntSpawner != null && level().hasChunkAt(huntSpawner)
                && !level().getBlockState(huntSpawner).is(net.minecraft.world.level.block.Blocks.SPAWNER)) {
            huntSpawner = null;
        }
        BlockPos spawnerAnchor = spawner != null ? spawner : huntSpawner;

        // Recover the drop before looking for the next one (a ghast tear does not wait around).
        if (host.approachDrop(item, traits.flying() ? 32 : 20)) { host.jobTicks(0); return Status.RUNNING; }
        // Retreat/heal latch: break off early, resume only once healed (hysteresis in MobTactics).
        double health = me.getHealth() / me.getMaxHealth();
        if (!huntRetreating && health < MobTactics.retreatHealth(traits, 1, spawnerAnchor != null) && survivor.hasFood()) {
            huntRetreating = true; huntRetreatSince = me.tickCount;
            host.dbg("breaking off to heal at " + (int) (health * 100) + "% health");
        }
        if (huntRetreating) {
            if (MobTactics.healed(health) || !survivor.hasFood() && me.tickCount - huntRetreatSince > 400) {
                huntRetreating = false; huntWaitSince = me.tickCount;
                host.dbg("healed, resuming the farm");
            } else {
                if (huntPrey != null && huntPrey.isAlive() && me.distanceToSqr(huntPrey) < 144) {
                    Vec3 away = me.position().subtract(huntPrey.position());
                    Vec3 to = me.position().add(new Vec3(away.x, 0, away.z).normalize().scale(12));
                    if (me.getNavigation().isDone()) me.getNavigation().moveTo(to.x, me.getY(), to.z, 1.4);
                } else if (huntAnchor != null && me.blockPosition().distSqr(huntAnchor) > 36) host.travel(huntAnchor);
                else me.getNavigation().stop();
                survivor.eatIfHurt();
                host.patient();
                return Status.RUNNING;
            }
        }

        // Bounded combat progress for every mob including bosses and flyers: if neither
        // damage nor distance closure happens within 600 ticks, exclude this target
        // state and re-acquire inside the arena/range; if no alternative target exists
        // for a boss/flyer/spawner fight, fail cleanly instead of wandering into walls.
        LivingEntity stalledOut = null;
        if (huntPrey != null && huntPrey.isAlive() && !huntRetreating && me.tickCount - huntProgressAt > 600) {
            host.dbg("no combat progress on " + src.id() + " for 30 s; breaking off to re-acquire");
            stalledPrey.put(huntPrey.getId(), preyStateKey(huntPrey));
            stalledOut = huntPrey;
            huntPrey = null; huntBestDistSq = Double.MAX_VALUE; survivor.clearCanopy(); huntWaitSince = me.tickCount;
        }
        LivingEntity prey = acquirePrey(src, traits);
        if (prey == null && stalledOut != null) {
            MobTactics.Traits stalledTraits = Survivor.traitsOf(stalledOut);
            if (stalledTraits.boss() || stalledTraits.flying() || spawnerAnchor != null) {
                host.fail("no combat progress on " + src.id() + " at " + stalledOut.blockPosition().toShortString());
                huntKey = null; host.endJob();
                return Status.FAILED;
            }
        }
        if (prey != null) {
            double d2 = me.distanceToSqr(prey);
            if (prey.getHealth() < huntPreyHealth - 0.01f) {
                huntPreyHealth = prey.getHealth();
                huntBestDistSq = d2;
                huntProgressAt = me.tickCount;
                host.jobTicks(0);
            } else if (huntBestDistSq == Double.MAX_VALUE || Math.sqrt(huntBestDistSq) - Math.sqrt(d2) >= 0.5) {
                huntBestDistSq = d2;
                huntProgressAt = me.tickCount;
                host.jobTicks(0);
            }
        }
        if (prey == null) {
            survivor.eatIfHurt();
            // At a spawner (or a ghast/blaze anchor) the next one comes to us: wait there, healed,
            // instead of wandering off. Bounded, so an inactive spawner is reported, not waited on forever.
            if (spawnerAnchor != null) {
                if (me.tickCount - huntWaitSince > 20 * 300) {
                    host.fail("no " + src.id() + " came to farm here");
                    huntKey = null; huntSpawner = null; host.endJob();
                    return Status.FAILED;
                }
                if (me.blockPosition().distSqr(spawnerAnchor) > 64) host.travel(spawnerAnchor);
                else { me.getNavigation().stop(); host.patient(); }
                return Status.RUNNING;
            }
            // No prey in reach and underground: surface prey (cows and the like) is not
            // down here, so ascend with the order retained instead of wandering the cave.
            // Spawner/blaze/ghast waits above are not wander and keep waiting in place.
            if (host.startEscape("hunt")) { host.jobTicks(0); return Status.RUNNING; }
            return host.searchStep(src, true);
        }
        host.escaping(false); // prey is here (spawner farm included): fight it where it stands
        huntWaitSince = me.tickCount;
        // No way to reach it is a supply problem to report, not a chase to lose slowly.
        traits = Survivor.traitsOf(prey);
        if (traits.flying() && prey.getY() - me.getY() > 6
                && (me.inventory.find(s -> s.getItem() instanceof net.minecraft.world.item.BowItem
                        || s.getItem() instanceof net.minecraft.world.item.CrossbowItem) < 0 || host.count("minecraft:arrow") == 0)) {
            host.fail(host.count("minecraft:arrow") == 0 ? "I need arrows to farm flying prey" : "I need a bow to farm flying prey");
            huntKey = null; host.endJob();
            return Status.FAILED;
        }
        // Melee hunt movement is just goto-prey through unified navigation: the voxel
        // planner costs walking, digging, staircasing, bridging and pillaring in one
        // route, so a leaves wall is dug through and an open stair route around is
        // walked, whichever is cheaper. The old dig-toward-prey heuristic ran before
        // fight pathfinding ever tried (navigation is done until moveTo is called) and
        // dug at an overhang for 5,651 ticks in segment run 51149410533 while the
        // north stair route stood open. Ranged and retreat tactics stay in fight().
        boolean canShoot = !traits.projectileImmune() && !survivor.isBossArmoured(prey) && me.hasLineOfSight(prey)
                && me.distanceToSqr(prey) <= (traits.boss() || traits.ranged() || traits.aquatic() ? 1024 : 400) && host.count("minecraft:arrow") > 0
                && me.inventory.find(s -> s.getItem() instanceof net.minecraft.world.item.BowItem
                        || s.getItem() instanceof net.minecraft.world.item.CrossbowItem) >= 0;
        // Bosses stay in survivor.fight() even when closing to melee so skull
        // dodging, retreat/heal, and live target pursuit are never preempted by a
        // committed ground A* path to an old position.
        if (!traits.flying() && !traits.boss() && me.distanceToSqr(prey) > 6.0 && !canShoot
                && (!(prey instanceof net.minecraft.world.entity.monster.Enemy) || me.getHealth() / me.getMaxHealth() >= 0.35)) {
            BlockPos preyCell = prey.blockPosition();
            if (host.navSkippedNear(preyCell) && me.distanceToSqr(prey) <= 256) {
                // Close prey behind a fence/wall (pen cull): ignoring it loops
                // re-acquire/ignore forever (lure run 51597776622 x10). Go direct;
                // entity pathing plus dig/bridge in fight movement closes the gap.
                host.gotoEntity(prey);
                return Status.RUNNING;
            }
            if (host.navSkippedNear(preyCell)) {
                // Goto to this prey was wedge-skipped: record its state key and look
                // for another prey instead of idling on the skip.
                host.event("hunt", "goto-prey-skipped", src.id(), preyCell, "nav skip active; ignoring prey at current state");
                stalledPrey.put(prey.getId(), preyStateKey(prey));
                huntPrey = null; huntBestDistSq = Double.MAX_VALUE; huntWaitSince = me.tickCount;
                LivingEntity alt = acquirePrey(src, traits);
                if (alt == null && (traits.boss() || spawnerAnchor != null)) {
                    host.fail("cannot reach " + src.id() + " at " + preyCell.toShortString());
                    huntKey = null; host.endJob();
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if (huntNavTarget == null || huntNavTarget.distSqr(preyCell) > 9
                    || me.blockPosition().distSqr(huntNavTarget) <= 1) huntNavTarget = preyCell;
            if (!me.blockPosition().equals(huntNavTarget)) {
                if (prey.getId() != lastHuntLogPreyId || !huntNavTarget.equals(lastHuntLogTarget)) {
                    lastHuntLogPreyId = prey.getId();
                    lastHuntLogTarget = huntNavTarget;
                    host.event("hunt", "goto-prey", src.id(), huntNavTarget, "unified navigation to prey");
                }
                host.clearSearchLeg();
                host.travelNav(huntNavTarget, true);
                if (host.navPlanFailedFor(huntNavTarget) && me.distanceToSqr(prey) > 256 && me.getNavigation().isDone()) {
                    host.event("hunt", "goto-prey-unreachable", src.id(), preyCell,
                            "no route to distant prey; ignoring prey at current state");
                    stalledPrey.put(prey.getId(), preyStateKey(prey));
                    huntPrey = null;
                    huntNavTarget = null;
                    lastHuntLogPreyId = -1;
                    lastHuntLogTarget = null;
                    huntBestDistSq = Double.MAX_VALUE;
                    huntWaitSince = me.tickCount;
                }
                return Status.RUNNING;
            }
        }
        huntNavTarget = null;
        lastHuntLogPreyId = -1;
        lastHuntLogTarget = null;
        survivor.fight(prey);
        return Status.RUNNING;
    }

    private boolean spawnerMatches(BlockPos spawner, String mobId) {
        String tag = Compat.savedTag(level().getBlockEntity(spawner));
        return tag != null && tag.contains("\"" + mobId + "\"");
    }

    private String preyStateKey(LivingEntity e) {
        boolean hasBow = host.count("minecraft:arrow") > 0
                && me.inventory.find(s -> s.getItem() instanceof net.minecraft.world.item.BowItem
                        || s.getItem() instanceof net.minecraft.world.item.CrossbowItem) >= 0;
        return (e.getBlockX() >> 2) + "," + (e.getBlockY() >> 2) + "," + (e.getBlockZ() >> 2)
                + "|" + Math.round(e.getHealth() * 10)
                + "|bow=" + hasBow
                + "|chunk=" + (me.getBlockX() >> 4) + "," + (me.getBlockZ() >> 4);
    }

    public LivingEntity acquirePrey(Source src, MobTactics.Traits traits) {
        stalledPrey.entrySet().removeIf(en -> !(level().getEntity(en.getKey()) instanceof LivingEntity le) || !le.isAlive());
        double keep = traits.flying() ? 128 : 64; // a ghast that rose overhead is still the prey
        if (huntPrey != null && huntPrey.isAlive() && CompanionEntity.typeId(huntPrey).equals(src.id())
                && me.distanceToSqr(huntPrey) < keep * keep) {
            if (huntPrey.getHealth() < huntPreyHealth - 0.01f) {
                huntPreyHealth = huntPrey.getHealth();
                huntBestDistSq = me.distanceToSqr(huntPrey);
                huntProgressAt = me.tickCount;
            }
            if (me.hasLineOfSight(huntPrey) || me.distanceToSqr(huntPrey) < 144 || me.tickCount - huntProgressAt < 200) return huntPrey;
            huntPrey = null; huntBestDistSq = Double.MAX_VALUE; // out of sight and not getting anywhere: re-acquire from the anchor
        }
        // Passive prey on a grass plain spawns well outside the 20-block body scan.
        // A 20-block acquire radius left the cow hunt ring-searching past cows ~78 blocks
        // away, then failing "I can't get to minecraft:cow" and replanning a ranch.
        double radius = traits.flying() ? 64 : 96;
        // Ghasts climb: a 64-block cube centred on the companion loses one that rose above the
        // arena, and the farm then stands at the anchor with target=none until it times out.
        List<LivingEntity> found = level().getEntitiesOfClass(LivingEntity.class,
                me.getBoundingBox().inflate(radius, traits.flying() ? 128 : radius, radius),
                e -> e != me && e.isAlive() && CompanionEntity.typeId(e).equals(src.id())
                        && !preyStateKey(e).equals(stalledPrey.get(e.getId()))
                        && (e instanceof net.minecraft.world.entity.FlyingMob
                                || (me.distanceToSqr(e) < 144 && Math.abs(e.getY() - me.getY()) <= 6)
                                || (me.distanceToSqr(e) < 1024 && Math.abs(e.getY() - me.getY()) <= 8
                                        && level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                                                e.getBlockX(), e.getBlockZ()) <= e.getBlockY() + 2)
                                || me.hasLineOfSight(e)));
        huntPrey = found.stream().min(Comparator.comparingDouble(e -> {
            double score = me.distanceTo(e) - (1 - e.getHealth() / e.getMaxHealth()) * 10;
            if (traits.fireImmune() && traits.ranged() && me.getHealth() < me.getMaxHealth() * 0.75)
                score += 6.0 * found.stream().filter(o -> o != e && o.distanceToSqr(e) < 64).count();
            return score;
        })).orElse(null);
        if (huntPrey != null) {
            huntPreyHealth = huntPrey.getHealth();
            huntBestDistSq = me.distanceToSqr(huntPrey);
            huntProgressAt = me.tickCount;
        }
        return huntPrey;
    }

    public void fight(LivingEntity enemy) { survivor.fight(enemy); }

    public void meleeHit(LivingEntity enemy) {
        me.setSprinting(true); // a teleported enderman is re-acquired at a run, not a stroll
        lookAtLegs(enemy);
        host.lastFought(enemy);
        if (me.distanceToSqr(enemy) > 6.0) { host.gotoEntity(enemy); return; }
        me.getNavigation().stop();
        swingAt(enemy);
    }

    public void lookAtLegs(LivingEntity enemy) {
        double h = enemy.getBbHeight() * MobTactics.aimHeight(Survivor.traitsOf(enemy));
        me.getLookControl().setLookAt(enemy.getX(), enemy.getY() + h, enemy.getZ());
    }

    public void swingAt(LivingEntity enemy) {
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
        host.lastFought(enemy);
        if (host.attackCooldown() > 0) return;
        host.attackCooldown(12);
        me.swing(InteractionHand.MAIN_HAND);
        ServerPlayer fake = host.fakePlayer();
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
            host.cleanEmpty();
        }
    }
}
