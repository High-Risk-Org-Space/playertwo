package dev.playertwo.mc;

import dev.playertwo.mc.category.inventory.Bag;

import com.mojang.authlib.GameProfile;
import java.nio.file.Path;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

/** NeoForge implementations of what the shared code needs from the loader. */
final class Platform {
    private Platform() {}

    static Path configDir() { return FMLPaths.CONFIGDIR.get(); }

    static ServerPlayer fakePlayer(ServerLevel level, GameProfile owner) { return owner == null ? FakePlayerFactory.getMinecraft(level) : FakePlayerFactory.get(level, owner); }

    // Item storage of whatever is at pos, through the loader's own interface so modded machines work.
    private static final Direction[] SIDES = {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN, null};

    private static IItemHandler handler(ServerLevel level, BlockPos pos, Direction side) { return level.getCapability(Capabilities.ItemHandler.BLOCK, pos, side); }

    /** Returns how many of the stack went in. */
    static int insert(ServerLevel level, BlockPos pos, ItemStack stack) {
        for (Direction side : SIDES) {
            IItemHandler h = handler(level, pos, side);
            if (h == null) continue;
            int in = stack.getCount() - ItemHandlerHelper.insertItem(h, stack.copy(), false).getCount();
            if (in > 0) return in;
        }
        return 0;
    }

    static ItemStack extract(ServerLevel level, BlockPos pos, Item item, int max) {
        for (Direction side : SIDES) {
            IItemHandler h = handler(level, pos, side);
            if (h == null || max <= 0) continue;
            for (int i = 0; i < h.getSlots(); i++) {
                if (!h.getStackInSlot(i).is(item)) continue;
                ItemStack out = h.extractItem(i, max, false);
                if (!out.isEmpty()) return out;
            }
        }
        return ItemStack.EMPTY;
    }

    /** Extract only stacks holding the same fluid as {@code template} (a diesel cell, not any cell). */
    static ItemStack extractMatching(ServerLevel level, BlockPos pos, ItemStack template, int max) {
        String fluid = heldFluid(template);
        for (Direction side : SIDES) {
            IItemHandler h = handler(level, pos, side);
            if (h == null || max <= 0) continue;
            for (int i = 0; i < h.getSlots(); i++) {
                ItemStack inSlot = h.getStackInSlot(i);
                if (!inSlot.is(template.getItem()) || !java.util.Objects.equals(heldFluid(inSlot), fluid)) continue;
                ItemStack out = h.extractItem(i, max, false);
                if (!out.isEmpty()) return out;
            }
        }
        return ItemStack.EMPTY;
    }

