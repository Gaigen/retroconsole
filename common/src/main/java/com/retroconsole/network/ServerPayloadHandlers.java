package com.retroconsole.network;

import com.retroconsole.block.ConsoleAccess;
import com.retroconsole.block.RetroConsoleBlockEntity;
import com.retroconsole.config.RetroSettings;
import com.retroconsole.library.ArtFiles;
import com.retroconsole.library.GameSystem;
import com.retroconsole.library.RomLibrary;
import com.retroconsole.network.payload.NetContext;
import com.retroconsole.network.payload.RetroPayloads;
import com.retroconsole.platform.RetroConsolePaths;
import com.retroconsole.server.ServerConsoles;
import com.retroconsole.server.ServerPlayStats;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Server-side C2S payload handlers. Loader-agnostic: everything that differs
 * between Forge and Fabric lives behind {@link NetContext} and {@link NetAccess}.
 */
public final class ServerPayloadHandlers {

    private ServerPayloadHandlers() {}

    private static final org.slf4j.Logger CONTROL_LOG = org.slf4j.LoggerFactory.getLogger("RetroConsole-Control");

    public static void handlePointer(RetroPointerPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console -> {
            UUID consoleId = console.getOrAssignConsoleId();
            ServerConsoles.handlePointer(consoleId, pkt.x(), pkt.y(), pkt.pressed());
        }));
    }

    public static void handleKey(RetroKeyPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console ->
                ServerConsoles.handleKey(console.getOrAssignConsoleId(), pkt.key(), pkt.pressed())));
    }

    public static void handleMouse(RetroMousePacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console ->
                ServerConsoles.handleMouse(console.getOrAssignConsoleId(),
                        pkt.dx(), pkt.dy(), pkt.buttons(), pkt.wheel())));
    }

    public static void handleInput(RetroInputPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console -> {
            UUID consoleId = console.getOrAssignConsoleId();
            int port = ServerConsoles.getPort(consoleId, ctx.player().getUUID());
            ServerConsoles.handleInput(consoleId, port, pkt.buttonId(), pkt.pressed());
        }));
    }

    public static void handleAnalog(RetroAnalogPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> withConsole(ctx, pkt.pos(), console -> {
            int port = ServerConsoles.getPort(console.getOrAssignConsoleId(), ctx.player().getUUID());
            var core = console.getCore();
            if (core == null) return;
            core.setAnalog(port, 0, 0, pkt.lx());
            core.setAnalog(port, 0, 1, pkt.ly());
            core.setAnalog(port, 1, 0, pkt.rx());
            core.setAnalog(port, 1, 1, pkt.ry());
        }));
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
            UUID uuid = player.getUUID();
            if (pkt.join()) {
                boolean ok = ServerConsoles.joinCoop(consoleId, uuid);
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        ok ? "[RetroConsole] Joined as Player 2" : "[RetroConsole] P2 slot is taken"));
            } else {
                ServerConsoles.leaveCoop(consoleId, uuid);
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[RetroConsole] Left Player 2 — back to shared P1"));
            }
        });
    }

    /** Muted players stop receiving PCM entirely (saves ~176 KB/s per console). */
    public static void handleAudioSettings(RetroAudioSettingsPacket pkt, NetContext ctx) {
        ctx.enqueue(() -> ServerConsoles.setAudioMuted(ctx.player().getUUID(), pkt.muted()));
    }

    private static RetroConsoleBlockEntity nearbyConsole(ServerPlayer player, BlockPos pos) {
        if (!isNear(player, pos, controlDistanceSq()) || !player.level().isLoaded(pos)) return null;
        return player.level().getBlockEntity(pos) instanceof RetroConsoleBlockEntity console ? console : null;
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
