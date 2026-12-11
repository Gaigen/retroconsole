package com.retroconsole.phonegames;

import com.retroconsole.client.input.RetroInputSender;
import com.retroconsole.client.library.SaveStates;
import com.retroconsole.emu.CoreManager;
import com.retroconsole.emu.LibretroRuntime;
import com.retroconsole.emu.SaveAccess;
import com.retroconsole.library.RomLibrary;
import com.retroconsole.network.CoreSessionSettings;
import com.retroconsole.network.RetroFrameChunk;
import com.retroconsole.network.RetroCoreOptionsPacket;
import com.retroconsole.network.RetroCoreOptionsRequest;
import com.retroconsole.platform.PlayerPaths;
import com.retroconsole.platform.SaveStateManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class LocalGameSession implements RetroInputSender.LocalTarget {
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalGameSession.class);

    enum Status { LOADING, PLAYING, CLOSING, CLOSED, BUSY, OPEN_FAILED, RESUME_FAILED, SAVE_FAILED, GAME_FAILED }

    private final RomLibrary.Rom game;
    private final PlayerPaths paths;
    private final Path thumbnail;
    private final ScheduledThreadPoolExecutor worker;
    private final Frame frame = new Frame();

    private volatile Status status = Status.LOADING;
    private volatile boolean closing;
    private static final Analog NEUTRAL_ANALOG = new Analog((short) 0, (short) 0, (short) 0, (short) 0);
    private static final Triggers NEUTRAL_TRIGGERS = new Triggers((short) 0, (short) 0, 0);
    private record Analog(short leftX, short leftY, short rightX, short rightY) {}
    private record Triggers(short left, short right, int pressed) {}

    private volatile int buttons;
    private volatile Analog analog = NEUTRAL_ANALOG;
    private volatile Triggers triggers = NEUTRAL_TRIGGERS;
    private volatile float volume = 1;

    // The following fields are confined to the emulation worker.
    private LibretroRuntime runtime;
    private PhoneGameAudio audio;
    private int appliedButtons;
    private Analog appliedAnalog = NEUTRAL_ANALOG;
    private Triggers appliedTriggers = NEUTRAL_TRIGGERS;
    private long framePeriod;
    private long nextFrame;

    LocalGameSession(Path core, RomLibrary.Rom game, PlayerPaths paths, boolean resume) {
        this.game = game;
        this.paths = paths;
        this.thumbnail = SaveStates.thumbFor(game.id());
        worker = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "phone-game-emulator");
            thread.setDaemon(true);
            return thread;
        });
        worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        worker.execute(() -> boot(core, resume));
    }

    private void boot(Path core, boolean resume) {
        if (closing) return;
        try {
            var manager = new CoreManager(core.getParent(), paths.systemDir(), paths.saveDir());
            runtime = SaveAccess.openPhone(() -> manager.loadCoreAndGame(core, game.path(), paths));
            if (runtime == null) {
                finish(Status.OPEN_FAILED);
                return;
            }
            if (closing) return;
            if (resume && runtime.supportsSaveStates()) {
                runtime.runFrame();
                runtime.runFrame();
                if (!SaveStateManager.loadAutoOrSlot(runtime.getCore(), game.id(), game.path(), paths)) {
                    finish(Status.RESUME_FAILED);
                    return;
                }
            }

            double fps = runtime.getTimingFps();
            if (!(fps >= 20 && fps <= 240)) fps = 60;
            framePeriod = Math.round(1_000_000_000 / fps);
            audio = new PhoneGameAudio(runtime.getAudioSampleRate());
            nextFrame = System.nanoTime();
            synchronized (this) {
                if (closing) return;
                status = Status.PLAYING;
            }
            LOGGER.info("Started local phone game {}", game.id());
            step();
        } catch (SaveAccess.Busy busy) {
            finish(Status.BUSY);
        } catch (RuntimeException | LinkageError error) {
            LOGGER.error("Could not start phone game {}", game.id(), error);
            finish(Status.OPEN_FAILED);
        }
    }

    private void step() {
        if (closing) return;
        try {
            applyInput(false);
            runtime.runFrame();
            frame.publish(runtime);
            audio.feed(runtime, volume);
            long now = System.nanoTime();
            nextFrame = Math.max(nextFrame + framePeriod, now - framePeriod);
            worker.schedule(this::step, Math.max(0, nextFrame - now), TimeUnit.NANOSECONDS);
        } catch (RuntimeException | LinkageError error) {
            LOGGER.error("Phone game {} interrupted", game.id(), error);
            finish(Status.GAME_FAILED);
        }
    }

    private void applyButtons(int target) {
        int changes = appliedButtons ^ target;
        while (changes != 0) {
            int button = Integer.numberOfTrailingZeros(changes);
            runtime.setButton(button, (target & (1 << button)) != 0);
            changes &= changes - 1;
        }
        appliedButtons = target;
    }

    private void applyInput(boolean neutral) {
        applyButtons(neutral ? 0 : buttons);
        var sticks = neutral ? NEUTRAL_ANALOG : analog;
        if (!sticks.equals(appliedAnalog)) {
            runtime.setAnalog(0, 0, sticks.leftX());
            runtime.setAnalog(0, 1, sticks.leftY());
            runtime.setAnalog(1, 0, sticks.rightX());
            runtime.setAnalog(1, 1, sticks.rightY());
            appliedAnalog = sticks;
        }
        var pressures = neutral ? NEUTRAL_TRIGGERS : triggers;
        if (!pressures.equals(appliedTriggers)) {
            runtime.getCore().setGamepadTriggers(0, pressures.left(), pressures.right(), pressures.pressed());
            appliedTriggers = pressures;
        }
    }

    @Override
    public void button(int id, boolean pressed) {
        if (pressed) buttons |= 1 << id;
        else buttons &= ~(1 << id);
    }

    @Override
    public void analog(short leftX, short leftY, short rightX, short rightY) {
        analog = new Analog(leftX, leftY, rightX, rightY);
    }

    @Override
    public void triggers(short left, short right, int pressed) {
        triggers = new Triggers(left, right, pressed);
    }

    void stylus(short x, short y, boolean pressed) {
        submit(() -> runtime.setPointer(x, y, pressed));
    }

    void key(int key, boolean pressed) {
        submit(() -> runtime.setKey(key, pressed));
    }

    void mouse(int dx, int dy, int buttons, int wheel) {
        submit(() -> {
            runtime.setMouseDelta(dx, dy);
            runtime.setMouseButtons(buttons);
            if (wheel != 0) runtime.setMouseWheel(wheel);
        });
    }

    void setVolume(float volume) {
        this.volume = volume;
    }

    void requestState(boolean save, Consumer<Boolean> complete) {
        submit(() -> {
            boolean result = false;
            try {
                result = save ? runtime.saveState(0) : runtime.loadState(0);
            } catch (RuntimeException | LinkageError error) {
                LOGGER.warn("Could not access a phone save state for {}", game.id(), error);
            }
            complete.accept(result);
        });
    }

    void requestCoreSettings(RetroCoreOptionsRequest request, Consumer<RetroCoreOptionsPacket> complete) {
        submit(() -> complete.accept(CoreSessionSettings.apply(runtime.getCore(), request, true)));
    }

    private synchronized void submit(Runnable action) {
        if (!closing && status == Status.PLAYING && !worker.isShutdown()) {
            worker.execute(() -> {
                if (runtime != null) action.run();
            });
        }
    }

    void awaitClose() {
        try {
            worker.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    synchronized void close(boolean save) {
        if (closing || worker.isShutdown()) return;
        closing = true;
        boolean canSave = save && status == Status.PLAYING;
        status = Status.CLOSING;
        worker.execute(() -> {
            if (worker.isShutdown()) return;
            Status result = Status.CLOSED;
            try {
                if (canSave && runtime != null) {
                    applyInput(true);
                    var core = runtime.getCore();
                    if (SaveStateManager.canSaveAuto(core) && !SaveStateManager.saveAuto(core, game.id(), paths)) {
                        result = Status.SAVE_FAILED;
                    } else {
                        saveThumbnail();
                    }
                }
            } catch (RuntimeException | LinkageError error) {
                LOGGER.error("Could not save phone game {}", game.id(), error);
                result = Status.SAVE_FAILED;
            } finally {
                finish(result);
            }
        });
    }

    private void saveThumbnail() {
        frame.read((pixels, width, height, sequence) -> {
            try {
                Files.createDirectories(thumbnail.getParent());
                var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                image.setRGB(0, 0, width, height, pixels, 0, width);
                ImageIO.write(image, "png", thumbnail.toFile());
            } catch (IOException | RuntimeException error) {
                LOGGER.warn("Could not save phone game preview {}", game.id(), error);
            }
        }, 0);
    }

    private void finish(Status result) {
        try {
            if (audio != null) audio.close();
        } catch (RuntimeException error) {
            LOGGER.warn("Could not close phone game audio", error);
        } finally {
            try {
                if (runtime != null) runtime.close();
            } catch (Exception | LinkageError error) {
                LOGGER.warn("Could not close phone game {}", game.id(), error);
                if (result == Status.CLOSED) result = Status.SAVE_FAILED;
            } finally {
                runtime = null;
                synchronized (this) {
                    worker.shutdown();
                    status = result;
                }
            }
        }
    }

    Status status() {
        return status;
    }

    Frame frame() {
        return frame;
    }

    static final class Frame {
        private int[] pixels = new int[0];
        private int width;
        private int height;
        private long sequence;

        private int[] staging = new int[0];

        void publish(LibretroRuntime runtime) {
            int w = runtime.getWidth();
            int h = runtime.getHeight();
            if (w < 1 || h < 1 || w > RetroFrameChunk.MAX_DIM || h > RetroFrameChunk.MAX_DIM) return;
            if (staging.length != w * h) staging = new int[w * h];
            if (!runtime.pollFrame(staging)) return;
            synchronized (this) {
                int[] previous = pixels;
                pixels = staging;
                staging = previous;
                width = w;
                height = h;
                sequence++;
            }
        }

        synchronized void read(FrameConsumer consumer, long after) {
            if (sequence > after) consumer.accept(pixels, width, height, sequence);
        }
    }

    @FunctionalInterface
    interface FrameConsumer {
        void accept(int[] pixels, int width, int height, long sequence);
    }
}
