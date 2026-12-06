package com.retroconsole.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import com.retroconsole.block.RetroConsoleBlockEntity;
import com.retroconsole.client.bezel.BezelSettingsScreen;
import com.retroconsole.client.bezel.TvBezelRenderer;
import com.retroconsole.client.input.CoreInputProfile;
import com.retroconsole.client.input.PointerMapper;
import com.retroconsole.client.input.GamepadPoller;
import com.retroconsole.client.input.KeyboardMapper;
import com.retroconsole.client.input.MouseCapture;
import com.retroconsole.client.input.RetroInputSender;
import com.retroconsole.client.library.PlayStats;
import com.retroconsole.client.library.SaveStates;
import com.retroconsole.client.library.SoundPrefs;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.RetroCoopState;
import com.retroconsole.network.RetroCoreOptionsPacket;
import com.retroconsole.network.RetroKeyPacket;
import com.retroconsole.network.RetroPointerPacket;
import com.retroconsole.network.RetroPowerOffPacket;
import com.retroconsole.network.RetroSaveStatePacket;
import com.retroconsole.network.RetroViewPacket;
import com.retroconsole.network.payload.RetroPayloads;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

import net.minecraft.util.Mth;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Fullscreen GUI for viewing and playing a retro console game.
 * Input bindings live in {@link ModKeys} and are resolved via {@link RetroInputBindings}.
 */
public class TvScreen extends TrackedWidgetScreen {

    private static final org.slf4j.Logger CONTROL_LOG = org.slf4j.LoggerFactory.getLogger("RetroConsole-Control");

    private static final int BAR_HEIGHT = 24;
    private static final int COL_PANEL_2 = 0xFF14161C;
    private static final int COL_EDGE = 0xFF2A2F3A;
    private static final int COL_CAPTURE_HINT = 0xFFD8B45C;
    /** After this long without a frame the boot indicator turns into "No Signal". */
    private static final long BOOT_TIMEOUT_MS = 60_000L;
    /** When the "check the chat" line appears under the boot indicator. */
    private static final long BOOT_SLOW_MS = 10_000L;

    private final boolean modern = ClientUi.modern();
    private final TvMenu menu;
    private boolean viewSubscribed;
    private final BlockPos consolePos;
    private final UUID consoleId;
    private final String romId;
    private final String displayName;
    private final CoreInputProfile inputProfile;

    private long lastFlush = Util.getMillis();
    /** Screen opened = the moment the game was requested; the boot indicator counts from here. */
    private final long openedAtMs = System.currentTimeMillis();
    private boolean closed;

    private int[] thumbPixels;
    private int thumbW;
    private int thumbH;

    private final RetroInputSender input;

    private final GamepadPoller gamepad;

    private int frameX, frameY, frameW, frameH;
    /** Free stretch of the bottom bar between the left buttons and the volume slider. */
    private int barTextLeft, barTextRight;
    private boolean pointerDown;
    private PointerMapper.LibretroPointer pointer = new PointerMapper.LibretroPointer((short) 0, (short) 0);
    private short sentPx, sentPy;
    private boolean sentPpressed;
    private long lastPointerSendMs;
    private boolean virtualStylus;

    /** Relative-mouse capture for keyboard+mouse cores (Doom 3); unused otherwise. */
    private final MouseCapture mouse;
    /** RETROK codes currently held down, so releasing the capture can lift them all. */
    private final Set<Integer> heldKeys = new HashSet<>();

    public TvScreen(BlockPos consolePos, UUID consoleId, String romId) {
        this(consolePos, consoleId, romId, null);
    }

    public TvScreen(BlockPos consolePos, UUID consoleId, String romId, String systemId) {
        this(consolePos, consoleId, romId, systemId, selectedCoreAt(consolePos));
    }

