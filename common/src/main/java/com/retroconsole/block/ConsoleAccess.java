package com.retroconsole.block;

import net.minecraft.nbt.CompoundTag;

import java.util.Optional;

/** Per-block permissions using IDs from the server's ROM and core catalog. */
public record ConsoleAccess(String folder, String rom, String core) {
    public static final ConsoleAccess OPEN = new ConsoleAccess("", "", "");

    public static Optional<ConsoleAccess> parse(String folder, String rom, String core) {
        try {
            var access = new ConsoleAccess(relativeId(folder, true), relativeId(rom, false), relativeId(core, false));
            if (access.core().contains("/") || !access.rom().isEmpty() && !access.allowsRom(access.rom())) {
                return Optional.empty();
            }
            return Optional.of(access);
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    /** Normalize separators without accepting absolute paths, traversal, or partial folder prefixes. */
    private static String relativeId(String input, boolean folder) {
        String result = input.replace('\\', '/').strip();
        if (folder && result.endsWith("/") && !result.equals("/")) {
            result = result.substring(0, result.length() - 1);
        }
        if (result.isEmpty()) return "";
        if (result.indexOf(':') >= 0 || result.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid catalog ID");
        }
        for (String part : result.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IllegalArgumentException("Invalid catalog path");
            }
        }
        return result;
    }

    public boolean restricted() {
        return !folder.isEmpty() || !rom.isEmpty() || !core.isEmpty();
    }

    public boolean restrictsRoms() {
        return !folder.isEmpty() || !rom.isEmpty();
    }

    public boolean allowsRom(String id) {
        if (!restrictsRoms()) return true;
        try {
            String path = relativeId(id, false);
            return (rom.isEmpty() || rom.equals(path)) && allowsFolder(path);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public boolean allowsFolder(String path) {
        return folder.isEmpty() || path.startsWith(folder + "/");
    }

    public boolean allowsCore(String id) {
        return core.isEmpty() || core.equals(id);
    }

    public boolean allows(String coreId, String romId) {
        return allowsCore(coreId) && allowsRom(romId);
    }

    public void save(CompoundTag tag) {
        if (!restricted()) return;
        var access = new CompoundTag();
        access.putString("Folder", folder);
        access.putString("Game", rom);
        access.putString("Core", core);
        tag.put("ConsoleAccess", access);
    }

    public static ConsoleAccess load(CompoundTag tag) {
        var access = tag.getCompound("ConsoleAccess");
        return parse(access.getString("Folder"), access.getString("Game"), access.getString("Core"))
                .orElse(OPEN);
    }
}
