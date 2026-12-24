package dev.playertwo.mc;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.knowledge.Ingredient;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import java.util.*;

/**
 * Interact-with-block / observe implementation for a smeltery controller
 * and faucet (docs/taxonomy-composition-spec.md): "smelt" is not an
 * executor — the goal composes obtaining inputs/fuel, transferring them
 * in, waiting, and transferring results out. This class only performs the
 * block interactions: what is in it, melting into it without spoiling what
 * is already there, casting the surplus back into solid form, and keeping
 * its fuel tanks filled from other tanks. Class name stays while the
 * referencing file (EntityBody) is in open PRs #208/#209.
 */
final class SmelteryWork {
    /** The drain a faucet draws from and the controller that melts into it. */
    record Smeltery(BlockPos drain, BlockPos controller) {}

    private static final int REACH = 10, CONTROLLER_REACH = 8;
    private final EntityBody body;
    private final CompanionEntity me;

    SmelteryWork(EntityBody body, CompanionEntity me) { this.body = body; this.me = me; }

    /** Primitive entry: observe the controller, or interact with the faucet to empty it. */
    Status interactWithBlock(String block, String option) {
        return option.equals("empty") ? empty() : report();
    }

    // ---- finding ----------------------------------------------------------------------

    private String id(BlockPos p) { return BuiltInRegistries.BLOCK.getKey(body.level().getBlockState(p).getBlock()).toString(); }

    private Iterable<BlockPos> around(BlockPos c, int h, int v) { return BlockPos.betweenClosed(c.offset(-h, -v, -h), c.offset(h, v, h)); }

    private BlockPos nearest(BlockPos c, int h, int v, java.util.function.Predicate<BlockPos> test) {
        BlockPos best = null;
        for (BlockPos p : around(c, h, v)) if (test.test(p) && (best == null || p.distSqr(c) < best.distSqr(c))) best = p.immutable();
        return best;
    }

    private Smeltery at(BlockPos drain) {
        BlockPos controller = nearest(drain, CONTROLLER_REACH, 6, p -> KnowledgeLoader.ADAPTERS.meltingControllers().contains(id(p)));
        return controller == null ? null : new Smeltery(drain, controller);
    }

    Smeltery behind(BlockPos faucet) {
        for (Direction d : Direction.values()) {
            BlockPos drain = faucet.relative(d);
            if (d != Direction.DOWN && KnowledgeLoader.ADAPTERS.drains().contains(id(drain))) {
                Smeltery s = at(drain.immutable());
                if (s != null) return s;
            }
        }
        return null;
    }

    /** A melter or alloyer block beside this faucet, if one is there. */
    BlockPos beside(BlockPos faucet, Set<String> blocks) {
        for (Direction d : Direction.values()) {
            if (d == Direction.DOWN) continue;
            BlockPos p = faucet.relative(d);
            if (blocks.contains(id(p))) return p.immutable();
        }
        return null;
    }

    private Smeltery nearby() {
        BlockPos drain = nearest(me.blockPosition(), REACH, 6, p -> KnowledgeLoader.ADAPTERS.drains().contains(id(p)));
        return drain == null ? null : at(drain);
    }

    private List<BlockPos> fuelTanks(Smeltery s) {
        // Only tanks the structure itself claims: a neighbouring alloyer's lava tank is
        // not this foundry's fuel, and counting it left the foundry unfuelled and waiting.
        List<BlockPos> out = new ArrayList<>();
        for (BlockPos p : around(s.controller(), CONTROLLER_REACH, 6)) {
            if (!KnowledgeLoader.ADAPTERS.fuelTanks().contains(id(p))) continue;
            var st = body.level().getBlockState(p);
            boolean claimed = st.getProperties().stream().noneMatch(pr -> pr.getName().equals("in_structure"))
                    || st.getProperties().stream().anyMatch(pr -> pr.getName().equals("in_structure")
                            && st.getValue(pr).toString().equals("true"));
            if (claimed) out.add(p.immutable());
        }
        return out;
    }

