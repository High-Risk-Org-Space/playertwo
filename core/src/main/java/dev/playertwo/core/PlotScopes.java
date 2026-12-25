package dev.playertwo.core;

import java.util.UUID;

/**
 * Parallel test plots sit 1024 blocks apart along X. An ownerless test companion
 * keeps the plot it spawned on, so shared orders, POIs and storage stay isolated
 * even after it walks away, changes dimension, or dies.
 *
 * The scope is stored on the companion. It must not be recomputed from the
 * current position: Nether X is about one eighth of Overworld X, so a companion
 * that spawned near X=4096 arrives in the Nether near X=512, which is a different plot.
 */
public final class PlotScopes {
    public static final int SPACING = 1024;
    /** Distinguishes a plot scope from a player UUID used as a data owner. */
    public static final long NAMESPACE = 2L;

    private PlotScopes() {}

    public static long plotIndex(int overworldX) {
        return Math.floorDiv(overworldX + SPACING / 2L, SPACING);
    }

    public static UUID scopeForSpawnX(int overworldX) {
        return new UUID(NAMESPACE, plotIndex(overworldX));
    }

    /** Overworld X of the plot origin encoded in {@code scope}. */
    public static int originX(UUID scope) {
        return Math.toIntExact(scope.getLeastSignificantBits() * (long) SPACING);
    }
}
