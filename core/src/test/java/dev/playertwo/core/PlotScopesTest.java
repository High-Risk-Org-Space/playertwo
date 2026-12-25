package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class PlotScopesTest {
    @Test
    void respawnUsesTheStoredPlotOriginNotWorldSpawn() {
        // die mid-order arena is around x=4101, plot 4, origin 4096
        UUID scope = PlotScopes.scopeForSpawnX(4101);
        assertEquals(4L, scope.getLeastSignificantBits());
        assertEquals(4096, PlotScopes.originX(scope));
        assertNotEquals(0, PlotScopes.originX(scope));

        // nav terrain seed 33 arena is around x=3074, plot 3, origin 3072
        UUID lava = PlotScopes.scopeForSpawnX(3074);
        assertEquals(3L, lava.getLeastSignificantBits());
        assertEquals(3072, PlotScopes.originX(lava));
    }

    @Test
    void netherXIsADifferentPlotThanTheOverworldSpawn() {
        // portal arena x=4098 -> plot 4. Nether exit is about 4098/8 = 512 -> plot 1.
        UUID overworld = PlotScopes.scopeForSpawnX(4098);
        UUID ifRecomputedInNether = PlotScopes.scopeForSpawnX(4098 / 8);
        assertEquals(4L, overworld.getLeastSignificantBits());
        assertEquals(1L, ifRecomputedInNether.getLeastSignificantBits());
        assertNotEquals(overworld, ifRecomputedInNether);
        // The stored scope, not the Nether coordinate, is what home/POI lookup must use.
        assertEquals(4096, PlotScopes.originX(overworld));
    }

    @Test
    void plotBucketsMatchSpawnBucketingIncludingNegativeX() {
        assertEquals(0L, PlotScopes.plotIndex(0));
        assertEquals(0L, PlotScopes.plotIndex(511));
        assertEquals(1L, PlotScopes.plotIndex(512));
        assertEquals(-1L, PlotScopes.plotIndex(-513));
        assertEquals(-1024, PlotScopes.originX(PlotScopes.scopeForSpawnX(-513)));
    }
}
