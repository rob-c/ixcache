package org.atlasml.ixcache.origin.jroot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.NoSuchFileException;

import io.github.robc.jroot.XrdConnectionException;
import io.github.robc.jroot.XrdProtocolException;
import io.github.robc.jroot.XrdServerException;
import org.dcache.xrootd.core.XrootdException;
import org.dcache.xrootd.protocol.XrootdProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * How the rebased origin client's failures reach the front end. Both libraries
 * number the protocol's errors the same way, so an origin's refusal can keep
 * its code; what cannot keep its identity is the exception <em>type</em>, and
 * the front end switches on that.
 */
class JrootBackendMappingTest {

    @Test
    void aMissingFileBecomesTheJdkExceptionTheFrontEndMaps() {
        Throwable mapped = JrootBackend.map(
                new XrdServerException(XrootdProtocol.kXR_NotFound, "no such file"), "/store/f");

        assertInstanceOf(NoSuchFileException.class, mapped);
        assertTrue(mapped.getMessage().contains("/store/f"), mapped.getMessage());
    }

    @ParameterizedTest
    @ValueSource(ints = {XrootdProtocol.kXR_NotAuthorized, XrootdProtocol.kXR_IOError,
            XrootdProtocol.kXR_ServerError, XrootdProtocol.kXR_Overloaded,
            XrootdProtocol.kXR_ArgInvalid, XrootdProtocol.kXR_FSError})
    void everyOtherRefusalKeepsItsCode(int code) {
        Throwable mapped = JrootBackend.map(new XrdServerException(code, "refused"), "detail");

        XrootdException xrootd = assertInstanceOf(XrootdException.class, mapped);
        assertEquals(code, xrootd.getError(),
                "the origin's code reaches the client, not a generic kXR_IOError");
    }

    @Test
    void aLostConnectionIsAnIoFailure() {
        Throwable mapped = JrootBackend.map(
                new XrdConnectionException("the connection ended"), "detail");

        assertInstanceOf(java.io.IOException.class, mapped);
        assertTrue(!(mapped instanceof XrootdException),
                "a link failure is not a server refusal and must not be mistaken for one");
    }

    @Test
    void anythingElseBecomesAnIoErrorAtTheOrigin() {
        Throwable mapped = JrootBackend.map(new XrdProtocolException("garbled"), "detail");

        XrootdException xrootd = assertInstanceOf(XrootdException.class, mapped);
        assertEquals(XrootdProtocol.kXR_IOError, xrootd.getError());
    }

    @Test
    void theServersOwnMessageIsKept() {
        Throwable mapped = JrootBackend.map(
                new XrdServerException(XrootdProtocol.kXR_IOError, "disk on fire"), "at /store/f");
        assertTrue(mapped.getMessage().contains("/store/f"), mapped.getMessage());
    }

    @Test
    void aNotFoundThatIsAlsoANoReplicasCodeIsStillAMissingFile() {
        Throwable mapped = JrootBackend.map(
                new XrdServerException(XrootdProtocol.kXR_noReplicas, "none"), "/store/f");
        assertInstanceOf(NoSuchFileException.class, mapped,
                "kXR_noReplicas means the file is nowhere, which is what kXR_NotFound means to a client");
    }

    @Test
    void theMappingDoesNotWrapAnExceptionThatIsAlreadyTheRightShape() {
        XrdServerException failure = new XrdServerException(XrootdProtocol.kXR_Overloaded, "busy");
        Throwable mapped = JrootBackend.map(failure, "detail");
        assertTrue(mapped != failure, "a different library's type has to be translated");
        assertSame(XrootdException.class, mapped.getClass());
    }
}
