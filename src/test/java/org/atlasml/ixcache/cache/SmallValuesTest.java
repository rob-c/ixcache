package org.atlasml.ixcache.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The small values the cache's arithmetic rests on, at their edges: a range
 * clamped to a file, a block count for an awkward size, a key's file name.
 * These are the functions every read goes through, so an off-by-one here is an
 * off-by-one in every reply.
 */
class SmallValuesTest {

    private static final int BLOCK = 65536;

    @ParameterizedTest
    @CsvSource({
            "0,10,1000,10",
            "990,10,1000,10",
            "995,10,1000,5",
            "1000,10,1000,0",
            "1001,10,1000,0"})
    void aRangeIsClampedToWhatTheFileHas(long offset, int length, long size, int expected) {
        assertEquals(expected, new Range(offset, length).clamp(size).length());
    }

    @ParameterizedTest
    @CsvSource({
            "0,0", "1,1", "65535,1", "65536,1", "65537,2", "131071,2", "131072,2", "131073,3"})
    void aFilesBlockCountIsItsSizeRoundedUp(long size, int blocks) {
        assertEquals(blocks, FileMeta.numBlocks(size, BLOCK));
    }

    @Test
    void aSizeOfNoBytesIsNoBlocks() {
        assertEquals(0, FileMeta.numBlocks(0, BLOCK));
    }

    @Test
    void aRangeThatEndsExactlyAtTheFileIsNotShortened() {
        Range range = new Range(0, BLOCK);
        assertEquals(BLOCK, range.clamp(BLOCK).length());
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "rucio:user.ivukotic:f.dat", "path:door:1094/store/f",
            "üñïcode", "a very long key with spaces and slashes /store/f"})
    void aKeyHasAStableFileName(String id) {
        assertEquals(new CacheKey(id).fileName(), new CacheKey(id).fileName());
        assertEquals(64, new CacheKey(id).fileName().length(), "SHA-256 hex");
    }

    @Test
    void anEmptyKeyIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new CacheKey(""));
    }

    @Test
    void aBitsetWithTheLastBlockSetCountsTheShortBlockShort() {
        BitSet present = new BitSet();
        present.set(2);
        FileMeta meta = new FileMeta("k", "o", 2 * BLOCK + 100, BLOCK, 1L, present);
        assertEquals(100, meta.cachedBytes(), "the last block holds 100 bytes of the 65536 it could");
    }

    @Test
    void aKeyComparesByItsId() {
        assertEquals(new CacheKey("x"), new CacheKey("x"));
        assertTrue(!new CacheKey("x").equals(new CacheKey("y")));
        assertEquals(new CacheKey("x").hashCode(), new CacheKey("x").hashCode(),
                "equal keys must hash alike, or a map of them loses entries");
    }
}
