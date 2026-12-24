package dev.playertwo.core;

import dev.playertwo.core.plan.ExclusionGate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExclusionGateTest {
    @Test void identicalStateDoesNotClearTwice() {
        var g = new ExclusionGate();
        assertTrue(g.tryClear("overworld|chunk 0,0|surface|invA"));
        // Rest/timer alone is not a state change: identical plan must not
        // be re-chosen (enchant sugar_cane x127, run 51483212093).
        assertFalse(g.tryClear("overworld|chunk 0,0|surface|invA"));
        assertEquals(1, g.clears());
    }

    @Test void movedOrResuppliedStateClearsAgain() {
        var g = new ExclusionGate();
        assertTrue(g.tryClear("overworld|chunk 0,0|surface|invA"));
        assertTrue(g.tryClear("overworld|chunk 4,0|surface|invA")); // searched new area
        assertTrue(g.tryClear("overworld|chunk 4,0|surface|invB")); // new tools/inventory
        g.reset();
        assertTrue(g.tryClear("overworld|chunk 4,0|surface|invB")); // new goal
    }
}
