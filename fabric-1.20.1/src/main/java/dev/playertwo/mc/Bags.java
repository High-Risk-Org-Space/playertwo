package dev.playertwo.mc;

import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

/**
 * Putting things into a backpack. Fabric's transfer API for this Minecraft version has no way to reach inside an item, so
 * each of the popular backpack mods is reached its own way.
 */
final class Bags {
    private Bags() {}

    static ItemStack stow(ItemStack holder, ItemStack in) {
        if (TravelersBags.is(holder)) return TravelersBags.stow(holder, in);
        String mod = holder.getItem().getClass().getName();
        try {
            if (mod.startsWith("net.p3pp3rf1y.sophisticatedbackpacks.")) return sophisticated(holder, in);
            if (mod.startsWith("draylar.inmis.")) return inmis(holder, in);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            KnowledgeLoader.LOG.warn("Couldn't put something into a backpack", e);
        }
        return in;
    }

    @SuppressWarnings("unchecked")
    private static ItemStack sophisticated(ItemStack holder, ItemStack in) throws ReflectiveOperationException {
        Object lazy = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.common.BackpackWrapperLookup").getMethod("get", ItemStack.class).invoke(null, holder);
        Object wrapper = lazy.getClass().getMethod("orElse", Object.class).invoke(lazy, (Object) null);
        if (wrapper == null) return in;
        Object slots = Class.forName("net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper").getMethod("getInventoryForInputOutput").invoke(wrapper);
        if (!(slots instanceof Storage<?>)) return in;
        long moved;
        try (Transaction t = Transaction.openOuter()) {
            moved = ((Storage<ItemVariant>) slots).insert(ItemVariant.of(in), in.getCount(), t);
            t.commit();
        }
        ItemStack rest = in.copy();
        rest.shrink((int) moved);
        return rest;
    }

    /** Inmis keeps a list of {Slot, Stack} in the item's data. */
    private static ItemStack inmis(ItemStack holder, ItemStack in) throws ReflectiveOperationException {
        Object tier = holder.getItem().getClass().getMethod("getTier").invoke(holder.getItem());
        int size = (int) tier.getClass().getMethod("getRowWidth").invoke(tier) * (int) tier.getClass().getMethod("getNumberOfRows").invoke(tier);
        ListTag list = holder.getOrCreateTag().getList("Inventory", Tag.TAG_COMPOUND);
        ItemStack[] slots = new ItemStack[size];
        java.util.Arrays.fill(slots, ItemStack.EMPTY);
        for (int i = 0; i < list.size(); i++) {
            int slot = list.getCompound(i).getInt("Slot");
            if (slot >= 0 && slot < size) slots[slot] = ItemStack.of(list.getCompound(i).getCompound("Stack"));
        }
        ItemStack rest = Slots.fill(slots, in);
        ListTag out = new ListTag();
        for (int i = 0; i < size; i++) {
            if (slots[i].isEmpty()) continue;
            CompoundTag entry = new CompoundTag();
            entry.putInt("Slot", i);
            entry.put("Stack", slots[i].save(new CompoundTag()));
            out.add(entry);
        }
        holder.getOrCreateTag().put("Inventory", out);
        return rest;
    }
}
