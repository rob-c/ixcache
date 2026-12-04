package org.atlasml.ixcache.gsi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.Test;

/**
 * The properties xrootd4j's GSI classes read. They are a contract with a
 * library rather than with a person: a renamed key silently stops refreshing
 * a CRL or checking a host certificate, and the only symptom is an
 * authentication failure months later.
 */
class GsiPropertiesTest {

    private static Properties client() {
        return GsiProperties.of(Path.of("/etc/grid-security/certificates"), null, null);
    }

    @Test
    void theCaDirectoryIsAlwaysNamed() {
        assertEquals("/etc/grid-security/certificates", client().getProperty("xrootd.gsi.ca.path"));
    }

    @Test
    void cAsAreRefreshedAndCrlsAreCheckedWhenTheyAreThere() {
        Properties properties = client();
        assertEquals("1", properties.getProperty("xrootd.gsi.ca.refresh"));
        assertEquals("HOURS", properties.getProperty("xrootd.gsi.ca.refresh.unit"));
        assertEquals("IF_VALID", properties.getProperty("xrootd.gsi.ca.crl-mode"),
                "an expired CRL is reported by the health page, not fatal here");
    }

    @Test
    void ocspIsNotAttempted() {
        assertEquals("IGNORE", client().getProperty("xrootd.gsi.ca.ocsp-mode"),
                "a cache that blocks on an OCSP responder is a cache that times out");
    }

    @Test
    void theServerSideCertificateIsOnlySetWhenThereIsOne() {
        assertNull(client().getProperty("xrootd.gsi.hostcert.cert"));
        assertNull(client().getProperty("xrootd.gsi.hostcert.key"));

        Properties server = GsiProperties.of(Path.of("/ca"), Path.of("/cert.pem"), Path.of("/key.pem"));
        assertEquals("/cert.pem", server.getProperty("xrootd.gsi.hostcert.cert"));
        assertEquals("/key.pem", server.getProperty("xrootd.gsi.hostcert.key"));
        assertEquals("true", server.getProperty("xrootd.gsi.hostcert.verify"));
    }

    @Test
    void theThirdPartyCopySettingsArePresentEvenThoughTheCacheSuppliesTheProxy() {
        Properties properties = client();
        assertEquals("false", properties.getProperty("xrootd.gsi.tpc.cred.verify"),
                "ixcache passes the proxy in and does not ask xrootd4j to verify it");
        assertEquals("1", properties.getProperty("xrootd.gsi.tpc.cred.refresh"));
    }

    @Test
    void theNamespaceModeIsTheGlobalOne() {
        assertEquals("EUGRIDPMA_GLOBUS", client().getProperty("xrootd.gsi.ca.namespace-mode"));
    }

    @Test
    void everyPropertyHasAValueAndThereAreEnoughOfThem() {
        Properties properties = client();
        properties.stringPropertyNames().forEach(name ->
                assertFalse(properties.getProperty(name).isEmpty(), name));
        assertTrue(properties.stringPropertyNames().size() >= 8, properties.toString());
    }
}
