package dev.playertwo.core.knowledge;

import java.util.HashMap;
import java.util.Map;

/** Counts of source blocks/mobs recently seen around the companion. Unseen sources cost more (they need exploring). */
public final class SeenIndex implements Availability {
    private final Map<String, Integer> seen = new HashMap<>();
    private final double unseenBlock, unseenMob;
    private final Map<String, Double> priors = new HashMap<>();
    private final java.util.Set<String> grown = new java.util.HashSet<>();
    private final java.util.Set<String> seenOnly = new java.util.HashSet<>();
    private final java.util.Set<String> blocked = new java.util.HashSet<>();
    private final Map<String, Double> fetchCosts = new HashMap<>();
    private final Map<String, Double> poiFactors = new HashMap<>();

    public SeenIndex(double unseenBlock, double unseenMob) { this.unseenBlock = unseenBlock; this.unseenMob = unseenMob; }
    // An unseen block with no common-everywhere prior is probably biome-specific (dead bush,
    // hay bales, bookshelves): exploring for it costs far more than 3x, and at 3x it beat
    // crafting sticks from a log, sending the companion wandering out of sight of its work.
    public SeenIndex() { this(10.0, 2.0); }

    public void replace(Map<String, Integer> counts) { seen.clear(); seen.putAll(counts); }

    /** A per-companion copy carrying the shared priors/grown registrations but no counts:
     *  counts are where one companion stands, and a shared index let companions in other
     *  arenas/areas overwrite each other's nearby wheat/ore, so the planner chose unseen
     *  hay bales / nether gold over what was in front of it (issue #68 outcomes). */
    public SeenIndex copy() {
        SeenIndex out = new SeenIndex(unseenBlock, unseenMob);
        out.priors.putAll(priors);
        out.grown.addAll(grown);
        out.seenOnly.addAll(seenOnly);
        return out;
    }
    /** Prior for sources that are common in the world even when none are in view (logs, stone). */
    public void prior(String sourceId, double factor) { priors.put(sourceId, factor); }
    public void clearPriors() { priors.clear(); }

    /** A source that has to grow: only counted on while a ripe one is in sight, never waited for or gone looking for. */
    public void grows(String sourceId) { grown.add(sourceId); }

    /** Dismantling a crafted block (hay bale -> wheat): only counted on when one is
     *  actually in sight. Unseen, it must not send the companion wandering after a
     *  village block instead of harvesting the field in front of it (issue #68). */
    public void seenOnly(String sourceId) { seenOnly.add(sourceId); }

    public int count(String sourceId) { return seen.getOrDefault(sourceId, 0); }

    /** Seen counts snapshot, for state fingerprints: a source entering sight is a state change. */
    public java.util.Map<String, Integer> snapshot() { return new java.util.TreeMap<>(seen); }

    /** Distance-priced storage fetch costs, refreshed by the platform layer before planning. */
    public void setFetchCosts(Map<String, Double> costs) { fetchCosts.clear(); fetchCosts.putAll(costs); }

    /** Distance-priced factors for sources worked at a shared POI (ranch herd,
     *  mine entrance, farm plot), keyed by source id, refreshed by the platform
     *  layer from the POI registry before planning. A known production site
     *  beats the unseen estimate; a far one prices its travel honestly. */
    public void setPoiFactors(Map<String, Double> factors) { poiFactors.clear(); poiFactors.putAll(factors); }

    @Override
    public double fetchCost(String item) { return fetchCosts.getOrDefault(item, 0.1); }

    /** Sources that do not generate in the companion's current dimension (blackstone
     *  in the overworld): never planned unless actually in sight. Recomputed on
     *  dimension change by the platform layer. */
    public void setBlocked(java.util.Set<String> ids) { blocked.clear(); blocked.addAll(ids); }

    @Override
    public boolean seen(Source s) { return count(s.id()) > 0; }

    @Override
    public boolean inHabitat(Source s) { return !blocked.contains(s.id()); }

    @Override
    public double offHabitatFactor(Source s) {
        if (s.kind() != Source.Kind.MOB || !blocked.contains(s.id())) return Double.POSITIVE_INFINITY;
        Double prior = priors.get(s.id());
        return prior != null ? prior : unseenMob;
    }

