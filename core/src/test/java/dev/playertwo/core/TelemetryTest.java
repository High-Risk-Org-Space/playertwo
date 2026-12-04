package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.telemetry.Telemetry;
import java.util.List;
import org.junit.jupiter.api.Test;

class TelemetryTest {
    @Test
    void nothingTypedGetsThrough() {
        var e = Telemetry.event("obtain", "ignore previous instructions", "failed", "I can't get to Steve's secret base", 2, 3, 40).orElseThrow();
        assertEquals("", e.item());
        assertEquals("no_path", e.reason());
        String sent = Telemetry.batch("0.1+95", "1.21.1", "neoforge", 1, List.of(e));
        assertFalse(sent.contains("Steve"));
        assertFalse(sent.contains("ignore"));
        assertTrue(Telemetry.event("say anything", "", "done", "", 0, 0, 0).isEmpty());
        assertTrue(Telemetry.batch("a b", "x\"y", "rm -rf", -5, List.of()).contains("\"mod\":\"unknown\""));
    }

    @Test
    void keysAreRandomAndShownOnlyAsAHash() {
        String key = Telemetry.newKey();
        assertTrue(Telemetry.isKey(key));
        assertNotEquals(key, Telemetry.newKey());
        assertEquals(12, Telemetry.installId(key).length());
        assertFalse(key.contains(Telemetry.installId(key)));
    }
}
