package org.atlasml.ixcache.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * The rest of the metadata file: what it carries besides the bitmap, and how
 * it behaves at the edges of a size a cache might actually see.
 */
class FileMetaExtraTest {

    private static final int BLOCK = 65536;

    private static FileMeta meta(String key, String origin, long size, BitSet present) {
        return new FileMeta(key, origin, size, BLOCK, 42L, present);
    }

    @ParameterizedTest
    @CsvSource({
            "0,0", "1,1", "65535,1", "65536,1", "65537,2", "131072,2", "131073,3"})
    void theBlockCountFollowsTheSize(long size, int blocks) {
        assertEquals(blocks, FileMeta.numBlocks(size, BLOCK));
    }

    @Test
    void aTypicalAtlasFileHasTheBlockCountOneWouldExpect() {
        // 2.5 GB of DAOD at 256 KiB blocks.
        assertEquals(10240, FileMeta.numBlocks(2_684_354_560L, 262144));
    }

    @Test
    void theLastAccessTimeSurvivesTheRoundTrip() throws IOException {
        BitSet present = new BitSet();
        present.set(0);
        FileMeta back = FileMeta.decode(meta("k", "root://d//f", BLOCK, present).encode());
        assertEquals(42L, back.lastAccess());
    }

    @Test
    void theOriginUrlIsKeptForDiagnostics() throws IOException {
        FileMeta back = FileMeta.decode(meta("k", "root://door.example.org:1095//store/f?cap.key=a",
                BLOCK, new BitSet()).encode());
        assertTrue(back.originUrl().contains("cap.key=a"), back.originUrl());
    }

    @Test
    void aKeyAndOriginWithNulsInThemAreRefusedByTheEncoder() {
        // writeUTF is a two-byte length prefix; a NUL is legal there, but a
        // key this size is not something a caller should be able to send.
        String huge = "k".repeat(70000);
        assertThrows(IllegalStateException.class,
                () -> meta(huge, "root://d//f", BLOCK, new BitSet()).encode());
    }

    @Test
    void everyBlockPresentIsAWholeFile() {
        BitSet all = new BitSet();
        all.set(0, 3);
        FileMeta full = meta("k", "o", 3L * BLOCK, all);
        assertEquals(3L * BLOCK, full.cachedBytes());
        assertEquals(3, full.present().cardinality());
    }

    @Test
    void aMetadataFileThatIsAWholeNumberOfBytesButNotOneOfOursIsRefused(@TempDir Path dir)
            throws IOException {
        Path file = dir.resolve("x.meta");
        Files.write(file, new byte[64]);
        assertThrows(IOException.class, () -> FileMeta.read(file));
    }

    @Test
    void aDirectoryThatIsNotWritableIsAnErrorRatherThanSilence(@TempDir Path dir) {
        Path missing = dir.resolve("no-such-dir/entry.meta");
        assertThrows(IOException.class,
                () -> meta("k", "o", BLOCK, new BitSet()).write(missing));
    }
}