    private static String fluidName(String fluid) { return fluid.substring(fluid.indexOf(':') + 1).replace('_', ' '); }

    /** Ids in tank order: a faucet pours the first. */
    private LinkedHashMap<String, Integer> contents(BlockPos p) { return Platform.tankContents(body.level(), p); }

    private int hottestFuel(Smeltery s) {
        int best = 0;
        for (BlockPos tank : fuelTanks(s)) for (String f : contents(tank).keySet()) best = Math.max(best, KnowledgeLoader.MELTING.fuelTemperature(f));
        return best;
    }

    // ---- reporting --------------------------------------------------------------------

    Status report() {
        Smeltery s = nearby();
        if (s == null) { body.fail("I can't see a smeltery with a drain"); return Status.FAILED; }
        var in = contents(s.drain());
        String held = in.isEmpty() ? "nothing" : String.join(", ", in.entrySet().stream().map(e -> e.getValue() + " mB " + fluidName(e.getKey())).toList());
        int heat = hottestFuel(s);
        body.say("The smeltery holds " + held + ". " + (heat == 0 ? "It has no fuel." : "Fuel burns at " + heat + " degrees."));
        return Status.SUCCESS;
    }

    // ---- mixture ----------------------------------------------------------------------

    /** Move a fluid to the bottom of the tank, where faucets draw from: the same thing a click in the smeltery's screen does. */
    private boolean toBottom(Smeltery s, String fluid) {
        List<String> order = new ArrayList<>(contents(s.drain()).keySet());
        int i = order.indexOf(fluid);
        if (i == 0) return true;
        if (i < 0) return false;
        try {
            var be = body.level().getBlockEntity(s.controller());
            Object tank = be.getClass().getMethod("getTank").invoke(be);
            tank.getClass().getMethod("moveFluidToBottom", int.class).invoke(tank, i);
        } catch (ReflectiveOperationException | RuntimeException e) {
            body.dbg("couldn't reorder the smeltery: " + e);
            TelemetrySender.error(me, "smeltery reorder", e);
            return false;
        }
        return contents(s.drain()).keySet().iterator().next().equals(fluid);
    }

    // ---- melting ----------------------------------------------------------------------

    private String meltingFor;
    private final Deque<Ingredient> toMelt = new ArrayDeque<>();
    private int meltWait, fuelWait;

    private void stopMelting() { meltingFor = null; toMelt.clear(); fuelWait = 0; }

