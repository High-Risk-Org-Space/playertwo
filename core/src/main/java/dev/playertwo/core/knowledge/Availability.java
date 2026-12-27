package dev.playertwo.core.knowledge;

/** How hard a source really is to reach right now; multiplies its cost. Lets the planner avoid sources that are rare or far away. */
public interface Availability {
    double factor(Source source);
    /** Whether any of this source is in sight right now (seen ore is gathered, not dug for). */
    default boolean seen(Source source) { return false; }
    /** Whether this source's natural habitat exists in the companion's current dimension. */
    default boolean inHabitat(Source source) { return true; }
    /** Fallback factor used when a source has no natural habitat here (so {@link #factor(Source)}
     *  is infinite while unseen), yet no in-habitat source exists for the item (e.g. a mob
     *  summoned in an arena). Returns {@link Double#POSITIVE_INFINITY} if ungatherable unseen. */
    default double offHabitatFactor(Source source) { return Double.POSITIVE_INFINITY; }
    /** Effective availability factor: uses {@link #factor(Source)} when finite, or falls back to
     *  {@link #offHabitatFactor(Source)} only when every source of the item is infinite. */
    static double effectiveFactor(Source src, java.util.Collection<Source> sources, Availability availability) {
        double f = availability.factor(src);
        if (Double.isFinite(f)) return f;
        for (Source other : sources) if (Double.isFinite(availability.factor(other))) return Double.POSITIVE_INFINITY;
        return availability.offHabitatFactor(src);
    }
    /** Cost of fetching one of {@code item} from remembered storage, by distance to the
     *  nearest container holding it. Flat near-zero made a chest 100+ blocks away beat
     *  crafting sticks from carried logs, sending the companion up from diamond depth
     *  for one stick (segments run 51203119126). */
    default double fetchCost(String item) { return 0.1; }
    Availability NONE = s -> 1.0;
}
