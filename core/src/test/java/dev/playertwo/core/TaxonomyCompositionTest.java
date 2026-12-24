package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import dev.playertwo.core.work.Jobs;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

/**
 * Taxonomy falsifiers (docs/taxonomy-composition-spec.md): enchanting is
 * not a category/action — using a table is interact-with-block, and an
 * enchanted-item goal composes obtaining item/materials, interacting, and
 * reroll/anvil composition. Every category decomposes the same way; no
 * goal-named executor exists. Varied: every source kind, step type, job
 * and goal kind, plus end-to-end enchant goals through Companion dispatch.
 */
class TaxonomyCompositionTest {
    Knowledge k = new Knowledge();
    AdapterRegistry ad = new AdapterRegistry();

    @BeforeEach
    void setUp() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) {
            ad.load(r);
        }
        k.addSource("minecraft:lapis_lazuli", new Source(Source.Kind.BLOCK, "minecraft:lapis_ore", 1, 5));
    }

    private static final Set<String> PRIMITIVES = Set.of("Navigate", "Dig", "Place", "InteractWithBlock",
            "InteractWithEntity", "Attack", "UseHeldItem", "Transfer", "Wait", "Observe");
    private static final List<String> OUTCOME_NAMES = List.of("Enchant", "Smelt", "Ranch", "Farm", "Hunt",
            "Build", "Sleep", "Craft", "Gather", "Breed", "Lure", "Grow", "Harvest", "Brew", "Butcher");

    private static void assertPrimitivesOnly(List<Primitive> primitives, String what) {
        assertFalse(primitives.isEmpty(), what + " decomposes to nothing");
        for (Primitive p : primitives) {
            String name = p.getClass().getSimpleName();
            assertTrue(PRIMITIVES.contains(name), what + " uses non-primitive " + name);
            for (String outcome : OUTCOME_NAMES)
                assertFalse(name.contains(outcome), what + " executor is outcome-named: " + name);
        }
    }

    @Test
    void everySourceKindDecomposesToPrimitives() {
        for (Source.Kind kind : Source.Kind.values()) {
            var source = new Source(kind, "minecraft:thing", 1, 1, "minecraft:tool");
            assertPrimitivesOnly(Composition.ofSource("minecraft:item", 3, source), "source " + kind);
        }
        // Ranch/farm/hunt shapes: feed+wait+attack, place+wait+dig, navigate+attack.
        var ranch = Composition.ofSource("minecraft:beef", 2,
                new Source(Source.Kind.RANCH, "minecraft:cow", 1, 1, "minecraft:wheat"));
        assertEquals(List.of("Navigate", "InteractWithEntity", "Wait", "Attack", "Transfer"),
                ranch.stream().map(p -> p.getClass().getSimpleName()).toList());
        var grow = Composition.ofSource("minecraft:wheat", 2,
                new Source(Source.Kind.GROW, "minecraft:wheat", 1, 1, "minecraft:wheat_seeds"));
        assertEquals(List.of("Navigate", "Place", "Wait", "Dig", "Transfer"),
                grow.stream().map(p -> p.getClass().getSimpleName()).toList());
        var hunt = Composition.ofSource("minecraft:leather", 2,
                new Source(Source.Kind.MOB, "minecraft:cow", 1, 1, "sword:stone"));
        assertEquals(List.of("Navigate", "Attack", "Transfer"),
                hunt.stream().map(p -> p.getClass().getSimpleName()).toList());
    }

    @Test
    void everyStepTypeExposesPrimitivesOnly() {
        var smelt = new Step.Craft(new Recipe("i", "minecraft:smelting",
                List.of(Ingredient.of(1, "minecraft:raw_iron")), "minecraft:iron_ingot", 1), 4,
                new RecipeSupport(RecipeSupport.Mode.STATION, "minecraft:furnace", 1,
                        List.of("minecraft:coal"), List.of()));
        assertPrimitivesOnly(smelt.primitives(), "smelting step");
        assertEquals(List.of("Navigate", "Transfer", "Transfer", "InteractWithBlock", "Wait", "Transfer"),
                smelt.primitives().stream().map(p -> p.getClass().getSimpleName()).toList(),
                "smelting is transfer in + interact + wait + transfer out, not a smelt executor");

        var build = new Step.Build(new Goal.Build("hut", List.of(
                new Goal.Placement(0, 0, 0, "minecraft:oak_planks"),
                new Goal.Placement(1, 0, 0, "minecraft:oak_stairs", "north"))));
        assertPrimitivesOnly(build.primitives(), "build step");
        assertEquals(2, build.primitives().stream().filter(p -> p instanceof Primitive.Place).count(),
                "building is place per cell");

        var gather = new Step.Gather("minecraft:oak_log", 4,
                new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1));
        assertPrimitivesOnly(gather.primitives(), "gather step");
    }

    @Test
    void everyJobAndGoalDecomposes() {
        for (String job : Jobs.ALL)
            assertPrimitivesOnly(Composition.primitivesOf(Composition.ofJob(job)), "job " + job);

        List<Goal> goals = List.of(
                new Goal.Obtain("minecraft:iron_ingot", 4), new Goal.Follow(), new Goal.Come(),
                new Goal.Stay(), new Goal.Sleep(), new Goal.Flatten(), new Goal.Refuel(),
                new Goal.Sacrifice(100), new Goal.ChargeOrb(100), new Goal.Smeltery(true),
                new Goal.Smeltery(false), new Goal.Unload(),
                new Goal.Deliver("minecraft:torch", 8, "owner"), new Goal.GoTo("base"),
                new Goal.Job("guard", 16), new Goal.Duty(), new Goal.Scan(),
                new Goal.DragonFight(), new Goal.RespawnDragon(),
                new Goal.Enchant("minecraft:diamond_sword", "sharpness"),
                new Goal.Anvil("minecraft:diamond_sword", true),
                new Goal.Grindstone("minecraft:diamond_sword"),
                new Goal.EncodePattern("minecraft:torch"),
                new Goal.Build("hut", List.of(new Goal.Placement(0, 0, 0, "minecraft:oak_planks"))),
                new Goal.Explore("north", 100),
                new Goal.Retrieve("minecraft:overworld", 0, 64, 0, new Goal.Stay()));
        for (Goal goal : goals) {
            var nodes = Composition.ofGoal(goal);
            assertFalse(nodes.isEmpty(), goal + " has no composition");
            var primitives = Composition.primitivesOf(nodes);
            if (!primitives.isEmpty()) assertPrimitivesOnly(primitives, "goal " + goal);
        }
        // Sleeping is obtain/place bed + interact with it + wait, not a sleep executor.
        assertEquals(List.of("Place", "InteractWithBlock", "Wait"),
                Composition.primitivesOf(Composition.ofGoal(new Goal.Sleep())).stream()
                        .map(p -> p.getClass().getSimpleName()).toList());
        // A vague farm goal names no item/amount: no composition, clarified instead of executed.
        assertTrue(Composition.ofGoal(new Goal.Farm()).isEmpty());
    }

    @Test
    void enchantedItemGoalComposesObtainInteractRerollAnvil() {
        var nodes = Composition.enchantedItem("minecraft:diamond_sword", "sharpness");
        String flat = nodes.toString();
        assertTrue(flat.contains("Obtain[item=minecraft:diamond_sword"), flat);
        assertTrue(flat.contains("Obtain[item=minecraft:lapis_lazuli"), flat);
        assertTrue(flat.contains("Obtain[item=minecraft:enchanting_table"), flat);
        assertTrue(flat.contains("InteractWithBlock[block=minecraft:enchanting_table"), flat);
        assertTrue(flat.contains("RepeatUntil"), flat);
        assertTrue(flat.contains("minecraft:book"), "reroll obtains a book: " + flat);
        assertTrue(flat.contains("InteractWithBlock[block=minecraft:anvil"), "anvil combination route: " + flat);
        assertPrimitivesOnly(Composition.primitivesOf(nodes), "enchanted-item goal");
    }

    /** Fake body recording primitive dispatch; planner steps still arrive as gather/craft. */
    static class Fake implements Body {
        final Map<String, Integer> inv = new HashMap<>();
        final Map<String, Integer> stored = new HashMap<>();
        final Set<String> standing = new HashSet<>();
        final List<String> calls = new ArrayList<>();
        final List<String> decisions = new ArrayList<>();
        String problem = "";
        int swordAttempts;
        String swordFailure; // problem for the first sword interaction, null = always succeed
        boolean alwaysRefuseSword;

        public Map<String, Integer> inventory() { return inv; }
        public Map<String, Integer> stored() { return stored; }
        public Set<String> nearbyStations() { return standing; }
        public Status gather(String item, int n, Source s) {
            calls.add("gather " + item + " x" + n + " from " + s.kind());
            if (s.kind() == Source.Kind.CHEST) stored.merge(item, -n, Integer::sum);
            inv.merge(item, n, Integer::sum);
            return Status.SUCCESS;
        }
        public Status craft(Recipe r, int runs, RecipeSupport s) {
            calls.add("craft " + r.output());
            inv.merge(r.output(), r.outputCount() * runs, Integer::sum);
            return Status.SUCCESS;
        }
        public Status execute(Primitive p) {
            calls.add("primitive " + p);
            if (p instanceof Primitive.InteractWithBlock b) {
                if (b.block().endsWith("enchanting_table") && b.item().equals("minecraft:book")) {
                    inv.merge("minecraft:book", -1, Integer::sum);
                    inv.merge("minecraft:lapis_lazuli", -1, Integer::sum);
                    return Status.SUCCESS;
                }
                if (b.block().endsWith("enchanting_table")) {
                    swordAttempts++;
                    if (alwaysRefuseSword || swordAttempts == 1 && swordFailure != null) {
                        problem = swordFailure;
                        return Status.FAILED;
                    }
                    inv.merge("minecraft:lapis_lazuli", -3, Integer::sum);
                    return Status.SUCCESS;
                }
                return Status.SUCCESS; // anvil, grindstone, …
            }
            return Status.SUCCESS;
        }
        public Status followOwner(double d) { return Status.RUNNING; }
        public Status stay() { return Status.RUNNING; }
        public void say(String m) { calls.add("say " + m); }
        public String problem() { return problem; }
        public void decision(String action, String target, String reason) {
            decisions.add(action + " " + target + " " + reason);
        }
    }

    private Companion companion(Fake f) {
        return new Companion(f, new Planner(k, ad), new Preferences(), ad);
    }

    private void tickUntilDone(Companion c) {
        for (int i = 0; i < 500 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertTrue(c.goal() instanceof Goal.Follow, "goal did not finish");
    }

    private static int indexOf(List<String> calls, String needle) {
        for (int i = 0; i < calls.size(); i++) if (calls.get(i).contains(needle)) return i;
        return -1;
    }

    @Test
    void enchantedItemEndToEndRerollsUnwantedOffer() {
        Fake f = new Fake();
        f.stored.put("minecraft:diamond_sword", 1);
        f.stored.put("minecraft:lapis_lazuli", 10);
        f.stored.put("minecraft:book", 2);
        f.standing.add("minecraft:enchanting_table");
        f.swordFailure = "the table isn't showing sharpness (it shows Smite)";
        var c = companion(f);
        c.setGoal(new Goal.Enchant("minecraft:diamond_sword", "sharpness"));
        tickUntilDone(c);

        int swordFetch = indexOf(f.calls, "gather minecraft:diamond_sword");
        int lapisFetch = indexOf(f.calls, "gather minecraft:lapis_lazuli");
        int firstInteract = indexOf(f.calls, "InteractWithBlock[block=minecraft:enchanting_table, item=minecraft:diamond_sword");
        int bookFetch = indexOf(f.calls, "gather minecraft:book");
        int bookInteract = indexOf(f.calls, "item=minecraft:book");
        assertTrue(swordFetch >= 0 && lapisFetch > swordFetch, "item then materials obtained: " + f.calls);
        assertTrue(firstInteract > lapisFetch, "interact after obtaining: " + f.calls);
        assertTrue(bookFetch > firstInteract && bookInteract > bookFetch,
                "unwanted offer rerolled with an obtained book: " + f.calls);
        assertEquals(2, f.swordAttempts, "desired interaction retried after reroll: " + f.calls);
        assertTrue(f.decisions.stream().anyMatch(d -> d.contains("enchant-reroll") && d.contains("isn't showing")),
                "reroll reason recorded: " + f.decisions);
        assertTrue(f.calls.stream().noneMatch(x -> x.startsWith("enchant ")),
                "no goal-named enchant executor called: " + f.calls);
    }

    @Test
    void enchantedItemGrindsCleanAndRetries() {
        Fake f = new Fake();
        f.inv.put("minecraft:diamond_sword", 1);
        f.stored.put("minecraft:lapis_lazuli", 10);
        f.standing.add("minecraft:enchanting_table");
        f.standing.add("minecraft:grindstone");
        f.swordFailure = "the diamond sword I have is already enchanted (a grindstone would strip it)";
        var c = companion(f);
        c.setGoal(new Goal.Enchant("minecraft:diamond_sword", "sharpness"));
        tickUntilDone(c);
        assertTrue(indexOf(f.calls, "InteractWithBlock[block=minecraft:grindstone") >= 0,
                "stripped at a grindstone: " + f.calls);
        assertEquals(2, f.swordAttempts, "retried after grinding clean: " + f.calls);
    }

    @Test
    void rerollIsBoundedAndFailsWithReason() {
        Fake f = new Fake();
        f.inv.put("minecraft:diamond_sword", 1);
        f.stored.put("minecraft:lapis_lazuli", 30);
        f.stored.put("minecraft:book", 10);
        f.standing.add("minecraft:enchanting_table");
        f.swordFailure = "the table isn't showing sharpness (it shows Smite)";
        f.alwaysRefuseSword = true;
        var c = companion(f);
        c.setGoal(new Goal.Enchant("minecraft:diamond_sword", "sharpness"));
        tickUntilDone(c);
        long bookInteracts = f.calls.stream().filter(x -> x.contains("item=minecraft:book")).count();
        assertEquals(3, bookInteracts, "bounded rerolls: " + f.calls);
        assertTrue(c.problem().contains("isn't showing"), "fails naming the reason: " + c.problem());
    }

    @Test
    void anvilCombinationObtainsSecondCopyFirst() {
        Fake f = new Fake();
        f.inv.put("minecraft:diamond_sword", 1);
        f.stored.put("minecraft:diamond_sword", 1);
        f.standing.add("minecraft:anvil");
        var c = companion(f);
        c.setGoal(new Goal.Anvil("minecraft:diamond_sword", true));
        tickUntilDone(c);
        int fetch = indexOf(f.calls, "gather minecraft:diamond_sword");
        int interact = indexOf(f.calls, "InteractWithBlock[block=minecraft:anvil, item=minecraft:diamond_sword, option=combine");
        assertTrue(fetch >= 0 && interact > fetch, "second copy obtained before combining: " + f.calls);
    }
}
