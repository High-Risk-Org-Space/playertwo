package dev.playertwo.core.plan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SearchPlanTest {
    @Test void legsAreRingBearingsFromOriginalAnchor() {
        SearchPlan p = new SearchPlan(1, 5);
        assertArrayEquals(new int[]{41, 5}, p.legTarget()); // ring0 east r40
        p.advance("arrived");
        int[] ne = p.legTarget();
        assertTrue(ne[0] > 1 && ne[1] < 5, "next bearing NE from original anchor");
        for (int i = 0; i < 7; i++) p.advance("arrived");
        assertEquals(1, p.ring());
        assertArrayEquals(new int[]{73, 5}, p.legTarget()); // ring1 east r72, anchor unchanged
        for (int i = 0; i < 16; i++) p.advance("expired");
        assertEquals(3, p.ring());
        assertArrayEquals(new int[]{137, 5}, p.legTarget()); // r136 east: scan covers sand at x120
        assertEquals(24, p.outcomes().size());
    }

    @Test void habitatBearingsFirstButRingCoverageComplete() {
        // Habitat only to the west (x<0): west bearing searched first,
        // unknown next, loaded non-habitat last; all 8 before ring expands.
        SearchPlan p = new SearchPlan(0, 0, (x, z) -> x < 0 && z == 0 ? 1 : x > 20 ? -1 : 0);
        assertEquals(180, p.bearingDegrees());
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (int i = 0; i < 8; i++) { seen.add(p.bearingDegrees()); p.advance("arrived"); }
        assertEquals(8, seen.size());
        assertEquals(1, p.ring());
        assertEquals(180, p.bearingDegrees()); // rescored per ring, habitat still first
    }

    @Test void exhaustionIsRadiusBudgetNotTimer() {
        SearchPlan p = new SearchPlan(0, 0);
        int legs = 0;
        while (!p.exhausted() && legs < 1000) { p.advance("nav-failed"); legs++; }
        assertTrue(p.exhausted());
        assertEquals(64, legs); // rings r40..264 step32 = 8 rings x 8 bearings
    }
}
