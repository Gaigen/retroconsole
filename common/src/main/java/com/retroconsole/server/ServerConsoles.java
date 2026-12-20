package com.retroconsole.server;

import com.retroconsole.bridge.CoreModulePool;
import com.retroconsole.bridge.LibretroCore;
import com.retroconsole.config.RetroSettings;
import com.retroconsole.emu.CoreManager;
import com.retroconsole.emu.LibretroRuntime;
import com.retroconsole.emu.ThreadedEmulatorRuntime;
import com.retroconsole.library.RomLibrary;
import com.retroconsole.library.RpgMakerRtp;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.RetroCoopRequest;
import com.retroconsole.network.RetroCoopState;
import com.retroconsole.network.RetroCoreOptionsPacket.Status;
import com.retroconsole.network.RetroGameSaves;
import com.retroconsole.network.RetroStopConsolePacket;
import com.retroconsole.network.payload.RetroPayloads;
import com.retroconsole.platform.PlayerPaths;
import com.retroconsole.platform.GameSaveFiles;
import com.retroconsole.platform.Pcsx2MemcardSync;
import com.retroconsole.platform.RetroConsolePaths;
import com.retroconsole.platform.SaveStateManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

public class ServerConsoles {

    private static final Logger LOGGER = LoggerFactory.getLogger("RetroConsole-Server");

    // ConcurrentHashMap: mutations on server thread, reads from FrameSender threads.
    private static final ConcurrentHashMap<UUID, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, BlockPos> POSITIONS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Set<UUID>> VIEWERS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, FrameSenderThread> FRAME_SENDERS = new ConcurrentHashMap<>();

    /**
     * Players who set console volume to 0 (announced via RetroAudioSettingsPacket).
     * Written on the server thread, read from FrameSender threads.
     */
    private static final Set<UUID> AUDIO_MUTED = ConcurrentHashMap.newKeySet();

    private static CoreManager coreManager;

