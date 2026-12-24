package dev.playertwo.mc;

import dev.playertwo.mc.category.inventory.Bag;

import com.mojang.authlib.GameProfile;
import java.nio.file.Path;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.fabricmc.fabric.api.transfer.v1.item.ItemStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Fabric implementations of what the shared code needs from the loader. */
final class Platform {
    private Platform() {}

    static Path configDir() { return FabricLoader.getInstance().getConfigDir(); }

    static ServerPlayer fakePlayer(ServerLevel level, GameProfile owner) { return owner == null ? FakePlayer.get(level) : FakePlayer.get(level, owner); }

    // Item storage of whatever is at pos, through the loader's own interface so modded machines work.
    private static final Direction[] SIDES = {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN, null};

    /** Returns how many of the stack went in. */
    static int insert(ServerLevel level, BlockPos pos, ItemStack stack) {
        for (Direction side : SIDES) {
            var storage = ItemStorage.SIDED.find(level, pos, side);
            if (storage == null) continue;
            try (Transaction t = Transaction.openOuter()) {
                long n = storage.insert(ItemVariant.of(stack), stack.getCount(), t);
                if (n > 0) { t.commit(); return (int) n; }
            }
        }
        return 0;
    }

    static ItemStack extract(ServerLevel level, BlockPos pos, Item item, int max) {
        if (max <= 0) return ItemStack.EMPTY;
        for (Direction side : SIDES) {
            var storage = ItemStorage.SIDED.find(level, pos, side);
            if (storage == null) continue;
            for (var v : storage) {
                if (v.isResourceBlank() || v.getAmount() <= 0) continue;
                ItemVariant kind = v.getResource();
                if (!kind.toStack(1).is(item)) continue;
                try (Transaction t = Transaction.openOuter()) {
                    long n = v.extract(kind, max, t);
                    if (n > 0) { t.commit(); return kind.toStack((int) n); }
                }
            }
        }
        return ItemStack.EMPTY;
    }

    /** Extract only stacks holding the same fluid as {@code template} (a diesel cell, not any cell). */
    static ItemStack extractMatching(ServerLevel level, BlockPos pos, ItemStack template, int max) {
        if (max <= 0) return ItemStack.EMPTY;
        String fluid = heldFluid(template);
        for (Direction side : SIDES) {
            var storage = ItemStorage.SIDED.find(level, pos, side);
            if (storage == null) continue;
            for (var v : storage) {
                if (v.isResourceBlank() || v.getAmount() <= 0) continue;
                ItemVariant kind = v.getResource();
                ItemStack one = kind.toStack(1);
                if (!one.is(template.getItem()) || !java.util.Objects.equals(heldFluid(one), fluid)) continue;
                try (Transaction t = Transaction.openOuter()) {
                    long n = v.extract(kind, max, t);
                    if (n > 0) { t.commit(); return kind.toStack((int) n); }
                }
            }
        }
        return ItemStack.EMPTY;
    }

    /** Ask land-claim and protection mods whether this player may change the block here. */
    static boolean mayChange(ServerLevel level, BlockPos pos, ServerPlayer player) {
        return level.mayInteract(player, pos) && net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.BEFORE.invoker()
                .beforeBlockBreak(level, player, pos, level.getBlockState(pos), level.getBlockEntity(pos));
    }

    /** The inside of a backpack item, or null if there is no way in. */
    static Bag bag(ItemStack holder) { return Bags.open(holder); }

    /** Every slot of the item storage at pos (copies), or null if it has none. */
    static java.util.List<ItemStack> contents(ServerLevel level, BlockPos pos) {
        for (Direction side : SIDES) {
            var storage = ItemStorage.SIDED.find(level, pos, side);
            if (storage == null) continue;
            java.util.List<ItemStack> out = new java.util.ArrayList<>();
            for (var view : storage) out.add(view.isResourceBlank() ? ItemStack.EMPTY : view.getResource().toStack((int) Math.min(Integer.MAX_VALUE, view.getAmount())));
            if (!out.isEmpty()) return out;
        }
        return null;
    }

    /** Storage network access is only done for Forge 1.20.1 so far. */
    static boolean isNetwork(ServerLevel level, BlockPos pos) { return false; }
    static boolean networkCraft(ServerLevel level, BlockPos pos, Item item, int count, ServerPlayer as) { return false; }

    /** AE2 pattern encoding is only done for Forge 1.20.1 so far, like network access. */
    static ItemStack encodeCraftingPattern(ServerLevel level, String item) { return null; }
    static ItemStack encodeProcessingPattern(java.util.List<ItemStack> inputs, ItemStack output) { return null; }
    static boolean fitPattern(ServerLevel level, BlockPos pos, ItemStack pattern) { return false; }
    static java.util.List<ItemStack> patterns(ServerLevel level, BlockPos pos) { return java.util.List.of(); }

    /** Fabric recipe files state fluid amounts in droplets (81000 to a bucket); tank contents above are already millibuckets, so melting/casting amounts are divided by this to match. */
    static int recipeFluidUnit() { return 81; }

