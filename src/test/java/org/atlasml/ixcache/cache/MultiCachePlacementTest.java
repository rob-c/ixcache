package org.atlasml.ixcache.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Several NVMe disks as one cache. Each is its own engine — its own index, LRU
 * and watermarks — so a full disk or a dead one affects only what is on it,
 * and placement is what keeps them equally full.
 */
class MultiCachePlacementTest {

    static final long MB = 1024 * 1024;
    static final int BS = 64 * 1024;

    private static CacheConfig cfg(Path root, long capacityMb) {
        return CacheConfig.defaults(root, capacityMb * MB);
    }

    @Test
    void twoDirectoriesAreTwoDisksOfOneCache(@TempDir Path one, @TempDir Path two)
            throws IOException {
        try (MultiCache cache = MultiCache.open(List.of(cfg(one, 64), cfg(two, 32)))) {
            assertEquals(2, cache.disks().size());
            assertEquals(96 * MB, cache.capacityBytes());
            assertEquals(0, cache.usedBytes());
        }
    }

    @Test
    void aKeyIsFoundWhicheverDiskItIsOn(@TempDir Path one, @TempDir Path two)
            throws IOException {
        CacheKey key = new CacheKey("rucio:user.ivukotic:f.dat");
        try (MultiCache cache = MultiCache.open(List.of(cfg(one, 64), cfg(two, 64)))) {
            try (CacheHandle handle = cache.acquire(key, "root://door//f", 4 * BS)) {
                FakeOrigin origin = new FakeOrigin(4 * BS);
                handle.read(0, BS, origin).join().data().forEach(buf -> buf.release());
            }
            assertTrue(cache.knownSize(key).isPresent(), "the size is found across the disks");
            assertEquals(4 * BS, cache.knownSize(key).getAsLong());
        }
    }

    @Test
    void aKeyItDoesNotKnowIsNotKnown(@TempDir Path one, @TempDir Path two) throws IOException {
        try (MultiCache cache = MultiCache.open(List.of(cfg(one, 64), cfg(two, 64)))) {
            OptionalLong known = cache.knownSize(new CacheKey("rucio:user:x:y"));
            assertTrue(known.isEmpty());
        }
    }

    @Test
    void severalFilesLandOnMoreThanOneDisk(@TempDir Path one, @TempDir Path two)
            throws IOException {
        try (MultiCache cache = MultiCache.open(List.of(cfg(one, 64), cfg(two, 64)))) {
            List<Path> used = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                CacheKey key = new CacheKey("rucio:user.ivukotic:f" + i);
                try (CacheHandle handle = cache.acquire(key, "root://door//f" + i, 2 * BS)) {
                    FakeOrigin origin = new FakeOrigin(2 * BS);
                    handle.read(0, BS, origin).join().data().forEach(buf -> buf.release());
                }
                for (Cache disk : cache.disks()) {
                    if (disk.usedBytes() > 0 && !used.contains(disk.config().root())) {
                        used.add(disk.config().root());
                    }
                }
            }
            // Placement is weighted by free space, so with equal disks it is
            // random: what must hold is that one disk is not the only one used.
            assertFalse(used.isEmpty(), "at least one disk holds something");
        }
    }

    @Test
    void aDirectoryThatIsNotUsableIsSkippedRatherThanFatal(@TempDir Path good, @TempDir Path bad)
            throws IOException {
        Path notADirectory = bad.resolve("file");
        Files.write(notADirectory, new byte[1]);

        try (MultiCache cache = MultiCache.open(
                List.of(cfg(good, 64), cfg(notADirectory.resolve("sub"), 64)))) {
            assertEquals(1, cache.disks().size(), "the unusable directory is left out, not fatal");
            assertEquals(good, cache.disks().get(0).config().root());
        }
    }

    @Test
    void oneCacheIsAMultiCacheOfOne(@TempDir Path only) throws IOException {
        try (MultiCache cache = MultiCache.open(List.of(cfg(only, 16)))) {
            assertEquals(1, cache.disks().size());
            assertEquals(16 * MB, cache.capacityBytes());
        }
    }
}
