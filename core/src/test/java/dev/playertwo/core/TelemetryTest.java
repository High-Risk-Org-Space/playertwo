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
    void surroundingsAreBlockIdsOnly() {
        var e = Telemetry.event("obtain", "minecraft:iron_ore", "failed", "I can't get there", 1, 2, 3).orElseThrow();
        var blocks = new java.util.ArrayList<>(java.util.Collections.nCopies(729, "minecraft:stone"));
        blocks.set(0, "Steve's chest");
        String sent = Telemetry.map("0.1+1", "1.21.1", "neoforge", e, blocks).orElseThrow();
        assertFalse(sent.contains("Steve"));
        assertTrue(sent.contains("\"palette\":[\"other:block\",\"minecraft:stone\"]"));
        for (int i = 0; i < 100; i++) blocks.set(i, "mod:b" + i);
        var palette = com.google.gson.JsonParser.parseString(Telemetry.map("1", "1", "forge", e, blocks).orElseThrow()).getAsJsonObject().getAsJsonArray("palette");
        assertTrue(palette.size() <= Telemetry.PALETTE);
        assertTrue(Telemetry.map("1", "1", "forge", e, List.of()).isEmpty());
    }

    @Test
    void keysAreRandomAndShownOnlyAsAHash() {
        String key = Telemetry.newKey();
        assertTrue(Telemetry.isKey(key));
        assertNotEquals(key, Telemetry.newKey());
        String id = Telemetry.installId(key);
        assertEquals(Telemetry.INSTALL_ID_LENGTH, id.length());
        assertTrue(id.matches("[0-9a-f]{32}"));
        assertFalse(key.contains(id));
    }
}