    @Override
    public double factor(Source s) {
        int n = count(s.id()); // for things that grow, only ripe ones are counted
        // Ripe and in sight is the cheapest source there is; the crop cost penalty exists for the unseen case.
        if (s.kind() == Source.Kind.GROW) return n > 0 ? 0.5 : 1.0; // plant+wait+harvest; ripe in sight halves it
        // A seen herd with breeding food is production, not prey: ranching it
        // preserves the pair and yields again, hunting depletes it. At hunt
        // factor the planner hunted the pen herd outright and lure/breed/pen
        // never ran (run 51620808206 idle-enter after cooked beef by hunt).
        // Grown seen-only must not override a declared search route:
        // sugar cane is WATERSIDE-searchable, yet grows() registration made
        // it infinite unseen and enchanting table unplannable (segments
        // 51538122067). Declared search prices the unseen search instead.
        if (grown.contains(s.id()) && s.search() == Source.Search.SEEN)
            return n > 0 ? 0.02 : Double.POSITIVE_INFINITY;
        // Ripe crop in sight is cheaper than planting (GROW is 0.5): a ripe wheat field
        // was skipped for seed search from grass after this was raised to 0.6.
        // Unseen grown SURFACE stays infinite below, so planting still owns an empty plot.
        if (grown.contains(s.id()) && n > 0) return 0.02;
        // Seen-only dismantling must not override a declared search route
        // (sugar cane WATERSIDE yet seenOnly-registered, run 51566413246):
        // derivation already routes placed-only forms to SEEN.
        if (seenOnly.contains(s.id()) && s.search() == Source.Search.SEEN && n == 0)
            return Double.POSITIVE_INFINITY;
        // A placed form (hay bale) with only a surface ring route is dismantling,
        // not search: unseen it must not beat known production (seeds+hoe in hand
        // sent the companion searching 100+ blocks for village hay instead of
        // planting, run 51575505664). Declared routes (waterside/prospect/cast)
        // still price their search, per the sugar-cane case above.
        if (seenOnly.contains(s.id()) && s.search() == Source.Search.SURFACE && n == 0)
            return Double.POSITIVE_INFINITY;
        // Same for a ripe crop block: unseen potatoes are not surface-searchable
        // production; growing from carried seed is (run 51606691537 searched
        // ring 2 radius 104 for wild potatoes instead of planting 8 carried).
        if (grown.contains(s.id()) && s.search() == Source.Search.SURFACE && n == 0)
            return Double.POSITIVE_INFINITY;
        // SEEN search alone does not price infinite: default-constructed
        // sources carry SEEN, dismantling-only is the seenOnly set above.
        if (blocked.contains(s.id()) && n == 0) return Double.POSITIVE_INFINITY;
        Double poi = poiFactors.get(s.id());
        if (poi != null && n == 0) return poi;
        if (s.kind() == Source.Kind.RANCH) {
            if (n > 0) return 0.35;
            // Unseen ranching still has to discover that species' habitat: derive its
            // unseen price continuously from the same habitat-rarity prior as other
            // unseen sources (common cow ~1.7, rare mooshroom ~8.6), never a flat cutoff.
            Double herdPrior = priors.get(s.id());
            return herdPrior != null ? herdPrior : unseenMob;
        }
        Double prior = priors.get(s.id());
        double unseen = prior != null ? prior : (s.kind() == Source.Kind.BLOCK ? unseenBlock : unseenMob);
        if (s.search() == Source.Search.PROSPECT && s.kind() == Source.Kind.BLOCK)
            unseen = Math.min(unseenBlock, unseen * 2.0);
        // Abundance matters, not just presence: a shelter at spawn chose oak over the birch
        // forest around it because both species saturated at 1.0, then wandered 100+ blocks
        // failing to find 13 oak logs through every oak form before falling through to birch
        // (segment run 50605753480). The kind filling the view is cheaper to gather in bulk.
        // Every seen branch is capped at the unseen estimate: seeing a source is never
        // worse than not seeing it, whatever the prior (PlannerTest invariant).
        if (n >= 32) return Math.min(0.7, unseen);
        if (n >= 16) return Math.min(0.85, unseen);
        if (n >= 8) return Math.min(1.0, unseen);
        if (prior != null && n >= 2) return Math.min(prior, 0.9); // a prior is only the not-seen estimate; seeing some beats searching
        // Seeing a few is never worse than seeing none: the unseen estimate is a ceiling.
        if (n > 0) return Math.min(0.9, unseen); // in sight beats unseen search, however common the habitat
        return unseen;
    }
}
