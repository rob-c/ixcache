package org.atlasml.ixcache.origin.jroot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.robc.jroot.Config;

/**
 * The rebased origin client's settings, read from the same environment the
 * native one read and turned into JRoot's. The two that have no native
 * equivalent — the pool and the idle timeout — default to what the native
 * client did, so a like-for-like cutover changes one thing at a time.
 */
class JrootOriginConfigMatrixTest {

    private static Config jroot(Map<String, String> env) {
        return JrootOriginConfig.fromEnv(env).config();
    }

    @Test
    void withNothingSetItBehavesLikeTheClientItReplaces() {
        JrootOriginConfig config = JrootOriginConfig.fromEnv(Map.of());

        assertEquals(4, config.config().maxConnectionsPerServer(), "the native client kept four");
        assertEquals(Duration.ofMinutes(5), config.config().idleTimeout(), "and five idle minutes");
        assertEquals(Duration.ofSeconds(120), config.config().requestTimeout());
        assertNull(config.config().proxyPath());
        assertEquals(Path.of("/etc/grid-security/certificates"), config.config().caPath());
    }

    @Test
    void theProxyAndTheCaDirectoryComeFromTheGridEnvironment() {
        Config config = jroot(Map.of("X509_USER_PROXY", "/etc/proxy/x509up",
                "X509_CERT_DIR", "/cvmfs/grid/certificates"));

        assertEquals(Path.of("/etc/proxy/x509up"), config.proxyPath());
        assertEquals(Path.of("/cvmfs/grid/certificates"), config.caPath());
    }

    @ParameterizedTest
    @CsvSource({"1,1", "4,4", "16,16", "64,64"})
    void thePoolIsTheOneTheEnvironmentAskedFor(String text, int pool) {
        assertEquals(pool, JrootOriginConfig.fromEnv(Map.of("IXCACHE_ORIGIN_POOL", text)).pool());
    }

    @ParameterizedTest
    @CsvSource({"1,1", "5,5", "60,60"})
    void theIdleTimeoutIsInMinutesAsTheNativeOneWas(String minutes, long expected) {
        assertEquals(Duration.ofMinutes(expected),
                JrootOriginConfig.fromEnv(Map.of("IXCACHE_ORIGIN_IDLE", minutes)).idle());
    }

    @Test
    void theRequestTimeoutIsTheOneTheNativeClientRead() {
        assertEquals(Duration.ofSeconds(600), jroot(Map.of("IXCACHE_ORIGIN_TIMEOUT", "600"))
                .requestTimeout());
    }

    @Test
    void aTokenIsACapabilityTheNativeClientDidNotHave() {
        assertEquals("abc.def.ghi", jroot(Map.of("IXCACHE_ORIGIN_TOKEN", "abc.def.ghi")).token());
        assertEquals("abc.def.ghi", jroot(Map.of("BEARER_TOKEN", "abc.def.ghi")).token(),
                "the WLCG variable is read too");
    }

    @Test
    void anExplicitTokenWinsOverTheAmbientOne() {
        Config config = jroot(Map.of("BEARER_TOKEN", "ambient", "IXCACHE_ORIGIN_TOKEN", "explicit"));
        assertEquals("explicit", config.token());
    }

    @Test
    void aBlankTokenIsNoToken() {
        assertNull(jroot(Map.of("IXCACHE_ORIGIN_TOKEN", "  ")).token());
    }

    @Test
    void theClientIsNamedForTheOriginsMonitoringNotAsAPerson() {
        Config config = jroot(Map.of());

        assertEquals("ixcache", config.appName());
        assertTrue(config.clientInfo().contains("ixcache"), config.clientInfo());
    }

    @Test
    void noServerNameIsCheckedUntilOneIsAskedFor() {
        assertTrue(jroot(Map.of()).expectedServerNames().isEmpty(),
                "the native client accepted a chain and never compared the name");
        assertTrue(!JrootOriginConfig.fromEnv(Map.of()).checksServerNames());
    }
}
