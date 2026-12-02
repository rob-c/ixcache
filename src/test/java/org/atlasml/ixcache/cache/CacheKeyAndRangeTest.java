package org.atlasml.ixcache.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The two small values the cache is built out of: identity, and a byte range. */
class CacheKeyAndRangeTest {

    @Test
    void aKeyWithNothingInItIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new CacheKey(""));
        assertThrows(IllegalArgumentException.class, () -> new CacheKey(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"rucio:user.ivukotic:f.dat", "path:door:1094/store/f",
            "a", "üñïcode", "path with spaces/x"})
    void everyKeyHasAFileNameThatIsSafeOnDisk(String id) {
        String name = new CacheKey(id).fileName();
        assertTrue(name.matches("[0-9a-f]{64}"), name);
    }

    @Test
    void theSameKeyIsTheSameFileNameAndNothingElseIs() {
        assertEquals(new CacheKey("a").fileName(), new CacheKey("a").fileName());
        assertNotEquals(new CacheKey("a").fileName(), new CacheKey("b").fileName());
    }

    @Test
    void aKeyIsEqualToAnotherWithTheSameId() {
        assertEquals(new CacheKey("rucio:x:y"), new CacheKey("rucio:x:y"));
        assertNotEquals(new CacheKey("rucio:x:y"), new CacheKey("rucio:x:z"));
    }

    @Test
    void aRangeKnowsWhereItEnds() {
        assertEquals(1100, new Range(100, 1000).end());
        assertEquals(0, new Range(0, 0).end());
    }

    @Test
    void aRangeInsideTheFileIsItself() {
        Range range = new Range(100, 100);
        assertEquals(range, range.clamp(1000));
    }

    @Test
    void aRangeRunningPastTheEndStopsAtIt() {
        assertEquals(50, new Range(950, 100).clamp(1000).length());
        assertEquals(950, new Range(950, 100).clamp(1000).offset());
    }

    @Test
    void aRangeEntirelyPastTheEndHoldsNothing() {
        Range clamped = new Range(2000, 100).clamp(1000);
        assertEquals(0, clamped.length());
        assertEquals(2000, clamped.offset(), "it says where it was, with no bytes");
    }

    @ParameterizedTest
    @CsvSource({"-1,10", "0,-1", "-1,-1"})
    void aRangeThatGoesBackwardsIsRefused(long offset, int length) {
        assertThrows(IllegalArgumentException.class, () -> new Range(offset, length));
    }

    @Test
    void clampingToAnEmptyFileLeavesNothing() {
        assertEquals(0, new Range(0, 10).clamp(0).length());
    }
}
