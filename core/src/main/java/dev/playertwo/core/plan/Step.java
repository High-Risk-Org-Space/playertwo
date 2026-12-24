package dev.playertwo.core.plan;

import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.knowledge.Source;

/**
 * One unit of a plan, in dependency order. A step is a composition node,
 * not an executor: gather/craft/build are outcome labels over primitives
 * (docs/taxonomy-composition-spec.md), and {@link #primitives()} is the
 * only executable view of a step. The node types remain while
 * {@code Planner} is in open PR #209; replacing them is the follow-up.
 */
public sealed interface Step {
    /** This step as primitives only. */
    default java.util.List<Primitive> primitives() { return Composition.ofStep(this); }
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
