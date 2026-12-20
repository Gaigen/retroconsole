package com.retroconsole.server;

import com.retroconsole.bridge.LibretroBridge;
import com.retroconsole.bridge.LibretroCore;
import com.retroconsole.bridge.LibretroCore.ControllerPort;
import com.retroconsole.network.RetroCoopState.Status;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.retroconsole.network.RetroCoopRequest.SHARED;
import static com.retroconsole.network.RetroCoopRequest.WATCH;

/** Player assignments and held gamepad input for one running core. Mutated on the server thread. */
final class CoopSession {
    private final LibretroCore core;
    private final List<ControllerPort> ports;
    private final UUID[] occupants = new UUID[LibretroCore.MAX_PORTS];
    private final Map<UUID, Integer> selections = new HashMap<>();
    private final Map<UUID, Pad> inputs = new HashMap<>();
    private final Pad[] output = new Pad[LibretroCore.MAX_PORTS];
    private final Map<UUID, BitSet> keys = new HashMap<>();
    private final Map<UUID, Integer> mouseButtons = new HashMap<>();
    private UUID pointerOwner;
    private short pointerX, pointerY;

    CoopSession(LibretroCore core) {
        this.core = core;
        ports = core.activeControllerPorts();
        for (int port = 0; port < output.length; port++) output[port] = new Pad();
    }

    List<ControllerPort> ports() { return ports; }
    UUID occupant(int port) { return occupants[port]; }

    int selection(UUID player) {
        return selections.getOrDefault(player, SHARED);
    }

    int inputPort(UUID player) {
        int selection = selection(player);
        if (selection == SHARED) return sharedAvailable() ? 0 : WATCH;
        return selection;
    }

    Status select(UUID player, int seat) {
        if (seat >= 0) {
            if (ports.stream().noneMatch(port -> port.index() == seat)) return Status.INVALID;
            if (occupants[seat] != null && !occupants[seat].equals(player)) return Status.TAKEN;
        } else if (seat != SHARED && seat != WATCH) {
            return Status.INVALID;
        }

        int previous = selection(player);
        if (previous == seat) return Status.READY;
        int previousPort = inputPort(player);
        if (seat == 0) clearSharedP1Devices();
        else if (previousPort == 0) releaseP1Devices(player);
        if (previous >= 0) occupants[previous] = null;
        if (seat >= 0) occupants[seat] = player;
        if (seat == SHARED) selections.remove(player);
        else selections.put(player, seat);
        inputs.remove(player);
        if (seat == 0) inputs.keySet().removeIf(id -> selection(id) == SHARED);
        if (previousPort >= 0) publish(previousPort);
        if (seat == 0 && previousPort != 0) publish(0);
        return Status.READY;
    }

    void clearInput(UUID player) {
        int port = inputPort(player);
        if (port == 0) releaseP1Devices(player);
        if (inputs.remove(player) != null && port >= 0) publish(port);
    }

    void release(UUID player) {
        clearInput(player);
        Integer selection = selections.remove(player);
        if (selection != null && selection >= 0) occupants[selection] = null;
    }

    void button(UUID player, int button, boolean pressed) {
        int port = inputPort(player);
        if (port < 0 || button < 0 || button > LibretroBridge.RETRO_DEVICE_ID_JOYPAD_CURSOR_TOUCH) return;
        Pad pad = inputs.computeIfAbsent(player, id -> new Pad());
        int bit = 1 << button;
        pad.buttons = pressed ? pad.buttons | bit : pad.buttons & ~bit;
        publish(port);
    }

    void analog(UUID player, short lx, short ly, short rx, short ry) {
        int port = inputPort(player);
        if (port < 0) return;
        Pad pad = inputs.computeIfAbsent(player, id -> new Pad());
        pad.axes[0] = lx;
        pad.axes[1] = ly;
        pad.axes[2] = rx;
        pad.axes[3] = ry;
        publish(port);
    }

    void triggers(UUID player, short left, short right, int pressed) {
        int port = inputPort(player);
        if (port < 0) return;
        Pad pad = inputs.computeIfAbsent(player, id -> new Pad());
        pad.left = left;
        pad.right = right;
        pad.triggerButtons = pressed & 3;
        publish(port);
    }

