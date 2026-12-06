package com.retroconsole.bridge;

import com.retroconsole.config.CoreOptionView;
import com.retroconsole.platform.RetroConsolePaths;
import com.retroconsole.platform.SuyuProfile;

import java.io.IOException;
import java.nio.file.Path;

/** Reuses the live menu's validation and overrides for the last declared options. */
public final class CachedCoreSettings {
    private final CoreOptions options;
    private final CoreControllerPorts ports;

    public CachedCoreSettings(Path corePath, Path romPath, boolean controllerPorts) throws IOException {
        Path directory = RetroConsolePaths.coreOptionsDir();
        if (controllerPorts) {
            options = null;
            ports = new CoreControllerPorts(directory, corePath, new RetroArchRemap(directory, corePath, romPath).config);
            ports.readCatalog();
        } else {
            ports = null;
            options = new CoreOptions(directory, corePath, romPath);
            if (options.defaultValue(SuyuProfile.OPTION) != null) {
                options.setSuyuSystemDirectory(RetroConsolePaths.systemDir());
            }
            options.readCatalog();
        }
    }

    public CoreOptionView.Page menu(String query, int page, String key, CoreOptionView.Filter filter)
            throws IOException {
        return ports != null ? ports.menu(key) : options.menu(query, page, key, filter);
    }

    public boolean save(String key, String value, boolean reset) throws IOException {
        return ports != null ? ports.save(key, value, reset) : options.save(key, value, reset);
    }
}
