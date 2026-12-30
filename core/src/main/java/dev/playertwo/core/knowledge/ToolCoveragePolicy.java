package dev.playertwo.core.knowledge;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Unified tier/durability coverage rule across planning and inventory:
 * a healthy tool of kind {@code K} and tier {@code T} satisfies and covers
 * requirements and worn tools of the same kind at tier {@code <= T}, without
 * special-casing any specific item name.
 */
public final class ToolCoveragePolicy {
    private ToolCoveragePolicy() {}

    /**
     * Minimum tier whose inherent durability is high enough that a single held
     * copy already covers ore-tier prospecting without crafting a second
     * mid-tier ore spare (e.g. diamond = 3, netherite = 4).
     */
    public static final int HIGH_DURABILITY_TIER = 3;

    /** One carried/stored damageable item entry for worn-out coverage checks. */
    public record Entry(String item, boolean healthy) {}

    /**
     * Highest tier of {@code kind} with at least one held copy in {@code have}
     * (count &gt; 0), or {@code -1} when none is held.
     */
    public static int maxHeldTier(ToolCatalog catalog, String kind, Map<String, Integer> have) {
        if (catalog == null || kind == null || have == null || have.isEmpty()) return -1;
        int best = -1;
        for (var e : have.entrySet()) {
            if (e.getValue() <= 0) continue;
            if (!kind.equals(catalog.kindOf(e.getKey()))) continue;
            best = Math.max(best, catalog.tierOf(e.getKey()));
        }
        return best;
    }

    /** Count of held tools of {@code kind} at {@code tier >= minTier}. */
    public static int countAtOrAboveTier(ToolCatalog catalog, String kind, int minTier, Map<String, Integer> have) {
        if (catalog == null || kind == null || have == null || have.isEmpty()) return 0;
        int count = 0;
        for (var e : have.entrySet()) {
            if (e.getValue() <= 0) continue;
            if (kind.equals(catalog.kindOf(e.getKey())) && catalog.tierOf(e.getKey()) >= minTier) {
                count += e.getValue();
            }
        }
        return count;
    }

    /**
     * True when {@code have} already holds a tool of {@code kind} at a tier
     * strictly higher than {@code minTier}.
     */
    public static boolean hasHigherTier(ToolCatalog catalog, String kind, int minTier, Map<String, Integer> have) {
        return maxHeldTier(catalog, kind, have) > minTier;
    }

    /**
     * True when {@code have} already satisfies the ore-tier spare requirement
     * for {@code kind} at {@code minTier} without crafting additional mid-tier
     * ore spares: either {@code minTier >= HIGH_DURABILITY_TIER} (an acceptable
     * high-tier tool is held, and lower-tier tools cannot satisfy {@code minTier}),
     * a higher-tier tool of the same kind ({@code tier > minTier}) is held, or at
     * least {@code targetOreCopies} copies at {@code tier >= minTier} are held.
     */
    public static boolean oreSpareSatisfied(
            ToolCatalog catalog, String kind, int minTier, Map<String, Integer> have, int targetOreCopies) {
        if (minTier < 2) return true;
        int maxTier = maxHeldTier(catalog, kind, have);
        if (maxTier < minTier) return false;
        if (minTier >= HIGH_DURABILITY_TIER || maxTier > minTier) return true;
        return countAtOrAboveTier(catalog, kind, minTier, have) >= targetOreCopies;
    }

    /**
     * Return worn item IDs from {@code entries} that are NOT covered by a
     * healthy copy of the same item or a healthy equal-or-higher-tier tool of
     * the same kind.
     */
    public static Set<String> uncoveredWorn(ToolCatalog catalog, Collection<Entry> entries) {
        Set<String> worn = new HashSet<>();
        Set<String> healthyItems = new HashSet<>();
        Map<String, Integer> healthyMaxTier = new HashMap<>();
        for (Entry e : entries) {
            if (e.item() == null || e.item().isEmpty()) continue;
            if (!e.healthy()) {
                worn.add(e.item());
            } else {
                healthyItems.add(e.item());
                if (catalog != null) {
                    String kind = catalog.kindOf(e.item());
                    if (kind != null) {
                        healthyMaxTier.merge(kind, catalog.tierOf(e.item()), Math::max);
                    }
                }
            }
        }
        worn.removeIf(id -> isCovered(catalog, id, healthyItems, healthyMaxTier));
        return worn;
    }

    private static boolean isCovered(
            ToolCatalog catalog, String item, Set<String> healthyItems, Map<String, Integer> healthyMaxTier) {
        if (healthyItems.contains(item)) return true;
        if (catalog == null) return false;
        String kind = catalog.kindOf(item);
        return kind != null && healthyMaxTier.getOrDefault(kind, -1) >= catalog.tierOf(item);
    }
}
