package dev.playertwo.mc;

import dev.playertwo.mc.category.inventory.Bag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/** A backpack that stores its contents as a plain list of slots. {@code save} writes them back after a change. */
final class Slots implements Bag {
    private final ItemStack[] slots;
    private final Consumer<ItemStack[]> save;

    Slots(ItemStack[] slots, Consumer<ItemStack[]> save) { this.slots = slots; this.save = save; }

    /** Backpacks never go inside backpacks. */
    @Override
    public ItemStack put(ItemStack in) {
        if (!in.getItem().canFitInsideContainerItems()) return in;
        SimpleContainer box = new SimpleContainer(slots.length);
        for (int i = 0; i < slots.length; i++) box.setItem(i, slots[i]);
        ItemStack rest = box.addItem(in.copy());
        if (rest.getCount() == in.getCount()) return in;
        for (int i = 0; i < slots.length; i++) slots[i] = box.getItem(i);
        save.accept(slots);
        return rest;
    }

    @Override
    public List<ItemStack> list() {
        List<ItemStack> out = new ArrayList<>();
        Arrays.stream(slots).filter(s -> !s.isEmpty()).forEach(s -> out.add(s.copy()));
        return out;
    }

    @Override
    public ItemStack take(Predicate<ItemStack> want, int max) {
        for (int i = 0; i < slots.length; i++) {
            if (slots[i].isEmpty() || !want.test(slots[i])) continue;
            ItemStack got = slots[i].split(max);
            if (slots[i].isEmpty()) slots[i] = ItemStack.EMPTY;
            save.accept(slots);
            return got;
        }
        return ItemStack.EMPTY;
    }
}
