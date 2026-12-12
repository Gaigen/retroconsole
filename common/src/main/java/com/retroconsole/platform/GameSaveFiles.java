package com.retroconsole.platform;

import com.retroconsole.network.RetroGameSaves;
import com.retroconsole.network.RetroGameSaves.Action;
import com.retroconsole.network.RetroGameSaves.Kind;
import com.retroconsole.network.RetroGameSaves.Status;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Reversible file moves for the saves managed by RetroConsole. */
public final class GameSaveFiles {
    private GameSaveFiles() {}

    public static RetroGameSaves access(RetroGameSaves.Request request, Path romPath, PlayerPaths paths, boolean inUse)
            throws IOException {
        Status status = inUse ? Status.IN_USE : Status.READY;
        if (!inUse) {
            for (Kind kind : Kind.values()) {
                if (!recoverSwap(resolve(kind, paths, romPath, request.romId()))) status = Status.CONFLICT;
            }
        }
        if (status == Status.READY && request.action() != Action.LIST) {
            Path file = resolve(request.kind(), paths, romPath, request.romId());
            Path archive = archive(file);
            if (request.action() == Action.SWAP) {
                status = swap(file, archive);
            } else {
                boolean archiveActive = request.action() == Action.ARCHIVE;
                status = archiveActive ? move(file, archive) : move(archive, file);
            }
        }

        List<RetroGameSaves.File> files = new ArrayList<>();
        for (Kind kind : Kind.values()) {
            Path file = resolve(kind, paths, romPath, request.romId());
            files.add(new RetroGameSaves.File(kind, modified(file), modified(archive(file))));
        }
        return new RetroGameSaves(request.requestId(), status, List.copyOf(files));
    }

    private static Path resolve(Kind kind, PlayerPaths paths, Path romPath, String romId) {
        return switch (kind) {
            case BATTERY -> SaveFiles.batterySavePath(paths, romPath);
            case MANUAL -> SaveFiles.saveStatePath(paths, romPath, 0);
            case AUTO -> SaveFiles.autoStatePath(paths, romId);
        };
    }

    private static Path archive(Path file) {
        return file.resolveSibling(file.getFileName() + ".retroconsole-archived");
    }

    private static Path pendingSwap(Path file) {
        return file.resolveSibling(file.getFileName() + ".retroconsole-swap");
    }

    private static Status move(Path source, Path target) throws IOException {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) return Status.CONFLICT;
        try {
            Files.move(source, target);
            return Status.UPDATED;
        } catch (FileAlreadyExistsException ex) {
            return Status.CONFLICT;
        }
    }

    private static Status swap(Path active, Path archive) throws IOException {
        if (!Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) return Status.CONFLICT;
        Path pending = pendingSwap(active);
        if (move(active, pending) != Status.UPDATED) return Status.CONFLICT;
        try {
            if (move(archive, active) != Status.UPDATED) return Status.CONFLICT;
            return move(pending, archive);
        } finally {
            recoverSwap(active);
        }
    }

    /** Resume an interrupted swap while keeping every existing file. */
    private static boolean recoverSwap(Path active) throws IOException {
        Path pending = pendingSwap(active);
        if (!Files.exists(pending, LinkOption.NOFOLLOW_LINKS)) return true;
        if (!Files.exists(active, LinkOption.NOFOLLOW_LINKS)) return move(pending, active) == Status.UPDATED;
        return move(pending, archive(active)) == Status.UPDATED;
    }

    private static long modified(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return 0;
        return Math.max(1, Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis());
    }
}
