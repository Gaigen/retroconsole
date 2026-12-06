package com.retroconsole.network;

import com.retroconsole.network.codec.StreamCodec;
import io.netty.buffer.ByteBuf;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;

/** Full-resolution frames for viewers that advertise JPEG support. */
public final class JpegVideo {
    private static final int MAX_BYTES = 900 * 1024;
    private static final int MAX_DIM = 4096;
    public static final StreamCodec<ByteBuf, RetroFramePacket> STREAM_CODEC = RetroFramePacket.streamCodec(MAX_BYTES);

    private JpegVideo() {}

    public static final class Encoder implements AutoCloseable {
        private final TurboJpeg.Encoder turbo = TurboJpeg.encoder(MAX_BYTES);
        private SoftwareEncoder software;

        public RetroFramePacket encode(UUID console, int[] argb, int width, int height, int quality) {
            if (!validDimensions(width, height) || argb.length < width * height) return null;
            byte[] bytes;
            if (turbo != null) {
                bytes = turbo.encode(argb, width, height, quality);
            } else {
                if (software == null) software = new SoftwareEncoder();
                bytes = software.encode(argb, width, height, quality);
            }
            return bytes == null ? null : new RetroFramePacket(console, width, height, bytes);
        }

        @Override public void close() {
            if (turbo != null) turbo.close();
            if (software != null) software.writer.dispose();
        }
    }

    private static final class SoftwareEncoder {
        private final ImageWriter writer = ImageIO.getImageWritersByFormatName("JPEG").next();
        private final ImageWriteParam parameters = writer.getDefaultWriteParam();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 * 1024);
        private BufferedImage image;

        private SoftwareEncoder() {
            parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        }

        private byte[] encode(int[] argb, int width, int height, int quality) {
            if (image == null || image.getWidth() != width || image.getHeight() != height) {
                image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            }
            int[] rgb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
            System.arraycopy(argb, 0, rgb, 0, width * height);
            parameters.setCompressionQuality(quality / 100f);
            bytes.reset();
            try (var stream = new MemoryCacheImageOutputStream(bytes)) {
                writer.setOutput(stream);
                writer.write(null, new IIOImage(image, null, null), parameters);
            } catch (IOException e) {
                return null;
            } finally {
                writer.setOutput(null);
            }
            return bytes.size() <= MAX_BYTES ? bytes.toByteArray() : null;
        }
    }

    public static int[] decode(RetroFramePacket frame) {
        int width = frame.width();
        int height = frame.height();
        byte[] bytes = frame.compressedFrame();
        if (!validDimensions(width, height) || bytes.length == 0 || bytes.length > MAX_BYTES) return null;
        if (TurboJpeg.available()) return TurboJpeg.decode(bytes, width, height);

        var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(stream, true, true);
            if (reader.getWidth(0) != width || reader.getHeight(0) != height) return null;
            var parameters = reader.getDefaultReadParam();
            var image = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
            parameters.setDestination(image);
            reader.read(0, parameters);
            byte[] bgr = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
            int[] abgr = new int[width * height];
            for (int i = 0, j = 0; i < abgr.length; i++, j += 3) {
                abgr[i] = 0xFF000000 | ((bgr[j] & 0xFF) << 16) | ((bgr[j + 1] & 0xFF) << 8) | (bgr[j + 2] & 0xFF);
            }
            return abgr;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        } finally {
            reader.dispose();
        }
    }

    private static boolean validDimensions(int width, int height) {
        return width > 0 && height > 0 && width <= MAX_DIM && height <= MAX_DIM;
    }
}
