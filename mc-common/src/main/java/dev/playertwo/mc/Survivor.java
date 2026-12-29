package dev.playertwo.mc;

import net.minecraft.core.Direction;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.progress.Progress;
import dev.playertwo.core.survival.Instinct;
import dev.playertwo.core.survival.MobTactics;
import dev.playertwo.core.survival.Sustenance;
import dev.playertwo.core.survival.UseHeldItem;
import dev.playertwo.core.survival.Vitals;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.projectile.LargeFireball;
import net.minecraft.world.entity.projectile.SmallFireball;
import net.minecraft.world.entity.projectile.Snowball;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TridentItem;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** The companion looking after itself and its owner: what it feels, and what it does about it. */
public final class Survivor {
    private final CompanionEntity me;
    private final EntityBody body;
    private Vitals felt = Vitals.CALM;
    private int feltAt = -100, ateAt = -100, shotAt = -100, armourAt = -100;
    private LivingEntity threat;
    private BlockPos fire;
    private int strafeDir = 1, strafeUntil, deflectAt = -100, canopyAt, canopyReadyAt = -1000, canopyReturnSince;
    private int shotsNoDamage; private float healthAtShots = Float.MAX_VALUE; private int armouredUntil;

    public void clearCanopy() { canopy = null; }
    public boolean isBossArmoured(LivingEntity enemy) { return enemy != null && traitsOf(enemy).boss() && me.tickCount < armouredUntil; }
    private float lastFightHealth = Float.MAX_VALUE;
    private BlockPos canopy, spawnerAt;
    private int spawnerCheckedAt = -100;

    Survivor(CompanionEntity me, EntityBody body) { this.me = me; this.body = body; }

    /** Tactics traits derived from the mob itself: height, flight, ranged attack, fire
     *  immunity, and class-derived projectile immunity / deflectable projectile / explosion /
     *  gaze-aggro. No species id table; a modded mob with these traits gets these tactics. */
    public static MobTactics.Traits traitsOf(LivingEntity e) {
        boolean flying = e instanceof net.minecraft.world.entity.FlyingMob
                || e instanceof net.minecraft.world.entity.animal.FlyingAnimal
                || e instanceof net.minecraft.world.entity.monster.Blaze;
        boolean ranged = e instanceof net.minecraft.world.entity.monster.RangedAttackMob;
        boolean projectileImmune = e instanceof net.minecraft.world.entity.monster.EnderMan;
        boolean deflectable = e instanceof net.minecraft.world.entity.monster.Ghast;
        boolean explosive = e instanceof net.minecraft.world.entity.monster.Creeper;
        // Boss-class from the mob's own numbers, never a species list: very tough or
        // hard-hitting hostiles (wither/warden/ravager/elder-guardian class, modded
        // alike) get boss tactics. Aquatic from underwater breathing (guardian/drowned
        // class): fought from shore/surface, not chased under.
        var dmgAttr = e.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
        double dmg = dmgAttr == null ? 0.0 : dmgAttr.getValue();
        boolean boss = e instanceof Enemy && (e.getMaxHealth() >= 80.0 || dmg >= 12.0);
        boolean aquatic = e.canBreatheUnderwater();
        return new MobTactics.Traits(e.getBbHeight() >= 2.5, flying, ranged, e.fireImmune(),
                projectileImmune, deflectable, explosive, projectileImmune, boss, aquatic);
    }

    Vitals feel() {
        if (!SettingsStore.SETTINGS.survival) return Vitals.CALM;
        if (me.tickCount - armourAt >= 40) { armourAt = me.tickCount; wearArmour(); }
        if (me.tickCount - feltAt < 5) return felt;
        feltAt = me.tickCount;
        var level = body.level();
        ServerPlayer owner = me.ownerPlayer();
        if (owner != null && owner.level() != level) owner = null;
        ServerPlayer o = owner;
        List<Mob> hostile = level.getEntitiesOfClass(Mob.class, me.getBoundingBox().inflate(32), m -> m.isAlive() && m instanceof Enemy
                && !(m instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon)
                && (m.getTarget() == me || o != null && (m.getTarget() == o || o.getLastHurtByMob() == m) || me.getLastHurtByMob() == m)
                && (me.distanceToSqr(m) <= 144 || traitsOf(m).highThreat() || traitsOf(m).shelterMelee()));
        threat = hostile.stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
        if (me.tickCount % 20 < 5) fire = nearbyFire();
        BlockPos at = me.blockPosition();
        boolean dark = level.getBrightness(LightLayer.BLOCK, at) == 0 && level.getMaxLocalRawBrightness(at) < 8;
        int ownerFood = o != null && !o.isCreative() && !o.isSpectator() && me.distanceToSqr(o) < 100 ? o.getFoodData().getFoodLevel() : 20;
        // Own hunger drives eating; ownerFood only decides sharing (Instinct).
        return felt = new Vitals(me.getHealth() / me.getMaxHealth(), me.isOnFire() && !me.fireImmune() || me.isInLava(),
                threat == null ? -1 : me.distanceTo(threat), hostile.size(),
                consumableCarried() && me.tickCount - ateAt >= 40, weapon() >= 0,
                ownerFood, fire != null, dark, body.count("minecraft:torch") > 0, drowning(),
                me.hunger().food(), harmfulEffect());
    }

    Status react(Instinct.Reflex r) {
        switch (r) {
            case ESCAPE_FIRE: return escapeFire();
            case SURFACE: return surface();
            case FLEE: return flee();
            case FIGHT: return fight(threat);
            case EAT: return eat();
            case FEED_OWNER: return feedOwner();
            case EXTINGUISH: return extinguish();
            case TORCH: placeTorch(me.blockPosition()); return Status.SUCCESS;
            default: return Status.SUCCESS;
        }
    }

    private boolean surfacing;

    /** From well before the air runs out until it has its breath back, so it doesn't dive straight down again. */
    private boolean drowning() {
        boolean under = me.isUnderWater();
        if (under && me.getAirSupply() < me.getMaxAirSupply() * 6 / 10) surfacing = true;
        else if (!under && me.getAirSupply() >= me.getMaxAirSupply() * 9 / 10) surfacing = false;
        return surfacing;
    }

    /** Swim to the nearest place the head fits in air, round whatever is overhead; dig up, or teleport out, if there is none. */
    private Status surface() {
        var level = body.level();
        BlockPos head = BlockPos.containing(me.getX(), me.getEyeY(), me.getZ());
        if (!me.isUnderWater()) { me.getNavigation().stop(); return Status.RUNNING; } // breathing: stay put a moment
        List<BlockPos> way = wayToAir(head);
        me.getNavigation().stop();
        if (me.tickCount % 20 == 0) body.dbg("diag way to air: " + (way == null ? "none" : way.size() + " cells, next " + (way.isEmpty() ? "-" : way.get(0).toShortString())
                + ", air at " + (way.isEmpty() ? "-" : way.get(way.size() - 1).toShortString())) + " from " + head.toShortString() + " yaw " + (int) me.getYRot());
        if (way != null && !way.isEmpty()) {
            // Aim one cell ahead: cutting corners catches on the very ledge being swum around.
            BlockPos next = way.get(0);
            me.getMoveControl().setWantedPosition(next.getX() + 0.5, next.getY() - 1, next.getZ() + 0.5, 1.0);
            if (next.getY() > head.getY()) me.getJumpControl().jump();
            // The way round can lead down or stay under a 2-block submerged roof: buoyancy pinning the top hitbox
            // against next.above() prevents horizontal swimming, so dive until the hitbox clears the ceiling.
            else if (next.getY() < head.getY() || me.getY() + me.getBbHeight() > next.getY() + 0.95) {
                me.setDeltaMovement(me.getDeltaMovement().x, Math.min(me.getDeltaMovement().y, -0.15), me.getDeltaMovement().z);
            }
            if (me.getAirSupply() <= 40 && way.size() > 2) mineCeiling(level, head);
        } else {
            mineCeiling(level, head);
            me.getJumpControl().jump();
        }
        if (me.getAirSupply() <= 0 && SettingsStore.SETTINGS.teleport) body.teleportToAir();
        return Status.RUNNING;
    }

