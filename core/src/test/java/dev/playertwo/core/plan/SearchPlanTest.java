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

    @Test void exhaustionIsRadiusBudgetNotTimer() {
        SearchPlan p = new SearchPlan(0, 0);
        int legs = 0;
        while (!p.exhausted() && legs < 1000) { p.advance("nav-failed"); legs++; }
        assertTrue(p.exhausted());
        assertEquals(64, legs); // rings r40..264 step32 = 8 rings x 8 bearings
    }
}
