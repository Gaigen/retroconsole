package com.retroconsole.network.payload;

import com.retroconsole.network.JpegVideo;
import com.retroconsole.network.RetroAnalogPacket;
import com.retroconsole.network.RetroArtPacket;
import com.retroconsole.network.RetroAudioPayload;
import com.retroconsole.network.RetroAudioSettingsPacket;
import com.retroconsole.network.RetroCoopPacket;
import com.retroconsole.network.RetroCoopRequest;
import com.retroconsole.network.RetroCoopState;
import com.retroconsole.network.RetroCoreOptionsPacket;
import com.retroconsole.network.RetroCoreOptionsRequest;
import com.retroconsole.network.RetroCoreSelectPacket;
import com.retroconsole.network.RetroConsoleAccessPacket;
import com.retroconsole.network.RetroFramePacket;
import com.retroconsole.network.RetroFrameChunk;
import com.retroconsole.network.RetroGameSaves;
import com.retroconsole.network.RetroInputPacket;
import com.retroconsole.network.RetroKeyPacket;
import com.retroconsole.network.RetroLibraryPacket;
import com.retroconsole.network.RetroLibraryRequestPacket;
import com.retroconsole.network.RetroLibraryCoreOptionsRequest;
import com.retroconsole.network.RetroMousePacket;
import com.retroconsole.network.RetroOpenScreenPacket;
import com.retroconsole.network.RetroPointerPacket;
import com.retroconsole.network.RetroPowerOffPacket;
import com.retroconsole.network.RetroSaveStatePacket;
import com.retroconsole.network.RetroTriggersPacket;
import com.retroconsole.network.RetroStopConsolePacket;
import com.retroconsole.network.RetroViewPacket;
import com.retroconsole.network.ServerPayloadHandlers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Every payload the mod speaks, in one place: id, codec and server-side handler.
 *
 * <p>Shared code refers to a payload by its {@link NetPayload} constant, never by
 * a loader's payload class, so {@code NetAccess.sendToPlayer(player, FRAME, frame)}
 * is the only call shape a module needs.
 *
 * <p>Client-side handlers deliberately live in {@code client/ClientPacketHandlers}:
 * they import client-only classes, so keeping them out of this table is what lets
 * the shared code stay free of {@code com.retroconsole.client}.
 */
public final class RetroPayloads {

    private RetroPayloads() {}

    // ---- server to client -------------------------------------------------

    public static final NetPayload<RetroFramePacket> FRAME =
            NetPayload.of("frame", RetroFramePacket.STREAM_CODEC);
    public static final NetPayload<RetroFrameChunk> FRAME_CHUNK =
            NetPayload.of("frame_chunk", RetroFrameChunk.STREAM_CODEC);
    public static final NetPayload<RetroFramePacket> JPEG_FRAME =
            NetPayload.of("frame_jpeg", JpegVideo.STREAM_CODEC);
    public static final NetPayload<RetroAudioPayload> AUDIO =
            NetPayload.of("audio", RetroAudioPayload.STREAM_CODEC);
    public static final NetPayload<RetroStopConsolePacket> STOP_CONSOLE =
            NetPayload.of("stop_console", RetroStopConsolePacket.STREAM_CODEC);
    public static final NetPayload<RetroOpenScreenPacket> OPEN_SCREEN =
            NetPayload.of("open_screen", RetroOpenScreenPacket.STREAM_CODEC);
    public static final NetPayload<RetroLibraryPacket> LIBRARY =
            NetPayload.of("library", RetroLibraryPacket.STREAM_CODEC);
    public static final NetPayload<RetroArtPacket> ART =
            NetPayload.of("art", RetroArtPacket.STREAM_CODEC);
    public static final NetPayload<RetroCoreOptionsPacket> CORE_OPTIONS =
            NetPayload.of("core_options", RetroCoreOptionsPacket.STREAM_CODEC);
    public static final NetPayload<RetroCoreOptionsPacket> CONTROLLER_PORTS =
            NetPayload.of("controller_ports", RetroCoreOptionsPacket.PORTS_CODEC);
    public static final NetPayload<RetroCoopState> COOP_STATE =
            NetPayload.of("coop_state", RetroCoopState.STREAM_CODEC);
    public static final NetPayload<RetroCoreOptionsPacket> EMULATOR_SETTINGS =
            NetPayload.of("emulator_settings", RetroCoreOptionsPacket.LABELLED_CODEC);
    public static final NetPayload<RetroCoreOptionsPacket> LIBRARY_CORE_SETTINGS =
            NetPayload.of("library_core_settings", RetroCoreOptionsPacket.LIBRARY_CODEC);
    public static final NetPayload<RetroGameSaves> GAME_SAVES =
            NetPayload.of("game_saves", RetroGameSaves.STREAM_CODEC);

