package com.retroconsole.client.input;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.retroconsole.config.JsonConfigFile;
import com.retroconsole.platform.RetroPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.function.IntToDoubleFunction;

/** Maps the standard GLFW gamepad layout to the inputs sent to a core. */
public final class GamepadProfile {
    private static final Logger LOGGER = LoggerFactory.getLogger("GamepadProfile");
    // GLFW indices, in numeric order.
    public static final List<String> GLFW_BUTTONS = List.of("a", "b", "x", "y", "left_bumper", "right_bumper",
            "back", "start", "guide", "left_thumb", "right_thumb", "dpad_up", "dpad_right", "dpad_down", "dpad_left");
    public static final List<String> AXES = List.of("left_x", "left_y", "right_x", "right_y", "left_trigger", "right_trigger");
    public static final int FIRST_TRIGGER = 4;
    public static final int UNBOUND = -1;
    // RetroPad IDs, followed by the DS-specific inputs in numeric order.
    public static final List<String> RETRO_BUTTONS = List.of("b", "y", "select", "start", "up", "down", "left", "right",
            "a", "x", "l", "r", "l2", "r2", "l3", "r3", "mic", "layout_next", "cursor_move", "lid", "cursor_touch");

    record Sample(int buttons, short lx, short ly, short rx, short ry, short lt, short rt, int triggerButtons) {}
    public record Axis(int index, boolean inverted) {
        float read(IntToDoubleFunction source, float neutral) {
            if (index < 0) return neutral;
            float value = (float) source.applyAsDouble(index);
            return inverted ? -value : value;
        }
    }

    private static final int[] STANDARD_BUTTONS = standardButtons();
    private final Path file;
    private final int[] buttons = STANDARD_BUTTONS.clone();
    private final Axis[] axes = new Axis[AXES.size()];

    private GamepadProfile(Path file) {
        this.file = file;
        for (int i = 0; i < axes.length; i++) axes[i] = defaultAxis(i);
    }

    private static int[] standardButtons() {
        int[] result = new int[GLFW_BUTTONS.size()];
        Arrays.fill(result, UNBOUND);
        for (GamepadMapping.Entry entry : GamepadMapping.BUTTONS) result[entry.glfwButton()] = entry.retroId();
        return result;
    }

    static GamepadProfile forCore(String coreId) {
        if (coreId == null || coreId.isBlank() || coreId.contains("/") || coreId.contains("\\")) {
            return new GamepadProfile(null);
        }
        try {
            Path directory = RetroPaths.get().resolve("config/retroconsole/gamepads");
            Path file = directory.resolve(coreId + ".json").normalize();
            if (directory.equals(file.getParent())) return load(file);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Invalid core ID for gamepad profile: {}", coreId);
        }
        return new GamepadProfile(null);
    }

    static GamepadProfile load(Path file) {
        try {
            return fromConfig(file, JsonConfigFile.read(file));
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not read gamepad profile {}: {}", file, e.getMessage());
            return new GamepadProfile(file);
        }
    }

    private static GamepadProfile fromConfig(Path file, JsonObject config) {
        GamepadProfile profile = new GamepadProfile(file);
        profile.readButtons(section(config, "buttons", file), file);
        profile.readAxes(section(config, "axes", file), file);
        return profile;
    }

    public boolean editable() { return file != null; }
    public int button(int physical) { return buttons[physical]; }
    public Axis axis(int output) { return axes[output]; }
    public static int defaultButton(int physical) { return STANDARD_BUTTONS[physical]; }
    public static Axis defaultAxis(int output) { return new Axis(output, false); }

    public GamepadProfile saveButton(int physical, int target) throws IOException {
        if (target < UNBOUND || target >= RETRO_BUTTONS.size()) throw new IllegalArgumentException("Unknown RetroPad button");
        String value = target < 0 ? "none" : RETRO_BUTTONS.get(target);
        return save("buttons", GLFW_BUTTONS.get(physical), target == defaultButton(physical) ? null : value);
    }

