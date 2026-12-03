package dev.playertwo.mc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.fabricmc.fabric.api.transfer.v1.context.ContainerItemContext;
import net.fabricmc.fabric.api.transfer.v1.item.InventoryStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/** Putting things into an item that holds items (a backpack), through Fabric's item storage lookup. */
final class Bags {
    private Bags() {}

    static ItemStack stow(ItemStack holder, ItemStack in) {
        if (TravelersBags.is(holder)) return TravelersBags.stow(holder, in);
        if (holder.getItem().getClass().getName().startsWith("draylar.inmis.")) return inmis(holder, in);
        if (holder.getItem().getClass().getName().startsWith("net.p3pp3rf1y.sophisticatedbackpacks.")) return sophisticated(holder, in);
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

    /** Sophisticated Backpacks registers item storage only once a backpack has been opened, so ask the mod itself. */
    @SuppressWarnings("unchecked")
    private static ItemStack sophisticated(ItemStack holder, ItemStack in) {
        try {
            var type = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.IBackpackWrapper");
            Object wrapper = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.BackpackWrapper").getMethod("fromStack", ItemStack.class).invoke(null, holder);
            var uuid = Class.forName("net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper").getMethod("getContentsUuid");
            // A backpack gets its identity the first time somebody opens it.
            if (((java.util.Optional<?>) uuid.invoke(wrapper)).isEmpty()) wrapper.getClass().getMethod("setContentsUuid", java.util.UUID.class).invoke(wrapper, java.util.UUID.randomUUID());
            Object slots = type.getMethod("getInventoryForInputOutput").invoke(wrapper);
            if (!(slots instanceof Storage<?>)) return in;
            long moved;
            try (Transaction t = Transaction.openOuter()) {
                moved = ((Storage<ItemVariant>) slots).insert(ItemVariant.of(in), in.getCount(), t);
                t.commit();
            }
            ItemStack rest = in.copy();
            rest.shrink((int) moved);
            return rest;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            KnowledgeLoader.LOG.warn("Couldn't put something into a backpack", e);
            return in;
        }
    }

    /** Inmis keeps its contents in a component of its own. */
    @SuppressWarnings("unchecked")
    private static ItemStack inmis(ItemStack holder, ItemStack in) {
        try {
            var type = (DataComponentType<Object>) Class.forName("draylar.inmis.Inmis").getField("BACKPACK_COMPONENT").get(null);
            var component = Class.forName("draylar.inmis.item.component.BackpackComponent");
            Object tier = holder.getItem().getClass().getMethod("getTier").invoke(holder.getItem());
            int size = (int) tier.getClass().getMethod("getRowWidth").invoke(tier) * (int) tier.getClass().getMethod("getNumberOfRows").invoke(tier);
            ItemStack[] slots = new ItemStack[size];
            Arrays.fill(slots, ItemStack.EMPTY);
            if (holder.get(type) != null) {
                var held = (List<ItemStack>) component.getMethod("getBackpackContents", ItemStack.class).invoke(null, holder);
                for (int i = 0; i < Math.min(size, held.size()); i++) slots[i] = held.get(i).copy();
            }
            ItemStack rest = Slots.fill(slots, in);
            holder.set(type, component.getConstructor(List.class).newInstance(new ArrayList<>(Arrays.asList(slots))));
            return rest;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            KnowledgeLoader.LOG.warn("Couldn't put something into a backpack", e);
            return in;
        }
    }
}
