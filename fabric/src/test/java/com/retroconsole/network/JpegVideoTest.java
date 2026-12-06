package com.retroconsole.network;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JpegVideoTest {
    @Test
    void preservesChannelOrderWhenEncoderIsReused() {
        UUID console = UUID.randomUUID();
        int[] pixels = new int[64 * 32];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = i % 64 < 32 ? 0xFFFF0000 : 0xFF0000FF;
        }
        try (var encoder = new JpegVideo.Encoder()) {
            assertColors(encoder.encode(console, pixels, 64, 32, 90));
            assertColors(encoder.encode(console, pixels, 64, 32, 80));
        }
    }

    @Test
    void rejectsMismatchedDimensionsAndInvalidJpeg() {
        UUID console = UUID.randomUUID();
        try (var encoder = new JpegVideo.Encoder()) {
            var frame = encoder.encode(console, new int[64 * 32], 64, 32, 90);
            assertNotNull(frame);
            assertNull(JpegVideo.decode(new RetroFramePacket(console, 32, 64, frame.compressedFrame())));
        }
        assertNull(JpegVideo.decode(new RetroFramePacket(console, 64, 32, new byte[] {1, 2, 3})));
    }

    private static void assertColors(RetroFramePacket frame) {
        assertNotNull(frame);
        int[] decoded = JpegVideo.decode(frame);
        assertNotNull(decoded);
        assertTrue((decoded[8] & 0xFF) >= 245);
        assertTrue(((decoded[8] >>> 16) & 0xFF) < 10);
        assertTrue(((decoded[48] >>> 16) & 0xFF) >= 245);
        assertTrue((decoded[48] & 0xFF) < 10);
    }
}
