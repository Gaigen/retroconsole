package com.retroconsole.network;

import com.retroconsole.network.payload.NetPayload;
import net.minecraft.server.level.ServerPlayer;

import java.util.function.Predicate;
import java.util.function.BiPredicate;

/**
 * Loader-agnostic network send access.
 * NeoForge: PacketDistributor. Fabric: ServerPlayNetworking / ClientPlayNetworking.
 *
 * <p>Payload-handler registration and the loader payload wrapper stay in each
 * loader's module; shared code only ever names a {@link NetPayload} definition.
 */
public final class NetAccess {

    private NetAccess() {}

    private static Sender playerSender = (player, definition, value, afterWrite) -> {
        if (afterWrite != null) afterWrite.run();
    };
    private static ServerSender serverSender = (definition, value) -> { };
    private static Predicate<NetPayload<?>> serverCanReceive = definition -> false;
    private static volatile BiPredicate<ServerPlayer, NetPayload<?>> playerCanReceive = (player, definition) -> false;

    public static boolean canSendToPlayer(ServerPlayer player, NetPayload<?> definition) {
        return playerCanReceive.test(player, definition);
    }

    public static void setPlayerCapabilities(BiPredicate<ServerPlayer, NetPayload<?>> canReceive) {
        playerCanReceive = canReceive;
    }

    public static boolean canSendToServer(NetPayload<?> definition) {
        return serverCanReceive.test(definition);
    }

    /** Send a payload to the server from the client. */
    public static <T> void sendToServer(NetPayload<T> definition, T value) {
        serverSender.send(definition, value);
    }

    /** Send a payload to a specific player from the server. */
    public static <T> void sendToPlayer(ServerPlayer player, NetPayload<T> definition, T value) {
        sendToPlayer(player, definition, value, null);
    }

    public static <T> void sendToPlayer(ServerPlayer player, NetPayload<T> definition, T value,
                                        Runnable afterWrite) {
        playerSender.send(player, definition, value, afterWrite);
    }

    /** Called by the loader entrypoint (client side). */
    public static void setServerSender(ServerSender sender) {
        if (sender != null) serverSender = sender;
    }

    public static void setServerCapabilities(Predicate<NetPayload<?>> canReceive) {
        serverCanReceive = canReceive;
    }

    /** Called by the loader entrypoint (both sides). */
    public static void setPlayerSender(Sender sender) {
        if (sender != null) playerSender = sender;
    }

    public interface Sender {
        void send(ServerPlayer player, NetPayload<?> definition, Object value, Runnable afterWrite);
    }

    public interface ServerSender {
        void send(NetPayload<?> definition, Object value);
    }
}