    /** Millibuckets of each fluid in the tank at pos, in tank order. */
    static java.util.LinkedHashMap<String, Integer> tankContents(ServerLevel level, BlockPos pos) {
        var out = new java.util.LinkedHashMap<String, Integer>();
        for (Direction side : SIDES) {
            var storage = net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage.SIDED.find(level, pos, side);
            if (storage == null) continue;
            for (var view : storage) if (!view.isResourceBlank() && view.getAmount() > 0)
                out.merge(net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(view.getResource().getFluid()).toString(),
                        (int) (view.getAmount() * 1000 / net.fabricmc.fabric.api.transfer.v1.fluid.FluidConstants.BUCKET), Integer::sum);
            if (!out.isEmpty()) return out;
        }
        return out;
    }

    /** Fill one empty container from the tank at pos: the filled item, or null. With {@code simulate} nothing is drawn. */
    static ItemStack fill(ServerLevel level, BlockPos pos, ItemStack one, boolean simulate) {
        var hand = new net.minecraft.world.SimpleContainer(1);
        hand.setItem(0, one.copy());
        var context = net.fabricmc.fabric.api.transfer.v1.context.ContainerItemContext.ofSingleSlot(net.fabricmc.fabric.api.transfer.v1.item.InventoryStorage.of(hand, null).getSlot(0));
        var into = context.find(net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage.ITEM);
        if (into == null) return null;
        for (Direction side : SIDES) {
            var storage = net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage.SIDED.find(level, pos, side);
            if (storage == null) continue;
            try (Transaction t = Transaction.openOuter()) {
                long n = net.fabricmc.fabric.api.transfer.v1.storage.StorageUtil.move(storage, into, v -> true, Long.MAX_VALUE, t);
                if (n > 0) {
                    ItemStack filled = hand.getItem(0).copy();
                    if (!simulate) t.commit();
                    return filled;
                }
            }
        }
        return null;
    }

    /** The fluid a carried container holds, or null. */
    static String heldFluid(ItemStack stack) {
        var storage = net.fabricmc.fabric.api.transfer.v1.context.ContainerItemContext.withConstant(stack.copyWithCount(1)).find(net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage.ITEM);
        if (storage == null) return null;
        for (var view : storage) if (!view.isResourceBlank() && view.getAmount() > 0)
            return net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(view.getResource().getFluid()).toString();
        return null;
    }

    /** Ids of the fluids the tanks at pos hold. */
    static java.util.Set<String> fluids(ServerLevel level, BlockPos pos) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (Direction side : SIDES) {
            var storage = net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage.SIDED.find(level, pos, side);
            if (storage == null) continue;
            for (var view : storage) if (!view.isResourceBlank() && view.getAmount() > 0)
                out.add(net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(view.getResource().getFluid()).toString());
        }
        return out;
    }

    /** Empty one bucket (or other fluid container) into the tank at pos: what is left of it, or null if the tank won't take it. */
    static ItemStack pour(ServerLevel level, BlockPos pos, ItemStack one) {
        var hand = new net.minecraft.world.SimpleContainer(1);
        hand.setItem(0, one.copy());
        var context = net.fabricmc.fabric.api.transfer.v1.context.ContainerItemContext.ofSingleSlot(
                net.fabricmc.fabric.api.transfer.v1.item.InventoryStorage.of(hand, null).getSlot(0));
        var from = context.find(net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage.ITEM);
        if (from == null) return null;
        for (Direction side : SIDES) {
            var storage = net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage.SIDED.find(level, pos, side);
            if (storage == null) continue;
            try (Transaction t = Transaction.openOuter()) {
                long n = net.fabricmc.fabric.api.transfer.v1.storage.StorageUtil.move(from, storage, v -> true, Long.MAX_VALUE, t);
                if (n > 0) { t.commit(); return hand.getItem(0).copy(); }
            }
        }
        return null;
    }

    /** Insert through one particular face, for machines that sort what arrives by where it came from. */
    static int insertThrough(ServerLevel level, BlockPos pos, ItemStack stack, Direction side) {
        var storage = ItemStorage.SIDED.find(level, pos, side);
        if (storage == null) return 0;
        try (Transaction t = Transaction.openOuter()) {
            long n = storage.insert(ItemVariant.of(stack), stack.getCount(), t);
            if (n > 0) t.commit();
            return (int) n;
        }
    }

    static java.util.List<String> mods() {
        return net.fabricmc.loader.api.FabricLoader.getInstance().getAllMods().stream().map(m -> m.getMetadata().getId() + " " + m.getMetadata().getVersion().getFriendlyString()).sorted().toList();
    }

    /** Open the companion GUI for a player. */
    static void openGui(ServerPlayer p, CompanionEntity c) {
        p.openMenu(new net.minecraft.world.SimpleMenuProvider(
                (id, inv, pl) -> CompanionMenu.server(id, inv, c), c.getName()));
    }

    static boolean modLoaded(String id) { return net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded(id); }
}
