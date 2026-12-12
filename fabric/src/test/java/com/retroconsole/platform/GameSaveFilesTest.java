package com.retroconsole.platform;

import com.retroconsole.network.RetroGameSaves;
import com.retroconsole.network.RetroGameSaves.Action;
import com.retroconsole.network.RetroGameSaves.Kind;
import com.retroconsole.network.RetroGameSaves.Status;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class GameSaveFilesTest {
    @TempDir Path directory;

    @Test
    void archiveRestoreAndSwapPreserveBothCopies() throws Exception {
        var paths = new PlayerPaths(UUID.randomUUID(), directory, directory, directory);
        Path rom = directory.resolve("example.nes");
        Path save = SaveFiles.autoStatePath(paths, "nes/example.nes");
        Path archive = save.resolveSibling(save.getFileName() + ".retroconsole-archived");
        Files.createDirectories(save.getParent());
        Files.writeString(save, "original");

        assertEquals(Status.IN_USE, access(Action.ARCHIVE, rom, paths, true));
        assertFalse(Files.exists(archive));
        assertEquals(Status.UPDATED, access(Action.ARCHIVE, rom, paths, false));
        assertEquals("original", Files.readString(archive));
        assertFalse(Files.exists(save));
        Files.writeString(save, "new save");

        assertEquals(Status.CONFLICT, access(Action.RESTORE, rom, paths, false));
        assertEquals("new save", Files.readString(save));
        assertEquals(Status.UPDATED, access(Action.SWAP, rom, paths, false));
        assertEquals("original", Files.readString(save));
        assertEquals("new save", Files.readString(archive));
    }

    @Test
    void recoversAnInterruptedSwapAfterActivatingTheArchive() throws Exception {
        var paths = new PlayerPaths(UUID.randomUUID(), directory, directory, directory);
        Path rom = directory.resolve("example.nes");
        Path save = SaveFiles.autoStatePath(paths, "nes/example.nes");
        Path pending = save.resolveSibling(save.getFileName() + ".retroconsole-swap");
        Path archive = save.resolveSibling(save.getFileName() + ".retroconsole-archived");
        Files.createDirectories(save.getParent());
        Files.writeString(save, "restored archive");
        Files.writeString(pending, "previous active");

        assertEquals(Status.READY, access(Action.LIST, rom, paths, false));
        assertEquals("restored archive", Files.readString(save));
        assertEquals("previous active", Files.readString(archive));
        assertFalse(Files.exists(pending));
    }

    private static Status access(Action action, Path rom, PlayerPaths paths, boolean running) throws Exception {
        var request = new RetroGameSaves.Request(BlockPos.ZERO, 1, "nes/example.nes", Kind.AUTO, action);
        return GameSaveFiles.access(request, rom, paths, running).status();
    }
}
