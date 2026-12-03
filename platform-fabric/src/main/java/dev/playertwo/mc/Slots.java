package dev.playertwo.mc;

import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/** Adding to a plain list of slots, for backpacks that store their contents as one. */
final class Slots {
    private Slots() {}

    /** Merges into the array in place and returns what didn't fit. Backpacks never go inside backpacks. */
    static ItemStack fill(ItemStack[] slots, ItemStack in) {
        if (!in.getItem().canFitInsideContainerItems()) return in;
        SimpleContainer box = new SimpleContainer(slots.length);
        for (int i = 0; i < slots.length; i++) box.setItem(i, slots[i]);
        ItemStack rest = box.addItem(in.copy());
        for (int i = 0; i < slots.length; i++) slots[i] = box.getItem(i);
        return rest;
    }
}
