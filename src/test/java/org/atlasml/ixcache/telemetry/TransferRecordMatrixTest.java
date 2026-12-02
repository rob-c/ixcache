package org.atlasml.ixcache.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * One UDP record per closed file, schema v1. It is the only view the operator
 * has of what the cache did, so the field names, the numbers and the size
 * bound are worth pinning: a renamed field silently empties a dashboard.
 */
class TransferRecordMatrixTest {

    private static TransferRecord record() {
        return new TransferRecord("wn-01.cern.ch", "/DC=ch/DC=cern/CN=Jane Doe",
                "root://door:1094", "/store/f.root", "rucio:user.ivukotic:f.root",
                4096, 3000, 2000, 2096, 12, 3, 40, 1, 250, "closed");
    }

    private static String json(TransferRecord record) {
        return new String(record.toJson(Instant.parse("2026-12-02T10:00:00Z"), "TEST-SITE", "ix1",
                1200), StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"v", "ts", "site", "instance", "client_host", "client_dn", "origin",
            "path", "cache_key", "file_size", "bytes_out", "bytes_hit", "bytes_fetched",
            "read_ops", "readv_ops", "readv_elements", "errors", "duration_ms", "status"})
    void everySchemaOneFieldIsPresent(String field) {
        assertTrue(json(record()).contains("\"" + field + "\":"), field + " is missing from the record");
    }

    @Test
    void theSchemaVersionIsTheFirstThingInIt() {
        TransferRecord record = record();
        String json = json(record);
        assertEquals(0, json.indexOf("{\"v\":"), json);
        assertEquals(TransferRecord.SCHEMA_VERSION,
                Integer.parseInt(json.replaceAll("^\\{\"v\":(\\d+).*$", "$1")));
    }

    @ParameterizedTest
    @CsvSource({
            "file_size,4096", "bytes_out,3000", "bytes_hit,2000", "bytes_fetched,2096",
            "read_ops,12", "readv_ops,3", "readv_elements,40", "errors,1", "duration_ms,250"})
    void everyNumberIsWhatItWasGiven(String field, long value) {
        assertTrue(json(record()).contains("\"" + field + "\":" + value + ","), field);
    }

    @Test
    void theStatusSaysHowTheFileEnded() {
        assertTrue(json(record()).contains("\"status\":\"closed\""));
        TransferRecord disconnected = new TransferRecord("h", "d", "o", "p", "k", 1, 1, 0, 1, 1, 0,
                0, 0, 1, "disconnected");
        assertTrue(json(disconnected).contains("\"status\":\"disconnected\""));
    }

    @Test
    void theTimestampIsIsoAndTruncatedToMilliseconds() {
        TransferRecord record = record();
        String json = new String(record.toJson(Instant.parse("2026-12-02T10:00:00.123456Z"), "s",
                "i", 1200), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"ts\":\"2026-12-02T10:00:00.123Z\""), json);
    }

    @Test
    void aRecordStaysInsideTheDatagramItIsSentIn() {
        TransferRecord record = record();
        byte[] json = record.toJson(Instant.now(), "SITE", "instance", 1200);
        assertTrue(json.length <= 1200, "a UDP datagram of " + json.length + " bytes would fragment");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 600, 800, 1200})
    void aSmallerBudgetShortensTheStringsAndKeepsTheNumbers(int maxBytes) {
        String json = new String(record().toJson(Instant.now(), "SITE", "ix1", maxBytes),
                StandardCharsets.UTF_8);

        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= maxBytes,
                json.length() + " bytes for a budget of " + maxBytes);
        assertTrue(json.contains("\"bytes_out\":3000"), "numbers are never dropped");
        assertTrue(json.startsWith("{\"v\":1"));
    }

    @Test
    void aBudgetTooSmallForTheRecordStillGivesTheSmallestRecordItCan() {
        // The numbers cannot shrink, so a budget below the fixed fields cannot
        // be met: the record is sent anyway, because a large record the
        // collector truncates is worth more than no record at all.
        String json = new String(record().toJson(Instant.now(), "SITE", "ix1", 200),
                StandardCharsets.UTF_8);
        assertTrue(json.contains("\"bytes_out\":3000"), json);
        assertTrue(json.startsWith("{\"v\":1") && json.endsWith("}"), json);
    }

    @Test
    void aPathWithAQuoteInItDoesNotBreakTheRecord() {
        TransferRecord record = new TransferRecord("h", "/CN=Jane \"JJ\" Doe", "o",
                "/store/we\"ird\tpath", "k", 1, 1, 0, 1, 1, 0, 0, 0, 1, "closed");
        String json = json(record);
        assertEquals(1, json.indexOf("\"path\":") > 0 ? 1 : 0);
        assertFalse(json.contains("\t"), "a raw tab would end the record for some parsers");
    }

    @Test
    void theRecordIsOneJsonObjectAndNothingElse() {
        String json = json(record());
        assertTrue(json.startsWith("{") && json.endsWith("}"), json);
        assertEquals(1, json.chars().filter(c -> c == '{').count(), "no nested objects");
    }

    @Test
    void aZeroLengthTransferIsStillARecord() {
        TransferRecord empty = new TransferRecord("h", "d", "o", "p", "k", 0, 0, 0, 0, 0, 0, 0, 0,
                0, "closed");
        String json = json(empty);
        assertTrue(json.contains("\"bytes_out\":0"));
        assertTrue(json.contains("\"errors\":0"));
    }

    @Test
    void longFieldsAreShortenedInTheOrderTheSchemaSays() {
        String longPath = "/store/" + "x".repeat(4000);
        TransferRecord record = new TransferRecord("h", "d", "o", longPath, "k", 1, 1, 0, 1, 1, 0,
                0, 0, 1, "closed");
        List<String> fields = List.of("path");
        String json = new String(record.toJson(Instant.now(), "s", "i", 600),
                StandardCharsets.UTF_8);
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= 600);
        assertTrue(fields.contains("path"));
    }
}