    private void mineCeiling(net.minecraft.server.level.ServerLevel level, BlockPos head) {
        BlockPos above = head.above();
        if (!level.getBlockState(above).getCollisionShape(level, above).isEmpty()
                && level.getBlockState(above).getDestroySpeed(level, above) >= 0) {
            body.mineCell(above);
        }
    }

    /** Cells to swim through to reach air, nearest air first; null if none is connected. */
    private List<BlockPos> wayToAir(BlockPos from) {
        var level = body.level();
        Map<BlockPos, BlockPos> came = new HashMap<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        came.put(from, from); queue.add(from);
        while (!queue.isEmpty() && came.size() < 4000) {
            BlockPos p = queue.poll();
            if (level.getFluidState(p).isEmpty() && level.getBlockState(p).getCollisionShape(level, p).isEmpty()) {
                LinkedList<BlockPos> way = new LinkedList<>();
                for (BlockPos q = p; !q.equals(from); q = came.get(q)) way.addFirst(q);
                return way;
            }
            for (Direction d : new Direction[] {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN}) {
                BlockPos q = p.relative(d);
                // the head goes here and the body under it: a gap one block high is no way through
                if (!came.containsKey(q) && level.getBlockState(q).getCollisionShape(level, q).isEmpty() && level.getBlockState(q.below()).getCollisionShape(level, q.below()).isEmpty()) { came.put(q, p); queue.add(q); }
            }
        }
        return null;
    }

