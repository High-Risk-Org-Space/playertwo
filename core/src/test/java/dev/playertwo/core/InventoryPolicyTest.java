package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.work.InventoryPolicy;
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
}
