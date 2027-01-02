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

    @Test
    void dryShoreAgreementPreventsTwoBlockPingPongAndCommitsToDescent() {
        assertEquals(2, CastStateMachine.DRY_SHORE_MIN_NEIGHBORS);
        CastStateMachine sm = new CastStateMachine();
        sm.ensureSource("minecraft:obsidian");
        sm.transition(Phase.FIND_LAVA, "filled water bucket");

        // Wet shoreline edge near surface needs relocation; a cell satisfying the shared
        // dry-landing threshold does not.
        assertTrue(sm.needsDryShore(false, true, true, false, false));
        assertFalse(sm.needsDryShore(false, true, true, true, false));

        // Walking toward an inland dryTarget: an intermediate non-inland dry cell
        // must not abort the walk two blocks short.
        sm.setDryTarget(new Cell(87, 63, -90), "relocating to inland shore");
        assertEquals(Phase.MOVE_TO_DRY_SHORE, sm.phase());
        assertFalse(sm.isDryTargetReached(true, false, true, true, false, false, true));

        // Arriving at dryTarget (or stepping onto an inland cell) commits directly to DESCEND_TO_LAVA.
        assertTrue(sm.isDryTargetReached(true, false, true, true, true, false, true));
        Transition landed = sm.completeDryTarget("landed on dry shore");
        assertNotNull(landed);
        assertEquals(Phase.MOVE_TO_DRY_SHORE, landed.from());
        assertEquals(Phase.DESCEND_TO_LAVA, landed.to());
        assertNull(sm.dryTarget());

        // Once committed to DESCEND_TO_LAVA on dry ground, stairDown mining the step ahead
        // (dropping dryLanding to false) must not bounce back to MOVE_TO_DRY_SHORE.
        assertFalse(sm.needsDryShore(false, true, true, false, false));

        // Actually flooding or losing dry footing near surface re-triggers relocation.
        assertTrue(sm.needsDryShore(true, true, true, false, true));
        assertTrue(sm.needsDryShore(false, false, true, true, false));
    }

    @Test
    void undergroundDryShoreTriggersOnlyWhenWetOrDryTargetActive() {
        CastStateMachine sm = new CastStateMachine();
        sm.ensureSource("minecraft:obsidian");
        sm.transition(Phase.DESCEND_TO_LAVA, "descending to lava");

        // Dry hop or block-edge straddle over air underground must NOT trigger relocation.
        assertFalse(sm.needsDryShore(false, false, false, false, false));

        // Underground wet floor (fluid present at p/above/below) triggers relocation.
        assertTrue(sm.needsDryShore(false, false, false, false, true));

        // Active dryTarget underground keeps relocation active until landed.
        sm.setDryTarget(new Cell(86, -53, -110), "relocating from flooded cave");
        assertTrue(sm.needsDryShore(false, false, false, false, false));
        sm.completeDryTarget("landed");
        assertFalse(sm.needsDryShore(false, false, false, false, false));

        // Near-surface non-standable footing still triggers relocation.
        assertTrue(sm.needsDryShore(false, false, true, false, false));
    }
}
