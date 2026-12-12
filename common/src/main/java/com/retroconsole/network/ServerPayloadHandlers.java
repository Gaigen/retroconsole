package com.retroconsole.network;

import com.retroconsole.block.ConsoleAccess;
import com.retroconsole.block.RetroConsoleBlockEntity;
import com.retroconsole.bridge.CachedCoreSettings;
import com.retroconsole.config.CoreOptionView;
import com.retroconsole.config.RetroSettings;
import com.retroconsole.library.ArtFiles;
import com.retroconsole.library.GameSystem;
import com.retroconsole.library.RomLibrary;
import com.retroconsole.network.payload.NetContext;
import com.retroconsole.network.payload.NetPayload;
import com.retroconsole.network.payload.RetroPayloads;
import com.retroconsole.platform.RetroConsolePaths;
import com.retroconsole.platform.OsUtil;
import com.retroconsole.server.ServerConsoles;
import com.retroconsole.server.ServerPlayStats;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Server-side C2S payload handlers. Loader-agnostic: everything that differs
 * between Forge and Fabric lives behind {@link NetContext} and {@link NetAccess}.
 */
public final class ServerPayloadHandlers {
    private static final Logger LOGGER = LoggerFactory.getLogger("RetroConsoleNetwork");

    private ServerPayloadHandlers() {}

    private static final org.slf4j.Logger CONTROL_LOG = org.slf4j.LoggerFactory.getLogger("RetroConsole-Control");