    public TvScreen(BlockPos consolePos, UUID consoleId, String romId, String systemId, String coreId) {
        super(ModTexts.c("gui.title"));
        this.consolePos = consolePos;
        this.consoleId = consoleId;
        this.romId = romId != null ? romId : "";
        this.displayName = prettyName(this.romId);
        this.inputProfile = CoreInputProfile.forSystemId(systemId);
        this.input = new RetroInputSender(consolePos);
        this.gamepad = new GamepadPoller(this.input, coreId);
        this.mouse = new MouseCapture(consolePos);
        this.menu = new TvMenu(this);
    }

    static String selectedCoreAt(BlockPos pos) {
        var level = Minecraft.getInstance().level;
        if (level != null && level.getBlockEntity(pos) instanceof RetroConsoleBlockEntity console) {
            return console.getCoreName();
        }
        return "";
    }

    @Override protected void repositionElements() {
        // Both physical resize and Screen.init/re-init must reflow the same embedded menu.
        // Reflow does not close it, change its page, or repeat the VIEW subscription.
        if(modern) {menu.resize(minecraft,width,height);return;}
        super.repositionElements();
    }

    private static String prettyName(String romId) {
        if (romId == null || romId.isEmpty()) return "";
        String name = romId.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        return name.replace('_', ' ');
    }

    @Override
    protected void init() {
        if (!viewSubscribed) {
            NetAccess.sendToServer(RetroPayloads.VIEW, new RetroViewPacket(consolePos, true));
            viewSubscribed = true;
        }
        // Covers a login that raced the connection: mute is a server-side filter.
        ClientAudioHandler.syncMuteToServer();
        menu.resize(minecraft,width,height);
        if (modern) return;

        int y = this.height - BAR_HEIGHT + 2;
        int h = BAR_HEIGHT - 4;
        int[] widths = TvToolbarLayout.widths(this.width);

        int barLeft = 4;
        barLeft = addLeft(Button.builder(ModTexts.c("tv.power_off"), b -> {
            blip(0.8f);
            powerOffToMenu();
        }), barLeft, y, widths[0], h);
        barLeft = addLeft(Button.builder(ModTexts.c("tv.controls"), b -> {
            blip(1.2f);
            menu.open(TvMenu.Page.CONTROLS);
        }), barLeft, y, widths[1], h);
        barLeft = addLeft(Button.builder(ModTexts.c("tv.bezel"), b -> {
            blip(1.0f);
            minecraft.setScreen(new BezelSettingsScreen(this));
        }), barLeft, y, widths[2], h);
        barLeft = addLeft(Button.builder(ModTexts.c("play.coop"), b -> {
            blip(1.0f);
            menu.open(TvMenu.Page.COOP);
        }), barLeft, y, widths[3], h);

        int barRight = this.width - 4;
        barRight = addRight(new VolumeSlider(0, y, widths[4], h, SoundPrefs.volume()), barRight);

        barTextLeft = barLeft;
        barTextRight = barRight;
    }

    private int addLeft(Button.Builder builder, int x, int y, int w, int h) {
        addRenderableWidget(builder.bounds(x, y, w, h).build());
        return x + w + 4;
    }

    private int addRight(AbstractSliderButton widget, int rightEdge) {
        widget.setX(rightEdge - widget.getWidth());
        addRenderableWidget(widget);
        return widget.getX() - 4;
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(guiGraphics, mouseX, mouseY, partialTick);
        if (!menu.isOpen()) mouse.poll(minecraft);
        renderTvFrame(guiGraphics);
        TvBezelRenderer.render(guiGraphics, videoWidth(), height, modern ? 0 : BAR_HEIGHT,
                frameX, frameY, frameW, frameH, Util.getMillis());
        if (menu.isOpen()) {
            menu.render(guiGraphics,mouseX,mouseY,partialTick);
        } else if (!modern) {
            renderBar(guiGraphics);
            renderTrackedWidgets(guiGraphics, mouseX, mouseY, partialTick);
        } else if (frameX >= 74 && System.currentTimeMillis()-openedAtMs < 6000) {
            guiGraphics.drawString(font,UiTypography.text(ModTexts.s("play.open_hint",ModKeys.OPEN_MENU.getTranslatedKeyMessage().getString())),8,height-18,0xFFADB7C8,false);
        }
        if (!menu.isOpen() && inputProfile == CoreInputProfile.TOUCH_DUAL_SCREEN) {
            renderTouchCursor(guiGraphics);
        }
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        guiGraphics.fill(0, 0, this.width, this.height, 0xFF000000);
    }

