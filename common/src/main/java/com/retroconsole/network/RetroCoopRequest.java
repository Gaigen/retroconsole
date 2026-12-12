package com.retroconsole.network;

import com.retroconsole.network.codec.ByteBufCodecs;
import com.retroconsole.network.codec.StreamCodec;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;

import java.util.UUID;

public record RetroCoopRequest(BlockPos pos, int requestId, UUID session, int selection) {
    public static final UUID NO_SESSION = new UUID(0, 0);
    public static final int LIST = -3;
    public static final int WATCH = -2;
    public static final int SHARED = -1;

    public static final StreamCodec<ByteBuf, RetroCoopRequest> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BLOCK_POS, RetroCoopRequest::pos,
            ByteBufCodecs.VAR_INT, RetroCoopRequest::requestId,
            RetroPackets.UUID_CODEC, RetroCoopRequest::session,
            ByteBufCodecs.VAR_INT, RetroCoopRequest::selection,
            RetroCoopRequest::new);
}
