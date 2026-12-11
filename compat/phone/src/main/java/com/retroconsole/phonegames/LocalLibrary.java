package com.retroconsole.phonegames;

import com.retroconsole.library.RomLibrary;
import com.retroconsole.platform.OsUtil;
import com.retroconsole.platform.RetroConsolePaths;

import java.nio.file.Files;
import java.nio.file.Path;

final class LocalLibrary {
    private LocalLibrary() {}

    static Path corePath(RomLibrary.Core core) {
        Path path = RetroConsolePaths.coresDir().resolve(core.id() + "." + OsUtil.nativeLibExt());
        return Files.isRegularFile(path) ? path : null;
    }
}
