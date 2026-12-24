package dev.playertwo.mc;

import dev.playertwo.mc.category.inventory.Bag;

import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

/**
 * The inside of a backpack. Fabric's transfer API for this Minecraft version has no way to reach inside an item, so
 * each of the popular backpack mods is reached its own way.
 */
final class Bags {
    private Bags() {}

    static Bag open(ItemStack holder) {
        String mod = holder.getItem().getClass().getName();
        try {
            if (TravelersBags.is(holder)) return TravelersBags.open(holder);
            if (mod.startsWith("net.p3pp3rf1y.sophisticatedbackpacks.")) return sophisticated(holder);
            if (mod.startsWith("draylar.inmis.")) return inmis(holder);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            KnowledgeLoader.LOG.warn("Couldn't open a backpack", e);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Bag sophisticated(ItemStack holder) throws ReflectiveOperationException {
        Object lazy = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.common.BackpackWrapperLookup").getMethod("get", ItemStack.class).invoke(null, holder);
        Object wrapper = lazy.getClass().getMethod("orElse", Object.class).invoke(lazy, (Object) null);
        if (wrapper == null) return null;
        Object slots = Class.forName("net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper").getMethod("getInventoryForInputOutput").invoke(wrapper);
        return slots instanceof Storage<?> ? new StorageBag((Storage<ItemVariant>) slots, () -> {}) : null;
    }

    /** Inmis keeps a list of {Slot, Stack} in the item's data. */
    private static Bag inmis(ItemStack holder) throws ReflectiveOperationException {
        Object tier = holder.getItem().getClass().getMethod("getTier").invoke(holder.getItem());
        int size = (int) tier.getClass().getMethod("getRowWidth").invoke(tier) * (int) tier.getClass().getMethod("getNumberOfRows").invoke(tier);
        ListTag list = holder.getOrCreateTag().getList("Inventory", Tag.TAG_COMPOUND);
        ItemStack[] slots = new ItemStack[size];
        java.util.Arrays.fill(slots, ItemStack.EMPTY);
        for (int i = 0; i < list.size(); i++) {
            int slot = list.getCompound(i).getInt("Slot");
            if (slot >= 0 && slot < size) slots[slot] = ItemStack.of(list.getCompound(i).getCompound("Stack"));
        }
        return new Slots(slots, now -> {
            ListTag out = new ListTag();
            for (int i = 0; i < size; i++) {
                if (now[i].isEmpty()) continue;
                CompoundTag entry = new CompoundTag();
                entry.putInt("Slot", i);
                entry.put("Stack", now[i].save(new CompoundTag()));
                out.add(entry);
            }
            holder.getOrCreateTag().put("Inventory", out);
        });
    }
}
