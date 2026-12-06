package com.retroconsole.library;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RomLibraryTest {
    private static final int SECTOR_SIZE = 2048;

    @TempDir Path directory;

    @Test
    void identifiesPs2DiscFromItsBootFile() throws IOException {
        assertTrue(RomLibrary.isPs2Iso(writeDisc("game.ISO", "BOOT2 = cdrom0:\\SLUS_214.89;1\r\n")));
        assertFalse(RomLibrary.isPs2Iso(writeDisc("ps1.iso", "BOOT = cdrom:\\SLUS_000.01;1\r\n")));
        assertFalse(RomLibrary.isPs2Iso(writeDisc("unknown.iso", "COMMENT = BOOT2\r\n")));
    }

    @Test
    void truncatedImagesAreNotClassifiedAsPs2() throws IOException {
        byte[] image = new byte[16 * SECTOR_SIZE + 6];
        image[16 * SECTOR_SIZE] = 1;
        System.arraycopy("CD001".getBytes(StandardCharsets.US_ASCII), 0, image, 16 * SECTOR_SIZE + 1, 5);
        Path truncated = Files.write(directory.resolve("truncated.iso"), image);
        assertFalse(RomLibrary.isPs2Iso(truncated));
    }

    private Path writeDisc(String name, String bootConfig) throws IOException {
        var image = ByteBuffer.allocate(20 * SECTOR_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        int descriptor = 16 * SECTOR_SIZE;
        int directoryRecord = 18 * SECTOR_SIZE;
        byte[] fileName = "SYSTEM.CNF;1".getBytes(StandardCharsets.US_ASCII);
        byte[] config = bootConfig.getBytes(StandardCharsets.US_ASCII);
        image.put(descriptor, (byte) 1);
        image.put(descriptor + 1, "CD001".getBytes(StandardCharsets.US_ASCII));
        image.putInt(descriptor + 158, 18);
        image.putInt(descriptor + 166, SECTOR_SIZE);
        image.put(directoryRecord, (byte) (34 + fileName.length));
        image.putInt(directoryRecord + 2, 19);
        image.putInt(directoryRecord + 10, config.length);
        image.put(directoryRecord + 32, (byte) fileName.length);
        image.put(directoryRecord + 33, fileName);
        image.put(19 * SECTOR_SIZE, config);
        return Files.write(directory.resolve(name), image.array());
    }
}