    /** Every carried consumable/hold option, derived from item animation/components. */
    java.util.List<Sustenance.Option> carriedOptions() {
        var out = new java.util.ArrayList<Sustenance.Option>();
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack st = me.inventory.getItem(i);
            if (st.isEmpty() || !PrefsStore.PREFS.allowed(EntityBody.idOf(st))) continue;
            var facts = Compat.useFacts(st, me);
            if (UseHeldItem.derive(facts).usable()) out.add(Sustenance.Option.of(facts));
        }
        // Held death-save already in offhand counts as carried.
        ItemStack off = me.getItemBySlot(EquipmentSlot.OFFHAND);
        if (!off.isEmpty()) {
            var facts = Compat.useFacts(off, me);
            if (UseHeldItem.derive(facts).kind() == UseHeldItem.Kind.HOLD) out.add(Sustenance.Option.of(facts));
        }
        return out;
    }

    private boolean consumableCarried() {
        boolean hurtBadly = me.getHealth() < me.getMaxHealth() * 0.35;
        return carriedOptions().stream().anyMatch(o -> !o.harmful()
                && (o.kind() == UseHeldItem.Kind.EAT || o.kind() == UseHeldItem.Kind.DRINK
                    || hurtBadly && o.kind() == UseHeldItem.Kind.HOLD));
    }

    boolean harmfulEffect() {
        return me.getActiveEffects().stream().anyMatch(e ->
                Compat.effectCategory(e) == net.minecraft.world.effect.MobEffectCategory.HARMFUL);
    }

    /** Best eat-animation food slot for sharing with the owner (derived, not id-tabled). */
    private int food() {
        int best = -1, most = 0;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack st = me.inventory.getItem(i);
            if (st.isEmpty() || !PrefsStore.PREFS.allowed(EntityBody.idOf(st))) continue;
            var facts = Compat.useFacts(st, me);
            if (UseHeldItem.derive(facts).kind() != UseHeldItem.Kind.EAT || facts.harmful()) continue;
            if (facts.nutrition() > most) { most = facts.nutrition(); best = i; }
        }
        return best;
    }

    private int weapon() {
        int w = me.inventory.find(s -> s.getItem() instanceof SwordItem || s.getItem() instanceof AxeItem || s.getItem() instanceof TridentItem
                || modded(s) || (s.getItem() instanceof BowItem || s.getItem() instanceof CrossbowItem) && body.count("minecraft:arrow") > 0);
        return w >= 0 ? w : me.inventory.find(s -> EntityBody.idOf(s).equals("minecraft:snowball"));
    }

    public boolean hasFood() { return consumableCarried(); }

    /** Consume if hurt/hungry and carrying something usable; true while still needed. */
    public boolean eatIfHurt() {
        if (!hasFood()) return false;
        boolean needed = me.getHealth() < me.getMaxHealth() * 0.75 || me.hunger().hungry() || harmfulEffect();
        if (!needed) return false;
        eat();
        return hasFood() && (me.getHealth() < me.getMaxHealth() * 0.75 || me.hunger().hungry());
    }

    /**
     * Sustenance decides, the one use-held-item primitive executes: food,
     * drinkable potion, milk cure and offhand death-save all go through
     * body.useHeldItem — no per-item executor here.
     */
    private Status eat() {
        if (body.usingHeldItem()) return body.useHeldItemStep();
        if (me.tickCount - ateAt < 10) return Status.SUCCESS;
        // A hit could kill at this health whether or not the threat is known
        // to be targeting it: hold the death-save before the hit, not after.
        boolean lethal = me.getHealth() < me.getMaxHealth() * 0.35;
        var opts = carriedOptions();
        if (me.hunger().food() > 6 && me.brain().goal() instanceof dev.playertwo.core.brain.Goal.Obtain ob)
            opts.removeIf(o -> o.item().equals(ob.item()));
        var decision = Sustenance.decide(me.getHealth() / me.getMaxHealth(), me.hunger().food(),
                harmfulEffect(), lethal, opts);
        if (decision.action() == Sustenance.Action.NONE) return Status.SUCCESS;
        int slot = me.inventory.find(st -> EntityBody.idOf(st).equals(decision.item()));
        if (slot < 0) {
            // Already held (death-save in offhand): nothing to move.
            if (decision.action() == Sustenance.Action.HOLD_DEATH_SAVE) return Status.SUCCESS;
            return Status.SUCCESS;
        }
        ateAt = me.tickCount; feltAt = -100;
        body.event("survival", "sustenance", decision.action().name().toLowerCase(java.util.Locale.ROOT),
                me.blockPosition(), decision.item() + " ownHunger=" + me.hunger().food()
                + " health=" + Math.round(me.getHealth()) + "/" + Math.round(me.getMaxHealth())
                + " why=" + decision.reason());
        return body.useHeldItem(slot);
    }

    private Status feedOwner() {
        ServerPlayer owner = me.ownerPlayer();
        int slot = food();
        if (owner == null || slot < 0) return Status.SUCCESS;
        if (me.distanceToSqr(owner) > 9) { body.gotoEntity(owner); return Status.RUNNING; }
        ItemStack s = me.inventory.getItem(slot);
        var facts = Compat.useFacts(s, me);
        owner.getFoodData().eat(facts.nutrition(), (float) facts.saturation());
        owner.level().playSound(null, owner.blockPosition(), SoundEvents.GENERIC_EAT, SoundSource.PLAYERS, 1f, 1f);
        s.shrink(1);
        body.cleanEmpty();
        feltAt = -100; ateAt = me.tickCount;
        me.progress().befriend(5);
        return Status.SUCCESS;
    }

    private static boolean isBurnHazard(net.minecraft.server.level.ServerLevel level, BlockPos feet) {
        var s = level.getBlockState(feet);
        if (s.getBlock() instanceof BaseFireBlock) return true;
        if (s.getBlock() instanceof net.minecraft.world.level.block.CampfireBlock
                && s.getValue(net.minecraft.world.level.block.CampfireBlock.LIT)) return true;
        return level.getBlockState(feet.below()).is(Blocks.MAGMA_BLOCK);
    }

    private Status escapeFire() {
        var level = body.level();
        if (me.isInWater()) { me.clearFire(); return Status.SUCCESS; }
        boolean inLava = me.isInLava();
        int hr = inLava ? 24 : 8, vr = inLava ? 6 : 3;
        BlockPos c = me.blockPosition(), water = null, clear = null;
        double bw = Double.MAX_VALUE, bc = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-hr, -vr, -hr), c.offset(hr, vr, hr))) {
            double d = p.distSqr(c);
            if (d < bw && level.getFluidState(p).is(FluidTags.WATER)) { bw = d; water = p.immutable(); }
            else if (d >= 1 && d < bc
                    && level.getBlockState(p).getCollisionShape(level, p).isEmpty()
                    && level.getBlockState(p.above()).getCollisionShape(level, p.above()).isEmpty()
                    && level.getFluidState(p).isEmpty()
                    && level.getFluidState(p.below()).isEmpty()
                    && !isBurnHazard(level, p)
                    && !isBurnHazard(level, p.above())
                    && !level.getBlockState(p.below()).getCollisionShape(level, p.below()).isEmpty()) { bc = d; clear = p.immutable(); }
        }
        boolean inHazard = inLava || isBurnHazard(level, c);
        BlockPos to = (inHazard && clear != null && (water == null || water.distSqr(c) > 4))
                ? clear
                : water != null ? water : inHazard ? clear : null;
        if (inLava) {
            me.getJumpControl().jump();
            if (to != null) {
                if (level.getFluidState(c).is(FluidTags.LAVA) || level.getFluidState(c.below()).is(FluidTags.LAVA)) {
                    // Swimming out of lava: steer directly toward the dry shore and clear a 1-block bank overhang if colliding.
                    me.getNavigation().stop();
                    me.getMoveControl().setWantedPosition(to.getX() + 0.5, to.getY(), to.getZ() + 0.5, 1.4);
                    if (me.horizontalCollision) {
                        var dir = net.minecraft.core.Direction.getNearest(to.getX() - c.getX(), 0, to.getZ() - c.getZ());
                        BlockPos bankHead = c.relative(dir).above();
                        if (!level.getBlockState(bankHead).getCollisionShape(level, bankHead).isEmpty()
                                && level.getBlockState(bankHead).getDestroySpeed(level, bankHead) >= 0) {
                            body.mineCell(bankHead);
                        }
                    }
                } else {
                    body.travelNav(to, true);
                }
            } else {
                // Wide lava pool beyond scan radius: keep swimming rather than idling in place.
                Direction openDir = me.getDirection();
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if (!level.getFluidState(c.relative(d)).is(FluidTags.LAVA)) { openDir = d; break; }
                }
                BlockPos step = c.relative(openDir, 6);
                me.getNavigation().stop();
                me.getMoveControl().setWantedPosition(step.getX() + 0.5, c.getY() + 1.0, step.getZ() + 0.5, 1.4);
            }
            return Status.RUNNING;
        }
        if (to == null) return Status.SUCCESS; // just burning, nothing to do about it
        body.travelNav(to, true); // survival preempts committed path; hazard-priced ApproachPath exits fire immediately without mining in place
        return Status.RUNNING;
    }

    private LivingEntity fleeLogged;
    private Status flee() {
        if (threat == null) { fleeLogged = null; return Status.SUCCESS; }
        if (fleeLogged != threat) {
            fleeLogged = threat;
            body.event("survival", "flee", "flee-threat", threat.blockPosition(),
                    CompanionEntity.typeId(threat) + " dist=" + Math.round(me.distanceTo(threat))
                    + " health=" + Math.round(me.getHealth()) + "/" + Math.round(me.getMaxHealth()));
        }
        if (MobTactics.avertGaze(traitsOf(threat), false)) {
            int pumpkin = me.inventory.find(s -> EntityBody.idOf(s).equals("minecraft:carved_pumpkin"));
            if (pumpkin >= 0 && me.getItemBySlot(EquipmentSlot.HEAD).isEmpty())
                me.setItemSlot(EquipmentSlot.HEAD, me.inventory.removeItem(pumpkin, 1));
            me.getLookControl().setLookAt(me.getX(), me.getY() - 1, me.getZ()); // eyes down: no eye contact, no fresh aggro
        }
        ServerPlayer owner = me.ownerPlayer();
        Vec3 away = me.position().subtract(threat.position()).normalize().scale(8).add(me.position());
        if (owner != null && owner.level() == me.level() && owner.distanceTo(threat) > me.distanceTo(threat)) away = owner.position();
        body.travelNav(BlockPos.containing(away), true); // flee preempts; committed flee path then continues
        if (SettingsStore.SETTINGS.teleport && me.getHealth() < me.getMaxHealth() * 0.15 && owner != null && owner.onGround() && owner.level() == me.level())
            me.teleportTo(owner.getX(), owner.getY(), owner.getZ());
        return Status.RUNNING;
    }

    /**
     * Fight the way a player would fight this species (see {@link MobTactics}): an enderman in melee
     * under a two-block ceiling and never with a bow, a blaze at snowball/bow range strafing its
     * fireballs, a ghast from the side at bow range; anything else with the best thing carried.
     * Low health breaks the fight off to eat, and the caller resumes it once healed.
     */
    public Status fight(LivingEntity enemy) {
        if (enemy == null || !enemy.isAlive()) return Status.SUCCESS;
        body.noteFought(enemy);
        if (enemy.getHealth() < lastFightHealth) { lastFightHealth = enemy.getHealth(); body.patient(); }
        if (!enemy.isAlive()) lastFightHealth = Float.MAX_VALUE;
        MobTactics.Traits traits = traitsOf(enemy);
        // Armoured phase observed, not tabled: shots landed no damage on a boss-class
        // mob (wither below half health is the vanilla shape), so projectiles are
        // treated as immune for a while and tactics close to melee. Any boss whose
        // health drops to shots again clears it by the same observation.
        if (traits.boss() && !traits.projectileImmune()) {
            // Only a recent shot landing clears armoured phase; a melee hit dropping
            // boss health must not send the companion back to bow range.
            if (enemy.getHealth() < healthAtShots - 0.5f && (me.tickCount >= armouredUntil || me.tickCount - shotAt < 40)) {
                shotsNoDamage = 0; healthAtShots = enemy.getHealth(); armouredUntil = 0;
            }
            if (me.tickCount < armouredUntil)
                traits = new MobTactics.Traits(traits.tall(), traits.flying(), traits.ranged(), traits.fireImmune(),
                        true, traits.deflectableProjectile(), traits.explosive(), traits.gazeAngers(), true, traits.aquatic());
        }
        int ranged = me.inventory.find(s -> s.getItem() instanceof TridentItem || modded(s)
                || (s.getItem() instanceof BowItem || s.getItem() instanceof CrossbowItem) && body.count("minecraft:arrow") > 0);
        Entity fireball = incomingFireball();
        int attackers = attackers();
        double flat = Math.hypot(enemy.getX() - me.getX(), enemy.getZ() - me.getZ());
        var situation = MobTactics.Situation.of(traits)
                .health(me.getHealth() / me.getMaxHealth()).food(hasFood())
                .distance(flat).heightAbove(enemy.getY() - me.getY())
                .meleeWeapon(me.inventory.find(s -> s.getItem() instanceof SwordItem || s.getItem() instanceof AxeItem) >= 0)
                .snowballs(body.count("minecraft:snowball")).blocks(body.scaffoldItem() != null)
                .attackers(attackers)
                .lowCeiling(lowCeiling()).spawner(spawnerNear() != null)
                .dropNearby(false) // drop recovery is huntStep intent, not a species drop table
                .lineOfSight(me.hasLineOfSight(enemy));
        if (ranged >= 0 && (me.inventory.getItem(ranged).getItem() instanceof BowItem
                || me.inventory.getItem(ranged).getItem() instanceof CrossbowItem)) situation.bow(body.count("minecraft:arrow"));
        else if (ranged >= 0) situation.bow(1); // a trident or a modded ranged weapon: shootable, ammo is its own business
        if (fireball != null) situation.projectile(me.distanceToSqr(fireball) <= 25);
        MobTactics.Move move = MobTactics.decide(situation.build());
        switch (move) {
            case STRAFE -> strafe(enemy, fireball);
            case DEFLECT -> deflect(enemy, fireball);
            case RETREAT_HEAL -> retreatHeal(enemy);
            case BREAK_LINE_OF_SIGHT -> { moveAway(enemy, 10, 1.4); eatIfHurt(); }
            case RECOVER_DROP -> body.patient();
            case SHELTER_MELEE -> shelterMelee(enemy);
            case SNOWBALL -> { throwSnowball(enemy); strafeStep(enemy, 11); }
            case SHOOT -> { if (ranged >= 0) shoot(enemy, ranged);
                if (traits.boss() && enemy.getHealth() <= enemy.getMaxHealth() * 0.5f && me.tickCount - shotAt < 2 && ++shotsNoDamage >= 6) { armouredUntil = me.tickCount + 600; shotsNoDamage = 0; body.dbg("boss shots landing no damage: closing to melee"); }
                if (traits.ranged() || traits.boss() || traits.aquatic()) strafeStep(enemy, band(traits, enemy)); }
            case KEEP_RANGE -> { keepRange(enemy, band(traits, enemy)); if (traits.boss()) strafeStep(enemy, band(traits, enemy)); }
            case HOLD -> { me.getNavigation().stop(); lookAt(enemy, traits); body.stillPatient(); }
            case SWING -> body.swingAt(enemy);
            default -> {
                if (traits.shelterMelee() && canopy != null && lowCeiling()
                        && me.blockPosition().distSqr(canopy) <= 2 && flat < 28 && me.tickCount - canopyReadyAt < 300) {
                    me.getNavigation().stop(); lookAt(enemy, traits); body.stillPatient();
                } else {
                    if (traits.shelterMelee() && canopy != null && me.tickCount - canopyReadyAt >= 300) canopy = null;
                    body.meleeHit(enemy);
                }
            }
        }
        // The combat ability: a swing that catches whatever else is crowding in.
        if (me.progress().knows("combat") && me.tickCount % 24 == 0)
            for (Mob m : body.level().getEntitiesOfClass(Mob.class, enemy.getBoundingBox().inflate(1.5), m -> m != enemy && m instanceof Enemy && me.distanceToSqr(m) < 9))
                m.hurt(me.damageSources().playerAttack(body.fakePlayer()), (float) (me.progress().damage() * 0.5));
        return Status.RUNNING;
    }

    private double band(MobTactics.Traits traits, LivingEntity enemy) {
        if (traits.boss()) return 20; // skull/projectile travel time is dodge time
        if (traits.aquatic()) return 10;
        return traits.flying() && traits.ranged() && !traits.fireImmune() ? Math.max(16, Math.min(28, enemy.getY() - me.getY())) : 11;
    }

    private void lookAt(LivingEntity enemy, MobTactics.Traits traits) {
        me.getLookControl().setLookAt(enemy.getX(), enemy.getY() + enemy.getBbHeight() * MobTactics.aimHeight(traits), enemy.getZ());
    }

    private int attackers() {
        ServerPlayer owner = me.ownerPlayer();
        return body.level().getEntitiesOfClass(Mob.class, me.getBoundingBox().inflate(20), m -> m.isAlive() && m instanceof Enemy
                && (m.getTarget() == me || owner != null && m.getTarget() == owner || me.getLastHurtByMob() == m)).size();
    }

    /** An enemy projectile in flight toward us, or null: fireballs, wither skulls,
     *  arrows, tridents — anything projectile-shaped headed at us is sidestepped,
     *  derived from its motion, not its species. Our own shots are excluded by owner. */
    private Entity incomingFireball() {
        Entity best = null; double bd = Double.MAX_VALUE;
        for (Entity e : body.level().getEntitiesOfClass(Entity.class, me.getBoundingBox().inflate(16),
                e -> e instanceof net.minecraft.world.entity.projectile.Projectile pr
                        && pr.getOwner() != me)) {
            Vec3 v = e.getDeltaMovement();
            if (v.lengthSqr() < 0.001) continue;
            Vec3 to = me.position().add(0, me.getBbHeight() / 2, 0).subtract(e.position());
            if (to.lengthSqr() > 256 || v.normalize().dot(to.normalize()) < 0.7) continue; // not headed at us
            if (to.lengthSqr() < bd) { bd = to.lengthSqr(); best = e; }
        }
        return best;
    }

    /** Hit a ghast's fireball back at it, the way a player swings at it. */
    private void deflect(LivingEntity enemy, Entity fireball) {
        lookAt(enemy, traitsOf(enemy));
        if (fireball == null || me.tickCount - deflectAt < 10) { strafe(enemy, fireball); return; }
        deflectAt = me.tickCount;
        me.swing(InteractionHand.MAIN_HAND);
        var fake = body.fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        Vec3 to = enemy.position().subtract(me.position());
        fake.setYRot((float) Math.toDegrees(Math.atan2(-to.x, to.z)));
        fake.setXRot((float) -Math.toDegrees(Math.atan2(to.y, Math.hypot(to.x, to.z))));
        fake.setYHeadRot(fake.getYRot());
        fireball.hurt(me.damageSources().playerAttack(fake), 1);
    }

    /** Sidestep across the shot's line (or the enemy's), flipping sides so the next burst misses too. */
    private void strafe(LivingEntity enemy, Entity fireball) {
        Vec3 from = fireball != null ? fireball.position() : enemy.position();
        Vec3 away = me.position().subtract(from); away = new Vec3(away.x, 0, away.z);
        if (away.lengthSqr() < 0.01) away = new Vec3(1, 0, 0);
        away = away.normalize();
        if (me.tickCount >= strafeUntil) { strafeUntil = me.tickCount + 14; strafeDir = -strafeDir; }
        Vec3 side = new Vec3(-away.z * strafeDir, 0, away.x * strafeDir);
        Vec3 to = me.position().add(side.scale(5)).add(away.scale(1.5));
        moveToward(to, 1.4);
        lookAt(enemy, traitsOf(enemy));
    }

    /** Keep moving sideways at fighting range between shots, so bursts are aimed at where we were. */
    private void strafeStep(LivingEntity enemy, double band) {
        double flat = Math.hypot(enemy.getX() - me.getX(), enemy.getZ() - me.getZ());
        if (flat < band - 4 || flat > band + 6) { keepRange(enemy, band); return; }
        if (me.tickCount % 12 != 0 && !me.getNavigation().isDone()) return;
        strafe(enemy, null);
    }

    private void keepRange(LivingEntity enemy, double band) {
        if (!me.hasLineOfSight(enemy)) {
            if (me.horizontalCollision) strafe(enemy, null);
            else moveToward(new Vec3(enemy.getX(), me.getY(), enemy.getZ()), 1.3);
            lookAt(enemy, traitsOf(enemy));
            return;
        }
        Vec3 away = me.position().subtract(enemy.position()); away = new Vec3(away.x, 0, away.z);
        if (away.lengthSqr() < 0.01) away = new Vec3(1, 0, 0);
        Vec3 to = new Vec3(enemy.getX(), me.getY(), enemy.getZ()).add(away.normalize().scale(band));
        if (me.horizontalCollision) strafe(enemy, null);
        else moveToward(to, 1.3);
        lookAt(enemy, traitsOf(enemy));
    }

    private void moveAway(LivingEntity enemy, double blocks, double speed) {
        Vec3 away = me.position().subtract(enemy.position()); away = new Vec3(away.x, 0, away.z);
        if (away.lengthSqr() < 0.01) away = new Vec3(1, 0, 0);
        away = away.normalize();
        Vec3 side = new Vec3(-away.z * strafeDir, 0, away.x * strafeDir);
        moveToward(me.position().add(away.scale(blocks)).add(side.scale(blocks / 2)), speed);
    }

    private void moveToward(Vec3 to, double speed) {
        if (me.getNavigation().isDone() || me.tickCount % 10 == 0) {
            if (!me.getNavigation().moveTo(to.x, to.y, to.z, speed) && safeGroundStep(to))
                me.getMoveControl().setWantedPosition(to.x, to.y, to.z, speed);
        }
    }

    /** True if stepping toward {@code to} has solid non-lava ground within a safe 3-block drop. */
    private boolean safeGroundStep(Vec3 to) {
        var level = body.level();
        BlockPos here = me.blockPosition();
        double dx = to.x - me.getX(), dz = to.z - me.getZ();
        double len = Math.hypot(dx, dz);
        if (len < 0.1) return true;
        BlockPos ahead = BlockPos.containing(me.getX() + dx / len, here.getY(), me.getZ() + dz / len);
        for (int dy = 1; dy <= 3; dy++) {
            BlockPos below = ahead.below(dy);
            if (!level.getFluidState(below).isEmpty()) return false;
            if (!level.getBlockState(below).getCollisionShape(level, below).isEmpty()) return true;
        }
        return false;
    }

    /** Break off, get clear of it, eat; the hunt loop only sends us back in once healed. */
    private void retreatHeal(LivingEntity enemy) {
        double d = me.distanceTo(enemy);
        if (d < 9) moveAway(enemy, 12, 1.4);
        else me.getNavigation().stop();
        if (d > 6 || me.getHealth() < me.getMaxHealth() * 0.3) eatIfHurt();
        body.patient();
    }

    /** Solid cover exactly two blocks up: we fit under it, an enderman (2.9 tall) does not. */
    private boolean lowCeiling() {
        BlockPos feet = me.blockPosition();
        var level = body.level();
        return !level.getBlockState(feet.above(2)).getCollisionShape(level, feet.above(2)).isEmpty()
                && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty();
    }

    /**
     * The enderman fight: a 3x3 canopy two blocks up (built a block at a time, centre first), then
     * swing at its legs from underneath. If it teleports off, {@code MELEE} re-acquires it and the
     * next close encounter builds a fresh canopy there.
     */
    private void shelterMelee(LivingEntity enemy) {
        BlockPos feet = me.blockPosition();
        if (canopy != null && canopy.distSqr(feet) > 4 && canopy.distSqr(enemy.blockPosition()) < 20 * 20) {
            // Back under the canopy we already built rather than building another where we stand —
            // but only while getting there is actually working.
            if (canopyReturnSince == 0) canopyReturnSince = me.tickCount;
            if (me.tickCount - canopyReturnSince < 100) {
                moveToward(new Vec3(canopy.getX() + 0.5, canopy.getY(), canopy.getZ() + 0.5), 1.3);
                lookAt(enemy, traitsOf(enemy));
                if (me.distanceToSqr(enemy) <= 10.5) body.swingAt(enemy);
                body.stillPatient();
                return;
            }
            canopy = null;
        }
        canopyReturnSince = 0;
        if (canopy == null || canopy.distSqr(feet) > 4) { canopy = feet; canopyAt = 0; canopyReadyAt = me.tickCount; }
        me.getNavigation().stop();
        body.stillPatient();
        lookAt(enemy, traitsOf(enemy));
        // Build the canopy over where we stand, one block every few ticks.
        if (me.tickCount - canopyAt >= 4) {
            canopyAt = me.tickCount;
            int[][] ring = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
            for (int[] o : ring) {
                BlockPos p = canopy.offset(o[0], 2, o[1]);
                if (body.level().getBlockState(p).canBeReplaced() && body.placeBlock(p)) break;
            }
        }
        if (me.distanceToSqr(enemy) <= 10.5) body.swingAt(enemy);
        else {
            // Step to the canopy's edge nearest it, staying underneath.
            Vec3 to = enemy.position().subtract(me.position());
            double len = Math.hypot(to.x, to.z);
            if (len > 0.1) me.getMoveControl().setWantedPosition(
                    canopy.getX() + 0.5 + to.x / len, me.getY(), canopy.getZ() + 0.5 + to.z / len, 0.8);
            body.stillPatient();
        }
    }

    /** A spawner near the fight (the anchor a blaze farm returns to), or null. */
    public BlockPos spawnerNear() {
        if (me.tickCount - spawnerCheckedAt < 20) return spawnerAt;
        spawnerCheckedAt = me.tickCount;
        spawnerAt = null;
        BlockPos c = me.blockPosition();
        var level = body.level();
        double bd = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-16, -6, -16), c.offset(16, 8, 16))) {
            if (!level.getBlockState(p).is(Blocks.SPAWNER)) continue;
            double d = p.distSqr(c);
            if (d < bd) { bd = d; spawnerAt = p.immutable(); }
        }
        return spawnerAt;
    }

    /** Snowballs hurt a blaze (and only a blaze) — no fire, no arrows spent. */
    private void throwSnowball(LivingEntity enemy) {
        lookAt(enemy, traitsOf(enemy));
        body.patient();
        if (me.tickCount - shotAt < 12) return;
        int slot = me.inventory.find(s -> EntityBody.idOf(s).equals("minecraft:snowball"));
        if (slot < 0) return;
        shotAt = me.tickCount;
        me.inventory.removeItem(slot, 1);
        body.cleanEmpty();
        Snowball ball = new Snowball(body.level(), body.fakePlayer());
        ball.setPos(me.getX(), me.getEyeY() - 0.1, me.getZ());
        Vec3 lead = lead(enemy, 1.5);
        double dx = lead.x - me.getX(), dz = lead.z - me.getZ();
        double dy = lead.y - ball.getY() + Math.sqrt(dx * dx + dz * dz) * 0.12;
        ball.shoot(dx, dy, dz, 1.5f, 1);
        body.level().addFreshEntity(ball);
        me.swing(InteractionHand.MAIN_HAND);
        me.playSound(SoundEvents.SNOWBALL_THROW, 1f, 1f);
    }

    /** Where a moving target will be when the shot arrives. */
    private Vec3 lead(LivingEntity enemy, double shotSpeed) {
        double dist = me.distanceTo(enemy);
        double ticks = Math.min(30, dist / Math.max(0.5, shotSpeed));
        Vec3 v = enemy.getDeltaMovement();
        return enemy.position().add(v.x * ticks, enemy.getBbHeight() * MobTactics.aimHeight(Survivor.traitsOf(enemy)) + v.y * ticks * 0.5, v.z * ticks);
    }

    private void shoot(LivingEntity enemy, int slot) {
        if (!traitsOf(enemy).ranged()) me.getNavigation().stop();
        body.patient();
        lookAt(enemy, traitsOf(enemy));
        ItemStack weapon = me.inventory.getItem(slot);
        me.setItemSlot(EquipmentSlot.MAINHAND, weapon);
        if (me.tickCount - shotAt < (weapon.getItem() instanceof CrossbowItem ? 35 : 25)) return;
        shotAt = me.tickCount;
        if (EntityBody.idOf(weapon).matches("touhou_little_maid:.*gohei")) { danmaku(enemy, weapon); return; }
        if (modded(weapon)) { useAsPlayer(enemy, weapon); return; }
        var level = body.level();
        AbstractArrow arrow = newArrow();
        float speed = weapon.getItem() instanceof BowItem || weapon.getItem() instanceof CrossbowItem ? 3.0f : 1.6f;
        float spread = speed > 2f ? 1f : 2f;
        if (weapon.getItem() instanceof BowItem || weapon.getItem() instanceof CrossbowItem) {
            Vec3 start = new Vec3(me.getX(), me.getEyeY() - 0.1, me.getZ());
            Vec3 target = enemy.position().add(0, enemy.getBbHeight() * MobTactics.aimHeight(traitsOf(enemy)), 0);
            Vec3 dir = aim(start, target, enemy.getDeltaMovement(), speed, false);
            arrow.shoot(dir.x, dir.y, dir.z, speed, spread);
        } else {
            Vec3 aim = lead(enemy, speed);
            double dx = aim.x - me.getX(), rawDy = aim.y - arrow.getY(), dz = aim.z - me.getZ();
            double t = Math.sqrt(dx * dx + rawDy * rawDy + dz * dz) / speed;
            double dy1 = rawDy + 0.025 * t * t;
            double t2 = Math.sqrt(dx * dx + dy1 * dy1 + dz * dz) / speed;
            double dy = rawDy + 0.025 * t2 * t2;
            arrow.shoot(dx, dy, dz, speed, spread);
        }
        arrow.setBaseDamage(2 + me.progress().level(Progress.Stat.DAMAGE) * 0.2);
        level.addFreshEntity(arrow);
        me.playSound(SoundEvents.ARROW_SHOOT, 1f, 1f);
        // A trident would have to be fetched again, so it is thrown as a projectile that stays in the hand and wears.
        if (!(weapon.getItem() instanceof TridentItem)) me.inventory.removeItemType(Items.ARROW, 1);
        weapon.setDamageValue(weapon.getDamageValue() + 1);
        if (weapon.getDamageValue() >= weapon.getMaxDamage()) weapon.shrink(1);
        body.cleanEmpty();
    }

    /** Another mod's ranged weapon (bows, wands that fire bullet patterns): only the item knows what it shoots. */
    private boolean modded(ItemStack s) {
        return s.getItem() instanceof ProjectileWeaponItem && !EntityBody.idOf(s).startsWith("minecraft:")
                && (!(s.getItem() instanceof BowItem || s.getItem() instanceof CrossbowItem) || body.count("minecraft:arrow") > 0);
    }

    /** A gohei does nothing in a player's hand: Little Maid fires its bullets for whoever wields it, so ask it to. */
    private void danmaku(LivingEntity enemy, ItemStack gohei) {
        try {
            String at = "com.github.tartaricacid.touhoulittlemaid.entity.projectile.";
            Class<?> shot = Class.forName(at + "DanmakuShoot"), type = Class.forName(at + "DanmakuType");
            Object s = shot.getMethod("create").invoke(null);
            shot.getMethod("setWorld", net.minecraft.world.level.Level.class).invoke(s, body.level());
            shot.getMethod("setThrower", LivingEntity.class).invoke(s, me);
            shot.getMethod("setTarget", LivingEntity.class).invoke(s, enemy);
            shot.getMethod("setRandomColor").invoke(s);
            shot.getMethod("setType", type).invoke(s, type.getEnumConstants()[0]);
            shot.getMethod("setDamage", float.class).invoke(s, (float) (3 + me.progress().level(Progress.Stat.DAMAGE) * 0.2));
            shot.getMethod("setGravity", float.class).invoke(s, 0f);
            shot.getMethod("setVelocity", float.class).invoke(s, 0.8f);
            shot.getMethod("setInaccuracy", float.class).invoke(s, 1f);
            shot.getMethod("aimedShot").invoke(s);
        } catch (ReflectiveOperationException e) {
            KnowledgeLoader.LOG.warn("Couldn't fire danmaku: {}", e.toString());
            return;
        }
        me.swing(InteractionHand.MAIN_HAND);
        gohei.setDamageValue(gohei.getDamageValue() + 1);
        if (gohei.getMaxDamage() > 0 && gohei.getDamageValue() >= gohei.getMaxDamage()) gohei.shrink(1);
        body.cleanEmpty();
    }

    /** Aim, draw and let go as a player would, with the companion's own weapon and ammunition. */
    private void useAsPlayer(LivingEntity enemy, ItemStack weapon) {
        var fake = body.fakePlayer();
        var level = body.level();
        Vec3 to = enemy.getEyePosition().subtract(me.getEyePosition());
        double flat = Math.sqrt(to.x * to.x + to.z * to.z);
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.setYRot((float) Math.toDegrees(Math.atan2(-to.x, to.z)));
        fake.setXRot((float) -Math.toDegrees(Math.atan2(to.y, flat)) - (float) (flat * 0.2)); // a little high for the drop
        fake.setYHeadRot(fake.getYRot());
        // Lend it whatever the weapon fires, and take back what's left.
        var ammo = ((ProjectileWeaponItem) weapon.getItem()).getAllSupportedProjectiles();
        int lent = me.inventory.find(ammo);
        fake.getInventory().clearContent();
        fake.setItemInHand(InteractionHand.MAIN_HAND, weapon);
        if (lent >= 0) { fake.getInventory().setItem(1, me.inventory.getItem(lent)); }
        try {
            weapon.use(level, fake, InteractionHand.MAIN_HAND);
            weapon.releaseUsing(level, fake, Compat.useDuration(weapon, fake) - 25); // drawn for over a second
            fake.stopUsingItem();
            if (weapon.getItem() instanceof CrossbowItem) weapon.use(level, fake, InteractionHand.MAIN_HAND);
        } finally {
            fake.getInventory().clearContent();
        }
        me.swing(InteractionHand.MAIN_HAND);
        body.cleanEmpty();
    }

    /** A bow or crossbow and something to shoot with it. */
    boolean hasBow() {
        return body.count("minecraft:arrow") > 0
                && me.inventory.find(s -> s.getItem() instanceof BowItem || s.getItem() instanceof CrossbowItem) >= 0;
    }

    /**
     * One full-draw shot at a point moving with {@code velocity} (per tick), arced for arrow drop and led for
     * the flight time. {@code asPlayer} lends the arrow to the fake player: the ender dragon only takes
     * player (or explosion) damage, so an arrow owned by a mob would bounce off it harmlessly.
     * True if a shot was loosed this tick.
     */
    boolean shootAt(Vec3 target, Vec3 velocity, boolean asPlayer) {
        return shootAt(target, velocity, asPlayer, false);
    }

    boolean shootAt(Vec3 target, Vec3 velocity, boolean asPlayer, boolean flatOnly) {
        int slot = me.inventory.find(s -> s.getItem() instanceof BowItem || s.getItem() instanceof CrossbowItem);
        if (slot < 0 || body.count("minecraft:arrow") == 0) return false;
        ItemStack weapon = me.inventory.getItem(slot);
        me.getNavigation().stop();
        body.patient();
        me.getLookControl().setLookAt(target.x, target.y, target.z);
        me.setItemSlot(EquipmentSlot.MAINHAND, weapon);
        if (me.tickCount - shotAt < (weapon.getItem() instanceof CrossbowItem ? 35 : 25)) return false;
        shotAt = me.tickCount;
        Vec3 start = new Vec3(me.getX(), me.getEyeY() - 0.1, me.getZ());
        Vec3 dir = aim(start, target, velocity, 3.0, flatOnly);
        body.dbg("dragon: aim pitch=" + (int) Math.toDegrees(Math.asin(dir.y)) + " range=" + (int) start.distanceTo(target));
        AbstractArrow arrow = newArrow();
        if (asPlayer) arrow.setOwner(body.fakePlayer());
        arrow.shoot(dir.x, dir.y, dir.z, 3.0f, 0.1f);
        arrow.setBaseDamage(2 + me.progress().level(Progress.Stat.DAMAGE) * 0.2);
        arrow.setCritArrow(true); // a full draw, as a player's would be
        body.level().addFreshEntity(arrow);
        me.playSound(SoundEvents.ARROW_SHOOT, 1f, 1f);
        me.inventory.removeItemType(Items.ARROW, 1);
        weapon.setDamageValue(weapon.getDamageValue() + 1);
        if (weapon.getDamageValue() >= weapon.getMaxDamage()) weapon.shrink(1);
        body.cleanEmpty();
        return true;
    }

    /**
     * Simulate the chosen arc with block collision. Returns the blocking cell, or null if the arc
     * reaches the target neighbourhood clear. The aim solver alone is obstacle-blind: a lob that
     * mathematically passes through a crystal can still bury itself in its pillar.
     */
    String shotArcBlocked(Vec3 target, boolean flatOnly) {
        return shotArcBlockedFrom(new Vec3(me.getX(), me.getEyeY() - 0.1, me.getZ()), target, flatOnly);
    }

    /** Arc simulation from a candidate eye position, so callers can test angles before travelling to them. */
    String shotArcBlockedFrom(Vec3 start, Vec3 target, boolean flatOnly) {
        Vec3 dir = aim(start, target, Vec3.ZERO, 3.0, flatOnly);
        Vec3 v = dir.scale(3.0);
        Vec3 pos = start;
        for (int t = 0; t < 160; t++) {
            Vec3 next = pos.add(v);
            if (next.distanceToSqr(target) < 2.25) return null;
            var hit = body.level().clip(new net.minecraft.world.level.ClipContext(pos, next,
                    net.minecraft.world.level.ClipContext.Block.COLLIDER,
                    net.minecraft.world.level.ClipContext.Fluid.NONE, me));
            if (hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK)
                return hit.getBlockPos().toShortString();
            pos = next;
            v = v.scale(0.99).add(0, -0.05, 0);
            if (v.y < 0 && pos.y < Math.min(start.y, target.y) - 24) break;
        }
        return null;
    }

    /** Launch direction for an arrow of the given speed to pass through a moving point, drop and drag included. */
    private static Vec3 aim(Vec3 start, Vec3 target, Vec3 velocity, double speed, boolean flatOnly) {
        Vec3 flat = new Vec3(target.x - start.x, 0, target.z - start.z);
        double range = Math.max(1.0, flat.length());
        Vec3 ahead = flat.normalize();
        double flight = range / (speed * 0.85);
        double pitch = 0;
        for (int round = 0; round < 3; round++) {
            Vec3 point = target.add(velocity.scale(flight));
            // Two families of solution: a flat shot and a lob. Refining only around the coarse best
            // traps the search in whichever family sampled better first; a tall crystal's flat shot
            // buries itself in the pillar below the cap while the lob drops onto it.
            java.util.List<double[]> coarse = new java.util.ArrayList<>();
            for (double p = -90; p <= 90; p += 2) coarse.add(new double[]{p, missAt(start, point, ahead, speed, p)[0]});
            coarse.sort(java.util.Comparator.comparingDouble(a -> a[1]));
            java.util.List<Double> centres = new java.util.ArrayList<>();
            for (double[] c : coarse) {
                if (flatOnly && c[0] > 45) continue; // through a mined cage opening, never over the roof
                if (centres.stream().allMatch(x -> Math.abs(x - c[0]) > 15)) centres.add(c[0]);
                if (centres.size() == 2) break;
            }
            double bestMiss = Double.MAX_VALUE, bestPitch = 0, bestFlight = flight;
            for (double centre0 : centres) {
                double centre = centre0, localMiss = Double.MAX_VALUE, localPitch = centre0, localFlight = flight;
                for (double step = 0.5, span = 4; step >= 0.05; step /= 4, span = step * 8) {
                    for (double p = centre - span; p <= centre + span; p += step) {
                        double[] r = missAt(start, point, ahead, speed, p);
                        if (r[0] < localMiss) { localMiss = r[0]; localPitch = p; localFlight = Math.max(1, r[1]); }
                    }
                    centre = localPitch;
                }
                // Prefer the flatter shot unless the lob is clearly more accurate: a lob onto a caged
                // crystal hits the cage roof, while the flat shot goes through the mined opening.
                if (bestMiss == Double.MAX_VALUE || localMiss < bestMiss * (localPitch > bestPitch ? 0.49 : 1.0)) {
                    bestMiss = localMiss; bestPitch = localPitch; bestFlight = localFlight;
                }
            }
            pitch = bestPitch;
            flight = bestFlight;
        }
        double rad = Math.toRadians(pitch);
        return ahead.scale(Math.cos(rad)).add(0, Math.sin(rad), 0);
    }

    /** Squared miss distance and flight ticks of a simulated arrow at this pitch. */
    private static double[] missAt(Vec3 start, Vec3 point, Vec3 ahead, double speed, double pitchDeg) {
        double rad = Math.toRadians(pitchDeg);
        Vec3 v = ahead.scale(Math.cos(rad) * speed).add(0, Math.sin(rad) * speed, 0);
        Vec3 pos = start;
        double miss = Double.MAX_VALUE;
        int closestAt = 0;
        double range = Math.hypot(point.x - start.x, point.z - start.z);
        for (int t = 0; t < 160; t++) {
            pos = pos.add(v);
            double d = pos.distanceToSqr(point);
            if (d < miss) { miss = d; closestAt = t; }
            // Stop once it is falling well below both ends of the shot. (Not merely below the
            // target: a crystal 40 blocks up starts 40 above the bow, and that cut every
            // simulated flight off on its first tick.)
            if (v.y < 0 && pos.y < Math.min(start.y, point.y) - 24
                    || pos.distanceToSqr(start) > (range + 48) * (range + 48)) break;
            v = v.scale(0.99).add(0, -0.05, 0);
        }
        return new double[]{miss, closestAt};
    }

    private AbstractArrow newArrow() {
        Arrow a = net.minecraft.world.entity.EntityType.ARROW.create(body.level());
        a.setOwner(body.fakePlayer());
        a.setPos(me.getX(), me.getEyeY() - 0.1, me.getZ());
        a.pickup = AbstractArrow.Pickup.DISALLOWED;
        return a;
    }

    /**
     * Equip primitive: loadout choice is the core component over derived pieces
     * (defense, toughness, enchant protection, shield block), not raw defense
     * in this caller. Worn pieces compete too, so a better carried piece swaps in.
     */
    private void wearArmour() {
        List<dev.playertwo.core.survival.EquipAdequacy.Piece> pieces = new ArrayList<>();
        Map<String, ItemStack> stackBySlotItem = new HashMap<>();
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack stack = me.inventory.getItem(i);
            if (!stack.isEmpty() && PrefsStore.PREFS.allowed(EntityBody.idOf(stack)))
                addPiece(pieces, stackBySlotItem, stack);
        }
        for (EquipmentSlot slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND)) {
            ItemStack worn = me.getItemBySlot(slot);
            if (!worn.isEmpty()) addPiece(pieces, stackBySlotItem, worn);
        }
        var loadout = dev.playertwo.core.survival.EquipAdequacy.chooseLoadout(pieces);
        for (var e : loadout.entrySet()) {
            EquipmentSlot slot = switch (e.getKey()) {
                case "helmet" -> EquipmentSlot.HEAD;
                case "chestplate" -> EquipmentSlot.CHEST;
                case "leggings" -> EquipmentSlot.LEGS;
                case "boots" -> EquipmentSlot.FEET;
                case "offhand" -> EquipmentSlot.OFFHAND;
                default -> null;
            };
            if (slot == null) continue;
            ItemStack chosen = stackBySlotItem.get(e.getKey() + "|" + e.getValue().item() + "|" + e.getValue().durabilityLeft());
            ItemStack worn = me.getItemBySlot(slot);
            if (chosen == null || chosen == worn) continue;
            // Swap: chosen may sit in the pack or (already) in the slot.
            for (int i = 0; i < me.inventory.getContainerSize(); i++) {
                if (me.inventory.getItem(i) == chosen) {
                    me.setItemSlot(slot, chosen.copy());
                    me.inventory.setItem(i, worn.copy());
                    body.decision("equip", e.getValue().item(),
                            "wearing " + e.getValue().item() + " in " + e.getKey()
                                    + " (protection-derived loadout)");
                    break;
                }
            }
        }
    }

    private void addPiece(List<dev.playertwo.core.survival.EquipAdequacy.Piece> pieces,
                          Map<String, ItemStack> stackBySlotItem, ItemStack stack) {
        String slot;
        double armour = 0, toughness = 0;
        boolean blocks = stack.getUseAnimation() == net.minecraft.world.item.UseAnim.BLOCK;
        if (stack.getItem() instanceof ArmorItem armourItem) {
            slot = switch (armourItem.getEquipmentSlot()) {
                case HEAD -> "helmet"; case CHEST -> "chestplate";
                case LEGS -> "leggings"; case FEET -> "boots"; default -> null;
            };
            if (slot == null) return;
            armour = armourItem.getDefense();
            toughness = armourItem.getToughness();
        } else if (blocks) {
            slot = "offhand";
        } else return;
        double enchantProtection = Compat.enchantments(stack).entrySet().stream()
                .filter(en -> en.getKey().contains("protection"))
                .mapToInt(Map.Entry::getValue).sum();
        String item = EntityBody.idOf(stack);
        double durabilityLeft = stack.isDamageableItem()
                ? 1.0 - (double) stack.getDamageValue() / Math.max(1, stack.getMaxDamage()) : 1.0;
        pieces.add(new dev.playertwo.core.survival.EquipAdequacy.Piece(item, slot, 0,
                armour, toughness, enchantProtection, blocks, durabilityLeft));
        stackBySlotItem.putIfAbsent(slot + "|" + item + "|" + durabilityLeft, stack);
    }

    private BlockPos nearbyFire() {
        BlockPos c = me.blockPosition();
        var level = body.level();
        BlockPos best = null; double bd = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-5, -2, -5), c.offset(5, 3, 5))) {
            var state = level.getBlockState(p);
            // Fire on netherrack, soul sand or magma was lit on purpose or has always burned.
            if (!(state.getBlock() instanceof BaseFireBlock) || level.getBlockState(p.below()).is(level.dimensionType().infiniburn())) continue;
            double d = p.distSqr(c);
            if (d < bd) { bd = d; best = p.immutable(); }
        }
        return best;
    }

    private Status extinguish() {
        if (fire == null || !(body.level().getBlockState(fire).getBlock() instanceof BaseFireBlock)) { fire = null; feltAt = -100; return Status.SUCCESS; }
        if (!body.walkTo(fire)) return Status.RUNNING;
        if (body.mayChange(fire)) {
            body.level().removeBlock(fire, false);
            me.swing(InteractionHand.MAIN_HAND);
            me.playSound(SoundEvents.FIRE_EXTINGUISH, 1f, 1f);
        }
        fire = null; feltAt = -100;
        return Status.RUNNING;
    }

    boolean placeTorch(BlockPos p) {
        // Place primitive owns support/state; caller states intent only.
        if (body.count("minecraft:torch") == 0) return false;
        BlockPos target = p;
        var level = body.level();
        if (body.placer.isBuildReservedCell(target) || !level.getBlockState(target).isAir()) {
            target = null;
            double best = Double.MAX_VALUE;
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int dy = -1; dy <= 1; dy++) {
                BlockPos cand = p.offset(dx, dy, dz);
                if (body.placer.isBuildReservedCell(cand) || !level.getBlockState(cand).isAir()) continue;
                if (level.getBlockState(cand.below()).getCollisionShape(level, cand.below()).isEmpty()
                        || !level.getFluidState(cand.below()).isEmpty()) continue;
                double d = cand.distSqr(p);
                if (d < best) { best = d; target = cand.immutable(); }
            }
            if (target == null) return false;
        }
        if (!body.placeCell(target, "minecraft:torch", null)) return false;
        feltAt = -100;
        return true;
    }
}
