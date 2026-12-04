package org.atlasml.ixcache.origin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import io.netty.buffer.ByteBuf;
import org.atlasml.ixcache.cache.Range;
import org.dcache.xrootd.protocol.XrootdProtocol;
import org.junit.jupiter.api.Test;

/** The parts of the native encoder that only show up at the limits. */
class RequestsExtrasTest {

    private static byte[] bytes(ByteBuf buffer) {
        byte[] out = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), out);
        return out;
    }

    private static int i32(byte[] frame, int at) {
        return ((frame[at] & 0xFF) << 24) | ((frame[at + 1] & 0xFF) << 16)
                | ((frame[at + 2] & 0xFF) << 8) | (frame[at + 3] & 0xFF);
    }

    @Test
    void aFullVectorIsEncodedWhole() {
        List<Range> ranges = new java.util.ArrayList<>();
        for (int i = 0; i < Requests.READV_IOV_MAX; i++) {
            ranges.add(new Range(i * 8L, 8));
        }
        byte[] frame = bytes(Requests.readv(1, ranges));

        assertEquals(16 * Requests.READV_IOV_MAX, i32(frame, 20), "sixteen bytes per element");
        assertEquals(24 + 16 * Requests.READV_IOV_MAX, frame.length);
    }

    @Test
    void anEmptyVectorIsAnEmptyRequestRatherThanAFailure() {
        byte[] frame = bytes(Requests.readv(1, List.of()));
        assertEquals(0, i32(frame, 20));
        assertEquals(24, frame.length, "just the header");
    }

    @Test
    void aReadLongerThanTheElementCapIsStillEncodedAsAsked() {
        // The split is the caller's business; the encoder writes what it is told.
        byte[] frame = bytes(Requests.read(1, 0, Requests.READV_IOR_MAX));
        assertEquals(Requests.READV_IOR_MAX, i32(frame, 16));
    }

    @Test
    void aPathWithAnOpaqueTravelsAsOneString() {
        byte[] frame = bytes(Requests.open("/store/f?cap.key=a&cap.sym=AQE="));
        String payload = new String(frame, 24, frame.length - 24, java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("/store/f?cap.key=a&cap.sym=AQE=", payload);
    }

    @Test
    void aUnixAuthNamesTheSameUserAndGroupWhenItIsOne() {
        byte[] frame = bytes(Requests.unixAuth("atlas", "atlas"));
        String payload = new String(frame, 24, frame.length - 24, java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("unix\u0000atlas atlas\u0000", payload);
    }

    @Test
    void theRequestIdsAreTheProtocolsOwn() {
        assertEquals(XrootdProtocol.kXR_open,
                ((bytes(Requests.open("/f"))[2] & 0xFF) << 8) | (bytes(Requests.open("/f"))[3] & 0xFF));
        assertTrue(Requests.READV_IOR_MAX < Requests.READV_IOV_MAX * 4096L,
                "an element cap and an element-count cap bound the same request");
    }
}
