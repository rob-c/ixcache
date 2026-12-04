package org.atlasml.ixcache.origin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import io.netty.buffer.ByteBuf;
import org.atlasml.ixcache.cache.Range;
import org.dcache.xrootd.protocol.XrootdProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The native origin client's own encoders: a 24-byte header (stream id,
 * request id, sixteen parameter bytes, data length) and its payload. These are
 * the bytes JRoot replaces, so pinning them is what makes a side-by-side
 * comparison of the two clients fair.
 */
class RequestsWireTest {

    private static byte[] bytes(ByteBuf buffer) {
        byte[] out = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), out);
        return out;
    }

    private static int u16(byte[] frame, int at) {
        return ((frame[at] & 0xFF) << 8) | (frame[at + 1] & 0xFF);
    }

    private static int i32(byte[] frame, int at) {
        return ((frame[at] & 0xFF) << 24) | ((frame[at + 1] & 0xFF) << 16)
                | ((frame[at + 2] & 0xFF) << 8) | (frame[at + 3] & 0xFF);
    }

    private static long i64(byte[] frame, int at) {
        long value = 0;
        for (int i = at; i < at + 8; i++) {
            value = (value << 8) | (frame[i] & 0xFFL);
        }
        return value;
    }

    private static String text(byte[] frame, int from) {
        return new String(frame, from, frame.length - from, StandardCharsets.UTF_8);
    }

    private static String slice(byte[] frame, int from, int length) {
        return new String(frame, from, length, StandardCharsets.UTF_8);
    }

    @Test
    void aProtocolRequestCarriesNoTlsAndNoSecurityWish() {
        byte[] frame = bytes(Requests.protocol());

        assertEquals(XrootdProtocol.kXR_protocol, u16(frame, 2));
        assertEquals(XrootdProtocol.PROTOCOL_VERSION, i32(frame, 4), "the version asked for");
        assertEquals(0, frame[8] & 0xFF, "no TLS, no security requirements wanted");
        assertEquals(0, i32(frame, 20), "and no payload");
    }

    @ParameterizedTest
    @CsvSource({"ixcache,ixcache", "a,a", "verylongname,verylong", "u,u", "'ab cd',ab cd"})
    void aLoginNameIsCutToEightBytesAndPadded(String user, String expected) {
        byte[] frame = bytes(Requests.login(user, 4242));

        assertEquals(XrootdProtocol.kXR_login, u16(frame, 2));
        assertEquals(4242, i32(frame, 4), "pid");
        assertEquals(expected, slice(frame, 8, 8).replace("\0", ""),
                "the name field is eight bytes, whatever the name was");
        assertTrue(text(frame, 24).startsWith("xrd.appname="), text(frame, 24));
    }

    @Test
    void theLoginCapverAsksForNoAsynchronousMessages() {
        byte[] frame = bytes(Requests.login("ixcache", 1));
        assertEquals(XrootdProtocol.kXR_ver005, frame[18] & 0xFF,
                "capver sits after the two ability bytes");
    }

    @Test
    void aUnixAuthNamesItsUserAndGroupInOneStep() {
        byte[] frame = bytes(Requests.unixAuth("rcurrie", "atlas"));

        assertEquals(XrootdProtocol.kXR_auth, u16(frame, 2));
        assertEquals("unix", slice(frame, 16, 4), "the credential type follows twelve reserved bytes");
        assertEquals("unix\0rcurrie atlas\0", text(frame, 24));
    }

    @Test
    void anOpenAsksForReadOnlyAndForTheStat() {
        byte[] frame = bytes(Requests.open("/store/f?cap.key=a"));

        assertEquals(XrootdProtocol.kXR_open, u16(frame, 2));
        assertEquals(XrootdProtocol.kXR_open_read | XrootdProtocol.kXR_retstat, u16(frame, 6),
                "read-only, and the file's stat in the reply");
        assertEquals("/store/f?cap.key=a", text(frame, 24),
                "the opaque data travels in the path, which is how a capability reaches a data server");
    }

    @Test
    void aStatNamingAFileCarriesNoHandle() {
        byte[] frame = bytes(Requests.stat("/store/f"));

        assertEquals(XrootdProtocol.kXR_stat, u16(frame, 2));
        assertEquals(0, i32(frame, 16), "fhandle is zero when there is no handle");
        assertEquals("/store/f", text(frame, 24));
    }

    @Test
    void aReadPutsItsHandleOffsetAndLengthInOrder() {
        byte[] frame = bytes(Requests.read(0x0A0B0C0D, 0x0102030405060708L, 0x11223344));

        assertEquals(XrootdProtocol.kXR_read, u16(frame, 2));
        assertEquals(0x0A0B0C0D, i32(frame, 4), "fhandle first");
        assertEquals(0x0102030405060708L, i64(frame, 8), "then the offset");
        assertEquals(0x11223344, i32(frame, 16), "then the length");
        assertEquals(0, i32(frame, 20), "a read has no payload");
    }

    @Test
    void aVectorListsHandleLengthOffsetPerElement() {
        byte[] frame = bytes(Requests.readv(7, List.of(
                new Range(100, 20), new Range(4096, 512))));

        assertEquals(XrootdProtocol.kXR_readv, u16(frame, 2));
        assertEquals(32, i32(frame, 20), "sixteen bytes per element");
        assertEquals(7, i32(frame, 24), "fhandle");
        assertEquals(20, i32(frame, 28), "rlen before roffset");
        assertEquals(100, i64(frame, 32), "roffset");
        assertEquals(7, i32(frame, 40));
        assertEquals(512, i32(frame, 44));
        assertEquals(4096, i64(frame, 48));
    }

    @Test
    void aCloseNamesOnlyItsHandle() {
        byte[] frame = bytes(Requests.close(3));

        assertEquals(XrootdProtocol.kXR_close, u16(frame, 2));
        assertEquals(3, i32(frame, 4));
        assertEquals(0, i32(frame, 20));
    }

    @ParameterizedTest
    @CsvSource({"1,1", "0,0", "255,255"})
    void aHandleIsFourBytesOfTheValueItWasGiven(int handle, int expected) {
        assertEquals(expected, i32(bytes(Requests.read(handle, 0, 1)), 4));
    }

    @Test
    void everyEncoderLeavesTheStreamIdForTheConnectionToSet() {
        // The stream id is assigned when the request goes out, so an encoder
        // that wrote one would be wrong every time it was retried.
        for (ByteBuf frame : List.of(Requests.protocol(), Requests.login("u", 1),
                Requests.open("/f"), Requests.stat("/f"), Requests.read(1, 0, 1),
                Requests.close(1))) {
            assertEquals(0, u16(bytes(frame), 0));
        }
    }

    @Test
    void theVectorLimitsAreTheOnesTheServerAdvertises() {
        assertEquals(1024, Requests.READV_IOV_MAX);
        assertEquals(2097136, Requests.READV_IOR_MAX);
    }
}
