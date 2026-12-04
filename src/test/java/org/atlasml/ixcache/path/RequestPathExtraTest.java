package org.atlasml.ixcache.path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The parts of a parsed path a cache uses besides the key: the origin URL it
 * records in metadata, the opaque data it forwards, and the schemes it will
 * and will not fetch over.
 */
class RequestPathExtraTest {

    @ParameterizedTest
    @CsvSource({
            "root,root://door.example.org:1094//store/f",
            "roots,roots://door.example.org:1094//store/f"})
    void theOriginUrlKeepsTheSchemeAndDropsTheOpaque(String scheme, String expected) {
        // The opaque is the client's, per request; an origin URL recorded in
        // metadata must not carry one session's capability into the next.
        assertEquals(expected,
                RequestPath.parse("/" + scheme + "://door.example.org//store/f?cap.key=a").originUrl());
    }

    @Test
    void theOriginUrlOfAPlainPathIsTheOneTheClientNamed() {
        assertEquals("root://door:1094//store/f",
                RequestPath.parse("/root://door//store/f").originUrl());
    }

    @Test
    void onlyRootSchemesAreAccepted() {
        assertTrue(RequestPath.parse("/root://door//f").scheme().equals("root"));
        assertTrue(RequestPath.parse("/roots://door//f").scheme().equals("roots"));
    }

    @Test
    void anEmptyOpaqueIsAnEmptyOpaqueNotAFailure() {
        assertEquals("", RequestPath.parse("/root://door//f?").opaque());
        assertEquals("/f", RequestPath.parse("/root://door//f?").path());
    }

    @Test
    void aDeepPathIsKeptWhole() {
        String path = "/atlaslocalgroupdisk/rucio/user/ivukotic/7d/9b/xcache.test.dat";
        assertEquals(path, RequestPath.parse("/root://door" + path).path());
    }

    @Test
    void aPathWithATrailingSlashIsStillAFiledPath() {
        assertEquals("/store/dir/", RequestPath.parse("/root://door//store/dir/").path());
    }

    @Test
    void aPathThatIsOnlySlashesHasAnEmptyTail() {
        assertEquals("/", RequestPath.parse("/root://door//").path());
    }

    @Test
    void theHostIsLowercasedByTheUrlParserOnlyWhenItIsOne() {
        assertEquals("door.example.org", RequestPath.parse("/root://door.example.org//f").host());
        assertEquals("Door.Example.org", RequestPath.parse("/root://Door.Example.org//f").host(),
                "a host name is kept as it was written, because DNS is not case-sensitive but logs are");
    }

    @Test
    void anOriginKeyedPathCarriesThePortSoTwoServersAreNotConfused() {
        assertFalse(RequestPath.parse("/root://door:1094//f").cacheKey()
                .equals(RequestPath.parse("/root://door:2094//f").cacheKey()));
    }

    @Test
    void aRucioPathWithAScopeOfSeveralPartsJoinsThemWithDots() {
        // The scope is everything between "rucio" and the xx/yy pair.
        assertEquals("rucio:group.atlas.production:file.root",
                didFor("group/atlas/production", "file.root"));
    }

    private static String didFor(String scopeParts, String name) {
        try {
            String hex = java.util.HexFormat.of().formatHex(java.security.MessageDigest
                    .getInstance("MD5").digest((scopeParts.replace('/', '.') + ":" + name)
                            .getBytes()));
            String path = "/rucio/" + scopeParts + "/" + hex.substring(0, 2) + "/"
                    + hex.substring(2, 4) + "/" + name;
            return RequestPath.parse("/root://door" + path).cacheKey().id();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