    /** Feed the smeltery until its drain can pour. RUNNING until then. */
    Status melt(BlockPos faucet, String recipeId, AdapterRegistry.Pour pour) {
        Smeltery s = behind(faucet);
        if (s == null) { stopMelting(); body.fail("the smeltery behind that faucet is gone"); return Status.FAILED; }
        if (pour.fluids().size() > 1 && id(s.controller()).contains("foundry")) {
            stopMelting(); body.fail("a foundry doesn't alloy; that needs a smeltery"); return Status.FAILED;
        }
        var in = contents(s.drain());
        if (in.getOrDefault(pour.fluid(), 0) >= pour.amount()) {
            stopMelting();
            if (toBottom(s, pour.fluid())) return Status.SUCCESS;
            body.fail("I couldn't bring the " + fluidName(pour.fluid()) + " to the bottom of the smeltery");
            return Status.FAILED;
        }
        if (!recipeId.equals(meltingFor)) {
            // other metals may stay, so long as nothing unwanted would alloy out of them
            Set<String> together = new HashSet<>(in.keySet());
            together.addAll(pour.fluids());
            Set<String> unwanted = KnowledgeLoader.MELTING.forms(together);
            unwanted.removeAll(pour.fluids());
            unwanted.removeAll(KnowledgeLoader.MELTING.forms(in.keySet()));
            if (!unwanted.isEmpty()) { body.fail("that would mix into " + fluidName(unwanted.iterator().next()) + "; empty the smeltery first"); return Status.FAILED; }
            stopMelting();
            toMelt.addAll(pour.melts());
            // one entry per item
            List<Ingredient> each = new ArrayList<>();
            toMelt.forEach(i -> { for (int n = 0; n < i.count(); n++) each.add(new Ingredient(i.alternatives(), 1)); });
            toMelt.clear(); toMelt.addAll(each);
            meltingFor = recipeId; meltWait = 0;
        }
        if (hottestFuel(s) < pour.temperature()) {
            Status fuelled = topUp(fuelTanks(s), pour.temperature());
            if (fuelled == Status.RUNNING) return Status.RUNNING;
            if (hottestFuel(s) < pour.temperature()) {
                // Nightly run 51089567794 (#140): melt ran the same tick the foundry finished
                // building, before the structure claimed its fuel tank (in_structure still
                // false), so no tank counted and the ordered goal failed within a second with
                // a lava bucket still carried. A structure still forming is a wait, not a
                // refusal: hold for a bounded spell while carried fuel exists or no tank is
                // claimed yet, saying what was seen so the next dump can tell the two apart.
                boolean carriedFuel = body.inventory().keySet().stream()
                        .anyMatch(i -> fuel(Platform.heldFluid(new ItemStack(EntityBody.item(i))), pour.temperature()));
                if (++fuelWait <= 200 && (carriedFuel || fuelTanks(s).isEmpty())) {
                    if (fuelWait == 1) body.dbg("smeltery fuel: waiting to fuel " + s.controller().toShortString()
                            + " tanks=" + fuelTanks(s) + " hottest=" + hottestFuel(s)
                            + " need=" + pour.temperature() + " carriedFuel=" + carriedFuel);
                    body.waitingAt(faucet.below());
                    return Status.RUNNING;
                }
                stopMelting();
                body.fail("melting that needs fuel of " + pour.temperature() + " degrees, and I can't get any into the smeltery");
                return Status.FAILED;
            }
        }
        fuelWait = 0;
        body.waitingAt(faucet.below());
        if (!toMelt.isEmpty()) { // a small smeltery has few slots, so they go in as room appears
            String item = toMelt.peek().alternatives().stream().filter(a -> body.count(a) > 0).findFirst().orElse(null);
            if (item != null && Platform.insert(body.level(), s.controller(), new ItemStack(EntityBody.item(item))) > 0) {
                body.removeItems(item, 1); toMelt.poll(); meltWait = 0;
                body.dbg("smeltery: put " + item + " in at " + s.controller().toShortString()
                        + ", fuel " + hottestFuel(s) + " degrees, holds " + contents(s.drain()));
                return Status.RUNNING;
            }
        }
        if (++meltWait > 20 * 90) { stopMelting(); body.fail("it didn't melt: is the smeltery complete?"); return Status.FAILED; }
        return Status.RUNNING;
    }

    // ---- melter and alloyer -------------------------------------------------------------
    // The one-block melters that cast the first controller: a seared melter on a solid-fuel
    // heater (800 degrees: copper and iron, no alloying, one fluid), and a scorched alloyer
    // on a lava tank combining bucket fluids from side tanks (water and lava into molten
    // obsidian at 1000 degrees).

    private final Set<String> pouredFluids = new HashSet<>();

