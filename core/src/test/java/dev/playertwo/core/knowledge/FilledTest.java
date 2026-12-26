package dev.playertwo.core.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FilledTest {
    @Test
    void qualifyKeepsPlainIdWhenEmptyOrNullFluid() {
        assertEquals("techreborn:cell", Filled.qualify("techreborn:cell", null));
        assertEquals("techreborn:cell", Filled.qualify("techreborn:cell", ""));
        assertEquals("techreborn:cell", Filled.qualify("techreborn:cell", "minecraft:empty"));
    }

    @Test
    void qualifyAppendsFluidWithPipe() {
        assertEquals("techreborn:cell|techreborn:diesel",
                Filled.qualify("techreborn:cell", "techreborn:diesel"));
    }

    @Test
    void isQualifiedRequiresItemBeforePipeAndNamespacedFluidAfter() {
        assertTrue(Filled.isQualified("techreborn:cell|techreborn:diesel"));
        assertFalse(Filled.isQualified("techreborn:cell"));
        assertFalse(Filled.isQualified("|techreborn:diesel"));
        assertFalse(Filled.isQualified("techreborn:cell|diesel"));
        assertFalse(Filled.isQualified("techreborn:cell|"));
    }

    @Test
    void baseAndFluidSplitQualifiedIdsAndPassThroughPlainIds() {
        String q = "techreborn:cell|techreborn:diesel";
        assertEquals("techreborn:cell", Filled.base(q));
        assertEquals("techreborn:diesel", Filled.fluid(q));

        assertEquals("techreborn:cell", Filled.base("techreborn:cell"));
        assertNull(Filled.fluid("techreborn:cell"));
        assertEquals("techreborn:cell|plain", Filled.base("techreborn:cell|plain"));
        assertNull(Filled.fluid("techreborn:cell|plain"));
    }
}
