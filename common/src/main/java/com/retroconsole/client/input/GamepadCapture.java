package com.retroconsole.client.input;

import java.util.function.IntPredicate;
import java.util.function.IntToDoubleFunction;

/** Captures one standard GLFW input, with neutral checks before and after the gesture. */
public final class GamepadCapture {
    public enum Kind { BUTTON, STICK, TRIGGER }
    public enum Stage { WAIT_FOR_NEUTRAL, WAIT_FOR_INPUT, WAIT_FOR_RELEASE, COMPLETE }

    public record Selection(int index, boolean inverted) {}

    private static final double RELEASE_THRESHOLD = 0.25;
    private static final double PRESS_THRESHOLD = 0.65;

    private final Kind kind;
    private final int first;
    private final int end;
    private Stage stage = Stage.WAIT_FOR_NEUTRAL;
    private Selection selection;

    public GamepadCapture(Kind kind) {
        this.kind = kind;
        first = kind == Kind.TRIGGER ? GamepadProfile.FIRST_TRIGGER : 0;
        end = switch (kind) {
            case BUTTON -> GamepadProfile.GLFW_BUTTONS.size();
            case STICK -> GamepadProfile.FIRST_TRIGGER;
            case TRIGGER -> GamepadProfile.AXES.size();
        };
    }

    public Stage stage() { return stage; }
    public Selection selection() { return selection; }

    void sample(IntPredicate buttons, IntToDoubleFunction axes) {
        if (stage == Stage.COMPLETE) return;
        int strongest = first;
        double value = 0;
        for (int i = first; i < end; i++) {
            double input = switch (kind) {
                case BUTTON -> buttons.test(i) ? 1 : 0;
                case STICK -> axes.applyAsDouble(i);
                case TRIGGER -> GamepadMapping.normalizeTrigger((float) axes.applyAsDouble(i));
            };
            if (Math.abs(input) > Math.abs(value)) {
                strongest = i;
                value = input;
            }
        }
        double magnitude = Math.abs(value);
        switch (stage) {
            case WAIT_FOR_NEUTRAL -> {
                if (magnitude <= RELEASE_THRESHOLD) stage = Stage.WAIT_FOR_INPUT;
            }
            case WAIT_FOR_INPUT -> {
                if (magnitude >= PRESS_THRESHOLD) {
                    selection = new Selection(strongest, value < 0);
                    stage = Stage.WAIT_FOR_RELEASE;
                }
            }
            case WAIT_FOR_RELEASE -> {
                if (magnitude <= RELEASE_THRESHOLD) stage = Stage.COMPLETE;
            }
            case COMPLETE -> { }
        }
    }
}