    /** Ask land-claim and protection mods whether this player may change the block here. */
    static boolean mayChange(ServerLevel level, BlockPos pos, ServerPlayer player) {
        return level.mayInteract(player, pos) && !net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
                new net.neoforged.neoforge.event.level.BlockEvent.BreakEvent(level, pos, level.getBlockState(pos), player)).isCanceled();
    }

    /** The inside of a backpack item, or null if it doesn't offer one. */
    static Bag bag(ItemStack holder) {
        IItemHandler found = holder.getItem().getClass().getName().startsWith("net.p3pp3rf1y.sophisticatedbackpacks.")
                ? sophisticated(holder) : holder.getCapability(Capabilities.ItemHandler.ITEM);
        if (found == null) return null;
        IItemHandler h = found;
        return new Bag() {
            @Override public ItemStack put(ItemStack in) { return ItemHandlerHelper.insertItem(h, in.copy(), false); }
            @Override public java.util.List<ItemStack> list() {
                java.util.List<ItemStack> out = new java.util.ArrayList<>();
                for (int i = 0; i < h.getSlots(); i++) out.add(h.getStackInSlot(i).copy());
                return out;
            }
            @Override public ItemStack take(java.util.function.Predicate<ItemStack> want, int max) {
                for (int i = 0; i < h.getSlots(); i++) {
                    if (h.getStackInSlot(i).isEmpty() || !want.test(h.getStackInSlot(i))) continue;
                    ItemStack got = h.extractItem(i, Math.min(max, h.getStackInSlot(i).getMaxStackSize()), false);
                    if (!got.isEmpty()) return got;
                }
                return ItemStack.EMPTY;
            }
        };
    }

    /** A Sophisticated backpack has no storage until somebody has opened it, so give it its identity as opening would. */
    private static IItemHandler sophisticated(ItemStack holder) {
        try {
            var type = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.IBackpackWrapper");
            Object wrapper = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.BackpackWrapper").getMethod("fromStack", ItemStack.class).invoke(null, holder);
            var uuid = (java.util.Optional<?>) wrapper.getClass().getMethod("getContentsUuid").invoke(wrapper);
            if (uuid.isEmpty()) wrapper.getClass().getMethod("setContentsUuid", java.util.UUID.class).invoke(wrapper, java.util.UUID.randomUUID());
            return (IItemHandler) type.getMethod("getInventoryForInputOutput").invoke(wrapper);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            KnowledgeLoader.LOG.warn("Couldn't open a backpack", e);
            return null;
        }
    }

    /** Every slot of the item storage at pos (copies), or null if it has none. */
    static java.util.List<ItemStack> contents(ServerLevel level, BlockPos pos) {
        for (Direction side : SIDES) {
            IItemHandler h = handler(level, pos, side);
            if (h == null || h.getSlots() == 0) continue;
            java.util.List<ItemStack> out = new java.util.ArrayList<>();
            for (int i = 0; i < h.getSlots(); i++) out.add(h.getStackInSlot(i).copy());
            return out;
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

    /** Recipe files state fluid amounts in millibuckets, as tank contents do. */
    static int recipeFluidUnit() { return 1; }

    /** Millibuckets of each fluid in the tank at pos, in tank order (a faucet pours the first). */
    static java.util.LinkedHashMap<String, Integer> tankContents(ServerLevel level, BlockPos pos) {
        var out = new java.util.LinkedHashMap<String, Integer>();
        for (Direction side : SIDES) {
            var h = level.getCapability(Capabilities.FluidHandler.BLOCK, pos, side);
            if (h == null) continue;
            for (int i = 0; i < h.getTanks(); i++) if (!h.getFluidInTank(i).isEmpty())
                out.merge(net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(h.getFluidInTank(i).getFluid()).toString(), h.getFluidInTank(i).getAmount(), Integer::sum);
            if (!out.isEmpty()) return out;
        }
        return out;
    }

    /** Fill one empty container from the tank at pos: the filled item, or null. With {@code simulate} nothing is drawn. */
    static ItemStack fill(ServerLevel level, BlockPos pos, ItemStack one, boolean simulate) {
        for (Direction side : SIDES) {
            var h = level.getCapability(Capabilities.FluidHandler.BLOCK, pos, side);
            if (h == null) continue;
            var done = net.neoforged.neoforge.fluids.FluidUtil.tryFillContainer(one.copy(), h, Integer.MAX_VALUE, null, !simulate);
            if (done.isSuccess()) return done.getResult();
        }
        return null;
    }

    /** The fluid a carried container holds, or null. */
    static String heldFluid(ItemStack stack) {
        var f = net.neoforged.neoforge.fluids.FluidUtil.getFluidContained(stack.copyWithCount(1)).orElse(null);
        return f == null || f.isEmpty() ? null : net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(f.getFluid()).toString();
    }

    /** Ids of the fluids the tanks at pos hold. */
    static java.util.Set<String> fluids(ServerLevel level, BlockPos pos) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (Direction side : SIDES) {
            var h = level.getCapability(Capabilities.FluidHandler.BLOCK, pos, side);
            if (h == null) continue;
            for (int i = 0; i < h.getTanks(); i++) if (!h.getFluidInTank(i).isEmpty())
                out.add(net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(h.getFluidInTank(i).getFluid()).toString());
        }
        return out;
    }

    /** Empty one bucket (or other fluid container) into the tank at pos: what is left of it, or null if the tank won't take it. */
    static ItemStack pour(ServerLevel level, BlockPos pos, ItemStack one) {
        for (Direction side : SIDES) {
            var h = level.getCapability(Capabilities.FluidHandler.BLOCK, pos, side);
            if (h == null) continue;
            var done = net.neoforged.neoforge.fluids.FluidUtil.tryEmptyContainer(one.copy(), h, Integer.MAX_VALUE, null, true);
            if (done.isSuccess()) return done.getResult();
        }
        return null;
    }

    /** Insert through one particular face, for machines that sort what arrives by where it came from. */
    static int insertThrough(ServerLevel level, BlockPos pos, ItemStack stack, Direction side) {
        IItemHandler h = handler(level, pos, side);
        return h == null ? 0 : stack.getCount() - ItemHandlerHelper.insertItem(h, stack.copy(), false).getCount();
    }

    static java.util.List<String> mods() {
        return net.neoforged.fml.ModList.get().getMods().stream().map(m -> m.getModId() + " " + m.getVersion()).sorted().toList();
    }

    /** Open the companion GUI for a player. */
    static void openGui(net.minecraft.server.level.ServerPlayer p, CompanionEntity c) {
        p.openMenu(new net.minecraft.world.SimpleMenuProvider(
                (id, inv, pl) -> CompanionMenu.server(id, inv, c), c.getName()), buf -> {});
    }

    static boolean modLoaded(String id) { return net.neoforged.fml.ModList.get().isLoaded(id); }
}