    public GamepadProfile saveAxis(int output, Axis axis) throws IOException {
        if (axis.index() != UNBOUND && !compatibleAxis(output, axis.index(), axis.inverted())) {
            throw new IllegalArgumentException("Incompatible gamepad axis");
        }
        String value = axis.index() < 0 ? "none" : (axis.inverted() ? "-" : "") + AXES.get(axis.index());
        return save("axes", AXES.get(output), axis.equals(defaultAxis(output)) ? null : value);
    }

    private GamepadProfile save(String section, String key, String value) throws IOException {
        if (file == null) throw new IOException("No core selected for the gamepad profile");
        JsonObject config = JsonConfigFile.read(file);
        JsonElement element = config.get(section);
        if (element != null && !element.isJsonObject()) throw new IOException("Expected a JSON object in " + section);
        JsonObject bindings = element == null ? new JsonObject() : element.getAsJsonObject();
        if (value == null) {
            if (bindings.remove(key) == null) return fromConfig(file, config);
            if (bindings.size() == 0) config.remove(section);
        } else {
            bindings.addProperty(key, value);
            config.add(section, bindings);
        }
        JsonConfigFile.write(file, config);
        return fromConfig(file, config);
    }

    private static JsonObject section(JsonObject config, String name, Path file) {
        JsonElement element = config.get(name);
        if (element == null) return new JsonObject();
        if (element.isJsonObject()) return element.getAsJsonObject();
        LOGGER.warn("Ignoring gamepad profile section {} in {}: expected an object", name, file);
        return new JsonObject();
    }

    private void readButtons(JsonObject config, Path file) {
        for (var entry : config.entrySet()) {
            int source = GLFW_BUTTONS.indexOf(entry.getKey());
            String target = bindingName(entry.getValue());
            int button = RETRO_BUTTONS.indexOf(target);
            if (source < 0 || (button < 0 && !"none".equals(target))) {
                LOGGER.warn("Ignoring gamepad button mapping {} in {}", entry.getKey(), file);
                continue;
            }
            buttons[source] = button;
        }
    }

    private void readAxes(JsonObject config, Path file) {
        for (var entry : config.entrySet()) {
            int target = AXES.indexOf(entry.getKey());
            String binding = bindingName(entry.getValue());
            boolean inverted = binding.startsWith("-");
            int source = AXES.indexOf(inverted ? binding.substring(1) : binding);
            if (target >= 0 && "none".equals(binding)) {
                axes[target] = new Axis(-1, false);
            } else if (target >= 0 && compatibleAxis(target, source, inverted)) {
                axes[target] = new Axis(source, inverted);
            } else {
                LOGGER.warn("Ignoring gamepad axis mapping {} in {}", entry.getKey(), file);
            }
        }
    }

    private static boolean compatibleAxis(int target, int source, boolean inverted) {
        return source >= 0 && source < AXES.size() && (source < FIRST_TRIGGER) == (target < FIRST_TRIGGER)
                && (!inverted || target < FIRST_TRIGGER);
    }

    private static String bindingName(JsonElement value) {
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    Sample sample(IntPredicate pressed, IntToDoubleFunction axis, double deadzone, double threshold) {
        int mask = 0;
        for (int button = 0; button < buttons.length; button++) {
            if (buttons[button] >= 0 && pressed.test(button)) mask |= 1 << buttons[button];
        }
        short[] left = GamepadMapping.applyDeadzone(axes[0].read(axis, 0), axes[1].read(axis, 0), deadzone);
        short[] right = GamepadMapping.applyDeadzone(axes[2].read(axis, 0), axes[3].read(axis, 0), deadzone);
        float lt = GamepadMapping.normalizeTrigger(axes[4].read(axis, -1));
        float rt = GamepadMapping.normalizeTrigger(axes[5].read(axis, -1));
        int triggerButtons = (lt > 0 && lt >= threshold ? 1 : 0) | (rt > 0 && rt >= threshold ? 2 : 0);
        return new Sample(mask, left[0], left[1], right[0], right[1],
                GamepadMapping.toRetroAxis(lt), GamepadMapping.toRetroAxis(rt), triggerButtons);
    }
}