    // Queue native lifecycle and save requests in order without blocking server ticks.
    private static final Object LIFECYCLE_LOCK = new Object();
    private static final ExecutorService LIFECYCLE_EXECUTOR =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "retro-console-lifecycle");
                t.setDaemon(true);
                return t;
            });

    /**
     * Latest boot request per console. Booting is off-thread and takes seconds
     * (DLL slot copy, LoadLibrary, retro_load_game), so a power-off or a
     * different game in the meantime has to invalidate the boot in flight —
     * the token is what {@link #stopEmulator} removes to cancel it.
     */
    private static final ConcurrentHashMap<UUID, Long> BOOT_TOKENS = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong BOOT_SEQ =
            new java.util.concurrent.atomic.AtomicLong();

    private record Entry(
            LibretroRuntime runtime,
            ThreadedEmulatorRuntime threaded,
            int[] buf,
            String coreName,
            String romId,
            UUID ownerId,
            long startedAtMillis,
            CoopSession coop
    ) {}

    public static void init() {
        Path cores = RetroConsolePaths.coresDir();
        Path system = RetroConsolePaths.systemDir();
        Path save = RetroConsolePaths.saveDir();
        coreManager = new CoreManager(cores, system, save);
        coreManager.discoverCores();
        RetroConsolePaths.logPathsSummary();
        LOGGER.info("CoreManager initialized. discovered {} cores", coreManager.getCores().size());
        if (coreManager.getCores().isEmpty()) {
            LOGGER.warn("No libretro cores found. Place .dll / .so / .dylib cores in: {}",
                    cores.toAbsolutePath().normalize());
        }
    }

    public static void startEmulator(UUID consoleId, BlockPos pos, String coreName, String romId, UUID ownerId) {
        startEmulator(consoleId, pos, coreName, romId, ownerId, false);
    }

    public static void startEmulator(UUID consoleId, BlockPos pos, String coreName, String romId,
                                     UUID ownerId, boolean loadAuto) {
        Objects.requireNonNull(consoleId);
        if (coreManager == null) init();

        var coreInfo = coreManager.findCore(coreName);
        if (coreInfo == null) { LOGGER.error("Core not found: {}", coreName); return; }

        if (!RetroSettings.enable3ds() && coreName.toLowerCase().contains("citra")) {
            LOGGER.error("3DS (Citra) disabled in server config — enable limits.enable3ds");
            notifyOwner(ownerId, Component.translatable("retroconsole.error.3ds_disabled"));
            return;
        }

        Path romPath = RetroConsolePaths.resolveRomFile(romId).orElse(null);
        if (romPath == null) { LOGGER.error("ROM rejected or not found: {}", romId); return; }

        PlayerPaths playerPaths = ownerId != null
                ? PlayerPaths.forPlayer(ownerId)
                : PlayerPaths.shared();
        synchronized (LIFECYCLE_LOCK) {
            Entry existing = ENTRIES.get(consoleId);
            if (existing != null) {
                if (existing.romId().equals(romId) && existing.coreName().equals(coreName)
                        && Objects.equals(existing.ownerId(), ownerId)) {
                    POSITIONS.put(consoleId, pos.immutable());
                    return;
                }
                stopEmulator(consoleId);
            }
            POSITIONS.put(consoleId, pos.immutable());
            long token = BOOT_SEQ.incrementAndGet();
            BOOT_TOKENS.put(consoleId, token);
            long startedNs = System.nanoTime();
            LOGGER.info("Queueing {} for {} (console={}, owner={})",
                    coreName, romId, consoleId, ownerId);
            LIFECYCLE_EXECUTOR.execute(() -> bootEmulator(
                    consoleId, coreInfo.path(), romPath, playerPaths,
                    coreName, romId, ownerId, loadAuto, token, startedNs));
        }
    }

    /**
     * Runs on the lifecycle worker. Publishes the console into the maps
     * once the core is up; if the request was superseded meanwhile the freshly
     * booted runtime is thrown away instead of being leaked.
     */
    private static void bootEmulator(UUID consoleId, Path corePath, Path romPath,
                                     PlayerPaths playerPaths, String coreName, String romId,
                                     UUID ownerId, boolean loadAuto, long token, long startedNs) {
        if (!Objects.equals(BOOT_TOKENS.get(consoleId), token)) return;
        LibretroRuntime runtime = null;
        boolean published = false;
        var report = new CoreLifecycleLog(consoleId, coreName, romId);
        try {
            report.record("boot.begin");
            if (coreName.toLowerCase(Locale.ROOT).startsWith("dolphin_libretro")
                    && RomLibrary.isPs2Iso(romPath)) {
                report.record("boot.incompatible_content");
                if (BOOT_TOKENS.remove(consoleId, token)) {
                    LOGGER.warn("Rejected PS2 disc {} for Dolphin", romId);
                    notifyOwnerDeferred(ownerId, Component.translatable("retroconsole.error.dolphin_ps2"));
                }
                return;
            }
            runtime = coreManager.loadCoreAndGame(corePath, romPath, playerPaths, report::record);
            if (runtime == null) {
                report.record("boot.rejected");
                if (BOOT_TOKENS.remove(consoleId, token)) {
                    Component message = loadFailureMessage(coreName, romId);
                    LOGGER.error(message.getString());
                    notifyOwnerDeferred(ownerId, message);
                }
                return;
            }
            if (!Objects.equals(BOOT_TOKENS.get(consoleId), token)) return;

            if (loadAuto) {
                report.record("boot.resume");
                runtime.runFrame();
                runtime.runFrame();
                boolean loaded = SaveStateManager.loadAutoOrSlot(
                        runtime.getCore(), romId, romPath, playerPaths);
                LOGGER.info("Continue load for {} -> {}", romId, loaded);
            }

            int w = Math.max(runtime.getWidth(), 1);
            int h = Math.max(runtime.getHeight(), 1);
            ThreadedEmulatorRuntime threaded = new ThreadedEmulatorRuntime(runtime, w, h);
            FrameSenderThread sender = new FrameSenderThread(consoleId, threaded, runtime);
            Entry entry = new Entry(runtime, threaded, new int[w * h], coreName, romId, ownerId,
                    System.currentTimeMillis(), new CoopSession(runtime.getCore()));

            report.record("boot.start_frames");
            synchronized (LIFECYCLE_LOCK) {
                if (!BOOT_TOKENS.remove(consoleId, token)) return;
                ENTRIES.put(consoleId, entry);
                FRAME_SENDERS.put(consoleId, sender);
                published = true;
                threaded.start();
                sender.start();
            }
            if (ownerId != null) ServerPlayStats.onLaunch(ownerId, romId);
            report.record("boot.ready");
            LOGGER.info("Started {} emulator {} at {} ({}x{}, owner={}, loadAuto={}) in {} ms",
                    coreName, consoleId, getPosition(consoleId), w, h, ownerId, loadAuto,
                    (System.nanoTime() - startedNs) / 1_000_000L);
        } catch (LibretroCore.RenderApiUnavailable ex) {
            report.failure("boot.graphics_api_unavailable", ex);
            if (BOOT_TOKENS.remove(consoleId, token)) {
                notifyOwnerDeferred(ownerId, Component.translatable("retroconsole.error.graphics_api", ex.api()));
            }
        } catch (Exception | LinkageError ex) {
            report.failure("boot.failed", ex);
            LOGGER.error("Core boot failed for {} ({})", coreName, romId, ex);
            if (BOOT_TOKENS.remove(consoleId, token)) {
                notifyOwnerDeferred(ownerId, loadFailureMessage(coreName, romId));
            }
        } finally {
            BOOT_TOKENS.remove(consoleId, token);
            if (runtime != null && !published) closeRuntime(runtime, report);
        }
    }

    public static void updatePosition(UUID consoleId, BlockPos pos) {
        if (consoleId == null) return;
        pos = pos.immutable();
        BlockPos prev = POSITIONS.put(consoleId, pos);
        if (prev != null && !prev.equals(pos)) {
            LOGGER.debug("Console {} moved {} -> {}", consoleId, prev.toShortString(), pos.toShortString());
        }
    }

    public static BlockPos getPosition(UUID consoleId) {
        BlockPos pos = POSITIONS.get(consoleId);
        return pos != null ? pos : BlockPos.ZERO;
    }

    public static void stopEmulator(UUID consoleId) {
        if (consoleId == null) return;
        BlockPos pos;
        synchronized (LIFECYCLE_LOCK) {
            pos = POSITIONS.remove(consoleId);
            VIEWERS.remove(consoleId);
            queueTeardown(consoleId);
        }
        if (pos != null) {
            notifyConsoleStopped(consoleId, pos);
        }
    }

    // Caller holds LIFECYCLE_LOCK so a new boot cannot enter the queue ahead of close.
    private static void queueTeardown(UUID consoleId) {
        BOOT_TOKENS.remove(consoleId);
        Entry e = ENTRIES.remove(consoleId);
        FrameSenderThread sender = FRAME_SENDERS.remove(consoleId);
        if (sender != null) sender.stopSender();
        if (e == null) return;
        LOGGER.info("stopEmulator({}): core={}, rom={}", consoleId, e.coreName(), e.romId());
        long seconds = Math.max(0, (System.currentTimeMillis() - e.startedAtMillis()) / 1000);
        LIFECYCLE_EXECUTOR.execute(() -> {
            try {
                ServerPlayStats.addPlaytime(e.ownerId(), e.romId(), seconds);
            } finally {
                teardown(consoleId, e, sender);
            }
        });
    }

    /** Frame-thread join, auto-save snapshot and core close on the lifecycle worker. */
    private static void teardown(UUID consoleId, Entry e, FrameSenderThread sender) {
        var report = new CoreLifecycleLog(consoleId, e.coreName(), e.romId());
        report.record("stop.frames");
        if (sender != null) sender.stopAndJoin();
        e.threaded().stop();
        try {
            if (e.runtime().getCore().coreExitCode() == 0) {
                report.record("stop.autosave");
                boolean saved = SaveStateManager.saveAuto(
                        e.runtime().getCore(), e.romId(), e.runtime().getPlayerPaths());
                LOGGER.info("Auto save on stop {} -> {}", e.romId(), saved);
            }
        } catch (Exception | LinkageError ex) {
            report.failure("stop.autosave_failed", ex);
            LOGGER.warn("Autosave on stop failed for {}", consoleId, ex);
        } finally {
            closeRuntime(e.runtime(), report);
        }
    }

    private static void closeRuntime(LibretroRuntime runtime, CoreLifecycleLog report) {
        report.record("stop.close");
        try {
            runtime.close();
            report.record("stop.complete");
        } catch (Exception | LinkageError ex) {
            report.failure("stop.close_failed", ex);
            LOGGER.warn("Core shutdown failed for {}", report.consoleId(), ex);
        }
    }

    private static Component loadFailureMessage(String coreName, String romId) {
        String refuseKey = CoreModulePool.lastRefuseKey();
        if (refuseKey != null) {
            if ("retroconsole.error.core_slot_cap".equals(refuseKey)) {
                Object[] args = CoreModulePool.lastRefuseArgs();
                int cap = args.length > 0 && args[0] instanceof Number n
                        ? n.intValue()
                        : RetroSettings.maxCoreSlots();
                return Component.translatable(refuseKey, cap, coreName);
            }
            return Component.translatable(refuseKey, CoreModulePool.lastRefuseArgs());
        }
        if (coreName.toLowerCase().contains("pcsx2")) {
            String pcsx2 = Pcsx2MemcardSync.lastRefuseReason();
            if (pcsx2 != null && !pcsx2.isBlank()) {
                if (pcsx2.contains("session limit")) {
                    return Component.translatable(
                            "retroconsole.error.pcsx2_session_cap",
                            RetroSettings.maxPcsx2Sessions());
                }
                if (pcsx2.toLowerCase().contains("bios")) {
                    return Component.translatable("retroconsole.error.pcsx2_bios");
                }
                return Component.literal(pcsx2);
            }
        }
        return Component.translatable("retroconsole.error.load_failed", coreName, romId);
    }

    private static void notifyOwner(UUID ownerId, Component message) {
        if (ownerId == null || message == null) return;
        MinecraftServer server = ServerAccess.getCurrentServer();
        if (server == null) return;
        ServerPlayer player = server.getPlayerList().getPlayer(ownerId);
        if (player == null) return;
        player.sendSystemMessage(Component.literal("[RetroConsole] ").append(message));
    }

    /** Same, but for callers off the server thread (the boot does not block it). */
    private static void notifyOwnerDeferred(UUID ownerId, Component message) {
        MinecraftServer server = ServerAccess.getCurrentServer();
        if (server == null) {
            notifyOwner(ownerId, message);
            return;
        }
        server.execute(() -> notifyOwner(ownerId, message));
    }

    /** True while {@code consoleId} is still loading — it has no Entry yet. */
    public static boolean isBooting(UUID consoleId) {
        return consoleId != null && BOOT_TOKENS.containsKey(consoleId);
    }

    private static void notifyConsoleStopped(UUID consoleId, BlockPos pos) {
        MinecraftServer server = ServerAccess.getCurrentServer();
        if (server == null || !server.isRunning()) return;
        RetroStopConsolePacket packet = new RetroStopConsolePacket(consoleId);
        long radiusSq = (long) RetroSettings.notifyDistance() * RetroSettings.notifyDistance();
        for (ServerPlayer player : new ArrayList<>(server.getPlayerList().getPlayers())) {
            if (player.hasDisconnected()) continue;
            if (player.blockPosition().distSqr(pos) < radiusSq) {
                NetAccess.sendToPlayer(player, RetroPayloads.STOP_CONSOLE, packet);
            }
        }
    }

    public static void tick(ServerLevel level) {
        // Frame sending runs in FrameSenderThread; this poll is what notices a
        // core that ended its own runtime (see coreStoppedMessage).
        if (ENTRIES.isEmpty()) return;
        for (Map.Entry<UUID, Entry> live : List.copyOf(ENTRIES.entrySet())) {
            Entry e = live.getValue();
            if (e.runtime().getCore().coreExitCode() == 0) continue;
            Component why = coreStoppedMessage(e);
            LOGGER.info("Core runtime ended for {} ({}): {}", live.getKey(), e.romId(), why.getString());
            notifyOwner(e.ownerId(), why);
            stopEmulator(live.getKey());
        }
    }

    /**
     * Why a console stopped by itself. Cores such as mkxp-z end their sandbox
     * inside retro_run() without a libretro SHUTDOWN, so the last frame (black)
     * would keep streaming; the core's own last message names the asset it died
     * on. RPG Maker games often die on a run-time package (RTP) that the author
     * expected to be installed, so name the folder mkxp-z mounts it from.
     */
    private static Component coreStoppedMessage(Entry e) {
        String detail = e.runtime().getCore().coreExitMessage();
        if (detail != null) detail = detail.replace('\n', ' ').replace('\r', ' ').strip();
        if (detail == null || detail.isEmpty()) detail = "no details";
        List<String> missing = List.of();
        try {
            Path romPath = RetroConsolePaths.resolveRomFile(e.romId()).orElse(null);
            if (romPath != null) missing = RpgMakerRtp.missing(romPath);
        } catch (Exception ignored) {}
        if (!missing.isEmpty()) {
            List<String> hints = new ArrayList<>(missing.size());
            for (String name : missing) hints.add(RpgMakerRtp.installHint(name));
            return Component.translatable("retroconsole.error.core_stopped_rtp",
                    e.coreName(), detail, String.join(", ", missing), String.join(" / ", hints));
        }
        return Component.translatable("retroconsole.error.core_stopped", e.coreName(), detail);
    }

    public static LibretroCore getCore(UUID consoleId) {
        Entry e = ENTRIES.get(consoleId);
        return e != null ? e.runtime().getCore() : null;
    }

    public static void handleInput(UUID consoleId, UUID player, int buttonId, boolean pressed) {
        Entry e = ENTRIES.get(consoleId);
        if (e != null) e.coop().button(player, buttonId, pressed);
    }

    public static void handleAnalog(UUID consoleId, UUID player, short lx, short ly, short rx, short ry) {
        Entry e = ENTRIES.get(consoleId);
        if (e != null) e.coop().analog(player, lx, ly, rx, ry);
    }

    public static void handleTriggers(UUID consoleId, UUID player, short left, short right, int pressed) {
        Entry e = ENTRIES.get(consoleId);
        if (e != null) e.coop().triggers(player, left, right, pressed);
    }

    public static void handlePointer(UUID consoleId, UUID player, short x, short y, boolean pressed) {
        Entry e = ENTRIES.get(consoleId);
        if (e != null) e.coop().pointer(player, x, y, pressed);
    }

    public static void handleKey(UUID consoleId, UUID player, int retroKey, boolean pressed) {
        Entry e = ENTRIES.get(consoleId);
        if (e != null) e.coop().key(player, retroKey, pressed);
    }

    public static void handleMouse(UUID consoleId, UUID player, int dx, int dy, int buttons, int wheel) {
        Entry e = ENTRIES.get(consoleId);
        if (e != null) e.coop().mouse(player, dx, dy, buttons, wheel);
    }

    public static void handleSaveState(UUID consoleId, int slot, boolean save, boolean auto) {
        if (auto ? !save : slot < 0 || slot > SaveStateManager.MAX_SLOT) return;
        synchronized (LIFECYCLE_LOCK) {
            Entry e = ENTRIES.get(consoleId);
            if (e == null) return;
            LIFECYCLE_EXECUTOR.execute(() -> {
                if (auto) {
                    boolean ok = SaveStateManager.saveAuto(
                            e.runtime().getCore(), e.romId(), e.runtime().getPlayerPaths());
                    LOGGER.info("Auto save state @ {} -> {}", consoleId, ok);
                } else {
                    boolean ok = save ? e.runtime().saveState(slot) : e.runtime().loadState(slot);
                    LOGGER.info("Save state {} slot {} @ {} -> {}", save ? "write" : "load", slot, consoleId, ok);
                }
            });
        }
    }

    public static void addViewer(UUID consoleId, UUID playerId) {
        VIEWERS.computeIfAbsent(consoleId, k -> ConcurrentHashMap.newKeySet()).add(playerId);
    }

    public static void removeViewer(UUID consoleId, UUID playerId) {
        Set<UUID> viewers = VIEWERS.get(consoleId);
        if (viewers != null) viewers.remove(playerId);
        Entry e = ENTRIES.get(consoleId);
        // The player can keep using the same seat through the in-world gamepad.
        if (e != null) e.coop().clearInput(playerId);
    }

    public static void removeViewerEverywhere(UUID playerId) {
        for (Set<UUID> viewers : VIEWERS.values()) {
            viewers.remove(playerId);
        }
    }

    public static RetroCoopState.Status selectCoop(UUID consoleId, UUID playerId, int seat) {
        Entry e = ENTRIES.get(consoleId);
        return e == null ? RetroCoopState.Status.UNAVAILABLE : e.coop().select(playerId, seat);
    }

    public static RetroCoopState coopState(UUID consoleId, ServerPlayer player, RetroCoopRequest request) {
        Entry e = ENTRIES.get(consoleId);
        if (e == null) return unavailableCoop(request);
        UUID session = e.runtime().getCore().coreOptionSession();
        CoopSession coop = e.coop();
        UUID playerId = player.getUUID();
        var status = RetroCoopState.Status.READY;
        if (request.selection() != RetroCoopRequest.LIST) {
            status = session.equals(request.session()) ? coop.select(playerId, request.selection())
                    : RetroCoopState.Status.STALE;
        }
        List<RetroCoopState.Seat> seats = new ArrayList<>();
        for (var port : coop.ports()) {
            UUID occupantId = coop.occupant(port.index());
            ServerPlayer occupant = occupantId == null ? null : player.serverLevel().getServer()
                    .getPlayerList().getPlayer(occupantId);
            String name = occupant == null ? "" : occupant.getGameProfile().getName();
            seats.add(new RetroCoopState.Seat(port.index(), port.device(), name));
        }
        return new RetroCoopState(request.requestId(), session, status, coop.selection(playerId), seats);
    }

    public static RetroCoopState unavailableCoop(RetroCoopRequest request) {
        return new RetroCoopState(request.requestId(), RetroCoopRequest.NO_SESSION, RetroCoopState.Status.UNAVAILABLE,
                RetroCoopRequest.WATCH, List.of());
    }

    public static boolean isOwner(UUID consoleId, UUID playerId) {
        Entry e = ENTRIES.get(consoleId);
        return e != null && playerId.equals(e.ownerId());
    }

    public static void releasePortEverywhere(UUID playerId) {
        for (Entry e : ENTRIES.values()) e.coop().release(playerId);
    }

    public static Set<UUID> viewers(UUID consoleId) {
        Set<UUID> v = VIEWERS.get(consoleId);
        return v != null ? v : Set.of();
    }

    /** Muted clients receive no audio packets at all — see FrameSenderThread.audioRecipients. */
    public static void setAudioMuted(UUID playerId, boolean muted) {
        // Log only on change: the client announces this once per flip, but a
        // reconnect re-announces the same state.
        if (muted) {
            if (AUDIO_MUTED.add(playerId)) LOGGER.info("Audio muted for {}", playerId);
        } else if (AUDIO_MUTED.remove(playerId)) {
            LOGGER.info("Audio unmuted for {}", playerId);
        }
    }

    public static boolean isAudioMuted(UUID playerId) {
        return AUDIO_MUTED.contains(playerId);
    }

    /** Player disconnected — drop the flag without logging an "unmuted" event. */
    public static void forgetAudioMuted(UUID playerId) {
        AUDIO_MUTED.remove(playerId);
    }

    public static boolean hasEmulator(UUID consoleId) {
        return consoleId != null && ENTRIES.containsKey(consoleId);
    }

    public static List<String> getAvailableCores() {
        if (coreManager == null) init();
        return coreManager.getCores().stream().map(CoreManager.CoreInfo::name).toList();
    }

    public static Path findInstalledCore(String name) {
        if (coreManager == null) init();
        CoreManager.CoreInfo core = coreManager.findCore(name);
        return core == null ? null : core.path();
    }

    public static void probeCoreSettings(UUID consoleId, String coreName, Path corePath, Path romPath,
                                         UUID ownerId, Consumer<Status> complete) {
        LIFECYCLE_EXECUTOR.execute(() -> {
            if (ENTRIES.values().stream().anyMatch(entry -> entry.coreName().equals(coreName))) {
                complete.accept(Status.IN_USE);
                return;
            }
            var report = new CoreLifecycleLog(consoleId, coreName, "");
            PlayerPaths paths = PlayerPaths.forPlayer(ownerId);
            report.record("probe.begin");
            try (LibretroCore core = LibretroCore.load(corePath, paths.systemDir().toString(),
                    paths.saveDir().toString(), RetroConsolePaths.coreOptionsDir(), romPath)) {
                core.publishCoreSettings(true);
            } catch (Exception | LinkageError ex) {
                report.failure("probe.failed", ex);
                LOGGER.warn("Could not read settings from {}", coreName, ex);
                complete.accept(Status.IO_ERROR);
                return;
            }
            report.record("probe.complete");
            complete.accept(Status.READY);
        });
    }

    public static void accessGameSaves(RetroGameSaves.Request request, Path rom, UUID playerId,
                                       Consumer<RetroGameSaves> complete) {
        boolean wasRunning = isSaveInUse(rom, playerId);
        LIFECYCLE_EXECUTOR.execute(() -> {
            try {
                complete.accept(GameSaveFiles.access(request, rom, PlayerPaths.forPlayer(playerId),
                        wasRunning || isSaveInUse(rom, playerId)));
            } catch (java.io.IOException | RuntimeException ex) {
                LOGGER.warn("Could not manage saves for {}", request.romId(), ex);
                complete.accept(new RetroGameSaves(request.requestId(), RetroGameSaves.Status.IO_ERROR, List.of()));
            }
        });
    }

    private static boolean isSaveInUse(Path rom, UUID owner) {
        String fileName = rom.getFileName().toString();
        return ENTRIES.values().stream().anyMatch(entry -> owner.equals(entry.ownerId())
                // Manual state and battery paths use the basename even across different systems.
                && fileName.equalsIgnoreCase(entry.runtime().getRomPath().getFileName().toString()));
    }

    public static int videoDistance() { return RetroSettings.videoDistance(); }

    public static int audioDistance() { return RetroSettings.audioDistance(); }

    public static void stopAll() {
        LOGGER.info("stopAll(): shutting down {} emulator(s)", ENTRIES.size());
        Future<?> drain;
        synchronized (LIFECYCLE_LOCK) {
            BOOT_TOKENS.clear();
            for (UUID consoleId : List.copyOf(ENTRIES.keySet())) queueTeardown(consoleId);
            VIEWERS.clear();
            AUDIO_MUTED.clear();
            POSITIONS.clear();
            drain = LIFECYCLE_EXECUTOR.submit(() -> {});
        }
        try {
            drain.get(20, TimeUnit.SECONDS);
            LOGGER.info("Emulator lifecycle queue drained.");
        } catch (TimeoutException e) {
            LOGGER.warn("Core shutdown still running after 20s");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            LOGGER.warn("Could not drain the emulator lifecycle queue", e);
        }
    }
}