    private int videoWidth() { return menu.videoWidth(); }

    private void renderTvFrame(GuiGraphics guiGraphics) {
        ClientConsoles.ScreenEntry entry = ClientConsoles.getScreen(consoleId);
        int screenH = this.height - (modern ? 0 : BAR_HEIGHT);
        int screenW = videoWidth();

        if (entry != null) {
            int texW = entry.width();
            int texH = entry.height();
            float scale = Math.min((float) screenW / texW, (float) screenH / texH);
            frameW = (int) (texW * scale);
            frameH = (int) (texH * scale);
            frameX = (screenW - frameW) / 2;
            frameY = (screenH - frameH) / 2;
            // Nearest only looks right at whole-number scales; anywhere else it eats
            // 1px glyph stems and small text becomes unreadable (see setLinear).
            float effective = (float) frameW / texW;
            entry.setLinear(Math.abs(effective - Math.round(effective)) > 0.02f);
            guiGraphics.blit(entry.id(), frameX, frameY,
                    0f, 0f, frameW, frameH, frameW, frameH);
        } else {
            frameX = frameY = frameW = frameH = 0;
            renderStandby(guiGraphics, screenH);
        }
    }

    /**
     * What fills the screen while no frame has arrived.
     *
     * <p>Opening a game is not instant: the server copies the core module and runs
     * {@code retro_load_game} before the first frame exists, which is seconds for a
     * libretro core and tens of seconds for mkxp-z / Ren'Py titles. A flat "No
     * Signal" during that window reads as "it failed", so show a boot indicator for
     * as long as the console is plausibly still loading.
     */
    private void renderStandby(GuiGraphics g, int screenH) {
        boolean hasGame = !displayName.isEmpty();
        long elapsedMs = System.currentTimeMillis() - openedAtMs;
        boolean stopped = ClientConsoles.stoppedAt(consoleId) >= openedAtMs;

        if (!hasGame || stopped || elapsedMs >= BOOT_TIMEOUT_MS) {
            g.drawCenteredString(this.font, ModTexts.s("gui.no_signal"),
                    videoWidth() / 2, screenH / 2, 0xFFFFFFFF);
            if (hasGame) {
                String name = this.font.plainSubstrByWidth(displayName, Math.max(60, videoWidth() - 40));
                g.drawCenteredString(this.font, name, videoWidth() / 2, screenH / 2 + 12, 0xFF707888);
            }
            return;
        }

        long now = Util.getMillis();
        int dots = (int) ((now / 400L) % 4L);
        long sec = elapsedMs / 1000L;
        // Long ROM names ("Castle of Illusion Starring Mickey Mouse…") must not
        // push the card past the window, so bound the name before measuring.
        String name = this.font.plainSubstrByWidth(displayName,
                Math.max(80, Math.min(260, videoWidth() - 100)));
        String title = ModTexts.s("gui.starting", name) + ".".repeat(dots);
        String hint = ModTexts.s("gui.starting_hint") + " \u00b7 "
                + ModTexts.s("gui.starting_elapsed", sec);
        boolean slow = elapsedMs >= BOOT_SLOW_MS;

        int cardW = Math.min(videoWidth() - 40, Math.max(232,
                Math.max(this.font.width(title), this.font.width(hint)) + 32));
        int cardH = slow ? 80 : 62;
        int x = (videoWidth() - cardW) / 2;
        int y = (screenH - cardH) / 2;

        g.fill(x - 1, y - 1, x + cardW + 1, y + cardH + 1, COL_EDGE);
        g.fill(x, y, x + cardW, y + cardH, COL_PANEL_2);

        g.drawCenteredString(this.font, title, videoWidth() / 2, y + 11, 0xFFFFFFFF);
        renderBootBar(g, x + 16, y + 30, cardW - 32);
        g.drawCenteredString(this.font, hint, videoWidth() / 2, y + 39, 0xFF9AA2B4);
        if (slow) {
            g.drawCenteredString(this.font, ModTexts.s("gui.starting_slow"),
                    videoWidth() / 2, y + 55, 0xFF707888);
        }
    }

