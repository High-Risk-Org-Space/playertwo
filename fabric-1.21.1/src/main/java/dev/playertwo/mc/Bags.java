package dev.playertwo.mc;

import net.fabricmc.fabric.api.transfer.v1.context.ContainerItemContext;
import net.fabricmc.fabric.api.transfer.v1.item.InventoryStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/** Putting things into an item that holds items (a backpack), through Fabric's item storage lookup. */
final class Bags {
    private Bags() {}

    static ItemStack stow(ItemStack holder, ItemStack in) {
        SimpleContainer slot = new SimpleContainer(1);
        slot.setItem(0, holder.copy());
        var storage = ContainerItemContext.ofSingleSlot(InventoryStorage.of(slot, null).getSlot(0)).find(ItemStorage.ITEM);
        if (storage == null) return in;
        long moved;
        try (Transaction t = Transaction.openOuter()) {
            moved = storage.insert(ItemVariant.of(in), in.getCount(), t);
            t.commit();
        }
        if (moved <= 0) return in;
        holder.applyComponents(slot.getItem(0).getComponentsPatch()); // what the bag now holds lives in its data
        ItemStack rest = in.copy();
        rest.shrink((int) moved);
        return rest;
    }
}