    /** Feed the melter beside this faucet until it can pour. RUNNING until then. */
    Status meltInMelter(BlockPos faucet, String recipeId, AdapterRegistry.Pour pour) {
        BlockPos melter = beside(faucet, KnowledgeLoader.ADAPTERS.melters());
        if (melter == null) { stopMelting(); body.fail("the melter behind that faucet is gone"); return Status.FAILED; }
        var in = contents(melter);
        if (in.getOrDefault(pour.fluid(), 0) >= pour.amount()) { stopMelting(); return Status.SUCCESS; }
        if (!in.isEmpty() && !in.keySet().equals(Set.of(pour.fluid()))) {
            stopMelting();
            body.fail("the melter holds " + fluidName(in.keySet().iterator().next()) + "; a melter holds one fluid, so empty it first");
            return Status.FAILED;
        }
        if (!recipeId.equals(meltingFor)) {
            stopMelting();
            pour.melts().forEach(i -> { for (int n = 0; n < i.count(); n++) toMelt.add(new Ingredient(i.alternatives(), 1)); });
            meltingFor = recipeId; meltWait = 0;
        }
        Status heat = heatBelow(melter, pour.temperature());
        if (heat != Status.SUCCESS) return heat;
        body.waitingAt(faucet.below());
        if (!toMelt.isEmpty()) {
            String item = toMelt.peek().alternatives().stream().filter(a -> body.count(a) > 0).findFirst().orElse(null);
            if (item != null && Platform.insert(body.level(), melter, new ItemStack(EntityBody.item(item))) > 0) {
                body.removeItems(item, 1); toMelt.poll(); meltWait = 0;
                body.dbg("melter: put " + item + " in at " + melter.toShortString() + ", holds " + contents(melter));
                return Status.RUNNING;
            }
        }
        if (++meltWait > 20 * 90) { stopMelting(); body.fail("it didn't melt: is the melter heated and complete?"); return Status.FAILED; }
        return Status.RUNNING;
    }

