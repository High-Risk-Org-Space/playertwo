package dev.playertwo.mc;

import dev.playertwo.mc.category.inventory.Bag;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * The companion's inventory. It only fills the slots it has grown into; anything already further in (or put there by
 * hand) stays and can be used. Backpack items carried in it are extra room: what they hold counts as carried, and is
 * taken out when it's needed.
 */
public final class Backpack extends SimpleContainer {
    private int open;
    /** GUI restock marks: a marked slot is reserved for its item (see Restock). Set by the entity. */
    dev.playertwo.core.category.inventory.Restock restock;

    Backpack(int size) { super(size); open = 27; }

    private boolean reservedForOther(int slot, ItemStack stack) {
        if (restock == null) return false;
        var mark = restock.at(slot);
        return mark != null && !mark.item().equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
    }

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
        // A marked slot takes its own item first, even beyond the grown-into slots.
        if (restock != null) for (var e : restock.marks().entrySet()) {
            int i = e.getKey();
            if (i >= getContainerSize() || !getItem(i).isEmpty()
                    || !e.getValue().item().equals(BuiltInRegistries.ITEM.getKey(rest.getItem()).toString())) continue;
            setItem(i, rest);
            return ItemStack.EMPTY;
        }
        for (int i = 0; i < open && !rest.isEmpty(); i++) {
            // Split oversized stacks: setItem caps count at max stack size, so a
            // whole stack of 3 stone pickaxes in one slot silently lost 2 and the
            // craft read as missing ingredients (arena run 51147585305). A slot
            // marked for restock of another item stays reserved for it.
            if (getItem(i).isEmpty() && !reservedForOther(i, rest))
                setItem(i, rest.split(Math.min(rest.getCount(), Math.min(rest.getMaxStackSize(), getMaxStackSize()))));
        }
        return rest.isEmpty() ? ItemStack.EMPTY : rest;
    }

    // ---- carried backpacks -----------------------------------------------------------

    static boolean isBag(ItemStack s) {
        // No regex: String.matches recompiles per call, and inventory() runs this for every
        // stack on every brain tick (watchdog stack, diamond run 50618870219).
        String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
        if (id.startsWith("travelersbackpack:")) return true;
        String path = id.substring(id.indexOf(':') + 1);
        return path.contains("backpack") || path.contains("satchel") || path.contains("knapsack") || path.contains("pouch");
    }

    private List<Bag> bags() {
        List<Bag> out = new ArrayList<>();
        for (int i = 0; i < getContainerSize(); i++) {
            ItemStack s = getItem(i);
            Bag bag = s.isEmpty() || !isBag(s) ? null : Platform.bag(s);
            if (bag != null) out.add(bag);
        }
        return out;
    }

    /** Into the slots, then into any carried backpack; returns what neither had room for. */
    ItemStack stow(ItemStack stack) { return pack(addItem(stack)); }

    private ItemStack pack(ItemStack rest) {
        for (Bag bag : bags()) {
            if (rest.isEmpty()) break;
            rest = bag.put(rest);
        }
        return rest;
    }

    /** Copies of everything inside the carried backpacks. */
    List<ItemStack> packed() {
        List<ItemStack> out = new ArrayList<>();
        for (Bag bag : bags()) for (ItemStack s : bag.list()) if (!s.isEmpty()) out.add(s);
        return out;
    }

    ItemStack takePacked(Predicate<ItemStack> want, int max) {
        for (Bag bag : bags()) {
            ItemStack got = bag.take(want, max);
            if (!got.isEmpty()) return got;
        }
        return ItemStack.EMPTY;
    }

    /** The slot holding a matching stack, first bringing one out of a backpack if need be; -1 if there is none. */
    public int find(Predicate<ItemStack> want) {
        for (int i = 0; i < getContainerSize(); i++) if (!getItem(i).isEmpty() && want.test(getItem(i))) return i;
        ItemStack got = takePacked(want, 64);
        if (got.isEmpty()) return -1;
        for (int i = 0; i < getContainerSize(); i++) if (getItem(i).isEmpty()) { setItem(i, got); return i; }
        // Every slot is taken: something else has to go into a backpack to make way.
        for (int i = 0; i < getContainerSize(); i++) {
            ItemStack s = getItem(i);
            if (isBag(s) || s.isDamageableItem()) continue;
            ItemStack rest = pack(s.copy());
            if (rest.isEmpty()) { setItem(i, got); return i; }
            setItem(i, rest);
        }
        pack(got);
        return -1;
    }

    /** Move matching stacks out of the backpacks into free slots, to be worked with. False if nothing moved. */
    boolean unpack(Predicate<ItemStack> want) {
        boolean moved = false;
        for (int i = 0; i < open; i++) {
            if (!getItem(i).isEmpty()) continue;
            ItemStack got = takePacked(want, 64);
            if (got.isEmpty()) break;
            setItem(i, got);
            moved = true;
        }
        return moved;
    }

    @Override
    public ItemStack removeItemType(Item item, int count) {
        ItemStack out = super.removeItemType(item, count);
        while (out.getCount() < count) {
            ItemStack so = out;
            ItemStack got = takePacked(s -> s.is(item) && (so.isEmpty() || Compat.sameItem(so, s)), count - out.getCount());
            if (got.isEmpty()) break;
            if (out.isEmpty()) out = got; else out.grow(got.getCount());
        }
        return out;
    }
}