    /** Indeterminate sweep — the motion is the message: the client is still waiting. */
    private void renderBootBar(GuiGraphics g, int x, int y, int w) {
        g.fill(x, y, x + w, y + 3, 0xFF2A2F3A);
        int seg = Math.max(28, w / 4);
        float phase = (Util.getMillis() % 1400L) / 1400f;
        int px = x + (int) ((w + seg) * phase) - seg;
        int l = Math.max(x, px);
        int r = Math.min(x + w, px + seg);
        if (r > l) g.fill(l, y, r, y + 3, 0xFF5FA8E0);
    }

    private void renderTouchCursor(GuiGraphics g) {
        if (!pointerDown && !virtualStylus) return;
        double nx = (pointer.x() + 32767.0) / 65534.0;
        double ny = (pointer.y() + 32767.0) / 65534.0;
        int cx = frameX + (int) (nx * frameW);
        int cy = frameY + (int) (ny * frameH);
        g.fill(cx - 2, cy - 2, cx + 3, cy + 3, 0xFFFFFFFF);
        g.fill(cx - 1, cy - 1, cx + 2, cy + 2, 0xFF000000);
    }

    private void renderBar(GuiGraphics guiGraphics) {
        guiGraphics.fill(0, this.height - BAR_HEIGHT, this.width, this.height, COL_PANEL_2);
        guiGraphics.fill(0, this.height - BAR_HEIGHT, this.width, this.height - BAR_HEIGHT + 1, COL_EDGE);
        // Draw only into the gap the widgets leave free, otherwise a narrow
        // window pushes the text over the co-op button.
        int avail = barTextRight - barTextLeft;
        if (avail < 16) return;
        int centerY = this.height - BAR_HEIGHT / 2 - 4;
        if (isKeyboardMouse()) {
            // The capture hint takes the game-name slot; the picture is never covered.
            String hint = this.font.plainSubstrByWidth(
                    ModTexts.s(mouse.isActive() ? "tv.capture_active" : "tv.capture"), avail);
            guiGraphics.drawCenteredString(this.font, hint,
                    barTextLeft + avail / 2, centerY, COL_CAPTURE_HINT);
            return;
        }
        if (!displayName.isEmpty()) {
            String title = this.font.plainSubstrByWidth(displayName, avail);
            guiGraphics.drawCenteredString(this.font, title, barTextLeft + avail / 2, centerY, 0xFFC8C8C8);
        }
    }


    // ------------------------------------------------------------------
    // Keyboard + mouse capture (Doom 3 and other keyboard+mouse cores)
    // ------------------------------------------------------------------

    private boolean isKeyboardMouse() {
        return inputProfile == CoreInputProfile.KEYBOARD_MOUSE;
    }

    /** True when the click landed on the game picture (or anywhere above the bar before the first frame). */
    private boolean insideVideoArea(double x, double y) {
        if (frameW > 0 && frameH > 0) {
            return PointerMapper.insideFrame(x, y, frameX, frameY, frameW, frameH);
        }
        return x < videoWidth() && y < this.height - (modern ? 0 : BAR_HEIGHT);
    }

    /**
     * Captured input is fully owned by the game: no hotkeys, no screen buttons.
     * Esc is Doom's menu key and is forwarded; Delete hands the cursor back, so
     * opening the in-game menu never drops the capture.
     */
    private boolean handleCapturedKeyPress(int keyCode) {
        if (keyCode == InputConstants.KEY_DELETE) {
            releaseInputCapture();
            if(modern) menu.open(TvMenu.Page.MAIN);
            return true;
        }
        int retroKey = KeyboardMapper.toRetroKey(keyCode);
        if (retroKey >= 0 && heldKeys.add(retroKey)) sendKey(retroKey, true);
        return true;
    }

