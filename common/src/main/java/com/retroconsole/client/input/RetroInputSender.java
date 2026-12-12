package com.retroconsole.client.input;

import com.mojang.blaze3d.platform.InputConstants;
import com.retroconsole.bridge.LibretroBridge;
import com.retroconsole.client.RetroInputBindings;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.RetroAnalogPacket;
import com.retroconsole.network.RetroInputPacket;
import com.retroconsole.network.RetroTriggersPacket;
import com.retroconsole.network.payload.RetroPayloads;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;

/**
 * Sends libretro button / analog input packets for a linked console.
 * Shared by {@link com.retroconsole.client.TvScreen} and {@link com.retroconsole.client.GamepadScreen}.
 */
public final class RetroInputSender {

    public interface LocalTarget {
        void button(int id, boolean pressed);
        void analog(short leftX, short leftY, short rightX, short rightY);
        void triggers(short left, short right, int pressed);
    }

    private final LocalTarget local;
    private final BlockPos consolePos;
    private final RetroInputBindings.StickState leftStick = new RetroInputBindings.StickState();
    private final RetroInputBindings.StickState rightStick = new RetroInputBindings.StickState();
    private short sentLx;
    private short sentLy;
    private short sentRx;
    private short sentRy;

    // --- Gamepad analog state (merged with keyboard analog) ---
    private short gpLx, gpLy, gpRx, gpRy;
    private int keyboardButtons;
    private int gamepadButtons;
    private short sentLt;
    private short sentRt;
    private int sentTriggerButtons;

    public RetroInputSender(BlockPos consolePos) {
        this(consolePos, null);
    }

    private RetroInputSender(BlockPos consolePos, LocalTarget local) {
        this.consolePos = consolePos;
        this.local = local;
    }

    public static RetroInputSender local(LocalTarget target) {
        return new RetroInputSender(null, java.util.Objects.requireNonNull(target));
    }

    public BlockPos consolePos() {
        return consolePos;
    }

    private void sendButton(int retroId, boolean pressed) {
        if (local != null) local.button(retroId, pressed);
        else NetAccess.sendToServer(RetroPayloads.INPUT, new RetroInputPacket(consolePos, retroId, pressed));
    }

    public void setGamepadButtons(int buttons, int triggerButtons, short left, short right) {
        if (local != null || NetAccess.canSendToServer(RetroPayloads.TRIGGERS)) {
            sendTriggers(left, right, triggerButtons);
        } else {
            buttons |= triggerButtons << LibretroBridge.RETRO_DEVICE_ID_JOYPAD_L2;
        }
        setButtonMasks(keyboardButtons, buttons);
    }

    private void sendTriggers(short left, short right, int pressed) {
        if (left == sentLt && right == sentRt && pressed == sentTriggerButtons) return;
        if (local != null) local.triggers(left, right, pressed);
        else NetAccess.sendToServer(RetroPayloads.TRIGGERS, new RetroTriggersPacket(consolePos, left, right, pressed));
        sentLt = left;
        sentRt = right;
        sentTriggerButtons = pressed;
    }

    private void setButtonMasks(int keyboard, int gamepad) {
        int combined = keyboard | gamepad;
        int changed = (keyboardButtons | gamepadButtons) ^ combined;
        keyboardButtons = keyboard;
        gamepadButtons = gamepad;
        while (changed != 0) {
            int button = Integer.numberOfTrailingZeros(changed);
            sendButton(button, (combined & (1 << button)) != 0);
            changed &= changed - 1;
        }
    }

    /** Gamepad stick state after deadzone; merged with keyboard analog. */
    public void setGamepadAnalog(short lx, short ly, short rx, short ry) {
        if (lx == gpLx && ly == gpLy && rx == gpRx && ry == gpRy) return;
        gpLx = lx;
        gpLy = ly;
        gpRx = rx;
        gpRy = ry;
        sendAnalogIfChanged();
    }

    public boolean handleKeyPressed(KeyEvent key) {
        int buttonId = RetroInputBindings.mapButton(key);
        if (buttonId >= 0) {
            setButtonMasks(keyboardButtons | (1 << buttonId), gamepadButtons);
            return true;
        }
        return handleAnalogKey(key, true);
    }

    public boolean handleKeyReleased(KeyEvent key) {
        int buttonId = RetroInputBindings.mapButton(key);
        if (buttonId >= 0) {
            setButtonMasks(keyboardButtons & ~(1 << buttonId), gamepadButtons);
            return true;
        }
        return handleAnalogKey(key, false);
    }

    public void releaseAll() {
        setButtonMasks(0, 0);
        if (local != null || NetAccess.canSendToServer(RetroPayloads.TRIGGERS)) sendTriggers((short) 0, (short) 0, 0);
    }

    public void clearKeyboardAnalog() { leftStick.clear(); rightStick.clear(); }

    public void sendAnalogZeros() {
        gpLx = gpLy = gpRx = gpRy = 0;
        sentLx = sentLy = sentRx = sentRy = 0;
        sendAnalog((short) 0, (short) 0, (short) 0, (short) 0);
    }

    public RetroInputBindings.StickState rightStick() {
        return rightStick;
    }

    private boolean handleAnalogKey(KeyEvent key, boolean pressed) {
        boolean leftChanged = RetroInputBindings.updateStick(
                RetroInputBindings.LEFT_STICK, key, pressed, leftStick);
        boolean rightChanged = RetroInputBindings.updateStick(
                RetroInputBindings.RIGHT_STICK, key, pressed, rightStick);
        if (leftChanged || rightChanged) {
            sendAnalogIfChanged();
        }
        return leftChanged || rightChanged;
    }

    private void sendAnalogIfChanged() {
        short lx = merge(leftStick.analogX(), gpLx);
        short ly = merge(leftStick.analogY(), gpLy);
        short rx = merge(rightStick.analogX(), gpRx);
        short ry = merge(rightStick.analogY(), gpRy);
        if (lx == sentLx && ly == sentLy && rx == sentRx && ry == sentRy) return;
        sentLx = lx;
        sentLy = ly;
        sentRx = rx;
        sentRy = ry;
        sendAnalog(lx, ly, rx, ry);
    }

    private void sendAnalog(short lx, short ly, short rx, short ry) {
        if (local != null) local.analog(lx, ly, rx, ry);
        else NetAccess.sendToServer(RetroPayloads.ANALOG, new RetroAnalogPacket(consolePos, lx, ly, rx, ry));
    }

    private static short merge(short keyboard, short gamepad) {
        int sum = keyboard + gamepad;
        if (sum < -32768) return (short) -32768;
        if (sum > 32767) return (short) 32767;
        return (short) sum;
    }
}
