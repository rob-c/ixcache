package org.atlasml.ixcache.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The cache as a thing with a life: entries acquired and released, blocks
 * that survive a restart, eviction when it fills, and what happens when the
 * origin fails under a read. {@code CacheTest} covers the bytes; this covers
 * the state.
 */
class CacheLifecycleTest {

    static final int BS = 64 * 1024;
    static final long MB = 1024 * 1024;

    @TempDir
    Path root;

    Cache cache;

    @AfterEach
    void tearDown() throws IOException {
        if (cache != null) {
            cache.close();
        }
    }

    private Cache open(CacheConfig cfg) throws IOException {
        cache = Cache.open(cfg);
        return cache;
    }

    private Cache open(long capacityMb) throws IOException {
        return open(CacheConfig.defaults(root, capacityMb * MB));
    }

    private static void drain(ReadResult result) {
        result.data().forEach(ByteBuf::release);
    }

    @Test
    void aKeyIsUnknownUntilItIsAcquired() throws IOException {
        Cache fresh = open(64);
        assertTrue(fresh.knownSize(new CacheKey("rucio:a:b")).isEmpty());
        assertTrue(fresh.knownSize(new CacheKey("path:x:1/f")).isEmpty());
    }

    @Test
    void acquiringRecordsTheSizeForTheNextCaller() throws IOException {
        Cache fresh = open(64);
        CacheKey key = new CacheKey("rucio:user.ivukotic:f.dat");
        try (CacheHandle handle = fresh.acquire(key, "root://door//f", 4096)) {
            assertEquals(4096, handle.size());
        }

        OptionalLong known = fresh.knownSize(key);
        assertTrue(known.isPresent(), "the size is what lets a later open skip the origin");
        assertEquals(4096, known.getAsLong());
    }

    @Test
    void theKeyIsWhatIdentifiesAnEntryNotTheOrigin() throws IOException {
        Cache fresh = open(64);
        CacheKey key = new CacheKey("rucio:user.ivukotic:f.dat");

        try (CacheHandle first = fresh.acquire(key, "root://door1//f", 4096)) {
            drain(first.read(0, 1024, new FakeOrigin(4096)).join());
        }
        // The same key from another door: the blocks are already here.
        FakeOrigin second = new FakeOrigin(4096);
        try (CacheHandle again = fresh.acquire(key, "root://door2//f", 4096)) {
            ReadResult result = again.read(0, 1024, second).join();
            drain(result);
            assertEquals(0, result.bytesFetched(), "the second door should not have been asked");
            assertTrue(second.requests.isEmpty());
        }
    }

    @Test
    void aFileWhoseSizeChangedIsRefusedRatherThanMixed() throws IOException {
        Cache fresh = open(64);
        CacheKey key = new CacheKey("rucio:user.ivukotic:f.dat");
        try (CacheHandle handle = fresh.acquire(key, "root://door//f", 4096)) {
            drain(handle.read(0, 1024, new FakeOrigin(4096)).join());
        }

        assertThrows(IOException.class, () -> fresh.acquire(key, "root://door//f", 8192),
                "cached blocks of one size must not be served for a file of another");
    }

    @Test
    void twoHandlesToTheSameKeyShareOneFetch() throws IOException {
        Cache fresh = open(64);
        CacheKey key = new CacheKey("rucio:user.ivukotic:f.dat");
        FakeOrigin origin = new FakeOrigin(4 * BS);

        try (CacheHandle one = fresh.acquire(key, "root://door//f", 4 * BS);
             CacheHandle two = fresh.acquire(key, "root://door//f", 4 * BS)) {
            drain(one.read(0, BS, origin).join());
            // Whether the block is on disk yet or still being written, the
            // second reader must not cause a second fetch: it either hits or
            // joins the write that is already happening.
            drain(two.read(0, BS, origin).join());
        }
        assertEquals(BS, origin.bytesRequested(), "one block fetched, once, for two handles");
    }

    @Test
    void whatWasCachedIsStillThereAfterARestart() throws IOException {
        CacheKey key = new CacheKey("rucio:user.ivukotic:f.dat");
        Cache first = open(64);
        try (CacheHandle handle = first.acquire(key, "root://door//f", 4 * BS)) {
            drain(handle.read(0, 2 * BS, new FakeOrigin(4 * BS)).join());
        }
        first.close();

        Cache reopened = open(64);
        assertEquals(2 * BS, reopened.usedBytes(), "the state came back from the directory");

        FakeOrigin origin = new FakeOrigin(4 * BS);
        try (CacheHandle handle = reopened.acquire(key, "root://door//f", 4 * BS)) {
            ReadResult result = handle.read(0, 2 * BS, origin).join();
            assertEquals(2 * BS, result.bytesHit());
            assertEquals(0, result.bytesFetched());
            drain(result);
        }
    }

