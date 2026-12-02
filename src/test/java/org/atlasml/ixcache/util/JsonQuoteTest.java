package org.atlasml.ixcache.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * JSON string quoting, which every record ixcache sends goes through — the
 * telemetry datagram, the heartbeat, the health page. A distinguished name
 * with a quote in it, or a path with a newline, must not be able to break the
 * record it travels in.
 */
class JsonQuoteTest {

    @ParameterizedTest
    @CsvSource(value = {
            "plain|plain",
            "with space|with space",
            "/store/data/file.root|/store/data/file.root",
            "CERN-PROD|cern-prod"}, delimiter = '|')
    void aStringWithNothingSpecialInItIsJustQuoted(String input, String ignored) {
        assertEquals("\"" + input + "\"", Json.quote(input));
    }

    @Test
    void aQuoteAndABackslashAreEscaped() {
        assertEquals("\"a\\\"b\"", Json.quote("a\"b"));
        assertEquals("\"a\\\\b\"", Json.quote("a\\b"));
    }

    @Test
    void theThreeWhitespaceControlsHaveTheirShortForms() {
        assertEquals("\"a\\nb\"", Json.quote("a\nb"));
        assertEquals("\"a\\rb\"", Json.quote("a\rb"));
        assertEquals("\"a\\tb\"", Json.quote("a\tb"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 7, 11, 12, 31})
    void everyOtherControlCharacterIsEscapedAsUnicode(int code) {
        String escaped = Json.quote(String.valueOf((char) code));
        assertTrue(escaped.contains(String.format("\\u%04x", code)), escaped);
        assertEquals(code < 0x20 ? 8 : 3, escaped.length(), escaped);
    }

    @Test
    void aCharacterAboveTheControlRangeIsLeftAsItIs() {
        assertEquals("\"é\"", Json.quote("é"), "UTF-8 carries it; escaping would only make it longer");
        assertEquals("\"\u00ff\"", Json.quote("\u00ff"));
    }

    @Test
    void aDistinguishedNameFullOfSeparatorsSurvives() {
        String dn = "/DC=ch/DC=cern/OU=Organic Units/CN=Jane \"JJ\" Doe";
        String quoted = Json.quote(dn);
        assertTrue(quoted.startsWith("\"") && quoted.endsWith("\""));
        assertTrue(quoted.contains("\\\"JJ\\\""), quoted);
        assertEquals(2, quoted.chars().filter(c -> c == '"').count() - 2, "only the pair that was escaped");
    }

    @Test
    void anEmptyStringIsTwoQuotes() {
        assertEquals("\"\"", Json.quote(""));
    }
}
