package dev.playertwo.mc;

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
        for (Direction side : SIDES) {
            var storage = ItemStorage.SIDED.find(level, pos, side);
            if (storage == null || max <= 0) continue;
            try (Transaction t = Transaction.openOuter()) {
                long n = storage.extract(ItemVariant.of(item), max, t);
                if (n > 0) { t.commit(); return new ItemStack(item, (int) n); }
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

    /** How much of one fluid the tank at pos holds, in millibuckets. */
    static int fluidAmount(ServerLevel level, BlockPos pos, String fluid) {
        for (Direction side : SIDES) {
            var storage = net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage.SIDED.find(level, pos, side);
            if (storage == null) continue;
            long total = 0;
            for (var view : storage) if (!view.isResourceBlank() && net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(view.getResource().getFluid()).toString().equals(fluid))
                total += view.getAmount();
            if (total > 0) return (int) (total * 1000 / net.fabricmc.fabric.api.transfer.v1.fluid.FluidConstants.BUCKET);
        }
        return 0;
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

    static boolean modLoaded(String id) { return net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded(id); }
}
