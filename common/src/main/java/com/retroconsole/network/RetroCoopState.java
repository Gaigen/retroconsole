package com.retroconsole.network;

import com.retroconsole.bridge.LibretroCore;
import com.retroconsole.config.CoreOptionView;
import com.retroconsole.network.codec.ByteBufCodecs;
import com.retroconsole.network.codec.StreamCodec;
import io.netty.buffer.ByteBuf;

import java.util.List;
import java.util.UUID;

public record RetroCoopState(int requestId, UUID session, Status status, int selection, List<Seat> seats) {
    public enum Status { READY, TAKEN, INVALID, STALE, UNAVAILABLE }

    public record Seat(int port, String device, String player) {}

    private static final StreamCodec<ByteBuf, Seat> SEAT_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, Seat::port,
            ByteBufCodecs.stringUtf8(CoreOptionView.MAX_TEXT), Seat::device,
            ByteBufCodecs.stringUtf8(64), Seat::player,
            Seat::new);

    public static final StreamCodec<ByteBuf, RetroCoopState> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RetroCoopState::requestId,
            RetroPackets.UUID_CODEC, RetroCoopState::session,
            ByteBufCodecs.enumValue(Status.values()), RetroCoopState::status,
            ByteBufCodecs.VAR_INT, RetroCoopState::selection,
            ByteBufCodecs.list(SEAT_CODEC, LibretroCore.MAX_PORTS), RetroCoopState::seats,
            RetroCoopState::new);
}
