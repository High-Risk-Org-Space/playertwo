package dev.playertwo.core.brain;

import dev.playertwo.core.adapter.RecipeSupport;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.knowledge.Source;
import java.util.Map;

/**
 * The companion's physical interface to the game. Implemented once per Minecraft version/loader
 * layer; everything above it (planning, goals, chat, LLM) is shared. Each call is a non-blocking
 * step: it is invoked every tick until it returns SUCCESS or FAILED.
 */
public interface Body {
    Map<String, Integer> inventory();
    Status gather(String item, int count, Source source);
    Status craft(Recipe recipe, int runs, RecipeSupport support);
    /** Station blocks already standing nearby, so there's no need to craft another. */
    default java.util.Set<String> nearbyStations() { return java.util.Set.of(); }
    Status followOwner(double comfortableDistance);
    Status stay();
    /** One step of clearing everything above the marked level; SUCCESS when nothing is left, FAILED if some of it can't be removed. */
    default Status flatten() { return Status.FAILED; }
    /** One step of feeding nearby fuel burners; SUCCESS if at least one was fed. */
    default Status refuel() { return Status.FAILED; }
    /** One step of harvesting ripe crops and replanting; FAILED when there is nothing to do. */
    default Status farm() { return Status.FAILED; }
    /** One step of unloading surplus into a nearby container; SUCCESS when done, FAILED if there is no container or it is full. */
    default Status unload() { return Status.FAILED; }
    /** Housekeeping after a goal's item count is met (finish the tree, take scaffolding down); RUNNING until finished. */
    default Status tidyUp() { return Status.SUCCESS; }
    /** Ticks the owner has stood essentially still; drives idle work. */
    default int ownerIdleTicks() { return 0; }
    void say(String message);
    /** Items being held for the owner: don't use them up as building material while there's anything else. A live view. */
    default void keep(Map<String, Integer> kept) {}
    /** Trace line for the debug log (no-op unless the implementation records them). */
    default void debug(String line) {}
}
