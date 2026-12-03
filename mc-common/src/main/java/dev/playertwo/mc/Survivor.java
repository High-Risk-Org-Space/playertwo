package dev.playertwo.mc;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.progress.Progress;
import dev.playertwo.core.survival.Instinct;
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
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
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
final class Survivor {
    private static final Set<String> BAD_FOOD = Set.of("minecraft:rotten_flesh", "minecraft:spider_eye", "minecraft:pufferfish", "minecraft:poisonous_potato",
            "minecraft:chorus_fruit", "minecraft:suspicious_stew", "minecraft:golden_apple", "minecraft:enchanted_golden_apple", "minecraft:chicken");

    private final CompanionEntity me;
    private final EntityBody body;
    private Vitals felt = Vitals.CALM;
    private int feltAt = -100, ateAt = -100, shotAt = -100, armourAt = -100;
    private LivingEntity threat;
    private BlockPos fire;

    Survivor(CompanionEntity me, EntityBody body) { this.me = me; this.body = body; }

    Vitals feel() {
        if (!SettingsStore.SETTINGS.survival) return Vitals.CALM;
        if (me.tickCount - armourAt >= 40) { armourAt = me.tickCount; wearArmour(); }
        if (me.tickCount - feltAt < 5) return felt;
        feltAt = me.tickCount;
        var level = body.level();
        ServerPlayer owner = me.ownerPlayer();
        if (owner != null && owner.level() != level) owner = null;
        ServerPlayer o = owner;
        List<Mob> hostile = level.getEntitiesOfClass(Mob.class, me.getBoundingBox().inflate(12), m -> m.isAlive() && m instanceof Enemy
                && (m.getTarget() == me || o != null && (m.getTarget() == o || o.getLastHurtByMob() == m) || me.getLastHurtByMob() == m));
        threat = hostile.stream().min(Comparator.comparingDouble(me::distanceToSqr)).orElse(null);
        if (me.tickCount % 20 < 5) fire = nearbyFire();
        BlockPos at = me.blockPosition();
        boolean dark = level.getBrightness(LightLayer.BLOCK, at) == 0 && level.getMaxLocalRawBrightness(at) < 8;
        int ownerFood = o != null && !o.isCreative() && !o.isSpectator() && me.distanceToSqr(o) < 100 ? o.getFoodData().getFoodLevel() : 20;
        return felt = new Vitals(me.getHealth() / me.getMaxHealth(), me.isOnFire() && !me.fireImmune() || me.isInLava(),
                threat == null ? -1 : me.distanceTo(threat), hostile.size(), food() >= 0 && me.tickCount - ateAt >= 40, weapon() >= 0,
                ownerFood, fire != null, dark, body.count("minecraft:torch") > 0);
    }

    Status react(Instinct.Reflex r) {
        switch (r) {
            case ESCAPE_FIRE: return escapeFire();
            case FLEE: return flee();
            case FIGHT: return fight(threat);
            case EAT: return eat();
            case FEED_OWNER: return feedOwner();
            case EXTINGUISH: return extinguish();
            case TORCH: placeTorch(me.blockPosition()); return Status.SUCCESS;
            default: return Status.SUCCESS;
        }
    }

