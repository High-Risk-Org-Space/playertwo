package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.GoalCodec;
import dev.playertwo.core.category.interaction.TableOffers;
import dev.playertwo.core.progress.Experience;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExperienceTest {
    @Test
    void vanillaCurve() {
        assertEquals(7, Experience.nextLevelCost(0));
        assertEquals(37, Experience.nextLevelCost(15));
        assertEquals(112, Experience.nextLevelCost(30));
        assertEquals(1395, Experience.pointsForLevel(30)); // a level-30 table offer, as players count it
        Experience xp = new Experience();
        assertEquals(30, xp.addPoints(1395));
        assertEquals(30, xp.level());
        assertEquals(0f, xp.progress(), 0.001f);
    }

    @Test
    void spendingLevelsKeepsTheFraction() {
        Experience xp = new Experience();
        xp.addPoints(1395 + 56); // level 30, half way to 31
        assertTrue(xp.spendLevels(3)); // the top table offer
        assertEquals(27, xp.level());
        assertEquals(0.5f, xp.progress(), 0.001f);
        assertFalse(xp.spendLevels(28));
        assertEquals(27, xp.level());
    }

    @Test
    void deathCostsAShareAndItRoundTrips() {
        Experience xp = new Experience();
        xp.addPoints(1395);
        xp.die();
        assertTrue(xp.level() < 30 && xp.level() > 20, "level " + xp.level());
        Experience back = new Experience();
        back.load(xp.toJson());
        assertEquals(xp.level(), back.level());
        assertEquals(xp.progress(), back.progress(), 0.001f);
        assertEquals(1395, back.total());
    }

    @Test
    void choosingOffers() {
        int[] costs = {9, 19, 30};
        // Rich and levelled: the top offer, unless its clue is a dud and the middle one is gold.
        assertEquals(2, TableOffers.choose(costs, List.of("minecraft:sharpness", "minecraft:sharpness", "minecraft:sharpness"), 30, 3, ""));
        assertEquals(1, TableOffers.choose(costs, List.of("minecraft:sharpness", "minecraft:sharpness", "minecraft:bane_of_arthropods"), 30, 3, ""));
        // Only as high as level and lapis allow.
        assertEquals(0, TableOffers.choose(costs, List.of("minecraft:sharpness", "minecraft:sharpness", "minecraft:sharpness"), 12, 3, ""));
        assertEquals(0, TableOffers.choose(costs, List.of("minecraft:sharpness", "minecraft:sharpness", "minecraft:sharpness"), 30, 1, ""));
        assertEquals(-1, TableOffers.choose(costs, List.of("minecraft:sharpness", "minecraft:sharpness", "minecraft:sharpness"), 5, 3, ""));
        assertEquals(-1, TableOffers.choose(new int[] {0, 0, 0}, List.of(), 30, 3, ""));
        // A named enchantment is insisted on, at the highest offer showing it.
        assertEquals(1, TableOffers.choose(costs, List.of("minecraft:fortune", "minecraft:fortune", "minecraft:efficiency"), 30, 3, "fortune"));
        assertEquals(-1, TableOffers.choose(costs, List.of("minecraft:fortune", "minecraft:fortune", "minecraft:efficiency"), 30, 3, "silk_touch"));
    }

    @Test
    void chatAndCodec() {
        var parser = new CommandParser(List.of("minecraft:diamond_sword", "minecraft:diamond_pickaxe"));
        assertEquals(new Goal.Enchant("minecraft:diamond_sword", ""), parser.parse("enchant my diamond sword").orElseThrow());
        assertEquals(new Goal.Enchant("minecraft:diamond_pickaxe", "fortune"), parser.parse("enchant diamond pickaxe with fortune").orElseThrow());
        assertEquals(new Goal.Enchant("", ""), parser.parse("enchant").orElseThrow());
        assertEquals(new Goal.Anvil("minecraft:diamond_sword", false), parser.parse("repair diamond sword").orElseThrow());
        assertEquals(new Goal.Anvil("minecraft:diamond_sword", true), parser.parse("combine diamond swords").orElseThrow());
        assertEquals(new Goal.Grindstone("minecraft:diamond_sword"), parser.parse("disenchant diamond sword").orElseThrow());
        for (Goal g : List.of(new Goal.Enchant("minecraft:diamond_sword", "sharpness"),
                new Goal.Anvil("minecraft:diamond_sword", true), new Goal.Grindstone("minecraft:diamond_sword")))
            assertEquals(g, GoalCodec.fromJson(GoalCodec.toJson(g)).orElseThrow());
    }
}
