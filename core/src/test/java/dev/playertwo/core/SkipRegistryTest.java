package dev.playertwo.core;

import dev.playertwo.core.nav.SkipRegistry;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SkipRegistryTest {
    @Test void unchangedStateStaysSkippedPastAnyClock() {
        var r = new SkipRegistry();
        r.record(127, 65, -300, 1000, "approach step wedged repeatedly", "andesite/air/air@139,63,-308");
        assertTrue(r.blocked(127, 65, -300, "andesite/air/air@139,63,-308"));
        assertEquals(1, r.get(127, 65, -300).count());
    }
    @Test void changedStateAllowsRepickAndClears() {
        var r = new SkipRegistry();
        r.record(127, 65, -300, 1000, "wedged", "andesite/air/air@139,63,-308");
        assertFalse(r.blocked(127, 65, -300, "dirt/air/air@130,63,-300"));
        assertNull(r.get(127, 65, -300));
    }
    @Test void repeatSkipCounts() {
        var r = new SkipRegistry();
        r.record(1, 2, 3, 1, "a", "f"); r.record(1, 2, 3, 2, "a", "f");
        assertEquals(2, r.get(1, 2, 3).count());
    }
    @Test void capabilityAndFluidStateChangeInvalidatesSkip() {
        var r = new SkipRegistry();
        r.record(10, 64, 10, 500, "no scaffold", "air/minecraft:water:flow/air|chunk=0,0|scaf=false|tools={}");
        assertTrue(r.blocked(10, 64, 10, "air/minecraft:water:flow/air|chunk=0,0|scaf=false|tools={}"));
        assertFalse(r.blocked(10, 64, 10, "air/minecraft:water:src/air|chunk=0,0|scaf=false|tools={}"));
        r.record(20, 70, 20, 600, "no pickaxe", "stone/stone/air|chunk=1,1|scaf=true|tools={}");
        assertFalse(r.blocked(20, 70, 20, "stone/stone/air|chunk=1,1|scaf=true|tools={pickaxe=1}"));
    }
}
