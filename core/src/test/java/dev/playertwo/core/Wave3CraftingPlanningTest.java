package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

class Wave3CraftingPlanningTest {
    Knowledge k = new Knowledge();
    AdapterRegistry ad = new AdapterRegistry();

    @BeforeEach
    void setUp() throws IOException {
        try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/minecraft.json"))) { ad.load(r); }
        ad.deriveFuel(Map.of("minecraft:coal", 8.0, "minecraft:charcoal", 8.0, "minecraft:oak_planks", 1.5,
                "minecraft:birch_planks", 1.5, "minecraft:birch_log", 1.5, "minecraft:oak_log", 1.5, "minecraft:stick", 0.5));
    }

    private static boolean gathers(Plan p, String sourceId) {
        return p.steps().stream().anyMatch(s -> s instanceof Step.Gather g && g.source().id().equals(sourceId));
    }

    /** get 8 torch from birch charcoal: oak logs ruled out, birch logs carried, sticks must come from the birch. */
    @Test
    void torchSticksComeFromHeldBirchLogsNotDeadBushes() {
        List<String> planks = new ArrayList<>();
        for (String w : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "bamboo", "crimson", "warped")) {
            String pl = "minecraft:" + w + "_planks";
            planks.add(pl);
            String lg = w.equals("bamboo") ? "minecraft:bamboo_block" : "minecraft:" + w + "_log";
            // Oak is the cheap, preferred wood on paper; the others cost more to search for.
            double cost = w.equals("oak") ? 0.5 : w.equals("birch") ? 3 : 6;
            k.addSource(lg, new Source(Source.Kind.BLOCK, lg, 1, cost));
            k.addRecipe(new Recipe(pl, "minecraft:crafting", List.of(Ingredient.of(1, lg)), pl, w.equals("bamboo") ? 2 : 4));
        }
        k.addSource("minecraft:stick", new Source(Source.Kind.BLOCK, "minecraft:dead_bush", 0.95, 1));
        k.addRecipe(new Recipe("minecraft:stick", "minecraft:crafting", List.of(Ingredient.of(2, planks.toArray(new String[0]))), "minecraft:stick", 4));
        k.addRecipe(new Recipe("minecraft:charcoal", "minecraft:smelting", List.of(Ingredient.of(1, "minecraft:birch_log", "minecraft:oak_log")), "minecraft:charcoal", 1));
        k.addRecipe(new Recipe("minecraft:torch", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:coal", "minecraft:charcoal"), Ingredient.of(1, "minecraft:stick")), "minecraft:torch", 4));
        Set<String> excluded = new HashSet<>();
        for (String f : List.of("", "stripped_")) for (String w : List.of("_log", "_wood"))
            excluded.add("minecraft:" + f + "oak" + w + "|BLOCK|minecraft:" + f + "oak" + w);
        var seen = new SeenIndex();
        seen.replace(Map.of("minecraft:birch_log", 8));
        Plan p = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan("minecraft:torch", 8,
                Map.of("minecraft:birch_log", 7, "minecraft:furnace", 1, "minecraft:stone_pickaxe", 1),
                Set.of(), Map.of(), Map.of(), excluded);
        System.out.println("TORCHPLAN " + p.steps().stream().filter(x -> x instanceof Step.Gather).toList());
        assertTrue(p.feasible(), p.toString());
        assertFalse(gathers(p, "minecraft:dead_bush"), "sticks should be crafted from held birch logs: " + p.steps());
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Craft c && c.recipe().output().equals("minecraft:stick")),
                "sticks should be crafted: " + p.steps());
    }

    /** outcome: diamond age kit: leather for the book comes from cows, not ranching unseen rare mooshrooms. */
    @Test
    void leatherForBookDoesNotRanchUnseenMooshrooms() {
        for (String m : List.of("mooshroom", "cow")) { // registry order: mooshroom before cow
            k.addSource("minecraft:leather", new Source(Source.Kind.MOB, "minecraft:" + m, 1.0, 9.0, "weapon:wood"));
            k.addSource("minecraft:leather", new Source(Source.Kind.RANCH, "minecraft:" + m, 1.0, 18.0, "minecraft:wheat"));
        }
        k.addSource("minecraft:wheat", new Source(Source.Kind.BLOCK, "minecraft:wheat", 1, 4));
        k.addRecipe(new Recipe("minecraft:book", "minecraft:crafting", List.of(Ingredient.of(3, "minecraft:paper"), Ingredient.of(1, "minecraft:leather")), "minecraft:book", 1));
        var seen = new SeenIndex();
        seen.prior("minecraft:cow", HabitatRarity.prior(0.6));
        seen.prior("minecraft:mooshroom", HabitatRarity.prior(0.019));
        Plan p = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan("minecraft:book", 1,
                Map.of("minecraft:paper", 3, "minecraft:diamond_sword", 1));
        System.out.println("LEATHERPLAN " + p.steps().stream().filter(x -> x instanceof Step.Gather).toList());
        assertTrue(p.feasible(), p.toString());
        assertFalse(gathers(p, "minecraft:mooshroom"), "leather should come from cows: " + p.steps());
        assertTrue(gathers(p, "minecraft:cow"), "leather should come from cows: " + p.steps());
    }

    @Test
    void seenHerdStillRanchesAndUnseenHerdReflectsHabitatPrior() {
        var seen = new SeenIndex();
        seen.prior("minecraft:cow", 1.2);
        seen.prior("minecraft:mooshroom", 8.6);
        Source ranchCow = new Source(Source.Kind.RANCH, "minecraft:cow", 1, 18, "minecraft:wheat");
        Source ranchMooshroom = new Source(Source.Kind.RANCH, "minecraft:mooshroom", 1, 18, "minecraft:wheat");
        assertEquals(1.2, seen.factor(ranchCow), 1e-9);
        assertTrue(seen.factor(ranchCow) < seen.factor(ranchMooshroom));
        seen.replace(Map.of("minecraft:cow", 4));
        assertEquals(0.35, seen.factor(ranchCow), 1e-9);
    }

    /** Partial log holdings (< 4) must not mark the 4-log oak_wood recipe as made-from-held. */
    @Test
    void planksDoNotDetourThroughOakWoodWithPartialLogs() {
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 3.0));
        k.addRecipe(new Recipe("minecraft:oak_wood", "minecraft:crafting",
                List.of(Ingredient.of(4, "minecraft:oak_log")), "minecraft:oak_wood", 3));
        k.addRecipe(new Recipe("minecraft:oak_planks", "minecraft:crafting",
                List.of(Ingredient.of(1, "minecraft:oak_log", "minecraft:oak_wood")), "minecraft:oak_planks", 4));
        var seen = new SeenIndex();
        seen.replace(Map.of("minecraft:oak_log", 4));
        Plan p = new Planner(k, ad, new Preferences(), new ToolCatalog(), seen).plan(
                "minecraft:oak_planks", 4, Map.of("minecraft:oak_log", 0));
        assertTrue(p.feasible(), p.toString());
        assertFalse(p.steps().stream().anyMatch(s -> s instanceof Step.Craft c && c.recipe().output().equals("minecraft:oak_wood")),
                "planks should come straight from oak_log, not oak_wood: " + p.steps());
    }

    /** In a birch forest (empty hand), torch plan must use seen birch logs for charcoal, fuel, and sticks — never unseen oak/oak_wood/spruce/coal. */
    @Test
    void torchInBirchForestUsesBirchCharcoalAndBirchPlanksWithoutUnseenWoodOrCoal() {
        List<String> planks = new ArrayList<>();
        for (String w : List.of("oak", "spruce", "birch")) {
            String log = "minecraft:" + w + "_log";
            String wood = "minecraft:" + w + "_wood";
            String pl = "minecraft:" + w + "_planks";
            planks.add(pl);
            k.addSource(log, new Source(Source.Kind.BLOCK, log, 1, 3.0));
            k.addRecipe(new Recipe(wood, "minecraft:crafting", List.of(Ingredient.of(4, log)), wood, 3));
            k.addRecipe(new Recipe(pl, "minecraft:crafting", List.of(Ingredient.of(1, log, wood)), pl, 4));
        }
        k.addSource("minecraft:coal", new Source(Source.Kind.BLOCK, "minecraft:coal_ore", 1, 4.0, "pickaxe:wood", true));
        k.addRecipe(new Recipe("minecraft:stick", "minecraft:crafting",
                List.of(Ingredient.of(2, planks.toArray(new String[0]))), "minecraft:stick", 4));
        k.addRecipe(new Recipe("minecraft:charcoal", "minecraft:smelting",
                List.of(Ingredient.of(1, "minecraft:oak_log", "minecraft:oak_wood", "minecraft:spruce_log", "minecraft:spruce_wood", "minecraft:birch_log", "minecraft:birch_wood")),
                "minecraft:charcoal", 1));
        k.addRecipe(new Recipe("minecraft:torch", "minecraft:crafting",
                List.of(Ingredient.of(1, "minecraft:charcoal", "minecraft:coal"), Ingredient.of(1, "minecraft:stick")),
                "minecraft:torch", 4));
        var seen = new SeenIndex();
        for (String w : List.of("oak", "spruce", "birch")) seen.prior("minecraft:" + w + "_log", 1.5);
        seen.prior("minecraft:coal_ore", 2.0);
        seen.replace(Map.of("minecraft:birch_log", 16));
        var prefs = new Preferences();
        prefs.preferred.addAll(List.of("oak", "spruce", "birch"));
        Plan p = new Planner(k, ad, prefs, new ToolCatalog(), seen).plan("minecraft:torch", 8,
                Map.of("minecraft:furnace", 1, "minecraft:stone_pickaxe", 1));
        assertTrue(p.feasible(), p.toString());
        assertTrue(p.steps().stream().allMatch(st -> !(st instanceof Step.Gather g) || g.item().equals("minecraft:birch_log")),
                "should only gather seen birch_log: " + p.steps());
        assertFalse(p.steps().stream().anyMatch(st -> st instanceof Step.Craft c && c.recipe().output().endsWith("_wood")),
                "should never detour through *_wood: " + p.steps());
    }
}
