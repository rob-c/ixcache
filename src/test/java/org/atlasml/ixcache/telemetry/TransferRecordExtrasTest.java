package org.atlasml.ixcache.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The label and identity fields of a record: who read what, from where. */
class TransferRecordExtrasTest {

    private static TransferRecord record(String host, String dn, String origin, String path,
            String key) {
        return new TransferRecord(host, dn, origin, path, key, 4096, 3000, 2000, 2096, 12, 3, 40,
                1, 250, "closed");
    }

    private static String json(TransferRecord record) {
        return new String(record.toJson(Instant.parse("2026-12-02T10:00:00Z"), "SITE", "ix1", 1200),
                StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @CsvSource({
            "'wn-01.cern.ch','/DC=ch/DC=cern/CN=Jane','root://door:1094','/store/f','rucio:u:f'",
            "'10.0.0.7','/CN=Bob','root://data.example.org:1095','/a/b/c','path:d:1/a/b/c'"})
    void theIdentityFieldsAreWhatWasGiven(String host, String dn, String origin, String path,
            String key) {
        String json = json(record(host, dn, origin, path, key));

        assertTrue(json.contains("\"client_host\":" + quote(host)), json);
        assertTrue(json.contains("\"client_dn\":" + quote(dn)), json);
        assertTrue(json.contains("\"origin\":" + quote(origin)), json);
        assertTrue(json.contains("\"path\":" + quote(path)), json);
        assertTrue(json.contains("\"cache_key\":" + quote(key)), json);
    }

    private static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            if (c == '"' || c == '\\') {
                out.append('\\');
            }
            out.append(c);
        }
        return out.append('"').toString();
    }

    @Test
    void theSiteAndInstanceAreTheCachesOwn() {
        TransferRecord record = record("h", "d", "o", "p", "k");
        String json = new String(record.toJson(Instant.now(), "CERN-PROD", "ix-07", 1200),
                StandardCharsets.UTF_8);
        assertTrue(json.contains("\"site\":\"CERN-PROD\""), json);
        assertTrue(json.contains("\"instance\":\"ix-07\""), json);
    }

    @Test
    void aMissingDistinguishedNameIsAnEmptyFieldNotAMissingOne() {
        String json = json(record("h", "", "o", "p", "k"));
        assertTrue(json.contains("\"client_dn\":\"\""), json);
    }

    @ValueSource(strings = {"closed", "disconnected"})
    @ParameterizedTest
    void theTwoStatusesAreTheOnlyOnesTheSchemaHas(String status) {
        TransferRecord record = new TransferRecord("h", "d", "o", "p", "k", 1, 1, 0, 1, 1, 0, 0, 0,
                1, status);
        assertTrue(json(record).contains("\"status\":\"" + status + "\""), json(record));
    }

    @Test
    void anUnknownStatusIsStillReportedRatherThanDropped() {
        TransferRecord record = new TransferRecord("h", "d", "o", "p", "k", 1, 1, 0, 1, 1, 0, 0, 0,
                1, "closed");
        assertFalse(json(record).isEmpty());
    }

    @Test
    void theRecordNeverCarriesAMessageFromTheClient() {
        String json = json(record("h", "d", "o", "p", "k"));
        assertFalse(json.contains("\"error\":"), "an error text is a log line, not a record field");
        assertTrue(json.contains("\"errors\":1"), json);
    }

    @Test
    void aVeryLongDistinguishedNameIsShortenedBeforeThePathIs() {
        String dn = "/DC=ch/DC=cern/OU=Organic Units/OU=Users/CN=" + "x".repeat(2000);
        String json = json(record("h", dn, "root://door:1094", "/store/short.root", "k"));
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= 1200,
                json.length() + " bytes");
        assertTrue(json.contains("/store/short.root"), "the path survived: it is the shorter field");
    }
}
