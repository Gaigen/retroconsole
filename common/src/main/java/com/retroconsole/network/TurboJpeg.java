package com.retroconsole.network;

import com.retroconsole.platform.OsUtil;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.LongByReference;
import com.sun.jna.ptr.PointerByReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteOrder;

/** JNA binding for TurboJPEG 3 on 64-bit little-endian platforms. */
final class TurboJpeg {
    private static final Logger LOGGER = LoggerFactory.getLogger(TurboJpeg.class);

    // Enum values from turbojpeg.h.
    private static final int INIT_COMPRESS = 0;
    private static final int INIT_DECOMPRESS = 1;
    private static final int STOP_ON_WARNING = 0;
    private static final int NO_REALLOC = 2;
    private static final int QUALITY = 3;
    private static final int SUBSAMPLING = 4;
    private static final int JPEG_WIDTH = 5;
    private static final int JPEG_HEIGHT = 6;
    private static final int MAX_PIXELS = 24;
    private static final int BGRX = 3;
    private static final int RGBA = 7;
    private static final int SUBSAMPLE_420 = 2;

    public interface Bridge extends Library {
        Pointer tj3Init(int operation);
        void tj3Destroy(Pointer handle);
        int tj3Set(Pointer handle, int parameter, int value);
        int tj3Get(Pointer handle, int parameter);
        int tj3Compress8(Pointer handle, int[] pixels, int width, int pitch, int height, int format,
                         PointerByReference jpeg, LongByReference length);
        int tj3DecompressHeader(Pointer handle, byte[] jpeg, long length);
        int tj3Decompress8(Pointer handle, byte[] jpeg, long length, int[] pixels, int pitch, int format);
    }

    private static final Bridge BRIDGE = load();

    private TurboJpeg() {}

    private static Bridge load() {
        if (Native.SIZE_T_SIZE != Long.BYTES || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN) return null;
        try {
            var file = Native.extractFromResourcePath("/natives/libturbojpeg." + OsUtil.nativeLibExt(),
                    TurboJpeg.class.getClassLoader());
            Bridge bridge = Native.load(file.getAbsolutePath(), Bridge.class);
            LOGGER.info("TurboJPEG is available for remote video");
            return bridge;
        } catch (IOException | LinkageError e) {
            return null;
        }
    }

    static Encoder encoder(int maxBytes) {
        if (BRIDGE == null) return null;
        Pointer handle = BRIDGE.tj3Init(INIT_COMPRESS);
        if (handle == null) return null;
        if (BRIDGE.tj3Set(handle, NO_REALLOC, 1) != 0
                || BRIDGE.tj3Set(handle, SUBSAMPLING, SUBSAMPLE_420) != 0) {
            BRIDGE.tj3Destroy(handle);
            return null;
        }
        return new Encoder(handle, maxBytes);
    }

    static final class Encoder implements AutoCloseable {
        private final Pointer handle;
        private final Memory output;
        private final PointerByReference outputPointer;
        private final LongByReference length = new LongByReference();
        private int currentQuality;

        private Encoder(Pointer handle, int maxBytes) {
            this.handle = handle;
            output = new Memory(maxBytes);
            outputPointer = new PointerByReference(output);
        }

        byte[] encode(int[] argb, int width, int height, int quality) {
            if (quality != currentQuality) {
                if (BRIDGE.tj3Set(handle, QUALITY, quality) != 0) return null;
                currentQuality = quality;
            }
            length.setValue(output.size());
            if (BRIDGE.tj3Compress8(handle, argb, width, width * Integer.BYTES, height,
                    BGRX, outputPointer, length) != 0) return null;
            long size = length.getValue();
            return size > 0 && size <= output.size() ? output.getByteArray(0, (int) size) : null;
        }

        @Override public void close() {
            BRIDGE.tj3Destroy(handle);
            output.close();
        }
    }

    static boolean available() {
        return BRIDGE != null;
    }

    static int[] decode(byte[] jpeg, int width, int height) {
        Pointer handle = BRIDGE.tj3Init(INIT_DECOMPRESS);
        if (handle == null) return null;
        try {
            if (BRIDGE.tj3Set(handle, STOP_ON_WARNING, 1) != 0
                    || BRIDGE.tj3Set(handle, MAX_PIXELS, width * height) != 0
                    || BRIDGE.tj3DecompressHeader(handle, jpeg, jpeg.length) != 0
                    || BRIDGE.tj3Get(handle, JPEG_WIDTH) != width || BRIDGE.tj3Get(handle, JPEG_HEIGHT) != height) {
                return null;
            }
            int[] abgr = new int[width * height];
            return BRIDGE.tj3Decompress8(handle, jpeg, jpeg.length, abgr,
                    width * Integer.BYTES, RGBA) == 0 ? abgr : null;
        } finally {
            BRIDGE.tj3Destroy(handle);
        }
    }
}