    private void sendKey(int retroKey, boolean pressed) {
        NetAccess.sendToServer(RetroPayloads.KEY, new RetroKeyPacket(consolePos, retroKey, pressed));
    }

    private void releaseInputCapture() {
        if (!heldKeys.isEmpty()) {
            for (int key : heldKeys) sendKey(key, false);
            heldKeys.clear();
        }
        mouse.release(Minecraft.getInstance());
    }

    private static class VolumeSlider extends AbstractSliderButton {
        VolumeSlider(int x, int y, int w, int h, double initial) {
            super(x, y, w, h, Component.empty(), Mth.clamp(initial, 0.0, 1.0));
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(ModTexts.c("tv.volume", (int) Math.round(value * 100)));
        }

        @Override
        protected void applyValue() {
            ClientAudioHandler.setVolume((float) value);
        }

        @Override
        public void onRelease(double mouseX, double mouseY) {
            super.onRelease(mouseX, mouseY);
            SoundPrefs.setVolume((float) value);
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (!closed && !menu.isOpen()) gamepad.poll();
        if (menu.isOpen()) menu.tick();
        if (!menu.isOpen() && virtualStylus && inputProfile == CoreInputProfile.TOUCH_DUAL_SCREEN) {
            var rightStick = input.rightStick();
            int dx = rightStick.directionX();
            int dy = rightStick.directionY();
            if (dx != 0 || dy != 0) {
                pointer = PointerMapper.move(pointer, dx, dy, 400);
                sendPointerIfChanged(pointerDown);
            }
        }
        if (!romId.isEmpty()) {
            long now = Util.getMillis();
            if (now - lastFlush >= 60_000) {
                PlayStats.addPlaytime(romId, (now - lastFlush) / 1000);
                lastFlush = now;
            }
        }
    }

    @Override
    public void removed() {
        releaseInputCapture();
        if (!romId.isEmpty()) {
            PlayStats.addPlaytime(romId, (Util.getMillis() - lastFlush) / 1000);
            lastFlush = Util.getMillis();
            ClientConsoles.ScreenEntry entry = ClientConsoles.peekScreen(consoleId);
            if (entry != null) snapshotThumb(entry);
            saveThumbnail();
        }
        super.removed();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        
        if (mouse.isActive()) return handleCapturedKeyPress(keyCode);
        if (menu.isOpen()) { menu.keyPressed(keyCode, scanCode, modifiers); return true; }
        InputConstants.Key panelKey = InputConstants.getKey(keyCode, scanCode);
        if (ModKeys.isActiveAndMatches(ModKeys.OPEN_MENU, panelKey)) { menu.open(TvMenu.Page.MAIN); return true; }
        if (ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, panelKey)) { menu.open(TvMenu.Page.KEYBOARD); return true; }
        if (keyCode == InputConstants.KEY_ESCAPE) {
            this.onClose();
            return true;
        }
        if (ModKeys.isActiveAndMatches(ModKeys.VIRTUAL_STYLUS, InputConstants.getKey(keyCode,scanCode))
                && inputProfile == CoreInputProfile.TOUCH_DUAL_SCREEN) {
            virtualStylus = !virtualStylus;
            return true;
        }
        if (ModKeys.isActiveAndMatches(ModKeys.SAVE_STATE, InputConstants.getKey(keyCode, scanCode))) {
            requestState(true);
            return true;
        }
        if (ModKeys.isActiveAndMatches(ModKeys.LOAD_STATE, InputConstants.getKey(keyCode, scanCode))) {
            requestState(false);
            return true;
        }

