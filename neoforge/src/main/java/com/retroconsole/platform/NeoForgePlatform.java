package com.retroconsole.platform;

import com.retroconsole.config.ConfigAccess;
import com.retroconsole.config.RetroSettings;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.payload.RetroPayloads;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/**
 * NeoForge implementation of the loader facades (server + common side).
 *
 * <p>Called once from the {@code @Mod} constructor, which runs on both the
 * client and the dedicated server. Client-only wiring (config screen, client
 * lifecycle) lives in {@code client/NeoForgeClientPlatform} so this class never
 * touches a client-only type.
 */
public final class NeoForgePlatform {

    private NeoForgePlatform() {}

    public static void init() {
        NetAccess.setPlayerCapabilities((player, definition) -> definition == RetroPayloads.JPEG_FRAME
                && NetworkRegistry.hasChannel(player.connection, NeoPayload.type(definition).id()));
        NetAccess.setPlayerSender((player, definition, value, afterWrite) -> {
            var payload = NeoPayload.create(definition, value);
            if (afterWrite == null) PacketDistributor.sendToPlayer(player, payload);
            else player.connection.send(new ClientboundCustomPayloadPacket(payload), PacketSendListener.thenRun(afterWrite));
        });
        NetAccess.setServerSender((definition, value) ->
                PacketDistributor.sendToServer(NeoPayload.create(definition, value)));

        // Config values and filesystem roots behind the loader-agnostic facades.
        RetroSettings.setSource(NeoForgeSettings.INSTANCE);
        RetroPaths.set(NeoForgePaths.INSTANCE);
        ConfigAccess.setReloader(NeoForgeConfig::reload);
    }
}
