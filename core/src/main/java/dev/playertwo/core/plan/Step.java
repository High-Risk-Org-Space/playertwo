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
     * companion is. Only layouts in {@code Blueprints.forStation} are planned this way; the Ars
     * and Botania layouts carry their own supply (sourcelink / endoflames drop-fed charcoal,
     * sparks for the terra plate), LP stays a separate order, and a station found standing is
     * used as it stands.
     */
    record Build(Goal.Build build) implements Step {}
}
