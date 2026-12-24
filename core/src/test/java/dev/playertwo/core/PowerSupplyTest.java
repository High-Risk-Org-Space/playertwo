package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Power supply the companion can make itself: charcoal from gathered logs (the common fuel),
 * charcoal or coal coke in IE's blast furnace, charcoal out of a coke oven, a lava bucket
 * from a lava source for the smeltery, and the sacrifice order that fills a blood altar.
 */
class PowerSupplyTest {
    private static AdapterRegistry packs(String... names) throws IOException {
        AdapterRegistry ad = new AdapterRegistry();
        for (String f : names)
            try (var r = new InputStreamReader(PowerSupplyTest.class.getResourceAsStream("/playertwo/adapters/" + f + ".json"))) { ad.load(r); }
        ad.deriveFuel(java.util.Map.of("minecraft:coal",8.0,"minecraft:charcoal",8.0,"minecraft:oak_planks",1.5,"minecraft:birch_planks",1.5,"minecraft:stick",0.5));
        return ad;
    }

    @Test
    void charcoalFromLogsAloneBurnsPlanks() throws IOException {
        AdapterRegistry ad = packs("minecraft");
        Knowledge k = new Knowledge();
        k.addSource("minecraft:oak_log", new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1));
        k.addSource("minecraft:cobblestone", new Source(Source.Kind.BLOCK, "minecraft:stone", 1, 1));
        k.addRecipe(new Recipe("planks", "minecraft:crafting", List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4));
        k.addRecipe(new Recipe("furnace", "minecraft:crafting", List.of(Ingredient.of(8, "minecraft:cobblestone")), "minecraft:furnace", 1));
        k.addRecipe(new Recipe("charcoal", "minecraft:smelting",
                List.of(Ingredient.of(1, "minecraft:oak_log", "minecraft:birch_log")), "minecraft:charcoal", 1));
        // No coal anywhere and no charcoal yet: the first batch must burn planks from the
        // same trees (eight charcoal take six planks at one and a half smelts each).
        Plan p = new Planner(k, ad).plan("minecraft:charcoal", 8, Map.of());
        assertTrue(p.feasible(), () -> "no charcoal plan: " + p.steps());
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Craft c
                && c.recipe().id().equals("charcoal") && c.runs() == 8));
        int logs = p.steps().stream().filter(s -> s instanceof Step.Gather g && g.item().equals("minecraft:oak_log"))
                .mapToInt(s -> ((Step.Gather) s).count()).sum();
        assertTrue(logs >= 10, "8 logs to smelt and 2 more for fuel planks, planned " + logs);
        assertTrue(p.steps().stream().noneMatch(s -> s instanceof Step.Gather g
                && (g.item().equals("minecraft:coal") || g.item().equals("minecraft:charcoal"))));
        // Fuel is derived from burn registry: blast furnace and smoker burn planks too.
        assertEquals(1.5, ad.supportFor("minecraft:smelting").fuelPer("minecraft:oak_planks"));
        assertEquals(8.0, ad.supportFor("minecraft:smelting").fuelPer("minecraft:coal"));
        assertTrue(ad.supportFor("minecraft:blasting").fuel().contains("minecraft:oak_planks"));
        assertTrue(ad.supportFor("minecraft:smoking").fuel().contains("minecraft:oak_planks"));
    }

    @Test
    void blastFurnaceBurnsFourCharcoalOrOneCoalCoke() throws IOException {
        AdapterRegistry ad = packs("minecraft", "immersiveengineering");
        var extra = ad.extraInputs("immersiveengineering:blast_furnace");
        assertEquals(1, extra.size());
        assertEquals(List.of("immersiveengineering:coal_coke", "minecraft:charcoal"), extra.get(0).alternatives());
        assertEquals(1, extra.get(0).countFor("immersiveengineering:coal_coke"));
        assertEquals(4, extra.get(0).countFor("minecraft:charcoal"));

        Knowledge k = new Knowledge();
        List<Ingredient> inputs = new ArrayList<>(List.of(Ingredient.of(1, "minecraft:iron_ingot")));
        inputs.addAll(extra);
        k.addRecipe(new Recipe("steel", "immersiveengineering:blast_furnace", inputs, "immersiveengineering:ingot_steel", 1));
        var planner = new Planner(k, ad);
        Set<String> standing = Set.of("immersiveengineering:blast_furnace");
        assertTrue(planner.plan("immersiveengineering:ingot_steel", 1,
                Map.of("minecraft:iron_ingot", 1, "minecraft:charcoal", 4), standing).feasible(),
                "four charcoal cover the 60-second run");
        assertFalse(planner.plan("immersiveengineering:ingot_steel", 1,
                Map.of("minecraft:iron_ingot", 1, "minecraft:charcoal", 3), standing).feasible(),
                "three charcoal burn out before the steel is done");
        assertTrue(planner.plan("immersiveengineering:ingot_steel", 1,
                Map.of("minecraft:iron_ingot", 1, "immersiveengineering:coal_coke", 1), standing).feasible());
    }

    @Test
    void cokeOvenTurnsLogsIntoCharcoal() throws IOException {
        AdapterRegistry ad = packs("minecraft", "immersiveengineering");
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("coke_charcoal", "immersiveengineering:coke_oven",
                List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:charcoal", 1));
        var planner = new Planner(k, ad);
        assertTrue(planner.plan("minecraft:charcoal", 1, Map.of("minecraft:oak_log", 1),
                Set.of("immersiveengineering:coke_oven")).feasible(), "a standing coke oven makes charcoal");
        // With no oven standing the planner builds one from coke bricks and a hammer it can get.
        k.addSource("immersiveengineering:cokebrick", new Source(Source.Kind.BLOCK, "immersiveengineering:cokebrick", 1, 1));
        k.addSource("immersiveengineering:hammer", new Source(Source.Kind.BLOCK, "immersiveengineering:hammer", 1, 1));
        Plan p = planner.plan("minecraft:charcoal", 1, Map.of("minecraft:oak_log", 1));
        assertTrue(p.feasible());
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Build b && b.build().name().equals("coke oven")));
    }

    @Test
    void lavaBucketComesFromALavaSource() throws IOException {
        AdapterRegistry ad = packs("minecraft");
        Knowledge k = new Knowledge();
        ad.forEachExtraSource(k::addSource);
        Plan p = new Planner(k, ad).plan("minecraft:lava_bucket", 1, Map.of("minecraft:bucket", 1));
        assertTrue(p.feasible());
        assertTrue(p.steps().stream().anyMatch(s -> s instanceof Step.Gather g
                && g.item().equals("minecraft:lava_bucket") && g.source().kind() == Source.Kind.INTERACT
                && g.source().id().equals("minecraft:lava") && g.source().tool().equals("minecraft:bucket")));
    }

    @Test
    void sacrificeOrderParsesAndPersists() {
        var parser = new CommandParser(List.of());
        assertEquals(new Goal.Sacrifice(1000), parser.parse("sacrifice").orElseThrow());
        assertEquals(new Goal.Sacrifice(5000), parser.parse("sacrifice 5000 lp").orElseThrow());
        assertEquals(new Goal.Sacrifice(10000), parser.parse("fill the blood altar").orElseThrow());
        assertEquals(new Goal.Sacrifice(2000), parser.parse("fill the blood altar with 2000 lp").orElseThrow());
        assertEquals(new Goal.Sacrifice(1000), parser.parse("give blood").orElseThrow());
        // A chain: build the altar, fill it, then infuse on it.
        var chain = new CommandParser(List.of("bloodmagic:blankslate"))
                .parseOrder("build a tier 1 blood altar then sacrifice then get 1 bloodmagic:blankslate").orElseThrow();
        assertEquals(3, chain.goals().size());
        assertEquals(new Goal.Sacrifice(1000), chain.goals().get(1));
        assertEquals(new Goal.Sacrifice(3000),
                GoalCodec.fromJson(GoalCodec.toJson(new Goal.Sacrifice(3000))).orElseThrow());
        assertTrue(new Goal.Sacrifice(1000).finite());
        // Charging a bound orb's soul network is its own order, not filling the altar.
        assertEquals(new Goal.ChargeOrb(1000), parser.parse("charge the blood orb").orElseThrow());
        assertEquals(new Goal.ChargeOrb(5000), parser.parse("fill the soul network with 5000 lp").orElseThrow());
        assertEquals(new Goal.ChargeOrb(2000),
                GoalCodec.fromJson(GoalCodec.toJson(new Goal.ChargeOrb(2000))).orElseThrow());
        assertTrue(new Goal.ChargeOrb(1000).finite());
    }

    @Test
    void manaShortCraftGathersCharcoalRefuelsAndRetries() throws IOException {
        AdapterRegistry ad = packs("minecraft", "botania");
        Knowledge k = new Knowledge();
        k.addRecipe(new Recipe("terrasteel", "botania:terra_plate",
                List.of(Ingredient.of(1, "botania:manasteel_ingot")), "botania:terrasteel_ingot", 1));
        k.addSource("minecraft:charcoal", new Source(Source.Kind.BLOCK, "minecraft:charcoal", 1, 1));
        // A body whose first craft stops short of the pool's price (generation stopped),
        // reporting the shortfall in charcoal; after a refuel the craft succeeds.
        class ManaFake extends BuildTest.Fake {
            int shortBy = 40, refuels;
            @Override public int manaCharcoalNeeded() { return shortBy; }
            @Override public Status refuel() { refuels++; return Status.SUCCESS; }
            @Override public Set<String> nearbyStations() {
                return Set.of("botania:terra_plate", "botania:endoflame");
            }
            @Override public Status craft(Recipe r, int runs, dev.playertwo.core.adapter.RecipeSupport sup) {
                if (refuels == 0) { problem = "the mana pools hold 0 of the 500000 mana"; return Status.FAILED; }
                shortBy = 0;
                return super.craft(r, runs, sup);
            }
        }
        ManaFake f = new ManaFake();
        f.inv.put("botania:manasteel_ingot", 1);
        f.inv.put("minecraft:charcoal", 417); // planner-gathered sustained fuel, spent/wasted
        Companion c = new Companion(f, new Planner(k, ad));
        var settings = new Settings(); settings.autonomy = Settings.Autonomy.COMMANDED_ONLY; c.settings(settings);
        c.setGoal(new Goal.Obtain("botania:terrasteel_ingot", 1));
        for (int i = 0; i < 500 && f.inv.getOrDefault("botania:terrasteel_ingot", 0) < 1; i++) c.tick();
        assertEquals(1, f.inv.getOrDefault("botania:terrasteel_ingot", 0),
                "resupply round recovered the craft: " + f.said);
        assertEquals(1, f.refuels);
        assertTrue(f.inv.getOrDefault("minecraft:charcoal", 0) >= 417 + 40,
                "a 40-charcoal batch was gathered: " + f.inv);
    }
}
