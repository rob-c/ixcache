package org.atlasml.ixcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.atlasml.ixcache.cache.CacheConfig;
import org.atlasml.ixcache.cache.MultiCache;
import org.atlasml.ixcache.cache.Range;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The cache in front of the origin, as the front end sees it: a file the cache
 * knows opens without asking anybody, a file it does not know is learned from
 * the origin first, and a path that does not embed an origin never reaches
 * either.
 */
class CachingBackendExtraTest {

    @TempDir
    Path root;

    ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    MultiCache cache;
    CountingBackend origin = new CountingBackend();

    @AfterEach
    void tearDown() throws IOException {
        if (cache != null) {
            cache.close();
        }
        io.shutdownNow();
    }

    private CachingBackend backend(long size) throws IOException {
        cache = MultiCache.open(List.of(CacheConfig.defaults(root, 64L << 20)));
        origin.size = size;
        return new CachingBackend(cache, origin, io);
    }

    private static String originPath(String host, String path) {
        return "/root://" + host + "//" + path.replaceFirst("^/+", "");
    }

    @Test
    void aPathWithNoOriginInItIsRefusedBeforeAnythingIsFetched() throws IOException {
        CachingBackend caching = backend(4096);

        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> caching.open("/store/f", "").get(10, TimeUnit.SECONDS));
        assertEquals(IllegalArgumentException.class, failure.getCause().getClass());
        assertEquals(0, origin.opens, "a path the client got wrong is not the origin's problem");
    }

    @Test
    void anUnknownFileIsLearnedFromTheOriginOnce() throws IOException, Exception {
        CachingBackend caching = backend(4096);
        String path = originPath("door", "store/f");

        try (OpenFile first = caching.open(path, "").get(10, TimeUnit.SECONDS)) {
            assertEquals(4096, first.info().size());
        }
        assertEquals(1, origin.opens);

        try (OpenFile second = caching.open(path, "").get(10, TimeUnit.SECONDS)) {
            assertEquals(4096, second.info().size(), "and the second open knows the size already");
        }
        assertEquals(1, origin.opens, "a file the cache has seen is not opened at the origin again");
    }

    /** A Rucio path for {@code scope:name}, laid out the way Rucio writes it. */
    private static String rucioPath(String scope, String name) {
        try {
            String hex = java.util.HexFormat.of().formatHex(java.security.MessageDigest
                    .getInstance("MD5").digest((scope + ":" + name).getBytes()));
            return "atlaslocalgroupdisk/rucio/" + scope.replace('.', '/') + "/"
                    + hex.substring(0, 2) + "/" + hex.substring(2, 4) + "/" + name;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aRucioPathIsOneEntryWhateverDoorItCameThrough() throws Exception {
        CachingBackend caching = backend(4096);
        String path = rucioPath("user.ivukotic", "f.dat");

        try (OpenFile first = caching.open(originPath("door1", path), "")
                .get(10, TimeUnit.SECONDS)) {
            first.readv(List.of(new Range(0, 128))).get(10, TimeUnit.SECONDS);
        }
        int opensAfterFirst = origin.opens;

        try (OpenFile second = caching.open(originPath("door2", path), "")
                .get(10, TimeUnit.SECONDS)) {
            second.readv(List.of(new Range(0, 128))).get(10, TimeUnit.SECONDS);
        }
        assertEquals(opensAfterFirst, origin.opens,
                "a Rucio file is the same file at every site, so no second open");
    }

    @Test
    void aPathThatIsNotRucioIsItsOwnOriginS() throws Exception {
        CachingBackend caching = backend(4096);

        try (OpenFile first = caching.open(originPath("door1", "store/f"), "")
                .get(10, TimeUnit.SECONDS)) {
            first.readv(List.of(new Range(0, 128))).get(10, TimeUnit.SECONDS);
        }
        int opensAfterFirst = origin.opens;

        // A plain path is only known to mean the same file on the same origin,
        // so another door is another entry -- and rightly asks its own origin.
        try (OpenFile second = caching.open(originPath("door2", "store/f"), "")
                .get(10, TimeUnit.SECONDS)) {
            second.readv(List.of(new Range(0, 128))).get(10, TimeUnit.SECONDS);
        }
        assertTrue(origin.opens > opensAfterFirst,
                "two doors to a plain path are two entries, because nothing says they are one file");
    }

    @Test
    void aFileWhoseSizeChangedIsCaughtAtTheFirstMiss() throws Exception {
        CachingBackend caching = backend(4096);
        String path = originPath("door", "store/f");

        try (OpenFile opened = caching.open(path, "").get(10, TimeUnit.SECONDS)) {
            assertEquals(4096, opened.info().size());
        }
        origin.size = 8192;

        // The open itself is answered from the cache -- that is the point of
        // remembering a size -- so the disagreement is found when a block has
        // to come from the origin, and reported rather than mixed.
        OpenFile reopened = caching.open(path, "").get(10, TimeUnit.SECONDS);
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> reopened.readv(List.of(new Range(0, 128))).get(10, TimeUnit.SECONDS));
        assertTrue(failure.getCause() instanceof IOException, failure.getCause().toString());
        reopened.close();
    }

    @Test
    void statAnswersFromTheCacheWhenTheSizeIsKnown() throws IOException, Exception {
        CachingBackend caching = backend(4096);
        String path = originPath("door", "store/f");

        try (OpenFile first = caching.open(path, "").get(10, TimeUnit.SECONDS)) {
            assertEquals(4096, first.info().size());
        }
        int statsAfterOpen = origin.stats;

        FileInfo info = caching.stat(path, "").get(10, TimeUnit.SECONDS);

        assertEquals(4096, info.size());
        assertEquals(statsAfterOpen, origin.stats, "the origin was not asked twice");
    }

    @Test
    void statAsksTheOriginForAFileTheCacheDoesNotKnow() throws IOException, Exception {
        CachingBackend caching = backend(2048);

        FileInfo info = caching.stat(originPath("door", "store/other"), "").get(10, TimeUnit.SECONDS);

        assertEquals(2048, info.size());
        assertEquals(1, origin.stats);
    }

    /** A backend that counts what the cache asked it for. */
    static final class CountingBackend implements Backend {

        long size = 4096;
        int opens;
        int stats;

        @Override
        public CompletableFuture<OpenFile> open(String path, String opaque) {
            opens++;
            long at = size;
            return CompletableFuture.completedFuture(new OpenFile() {
                @Override
                public FileInfo info() {
                    return new FileInfo(at, 7);
                }

                @Override
                public CompletableFuture<List<ByteBuffer>> readv(List<Range> ranges) {
                    List<ByteBuffer> out = new java.util.ArrayList<>();
                    for (Range range : ranges) {
                        ByteBuffer buffer = ByteBuffer.allocate(range.length());
                        for (int i = 0; i < range.length(); i++) {
                            buffer.put(i, (byte) (i * 3));
                        }
                        out.add(buffer);
                    }
                    return CompletableFuture.completedFuture(out);
                }

                @Override
                public void close() {
                }
            });
        }

        @Override
        public CompletableFuture<FileInfo> stat(String path, String opaque) {
            stats++;
            return CompletableFuture.completedFuture(new FileInfo(size, 7));
        }
    }
}
