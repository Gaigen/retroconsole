package com.retroconsole.network;

import com.retroconsole.config.CoreOptionView;
import com.retroconsole.network.codec.ByteBufCodecs;
import com.retroconsole.network.codec.StreamCodec;
import io.netty.buffer.ByteBuf;

import java.util.List;
import java.util.UUID;

public record RetroCoreOptionsPacket(int requestId, UUID session, boolean editable, Status status,
                                     boolean hasMore, List<CoreOptionView> options) {
    public enum Status { READY, SAVED, UNAVAILABLE, FORBIDDEN, INVALID, IO_ERROR, STALE, IN_USE }

    private static final StreamCodec<ByteBuf, String> TEXT = ByteBufCodecs.stringUtf8(CoreOptionView.MAX_TEXT);
    private static final StreamCodec<ByteBuf, CoreOptionView.Value> VALUE = StreamCodec.composite(
            TEXT, CoreOptionView.Value::text,
            ByteBufCodecs.enumValue(CoreOptionView.Source.values()), CoreOptionView.Value::source,
            CoreOptionView.Value::new);
    private static final StreamCodec<ByteBuf, CoreOptionView.Value> LABELLED_VALUE = StreamCodec.composite(
            TEXT, CoreOptionView.Value::text,
            TEXT, CoreOptionView.Value::label,
            ByteBufCodecs.enumValue(CoreOptionView.Source.values()), CoreOptionView.Value::source,
            CoreOptionView.Value::new);
    private static final StreamCodec<ByteBuf, CoreOptionView.Choice> CHOICE = StreamCodec.composite(
            TEXT, CoreOptionView.Choice::value,
            TEXT, CoreOptionView.Choice::label,
            CoreOptionView.Choice::new);
    public static final StreamCodec<ByteBuf, RetroCoreOptionsPacket> STREAM_CODEC = forChoices(VALUE,
            ByteBufCodecs.list(TEXT, 128).map(values -> values.stream()
                            .map(value -> new CoreOptionView.Choice(value, value)).toList(),
                    choices -> choices.stream().map(CoreOptionView.Choice::value).toList()));

    public static final StreamCodec<ByteBuf, RetroCoreOptionsPacket> PORTS_CODEC = forChoices(VALUE,
            ByteBufCodecs.list(CHOICE, 256));

    public static final StreamCodec<ByteBuf, RetroCoreOptionsPacket> LABELLED_CODEC = forChoices(LABELLED_VALUE,
            ByteBufCodecs.list(CHOICE, 128));

    public static final StreamCodec<ByteBuf, RetroCoreOptionsPacket> LIBRARY_CODEC = forChoices(LABELLED_VALUE,
            ByteBufCodecs.list(CHOICE, 256));

    private static StreamCodec<ByteBuf, RetroCoreOptionsPacket> forChoices(
            StreamCodec<ByteBuf, CoreOptionView.Value> value,
            StreamCodec<ByteBuf, List<CoreOptionView.Choice>> choices) {
        StreamCodec<ByteBuf, CoreOptionView> row = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(CoreOptionView.MAX_KEY), CoreOptionView::key,
                TEXT, CoreOptionView::description,
                value, CoreOptionView::running,
                value, CoreOptionView::next,
                ByteBufCodecs.BOOL, CoreOptionView::hasOverride,
                choices, CoreOptionView::choices,
                CoreOptionView::new);
        return StreamCodec.composite(
                ByteBufCodecs.VAR_INT, RetroCoreOptionsPacket::requestId,
                RetroPackets.UUID_CODEC, RetroCoreOptionsPacket::session,
                ByteBufCodecs.BOOL, RetroCoreOptionsPacket::editable,
                ByteBufCodecs.enumValue(Status.values()), RetroCoreOptionsPacket::status,
                ByteBufCodecs.BOOL, RetroCoreOptionsPacket::hasMore,
                ByteBufCodecs.list(row, CoreOptionView.PAGE_SIZE),
                RetroCoreOptionsPacket::options, RetroCoreOptionsPacket::new);
    }
}
