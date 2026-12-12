package com.retroconsole.network;

import com.retroconsole.bridge.LibretroCore;
import com.retroconsole.config.CoreOptionView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Reads and edits settings for an already running core. The caller authorizes edits. */
public final class CoreSessionSettings {
    private static final Logger LOGGER = LoggerFactory.getLogger(CoreSessionSettings.class);

    private CoreSessionSettings() {}

    public static RetroCoreOptionsPacket apply(LibretroCore core, RetroCoreOptionsRequest request, boolean writable) {
        if (core == null || request.action().isProbe()) {
            return optionsError(request, RetroCoreOptionsPacket.Status.UNAVAILABLE);
        }
        UUID session = core.coreOptionSession();
        var action = request.action();
        boolean list = action.isList();
        if (!list && !session.equals(request.session())) {
            return optionsError(request, RetroCoreOptionsPacket.Status.STALE);
        }
        var status = RetroCoreOptionsPacket.Status.READY;
        try {
            if (action.isEdit()) {
                if (!writable) return optionsError(request, RetroCoreOptionsPacket.Status.FORBIDDEN);
                boolean saved = action.isPort()
                        ? core.saveControllerPort(request.keyOrQuery(), request.value(), action.isReset())
                        : core.saveCoreOption(request.keyOrQuery(), request.value(), action.isReset());
                status = saved ? RetroCoreOptionsPacket.Status.SAVED : RetroCoreOptionsPacket.Status.INVALID;
            }
            String key = list ? null : request.keyOrQuery();
            CoreOptionView.Page page = action.isPort() ? core.controllerPortMenu(key)
                    : core.coreOptionMenu(list ? request.keyOrQuery() : "", request.page(), key,
                            list ? CoreOptionView.Filter.fromId(request.value()) : CoreOptionView.Filter.ALL);
            return new RetroCoreOptionsPacket(request.requestId(), session, writable, status,
                    page.hasMore(), page.options());
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not access settings for {}", core.getCorePath(), e);
            return optionsError(request, RetroCoreOptionsPacket.Status.IO_ERROR);
        }
    }

    private static RetroCoreOptionsPacket optionsError(RetroCoreOptionsRequest request, RetroCoreOptionsPacket.Status status) {
        return new RetroCoreOptionsPacket(request.requestId(), RetroCoreOptionsRequest.NO_SESSION, false,
                status, false, List.of());
    }
}
