package dev.playertwo.core;

import dev.playertwo.core.knowledge.ToolCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Wave 3 Fighting/Ranching root causes that are expressible without a world. */
class Wave3FightingRanchingTest {
    @Test
    void anyToolRequirementNamesNoTool() {
        // Cobweb string is stamped tool=any:wood. "any" is not a catalog kind, so
        // nothing satisfies it; the gather check must treat it as "no tool needed"
        // instead of failing "I don't have the right tool for minecraft:cobweb".
        ToolCatalog tools = new ToolCatalog();
        assertTrue(tools.acceptable("any:wood").isEmpty());
        assertFalse(tools.acceptable("sword:wood").isEmpty());
        assertTrue(tools.acceptable("sword:wood").contains("minecraft:stone_sword"));
    }

    @Test
    void realToolRequirementStillNeedsTheTool() {
        ToolCatalog tools = new ToolCatalog();
        assertTrue(tools.acceptable("pickaxe:stone").contains("minecraft:stone_pickaxe"));
        assertFalse(tools.acceptable("pickaxe:stone").contains("minecraft:wooden_pickaxe"));
    }
}
