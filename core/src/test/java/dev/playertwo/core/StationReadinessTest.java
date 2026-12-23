package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;

/**
 * Station readiness is declared in adapter packs, not re-encoded per mod in the
 * planner: level, fitted catalyst, consumable supply, charged supply and install
 * tiers all read the same generic standing entries ("station|level=n",
 * "station|fitted=id", "station|charge=n").
 */
class StationReadinessTest {
    Knowledge k = new Knowledge();
    AdapterRegistry ad = new AdapterRegistry();

    @BeforeEach
    void setUp() throws IOException {
        for (String f : List.of("botania", "create", "ars_nouveau", "bloodmagic", "industrialforegoing")) {
            try (var r = new InputStreamReader(getClass().getResourceAsStream("/playertwo/adapters/" + f + ".json"))) { ad.load(r); }
        }
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1));
        k.addSource("minecraft:charcoal", new Source(Source.Kind.BLOCK, "minecraft:charcoal", 1, 1));
        k.addSource("minecraft:coal", new Source(Source.Kind.BLOCK, "minecraft:coal", 1, 1));
    }

    @Test
    void packsDeclareReadiness() {
        assertTrue(ad.readiness("bloodmagic:altar").level());
        assertTrue(ad.readiness("industrialforegoing:laser_drill_ore").fitted());
        assertNotNull(ad.readiness("create:mixing").consumable());
        assertNotNull(ad.readiness("ars_nouveau:imbuement").consumable());
        assertNotNull(ad.readiness("botania:terra_plate").charge());
        assertEquals(500_000, ad.readiness("botania:terra_plate").charge().perRun());
        assertEquals(200_000, ad.readiness("botania:elven_trade").charge().opening());
        assertEquals(3, ad.installTier("bloodmagic:magicianbloodorb"));
        assertEquals(0, ad.installTier("minecraft:stick"));
        // Generation blocks are watched because the pack declares them, not hardcoded.
        assertTrue(ad.stations().contains("botania:endoflame"));
        assertTrue(ad.stations().contains("botania:mana_spreader"));
    }

    @Test
    void genericLevelEntryGatesStandingStation() {
        k.addRecipe(new Recipe("slate3", "bloodmagic:altar", List.of(Ingredient.of(1, "minecraft:oak_log")),
                "bloodmagic:infusedslate", 1, 3));
        var planner = new Planner(k, ad);
        Plan ok = planner.plan("bloodmagic:infusedslate", 1, Map.of("minecraft:oak_log", 1),
                Set.of("bloodmagic:altar", "bloodmagic:altar|level=3"));
        assertTrue(ok.feasible(), ok.steps().toString());
        assertTrue(ok.steps().stream().noneMatch(st -> st instanceof Step.Build), ok.steps().toString());
        Plan up = planner.plan("bloodmagic:infusedslate", 1,
                Map.of("minecraft:oak_log", 1, "bloodmagic:blankrune", 20,
                        "minecraft:stone_bricks", 8, "minecraft:glowstone", 4),
                Set.of("bloodmagic:altar", "bloodmagic:altar|level=2"));
        assertTrue(up.feasible(), up.steps().toString());
        assertTrue(up.steps().stream().anyMatch(st -> st instanceof Step.Build), up.steps().toString());
    }

    @Test
    void genericFittedEntryCreditsCatalyst() {
        k.addRecipe(new Recipe("laser", "industrialforegoing:laser_drill_ore",
                List.of(Ingredient.of(1, "industrialforegoing:laser_lens15")), "minecraft:coal_ore", 1));
        k.addSource("industrialforegoing:laser_lens15",
                new Source(Source.Kind.BLOCK, "industrialforegoing:laser_lens15", 1, 50));
        Plan p = new Planner(k, ad).plan("minecraft:coal_ore", 1, Map.of(),
                Set.of("industrialforegoing:ore_laser_base",
                        "industrialforegoing:ore_laser_base|fitted=industrialforegoing:laser_lens15"));
        assertTrue(p.feasible(), p.steps().toString());
        assertTrue(p.steps().stream().noneMatch(s -> s instanceof Step.Gather g
                && g.item().equals("industrialforegoing:laser_lens15")), p.steps().toString());
    }

    @Test
    void consumableTiersFollowRecipeLevel() {
        // Create heat 2: a blaze cake, never charcoal; the burner is held only
        // where the basin is not standing.
        k.addRecipe(new Recipe("hot", "create:mixing", List.of(Ingredient.of(1, "minecraft:oak_log")),
                "create:hotthing", 1, 2));
        k.addSource("create:blaze_cake", new Source(Source.Kind.BLOCK, "create:blaze_cake", 1, 5));
        k.addSource("create:blaze_burner", new Source(Source.Kind.BLOCK, "create:blaze_burner", 1, 5));
        var planner = new Planner(k, ad);
        Plan standing = planner.plan("create:hotthing", 1, Map.of("minecraft:oak_log", 1),
                Set.of("create:basin"));
        assertTrue(standing.feasible(), standing.steps().toString());
        assertTrue(standing.steps().stream().anyMatch(s -> s instanceof Step.Gather g
                && g.item().equals("create:blaze_cake")), standing.steps().toString());
        assertTrue(standing.steps().stream().noneMatch(s -> s instanceof Step.Gather g
                && (g.item().equals("minecraft:charcoal") || g.item().equals("create:blaze_burner"))),
                standing.steps().toString());
        // Ars source 266: two charcoal (133 each), gathered like any supply.
        k.addRecipe(new Recipe("glyph", "ars_nouveau:imbuement", List.of(Ingredient.of(1, "minecraft:oak_log")),
                "ars_nouveau:thing", 1, 266));
        Plan ars = planner.plan("ars_nouveau:thing", 1, Map.of("minecraft:oak_log", 1),
                Set.of("ars_nouveau:imbuement_chamber"));
        assertTrue(ars.feasible(), ars.steps().toString());
        assertTrue(ars.steps().stream().anyMatch(s -> s instanceof Step.Gather g
                && g.item().equals("minecraft:charcoal") && g.count() >= 2), ars.steps().toString());
    }

    @Test
    void chargeCreditAndSuppliedBy() {
        k.addRecipe(new Recipe("terra", "botania:terra_plate", List.of(Ingredient.of(1, "minecraft:oak_log")),
                "botania:terrasteel_ingot", 1));
        var planner = new Planner(k, ad);
        // Dry standing plate: supply layout planned, charcoal gathered for the run.
        Plan dry = planner.plan("botania:terrasteel_ingot", 1,
                Map.of("minecraft:oak_log", 1, "botania:mana_pool", 1, "botania:mana_spreader", 1,
                        "botania:endoflame", 4, "minecraft:dirt", 4, "botania:spark", 2),
                Set.of("botania:terra_plate"));
        assertTrue(dry.feasible(), dry.steps().toString());
        assertTrue(dry.steps().stream().anyMatch(s -> s instanceof Step.Build b
                && b.build().name().equals("terra mana supply")), dry.steps().toString());
        // Charged: no supply, no charcoal.
        Plan charged = planner.plan("botania:terrasteel_ingot", 1, Map.of("minecraft:oak_log", 1),
                Set.of("botania:terra_plate", "botania:terra_plate|charge=500000"));
        assertTrue(charged.feasible(), charged.steps().toString());
        assertTrue(charged.steps().stream().noneMatch(s -> s instanceof Step.Build
                || s instanceof Step.Gather g && g.item().equals("minecraft:charcoal")),
                charged.steps().toString());
        // Generation standing: no supply layout, charcoal still gathered.
        Plan supplied = planner.plan("botania:terrasteel_ingot", 1, Map.of("minecraft:oak_log", 1),
                Set.of("botania:terra_plate", "botania:endoflame"));
        assertTrue(supplied.feasible(), supplied.steps().toString());
        assertTrue(supplied.steps().stream().noneMatch(s -> s instanceof Step.Build), supplied.steps().toString());
        assertTrue(supplied.steps().stream().anyMatch(s -> s instanceof Step.Gather g
                && g.item().equals("minecraft:charcoal")), supplied.steps().toString());
    }
}
