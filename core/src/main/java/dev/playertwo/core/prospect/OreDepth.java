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
     * is smoothed over ±2 levels first — a vein spreads blocks around its origin, a two-high
     * tunnel exposes the levels either side, and sampled bins are noisy. The best level is the
     * densest one, but among levels within 95% of the peak density the highest wins: nearly as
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
            if (smoothed(densityByY, y) >= peak * 0.95) best = y;
        return OptionalInt.of(best);
    }

    private static double smoothed(Map<Integer, Double> densityByY, int y) {
        double sum = 0;
        for (int d = -2; d <= 2; d++) sum += densityByY.getOrDefault(y + d, 0.0) * (3 - Math.abs(d));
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
