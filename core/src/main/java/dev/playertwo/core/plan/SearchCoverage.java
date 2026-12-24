package dev.playertwo.core.plan;

import java.util.HashSet;
import java.util.Set;

/**
 * Search coverage/exhaustion model for every source search kind
 * (prospect, surface, waterside, cast, mob hunt): progress is coverage
 * increase (new area searched), exhaustion is no new coverage within
 * the give-up window, and the job hard cap bounds total search.
 * Standing in already-searched area is not progress, however long the
 * search runs; relocating into unsearched area is progress even before
 * the target is found (finale sand, pearls enderman, run 51498367574).
 */
public final class SearchCoverage {
    private final Set<Long> searched = new HashSet<>();

    /** Record a searched area cell; true when coverage increased. */
    public boolean record(long cell) { return searched.add(cell); }
    public int covered() { return searched.size(); }
    public void clear() { searched.clear(); }
}
