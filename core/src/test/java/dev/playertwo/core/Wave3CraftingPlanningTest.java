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
    void seenHerdStillRanchesAndUnseenCommonHerdKeepsProductionPrice() {
        var seen = new SeenIndex();
        seen.prior("minecraft:cow", 1.2);
        Source ranchCow = new Source(Source.Kind.RANCH, "minecraft:cow", 1, 18, "minecraft:wheat");
        assertEquals(1.0, seen.factor(ranchCow), 1e-9);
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
}
