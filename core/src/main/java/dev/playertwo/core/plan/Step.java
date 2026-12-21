package dev.playertwo.core.plan;

import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.knowledge.Source;

/** One executable unit of a plan, in dependency order. */
public sealed interface Step {
    /** Acquire {@code count} of {@code item} from a world source (mine a block, kill a mob...). */
    record Gather(String item, int count, Source source) implements Step {}
    /** Run {@code recipe} {@code runs} times using {@code support} (hand, station or station+tool). */
    record Craft(Recipe recipe, int runs, RecipeSupport support) implements Step {}
    /**
     * Build a modded structure (smeltery, coke oven, terra plate, blood altar) whose materials
     * and any forming tool earlier steps gathered, so a standing-only station stands where the
     * companion is. Only layouts in {@code Blueprints.forStation} are planned this way; powering
     * the structure is not modelled beyond the Ars sourcelink layout, exactly as for a station
     * found standing (mana and LP supplies stay explicit orders).
     */
    record Build(Goal.Build build) implements Step {}
}
