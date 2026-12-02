package org.atlasml.ixcache.origin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Where the native origin client's settings come from, and what it does when
 * they are not there. The defaults are the ones the deployment relies on, so
 * an accidental change to one is worth failing a build over.
 */
class OriginConfigMatrixTest {

    @Test
    void withNoEnvironmentAtAllItHasUsableDefaults() {
        OriginConfig config = OriginConfig.fromEnv(Map.of());

        assertTrue(config.proxy().isEmpty(), "no proxy is set, which the client warns about");
        assertEquals(Path.of("/etc/grid-security/certificates"), config.caDir());
        assertEquals(Duration.ofSeconds(10), config.connectTimeout());
        assertEquals(Duration.ofSeconds(120), config.requestTimeout());
        assertEquals(4, config.maxConnsPerHost());
        assertEquals(64, config.maxStreamsPerConn());
        assertEquals(16, config.maxRedirects());
        assertEquals(10, config.maxWaits());
        assertEquals(Duration.ofMinutes(5), config.idleTimeout());
    }

    @Test
    void theProxyAndTheCaDirectoryAreReadFromTheGridEnvironment() {
        OriginConfig config = OriginConfig.fromEnv(Map.of(
                "X509_USER_PROXY", "/etc/proxy/x509up",
                "X509_CERT_DIR", "/cvmfs/grid/certificates"));

        assertEquals(Path.of("/etc/proxy/x509up"), config.proxy().orElseThrow());
        assertEquals(Path.of("/cvmfs/grid/certificates"), config.caDir());
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "   ", "\t"})
    void aBlankProxyPathIsNoProxy(String blank) {
        assertTrue(OriginConfig.fromEnv(Map.of("X509_USER_PROXY", blank)).proxy().isEmpty());
    }

    @Test
    void anEmptyProxyPathIsNoProxy() {
        assertTrue(OriginConfig.fromEnv(Map.of("X509_USER_PROXY", "")).proxy().isEmpty());
    }

    @Test
    void theRequestTimeoutIsTheOnlyTimeSettingTheEnvironmentCanChange() {
        OriginConfig slow = OriginConfig.fromEnv(Map.of("IXCACHE_ORIGIN_TIMEOUT", "600"));

        assertEquals(Duration.ofSeconds(600), slow.requestTimeout());
        assertEquals(Duration.ofSeconds(10), slow.connectTimeout(), "still the client's own");
    }

    @ParameterizedTest
    @CsvSource({"1", "60", "3600"})
    void aRequestTimeoutOfAnyLengthIsHonoured(String seconds) {
        assertEquals(Duration.ofSeconds(Long.parseLong(seconds)),
                OriginConfig.fromEnv(Map.of("IXCACHE_ORIGIN_TIMEOUT", seconds)).requestTimeout());
    }
}
