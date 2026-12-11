package com.retroconsole.server;

import com.retroconsole.client.ClientAccess;
import com.retroconsole.emu.LibretroRuntime;
import com.retroconsole.emu.ThreadedEmulatorRuntime;
import com.retroconsole.config.RetroSettings;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.JpegVideo;
import com.retroconsole.network.RetroAudioPayload;
import com.retroconsole.network.RetroFramePacket;
import com.retroconsole.network.RetroFrameChunk;
import com.retroconsole.network.payload.RetroPayloads;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sends libretro emulator frames and audio over the network at the core's
 * native frame rate, independent of Minecraft's {@code ServerTickEvent}.
 *
 * <p>IMPORTANT: video and audio are sent ONLY to real recipients: players who
 * opened the console screen ({@link ServerConsoles#viewers}) and players near the
 * TV block. With no recipients, frames are not polled at all (the emulator keeps
 * ticking, but we spend no readback, network, or client allocations).
 *
 * <p>OPTIMIZATION: each frame is compressed once and one packet is sent to all
 * (same approach as RetroAudioPayload). World viewers (not in TvScreen) get a
 * downscaled copy — the in-world TV block does not need full resolution.
 */
public class FrameSenderThread extends Thread {

    private static final Logger LOGGER = LoggerFactory.getLogger("FrameSender-Thread");

    private final UUID consoleId;
    private final ThreadedEmulatorRuntime threaded;
    private final LibretroRuntime runtime;

    private int[] buf;
    private int[] scaledBuf = new int[0];
    private RetroFramePacket.Encoder encoder;
    private JpegVideo.Encoder jpegEncoder;
    private final Set<ServerPlayer> writingVideo = ConcurrentHashMap.newKeySet();
    private long nextFrameId;
    private static final int MAX_SINGLE_FRAME_BYTES = 900 * 1024;
    private short[] audioChunk = new short[4096];
    private volatile boolean running = true;
    private long lastBatterySaveNs = System.nanoTime();

    /* Video stats window: sent fps, bytes/frame and packet build cost. */
    private long statsFrames;
    private long statsBytes;
    private long statsBuildNs;
    private long statsWindowNs = System.nanoTime();

    FrameSenderThread(UUID consoleId, ThreadedEmulatorRuntime threaded, LibretroRuntime runtime) {
        super("retro-frame-sender-" + consoleId);
        setDaemon(true);
        this.consoleId = consoleId;
        this.threaded = threaded;
        this.runtime = runtime;
        // Size buffer up front: pollFrame with an empty array would return false
        // and the resize logic would never run.
        int w = Math.max(1, runtime.getWidth());
        int h = Math.max(1, runtime.getHeight());
        this.buf = new int[w * h];
    }

    @Override
    public void run() {
        try {
            long next = System.nanoTime();
            boolean lockstep = runtime.getCore().prefersAvLockstep();
            while (running) {
                if (lockstep) {
                    runLockstepFrame();
                    continue;
                }

                double fps = Math.max(1.0, runtime.getCore().getTimingFps());
                long periodNs = (long) (1_000_000_000L / fps);
                long deadline = next + periodNs;
                sleepUntil(deadline);
                if (!running) break;
                next = deadline;

                maybeAutosaveBattery();

                MinecraftServer server = ServerAccess.getCurrentServer();
                if (!canSendToServer(server)) continue;

                List<ServerPlayer> players = snapshotPlayers(server);

                // Audio: drain the ring every tick (otherwise it overflows), but send only to listeners.
                int n = runtime.readAudio(audioChunk);
                List<ServerPlayer> audioTo = audioRecipients(players);
                if (n > 0 && !audioTo.isEmpty()) {
                    dispatchAudio(server, n, audioTo);
                }

                // Video: no recipients — do not even poll a frame.
                // newFrame stays true and drainHwFrame skips readback
                // (see skip in LibretroCoreWindows.drainHwFrame).
                List<ServerPlayer> videoTo = recipients(players, ServerConsoles.videoDistance());
                if (videoTo.isEmpty()) continue;

                if (!pollFrameResized()) continue;

                int w = threaded.getCurrentWidth();
                int h = threaded.getCurrentHeight();
                if (w <= 0 || h <= 0) continue;

                sendVideoFrame(server, w, h, videoTo);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            LOGGER.error("FrameSenderThread crashed for {}", consoleId, t);
        } finally {
            if (encoder != null) encoder.close();
            if (jpegEncoder != null) jpegEncoder.close();
        }
    }

    /** PCSX2: wait for a frame from the emulator, drain all PCM for this retro_run. */
    private void runLockstepFrame() throws InterruptedException {
        while (running && !threaded.hasNewFrame()) {
            Thread.sleep(1, 0);
        }
        if (!running) return;

        maybeAutosaveBattery();

        MinecraftServer server = ServerAccess.getCurrentServer();
        if (!canSendToServer(server)) {
            // Must clear the frame flag and drain the audio ring, or the outer loop becomes a busy-loop.
            threaded.pollFrame(buf);
            drainAudioRing();
            return;
        }

        List<ServerPlayer> players = snapshotPlayers(server);
        List<ServerPlayer> videoTo = recipients(players, ServerConsoles.videoDistance());
        List<ServerPlayer> audioTo = audioRecipients(players);

        // Drain this retro_run's audio always (the ring is not elastic).
        int avail = runtime.getAudioAvailable();
        if (avail > audioChunk.length) {
            audioChunk = new short[avail];
        }
        int n = avail > 0 ? runtime.readAudio(audioChunk, avail) : 0;

        if (videoTo.isEmpty()) {
            // Nobody needs the frame: clear the flag and exit.
            threaded.pollFrame(buf);
            if (n > 0 && !audioTo.isEmpty()) dispatchAudio(server, n, audioTo);
            return;
        }

        if (!pollFrameResized()) return;

        int w = threaded.getCurrentWidth();
        int h = threaded.getCurrentHeight();
        if (w <= 0 || h <= 0) return;

        if (n > 0 && !audioTo.isEmpty()) dispatchAudio(server, n, audioTo);
        sendVideoFrame(server, w, h, videoTo);
    }

    /**
     * Polls a frame; on resolution change resizes the buffer and repolls.
     * @return true if {@link #buf} holds a valid frame.
     */
    private boolean pollFrameResized() {
        if (!threaded.pollFrame(buf)) return false;
        int w = threaded.getCurrentWidth();
        int h = threaded.getCurrentHeight();
        if (w <= 0 || h <= 0) return false;
        int needed = w * h;
        if (buf.length != needed) {
            buf = new int[needed];
            return threaded.pollFrame(buf);
        }
        return true;
    }

    /**
     * Players who need the stream: watching TvScreen or standing within range.
     * Previously duplicated as videoRecipients/audioRecipients.
     */
    private List<ServerPlayer> recipients(List<ServerPlayer> players, int distance) {
        BlockPos consolePos = ServerConsoles.getPosition(consoleId);
        Set<UUID> viewers = ServerConsoles.viewers(consoleId);
        long rSq = (long) distance * distance;
        List<ServerPlayer> out = new ArrayList<>(2);
        for (ServerPlayer p : players) {
            if (p.hasDisconnected()) continue;
            if (viewers.contains(p.getUUID())) {
                out.add(p);
                continue;
            }
            if (p.distanceToSqr(
                    consolePos.getX() + 0.5, consolePos.getY() + 0.5, consolePos.getZ() + 0.5) <= rSq) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * Audio listeners minus clients that muted console volume.
     * Muting is announced once per change (RetroAudioSettingsPacket), so a silent
     * client costs no bandwidth — the PCM is neither encoded nor sent for them.
     */
    private List<ServerPlayer> audioRecipients(List<ServerPlayer> players) {
        List<ServerPlayer> out = recipients(players, ServerConsoles.audioDistance());
        out.removeIf(p -> ServerConsoles.isAudioMuted(p.getUUID()));
        return out;
    }

    /** Interleaved stereo 16-bit LE — no downmix to mono (fewer artifacts). */
    private void dispatchAudio(MinecraftServer server, int nShorts, List<ServerPlayer> recipients) {
        if (nShorts <= 0 || !canSendToServer(server)) return;
        byte[] pcm = new byte[nShorts * 2];
        for (int i = 0; i < nShorts; i++) {
            short s = audioChunk[i];
            int b = i * 2;
            pcm[b] = (byte) s;
            pcm[b + 1] = (byte) (s >> 8);
        }
        int sr = (int) Math.round(runtime.getAudioSampleRate());
        BlockPos consolePos = ServerConsoles.getPosition(consoleId);
        RetroAudioPayload packet = new RetroAudioPayload(consoleId, consolePos, sr, pcm);
        for (ServerPlayer player : recipients) {
            if (!canSendToServer(server)) return;
            if (player.hasDisconnected()) continue;
            NetAccess.sendToPlayer(player, RetroPayloads.AUDIO, packet);
        }
    }

    /**
     * Each encoded frame is shared by viewers using its resolution and format.
     *
     * <p>TvScreen viewers get full resolution; others (in-world TV block) are
     * downscaled to {@link RetroSettings#worldMaxWidth()}.
     */
    private void sendVideoFrame(MinecraftServer server, int w, int h, List<ServerPlayer> recipients) {
        if (!canSendToServer(server)) return;
        writingVideo.removeIf(ServerPlayer::hasDisconnected);

        Set<UUID> viewers = ServerConsoles.viewers(consoleId);
        int quality = RetroSettings.remoteJpegQuality();
        boolean useJpeg = quality > 0 && (long) w * h >= 640 * 360;
        List<ServerPlayer> fullRes = new ArrayList<>(recipients.size());
        List<ServerPlayer> jpeg = new ArrayList<>(recipients.size());
        List<ServerPlayer> worldRes = new ArrayList<>(recipients.size());
        for (ServerPlayer p : recipients) {
            if (p.hasDisconnected() || writingVideo.contains(p)) continue;
            if (viewers.contains(p.getUUID())) {
                if (ClientAccess.offerLocalVideo(server, p, consoleId, buf, w, h)) continue;
                if (useJpeg && NetAccess.canSendToPlayer(p, RetroPayloads.JPEG_FRAME)) jpeg.add(p);
                else fullRes.add(p);
            } else {
                worldRes.add(p);
            }
        }

        if (!jpeg.isEmpty()) {
            long buildStartNs = System.nanoTime();
            if (jpegEncoder == null) jpegEncoder = new JpegVideo.Encoder();
            RetroFramePacket frame = jpegEncoder.encode(consoleId, buf, w, h, quality);
            if (frame == null) {
                fullRes.addAll(jpeg);
            } else {
                noteVideoStats(frame.compressedFrame().length, System.nanoTime() - buildStartNs);
                for (ServerPlayer player : jpeg) {
                    if (!canSendToServer(server)) return;
                    if (!player.hasDisconnected()) {
                        NetAccess.sendToPlayer(player, RetroPayloads.JPEG_FRAME, frame, trackVideo(player));
                    }
                }
            }
        }

        RetroFramePacket fullPacket = null;
        if (!fullRes.isEmpty()) {
            long buildStartNs = System.nanoTime();
            fullPacket = encode(buf, w, h);
            noteVideoStats(fullPacket.compressedFrame().length, System.nanoTime() - buildStartNs);
            for (ServerPlayer player : fullRes) {
                if (!canSendToServer(server)) return;
                NetAccess.sendToPlayer(player, RetroPayloads.FRAME, fullPacket);
            }
        }

        if (!worldRes.isEmpty()) {
            long buildStartNs = System.nanoTime();
            int sw = w;
            int sh = h;
            int[] worldPixels = buf;
            if (w > RetroSettings.worldMaxWidth()) {
                sw = RetroSettings.worldMaxWidth();
                sh = Math.max(1, Math.round((float) h * sw / w));
                downscale(buf, w, h, sw, sh);
                worldPixels = scaledBuf;
            }
            var remaining = new ArrayList<ServerPlayer>(worldRes.size());
            for (ServerPlayer player : worldRes) {
                if (!ClientAccess.offerLocalVideo(server, player, consoleId, worldPixels, sw, sh)) remaining.add(player);
            }
            if (remaining.isEmpty()) return;
            RetroFramePacket worldPacket = sw == w && fullPacket != null
                    ? fullPacket : encode(worldPixels, sw, sh);
            if (worldPacket != fullPacket) {
                noteVideoStats(worldPacket.compressedFrame().length,
                        System.nanoTime() - buildStartNs);
            }
            sendFrame(server, worldPacket, remaining);
        }
    }

    private RetroFramePacket encode(int[] pixels, int width, int height) {
        if (encoder == null) encoder = new RetroFramePacket.Encoder();
        return encoder.encode(consoleId, pixels, width, height);
    }

    /** Send large frames in ordered parts; never recompress or reduce resolution. */
    private void sendFrame(MinecraftServer server, RetroFramePacket packet, List<ServerPlayer> recipients) {
        if (packet.compressedFrame().length <= MAX_SINGLE_FRAME_BYTES) {
            for (ServerPlayer player : recipients) {
                if (!canSendToServer(server)) return;
                if (!player.hasDisconnected()) {
                    NetAccess.sendToPlayer(player, RetroPayloads.FRAME, packet, trackVideo(player));
                }
            }
        } else {
            var chunks = RetroFrameChunk.split(packet, nextFrameId++);
            for (ServerPlayer player : recipients) {
                for (int i = 0; i < chunks.size(); i++) {
                    if (!canSendToServer(server)) return;
                    if (player.hasDisconnected()) break;
                    var afterWrite = i == chunks.size() - 1 ? trackVideo(player) : null;
                    NetAccess.sendToPlayer(player, RetroPayloads.FRAME_CHUNK, chunks.get(i), afterWrite);
                }
            }
        }
    }

    // Let Netty finish the last write before queuing another frame for this player.
    private Runnable trackVideo(ServerPlayer player) {
        writingVideo.add(player);
        return () -> writingVideo.remove(player);
    }

    /**
     * Every 10 s while frames are streaming: fps, compressed KB per frame and the
     * time spent encoding the frame. The KB/s number is
     * what Minecraft's Netty then re-compresses and puts on the wire — if it is in
     * the megabytes per second, the stream is what makes the server feel laggy.
     */
    private void noteVideoStats(int bytes, long buildNs) {
        statsFrames++;
        statsBytes += bytes;
        statsBuildNs += buildNs;
        long now = System.nanoTime();
        long windowNs = now - statsWindowNs;
        if (windowNs < 10_000_000_000L) return;
        long frames = statsFrames;
        LOGGER.info("video {} fps, {} KB/frame, {} KB/s, packet build {} ms/frame",
                Math.round(frames * 1e9 / windowNs),
                Math.round(statsBytes / 1024.0 / Math.max(1, frames)),
                Math.round(statsBytes / 1024.0 * 1e9 / windowNs),
                Math.round(statsBuildNs / 1e6 / Math.max(1, frames)));
        statsFrames = 0;
        statsBytes = 0;
        statsBuildNs = 0;
        statsWindowNs = now;
    }

    /**
     * Area-average downscale for the in-world screen block.
     *
     * <p>Nearest neighbor drops whole columns and rows when the ratio is not an
     * integer — 768 -> 480 loses 2 of every 5 columns, and with them parts of 1px
     * glyph stems: RPG Maker text came out as "Ker bindings". Averaging the source
     * box keeps every pixel's contribution, so small text survives the reduction.
     * Each output pixel reads at most a 2x2 box.
     */
    private void downscale(int[] src, int w, int h, int sw, int sh) {
        if (scaledBuf.length < sw * sh) {
            scaledBuf = new int[sw * sh];
        }
        for (int y = 0; y < sh; y++) {
            int sy0 = (int) ((long) y * h / sh);
            int sy1 = Math.max(sy0 + 1, (int) ((long) (y + 1) * h / sh));
            int rowDst = y * sw;
            for (int x = 0; x < sw; x++) {
                int sx0 = (int) ((long) x * w / sw);
                int sx1 = Math.max(sx0 + 1, (int) ((long) (x + 1) * w / sw));
                int r = 0, g = 0, b = 0, n = 0;
                for (int sy = sy0; sy < sy1; sy++) {
                    int rowSrc = sy * w;
                    for (int sx = sx0; sx < sx1; sx++) {
                        int px = src[rowSrc + sx];
                        r += (px >> 16) & 0xFF;
                        g += (px >> 8) & 0xFF;
                        b += px & 0xFF;
                        n++;
                    }
                }
                scaledBuf[rowDst + x] = 0xFF000000
                        | ((r / n) << 16) | ((g / n) << 8) | (b / n);
            }
        }
    }

    /** Drain the audio ring without sending (prevents overflow). */
    private void drainAudioRing() {
        int avail = runtime.getAudioAvailable();
        if (avail <= 0) return;
        if (avail > audioChunk.length) audioChunk = new short[avail];
        runtime.readAudio(audioChunk, avail);
    }

    private void maybeAutosaveBattery() {
        long now = System.nanoTime();
        long periodNs = RetroSettings.batteryAutosaveSeconds() * 1_000_000_000L;
        if (now - lastBatterySaveNs < periodNs) return;
        lastBatterySaveNs = now;
        runtime.saveBattery();
    }

    private static void sleepUntil(long deadline) throws InterruptedException {
        long sleepNs = deadline - System.nanoTime();
        if (sleepNs > 0) {
            Thread.sleep(sleepNs / 1_000_000L, (int) (sleepNs % 1_000_000L));
        }
    }

    private boolean canSendToServer(MinecraftServer server) {
        return running && server != null && server.isRunning();
    }

    private static List<ServerPlayer> snapshotPlayers(MinecraftServer server) {
        try {
            return new ArrayList<>(server.getPlayerList().getPlayers());
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    void stopSender() {
        running = false;
        interrupt();
    }

    void stopAndJoin() {
        stopSender();
        boolean interrupted = false;
        while (isAlive()) {
            try {
                join();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