    @Test
    void aBlockPastTheEndOfTheFileIsClampedRatherThanFetched() throws IOException {
        Cache fresh = open(64);
        try (CacheHandle handle = fresh.acquire(new CacheKey("k"), "root://door//f", BS + 100)) {
            FakeOrigin origin = new FakeOrigin(BS + 100);
            ReadResult result = handle.read(BS, 1000, origin).join();

            assertEquals(100, result.data().get(0).readableBytes(),
                    "the file ends inside the block; the reply ends there too");
            drain(result);
        }
    }

    @Test
    void aFailedFetchIsReportedAndLeavesNothingCached() throws IOException {
        Cache fresh = open(64);
        CacheKey key = new CacheKey("k");
        try (CacheHandle handle = fresh.acquire(key, "root://door//f", 4 * BS)) {
            FakeOrigin origin = new FakeOrigin(4 * BS);
            origin.failNext = true;

            assertThrows(CompletionException.class,
                    () -> handle.read(0, BS, origin).join());
        }
        assertEquals(0, fresh.usedBytes(), "a fetch that failed cached nothing");
    }

    @Test
    void oneFetchServesEveryReaderThatWantedIt() throws IOException {
        Cache fresh = open(64);
        try (CacheHandle handle = fresh.acquire(new CacheKey("k"), "root://door//f", 4 * BS)) {
            FakeOrigin origin = new FakeOrigin(4 * BS);
            List<ReadResult> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(handle.read(0, BS, origin).join());
            }
            long fetched = results.stream().mapToLong(ReadResult::bytesFetched).sum();
            assertEquals(BS, fetched, "one block, however many readers wanted it");
            results.forEach(CacheLifecycleTest::drain);
        }
    }

    @Test
    void usedBytesIsTheDurableSizeOnceTheCacheIsReopened() throws IOException {
        CacheKey key = new CacheKey("k");
        FakeOrigin origin = new FakeOrigin(3 * BS + 7);

        Cache first = open(64);
        try (CacheHandle handle = first.acquire(key, "root://door//f", 3 * BS + 7)) {
            drain(handle.read(0, 1, origin).join());
        }
        first.close();

        // usedBytes() on a live cache trails the blocks being written -- the
        // published() callback is what moves it, and a write can still be in
        // flight when a handle closes. What the directory says is exact.
        Cache reopened = open(64);
        assertEquals(BS, reopened.usedBytes(), "one block, because one block was needed");
        reopened.close();

        Cache third = open(64);
        try (CacheHandle handle = third.acquire(key, "root://door//f", 3 * BS + 7)) {
            drain(handle.read(0, 3 * BS + 7, origin).join());
        }
        third.close();

        Cache fourth = open(64);
        assertEquals(3 * BS + 7, fourth.usedBytes(), "and a whole file is its size, not its blocks");
    }

    @Test
    void theCacheSaysWhichDirectoryItIsAndHowBig() throws IOException {
        Cache fresh = open(32);
        assertEquals(root, fresh.config().root());
        assertEquals(32 * MB, fresh.config().capacityBytes());
        assertEquals(BS, fresh.config().blockSize());
    }

    @Test
    void aClosedCacheRefusesNewWorkRatherThanFailingObscurely() throws IOException {
        Cache fresh = open(64);
        fresh.close();
        cache = null;

        assertThrows(IOException.class,
                () -> fresh.acquire(new CacheKey("k"), "root://door//f", 4096),
                "a closed cache is an I/O failure to a caller, not an unchecked surprise");
    }

    @Test
    void aReadOfNothingIsNothing() throws IOException {
        Cache fresh = open(64);
        try (CacheHandle handle = fresh.acquire(new CacheKey("k"), "root://door//f", BS)) {
            ReadResult empty = handle.read(0, 0, new FakeOrigin(BS)).join();
            assertTrue(empty.data().stream().allMatch(buffer -> buffer.readableBytes() == 0),
                    "one buffer per range, each holding the nothing that was asked for");
            drain(empty);
        }
    }
}
