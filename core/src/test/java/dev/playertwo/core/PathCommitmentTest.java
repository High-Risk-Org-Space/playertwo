package dev.playertwo.core;

import dev.playertwo.core.nav.PathCommitment;
import static dev.playertwo.core.nav.PathCommitment.Decision.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PathCommitmentTest {
    @Test void samePathContinuesStepAfterStep() {
        var c = new PathCommitment();
        assertEquals(COMMIT, c.request("53,-28,6", "route24", "candle/air@66,-28,14"));
        // Each step/tick/caller asking for the same path continues it, never replans.
        for (int i = 0; i < 100; i++)
            assertEquals(CONTINUE, c.request("53,-28,6", "route24", "candle/air@66,-28,14"));
        assertTrue(c.active());
    }

    @Test void differentTargetDoesNotReplaceCommittedPath() {
        var c = new PathCommitment();
        assertEquals(COMMIT, c.request("-83,70,-107", "surface26", "water@-81,48,-103"));
        // Alternating callers (segment 51390435321 x39): the committed path
        // keeps executing; the other target must wait or preempt explicitly.
        assertEquals(TARGET_CHANGE, c.request("-81,48,-101", "dry3", "water@-81,48,-103"));
        assertEquals(CONTINUE, c.request("-83,70,-107", "surface26", "water@-81,48,-103"));
    }

    @Test void identicalReplanRetriesOnceThenBanned() {
        var c = new PathCommitment();
        assertEquals(COMMIT, c.request("-39,68,-20", "2steps1place", "air/cobble@-41,70,-18"));
        c.invalidate("step wedged: no distance improvement");
        assertEquals("step wedged: no distance improvement", c.lastInvalidationReason());
        // Step-blocked invalidation is itself a situation change: the sole
        // legitimate approach retries once instead of being starved
        // (run 51483212093 diamond42 identical skipApproach x152/501t).
        assertEquals(COMMIT, c.request("-39,68,-20", "2steps1place", "air/cobble@-41,70,-18"));
        c.invalidate("step wedged: no distance improvement");
        // Second identical invalidation: unchanged state, banned.
        assertEquals(IDENTICAL_REPLAN, c.request("-39,68,-20", "2steps1place", "air/cobble@-41,70,-18"));
        // A genuinely different plan on the same state is allowed.
        assertEquals(COMMIT, c.request("-39,68,-20", "diggingOnly", "air/cobble@-41,70,-18"));
    }

    @Test void fingerprintOscillationDoesNotEvadeBan() {
        var c = new PathCommitment();
        // Floor placed (fingerprint B), mined by teardown (back to A),
        // re-placed (B): segment 51425012327 place/mine x7840.
        assertEquals(COMMIT, c.request("-39,68,-20", "2steps1place", "floorAir@-41,70,-18"));
        c.invalidate("world changed under path: placed floor removed");
        assertEquals(COMMIT, c.request("-39,68,-20", "2steps1place", "floorDirt@-41,70,-18"));
        c.invalidate("world changed under path: placed floor removed");
        // Each fingerprint retries once; oscillation is bounded, not endless.
        assertEquals(COMMIT, c.request("-39,68,-20", "2steps1place", "floorAir@-41,70,-18"));
        c.invalidate("world changed under path: placed floor removed");
        assertEquals(COMMIT, c.request("-39,68,-20", "2steps1place", "floorDirt@-41,70,-18"));
        c.invalidate("world changed under path: placed floor removed");
        assertEquals(IDENTICAL_REPLAN, c.request("-39,68,-20", "2steps1place", "floorAir@-41,70,-18"));
        assertEquals(IDENTICAL_REPLAN, c.request("-39,68,-20", "2steps1place", "floorDirt@-41,70,-18"));
    }

    @Test void survivalPreemptionDoesNotBanOriginalApproach() {
        var c = new PathCommitment();
        assertEquals(COMMIT, c.request("13,64,-13", "route", "stone@0,64,0"));
        c.invalidate("survival preemption: target changed", dev.playertwo.core.nav.PathCommitment.Cause.OUTSIDE);
        // State changed by preemption: sole legitimate approach may replan.
        assertEquals(COMMIT, c.request("13,64,-13", "route", "stone@0,64,0"));
        c.invalidate("job ended", dev.playertwo.core.nav.PathCommitment.Cause.OUTSIDE);
        assertEquals(COMMIT, c.request("13,64,-13", "route", "stone@0,64,0"));
        c.invalidate("escape reached surface", dev.playertwo.core.nav.PathCommitment.Cause.OUTSIDE);
        c.invalidate("escape reached surface", dev.playertwo.core.nav.PathCommitment.Cause.OUTSIDE);
        assertEquals(COMMIT, c.request("13,64,-13", "route", "stone@0,64,0"));
    }

    @Test void completedPathMayBeCommittedAgain() {
        var c = new PathCommitment();
        assertEquals(COMMIT, c.request("10,64,5", "route", "grass@0,64,5"));
        c.complete();
        assertFalse(c.active());
        assertEquals(COMMIT, c.request("10,64,5", "route", "grass@0,64,5"));
    }

    @Test void splicedSegmentIsSamePath() {
        var c = new PathCommitment();
        assertEquals(COMMIT, c.request("500,64,5", "segment1", "grass@0,64,5"));
        c.extend("segment1+segment2");
        assertEquals(CONTINUE, c.request("500,64,5", "segment1+segment2", "grass@0,64,5"));
    }
}
