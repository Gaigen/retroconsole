package com.retroconsole.platform;

import com.retroconsole.block.ConsoleAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single source of truth for every filesystem location the mod touches:
 * cores, ROMs, system files, saves, and the per-platform subfolders
 * (for example {@code system/pcsx2/bios}).
 *
 * <p>The roots come from {@link RetroPaths}, which is the only place a loader
 * API (NeoForge {@code FMLPaths}, Fabric {@code FabricLoader}) is consulted.
 * Other parts of the mod (CoreManager, ServerConsoles, client GUI) must not
 * resolve paths themselves — go through {@link #coresDir()},
 * {@link #romsDir()}, etc., so the filesystem layout lives in exactly one
 * place.
 *
 * <p><b>Why no eager creation in {@code RetroConsole}?</b> The configured
 * paths are not readable until the config has been loaded. We resolve paths
 * lazily on first access, after which the result is cached — the directory
 * will exist by the time any caller actually opens a file. The loader calls
 * {@link #ensureAllExist()} on a setup event to warm everything up.
 */
public final class RetroConsolePaths {
    private static final Logger LOGGER = LoggerFactory.getLogger("RetroConsolePaths");

    private RetroConsolePaths() {}

    // ----- Per-folder accessors (lazy, cached) ----------------------------

    private static final Map<String, Path> CACHE = new ConcurrentHashMap<>();

    /** Default roms/ subfolders for built-in systems; created at startup. */
    private static final List<String> DEFAULT_ROM_FOLDERS = List.of(
            "nes", "snes", "gb", "gba", "genesis", "sms",
            "ps1", "ps2", "psp", "dreamcast", "segacd", "saturn");

    public static Path coresDir() {
        return ensureDir("cores", RetroPaths.get().coresDir());
    }

    public static Path coreOptionsDir() {
        return RetroPaths.get().resolve("config/retroconsole/core-options");
    }

    public static Path coreLifecycleLog() {
        return RetroPaths.get().resolve("logs/retroconsole-core-lifecycle.log");
    }

    public static Path romsDir() {
        return ensureDir("roms", RetroPaths.get().romsDir());
    }

    public static Path systemDir() {
        return ensureDir("system", RetroPaths.get().systemDir());
    }

    public static Path saveDir() {
        return ensureDir("saves", RetroPaths.get().saveDir());
    }

    /**
     * Resolve a catalog {@code romId} (path relative to {@link #romsDir()}) to a file.
     * Rejects path traversal ({@code ..}) and paths that escape the roms root.
     */
    public static Optional<Path> resolveRomFile(String romId) {
        if (romId == null || romId.isBlank()) {
            return Optional.empty();
        }
        Path romsRoot = romsDir().toAbsolutePath().normalize();
        Path resolved = romsRoot.resolve(romId.replace('\\', '/')).normalize();
        if (!resolved.startsWith(romsRoot)) {
            LOGGER.warn("Rejected romId outside roms dir: {}", romId);
            return Optional.empty();
        }
        if (!Files.isRegularFile(resolved)) {
            return Optional.empty();
        }
        return Optional.of(resolved);
    }

    public static boolean matchesAccess(ConsoleAccess access, String romId) {
        if (!access.restrictsRoms()) return true;
        if (!access.allowsRom(romId)) return false;
        try {
            Path root = romsDir().toRealPath();
            Path file = resolveRomFile(romId).orElseThrow().toRealPath();
            return file.startsWith(root) && access.allowsFolder(root.relativize(file).toString().replace('\\', '/'));
        } catch (IOException | NoSuchElementException | IllegalArgumentException invalid) {
            return false;
        }
    }

    public static boolean isCatalogFolder(String folder) {
        if (folder.isEmpty()) return true;
        try {
            Path root = romsDir().toRealPath();
            Path directory = root.resolve(folder).toRealPath();
            return directory.startsWith(root) && Files.isDirectory(directory);
        } catch (IOException | IllegalArgumentException invalid) {
            return false;
        }
    }

    /** Console card art in the menu: config/retroconsole/art/{folder}.png */
    public static Path artDir() {
        return ensureDir("art", RetroPaths.get().artDir());
    }

    /** Per-player saves and server stats: saves/players/{uuid}/ */
    public static Path playersSaveDir() {
        Path p = saveDir().resolve("players").toAbsolutePath().normalize();
        try {
            Files.createDirectories(p);
        } catch (Exception ex) {
            LOGGER.error("Failed to create players save directory at {}: {}", p, ex.getMessage());
        }
        return p;
    }

    /** PCSX2 needs its BIOS under {@code system/pcsx2/bios} — see
     *  {@link Pcsx2BiosResolver}.
     *  <p>Note: this key is intentionally NOT prefixed with the system path —
     *  it resolves under {@link #systemDir()} so we end up with
     *  {@code <gameDir>/system/pcsx2/bios}. */
    public static Path pcsx2BiosDir() {
        // Resolution goes through systemDir() first so the cache key includes
        // the full path of the parent. Computing the join here would also work,
        // but doing it this way keeps the cache keys consistent with
        // coresDir()/romsDir()/etc., which cache the *full* path.
        Path parent = systemDir();
        Path p = parent.resolve("pcsx2").resolve("bios").toAbsolutePath().normalize();
        try {
            Files.createDirectories(p);
        } catch (Exception ex) {
            LOGGER.error("Failed to create pcsx2/bios directory at {}: {}", p, ex.getMessage());
        }
        return p;
    }

    /**
     * LRPS2 stores PS2 memory cards here (NOT in {@link #saveDir()}).
     * @see <a href="https://docs.libretro.com/library/lrps2/">LRPS2 Directories</a>
     */
    public static Path pcsx2MemcardsDir() {
        Path p = systemDir().resolve("pcsx2").resolve("memcards")
                .toAbsolutePath().normalize();
        try {
            Files.createDirectories(p);
        } catch (Exception ex) {
            LOGGER.error("Failed to create pcsx2/memcards directory at {}: {}", p, ex.getMessage());
        }
        return p;
    }

    /** Flycast BIOS / shared VMU files (when per-game VMUs are disabled). */
    public static Path dreamcastDir() {
        Path p = systemDir().resolve("dc").toAbsolutePath().normalize();
        try {
            Files.createDirectories(p);
        } catch (Exception ex) {
            LOGGER.error("Failed to create Dreamcast system directory at {}: {}", p, ex.getMessage());
        }
        return p;
    }

    /**
     * Shared Citra system dumps (aes_keys, Mii data, shared font, etc.).
     * Seeded into per-player {@code saves/players/{uuid}/Citra/} on 3DS load.
     * Do not put {@code nand/data} or player {@code sdmc} saves here.
     */
    public static Path citraSharedDir() {
        Path p = systemDir().resolve("citra").toAbsolutePath().normalize();
        try {
            Files.createDirectories(p);
        } catch (Exception ex) {
            LOGGER.error("Failed to create citra shared directory at {}: {}", p, ex.getMessage());
        }
        return p;
    }

    /** One-shot: make sure every RetroConsole-controlled directory exists. */
    public static void ensureAllExist() {
        coresDir();
        romsDir();
        artDir();
        systemDir();
        saveDir();
        playersSaveDir();
        ensureDefaultRomFolders();
        pcsx2BiosDir();
        pcsx2MemcardsDir();
        dreamcastDir();
        citraSharedDir();
        logPathsSummary();
    }

    private static void ensureDefaultRomFolders() {
        Path roms = romsDir();
        for (String folder : DEFAULT_ROM_FOLDERS) {
            Path p = roms.resolve(folder).toAbsolutePath().normalize();
            if (!p.startsWith(roms.toAbsolutePath().normalize())) continue;
            try {
                Files.createDirectories(p);
            } catch (Exception ex) {
                LOGGER.warn("Failed to create roms/{}: {}", folder, ex.getMessage());
            }
        }
    }

    /** Print a one-line summary of the resolved paths. */
    public static void logPathsSummary() {
        try {
            LOGGER.info("RetroConsole paths (game dir {}):", RetroPaths.get().gameDir());
            LOGGER.info("  cores      -> {}", coresDir().toAbsolutePath().normalize());
            LOGGER.info("  roms       -> {}", romsDir().toAbsolutePath().normalize());
            LOGGER.info("  art        -> {}", artDir().toAbsolutePath().normalize());
            LOGGER.info("  system     -> {}", systemDir().toAbsolutePath().normalize());
            LOGGER.info("  saves      -> {}", saveDir().toAbsolutePath().normalize());
            LOGGER.info("  players    -> {} (per-player saves + playstats)", playersSaveDir().toAbsolutePath().normalize());
            LOGGER.info("  pcsx2/bios -> {}", pcsx2BiosDir().toAbsolutePath().normalize());
            LOGGER.info("  pcsx2/mcd  -> {} (PS2 memory cards)", pcsx2MemcardsDir().toAbsolutePath().normalize());
            LOGGER.info("  dc/        -> {} (Dreamcast BIOS / shared VMU)", dreamcastDir().toAbsolutePath().normalize());
            LOGGER.info("  citra/     -> {} (shared 3DS system dumps; seeded per player)", citraSharedDir().toAbsolutePath().normalize());
        } catch (Exception ex) {
            LOGGER.warn("Could not log RetroConsole paths yet: {}", ex.getMessage());
        }
    }

    // ----- helpers --------------------------------------------------------

    /** Ensure {@code dir} exists. Cached by absolute path, so we hit the
     *  filesystem at most once per directory per session. */
    private static Path ensureDir(String label, Path dir) {
        Path p = dir.toAbsolutePath().normalize();
        return CACHE.computeIfAbsent(p.toString(), key -> {
            try {
                Files.createDirectories(p);
            } catch (Exception ex) {
                LOGGER.error("Failed to create {} directory at {}: {}",
                        label, p, ex.getMessage());
            }
            return p;
        });
    }
}
