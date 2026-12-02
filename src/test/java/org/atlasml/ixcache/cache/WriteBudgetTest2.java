package org.atlasml.ixcache.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The bound on bytes waiting on a disk, and the rule that makes it safe: a
 * write is always admitted when nothing else is waiting, however big it is.
 * Otherwise one fetch larger than the cap could never be admitted and the
 * disk could never drain — a deadlock built out of a safety limit.
 *
 * <p>Past the cap, a fetch still reaches the reader that asked for it but is
 * not cached: a cache that degrades beats one that stalls.
 */
class WriteBudgetTest2 {

    @Test
    void upToTheCapEverythingIsAdmitted() {
        WriteBudget budget = new WriteBudget(1000);
        assertTrue(budget.tryAcquire(400));
        assertTrue(budget.tryAcquire(600));
        assertEquals(0, budget.takeSkipped());
    }

    @Test
    void pastTheCapFetchesAreRefusedAndCountedInBytes() {
        WriteBudget budget = new WriteBudget(1000);
        assertTrue(budget.tryAcquire(900));
        assertFalse(budget.tryAcquire(200), "1100 does not fit in 1000");
        assertFalse(budget.tryAcquire(101));
        assertEquals(301, budget.takeSkipped(),
                "the count is bytes refused, because that is the number an operator wants");
    }

    @Test
    void releasingMakesRoomAgain() {
        WriteBudget budget = new WriteBudget(1000);
        assertTrue(budget.tryAcquire(1000));
        assertFalse(budget.tryAcquire(1));
        budget.release(500);
        assertTrue(budget.tryAcquire(500));
        assertFalse(budget.tryAcquire(1));
    }

    @Test
    void takingTheSkippedCountResetsIt() {
        WriteBudget budget = new WriteBudget(10);
        assertTrue(budget.tryAcquire(10));
        assertFalse(budget.tryAcquire(7));
        assertEquals(7, budget.takeSkipped());
        assertEquals(0, budget.takeSkipped(), "a counter is read once, or a rate is a lie");
    }

    @ParameterizedTest
    @CsvSource({"0,1", "0,4096", "1024,1024", "1024,1025", "10,1000000"})
    void aWriteThatStartsFromNothingIsAlwaysAdmitted(long cap, long request) {
        WriteBudget budget = new WriteBudget(cap);
        assertTrue(budget.tryAcquire(request),
                request + " bytes into an empty budget of " + cap + " must be admitted, or nothing drains");
    }

    @Test
    void theSecondWriteIsWhereTheCapBites() {
        WriteBudget budget = new WriteBudget(4096);
        assertTrue(budget.tryAcquire(4096), "the first one sets the working set");
        assertFalse(budget.tryAcquire(1), "and the next byte past the cap waits");
    }

    @Test
    void releasingMoreThanWasAcquiredDoesNotHandOutBudgetNobodyHas() {
        WriteBudget budget = new WriteBudget(100);
        budget.release(500);                       // a caller double-releasing
        assertTrue(budget.tryAcquire(100), "an empty budget admits one write");
    }
}
