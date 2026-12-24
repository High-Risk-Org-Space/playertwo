package dev.playertwo.mc;

import dev.playertwo.mc.category.inventory.Bag;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
import net.fabricmc.fabric.api.transfer.v1.storage.StorageView;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.world.item.ItemStack;

/** A backpack reached through a Fabric item storage. {@code saved} runs after anything has changed. */
final class StorageBag implements Bag {
    private final Storage<ItemVariant> slots;
    private final Runnable saved;

    StorageBag(Storage<ItemVariant> slots, Runnable saved) { this.slots = slots; this.saved = saved; }

    @Override
    public ItemStack put(ItemStack in) {
        long moved;
        try (Transaction t = Transaction.openOuter()) {
            moved = slots.insert(ItemVariant.of(in), in.getCount(), t);
            t.commit();
        }
        if (moved <= 0) return in;
        saved.run();
        ItemStack rest = in.copy();
        rest.shrink((int) moved);
        return rest;
    }

    @Override
    public List<ItemStack> list() {
        List<ItemStack> out = new ArrayList<>();
        for (StorageView<ItemVariant> v : slots)
            if (!v.isResourceBlank() && v.getAmount() > 0) out.add(v.getResource().toStack((int) v.getAmount()));
        return out;
    }

    @Override
    public ItemStack take(Predicate<ItemStack> want, int max) {
        for (StorageView<ItemVariant> v : slots) {
            if (v.isResourceBlank() || v.getAmount() <= 0) continue;
            ItemVariant kind = v.getResource();
            ItemStack one = kind.toStack(1);
            if (!want.test(one)) continue;
            long moved;
            try (Transaction t = Transaction.openOuter()) {
                moved = v.extract(kind, Math.min(max, one.getMaxStackSize()), t);
                t.commit();
            }
            if (moved <= 0) continue;
            saved.run();
            return kind.toStack((int) moved);
        }
        return ItemStack.EMPTY;
    }
}
