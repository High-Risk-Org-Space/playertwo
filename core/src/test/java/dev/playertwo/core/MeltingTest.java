package dev.playertwo.core;

import com.google.gson.JsonParser;
import dev.playertwo.core.adapter.Melting;
import dev.playertwo.core.adapter.RecipeJson;
import dev.playertwo.core.knowledge.Ingredient;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MeltingTest {
    private static com.google.gson.JsonObject json(String s) { return JsonParser.parseString(s).getAsJsonObject(); }

    @Test void readsMeltingAlloyAndFuelRecipes() {
        var melt = RecipeJson.melting(json("""
                {"type":"tconstruct:ore_melting","ingredient":{"tag":"forge:raw_materials/iron"},
                 "result":{"amount":90,"tag":"forge:molten_iron"},"temperature":800}""")).orElseThrow();
        assertEquals(List.of("#forge:raw_materials/iron"), melt.items());
        assertEquals(new RecipeJson.Fluid("#forge:molten_iron", 90), melt.result());
        assertEquals(800, melt.temperature());
        var alloy = RecipeJson.alloy(json("""
                {"inputs":[{"amount":90,"tag":"forge:molten_copper"},{"amount":90,"tag":"forge:molten_gold"}],
                 "result":{"amount":180,"fluid":"tconstruct:molten_rose_gold"},"temperature":550}""")).orElseThrow();
        assertEquals(2, alloy.inputs().size());
        assertEquals(new RecipeJson.Fluid("tconstruct:molten_rose_gold", 180), alloy.result());
        var fuel = RecipeJson.fuel(json("""
                {"fluid":{"amount":50,"fluid":"minecraft:lava"},"temperature":1000}""")).orElseThrow();
        assertEquals("minecraft:lava", fuel.fluid().name());
        assertEquals(1000, fuel.temperature());
    }

    private static Melting metals() {
        var m = new Melting();
        m.add("iron", 10, List.of("minecraft:iron_nugget"), 800);
        m.add("iron", 90, List.of("minecraft:iron_ingot", "minecraft:raw_iron"), 800);
        m.add("copper", 90, List.of("minecraft:raw_copper"), 500);
        m.add("gold", 90, List.of("minecraft:raw_gold"), 700);
        m.alloy(List.of(new Melting.Part("copper", 90), new Melting.Part("gold", 90)), new Melting.Part("rose_gold", 180), 550);
        return m;
    }

    @Test void picksIngotSizedThingsToMeltAndNeverTheResult() {
        var iron = metals().forPour("iron", 90, "minecraft:iron_ingot").get(0);
        assertEquals(List.of(new Ingredient(List.of("minecraft:raw_iron"), 1)), iron.melts());
        assertEquals(800, iron.temperature());
        assertEquals(4, metals().forPour("iron", 360, "minecraft:compass").get(0).melts().get(0).count());
        assertTrue(metals().forPour("tin", 90, "x:y").isEmpty());
    }

    @Test void exactDivisorBeatsCommonerSizeWhenAmountsAreRescaled() {
        // Hephaestus amounts rescaled by the Fabric unit: ingot 111, cut slab 123,
        // controller pour 444. Four ingots exactly; four slabs overfill.
        var m = new Melting();
        m.add("copper", 111, List.of("minecraft:copper_ingot"), 500);
        m.add("copper", 123, List.of("minecraft:cut_copper_slab", "minecraft:exposed_cut_copper_slab",
                "minecraft:weathered_cut_copper_slab"), 500);
        var pour = m.forPour("copper", 444, "tconstruct:smeltery_controller").get(0);
        assertEquals(List.of(new Ingredient(List.of("minecraft:copper_ingot"), 4)), pour.melts());
    }

    @Test void catalystAlloyScalesAndMeltsNothingForTheCatalyst() {
        // Molten obsidian: 250 water (catalyst, not consumed) + 100 lava -> 100, at 1000.
        var m = new Melting();
        m.alloy(List.of(new Melting.Part("minecraft:water", 250, true), new Melting.Part("minecraft:lava", 100)),
                new Melting.Part("tconstruct:molten_obsidian", 100), 1000);
        var plan = m.alloyFor("tconstruct:molten_obsidian", 1000).orElseThrow();
        assertEquals(1000, plan.temperature());
        assertEquals(List.of(new Melting.Part("minecraft:water", 250, true),
                new Melting.Part("minecraft:lava", 1000)), plan.parts(),
                "catalyst stays at its stated amount, the consumed part scales");
        assertTrue(m.alloyFor("tconstruct:molten_copper", 360).isEmpty());
        var alloy = RecipeJson.alloy(json("""
                {"type":"tconstruct:alloy","inputs":[{"amount":250,"catalyst":true,"fluid":"minecraft:water"},
                 {"amount":100,"fluid":"minecraft:lava"}],
                 "result":{"amount":100,"fluid":"tconstruct:molten_obsidian"},"temperature":1000}""")).orElseThrow();
        assertEquals(List.of(true, false), alloy.catalysts());
    }

    @Test void alloysFromItsPartsAndKnowsWhatWouldMix() {
        var m = metals();
        var rose = m.forPour("rose_gold", 90, "x:rose_gold_ingot").get(0);
        assertEquals(List.of(new Ingredient(List.of("minecraft:raw_copper"), 1), new Ingredient(List.of("minecraft:raw_gold"), 1)), rose.melts());
        assertEquals(Set.of("copper", "gold", "rose_gold"), rose.fluids());
        assertEquals(700, rose.temperature());
        assertEquals(Set.of("rose_gold"), m.forms(Set.of("copper", "gold", "iron")));
        assertTrue(m.forms(Set.of("copper", "iron")).isEmpty());
        // something else melting straight into it doesn't hide the alloy
        m.add("rose_gold", 90, List.of("othermod:rose_gold_dust"), 550);
        assertEquals(2, m.forPour("rose_gold", 90, "x:rose_gold_ingot").size());
        assertTrue(m.meltsBack("minecraft:iron_nugget", "iron"));
        assertFalse(m.meltsBack("minecraft:iron_nugget", "gold"));
    }
}
