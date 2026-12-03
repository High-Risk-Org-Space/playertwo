package dev.playertwo.mc;

import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/**
 * The companion's inventory. It only fills the slots it has grown into; anything already further in (or put there by
 * hand) stays and can be used.
 */
final class Backpack extends SimpleContainer {
    private int open;

    Backpack(int size) { super(size); open = 27; }

    int open() { return open; }
    void open(int slots) { open = Math.min(slots, getContainerSize()); }

    @Override
    public ItemStack addItem(ItemStack stack) {
        ItemStack rest = stack.copy();
        for (int i = 0; i < getContainerSize() && !rest.isEmpty(); i++) {
            ItemStack in = getItem(i);
            if (in.isEmpty() || !Compat.sameItem(in, rest)) continue;
            int move = Math.min(rest.getCount(), Math.min(in.getMaxStackSize(), getMaxStackSize()) - in.getCount());
            if (move > 0) { in.grow(move); rest.shrink(move); setChanged(); }
        }
        for (int i = 0; i < open && !rest.isEmpty(); i++) {
            if (getItem(i).isEmpty()) { setItem(i, rest); return ItemStack.EMPTY; }
        }
        return rest.isEmpty() ? ItemStack.EMPTY : rest;
    }
}
