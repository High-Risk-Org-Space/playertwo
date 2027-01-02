package dev.playertwo.core;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.survival.EquipAdequacy;
import dev.playertwo.core.survival.Sustenance;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SurvivalPrimitivesTest {
    private static Sustenance.Option food(String id, int n, double heal) {
        return new Sustenance.Option(id, n, 0, heal, false, false, false, false);
    }

    @Test void hungerModelEatsWhenHungryNotWhenFull() {
        var carried = List.of(food("minecraft:bread", 5, 0));
        assertEquals(Sustenance.Action.EAT, Sustenance.decide(1, 10, false, false, carried).action());
        assertEquals(Sustenance.Action.NONE, Sustenance.decide(1, 20, false, false, carried).action());
    }

    @Test void cureAndDeathSaveDerivedNotTabled() {
        var milk = new Sustenance.Option("minecraft:milk_bucket", 0, 0, 0, false, true, false, true);
        var totem = new Sustenance.Option("minecraft:totem_of_undying", 0, 0, 0, false, false, true, false);
        assertEquals(Sustenance.Action.CURE, Sustenance.decide(0.5, 20, true, false, List.of(milk)).action());
        assertEquals(Sustenance.Action.HOLD_DEATH_SAVE, Sustenance.decide(0.1, 20, false, true, List.of(totem)).action());
    }

    @Test void harmfulAndGoldenFoodByData() {
        var rotten = new Sustenance.Option("minecraft:rotten_flesh", 4, 0, 0, true, false, false, false);
        var golden = food("minecraft:golden_apple", 4, 4);
        var d = Sustenance.decide(0.4, 10, false, false, List.of(rotten, golden));
        assertEquals("minecraft:golden_apple", d.item());
    }

    @Test void shieldAndEnchantCountTowardAdequacy() {
        var plain = List.of(new EquipAdequacy.Piece("minecraft:iron_chestplate", "chestplate", 0, 6, 0, 0, false, 1));
        var shielded = List.of(
                new EquipAdequacy.Piece("minecraft:iron_chestplate", "chestplate", 0, 6, 0, 4, false, 1),
                new EquipAdequacy.Piece("minecraft:shield", "offhand", 0, 0, 0, 0, true, 1));
        assertTrue(EquipAdequacy.protection(shielded) > EquipAdequacy.protection(plain) + 6);
        assertFalse(EquipAdequacy.adequate(plain, 8, 20));
        assertTrue(EquipAdequacy.adequate(shielded, 8, 20));
    }

    @Test void fullProtectionAtOrAboveCapIsAdequateWhileAlive() {
        var diamondAndShield = List.of(
                new EquipAdequacy.Piece("minecraft:diamond_chestplate", "chestplate", 0, 20, 8, 0, false, 1),
                new EquipAdequacy.Piece("minecraft:shield", "offhand", 0, 0, 0, 0, true, 1));
        assertEquals(25.0, EquipAdequacy.protection(diamondAndShield));
        assertTrue(EquipAdequacy.adequate(diamondAndShield, 8, 20));
        assertFalse(EquipAdequacy.adequate(diamondAndShield, 8, 0));

        var enchantedNetherite = List.of(
                new EquipAdequacy.Piece("minecraft:netherite_chestplate", "chestplate", 0, 20, 12, 8, false, 1),
                new EquipAdequacy.Piece("minecraft:shield", "offhand", 0, 0, 0, 0, true, 1));
        assertTrue(EquipAdequacy.protection(enchantedNetherite) > 25.0);
        assertTrue(EquipAdequacy.adequate(enchantedNetherite, 20, 20));
    }

    @Test void comeAndSleepAreFiniteGoals() {
        assertTrue(new Goal.Come().finite());
        assertTrue(new Goal.Sleep().finite());
        assertFalse(new Goal.Follow().finite());
    }
}
