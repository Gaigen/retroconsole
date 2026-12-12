package com.retroconsole.platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class SuyuProfile {
    public static final String OPTION = "retroconsole_suyu_profile";
    public static final String EXTERNAL = "default";
    public static final String RETROCONSOLE = "retroconsole";
    public static final String FIRMWARE = "nand/system/Contents/registered/";
    public static final String MII_DATABASE = "nand/system/save/8000000000000030/MiiDatabase.dat";

    private SuyuProfile() {}

    public static Path userDirectory(Path systemDir) {
        return systemDir.resolve("suyu/user");
    }

    public static String defaultChoice(Path systemDir) {
        if (systemDir == null) return EXTERNAL;
        if (hasNand(userDirectory(systemDir))) return RETROCONSOLE;

        Path portable = ProcessHandle.current().info().command()
                .map(command -> Path.of(command).toAbsolutePath().resolveSibling("user"))
                .orElse(null);
        if (portable != null && Files.isDirectory(portable)) {
            return hasNand(portable) ? EXTERNAL : RETROCONSOLE;
        }
        String appData = System.getenv("APPDATA");
        return appData != null && !appData.isBlank() && hasNand(Path.of(appData).resolve("suyu"))
                ? EXTERNAL : RETROCONSOLE;
    }

    private static boolean hasNand(Path user) {
        return hasEntries(user.resolve(FIRMWARE)) || hasEntries(user.resolve("nand/system/save"))
                || hasEntries(user.resolve("nand/user/save"));
    }

    private static boolean hasEntries(Path directory) {
        try (var entries = Files.newDirectoryStream(directory)) {
            return entries.iterator().hasNext();
        } catch (IOException ignored) {
            return false;
        }
    }
}
