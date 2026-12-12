package com.retroconsole.network;

import com.retroconsole.network.codec.ByteBufCodecs;
import com.retroconsole.network.codec.StreamCodec;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;

/** C2S trigger pressures (0..32767) and two digital threshold bits. */
public record RetroTriggersPacket(BlockPos pos, short left, short right, int pressed) {
    public static final StreamCodec<ByteBuf, RetroTriggersPacket> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BLOCK_POS, RetroTriggersPacket::pos,
            ByteBufCodecs.SHORT, RetroTriggersPacket::left,
            ByteBufCodecs.SHORT, RetroTriggersPacket::right,
            ByteBufCodecs.VAR_INT, RetroTriggersPacket::pressed,
            RetroTriggersPacket::new);
}
