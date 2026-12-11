package com.retroconsole.phonegames;

import com.retroconsole.library.RomLibrary;
import com.retroconsole.platform.OsUtil;
import com.retroconsole.platform.RetroConsolePaths;

import java.nio.file.Files;
import java.nio.file.Path;

final class LocalLibrary {
    private static final String CORE = "snes9x_libretro";

    private LocalLibrary() {}

    static Path corePath(RomLibrary.Core core) {
        if (!CORE.equalsIgnoreCase(core.id()) || !(OsUtil.isLinux() || OsUtil.isWindows())) return null;
        Path path = RetroConsolePaths.coresDir().resolve(core.id() + "." + OsUtil.nativeLibExt());
        return Files.isRegularFile(path) ? path : null;
    }
}
