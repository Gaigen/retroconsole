package com.retroconsole.bridge;

import com.retroconsole.config.RetroArchConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** Applies an imported RetroArch remap after incoming input has been mapped to RetroPad. */
final class RetroArchRemap {
    private static final Logger LOGGER = LoggerFactory.getLogger("RetroArchRemap");
    private static final int BUTTON_COUNT = 16;
    private static final List<String> BINDINGS = List.of(
            "b", "y", "select", "start", "up", "down", "left", "right", "a", "x", "l", "r", "l2", "r2", "l3", "r3",
            "l_x+", "l_x-", "l_y+", "l_y-", "r_x+", "r_x-", "r_y+", "r_y-");
    private static final int STICK_BUTTON_THRESHOLD = 16384;

    final RetroArchConfig config;
    private final Port[] ports = new Port[LibretroCore.MAX_PORTS];

    RetroArchRemap(Path directory, Path corePath, Path romPath) {
        Path remaps = directory == null ? null : directory.resolve("remaps");
        config = remaps == null ? RetroArchConfig.firstAvailable() : RetroArchConfig.firstAvailable(
                CoreConfigFiles.forGame(remaps, corePath, romPath, ".rmp"),
                remaps.resolve(CoreConfigFiles.stem(corePath) + ".rmp"));
        if (config.file() == null) return;
        for (int port = 0; port < ports.length; port++) ports[port] = readPort(port + 1);
        LOGGER.info("Loaded RetroArch remap {}", config.file());
    }

    Port port(int index) {
        return ports[index];
    }

    private Port readPort(int port) {
        List<List<Integer>> sourcesByTarget = new ArrayList<>();
        for (int i = 0; i < BINDINGS.size(); i++) sourcesByTarget.add(new ArrayList<>());
        boolean changed = false;
        for (int source = 0; source < BINDINGS.size(); source++) {
            String kind = source < BUTTON_COUNT ? "_btn_" : "_stk_";
            String key = "input_player" + port + kind + BINDINGS.get(source);
            int target = readTarget(key, source);
            if (target >= 0) sourcesByTarget.get(target).add(source);
            changed |= target != source;
        }
        if (!changed) return null;
        int[][] sources = new int[BINDINGS.size()][];
        for (int target = 0; target < sources.length; target++) {
            sources[target] = sourcesByTarget.get(target).stream().mapToInt(Integer::intValue).toArray();
        }
        return new Port(sources);
    }

    private int readTarget(String key, int fallback) {
        String value = config.values().get(key);
        if (value == null) return fallback;
        try {
            int target = Integer.parseInt(value);
            if (target >= -1 && target < BINDINGS.size()) return target;
        } catch (NumberFormatException ignored) {
            // Ignore values outside the supported RetroPad bind range.
        }
        LOGGER.warn("Ignoring invalid remap {} in {}", key, config.file());
        return fallback;
    }

    static final class Port {
        private final int[][] sources;

        private Port(int[][] sources) {
            this.sources = sources;
        }

        short joypad(int index, int id, AtomicIntegerArray buttons, AtomicIntegerArray sticks, int triggerButtons) {
            if (id == LibretroBridge.RETRO_DEVICE_ID_JOYPAD_MASK) {
                int mask = 0;
                for (int button = 0; button < BUTTON_COUNT; button++) {
                    if (pressed(button, buttons, sticks, triggerButtons)) mask |= 1 << button;
                }
                return (short) mask;
            }
            if (index != 0 || id < 0 || id >= buttons.length()) return 0;
            if (id >= BUTTON_COUNT) return (short) buttons.get(id);
            return (short) (pressed(id, buttons, sticks, triggerButtons) ? 1 : 0);
        }

        short analog(int index, int id, AtomicIntegerArray buttons, AtomicIntegerArray sticks,
                     int leftPressure, int rightPressure) {
            if ((index == 0 || index == 1) && (id == 0 || id == 1)) {
                int positive = BUTTON_COUNT + (index * 2 + id) * 2;
                return (short) (magnitude(positive, buttons, sticks, leftPressure, rightPressure)
                        - magnitude(positive + 1, buttons, sticks, leftPressure, rightPressure));
            }
            if (index != LibretroBridge.RETRO_DEVICE_INDEX_ANALOG_BUTTON || id < 0 || id >= BUTTON_COUNT) return 0;
            int pressure = magnitude(id, buttons, sticks, leftPressure, rightPressure);
            // Some cores query the shoulder IDs for pressure instead of L2/R2.
            if (id == LibretroBridge.RETRO_DEVICE_ID_JOYPAD_L || id == LibretroBridge.RETRO_DEVICE_ID_JOYPAD_R) {
                pressure = Math.max(pressure, magnitude(id + 2, buttons, sticks, leftPressure, rightPressure));
            }
            return (short) pressure;
        }

        private boolean pressed(int target, AtomicIntegerArray buttons, AtomicIntegerArray sticks, int triggerButtons) {
            for (int source : sources[target]) {
                if (source < BUTTON_COUNT) {
                    if (buttons.get(source) != 0 || (triggerButtons & (1 << source)) != 0) return true;
                } else if (stickMagnitude(sticks, source) >= STICK_BUTTON_THRESHOLD) {
                    return true;
                }
            }
            return false;
        }

        private int magnitude(int target, AtomicIntegerArray buttons, AtomicIntegerArray sticks,
                              int leftPressure, int rightPressure) {
            int magnitude = 0;
            for (int source : sources[target]) {
                int value = switch (source) {
                    case LibretroBridge.RETRO_DEVICE_ID_JOYPAD_L2 -> leftPressure;
                    case LibretroBridge.RETRO_DEVICE_ID_JOYPAD_R2 -> rightPressure;
                    default -> source < BUTTON_COUNT ? buttons.get(source) * 32767 : stickMagnitude(sticks, source);
                };
                magnitude = Math.max(magnitude, value);
            }
            return magnitude;
        }

        private static int stickMagnitude(AtomicIntegerArray sticks, int source) {
            int direction = source - BUTTON_COUNT;
            int value = sticks.get(direction / 2);
            return Math.max(0, Math.min(32767, (direction & 1) == 0 ? value : -value));
        }
    }
}
