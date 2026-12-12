package com.retroconsole.library;

import com.retroconsole.network.RetroLibraryPacket;
import com.retroconsole.platform.RetroConsolePaths;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/** Library: scans cores and games, filters junk, detects systems. */
public final class RomLibrary {

    private static final Pattern PS_DISC_BOOT = Pattern.compile("(?im)^\\h*(BOOT2|BOOT)\\h*=\\h*cdrom0?:");

    public static Path coresDir() { return RetroConsolePaths.coresDir(); }
    public static Path romsDir()  { return RetroConsolePaths.romsDir(); }

    private static Path sniffCache() {
        return RetroConsolePaths.systemDir().resolve("systems.v3.cache");
    }

    private static final List<String> ROM_EXTS = List.of(
            ".nes", ".gb", ".gbc", ".gba", ".sfc", ".smc", ".gen", ".md", ".sms", ".gg",
            ".zip", ".bin", ".cue", ".iso", ".chd", ".cdi", ".gdi", ".cso",
            ".nds", ".dsi", ".ids",
            ".3ds", ".3dsx", ".cci", ".cxi", ".app", ".axf", ".elf",
            ".n64", ".z64", ".v64", ".wbfs", ".wad", ".pbp", ".mdf", ".pk4");
    /** In subfolders accept any file except known junk extensions. */
    private static final List<String> IGNORE_EXTS = List.of(".txt", ".png", ".jpg", ".jpeg",
            ".pdf", ".sav", ".srm", ".state", ".cfg", ".json", ".dat", ".xml");

    public record Core(String id, GameSystem system, String displayName) {}
    public record Rom(String id, Path path, String ext, long size,
                      GameSystem system, String displayName, boolean misplaced) {}

    public final List<Core> cores = new ArrayList<>();
    public final List<Rom> roms = new ArrayList<>();
    private final Properties sniffCache = new Properties();

    public void scan() {
        GameSystem.reload();          // reload systems.json and reset folder-derived systems
        cores.clear();
        roms.clear();
        scanCores();
        scanRoms();
    }

