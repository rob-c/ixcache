package org.atlasml.ixcache.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The cache's own settings: how big a block, how full is too full, how many
 * disks. All of it comes from the environment, and all of it is validated
 * where it is read, because a cache that starts with a nonsensical geometry
 * fails much later and much less clearly than one that refuses to start.
 */
class CacheConfigMatrixTest {

    @ParameterizedTest
    @CsvSource({
            "1024,1024", "1k,1024", "1K,1024", "64k,65536", "1M,1048576", "500G,536870912000",
            "1T,1099511627776", " 8m ,8388608", "1024B,1024", "64kB,65536"})
    void aSizeIsReadableInTheWayPeopleWriteIt(String text, long bytes) {
        assertEquals(bytes, CacheConfig.parseBytes(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "k", "abc", "1.5G", "-1", "12 X"})
    void aSizeThatIsNotANumberIsRefused(String text) {
        assertThrows(IllegalArgumentException.class, () -> CacheConfig.parseBytes(text), text);
    }

    @Test
    void aCapacityOfNothingIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> CacheConfig.defaults(Path.of("/tmp"), 0));
        assertThrows(IllegalArgumentException.class,
                () -> CacheConfig.defaults(Path.of("/tmp"), -1));
    }

    @ParameterizedTest
    @CsvSource({"0.5,0.4", "0.95,0.9", "1.0,0.99"})
    void sensibleWatermarksAreAccepted(double high, double low) {
        CacheConfig config = new CacheConfig(Path.of("/tmp"), 1L << 20, high, low,
                CacheConfig.DEFAULT_BLOCK_SIZE, 8 << 20, java.time.Duration.ofSeconds(30),
                java.time.Duration.ofSeconds(60));
        assertEquals(high, config.highWatermark());
        assertEquals(low, config.lowWatermark());
    }

    @ParameterizedTest
    @CsvSource({"0.9,0.9", "0.5,0.6", "1.1,0.5", "0.9,0"})
    void watermarksThatWouldNeverEvictOrAlwaysEvictAreRefused(double high, double low) {
        assertThrows(IllegalArgumentException.class,
                () -> new CacheConfig(Path.of("/tmp"), 1L << 20, high, low,
                        CacheConfig.DEFAULT_BLOCK_SIZE, 8 << 20, java.time.Duration.ofSeconds(30),
                        java.time.Duration.ofSeconds(60)));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 4095, 5000, 100000})
    void aBlockSizeThatIsNotAPowerOfTwoAtLeastAPageIsRefused(int blockSize) {
        assertThrows(IllegalArgumentException.class,
                () -> new CacheConfig(Path.of("/tmp"), 1L << 20, 0.95, 0.9, blockSize, 8 << 20,
                        java.time.Duration.ofSeconds(30), java.time.Duration.ofSeconds(60)));
    }

    @ParameterizedTest
    @ValueSource(ints = {4096, 8192, 65536, 262144, 1 << 20})
    void aPowerOfTwoBlockSizeIsAccepted(int blockSize) {
        CacheConfig config = CacheConfig.defaults(Path.of("/tmp"), 1L << 30).withBlockSize(blockSize);
        assertEquals(blockSize, config.blockSize());
        assertTrue(config.maxRequestBytes() >= blockSize,
                "the largest request cannot be smaller than what it asks for");
    }

    @Test
    void oneDirectoryMakesOneCache(@TempDir Path dir) throws IOException {
        Map<String, String> env = Map.of("IXCACHE_CACHE_DIR", dir.toString(),
                "IXCACHE_CACHE_SIZE", "1G");

        List<CacheConfig> configs = CacheConfig.fromEnv(env);

        assertEquals(1, configs.size());
        assertEquals(dir, configs.get(0).root());
        assertEquals(1L << 30, configs.get(0).capacityBytes());
    }

    @Test
    void severalDirectoriesMakeOneCacheEach(@TempDir Path one, @TempDir Path two) throws IOException {
        Map<String, String> env = Map.of("IXCACHE_CACHE_DIR", one + "," + two,
                "IXCACHE_CACHE_SIZE", "1M");

        List<CacheConfig> configs = CacheConfig.fromEnv(env);

        assertEquals(2, configs.size());
        assertEquals(one, configs.get(0).root());
        assertEquals(two, configs.get(1).root());
    }

    @Test
    void severalDirectoriesOnOneFileSystemNeedAnExplicitSize(@TempDir Path dir) throws IOException {
        Path second = java.nio.file.Files.createDirectories(dir.resolve("second"));
        Map<String, String> env = new HashMap<>();
        env.put("IXCACHE_CACHE_DIR", dir + "," + second);

        assertThrows(IllegalArgumentException.class, () -> CacheConfig.fromEnv(env),
                "two caches sized to the same file system would evict each other's bytes");
    }

    @Test
    void theBlockSizeAndWatermarksComeFromTheEnvironment(@TempDir Path dir) throws IOException {
        Map<String, String> env = Map.of("IXCACHE_CACHE_DIR", dir.toString(),
                "IXCACHE_BLOCK_SIZE", "262144", "IXCACHE_HIGH_WM", "0.8", "IXCACHE_LOW_WM", "0.5");

        CacheConfig config = CacheConfig.fromEnv(env).get(0);

        assertEquals(262144, config.blockSize());
        assertEquals(0.8, config.highWatermark());
        assertEquals(0.5, config.lowWatermark());
    }

    @Test
    void aBadEnvironmentFailsAtStartupRatherThanAtTheFirstRead(@TempDir Path dir) {
        assertThrows(IllegalArgumentException.class, () -> CacheConfig.fromEnv(
                Map.of("IXCACHE_CACHE_DIR", dir.toString(), "IXCACHE_BLOCK_SIZE", "12345")));
        assertThrows(IllegalArgumentException.class, () -> CacheConfig.fromEnv(
                Map.of("IXCACHE_CACHE_DIR", dir.toString(), "IXCACHE_HIGH_WM", "2.0")));
    }
}
