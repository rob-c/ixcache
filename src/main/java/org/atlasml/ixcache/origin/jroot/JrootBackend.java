package org.atlasml.ixcache.origin.jroot;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicLong;

import io.github.robc.jroot.XrdException;
import io.github.robc.jroot.client.ReplicaFile;
import io.github.robc.jroot.client.XrdClient;
import io.github.robc.jroot.client.XrdUrl;
import org.atlasml.ixcache.cache.Range;
import org.atlasml.ixcache.origin.OriginBackend;
import org.atlasml.ixcache.path.RequestPath;
import org.atlasml.ixcache.server.Backend;
import org.atlasml.ixcache.server.FileInfo;
import org.atlasml.ixcache.server.OpenFile;
import org.dcache.xrootd.core.XrootdException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The origin client, on JRoot.
 *
 * <p>Same seam as {@link OriginBackend} — {@link Backend} in,
 * {@link OpenFile} out — so nothing above it changes. What is underneath is
 * JRoot's client: redirects, GSI, TLS, tokens, session recovery and the
 * connection pool all come from there, and the ~1,500 lines of protocol code
 * that used to be here do not.
 *
 * <p>Reads are where the two shapes have to be reconciled. ixcache asks for a
 * list of ranges and gets one buffer per range back, having already decided
 * which blocks it needs; JRoot offers the same thing positionally
 * ({@code readVInto}) and fills buffers the caller owns. So the translation
 * is a buffer allocation per range and nothing else: the bytes go from the
 * socket into those buffers with no array in between.
 *
 * <p>Blocking is deliberate. ixcache's front end is Netty and its cache engine
 * is future-based, so this adapter runs each origin call on a virtual thread
 * and completes the future when it returns — the same shape the native client
 * presents, with threads instead of a reader loop. On Java 25 a blocked
 * virtual thread costs a few hundred bytes, and the number of them is bounded
 * by the cache's own fetch budget, not by the number of clients.
 */
