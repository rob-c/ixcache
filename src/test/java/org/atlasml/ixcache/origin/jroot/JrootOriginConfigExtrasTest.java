package org.atlasml.ixcache.origin.jroot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** The settings of the rebased client that a deployment actually changes. */
class JrootOriginConfigExtrasTest {

    @Test
    void thePoolMayBeOneAndThenItIsLikeTheNativeClientsBehaviourUnderLoad() {
        assertEquals(1, JrootOriginConfig.fromEnv(Map.of("IXCACHE_ORIGIN_POOL", "1")).pool());
    }

    @Test
    void anIdleTimeoutOfAWholeDayIsAllowed() {
        JrootOriginConfig config = JrootOriginConfig.fromEnv(Map.of("IXCACHE_ORIGIN_IDLE", "1440"));
        assertEquals(Duration.ofMinutes(1440), config.idle());
    }

    @Test
    void theTlsAndTokenSettingsTravelIntoTheClientConfiguration() {
        var config = JrootOriginConfig.fromEnv(Map.of("IXCACHE_ORIGIN_TOKEN", "t"))
                .config();
        assertEquals("t", config.token());
        assertTrue(config.mechanisms().isEmpty(), "the server's own order stands unless told otherwise");
    }

    @Test
    void theClientNamesItselfForTheOriginsMonitoring() {
        assertEquals("ixcache", JrootOriginConfig.fromEnv(Map.of()).config().appName());
    }

    @Test
    void aTokenIsNotRequiredAndNotCheckedForNamesByDefault() {
        JrootOriginConfig config = JrootOriginConfig.fromEnv(Map.of());
        assertFalse(config.checksServerNames(), "the native client never compared the name");
        assertEquals(null, config.config().token());
    }

    @Test
    void theCaDirectoryDefaultsToTheGridPlace() {
        assertEquals("/etc/grid-security/certificates",
                JrootOriginConfig.fromEnv(Map.of()).config().caPath().toString());
    }
}
