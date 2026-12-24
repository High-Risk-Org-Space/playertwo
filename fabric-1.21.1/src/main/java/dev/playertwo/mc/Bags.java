package dev.playertwo.mc;

import dev.playertwo.mc.category.inventory.Bag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.fabricmc.fabric.api.transfer.v1.context.ContainerItemContext;
import net.fabricmc.fabric.api.transfer.v1.item.InventoryStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/** The inside of a backpack: through Fabric's item storage lookup, or the mod's own classes where that isn't enough. */
final class Bags {
    private Bags() {}

    static Bag open(ItemStack holder) {
        String mod = holder.getItem().getClass().getName();
        try {
            if (TravelersBags.is(holder)) return TravelersBags.open(holder);
            if (mod.startsWith("draylar.inmis.")) return inmis(holder);
            if (mod.startsWith("net.p3pp3rf1y.sophisticatedbackpacks.")) return sophisticated(holder);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            KnowledgeLoader.LOG.warn("Couldn't open a backpack", e);
            return null;
        }
        SimpleContainer slot = new SimpleContainer(1);
        slot.setItem(0, holder.copy());
        var storage = ContainerItemContext.ofSingleSlot(InventoryStorage.of(slot, null).getSlot(0)).find(ItemStorage.ITEM);
        // What the bag holds lives in its data.
        return storage == null ? null : new StorageBag(storage, () -> holder.applyComponents(slot.getItem(0).getComponentsPatch()));
    }

    /** Sophisticated Backpacks registers item storage only once a backpack has been opened, so ask the mod itself. */
    @SuppressWarnings("unchecked")
    private static Bag sophisticated(ItemStack holder) throws ReflectiveOperationException {
        var type = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.IBackpackWrapper");
        Object wrapper = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.BackpackWrapper").getMethod("fromStack", ItemStack.class).invoke(null, holder);
        var uuid = Class.forName("net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper").getMethod("getContentsUuid");
        // A backpack gets its identity the first time somebody opens it.
        if (((java.util.Optional<?>) uuid.invoke(wrapper)).isEmpty()) wrapper.getClass().getMethod("setContentsUuid", java.util.UUID.class).invoke(wrapper, java.util.UUID.randomUUID());
        Object slots = type.getMethod("getInventoryForInputOutput").invoke(wrapper);
        return slots instanceof Storage<?> ? new StorageBag((Storage<ItemVariant>) slots, () -> {}) : null;
    }

    /** Inmis keeps its contents in a component of its own. */
    @SuppressWarnings("unchecked")
    private static Bag inmis(ItemStack holder) throws ReflectiveOperationException {
        var type = (DataComponentType<Object>) Class.forName("draylar.inmis.Inmis").getField("BACKPACK_COMPONENT").get(null);
        var component = Class.forName("draylar.inmis.item.component.BackpackComponent");
        var make = component.getConstructor(List.class);
        Object tier = holder.getItem().getClass().getMethod("getTier").invoke(holder.getItem());
        int size = (int) tier.getClass().getMethod("getRowWidth").invoke(tier) * (int) tier.getClass().getMethod("getNumberOfRows").invoke(tier);
        ItemStack[] slots = new ItemStack[size];
        Arrays.fill(slots, ItemStack.EMPTY);
        if (holder.get(type) != null) {
            var held = (SimpleContainer) component.getMethod("getSimpleInventory").invoke(holder.get(type));
            for (int i = 0; i < Math.min(size, held.getContainerSize()); i++) slots[i] = held.getItem(i).copy();
        }
        return new Slots(slots, now -> {
            try {
                holder.set(type, make.newInstance(new ArrayList<>(Arrays.asList(now))));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Inmis changed under us", e);
            }
        });
    }
}
