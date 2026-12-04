package org.atlasml.ixcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** The combinations of server settings that only appear in a real deployment. */
class ServerConfigExtrasTest {

    @Test
    void aDirectoryServerNeedsNoCertificates() {
        ServerConfig config = ServerConfig.fromEnv(Map.of("IXCACHE_LOCAL_ROOT", "/srv/export"));
        assertEquals(ServerConfig.Auth.NONE, config.auth());
        assertTrue(config.localRoot().isPresent());
    }

    @Test
    void aGsiServerWithADirectoryBehindItIsStillADirectoryServer() {
        Map<String, String> env = new HashMap<>();
        env.put("IXCACHE_AUTH", "gsi");
        env.put("IXCACHE_LOCAL_ROOT", "/srv/export");
        ServerConfig config = ServerConfig.fromEnv(env);
        assertEquals(ServerConfig.Auth.GSI, config.auth());
        assertEquals(Path.of("/srv/export"), config.localRoot().orElseThrow());
    }

    @Test
    void theSiteIsWhatTheRucioHeartbeatAsksFor() {
        ServerConfig config = ServerConfig.fromEnv(Map.of("IXCACHE_SITE", "AGLT2"));
        assertEquals("AGLT2", config.site().orElseThrow());
    }

    @Test
    void aPortOfZeroAsksTheOperatingSystemForOne() {
        // 0 is a legal port to ask for, and the integration tests rely on it.
        assertEquals(0, ServerConfig.fromEnv(Map.of("IXCACHE_PORT", "0")).port());
    }

    @Test
    void theCertificatePathsDefaultToTheGridPlace() {
        ServerConfig config = ServerConfig.fromEnv(Map.of());
        assertEquals(Path.of("/etc/grid-security/hostcert.pem"), config.hostCert());
        assertEquals(Path.of("/etc/grid-security/hostkey.pem"), config.hostKey());
    }

    @Test
    void theCaDirectoryFollowsTheGridVariable() {
        assertEquals(Path.of("/cvmfs/grid/certificates"),
                ServerConfig.fromEnv(Map.of("X509_CERT_DIR", "/cvmfs/grid/certificates")).caDir());
    }
}
