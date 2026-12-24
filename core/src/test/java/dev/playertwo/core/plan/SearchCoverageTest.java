package dev.playertwo.core.plan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SearchCoverageTest {
    @Test void progressIsCoverageIncreaseOnly() {
        SearchCoverage c = new SearchCoverage();
        assertTrue(c.record(1L));
        assertFalse(c.record(1L), "re-searching covered area is not progress");
        assertTrue(c.record(2L));
        assertEquals(2, c.covered());
        c.clear();
        assertTrue(c.record(1L), "new job searches afresh");
    }
}
