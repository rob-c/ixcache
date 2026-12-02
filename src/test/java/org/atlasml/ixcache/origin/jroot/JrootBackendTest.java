package org.atlasml.ixcache.origin.jroot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.github.robc.jroot.Config;
import org.atlasml.ixcache.cache.Range;
import org.atlasml.ixcache.server.FileInfo;
import org.atlasml.ixcache.server.LocalBackend;
import org.atlasml.ixcache.server.OpenFile;
import org.atlasml.ixcache.server.ServerConfig;
import org.atlasml.ixcache.server.XrootdServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The JRoot origin client against a real XRootD server over TCP — ixcache's own
 * front end serving a local directory, which is the same thing
 * {@code OriginBackendTest} points the native client at.
 *
 * <p>What is being tested is the adapter, because everything above the seam is
 * the same code with either client under it: the ranges the cache asks for
 * come back one buffer each, an origin's refusal keeps its error code, and a
 * server that is not there fails the future rather than blocking forever.
 */
class JrootBackendTest {

    @TempDir
    static Path dir;

    static byte[] content;
    static ExecutorService io;
    static XrootdServer origin;
    static JrootBackend backend;
    static String url;

    @BeforeAll
    static void start() throws Exception {
        content = new byte[512 * 1024 + 77];
        new Random(11).nextBytes(content);
        Files.createDirectories(dir.resolve("export/data"));
        Files.write(dir.resolve("export/data/f.bin"), content);
        Files.createDirectories(dir.resolve("ca"));

        io = Executors.newVirtualThreadPerTaskExecutor();
        origin = XrootdServer.start(
                new ServerConfig(0, ServerConfig.Auth.NONE, null, null, dir.resolve("ca"),
                        Optional.empty()),
                new LocalBackend(dir.resolve("export"), io));
        backend = new JrootBackend(config());
        url = "/root://127.0.0.1:" + origin.localAddress().getPort() + "//data/f.bin";
    }

    @AfterAll
    static void stop() {
        backend.close();
        origin.close();
        io.close();
    }

    private static JrootOriginConfig config() {
        Config config = Config.defaults()
                .withAppName("ixcache-test")
                .withConnectTimeout(Duration.ofSeconds(5))
                .withRequestTimeout(Duration.ofSeconds(20))
                .withMaxConnectionsPerServer(2)
                .withStreamsPerConnection(8);
        return new JrootOriginConfig(config, 2, Duration.ofMinutes(1));
    }

    private static byte[] bytes(ByteBuffer buffer) {
        return java.util.Arrays.copyOf(buffer.array(), buffer.remaining() + buffer.position());
    }

    @Test
    void readsARangeAndReportsTheFileInfo() throws Exception {
        try (OpenFile file = backend.open(url, "").get(30, TimeUnit.SECONDS)) {
            FileInfo info = file.info();
            assertEquals(content.length, info.size());

            List<ByteBuffer> buffers = file.readv(List.of(new Range(0, 1024)))
                    .get(30, TimeUnit.SECONDS);
            assertEquals(1, buffers.size());
            assertArrayEquals(java.util.Arrays.copyOfRange(content, 0, 1024), bytes(buffers.get(0)));
        }
    }

    @Test
    void oneVectorReadAnswersEveryRange() throws Exception {
        try (OpenFile file = backend.open(url, "").get(30, TimeUnit.SECONDS)) {
            List<Range> ranges = List.of(
                    new Range(0, 100),
                    new Range(100_000, 4096),
                    new Range(content.length - 77, 77));

            List<ByteBuffer> buffers = file.readv(ranges).get(30, TimeUnit.SECONDS);

            assertEquals(3, buffers.size(), "one buffer per range, in order");
            for (int i = 0; i < ranges.size(); i++) {
                Range range = ranges.get(i);
                assertArrayEquals(
                        java.util.Arrays.copyOfRange(content, (int) range.offset(),
                                (int) range.end()),
                        bytes(buffers.get(i)), "range " + i);
            }
            assertEquals(100 + 4096 + 77, file.bytesFromOrigin());
        }
    }

    @Test
    void severalReadsShareTheOneSession() throws Exception {
        try (OpenFile file = backend.open(url, "").get(30, TimeUnit.SECONDS)) {
            for (int i = 0; i < 32; i++) {
                List<Range> one = List.of(new Range(i * 8192L, 8192));
                file.readv(one).get(30, TimeUnit.SECONDS);
            }
            assertEquals(32L * 8192, file.bytesFromOrigin());
        }
        assertTrue(backend.connections().size() <= 2,
                "and the pool did not open one connection per read: " + backend.connections());
    }

    @Test
    void statAgreesWithWhatTheServerHas() throws Exception {
        FileInfo info = backend.stat(url, "").get(30, TimeUnit.SECONDS);
        assertEquals(content.length, info.size());
        assertTrue(info.modTime() > 0, "the modification time comes back with it");
    }

    @Test
    void aMissingFileArrivesAsNoSuchFile() {
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> backend.stat(url.replace("f.bin", "nothing.bin"), "")
                        .get(30, TimeUnit.SECONDS));
        assertInstanceOf(NoSuchFileException.class, failure.getCause(),
                "the front end maps this to kXR_NotFound; it cannot become a generic error");
    }

    @Test
    void anOriginThatIsNotThereFailsTheFuture() throws Exception {
        int deadPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            deadPort = socket.getLocalPort();
        }
        try (JrootBackend unreachable = new JrootBackend(config())) {
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> unreachable.stat("/root://127.0.0.1:" + deadPort + "//data/f.bin", "")
                            .get(30, TimeUnit.SECONDS));
            assertInstanceOf(java.io.IOException.class, failure.getCause(),
                    "a refused connection is an I/O failure, which the front end reports as kXR_IOError");
        }
    }
}
