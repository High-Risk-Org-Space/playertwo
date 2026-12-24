package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.category.inventory.Restock;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RestockTest {
    @Test void toggleMarksAndUnmarks() {
        var r = new Restock();
        assertTrue(r.toggle(3, "minecraft:torch", 64));
        assertEquals(new Restock.Mark("minecraft:torch", 64), r.at(3));
        assertFalse(r.toggle(3, "minecraft:torch", 64));
        assertNull(r.at(3));
        assertFalse(r.toggle(4, "", 64)); // nothing to mark in an empty slot
    }

    @Test void targetAdjustAndCycleClamp() {
        var r = new Restock();
        r.set(0, "minecraft:bread", 16);
        assertEquals(32, r.cycle(0));
        assertEquals(64, r.cycle(0));
        assertEquals(16, r.cycle(0));
        assertEquals(64, r.adjust(0, 100));
        assertEquals(1, r.adjust(0, -100));
        r.set(1, "minecraft:iron_pickaxe", 1);
        assertEquals(1, r.cycle(1)); // tools stay at one: replace when broken
    }

    @Test void stockRulesSumSlotsAndKeepLargerRule() {
        var r = new Restock();
        r.set(0, "minecraft:torch", 64);
        r.set(1, "minecraft:torch", 32);
        r.set(2, "minecraft:bread", 16);
        var rules = r.stockRules(Map.of("minecraft:bread", 20, "minecraft:stick", 4));
        assertEquals(96, rules.get("minecraft:torch"));
        assertEquals(20, rules.get("minecraft:bread"));
        assertEquals(4, rules.get("minecraft:stick"));
    }

    @Test void shortfallsAndJsonRoundTrip() {
        var r = new Restock();
        r.set(0, "minecraft:torch", 64);
        r.set(5, "minecraft:arrow", 64);
        assertEquals(Map.of(0, 54, 5, 64), r.shortfalls(Map.of(0, 10)));
        var back = new Restock();
        back.load(r.toJson());
        assertEquals(r.marks(), back.marks());
    }
}