    public static void handlePointer(RetroPointerPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console ->
                ServerConsoles.handlePointer(console.getOrAssignConsoleId(), ctx.player().getUUID(),
                        pkt.x(), pkt.y(), pkt.pressed())));
    }

    public static void handleKey(RetroKeyPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console ->
                ServerConsoles.handleKey(console.getOrAssignConsoleId(), ctx.player().getUUID(),
                        pkt.key(), pkt.pressed())));
    }

    public static void handleMouse(RetroMousePacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console ->
                ServerConsoles.handleMouse(console.getOrAssignConsoleId(), ctx.player().getUUID(),
                        pkt.dx(), pkt.dy(), pkt.buttons(), pkt.wheel())));
    }

    public static void handleInput(RetroInputPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console ->
                ServerConsoles.handleInput(console.getOrAssignConsoleId(), ctx.player().getUUID(),
                        pkt.buttonId(), pkt.pressed())));
    }

    public static void handleAnalog(RetroAnalogPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console ->
                ServerConsoles.handleAnalog(console.getOrAssignConsoleId(), ctx.player().getUUID(),
                        pkt.lx(), pkt.ly(), pkt.rx(), pkt.ry())));
    }

    public static void handleView(RetroViewPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            if (!(player.level().getBlockEntity(pkt.pos()) instanceof RetroConsoleBlockEntity console)) return;
            UUID consoleId = console.getOrAssignConsoleId();
            if (pkt.watching()) {
                if (!isNear(player, pkt.pos(), viewSubscribeDistanceSq())) return;
                ServerConsoles.addViewer(consoleId, player.getUUID());
            } else {
                ServerConsoles.removeViewer(consoleId, player.getUUID());
            }
        });
    }

    public static void handleTriggers(RetroTriggersPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console ->
                ServerConsoles.handleTriggers(console.getOrAssignConsoleId(), ctx.player().getUUID(),
                        pkt.left(), pkt.right(), pkt.pressed())));
    }

    public static void handleCoreSelect(RetroCoreSelectPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            CONTROL_LOG.info("[control] launch received player={} pos={} core={} rom={} loadAuto={}", ctx.player().getUUID(), pkt.pos(), pkt.coreName(), pkt.romId(), pkt.loadAuto());
            var console = nearbyConsole(player, pkt.pos());
            if (console == null) return;
            if (!pkt.romId().isEmpty() && !console.isLaunchAllowed(pkt.coreName(), pkt.romId())) {
                player.sendOverlayMessage(Component.translatable("retroconsole.access.denied"));
                return;
            }
            console.selectGame(pkt.coreName(), pkt.romId(), player.getUUID(), pkt.loadAuto());
        });
    }

    public static void handleConsoleAccess(RetroConsoleAccessPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            if (!player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)
                    && !player.level().getServer().isSingleplayerOwner(player.nameAndId())) return;

            var console = nearbyConsole(player, pkt.pos());
            if (console == null || !pkt.consoleId().equals(console.getConsoleId())) return;
            var access = ConsoleAccess.parse(pkt.folder(), pkt.rom(), pkt.core()).orElse(null);
            if (access == null || !RetroConsolePaths.isCatalogFolder(access.folder())
                    || !access.rom().isEmpty() && !RetroConsolePaths.matchesAccess(access, access.rom())
                    || !access.core().isEmpty() && ServerConsoles.findInstalledCore(access.core()) == null) {
                player.sendOverlayMessage(Component.translatable("retroconsole.access.invalid"));
                return;
            }
            console.setAccess(access);
            player.sendOverlayMessage(Component.translatable("retroconsole.access.saved"));
        });
    }

    public static void handleSaveState(RetroSaveStatePacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console -> {
            CONTROL_LOG.info("[control] state accepted console={} slot={} save={} auto={}", console.getConsoleId(), pkt.slot(), pkt.save(), pkt.auto());
            ServerConsoles.handleSaveState(
                    console.getConsoleId(), pkt.slot(), pkt.save(), pkt.auto());
        }));
    }

    public static void handlePowerOff(RetroPowerOffPacket pkt, NetContext ctx) {
        CONTROL_LOG.info("[control] Off received player={} pos={}", ctx.player().getUUID(), pkt.pos());
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console -> {
            if (!ServerConsoles.isOwner(console.getConsoleId(), ctx.player().getUUID())) {
                CONTROL_LOG.info("[control] Off rejected: not owner console={}", console.getConsoleId());
                return;
            }
            CONTROL_LOG.info("[control] Off accepted console={}", console.getConsoleId());
            console.powerOff();
        }));
    }

    public static void handleLibraryRequest(RetroLibraryRequestPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            var console = nearbyConsole(player, pkt.consolePos());
            if (console == null) return;
            RomLibrary lib = new RomLibrary();
            lib.scan();
            var access = console.access();
            lib.cores.removeIf(core -> !access.allowsCore(core.id()));
            lib.roms.removeIf(rom -> !RetroConsolePaths.matchesAccess(access, rom.id()));
            ArtFiles.ensureForSystems(RetroConsolePaths.artDir(), GameSystem.all());
            Set<String> catalogIds = new HashSet<>();
            lib.roms.forEach(rom -> catalogIds.add(rom.id()));
            var stats = ServerPlayStats.exportFor(player.getUUID()).stream()
                    .filter(stat -> !access.restricted() || catalogIds.contains(stat.romId()))
                    .toList();
            RetroLibraryPacket library = RetroLibraryPacket.from(pkt.consolePos(), lib, stats);
            NetAccess.sendToPlayer(player, RetroPayloads.LIBRARY, library);

            Set<String> folders = new HashSet<>();
            for (RetroLibraryPacket.SystemEntry s : library.systems()) {
                folders.add(s.folder());
            }
            var images = ArtFiles.loadPacketEntries(folders);
            if (!images.isEmpty()) {
                NetAccess.sendToPlayer(player, RetroPayloads.ART,
                        new RetroArtPacket(pkt.consolePos(), images));
            }
        });
    }

    public static void handleCoop(RetroCoopPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            if (!isNear(player, pkt.pos(), controlDistanceSq())) return;
            if (!(player.level().getBlockEntity(pkt.pos()) instanceof RetroConsoleBlockEntity console)) return;
            UUID consoleId = console.getOrAssignConsoleId();
            if (!ServerConsoles.hasEmulator(consoleId)) return;
            var status = ServerConsoles.selectCoop(consoleId, player.getUUID(), pkt.join() ? 1 : RetroCoopRequest.SHARED);
            String message = switch (status) {
                case READY -> pkt.join() ? "Joined as Player 2" : "Returned to shared P1";
                case TAKEN -> "P2 slot is taken";
                default -> "P2 slot is unavailable";
            };
            player.sendSystemMessage(net.minecraft.network.chat.Component.literal("[RetroConsole] " + message));
        });
    }

    public static void handleCoopRequest(RetroCoopRequest request, NetContext ctx) {
        ctx.enqueue(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            RetroCoopState state;
            if (isNear(player, request.pos(), controlDistanceSq()) && player.level().isLoaded(request.pos())
                    && player.level().getBlockEntity(request.pos()) instanceof RetroConsoleBlockEntity console) {
                state = ServerConsoles.coopState(console.getOrAssignConsoleId(), player, request);
            } else {
                state = ServerConsoles.unavailableCoop(request);
            }
            NetAccess.sendToPlayer(player, RetroPayloads.COOP_STATE, state);
        });
    }

    /** Muted players stop receiving PCM entirely (saves ~176 KB/s per console). */
    public static void handleAudioSettings(RetroAudioSettingsPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> ServerConsoles.setAudioMuted(ctx.player().getUUID(), pkt.muted()));
    }

    public static void handleCoreOptions(RetroCoreOptionsRequest request, NetContext ctx) {
        handleCoreSettings(request, ctx, RetroPayloads.CORE_OPTIONS);
    }

    public static void handleControllerPorts(RetroCoreOptionsRequest request, NetContext ctx) {
        handleCoreSettings(request, ctx, RetroPayloads.CONTROLLER_PORTS);
    }

    public static void handleEmulatorSettings(RetroCoreOptionsRequest request, NetContext ctx) {
        handleCoreSettings(request, ctx, RetroPayloads.EMULATOR_SETTINGS);
    }

    public static void handleLibraryCoreSettings(RetroLibraryCoreOptionsRequest packet, NetContext ctx) {
        ctx.enqueue(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            RetroCoreOptionsRequest request = packet.options();
            RetroConsoleBlockEntity console = nearbyConsole(player, request.pos());
            Path core = console == null || !console.access().allowsCore(packet.coreId())
                    || !packet.romId().isEmpty() && !console.isLaunchAllowed(packet.coreId(), packet.romId())
                    ? null : ServerConsoles.findInstalledCore(packet.coreId());
            Path rom = packet.romId().isEmpty() || core == null ? null
                    : RetroConsolePaths.resolveRomFile(packet.romId()).orElse(null);
            if (core == null || (!packet.romId().isEmpty() && rom == null)) {
                sendLibraryOptions(player, optionsError(request, RetroCoreOptionsPacket.Status.UNAVAILABLE));
                return;
            }

            var server = player.level().getServer();
            boolean writable = player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER) || server.isSingleplayerOwner(player.nameAndId());
            if (request.action().isProbe()) {
                if (!writable || !OsUtil.isWindows()) {
                    var status = writable ? RetroCoreOptionsPacket.Status.UNAVAILABLE : RetroCoreOptionsPacket.Status.FORBIDDEN;
                    sendLibraryOptions(player, optionsError(request, status));
                    return;
                }
                ServerConsoles.probeCoreSettings(console.getOrAssignConsoleId(), packet.coreId(), core, rom,
                        player.getUUID(), status -> server.execute(() -> {
                            if (player.hasDisconnected()) return;
                            if (status == RetroCoreOptionsPacket.Status.READY) {
                                sendLibraryOptions(player, libraryOptionsResponse(request, core, rom, writable));
                            } else {
                                sendLibraryOptions(player, optionsError(request, status));
                            }
                        }));
                return;
            }
            sendLibraryOptions(player, libraryOptionsResponse(request, core, rom, writable));
        });
    }

    private static void sendLibraryOptions(ServerPlayer player, RetroCoreOptionsPacket response) {
        NetAccess.sendToPlayer(player, RetroPayloads.LIBRARY_CORE_SETTINGS, response);
    }

    private static RetroCoreOptionsPacket libraryOptionsResponse(RetroCoreOptionsRequest request, Path core,
                                                                  Path rom, boolean writable) {
        var action = request.action();
        if (action.isEdit() && !writable) return optionsError(request, RetroCoreOptionsPacket.Status.FORBIDDEN);
        try {
            var settings = new CachedCoreSettings(core, rom, action.isPort());
            var status = RetroCoreOptionsPacket.Status.READY;
            if (action.isEdit()) {
                status = settings.save(request.keyOrQuery(), request.value(), action.isReset())
                        ? RetroCoreOptionsPacket.Status.SAVED : RetroCoreOptionsPacket.Status.INVALID;
            }
            boolean list = action.isList();
            var page = settings.menu(list ? request.keyOrQuery() : "", request.page(),
                    list ? null : request.keyOrQuery(), list
                            ? CoreOptionView.Filter.fromId(request.value()) : CoreOptionView.Filter.ALL);
            return new RetroCoreOptionsPacket(request.requestId(), RetroCoreOptionsRequest.NO_SESSION, writable,
                    status, page.hasMore(), page.options());
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not access library settings for {}", core.getFileName(), e);
            return optionsError(request, RetroCoreOptionsPacket.Status.IO_ERROR);
        }
    }

    public static void handleGameSaves(RetroGameSaves.Request request, NetContext ctx) {
        ctx.enqueue(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            var console = nearbyConsole(player, request.pos());
            Path rom = console == null || !RetroConsolePaths.matchesAccess(console.access(), request.romId()) ? null
                    : RetroConsolePaths.resolveRomFile(request.romId()).orElse(null);
            if (rom == null) {
                NetAccess.sendToPlayer(player, RetroPayloads.GAME_SAVES,
                        new RetroGameSaves(request.requestId(), RetroGameSaves.Status.UNAVAILABLE, List.of()));
                return;
            }
            String romId = RetroConsolePaths.romsDir().toAbsolutePath().normalize().relativize(rom).toString();
            var normalized = new RetroGameSaves.Request(request.pos(), request.requestId(), romId,
                    request.kind(), request.action());
            var server = player.level().getServer();
            ServerConsoles.accessGameSaves(normalized, rom, player.getUUID(), response -> server.execute(() -> {
                if (!player.hasDisconnected()) NetAccess.sendToPlayer(player, RetroPayloads.GAME_SAVES, response);
            }));
        });
    }

    private static RetroConsoleBlockEntity nearbyConsole(ServerPlayer player, BlockPos pos) {
        if (!isNear(player, pos, controlDistanceSq()) || !player.level().isLoaded(pos)) return null;
        return player.level().getBlockEntity(pos) instanceof RetroConsoleBlockEntity console ? console : null;
    }

    private static void handleCoreSettings(RetroCoreOptionsRequest request, NetContext ctx,
                                           NetPayload<RetroCoreOptionsPacket> responseChannel) {
        if (request.action().isProbe() || request.action().isPort() != (responseChannel == RetroPayloads.CONTROLLER_PORTS)) return;
        ctx.enqueue(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            NetAccess.sendToPlayer(player, responseChannel, coreOptionsResponse(request, player));
        });
    }

    private static RetroCoreOptionsPacket coreOptionsResponse(RetroCoreOptionsRequest request, ServerPlayer player) {
        var unavailable = RetroCoreOptionsPacket.Status.UNAVAILABLE;
        if (!isNear(player, request.pos(), controlDistanceSq()) || !player.level().isLoaded(request.pos())
                || !(player.level().getBlockEntity(request.pos()) instanceof RetroConsoleBlockEntity console)) {
            return optionsError(request, unavailable);
        }
        var core = console.getCore();
        if (core == null) return optionsError(request, unavailable);

        UUID session = core.coreOptionSession();
        var action = request.action();
        boolean list = action.isList();
        if (!list && !session.equals(request.session())) {
            return optionsError(request, RetroCoreOptionsPacket.Status.STALE);
        }
        boolean writable = player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)
                || player.level().getServer().isSingleplayerOwner(player.nameAndId());
        var status = RetroCoreOptionsPacket.Status.READY;
        try {
            if (action.isEdit()) {
                if (!writable) return optionsError(request, RetroCoreOptionsPacket.Status.FORBIDDEN);
                boolean saved = action.isPort()
                        ? core.saveControllerPort(request.keyOrQuery(), request.value(), action.isReset())
                        : core.saveCoreOption(request.keyOrQuery(), request.value(), action.isReset());
                status = saved ? RetroCoreOptionsPacket.Status.SAVED : RetroCoreOptionsPacket.Status.INVALID;
            }
            String key = list ? null : request.keyOrQuery();
            CoreOptionView.Page page = action.isPort() ? core.controllerPortMenu(key)
                    : core.coreOptionMenu(list ? request.keyOrQuery() : "", request.page(), key,
                            list ? CoreOptionView.Filter.fromId(request.value()) : CoreOptionView.Filter.ALL);
            return new RetroCoreOptionsPacket(request.requestId(), session, writable, status,
                    page.hasMore(), page.options());
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not access core options for console at {}: {}", request.pos(), e.getMessage());
            return optionsError(request, RetroCoreOptionsPacket.Status.IO_ERROR);
        }
    }

    private static RetroCoreOptionsPacket optionsError(RetroCoreOptionsRequest request, RetroCoreOptionsPacket.Status status) {
        return new RetroCoreOptionsPacket(request.requestId(), RetroCoreOptionsRequest.NO_SESSION, false,
                status, false, List.of());
    }

    private static boolean isNear(ServerPlayer player, BlockPos pos, double distSq) {
        return player.distanceToSqr(
                pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= distSq;
    }

    private static double controlDistanceSq() {
        int d = RetroSettings.controlDistance();
        return (double) d * d;
    }

    private static double viewSubscribeDistanceSq() {
        int d = RetroSettings.viewSubscribeDistance();
        return (double) d * d;
    }

    private static void withConsole(NetContext ctx, BlockPos pos, Consumer<RetroConsoleBlockEntity> action) {
        if (!(ctx.player() instanceof ServerPlayer player)) return;
        if (!isNear(player, pos, controlDistanceSq())) {
            CONTROL_LOG.debug("[control] rejected: out of range player={} pos={}", player.getUUID(), pos);
            return;
        }
        if (!(player.level().getBlockEntity(pos)
                instanceof RetroConsoleBlockEntity console)) return;
        UUID consoleId = console.getOrAssignConsoleId();
        if (!ServerConsoles.hasEmulator(consoleId)) {
            CONTROL_LOG.debug("[control] rejected: no running Entry console={} booting={}", consoleId, ServerConsoles.isBooting(consoleId));
            return;
        }
        action.accept(console);
    }
}
