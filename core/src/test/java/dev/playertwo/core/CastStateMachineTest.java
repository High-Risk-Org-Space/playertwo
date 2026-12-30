package dev.playertwo.core;

import dev.playertwo.core.category.breaking.CastStateMachine;
import dev.playertwo.core.category.breaking.CastStateMachine.Cell;
import dev.playertwo.core.category.breaking.CastStateMachine.Phase;
import dev.playertwo.core.category.breaking.CastStateMachine.Transition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CastStateMachineTest {
    @Test
    void pourWaitsFluidTickThenMinesObsidianBeforeReclaim() {
        CastStateMachine sm = new CastStateMachine();
        sm.ensureSource("minecraft:obsidian");
        Cell pour = new Cell(10, -60, 5);

        Transition pourT = sm.notePour(pour, 100);
        assertNotNull(pourT);
        assertEquals(Phase.WAIT_FLUID_TICK, sm.phase());
        assertFalse(sm.allowReclaim());

        // Still waiting during the 10-tick fluid spread window.
        assertTrue(sm.isWaitingFluidTick(100, true));
        assertTrue(sm.isWaitingFluidTick(109, true));
        assertFalse(sm.isWaitingFluidTick(110, true));

        // Obsidian acquired on scan keeps water in place over the pool.
        sm.onTargetAcquired();
        assertFalse(sm.allowReclaim());

        // Once scan finds no obsidian left, allowReclaim unlocks RECLAIM_WATER.
        Transition reclaimT = sm.allowReclaimAfterScan("all cast obsidian mined");
        assertNotNull(reclaimT);
        assertEquals(Phase.RECLAIM_WATER, sm.phase());
        assertTrue(sm.allowReclaim());

        // If another obsidian block is later spotted before reclaim finishes, reclaim pauses again.
        sm.onTargetAcquired();
        assertFalse(sm.allowReclaim());

        sm.allowReclaimAfterScan("no obsidian remaining");
        Transition doneT = sm.onWaterReclaimed();
        assertNotNull(doneT);
        assertEquals(Phase.FIND_LAVA, sm.phase());
        assertNull(sm.pourPos());
        assertFalse(sm.allowReclaim());
    }

    @Test
    void pourInvalidationClearsStateAndTransitionsToFindWater() {
        CastStateMachine sm = new CastStateMachine();
        sm.ensureSource("minecraft:obsidian");
        sm.notePour(new Cell(4, -60, 4), 50);

        assertFalse(sm.isWaitingFluidTick(52, false));
        Transition inv = sm.invalidatePour("poured water displaced");
        assertNotNull(inv);
        assertEquals(Phase.WAIT_FLUID_TICK, inv.from());
        assertEquals(Phase.FIND_WATER, inv.to());
        assertNull(sm.pourPos());
        assertFalse(sm.allowReclaim());
    }

    @Test
    void anchorsAndTransitionsEmitOnlyOnPhaseChange() {
        CastStateMachine sm = new CastStateMachine();
        assertNull(sm.ensureSource("minecraft:obsidian"));

        assertNotNull(sm.transition(Phase.FIND_LAVA, "water carried"));
        assertNull(sm.transition(Phase.FIND_LAVA, "same phase no-op"));

        Cell lava = new Cell(20, -54, -8);
        Cell water = new Cell(-6, 63, 12);
        sm.setLavaAnchor(lava);
        sm.setWaterAnchor(water);
        assertEquals(lava, sm.lavaAnchor());
        assertEquals(water, sm.waterAnchor());

        assertNotNull(sm.transition(Phase.MOVE_TO_LAVA, "moving to lava"));
        Transition invLava = sm.invalidateLavaAnchor("skipped in SkipRegistry");
        assertNotNull(invLava);
        assertEquals(Phase.MOVE_TO_LAVA, invLava.from());
        assertEquals(Phase.FIND_LAVA, invLava.to());
        assertNull(sm.lavaAnchor());
        assertEquals(Phase.FIND_LAVA, sm.phase());

        assertNotNull(sm.transition(Phase.MOVE_TO_WATER, "moving to water"));
        Transition invWater = sm.invalidateWaterAnchor("water source drained");
        assertNotNull(invWater);
        assertEquals(Phase.MOVE_TO_WATER, invWater.from());
        assertEquals(Phase.FIND_WATER, invWater.to());
        assertNull(sm.waterAnchor());
        assertEquals(Phase.FIND_WATER, sm.phase());
    }

    @Test
    void sourceSwitchAndResetClearAllAnchorsAndPourState() {
        CastStateMachine sm = new CastStateMachine();
        sm.ensureSource("minecraft:obsidian");
        sm.setWaterAnchor(new Cell(1, 64, 1));
        sm.setLavaAnchor(new Cell(2, -54, 2));
        sm.setDryTarget(new Cell(3, 64, 3), "moving to dry shore");
        sm.notePour(new Cell(2, -53, 2), 200);

        assertTrue(sm.suppressDropApproach(false));
        assertTrue(sm.suppressDropApproach(true));

        Transition sw = sm.ensureSource("other:cast_block");
        assertNotNull(sw);
        assertEquals(Phase.IDLE, sm.phase());
        assertNull(sm.waterAnchor());
        assertNull(sm.lavaAnchor());
        assertNull(sm.dryTarget());
        assertNull(sm.pourPos());
        assertEquals("other:cast_block", sm.sourceId());

        sm.setDryTarget(new Cell(5, 64, 5), "shore");
        assertNotNull(sm.reset("job ended"));
        assertNull(sm.reset("already idle"));
        assertEquals("", sm.sourceId());
        assertNull(sm.dryTarget());
    }
}
