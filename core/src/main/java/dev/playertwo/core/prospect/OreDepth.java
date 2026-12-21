package dev.playertwo.core.prospect;

import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;

/**
 * Where to branch-mine for an ore, derived from the world's own generation data instead of a
 * hardcoded table: the caller samples every placed feature that generates the block (vanilla or
 * modded, whatever the datapacks say) and accumulates a weighted histogram of vein origins by Y.
 * This picks the branch level from that distribution.
 */
public final class OreDepth {
    private OreDepth() {}

    /**
     * The branch level for a weighted Y histogram, restricted to the feasible band
     * [{@code minY}, {@code maxY}] (above the bedrock bumps, below the surface). The histogram
     * is smoothed over ±6 levels first — a vein spreads blocks around its origin, a two-high
     * tunnel exposes the levels either side, and sampled bins are noisy. The best level is the
     * densest one, but among levels within 99% of the peak density the highest wins: nearly as
     * much ore for a shorter staircase down. That is what a player does — coal just under the
     * surface where it is everywhere, iron near its trapezoid peak, diamond low but not in the
     * bedrock.
     */
    public static OptionalInt bestLevel(Map<Integer, Double> densityByY, int minY, int maxY) {
        if (densityByY.isEmpty() || minY > maxY) return OptionalInt.empty();
        double peak = 0;
        for (int y = minY; y <= maxY; y++) peak = Math.max(peak, smoothed(densityByY, y));
        if (peak <= 0) return OptionalInt.empty();
        int best = minY;
        for (int y = minY; y <= maxY; y++)
            if (smoothed(densityByY, y) >= peak * 0.99) best = y;
        return OptionalInt.of(best);
    }

    /**
     * Like {@link #bestLevel}, but among levels within 99% of peak density the one closest
     * to {@code currentY} wins. A flat distribution (nether quartz) is then mined where we
     * stand instead of at the roof, while a peaked one (iron from diamond depth) still
     * sends the staircase all the way to its peak: capping the band at currentY+24 left
     * iron prospecting at y=-25, where the trapezoid is sparse, failing every gather
     * (diamond gear run 50737615481).
     */
    public static OptionalInt bestLevelNear(Map<Integer, Double> densityByY, int minY, int maxY, int currentY) {
        if (densityByY.isEmpty() || minY > maxY) return OptionalInt.empty();
        double peak = 0;
        for (int y = minY; y <= maxY; y++) peak = Math.max(peak, smoothed(densityByY, y));
        if (peak <= 0) return OptionalInt.empty();
        int best = Integer.MIN_VALUE;
        for (int y = minY; y <= maxY; y++) {
            if (smoothed(densityByY, y) < peak * 0.99) continue;
            if (best == Integer.MIN_VALUE || Math.abs(y - currentY) < Math.abs(best - currentY)
                    || Math.abs(y - currentY) == Math.abs(best - currentY) && y > best) best = y;
        }
        return OptionalInt.of(best);
    }

    private static double smoothed(Map<Integer, Double> densityByY, int y) {
        double sum = 0;
        // ±6 triangular: at ±2 the sampled bins are noisy enough that a flat band's
        // "peak" is a noise spike and the 99% band around it excludes the shallow
        // levels (coal test, gate run 50785634958).
        for (int d = -6; d <= 6; d++) sum += densityByY.getOrDefault(y + d, 0.0) * (7 - Math.abs(d));
        return sum;
    }

    /** Add {@code samples} vein-origin Y values to a histogram, each counting {@code weight}. */
    public static void addSamples(Map<Integer, Double> densityByY, Iterable<Integer> samples, double weight) {
        if (weight <= 0) return;
        for (int y : samples) densityByY.merge(y, weight, Double::sum);
    }

    /** A fresh histogram. */
    public static Map<Integer, Double> histogram() { return new TreeMap<>(); }
}
