package com.retroconsole.client.input;

import com.retroconsole.bridge.LibretroBridge;
import com.retroconsole.config.JsonConfigFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GamepadProfileTest {
    @Test
    void remapsButtonsAndAxesWhileKeepingOtherDefaults(@TempDir Path temp) throws Exception {
        Path config = temp.resolve("core.json");
        Files.writeString(config, """
                {
                  "buttons": {"a":"a","b":"none","x":"a","y":"invalid"},
                  "axes": {"left_x":"-right_y","right_y":"none","left_trigger":"right_trigger","right_trigger":"left_trigger"}
                }
                """);
        var profile = GamepadProfile.load(config);
        float[] axes = {0, 0, 0, -1, 0, 1};
        var sample = profile.sample(button -> button <= GLFW.GLFW_GAMEPAD_BUTTON_Y, i -> axes[i], 0.15, 0.75);
        assertEquals((1 << LibretroBridge.RETRO_DEVICE_ID_JOYPAD_A) | (1 << LibretroBridge.RETRO_DEVICE_ID_JOYPAD_X),
                sample.buttons());
        assertEquals(32767, sample.lx());
        assertEquals(0, sample.ry());
        assertEquals(32767, sample.lt());
        assertEquals(16384, sample.rt());
        assertEquals(1, sample.triggerButtons());

        Files.writeString(config, "{");
        var defaults = GamepadProfile.load(config).sample(button -> button == GLFW.GLFW_GAMEPAD_BUTTON_A,
                i -> i >= GLFW.GLFW_GAMEPAD_AXIS_LEFT_TRIGGER ? -1 : 0, 0.15, 0.75);
        assertEquals(1 << LibretroBridge.RETRO_DEVICE_ID_JOYPAD_B, defaults.buttons());
        assertEquals(0, defaults.lt());
        assertEquals(0, defaults.triggerButtons());
    }

    @Test
    void savesOnlyTheEditedBindingAndRestoresItsDefault(@TempDir Path temp) throws Exception {
        Path config = temp.resolve("core.json");
        Files.writeString(config, """
                {"buttons":{"b":"none","x":"a"},"axes":{"left_trigger":"right_trigger"},"extra":42}
                """);
        int physical = GLFW.GLFW_GAMEPAD_BUTTON_A;
        int output = GLFW.GLFW_GAMEPAD_AXIS_RIGHT_Y;
        var source = new GamepadProfile.Axis(GLFW.GLFW_GAMEPAD_AXIS_LEFT_X, true);
        var profile = GamepadProfile.load(config)
                .saveButton(physical, LibretroBridge.RETRO_DEVICE_ID_JOYPAD_X)
                .saveAxis(output, source);
        assertEquals(LibretroBridge.RETRO_DEVICE_ID_JOYPAD_X, profile.button(physical));
        assertEquals(GamepadProfile.UNBOUND, profile.button(GLFW.GLFW_GAMEPAD_BUTTON_B));
        assertEquals(source, GamepadProfile.load(config).axis(output));
        var saved = JsonConfigFile.read(config);
        assertEquals(42, saved.get("extra").getAsInt());
        assertEquals("right_trigger", saved.getAsJsonObject("axes").get("left_trigger").getAsString());
        assertEquals("-left_x", saved.getAsJsonObject("axes").get("right_y").getAsString());

        var restored = profile.saveButton(physical, GamepadProfile.defaultButton(physical))
                .saveAxis(output, GamepadProfile.defaultAxis(output));
        assertEquals(LibretroBridge.RETRO_DEVICE_ID_JOYPAD_B, restored.button(physical));
        assertFalse(JsonConfigFile.read(config).getAsJsonObject("buttons").has("a"));
        assertFalse(JsonConfigFile.read(config).getAsJsonObject("axes").has("right_y"));

        assertThrows(IllegalArgumentException.class, () -> restored.saveAxis(output,
                new GamepadProfile.Axis(GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER, false)));
    }

    @Test
    void aFailedEditLeavesAnExistingInvalidProfileIntact(@TempDir Path temp) throws Exception {
        Path config = temp.resolve("core.json");
        String invalid = "{\"buttons\":\"invalid section\",\"other\":1}";
        Files.writeString(config, invalid);
        var profile = GamepadProfile.load(config);
        assertThrows(java.io.IOException.class, () -> profile.saveButton(GLFW.GLFW_GAMEPAD_BUTTON_A,
                LibretroBridge.RETRO_DEVICE_ID_JOYPAD_A));
        assertEquals(invalid, Files.readString(config));
    }
}
