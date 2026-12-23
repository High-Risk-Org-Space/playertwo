package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.playertwo.core.report.EventRing;
import org.junit.jupiter.api.Test;

class EventRingTest {
    private static EventRing.Event ev(long tick, String caller, String action, float before, float after) {
        return new EventRing.Event(tick, "escape", caller, action, "18, 23, -37", before, after,
                "idle", "18, 20, -37", "no height gained");
    }

    @Test
    void consecutiveIdenticalEventsCollapseWithSpanAndCount() {
        EventRing ring = new EventRing(50);
        for (int t = 100; t < 100 + 2400; t++) ring.add(ev(t, "ascend", "give-up", 0.0307f, 0f));
        assertEquals(1, ring.size());
        String line = ring.tail(10).get(0);
        assertTrue(line.contains("t=100..2499 x2400"), line);
        assertTrue(line.contains("escape/ascend give-up"), line);
        assertTrue(line.contains("mining=0.0307->0.0000"), line);
        assertTrue(line.contains("-- no height gained"), line);
    }

    @Test
    void differentCallerOrTargetIsANewEvent() {
        EventRing ring = new EventRing(50);
        ring.add(ev(1, "mineCell", "target-switch", 0.4f, 0f));
        ring.add(ev(2, "watchdog", "give-up", 0.03f, 0f));
        ring.add(ev(3, "watchdog", "give-up", 0.03f, 0f));
        assertEquals(2, ring.size());
        assertTrue(ring.tail(10).get(1).contains("x2"));
    }

    @Test
    void capacityDropsOldestAndTailIsOldestFirst() {
        EventRing ring = new EventRing(16);
        for (int t = 0; t < 40; t++)
            ring.add(new EventRing.Event(t, "gather", "mineStep", "target", "t" + t, -1, -1, "moving", "0, 64, 0", ""));
        assertEquals(16, ring.size());
        assertTrue(ring.tail(3).get(0).contains("target=t37"));
        assertTrue(ring.tail(3).get(2).contains("target=t39"));
    }
}
