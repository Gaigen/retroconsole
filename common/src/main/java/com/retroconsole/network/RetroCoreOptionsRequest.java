package com.retroconsole.network;

import com.retroconsole.config.CoreOptionView;
import com.retroconsole.network.codec.ByteBufCodecs;
import com.retroconsole.network.codec.StreamCodec;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;

import java.util.UUID;

public record RetroCoreOptionsRequest(BlockPos pos, int requestId, UUID session, Action action,
                                      String keyOrQuery, String value, int page) {
    public enum Action {
        LIST, DETAIL, SET, RESET, PORT_LIST, PORT_DETAIL, PORT_SET, PORT_RESET, PROBE, PORT_PROBE;

        public boolean isPort() {
            return this == PORT_LIST || this == PORT_DETAIL || this == PORT_SET || this == PORT_RESET || this == PORT_PROBE;
        }

        public boolean isList() {
            return this == LIST || this == PORT_LIST || isProbe();
        }

        public boolean isProbe() { return this == PROBE || this == PORT_PROBE; }

        public boolean isReset() {
            return this == RESET || this == PORT_RESET;
        }

        public boolean isEdit() {
            return isReset() || this == SET || this == PORT_SET;
        }
    }

    public static final UUID NO_SESSION = new UUID(0, 0);
    private static final StreamCodec<ByteBuf, Action> ACTION = ByteBufCodecs.enumValue(Action.values());
    private static final StreamCodec<ByteBuf, String> KEY = ByteBufCodecs.stringUtf8(CoreOptionView.MAX_KEY);
    private static final StreamCodec<ByteBuf, String> VALUE = ByteBufCodecs.stringUtf8(CoreOptionView.MAX_TEXT);

    public static final StreamCodec<ByteBuf, RetroCoreOptionsRequest> STREAM_CODEC = new StreamCodec<>() {
        @Override public RetroCoreOptionsRequest decode(ByteBuf buffer) {
            return new RetroCoreOptionsRequest(ByteBufCodecs.BLOCK_POS.decode(buffer), ByteBufCodecs.VAR_INT.decode(buffer),
                    RetroPackets.UUID_CODEC.decode(buffer), ACTION.decode(buffer), KEY.decode(buffer),
                    VALUE.decode(buffer), ByteBufCodecs.VAR_INT.decode(buffer));
        }

        @Override public void encode(ByteBuf buffer, RetroCoreOptionsRequest request) {
            ByteBufCodecs.BLOCK_POS.encode(buffer, request.pos());
            ByteBufCodecs.VAR_INT.encode(buffer, request.requestId());
            RetroPackets.UUID_CODEC.encode(buffer, request.session());
            ACTION.encode(buffer, request.action());
            KEY.encode(buffer, request.keyOrQuery());
            VALUE.encode(buffer, request.value());
            ByteBufCodecs.VAR_INT.encode(buffer, request.page());
        }
    };
}
