package dev.playertwo.core;

import com.google.gson.JsonParser;
import dev.playertwo.core.adapter.Melting;
import dev.playertwo.core.adapter.RecipeJson;
import dev.playertwo.core.knowledge.Ingredient;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MeltingTest {
    @Test void readsAMeltingRecipe() {
        var melt = RecipeJson.melting(JsonParser.parseString("""
                {"type":"tconstruct:ore_melting","ingredient":{"tag":"forge:raw_materials/iron"},
                 "result":{"amount":90,"tag":"forge:molten_iron"},"temperature":800}""").getAsJsonObject()).orElseThrow();
        assertEquals(List.of("#forge:raw_materials/iron"), melt.items());
        assertEquals(new RecipeJson.Fluid("#forge:molten_iron", 90), melt.result());
    }

    @Test void picksIngotSizedThingsToMeltAndNeverTheResult() {
        var m = new Melting();
        m.add("tconstruct:molten_iron", 10, List.of("minecraft:iron_nugget"));
        m.add("tconstruct:molten_iron", 90, List.of("minecraft:iron_ingot", "minecraft:raw_iron"));
        assertEquals(new Ingredient(List.of("minecraft:raw_iron"), 1), m.forPour("tconstruct:molten_iron", 90, "minecraft:iron_ingot").orElseThrow());
        assertEquals(4, m.forPour("tconstruct:molten_iron", 360, "minecraft:compass").orElseThrow().count());
        assertTrue(m.forPour("tconstruct:molten_gold", 90, "minecraft:gold_ingot").isEmpty());
    }
}
