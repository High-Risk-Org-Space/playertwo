package dev.playertwo.core;

import dev.playertwo.core.brain.Settings;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SettingsTest {
    @Test
    void roundTripsJsonAndLlmEnabledState() {
        Settings s = new Settings();
        assertFalse(s.llmEnabled());

        s.autonomy = Settings.Autonomy.OWNER_ONLY;
        s.debug = false;
        s.autoLoot = false;
        s.teleport = false;
        s.instantFelling = true;
        s.flattenRadius = 10;
        s.survival = false;
        s.keepLoaded = 0;
        s.maxCompanions = 12;
        s.deathNeedsRevival = true;
        s.bundledModel = false;
        s.llmProtocol = "anthropic";
        s.llmEndpoint = "http://localhost:11434";
        s.llmModel = "qwen2.5:3b";
        s.llmJsonMode = false;
        s.llmApiKeyEnv = "CUSTOM_KEY";
        s.reviveCost.clear();
        s.reviveCost.put("minecraft:diamond", 1);

        Settings loaded = new Settings();
        loaded.load(new StringReader(s.toJson()));

        assertTrue(loaded.llmEnabled());
        assertEquals(Settings.Autonomy.OWNER_ONLY, loaded.autonomy);
        assertFalse(loaded.debug);
        assertFalse(loaded.autoLoot);
        assertFalse(loaded.teleport);
        assertTrue(loaded.instantFelling);
        assertEquals(10, loaded.flattenRadius);
        assertFalse(loaded.survival);
        assertEquals(0, loaded.keepLoaded);
        assertEquals(12, loaded.maxCompanions);
        assertTrue(loaded.deathNeedsRevival);
        assertFalse(loaded.bundledModel);
        assertEquals("anthropic", loaded.llmProtocol);
        assertEquals("http://localhost:11434", loaded.llmEndpoint);
        assertEquals("qwen2.5:3b", loaded.llmModel);
        assertFalse(loaded.llmJsonMode);
        assertEquals("CUSTOM_KEY", loaded.llmApiKeyEnv);
        assertEquals(Map.of("minecraft:diamond", 1), loaded.reviveCost);
    }

    @Test
    void clampsBoundsAndParsesCaseInsensitiveAutonomy() {
        Settings low = new Settings();
        low.load(new StringReader("""
                {"autonomy":"commanded_only","flatten_radius":0,"keep_loaded":-3,"max_companions":0,
                 "llm":{"endpoint":"   ","model":"m"}}
                """));
        assertEquals(Settings.Autonomy.COMMANDED_ONLY, low.autonomy);
        assertEquals(1, low.flattenRadius);
        assertEquals(0, low.keepLoaded);
        assertEquals(1, low.maxCompanions);
        assertFalse(low.llmEnabled());

        Settings high = new Settings();
        high.load(new StringReader("""
                {"flatten_radius":99,"llm":{"endpoint":"http://x","model":"   "}}
                """));
        assertEquals(16, high.flattenRadius);
        assertFalse(high.llmEnabled());
    }
}
