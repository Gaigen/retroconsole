package com.retroconsole.network;

import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import com.retroconsole.network.codec.ByteBufCodecs;
import com.retroconsole.network.codec.StreamCodec;

import java.util.UUID;

/** C2S edit request for the block whose library the administrator opened. */
public record RetroConsoleAccessPacket(BlockPos pos, UUID consoleId, String folder, String rom, String core) {
    public static final int MAX_FIELD_LENGTH = RetroPackets.MAX_STR;

    public static final StreamCodec<ByteBuf, RetroConsoleAccessPacket> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BLOCK_POS, RetroConsoleAccessPacket::pos,
            RetroPackets.UUID_CODEC, RetroConsoleAccessPacket::consoleId,
            ByteBufCodecs.stringUtf8(RetroPackets.MAX_STR), RetroConsoleAccessPacket::folder,
            ByteBufCodecs.stringUtf8(RetroPackets.MAX_STR), RetroConsoleAccessPacket::rom,
            ByteBufCodecs.stringUtf8(RetroPackets.MAX_STR), RetroConsoleAccessPacket::core,
            RetroConsoleAccessPacket::new);
}
