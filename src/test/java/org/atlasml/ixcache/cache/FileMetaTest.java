package org.atlasml.ixcache.cache;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The metadata file a cached entry is: the geometry, the bitmap and a CRC32
 * over the lot. It is the only thing standing between a restart and serving
 * bytes nobody can vouch for, so every way it can be wrong is worth a test.
 */
class FileMetaTest {

    private static final int BLOCK = 1024;

    private static FileMeta meta(BitSet present) {
        return new FileMeta("rucio:user.ivukotic:f.dat", "root://door:1094//store/f", 2500, BLOCK,
                1700000000000L, present);
    }

    @Test
    void aRoundTripKeepsEveryField() throws IOException {
        BitSet present = new BitSet();
        present.set(0);
        present.set(2);

        FileMeta back = FileMeta.decode(meta(present).encode());

        assertEquals("rucio:user.ivukotic:f.dat", back.key());
        assertEquals("root://door:1094//store/f", back.originUrl());
        assertEquals(2500, back.fileSize());
        assertEquals(BLOCK, back.blockSize());
        assertEquals(1700000000000L, back.lastAccess());
        assertArrayEquals(new long[] {5}, present.toLongArray());
        assertEquals(2, back.present().cardinality());
    }

    @ParameterizedTest
    @CsvSource({"0,1024,0", "1,1024,1", "1023,1024,1", "1024,1024,1", "1025,1024,2",
            "2048,1024,2", "100000,65536,2"})
    void aFileHasAsManyBlocksAsItFills(long size, int blockSize, int blocks) {
        assertEquals(blocks, FileMeta.numBlocks(size, blockSize));
    }

    @Test
    void aFileTooLargeForItsBlockSizeIsRefusedRatherThanTruncated() {
        assertThrows(IllegalArgumentException.class,
                () -> FileMeta.numBlocks((long) Integer.MAX_VALUE * BLOCK + 1, BLOCK));
    }

    @Test
    void theBytesHeldAreThePresentBlocksWithTheLastOneShort() {
        BitSet present = new BitSet();
        present.set(0);
        assertEquals(BLOCK, meta(present).cachedBytes());

        present.set(2);
        assertEquals(BLOCK + 452, meta(present).cachedBytes(), "the last block holds what is left");

        present.set(1);
        assertEquals(2500, meta(present).cachedBytes(), "a whole file is its size, not its blocks");
    }

    @Test
    void anEntryThatIsNotMetadataIsRefused() {
        assertThrows(IOException.class, () -> FileMeta.decode(new byte[4]));
        assertThrows(IOException.class, () -> FileMeta.decode(new byte[64]));
    }

    @Test
    void anEntryWhoseChecksumIsWrongIsRefused() {
        byte[] encoded = meta(new BitSet()).encode();
        encoded[encoded.length - 3] ^= 0x01;
        assertThrows(IOException.class, () -> FileMeta.decode(encoded));
    }

    @Test
    void anEntryFromANewerVersionIsRefused() {
        byte[] encoded = meta(new BitSet()).encode();
        // The version is the second int; changing it must not be ignored,
        // because a later version may mean something else by these bytes.
        int versionAt = 4;
        encoded[versionAt + 3] = 2;
        assertThrows(IOException.class, () -> FileMeta.decode(encoded));
    }

    @Test
    void anEntryIsWrittenAndReadBackFromDisk(@TempDir Path dir) throws IOException {
        BitSet present = new BitSet();
        present.set(1);
        Path file = dir.resolve("entry.meta");

        meta(present).write(file);
        FileMeta back = FileMeta.read(file);

        assertEquals("rucio:user.ivukotic:f.dat", back.key());
        assertEquals(1, back.present().cardinality());
        assertTrue(back.present().get(1));
        assertFalse(back.present().get(0));
    }

    @Test
    void aTruncatedEntryOnDiskIsAnErrorNotAnEmptyEntry(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("entry.meta");
        Files.write(file, meta(new BitSet()).encode());

        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(bytes, bytes.length / 2));

        assertThrows(IOException.class, () -> FileMeta.read(file));
    }

    @Test
    void aKeyWithCharactersThatAreNotAsciiStillRoundTrips() throws IOException {
        FileMeta awkward = new FileMeta("path:door:1094/üñïcode/f", "root://door//üñïcode/f", 10,
                BLOCK, 1L, new BitSet());
        assertEquals("path:door:1094/üñïcode/f", FileMeta.decode(awkward.encode()).key());
    }

    @Test
    void anEmptyBitmapIsAnEntryWithNothingHeld() throws IOException {
        FileMeta back = FileMeta.decode(meta(new BitSet()).encode());
        assertEquals(0, back.cachedBytes());
        assertEquals(3, back.numBlocks());
    }
}
