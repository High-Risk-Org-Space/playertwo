package dev.playertwo.core.knowledge;

/** How hard a source really is to reach right now; multiplies its cost. Lets the planner avoid sources that are rare or far away. */
public interface Availability {
    double factor(Source source);
    /** Whether any of this source is in sight right now (seen ore is gathered, not dug for). */
    default boolean seen(Source source) { return false; }
    /** Cost of fetching one of {@code item} from remembered storage, by distance to the
     *  nearest container holding it. Flat near-zero made a chest 100+ blocks away beat
     *  crafting sticks from carried logs, sending the companion up from diamond depth
     *  for one stick (segments run 51203119126). */
    default double fetchCost(String item) { return 0.1; }
    Availability NONE = s -> 1.0;
}
