package dev.playertwo.core;

import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.brain.PerceptionCheck;
import java.util.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CommandParserTest {
    @Test
    void chainedOrderKeepsEachItemAndCount() {
        var parser = new CommandParser(List.of(
                "minecraft:ender_eye", "minecraft:glass", "minecraft:heart_of_the_sea"));
        var order = parser.parseOrder("get 20 eye of ender then get 28 glass");
        assertTrue(order.isPresent());
        assertEquals(List.of(new Goal.Obtain("minecraft:ender_eye", 20),
                new Goal.Obtain("minecraft:glass", 28)), order.get().goals());
        assertEquals("minecraft:heart_of_the_sea", parser.resolve("heart of the sea").orElseThrow());
    }

    @Test
    void displayNamesPerceivedExactlyAmbiguousDeclines() {
        Map<String, String> names = new HashMap<>(Map.of(
                "minecraft:ender_eye", "Eye of Ender",
                "minecraft:jack_o_lantern", "Jack o'Lantern",
                "minecraft:music_disc_13", "Music Disc",
                "minecraft:music_disc_cat", "Music Disc",
                "minecraft:torch", "Torch",
                "minecraft:wall_torch", "Torch"));
        names.put("minecraft:fire", null);
        var parser = new CommandParser(names.keySet(), names, Set.of("minecraft:ender_eye", "minecraft:jack_o_lantern", "minecraft:music_disc_13", "minecraft:music_disc_cat", "minecraft:torch"));
        assertEquals("minecraft:jack_o_lantern", parser.resolve("jack o'lantern").orElseThrow());
        assertEquals("minecraft:jack_o_lantern", parser.resolve("Jack OLantern").orElseThrow());
        assertTrue(parser.resolve("music disc").isEmpty(), "ambiguous display name must decline, not pick");
        assertEquals("minecraft:music_disc_13", parser.resolve("minecraft:music_disc_13").orElseThrow());
        var report = PerceptionCheck.check(parser, names, Set.of("minecraft:ender_eye", "minecraft:jack_o_lantern", "minecraft:music_disc_13", "minecraft:music_disc_cat", "minecraft:torch"));
        assertTrue(report.pass(), report.summary() + report.unresolved() + report.wrongId());
        assertEquals(7, report.total());
        assertEquals("minecraft:torch", parser.resolve("torch").orElseThrow());
        assertEquals(List.of("minecraft:fire"), report.noDisplayName());
        assertEquals(2, report.ambiguous().get("music_disc").size());
    }

    @Test
    void perceptionCheckListsEveryFailure() {
        Map<String, String> names = Map.of("minecraft:stone", "Stone", "minecraft:dirt", "Stone");
        // Parser that knows neither display name: both unresolved, none sampled away.
        var report = PerceptionCheck.check(new CommandParser(List.of()), names);
        assertFalse(report.pass());
        assertEquals(2, report.total());
        assertEquals(2, report.unresolved().size(), report.unresolved().toString());
    }
}
