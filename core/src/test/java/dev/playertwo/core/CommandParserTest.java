package dev.playertwo.core;

import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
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
}
