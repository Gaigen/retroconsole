package com.retroconsole.network;

import com.retroconsole.network.codec.ByteBufCodecs;
import com.retroconsole.network.codec.StreamCodec;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;

import java.util.List;

public record RetroGameSaves(int requestId, Status status, List<File> files) {
    public enum Kind { BATTERY, MANUAL, AUTO }
    public enum Action { LIST, ARCHIVE, RESTORE, SWAP }
    public enum Status { READY, UPDATED, IN_USE, UNAVAILABLE, CONFLICT, IO_ERROR }

    public record Request(BlockPos pos, int requestId, String romId, Kind kind, Action action) {
        public static final StreamCodec<ByteBuf, Request> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.BLOCK_POS, Request::pos,
                ByteBufCodecs.VAR_INT, Request::requestId,
                ByteBufCodecs.stringUtf8(512), Request::romId,
                ByteBufCodecs.enumValue(Kind.values()), Request::kind,
                ByteBufCodecs.enumValue(Action.values()), Request::action,
                Request::new);
    }

    /** A zero timestamp means the file does not exist. */
    public record File(Kind kind, long modified, long archived) {}

    private static final StreamCodec<ByteBuf, File> FILE = StreamCodec.composite(
            ByteBufCodecs.enumValue(Kind.values()), File::kind,
            ByteBufCodecs.VAR_LONG, File::modified,
            ByteBufCodecs.VAR_LONG, File::archived,
            File::new);

    public static final StreamCodec<ByteBuf, RetroGameSaves> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RetroGameSaves::requestId,
            ByteBufCodecs.enumValue(Status.values()), RetroGameSaves::status,
            ByteBufCodecs.list(FILE, Kind.values().length), RetroGameSaves::files,
            RetroGameSaves::new);
}
