package dev.playertwo.mc.category.crafting;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Ingredient;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.Compat;
import dev.playertwo.mc.KnowledgeLoader;
import dev.playertwo.mc.RecipeEntry;
import dev.playertwo.mc.category.perception.Recognition;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Crafting owner: hand/menu crafting, smelting, casting, pedestal/ars/mana/drop/
 * transform/apply/polish/tool-station/machine recipes, fuel loading, and refuelling.
 * Extracted from EntityBody with behaviour frozen.
 */
public final class Crafter {
    private static final double REACH_SQ = 3.6 * 3.6;

    private final CompanionEntity me;
    private final CraftingHost host;

    private int stationPhase, stationWait, stationTankSeen;
    private Map<String, net.minecraft.world.item.crafting.Recipe<?>> gameRecipes;
    private int produced;
    private Map<String, Integer> inserted = Map.of();
    private BlockPos casting;
    private int castWait, cast;
    private String pedestalKey;
    private int pedestalWait;
    private String arsKey;
    private int arsWait;
    private int stationOutputBefore;
    private final Set<Integer> stationDropsBefore = new HashSet<>();
    private String manaKey;
    private long manaSeen = -1;
    private int manaIdle, dropTotal;
    private int manaShortCharcoal;
    private final List<ItemEntity> thrown = new ArrayList<>();
    private final Deque<String> toThrow = new ArrayDeque<>();
    private String dropKey;
    private int dropWait;
    private final List<BlockPos> transforming = new ArrayList<>();
    private int transformWait;
    private final Deque<Map.Entry<BlockPos, AdapterRegistry.Refuel>> burners = new ArrayDeque<>();
    private boolean refuelling;
    private int fed;
    private boolean scaffoldCleared;

    public Crafter(CompanionEntity me, CraftingHost host) {
        this.me = me;
        this.host = host;
    }

    public int stationWait() { return stationWait; }

    public Status craft(Recipe recipe, int runs, RecipeSupport support) {
        if (stuckAbort()) return Status.FAILED;
        switch (support.mode()) {
            case HAND: if (handCraft(recipe, runs)) return Status.SUCCESS; fail("I'm missing ingredients for " + recipe.output()); return Status.FAILED;
            case STATION: case STATION_TOOL: case MACHINE: return stationCraft(recipe, runs, support);
            case DROP: return dropCraft(recipe, runs, support);
            case TRANSFORM: return transformCraft(recipe, runs, support);
            case APPLY: return applyCraft(recipe, runs);
            case POLISH: return polishCraft(recipe, runs, support);
            case PEDESTAL: return pedestalCraft(recipe, runs, support);
            case CAST: return castCraft(recipe, runs, support);
            default:
                if (host.warnOnce(support.mode().name())) say("I can't use " + support.station() + " yet.");
                return Status.FAILED;
        }
    }

    public Map<String, Integer> chooseInputs(Recipe r, int runs) {
        // Linked: inputs are inserted in recipe order (a combiner's main input before its
        // extra, or the extra lands in the main slot and the main is then refused).
        Map<String, Integer> inv = inventory(), use = new java.util.LinkedHashMap<>();
        for (Ingredient ing : r.inputs()) {
            // A lens already fitted in the standing ore laser base is the catalyst
            // this recipe wants; it is not carried and not consumed (run 51145586092:
            // the build fitted all six, then coal ore had no feasible plan).
            String fitted = fittedLens(host.station());
            if (fitted != null && ing.alternatives().contains(fitted)) continue;
            List<String> alts = new ArrayList<>(ing.alternatives());
            if (ing.uneven()) {
                // One kind alone, at its own count (one coal coke or four charcoal): the
                // kind held in the greatest surplus over what a run takes.
                String pick = null;
                for (String a : alts) {
                    int need = ing.countFor(a) * runs;
                    if (inv.getOrDefault(a, 0) >= need && (pick == null
                            || inv.getOrDefault(a, 0) - need > inv.getOrDefault(pick, 0) - ing.countFor(pick) * runs)) pick = a;
                }
                if (pick == null) return null;
                int need = ing.countFor(pick) * runs;
                inv.merge(pick, -need, Integer::sum); use.merge(pick, need, Integer::sum);
                continue;
            }
            int need = ing.count() * runs;
            alts.sort(Comparator.comparingInt((String a) -> -inv.getOrDefault(a, 0)));
            for (String a : alts) {
                int take = Math.min(need, inv.getOrDefault(a, 0));
                if (take > 0) { inv.merge(a, -take, Integer::sum); use.merge(a, take, Integer::sum); need -= take; }
                if (need == 0) break;
            }
            if (need > 0) return null;
        }
        return use;
    }

    public boolean handCraft(Recipe r, int runs) {
        Map<String, Integer> use = chooseInputs(r, runs);
        if (use == null) return false;
        int before = count(r.output());
        var game = gameRecipe(r.id());
        boolean done;
        if (game instanceof net.minecraft.world.item.crafting.CraftingRecipe
                || game instanceof net.minecraft.world.item.crafting.SmithingRecipe) {
            done = menuCraft(r, game, runs);
            if (!done) return false; // the real menu refused: never mint around it
        } else if (game != null) {
            // Stonecutting and other single-result types: the recipe's own result stack,
            // components and all, not a plain mint of its id.
            for (var e : use.entrySet()) removeItems(e.getKey(), e.getValue());
            ItemStack result = Compat.result(game, level().getServer());
            if (result.isEmpty()) return false;
            for (int i = 0; i < runs; i++) keepOrDrop(Compat.copyWithCount(result, r.outputCount()));
            done = true;
        } else {
            dbg("handCraft " + r.id() + ": no game recipe object, minting declared output " + r.output());
            for (var e : use.entrySet()) removeItems(e.getKey(), e.getValue());
            giveItem(r.output(), r.outputCount() * runs);
            done = true;
        }
        // The output must land in the inventory, not on the ground behind a full pack:
        // reporting success either way sent the planner gathering the ingredients again
        // while the product sat at the companion's feet (run 50650680575).
        if (done && count(r.output()) - before < r.outputCount() * runs) {
            dbg("crafted " + r.output() + " did not fit in inventory");
            event("craft", "handCraft", "output-dropped", null, r.output());
            return false;
        }
        return done;
    }

    public net.minecraft.world.item.crafting.Recipe<?> gameRecipe(String id) {
        if (gameRecipes == null) {
            gameRecipes = new HashMap<>();
            for (RecipeEntry e : Compat.recipes(level().getServer())) gameRecipes.put(e.id(), e.recipe());
        }
        return gameRecipes.get(id);
    }

    public boolean menuCraft(Recipe r, net.minecraft.world.item.crafting.Recipe<?> game, int runs) {
        // Ingredient slots as alternatives per slot. Smithing (and special crafting)
        // recipes expose no ingredients through the vanilla interface — template/base/
        // addition live in the data file, which is where the core recipe read them
        // from — so those slots come from the core recipe, in menu order.
        List<List<String>> slots = new ArrayList<>();
        for (var ing : game.getIngredients())
            slots.add(ing.isEmpty() ? List.of()
                    : Arrays.stream(ing.getItems()).map(host::qualifiedId).distinct().toList());
        if (slots.stream().allMatch(List::isEmpty)) {
            slots.clear();
            for (Ingredient in : r.inputs())
                for (int i = 0; i < in.count(); i++) slots.add(in.alternatives());
        }
        if (slots.isEmpty()) {
            dbg("menuCraft " + r.id() + ": no ingredient slots from game or core recipe");
            return false;
        }
        for (int run = 0; run < runs; run++) {
            // One actual stack per ingredient slot, chosen against a virtual inventory so
            // two slots never promise the same last item.
            Map<String, Integer> virtual = inventory();
            List<ItemStack> taken = new ArrayList<>();
            for (var alternatives : slots) {
                if (alternatives.isEmpty()) { taken.add(ItemStack.EMPTY); continue; }
                String pick = alternatives.stream()
                        .filter(id -> virtual.getOrDefault(id, 0) > 0)
                        .max(Comparator.comparingInt(id -> virtual.getOrDefault(id, 0))).orElse(null);
                if (pick == null) { taken.forEach(this::keepOrDrop); return false; }
                virtual.merge(pick, -1, Integer::sum);
                var chunks = takeStacks(pick, 1);
                if (chunks.isEmpty()) { taken.forEach(this::keepOrDrop); return false; }
                taken.add(chunks.remove(0));
                chunks.forEach(this::keepOrDrop);
            }
            ItemStack result = assembleInMenu(r, game, taken);
            if (result.isEmpty() || !idOf(result).equals(r.output())) {
                dbg("menuCraft " + r.id() + ": menu assembled " + result + ", inputs handed back");
                taken.forEach(this::keepOrDrop);
                return false;
            }
            // Inputs consumed exactly as the recipe states; crafting remainders come back.
            for (ItemStack in : taken) {
                if (!in.isEmpty() && in.getItem().hasCraftingRemainingItem())
                    keepOrDrop(new ItemStack(in.getItem().getCraftingRemainingItem()));
            }
            // Adapter extra inputs the game recipe does not list are still owed.
            int gameSlots = (int) slots.stream().filter(a -> !a.isEmpty()).count();
            int coreSlots = r.inputs().stream().mapToInt(Ingredient::count).sum();
            if (coreSlots > gameSlots) {
                Map<String, Integer> extra = chooseInputs(r, 1);
                if (extra != null) {
                    for (ItemStack in : taken) if (!in.isEmpty()) extra.merge(qualifiedId(in), -1, Integer::sum);
                    extra.forEach((id, n) -> { if (n > 0) removeItems(id, n); });
                }
            }
            keepOrDrop(result);
        }
        return true;
    }

    public ItemStack assembleInMenu(Recipe r, net.minecraft.world.item.crafting.Recipe<?> game, List<ItemStack> taken) {
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        var access = net.minecraft.world.inventory.ContainerLevelAccess.create(level(), me.blockPosition());
        if (game instanceof net.minecraft.world.item.crafting.SmithingRecipe) {
            var menu = new net.minecraft.world.inventory.SmithingMenu(0, fake.getInventory(), access);
            for (int i = 0; i < taken.size() && i < 3; i++)
                if (!taken.get(i).isEmpty()) menu.getSlot(i).set(Compat.copyWithCount(taken.get(i), 1));
            ItemStack result = menu.getSlot(3).getItem();
            return result.isEmpty() ? ItemStack.EMPTY : result.copy();
        }
        // Crafting grid: shaped recipes state their width; shapeless and custom grids
        // are tried at the width their slot count implies, then full width.
        List<Integer> widths = new ArrayList<>();
        if (game instanceof net.minecraft.world.item.crafting.ShapedRecipe shaped) widths.add(shaped.getWidth());
        else if (taken.size() == 4) widths.add(2);
        if (!widths.contains(3)) widths.add(3);
        for (int width : widths) {
            var menu = new net.minecraft.world.inventory.CraftingMenu(0, fake.getInventory(), access);
            for (int i = 0; i < taken.size(); i++) {
                if (taken.get(i).isEmpty()) continue;
                int cell = (i / width) * 3 + (i % width);
                if (cell >= 9) break;
                menu.getSlot(1 + cell).set(Compat.copyWithCount(taken.get(i), 1));
            }
            ItemStack result = menu.getSlot(0).getItem();
            if (!result.isEmpty() && idOf(result).equals(r.output())) return result.copy();
        }
        return ItemStack.EMPTY;
    }

    public void removeItems(String id, int n) {
        // Qualified identities match only stacks holding that fluid; a plain cell removal
        // likewise never spends a filled one that happens to share the item id.
        for (int i = 0; i < host.invSize() && n > 0; i++) {
            ItemStack s = host.invGet(i);
            if (s.isEmpty() || !qualifiedId(s).equals(id)) continue;
            int t = Math.min(n, s.getCount());
            ItemStack remainder = s.getItem().hasCraftingRemainingItem() ? new ItemStack(s.getItem().getCraftingRemainingItem(), t) : ItemStack.EMPTY;
            s.shrink(t); n -= t;
            if (!remainder.isEmpty()) host.invStow(remainder);
        }
        while (n > 0) {
            ItemStack got = host.invTakePacked(s -> qualifiedId(s).equals(id), n); // the rest comes out of a backpack
            if (got.isEmpty()) break;
            n -= got.getCount();
            if (got.getItem().hasCraftingRemainingItem())
                keepOrDrop(new ItemStack(got.getItem().getCraftingRemainingItem(), got.getCount()));
        }
    }

    public ItemStack stackOf(String id, int n) {
        ItemStack stack = new ItemStack(itemOf(id), n);
        String fluid = dev.playertwo.core.knowledge.Filled.fluid(id);
        return fluid == null ? stack : Compat.withFluid(stack, fluid, level().getServer());
    }

    public void giveItem(String id, int n) { keepOrDrop(stackOf(id, n)); }

