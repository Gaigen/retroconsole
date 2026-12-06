package com.retroconsole.bridge;

import java.nio.file.Path;

final class CoreConfigFiles {
    private CoreConfigFiles() {}

    static Path forCore(Path directory, Path corePath) {
        if (directory == null) return null;
        return directory.resolve(stem(corePath) + ".json");
    }

    static String stem(Path path) {
        String name = path.getFileName().toString();
        int extension = name.lastIndexOf('.');
        return extension > 0 ? name.substring(0, extension) : name;
    }

    static Path forGame(Path directory, Path corePath, Path romPath, String extension) {
        if (romPath == null) return null;
        String coreId = stem(corePath);
        if (coreId.equals(".") || coreId.equals("..")) return null;
        return directory.resolve(coreId).resolve(stem(romPath) + extension);
    }

}