public final class JrootBackend implements Backend, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(JrootBackend.class);

    private final JrootOriginConfig cfg;
    private final XrdClient client;
    private final java.util.concurrent.ExecutorService io =
            java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();

    public JrootBackend(JrootOriginConfig cfg) {
        this.cfg = cfg;
        this.client = cfg.client();
        log.info("origin client: jroot, {} connection(s) per server, idle {}",
                cfg.pool(), cfg.idle());
        if (cfg.config().proxyPath() == null) {
            log.warn("X509_USER_PROXY is not set: only origins that need no authentication will work");
        }
    }

    @Override
    public CompletableFuture<OpenFile> open(String path, String opaque) {
        return supply(() -> {
            RequestPath rp = RequestPath.parse(path);
            ReplicaFile file = client.openReplicas(replicasOf(rp));
            return (OpenFile) new JrootOpenFile(file, rp, new FileInfo(file.size(),
                    statModTime(file)));
        });
    }

    @Override
    public CompletableFuture<FileInfo> stat(String path, String opaque) {
        return supply(() -> {
            RequestPath rp = RequestPath.parse(path);
            var stat = client.stat(target(rp));
            return new FileInfo(stat.size(), stat.mtime());
        });
    }

    /**
     * Where to open: the origin the client named, and — a capability the
     * native client did not have — every other place the managers say the file
     * lives, so a replica that will not answer is replaced by one that will.
     *
     * <p>{@code IXCACHE_ORIGIN_REPLICAS=off} keeps the native behaviour of
     * asking exactly one place, which is what a like-for-like measurement
     * needs.
     */
    private List<String> replicasOf(RequestPath rp) {
        String named = target(rp);
        if (!"on".equalsIgnoreCase(System.getenv().getOrDefault("IXCACHE_ORIGIN_REPLICAS", "off"))) {
            return List.of(named);
        }
        try {
            List<String> places = new ArrayList<>(client.deepLocate(named).stream()
                    .filter(location -> location.isServer())
                    .map(location -> XrdUrl.parse(named).at(location.address()).toString())
                    .toList());
            if (places.isEmpty()) {
                places.add(named);
            }
            return places;
        } catch (XrdException e) {
            log.debug("no replica list for {}: {}", named, e.getMessage());
            return List.of(named);
        }
    }

    private static String target(RequestPath rp) {
        return rp.scheme() + "://" + rp.host() + ":" + rp.port() + "//" + rp.path()
                + (rp.opaque().isEmpty() ? "" : "?" + rp.opaque());
    }

    private static long statModTime(ReplicaFile file) {
        try {
            return file.stat().mtime();
        } catch (XrdException e) {
            return 0;
        }
    }

    /** Run a blocking origin call on a virtual thread and hand back its future. */
    private <T> CompletableFuture<T> supply(java.util.concurrent.Callable<T> work) {
        CompletableFuture<T> result = new CompletableFuture<>();
        io.execute(() -> {
            try {
                result.complete(work.call());
            } catch (XrdException e) {
                result.completeExceptionally(map(e, e.getMessage()));
            } catch (IOException e) {
                result.completeExceptionally(e);
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
            } catch (Exception e) {
                result.completeExceptionally(
                        new CompletionException("origin call failed: " + e.getMessage(), e));
            }
        });
        return result;
    }

    /**
     * JRoot's failures as the ones the front end already maps.
     *
     * <p>Both libs speak the same error numbering — {@code kXR_NotFound} is
     * 3011 on either side — so an origin's refusal reaches the client with the
     * code the origin gave, rather than collapsed to {@code kXR_IOError}. What
     * the front end then does is what {@code ClientHandler.fail} has always
     * done: {@code NoSuchFileException} to {@code kXR_NotFound},
     * {@code XrootdException} to its own code, an {@code IOException} to
     * {@code kXR_IOError}.
     *
     * <p>The return type is {@code Throwable} because the three families are
     * unrelated: one is checked, one is a JDK runtime type, one is ixcache's.
     */
    static Throwable map(io.github.robc.jroot.XrdException failure, String message) {
        if (failure instanceof io.github.robc.jroot.XrdServerException server) {
            if (server.isNotFound()) {
                return new java.nio.file.NoSuchFileException(message);
            }
            return new XrootdException(server.code(), message);
        }
        if (failure instanceof io.github.robc.jroot.XrdConnectionException) {
            return new java.io.IOException(message, failure);
        }
        return new XrootdException(
                org.dcache.xrootd.protocol.XrootdProtocol.kXR_IOError, message);
    }

    @Override
    public void close() {
        io.shutdownNow();
        client.close();
    }

    /** The connection pool, for the health endpoint and for a log line. */
    public List<XrdClient.ConnectionInfo> connections() {
        return client.connections();
    }

    /** One open file at an origin: the adapter's half of {@link OpenFile}. */
    private static final class JrootOpenFile implements OpenFile {

        private final ReplicaFile file;
        private final RequestPath path;
        private final FileInfo info;
        private final AtomicLong bytesRead = new AtomicLong();

        JrootOpenFile(ReplicaFile file, RequestPath path, FileInfo info) {
            this.file = file;
            this.path = path;
            this.info = info;
        }

        @Override
        public FileInfo info() {
            return info;
        }

        @Override
        public CompletableFuture<List<ByteBuffer>> readv(List<Range> ranges) {
            CompletableFuture<List<ByteBuffer>> result = new CompletableFuture<>();
            try {
                List<ByteBuffer> buffers = new ArrayList<>(ranges.size());
                List<long[]> wire = new ArrayList<>(ranges.size());
                for (Range range : ranges) {
                    buffers.add(ByteBuffer.allocate(range.length()));
                    wire.add(new long[] {range.offset(), range.length()});
                }
                // One vector read for whatever the cache asked for; JRoot
                // splits it into protocol-sized batches itself.
                int placed = file.readVInto(wire, buffers);
                bytesRead.addAndGet(placed);
                for (ByteBuffer buffer : buffers) {
                    buffer.position(0);
                }
                result.complete(buffers);
            } catch (io.github.robc.jroot.XrdException e) {
                result.completeExceptionally(map(e, path.originUrl() + ": " + e.getMessage()));
            }
            return result;
        }

        @Override
        public long bytesFromOrigin() {
            return bytesRead.get();
        }

        @Override
        public void close() {
            file.close();
        }

        @Override
        public String toString() {
            return "jroot:" + path.originUrl();
        }
    }
}
