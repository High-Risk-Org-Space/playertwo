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

    @Test
    void formatsNameWithoutNamespaceAndSlashes() {
        assertEquals("iron ingot", Explain.name("minecraft:iron_ingot"));
        assertEquals("oak log", Explain.name("oak_log"));
        assertEquals("ore iron", Explain.name("c:ore/iron"));
    }

    @Test
    void explainsCommonProblemsInPlainWords() {
        assertTrue(Explain.plain("couldn't find or reach enough minecraft:iron_ore.").contains("none was found nearby"));
        assertTrue(Explain.plain("can't get to the chest").contains("the way there was blocked"));
        assertTrue(Explain.plain("missing ingredients for minecraft:torch").contains("not in hand"));
        assertTrue(Explain.plain("don't know how to get mod:widget").contains("no known recipe or source"));
        assertTrue(Explain.plain("need the right tool").contains("a better tool is needed first"));
        assertTrue(Explain.plain("can't get out from underground").contains("trapped below ground"));
        assertTrue(Explain.plain("stuck on minecraft:stone").contains("kept failing and gave up for now"));
        assertEquals("something else happened", Explain.plain("something_else_happened."));
    }

    @Test
    void reportsOwnIdeaUrgentReflexOverflowAndCompositeStation() {
        var gather = new Step.Gather("minecraft:cobblestone", 8, new Source(Source.Kind.BLOCK, "minecraft:cobblestone", 1, 1));
        var cast = new Step.Craft(new Recipe("c", "tconstruct:casting_basin", List.of(Ingredient.of(1, "minecraft:cobblestone")), "minecraft:iron_block", 1), 1,
                new RecipeSupport(RecipeSupport.Mode.STATION, "cast|tconstruct:seared_basin|lava", 1, List.of(), List.of()));
        var chest = new Step.Gather("minecraft:oak_planks", 4, new Source(Source.Kind.CHEST, "minecraft:chest", 1, 1));
        var fish = new Step.Gather("minecraft:cod", 1, new Source(Source.Kind.FISHING, "minecraft:water", 1, 1));
        var hunt = new Step.Gather("minecraft:leather", 1, new Source(Source.Kind.MOB, "minecraft:cow", 1, 1));
        String said = Explain.why(new Goal.Follow(), true, List.of(gather, cast, chest, fish, hunt), 5, Instinct.Reflex.EAT, "walking", "");
        assertTrue(said.startsWith("I'm just following you (nobody asked; I had time)."));
        assertTrue(said.contains("Step 1 of 5: collecting cobblestone, so I can make iron block."));
        assertTrue(said.contains("Right now I'm eating, then I'll carry on."));
        assertTrue(said.contains("After this: making iron block with the seared basin, then taking oak planks out of storage, then fishing for cod, and 1 more."));
    }
}