    private void scanCores() {
        try (var stream = Files.newDirectoryStream(ensureDir(coresDir()))) {
            for (Path p : stream) {
                String name = p.getFileName().toString();
                if (name.startsWith(".")) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".so") && !lower.endsWith(".dll") && !lower.endsWith(".dylib")) continue;
                String id = name.substring(0, name.lastIndexOf('.'));
                if (id.startsWith("lib") && !id.contains("libretro")) continue;
                GameSystem sys = GameSystem.byCore(id);
                String pretty = sys == GameSystem.OTHER ? id
                        : sys.fullName + " · " + id.replace("_libretro", "");
                cores.add(new Core(id, sys, pretty));
                if (sys != GameSystem.OTHER)
                    ensureDir(romsDir().resolve(sys.folder));
            }
        } catch (IOException ignored) {}
        cores.sort(Comparator.comparing(c -> c.displayName, String.CASE_INSENSITIVE_ORDER));
    }

    private void scanRoms() {
        List<Path> files = new ArrayList<>();
        Path romsRoot = romsDir();
        scanDoom3(romsRoot);
        scanRpgMaker(romsRoot);
        try (Stream<Path> s = Files.walk(ensureDir(romsRoot), 2)) {
            s.filter(Files::isRegularFile).forEach(files::add);
        } catch (IOException ignored) {}

        Set<String> tracks = new HashSet<>();
        for (Path p : files) {
            String lower = p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (lower.endsWith(".cue") || lower.endsWith(".gdi"))
                tracks.addAll(referencedFiles(p));
        }

        Set<String> knownExts = new HashSet<>(ROM_EXTS);
        for (GameSystem s : GameSystem.all()) knownExts.addAll(s.exts);

        loadProps(sniffCache, sniffCache());
        for (Path p : files) {
            String name = p.getFileName().toString();
            String lower = name.toLowerCase(Locale.ROOT);
            if (name.startsWith(".") || lower.startsWith("flycast_cue_")) continue;
            if (tracks.contains(lower)) continue;
            String ext = extOf(lower);
            boolean inSubfolder = !p.getParent().equals(romsRoot);
            // root: known extensions only; subfolder: anything except junk
            if (inSubfolder ? IGNORE_EXTS.contains(ext) : !knownExts.contains(ext)) continue;

            long size = 0;
            try { size = Files.size(p); } catch (IOException ignored) {}

            GameSystem byFolder = inSubfolder
                    ? GameSystem.forFolder(p.getParent().getFileName().toString()) : null;
            GameSystem detected = detect(p, ext, size);
            GameSystem sys = byFolder != null ? byFolder
                    : detected != null ? detected : GameSystem.OTHER;
            boolean misplaced = byFolder != null && detected != null
                    && detected != GameSystem.OTHER && detected != byFolder;

            roms.add(new Rom(romsRoot.relativize(p).toString().replace('\\', '/'),
                    p, ext, size, sys, stripExt(name), misplaced));
        }
        saveProps(sniffCache, sniffCache(), "system sniff cache");
        roms.sort((a, b) -> a.displayName().compareToIgnoreCase(b.displayName()));
    }

    /**
     * Doom 3 layout is {@code roms/doom3/<gamedir>/ *.pk4} — one level deeper than the
     * generic walk (depth 2) reaches, and boom3 wants the pk4 path rather than the folder.
     * Every game dir becomes a single library entry.
     */
    private void scanDoom3(Path romsRoot) {
        GameSystem d3 = GameSystem.byId("DOOM3");
        if (d3 == null) return;
        Path root = romsRoot.resolve(d3.folder);
        if (!Files.isDirectory(root)) return;
        try (var dirs = Files.newDirectoryStream(root)) {
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir)) continue;
                Path pk4 = pickDoom3Pak(dir);
                if (pk4 == null) continue;
                String folder = dir.getFileName().toString().toLowerCase(Locale.ROOT);
                String display = switch (folder) {
                    case "base", "demo" -> "Doom 3";
                    case "d3xp" -> "Doom 3: Resurrection of Evil";
                    default -> "Doom 3 · " + dir.getFileName();
                };
                long size = 0;
                try { size = Files.size(pk4); } catch (IOException ignored) {}
                roms.add(new Rom(romsRoot.relativize(pk4).toString().replace('\\', '/'),
                        pk4, ".pk4", size, d3, display, false));
            }
        } catch (IOException ignored) {}
    }

    /** Retail base/ -> pak000.pk4, demo-only install -> demo00.pk4, otherwise the first pak. */
    private static Path pickDoom3Pak(Path dir) {
        for (String name : List.of("pak000.pk4", "demo00.pk4")) {
            Path p = dir.resolve(name);
            if (Files.isRegularFile(p)) return p;
        }
        Path first = null;
        try (var paks = Files.newDirectoryStream(dir, "*.pk4")) {
            for (Path p : paks) {
                if (!Files.isRegularFile(p)) continue;
                if (first == null || p.getFileName().toString().compareToIgnoreCase(
                        first.getFileName().toString()) < 0) first = p;
            }
        } catch (IOException ignored) {}
        return first;
    }

    /**
     * RPG Maker layout is {@code roms/rpgmaker/<gamedir>/Game.ini} — one level deeper
     * than the depth-2 walk reaches. mkxp-z mounts the directory of whatever file it
     * is handed, so the entry is the descriptor file and each game folder becomes
     * exactly one selectable library entry (no digging for the .ini).
     */
    private void scanRpgMaker(Path romsRoot) {
        GameSystem rpg = GameSystem.byId("RPGMAKER");
        if (rpg == null) return;
        Path root = romsRoot.resolve(rpg.folder);
        if (!Files.isDirectory(root)) return;
        try (var dirs = Files.newDirectoryStream(root)) {
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir)) continue;
                Path entry = pickRpgMakerEntry(dir);
                if (entry == null) continue;
                long size = 0;
                try { size = Files.size(entry); } catch (IOException ignored) {}
                String display = rpgMakerTitle(entry).orElse(dir.getFileName().toString());
                roms.add(new Rom(romsRoot.relativize(entry).toString().replace('\\', '/'),
                        entry, extOf(entry.getFileName().toString().toLowerCase(Locale.ROOT)),
                        size, rpg, display, false));
            }
        } catch (IOException ignored) {}
    }

    /** mkxp-z content: Game.ini (XP/VX/VX Ace), mkxp.json, a project marker, or an archive. */
    private static Path pickRpgMakerEntry(Path dir) {
        for (String name : List.of("Game.ini", "mkxp.json")) {
            Path p = dir.resolve(name);
            if (Files.isRegularFile(p)) return p;
        }
        for (String glob : List.of("*.rxproj", "*.rvproj", "*.rvproj2", "*.mkxpz")) {
            try (var hits = Files.newDirectoryStream(dir, glob)) {
                for (Path p : hits) if (Files.isRegularFile(p)) return p;
            } catch (IOException ignored) {}
        }
        return null;
    }

    /** {@code Title=} from Game.ini is the game's real name — nicer than the folder. */
    private static Optional<String> rpgMakerTitle(Path entry) {
        if (!entry.getFileName().toString().equalsIgnoreCase("Game.ini")) return Optional.empty();
        try {
            String text = new String(Files.readAllBytes(entry), StandardCharsets.UTF_8);
            for (String raw : text.split("\\R")) {
                String line = raw.strip();
                if (line.regionMatches(true, 0, "Title=", 0, 6)) {
                    String title = line.substring(6).strip();
                    if (!title.isEmpty()) return Optional.of(title);
                }
            }
        } catch (Exception ignored) {}
        return Optional.empty();
    }

    private GameSystem detect(Path file, String ext, long size) {
        GameSystem byExt = GameSystem.byExt(ext);
        if (byExt != null) return byExt;

        if (ext.equals(".zip")) {
            try (ZipFile zf = new ZipFile(file.toFile())) {
                var entries = zf.entries();
                while (entries.hasMoreElements()) {
                    String n = entries.nextElement().getName().toLowerCase(Locale.ROOT);
                    int dot = n.lastIndexOf('.');
                    GameSystem s = dot >= 0 ? GameSystem.byExt(n.substring(dot)) : null;
                    if (s != null) return s;
                }
            } catch (Exception ignored) {}
            return GameSystem.OTHER;
        }

        if (ext.equals(".nds") || ext.equals(".dsi") || ext.equals(".ids")) {
            GameSystem s = sniffNds(file);
            if (s != null) return s;
        }

        if (!ext.equals(".iso") && !ext.equals(".cue") && !ext.equals(".bin") && !ext.equals(".chd"))
            return GameSystem.OTHER;

        String cacheKey = file.getFileName() + "|" + size;
        GameSystem cached = GameSystem.byId(sniffCache.getProperty(cacheKey));
        if (cached != null) return cached;

        GameSystem sys = null;
        if (ext.equals(".chd")) {
            sys = sniffChd(file);
        } else if (ext.equals(".iso")) {
            sys = GameSystem.byId(sniffIso(file));
        }
        if (sys == null || sys == GameSystem.OTHER) {
            Path target = ext.equals(".cue") ? firstDataTrackOf(file) : file;
            GameSystem byScan = sniff(target, size);
            if (byScan != GameSystem.OTHER) sys = byScan;
        }
        if (sys == null) sys = GameSystem.OTHER;
        sniffCache.setProperty(cacheKey, sys.id);
        return sys;
    }

    public static boolean isPs2Iso(Path file) {
        return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".iso")
                && "PS2".equals(sniffIso(file));
    }

    /** ISO9660 layout: locate SYSTEM.CNF / PSP_GAME by LBA. */
    private static String sniffIso(Path iso) {
        try (SeekableByteChannel ch = Files.newByteChannel(iso)) {
            ByteBuffer pvd = readAt(ch, 0x8000, 2048);
            if (pvd == null || pvd.limit() < 170 || pvd.get(0) != 1
                    || !ascii(pvd, 1, 5).equals("CD001")) return null;
            pvd.order(ByteOrder.LITTLE_ENDIAN);
            long rootLba = Integer.toUnsignedLong(pvd.getInt(158));
            int rootLen  = pvd.getInt(166);
            ByteBuffer dir = readAt(ch, rootLba * 2048, Math.min(rootLen, 32 * 2048));
            if (dir == null) return null;
            dir.order(ByteOrder.LITTLE_ENDIAN);
            int pos = 0;
            while (pos < dir.limit() - 34) {
                int len = dir.get(pos) & 0xFF;
                if (len == 0) { pos = (pos / 2048 + 1) * 2048; continue; }
                if (len < 34 || len > dir.limit() - pos) return null;
                int nameLen = dir.get(pos + 32) & 0xFF;
                if (nameLen > len - 33) return null;
                String name = ascii(dir, pos + 33, nameLen);
                if (name.equals("PSP_GAME")) return "PSP";
                if (name.equals("SYSTEM.CNF") || name.startsWith("SYSTEM.CNF;")) {
                    long lba = Integer.toUnsignedLong(dir.getInt(pos + 2));
                    int cnfLen = dir.getInt(pos + 10);
                    ByteBuffer cnf = readAt(ch, lba * 2048, Math.min(cnfLen, 2048));
                    if (cnf != null) {
                        var boot = PS_DISC_BOOT.matcher(ascii(cnf, 0, cnf.limit()));
                        if (boot.find()) return boot.group(1).equalsIgnoreCase("BOOT2") ? "PS2" : "PS1";
                    }
                }
                pos += len;
            }
        } catch (IOException ignored) {}
        return null;
    }

    /** .chd: compressed data but readable metadata — GD-ROM tag means Dreamcast. */
    private static GameSystem sniffChd(Path file) {
        try (SeekableByteChannel ch = Files.newByteChannel(file)) {
            ByteBuffer head = readAt(ch, 0, 124);
            if (head == null || head.limit() < 48 || !ascii(head, 0, 8).equals("MComprHD"))
                return GameSystem.OTHER;
            int version = head.getInt(12);
            long metaOff = version >= 5 ? head.getLong(40) : version == 4 ? head.getLong(36) : 0;
            int guard = 0;
            while (metaOff > 0 && guard++ < 64) {
                ByteBuffer m = readAt(ch, metaOff, 16);
                if (m == null || m.limit() < 16) break;
                String tag = ascii(m, 0, 4);
                if (tag.equals("CHGT") || tag.equals("CHGD")) return GameSystem.byId("DREAMCAST");
                metaOff = m.getLong(8);
            }
        } catch (IOException ignored) {}
        return GameSystem.OTHER;
    }

    /** Magic strings in the first 16 MiB (for .bin/.cue and as fallback). */
    private static GameSystem sniff(Path file, long fullSize) {
        if (file == null) return GameSystem.OTHER;
        try (SeekableByteChannel ch = Files.newByteChannel(file)) {
            ByteBuffer buf = ByteBuffer.allocate(16 * 1024 * 1024);
            ch.read(buf);
            String s = new String(buf.array(), 0, buf.position(), StandardCharsets.ISO_8859_1);
            if (s.contains("SEGA SEGAKATANA"))  return GameSystem.byId("DREAMCAST");
            if (s.contains("SEGADISCSYSTEM"))   return GameSystem.byId("SEGACD");
            if (s.contains("SEGA SEGASATURN"))  return GameSystem.byId("SATURN");
            if (s.contains("PSP_GAME") || s.contains("UMD_DATA")) return GameSystem.byId("PSP");
            if (s.contains("BOOT2"))            return GameSystem.byId("PS2");
            if (s.contains("BOOT = cdrom") || s.contains("PLAYSTATION")) return GameSystem.byId("PS1");
            if (s.contains("Sony Computer Entertainment"))
                return GameSystem.byId(fullSize > 800L * 1024 * 1024 ? "PS2" : "PS1");
        } catch (IOException ignored) {}
        return GameSystem.OTHER;
    }

    private static List<String[]> tracksOf(Path playlist) {
        List<String[]> out = new ArrayList<>();
        boolean gdi = playlist.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gdi");
        try {
            for (String raw : Files.readAllLines(playlist, StandardCharsets.ISO_8859_1)) {
                String line = raw.trim();
                if (gdi) {
                    String[] tok = line.split("\\s+");
                    if (tok.length >= 5)
                        out.add(new String[]{tok[4].replace("\"", ""),
                                "4".equals(tok[2]) ? "data" : "audio"});
                } else {
                    String upper = line.toUpperCase(Locale.ROOT);
                    int q1 = line.indexOf('"'), q2 = line.lastIndexOf('"');
                    if (upper.startsWith("FILE") && q2 > q1)
                        out.add(new String[]{line.substring(q1 + 1, q2), "audio"});
                    else if (upper.startsWith("TRACK") && upper.contains("MODE") && !out.isEmpty())
                        out.get(out.size() - 1)[1] = "data";
                }
            }
        } catch (IOException ignored) {}
        return out;
    }

    private static Set<String> referencedFiles(Path playlist) {
        Set<String> s = new HashSet<>();
        for (String[] t : tracksOf(playlist)) s.add(t[0].toLowerCase(Locale.ROOT));
        return s;
    }

    private static Path firstDataTrackOf(Path cue) {
        List<String[]> tracks = tracksOf(cue);
        for (String[] t : tracks)
            if ("data".equals(t[1])) {
                Path p = cue.getParent().resolve(t[0]);
                if (Files.exists(p)) return p;
            }
        return tracks.isEmpty() ? null : cue.getParent().resolve(tracks.get(0)[0]);
    }

    private static ByteBuffer readAt(SeekableByteChannel ch, long pos, int len) throws IOException {
        if (pos < 0 || pos >= ch.size()) return null;
        len = (int) Math.min(len, ch.size() - pos);
        if (len <= 0) return null;
        ByteBuffer buf = ByteBuffer.allocate(len);
        ch.position(pos);
        while (buf.hasRemaining() && ch.read(buf) > 0) {}
        buf.flip();
        return buf;
    }

    private static String ascii(ByteBuffer b, int off, int len) {
        byte[] d = new byte[len];
        for (int i = 0; i < len; i++) d[i] = b.get(off + i);
        return new String(d, StandardCharsets.US_ASCII);
    }

    /** Populate catalog from S2C packet (multiplayer / dedicated server). */
    public void loadFromNetwork(RetroLibraryPacket pkt) {
        GameSystem.applyServerCatalog(pkt.systems());
        cores.clear();
        roms.clear();
        for (RetroLibraryPacket.CoreEntry c : pkt.cores()) {
            GameSystem sys = GameSystem.byId(c.systemId());
            if (sys == null) sys = GameSystem.OTHER;
            cores.add(new Core(c.id(), sys, c.displayName()));
        }
        for (RetroLibraryPacket.RomEntry r : pkt.roms()) {
            GameSystem sys = GameSystem.byId(r.systemId());
            if (sys == null) sys = GameSystem.OTHER;
            roms.add(new Rom(r.id(), null, r.ext(), r.size(), sys, r.displayName(), r.misplaced()));
        }
        cores.sort(Comparator.comparing(c -> c.displayName, String.CASE_INSENSITIVE_ORDER));
        roms.sort((a, b) -> a.displayName().compareToIgnoreCase(b.displayName()));
    }

    private static GameSystem sniffNds(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] hdr = in.readNBytes(512);
            if (hdr.length >= 0x0D) {
                if (hdr[0x0B] == 'N' || (hdr.length > 0x12 && hdr[0x12] == 0x03)) {
                    return GameSystem.byId("nds");
                }
            }
        } catch (Exception ignored) {}
        return GameSystem.byId("nds");
    }

    /** Resolve built-in system id from a rom path like {@code nds/game.nds}. */
    public static String systemIdForRomPath(String romId) {
        if (romId == null || romId.isEmpty()) return "";
        String lower = romId.replace('\\', '/').toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot >= 0) {
            GameSystem sys = GameSystem.byExt(lower.substring(dot));
            if (sys != null && sys != GameSystem.OTHER) return sys.id;
        }
        int slash = lower.indexOf('/');
        if (slash > 0) {
            GameSystem byFolder = GameSystem.byFolder(lower.substring(0, slash));
            if (byFolder != null && byFolder != GameSystem.OTHER) return byFolder.id;
        }
        return "";
    }

    public static Path ensureDir(Path dir) {
        try { Files.createDirectories(dir); } catch (IOException ignored) {}
        return dir;
    }
    public static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
    private static String extOf(String lower) {
        int dot = lower.lastIndexOf('.');
        return dot >= 0 ? lower.substring(dot) : "";
    }
    public static void loadProps(Properties p, Path file) {
        if (!Files.exists(file)) return;
        try (InputStream in = Files.newInputStream(file)) { p.load(in); } catch (IOException ignored) {}
    }
    public static void saveProps(Properties p, Path file, String comment) {
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) { p.store(out, comment); }
        } catch (IOException ignored) {}
    }
}
