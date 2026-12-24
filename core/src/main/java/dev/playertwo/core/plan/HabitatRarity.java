package dev.playertwo.core.plan;

/**
 * Find/gather rarity pricing and search budget, derived from one fact:
 * the fraction of a dimension's biomes that are a source's habitat
 * (platform derives it from spawn settings, placed features, carvers,
 * structure overrides and surface rules). No source id is consulted, so
 * red sand, mooshroom and jungle log price by how much of the world
 * they live in, not by a table row. Unknown habitat (fraction < 0)
 * keeps the old flat defaults.
 */
public final class HabitatRarity {
    private HabitatRarity() {}

    /** Unseen-price factor: common habitat ~1.2, half the biomes ~1.9,
     *  a quarter ~3.2, one biome in twenty ~7, absent/unknown-habitat 10
     *  (the unseen-block default). Strictly decreasing in fraction. */
    public static double prior(double fraction) {
        if (fraction < 0) return 10.0;
        double f = Math.min(1.0, fraction);
        return Math.max(1.2, Math.min(10.0, 1.2 / (f + 0.12)));
    }

    /** Ring-search radius budget: expected distance to habitat grows as
     *  habitat thins, so common sources exhaust early and fall through
     *  to the next route while rare ones search further before the
     *  planner excludes them. Unknown keeps the historical 264. */
    public static int maxRadius(double fraction) {
        if (fraction < 0) return SearchPlan.DEFAULT_MAX_RADIUS;
        if (fraction == 0) return SearchPlan.DEFAULT_MAX_RADIUS; // no habitat here: blocked, not searched farther
        int rings = (int) Math.ceil(2.2 / Math.sqrt(Math.min(1.0, fraction)));
        rings = Math.max(3, Math.min(14, rings));
        return SearchPlan.FIRST_RADIUS + (rings - 1) * SearchPlan.RING_STEP;
    }
}
