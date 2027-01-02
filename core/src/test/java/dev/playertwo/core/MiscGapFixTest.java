package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

class MiscGapFixTest {
    Knowledge k = new Knowledge();
    AdapterRegistry ad = new AdapterRegistry();

    @BeforeEach
    void setUp() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) { ad.load(r); }
        ad.deriveFuel(Map.of("minecraft:coal", 8.0, "minecraft:charcoal", 8.0, "minecraft:oak_planks", 1.5, "minecraft:birch_planks", 1.5));
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1));
        k.addSource("minecraft:coal", new Source(Source.Kind.BLOCK, "minecraft:coal_ore", 1, 3));
        k.addSource("minecraft:cobblestone", new Source(Source.Kind.BLOCK, "minecraft:stone", 1, 1));
        k.addRecipe(new Recipe("planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4));
        k.addRecipe(new Recipe("charcoal", "minecraft:smelting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:charcoal", 1));
        k.addRecipe(new Recipe("furnace", "minecraft:crafting", List.of(Ingredient.of(8, "minecraft:cobblestone")), "minecraft:furnace", 1));
    }

    @Test
    void charcoalBootstrapBurnsPlanksWhenNoCoalIsHeld() {
        Plan p = new Planner(k, ad).plan("minecraft:charcoal", 8,
                Map.of("minecraft:oak_log", 8, "minecraft:furnace", 1, "minecraft:oak_planks", 3));
        assertTrue(p.feasible(), p.toString());
        boolean coal = p.steps().stream().anyMatch(s -> s instanceof Step.Gather g && g.item().equals("minecraft:coal"));
        assertFalse(coal, "first charcoal should burn planks, not search coal: " + p.steps());
    }

    @Test
    void torchFromBirchUsesCharcoalNotUnheldCoal() {
        k.addSource("minecraft:birch_log", new Source(Source.Kind.BLOCK, "minecraft:birch_log", 1, 1));
        k.addRecipe(new Recipe("sticks", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks", "minecraft:birch_planks")), "minecraft:stick", 4));
        k.addRecipe(new Recipe("birch_planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:birch_log")), "minecraft:birch_planks", 4));
        k.addRecipe(new Recipe("charcoal_birch", "minecraft:smelting", List.of(Ingredient.of(1, "minecraft:birch_log", "minecraft:oak_log")), "minecraft:charcoal", 1));
        k.addRecipe(new Recipe("torch", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:coal", "minecraft:charcoal"), Ingredient.of(1, "minecraft:stick")), "minecraft:torch", 4));
        var seen = new SeenIndex();
        seen.prior("minecraft:oak_log", 1.3); seen.prior("minecraft:birch_log", 1.3);
        seen.replace(Map.of("minecraft:birch_log", 16));
        Plan p = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan("minecraft:torch", 8,
                Map.of("minecraft:furnace", 1, "minecraft:stone_pickaxe", 1));
        assertTrue(p.feasible(), p.toString());
        boolean coal = p.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.item().equals("minecraft:coal"));
        assertFalse(coal, "torches should use charcoal from logs, not search coal: " + p.steps());
        boolean oak = p.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.item().equals("minecraft:oak_log"));
        boolean birch = p.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.item().equals("minecraft:birch_log"));
        assertTrue(birch && !oak, "birch in view should be the charcoal wood: " + p.steps());
    }

    @Test
    void castObsidianSourceIsPlannable() {
        k.addSource("minecraft:obsidian", new Source(Source.Kind.BLOCK, "minecraft:obsidian", 1, 4,
                "pickaxe:diamond", false, null, Source.Search.CAST, List.of("minecraft:water_bucket", "minecraft:bucket")));
        k.addSource("minecraft:water_bucket", new Source(Source.Kind.INTERACT, "minecraft:water", 1, 3, "minecraft:bucket"));
        Plan p = new Planner(k, ad).plan("minecraft:obsidian", 3,
                Map.of("minecraft:bucket", 1, "minecraft:diamond_pickaxe", 1));
        assertTrue(p.feasible(), "cast source should plan obsidian: " + p);
    }


    @Test
    void seenObsidianIsMinedWithoutCraftingCastBuckets() {
        k.addSource("minecraft:obsidian", new Source(Source.Kind.BLOCK, "minecraft:obsidian", 1, 4,
                "pickaxe:diamond", false, null, Source.Search.CAST, List.of("minecraft:water_bucket", "minecraft:bucket")));
        k.addSource("minecraft:water_bucket", new Source(Source.Kind.INTERACT, "minecraft:water", 1, 3, "minecraft:bucket"));
        SeenIndex seen = new SeenIndex();
        seen.replace(Map.of("minecraft:obsidian", 10));
        Plan p = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen)
                .plan("minecraft:obsidian", 10, Map.of("minecraft:diamond_pickaxe", 1));
        assertTrue(p.feasible(), p.toString());
        assertTrue(p.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.item().equals("minecraft:obsidian")), p.steps().toString());
        assertFalse(p.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.item().endsWith("_log")),
                "seen obsidian must not start a bucket chain from logs: " + p.steps());
    }

    @Test
    void fishingSourceIsPlannableForCod() {
        k.addSource("minecraft:cod", new Source(Source.Kind.FISHING, "minecraft:water", 1, 8, "minecraft:fishing_rod"));
        Plan p = new Planner(k, ad).plan("minecraft:cod", 1, Map.of("minecraft:fishing_rod", 1));
        assertTrue(p.feasible(), p.toString());
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Gather g && g.source().kind() == Source.Kind.FISHING),
                "cod with a rod should fish: " + p.steps());
    }

    @Test
    void chestRestockOutranksGatheringStockRule() {
        k.addSource("minecraft:torch", new Source(Source.Kind.CHEST, "playertwo:storage", 1, 0.25));
        k.addRecipe(new Recipe("sticks", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks")), "minecraft:stick", 4));
        Map<String, Integer> inv = new HashMap<>(Map.of("minecraft:torch", 10));
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Map<String, Integer> stored() { return Map.of("minecraft:torch", 64); }
            public Map<String, Integer> stockRules() {
                Map<String, Integer> rules = new LinkedHashMap<>();
                rules.put("minecraft:stick", 4);
                rules.put("minecraft:torch", 64);
                return rules;
            }
            public Status gather(String item, int n, Source s) { return Status.FAILED; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.FAILED; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var c = new Companion(body, new Planner(k, ad), new Preferences());
        for (int i = 0; i < 8 && !(c.goal() instanceof Goal.Obtain o && o.item().equals("minecraft:torch")); i++) c.tick();
        assertEquals(new Goal.Obtain("minecraft:torch", 64), c.goal(), "chest restock should beat a stick gathering rule");
    }

    @Test
    void undergroundEscapeWaitsOnlyWhileEscapingAndRecordsStructuredClassification() {
        boolean[] escaping = {true};
        int[] gathers = {0};
        List<String> decisions = new ArrayList<>();
        Body body = new Body() {
            public Map<String, Integer> inventory() { return Map.of(); }
            public Status gather(String item, int n, Source s) {
                gathers[0]++;
                return Status.FAILED;
            }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.FAILED; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public String problem() { return "I can't get out from underground to reach minecraft:oak_log"; }
            public boolean escaping() { return escaping[0]; }
            public void decision(String action, String target, String reason) { decisions.add(action + ":" + reason); }
            public void say(String m) {}
        };
        var c = new Companion(body, new Planner(k, ad));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        c.setGoal(new Goal.Obtain("minecraft:oak_log", 1));
        c.tick();
        c.tick();
        assertTrue(decisions.stream().noneMatch(d -> d.startsWith("replan:")), "stays on plan while actively escaping");
        escaping[0] = false;
        c.tick(); // transition tick
        c.tick(); // still fails with !escaping -> replans/refuses unchanged state without 20 blind retries
        assertTrue(decisions.stream().anyMatch(d -> d.contains("classification=outside:underground")),
                "structured underground classification recorded: " + decisions);
        assertTrue(gathers[0] <= 5, "should not spin 20 blind underground retries: " + gathers[0]);
    }

    @Test
    void failedBaseReturnResetsPhaseReplansAndDoesNotImmediatelyRetrigger() {
        k.addSource("minecraft:obsidian", new Source(Source.Kind.BLOCK, "minecraft:obsidian", 1, 4,
                "pickaxe:diamond", false, null, Source.Search.CAST, List.of("minecraft:water_bucket", "minecraft:bucket")));
        k.addSource("minecraft:water_bucket", new Source(Source.Kind.INTERACT, "minecraft:water", 1, 3, "minecraft:bucket"));
        k.addRecipe(new Recipe("dpick", "playertwo:crafting_table",
                List.of(Ingredient.of(3, "minecraft:diamond"), Ingredient.of(2, "minecraft:stick")),
                "minecraft:diamond_pickaxe", 1));

        Map<String, Integer> inv = new HashMap<>(Map.of(
                "minecraft:water_bucket", 1,
                "minecraft:diamond_pickaxe", 1,
                "minecraft:diamond", 3,
                "minecraft:stick", 8,
                "minecraft:crafting_table", 1));
        int[] returnCalls = {0};
        int[] gatherCalls = {0};
        int[] craftCalls = {0};
        List<String> decisions = new ArrayList<>();
        List<String> crafted = new ArrayList<>();

        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) {
                gatherCalls[0]++;
                return Status.RUNNING;
            }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) {
                craftCalls[0]++;
                crafted.add(r.output());
                return Status.RUNNING;
            }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
            public List<String> wornOut() { return List.of("minecraft:diamond_pickaxe"); }
            public int freeSlots() { return 2; }
            public boolean awayFromBase() { return true; }
            public Status returnToBase(String reason) {
                returnCalls[0]++;
                // Pickaxe broke mid-ascent before base return aborted.
                inv.remove("minecraft:diamond_pickaxe");
                return Status.FAILED;
            }
            public Status unload() {
                throw new AssertionError("failed base return must not enter deposit phase");
            }
            public void decision(String action, String target, String reason) {
                decisions.add(action + ":" + reason);
            }
        };

        var c = new Companion(body, new Planner(k, ad));
        var s = new Settings(); s.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(s);
        c.setGoal(new Goal.Obtain("minecraft:obsidian", 10));

        // Ticks 1-4 plan and start gathering obsidian; tick 5 triggers baseTrip (phase -> 1);
        // tick 6 calls returnToBase which returns Status.FAILED, resetting phase=0 and planned=false.
        for (int i = 0; i < 6; i++) c.tick();
        assertEquals(1, returnCalls[0], "base return should be attempted once");
        assertTrue(decisions.stream().anyMatch(d -> d.equals("base-trip:arrived=FAILED; resuming, planner restocks tools")),
                "expected base-trip failure recovery decision: " + decisions);

        int gathersBeforeResume = gatherCalls[0];
        // Ticks 7-15 include another clock % 5 == 0 check while wornOut & freeSlots<=2 still hold:
        // baseTrip must not immediately re-trigger, and planner must replan with zero pickaxes.
        for (int i = 0; i < 9; i++) c.tick();
        assertEquals(1, returnCalls[0], "baseTrip must not immediately re-trigger while baseTripArmed is false");
        assertEquals(gathersBeforeResume, gatherCalls[0], "without diamond_pickaxe, fresh plan must not resume obsidian gather first");
        assertTrue(craftCalls[0] > 0 && crafted.contains("minecraft:diamond_pickaxe"),
                "re-planned flow after failed base return should restock/craft pickaxes: " + crafted);
    }
}
