package com.retroconsole.phonegames;

import com.retroconsole.client.input.GamepadMapping;
import com.retroconsole.config.RetroSettings;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWGamepadState;

final class PhonePad {
    private final GLFWGamepadState state = GLFWGamepadState.create();
    private int device = -1;
    private int buttons;
    private int pressed;

    void poll() {
        int nextDevice = RetroSettings.gamepadEnabled() ? findDevice() : -1;
        int previous = buttons;
        buttons = 0;
        if (nextDevice >= 0 && GLFW.glfwGetGamepadState(nextDevice, state)) {
            for (int i = 0; i <= GLFW.GLFW_GAMEPAD_BUTTON_LAST; i++) {
                if (state.buttons(i) == GLFW.GLFW_PRESS) buttons |= 1 << i;
            }
        }
        pressed = device == nextDevice ? buttons & ~previous : 0;
        device = nextDevice;
    }

    boolean pressed(int button) {
        return (pressed & (1 << button)) != 0;
    }

    int retroButtons() {
        if (device < 0) return 0;
        int mask = 0;
        for (var entry : GamepadMapping.BUTTONS) {
            if ((buttons & (1 << entry.glfwButton())) != 0) mask |= 1 << entry.retroId();
        }
        return mask;
    }

    private int findDevice() {
        if (device >= 0 && GLFW.glfwJoystickIsGamepad(device)) return device;
        for (int id = GLFW.GLFW_JOYSTICK_1; id <= GLFW.GLFW_JOYSTICK_LAST; id++) {
            if (GLFW.glfwJoystickIsGamepad(id)) return id;
        }
        return -1;
    }
}
