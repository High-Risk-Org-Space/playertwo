package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

class PlannerTest {
    Knowledge k = new Knowledge();
    AdapterRegistry ad = new AdapterRegistry();

    @BeforeEach
    void setUp() throws IOException {
        for (String f : List.of("minecraft", "farmersdelight")) {
            try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/" + f + ".json"))) { ad.load(r); }
        }
        ad.deriveFuel(Map.of("minecraft:coal",8.0,"minecraft:charcoal",8.0,"minecraft:oak_planks",1.5,"minecraft:birch_planks",1.5,"minecraft:stick",0.5));
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1));
        k.addSource("minecraft:cobblestone", new Source(Source.Kind.BLOCK, "minecraft:stone", 1, 1));
        k.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 3));
        k.addRecipe(new Recipe("planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4));
        k.addRecipe(new Recipe("sticks", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks")), "minecraft:stick", 4));
        k.addRecipe(new Recipe("table", "minecraft:crafting", List.of(Ingredient.of(4, "minecraft:oak_planks")), "minecraft:crafting_table", 1));
        k.addRecipe(new Recipe("furnace", "minecraft:crafting", List.of(Ingredient.of(8, "minecraft:cobblestone")), "minecraft:furnace", 1));
        k.addRecipe(new Recipe("ingot", "minecraft:smelting", List.of(Ingredient.of(1, "minecraft:raw_iron")), "minecraft:iron_ingot", 1));
        k.addTag("#minecraft:logs", List.of("minecraft:oak_log", "minecraft:birch_log"));
        k.addTag("#minecraft:planks", List.of("minecraft:oak_planks", "minecraft:birch_planks"));
        k.addTag("#minecraft:stone_tool_materials", List.of("minecraft:cobblestone", "minecraft:cobbled_deepslate", "minecraft:blackstone"));
        k.addRecipe(new Recipe("coal_fuel_stub", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:charcoal", 1));
    }

    @Test
    void ironIngotNeedsFurnaceThenSmelt() {
        Plan p = new Planner(k, ad).plan("minecraft:iron_ingot", 3, Map.of());
        assertTrue(p.feasible());
        var last = (Step.Craft) p.steps().get(p.steps().size() - 1);
        assertEquals("ingot", last.recipe().id());
        assertEquals(3, last.runs());
        // furnace must be crafted before the smelt
        int furnaceIdx = -1, smeltIdx = -1;
        for (int i = 0; i < p.steps().size(); i++)
            if (p.steps().get(i) instanceof Step.Craft c) { if (c.recipe().id().equals("furnace")) furnaceIdx = i; if (c.recipe().id().equals("ingot")) smeltIdx = i; }
        assertTrue(furnaceIdx >= 0 && furnaceIdx < smeltIdx);
    }

    @Test
    void excludedStorageFetchFallsBackToGathering() {
        // Foundation run 50617553095: underground, shelter chest unreachable, planner kept
        // re-choosing the storage fetch because fetch/peer ignored excluded sources.
        var planner = new Planner(k, ad);
        Plan p = planner.plan("minecraft:oak_log", 1, Map.of(), Set.of(),
                Map.of("minecraft:oak_log", 5), Map.of(), Set.of("minecraft:oak_log|CHEST|" + Planner.STORAGE));
        assertTrue(p.feasible());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().kind() == Source.Kind.CHEST),
                "no chest fetch once excluded: " + p.steps());
    }

    @Test
    void farStorageFetchLosesToCraftingFromCarriedLogs() {
        // Segments run 51203119126: one stick fetched from base chest 100+ blocks
        // away while carrying 9 birch logs; flat fetch cost 0.1 beat crafting.
        SeenIndex far = new SeenIndex();
        far.setFetchCosts(Map.of("minecraft:stick", 5.1));
        Plan p = new Planner(k, ad, new Preferences(), new ToolCatalog(), far)
                .plan("minecraft:stick", 1, Map.of("minecraft:oak_log", 9), Set.of(),
                        Map.of("minecraft:stick", 64));
        assertTrue(p.feasible());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().kind() == Source.Kind.CHEST),
                "far chest must not beat crafting from carried logs: " + p.steps());
        SeenIndex near = new SeenIndex();
        near.setFetchCosts(Map.of("minecraft:stick", 0.35));
        Plan q = new Planner(k, ad, new Preferences(), new ToolCatalog(), near)
                .plan("minecraft:stick", 1, Map.of("minecraft:oak_log", 9), Set.of(),
                        Map.of("minecraft:stick", 64));
        assertTrue(q.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.source().kind() == Source.Kind.CHEST),
                "near chest still wins: " + q.steps());
    }

    @Test
    void usesInventoryAndSkipsStationWeCarry() {
        Plan p = new Planner(k, ad).plan("minecraft:iron_ingot", 1, Map.of("minecraft:furnace", 1, "minecraft:raw_iron", 1, "minecraft:coal", 1));
        assertEquals(1, p.steps().size());
    }

    @Test
    void neverCountsOnGrowingSomething() {
        k.addSource("x:essence", new Source(Source.Kind.BLOCK, "x:essence_crop", 1, 1));
        k.addRecipe(new Recipe("essence_iron", "minecraft:crafting", List.of(Ingredient.of(1, "x:essence")), "minecraft:iron_ingot", 1));
        var seen = new dev.playertwo.core.knowledge.SeenIndex();
        seen.grows("x:essence_crop");
        var planner = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen);
        assertFalse(planner.plan("x:essence", 1, Map.of()).feasible());
        // the ingot is still had the other way, by mining and smelting
        var p = planner.plan("minecraft:iron_ingot", 1, Map.of());
        assertTrue(p.steps().stream().noneMatch(s -> s instanceof Step.Gather g && g.item().equals("x:essence")));
        seen.replace(Map.of("x:essence_crop", 2)); // two ripe ones in sight
        assertTrue(planner.plan("x:essence", 1, Map.of()).feasible());
    }

    @Test
    void sticksShareLeftoverPlanks() {
        Plan p = new Planner(k, ad).plan("minecraft:stick", 8, Map.of());
        assertTrue(p.feasible());
        // 8 sticks = 2 crafts = 4 planks = 1 craft of planks = 1 log
        var g = (Step.Gather) p.steps().get(0);
        assertEquals(1, g.count());
    }

    @Test
    void totalRequirementGatheredOnceNotSplitPerBranch() {
        // Spec docs/planner-and-stability-spec.md: wooden pickaxe needs planks for
        // sticks (2) and head (3) = 5 planks total. The plan must gather logs
        // once and craft planks once with total runs, not get 4 planks now and
        // more later per branch.
        k.addRecipe(new Recipe("wooden_pickaxe", "minecraft:crafting",
                List.of(Ingredient.of(3, "minecraft:oak_planks"), Ingredient.of(2, "minecraft:stick")),
                "minecraft:wooden_pickaxe", 1));
        Plan p = new Planner(k, ad).plan("minecraft:wooden_pickaxe", 1, Map.of());
        assertTrue(p.feasible(), "" + p.steps());
        var logGathers = p.steps().stream()
                .filter(st -> st instanceof Step.Gather g && g.item().equals("minecraft:oak_log")).toList();
        assertEquals(1, logGathers.size(), "logs gathered once, total: " + p.steps());
        var plankCrafts = p.steps().stream()
                .filter(st -> st instanceof Step.Craft c && c.recipe().id().equals("planks")).toList();
        assertEquals(1, plankCrafts.size(), "planks crafted once, total runs: " + p.steps());
        assertEquals(2, ((Step.Craft) plankCrafts.get(0)).runs(), "5 planks = 2 runs: " + p.steps());
        assertEquals(2, ((Step.Gather) logGathers.get(0)).count(), "2 logs total: " + p.steps());
    }

    @Test
    void unknownModRecipeTypeIsUnsupportedNotGuessed() {
        k.addRecipe(new Recipe("mod", "weirdmod:vortex", List.of(Ingredient.of(1, "minecraft:oak_log")), "weirdmod:thing", 1));
        assertFalse(new Planner(k, ad).plan("weirdmod:thing", 1, Map.of()).feasible());
        assertEquals(Set.of("weirdmod:vortex"), ad.uncovered(List.of("weirdmod:vortex", "minecraft:smelting")));
    }

    @Test
    void moddedStationToolRecipeUsesAdapter() {
        k.addRecipe(new Recipe("board", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks")), "farmersdelight:cutting_board", 1));
        k.addRecipe(new Recipe("slice", "farmersdelight:cutting", List.of(Ingredient.of(1, "minecraft:oak_log")), "farmersdelight:bark", 2));
        assertFalse(new Planner(k, ad).plan("farmersdelight:bark", 2, Map.of()).feasible(), "no knife route yet");
        k.addRecipe(new Recipe("knife", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:stick")), "farmersdelight:flint_knife", 1));
        k.addRecipe(new Recipe("sticks", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks")), "minecraft:stick", 4));
        Plan p = new Planner(k, ad).plan("farmersdelight:bark", 2, Map.of());
        assertTrue(p.feasible());
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Craft c && c.recipe().id().equals("board")));
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Craft c && c.recipe().id().equals("knife")), "the knife is crafted, not consumed by the cut");
    }

    @Test
    void poweredMachinesAreUsedWhereTheyStandNeverBuilt() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/create.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("mill", "create:milling", List.of(Ingredient.of(1, "minecraft:oak_log")), "create:flour", 1));
        k.addRecipe(new Recipe("stone", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:cobblestone")), "create:millstone", 1));
        var planner = new Planner(k, ad);
        assertFalse(planner.plan("create:flour", 1, Map.of()).feasible());
        assertFalse(planner.plan("create:flour", 1, Map.of("create:millstone", 1)).feasible(), "carrying one doesn't power it");
        assertTrue(planner.plan("create:flour", 1, Map.of(), Set.of("create:millstone")).feasible());
    }

    @Test
    void createHeatIsPlannedAndMillstoneIsBuildable() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/create.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("brass", "create:mixing",
                List.of(Ingredient.of(1, "minecraft:copper_ingot")), "create:brass_ingot", 2, 1));
        k.addRecipe(new Recipe("lava", "create:mixing",
                List.of(Ingredient.of(1, "minecraft:cobblestone")), "minecraft:lava_bucket", 1, 2));
        k.addRecipe(new Recipe("mill", "create:milling", List.of(Ingredient.of(1, "minecraft:wheat")), "create:wheat_flour", 1));
        var planner = new Planner(k, ad);
        // Standing basin, nothing else: heated needs fuel gathered, superheated a blaze cake
        // specifically — charcoal in hand does not satisfy it.
        var heated = planner.plan("create:brass_ingot", 2, Map.of("minecraft:copper_ingot", 1), Set.of("create:basin"));
        assertTrue(heated.feasible() && heated.steps().stream().anyMatch(
                st -> st instanceof Step.Craft c && c.recipe().output().equals("minecraft:charcoal")),
                "heated plan gathers its charcoal instead of assuming a prior refuel: " + heated.steps());
        assertTrue(planner.plan("create:brass_ingot", 2,
                Map.of("minecraft:copper_ingot", 1, "minecraft:charcoal", 1), Set.of("create:basin")).feasible());
        assertFalse(planner.plan("minecraft:lava_bucket", 1,
                Map.of("minecraft:cobblestone", 1, "minecraft:charcoal", 4), Set.of("create:basin")).feasible(),
                "charcoal never superheats");
        assertTrue(planner.plan("minecraft:lava_bucket", 1,
                Map.of("minecraft:cobblestone", 1, "create:blaze_cake", 1), Set.of("create:basin")).feasible());
        // Milling is no longer standing-only with no way up: the millstone setup is buildable.
        assertEquals("create millstone",
                dev.playertwo.core.blueprint.Blueprints.forRecipe("create:milling").orElseThrow().name());
        assertTrue(planner.buildableStation("create:wheat_flour",
                Map.of("minecraft:wheat", 1), Set.of(), Map.of(), Map.of()).isPresent());
    }

    @Test
    void pureDaisyAndRunicAltarComeFromThePack() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/botania.json"))) { ad.load(r); }
        ad.declaredRecipes().forEach(k::addRecipe);
        var planner = new Planner(k, ad);
        Plan p = planner.plan("botania:livingrock", 1, Map.of("minecraft:stone", 1), Set.of("botania:pure_daisy"));
        assertTrue(p.feasible());
        assertFalse(planner.plan("botania:livingrock", 1, Map.of("minecraft:stone", 1)).feasible(), "no daisy standing");
        assertEquals(new Goal.Refuel(), new CommandParser(List.of()).parse("refuel the generator").orElseThrow());
    }

    @Test
    void tagAlternativesPickWhatWeCanGet() {
        k.addRecipe(new Recipe("chest", "minecraft:crafting",
                List.of(Ingredient.of(8, "minecraft:birch_planks", "minecraft:oak_planks")), "minecraft:chest", 1));
        Plan p = new Planner(k, ad).plan("minecraft:chest", 1, Map.of());
        assertTrue(p.feasible());
    }

    @Test
    void parserAndCompanionLoop() {
        var parser = new CommandParser(List.of("minecraft:iron_ingot", "minecraft:oak_log"));
        assertEquals(new Goal.Obtain("minecraft:iron_ingot", 5), parser.parse("Get 5 iron ingots!").orElseThrow());
        assertEquals(new Goal.Stay(), parser.parse("stay").orElseThrow());
        assertTrue(parser.parse("what a nice day").isEmpty());

        List<String> log = new ArrayList<>();
        Map<String, Integer> inv = new HashMap<>();
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { inv.merge(item, n, Integer::sum); return Status.SUCCESS; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) {
                for (var in : r.inputs()) inv.merge(in.alternatives().get(0), -in.count() * runs, Integer::sum);
                inv.merge(r.output(), r.outputCount() * runs, Integer::sum); return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public Status guardOwner() { return Status.RUNNING; }
            public void say(String m) { log.add(m); }
        };
        var c = new Companion(body, new Planner(k, ad));
        c.setGoal(new Goal.Obtain("minecraft:iron_ingot", 2));
        for (int i = 0; i < 40 && !(c.goal() instanceof Goal.Follow); i++) c.tick();
        assertEquals(2, inv.get("minecraft:iron_ingot"));
        assertTrue(log.get(0).startsWith("Got 2"));
    }

    @Test
    void idleChoresDoNotSpendWhatTheOwnerAskedFor() {
        Map<String, Integer> inv = new HashMap<>();
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { inv.merge(item, n, Integer::sum); return Status.SUCCESS; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) {
                for (var in : r.inputs()) inv.merge(in.alternatives().get(0), -in.count() * runs, Integer::sum);
                inv.merge(r.output(), r.outputCount() * runs, Integer::sum); return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public int ownerIdleTicks() { return 10_000; }
            public void say(String m) {}
        };
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.idleWants.clear();
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant("#minecraft:planks", 4));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        c.setGoal(new Goal.Obtain("minecraft:oak_log", 7));
        for (int i = 0; i < 200; i++) c.tick();
        assertEquals(7, inv.get("minecraft:oak_log"), "the logs asked for are still there");
        assertTrue(inv.getOrDefault("minecraft:oak_planks", 0) >= 4, "the chore still got done, with a log of its own");
    }

    @Test
    void toolPrerequisiteIsPlannedBeforeTheBlockThatNeedsIt() {
        k.addRecipe(new Recipe("wpick", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:oak_planks"), Ingredient.of(2, "minecraft:stick")), "minecraft:wooden_pickaxe", 1));
        k.addRecipe(new Recipe("spick", "playertwo:crafting_table", List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")), "minecraft:stone_pickaxe", 1));
        k.clearSources("minecraft:raw_iron");
        k.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 3, "pickaxe:stone"));
        Plan p = new Planner(k, ad).plan("minecraft:raw_iron", 2, Map.of());
        assertTrue(p.feasible());
        int pick = -1, ore = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            var st = p.steps().get(i);
            if (st instanceof Step.Craft c && c.recipe().id().equals("spick")) pick = i;
            if (st instanceof Step.Gather g && g.item().equals("minecraft:raw_iron")) ore = i;
        }
        assertTrue(pick >= 0 && pick < ore, "stone pickaxe must be crafted before mining iron");
    }

    @Test
    void prospectingStocksCheapDiggingPickaxesBeforeTheOreToolWearsOut() {
        // Diamond segment run 50650680575: the only iron pickaxe wore out digging the
        // staircase down through plain stone, then stone pickaxes broke branch-mining
        // iron until the sticks ran out underground.
        k.addRecipe(new Recipe("spick", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")), "minecraft:stone_pickaxe", 1));
        k.addSource("minecraft:diamond", new Source(Source.Kind.BLOCK, "minecraft:diamond_ore", 1, 4, "pickaxe:iron", true));
        Plan p = new Planner(k, ad).plan("minecraft:diamond", 3,
                Map.of("minecraft:iron_pickaxe", 1, "minecraft:cobblestone", 64, "minecraft:stick", 8));
        assertTrue(p.feasible(), p.steps().toString());
        int spares = 0, ore = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            var st = p.steps().get(i);
            if (st instanceof Step.Craft c && c.recipe().id().equals("spick")) spares += c.runs();
            if (st instanceof Step.Gather g && g.item().equals("minecraft:diamond")) ore = i;
        }
        assertEquals(3, spares, "kit topped to four pickaxes total across tiers (1 iron + 3 stone): " + p.steps());
        assertTrue(ore == p.steps().size() - 1, "spares crafted before prospecting: " + p.steps());
    }

    @Test
    void adequatePickaxesCarriedMeansNoSpareOrStickChainBeforeProspecting() {
        // Segment 51054301613: 2 iron + 2 stone pickaxes and 15 sticks carried, yet
        // the diamond chestplate plan inserted spare stone pickaxes and a birch-log
        // stick chain before mining, and the log gather wandered x168.
        k.addRecipe(new Recipe("spick", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")), "minecraft:stone_pickaxe", 1));
        k.addSource("minecraft:diamond", new Source(Source.Kind.BLOCK, "minecraft:diamond_ore", 1, 4, "pickaxe:iron", true));
        Plan p = new Planner(k, ad).plan("minecraft:diamond", 8,
                Map.of("minecraft:iron_pickaxe", 2, "minecraft:stone_pickaxe", 2,
                        "minecraft:cobblestone", 11, "minecraft:stick", 15, "minecraft:diamond", 4));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Craft c
                && c.recipe().output().equals("minecraft:stone_pickaxe")), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && (g.item().endsWith("_log") || g.item().equals("minecraft:stick"))), p.steps().toString());
        assertTrue(p.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.item().equals("minecraft:diamond")), p.steps().toString());
    }

    @Test
    void prospectableGatherWithHandDropStillEnsuresPickaxe() {
        // Segment 51159226906: flint from gravel (hand drop, tool=null) but the
        // search is branch-mining host rock; with no pickaxe carried the plan
        // must craft one before the gather, not hand-dig deepslate.
        k.addRecipe(new Recipe("spick", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")), "minecraft:stone_pickaxe", 1));
        k.addSource("minecraft:flint", new Source(Source.Kind.BLOCK, "minecraft:gravel", 0.0833, 1.6, null, true));
        Plan p = new Planner(k, ad).plan("minecraft:flint", 16, Map.of("minecraft:cobblestone", 66, "minecraft:stick", 14, "minecraft:crafting_table", 1, "minecraft:gravel", 23));
        assertTrue(p.feasible(), p.steps().toString());
        int pick = -1, gather = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            if (p.steps().get(i) instanceof Step.Craft c && c.recipe().output().equals("minecraft:stone_pickaxe") && pick < 0) pick = i;
            if (p.steps().get(i) instanceof Step.Gather g && g.item().equals("minecraft:flint")) gather = i;
        }
        assertTrue(pick >= 0 && gather > pick, "stone pickaxe crafted before gravel gather: " + p.steps());
    }

    @Test
    void generatedOreIsNeverRefusedForBeingOutOfSight() {
        // Diamond at the surface: both ore variants "failed" (none in sight / empty branch)
        // and were excluded, so the planner declared diamond unknowable. A generated ore
        // route is dig to worldgen level and branch mine, relocating -- never exclusion.
        k.addSource("minecraft:diamond", new Source(Source.Kind.BLOCK, "minecraft:diamond_ore", 1, 4, "pickaxe:iron", true));
        k.addSource("minecraft:diamond", new Source(Source.Kind.BLOCK, "minecraft:deepslate_diamond_ore", 1, 4, "pickaxe:iron", true));
        Plan p = new Planner(k, ad).plan("minecraft:diamond", 3,
                Map.of("minecraft:iron_pickaxe", 1, "minecraft:cobblestone", 64, "minecraft:stick", 32),
                Set.of(), Map.of(), Map.of(),
                Set.of("minecraft:diamond|BLOCK|minecraft:diamond_ore", "minecraft:diamond|BLOCK|minecraft:deepslate_diamond_ore"));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.item().equals("minecraft:diamond") && g.source().prospectable()), p.steps().toString());
    }

    @Test
    void prospectableExclusionSwitchesRouteWhenAnotherSourceExists() {
        // Nether gold ore prospected out of the work area in the overworld (#68):
        // the exclusion must switch to gold ore, not replan the same hopeless dig.
        k.addSource("minecraft:gold_nugget", new Source(Source.Kind.BLOCK, "minecraft:nether_gold_ore", 4, 1, "pickaxe:wood", true));
        k.addSource("minecraft:gold_nugget", new Source(Source.Kind.BLOCK, "minecraft:gold_ore", 9, 4, "pickaxe:iron", true));
        Plan p = new Planner(k, ad).plan("minecraft:gold_nugget", 9,
                Map.of("minecraft:iron_pickaxe", 1, "minecraft:cobblestone", 64, "minecraft:stick", 32),
                Set.of(), Map.of(), Map.of(),
                Set.of("minecraft:gold_nugget|BLOCK|minecraft:nether_gold_ore"));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.source().id().equals("minecraft:gold_ore")), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && g.source().id().equals("minecraft:nether_gold_ore")), p.steps().toString());
    }

    @Test
    void ownedToolIsNotRecrafted() {
        k.clearSources("minecraft:raw_iron");
        k.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 3, "pickaxe:stone"));
        Plan p = new Planner(k, ad).plan("minecraft:raw_iron", 2, Map.of("minecraft:iron_pickaxe", 1));
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Craft c
                && c.recipe().output().equals("minecraft:iron_pickaxe")), p.steps().toString());
    }

    @Test
    void blacklistAndPreferenceShapeTheRoute() {
        k.addSource("minecraft:spruce_log", new Source(Source.Kind.BLOCK, "minecraft:spruce_log", 1, 1));
        k.addRecipe(new Recipe("sp", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:spruce_log")), "minecraft:oak_planks", 4));
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.preferred.addAll(List.of("spruce", "oak"));
        var chest = new Recipe("chest2", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log", "minecraft:spruce_log")), "minecraft:barrel", 1);
        k.addRecipe(chest);
        Plan p = new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE).plan("minecraft:barrel", 1, Map.of());
        assertEquals("minecraft:spruce_log", ((Step.Gather) p.steps().get(0)).item());

        prefs.blacklist.add("minecraft:spruce_log");
        p = new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE).plan("minecraft:barrel", 1, Map.of());
        assertEquals("minecraft:oak_log", ((Step.Gather) p.steps().get(0)).item());
    }

    @Test
    void mostPlentifulHeldAlternativeIsUsedFirst() {
        k.addRecipe(new Recipe("chest3", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_log", "minecraft:birch_log")), "minecraft:barrel", 1));
        Plan p = new Planner(k, ad).plan("minecraft:barrel", 1, Map.of("minecraft:birch_log", 5, "minecraft:oak_log", 1));
        assertEquals(1, p.steps().size()); // consumed from birch, nothing gathered
    }

    @Test
    void whitelistRestrictsRawGathering() {
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.whitelist.add("minecraft:cobblestone");
        assertFalse(new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE).plan("minecraft:oak_log", 1, Map.of()).feasible());
        assertTrue(new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE).plan("minecraft:cobblestone", 1, Map.of()).feasible());
    }

    @Test
    void rareSourcesLoseToCommonOnes() {
        k.addSource("minecraft:stick", new Source(Source.Kind.BLOCK, "minecraft:dead_bush", 1, 1));
        var seen = new SeenIndex();
        seen.replace(Map.of("minecraft:oak_log", 20));
        Plan p = new Planner(k, ad, new dev.playertwo.core.plan.Preferences(), new ToolCatalog(), seen).plan("minecraft:stick", 4, Map.of());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:dead_bush")));
    }

    @Test
    void excludedSourceFallsBackToNextRoute() {
        // The diamond-outcome trap: sticks via dead bush is cheapest on paper, none is in sight,
        // the gather fails, and the replan must route through oak instead of retrying dead bush.
        k.addSource("minecraft:stick", new Source(Source.Kind.BLOCK, "minecraft:dead_bush", 1, 1));
        var planner = new Planner(k, ad);
        Plan p = planner.plan("minecraft:stick", 4, Map.of(), Set.of(), Map.of(), Map.of(),
                Set.of("minecraft:stick|BLOCK|minecraft:dead_bush"));
        assertTrue(p.feasible());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:dead_bush")));
    }

    @Test
    void followEscapesUndergroundInsteadOfIdling() {
        // Seed 42: a food order collapsed underground and Follow then stood in the cave
        // (escapeIfUnderground existed but had no callers). With no order queued, the
        // escape owns the tick: no following, no idle chore, still Follow afterwards.
        boolean[] underground = {true};
        int[] escapes = {0}, follows = {0};
        Body body = new Body() {
            public Map<String, Integer> inventory() { return Map.of(); }
            public Status gather(String item, int n, Source s) { return Status.SUCCESS; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { follows[0]++; return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public boolean escapeIfUnderground() { if (underground[0]) escapes[0]++; return underground[0]; }
            public int ownerIdleTicks() { return 100000; }
            public void say(String m) {}
        };
        var c = new Companion(body, new Planner(k, ad));
        c.tick();
        assertEquals(1, escapes[0]);
        assertEquals(0, follows[0], "escape pre-empts following/idle chores underground");
        assertTrue(c.goal() instanceof Goal.Follow && !c.idleDriven());
        underground[0] = false; // reached the surface / owner is down there too
        c.tick();
        assertEquals(1, follows[0], "ordinary Follow resumes once not escaping");
    }

    @Test
    void quantifiedWheatGrowsFromSeedAndChestBeatsGrowing() {
        // "get 5 wheat" is the goal; sources price chest < ripe harvest < grow.
        k.addSource("minecraft:wheat", new Source(Source.Kind.BLOCK, "minecraft:wheat", 1, 16));
        k.addSource("minecraft:wheat", new Source(Source.Kind.GROW, "minecraft:wheat", 1, 6, "minecraft:wheat_seeds"));
        k.addSource("minecraft:wheat_seeds", new Source(Source.Kind.BLOCK, "minecraft:short_grass", 0.3, 1));
        var seen = new SeenIndex(); seen.grows("minecraft:wheat"); // no ripe crop in sight
        var planner = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen);
        Plan bare = planner.plan("minecraft:wheat", 5, Map.of("minecraft:wheat_seeds", 8));
        assertTrue(bare.feasible(), "bare plot: grow is plannable: " + bare.steps());
        assertTrue(bare.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.source().kind() == Source.Kind.GROW && g.count() == 5), "" + bare.steps());
        // Unseen hay is never searched when growing is available (spec:
        // docs/planner-and-stability-spec.md; audit 3 run 51443388421 chose
        // [Gather hay_block, Craft wheat] over GROW with seeds+hoe+plot).
        k.addSource("minecraft:hay_block", new Source(Source.Kind.BLOCK, "minecraft:hay_block", 1, 1.5));
        k.addRecipe(new Recipe("hay_to_wheat", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:hay_block")), "minecraft:wheat", 9));
        seen.seenOnly("minecraft:hay_block");
        Plan noHaySearch = planner.plan("minecraft:wheat", 5, Map.of("minecraft:wheat_seeds", 8, "minecraft:stone_hoe", 1));
        assertTrue(noHaySearch.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.source().kind() == Source.Kind.GROW), "grow, never search unseen hay: " + noHaySearch.steps());
        assertTrue(noHaySearch.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && g.source().id().equals("minecraft:hay_block")), "" + noHaySearch.steps());
        // Hay actually in sight is legitimate and cheap: gather and dismantle.
        seen.replace(Map.of("minecraft:hay_block", 4));
        Plan seenHay = planner.plan("minecraft:wheat", 5, Map.of("minecraft:wheat_seeds", 8, "minecraft:stone_hoe", 1));
        assertTrue(seenHay.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.source().id().equals("minecraft:hay_block")), "seen hay wins: " + seenHay.steps());
        seen.replace(Map.of());
        // Seed is revolving: 3 seeds held for 5 wheat means plant now, not
        // search grass for 2 more seeds first (arena run 51448994276).
        Plan revolving = planner.plan("minecraft:wheat", 5, Map.of("minecraft:wheat_seeds", 3, "minecraft:stone_hoe", 1));
        assertTrue(revolving.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.source().kind() == Source.Kind.GROW && g.count() == 5), "" + revolving.steps());
        assertTrue(revolving.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && g.item().equals("minecraft:wheat_seeds")), "no upfront seed search: " + revolving.steps());
        Plan chest = planner.plan("minecraft:wheat", 5, Map.of("minecraft:wheat_seeds", 8),
                Set.of(), Map.of("minecraft:wheat", 5), Map.of(), Set.of());
        assertTrue(chest.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.source().kind() == Source.Kind.CHEST), "chest first: " + chest.steps());
        assertTrue(chest.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && g.source().kind() == Source.Kind.GROW), "no planting when chest covers it: " + chest.steps());
    }

    @Test
    void ranchFailureStillPlansWildHuntForSameAnimal() {
        // RANCH cow and MOB cow share the entity id: excluding the failed ranch route
        // by item|id alone also ruled out hunting wild cows, so cooked beef went
        // terminal underground. Exclusions are kind-aware now.
        k.addSource("minecraft:beef", new Source(Source.Kind.RANCH, "minecraft:cow", 2, 1, "minecraft:wheat"));
        k.addSource("minecraft:beef", new Source(Source.Kind.MOB, "minecraft:cow", 2, 4));
        var planner = new Planner(k, ad);
        Plan p = planner.plan("minecraft:beef", 2, Map.of("minecraft:wheat", 4), Set.of(), Map.of(), Map.of(),
                Set.of("minecraft:beef|RANCH|minecraft:cow"));
        assertTrue(p.feasible(), "wild hunt remains plannable after ranch failure: " + p.steps());
        assertTrue(p.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.source().kind() == Source.Kind.MOB && g.source().id().equals("minecraft:cow")), "" + p.steps());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && g.source().kind() == Source.Kind.RANCH), "" + p.steps());

        // And through the brain: ranch gather fails in the world, the replan hunts.
        Map<String, Integer> inv = new HashMap<>(Map.of("minecraft:wheat", 4));
        List<Source.Kind> gathered = new ArrayList<>();
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) {
                gathered.add(s.kind());
                if (s.kind() == Source.Kind.RANCH) return Status.FAILED;
                inv.merge(item, n, Integer::sum);
                return Status.SUCCESS;
            }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var c = new Companion(body, new Planner(k, ad));
        c.setGoal(new Goal.Obtain("minecraft:beef", 2));
        for (int i = 0; i < 30 && inv.getOrDefault("minecraft:beef", 0) < 2; i++) c.tick();
        assertEquals(2, inv.getOrDefault("minecraft:beef", 0), "gathered=" + gathered);
        assertEquals(List.of(Source.Kind.RANCH, Source.Kind.MOB), gathered);
    }

    @Test
    void interactionSourceConsumesItsTool() {
        k.addSource("minecraft:milk_bucket", new Source(Source.Kind.INTERACT, "minecraft:cow", 1, 4, "minecraft:bucket"));
        k.addSource("minecraft:bucket", new Source(Source.Kind.BLOCK, "minecraft:somewhere", 1, 1));
        Plan p = new Planner(k, ad).plan("minecraft:milk_bucket", 2, Map.of());
        assertTrue(p.feasible());
        assertEquals(2, ((Step.Gather) p.steps().get(0)).count()); // two buckets first
    }

    @Test
    void idleChoreStartsAfterOwnerStandsStillAndYieldsToCommands() {
        Map<String, Integer> inv = new HashMap<>();
        int[] ownerIdle = {0};
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { inv.merge(item, n, Integer::sum); return Status.SUCCESS; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public Status guardOwner() { return Status.RUNNING; }
            public int ownerIdleTicks() { return ownerIdle[0]; }
            public void say(String m) { throw new AssertionError("idle chores must be silent"); }
        };
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.preferred.add("oak");
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant("#minecraft:logs", 10));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        c.tick();
        assertTrue(c.goal() instanceof Goal.Follow);
        ownerIdle[0] = Companion.IDLE_AFTER_TICKS;
        c.tick();
        assertTrue(c.idleDriven());
        for (int i = 0; i < 10 && c.idleDriven(); i++) c.tick();
        assertEquals(10, inv.get("minecraft:oak_log"));
        assertTrue(c.goal() instanceof Goal.Follow);

        inv.clear(); c.tick(); assertTrue(c.idleDriven());
        ownerIdle[0] = 0; c.tick();
        assertTrue(c.goal() instanceof Goal.Follow && !c.idleDriven());
    }

    @Test
    void idleUndergroundEscapesInsteadOfPickingChore() {
        // Seed 1 foundation run 50752369662: the order ended underground, Follow picked
        // the idle log chore, and the gather wandered in place instead of escaping.
        Map<String, Integer> inv = new HashMap<>();
        int[] escapes = {0}, gathers = {0};
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { gathers[0]++; inv.merge(item, n, Integer::sum); return Status.SUCCESS; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public int ownerIdleTicks() { return 100_000; }
            public boolean escapeIfUnderground() { escapes[0]++; return true; } // below ground, escape under way
            public void say(String m) { throw new AssertionError("idle escape must be silent"); }
        };
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant("#minecraft:logs", 32));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        for (int i = 0; i < 10; i++) c.tick();
        assertTrue(escapes[0] > 0, "idle underground must drive the escape");
        assertEquals(0, gathers[0], "no idle chore may start while escaping");
        assertTrue(c.goal() instanceof Goal.Follow && !c.idleDriven(), "still following, no chore: " + c.goal());
    }

    @Test
    void idleLogGatherOnEscapeCooldownFailsCleanlyAndRests() {
        // Same run, escape already wedged and cooling down: escapeIfUnderground says no,
        // and the surface-resource gather fails at once with the blocked reason. The
        // chore must then rest, not retry (wander) every tick underground.
        Map<String, Integer> inv = new HashMap<>(Map.of("minecraft:oak_log", 19, "minecraft:oak_planks", 27));
        int[] gathers = {0};
        String[] problem = {""};
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) {
                gathers[0]++;
                problem[0] = "my last way out wedged near here and there is no " + s.id() + " in reach down here";
                return Status.FAILED;
            }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public int ownerIdleTicks() { return 100_000; }
            public boolean escapeIfUnderground() { return false; } // escape cooling down near the wedge
            public String problem() { return problem[0]; }
            public void say(String m) { throw new AssertionError("idle chores must be silent"); }
        };
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant("#minecraft:logs", 32));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        for (int i = 0; i < 100; i++) c.tick();
        System.out.println("cooldown idle log gathers=" + gathers[0] + " goal=" + c.goal() + " problem=" + c.problem());
        assertTrue(gathers[0] > 0 && gathers[0] <= 8, "bounded fail-fast attempts, no wander loop: " + gathers[0]);
        assertTrue(c.goal() instanceof Goal.Follow && !c.idleDriven(), "chore given up, back to following: " + c.goal());
        assertTrue(c.problem().contains("wedged"), "blocked reason surfaced: " + c.problem());
        int settled = gathers[0];
        for (int i = 0; i < 50; i++) c.tick();
        assertEquals(settled, gathers[0], "resting chore must not retry while it rests");
    }

    @Test
    void defaultIdleWantsFollowAPlayersProgression() throws Exception {
        var prefs = new dev.playertwo.core.plan.Preferences();
        try (var r = new java.io.InputStreamReader(getClass().getResourceAsStream("/playertwo/defaults.json"))) { prefs.load(r); }
        Map<String, Integer> inv = new HashMap<>();
        List<String> order = new ArrayList<>();
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { return Status.SUCCESS; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public Status guardOwner() { return Status.RUNNING; }
            public int ownerIdleTicks() { return 100000; }
            public void say(String m) {}
        };
        // The fixture only knows a wooden pickaxe recipe; give it the rest of the tool
        // progression so the tag wants have something feasible to plan, as in game.
        for (String tool : List.of("wooden_pickaxe", "wooden_axe", "wooden_shovel", "stone_pickaxe", "stone_axe", "stone_shovel", "stone_hoe", "shears"))
            k.addRecipe(new Recipe(tool, "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_planks")), "minecraft:" + tool, 1));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        for (int i = 0; i < 12; i++) {
            c.tick();
            if (!(c.goal() instanceof Goal.Obtain o)) break;
            order.add(o.item());
            inv.merge(o.item(), o.count(), Integer::sum);
            c.setGoal(new Goal.Follow());
        }
        System.out.println("idle progression order=" + order);
        assertTrue(order.size() >= 6, "order=" + order);
        // Default stocking first: one adequate tool per digging kind,
        // then the material idle wants. Fresh tools trigger no spares.
        assertEquals(List.of("minecraft:stone_pickaxe", "minecraft:stone_axe", "minecraft:stone_shovel",
                "minecraft:stone_hoe", "minecraft:shears", "minecraft:cobblestone"), order.subList(0, 6), "order=" + order);
    }

    @Test
    void shelterPlanksUseLogsAlreadyCarried() {
        // Shelter needs 52 planks = 13 logs. With 13 oak logs carried the plan is craft
        // only — gathering 13 more would mean inventory was ignored. With birch carried,
        // the tag plan picks birch planks instead of hunting oak.
        k.addRecipe(new Recipe("birch_planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:birch_log")), "minecraft:birch_planks", 4));
        var planner = new Planner(k, ad);
        Plan oak = planner.plan("minecraft:oak_planks", 52, Map.of("minecraft:oak_log", 13));
        assertTrue(oak.feasible());
        assertTrue(oak.steps().stream().noneMatch(st -> st instanceof Step.Gather), oak.steps().toString());
        var any = planner.planAny(List.of("minecraft:oak_planks", "minecraft:birch_planks"), 52,
                Map.of("minecraft:birch_log", 13), Set.of(), Map.of(), Map.of());
        assertTrue(any.isPresent());
        assertEquals("minecraft:birch_planks", any.get().item());
        assertTrue(any.get().plan().steps().stream().noneMatch(st -> st instanceof Step.Gather), any.get().plan().steps().toString());
    }

    @Test
    void toolsAreCraftedFromHeldLogsWithoutWaitingAndAStandingTableIsReused() {
        k.addRecipe(new Recipe("wpick", "playertwo:crafting_table", List.of(Ingredient.of(3, "minecraft:oak_planks"), Ingredient.of(2, "minecraft:stick")), "minecraft:wooden_pickaxe", 1));
        var planner = new Planner(k, ad);
        Plan own = planner.plan("minecraft:wooden_pickaxe", 1, Map.of("minecraft:oak_log", 4));
        assertTrue(own.steps().stream().anyMatch(s -> s instanceof Step.Craft c && c.recipe().id().equals("table")), "no table around: make one");
        Plan standing = planner.plan("minecraft:wooden_pickaxe", 1, Map.of("minecraft:oak_log", 4), Set.of("minecraft:crafting_table"));
        assertTrue(standing.steps().stream().noneMatch(s -> s instanceof Step.Craft c && c.recipe().id().equals("table")));

        Map<String, Integer> inv = new HashMap<>(Map.of("minecraft:oak_log", 4));
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { throw new AssertionError("nothing to gather"); }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.RUNNING; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public Status guardOwner() { return Status.RUNNING; }
            public void say(String m) {}
        };
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant("#playertwo:tool/pickaxe", 1));
        var c = new Companion(body, planner, prefs);
        c.tick();
        assertEquals(new Goal.Obtain("minecraft:wooden_pickaxe", 1), c.goal());
        c.tick();
        assertEquals(new Goal.Obtain("minecraft:wooden_pickaxe", 1), c.goal(), "a moving owner doesn't cancel a craft");
    }

    @Test
    void idleLogChoreFollowsTheTreesInView() {
        k.addSource("minecraft:birch_log", new Source(Source.Kind.BLOCK, "minecraft:birch_log", 1, 1));
        var seen = new SeenIndex();
        seen.prior("minecraft:oak_log", 1.3); seen.prior("minecraft:birch_log", 1.3);
        seen.replace(Map.of("minecraft:birch_log", 12));
        Map<String, Integer> inv = new HashMap<>();
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { return Status.RUNNING; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public Status guardOwner() { return Status.RUNNING; }
            public int ownerIdleTicks() { return 100000; }
            public void say(String m) {}
        };
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.preferred.add("oak");
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant("#minecraft:logs", 8));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), seen), prefs);
        c.tick(); c.tick();
        assertEquals("minecraft:birch_log", ((Goal.Obtain) c.goal()).item());
        seen.replace(Map.of("minecraft:oak_log", 12));
        for (int i = 0; i < 101; i++) c.tick();
        assertEquals("minecraft:oak_log", ((Goal.Obtain) c.goal()).item());
    }

    @Test
    void ingredientAlternativesFollowAvailabilityBeforePreference() {
        // Segment 51341988802: birch forest, torch plan cycled oak/spruce
        // charcoal to cap. Preference rank sorted before availability and the
        // tried-alternatives truncation (4) held only oak/spruce forms, so
        // birch charcoal was never tried. What is in view must rank first.
        for (String sp : List.of("spruce", "birch"))
            k.addSource("minecraft:" + sp + "_log", new Source(Source.Kind.BLOCK, "minecraft:" + sp + "_log", 1, 1));
        k.addRecipe(new Recipe("charcoal_any", "minecraft:smelting",
                List.of(Ingredient.of(1, "minecraft:oak_log", "minecraft:oak_wood",
                        "minecraft:spruce_log", "minecraft:spruce_wood", "minecraft:birch_log")),
                "minecraft:charcoal_block", 1));
        var seen = new SeenIndex();
        for (String sp : List.of("oak", "spruce", "birch")) seen.prior("minecraft:" + sp + "_log", 1.3);
        seen.replace(Map.of("minecraft:birch_log", 32));
        var prefs = new Preferences();
        prefs.preferred.addAll(List.of("oak", "spruce", "birch"));
        Plan p = new Planner(k, ad, prefs, new ToolCatalog(), seen)
                .plan("minecraft:charcoal_block", 2, Map.of("minecraft:furnace", 1), Set.of("minecraft:furnace"));
        assertTrue(p.feasible(), "charcoal plan feasible: " + p);
        // Both charcoal inputs come from birch in view (fuel may still use
        // the stub recipe; that is a different ingredient slot).
        assertTrue(p.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                        && g.item().equals("minecraft:birch_log") && g.count() >= 2),
                "birch in view wins over preferred unseen oak/spruce: " + p.steps());
    }

    @Test
    void idleLogChoreEndsWhenAnotherSpeciesMeetsTheTagStock() {
        // Seed 2026: 26 oak carried, idle chore Obtain oak_log x32; finishing the tree
        // in tidy brought the mixed log total past 32, but the chore kept gathering oak
        // (planAny is empty once stock is met, and that read as "keep the target").
        k.addSource("minecraft:birch_log", new Source(Source.Kind.BLOCK, "minecraft:birch_log", 1, 1));
        Map<String, Integer> inv = new HashMap<>(Map.of("minecraft:oak_log", 26));
        int[] gathers = {0}, tidies = {0};
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { gathers[0]++; return Status.RUNNING; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public Status tidyUp() { tidies[0]++; return Status.SUCCESS; }
            public int ownerIdleTicks() { return 100000; }
            public void say(String m) { throw new AssertionError("idle chores must be silent"); }
        };
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant("#minecraft:logs", 32));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        c.tick(); // Follow picks the chore
        assertEquals(new Goal.Obtain("minecraft:oak_log", 32), c.goal());
        assertTrue(c.idleDriven());
        c.tick(); // gathering oak
        assertEquals(1, gathers[0]);
        inv.put("minecraft:birch_log", 15); // tidy felled birch: 26 + 15 = 41 >= 32 stock
        c.tick();
        assertTrue(c.goal() instanceof Goal.Follow, "tag stock met by a mix ends the chore: " + c.goal());
        assertFalse(c.idleDriven());
        assertEquals(1, gathers[0], "no further gather once the tag stock is met");
        assertTrue(tidies[0] > 0, "tidy still runs before the chore finishes");
    }

    @Test
    void explicitOrderReplacingIdleChoreIsNotEndedByTagStock() {
        k.addSource("minecraft:birch_log", new Source(Source.Kind.BLOCK, "minecraft:birch_log", 1, 1));
        Map<String, Integer> inv = new HashMap<>(Map.of("minecraft:oak_log", 26));
        int[] gathers = {0};
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { gathers[0]++; return Status.RUNNING; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public int ownerIdleTicks() { return 100000; }
            public void say(String m) {}
        };
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant("#minecraft:logs", 32));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        c.tick();
        assertTrue(c.idleDriven());
        c.setGoal(new Goal.Obtain("minecraft:oak_log", 40)); // active order replaces the chore
        inv.put("minecraft:birch_log", 15); // tag total 41 >= 32, but the order wants 40 oak
        c.tick(); c.tick();
        assertEquals(new Goal.Obtain("minecraft:oak_log", 40), c.goal());
        assertFalse(c.idleDriven());
        assertTrue(gathers[0] > 0, "the explicit order keeps gathering its own species");
    }

    @Test
    void unloadHandsBackToWhatWasHappeningBefore() {
        List<String> said = new ArrayList<>();
        Status[] result = {Status.RUNNING};
        Body body = new Body() {
            public Map<String, Integer> inventory() { return Map.of(); }
            public Status gather(String item, int n, Source s) { return Status.RUNNING; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.RUNNING; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public Status guardOwner() { return Status.RUNNING; }
            public Status unload() { return result[0]; }
            public void say(String m) { said.add(m); }
        };
        var c = new Companion(body, new Planner(k, ad));
        c.setGoal(new Goal.Stay());
        c.setGoal(new Goal.Unload());
        c.tick();
        assertTrue(c.goal() instanceof Goal.Unload);
        result[0] = Status.SUCCESS; c.tick();
        assertTrue(c.goal() instanceof Goal.Stay);
        c.setGoal(new Goal.Unload()); result[0] = Status.FAILED; c.tick();
        assertTrue(c.goal() instanceof Goal.Stay);
        assertEquals(2, said.size());
    }

    @Test
    void guardMeansFollowAndFlattenIsUnderstood() {
        var parser = new CommandParser(List.of("minecraft:dirt"));
        assertEquals(new Goal.Follow(), parser.parse("guard me").orElseThrow());
        assertEquals(new Goal.Flatten(), parser.parse("flatten the area").orElseThrow());
        assertEquals(new Goal.Flatten(), parser.parse("level this ground").orElseThrow());
    }

    @Test
    void preferenceRankingMatchesWholeTokens() {
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.preferred.addAll(List.of("oak", "dark_oak"));
        assertEquals(0, prefs.rank("minecraft:oak_log"));
        assertEquals(1, prefs.rank("minecraft:dark_oak_log"));
        assertEquals(Integer.MAX_VALUE, prefs.rank("minecraft:birch_log"));
    }

    @Test
    void fewSeenIsNeverWorseThanUnseen() {
        var seen = new SeenIndex();
        seen.prior("minecraft:oak_log", 1.0);
        seen.replace(Map.of("minecraft:oak_log", 2));
        assertEquals(0.9, seen.factor(new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1)), 1e-9); // seen beats unseen search
        // without a prior, a few seen is 0.9 and none is the unseen default (10.0: probably biome-specific)
        seen.replace(Map.of("minecraft:other", 2));
        assertEquals(0.9, seen.factor(new Source(Source.Kind.BLOCK, "minecraft:other", 1, 1)), 1e-9);
        assertEquals(10.0, seen.factor(new Source(Source.Kind.BLOCK, "minecraft:none", 1, 1)), 1e-9);
        // Abundance beats mere presence, so bulk gathering picks the species filling the view.
        seen.replace(Map.of("minecraft:oak_log", 40, "minecraft:birch_log", 3));
        assertTrue(seen.factor(new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1))
                < seen.factor(new Source(Source.Kind.BLOCK, "minecraft:birch_log", 1, 1)));
        // The cap holds at every abundance, even under a prior below the abundance factors.
        seen.prior("minecraft:cheap", 0.5);
        for (int n : new int[] {1, 2, 8, 16, 32, 64}) {
            seen.replace(Map.of("minecraft:cheap", n));
            assertTrue(seen.factor(new Source(Source.Kind.BLOCK, "minecraft:cheap", 1, 1)) <= 0.5,
                    "seen x" + n + " worse than unseen prior");
        }
    }

    @Test
    void commandedOnlyAutonomyNeverStartsChores() {
        Map<String, Integer> inv = new HashMap<>();
        Body body = new Body() {
            public Map<String, Integer> inventory() { return inv; }
            public Status gather(String item, int n, Source s) { return Status.SUCCESS; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.SUCCESS; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public Status guardOwner() { return Status.RUNNING; }
            public int ownerIdleTicks() { return 100000; }
            public void say(String m) {}
        };
        var prefs = new dev.playertwo.core.plan.Preferences();
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant("#minecraft:logs", 10));
        var c = new Companion(body, new Planner(k, ad), prefs);
        var settings = new Settings();
        settings.autonomy = Settings.Autonomy.COMMANDED_ONLY;
        c.settings(settings);
        for (int i = 0; i < 5; i++) c.tick();
        assertTrue(c.goal() instanceof Goal.Follow && !c.idleDriven());
        settings.autonomy = Settings.Autonomy.ALWAYS;
        c.tick();
        assertTrue(c.idleDriven());
    }

    @Test
    void ripeCropInSightBeatsUnseenDismantlingRouteAndSticksComeFromPlanksNotLeaves() {
        // Wheat: ripe crop in sight (cost penalty 15 in the loader) vs crafting it back out of a hay bale
        // nobody has seen. The field in front of it must win.
        k.addSource("minecraft:wheat", new Source(Source.Kind.BLOCK, "minecraft:wheat", 1, 16));
        k.addSource("minecraft:hay_block", new Source(Source.Kind.BLOCK, "minecraft:hay_block", 1, 1.5));
        k.addRecipe(new Recipe("hay_to_wheat", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:hay_block")), "minecraft:wheat", 9));
        k.addRecipe(new Recipe("bread", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:wheat")), "minecraft:bread", 1));
        var seen = new dev.playertwo.core.knowledge.SeenIndex();
        seen.grows("minecraft:wheat");
        seen.replace(Map.of("minecraft:wheat", 12));
        var planner = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen);
        Plan p = planner.plan("minecraft:bread", 3, Map.of());
        assertTrue(p.feasible());
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Gather g && g.source().id().equals("minecraft:wheat")), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(s -> s instanceof Step.Craft c && c.recipe().id().equals("hay_to_wheat")), p.steps().toString());
        // Sticks: a rare leaf drop must not beat planks from a log.
        k.addSource("minecraft:stick", new Source(Source.Kind.BLOCK, "minecraft:jungle_leaves", 0.06, 1.2));
        Plan sticks = new Planner(k, ad).plan("minecraft:stick", 4, Map.of());
        assertTrue(sticks.steps().stream().noneMatch(s -> s instanceof Step.Gather g && g.source().id().contains("leaves")), sticks.steps().toString());
    }

    @Test
    void idleChoreTakesStoredHigherTierToolInsteadOfCraftingFirstTier() {
        Body body = new Body() {
            public Map<String, Integer> inventory() { return Map.of(); }
            public Map<String, Integer> stored() { return Map.of("minecraft:stone_pickaxe", 1); }
            public Status gather(String item, int n, Source s) { return Status.RUNNING; }
            public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport s) { return Status.RUNNING; }
            public Status followOwner(double d) { return Status.RUNNING; }
            public Status stay() { return Status.RUNNING; }
            public Status guardOwner() { return Status.RUNNING; }
            public int ownerIdleTicks() { return 100000; }
            public void say(String m) {}
        };
        var prefs = new Preferences();
        prefs.idleWants.add(new Preferences.IdleWant("#playertwo:tool/pickaxe", 1));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        for (int i = 0; i < 25; i++) c.tick(); // past the free-tool check cadence: the idle chore itself must choose it
        assertEquals(new Goal.Obtain("minecraft:stone_pickaxe", 1), c.goal());
    }

    @Test
    void charcoalAndTorchesUsePlanksAsFuelWhenNoCoalAvailable() {
        var nk = new Knowledge();
        nk.addRecipe(new Recipe("birch_planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:birch_log")), "minecraft:birch_planks", 4));
        nk.addRecipe(new Recipe("charcoal", "minecraft:smelting", List.of(Ingredient.of(1, "minecraft:birch_log", "minecraft:oak_log")), "minecraft:charcoal", 1));
        nk.addRecipe(new Recipe("torch", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:charcoal", "minecraft:coal"), Ingredient.of(1, "minecraft:stick")), "minecraft:torch", 4));
        Plan p = new Planner(nk, ad).plan("minecraft:torch", 8, Map.of("minecraft:birch_log", 10, "minecraft:furnace", 1, "minecraft:stick", 2));
        assertTrue(p.feasible(), p.missing().toString());
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Craft c && c.recipe().id().equals("birch_planks")), p.steps().toString());
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Craft c && c.recipe().id().equals("charcoal") && c.runs() == 2), p.steps().toString());
    }

    @Test
    void plankFuelScalesWithSmeltRuns() {
        // 3 smelts need 600 ticks = 2 planks (300 ticks each); 1 plank in inventory is not enough.
        Plan p = new Planner(k, ad).plan("minecraft:iron_ingot", 3,
                Map.of("minecraft:furnace", 1, "minecraft:raw_iron", 3, "minecraft:oak_planks", 1, "minecraft:oak_log", 1));
        assertTrue(p.feasible());
        // Fuel scales with runs: either more planks are crafted or charcoal is made
        // from the log (burning planks is penalised when charcoal is an option).
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Craft c
                && (c.recipe().id().equals("planks") || c.recipe().id().equals("coal_fuel_stub"))), p.steps().toString());
    }

    @Test
    void bloodStandingTierCheckedAndOrbTierPlanned() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/bloodmagic.json"))) { ad.load(r); }
        // Tier 3 altar recipe (heat = tier), tier 2 altar standing: plan builds the
        // upgrade gathering only the shortfall (20 of 28 runes), not a second altar.
        k.addRecipe(new Recipe("slate3", "bloodmagic:altar", List.of(Ingredient.of(1, "minecraft:oak_log")),
                "bloodmagic:infusedslate", 1, 3));
        var planner = new Planner(k, ad);
        Map<String,Integer> inv = new HashMap<>(Map.of("minecraft:oak_log", 1, "bloodmagic:blankrune", 20,
                "minecraft:stone_bricks", 8, "minecraft:glowstone", 4));
        Plan up = planner.plan("bloodmagic:infusedslate", 1, inv, Set.of("bloodmagic:altar", "bloodmagic:altar@2"));
        assertTrue(up.feasible(), up.steps().toString());
        assertTrue(up.steps().stream().anyMatch(st -> st instanceof Step.Build b
                && b.build().name().contains("blood altar")), up.steps().toString());
        // Tier 3 standing: no build, craft where it stands.
        Plan ok = planner.plan("bloodmagic:infusedslate", 1, Map.of("minecraft:oak_log", 1),
                Set.of("bloodmagic:altar", "bloodmagic:altar@3"));
        assertTrue(ok.feasible(), ok.steps().toString());
        assertTrue(ok.steps().stream().noneMatch(st -> st instanceof Step.Build), ok.steps().toString());
        // Orb tier: alchemy recipe declaring tier 3 gathers a magician-or-better orb,
        // never the weak orb also carried.
        k.addRecipe(new Recipe("alchemy3", "bloodmagic:alchemytable", List.of(Ingredient.of(1, "minecraft:oak_log")),
                "bloodmagic:reagentx", 1, 3));
        Plan orb = planner.plan("bloodmagic:reagentx", 1, Map.of("minecraft:oak_log", 1,
                "bloodmagic:alchemytable", 1, "bloodmagic:weakbloodorb", 1, "bloodmagic:magicianbloodorb", 1));
        assertTrue(orb.feasible(), orb.steps().toString());
    }

    @Test
    void arsSourceCostGathersCharcoalAndScribeTableBuilds() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/ars_nouveau.json"))) { ad.load(r); }
        k.addRecipe(new Recipe("gem", "ars_nouveau:imbuement", List.of(Ingredient.of(1, "minecraft:oak_log")),
                "ars_nouveau:source_gem", 1, 500));
        var planner = new Planner(k, ad);
        Plan p = planner.plan("ars_nouveau:source_gem", 1, Map.of("minecraft:oak_log", 1),
                Set.of("ars_nouveau:imbuement_chamber", "ars_nouveau:arcane_pedestal"));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().anyMatch(st -> st instanceof Step.Craft c
                && c.recipe().output().equals("minecraft:charcoal")), p.steps().toString());
        // Glyph recipe: planner builds the scribe table from a carried one.
        k.addRecipe(new Recipe("glyph", "ars_nouveau:glyph", List.of(Ingredient.of(1, "minecraft:oak_log")),
                "ars_nouveau:glyph_x", 1));
        Plan g = planner.plan("ars_nouveau:glyph_x", 1, Map.of("minecraft:oak_log", 1, "ars_nouveau:scribes_table", 1));
        assertTrue(g.feasible(), g.steps().toString());
        assertTrue(g.steps().stream().anyMatch(st -> st instanceof Step.Build b
                && b.build().name().contains("scribe")), g.steps().toString());
        // Relay + sourcelink kinds are named builds; relay extras gather the wand.
        var relay = dev.playertwo.core.blueprint.Blueprints.named("source relay").orElseThrow();
        assertEquals(3, relay.placements().size());
        assertTrue(dev.playertwo.core.blueprint.Blueprints.extras(relay)
                .containsKey("ars_nouveau:dominion_wand"));
        assertTrue(dev.playertwo.core.blueprint.Blueprints.named("mycelial sourcelink setup").isPresent());
    }

    @Test
    void settingsRoundTrip() {
        var s = new Settings();
        s.autonomy = Settings.Autonomy.OWNER_ONLY; s.llmEndpoint = "http://localhost:11434/v1/chat/completions"; s.llmModel = "llama3";
        var back = new Settings();
        back.load(new java.io.StringReader(s.toJson()));
        assertEquals(Settings.Autonomy.OWNER_ONLY, back.autonomy);
        assertTrue(back.llmEnabled());
    }

    @Test
    void mobHuntEnsuresSwordBeforeGather() {
        // Audit #5: MOB sources declared no equipment requirement, so a string hunt
        // planned bare fists. The source now declares sword:stone (hostile prey) and
        // the planner must craft it before the hunt step.
        k.addRecipe(new Recipe("stone_sword", "minecraft:crafting",
                List.of(Ingredient.of(2, "minecraft:cobblestone"), Ingredient.of(1, "minecraft:stick")),
                "minecraft:stone_sword", 1));
        k.addSource("minecraft:string", new Source(Source.Kind.MOB, "minecraft:spider", 1, 10, "sword:stone", false, null));
        Plan p = new Planner(k, ad).plan("minecraft:string", 1, Map.of());
        assertTrue(p.feasible(), p.steps().toString());
        int sword = -1, hunt = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            if (p.steps().get(i) instanceof Step.Craft c && c.recipe().output().endsWith("_sword")) sword = i;
            if (p.steps().get(i) instanceof Step.Gather g && g.source().kind() == Source.Kind.MOB) hunt = i;
        }
        assertTrue(sword >= 0 && hunt > sword, "sword crafted before hunt: " + p.steps());
    }

    @Test
    void dangerousMobEnsuresArmourSetBeforeGather() {
        // Enderman-tier prey declares armour:iron; every slot must be obtained
        // (here crafted from carried iron) before the pearl hunt.
        for (String[] piece : new String[][]{{"helmet", "5"}, {"chestplate", "8"}, {"leggings", "7"}, {"boots", "4"}})
            k.addRecipe(new Recipe("iron_" + piece[0], "minecraft:crafting",
                    List.of(Ingredient.of(Integer.parseInt(piece[1]), "minecraft:iron_ingot")),
                    "minecraft:iron_" + piece[0], 1));
        k.addRecipe(new Recipe("iron_sword", "minecraft:crafting",
                List.of(Ingredient.of(2, "minecraft:iron_ingot"), Ingredient.of(1, "minecraft:stick")),
                "minecraft:iron_sword", 1));
        k.addSource("minecraft:ender_pearl", new Source(Source.Kind.MOB, "minecraft:enderman", 1, 18, "sword:iron", false, "armour:iron"));
        Plan p = new Planner(k, ad).plan("minecraft:ender_pearl", 1,
                Map.of("minecraft:iron_ingot", 64, "minecraft:stick", 4));
        assertTrue(p.feasible(), p.steps().toString());
        int hunt = -1;
        Set<String> crafted = new HashSet<>();
        for (int i = 0; i < p.steps().size(); i++) {
            if (p.steps().get(i) instanceof Step.Craft c) crafted.add(c.recipe().output());
            if (p.steps().get(i) instanceof Step.Gather g && g.source().kind() == Source.Kind.MOB) {
                hunt = i;
                assertTrue(crafted.containsAll(Set.of("minecraft:iron_helmet", "minecraft:iron_chestplate",
                        "minecraft:iron_leggings", "minecraft:iron_boots", "minecraft:iron_sword")),
                        "full iron set + sword before hunt: " + p.steps());
            }
        }
        assertTrue(hunt >= 0, p.steps().toString());
    }

    @Test
    void equippedHunterPlansNoDuplicateKit() {
        k.addSource("minecraft:ender_pearl", new Source(Source.Kind.MOB, "minecraft:enderman", 1, 18, "sword:iron", false, "armour:iron"));
        Plan p = new Planner(k, ad).plan("minecraft:ender_pearl", 1, Map.of(
                "minecraft:diamond_sword", 1, "minecraft:diamond_helmet", 1, "minecraft:diamond_chestplate", 1,
                "minecraft:diamond_leggings", 1, "minecraft:diamond_boots", 1));
        assertTrue(p.feasible(), p.steps().toString());
        assertEquals(1, p.steps().size(), "only the hunt: " + p.steps());
    }

    @Test
    void shearToolRetainedMilkToolConsumed() {
        // Sampled interaction fact: shears stay in hand (ensure once for
        // 8 wool), buckets transform (one per milk). Before the fact,
        // 8 wool at yield 2 demanded 4 shears.
        k.addSource("minecraft:white_wool", new Source(Source.Kind.INTERACT, "minecraft:sheep", 2, 4, "minecraft:shears",
                false, null, Source.Search.SURFACE).withToolConsumed(false));
        k.addSource("minecraft:shears", new Source(Source.Kind.BLOCK, "minecraft:shears_block", 1, 1));
        Plan wool = new Planner(k, ad).plan("minecraft:white_wool", 8, Map.of("minecraft:shears", 1));
        assertTrue(wool.feasible(), wool.steps().toString());
        assertTrue(wool.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.item().equals("minecraft:shears")),
                "one carried shears is enough: " + wool.steps());
        k.addSource("minecraft:milk_bucket", new Source(Source.Kind.INTERACT, "minecraft:cow", 1, 4, "minecraft:bucket",
                false, null, Source.Search.SURFACE));
        k.addSource("minecraft:bucket", new Source(Source.Kind.BLOCK, "minecraft:bucket_block", 1, 1));
        Plan milk = new Planner(k, ad).plan("minecraft:milk_bucket", 2, Map.of("minecraft:bucket", 1));
        assertTrue(milk.feasible(), milk.steps().toString());
        assertTrue(milk.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.item().equals("minecraft:bucket")),
                "second milk needs a second bucket: " + milk.steps());
    }

    @Test
    void incidentalLootPricedByYieldDangerRarityNotExcluded() {
        // Loot exclusion table removed: incidental sources exist but lose
        // to primary routes on sampled yield + danger cost + rarity prior.
        var seen = new SeenIndex();
        seen.prior("minecraft:witch", HabitatRarity.prior(0.1));
        seen.prior("minecraft:wither_skeleton", HabitatRarity.prior(0.4));
        seen.prior("minecraft:skeleton", HabitatRarity.prior(0.6));
        seen.prior("minecraft:mooshroom", HabitatRarity.prior(1.0 / 60));
        seen.prior("minecraft:cow", HabitatRarity.prior(0.5));
        seen.prior("minecraft:oak_log", HabitatRarity.prior(0.3));
        k.addSource("minecraft:stick", new Source(Source.Kind.MOB, "minecraft:witch", 0.5, 12, "sword:stone"));
        Plan stick = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan("minecraft:stick", 4, Map.of());
        assertTrue(stick.feasible());
        assertTrue(stick.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:witch")),
                "sticks crafted, witch not hunted: " + stick.steps());
        k.addSource("minecraft:coal", new Source(Source.Kind.MOB, "minecraft:wither_skeleton", 0.33, 12, "sword:stone"));
        k.addSource("minecraft:coal", new Source(Source.Kind.BLOCK, "minecraft:coal_ore", 1, 2, "pickaxe:wood", true));
        Plan coal = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan("minecraft:coal", 4, Map.of());
        assertTrue(coal.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:wither_skeleton")),
                "coal mined, wither skeleton not hunted: " + coal.steps());
        k.addSource("minecraft:beef", new Source(Source.Kind.MOB, "minecraft:mooshroom", 2, 7.5, null));
        k.addSource("minecraft:beef", new Source(Source.Kind.MOB, "minecraft:cow", 2, 9, null));
        Plan beef = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan("minecraft:beef", 2, Map.of());
        assertTrue(beef.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:cow")),
                "beef from cow habitat, not mooshroom: " + beef.steps());
        // Seen incidental source stays gatherable (no exclusion): cobweb in sight.
        k.addSource("minecraft:string", new Source(Source.Kind.BLOCK, "minecraft:cobweb", 1, 5));
        var seenWeb = new SeenIndex(); seenWeb.replace(Map.of("minecraft:cobweb", 4));
        Plan string = new Planner(k, ad, new Preferences(), new ToolCatalog(), seenWeb).plan("minecraft:string", 1, Map.of());
        assertTrue(string.feasible() && string.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:cobweb")));
    }

    @Test
    void weaponAdequacyIsNotSwordOnly() {
        var tools = new ToolCatalog();
        assertTrue(tools.acceptable("weapon:iron").contains("minecraft:iron_axe"));
        assertTrue(tools.acceptable("weapon:iron").contains("minecraft:trident"));
        assertFalse(tools.acceptable("weapon:iron").contains("minecraft:stone_sword"));
    }

    @Test
    void cyclicProductionIsNamedNotSilent() {
        k.addRecipe(new Recipe("a_from_b", "minecraft:crafting", List.of(Ingredient.of(1, "test:b")), "test:a", 1));
        k.addRecipe(new Recipe("b_from_a", "minecraft:crafting", List.of(Ingredient.of(1, "test:a")), "test:b", 1));
        Plan p = new Planner(k, ad).plan("test:a", 1, Map.of());
        assertFalse(p.feasible());
        assertTrue(p.missing().toString().contains("cyclic production"), p.missing().toString());
    }

    @Test
    void unseenBlockedMobIsHuntedWhenItIsTheOnlySource() {
        // Ghast tear / prismarine shard: the mob is habitat-blocked while unseen in an
        // overworld arena, so the plan failed with "has to grow" instead of hunting.
        SeenIndex seen = new SeenIndex();
        seen.setBlocked(java.util.Set.of("minecraft:ghast", "minecraft:guardian"));
        k.addSource("minecraft:ghast_tear", new Source(Source.Kind.MOB, "minecraft:ghast", 0.5, 9, "weapon:stone"));
        Plan tear = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen)
                .plan("minecraft:ghast_tear", 1, Map.of("minecraft:iron_sword", 1, "minecraft:bow", 1, "minecraft:arrow", 64));
        assertTrue(tear.feasible(), tear.steps().toString());
        assertTrue(tear.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:ghast")),
                "only-source blocked mob is still hunted: " + tear.steps());

        k.addSource("minecraft:prismarine_shard", new Source(Source.Kind.MOB, "minecraft:guardian", 0.9, 15, "weapon:iron", false, "armour:iron"));
        Plan shard = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen)
                .plan("minecraft:prismarine_shard", 1, Map.of(
                        "minecraft:iron_sword", 1, "minecraft:bow", 1, "minecraft:arrow", 64,
                        "minecraft:iron_helmet", 1, "minecraft:iron_chestplate", 1,
                        "minecraft:iron_leggings", 1, "minecraft:iron_boots", 1));
        assertTrue(shard.feasible(), shard.steps().toString());
        assertTrue(shard.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:guardian")),
                "guardian hunt planned while unseen: " + shard.steps());
    }

    @Test
    void blockedHoglinStillLosesWhenAnOverworldSourceExists() {
        SeenIndex seen = new SeenIndex();
        seen.setBlocked(java.util.Set.of("minecraft:hoglin"));
        k.addSource("minecraft:leather", new Source(Source.Kind.MOB, "minecraft:hoglin", 0.4, 18, "weapon:iron"));
        k.addSource("minecraft:leather", new Source(Source.Kind.MOB, "minecraft:cow", 1.5, 9, "weapon:wood"));
        Plan p = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen)
                .plan("minecraft:leather", 1, Map.of("minecraft:iron_sword", 1));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:hoglin")),
                "hoglin stays blocked while cow leather is available: " + p.steps());
    }

    @Test
    void armedHunterDoesNotGatherArmourBeforeDangerousPrey() {
        // Enderman canopy and blaze farms already carry an iron sword and no armour.
        // Requiring a crafted iron set sent them searching for oak logs instead of hunting.
        for (String[] piece : new String[][]{{"helmet", "5"}, {"chestplate", "8"}, {"leggings", "7"}, {"boots", "4"}})
            k.addRecipe(new Recipe("iron_" + piece[0], "minecraft:crafting",
                    List.of(Ingredient.of(Integer.parseInt(piece[1]), "minecraft:iron_ingot")),
                    "minecraft:iron_" + piece[0], 1));
        k.addRecipe(new Recipe("iron_sword", "minecraft:crafting",
                List.of(Ingredient.of(2, "minecraft:iron_ingot"), Ingredient.of(1, "minecraft:stick")),
                "minecraft:iron_sword", 1));
        k.addSource("minecraft:ender_pearl", new Source(Source.Kind.MOB, "minecraft:enderman", 1, 18, "weapon:iron", false, "armour:iron"));
        Plan armed = new Planner(k, ad).plan("minecraft:ender_pearl", 1, Map.of("minecraft:iron_sword", 1, "minecraft:carved_pumpkin", 1));
        assertTrue(armed.feasible(), armed.steps().toString());
        assertTrue(armed.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.item().contains("log")),
                "armed hunter hunts instead of gathering logs for armour: " + armed.steps());
        assertTrue(armed.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:enderman")),
                armed.steps().toString());

        Plan unarmed = new Planner(k, ad).plan("minecraft:ender_pearl", 1,
                Map.of("minecraft:iron_ingot", 64, "minecraft:stick", 4));
        assertTrue(unarmed.feasible(), unarmed.steps().toString());
        assertTrue(unarmed.steps().stream().anyMatch(st -> st instanceof Step.Craft c && c.recipe().output().equals("minecraft:iron_chestplate")),
                "no weapon yet: armour is still prepared: " + unarmed.steps());
    }

    @Test
    void farChestFetchCostsOneTripPlusHandlingInsteadOfPerItemWalk() {
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 3.0));
        k.addRecipe(new Recipe("planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4));
        k.addRecipe(new Recipe("stick", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks")), "minecraft:stick", 4));
        var seen = new SeenIndex();
        seen.setFetchCosts(Map.of("minecraft:oak_planks", 4.1)); // 80 blocks east (0.1 + 80/20)
        Plan p = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen)
                .plan("minecraft:stick", 4, Map.of(), Set.of(), Map.of("minecraft:oak_planks", 2));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.source().kind() == Source.Kind.CHEST),
                "fetches carried planks from far chest instead of searching unseen trees: " + p.steps());
        assertTrue(p.cost() < 8.0, "one trip (~4.2) + craft (1.0), not 2*4.1: " + p.cost());
    }

    @Test
    void diamondPickaxeSatisfiesIronProspectingWithoutIronOrLogChain() {
        k.addRecipe(new Recipe("bplanks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:birch_log")), "minecraft:birch_planks", 4));
        k.addRecipe(new Recipe("bsticks", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks", "minecraft:birch_planks")), "minecraft:stick", 4));
        k.addRecipe(new Recipe("spick", "playertwo:crafting_table", List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")), "minecraft:stone_pickaxe", 1));
        k.addRecipe(new Recipe("ipick", "playertwo:crafting_table", List.of(Ingredient.of(3, "minecraft:iron_ingot"), Ingredient.of(2, "minecraft:stick")), "minecraft:iron_pickaxe", 1));
        k.clearSources("minecraft:raw_iron");
        k.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 4, "pickaxe:stone", true));
        k.addSource("minecraft:diamond", new Source(Source.Kind.BLOCK, "minecraft:diamond_ore", 1, 4, "pickaxe:iron", true));
        Plan p = new Planner(k, ad).plan("minecraft:diamond", 2, Map.of(
                "minecraft:diamond_pickaxe", 1, "minecraft:cobblestone", 64,
                "minecraft:stick", 16, "minecraft:birch_log", 1, "minecraft:crafting_table", 1));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && (g.item().equals("minecraft:raw_iron") || g.item().equals("minecraft:oak_log"))),
                "holding diamond_pickaxe must not gather raw_iron or oak_log: " + p.steps());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Craft c
                && c.recipe().output().equals("minecraft:iron_pickaxe")),
                "holding diamond_pickaxe must not craft iron_pickaxe: " + p.steps());
    }

    @Test
    void diamondPickaxeCarriedMeansNoIronPickaxeChainBeforeObsidianCasting() {
        k.addRecipe(new Recipe("spick", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")), "minecraft:stone_pickaxe", 1));
        k.addRecipe(new Recipe("ipick", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:iron_ingot"), Ingredient.of(2, "minecraft:stick")), "minecraft:iron_pickaxe", 1));
        k.addRecipe(new Recipe("smelt_iron", "minecraft:smelting", List.of(Ingredient.of(1, "minecraft:raw_iron")), "minecraft:iron_ingot", 1));
        k.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 4, "pickaxe:stone", true));
        k.addSource("minecraft:obsidian", new Source(Source.Kind.BLOCK, "minecraft:obsidian", 1, 51, "pickaxe:diamond", false, null, Source.Search.CAST, List.of("minecraft:water_bucket", "minecraft:bucket")));
        Plan p = new Planner(k, ad).plan("minecraft:obsidian", 10,
                Map.of("minecraft:diamond_pickaxe", 1, "minecraft:bucket", 1,
                        "minecraft:cobblestone", 64, "minecraft:stick", 8));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Craft c
                && c.recipe().output().equals("minecraft:iron_pickaxe")), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && g.item().equals("minecraft:raw_iron")), p.steps().toString());
    }

    @Test
    void customHigherTierPickaxeCoversLowerTierSparesWithoutItemNameHacks() {
        var customTools = new ToolCatalog();
        customTools.register("pickaxe", 3, "mod:cobalt_pickaxe");
        k.addRecipe(new Recipe("spick", "playertwo:crafting_table", List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")), "minecraft:stone_pickaxe", 1));
        k.addRecipe(new Recipe("ipick", "playertwo:crafting_table", List.of(Ingredient.of(3, "minecraft:iron_ingot"), Ingredient.of(2, "minecraft:stick")), "minecraft:iron_pickaxe", 1));
        k.addRecipe(new Recipe("smelt_iron", "minecraft:smelting", List.of(Ingredient.of(1, "minecraft:raw_iron")), "minecraft:iron_ingot", 1));
        k.clearSources("minecraft:raw_iron");
        k.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 4, "pickaxe:stone", true));
        k.addSource("minecraft:diamond", new Source(Source.Kind.BLOCK, "minecraft:diamond_ore", 1, 4, "pickaxe:iron", true));
        Plan p = new Planner(k, ad, new Preferences(), customTools, Availability.NONE).plan("minecraft:diamond", 2,
                Map.of("mod:cobalt_pickaxe", 1, "minecraft:cobblestone", 64, "minecraft:stick", 8, "minecraft:crafting_table", 1));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Craft c
                && c.recipe().output().equals("minecraft:iron_pickaxe")), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && g.item().equals("minecraft:raw_iron")), p.steps().toString());
    }

    @Test
    void exhaustingCarriedWoodOnSparesDoesNotTriggerWorldLogGatherForSticks() {
        k.addRecipe(new Recipe("bplanks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:birch_log")), "minecraft:birch_planks", 4));
        k.addRecipe(new Recipe("bsticks", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks", "minecraft:birch_planks")), "minecraft:stick", 4));
        k.addRecipe(new Recipe("spick", "playertwo:crafting_table", List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")), "minecraft:stone_pickaxe", 1));
        k.addSource("minecraft:diamond", new Source(Source.Kind.BLOCK, "minecraft:diamond_ore", 1, 4, "pickaxe:iron", true));
        Plan p = new Planner(k, ad).plan("minecraft:diamond", 2, Map.of(
                "minecraft:diamond_pickaxe", 1, "minecraft:cobblestone", 64,
                "minecraft:stick", 2, "minecraft:birch_log", 1, "minecraft:crafting_table", 1));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && g.item().equals("minecraft:oak_log")),
                "consuming carried birch_log on spares must not gather oak_log for extra sticks: " + p.steps());
    }

    @Test
    void unseenRareZeroHardnessBlockDoesNotBeatCraftingSticksFromLogs() {
        k.clearSources("minecraft:oak_log");
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 3.0, null, false, null, Source.Search.SURFACE));
        k.addSource("minecraft:stick", new Source(Source.Kind.BLOCK, "minecraft:dead_bush", 1.0052, 1.0, null, false, null, Source.Search.SURFACE));
        k.addRecipe(new Recipe("sword", "playertwo:crafting_table",
                List.of(Ingredient.of(2, "minecraft:cobblestone"), Ingredient.of(1, "minecraft:stick")),
                "minecraft:stone_sword", 1));
        var seen = new SeenIndex();
        seen.prior("minecraft:oak_log", HabitatRarity.prior(0.54));
        seen.prior("minecraft:dead_bush", HabitatRarity.prior(0.16));
        seen.replace(Map.of("minecraft:oak_log", 7));
        Plan seenOak = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan(
                "minecraft:stone_sword", 1, Map.of("minecraft:cobblestone", 2, "minecraft:crafting_table", 1));
        assertTrue(seenOak.feasible(), seenOak.toString());
        assertTrue(seenOak.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:dead_bush")),
                "seen oak tree must beat unseen dead_bush: " + seenOak.steps());
        seen.replace(Map.of());
        Plan unseenOak = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan(
                "minecraft:stone_sword", 1, Map.of("minecraft:cobblestone", 2, "minecraft:crafting_table", 1));
        assertTrue(unseenOak.feasible(), unseenOak.toString());
        assertTrue(unseenOak.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:dead_bush")),
                "common unseen oak_log must beat rare unseen dead_bush: " + unseenOak.steps());
        seen.replace(Map.of("minecraft:dead_bush", 2));
        Plan seenBush = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan(
                "minecraft:stone_sword", 1, Map.of("minecraft:cobblestone", 2, "minecraft:crafting_table", 1));
        assertTrue(seenBush.feasible(), seenBush.toString());
        assertTrue(seenBush.steps().stream().anyMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:dead_bush")),
                "actually seen dead_bush remains cheap to gather: " + seenBush.steps());
    }

    @Test
    void heldIronAndCheapPickaxesDoNotProspectIronOreForSpareBeforeDiamond() {
        k.addRecipe(new Recipe("ipick", "playertwo:crafting_table",
                List.of(Ingredient.of(3, "minecraft:iron_ingot"), Ingredient.of(2, "minecraft:stick")),
                "minecraft:iron_pickaxe", 1));
        k.clearSources("minecraft:raw_iron");
        k.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 4, "pickaxe:stone", true));
        k.addSource("minecraft:diamond", new Source(Source.Kind.BLOCK, "minecraft:diamond_ore", 1, 4, "pickaxe:iron", true));

        // 1 iron pickaxe + 8 stone pickaxes already held: must prospect diamond directly, not unseen iron_ore.
        Plan heldOneIron = new Planner(k, ad).plan("minecraft:diamond", 1, Map.of(
                "minecraft:iron_pickaxe", 1, "minecraft:stone_pickaxe", 8,
                "minecraft:cobblestone", 43, "minecraft:stick", 64,
                "minecraft:crafting_table", 1, "minecraft:furnace", 1));
        assertTrue(heldOneIron.feasible(), heldOneIron.steps().toString());
        assertTrue(heldOneIron.steps().stream().noneMatch(st -> st instanceof Step.Gather g
                && g.item().equals("minecraft:raw_iron")), heldOneIron.steps().toString());
        assertTrue(heldOneIron.steps().stream().noneMatch(st -> st instanceof Step.Craft c
                && c.recipe().output().equals("minecraft:iron_pickaxe")), heldOneIron.steps().toString());

        // Carried iron ingots still craft the spare iron pickaxe locally before diamond prospecting.
        Plan heldIngots = new Planner(k, ad).plan("minecraft:diamond", 1, Map.of(
                "minecraft:iron_pickaxe", 1, "minecraft:stone_pickaxe", 8,
                "minecraft:iron_ingot", 3, "minecraft:stick", 2, "minecraft:crafting_table", 1));
        assertTrue(heldIngots.feasible(), heldIngots.steps().toString());
        assertTrue(heldIngots.steps().stream().anyMatch(st -> st instanceof Step.Craft c
                && c.recipe().output().equals("minecraft:iron_pickaxe")), heldIngots.steps().toString());

        // With no iron pickaxe held at all, iron_ore -> iron_ingot -> iron_pickaxe is still required.
        Plan heldNone = new Planner(k, ad).plan("minecraft:diamond", 1, Map.of(
                "minecraft:stone_pickaxe", 8, "minecraft:cobblestone", 43,
                "minecraft:stick", 64, "minecraft:crafting_table", 1, "minecraft:furnace", 1));
        assertTrue(heldNone.feasible(), heldNone.steps().toString());
        assertTrue(heldNone.steps().stream().anyMatch(st -> st instanceof Step.Gather g
                && g.item().equals("minecraft:raw_iron")), heldNone.steps().toString());
        assertTrue(heldNone.steps().stream().anyMatch(st -> st instanceof Step.Craft c
                && c.recipe().output().equals("minecraft:iron_pickaxe")), heldNone.steps().toString());
    }

    @Test
    void obsidianWithZeroPickaxesPlansPickaxeRecoveryBeforeCastingObsidian() {
        k.addSource("minecraft:obsidian", new Source(Source.Kind.BLOCK, "minecraft:obsidian", 1, 51,
                "pickaxe:diamond", false, null, Source.Search.CAST, List.of("minecraft:water_bucket", "minecraft:bucket")));
        k.addSource("minecraft:water_bucket", new Source(Source.Kind.INTERACT, "minecraft:water", 1, 3, "minecraft:bucket"));
        k.addSource("minecraft:diamond", new Source(Source.Kind.BLOCK, "minecraft:diamond_ore", 1, 4, "pickaxe:iron", true));
        k.addRecipe(new Recipe("spick", "playertwo:crafting_table",
                List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")),
                "minecraft:stone_pickaxe", 1));
        k.addRecipe(new Recipe("ipick", "playertwo:crafting_table",
                List.of(Ingredient.of(3, "minecraft:iron_ingot"), Ingredient.of(2, "minecraft:stick")),
                "minecraft:iron_pickaxe", 1));
        k.addRecipe(new Recipe("dpick", "playertwo:crafting_table",
                List.of(Ingredient.of(3, "minecraft:diamond"), Ingredient.of(2, "minecraft:stick")),
                "minecraft:diamond_pickaxe", 1));

        Map<String, Integer> inv = Map.of(
                "minecraft:crafting_table", 1,
                "minecraft:furnace", 1,
                "minecraft:raw_iron", 4,
                "minecraft:coal", 8,
                "minecraft:cobblestone", 42,
                "minecraft:stick", 18,
                "minecraft:diamond", 1,
                "minecraft:water_bucket", 1);

        Plan p = new Planner(k, ad).plan("minecraft:obsidian", 10, inv);
        assertTrue(p.feasible(), "obsidian with carried pickaxe materials should be feasible: " + p);
        assertFalse(p.steps().isEmpty());
        assertInstanceOf(Step.Craft.class, p.steps().get(0),
                "first step should craft a pickaxe/prerequisite rather than gathering obsidian bare-handed: " + p.steps());

        int firstPickaxeCraft = -1;
        int diamondPickaxeCraft = -1;
        int obsidianGather = -1;
        for (int i = 0; i < p.steps().size(); i++) {
            Step st = p.steps().get(i);
            if (st instanceof Step.Craft c && c.recipe().output().endsWith("_pickaxe")) {
                if (firstPickaxeCraft < 0) firstPickaxeCraft = i;
                if (c.recipe().output().equals("minecraft:diamond_pickaxe")) diamondPickaxeCraft = i;
            }
            if (st instanceof Step.Gather g && g.item().equals("minecraft:obsidian") && obsidianGather < 0) {
                obsidianGather = i;
            }
        }
        assertTrue(firstPickaxeCraft >= 0, "expected a pickaxe craft step: " + p.steps());
        assertTrue(diamondPickaxeCraft >= 0, "expected diamond_pickaxe craft step: " + p.steps());
        assertTrue(obsidianGather > diamondPickaxeCraft,
                "obsidian gather must come after diamond_pickaxe craft: " + p.steps());
    }
}
