package dev.playertwo.mc;

import appeng.api.config.Actionable;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.GridHelper;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.node.INetworkNode;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.API;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

/**
 * Applied Energistics 2 and Refined Storage networks as storage: standing at an interface or grid, a companion sees,
 * takes from and puts into the whole network, and can ask it to craft. Each mod's classes are only touched if present.
 */
final class Networks {
    private Networks() {}

    /** Blocks that give access to a network, as a player's terminal would. */
    private static boolean isAccess(ServerLevel level, BlockPos pos) {
        var id = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock());
        String path = id.getPath();
        return id.getNamespace().equals("ae2") && path.equals("interface") && ModList.get().isLoaded("ae2")
                || id.getNamespace().equals("refinedstorage") && path.matches("(.*grid|interface)") && ModList.get().isLoaded("refinedstorage");
    }

    private static boolean ae2(ServerLevel level, BlockPos pos) { return BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).getNamespace().equals("ae2"); }

    static boolean at(ServerLevel level, BlockPos pos) { return isAccess(level, pos); }

    static List<ItemStack> contents(ServerLevel level, BlockPos pos) {
        return ae2(level, pos) ? Ae.contents(level, pos) : Rs.contents(level, pos);
    }

    static int insert(ServerLevel level, BlockPos pos, ItemStack stack) {
        return ae2(level, pos) ? Ae.insert(level, pos, stack) : Rs.insert(level, pos, stack);
    }

    static ItemStack extract(ServerLevel level, BlockPos pos, Item item, int max) {
        return ae2(level, pos) ? Ae.extract(level, pos, item, max) : Rs.extract(level, pos, item, max);
    }

    /**
     * An encoded crafting pattern for {@code item}: its crafting recipe written onto a pattern
     * through AE2's own pattern API, the same stack the pattern encoding terminal produces in
     * its GUI (substitutes allowed, so any log encodes the planks pattern). Null where AE2 is
     * absent or no shaped/shapeless crafting recipe makes the item.
     */
    static ItemStack encodeCrafting(ServerLevel level, String item) {
        return ModList.get().isLoaded("ae2") ? Ae.encodeCrafting(level, item) : null;
    }

    /** An encoded processing pattern: {@code inputs} in, {@code output} out, for a provider facing the machine that runs it. */
    static ItemStack encodeProcessing(List<ItemStack> inputs, ItemStack output) {
        return ModList.get().isLoaded("ae2") ? Ae.encodeProcessing(inputs, output) : null;
    }

    /** Fit {@code pattern} into the pattern provider at {@code pos}; false where it took nothing (full, or no provider). */
    static boolean fitPattern(ServerLevel level, BlockPos pos, ItemStack pattern) {
        return ModList.get().isLoaded("ae2") && Ae.fitPattern(level, pos, pattern);
    }

    /** The patterns fitted in the provider at {@code pos}, empty where there is none. */
    static List<ItemStack> patterns(ServerLevel level, BlockPos pos) {
        return ModList.get().isLoaded("ae2") ? Ae.patterns(level, pos) : List.of();
    }

    /** Ask the network's autocrafting for more of an item; true if it has taken the request on. */
    static boolean craft(ServerLevel level, BlockPos pos, Item item, int count, ServerPlayer as) {
        return ae2(level, pos) ? Ae.craft(level, pos, item, count, as) : Rs.craft(level, pos, item, count);
    }

    private static final class Ae {
        private static IGridNode node(ServerLevel level, BlockPos pos) {
            for (Direction side : Direction.values()) {
                IGridNode n = GridHelper.getExposedNode(level, pos, side);
                if (n != null && n.isActive()) return n;
            }
            return null;
        }

        static List<ItemStack> contents(ServerLevel level, BlockPos pos) {
            IGridNode n = node(level, pos);
            if (n == null) return null;
            List<ItemStack> out = new ArrayList<>();
            for (var e : n.getGrid().getStorageService().getInventory().getAvailableStacks())
                if (e.getKey() instanceof AEItemKey key && e.getLongValue() > 0) out.add(key.toStack((int) Math.min(Integer.MAX_VALUE, e.getLongValue())));
            out.add(ItemStack.EMPTY); // there is room until an insert says otherwise
            return out;
        }

        static int insert(ServerLevel level, BlockPos pos, ItemStack stack) {
            IGridNode n = node(level, pos);
            return n == null ? 0 : (int) n.getGrid().getStorageService().getInventory().insert(AEItemKey.of(stack), stack.getCount(), Actionable.MODULATE, IActionSource.empty());
        }

        static ItemStack extract(ServerLevel level, BlockPos pos, Item item, int max) {
            IGridNode n = node(level, pos);
            if (n == null || max <= 0) return ItemStack.EMPTY;
            long got = n.getGrid().getStorageService().getInventory().extract(AEItemKey.of(item), max, Actionable.MODULATE, IActionSource.empty());
            return got <= 0 ? ItemStack.EMPTY : new ItemStack(item, (int) got);
        }

        /** Calculations run on their own thread; one is kept per request until it is ready. */
        private static final java.util.Map<String, Future<ICraftingPlan>> PENDING = new java.util.HashMap<>();

        static boolean craft(ServerLevel level, BlockPos pos, Item item, int count, ServerPlayer as) {
            IGridNode n = node(level, pos);
            if (n == null) return no("no active grid at " + pos.toShortString());
            var service = n.getGrid().getCraftingService();
            AEItemKey key = AEItemKey.of(item);
            if (!service.isCraftable(key)) return no("no pattern for " + item);
            if (service.isRequesting(key)) return true;
            // The calculation finds the network's patterns through the machine named here; with a player alone it finds none.
            IActionSource source = IActionSource.ofPlayer(as, () -> n);
            String id = level.dimension().location() + " " + pos.asLong() + " " + BuiltInRegistries.ITEM.getKey(item);
            Future<ICraftingPlan> plan = PENDING.get(id);
            if (plan == null) {
                PENDING.put(id, service.beginCraftingCalculation(level, () -> source, key, count, CalculationStrategy.REPORT_MISSING_ITEMS));
                return true;
            }
            if (!plan.isDone()) return true;
            PENDING.remove(id);
            try {
                ICraftingPlan ready = plan.get();
                if (!ready.missingItems().isEmpty()) {
                    StringBuilder lacking = new StringBuilder(), held = new StringBuilder();
                    for (var e : ready.missingItems()) lacking.append(' ').append(e.getLongValue()).append('x').append(e.getKey().getId());
                    for (var e : n.getGrid().getStorageService().getCachedInventory()) held.append(' ').append(e.getLongValue()).append('x').append(e.getKey().getId());
                    return no("ingredients are missing for " + item + ": lacking" + lacking + "; the network holds" + held);
                }
                var submitted = service.submitJob(ready, null, null, false, source);
                return submitted.successful() || no("the job was not accepted: " + submitted.errorCode());
            } catch (Exception e) { return no(e.toString()); }
        }

        static ItemStack encodeCrafting(ServerLevel level, String item) {
            net.minecraft.world.item.crafting.CraftingRecipe best = null;
            for (var r : level.getRecipeManager().getAllRecipesFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING)) {
                if (!(r instanceof net.minecraft.world.item.crafting.ShapedRecipe)
                        && !(r instanceof net.minecraft.world.item.crafting.ShapelessRecipe)) continue;
                ItemStack result = r.getResultItem(level.registryAccess());
                if (result.isEmpty() || !BuiltInRegistries.ITEM.getKey(result.getItem()).toString().equals(item)) continue;
                if (r.getIngredients().stream().allMatch(net.minecraft.world.item.crafting.Ingredient::isEmpty)) continue;
                // The recipe named for the item itself wins (oak_planks from a log, not a
                // lookalike), then the shortest id, so the choice is stable run to run.
                if (best == null
                        || (r.getId().toString().equals(item) && !best.getId().toString().equals(item))
                        || (r.getId().toString().equals(item) == best.getId().toString().equals(item)
                                && r.getId().toString().length() < best.getId().toString().length()))
                    best = r;
            }
            if (best == null) return null;
            ItemStack[] grid = new ItemStack[9];
            java.util.Arrays.fill(grid, ItemStack.EMPTY);
            var ingredients = best.getIngredients();
            int width = best instanceof net.minecraft.world.item.crafting.ShapedRecipe shaped ? shaped.getWidth() : 3;
            for (int i = 0; i < ingredients.size() && i < 9; i++) {
                ItemStack[] options = ingredients.get(i).getItems();
                if (options.length == 0) continue;
                ItemStack one = options[0].copy();
                one.setCount(1);
                grid[(i / width) * 3 + (i % width)] = one;
            }
            try {
                ItemStack encoded = PatternDetailsHelper.encodeCraftingPattern(best, grid,
                        best.getResultItem(level.registryAccess()).copy(), true, true);
                if (DebugLog.on()) KnowledgeLoader.LOG.info("AE2 encode crafting pattern for {} from {}: {}",
                        item, best.getId(), encoded);
                return encoded;
            } catch (RuntimeException e) {
                no("encoding a crafting pattern for " + item + " failed: " + e);
                return null;
            }
        }

        static ItemStack encodeProcessing(List<ItemStack> inputs, ItemStack output) {
            try {
                GenericStack[] in = inputs.stream()
                        .map(s -> new GenericStack(AEItemKey.of(s), s.getCount())).toArray(GenericStack[]::new);
                GenericStack[] out = {new GenericStack(AEItemKey.of(output), output.getCount())};
                ItemStack encoded = PatternDetailsHelper.encodeProcessingPattern(in, out);
                if (DebugLog.on()) KnowledgeLoader.LOG.info("AE2 encode processing pattern {} -> {}: {}",
                        inputs, output, encoded);
                return encoded;
            } catch (RuntimeException e) {
                no("encoding a processing pattern for " + output + " failed: " + e);
                return null;
            }
        }

        static boolean fitPattern(ServerLevel level, BlockPos pos, ItemStack pattern) {
            if (!(level.getBlockEntity(pos) instanceof PatternProviderBlockEntity provider)) return false;
            ItemStack rest = provider.getLogic().getPatternInv().addItems(pattern.copy());
            boolean fitted = rest.isEmpty() || rest.getCount() < pattern.getCount();
            if (DebugLog.on()) KnowledgeLoader.LOG.info("AE2 fit pattern {} into provider at {}: {}",
                    pattern, pos.toShortString(), fitted ? "fitted" : "took nothing");
            return fitted;
        }

        static List<ItemStack> patterns(ServerLevel level, BlockPos pos) {
            if (!(level.getBlockEntity(pos) instanceof PatternProviderBlockEntity provider)) return List.of();
            List<ItemStack> out = new ArrayList<>();
            var inv = provider.getLogic().getPatternInv();
            for (int i = 0; i < inv.size(); i++) out.add(inv.getStackInSlot(i).copy());
            return out;
        }

        private static boolean no(String why) {
            if (DebugLog.on()) KnowledgeLoader.LOG.info("AE2 autocraft: {}", why);
            return false;
        }
    }

    private static final class Rs {
        private static INetwork network(ServerLevel level, BlockPos pos) {
            INetworkNode node = API.instance().getNetworkNodeManager(level).getNode(pos);
            INetwork network = node == null ? null : node.getNetwork();
            return network != null && network.canRun() ? network : null;
        }

        static List<ItemStack> contents(ServerLevel level, BlockPos pos) {
            INetwork n = network(level, pos);
            if (n == null) return null;
            List<ItemStack> out = new ArrayList<>();
            for (var e : n.getItemStorageCache().getList().getStacks()) out.add(e.getStack().copy());
            out.add(ItemStack.EMPTY);
            return out;
        }

        static int insert(ServerLevel level, BlockPos pos, ItemStack stack) {
            INetwork n = network(level, pos);
            return n == null ? 0 : stack.getCount() - n.insertItem(stack.copy(), stack.getCount(), Action.PERFORM).getCount();
        }

        static ItemStack extract(ServerLevel level, BlockPos pos, Item item, int max) {
            INetwork n = network(level, pos);
            return n == null || max <= 0 ? ItemStack.EMPTY : n.extractItem(new ItemStack(item), max, Action.PERFORM);
        }

        static boolean craft(ServerLevel level, BlockPos pos, Item item, int count) {
            INetwork n = network(level, pos);
            if (n == null) return false;
            var manager = n.getCraftingManager();
            ItemStack want = new ItemStack(item);
            if (manager.getPattern(want) == null) return false;
            if (manager.getTasks().stream().anyMatch(t -> t.getRequested().getItem() != null && t.getRequested().getItem().is(item))) return true;
            var result = manager.create(want, count);
            if (!result.isOk() || result.getTask() == null) return false;
            manager.start(result.getTask());
            return true;
        }
    }
}
