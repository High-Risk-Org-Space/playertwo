package dev.playertwo.mc;

import net.minecraft.world.item.ItemStack;

/** Traveler's Backpack keeps its own slot handler and registers nothing for items, so it is reached through the mod's classes. */
final class TravelersBags {
    private TravelersBags() {}

    static boolean is(ItemStack holder) { return holder.getItem().getClass().getName().endsWith(".TravelersBackpackItem"); }

    static ItemStack stow(ItemStack holder, ItemStack in) {
        try {
            Class<?> type = Class.forName("com.tiviacz.travelersbackpack.inventory.BackpackWrapper");
            Object wrapper = type.getMethod("fromStack", ItemStack.class).invoke(null, holder);
            Object slots = type.getMethod("getStorageForInputOutput").invoke(wrapper);
            var count = slots.getClass().getMethod("getSlots");
            var insert = slots.getClass().getMethod("insertItem", int.class, ItemStack.class, boolean.class);
            ItemStack rest = in.copy();
            for (int i = 0; i < (int) count.invoke(slots) && !rest.isEmpty(); i++) rest = (ItemStack) insert.invoke(slots, i, rest, false);
            return rest;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            KnowledgeLoader.LOG.warn("Couldn't put something into a Traveler's Backpack", e);
            return in;
        }
    }
}
