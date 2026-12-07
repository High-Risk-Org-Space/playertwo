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
        var blocks = new java.util.ArrayList<>(java.util.Collections.nCopies(Telemetry.SIDE * Telemetry.SIDE * Telemetry.SIDE, "minecraft:stone"));
        blocks.set(0, "Steve's chest");
        var biomes = new java.util.ArrayList<>(java.util.Collections.nCopies(Telemetry.BIOME_SIDE * Telemetry.BIOME_SIDE, "minecraft:plains"));
        biomes.set(0, "bad biome");
        biomes.set(1, "unloaded:biome");
        String sent = Telemetry.map("0.1+1", "1.21.1", "neoforge", e, blocks, biomes).orElseThrow();
        assertFalse(sent.contains("Steve"));
        assertFalse(sent.contains("bad biome"));
        var obj = com.google.gson.JsonParser.parseString(sent).getAsJsonObject();
        assertEquals(48, obj.get("size").getAsInt());
        assertEquals("[\"other:block\",\"minecraft:stone\"]", obj.getAsJsonArray("palette").toString());
        assertEquals("[0,1,1,110591]", obj.getAsJsonArray("cells").toString());
        var bObj = obj.getAsJsonObject("biomes");
        assertEquals(60, bObj.get("size").getAsInt());
        assertEquals("[\"unknown:biome\",\"unloaded:biome\",\"minecraft:plains\"]", bObj.getAsJsonArray("palette").toString());
        assertEquals(3600, bObj.getAsJsonArray("grid").size());
        assertEquals("0", bObj.getAsJsonArray("grid").get(0).getAsString());
        assertEquals("1", bObj.getAsJsonArray("grid").get(1).getAsString());
        assertEquals("2", bObj.getAsJsonArray("grid").get(2).getAsString());

        for (int i = 0; i < 300; i++) blocks.set(i, "mod:b" + i);
        for (int i = 0; i < 45; i++) biomes.set(i, "mod:bio" + i);
        var capped = com.google.gson.JsonParser.parseString(Telemetry.map("1", "1", "forge", e, blocks, biomes).orElseThrow()).getAsJsonObject();
        assertTrue(capped.getAsJsonArray("palette").size() <= Telemetry.PALETTE);
        assertEquals("10", capped.getAsJsonObject("biomes").getAsJsonArray("grid").get(36).getAsString());
        assertTrue(Telemetry.map("1", "1", "forge", e, List.of(), biomes).isEmpty());
        assertTrue(Telemetry.map("1", "1", "forge", e, blocks, List.of()).isEmpty());
    }

    @Test
    void failureLogsAreScrubbedAndCapped() {
        var lines = new java.util.ArrayList<String>();
        for (int i = 0; i < 5100; i++) lines.add("line " + i + " Steve_1 192.168.1.1 /home/jane/mc ghp_abcdefgh12345");
        String summary = Telemetry.stackSummary(new IllegalStateException("broke for Steve_1"), 5);
        assertTrue(summary.contains("IllegalStateException: broke for Steve_1"));
        String sent = Telemetry.failure("0.1+1", "1.21.1", "neoforge", "obtain", "minecraft:iron_ore", "no_path",
                "Steve_1 stuck at 10.0.0.1", summary, lines, List.of("Steve_1")).orElseThrow();
        assertFalse(sent.contains("Steve_1"));
        assertFalse(sent.contains("192.168.1.1"));
        assertFalse(sent.contains("/home/jane"));
        assertFalse(sent.contains("ghp_abcdefgh12345"));
        var obj = com.google.gson.JsonParser.parseString(sent).getAsJsonObject();
        assertEquals(Telemetry.MAX_LOG_LINES, obj.getAsJsonArray("lines").size());
        assertTrue(obj.getAsJsonArray("lines").get(0).getAsString().startsWith("line 100 "));
        assertTrue(Telemetry.failure("1", "1", "forge", "error", "", "", "", summary, List.of(), List.of()).isPresent());
        assertTrue(Telemetry.failure("1", "1", "forge", "unknown_task", "", "", "", "", List.of(), List.of()).isEmpty());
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