    /** Feed the alloyer beside this faucet its bucket fluids until it can pour. */
    Status alloyInAlloyer(BlockPos faucet, String recipeId, AdapterRegistry.Pour pour) {
        BlockPos alloyer = beside(faucet, KnowledgeLoader.ADAPTERS.alloyers());
        if (alloyer == null) { stopMelting(); body.fail("the alloyer behind that faucet is gone"); return Status.FAILED; }
        if (contents(alloyer).getOrDefault(pour.fluid(), 0) >= pour.amount()) { stopMelting(); pouredFluids.clear(); return Status.SUCCESS; }
        if (!recipeId.equals(meltingFor)) { stopMelting(); pouredFluids.clear(); meltingFor = recipeId; meltWait = 0; }
        Status heat = heatBelow(alloyer, pour.temperature());
        if (heat != Status.SUCCESS) return heat;
        body.waitingAt(faucet.below());
        // Side tanks hold the ingredient fluids; each bucket goes in once, as the alloy
        // drains its tank while it forms and a second bucket was never gathered.
        List<BlockPos> side = new ArrayList<>();
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos p = alloyer.relative(d);
            if (KnowledgeLoader.ADAPTERS.fuelTanks().contains(id(p))) side.add(p.immutable());
        }
        for (Ingredient bucket : pour.melts()) {
            String item = bucket.alternatives().get(0);
            String fluid = Platform.heldFluid(new ItemStack(EntityBody.item(item)));
            if (fluid == null || pouredFluids.contains(fluid)) continue;
            if (side.stream().anyMatch(t -> contents(t).getOrDefault(fluid, 0) >= 250)) { pouredFluids.add(fluid); continue; }
            if (body.count(item) == 0) continue;
            BlockPos tank = side.stream().filter(t -> contents(t).isEmpty()
                    || contents(t).keySet().equals(Set.of(fluid))).findFirst().orElse(null);
            if (tank == null) { stopMelting(); body.fail("the alloyer needs an empty tank beside it for the " + fluidName(fluid)); return Status.FAILED; }
            if (!body.walkTo(tank)) return Status.RUNNING;
            ItemStack left = Platform.pour(body.level(), tank, new ItemStack(EntityBody.item(item)));
            if (left == null) { stopMelting(); body.fail("the alloyer tank took no " + fluidName(fluid)); return Status.FAILED; }
            body.removeItems(item, 1);
            if (!left.isEmpty()) body.keepOrDrop(left);
            pouredFluids.add(fluid); meltWait = 0;
            body.dbg("alloyer: poured " + fluid + " into side tank at " + tank.toShortString());
            return Status.RUNNING;
        }
        if (++meltWait > 20 * 90) {
            stopMelting(); pouredFluids.clear();
            body.fail("it didn't alloy: is the alloyer heated, with its fluids in side tanks?");
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    /**
     * Heat from below a melter or alloyer: a solid-fuel heater (800 degrees, fed charcoal or
     * coal from the pack) or a fuel tank (topped up like a smeltery's). SUCCESS when hot
     * enough, RUNNING while fetching fuel, FAILED with the reason said.
     */
    private Status heatBelow(BlockPos block, int temperature) {
        BlockPos below = block.below();
        if (KnowledgeLoader.ADAPTERS.heaters().contains(id(below))) {
            if (temperature > 800) { stopMelting(); body.fail("that needs " + temperature + " degrees; a heater burns at 800, so it needs a lava tank under it"); return Status.FAILED; }
            boolean active = body.level().getBlockState(below).getProperties().stream()
                    .anyMatch(pr -> pr.getName().equals("active")
                            && body.level().getBlockState(below).getValue(pr).toString().equals("true"));
            var held = Platform.contents(body.level(), below);
            boolean fuelled = active || held != null && held.stream().anyMatch(st -> !st.isEmpty());
            if (!fuelled) {
                String fuel = body.count("minecraft:charcoal") > 0 ? "minecraft:charcoal"
                        : body.count("minecraft:coal") > 0 ? "minecraft:coal" : null;
                if (fuel == null) { stopMelting(); body.fail("the heater under the melter needs coal or charcoal"); return Status.FAILED; }
                int want = Math.min(4, body.count(fuel));
                int in = Platform.insert(body.level(), below, new ItemStack(EntityBody.item(fuel), want));
                if (in == 0) { stopMelting(); body.fail("the heater took no fuel"); return Status.FAILED; }
                body.removeItems(fuel, in);
                body.dbg("melter heater: " + in + " x " + fuel + " at " + below.toShortString());
            }
            return Status.SUCCESS;
        }
        if (KnowledgeLoader.ADAPTERS.fuelTanks().contains(id(below))) {
            int hottest = contents(below).keySet().stream().mapToInt(KnowledgeLoader.MELTING::fuelTemperature).max().orElse(0);
            if (hottest >= temperature) return Status.SUCCESS;
            Status topped = topUp(List.of(below), temperature);
            if (topped == Status.RUNNING) return Status.RUNNING;
            hottest = contents(below).keySet().stream().mapToInt(KnowledgeLoader.MELTING::fuelTemperature).max().orElse(0);
            if (hottest >= temperature) return Status.SUCCESS;
            stopMelting();
            body.fail("that needs fuel of " + temperature + " degrees in the tank under it, and I can't get any in");
            return Status.FAILED;
        }
        stopMelting();
        body.fail("it needs a heater or a fuel tank under it");
        return Status.FAILED;
    }

    // ---- casting the surplus ----------------------------------------------------------

    private KnowledgeLoader.Form emptying;
    private final Map<String, Integer> made = new LinkedHashMap<>();

    /** The biggest solid form of this fluid that melts back, with a faucet ready for it and the cast to hand. */
    private KnowledgeLoader.Form formFor(String fluid, int held) {
        return KnowledgeLoader.FORMS.stream()
                .filter(f -> f.fluid().equals(fluid) && f.amount() <= held && KnowledgeLoader.MELTING.meltsBack(f.recipe().output(), fluid))
                .filter(f -> f.recipe().inputs().stream().allMatch(i -> i.alternatives().stream().anyMatch(a -> body.count(a) > 0)))
                .filter(f -> body.faucetFor(KnowledgeLoader.ADAPTERS.supportFor(f.recipe().type()).station()) != null)
                .max(Comparator.comparingInt(KnowledgeLoader.Form::amount)).orElse(null);
    }

    /** Cast everything that can be cast back into blocks, ingots and nuggets. */
    Status empty() {
        if (emptying == null) {
            Smeltery s = nearby();
            if (s == null) { body.fail("I can't see a smeltery with a drain"); return Status.FAILED; }
            var in = contents(s.drain());
            for (var e : in.entrySet()) {
                var form = formFor(e.getKey(), e.getValue());
                if (form != null && toBottom(s, e.getKey())) { emptying = form; break; }
            }
            if (emptying == null) {
                String left = String.join(", ", in.entrySet().stream().map(e -> e.getValue() + " mB " + fluidName(e.getKey())).toList());
                String got = String.join(", ", made.entrySet().stream().map(e -> e.getValue() + " x " + EntityBody.item(e.getKey()).getDescription().getString()).toList());
                boolean any = !made.isEmpty();
                made.clear();
                if (any) body.say("Cast " + got + (left.isEmpty() ? "." : ". Left in the smeltery: " + left + "."));
                else if (left.isEmpty()) body.say("The smeltery is already empty.");
                else { body.fail("I've no table, basin or cast to turn " + left + " back into something solid"); return Status.FAILED; }
                return Status.SUCCESS;
            }
        }
        Status st = body.castCraft(emptying.recipe(), 1, KnowledgeLoader.ADAPTERS.supportFor(emptying.recipe().type()));
        if (st == Status.SUCCESS) made.merge(emptying.recipe().output(), emptying.recipe().outputCount(), Integer::sum);
        if (st != Status.RUNNING) emptying = null;
        if (st == Status.FAILED) { made.clear(); return Status.FAILED; }
        return Status.RUNNING;
    }

    // ---- fuel -------------------------------------------------------------------------

    private final Set<BlockPos> full = new HashSet<>();
    private int poured, trips;

    private boolean fuel(String fluid, int needed) {
        return fluid != null && KnowledgeLoader.MELTING.fuelTemperature(fluid) >= Math.max(1, needed);
    }

    /** Top up the fuel tanks of the smeltery nearby; SUCCESS if anything went in. */
    Status refuel() {
        Smeltery s = nearby();
        return s == null ? Status.FAILED : topUp(fuelTanks(s), 0);
    }

    /**
     * Fill fuel tanks from any container carried (bucket, can, hand-held tank), refilling it at other tanks nearby.
     * One tank-full or container-full per step.
     */
    private Status topUp(List<BlockPos> tanks, int needed) {
        BlockPos tank = tanks.stream().filter(t -> !full.contains(t) && contents(t).keySet().stream().allMatch(f -> fuel(f, needed))).findFirst().orElse(null);
        if (tank == null || trips > 40) return done();
        var inv = me.inventory;
        String already = contents(tank).keySet().stream().findFirst().orElse(null);
        for (int slot = 0; slot < inv.getContainerSize(); slot++) {
            ItemStack stack = inv.getItem(slot);
            String holds = stack.isEmpty() ? null : Platform.heldFluid(stack);
            if (!fuel(holds, needed) || already != null && !already.equals(holds)) continue;
            if (!body.walkTo(tank)) return Status.RUNNING;
            ItemStack left = Platform.pour(body.level(), tank, stack.copyWithCount(1));
            if (left == null) { full.add(tank); return Status.RUNNING; }
            swap(slot, left);
            poured++; trips++;
            return Status.RUNNING;
        }
        // nothing carried holds fuel: fill something at a tank that isn't a fuel tank or part of the smeltery
        Set<String> keepOut = new HashSet<>(KnowledgeLoader.ADAPTERS.fuelTanks());
        keepOut.addAll(KnowledgeLoader.ADAPTERS.drains());
        keepOut.addAll(KnowledgeLoader.ADAPTERS.meltingControllers());
        BlockPos source = nearest(me.blockPosition(), 16, 6, p -> {
            if (body.level().getBlockEntity(p) == null || keepOut.contains(id(p))) return false;
            return contents(p).keySet().stream().findFirst().map(f -> fuel(f, needed) && (already == null || already.equals(f))).orElse(false);
        });
        if (source != null) for (int slot = 0; slot < inv.getContainerSize(); slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack.isEmpty() || Platform.heldFluid(stack) != null) continue;
            if (Platform.fill(body.level(), source, stack.copyWithCount(1), true) == null) continue;
            if (!body.walkTo(source)) return Status.RUNNING;
            ItemStack filled = Platform.fill(body.level(), source, stack.copyWithCount(1), false);
            if (filled == null) continue;
            swap(slot, filled);
            trips++;
            return Status.RUNNING;
        }
        // No tank to draw from: a lava source nearby and an empty bucket will do, the way a
        // player tops a smeltery up from a pool. The bucket is filled from beside the lava,
        // never standing in it, and the source block is spent as a bucket spends it.
        if (fuel("minecraft:lava", needed) && (already == null || already.equals("minecraft:lava"))
                && body.count("minecraft:bucket") > 0) {
            Status filled = fillBucketFromLava();
            if (filled != null) return filled;
        }
        return done();
    }

