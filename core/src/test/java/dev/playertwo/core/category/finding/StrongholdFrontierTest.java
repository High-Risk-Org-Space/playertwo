package dev.playertwo.core.category.finding;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class StrongholdFrontierTest {
    @Test
    void deduplicatesWithinSameCoarseCell() {
        StrongholdFrontier f = new StrongholdFrontier();
        f.addCell(0, 10, 0);
        f.addCell(3, 13, 3);
        assertTrue(f.isKnownCell(1, 11, 2));
        assertEquals(1, f.pendingCount());

        f.markVisited(2, 12, 2);
        assertEquals(0, f.pendingCount());
        assertEquals(1, f.visitedCount());
        f.addCell(1, 10, 1);
        assertEquals(0, f.pendingCount());
    }

    @Test
    void selectsNearestPendingTargetAndSkipsFailed() {
        StrongholdFrontier f = new StrongholdFrontier();
        f.addCell(20, 10, 0);
        f.addCell(8, 10, 0);
        f.addCell(12, 10, 0);

        StrongholdFrontier.Target first = f.nextNearest(0, 10, 0);
        assertEquals(new StrongholdFrontier.Target(8, 10, 0, false), first);

        f.markFailed(first);
        assertEquals(1, f.failedCount());
        assertEquals(2, f.pendingCount());
        f.addCell(9, 11, 1); // same 4x4x4 cell as failed (8,10,0)
        assertEquals(2, f.pendingCount());

        assertEquals(new StrongholdFrontier.Target(12, 10, 0, false), f.nextNearest(0, 10, 0));
    }

    @Test
    void doorwayNearVisitedFloorCellInSameAndAdjacentCellStaysPendingUntilCleared() {
        StrongholdFrontier f = new StrongholdFrontier();
        // Floor cell at (1, 10, 1) -> coarse cell (0, 2, 0).
        f.markVisited(1, 10, 1);

        // Doorway 1 block away in the SAME 4x4x4 cell (0, 2, 0).
        f.addDoorway(2, 10, 1);
        // Doorway 2 blocks away in an ADJACENT 4x4x4 cell (1, 2, 0).
        f.addDoorway(4, 10, 1);

        assertEquals(2, f.pendingCount());
        assertTrue(f.isKnownDoorway(2, 10, 1));
        assertTrue(f.isKnownDoorway(4, 10, 1));

        StrongholdFrontier.Target t1 = f.nextNearest(1, 10, 1);
        assertEquals(new StrongholdFrontier.Target(2, 10, 1, true), t1);
        f.markDoorwayCleared(2, 10, 1);
        assertEquals(1, f.pendingCount());

        StrongholdFrontier.Target t2 = f.nextNearest(1, 10, 1);
        assertEquals(new StrongholdFrontier.Target(4, 10, 1, true), t2);
        f.markDoorwayCleared(4, 10, 1);
        assertEquals(0, f.pendingCount());
    }

    @Test
    void resetClearsAllState() {
        StrongholdFrontier f = new StrongholdFrontier();
        f.markVisited(0, 0, 0);
        f.addCell(8, 0, 0);
        f.addDoorway(1, 0, 0);
        f.markFailed(new StrongholdFrontier.Target(16, 0, 0, false));

        f.reset();
        assertEquals(0, f.visitedCount());
        assertEquals(0, f.failedCount());
        assertEquals(0, f.pendingCount());
        assertNull(f.nextNearest(0, 0, 0));
        assertFalse(f.isKnownCell(0, 0, 0));
        assertFalse(f.isKnownDoorway(1, 0, 0));
    }
}
