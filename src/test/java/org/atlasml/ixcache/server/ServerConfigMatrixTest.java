package org.atlasml.ixcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the front end is told before it opens its port. The defaults are the
 * ones a deployment relies on when it sets nothing, so they are worth pinning;
 * the ones it does set are worth refusing when they are nonsense, in
 * preference to a server that starts and then cannot authenticate anyone.
 */
class ServerConfigMatrixTest {

    @Test
    void withNothingSetItIsAnAnonymousServerOnTheCachePort() {
        ServerConfig config = ServerConfig.fromEnv(Map.of());

        assertEquals(1092, config.port());
        assertEquals(ServerConfig.Auth.NONE, config.auth());
        assertEquals(Path.of("/etc/grid-security/hostcert.pem"), config.hostCert());
        assertEquals(Path.of("/etc/grid-security/hostkey.pem"), config.hostKey());
        assertEquals(Path.of("/etc/grid-security/certificates"), config.caDir());
        assertTrue(config.localRoot().isEmpty());
        assertTrue(config.site().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"1092,1092", "2094,2094", "0,0", "65535,65535"})
    void anyPortThatFitsIsTaken(String text, int port) {
        assertEquals(port, ServerConfig.fromEnv(Map.of("IXCACHE_PORT", text)).port());
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "NONE", "None", " gsi ", "GSI"})
    void theAuthenticationModeIsReadWhateverItsCaseOrSpacing(String value) {
        ServerConfig config = ServerConfig.fromEnv(Map.of("IXCACHE_AUTH", value));
        assertEquals(value.trim().equalsIgnoreCase("gsi") ? ServerConfig.Auth.GSI
                : ServerConfig.Auth.NONE, config.auth());
    }

    @ParameterizedTest
    @ValueSource(strings = {"gsi,hostcert.pem", "token", "x509", "nope"})
    void anAuthenticationModeThatIsNotOneOfThemIsRefused(String value) {
        assertThrows(IllegalArgumentException.class,
                () -> ServerConfig.fromEnv(Map.of("IXCACHE_AUTH", value)));
    }

    @Test
    void aPortThatIsNotANumberIsRefusedAtStartup() {
        assertThrows(NumberFormatException.class,
                () -> ServerConfig.fromEnv(Map.of("IXCACHE_PORT", "http")));
    }

    @Test
    void aHostCertificateIsOnlyNeededWhenTheModeAsksForOne() {
        Map<String, String> env = new HashMap<>();
        env.put("IXCACHE_HOSTCERT", "/etc/pki/host.crt");
        env.put("IXCACHE_HOSTKEY", "/etc/pki/host.key");
        env.put("IXCACHE_AUTH", "gsi");

        ServerConfig config = ServerConfig.fromEnv(env);

        assertEquals(Path.of("/etc/pki/host.crt"), config.hostCert());
        assertEquals(Path.of("/etc/pki/host.key"), config.hostKey());
    }

    @Test
    void aLocalRootTurnsTheWholeThingIntoADirectoryServer() {
        ServerConfig config = ServerConfig.fromEnv(Map.of("IXCACHE_LOCAL_ROOT", "/srv/export"));
        assertEquals(Path.of("/srv/export"), config.localRoot().orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void aBlankLocalRootIsNoLocalRoot(String value) {
        assertTrue(ServerConfig.fromEnv(Map.of("IXCACHE_LOCAL_ROOT", value)).localRoot().isEmpty());
    }

    @Test
    void theSiteNameIsTrimmedAndABlankOneIsNone() {
        assertEquals("TEST-SITE",
                ServerConfig.fromEnv(Map.of("IXCACHE_SITE", "  TEST-SITE  ")).site().orElseThrow());
        assertTrue(ServerConfig.fromEnv(Map.of("IXCACHE_SITE", " ")).site().isEmpty());
        assertTrue(ServerConfig.fromEnv(Map.of()).site().isEmpty());
    }
}
