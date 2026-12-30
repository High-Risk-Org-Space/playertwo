package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.playertwo.core.category.finding.DryShoreSearch;
import dev.playertwo.core.category.finding.DryShoreSearch.CandidateSelector;
import dev.playertwo.core.category.finding.DryShoreSearch.ShoreSupport;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DryShoreSearchTest {
    @Test
    void shoreSupportDistinguishesInlandFromWetEdgeAndWaterloggedFloor() {
        ShoreSupport inland = ShoreSupport.evaluate(
                new boolean[]{false, false, false, false},
                new boolean[]{true, true, true, true},
                new boolean[]{false, false, false, false});
        assertEquals(4, inland.dryNeighbors());
        assertFalse(inland.feetWetEdge());
        assertTrue(inland.isInland());
        assertTrue(inland.isDryLanding(3));

        ShoreSupport shoreline = ShoreSupport.evaluate(
                new boolean[]{true, false, false, false},
                new boolean[]{false, true, true, true},
                new boolean[]{true, false, false, false});
        assertEquals(3, shoreline.dryNeighbors());
        assertTrue(shoreline.feetWetEdge());
        assertFalse(shoreline.isInland());
        assertFalse(shoreline.isDryLanding(2));

        ShoreSupport dryTip = ShoreSupport.evaluate(
                new boolean[]{false, false, false, false},
                new boolean[]{true, true, true, false},
                new boolean[]{false, true, false, false});
        assertEquals(2, dryTip.dryNeighbors());
        assertFalse(dryTip.isInland());
        assertTrue(dryTip.isDryLanding(2));
        assertFalse(dryTip.isDryLanding(3));
    }

    @Test
    void candidateSelectorPrefersInlandOverCloserShoreWhenConfigured() {
        CandidateSelector<String> prefer = new CandidateSelector<>(true);
        prefer.offer("shore-edge", 4.0, false);
        prefer.offer("inland-bank", 25.0, true);
        prefer.offer("far-inland", 64.0, true);
        assertTrue(prefer.hasInland());
        assertEquals("inland-bank", prefer.best());

        CandidateSelector<String> closest = new CandidateSelector<>(false);
        closest.offer("shore-edge", 4.0, false);
        closest.offer("inland-bank", 25.0, true);
        assertEquals("shore-edge", closest.best());
    }

    @Test
    void surfaceOffsetsSampleDenseInnerAndCoarserOuterGrid() {
        Set<String> seen = new HashSet<>();
        DryShoreSearch.forEachSurfaceOffset(12, 4, 2, 4, (dx, dz) -> {
            seen.add(dx + "," + dz);
            if (Math.abs(dx) > 4 || Math.abs(dz) > 4) {
                assertEquals(0, Math.floorMod(dx, 4));
                assertEquals(0, Math.floorMod(dz, 4));
            }
        });
        assertTrue(seen.contains("0,0"));
        assertTrue(seen.contains("2,2"));
        assertFalse(seen.contains("6,2"));
        assertTrue(seen.contains("8,4"));
        assertTrue(seen.contains("-12,12"));
    }

    @Test
    void verticalOffsetsExpandSymmetricallyAroundZero() {
        assertArrayEquals(new int[]{0}, DryShoreSearch.verticalSearchOffsets(0));
        assertArrayEquals(new int[]{0, 1, -1, 2, -2, 3, -3}, DryShoreSearch.verticalSearchOffsets(3));
    }

    @Test
    void radialOffsetsCoverRingPerimetersInOrderWithoutCenter() {
        List<int[]> rings = DryShoreSearch.radialOffsets(4, 2);
        assertFalse(rings.stream().anyMatch(p -> p[0] == 0 && p[1] == 0));
        // Inner ring radius 2 has 8 points at step 2; outer ring radius 4 has 16 points at step 2.
        assertEquals(24, rings.size());
        for (int i = 0; i < 8; i++) {
            int max = Math.max(Math.abs(rings.get(i)[0]), Math.abs(rings.get(i)[1]));
            assertEquals(2, max);
        }
        for (int i = 8; i < 24; i++) {
            int max = Math.max(Math.abs(rings.get(i)[0]), Math.abs(rings.get(i)[1]));
            assertEquals(4, max);
        }
    }
}
