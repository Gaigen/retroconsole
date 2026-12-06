package com.retroconsole.client;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * Loader-agnostic client lifecycle hooks.
 * NeoForge: @EventBusSubscriber(Dist.CLIENT) events.
 * Fabric: ClientTickEvents / ClientPlayConnectionEvents.
 */
public final class ClientAccess {

    private ClientAccess() {}

    private static Lifecycle lifecycle = new Lifecycle() {
        public void onClientTick() { }
        public void onPlayerJoin() { }
        public void onPlayerLeave() { }
        public void onRenderGui(float tickDelta) { }
    };
    private static volatile LocalVideo localVideo = (server, player, console, pixels, width, height) -> false;

    public static void setLocalVideo(LocalVideo video) {
        localVideo = video;
    }

    public static boolean offerLocalVideo(MinecraftServer server, ServerPlayer player, UUID console,
                                          int[] pixels, int width, int height) {
        return localVideo.offer(server, player, console, pixels, width, height);
    }

    public interface LocalVideo {
        boolean offer(MinecraftServer server, ServerPlayer player, UUID console, int[] pixels, int width, int height);
    }

    /** Called by the loader entrypoint. */
    public static void setLifecycle(Lifecycle lifecycle) {
        if (lifecycle != null) ClientAccess.lifecycle = lifecycle;
    }

    /** Shared code calls these; loader implementation dispatches to real events. */
    public static void fireClientTick() {
        lifecycle.onClientTick();
    }

    public static void firePlayerJoin() {
        lifecycle.onPlayerJoin();
    }

    public static void firePlayerLeave() {
        lifecycle.onPlayerLeave();
    }

    public static void fireRenderGui(float tickDelta) {
        lifecycle.onRenderGui(tickDelta);
    }

    public interface Lifecycle {
        void onClientTick();
        void onPlayerJoin();
        void onPlayerLeave();
        void onRenderGui(float tickDelta);
    }
}