        if (inputProfile == CoreInputProfile.TOUCH_DUAL_SCREEN
                && ModKeys.isActiveAndMatches(ModKeys.BTN_CURSOR_TOUCH, InputConstants.getKey(keyCode,scanCode))) {
            double mx = minecraft.mouseHandler.xpos()
                    * this.width / (double) minecraft.getWindow().getScreenWidth();
            double my = minecraft.mouseHandler.ypos()
                    * this.height / (double) minecraft.getWindow().getScreenHeight();
            if (PointerMapper.insideFrame(mx, my, frameX, frameY, frameW, frameH)) {
                pointer = PointerMapper.fromScreen(mx, my, frameX, frameY, frameW, frameH);
            }
            pointerDown = true;
            sendPointerState(true);
            return true;
        }
        if (input.handleKeyPressed(InputConstants.getKey(keyCode,scanCode))) return true;
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if(menu.isOpen()){menu.keyReleased(keyCode, scanCode, modifiers);return true;}
        if (mouse.isActive()) {
            int retroKey = KeyboardMapper.toRetroKey(keyCode);
            if (retroKey >= 0 && heldKeys.remove(retroKey)) sendKey(retroKey, false);
            return true;
        }
        if (inputProfile == CoreInputProfile.TOUCH_DUAL_SCREEN
                && ModKeys.isActiveAndMatches(ModKeys.BTN_CURSOR_TOUCH, InputConstants.getKey(keyCode,scanCode))) {
            pointerDown = false;
            sendPointerState(false);
            return true;
        }
        if (input.handleKeyReleased(InputConstants.getKey(keyCode,scanCode))) return true;
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return menu.isOpen() ? menu.charTyped(character, modifiers) : super.charTyped(character, modifiers);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if(menu.isOpen()){menu.mouseClicked(mouseX, mouseY, button);return true;}
        
        
        
