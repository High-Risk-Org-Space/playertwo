package dev.playertwo.mc;

import dev.playertwo.mc.category.inventory.Bag;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.world.item.ItemStack;

/** Traveler's Backpack keeps its own slot handler and registers nothing for items, so it is reached through the mod's classes. */
final class TravelersBags {
    private TravelersBags() {}

    static boolean is(ItemStack holder) { return holder.getItem().getClass().getName().endsWith(".TravelersBackpackItem"); }

    static Bag open(ItemStack holder) throws ReflectiveOperationException {
        Class<?> type = Class.forName("com.tiviacz.travelersbackpack.inventory.BackpackWrapper");
        Object wrapper = type.getMethod("fromStack", ItemStack.class).invoke(null, holder);
        Object slots = type.getMethod("getStorageForInputOutput").invoke(wrapper);
        int size = (int) slots.getClass().getMethod("getSlots").invoke(slots);
        Method get = slots.getClass().getMethod("getStackInSlot", int.class);
        Method insert = slots.getClass().getMethod("insertItem", int.class, ItemStack.class, boolean.class);
        Method extract = slots.getClass().getMethod("extractItem", int.class, int.class, boolean.class);
        return new Bag() {
            private Object call(Method m, Object... args) {
                try {
                    return m.invoke(slots, args);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Traveler's Backpack changed under us", e);
                }
            }

            @Override
            public ItemStack put(ItemStack in) {
                ItemStack rest = in.copy();
                for (int i = 0; i < size && !rest.isEmpty(); i++) rest = (ItemStack) call(insert, i, rest, false);
                return rest;
            }

            @Override
            public List<ItemStack> list() {
                List<ItemStack> out = new ArrayList<>();
                for (int i = 0; i < size; i++) out.add(((ItemStack) call(get, i)).copy());
                return out;
            }

            @Override
            public ItemStack take(Predicate<ItemStack> want, int max) {
                for (int i = 0; i < size; i++) {
                    ItemStack s = (ItemStack) call(get, i);
                    if (s.isEmpty() || !want.test(s)) continue;
                    ItemStack got = (ItemStack) call(extract, i, Math.min(max, s.getMaxStackSize()), false);
                    if (!got.isEmpty()) return got;
                }
                return ItemStack.EMPTY;
            }
        };
    }
}
