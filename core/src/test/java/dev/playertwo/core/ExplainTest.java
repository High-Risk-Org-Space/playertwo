package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.brain.*;
import dev.playertwo.core.survival.Instinct;
import dev.playertwo.core.knowledge.*;
import dev.playertwo.core.plan.Step;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExplainTest {
    @Test
    void saysWhatItIsAfterAndWhyThisStep() {
        var mine = new Step.Gather("minecraft:raw_iron", 4, new Source(Source.Kind.BLOCK, "minecraft:iron_ore", 1, 1));
        var smelt = new Step.Craft(new Recipe("i", "minecraft:smelting", List.of(Ingredient.of(1, "minecraft:raw_iron")), "minecraft:iron_ingot", 1), 4,
                new RecipeSupport(RecipeSupport.Mode.STATION, "minecraft:furnace", 1, List.of(), List.of()));
        String said = Explain.why(new Goal.Obtain("minecraft:iron_ingot", 4), false, List.of(mine, smelt), 3, Instinct.Reflex.NONE,
                "walking to the iron ore", "I need a minecraft:stone_pickaxe.");
        assertEquals("""
                I'm trying to get 4 iron ingot.
                Step 2 of 3: mining iron ore for raw iron, so I can make iron ingot.
                Right now I'm walking to the iron ore.
                After this: making iron ingot with the furnace.
                The trouble: I need a stone pickaxe.""", said);
    }
}
