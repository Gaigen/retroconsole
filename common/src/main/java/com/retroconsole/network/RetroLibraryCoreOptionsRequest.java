package com.retroconsole.network;

import com.retroconsole.config.CoreOptionView;
import com.retroconsole.network.codec.ByteBufCodecs;
import com.retroconsole.network.codec.StreamCodec;
import io.netty.buffer.ByteBuf;

public record RetroLibraryCoreOptionsRequest(String coreId, String romId, RetroCoreOptionsRequest options) {
    public static final StreamCodec<ByteBuf, RetroLibraryCoreOptionsRequest> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.stringUtf8(CoreOptionView.MAX_KEY), RetroLibraryCoreOptionsRequest::coreId,
            ByteBufCodecs.stringUtf8(512), RetroLibraryCoreOptionsRequest::romId,
            RetroCoreOptionsRequest.STREAM_CODEC, RetroLibraryCoreOptionsRequest::options,
            RetroLibraryCoreOptionsRequest::new);
}