    /** One step of filling a carried empty bucket at a nearby lava source; null if there is none to use. */
    private Status fillBucketFromLava() {
        BlockPos lava = nearest(me.blockPosition(), 16, 6, p -> id(p).equals("minecraft:lava")
                && body.level().getBlockState(p).getFluidState().isSource() && body.visible(p) && standBeside(p) != null);
        if (lava == null) return null;
        var centre = net.minecraft.world.phys.Vec3.atCenterOf(lava);
        if (me.getEyePosition().distanceToSqr(centre) > 3.6 * 3.6 || !me.level().getBlockState(me.blockPosition()).getFluidState().isEmpty()) {
            BlockPos stand = standBeside(lava);
            body.walkTo(stand); // unified navigation to the stand cell; no vanilla hop after it
            return Status.RUNNING;
        }
        me.getNavigation().stop();
        me.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        body.level().setBlock(lava, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
        body.removeItems("minecraft:bucket", 1);
        body.keepOrDrop(new ItemStack(EntityBody.item("minecraft:lava_bucket")));
        trips++;
        body.dbg("smeltery fuel: filled a bucket from lava at " + lava.toShortString());
        return Status.RUNNING;
    }

    /** A dry cell beside {@code lava} to stand in while bucketing it, nearest the companion first. */
    private BlockPos standBeside(BlockPos lava) {
        BlockPos best = null;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL)
          for (BlockPos p : new BlockPos[]{lava.relative(d), lava.relative(d).above()}) { // beside it, or standing on its rim
            var feet = body.level().getBlockState(p);
            var below = body.level().getBlockState(p.below());
            if (!feet.isAir() || !body.level().getBlockState(p.above()).isAir()) continue;
            if (below.isAir() || !below.getFluidState().isEmpty()) continue;
            if (best == null || p.distSqr(me.blockPosition()) < best.distSqr(me.blockPosition())) best = p.immutable();
        }
        return best;
    }

    /** One item of the slot's stack became something else. */
    private void swap(int slot, ItemStack becomes) {
        var inv = me.inventory;
        ItemStack stack = inv.getItem(slot);
        if (stack.getCount() == 1) { inv.setItem(slot, becomes); return; }
        stack.shrink(1);
        ItemStack rest = inv.addItem(becomes);
        if (!rest.isEmpty()) me.spawnAtLocation(rest);
    }

    private Status done() {
        boolean any = poured > 0;
        full.clear(); poured = 0; trips = 0;
        return any ? Status.SUCCESS : Status.FAILED;
    }
}
