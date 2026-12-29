package dev.playertwo.mc.category.using;

import dev.playertwo.core.brain.Status;
import dev.playertwo.mc.Compat;
import dev.playertwo.mc.CompanionEntity;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Using owner (docs/entitybody-topology-map.md): the use-held-item primitive
 * (eat/drink/use/hold), hunger need and food candidates, locator use, torch
 * placement (survivor torch, prospect torch-if-dark), experience bottles /
 * gaining levels, and right-clicking a block with a carried item (useOn).
 * Extracted from EntityBody with identical semantics; EntityBody keeps
 * delegating wrappers. Body state it does not own is reached through
 * {@link UsingHost}.
 */
public final class Using {
    private final UsingHost host;
    private final CompanionEntity me;

    public Using(UsingHost host) {
        this.host = host;
        this.me = host.me();
    }

    // Same names as the EntityBody members the moved bodies called, forwarded unchanged.
    private ServerLevel level() { return host.level(); }
    private Container inventory() { return host.inventory(); }
    private void keepOrDrop(ItemStack stack) { host.keepOrDrop(stack); }
    private void cleanEmpty() { host.cleanEmpty(); }
    private void event(String subsystem, String caller, String action, BlockPos at, String reason) {
        host.event(subsystem, caller, action, at, reason);
    }
    private ServerPlayer fakePlayer() { return host.fakePlayer(); }
    private int count(String item) { return host.count(item); }
    private boolean mayChange(BlockPos p) { return host.mayChange(p); }
    private Item item(String id) { return host.item(id); }
    private void removeItems(String id, int n) { host.removeItems(id, n); }
    private void absorbXp(net.minecraft.world.phys.AABB box, String source) { host.absorbXp(box, source); }
    private ItemStack stackOf(String id, int n) { return host.stackOf(id, n); }
    private String qualifiedId(ItemStack s) { return host.qualifiedId(s); }
    private void giveItem(String id, int n) { host.giveItem(id, n); }

    // ---- use held item primitive -------------------------------------------------
    // One executor for eat/drink/use: hold the item in the derived hand, use it
    // for its use duration, finish through the item's own finish-using behaviour
    // (effects, cure, remainder container), then apply the player-only
    // consequence vanilla does not apply to a mob: nutrition into own hunger.
    // No per-item executor: Sustenance states intent, UseHeldItem derives kind/hand.

    private ItemStack usingStack;
    private int usingUntil;
    private dev.playertwo.core.survival.UseHeldItem.Facts usingFacts;

    public boolean usingHeldItem() { return usingStack != null; }