        if (mouse.isActive()) {
            mouse.setButton(button, true);
            return true;
        }
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (isKeyboardMouse() && button == 0 && insideVideoArea(mouseX, mouseY)) {
            mouse.grab(minecraft);
            return true;
        }
        if (button == 0 && inputProfile == CoreInputProfile.TOUCH_DUAL_SCREEN
                && PointerMapper.insideFrame(mouseX, mouseY, frameX, frameY, frameW, frameH)) {
            setDragging(true);
            pointer = PointerMapper.fromScreen(mouseX, mouseY, frameX, frameY, frameW, frameH);
            pointerDown = true;
            sendPointerState(true);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if(menu.isOpen()){menu.mouseDragged(mouseX, mouseY, button, dx, dy);return true;}
        if (pointerDown && button == 0) {
            pointer = PointerMapper.fromScreen(mouseX, mouseY, frameX, frameY, frameW, frameH);
            sendPointerIfChanged(true);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if(menu.isOpen()){menu.mouseReleased(mouseX, mouseY, button);return true;}
        if (mouse.isActive()) {
            mouse.setButton(button, false);
            return true;
        }
        if (pointerDown && button == 0) {
            pointerDown = false;
            setDragging(false);
            pointer = PointerMapper.fromScreen(mouseX, mouseY, frameX, frameY, frameW, frameH);
            sendPointerState(false);
            setFocused(null);
            return true;
        }
        boolean handled = super.mouseReleased(mouseX, mouseY, button);
        setFocused(null);
        return handled;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (menu.isOpen()) return menu.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        if (mouse.isActive()) {
            if (scrollY != 0) mouse.addWheel((int) Math.signum(scrollY));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private void sendPointerState(boolean pressed) {
        sentPx = pointer.x();
        sentPy = pointer.y();
        sentPpressed = pressed;
        lastPointerSendMs = Util.getMillis();
        NetAccess.sendToServer(RetroPayloads.POINTER, new RetroPointerPacket(consolePos, sentPx, sentPy, pressed));
    }

    private void sendPointerIfChanged(boolean pressed) {
        boolean changed = pointer.x() != sentPx || pointer.y() != sentPy || pressed != sentPpressed;
        if (!changed) return;
        long now = Util.getMillis();
        if (pressed == sentPpressed && now - lastPointerSendMs < 16) return;
        lastPointerSendMs = now;
        sentPx = pointer.x();
        sentPy = pointer.y();
        sentPpressed = pressed;
        NetAccess.sendToServer(RetroPayloads.POINTER, new RetroPointerPacket(consolePos, sentPx, sentPy, pressed));
    }

    private void sendPointerRelease() {
        if (!sentPpressed && sentPx == 0 && sentPy == 0) return;
        sentPpressed = false;
        NetAccess.sendToServer(RetroPayloads.POINTER, new RetroPointerPacket(consolePos, sentPx, sentPy, false));
    }

    private void powerOffToMenu() {
        if (closed) return;
        closed = true;
        releaseInputCapture();
        input.releaseAll();
        input.sendAnalogZeros();
        sendPointerRelease();
        NetAccess.sendToServer(RetroPayloads.VIEW, new RetroViewPacket(consolePos, false));
        CONTROL_LOG.info("[control] UI Off pos={} console={}", consolePos, consoleId);
        NetAccess.sendToServer(RetroPayloads.POWER_OFF, new RetroPowerOffPacket(consolePos));
        Minecraft.getInstance().setScreen(ClientUi.library(consolePos));
    }

    /** Shared close path; menu navigation never invokes it. */
    private boolean closeView() {
        if (closed) return false;
        closed = true;
        releaseInputCapture();
        if (!romId.isEmpty()) {
            NetAccess.sendToServer(RetroPayloads.SAVE_STATE, new RetroSaveStatePacket(consolePos, 0, true, true));
        }
        input.releaseAll();
        input.sendAnalogZeros();
        gamepad.reset();
        sendPointerRelease();
        NetAccess.sendToServer(RetroPayloads.VIEW, new RetroViewPacket(consolePos, false));
        return true;
    }
    @Override public void onClose() { if(closeView())super.onClose(); }

    String gameName() { return displayName.isEmpty()?ModTexts.s("gui.title"):displayName; }
    BlockPos consolePosition() { return consolePos; }
    void onCoreOptions(RetroCoreOptionsPacket response) { menu.onCoreOptions(response); }
    void onCoopState(RetroCoopState state) { menu.onCoopState(state); }
    GamepadPoller gamepad() {
        if (gamepad.coreId().isBlank()) gamepad.setCore(selectedCoreAt(consolePos));
        return gamepad;
    }
    boolean touchProfile() {return inputProfile==CoreInputProfile.TOUCH_DUAL_SCREEN;}
    boolean keyboardProfile() {return isKeyboardMouse();}
    void suspendGameInput() {
        releaseInputCapture();input.releaseAll();input.clearKeyboardAnalog();input.sendAnalogZeros();gamepad.reset();
        pointerDown=false;setDragging(false);sendPointerRelease();setFocused(null);
    }
    void requestState(boolean save) {
        NetAccess.sendToServer(RetroPayloads.SAVE_STATE,new RetroSaveStatePacket(consolePos,0,save,false));
    }
    void returnToLibrary() {if(closeView())minecraft.setScreen(ClientUi.library(consolePos));}
    void powerOffFromMenu() {powerOffToMenu();}

    private void snapshotThumb(ClientConsoles.ScreenEntry entry) {
        int[] abgr = entry.lastAbgr();
        if (abgr == null) return;
        int w = entry.width();
        int h = entry.height();
        if (w <= 0 || h <= 0 || abgr.length < w * h) return;
        thumbW = w;
        thumbH = h;
        thumbPixels = abgr.clone();
    }

    private void saveThumbnail() {
        if (thumbPixels == null || thumbW <= 0 || thumbH <= 0) return;
        try (NativeImage img = new NativeImage(thumbW, thumbH, false)) {
            for (int y = 0; y < thumbH; y++) {
                for (int x = 0; x < thumbW; x++) {
                    int p = thumbPixels[y * thumbW + x];
                    int r = p & 0xFF;
                    int g = (p >> 8) & 0xFF;
                    int b = (p >> 16) & 0xFF;
                    img.setPixelRGBA(x, y, net.minecraft.util.FastColor.ARGB32.color(255, b, g, r));
                }
            }
            var thumb = SaveStates.thumbFor(romId);
            Files.createDirectories(thumb.getParent());
            img.writeToFile(thumb.toFile());
            TextureCache.invalidate(thumb);
        } catch (Exception ignored) {}
    }

    private void blip(float pitch) {
        Minecraft.getInstance().getSoundManager().play(
                SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_HAT, pitch));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }
}
