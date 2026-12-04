package org.atlasml.ixcache.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Reads as the front end issues them: one range at a time, several at once,
 * and several that share the blocks they need. What is being pinned is how
 * many origin requests a client's request costs — the number a cache lives or
 * dies by on a wide-area link.
 */
class RangesAndReadsTest {

    static final int BS = 64 * 1024;

    @TempDir
    Path root;

    Cache cache;

    @AfterEach
    void tearDown() throws IOException {
        if (cache != null) {
            cache.close();
        }
    }

    private CacheHandle open(long size) throws IOException {
        cache = Cache.open(CacheConfig.defaults(root, 64L << 20));
        return cache.acquire(new CacheKey("rucio:user.ivukotic:f"), "root://door//f", size);
    }

    private static void drain(ReadResult result) {
        result.data().forEach(ByteBuf::release);
    }

    @ParameterizedTest
    @CsvSource({
            "0,1,65536", "0,65536,65536", "0,65537,131072", "100,1,65536",
            "65535,2,131072", "65536,1,65536"})
    void aReadCostsTheWholeBlocksItTouches(long offset, int length, long fetched) throws IOException {
        try (CacheHandle handle = open(4 * BS)) {
            FakeOrigin origin = new FakeOrigin(4 * BS);
            ReadResult result = handle.read(offset, length, origin).join();
            assertEquals(fetched, result.bytesFetched(), offset + "+" + length);
            drain(result);
        }
    }

    @Test
    void aVectorOfRangesInOneBlockCostsOneFetch() throws IOException {
        try (CacheHandle handle = open(4 * BS)) {
            FakeOrigin origin = new FakeOrigin(4 * BS);
            List<Range> ranges = List.of(new Range(0, 10), new Range(1000, 10),
                    new Range(65000, 10));

            List<ByteBuf> buffers = handle.readv(ranges, origin).join().data();

            assertEquals(BS, origin.bytesRequested(), "three ranges, one block, one fetch");
            assertEquals(3, buffers.size(), "and one buffer per range, in order");
            buffers.forEach(ByteBuf::release);
        }
    }

    @Test
    void aVectorAcrossBlocksFetchesEachBlockOnce() throws IOException {
        try (CacheHandle handle = open(4 * BS)) {
            FakeOrigin origin = new FakeOrigin(4 * BS);
            List<Range> ranges = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                ranges.add(new Range(i * (long) BS, 64));
            }

            List<ByteBuf> buffers = handle.readv(ranges, origin).join().data();
            buffers.forEach(ByteBuf::release);

            assertEquals(4 * BS, origin.bytesRequested(), "four blocks, four blocks' worth of bytes");
            assertEquals(1, origin.requests.size(),
                    "and one origin request for all four, because the client asked once");
        }
    }

    @Test
    void theSecondReadOfTheSameRangeCostsNothing() throws IOException {
        try (CacheHandle handle = open(4 * BS)) {
            FakeOrigin origin = new FakeOrigin(4 * BS);
            drain(handle.read(100, 1000, origin).join());
            long afterFirst = origin.bytesRequested();

            ReadResult second = handle.read(200, 1000, origin).join();
            // Whether the block is already on disk or still being written
            // behind the first read, the second one must not ask again.
            assertEquals(0, second.bytesFetched());
            drain(second);
            assertEquals(afterFirst, origin.bytesRequested(), "and the origin was not asked again");
        }
    }

    @Test
    void aReadOfTheWholeFileIsTheWholeFile() throws IOException {
        try (CacheHandle handle = open(2 * BS + 100)) {
            FakeOrigin origin = new FakeOrigin(2 * BS + 100);
            ReadResult result = handle.read(0, 2 * BS + 100, origin).join();

            assertEquals(2 * BS + 100, result.data().get(0).readableBytes());
            assertEquals(2 * BS + 100, result.bytesFetched(), "three blocks, the last one short");
            drain(result);
        }
    }

    @Test
    void everyBufferHoldsExactlyItsOwnRange() throws IOException {
        try (CacheHandle handle = open(4 * BS)) {
            FakeOrigin origin = new FakeOrigin(4 * BS);
            List<Range> ranges = List.of(new Range(0, 5), new Range(BS + 7, 11));

            List<ByteBuf> buffers = handle.readv(ranges, origin).join().data();

            for (int i = 0; i < ranges.size(); i++) {
                Range range = ranges.get(i);
                ByteBuf buffer = buffers.get(i);
                assertEquals(range.length(), buffer.readableBytes(), "range " + i);
                assertEquals(FakeOrigin.expected(range.offset(), range.length()),
                        buffer.nioBuffer(), "and the bytes belong at that offset");
            }
            buffers.forEach(ByteBuf::release);
        }
    }

    @Test
    void readingPastTheEndReturnsOnlyWhatTheFileHas() throws IOException {
        try (CacheHandle handle = open(BS + 10)) {
            FakeOrigin origin = new FakeOrigin(BS + 10);
            ReadResult result = handle.read(BS, 1000, origin).join();
            assertEquals(10, result.data().get(0).readableBytes());
            drain(result);
        }
    }

    @Test
    void aVectorWhoseRangesAreAllInTheSameBlockIsOneRequest() throws IOException {
        try (CacheHandle handle = open(4 * BS)) {
            FakeOrigin origin = new FakeOrigin(4 * BS);
            List<Range> ranges = List.of(new Range(0, 1), new Range(1, 1), new Range(2, 1),
                    new Range(3, 1), new Range(4, 1));
            handle.readv(ranges, origin).join().data().forEach(ByteBuf::release);
            assertTrue(origin.requests.size() <= 1, "one block means one request: " + origin.requests);
        }
    }
}
