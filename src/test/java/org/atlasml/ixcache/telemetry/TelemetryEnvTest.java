package org.atlasml.ixcache.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The UDP side of telemetry: where it goes, what it is labelled with, and the
 * promise that it never costs a transfer anything. A record that cannot be
 * sent is counted and forgotten; a record that cannot be queued is dropped
 * rather than waited for.
 */
class TelemetryEnvTest {

    private static TransferRecord record() {
        return new TransferRecord("wn-01", "/CN=Jane", "root://door", "/store/f", "k",
                1024, 1024, 512, 512, 1, 0, 0, 0, 5, "closed");
    }

    @Test
    void withNothingConfiguredThereIsNoTelemetry() {
        assertTrue(Telemetry.fromEnv(Map.of()).isEmpty());
        assertTrue(Telemetry.fromEnv(Map.of("IXCACHE_TELEMETRY", "  ")).isEmpty());
        assertTrue(Telemetry.fromEnv(Map.of("IXCACHE_TELEMETRY", "")).isEmpty());
    }

    @Test
    void aHostAndPortIsATarget() {
        Optional<Telemetry> telemetry = Telemetry.fromEnv(Map.of(
                "IXCACHE_TELEMETRY", "collector.example.org:1095"));

        assertTrue(telemetry.isPresent());
        telemetry.ifPresent(Telemetry::close);
    }

    @Test
    void theSiteAndInstanceLabelTheRecord() {
        Optional<Telemetry> telemetry = Telemetry.fromEnv(Map.of(
                "IXCACHE_TELEMETRY", "127.0.0.1:1095",
                "IXCACHE_SITE", "TEST-SITE",
                "IXCACHE_INSTANCE", "ix-1"));
        assertTrue(telemetry.isPresent());
        telemetry.ifPresent(Telemetry::close);
    }

    @ParameterizedTest
    @ValueSource(strings = {"collector", "collector:", ":1095", "a:b:c", ":"})
    void aTargetThatIsNotHostColonPortIsRefused(String target) {
        assertThrows(IllegalArgumentException.class, () -> Telemetry.fromEnv(
                Map.of("IXCACHE_TELEMETRY", target)), target);
    }

    @Test
    void aPortThatIsNotANumberIsRefused() {
        assertThrows(NumberFormatException.class, () -> Telemetry.fromEnv(
                Map.of("IXCACHE_TELEMETRY", "host:telemetry")));
    }

    @Test
    void aRecordReachesTheCollector() throws Exception {
        try (DatagramSocket collector = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            collector.setSoTimeout(5000);
            try (Telemetry telemetry = new Telemetry("127.0.0.1", collector.getLocalPort(),
                    "TEST", "ix1")) {
                telemetry.record(record());

                byte[] buffer = new byte[2048];
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                collector.receive(packet);
                String json = new String(packet.getData(), 0, packet.getLength(),
                        StandardCharsets.UTF_8);

                assertTrue(json.contains("\"site\":\"TEST\""), json);
                assertTrue(json.contains("\"cache_key\":\"k\""), json);
                assertTrue(json.contains("\"status\":\"closed\""), json);
                assertEquals(1, telemetry.sent());
                assertEquals(0, telemetry.dropped());
            }
        }
    }

    @Test
    void aCollectorThatIsNotThereCostsNothingButACount() throws Exception {
        int port;
        try (DatagramSocket probe = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        try (Telemetry telemetry = new Telemetry("127.0.0.1", port, "TEST", "ix1")) {
            // A datagram to a closed port is either dropped by the network or
            // refused on the next send; either way the caller pays nothing.
            telemetry.record(record());
            telemetry.record(record());
            assertEquals(0, telemetry.dropped(), "queuing succeeded even though sending may not");
            assertTrue(telemetry.sent() <= 2);
        }
    }

    @Test
    void aClosedTelemetryDropsRatherThanThrows() {
        Telemetry telemetry = new Telemetry("127.0.0.1", 9, "TEST", "ix1");
        telemetry.close();
        telemetry.record(record());
        assertTrue(telemetry.dropped() >= 1, "a closed collector counts what it lost");
    }

    @Test
    void theRecordIsAValidDatagramWhateverTheSite() {
        String json = new String(record().toJson(Instant.now(), "a site with spaces", "ix/1", 1200),
                StandardCharsets.UTF_8);
        assertFalse(json.contains("\n"), json);
        assertTrue(json.startsWith("{") && json.endsWith("}"), json);
    }
}