    void key(UUID player, int key, boolean pressed) {
        if (inputPort(player) != 0 || key < 0 || key >= LibretroCore.KEY_STATE_SIZE) return;
        boolean previous = isKeyHeld(key);
        BitSet held = keys.computeIfAbsent(player, id -> new BitSet());
        held.set(key, pressed);
        if (held.isEmpty()) keys.remove(player);
        boolean current = isKeyHeld(key);
        if (current != previous) core.setKey(key, current);
    }

    void mouse(UUID player, int dx, int dy, int buttons, int wheel) {
        if (inputPort(player) != 0) return;
        if (buttons == 0) mouseButtons.remove(player);
        else mouseButtons.put(player, buttons);
        core.setMouseDelta(dx, dy);
        core.setMouseButtons(heldMouseButtons());
        core.setMouseWheel(wheel);
    }

    void pointer(UUID player, short x, short y, boolean pressed) {
        if (inputPort(player) != 0 || (!pressed && pointerOwner != null && !player.equals(pointerOwner))) return;
        pointerOwner = pressed ? player : null;
        pointerX = x;
        pointerY = y;
        core.setPointer(x, y, pressed);
    }

    private void releaseP1Devices(UUID player) {
        BitSet released = keys.remove(player);
        if (released != null) released.stream().filter(key -> !isKeyHeld(key)).forEach(key -> core.setKey(key, false));
        if (mouseButtons.remove(player) != null) core.setMouseButtons(heldMouseButtons());
        if (player.equals(pointerOwner)) releasePointer();
    }

    private void clearSharedP1Devices() {
        BitSet released = new BitSet();
        keys.values().forEach(released::or);
        keys.clear();
        released.stream().forEach(key -> core.setKey(key, false));
        if (!mouseButtons.isEmpty()) {
            mouseButtons.clear();
            core.setMouseButtons(0);
        }
        if (pointerOwner != null) releasePointer();
    }

    private void releasePointer() {
        core.setPointer(pointerX, pointerY, false);
        pointerOwner = null;
    }

    private boolean isKeyHeld(int key) {
        return keys.values().stream().anyMatch(held -> held.get(key));
    }

    private int heldMouseButtons() {
        int mask = 0;
        for (int buttons : mouseButtons.values()) mask |= buttons;
        return mask;
    }

    private boolean sharedAvailable() {
        return occupants[0] == null && !ports.isEmpty() && ports.get(0).index() == 0;
    }

    private void publish(int port) {
        Pad next = new Pad();
        UUID occupant = occupants[port];
        if (occupant != null) {
            Pad held = inputs.get(occupant);
            if (held != null) next = held;
        } else if (port == 0) {
            for (var entry : inputs.entrySet()) {
                if (selection(entry.getKey()) == SHARED) next.merge(entry.getValue());
            }
        }
        Pad previous = output[port];
        int changed = next.buttons ^ previous.buttons;
        while (changed != 0) {
            int button = Integer.numberOfTrailingZeros(changed);
            core.setButton(port, button, (next.buttons & (1 << button)) != 0);
            changed &= changed - 1;
        }
        for (int i = 0; i < next.axes.length; i++) {
            if (next.axes[i] != previous.axes[i]) core.setAnalog(port, i / 2, i % 2, next.axes[i]);
            previous.axes[i] = next.axes[i];
        }
        if (next.left != previous.left || next.right != previous.right || next.triggerButtons != previous.triggerButtons) {
            core.setGamepadTriggers(port, next.left, next.right, next.triggerButtons);
        }
        previous.buttons = next.buttons;
        previous.left = next.left;
        previous.right = next.right;
        previous.triggerButtons = next.triggerButtons;
    }

    private static final class Pad {
        int buttons, triggerButtons;
        short left, right;
        final short[] axes = new short[4];

        void merge(Pad other) {
            buttons |= other.buttons;
            triggerButtons |= other.triggerButtons;
            left = (short) Math.max(left, other.left);
            right = (short) Math.max(right, other.right);
            for (int i = 0; i < axes.length; i++) {
                if (Math.abs(other.axes[i]) > Math.abs(axes[i])) axes[i] = other.axes[i];
            }
        }
    }
}
