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
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1));
        k.addSource("minecraft:cobblestone", new Source(Source.Kind.BLOCK, "minecraft:stone", 1, 1));
        k.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 3));
        k.addRecipe(new Recipe("planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4));
        k.addRecipe(new Recipe("sticks", "minecraft:crafting", List.of(Ingredient.of(2, "minecraft:oak_planks")), "minecraft:stick", 4));
        k.addRecipe(new Recipe("table", "minecraft:crafting", List.of(Ingredient.of(4, "minecraft:oak_planks")), "minecraft:crafting_table", 1));
        k.addRecipe(new Recipe("furnace", "minecraft:crafting", List.of(Ingredient.of(8, "minecraft:cobblestone")), "minecraft:furnace", 1));
        k.addRecipe(new Recipe("ingot", "minecraft:smelting", List.of(Ingredient.of(1, "minecraft:raw_iron")), "minecraft:iron_ingot", 1));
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
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant(List.of("minecraft:oak_planks"), 4, true, false));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        c.setGoal(new Goal.Obtain("minecraft:oak_log", 7));
        for (int i = 0; i < 200; i++) c.tick();
        assertEquals(7, inv.get("minecraft:oak_log"), "the logs asked for are still there");
        assertTrue(inv.getOrDefault("minecraft:oak_planks", 0) >= 4, "the chore still got done, with a log of its own");
    }

    @Test
    void toolPrerequisiteIsPlannedBeforeTheBlockThatNeedsIt() {
        k.addRecipe(new Recipe("wpick", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:oak_planks"), Ingredient.of(2, "minecraft:stick")), "minecraft:wooden_pickaxe", 1));
        k.addRecipe(new Recipe("spick", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:cobblestone"), Ingredient.of(2, "minecraft:stick")), "minecraft:stone_pickaxe", 1));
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
    void ownedToolIsNotRecrafted() {
        k.clearSources("minecraft:raw_iron");
        k.addSource("minecraft:raw_iron", new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 3, "pickaxe:stone"));
        Plan p = new Planner(k, ad).plan("minecraft:raw_iron", 2, Map.of("minecraft:iron_pickaxe", 1));
        assertEquals(1, p.steps().size());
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
                Set.of("minecraft:stick|minecraft:dead_bush"));
        assertTrue(p.feasible());
        assertTrue(p.steps().stream().noneMatch(st -> st instanceof Step.Gather g && g.source().id().equals("minecraft:dead_bush")));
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
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant(List.of("minecraft:birch_log", "minecraft:oak_log"), 10));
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
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        for (int i = 0; i < 12; i++) {
            c.tick();
            if (!(c.goal() instanceof Goal.Obtain o)) break;
            order.add(o.item());
            inv.merge(o.item(), o.count(), Integer::sum);
            c.setGoal(new Goal.Follow());
        }
        assertTrue(order.size() >= 7, "order=" + order);
        assertEquals(List.of("minecraft:wooden_pickaxe", "minecraft:wooden_axe", "minecraft:wooden_shovel",
                "minecraft:stone_pickaxe", "minecraft:stone_axe", "minecraft:stone_shovel", "minecraft:cobblestone"), order.subList(0, 7));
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
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant(List.of("minecraft:wooden_pickaxe"), 1, true, false));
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
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant(List.of("minecraft:oak_log", "minecraft:birch_log"), 8));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), seen), prefs);
        c.tick(); c.tick();
        assertEquals("minecraft:birch_log", ((Goal.Obtain) c.goal()).item());
        seen.replace(Map.of("minecraft:oak_log", 12));
        for (int i = 0; i < 101; i++) c.tick();
        assertEquals("minecraft:oak_log", ((Goal.Obtain) c.goal()).item());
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
        assertEquals(1.0, seen.factor(new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1)), 1e-9);
        // without a prior, a few seen is 1.5 and none is the unseen default (10.0: probably biome-specific)
        seen.replace(Map.of("minecraft:other", 2));
        assertEquals(1.5, seen.factor(new Source(Source.Kind.BLOCK, "minecraft:other", 1, 1)), 1e-9);
        assertEquals(10.0, seen.factor(new Source(Source.Kind.BLOCK, "minecraft:none", 1, 1)), 1e-9);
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
        prefs.idleWants.add(new dev.playertwo.core.plan.Preferences.IdleWant(List.of("minecraft:oak_log"), 10));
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
        prefs.idleWants.add(new Preferences.IdleWant(
                List.of("minecraft:wooden_pickaxe", "minecraft:stone_pickaxe", "minecraft:iron_pickaxe"), 1, true, false));
        var c = new Companion(body, new Planner(k, ad, prefs, new ToolCatalog(), Availability.NONE), prefs);
        for (int i = 0; i < 25; i++) c.tick(); // past the free-tool check cadence: the idle chore itself must choose it
        assertEquals(new Goal.Obtain("minecraft:stone_pickaxe", 1), c.goal());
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
}
