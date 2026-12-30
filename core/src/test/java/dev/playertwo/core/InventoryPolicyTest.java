package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.knowledge.Ingredient;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.Source;
import dev.playertwo.core.plan.Step;
import dev.playertwo.core.work.InventoryPolicy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InventoryPolicyTest {
    @Test void reservedAndStockRulesBothKeep() {
        var p = InventoryPolicy.of(
                Map.of("minecraft:oak_planks", 12),
                Map.of("minecraft:torch", 64),
                "minecraft:cobblestone");
        assertEquals(12, p.keepOf("minecraft:oak_planks")); // plan input never deposited
        assertEquals(64, p.keepOf("minecraft:torch")); // restock target never deposited
        assertEquals(64, p.keepOf("minecraft:cobblestone")); // scaffold stack
        assertEquals(64, p.keepOf("minecraft:arrow"));
        assertEquals(0, p.keepOf("minecraft:lapis_lazuli")); // junk is all excess
        assertEquals(127, p.excess("minecraft:lapis_lazuli", 127));
        assertEquals(36, p.excess("minecraft:cobblestone", 100));
        assertEquals(0, p.excess("minecraft:oak_planks", 12));
    }

    @Test void largerOfReservedAndStockRuleWins() {
        var p = InventoryPolicy.of(Map.of("minecraft:stick", 16), Map.of("minecraft:stick", 64), null);
        assertEquals(64, p.keepOf("minecraft:stick"));
        var q = InventoryPolicy.of(Map.of("minecraft:stick", 64), Map.of("minecraft:stick", 16), null);
        assertEquals(64, q.keepOf("minecraft:stick"));
    }

    @Test void plannerSparePickaxesAreKit() {
        var p = InventoryPolicy.of(Map.of(), Map.of(), null);
        assertEquals(4, p.keepCopies("pickaxe")); // planner prospecting kit: 2 cheap + 2 ore
        assertEquals(3, p.keepCopies("axe")); // worn copy + stocking spare coverage
        assertEquals(2, p.keepCopies("armor:chest"));
        assertEquals(16, p.keepFood());
    }

    @Test void reservedForPlanOffsetsPlanProducedOutputs() {
        var planks = new Recipe("planks", "minecraft:crafting",
                List.of(Ingredient.of(1, "minecraft:oak_log")), "minecraft:oak_planks", 4);
        var chest = new Recipe("chest", "minecraft:crafting",
                List.of(Ingredient.of(8, "minecraft:oak_planks")), "minecraft:chest", 1);
        var smeltIron = new Recipe("smelt_iron", "minecraft:smelting",
                List.of(Ingredient.of(1, "minecraft:raw_iron")), "minecraft:iron_ingot", 1);
        var ironPick = new Recipe("ipick", "playertwo:crafting_table",
                List.of(Ingredient.of(3, "minecraft:iron_ingot"), Ingredient.of(2, "minecraft:stick")),
                "minecraft:iron_pickaxe", 1);

        var hand = new RecipeSupport(RecipeSupport.Mode.HAND, null, 1.0);
        var furnace = new RecipeSupport(RecipeSupport.Mode.STATION, "minecraft:furnace", 1.0, List.of("minecraft:coal"));
        var table = new RecipeSupport(RecipeSupport.Mode.STATION, "minecraft:crafting_table", 1.0);

        // Plan gathers 1 log (shortfall for 2 logs total) -> crafts 8 planks -> crafts 1 chest:
        // planks are produced in-plan (0 reserved), only the 1 held log shortfall is reserved.
        var plan = List.<Step>of(
                new Step.Gather("minecraft:oak_log", 1, new Source(Source.Kind.BLOCK, "minecraft:oak_log", 1, 1)),
                new Step.Craft(planks, 2, hand),
                new Step.Craft(chest, 1, hand));
        var reserved = InventoryPolicy.reservedForPlan(
                Map.of(), new Goal.Obtain("minecraft:chest", 1), plan, null, false);
        assertEquals(0, reserved.getOrDefault("minecraft:oak_planks", 0));
        assertEquals(1, reserved.getOrDefault("minecraft:oak_log", 0));
        assertEquals(1, reserved.getOrDefault("minecraft:chest", 0));

        // Head smelting step produces 3 iron_ingot for downstream iron_pickaxe:
        // with skipHeadCraftInputs=true, neither iron_ingot nor already-loaded raw_iron is reserved.
        var smeltPlan = List.<Step>of(
                new Step.Craft(smeltIron, 3, furnace),
                new Step.Craft(ironPick, 1, table));
        var fuelReserved = InventoryPolicy.reservedForPlan(
                Map.of(), new Goal.Obtain("minecraft:iron_pickaxe", 1), smeltPlan, null, true);
        assertEquals(0, fuelReserved.getOrDefault("minecraft:iron_ingot", 0));
        assertEquals(0, fuelReserved.getOrDefault("minecraft:raw_iron", 0));
        assertEquals(2, fuelReserved.getOrDefault("minecraft:stick", 0));
        assertEquals(1, fuelReserved.getOrDefault("minecraft:crafting_table", 0));
    }
}
