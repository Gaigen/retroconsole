package com.retroconsole.platform;

import com.retroconsole.config.ConfigAccess;
import com.retroconsole.config.RetroSettings;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.payload.RetroPayloads;
import net.minecraft.network.PacketSendListener;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.PacketDistributor;

/**
 * Forge implementation of the loader facades (server + common side).
 *
 * <p>Called once from the {@code @Mod} constructor, which runs on both the
 * client and the dedicated server. Client-only wiring (config screen, client
 * lifecycle) lives in {@code client/ForgeClientPlatform} so this class never
 * touches a client-only type.
 */
public final class ForgePlatform {

    private ForgePlatform() {}

    public static void init() {
        NetAccess.setPlayerCapabilities((player, definition) -> definition == RetroPayloads.JPEG_FRAME
                && ForgeNetwork.JPEG_CHANNEL.isRemotePresent(player.connection.connection));
        NetAccess.setPlayerSender((player, definition, value, afterWrite) -> {
            if (definition == RetroPayloads.JPEG_FRAME) {
                player.connection.send(ForgeNetwork.JPEG_CHANNEL.toVanillaPacket(value, NetworkDirection.PLAY_TO_CLIENT),
                        afterWrite == null ? null : PacketSendListener.thenRun(afterWrite));
                return;
            }
            var message = new ForgeNetwork.ToClient(definition, value);
            if (afterWrite == null) {
                ForgeNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), message);
            } else {
                player.connection.send(ForgeNetwork.CHANNEL.toVanillaPacket(message, NetworkDirection.PLAY_TO_CLIENT),
                        PacketSendListener.thenRun(afterWrite));
            }
        });
        NetAccess.setServerSender((definition, value) ->
                ForgeNetwork.CHANNEL.sendToServer(new ForgeNetwork.ToServer(definition, value)));

        // Config values and filesystem roots behind the loader-agnostic facades.
        RetroSettings.setSource(ForgeSettings.INSTANCE);
        RetroPaths.set(ForgePaths.INSTANCE);
        ConfigAccess.setReloader(ForgeConfig::reload);
    }
}
