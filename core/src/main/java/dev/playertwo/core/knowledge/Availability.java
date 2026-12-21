package dev.playertwo.core.knowledge;

/** How hard a source really is to reach right now; multiplies its cost. Lets the planner avoid sources that are rare or far away. */
public interface Availability {
    double factor(Source source);
    /** Whether any of this source is in sight right now (seen ore is gathered, not dug for). */
    default boolean seen(Source source) { return false; }
    Availability NONE = s -> 1.0;
}
