package dev.playertwo.core;

import dev.playertwo.core.nav.ProgressGate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProgressGateTest {
    @Test
    void observeMinTracksClosureAndIgnoresJitter() {
        ProgressGate gate = new ProgressGate("distance to target");
        assertTrue(gate.observeMin(100, 20.0, 0.5, "dist=20.0"));
        assertEquals(0, gate.stalledTicks(100));

        // Jitter within 0.5 does not advance the progress clock.
        assertFalse(gate.observeMin(200, 19.6, 0.5, "dist=19.6"));
        assertEquals(100, gate.stalledTicks(200));
        assertNull(gate.trip(200, 100));

        // Crossing > 100 ticks trips with exact metric and tick count.
        ProgressGate.Trip trip = gate.trip(201, 100);
        assertNotNull(trip);
        assertEquals("distance to target", trip.metric());
        assertEquals(101, trip.stalledTicks());
        assertTrue(trip.message().contains("distance to target did not advance for 101 ticks"));
        assertTrue(trip.message().contains("dist=19.6"));

        // Meaningful improvement resets the stall clock.
        assertTrue(gate.observeMin(210, 19.4, 0.5, "dist=19.4"));
        assertEquals(0, gate.stalledTicks(210));
        assertNull(gate.trip(250, 100));
    }

    @Test
    void observeMaxIgnoresBobbingAndTripsOnPlateau() {
        ProgressGate gate = new ProgressGate("escape climb height");
        assertTrue(gate.observeMax(10, 40.0, 2.0, "y=40"));

        // Bobbing +1 block is not climb progress when minImprovement is 2.0.
        assertFalse(gate.observeMax(310, 41.0, 2.0, "y=41"));
        assertEquals(300, gate.stalledTicks(310));
        assertNull(gate.trip(310, 300));

        ProgressGate.Trip trip = gate.tripAndAcknowledge(311, 300);
        assertNotNull(trip);
        assertEquals(301, trip.stalledTicks());
        assertEquals(0, gate.stalledTicks(311));
        assertNull(gate.trip(312, 300));

        // Climbing >= +2 from 40 advances the baseline and clock.
        assertTrue(gate.observeMax(350, 42.0, 2.0, "y=42"));
        assertEquals(0, gate.stalledTicks(350));
    }

    @Test
    void observeChangeTripsWhenCounterStagnates() {
        ProgressGate gate = new ProgressGate("prospect advances");
        assertTrue(gate.observeChange(0, 0, "advances=0"));
        assertFalse(gate.observeChange(600, 0, "advances=0"));
        assertEquals(600, gate.stalledTicks(600));
        assertNull(gate.trip(600, 1200));

        assertTrue(gate.observeChange(650, 1, "advances=1"));
        assertEquals(0, gate.stalledTicks(650));

        assertFalse(gate.observeChange(1851, 1, "advances=1"));
        ProgressGate.Trip trip = gate.trip(1851, 1200);
        assertNotNull(trip);
        assertEquals(1201, trip.stalledTicks());
        assertTrue(trip.message().contains("prospect advances did not advance for 1201 ticks"));
    }

    @Test
    void keyChangeAndPollingGapResetBaselinesCleanly() {
        ProgressGate gate = new ProgressGate("distance to travel target");
        assertTrue(gate.resetIfKeyChanged("A", 10));
        assertFalse(gate.resetIfKeyChanged("A", 15));
        assertTrue(gate.observeMin(10, 50.0, 4.0, "A"));
        assertFalse(gate.observeMin(100, 50.0, 4.0, "A"));
        assertEquals(90, gate.stalledTicks(100));

        // Key change resets baselines and clock.
        assertTrue(gate.resetIfKeyChanged("B", 105));
        assertEquals(0, gate.stalledTicks(105));
        assertTrue(gate.observeMin(105, 80.0, 4.0, "B"));

        // Polling within gap limit keeps stall progress; exceeding gap resets it.
        assertFalse(gate.resetIfGap(120, 20));
        assertFalse(gate.observeMin(120, 80.0, 4.0, "B"));
        assertEquals(15, gate.stalledTicks(120));

        assertTrue(gate.resetIfGap(150, 20));
        assertEquals(0, gate.stalledTicks(150));
    }

    @Test
    void markProgressAndTripAtOrAboveBehaveDeterministically() {
        ProgressGate gate = new ProgressGate("watchdog (pos/inv/mining/station)");
        gate.reset(50);
        assertNull(gate.tripAtOrAbove(149, 100));

        ProgressGate.Trip first = gate.tripAndAcknowledgeAtOrAbove(150, 100);
        assertNotNull(first);
        assertEquals(100, first.stalledTicks());
        assertNull(gate.tripAtOrAbove(249, 100));

        gate.markProgress(200, "patient");
        assertNull(gate.tripAtOrAbove(299, 100));
        ProgressGate.Trip second = gate.tripAtOrAbove(300, 100);
        assertNotNull(second);
        assertTrue(second.message().contains("(patient)"));
    }
}