    /** Start using the inventory stack in {@code slot}; RUNNING until finished. */
    public Status useHeldItem(int slot) {
        ItemStack stack = inventory().getItem(slot);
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
            ItemStack held = inventory().removeItem(slot, 1);
            ItemStack previous = me.getItemBySlot(EquipmentSlot.OFFHAND);
            if (!previous.isEmpty() && !inInventory(previous)) keepOrDrop(previous.copy());
            me.setItemSlot(EquipmentSlot.OFFHAND, held);
            event("survival", "useHeldItem", "hold-offhand", me.blockPosition(),
                    facts.item() + " " + plan.reason());
            cleanEmpty();
            return Status.SUCCESS;
        }
        usingStack = inventory().removeItem(slot, 1);
        usingFacts = facts;
        usingUntil = me.tickCount + plan.durationTicks();
        ItemStack previous = me.getItemBySlot(EquipmentSlot.MAINHAND);
        // Combat/mining alias inventory stacks directly into MAINHAND; cloning an
        // already-carried stack here duplicated bows/swords every time it ate.
        if (!previous.isEmpty() && !inInventory(previous)) keepOrDrop(previous.copy());
        me.setItemSlot(EquipmentSlot.MAINHAND, usingStack);
        me.startUsingItem(InteractionHand.MAIN_HAND);
        event("survival", "useHeldItem", plan.kind().name().toLowerCase(java.util.Locale.ROOT),
                me.blockPosition(), facts.item() + " duration=" + plan.durationTicks()
                + " nutrition=" + facts.nutrition() + " ownHunger=" + host.hunger().food());
        cleanEmpty();
        return Status.RUNNING;
    }

    /** One tick of an in-progress use; finishes through the item itself. */
    public Status useHeldItemStep() {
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
            host.hunger().eat(facts.nutrition(), (float) facts.saturation());
        event("survival", "useHeldItem", "finished", me.blockPosition(),
                (facts == null ? "?" : facts.item()) + " ownHunger=" + host.hunger().food()
                + " health=" + Math.round(me.getHealth()) + "/" + Math.round(me.getMaxHealth()));
        cleanEmpty();
        return Status.SUCCESS;
    }

    private boolean inInventory(ItemStack stack) {
        for (int i = 0; i < inventory().getContainerSize(); i++) {
            if (inventory().getItem(i) == stack) return true;
        }
        return false;
    }

    public int hungerNeed() {
        return host.hunger().nutritionToObtain(
                dev.playertwo.core.survival.Sustenance.carriedNutrition(host.carriedOptions()));
    }


    private Map<String, Integer> allFoods;

    /** Food candidates derived from item nutrition data + planner knowledge (sourced/crafted). */
    public Map<String, Integer> foodCandidates() {
        if (allFoods == null) {
            Map<String, Integer> foods = new TreeMap<>();
            for (Item item : BuiltInRegistries.ITEM) {
                ItemStack stack = new ItemStack(item);
                var facts = Compat.useFacts(stack, me);
                if (facts.nutrition() <= 0 || facts.harmful()) continue;
                if (dev.playertwo.core.survival.UseHeldItem.derive(facts).kind()
                        != dev.playertwo.core.survival.UseHeldItem.Kind.EAT) continue;
                foods.put(facts.item(), facts.nutrition());
            }
            allFoods = Map.copyOf(foods);
        }
        Map<String, Integer> out = new TreeMap<>();
        allFoods.forEach((id, nutrition) -> {
            if (host.allowed(id) && host.foodKnown(id)) out.put(id, nutrition);
        });
        return out;
    }

    public boolean placeTorch(BlockPos p) { return host.placeTorch(p); }

    /** Use a carried locator through the general Using path; data updates stay on the stack. */
    public void useLocator(String item) {
        for (int i = 0; i < inventory().getContainerSize(); i++) {
            ItemStack s = inventory().getItem(i);
            if (s.isEmpty() || !dev.playertwo.mc.category.perception.Recognition.idOf(s).equals(item)) continue;
            ItemStack held = inventory().removeItem(i, 1);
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

    public void torchIfDark(BlockPos p) {
        if (host.prospectAdvances() % 7 != 6 || count("minecraft:torch") == 0) return;
        if (level().getBlockState(p).isAir() && level().getBlockState(p.below()).isSolid() && mayChange(p)) {
            level().setBlock(p, net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState(), 3);
            removeItems("minecraft:torch", 1);
        }
    }

    public String experienceItem() {
        // Derived from the item registry: whatever item class grants experience on use.
        for (var item : BuiltInRegistries.ITEM)
            if (item instanceof net.minecraft.world.item.ExperienceBottleItem)
                return BuiltInRegistries.ITEM.getKey(item).toString();
        return null;
    }
    private int gainLevelWait;
    public Status gainLevels(int levels) {
        if (host.experience().level() >= levels) return Status.SUCCESS;
        String bottle = experienceItem();
        // Orbs from earlier throws, any age, within reach are ours.
        int points = 0;
        for (var orb : level().getEntitiesOfClass(net.minecraft.world.entity.ExperienceOrb.class,
                me.getBoundingBox().inflate(3.0), e -> e.isAlive())) {
            points += orb.getValue(); orb.discard();
        }
        if (points > 0) host.gainXp(points, "bottle");
        if (host.experience().level() >= levels) return Status.SUCCESS;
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

    /** Right-click a block with one of the carried item; whatever the hand holds afterwards (an emptied bucket) comes back to us. */
    public void useOn(BlockPos at, String item) { useOn(at, item, net.minecraft.core.Direction.UP); }

    public void useOn(BlockPos at, String item, net.minecraft.core.Direction face) {
        useOn(at, item, face, dev.playertwo.mc.category.perception.Recognition.isAe2Part(item));
    }

    public void useOn(BlockPos at, String item, net.minecraft.core.Direction face, boolean shift) {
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
}
