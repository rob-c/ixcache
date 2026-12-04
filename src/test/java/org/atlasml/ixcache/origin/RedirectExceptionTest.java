package org.atlasml.ixcache.origin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A {@code kXR_redirect} body is a port and a host, and the host may carry the
 * opaque data the data server needs. Two shapes are in the wild: a bare host,
 * and a whole {@code root://host:port/path} URL from servers that answer a
 * redirect with a URL when the request named TLS.
 */
class RedirectExceptionTest {

    private static RedirectException parse(int port, String target) {
        return RedirectException.parse(port, target);
    }

    @Test
    void aBareHostIsJustAHost() {
        RedirectException redirect = parse(1095, "data.example.org");
        assertEquals("data.example.org", redirect.host);
        assertEquals(1095, redirect.port);
        assertEquals("", redirect.cgi);
    }

    @Test
    void theOpaqueGoesWithTheHost() {
        RedirectException redirect = parse(1095, "data.example.org?cap.key=abc&cap.sym=AQE=");
        assertEquals("data.example.org", redirect.host);
        assertEquals("cap.key=abc&cap.sym=AQE=", redirect.cgi);
    }

    @Test
    void aUrlInsteadOfAHostIsUnderstood() {
        RedirectException redirect = parse(-1, "roots://data.example.org:2095/store/f?cap.key=abc");
        assertEquals("data.example.org", redirect.host);
        assertEquals(2095, redirect.port, "the port comes out of the URL when the reply has none");
        assertEquals("cap.key=abc", redirect.cgi);
    }

    @Test
    void aUrlWithNoPortUsesTheProtocolDefault() {
        RedirectException redirect = parse(-1, "root://data.example.org/store/f");
        assertEquals("data.example.org", redirect.host);
        assertEquals(RequestPathDefaults.DEFAULT_PORT, redirect.port);
    }

    @Test
    void aNonPositivePortFallsBackToTheDefault() {
        assertEquals(1094, parse(0, "data.example.org").port);
        assertEquals(1094, parse(-7, "data.example.org").port);
    }

    @ParameterizedTest
    @CsvSource({"data:1095,data:1095,1094", "d-1.example.org:1,d-1.example.org:1,1094"})
    void aHostThatLooksLikeItHasAPortIsOnlySplitWhenItIsAUrl(
            String target, String host, int port) {
        RedirectException redirect = parse(1094, target);
        assertEquals(target, redirect.host, "a bare authority is not parsed for a port");
        assertEquals(port, redirect.port, "the port in the reply wins");
    }

    @Test
    void anIpv6UrlKeepsItsLiteralWithoutBrackets() {
        RedirectException redirect = parse(-1, "root://[2001:db8::1]:1095//f");
        assertEquals("2001:db8::1", redirect.host);
        assertEquals(1095, redirect.port);
    }

    @Test
    void anIpv6AuthorityInBracketsWithNoUrlIsUnwrapped() {
        RedirectException redirect = parse(1095, "[2001:db8::1]");
        assertEquals("2001:db8::1", redirect.host);
    }

    @Test
    void theMessageNamesWhereItWasSent() {
        assertEquals("redirect to data.example.org:1095", parse(1095, "data.example.org").getMessage());
    }

    /** The default the origin client uses when a redirect carries no usable port. */
    private static final class RequestPathDefaults {
        static final int DEFAULT_PORT = 1094;
    }
}
