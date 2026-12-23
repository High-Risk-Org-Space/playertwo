package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.prospect.OreDepth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Branch levels come from the ore's actual height distribution (sampled from the worldgen
 * registry at runtime), not a hardcoded table: coal shallow, iron at its peak, diamond low.
 */
class OreDepthTest {
    /** Sample a trapezoid height provider the way the registry scan samples the real one. */
    private static List<Integer> trapezoid(int min, int max, int plateau, int n, long seed) {
        Random r = new Random(seed);
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            // Trapezoid = sum of two uniforms, as in the game's provider.
            int span = max - min - plateau;
            int a = span <= 0 ? 0 : r.nextInt(span / 2 + 1);
            int b = span <= 0 ? 0 : r.nextInt(span - span / 2 + 1);
            out.add(min + a + b + (plateau == 0 ? 0 : r.nextInt(plateau + 1) - plateau / 2));
        }
        return out;
    }

    private static List<Integer> uniform(int min, int max, int n, long seed) {
        Random r = new Random(seed);
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(min + r.nextInt(max - min + 1));
        return out;
    }

    @Test
    void coalIsMinedShallowNotAtIronDepth() {
        // Vanilla coal: a uniform band 0..192 (count 20) plus a mountain trapezoid 136..320
        // (count 30). On plains (surface ~64) the feasible band is flat, so the level must come
        // out just under the surface — not down at y=17 where the iron staircase left us.
        Map<Integer, Double> density = OreDepth.histogram();
        OreDepth.addSamples(density, uniform(0, 192, 20_000, 1), 20.0 / 20_000);
        OreDepth.addSamples(density, trapezoid(136, 320, 0, 20_000, 2), 30.0 / 20_000);
        int level = OreDepth.bestLevel(density, -59, 58).orElseThrow();
        assertTrue(level >= 40, "coal branch level shallow, got y=" + level);
    }

    @Test
    void ironIsMinedAtItsTrapezoidPeak() {
        // Vanilla iron: middle trapezoid -24..56 (count 10) plus a sparse uniform -64..72 (10).
        Map<Integer, Double> density = OreDepth.histogram();
        OreDepth.addSamples(density, trapezoid(-24, 56, 0, 40_000, 3), 10.0 / 40_000);
        OreDepth.addSamples(density, uniform(-64, 72, 40_000, 4), 10.0 / 40_000);
        int level = OreDepth.bestLevel(density, -59, 58).orElseThrow();
        assertTrue(level >= 8 && level <= 28, "iron near its y=16 peak, got y=" + level);
    }

    @Test
    void diamondIsMinedLowButOutOfTheBedrock() {
        // Vanilla diamond: a triangle peaking at the world floor (trapezoid -144..16, ~11 tries
        // a chunk across the small/buried/large rules) plus a uniform -64..-4 medium rule.
        Map<Integer, Double> density = OreDepth.histogram();
        OreDepth.addSamples(density, trapezoid(-144, 16, 0, 40_000, 5), 11.0 / 40_000);
        OreDepth.addSamples(density, uniform(-64, -4, 40_000, 6), 2.0 / 40_000);
        int level = OreDepth.bestLevel(density, -59, 58).orElseThrow();
        assertTrue(level <= -50 && level >= -59, "diamond deep, got y=" + level);
    }

    @Test
    void aModdedOreWithNoHardcodedEntryStillGetsItsLevel() {
        // Some mod's ruby: trapezoid peaking at y=30. No table anywhere knows this ore.
        Map<Integer, Double> density = OreDepth.histogram();
        OreDepth.addSamples(density, trapezoid(0, 60, 0, 40_000, 7), 6.0 / 40_000);
        int level = OreDepth.bestLevel(density, -59, 58).orElseThrow();
        assertTrue(level >= 20 && level <= 40, "ruby near its y=30 peak, got y=" + level);
    }

    @Test
    void ironFromDiamondDepthStillClimbsToItsPeak() {
        // Regression run 50737615481: iron wanted at y=-45 for a replacement pickaxe.
        // Capping the band near current Y branched at y=-25 (sparse trapezoid tail) and
        // every iron gather failed; the level must be the y~16 peak however deep we stand.
        Map<Integer, Double> density = OreDepth.histogram();
        OreDepth.addSamples(density, trapezoid(-24, 56, 0, 40_000, 3), 10.0 / 40_000);
        OreDepth.addSamples(density, uniform(-64, 72, 40_000, 4), 10.0 / 40_000);
        int level = OreDepth.bestLevelNear(density, -59, 58, -45).orElseThrow();
        assertTrue(level >= 8 && level <= 28, "iron peak from diamond depth, got y=" + level);
    }

    @Test
    void flatDistributionIsMinedWhereWeStand() {
        // Nether quartz style: uniform everywhere, so no climb to the roof.
        Map<Integer, Double> density = OreDepth.histogram();
        OreDepth.addSamples(density, uniform(0, 120, 40_000, 9), 16.0 / 40_000);
        int level = OreDepth.bestLevelNear(density, 11, 114, 40).orElseThrow();
        assertTrue(Math.abs(level - 40) <= 6, "flat ore near current level, got y=" + level);
    }

    @Test
    void noDistributionMeansNoLevelSoTheCallerFallsBack() {
        assertTrue(OreDepth.bestLevel(OreDepth.histogram(), -59, 58).isEmpty());
        Map<Integer, Double> density = OreDepth.histogram();
        OreDepth.addSamples(density, uniform(100, 200, 1000, 8), 1.0); // only above the feasible band
        assertTrue(OreDepth.bestLevel(density, -59, 58).isEmpty());
    }
}