    // ---- client to server -------------------------------------------------

    public static final NetPayload<RetroPointerPacket> POINTER =
            NetPayload.of("pointer", RetroPointerPacket.STREAM_CODEC);
    public static final NetPayload<RetroKeyPacket> KEY =
            NetPayload.of("key", RetroKeyPacket.STREAM_CODEC);
    public static final NetPayload<RetroMousePacket> MOUSE =
            NetPayload.of("mouse", RetroMousePacket.STREAM_CODEC);
    public static final NetPayload<RetroInputPacket> INPUT =
            NetPayload.of("input", RetroInputPacket.STREAM_CODEC);
    public static final NetPayload<RetroAnalogPacket> ANALOG =
            NetPayload.of("analog", RetroAnalogPacket.STREAM_CODEC);
    public static final NetPayload<RetroViewPacket> VIEW =
            NetPayload.of("view", RetroViewPacket.STREAM_CODEC);
    public static final NetPayload<RetroConsoleAccessPacket> CONSOLE_ACCESS =
            NetPayload.of("console_access", RetroConsoleAccessPacket.STREAM_CODEC);

    public static final NetPayload<RetroCoreSelectPacket> CORE_SELECT =
            NetPayload.of("core_select", RetroCoreSelectPacket.STREAM_CODEC);
    public static final NetPayload<RetroSaveStatePacket> SAVE_STATE =
            NetPayload.of("save_state", RetroSaveStatePacket.STREAM_CODEC);
    public static final NetPayload<RetroPowerOffPacket> POWER_OFF =
            NetPayload.of("power_off", RetroPowerOffPacket.STREAM_CODEC);
    public static final NetPayload<RetroLibraryRequestPacket> LIBRARY_REQUEST =
            NetPayload.of("library_request", RetroLibraryRequestPacket.STREAM_CODEC);
    public static final NetPayload<RetroCoopPacket> COOP =
            NetPayload.of("coop", RetroCoopPacket.STREAM_CODEC);
    public static final NetPayload<RetroAudioSettingsPacket> AUDIO_SETTINGS =
            NetPayload.of("audio_settings", RetroAudioSettingsPacket.STREAM_CODEC);
    public static final NetPayload<RetroTriggersPacket> TRIGGERS =
            NetPayload.of("triggers", RetroTriggersPacket.STREAM_CODEC);
    public static final NetPayload<RetroCoreOptionsRequest> CORE_OPTIONS_REQUEST =
            NetPayload.of("core_options_request", RetroCoreOptionsRequest.STREAM_CODEC);
    public static final NetPayload<RetroCoreOptionsRequest> CONTROLLER_PORTS_REQUEST =
            NetPayload.of("controller_ports_request", RetroCoreOptionsRequest.STREAM_CODEC);
    public static final NetPayload<RetroCoopRequest> COOP_REQUEST =
            NetPayload.of("coop_request", RetroCoopRequest.STREAM_CODEC);
    public static final NetPayload<RetroCoreOptionsRequest> EMULATOR_SETTINGS_REQUEST =
            NetPayload.of("emulator_settings_request", RetroCoreOptionsRequest.STREAM_CODEC);
    public static final NetPayload<RetroLibraryCoreOptionsRequest> LIBRARY_CORE_SETTINGS_REQUEST =
            NetPayload.of("library_core_settings_request", RetroLibraryCoreOptionsRequest.STREAM_CODEC);
    public static final NetPayload<RetroGameSaves.Request> GAME_SAVES_REQUEST =
            NetPayload.of("game_saves_request", RetroGameSaves.Request.STREAM_CODEC);