    public List<ItemStack> takeStacks(String id, int n) {
        List<ItemStack> out = new ArrayList<>();
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < host.invSize(); i++) {
            ItemStack s = host.invGet(i);
            if (!s.isEmpty() && qualifiedId(s).equals(id)) slots.add(i);
        }
        slots.sort(Comparator.comparingInt(i -> Compat.enchantments(host.invGet(i)).isEmpty() ? 1 : 0));
        for (int i : slots) {
            if (n <= 0) break;
            ItemStack s = host.invGet(i);
            int t = Math.min(n, s.getCount());
            out.add(Compat.copyWithCount(s, t));
            s.shrink(t);
            n -= t;
        }
        while (n > 0) {
            ItemStack got = host.invTakePacked(s -> qualifiedId(s).equals(id), n);
            if (got.isEmpty()) break;
            out.add(got);
            n -= got.getCount();
        }
        return out;
    }

    public Status stationCraft(Recipe r, int runs, RecipeSupport sup) {
        host.setLastStationTick(me.tickCount);
        if (host.station() == null) host.logDebug("craft {} x{} via {} ({})", r.id(), runs, sup.station(), sup.mode());
        Block stationBlock = BuiltInRegistries.BLOCK.get(Compat.id(sup.station()));
        if (host.station() != null && !level().getBlockState(host.station()).is(stationBlock)
                && !sup.station().equals(host.adapters().stationAliases().get(
                        BuiltInRegistries.BLOCK.getKey(level().getBlockState(host.station()).getBlock()).toString())))
            releaseStation(); // still holding a different one
        if (host.station() == null) {
            if (host.hasScaffold() && tearDownScaffold() == Status.RUNNING) { scaffoldCleared = true; return Status.RUNNING; }
            if (scaffoldCleared) {
                if (host.approachDrops()) return Status.RUNNING;
                scaffoldCleared = false;
            }
            host.setStation(findStation(stationBlock));
            // The same station under another block id (an improved blast furnace standing
            // where a blast furnace is wanted) counts, and is worked the same way.
            if (host.station() == null) for (var alias : host.adapters().stationAliases().entrySet()) {
                if (!alias.getValue().equals(sup.station())
                        || !BuiltInRegistries.BLOCK.containsKey(Compat.id(alias.getKey()))) continue;
                host.setStation(findStation(BuiltInRegistries.BLOCK.get(Compat.id(alias.getKey()))));
                if (host.station() != null) break;
            }
            // A standing station's gaps are filled from what is carried; a serving container
            // the recipe names is not a gap that can be left: without it the meal never serves.
            if (host.station() != null && !ensureSetup(r, sup, false)) { releaseStation(); return Status.FAILED; }
            if (host.station() == null) {
                if (count(sup.station()) == 0) { fail("I need a " + sup.station()); return Status.FAILED; }
                var setup = host.adapters().setup(r.type());
                host.setStation(setup == null ? placeStation(stationBlock, sup.station())
                        : placeStationWithSetup(stationBlock, sup.station(), r, sup, setup));
                if (host.station() == null) return host.setupFailed() ? Status.FAILED : makeRoom() ? Status.RUNNING : Status.FAILED;
            }
            stationPhase = 0; stationWait = 0; produced = 0; stationTankSeen = 0;
            host.logDebug("station {} for {} at {}", sup.station(), r.id(), host.station());
        }
        if (skipBlocked(host.station())
                && me.getEyePosition().distanceToSqr(Vec3.atCenterOf(host.station())) > REACH_SQ) {
            // Approach to this station already wedged and was skipped; do not
            // re-approach it unchanged. Release it so the next tick places a
            // carried station (or fails honestly if none is carried).
            releaseStation();
            return Status.RUNNING;
        }
        // Menu-only stations (crafting table, stonecutter, smithing table) have no inventory to
        // insert into: stand at the placed/found station and work the recipe by hand, as a player
        // works its menu. A station with a block entity goes through the machine path below.
        if (stationBlock == net.minecraft.world.level.block.Blocks.CRAFTING_TABLE
                || sup.mode() == RecipeSupport.Mode.STATION && level().getBlockEntity(host.station()) == null) {
            Vec3 at = Vec3.atCenterOf(host.station());
            if (!walkTo(host.station())) return Status.RUNNING;
            me.getLookControl().setLookAt(at.x, at.y, at.z);
            me.swing(InteractionHand.MAIN_HAND);
            if (handCraft(r, runs)) return Status.SUCCESS;
            if (approachMissingInputDrop(r)) return Status.RUNNING;
            fail("I'm missing ingredients for " + r.output()); return Status.FAILED; // the station is packed up shortly after the last use
        }
        BlockEntity be = level().getBlockEntity(host.station());
        if (stationPhase == 0) host.polymorphChoose(be, r.id());
        if (sup.mode() == RecipeSupport.Mode.STATION_TOOL && !(be instanceof AbstractFurnaceBlockEntity)) return toolStationStep(r, runs, sup);
        if (!(be instanceof AbstractFurnaceBlockEntity furnace) || r.inputs().size() != 1) return machineStep(r, runs, sup);
        Vec3 c = Vec3.atCenterOf(host.station());
        if (!walkTo(host.station())) return Status.RUNNING;
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        if (stationPhase == 0) {
            Map<String, Integer> use = chooseInputs(r, runs);
            if (use == null) {
                if (approachMissingInputDrop(r)) return Status.RUNNING;
                releaseStation(); fail("I'm missing ingredients"); return Status.FAILED;
            }
            for (var e : use.entrySet()) {
                removeItems(e.getKey(), e.getValue());
                ItemStack cur = furnace.getItem(0);
                furnace.setItem(0, cur.isEmpty() ? stackOf(e.getKey(), e.getValue())
                        : Compat.copyWithCount(cur, cur.getCount() + e.getValue()));
            }
            if (!loadFuel(furnace, runs, r.output())) { releaseStation(); fail("I've no fuel for the furnace"); return Status.FAILED; }
            stationPhase = 1;
        }
        // Keep the fire lit if a long batch outlasts the first load.
        if (furnace.getItem(1).isEmpty() && !furnace.getItem(0).isEmpty())
            loadFuel(furnace, Math.max(1, furnace.getItem(0).getCount()), r.output());
        ItemStack out = furnace.getItem(2);
        if (!out.isEmpty() && idOf(out).equals(r.output())) {
            int take = out.getCount();
            int before = count(r.output());
            furnace.setItem(2, ItemStack.EMPTY);
            keepOrDrop(out); // the stack as it came out, components and all
            produced += Math.max(0, count(r.output()) - before); // only what actually landed
            if (produced < take) {
                dbg("smelted " + r.output() + " did not fit in inventory");
                event("craft", "stationCraft", "output-dropped", host.station(), r.output());
            }
        }
        if (produced >= runs * r.outputCount() && furnace.getItem(0).isEmpty() && furnace.getItem(2).isEmpty()) {
            // The batch's experience, claimed once as a player taking the whole stack would get it:
            // claimed item by item, a recipe worth a fraction of a point would mostly round away.
            float worth = Compat.furnaceExperience(level(), furnace);
            int points = (int) worth + (worth % 1 != 0 && me.getRandom().nextFloat() < worth % 1 ? 1 : 0);
            dbg("furnace batch worth " + worth + " xp -> " + points);
            if (points > 0) host.gainXp(points, "furnace");
            releaseStation();
            return Status.SUCCESS;
        }
        if (++stationWait > 20 * 15 * Math.max(1, runs) + 400) { releaseStation(); return Status.FAILED; }
        return Status.RUNNING;
    }

    public boolean pour(String bucket, int count) {
        for (int i = 0; i < count; i++) {
            ItemStack left = host.platformPour(level(), host.station(), new ItemStack(itemOf(bucket)));
            if (left == null) return i > 0;
            removeItems(bucket, 1);
            if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
        }
        return true;
    }

    public BlockPos faucetFor(String station) {
        String[] want = station.split("\\|"); // cast|block|fluid, or melt|block
        BlockPos c = me.blockPosition(), best = null;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-10, -4, -10), c.offset(10, 5, 10))) {
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).getPath().endsWith("faucet")) continue;
            if (!host.adapters().stationAlias(BuiltInRegistries.BLOCK.getKey(level().getBlockState(p.below()).getBlock()).toString()).equals(want[1])) continue;
            boolean fed = switch (want[0]) {
                case "melt" -> host.smelteryHasBehind(p);
                case "melter" -> host.smelteryHasBeside(p, host.adapters().melters());
                case "alloyer" -> host.smelteryHasBeside(p, host.adapters().alloyers());
                default -> feeding(p).contains(want[2]);
            };
            if (fed && (best == null || p.distSqr(c) < best.distSqr(c))) best = p.immutable();
        }
        return best;
    }

    public Set<String> feeding(BlockPos faucet) {
        Set<String> out = new HashSet<>();
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values())
            if (d != net.minecraft.core.Direction.DOWN) out.addAll(host.platformFluids(level(), faucet.relative(d)));
        return out;
    }

    public void waitingAt(BlockPos p) { host.setStation(p); host.setLastStationTick(me.tickCount); }

    public static Item item(String id) {
        return BuiltInRegistries.ITEM.get(Compat.id(dev.playertwo.core.knowledge.Filled.base(id)));
    }

    public Status castCraft(Recipe r, int runs, RecipeSupport sup) {
        if (casting == null) {
            BlockPos faucet = faucetFor(sup.station());
            if (faucet == null) { fail("there's no faucet with that fluid over a table nearby"); return Status.FAILED; }
            if (!walkTo(faucet.below())) return Status.RUNNING;
            var pour = host.adapters().pour(r.id());
            if (pour != null) {
                String kind = sup.station().split("\\|")[0];
                Status melted = switch (kind) {
                    case "melter" -> host.smelteryMeltInMelter(faucet, r.id(), pour);
                    case "alloyer" -> host.smelteryAlloyInAlloyer(faucet, r.id(), pour);
                    default -> host.smelteryMelt(faucet, r.id(), pour);
                };
                if (melted != Status.SUCCESS) return melted;
            }
            // what was melted is already in the smeltery; the rest is the cast
            for (Ingredient in : pour == null ? r.inputs() : r.inputs().subList(0, r.inputs().size() - pour.melts().size())) {
                // A cast left in the basin by a failed pour is already set: replanning the
                // same cast must not fail trying to insert a second one.
                var held = host.platformContents(level(), faucet.below());
                if (held != null && held.stream().anyMatch(st -> !st.isEmpty() && in.alternatives().contains(idOf(st)))) continue;
                String id = in.alternatives().stream().filter(a -> count(a) > 0).findFirst().orElse(null);
                if (id == null || host.platformInsert(level(), faucet.below(), new ItemStack(itemOf(id))) == 0) { fail("I couldn't set the cast"); return Status.FAILED; }
                removeItems(id, 1);
            }
            useOn(faucet, "minecraft:air");
            casting = faucet.below(); castWait = 0; cast = 0;
            return Status.RUNNING;
        }
        host.setStation(casting); host.setLastStationTick(me.tickCount);
        var pour = host.adapters().pour(r.id());
        ItemStack out = host.platformExtract(level(), casting, itemOf(r.output()), r.outputCount());
        if (!out.isEmpty()) {
            keepOrDrop(out);
            // a reusable cast stays on the table
            for (Ingredient in : pour == null ? r.inputs() : r.inputs().subList(0, r.inputs().size() - pour.melts().size())) for (String a : in.alternatives()) {
                ItemStack back = host.platformExtract(level(), casting, itemOf(a), 1);
                if (!back.isEmpty()) { keepOrDrop(back); break; }
            }
            casting = null; releaseStation();
            return Status.SUCCESS; // one pour at a time; the brain asks again for the rest
        }
        if (++castWait > 20 * 60) {
            dbg("cast timed out at " + casting.toShortString() + " for " + r.id()
                    + ", basin holds " + host.platformContents(level(), casting)
                    + ", tanks " + host.platformTankContents(level(), casting));
            casting = null; releaseStation(); fail("nothing was cast: is there enough fluid?"); return Status.FAILED;
        }
        return Status.RUNNING;
    }

    public boolean pulse(BlockPos at) {
        for (BlockPos p : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
            BlockState s = level().getBlockState(p);
            boolean lever = s.getBlock() instanceof net.minecraft.world.level.block.LeverBlock;
            if (!lever && !(s.getBlock() instanceof net.minecraft.world.level.block.ButtonBlock)) continue;
            if (lever && s.getValue(net.minecraft.world.level.block.LeverBlock.POWERED)) useOn(p.immutable(), "minecraft:air");
            useOn(p.immutable(), "minecraft:air");
            return true;
        }
        return false;
    }

    public int bloodAltarTier(BlockPos altar) {
        java.util.function.Predicate<BlockPos> rune = q -> BuiltInRegistries.BLOCK.getKey(
                level().getBlockState(q).getBlock()).toString().equals("bloodmagic:blankrune");
        int tier = 1;
        boolean t2 = true;
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
            if ((x != 0 || z != 0) && !rune.test(altar.offset(x, -1, z))) t2 = false;
        if (!t2) return tier;
        tier = 2;
        boolean t3 = true;
        for (int i = -2; i <= 2; i++)
            if (!rune.test(altar.offset(3, -2, i)) || !rune.test(altar.offset(-3, -2, i))
                    || !rune.test(altar.offset(i, -2, 3)) || !rune.test(altar.offset(i, -2, -3))) t3 = false;
        if (!t3) return tier;
        tier = 3;
        boolean t4 = true;
        for (int i = -3; i <= 3; i++)
            if (!rune.test(altar.offset(5, -3, i)) || !rune.test(altar.offset(-5, -3, i))
                    || !rune.test(altar.offset(i, -3, 5)) || !rune.test(altar.offset(i, -3, -5))) t4 = false;
        if (!t4) return tier;
        tier = 4;
        boolean t5 = true;
        for (int i = -6; i <= 6; i++)
            if (!rune.test(altar.offset(8, -4, i)) || !rune.test(altar.offset(-8, -4, i))
                    || !rune.test(altar.offset(i, -4, 8)) || !rune.test(altar.offset(i, -4, -8))) t5 = false;
        return t5 ? 5 : tier;
    }

    public int sourceAt(BlockPos p) {
        String tag = Compat.savedTag(level().getBlockEntity(p));
        var m = java.util.regex.Pattern.compile("[{,]source:(-?\\d+)").matcher(tag);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    public Status arsSupply(Recipe r, RecipeSupport sup, BlockPos at) {
        if (!r.type().startsWith("ars_nouveau:") || r.heat() <= 0) return null;
        int range = sup.station().equals("ars_nouveau:imbuement_chamber") ? 2 : 10;
        BlockPos jar = null; int best = -1;
        for (BlockPos q : BlockPos.betweenClosed(at.offset(-range, -2, -range), at.offset(range, 2, range))) {
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString()
                    .equals("ars_nouveau:source_jar")) continue;
            int have = Math.max(0, sourceAt(q));
            if (have > best) { best = have; jar = q.immutable(); }
        }
        String key = r.id() + "|" + at.toShortString();
        if (jar != null && best >= r.heat()) { arsKey = null; return null; }
        if (!key.equals(arsKey)) { arsKey = key; arsWait = 0; }
        // Place a carried jar/sourcelink where they are missing.
        if (jar == null && count("ars_nouveau:source_jar") > 0) {
            jar = placeBeside(at, "ars_nouveau:source_jar");
            if (jar != null) dbg("ars supply: placed source jar at " + jar.toShortString() + " for " + r.id());
        }
        if (jar == null) {
            arsKey = null;
            fail("that needs " + r.heat() + " source in a jar within " + range + " blocks of the " + sup.station());
            return Status.FAILED;
        }
        List<BlockPos> links = new ArrayList<>();
        for (BlockPos q : BlockPos.betweenClosed(jar.offset(-5, -2, -5), jar.offset(5, 2, 5))) {
            String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString();
            if (id.startsWith("ars_nouveau:") && id.endsWith("_sourcelink")) links.add(q.immutable());
        }
        if (links.isEmpty() && count("ars_nouveau:volcanic_sourcelink") > 0) {
            BlockPos placed = placeBeside(jar, "ars_nouveau:volcanic_sourcelink");
            if (placed != null) { links.add(placed); dbg("ars supply: placed volcanic sourcelink at " + placed.toShortString()); }
        }
        if (links.isEmpty()) {
            arsKey = null;
            fail("the source jar by the " + sup.station() + " holds " + best + " of " + r.heat()
                    + " source and no sourcelink is near it to fill it");
            return Status.FAILED;
        }
        if (arsWait % 100 == 0) {
            String fuel = null;
            for (BlockPos link : links) {
                String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(link).getBlock()).toString();
                List<String> foods = id.contains("mycelial")
                        ? List.of("minecraft:bread", "minecraft:cooked_beef", "minecraft:baked_potato", "minecraft:carrot")
                        : List.of("minecraft:charcoal", "minecraft:coal");
                fuel = foods.stream().filter(f -> count(f) > 0).findFirst().orElse(null);
                if (fuel == null) continue;
                for (int i = 0; i < 4 && count(fuel) > 0; i++) {
                    removeItems(fuel, 1);
                    ItemEntity ie = new ItemEntity(level(), link.getX() + 0.5, link.getY() + 0.5, link.getZ() + 0.5,
                            new ItemStack(itemOf(fuel), 1), 0, 0, 0);
                    ie.setPickUpDelay(32000);
                    level().addFreshEntity(ie);
                }
            }
            dbg("ars supply: jar at " + jar.toShortString() + " holds " + best + "/" + r.heat()
                    + " source for " + r.id() + ", fed " + fuel + " to " + links.size() + " sourcelink(s)");
            if (fuel == null && best <= 0) {
                arsKey = null;
                fail("the source jar holds " + best + " of " + r.heat() + " source and I carry no charcoal or food to feed its sourcelink");
                return Status.FAILED;
            }
        }
        patient();
        if (++arsWait > 20 * 180) {
            arsKey = null;
            fail("source jar only reached " + best + " of " + r.heat() + " source in 180 seconds");
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    public Status pedestalCraft(Recipe r, int runs, RecipeSupport sup) {
        BlockPos at = findStation(BuiltInRegistries.BLOCK.get(Compat.id(sup.station())));
        if (at == null) { fail("I can't see a " + sup.station()); return Status.FAILED; }
        if (!walkTo(at)) return Status.RUNNING;
        host.setStation(at); host.setLastStationTick(me.tickCount);
        String key = r.id() + "|" + at.toShortString();
        if (!key.equals(pedestalKey)) {
            Status supply = arsSupply(r, sup, at);
            if (supply != null) return supply;
        }
        int before = count(r.output());
        ItemStack out = host.platformExtract(level(), at, itemOf(r.output()), r.outputCount());
        if (!key.equals(pedestalKey)) {
            if (!out.isEmpty()) keepOrDrop(out); // left over from earlier
            Block stand = BuiltInRegistries.BLOCK.get(Compat.id(host.adapters().pedestal(r.type())));
            List<BlockPos> stands = new ArrayList<>();
            for (BlockPos p : BlockPos.betweenClosed(at.offset(-6, -2, -6), at.offset(6, 3, 6))) {
                if (!level().getBlockState(p).is(stand)) continue;
                var held = host.platformContents(level(), p);
                if (held == null || held.stream().allMatch(ItemStack::isEmpty)) stands.add(p.immutable());
            }
            // One item to a pedestal; every input but the last, which goes into the station.
            List<String> ring = new ArrayList<>();
            Map<String, Integer> have = inventory();
            String centre = null;
            for (int i = 0; i < r.inputs().size(); i++) {
                Ingredient ing = r.inputs().get(i);
                for (int n = 0; n < ing.count(); n++) {
                    String id = ing.alternatives().stream().filter(a -> have.getOrDefault(a, 0) > 0).findFirst().orElse(null);
                    if (id == null) { releaseStation(); fail("I'm missing ingredients"); return Status.FAILED; }
                    have.merge(id, -1, Integer::sum);
                    if (i == r.inputs().size() - 1) centre = id; else ring.add(id);
                }
            }
            if (stands.size() < ring.size()) { releaseStation(); fail("it needs " + ring.size() + " empty pedestals nearby"); return Status.FAILED; }
            for (int i = 0; i < ring.size(); i++) useOn(stands.get(i), ring.get(i));
            useOn(at, centre);
            if (host.adapters().switched(r.type()) && !pulse(at)) { releaseStation(); fail("it needs a lever or button beside it"); return Status.FAILED; }
            pedestalKey = key; pedestalWait = 0;
            return Status.RUNNING;
        }
        if (!out.isEmpty()) keepOrDrop(out);
        if (count(r.output()) > before) {
            pedestalKey = null; releaseStation();
            return Status.SUCCESS; // one at a time; the brain asks again for the rest
        }
        if (++pedestalWait > 20 * 60) { pedestalKey = null; releaseStation(); fail(sup.station() + " produced nothing: does it need power or a signal?"); return Status.FAILED; }
        return Status.RUNNING;
    }

    public boolean walkToStation() {
        Vec3 c = Vec3.atCenterOf(host.station());
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        // Standing in or on the station itself is not "beside it": a blade-up mechanical saw
        // cuts whoever stands on it, and building one can leave us right there (nightly #87).
        boolean onStation = me.blockPosition().equals(host.station()) || me.blockPosition().below().equals(host.station());
        if (!onStation && me.getEyePosition().distanceToSqr(c) <= REACH_SQ) { me.getNavigation().stop(); return true; }
        double dx = me.getX() - c.x, dz = me.getZ() - c.z;
        if (Math.abs(dx) >= Math.abs(dz)) { dx = Math.signum(dx == 0 ? 1 : dx); dz = 0; }
        else { dz = Math.signum(dz == 0 ? 1 : dz); dx = 0; }
        // Beside-the-station is a goal cell for unified navigation, not a vanilla hop
        // that wedges when the station sits in a cave/wall/water.
        BlockPos beside = new BlockPos((int) Math.floor(c.x + dx * 2), me.getBlockY(), (int) Math.floor(c.z + dz * 2));
        if (me.getNavigation().isDone() && !host.approachActive()) travelNav(beside);
        else if (host.approachActive()) followApproach(beside.above(2));
        return false;
    }

    public boolean walkTo(BlockPos p) {
        Vec3 c = Vec3.atCenterOf(p);
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        // "Within reach of this cell" is gotoWithinReach's whole contract:
        // standable spot, walk/dig/bridge/pillar/swim costed in one plan.
        // walkTo's own vanilla-first-then-adjacent-cell escalation stranded
        // chest fetch underground (segments 51229987772) and left stations
        // just out of reach when moveTo(centre) gave up short (iron segment
        // run 50604823642).
        host.clearEscaping(); // goto owns movement; escape must not override it
        return gotoWithinReach(p);
    }

    public List<BlockPos> stationParts() {
        List<BlockPos> out = new ArrayList<>();
        Block block = level().getBlockState(host.station()).getBlock();
        for (int dx = -2; dx <= 2; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -2; dz <= 2; dz++) {
            BlockPos p = host.station().offset(dx, dy, dz);
            if (level().getBlockState(p).getBlock() == block) out.add(p.immutable());
        }
        out.sort(java.util.Comparator.comparingDouble(p -> p.distSqr(host.station())));
        return out;
    }

    public Object stationInventory(BlockPos part) {
        Object be = level().getBlockEntity(part);
        if (be == null) return null;
        // The inventory may sit on the block entity itself or on a state object it holds
        // (IE's multiblock logic/state split: getHelper().getState().inventory).
        List<Object> holders = new ArrayList<>(List.of(be));
        try {
            var getHelper = be.getClass().getMethod("getHelper");
            getHelper.setAccessible(true);
            Object helper = getHelper.invoke(be);
            if (helper != null) {
                var getState = helper.getClass().getMethod("getState");
                getState.setAccessible(true);
                Object state = getState.invoke(helper);
                if (state != null) holders.add(state);
            }
        } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
        } catch (RuntimeException e) {
            logUnexpectedOnce("stationInventory.getHelper", e);
        }
        for (String getter : List.of("getState", "getLogic")) {
            try {
                Object held = be.getClass().getMethod(getter).invoke(be);
                if (held != null) holders.add(held);
            } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
            } catch (RuntimeException e) {
                logUnexpectedOnce("stationInventory." + getter, e);
            }
        }
        for (Object holder : holders)
            for (Class<?> c = holder.getClass(); c != null; c = c.getSuperclass()) {
                for (String method : List.of("getInventory", "getItemHandler")) {
                    try {
                        var m = c.getDeclaredMethod(method);
                        m.setAccessible(true);
                        Object inv = m.invoke(holder);
                        if (inv != null && hasSlots(inv)) return inv;
                    } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                    } catch (RuntimeException e) {
                        logUnexpectedOnce("stationInventory." + method, e);
                    }
                }
                for (String field : List.of("inventory", "itemHandler", "items")) {
                    try {
                        var f = c.getDeclaredField(field);
                        f.setAccessible(true);
                        Object inv = f.get(holder);
                        if (inv != null && hasSlots(inv)) return inv;
                    } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                    } catch (RuntimeException e) {
                        logUnexpectedOnce("stationInventory.field." + field, e);
                    }
                }
            }
        return null;
    }

    public static boolean hasSlots(Object inv) {
        // getSlots alone is not proof of an item handler: Create's saw inventory returns the
        // list of its slots, and treating that as a count crashed the server (nightly #88).
        try { return inv.getClass().getMethod("getSlots").getReturnType() == int.class; }
        catch (NoSuchMethodException e) { return false; }
    }

    public static int slotsOf(Object inv) {
        try {
            Object n = inv.getClass().getMethod("getSlots").invoke(inv);
            return n instanceof Number num ? num.intValue() : 0;
        } catch (ReflectiveOperationException | RuntimeException e) { return 0; }
    }

    public int insertManual(ItemStack give) {
        String seen = "no inventory found";
        for (BlockPos part : stationParts()) {
            Object inv = stationInventory(part);
            if (inv == null) continue;
            seen = inv.getClass().getName() + " slots=" + slotsOf(inv);
            for (int slot = 0; slot < slotsOf(inv); slot++) {
                try {
                    var valid = inv.getClass().getMethod("isItemValid", int.class, ItemStack.class);
                    if (!(boolean) valid.invoke(inv, slot, give)) continue;
                    ItemStack left = (ItemStack) inv.getClass()
                            .getMethod("insertItem", int.class, ItemStack.class, boolean.class)
                            .invoke(inv, slot, give.copy(), false);
                    int in = give.getCount() - left.getCount();
                    if (in > 0) return in;
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    logUnexpectedOnce("insertManual", e);
                }
            }
        }
        dbg("manual insert of " + idOf(give) + " refused: " + seen);
        return 0;
    }

    public ItemStack extractManual(String id, int max) {
        for (BlockPos part : stationParts()) {
            Object inv = stationInventory(part);
            if (inv == null) continue;
            for (int slot = 0; slot < slotsOf(inv); slot++) {
                try {
                    ItemStack inSlot = (ItemStack) inv.getClass().getMethod("getStackInSlot", int.class).invoke(inv, slot);
                    if (inSlot.isEmpty() || !idOf(inSlot).equals(id)) continue;
                    ItemStack out = (ItemStack) inv.getClass()
                            .getMethod("extractItem", int.class, int.class, boolean.class)
                            .invoke(inv, slot, max, false);
                    if (!out.isEmpty()) return out;
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    logUnexpectedOnce("extractManual", e);
                }
            }
        }
        return ItemStack.EMPTY;
    }

    public int insertStation(ItemStack give) {
        for (BlockPos part : stationParts()) {
            int in = host.platformInsert(level(), part, give);
            if (in > 0) return in;
        }
        int manual = insertManual(give);
        if (manual > 0) return manual;
        if (!(level().getBlockEntity(host.station()) instanceof net.minecraft.world.Container box)) return 0;
        for (int i = 0; i < box.getContainerSize(); i++) {
            if (!box.getItem(i).isEmpty() || !box.canPlaceItem(i, give)) continue;
            box.setItem(i, give.copy()); box.setChanged();
            return give.getCount();
        }
        // Some stations refuse both routes for a legitimate input (Tech Reborn's iron alloy furnace
        // takes neither its second alloy input through item storage nor canPlaceItem): as a last
        // resort put it in the first empty slot, inputs coming first in these inventories.
        for (int i = 0; i < box.getContainerSize(); i++) {
            if (!box.getItem(i).isEmpty()) continue;
            box.setItem(i, give.copy()); box.setChanged();
            return give.getCount();
        }
        return 0;
    }

    public ItemStack extractStation(String id, int max) {
        // The slurry chain's crystals come out of the crystallizer east of the washer,
        // not out of the dissolution chamber the ore went into.
        if (BuiltInRegistries.BLOCK.getKey(level().getBlockState(host.station()).getBlock()).toString()
                .equals("mekanism:chemical_dissolution_chamber")) {
            BlockPos crystallizer = nearbyBlock("mekanism:chemical_crystallizer", 8);
            if (crystallizer != null) {
                ItemStack out = host.platformExtract(level(), crystallizer, itemOf(id), max);
                if (!out.isEmpty()) return out;
            }
        }
        // A qualified identity (a diesel cell) must come out as that fluid, not whichever
        // cell the storage hands over first; plain identities keep the plain route, and a
        // plain cell extraction likewise skips filled cells sharing the item id.
        boolean qualified = dev.playertwo.core.knowledge.Filled.isQualified(id);
        ItemStack template = null;
        if (qualified) {
            template = Compat.withFluid(new ItemStack(itemOf(dev.playertwo.core.knowledge.Filled.base(id))),
                    dev.playertwo.core.knowledge.Filled.fluid(id), level().getServer());
        }
        for (BlockPos part : stationParts()) {
            if (level().getBlockEntity(part) instanceof net.minecraft.world.Container box)
                for (int i = 0; i < box.getContainerSize(); i++) {
                    ItemStack s = box.getItem(i);
                    if (s.isEmpty() || !qualifiedId(s).equals(id)) continue;
                    ItemStack taken = box.removeItem(i, max); box.setChanged();
                    return taken;
                }
            ItemStack out = qualified ? host.platformExtractMatching(level(), part, template, max)
                    : host.platformExtract(level(), part, itemOf(id), max);
            if (!out.isEmpty() && qualifiedId(out).equals(id)) return out;
            if (!out.isEmpty()) {
                // Plain route handed over a filled variant: put it back rather than
                // counting the wrong fluid as the result.
                host.platformInsert(level(), part, out);
            }
        }
        return qualified ? ItemStack.EMPTY : extractManual(id, max);
    }

    public void drainCreosote() {
        if (host.station() == null || count("minecraft:bucket") == 0) return;
        String block = BuiltInRegistries.BLOCK.getKey(level().getBlockState(host.station()).getBlock()).toString();
        if (!block.equals("immersiveengineering:coke_oven")) return;
        for (BlockPos part : stationParts()) {
            int amount = host.platformTankContents(level(), part).getOrDefault("immersiveengineering:creosote", 0);
            if (amount < 1000) continue;
            ItemStack filled = host.platformFill(level(), part, new ItemStack(itemOf("minecraft:bucket")), false);
            if (filled == null || filled.isEmpty()) continue;
            removeItems("minecraft:bucket", 1);
            giveItem(idOf(filled), filled.getCount());
            dbg("creosote auto-bucketed at " + part.toShortString() + ": tank had " + amount
                    + " mB, now " + host.platformTankContents(level(), part));
            return;
        }
    }

    public boolean feedBlaze(Recipe r) {
        if (r.heat() <= 0 || !(r.type().equals("create:mixing") || r.type().equals("create:compacting"))) return true;
        BlockPos below = host.station().below();
        String block = BuiltInRegistries.BLOCK.getKey(level().getBlockState(below).getBlock()).toString();
        if (!block.equals("create:blaze_burner")) {
            fail("that recipe needs " + (r.heat() >= 2 ? "superheated" : "heated")
                    + " mixing: a blaze burner under the basin, not " + block);
            return false;
        }
        String state = level().getBlockState(below).toString();
        int have = state.contains("blaze=seething") ? 2 : state.contains("blaze=kindling") ? 1 : 0;
        dbg("blaze check for " + r.id() + ": needs heat " + r.heat() + ", burner " + state);
        if (have >= r.heat()) return true;
        List<String> fuels = r.heat() >= 2 ? List.of("create:blaze_cake")
                : List.of("minecraft:charcoal", "minecraft:coal", "create:blaze_cake");
        String fuel = fuels.stream().filter(f -> count(f) > 0).findFirst().orElse(null);
        if (fuel == null) {
            fail("that recipe needs " + (r.heat() >= 2 ? "a blaze cake to superheat" : "coal or charcoal to heat")
                    + " the blaze burner under the basin");
            return false;
        }
        int before = count(fuel);
        useOn(below, fuel, net.minecraft.core.Direction.WEST);
        dbg("blaze burner under basin fed " + fuel + " for heat " + r.heat() + " (" + r.id()
                + "): " + before + " -> " + count(fuel) + ", state " + level().getBlockState(below));
        return count(fuel) < before;
    }

    public int feedOxidizer(String item, int n) {
        // Every oxidizer standing nearby, a stack each: the injection chain runs two in
        // parallel because one oxidizes a salt in about five seconds.
        int total = 0;
        boolean any = false;
        for (BlockPos q : BlockPos.betweenClosed(host.station().offset(-12, -2, -12), host.station().offset(12, 2, 12))) {
            if (!level().hasChunkAt(q)) continue;
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString()
                    .equals("mekanism:chemical_oxidizer")) continue;
            any = true;
            if (total >= n) continue;
            int in = host.platformInsert(level(), q, new ItemStack(itemOf(item), Math.min(n - total, 64)));
            if (in > 0) {
                removeItems(item, in);
                total += in;
                dbg("fed " + in + " " + item + " to the chemical oxidizer at " + q.toShortString());
            }
        }
        return any ? total : -1;
    }

    public void topUpGasSupply(Recipe r) {
        if (count("minecraft:water_bucket") > 0) {
            for (String consumer : List.of("mekanism:electrolytic_separator", "mekanism:chemical_washer")) {
                BlockPos at = nearbyBlock(consumer, 12);
                if (at == null) continue;
                int have = host.platformTankContents(level(), at).getOrDefault("minecraft:water", 0);
                if (have >= 1000) continue;
                ItemStack left = host.platformPour(level(), at, new ItemStack(itemOf("minecraft:water_bucket")));
                if (left == null) continue;
                removeItems("minecraft:water_bucket", 1);
                if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
                dbg("topped up the " + consumer + " at " + at.toShortString() + " with a water bucket, tanks "
                        + host.platformTankContents(level(), at));
            }
        }
        if (r.type().equals("mekanism:injecting") && count("mekanism:salt") > 0) {
            boolean low = false;
            for (BlockPos q : BlockPos.betweenClosed(host.station().offset(-12, -2, -12), host.station().offset(12, 2, 12))) {
                if (!level().hasChunkAt(q)) continue;
                if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString()
                        .equals("mekanism:chemical_oxidizer")) continue;
                var contents = host.platformContents(level(), q);
                int held = contents == null ? 0 : contents.stream()
                        .filter(st -> !st.isEmpty() && idOf(st).equals("mekanism:salt")).mapToInt(ItemStack::getCount).sum();
                if (held < 16) low = true;
            }
            if (low) feedOxidizer("mekanism:salt", count("mekanism:salt"));
        }
    }

    public boolean configureIndustrialForegoing(Recipe r, RecipeSupport sup) {
        String stationId = sup.station();
        if (!stationId.startsWith("industrialforegoing:")) return true;
        var be = level().getBlockEntity(host.station());
        if (be == null) return true;
        try {
            switch (stationId) {
                case "industrialforegoing:material_stonework_factory" -> {
                    String generator;
                    int[] actions;
                    if (r.id().startsWith("industrialforegoing:stonework_generate/")) {
                        generator = r.id(); actions = new int[] {4, 4, 4, 4};
                    } else if (r.id().equals("playertwo:stonework/cobblestone_smelt")) {
                        generator = "industrialforegoing:stonework_generate/cobblestone";
                        actions = new int[] {0, 4, 4, 4};
                    } else if (r.id().equals("industrialforegoing:crusher/cobble_gravel")) {
                        generator = "industrialforegoing:stonework_generate/cobblestone";
                        actions = new int[] {1, 4, 4, 4};
                    } else if (r.id().equals("industrialforegoing:crusher/gravel_sand")) {
                        generator = "industrialforegoing:stonework_generate/cobblestone";
                        actions = new int[] {1, 1, 4, 4};
                    } else {
                        fail("I don't know how to set the stonework factory for " + r.output());
                        return false;
                    }
                    setField(be, "generatorRecipe", generator);
                    String[] slots = {"firstRecipeId", "secondRecipeId", "thirdRecipeId", "fourthRecipeId"};
                    for (int i = 0; i < slots.length; i++) setField(be, slots[i], actions[i]);
                    dbg("stonework factory at " + host.station().toShortString() + " set to " + generator
                            + " actions " + java.util.Arrays.toString(actions) + " for " + r.id());
                }
                case "industrialforegoing:ore_laser_base" -> {
                    // Depth where the wanted ore carries real weight in its rarity table
                    // (the lens in the recipe adds its catalyst weight on top). Biome
                    // gates stay the world's: emerald wants windswept hills, quartz,
                    // glowstone and ancient debris want the nether.
                    int depth = switch (r.output()) {
                        case "minecraft:coal_ore" -> 100; // coal rarity depth 5-132; 100 excludes redstone/diamond (depth_max 16)
                        case "minecraft:diamond_ore", "minecraft:redstone_ore",
                             "minecraft:lapis_ore", "minecraft:raw_gold" -> 10;
                        case "minecraft:emerald_ore" -> 20;
                        case "minecraft:nether_quartz_ore", "minecraft:glowstone" -> 50;
                        case "minecraft:ancient_debris" -> 10;
                        default -> 10;
                    };
                    setField(be, "miningDepth", depth);
                    dumpBeFields("ore laser", host.station());
                    dbg("ore laser base at " + host.station().toShortString() + " mining depth " + depth
                            + " for " + r.output() + " (weighted by biome and depth, lens biased)");
                }
                case "industrialforegoing:dye_mixer" -> {
                    // DyeColor ids: white 0, orange 1, magenta 2, light blue 3, yellow 4,
                    // lime 5, pink 6, gray 7, light gray 8, cyan 9, purple 10, blue 11,
                    // brown 12, green 13, red 14, black 15.
                    int dye = switch (r.output()) {
                        case "minecraft:white_dye" -> 0;
                        default -> -1;
                    };
                    if (dye < 0) { fail("I don't know how to set the dye mixer for " + r.output()); return false; }
                    setField(be, "dye", dye);
                    dbg("dye mixer at " + host.station().toShortString() + " set to dye " + dye + " for " + r.output());
                }
                default -> { return true; }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            dbg("configuring " + stationId + " for " + r.id() + " failed: " + e
                    + " be=" + Compat.saved(be));
            fail("the " + stationId + " would not take its setting for " + r.output());
            return false;
        }
        return true;
    }

    public Status machineStep(Recipe r, int runs, RecipeSupport sup) {
        if (!walkToStation()) return Status.RUNNING;
        if (stationPhase == 0) {
            var setup = activeSetup(r);
            if (setup != null && setup.chargeSeconds() > 0 && !host.setupPlaced().isEmpty()) {
                // Pre-charge before inputs go in. Where the setup states an energy level,
                // the wait ends when the station holds it -- a supply that fills the
                // buffer outright (a 1.21.1 creative panel) is not made to sit out the
                // whole charge time a slow one needs (8192/t on 1.20.1).
                long energy = setup.chargeEnergy() > 0 ? stationEnergy() : -1;
                if (++stationWait <= 20 * setup.chargeSeconds()
                        && (setup.chargeEnergy() <= 0 || energy < setup.chargeEnergy())) {
                    logCharge(sup, setup);
                    return Status.RUNNING;
                }
                dbg("pre-charge for " + sup.station() + " done after " + stationWait / 20
                        + "s, station energy " + energy
                        + (setup.chargeEnergy() > 0 ? " of " + setup.chargeEnergy() + " wanted" : ""));
            }
            stationWait = 0;
            // Improved blast furnace preheaters: say whether they hold power, so a steel
            // run that is not sped up shows why (no dynamo fuel / wrong face) in the log.
            if (BuiltInRegistries.BLOCK.getKey(level().getBlockState(host.station()).getBlock()).toString()
                    .equals("immersiveengineering:advanced_blast_furnace"))
                for (BlockPos q : BlockPos.betweenClosed(host.station().offset(-3, -1, -3), host.station().offset(3, 2, 3)))
                    if (BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString()
                            .equals("immersiveengineering:blastfurnace_preheater"))
                        dbg("preheater at " + q.toShortString() + " " + level().getBlockState(q)
                                + " holds " + Compat.savedTag(level().getBlockEntity(q)));
            // An alchemy table runs on the soul network its orb is bound to, at the orb's tier:
            // an unbound or too-weak orb (or none) will never start, so say so at once instead
            // of waiting out the station timeout with the inputs inside.
            if (sup.station().equals("bloodmagic:alchemytable")) {
                ItemStack orb = alchemyOrb();
                if (orb.isEmpty()) { releaseStation(); fail("the alchemy table needs a blood orb in it"); return Status.FAILED; }
                if (!orbBound(orb)) {
                    releaseStation();
                    fail("the blood orb isn't bound: right-click it yourself first, I can't bind it for you");
                    return Status.FAILED;
                }
                if (r.heat() > 0 && orbTier(idOf(orb)) < r.heat()) {
                    releaseStation();
                    fail("that needs a tier " + r.heat() + " blood orb in the alchemy table, this one is tier " + orbTier(idOf(orb)));
                    return Status.FAILED;
                }
                dbg("alchemy table orb " + idOf(orb) + " bound, tier " + orbTier(idOf(orb)) + " for " + r.id());
            }
            if (!configureIndustrialForegoing(r, sup)) { releaseStation(); return Status.FAILED; }
            if (!feedBlaze(r)) { releaseStation(); return Status.FAILED; }
            Map<String, Integer> use = chooseInputs(r, runs);
            if (use == null) { releaseStation(); fail("I'm missing ingredients"); return Status.FAILED; }
            // A bucket recipe (lava out of a superheated basin, creosote out of a coke oven)
            // keeps its empty bucket in hand: the tank fills it once a bucket's worth stands
            // there, and the item the runs also made comes out as a byproduct.
            boolean bucketOut = r.output().endsWith("_bucket") && use.containsKey("minecraft:bucket");
            inserted = new HashMap<>(use);
            if (bucketOut) inserted.remove("minecraft:bucket");
            stationOutputBefore = count(r.output());
            // Output drops already lying beside the station are not this run's result.
            stationDropsBefore.clear();
            for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class,
                    new net.minecraft.world.phys.AABB(host.station()).inflate(3.0, 2.0, 3.0),
                    e -> e.isAlive() && e.getItem().is(itemOf(r.output()))))
                stationDropsBefore.add(ie.getId());
            // A blade-up saw with several cutting recipes for one input picks one at random
            // unless its filter names the wanted output: andesite alloy cut unfiltered came
            // out as scaffolding, not shafts (nightly #88 proof run 50753725963). The filter
            // sample is not consumed, as when a player clicks the filter slot, so set it
            // whether or not a sample happens to be carried.
            if (sup.station().equals("create:mechanical_saw")) {
                try {
                    var be = level().getBlockEntity(host.station());
                    var field = be.getClass().getDeclaredField("filtering");
                    field.setAccessible(true);
                    Object filtering = field.get(be);
                    Object set = filtering.getClass().getMethod("setFilter", ItemStack.class)
                            .invoke(filtering, new ItemStack(itemOf(r.output())));
                    dbg("saw filter set to " + r.output() + ": " + set);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    dbg("saw filter not set: " + e);
                }
            }
            // A shaped station (the rolling machine) reads a 3x3 grid: one piece per cell
            // in pattern order, a stack per cell for several runs. Offered as plain stacks
            // the machine holds the right items in the wrong slots and never starts.
            boolean gridDone = false;
            if (!r.grid().isEmpty() && level().getBlockEntity(host.station()) instanceof net.minecraft.world.Container box) {
                gridDone = true;
                for (int cell = 0; cell < r.grid().size() && cell < box.getContainerSize(); cell++) {
                    int ing = r.grid().get(cell);
                    if (ing < 0 || !box.getItem(cell).isEmpty()) continue;
                    String pick = r.inputs().get(ing).alternatives().stream()
                            .filter(a -> count(a) >= runs).findFirst().orElse(null);
                    if (pick == null) { fail("I'm missing ingredients for the " + sup.station() + " grid"); releaseStation(); return Status.FAILED; }
                    var chunks = takeStacks(pick, runs);
                    if (chunks.isEmpty()) { fail("I'm missing ingredients for the " + sup.station() + " grid"); releaseStation(); return Status.FAILED; }
                    box.setItem(cell, chunks.remove(0));
                    chunks.forEach(this::keepOrDrop);
                }
                box.setChanged();
            }
            for (var e : gridDone ? java.util.Set.<Map.Entry<String, Integer>>of() : use.entrySet()) {
                if (bucketOut && e.getKey().equals("minecraft:bucket")) continue; // held for the tank
                if (e.getKey().endsWith("_bucket") && pour(e.getKey(), e.getValue())) continue;
                // Gas-chain feedstock goes to the oxidizer beside the station, not into
                // the station: salt becomes the brine behind hydrogen chloride, sulfur
                // dust the sulfur dioxide behind sulfuric acid. Only the first stack
                // fits; the rest tops up while the station waits.
                if ((r.type().equals("mekanism:injecting") && e.getKey().equals("mekanism:salt"))
                        || (r.type().equals("mekanism:slurry_chain") && e.getKey().equals("mekanism:dust_sulfur"))) {
                    int fed = feedOxidizer(e.getKey(), e.getValue());
                    if (fed < 0) { fail("no chemical oxidizer standing nearby to feed " + e.getKey() + " to"); releaseStation(); return Status.FAILED; }
                    if (fed == 0) { fail("the chemical oxidizer took no " + e.getKey()); releaseStation(); return Status.FAILED; }
                    continue;
                }
                ItemStack give = stackOf(e.getKey(), e.getValue());
                // Mekanism takes the infusion from below; offered elsewhere first, redstone would be burnt as power.
                int in = host.isChemical(r.type(), e.getKey()) ? host.platformInsertThrough(level(), host.station(), give, net.minecraft.core.Direction.DOWN) : 0;
                if (in > 0) removeItems(e.getKey(), in);
                else if (!sup.station().equals("create:depot") && !sup.station().equals("create:basin")) {
                    // The carried stacks themselves go in, data and all (a filled cell is
                    // not an empty one); whatever the station refuses comes back.
                    for (ItemStack chunk : takeStacks(e.getKey(), e.getValue())) {
                        int put = insertStation(chunk);
                        in += put;
                        if (put < chunk.getCount()) keepOrDrop(Compat.copyWithCount(chunk, chunk.getCount() - put));
                    }
                }
                // A basin is loaded by throwing ingredients in, as a player does: offered through
                // its item handler they can land in slots the machine above never reads, and a
                // right-click with a block ingredient just places the block.
                if (in == 0 && sup.station().equals("create:basin")) {
                    for (int i = 0; i < e.getValue() && count(e.getKey()) > 0; i++) {
                        removeItems(e.getKey(), 1);
                        ItemEntity ie = new ItemEntity(level(), host.station().getX() + 0.5, host.station().getY() + 1.1, host.station().getZ() + 0.5, stackOf(e.getKey(), 1), 0, 0, 0);
                        ie.setPickUpDelay(32000);
                        level().addFreshEntity(ie);
                        in++;
                    }
                }
                // A campfire takes no inserted items at all, and a depot's press only works on what was
                // set on it by hand: those go on one piece per click.
                if (in == 0 && (level().getBlockState(host.station()).is(net.minecraft.world.level.block.Blocks.CAMPFIRE)
                        || level().getBlockState(host.station()).is(net.minecraft.world.level.block.Blocks.SOUL_CAMPFIRE)
                        || sup.station().equals("create:depot"))) {
                    for (int i = 0; i < e.getValue(); i++) {
                        int before = count(e.getKey());
                        useOn(host.station(), e.getKey()); // takes the piece out of our inventory itself
                        if (count(e.getKey()) < before) in++;
                    }
                }
                // A laser lens lives in the base's augment slot, which refuses the item
                // handler: fit it the install way, and set the mining depth for the ore.
                if (in == 0 && e.getKey().startsWith("industrialforegoing:laser_lens")) {
                    if (putIntoComponent(host.station(), "lens", new ItemStack(itemOf(e.getKey())))) { removeItems(e.getKey(), Math.max(1, host.lastComponentFitted())); in = 1; }
                    else if (installInto(host.station(), List.of(List.of(e.getKey())), sup.station(), true, true, List.of(), false)) in = 1;
                    // Mining depth is set per output in configureIndustrialForegoing;
                    // overriding it here to 10 put coal back in redstone's depth band.
                    dbg("ore laser base at " + host.station().toShortString() + " holds "
                            + host.platformContents(level(), host.station()) + " tag=" + Compat.savedTag(level().getBlockEntity(host.station())));
                }
                if (in < e.getValue()) { fail(sup.station() + " took only " + in + " of " + e.getValue() + " " + e.getKey()); releaseStation(); return Status.FAILED; }
            }
            for (String fuel : sup.fuel()) {
                int n = Math.min(count(fuel), Math.max(1, (int) Math.ceil(runs / sup.fuelPer(fuel))));
                if (n <= 0) continue;
                int slot = host.adapters().fuelSlot(r.type());
                if (slot >= 0 && level().getBlockEntity(host.station()) instanceof net.minecraft.world.Container box && slot < box.getContainerSize()) {
                    if (box.getItem(slot).isEmpty()) { box.setItem(slot, new ItemStack(itemOf(fuel), n)); box.setChanged(); removeItems(fuel, n); }
                } else removeItems(fuel, insertStation(new ItemStack(itemOf(fuel), n)));
                break;
            }
            stationPhase = 1;
        }
        // Completion follows the main result; every further result is drained with it
        // below, so an order for a further result (sulfuric acid cells) is satisfied by
        // the same run that makes the main one (diesel).
        int perRun = r.outputCount();
        int want = perRun * runs - produced;
        // Fill the held bucket from the station's tank once it holds a bucket's worth.
        if (want > 0 && r.output().endsWith("_bucket") && count("minecraft:bucket") > 0) {
            for (BlockPos part : stationParts()) {
                ItemStack filled = host.platformFill(level(), part, new ItemStack(itemOf("minecraft:bucket")), false);
                if (filled == null || filled.isEmpty() || !idOf(filled).equals(r.output())) continue;
                removeItems("minecraft:bucket", 1);
                keepOrDrop(filled);
                produced += filled.getCount();
                stationWait = 0;
                dbg("filled " + r.output() + " at " + part.toShortString()
                        + ", tank now " + host.platformTankContents(level(), part));
                break;
            }
        }
        // Fluid building up in the tank is progress too (a superheated basin makes lava
        // 50 mB at a time toward a bucket): don't judge the station dead mid-fill.
        if (r.output().endsWith("_bucket")) {
            int tank = 0;
            for (BlockPos part : stationParts())
                for (int amount : host.platformTankContents(level(), part).values()) tank += amount;
            if (tank > stationTankSeen) { stationTankSeen = tank; stationWait = 0; }
        }
        ItemStack out = extractStation(r.output(), want);
        // The stack as it came out, data and all: a filled cell out of a machine is not an empty one.
        if (!out.isEmpty()) { produced += out.getCount(); keepOrDrop(out); stationWait = 0; }
        // Some stations eject the result as a drop instead of holding it (a campfire): picked up counts too.
        int carried = count(r.output()) - stationOutputBefore;
        if (carried > produced) { produced = Math.min(carried, perRun * runs); stationWait = 0; }
        // A campfire pops the finished food out beside itself, up to a few blocks from where we
        // stand waiting: walk-over pickup never reaches it, so the step timed out after 60 s with
        // the food on the ground (nightly run 50903663031, all four loaders; three scenarios then
        // passed only by picking it up incidentally while reclaiming the campfire, neoforge's
        // drop was missed entirely and it went hunting cows). Take the ejected result from beside
        // the station, as dropCraft does for stations fed by throwing.
        if (produced < perRun * runs
                && (level().getBlockState(host.station()).is(net.minecraft.world.level.block.Blocks.CAMPFIRE)
                || level().getBlockState(host.station()).is(net.minecraft.world.level.block.Blocks.SOUL_CAMPFIRE))) {
            var box = new net.minecraft.world.phys.AABB(host.station()).inflate(3.0, 2.0, 3.0);
            for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, box,
                    e -> e.isAlive() && e.getItem().is(itemOf(r.output())) && !stationDropsBefore.contains(e.getId()))) {
                int take = Math.min(ie.getItem().getCount(), perRun * runs - produced);
                if (take <= 0) break;
                keepOrDrop(Compat.copyWithCount(ie.getItem(), take));
                produced += take;
                stationWait = 0;
                dbg("campfire ejected " + take + " " + r.output() + " at " + ie.blockPosition().toShortString() + ", taken");
                if (take >= ie.getItem().getCount()) ie.discard();
                else ie.setItem(Compat.copyWithCount(ie.getItem(), ie.getItem().getCount() - take));
            }
        }
        // Each serving consumes its container, so a multi-run batch needs the next one put
        // in once the last meal came out; without it the next meal waits in the pot unserved.
        var heldNow = host.platformContents(level(), host.station());
        boolean mealWaiting = heldNow != null && heldNow.stream().anyMatch(s -> !s.isEmpty() && idOf(s).equals(r.output()));
        if (!r.container().isEmpty() && !mealWaiting && produced < perRun * runs && me.tickCount % 20 == 0) {
            var setup = host.adapters().setup(r.type());
            if (setup != null) for (var group : setup.install()) {
                if (!group.contains("$container")) continue;
                var evict = group.stream().filter(i -> !i.equals("$container") && !r.container().contains(i)).toList();
                if (!installInto(host.station(), List.of(r.container()), sup.station(), false, true, evict, true)) {
                    releaseStation(); return Status.FAILED;
                }
            }
        }
        if (produced >= perRun * runs) {
            if (sup.mode() == RecipeSupport.Mode.MACHINE) inserted.forEach((id, n) -> { ItemStack back = extractStation(id, n); if (!back.isEmpty()) keepOrDrop(back); });
            // Every further result comes out too (the tower's sulfuric acid and glyceryl
            // beside its diesel), as do byproducts (slag), or they fill the station and
            // stop it. Drain each kind fully: a second output can sit in more than one slot.
            for (Ingredient extra : r.extraOutputs())
                for (String made : extra.alternatives())
                    for (int i = 0; i < 8; i++) {
                        ItemStack extraOut = extractStation(made, 64);
                        if (extraOut.isEmpty()) break;
                        keepOrDrop(extraOut);
                    }
            for (String by : sup.byproducts())
                for (int i = 0; i < 8; i++) {
                    ItemStack byOut = extractStation(by, 64);
                    if (byOut.isEmpty()) break;
                    keepOrDrop(byOut);
                }
            drainCreosote();
            releaseStation(); return Status.SUCCESS;
        }
        var active = activeSetup(r);
        logCharge(sup, active);
        // A minimal generator feeding a hungry machine is slow, not broken: give a built setup longer.
        // Top its fuel up from what is carried while waiting: the setup's first load covers a
        // short run, and a long one (a blast furnace at 128/t) burns through it many times over.
        if (stationWait % 200 == 1 && !host.adapters().supply(r.type()).isEmpty()) topUpGasSupply(r);
        // A gas chain fails in its supply machines, not in the station: dump their tanks
        // while waiting so a stall names the empty link instead of being guessed at.
        if (stationWait == 1 && !host.adapters().supply(r.type()).isEmpty()) {
            for (BlockPos q : BlockPos.betweenClosed(host.station().offset(-6, -1, -2), host.station().offset(13, 3, 9))) {
                if (!level().hasChunkAt(q)) continue;
                var state = level().getBlockState(q);
                String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                if (id.startsWith("mekanism:") || id.contains("energy_cell"))
                    dbg("layout " + q.toShortString() + " " + state);
            }
        }
        if (stationWait % 600 == 1 && !host.adapters().supply(r.type()).isEmpty()) {
            dbg("waiting on " + sup.station() + " at " + host.station().toShortString() + " holds "
                    + host.platformContents(level(), host.station()) + " be=" + Compat.saved(level().getBlockEntity(host.station())));
            for (BlockPos q : BlockPos.betweenClosed(host.station().offset(-6, -1, -2), host.station().offset(13, 3, 9))) {
                if (!level().hasChunkAt(q)) continue;
                String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString();
                if (id.startsWith("mekanism:") && !id.contains("cable") && !id.contains("tube") && !id.contains("pipe"))
                    dbg("supply " + id + " at " + q.toShortString()
                            + " be=" + Compat.saved(level().getBlockEntity(q)));
            }
        }
        if (stationWait % 600 == 1 && active != null) {
            host.logInfo("waiting on {} state {}", sup.station(),
                    Compat.savedTag(level().getBlockEntity(host.station())));
            for (var place : active.place()) {
                if (place.fuel().isEmpty()) continue;
                for (var cell : place.at()) {
                    BlockPos p = setupCell(host.station(), cell);
                    if (!host.setupPlaced().contains(p)) continue;
                    String fuel = place.fuel().stream().filter(f -> count(f) > 0).findFirst().orElse(null);
                    if (fuel != null) removeItems(fuel, host.platformInsert(level(), p,
                            new ItemStack(itemOf(fuel), Math.min(place.fuelCount(), count(fuel)))));
                }
            }
        }
        // Industrial Foregoing chains fail in a neighbour (extractor, pipe, generator),
        // not the station: dump the whole setup while waiting (latex line run
        // 50947177491: unit energy full, latex 0, pipe connections all zero, and no
        // extractor state in the log to say why).
        if (stationWait % 600 == 1 && sup.station().startsWith("industrialforegoing:")) {
            for (BlockPos q : BlockPos.betweenClosed(host.station().offset(-6, -1, -3), host.station().offset(3, 2, 3))) {
                if (!level().hasChunkAt(q) || level().getBlockEntity(q) == null) continue;
                String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock()).toString();
                if (id.startsWith("industrialforegoing:") || id.contains("mechanical_pipe"))
                    dbg("if-wait " + id + " at " + q.toShortString() + " " + level().getBlockState(q)
                            + " tanks=" + host.platformTankContents(level(), q)
                            + " be=" + Compat.saved(level().getBlockEntity(q)));
            }
        }
        // Heat runs out mid-batch (80 s a charcoal): top the burner up from carried fuel.
        if (stationWait % 200 == 1 && r.heat() > 0) feedBlaze(r);
        int waitSeconds = active != null ? Math.max(sup.waitSeconds(), 240) : sup.waitSeconds();
        if (++stationWait > 20 * waitSeconds) {
            dbg(sup.station() + " at " + host.station().toShortString() + " holds " + host.platformContents(level(), host.station())
                    + " be=" + Compat.saved(level().getBlockEntity(host.station()))
                    + " above=" + level().getBlockState(host.station().above(2)) + " "
                    + Compat.saved(level().getBlockEntity(host.station().above(2))));
            // A supplied station (oxygen tube, power cable) fails in its neighbours, not in
            // itself: dump them too, so the cause is in the log instead of guessed at.
            for (var dir : net.minecraft.core.Direction.values()) {
                BlockPos n = host.station().relative(dir);
                if (level().getBlockEntity(n) != null)
                    dbg("neighbour " + dir + " " + n.toShortString() + " "
                            + BuiltInRegistries.BLOCK.getKey(level().getBlockState(n).getBlock())
                            + " be=" + Compat.saved(level().getBlockEntity(n)));
            }
            fail(sup.station() + " produced nothing in " + waitSeconds + " seconds: is it powered?");
            releaseStation(); return Status.FAILED;
        }
        return Status.RUNNING;
    }

    public int manaCharcoalNeeded() { return manaShortCharcoal; }

    public long manaAt(BlockPos at) {
        String tag = Compat.savedTag(level().getBlockEntity(at));
        var m = java.util.regex.Pattern.compile("[{,]mana:(-?\\d+)").matcher(tag);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    public long poolMana(BlockPos at, int r) {
        long total = 0;
        for (BlockPos q : BlockPos.betweenClosed(at.offset(-r, -3, -r), at.offset(r, 3, r)))
            if (level().hasChunkAt(q) && BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock())
                    .toString().equals("botania:mana_pool"))
                total += Math.max(0, manaAt(q));
        return total;
    }

    public List<BlockPos> endoflamesNear(BlockPos at) {
        List<BlockPos> out = new ArrayList<>();
        for (BlockPos q : BlockPos.betweenClosed(at.offset(-16, -3, -16), at.offset(16, 3, 16)))
            if (level().hasChunkAt(q) && BuiltInRegistries.BLOCK.getKey(level().getBlockState(q).getBlock())
                    .toString().equals("botania:endoflame"))
                out.add(q.immutable());
        return out;
    }

    public void feedEndoflames(List<BlockPos> flowers) {
        String fuel = count("minecraft:charcoal") > 0 ? "minecraft:charcoal"
                : count("minecraft:coal") > 0 ? "minecraft:coal" : null;
        if (fuel == null) return;
        int fed = 0;
        for (BlockPos f : flowers) {
            if (count(fuel) == 0) break;
            long queued = level().getEntitiesOfClass(ItemEntity.class,
                    new net.minecraft.world.phys.AABB(f).inflate(1.5),
                    e -> e.isAlive() && (idOf(e.getItem()).equals("minecraft:charcoal")
                            || idOf(e.getItem()).equals("minecraft:coal"))).size();
            if (queued >= 2) continue;
            removeItems(fuel, 1);
            ItemEntity ie = new ItemEntity(level(), f.getX() + 0.5, f.getY() + 0.5, f.getZ() + 0.5,
                    new ItemStack(itemOf(fuel), 1), 0, 0, 0);
            ie.setPickUpDelay(32000);
            level().addFreshEntity(ie);
            fed++;
        }
        if (fed > 0) dbg("mana feed: drop-fed " + fed + " " + fuel + " to endoflames, "
                + count(fuel) + " carried left");
    }

    public Status manaPreWait(Recipe r, RecipeSupport sup, BlockPos at) {
        boolean terra = sup.station().equals("botania:terra_plate");
        boolean alfheim = sup.station().equals("botania:alfheim_portal");
        if (!terra && !alfheim) return null;
        // Pool/flowers scans are thousands of blocks: once a second is plenty for mana.
        if ((sup.station() + "|" + at.toShortString()).equals(manaKey) && me.tickCount % 20 != 0) {
            host.setStation(at); host.setLastStationTick(me.tickCount); patient();
            return Status.RUNNING;
        }
        long need = terra ? dev.playertwo.core.blueprint.Blueprints.TERRASTEEL_MANA
                : portalOpen(at) ? dev.playertwo.core.blueprint.Blueprints.ALFHEIM_TRADE_MANA
                : dev.playertwo.core.blueprint.Blueprints.ALFHEIM_OPEN_MANA;
        long have = poolMana(at, terra ? 12 : 6);
        if (have >= need) { manaKey = null; manaShortCharcoal = 0; return null; }
        // No endoflames nearby is not a reason to throw the inputs at a dry pool (they
        // despawn with the mana they drew lost): wait for generation from wherever it
        // comes, and fail with the shortfall in charcoal so the brain can resupply.
        List<BlockPos> flowers = endoflamesNear(at);
        String key = sup.station() + "|" + at.toShortString();
        if (!key.equals(manaKey)) { manaKey = key; manaSeen = -1; manaIdle = 0; }
        host.setStation(at); host.setLastStationTick(me.tickCount); patient();
        if (have > manaSeen) { manaSeen = have; manaIdle = 0; } else { manaSeen = Math.min(manaSeen, have); manaIdle++; }
        if (me.tickCount % 600 == 0) feedEndoflames(flowers);
        if (manaIdle % 30 == 1)
            dbg("mana wait " + r.id() + ": pools hold " + have + " of " + need + " mana, "
                    + flowers.size() + " endoflames (~"
                    + dev.playertwo.core.blueprint.Blueprints.manaPerSecond(flowers.size()) + " mana/s, ~"
                    + dev.playertwo.core.blueprint.Blueprints.manaSeconds(need - have, flowers.size())
                    + "s to go), " + (count("minecraft:charcoal") + count("minecraft:coal"))
                    + " fuel carried, about "
                    + dev.playertwo.core.blueprint.Blueprints.charcoalForMana(need - have)
                    + " more charcoal to burn");
        if (manaIdle > 90) { // checks are a second apart
            manaKey = null;
            manaShortCharcoal = dev.playertwo.core.blueprint.Blueprints.charcoalForMana(need - have);
            fail("the mana pools hold " + have + " of the " + need + " mana " + r.output()
                    + " needs, and generation has stopped: about " + manaShortCharcoal
                    + " more charcoal to burn in endoflames");
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    public Status dropCraft(Recipe r, int runs, RecipeSupport sup) {
        Block block = BuiltInRegistries.BLOCK.get(Compat.id(sup.station()));
        BlockPos at = findStation(block);
        if (at == null) { dbg("drop craft: no " + sup.station() + " found from " + me.blockPosition().toShortString() + " skipped=" + host.skipUntilSize()); fail("I can't see a " + sup.station()); return Status.FAILED; }
        // Wait on the pool from where the build left us if that is already near: walking to
        // the station first can wedge the companion in the alfheim generation gap (pool rim
        // underfoot, pylon at head height) with the wait never starting.
        if (me.blockPosition().distSqr(at) <= 16 * 16) {
            Status manaWait = manaPreWait(r, sup, at);
            if (manaWait != null) return manaWait;
        }
        if (!walkTo(at)) return Status.RUNNING;
        Status manaWait = manaPreWait(r, sup, at);
        if (manaWait != null) return manaWait;
        // Crushing wheels crush in the gap between the pair, not on top of either wheel:
        // inputs are thrown into the empty cell between two wheels two apart.
        BlockPos dropAt = at;
        if (sup.station().equals("create:crushing_wheel")) {
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos other = at.relative(dir, 2);
                if (level().getBlockState(other).is(block)) { dropAt = at.relative(dir); break; }
            }
            if (dropAt.equals(at)) { fail("the crushing wheel needs its pair, one block apart and counter-rotating"); return Status.FAILED; }
        }
        String key = r.id() + "|" + at.toShortString();
        if (!key.equals(dropKey)) {
            String chosen = host.adapters().chosen(r.type());
            if (chosen != null && !r.id().equals(Compat.savedString(level().getBlockEntity(at), chosen))) {
                // picking costs the player's experience, so it stays their choice
                fail("pick " + itemOf(r.output()).getDescription().getString() + " on the " + block.getName().getString() + " first, then ask me again");
                return Status.FAILED;
            }
            Map<String, Integer> use = chooseInputs(r, 1);
            if (use == null) return Status.FAILED;
            dropKey = key; dropWait = 0; dropTotal = 0; manaSeen = -1; produced = 0; thrown.clear(); toThrow.clear();
            // A petal apothecary only works filled with water.
            if (sup.station().contains("apothecary") && count("minecraft:water_bucket") > 0) useOn(at, "minecraft:water_bucket");
            // the adapter's extra inputs (listed last) must land last
            for (var in : r.inputs()) for (String a : in.alternatives()) if (use.getOrDefault(a, 0) > 0) { for (int i = 0; i < in.count(); i++) toThrow.add(a); break; }
        }
        host.setStation(at); host.setLastStationTick(me.tickCount); patient(); // waiting on a station isn't being stuck
        boolean finisher = !sup.requires().isEmpty(); // a wand click ends it; its reagent goes in after a pause
        if (!toThrow.isEmpty()) {
            if (me.tickCount % 10 != 0 || finisher && toThrow.size() == 1 && ++dropWait < 20) return Status.RUNNING;
            String id = toThrow.poll();
            if (count(id) == 0) { dropKey = null; return Status.FAILED; }
            removeItems(id, 1);
            ItemEntity ie = new ItemEntity(level(), dropAt.getX() + 0.5, dropAt.getY() + 1.1, dropAt.getZ() + 0.5, stackOf(id, 1), 0, 0, 0);
            ie.setPickUpDelay(32000); // ours must not pick them straight back up
            level().addFreshEntity(ie);
            thrown.add(ie);
            me.swing(InteractionHand.MAIN_HAND);
            return Status.RUNNING;
        }
        // We can't tell how much mana it holds, so just keep trying the wand now and then.
        if (finisher && me.tickCount % 40 == 0) sup.requires().stream().filter(w -> count(w) > 0).findFirst().ifPresent(w -> useOn(at, w));
        var box = new net.minecraft.world.phys.AABB(dropAt).inflate(3.0);
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, box, e -> e.isAlive() && e.getItem().is(itemOf(r.output())) && !thrown.contains(e))) {
            produced += ie.getItem().getCount();
            keepOrDrop(ie.getItem());
            ie.discard();
        }
        if (produced >= r.outputCount()) {
            dropKey = null;
            return count(r.output()) >= r.outputCount() * runs ? Status.SUCCESS : Status.RUNNING; // next run
        }
        // A Botania station fed by its own endoflames is slow, not broken: keep the flowers
        // fed from carried charcoal while waiting (a dear rune outlasts the build's drop-feed),
        // and let mana actually arriving reset the no-progress clock. The absolute cap keeps
        // a station that generates forever without crafting from waiting forever.
        if (sup.station().startsWith("botania:")) {
            if (me.tickCount % 600 == 0) feedEndoflames(endoflamesNear(at));
            if (me.tickCount % 20 == 0) {
                long mana = Math.max(0, manaAt(at)) + poolMana(at, 12);
                if (mana > manaSeen) { manaSeen = mana; dropWait = 0; }
            }
        }
        if (++dropWait > 20 * 90 || ++dropTotal > 20 * 3600) {
            dbg("drop craft " + r.id() + " at " + dropAt.toShortString() + " gap=" + level().getBlockState(dropAt)
                    + " be=" + Compat.saved(level().getBlockEntity(at))
                    + " west=" + Compat.saved(level().getBlockEntity(dropAt.west()))
                    + " east=" + Compat.saved(level().getBlockEntity(dropAt.east()))
                    + " timed out; thrown=" + thrown.stream().map(e -> e.isAlive() ? e.getItem() + "@" + e.blockPosition().toShortString() : "gone").toList());
            thrown.forEach(e -> { if (e.isAlive()) e.setPickUpDelay(0); });
            dropKey = null;
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    public Status transformCraft(Recipe r, int runs, RecipeSupport sup) {
        BlockPos at = findStation(BuiltInRegistries.BLOCK.get(Compat.id(sup.station())));
        if (at == null) return Status.FAILED;
        if (!walkTo(at)) return Status.RUNNING;
        host.setStation(at); host.setLastStationTick(me.tickCount);
        transforming.removeIf(p -> level().getBlockState(p).isAir());
        for (BlockPos p : transforming) {
            if (!BuiltInRegistries.BLOCK.getKey(level().getBlockState(p).getBlock()).toString().equals(r.output())) continue;
            level().destroyBlock(p, false);
            giveItem(r.output(), 1);
            transforming.remove(p);
            transformWait = 0;
            return count(r.output()) >= runs ? Status.SUCCESS : Status.RUNNING;
        }
        if (count(r.output()) >= runs) return Status.SUCCESS;
        if (me.tickCount % 10 == 0 && count(r.output()) + transforming.size() < runs) {
            Map<String, Integer> use = chooseInputs(r, 1);
            String id = use == null ? null : use.keySet().iterator().next();
            if (id != null && itemOf(id) instanceof net.minecraft.world.item.BlockItem bi) {
                for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                    BlockPos p = at.offset(dx, 0, dz);
                    if (p.equals(at) || !level().getBlockState(p).isAir() || p.equals(me.blockPosition()) || !mayChange(p)) continue;
                    level().setBlock(p, bi.getBlock().defaultBlockState(), 3);
                    removeItems(id, 1);
                    transforming.add(p.immutable());
                    return Status.RUNNING;
                }
            } else if (transforming.isEmpty()) return Status.FAILED;
        }
        if (++transformWait > 20 * 240) { transforming.forEach(p -> level().destroyBlock(p, true)); transforming.clear(); return Status.FAILED; }
        return Status.RUNNING;
    }

    public Status refuel() {
        if (stuckAbort() && !burners.isEmpty()) burners.poll(); // can't get to this one
        if (!refuelling) {
            refuelling = true; fed = 0; burners.clear();
            Map<Block, dev.playertwo.core.adapter.AdapterRegistry.Refuel> known = new HashMap<>();
            for (var f : host.adapters().refuels()) if (BuiltInRegistries.BLOCK.containsKey(Compat.id(f.block()))) known.put(BuiltInRegistries.BLOCK.get(Compat.id(f.block())), f);
            BlockPos c = me.blockPosition();
            int seen = 0;
            if (!known.isEmpty()) for (BlockPos p : BlockPos.betweenClosed(c.offset(-16, -5, -16), c.offset(16, 6, 16))) {
                var f = known.get(level().getBlockState(p).getBlock());
                if (f != null) {
                    seen++;
                    if (visible(p)) burners.add(Map.entry(p.immutable(), f));
                    else dbg("refuel scan: " + f.block() + " at " + p.toShortString() + " not visible");
                }
            }
            dbg("refuel scan: " + known.size() + " known kinds, " + seen + " present, "
                    + burners.size() + " visible, at " + c.toShortString());
        }
        var next = burners.peek();
        if (next == null) {
            Status tanks = host.smelteryRefuel();
            if (tanks == Status.RUNNING) return Status.RUNNING;
            refuelling = false;
            return fed > 0 || tanks == Status.SUCCESS ? Status.SUCCESS : Status.FAILED;
        }
        if (!walkTo(next.getKey())) return Status.RUNNING;
        var f = next.getValue();
        String fuel = f.fuel().stream().filter(i -> count(i) > 0 && host.prefAllowed(i)).findFirst().orElse(null);
        burners.poll();
        if (fuel == null) return Status.RUNNING;
        BlockPos at = next.getKey();
        int before = count(fuel);
        switch (f.how()) {
            case "insert" -> {
                int in = host.platformInsert(level(), at, new ItemStack(itemOf(fuel), Math.min(16, before)));
                if (in > 0) removeItems(fuel, in);
                else {
                    // A fluid-burning generator takes the bucket's contents, not the bucket.
                    ItemStack left = host.platformPour(level(), at, new ItemStack(itemOf(fuel)));
                    if (left != null) {
                        removeItems(fuel, 1);
                        if (!left.isEmpty()) giveItem(idOf(left), left.getCount());
                    }
                }
            }
            case "use" -> useOn(at, fuel, net.minecraft.core.Direction.WEST); // fed from the side, as a player clicks it
            default -> { // drop one beside it
                removeItems(fuel, 1);
                ItemEntity ie = new ItemEntity(level(), at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5, new ItemStack(itemOf(fuel), 1), 0, 0, 0);
                // A slow consumer (volcanic sourcelink, endoflame) takes one piece at a time
                // over tens of seconds; a short delay lets us pick the rest straight back up
                // while standing at the station, starving it (source-setup arena: 1 of 5
                // charcoal burnt, 4 re-collected). Same guard as drop crafts above.
                ie.setPickUpDelay(32000);
                level().addFreshEntity(ie);
            }
        }
        dbg("refuel " + at.toShortString() + " with " + fuel + ": " + before + " -> " + count(fuel) + ", holds " + host.platformContents(level(), at));
        if (count(fuel) < before) fed++;
        return Status.RUNNING;
    }

    public Status applyCraft(Recipe r, int runs) {
        if (r.inputs().size() != 2) return Status.FAILED;
        Map<String, Integer> use = chooseInputs(r, 1);
        if (use == null) return Status.FAILED;
        String base = null, applied = null;
        for (String a : r.inputs().get(0).alternatives()) if (use.containsKey(a)) base = a;
        for (String a : r.inputs().get(1).alternatives()) if (use.containsKey(a)) applied = a;
        if (base == null || applied == null || !(itemOf(base) instanceof net.minecraft.world.item.BlockItem bi)) return Status.FAILED;
        BlockPos at = placeStation(bi.getBlock(), base);
        if (at == null) return makeRoom() ? Status.RUNNING : Status.FAILED;
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        ItemStack hand = new ItemStack(itemOf(applied));
        fake.setItemInHand(InteractionHand.MAIN_HAND, hand);
        fake.gameMode.useItemOn(fake, level(), hand, InteractionHand.MAIN_HAND,
                new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(at).add(0, 0.5, 0), net.minecraft.core.Direction.UP, at, false));
        me.swing(InteractionHand.MAIN_HAND);
        boolean worked = BuiltInRegistries.BLOCK.getKey(level().getBlockState(at).getBlock()).toString().equals(r.output());
        if (worked) { removeItems(applied, 1); host.removePlacedStation(at); level().destroyBlock(at, false); giveItem(r.output(), 1); }
        else { host.removePlacedStation(at); level().destroyBlock(at, false); giveItem(base, 1); }
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        if (!worked) return Status.FAILED;
        return count(r.output()) >= r.outputCount() * runs ? Status.SUCCESS : Status.RUNNING;
    }

    public Status polishCraft(Recipe r, int runs, RecipeSupport sup) {
        Map<String, Integer> use = chooseInputs(r, 1);
        String tool = sup.requires().stream().filter(t -> count(t) > 0).findFirst().orElse(null);
        if (use == null || tool == null) return Status.FAILED;
        String input = use.keySet().iterator().next();
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        fake.getInventory().clearContent();
        ItemStack paper = new ItemStack(itemOf(tool));
        var inputChunks = takeStacks(input, 1);
        if (inputChunks.isEmpty()) return Status.FAILED;
        ItemStack inputStack = inputChunks.remove(0);
        inputChunks.forEach(this::keepOrDrop);
        fake.setItemInHand(InteractionHand.OFF_HAND, inputStack);
        fake.setItemInHand(InteractionHand.MAIN_HAND, paper);
        paper.use(level(), fake, InteractionHand.MAIN_HAND);
        ItemStack held = fake.getItemInHand(InteractionHand.MAIN_HAND);
        held.finishUsingItem(level(), fake);
        me.swing(InteractionHand.MAIN_HAND);
        List<ItemStack> madeStacks = new ArrayList<>();
        int made = 0;
        for (int i = 0; i < fake.getInventory().getContainerSize(); i++) {
            ItemStack st = fake.getInventory().getItem(i);
            if (!st.isEmpty() && idOf(st).equals(r.output())) { madeStacks.add(st.copy()); made += st.getCount(); }
        }
        fake.getInventory().clearContent();
        if (made == 0) { keepOrDrop(inputStack); return Status.FAILED; }
        madeStacks.forEach(this::keepOrDrop);
        return count(r.output()) >= r.outputCount() * runs ? Status.SUCCESS : Status.RUNNING;
    }

    public Status toolStationStep(Recipe r, int runs, RecipeSupport sup) {
        Vec3 c = Vec3.atCenterOf(host.station());
        if (!walkTo(host.station())) return Status.RUNNING;
        me.getLookControl().setLookAt(c.x, c.y, c.z);
        int done = stationPhase;
        if (done >= runs) { releaseStation(); return Status.SUCCESS; }
        if (stationWait++ > 40 + 40 * runs) { releaseStation(); return Status.FAILED; }
        ItemStack tool = ItemStack.EMPTY;
        for (String t : sup.requires()) {
            int at = host.invFind(s -> idOf(s).equals(t));
            if (at >= 0) tool = host.invGet(at);
            if (!tool.isEmpty()) break;
        }
        Map<String, Integer> use = chooseInputs(r, 1);
        if (tool.isEmpty() || use == null) { releaseStation(); return Status.FAILED; }
        int before = count(r.output());
        ServerPlayer fake = fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        var hit = new net.minecraft.world.phys.BlockHitResult(c.add(0, 0.5, 0), net.minecraft.core.Direction.UP, host.station(), false);
        for (var e : use.entrySet()) {
            var chunks = takeStacks(e.getKey(), e.getValue());
            if (chunks.isEmpty()) { releaseStation(); return Status.FAILED; }
            ItemStack in = chunks.remove(0);
            chunks.forEach(this::keepOrDrop);
            fake.setItemInHand(InteractionHand.MAIN_HAND, in);
            fake.gameMode.useItemOn(fake, level(), in, InteractionHand.MAIN_HAND, hit);
            if (!fake.getItemInHand(InteractionHand.MAIN_HAND).isEmpty()) keepOrDrop(fake.getItemInHand(InteractionHand.MAIN_HAND)); // board refused it
        }
        fake.setItemInHand(InteractionHand.MAIN_HAND, tool);
        me.swing(InteractionHand.MAIN_HAND);
        fake.gameMode.useItemOn(fake, level(), tool, InteractionHand.MAIN_HAND, hit);
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        absorbFresh(new net.minecraft.world.phys.AABB(host.station()).inflate(2.5));
        if (count(r.output()) > before) stationPhase++; // nothing produced (wrong tool for this recipe): retry until the timeout
        return Status.RUNNING;
    }

    /** Whether {@code s} is an expendable fuel item (never a station, tool, equipment, container, or output). */
    private boolean isExpendableFuel(ItemStack s, String id, String avoid) {
        if (s.isEmpty() || id.equals(avoid) || !host.prefAllowed(id)) return false;
        if (s.isDamageableItem() || KnowledgeLoader.TOOLS.kindOf(id) != null) return false;
        var adapters = host.adapters();
        if (adapters.stations().contains(id) || adapters.standingStations().contains(id)) return false;
        if (s.getItem() instanceof net.minecraft.world.item.BlockItem bi
                && bi.getBlock() instanceof net.minecraft.world.level.block.EntityBlock) return false;
        return true;
    }

    public boolean loadFuel(AbstractFurnaceBlockEntity furnace, int runs, String avoid) {
        Map<String, Integer> reserved = host.reservedItemsForFuel();
        int best = -1; int bestTime = 0; int bestExpendable = 0;
        for (int i = 0; i < host.invSize(); i++) {
            ItemStack s = host.invGet(i);
            String id = idOf(s);
            if (!isExpendableFuel(s, id, avoid)) continue;
            int expendable = count(id) - reserved.getOrDefault(id, 0);
            if (expendable <= 0) continue;
            int t = AbstractFurnaceBlockEntity.getFuel().getOrDefault(s.getItem(), 0);
            if (t > bestTime) { bestTime = t; best = i; bestExpendable = expendable; }
        }
        if (best < 0) return false;
        ItemStack fuel = host.invGet(best);
        int n = Math.min(Math.min(fuel.getCount(), bestExpendable), Math.max(1, (int) Math.ceil(runs * 200.0 / bestTime)));
        if (n <= 0) return false;
        dbg("furnace fuel: " + idOf(fuel) + " x" + n + " (burn=" + bestTime + "t) for " + avoid);
        furnace.setItem(1, Compat.copyWithCount(fuel, n));
        fuel.shrink(n);
        return true;
    }

    public long stationEnergy() {
        String tag = Compat.savedTag(level().getBlockEntity(host.station()));
        // PowerAcceptor:{energy:19997952L} in the saved tag (run 50911754285 dump).
        var m = java.util.regex.Pattern.compile("[{,][Ee]nergy:(-?\\d+)").matcher(tag);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    // --- Host forwarding helpers ---
    private ServerLevel level() { return host.level(); }
    private ServerPlayer fakePlayer() { return host.fakePlayer(); }
    private boolean mayChange(BlockPos p) { return host.mayChange(p); }
    private void say(String message) { host.say(message); }
    private void fail(String why) { host.fail(why); }
    private void dbg(String line) { host.dbg(line); }
    private void event(String subsystem, String caller, String action, BlockPos at, String reason) {
        host.event(subsystem, caller, action, at, reason);
    }
    private void dumpBeFields(String label, BlockPos cell) { host.dumpBeFields(label, cell); }
    private void logCharge(RecipeSupport sup, AdapterRegistry.Setup setup) { host.logCharge(sup, setup); }
    private int count(String item) { return host.count(item); }
    private Map<String, Integer> inventory() { return host.inventory(); }
    private void logUnexpectedOnce(String site, RuntimeException e) {
        if (host.warnOnce("crafter.reflect." + site))
            host.logDebug("unexpected reflection error at {}: {}", site, e.toString());
    }

    /** Walk to and physically pick up dropped recipe ingredients instead of vacuuming them. */
    private boolean approachMissingInputDrop(Recipe r) {
        for (Ingredient ing : r.inputs()) {
            for (String id : ing.alternatives()) {
                if (host.approachDrop(id, 12.0)) return true;
            }
        }
        return false;
    }

    private void keepOrDrop(ItemStack stack) { host.keepOrDrop(stack); }
    private boolean visible(BlockPos p) { return host.visible(p); }
    private BlockPos nearbyBlock(String id, int r) { return host.nearbyBlock(id, r); }
    private static String idOf(ItemStack s) { return Recognition.idOf(s); }
    private static Item itemOf(String id) { return Recognition.itemOf(id); }
    private boolean portalOpen(BlockPos at) { return Recognition.portalOpen(level(), at); }
    private String qualifiedId(ItemStack s) { return host.qualifiedId(s); }
    private BlockPos findStation(Block block) { return host.findStation(block); }
    private void followApproach(BlockPos work) { host.followApproach(work); }
    private boolean gotoWithinReach(BlockPos work) { return host.gotoWithinReach(work); }
    private boolean skipBlocked(BlockPos p) { return host.skipBlocked(p); }
    private void travelNav(BlockPos to) { host.travelNav(to); }
    private boolean ensureSetup(Recipe r, RecipeSupport sup, boolean builtHere) { return host.ensureSetup(r, sup, builtHere); }
    private boolean installInto(BlockPos target, List<List<String>> groups, String label,
                                boolean builtHere, boolean trackOnStation, List<String> evict, boolean required) {
        return host.installInto(target, groups, label, builtHere, trackOnStation, evict, required);
    }
    /** Standing in water with nowhere dry to set the station: walk to the nearest
     *  dry bank instead of letting makeRoom scaffold with carried blocks. In the
     *  pond furnace scenario the scaffold was cobblestone the furnace itself needs,
     *  and tearing it down by hand dropped nothing, so the craft lost an ingredient
     *  and went looking for logs to make a pickaxe. */
    private boolean makeRoom() {
        BlockPos bank = dryBankFromWater();
        if (bank != null) {
            event("craft", "makeRoom", "walk-to-bank", bank, "in water at " + me.blockPosition().toShortString());
            travelNav(bank);
            return true;
        }
        return host.makeRoom();
    }

    private BlockPos dryBankFromWater() {
        BlockPos c = me.blockPosition();
        boolean wet = me.isInWater() || !level().getFluidState(c).isEmpty()
                || !level().getFluidState(c.below()).isEmpty();
        if (!wet) return null;
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-16, -3, -16), c.offset(16, 3, 16))) {
            if (!level().getFluidState(p).isEmpty() || !level().getFluidState(p.above()).isEmpty()) continue;
            if (!level().getBlockState(p).isAir() || !level().getBlockState(p.above()).isAir()) continue;
            if (!level().getBlockState(p.below()).isSolid() || !level().getFluidState(p.below()).isEmpty()) continue;
            double d = p.distSqr(c);
            if (d < bestD && d > 0) { bestD = d; best = p.immutable(); }
        }
        if (best != null && best.distSqr(c) <= 2) return null; // already beside it: normal placement decides
        return best;
    }
    private BlockPos placeBeside(BlockPos target, String itemId) { return host.placeBeside(target, itemId); }
    private BlockPos placeStation(Block block, String itemId) { return host.placeStation(block, itemId); }
    private BlockPos placeStationWithSetup(Block block, String itemId, Recipe r, RecipeSupport sup,
                                           AdapterRegistry.Setup declared) {
        return host.placeStationWithSetup(block, itemId, r, sup, declared);
    }
    private void releaseStation() { host.releaseStation(); }
    private BlockPos setupCell(BlockPos stationPos, AdapterRegistry.Cell cell) { return host.setupCell(stationPos, cell); }
    private Status tearDownScaffold() { return host.tearDownScaffold(); }
    private AdapterRegistry.Setup activeSetup(Recipe r) { return host.activeSetup(r); }
    private void patient() { host.patient(); }
    private boolean stuckAbort() { return host.stuckAbort(); }
    private void absorbFresh(AABB box) { host.absorbFresh(box); }
    private void useOn(BlockPos at, String item) { host.useOn(at, item); }
    private void useOn(BlockPos at, String item, Direction face) { host.useOn(at, item, face); }
    private ItemStack alchemyOrb() { return host.alchemyOrb(); }
    private String fittedLens(BlockPos cell) { return host.fittedLens(cell); }
    private static boolean orbBound(ItemStack stack) { return Compat.boundOrb(stack); }
    private int orbTier(String id) { return host.orbTier(id); }
    private boolean putIntoComponent(BlockPos cell, String fieldName, ItemStack stack) {
        return host.putIntoComponent(cell, fieldName, stack);
    }
    private void setField(Object be, String name, Object value) throws ReflectiveOperationException {
        host.setField(be, name, value);
    }
}