    private int food() {
        int best = -1, most = 0;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || BAD_FOOD.contains(EntityBody.idOf(s)) || !PrefsStore.PREFS.allowed(EntityBody.idOf(s))) continue;
            int n = Compat.nutrition(s);
            if (n > most) { most = n; best = i; }
        }
        return best;
    }

    private int weapon() {
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            var item = me.inventory.getItem(i).getItem();
            if (item instanceof SwordItem || item instanceof AxeItem || item instanceof TridentItem
                    || modded(me.inventory.getItem(i)) || (item instanceof BowItem || item instanceof CrossbowItem) && body.count("minecraft:arrow") > 0) return i;
        }
        return -1;
    }

    private Status eat() {
        int slot = food();
        if (slot < 0 || me.tickCount - ateAt < 40) return Status.SUCCESS;
        ateAt = me.tickCount; feltAt = -100;
        ItemStack s = me.inventory.getItem(slot);
        me.heal(Compat.nutrition(s));
        me.playSound(SoundEvents.GENERIC_EAT, 1f, 1f);
        boolean bowl = EntityBody.idOf(s).matches(".*(stew|soup)");
        s.shrink(1);
        if (bowl) me.inventory.addItem(new ItemStack(Items.BOWL));
        body.cleanEmpty();
        return Status.SUCCESS;
    }

    private Status feedOwner() {
        ServerPlayer owner = me.ownerPlayer();
        int slot = food();
        if (owner == null || slot < 0) return Status.SUCCESS;
        if (me.distanceToSqr(owner) > 9) { me.getNavigation().moveTo(owner, 1.1); return Status.RUNNING; }
        ItemStack s = me.inventory.getItem(slot);
        owner.getFoodData().eat(Compat.nutrition(s), Compat.saturation(s));
        owner.level().playSound(null, owner.blockPosition(), SoundEvents.GENERIC_EAT, SoundSource.PLAYERS, 1f, 1f);
        s.shrink(1);
        body.cleanEmpty();
        feltAt = -100; ateAt = me.tickCount;
        me.progress().befriend(5);
        return Status.SUCCESS;
    }

    private Status escapeFire() {
        var level = body.level();
        if (me.isInWater()) { me.clearFire(); return Status.SUCCESS; }
        BlockPos c = me.blockPosition(), water = null, clear = null;
        double bw = Double.MAX_VALUE, bc = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-8, -3, -8), c.offset(8, 3, 8))) {
            double d = p.distSqr(c);
            if (d < bw && level.getFluidState(p).is(FluidTags.WATER)) { bw = d; water = p.immutable(); }
            else if (d > 4 && d < bc && level.getBlockState(p).isAir() && level.getBlockState(p.below()).isSolid() && !level.getBlockState(p.below()).is(Blocks.MAGMA_BLOCK)) { bc = d; clear = p.immutable(); }
        }
        BlockPos to = water != null ? water : me.isInLava() || level.getBlockState(c).getBlock() instanceof BaseFireBlock ? clear : null;
        if (to == null) return Status.SUCCESS; // just burning, nothing to do about it
        if (!me.getNavigation().moveTo(to.getX() + 0.5, to.getY(), to.getZ() + 0.5, 1.4) || me.isInLava())
            me.getMoveControl().setWantedPosition(to.getX() + 0.5, to.getY(), to.getZ() + 0.5, 1.4);
        if (me.isInLava()) me.getJumpControl().jump();
        return Status.RUNNING;
    }

    private Status flee() {
        if (threat == null) return Status.SUCCESS;
        ServerPlayer owner = me.ownerPlayer();
        Vec3 away = me.position().subtract(threat.position()).normalize().scale(8).add(me.position());
        if (owner != null && owner.level() == me.level() && owner.distanceTo(threat) > me.distanceTo(threat)) away = owner.position();
        if (me.getNavigation().isDone()) me.getNavigation().moveTo(away.x, away.y, away.z, 1.4);
        if (SettingsStore.SETTINGS.teleport && me.getHealth() < me.getMaxHealth() * 0.15 && owner != null && owner.onGround() && owner.level() == me.level())
            me.teleportTo(owner.getX(), owner.getY(), owner.getZ());
        return Status.RUNNING;
    }

    /** Fight with the best thing carried: shoot from a distance if there's something to shoot with, else close in. */
    Status fight(LivingEntity enemy) {
        if (enemy == null || !enemy.isAlive()) return Status.SUCCESS;
        int ranged = -1;
        for (int i = 0; i < me.inventory.getContainerSize() && ranged < 0; i++) {
            var item = me.inventory.getItem(i).getItem();
            if (item instanceof TridentItem || modded(me.inventory.getItem(i))
                    || (item instanceof BowItem || item instanceof CrossbowItem) && body.count("minecraft:arrow") > 0) ranged = i;
        }
        double d = me.distanceToSqr(enemy);
        if (ranged >= 0 && d > 25 && d < 256 && me.hasLineOfSight(enemy)) { shoot(enemy, ranged); return Status.RUNNING; }
        body.fight(enemy);
        // The combat ability: a swing that catches whatever else is crowding in.
        if (me.progress().knows("combat") && me.tickCount % 24 == 0)
            for (Mob m : body.level().getEntitiesOfClass(Mob.class, enemy.getBoundingBox().inflate(1.5), m -> m != enemy && m instanceof Enemy && me.distanceToSqr(m) < 9))
                m.hurt(me.damageSources().mobAttack(me), (float) (me.progress().damage() * 0.5));
        return Status.RUNNING;
    }

    private void shoot(LivingEntity enemy, int slot) {
        me.getNavigation().stop();
        body.patient();
        me.getLookControl().setLookAt(enemy);
        ItemStack weapon = me.inventory.getItem(slot);
        me.setItemSlot(EquipmentSlot.MAINHAND, weapon);
        if (me.tickCount - shotAt < (weapon.getItem() instanceof CrossbowItem ? 35 : 25)) return;
        shotAt = me.tickCount;
        if (EntityBody.idOf(weapon).matches("touhou_little_maid:.*gohei")) { danmaku(enemy, weapon); return; }
        if (modded(weapon)) { useAsPlayer(enemy, weapon); return; }
        var level = body.level();
        AbstractArrow arrow = newArrow();
        double dx = enemy.getX() - me.getX(), dz = enemy.getZ() - me.getZ();
        double dy = enemy.getY(0.33) - arrow.getY() + Math.sqrt(dx * dx + dz * dz) * 0.2;
        arrow.shoot(dx, dy, dz, 1.6f, 2);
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
        int lent = -1;
        for (int i = 0; i < me.inventory.getContainerSize() && lent < 0; i++)
            if (!me.inventory.getItem(i).isEmpty() && ammo.test(me.inventory.getItem(i))) lent = i;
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

    private AbstractArrow newArrow() {
        Arrow a = net.minecraft.world.entity.EntityType.ARROW.create(body.level());
        a.setOwner(me);
        a.setPos(me.getX(), me.getEyeY() - 0.1, me.getZ());
        a.pickup = AbstractArrow.Pickup.DISALLOWED;
        return a;
    }

    private void wearArmour() {
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (!(s.getItem() instanceof ArmorItem armour) || !PrefsStore.PREFS.allowed(EntityBody.idOf(s))) continue;
            EquipmentSlot slot = armour.getEquipmentSlot();
            ItemStack worn = me.getItemBySlot(slot);
            if (!worn.isEmpty() && (!(worn.getItem() instanceof ArmorItem w) || w.getDefense() >= armour.getDefense())) continue;
            me.setItemSlot(slot, s.copy());
            me.inventory.setItem(i, worn.copy());
        }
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
        var level = body.level();
        if (body.count("minecraft:torch") == 0 || !level.getBlockState(p).isAir() || !Blocks.TORCH.defaultBlockState().canSurvive(level, p) || !body.mayChange(p)) return false;
        level.setBlock(p, Blocks.TORCH.defaultBlockState(), 3);
        body.removeItems("minecraft:torch", 1);
        feltAt = -100;
        return true;
    }
}