    public static final List<NetPayload<?>> CLIENT_BOUND = List.<NetPayload<?>>of(
            FRAME, AUDIO, STOP_CONSOLE, OPEN_SCREEN, LIBRARY, ART, FRAME_CHUNK, CORE_OPTIONS, CONTROLLER_PORTS, COOP_STATE,
            EMULATOR_SETTINGS, LIBRARY_CORE_SETTINGS, GAME_SAVES, JPEG_FRAME);

    public static final List<NetPayload<?>> SERVER_BOUND = List.<NetPayload<?>>of(
            POINTER, KEY, MOUSE, INPUT, ANALOG, VIEW, CORE_SELECT, CONSOLE_ACCESS, SAVE_STATE,
            POWER_OFF, LIBRARY_REQUEST, COOP, AUDIO_SETTINGS, TRIGGERS, CORE_OPTIONS_REQUEST, CONTROLLER_PORTS_REQUEST,
            COOP_REQUEST, EMULATOR_SETTINGS_REQUEST, LIBRARY_CORE_SETTINGS_REQUEST, GAME_SAVES_REQUEST);

    public static final List<NetPayload<?>> ALL = all();

    private static List<NetPayload<?>> all() {
        List<NetPayload<?>> all = new ArrayList<>(CLIENT_BOUND);
        all.addAll(SERVER_BOUND);
        return List.copyOf(all);
    }

    // ---- server-side handler table ----------------------------------------

    private static final Map<String, NetHandler<?>> SERVER_HANDLERS = new HashMap<>();

    static {
        server(POINTER, ServerPayloadHandlers::handlePointer);
        server(KEY, ServerPayloadHandlers::handleKey);
        server(MOUSE, ServerPayloadHandlers::handleMouse);
        server(INPUT, ServerPayloadHandlers::handleInput);
        server(ANALOG, ServerPayloadHandlers::handleAnalog);
        server(VIEW, ServerPayloadHandlers::handleView);
        server(CORE_SELECT, ServerPayloadHandlers::handleCoreSelect);
        server(CONSOLE_ACCESS, ServerPayloadHandlers::handleConsoleAccess);
        server(SAVE_STATE, ServerPayloadHandlers::handleSaveState);
        server(POWER_OFF, ServerPayloadHandlers::handlePowerOff);
        server(LIBRARY_REQUEST, ServerPayloadHandlers::handleLibraryRequest);
        server(COOP, ServerPayloadHandlers::handleCoop);
        server(AUDIO_SETTINGS, ServerPayloadHandlers::handleAudioSettings);
        server(TRIGGERS, ServerPayloadHandlers::handleTriggers);
        server(CORE_OPTIONS_REQUEST, ServerPayloadHandlers::handleCoreOptions);
        server(CONTROLLER_PORTS_REQUEST, ServerPayloadHandlers::handleControllerPorts);
        server(COOP_REQUEST, ServerPayloadHandlers::handleCoopRequest);
        server(EMULATOR_SETTINGS_REQUEST, ServerPayloadHandlers::handleEmulatorSettings);
        server(LIBRARY_CORE_SETTINGS_REQUEST, ServerPayloadHandlers::handleLibraryCoreSettings);
        server(GAME_SAVES_REQUEST, ServerPayloadHandlers::handleGameSaves);
    }

    private static <T> void server(NetPayload<T> definition, NetHandler<T> handler) {
        SERVER_HANDLERS.put(definition.id(), handler);
    }

    @SuppressWarnings("unchecked")
    public static <T> NetHandler<T> serverHandler(NetPayload<T> definition) {
        return (NetHandler<T>) require(SERVER_HANDLERS, definition, "server");
    }

    private static NetHandler<?> require(Map<String, NetHandler<?>> table,
                                        NetPayload<?> definition, String side) {
        NetHandler<?> handler = table.get(definition.id());
        if (handler == null) {
            throw new IllegalStateException("No " + side + " handler for payload '" + definition.id() + "'");
        }
        return handler;
    }
}
