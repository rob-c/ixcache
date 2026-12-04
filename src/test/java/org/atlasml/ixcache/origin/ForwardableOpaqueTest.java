package org.atlasml.ixcache.origin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the cache passes on from a client's opaque data.
 *
 * <p>Two things must not go: the client's own {@code xrdcl.*} hints, which
 * describe a session the cache is not, and the retry hints a previous cache
 * wrote. Everything else is the site's {— a capability, an authorisation
 * token, an archive member — and must reach the origin or the read is refused
 * or the wrong bytes come back.
 */
class ForwardableOpaqueTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "cap.key=abc",
            "authz=Bearer%20xyz",
            "oss.asize=1024",
            "mgm.replicaindex=1&cap.sym=AQE=",
            "xrdcl.unzip=member.root",
            "a=1&cap.key=b&c=3"})
    void whatTheSiteNeedsIsForwarded(String opaque) {
        assertEquals(opaque, OriginBackend.forwardable(opaque), opaque);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "xrdcl.requuid=abc",
            "tried=door1,triedrc=EID",
            "xrd.wantprot=gsi&tried=door1",
            "xrdcl.requuid=x&xrdcl.tried=1"})
    void whatDescribesTheClientIsDropped(String opaque) {
        String forwarded = OriginBackend.forwardable(opaque);
        assertEquals("", forwarded, opaque);
    }

    @Test
    void anArchiveMemberRequestReachesTheOrigin() {
        // The reference cache forwards this one; without it a member read
        // gets the whole archive back and the client sees a broken zip.
        assertEquals("xrdcl.unzip=member.root",
                OriginBackend.forwardable("xrdcl.unzip=member.root&xrdcl.requuid=x"),
                "the member, without the client's requuid");
    }

    @Test
    void theSiteFieldsSurviveAlongsideTheOnesThatAreDropped() {
        assertEquals("cap.key=abc&mgm.id=7",
                OriginBackend.forwardable("cap.key=abc&xrdcl.requuid=x&mgm.id=7&tried=d"));
    }

    @Test
    void nothingIsNothing() {
        assertEquals("", OriginBackend.forwardable(null));
        assertEquals("", OriginBackend.forwardable(""));
    }

    @ParameterizedTest
    @CsvSource({"'&&', ''", "'cap.key=a&&mgm.id=7', 'cap.key=a&mgm.id=7'"})
    void emptyPairsAreDroppedRatherThanForwardedAsSeparators(String opaque, String expected) {
        assertEquals(expected, OriginBackend.forwardable(opaque));
    }

    @Test
    void aBareKeyWithNoValueIsKept() {
        assertEquals("cached", OriginBackend.forwardable("cached"));
    }

    @Test
    void aKeyThatMerelyStartsWithTheLettersIsNotADroppedKey() {
        assertEquals("xrdclx=1", OriginBackend.forwardable("xrdclx=1"),
                "only the prefix with its dot is the client's own namespace");
        assertEquals("xrd2=1", OriginBackend.forwardable("xrd2=1"));
    }

    @Test
    void joiningTwoOpaqueStringsKeepsBoth() {
        assertEquals("a=1&b=2", OriginBackend.joinCgi("a=1", "b=2"));
        assertEquals("a=1", OriginBackend.joinCgi("a=1", ""));
        assertEquals("b=2", OriginBackend.joinCgi("", "b=2"));
        assertEquals("", OriginBackend.joinCgi("", ""));
        assertEquals("a=1", OriginBackend.joinCgi("a=1", null));
        assertEquals("b=2", OriginBackend.joinCgi(null, "b=2"));
    }
}
