package com.retroconsole.client.input;

import com.retroconsole.client.input.GamepadCapture.Kind;
import com.retroconsole.client.input.GamepadCapture.Selection;
import com.retroconsole.client.input.GamepadCapture.Stage;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class GamepadCaptureTest {
    @Test
    void requiresANewButtonPressAndRelease() {
        var capture = new GamepadCapture(Kind.BUTTON);
        capture.sample(i -> i == GLFW.GLFW_GAMEPAD_BUTTON_X, i -> 0);
        assertEquals(Stage.WAIT_FOR_NEUTRAL, capture.stage());
        assertNull(capture.selection());

        capture.sample(i -> false, i -> 0);
        capture.sample(i -> i == GLFW.GLFW_GAMEPAD_BUTTON_DPAD_RIGHT, i -> 0);
        assertEquals(new Selection(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_RIGHT, false), capture.selection());
        assertEquals(Stage.WAIT_FOR_RELEASE, capture.stage());
        capture.sample(i -> i == GLFW.GLFW_GAMEPAD_BUTTON_DPAD_RIGHT, i -> 0);
        assertEquals(Stage.WAIT_FOR_RELEASE, capture.stage());
        capture.sample(i -> false, i -> 0);
        assertEquals(Stage.COMPLETE, capture.stage());
    }

    @Test
    void capturesTheDominantStickAxisAndItsSign() {
        var capture = new GamepadCapture(Kind.STICK);
        double[] axes = {0.01, 0.02, 0, 0, 1, 1};
        capture.sample(i -> false, i -> axes[i]);
        axes[0] = 0.48;
        capture.sample(i -> false, i -> axes[i]);
        assertEquals(Stage.WAIT_FOR_INPUT, capture.stage());
        axes[0] = 0.69;
        axes[3] = -0.92;
        capture.sample(i -> false, i -> axes[i]);
        assertEquals(new Selection(GLFW.GLFW_GAMEPAD_AXIS_RIGHT_Y, true), capture.selection());
        axes[0] = axes[3] = 0;
        capture.sample(i -> false, i -> axes[i]);
        assertEquals(Stage.COMPLETE, capture.stage());
    }

    @Test
    void triggerCaptureIgnoresStickMotionAndRequiresTriggerRelease() {
        var capture = new GamepadCapture(Kind.TRIGGER);
        double[] axes = {1, -1, 1, -1, 1, -1};
        capture.sample(i -> false, i -> axes[i]);
        assertEquals(Stage.WAIT_FOR_NEUTRAL, capture.stage());
        axes[4] = -1;
        capture.sample(i -> false, i -> axes[i]);
        assertEquals(Stage.WAIT_FOR_INPUT, capture.stage());
        axes[5] = 0.78;
        capture.sample(i -> false, i -> axes[i]);
        assertEquals(new Selection(GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER, false), capture.selection());
        axes[5] = -1;
        capture.sample(i -> false, i -> axes[i]);
        assertEquals(Stage.COMPLETE, capture.stage());
    }
}
