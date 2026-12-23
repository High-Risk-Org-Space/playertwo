package dev.playertwo.core.nav;

import java.util.HashMap;
import java.util.Map;

/**
 * Why a cell was skipped, and whether anything changed since. A skipped cell is
 * not re-picked on a clock: re-pick requires a recorded state change (the
 * fingerprint of the cell and its surroundings differs from skip time).
 * Segment 51263360061 re-picked one stand cell 48 times on 6000-tick expiry
 * with nothing changed.
 */
public final class SkipRegistry {
    public record Skip(long tick, String reason, String fingerprint, int count) {}

    private final Map<String, Skip> skips = new HashMap<>();

    private static String key(int x, int y, int z) { return x + "," + y + "," + z; }

    public void record(int x, int y, int z, long tick, String reason, String fingerprint) {
        String k = key(x, y, z);
        Skip old = skips.get(k);
        skips.put(k, new Skip(tick, reason, fingerprint, old == null ? 1 : old.count() + 1));
    }

    /** True while skipped and state unchanged. Changed fingerprint clears the skip. */
    public boolean blocked(int x, int y, int z, String fingerprint) {
        Skip s = skips.get(key(x, y, z));
        if (s == null) return false;
        if (!s.fingerprint().equals(fingerprint)) { skips.remove(key(x, y, z)); return false; }
        return true;
    }

    public Skip get(int x, int y, int z) { return skips.get(key(x, y, z)); }
    public int size() { return skips.size(); }

    /** Snapshot of all recorded skips, keyed "x,y,z" (city doorway wedge: planner exclusions derive from these). */
    public Map<String, Skip> entries() { return Map.copyOf(skips); }
}
