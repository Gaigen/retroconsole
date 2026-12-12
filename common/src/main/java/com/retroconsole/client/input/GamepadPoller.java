package com.retroconsole.client.input;

import com.retroconsole.config.RetroSettings;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWGamepadState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

/**
 * Polls the first connected GLFW gamepad and feeds RetroInputSender —
 * the exact path keyboard input takes (packets are sent only on change).
 *
 * THREADING: poll() MUST run on the client main thread (Screen.tick()) —
 * GLFW joystick functions are main-thread-only.
 * Lifecycle is tied to the screen: create in ctor, poll() in tick(),
 * reset() in onClose()/removed().
 */
public final class GamepadPoller {
    public record Device(int id, String name) {}

    private static final Logger LOGGER = LoggerFactory.getLogger(GamepadPoller.class);

    private final RetroInputSender input;
    private final GLFWGamepadState state = GLFWGamepadState.create(); // BufferUtils-backed, GC-managed
    private GamepadProfile profile;
    private String coreId;
    private int jid = -1;
    private boolean anyActive;
    private boolean loggedDeviceScan;

    public GamepadPoller(RetroInputSender input, String coreId) {
        this.input = input;
        setCore(coreId);
    }

    public void setCore(String id) {
        String next = id != null ? id : "";
        if (next.equals(coreId)) return;
        reset();
        coreId = next;
        profile = GamepadProfile.forCore(next);
    }

    public String coreId() { return coreId; }
    public GamepadProfile profile() { return profile; }

    public void reloadProfile() {
        reset();
        profile = GamepadProfile.forCore(coreId);
    }

    public void bindButton(int physical, int target) throws IOException {
        profile = profile.saveButton(physical, target);
    }

    public void bindAxis(int output, GamepadProfile.Axis binding) throws IOException {
        profile = profile.saveAxis(output, binding);
    }

    public Device device() {
        int pad = findGamepad();
        String name = pad < 0 ? null : GLFW.glfwGetGamepadName(pad);
        return name == null ? null : new Device(pad, name);
    }

    /** Samples the physical device without sending input to the emulation session. */
    public boolean capture(int expectedId, GamepadCapture capture) {
        if (findGamepad() != expectedId || !GLFW.glfwGetGamepadState(expectedId, state)) return false;
        capture.sample(button -> state.buttons(button) == GLFW.GLFW_PRESS, state::axes);
        return true;
    }

    /** Call once per client tick while the console screen is open. */
    public void poll() {
        if (!RetroSettings.gamepadEnabled()) {
            reset();
            return;
        }
        int pad = findGamepad();
        if (pad < 0 || !GLFW.glfwGetGamepadState(pad, state)) {
            reset(); // handles hot-unplug: releases everything we pressed
            return;
        }

        var sample = profile.sample(button -> state.buttons(button) == GLFW.GLFW_PRESS, state::axes,
                RetroSettings.gamepadDeadzone(), RetroSettings.gamepadTriggerThreshold());
        input.setGamepadButtons(sample.buttons(), sample.triggerButtons(), sample.lt(), sample.rt());
        input.setGamepadAnalog(sample.lx(), sample.ly(), sample.rx(), sample.ry());
        anyActive = true;
    }

    /** Release everything this poller pressed; idempotent. */
    public void reset() {
        if (!anyActive && jid < 0) return;
        input.setGamepadButtons(0, 0, (short) 0, (short) 0);
        input.setGamepadAnalog((short) 0, (short) 0, (short) 0, (short) 0);
        anyActive = false;
        jid = -1;
    }

    private int findGamepad() {
        if (!loggedDeviceScan && RetroSettings.verboseLogs()) {
            logConnectedDevices();
            loggedDeviceScan = true;
        }
        if (jid >= 0 && GLFW.glfwJoystickPresent(jid) && GLFW.glfwJoystickIsGamepad(jid)) {
            return jid;
        }
        jid = -1;
        for (int j = GLFW.GLFW_JOYSTICK_1; j <= GLFW.GLFW_JOYSTICK_LAST; j++) {
            if (GLFW.glfwJoystickPresent(j) && GLFW.glfwJoystickIsGamepad(j)) {
                jid = j;
                LOGGER.info("[retroconsole] gamepad connected: jid={} name={} guid={}",
                        j, GLFW.glfwGetGamepadName(j), GLFW.glfwGetJoystickGUID(j));
                return j;
            }
        }
        return -1;
    }

    private static void logConnectedDevices() {
        int count = 0;
        for (int joystick = GLFW.GLFW_JOYSTICK_1; joystick <= GLFW.GLFW_JOYSTICK_LAST; joystick++) {
            if (!GLFW.glfwJoystickPresent(joystick)) continue;
            count++;
            LOGGER.info("[retroconsole] GLFW joystick: jid={} name={} guid={} gamepadMapping={}",
                    joystick, GLFW.glfwGetJoystickName(joystick), GLFW.glfwGetJoystickGUID(joystick),
                    GLFW.glfwJoystickIsGamepad(joystick));
        }
        LOGGER.info("[retroconsole] GLFW reports {} connected joystick(s)", count);
    }
}
