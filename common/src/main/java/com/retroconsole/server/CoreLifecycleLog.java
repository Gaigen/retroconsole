package com.retroconsole.server;

import com.retroconsole.platform.RetroConsolePaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.UUID;

/** Written by the lifecycle worker before entering native calls that can terminate the JVM. */
record CoreLifecycleLog(UUID consoleId, String core, String rom) {
    private static final Logger LOGGER = LoggerFactory.getLogger("RetroConsole-Lifecycle");
    private static final long MAX_BYTES = 1024 * 1024;
    private static final long PID = ProcessHandle.current().pid();

    void record(String phase) {
        record(phase, "");
    }

    void failure(String phase, Throwable error) {
        record(phase, " error=" + clean(error.toString()));
    }

    private void record(String phase, String detail) {
        try {
            Path file = RetroConsolePaths.coreLifecycleLog();
            Files.createDirectories(file.getParent());
            if (Files.exists(file) && Files.size(file) >= MAX_BYTES) {
                Files.move(file, file.resolveSibling(file.getFileName() + ".1"), StandardCopyOption.REPLACE_EXISTING);
            }
            Files.writeString(file, Instant.now() + " pid=" + PID + " console=" + consoleId
                            + " " + phase + " core=" + clean(core) + " rom=" + clean(rom) + detail + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException ex) {
            LOGGER.debug("Unable to write emulation lifecycle log", ex);
        }
    }

    private static String clean(String value) {
        return value.replace('\n', ' ').replace('\r', ' ');
    }
}
