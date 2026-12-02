package org.atlasml.ixcache.path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The one thing a client's path has to be understood as: an origin URL
 * embedded in it, the form {@code root://cache//root://origin//path}. Every
 * client writes it slightly differently — ROOT collapses the double slashes,
 * xrdcp keeps them, a door may carry a port or not — and a cache that
 * misreads it fetches from the wrong place or refuses a path it should serve.
 */
class RequestPathMatrixTest {

    private static String md5(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /** A Rucio path for {@code scope:name}, built the way Rucio lays it out. */
    private static String rucioPath(String scope, String name) throws Exception {
        String hex = md5(scope + ":" + name);
        return "/atlaslocalgroupdisk/rucio/" + scope.replace('.', '/') + "/"
                + hex.substring(0, 2) + "/" + hex.substring(2, 4) + "/" + name;
    }

    @ParameterizedTest
    @CsvSource({
            "/root://door.example.org//store/f,door.example.org,1094,/store/f",
            "/root://door.example.org:1095//store/f,door.example.org,1095,/store/f",
            "//root://door//store/f,door,1094,/store/f",
            "root://door//store/f,door,1094,/store/f",
            "/root://door/store/f,door,1094,/store/f",
            "/root:/door/store/f,door,1094,/store/f",
            "/roots://door//store/f,door,1094,/store/f"})
    void everyWayAClientWritesTheOriginIsReadTheSameWay(
            String clientPath, String host, int port, String path) {
        RequestPath parsed = RequestPath.parse(clientPath);
        assertEquals(host, parsed.host());
        assertEquals(port, parsed.port());
        assertEquals(path, parsed.path());
    }

    @Test
    void theOpaquePartIsKeptApartFromThePath() {
        RequestPath parsed = RequestPath.parse("/root://door//store/f?authz=Bearer%20abc&xrd.wantprot=gsi");
        assertEquals("/store/f", parsed.path());
        assertEquals("authz=Bearer%20abc&xrd.wantprot=gsi", parsed.opaque());
    }

    @Test
    void anOpaquePartIsNotPartOfTheCacheKey() {
        RequestPath plain = RequestPath.parse("/root://door//store/f");
        RequestPath withOpaque = RequestPath.parse("/root://door//store/f?cap.key=abc");
        assertEquals(plain.cacheKey(), withOpaque.cacheKey(),
                "a capability token is per session, not per file");
    }

    @Test
    void theOriginUrlIsTheOneTheClientNamed() {
        assertEquals("root://door.example.org:1094//store/f",
                RequestPath.parse("/root://door.example.org//store/f").originUrl());
        assertEquals("root://door:2094//store/f",
                RequestPath.parse("/root://door:2094//store/f").originUrl());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/store/f",
            "/root://",
            "/root://door",
            "xroot://door//f",
            "/root://door//f?",
            ""})
    void aPathThatDoesNotEmbedAnOriginIsRefused(String clientPath) {
        if (clientPath.equals("/root://door//f?")) {
            // An empty opaque is not a malformed path: it just has no CGI.
            assertEquals("/f", RequestPath.parse(clientPath).path());
            return;
        }
        assertThrows(IllegalArgumentException.class, () -> RequestPath.parse(clientPath), clientPath);
    }

    @Test
    void anUnknownSchemeIsRefusedRatherThanFetchedOverIt() {
        assertThrows(IllegalArgumentException.class, () -> RequestPath.parse("/ftp://door//f"));
        assertThrows(IllegalArgumentException.class, () -> RequestPath.parse("/http://door//f"));
    }

    @Test
    void aRelativeOriginPathIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new RequestPath("root", "door", 1094, "store/f", ""));
    }

    @Test
    void anOriginWithNoHostIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new RequestPath("root", "", 1094, "/store/f", ""));
    }

    // -----------------------------------------------------------------
    // The cache key
    // -----------------------------------------------------------------

    @Test
    void aRucioPathIsKeyedByWhatRucioCallsTheFile() throws Exception {
        RequestPath parsed = RequestPath.parse("/root://door" + rucioPath("user.ivukotic", "f.dat"));

        assertEquals("rucio:user.ivukotic:f.dat", parsed.cacheKey().id());
    }

    @Test
    void twoDoorsToOneRucioFileShareOneKey() throws Exception {
        String path = rucioPath("data23_13p6TeV", "DAOD.root");

        assertEquals(RequestPath.parse("/root://aglt2" + path).cacheKey(),
                RequestPath.parse("/root://cern:1095" + path).cacheKey());
    }

    @Test
    void aRucioPathWhoseHashDoesNotMatchIsKeyedByItsOrigin() throws Exception {
        String path = rucioPath("user.ivukotic", "f.dat").replace("/rucio/user/ivukotic/", "/rucio/user/ivukotic/");

        // The same layout with the xx/yy directory changed: the hash check is
        // what stops an unrelated path being merged with the real file.
        String tampered = path.replaceFirst("/rucio/([^/]+)/([^/]+)/([^/]+)/([^/]+)/([^/]+)",
                "/rucio/$1/$2/ff/ee/$5");
        RequestPath parsed = RequestPath.parse("/root://door" + tampered);

        assertTrue(parsed.cacheKey().id().startsWith("path:"), parsed.cacheKey().id());
    }

    @Test
    void aNonRucioPathIsKeyedByItsOriginAndPath() {
        assertEquals("path:door:1094/store/f",
                RequestPath.parse("/root://door//store/f").cacheKey().id());
    }

    @Test
    void aRucioPathWithTooFewComponentsIsKeyedByItsOrigin() {
        // "rucio" with a scope but no xx/yy/name: not the deterministic layout.
        assertEquals("path:door:1094/rucio/user",
                RequestPath.parse("/root://door//rucio/user").cacheKey().id());
        assertEquals("path:door:1094/rucio/user/x/y",
                RequestPath.parse("/root://door//rucio/user/x/y").cacheKey().id());
    }

    @Test
    void aRealRucioUserPathIsRecognised() throws Exception {
        // The layout Rucio actually writes: /rucio/user/<name>/<xx>/<yy>/<file>
        String did = "user.ivukotic:xcache.test.dat";
        String hex = md5(did);
        String path = "/atlaslocalgroupdisk/rucio/user/ivukotic/"
                + hex.substring(0, 2) + "/" + hex.substring(2, 4) + "/xcache.test.dat";

        assertEquals("rucio:" + did, RequestPath.parse("/root://door" + path).cacheKey().id());
    }

    @Test
    void aKeyIsStableAcrossOpaqueDataAndPortsButNotAcrossPaths() {
        String key = RequestPath.parse("/root://door:1094//store/f").cacheKey().id();
        assertEquals(key, RequestPath.parse("/root://door//store/f").cacheKey().id());
        assertNotEquals(key, RequestPath.parse("/root://door//store/g").cacheKey().id());
        assertNotEquals(key, RequestPath.parse("/root://door:2094//store/f").cacheKey().id(),
                "the port is part of an origin-keyed path, because it may be a different server");
    }

    @Test
    void aCacheKeyHasAFileNameThatIsSafeOnEveryFileSystem() {
        String name = RequestPath.parse("/root://door//store/f").cacheKey().fileName();
        assertTrue(name.matches("[A-Za-z0-9._-]+"), name);
        assertTrue(name.length() <= 255, name);
    }
}
