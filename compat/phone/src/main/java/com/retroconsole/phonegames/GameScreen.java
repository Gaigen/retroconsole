package com.retroconsole.phonegames;

import com.mojang.blaze3d.platform.InputConstants;
import com.retroconsole.client.ModKeys;
import com.retroconsole.client.TvMenu;
import com.retroconsole.client.input.CoreInputProfile;
import com.retroconsole.client.input.GamepadPoller;
import com.retroconsole.client.input.KeyboardMapper;
import com.retroconsole.client.input.MouseCapture;
import com.retroconsole.client.input.PointerMapper;
import com.retroconsole.client.input.RetroInputSender;
import com.retroconsole.library.RomLibrary;
import com.retroconsole.network.RetroCoreOptionsPacket;
import com.retroconsole.network.RetroCoreOptionsRequest;
import com.retroconsolemedia.api.client.PhoneAppContext;
import com.retroconsolemedia.api.client.PhoneAppWindow.Bounds;
import com.retroconsolemedia.api.client.PhoneOrientation;
import com.retroconsolemedia.client.PhoneHeldPointer;
import com.retroconsolemedia.client.RetroConsoleMediaClient;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static com.retroconsole.phonegames.PhoneGamesModule.text;

final class GameScreen extends PhoneScreen implements TvMenu.PortableSession {
    private final LocalGameSession session;
    private final RetroInputSender input;
    private final GamepadPoller gamepad;
    private final TvMenu menu = new TvMenu(this);
    private final CoreInputProfile inputProfile;
    private final MouseCapture mouse;
    private final Set<Integer> heldKeys = new HashSet<>();
    private boolean stylusDown;
    private PointerMapper.LibretroPointer stylus = new PointerMapper.LibretroPointer((short) 0, (short) 0);

    private final GameTexture texture;
    private final Predicate<Minecraft> canPlayInHand;
    private final Supplier<LibraryScreen> library;

    private Button menuButton;
    private float menuScale;
    private int toggleHeld = GLFW.GLFW_KEY_UNKNOWN;
    private boolean waitForNeutralPad = true;
    private boolean leaving;
    private Component notice;
    private long noticeUntil;

    GameScreen(PhoneAppContext phone, String coreId, RomLibrary.Rom game, LocalGameSession session, GameTexture texture,
               boolean handheld, Predicate<Minecraft> canPlayInHand, Predicate<ItemStack> matches,
               Supplier<LibraryScreen> library) {
        super(Component.literal(game.displayName()), phone, handheld, new PhoneHeldPointer(matches, true));
        this.session = session;
        this.texture = texture;
        this.canPlayInHand = canPlayInHand;
        this.library = library;
        input = RetroInputSender.local(session);
        gamepad = new GamepadPoller(input, coreId);
        inputProfile = CoreInputProfile.forSession(coreId, game.system());
        mouse = new MouseCapture(session::mouse);
    }

    @Override
    protected void init() {
        layout();
        menuScale = responsiveScale(phone.orientation() == PhoneOrientation.LANDSCAPE ? 630 : 310, 168);
        menu.resize(minecraft, (int) Math.floor(panel.width() / menuScale), (int) Math.floor(panel.height() / menuScale));
        menuButton = button(Component.literal("☰"), panel.right() - 26, panel.y() + 6, 20, 17, false,
                ignored -> showMenu(false));
        menuButton.setTooltip(Tooltip.create(Component.translatable("retroconsole.play.menu")));
        updateMenuButton();
    }

    private void updateMenuButton() {
        menuButton.visible = session.status() == LocalGameSession.Status.PLAYING && !leaving && !menu.isOpen();
    }

    private void showMenu(boolean keyboard) {
        if (leaving || session.status() != LocalGameSession.Status.PLAYING) return;
        menu.showPortable(keyboard);
        updateMenuButton();
    }

    @Override
    public boolean drawsHeldPanel() {
        return handheld && menu.isOpen();
    }

    @Override
    public PhoneHeldPointer heldPointer() {
        return handheld && session.status() == LocalGameSession.Status.PLAYING ? pointer : null;
    }

    @Override
    public void tick() {
        if (handheld && !canPlayInHand.test(minecraft)) {
            onClose();
            return;
        }
        switch (session.status()) {
            case CLOSED -> back(null);
            case BUSY -> back(text("busy"));
            case OPEN_FAILED, GAME_FAILED -> back(text("open_failed"));
            case RESUME_FAILED -> back(text("resume_failed"));
            case SAVE_FAILED -> back(text("save_failed"));
            case PLAYING -> pollControls();
            default -> { }
        }
        updateMenuButton();
    }

    private void pollControls() {
        pad.poll();
        if (!minecraft.isWindowActive()) {
            suspendGameInput();
            return;
        }

        if (pad.pressed(GLFW.GLFW_GAMEPAD_BUTTON_GUIDE)) {
            if (menu.isOpen()) menu.onClose();
            else showMenu(false);
        } else if (menu.isOpen()) {
            menu.tick();
            if (pad.pressed(GLFW.GLFW_GAMEPAD_BUTTON_B)) menu.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
            else if (pad.pressed(GLFW.GLFW_GAMEPAD_BUTTON_A)) menu.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
            else if (pad.pressed(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_UP)) menu.keyPressed(GLFW.GLFW_KEY_UP, 0, 0);
            else if (pad.pressed(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_DOWN)) menu.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0);
        }

        if (menu.isOpen()) return;
        if (pad.retroButtons() == 0) waitForNeutralPad = false;
        if (!waitForNeutralPad) gamepad.poll();
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        var binding = InputConstants.getKey(key, scanCode);
        if (mouse.isActive()) {
            if (key == GLFW.GLFW_KEY_DELETE || ModKeys.isActiveAndMatches(ModKeys.OPEN_MENU, binding)
                    || ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, binding)) {
                showMenu(ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, binding));
            } else {
                int retroKey = KeyboardMapper.toRetroKey(key);
                if (retroKey >= 0 && heldKeys.add(retroKey)) session.key(retroKey, true);
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (!menu.isOpen() && RetroConsoleMediaClient.HELD_POINTER.matches(key, scanCode) && canPlayInHand.test(minecraft)) {
            if (!handheld) {
                suspendGameInput();
                handheld = true;
                pointer.reset();
                rebuildWidgets();
            }
            return true;
        }
        boolean toggle = ModKeys.isActiveAndMatches(ModKeys.OPEN_MENU, binding)
                || ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, binding);
        if (toggle && key == toggleHeld) return true;
        if (toggle) toggleHeld = key;

        if (menu.isOpen()) {
            menu.keyPressed(key, scanCode, modifiers);
            return true;
        }
        if (selectHotbar(key, scanCode)) return true;
        if (session.status() != LocalGameSession.Status.PLAYING) return super.keyPressed(key, scanCode, modifiers);
        if (toggle) {
            showMenu(ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, binding));
            return true;
        }
        if (ModKeys.isActiveAndMatches(ModKeys.SAVE_STATE, binding)) {
            requestState(true);
            return true;
        }
        if (ModKeys.isActiveAndMatches(ModKeys.LOAD_STATE, binding)) {
            requestState(false);
            return true;
        }
        return input.handleKeyPressed(binding) || super.keyPressed(key, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int key, int scanCode, int modifiers) {
        if (toggleHeld == key) toggleHeld = GLFW.GLFW_KEY_UNKNOWN;
        if (mouse.isActive()) {
            int retroKey = KeyboardMapper.toRetroKey(key);
            if (heldKeys.remove(retroKey)) session.key(retroKey, false);
            return true;
        }
        if (menu.isOpen()) return menu.keyReleased(key, scanCode, modifiers);
        return input.handleKeyReleased(InputConstants.getKey(key, scanCode)) || super.keyReleased(key, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return menu.isOpen() && menu.charTyped(character, modifiers);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (mouse.isActive()) {
            mouse.setButton(button, true);
            return true;
        }
        if (handheld && !menu.isOpen()) {
            if (button != 0 || !pointer.hitsMenuButton(x, y, width, height)) return false;
            showMenu(false);
            return true;
        }
        var point = screenPoint(x, y);
        if (button == 0 && homeGesture(point.x(), point.y())) {
            onClose();
            return true;
        }
        if (menu.isOpen()) {
            return panel.contains(point.x(), point.y()) && menu.mouseClicked(localX(point.x()), localY(point.y()), button);
        }
        if (super.mouseClicked(x, y, button)) return true;
        if (button != 0 || !panelVisible() || texture.id() == null) return false;
        var video = videoBounds(panel.width());
        if (!PointerMapper.insideFrame(point.x(), point.y(), video.x(), video.y(), video.width(), video.height())) {
            return false;
        }
        return switch (inputProfile) {
            case KEYBOARD_MOUSE -> {
                mouse.grab(minecraft);
                yield true;
            }
            case TOUCH_DUAL_SCREEN -> {
                stylusDown = true;
                setDragging(true);
                sendStylus(point, true);
                yield true;
            }
            case STANDARD -> false;
        };
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (mouse.isActive()) {
            mouse.setButton(button, false);
            return true;
        }
        if (stylusDown && button == 0) {
            sendStylus(screenPoint(x, y), false);
            stylusDown = false;
            setDragging(false);
            return true;
        }
        if (menu.isOpen()) {
            var point = screenPoint(x, y);
            return menu.mouseReleased(localX(point.x()), localY(point.y()), button);
        }
        return !handheld && super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (menu.isOpen()) {
            var point = screenPoint(x, y);
            var previous = screenPoint(x - dx, y - dy);
            return menu.mouseDragged(localX(point.x()), localY(point.y()), button,
                    localX(point.x()) - localX(previous.x()), localY(point.y()) - localY(previous.y()));
        }
        if (mouse.isActive()) return true;
        if (stylusDown && button == 0) {
            sendStylus(screenPoint(x, y), true);
            return true;
        }
        return !handheld && super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (mouse.isActive()) {
            mouse.addWheel((int) Math.signum(vertical));
            return true;
        }
        if (menu.isOpen()) {
            var point = screenPoint(x, y);
            return panel.contains(point.x(), point.y()) &&
                    menu.mouseScrolled(localX(point.x()), localY(point.y()), horizontal, vertical);
        }
        if (handheld) return true;
        if (minecraft.player == null || vertical == 0) return false;
        var inventory = minecraft.player.getInventory();
        inventory.selected = Math.floorMod(inventory.selected + (vertical > 0 ? -1 : 1), minecraft.options.keyHotbarSlots.length);
        onClose();
        return true;
    }

    private void sendStylus(Point point, boolean pressed) {
        var video = videoBounds(panel.width());
        stylus = PointerMapper.fromScreen(point.x(), point.y(), video.x(), video.y(), video.width(), video.height());
        session.stylus(stylus.x(), stylus.y(), pressed);
    }

    private boolean selectHotbar(int key, int scanCode) {
        if (minecraft.player == null) return false;
        for (int slot = 0; slot < minecraft.options.keyHotbarSlots.length; slot++) {
            if (minecraft.options.keyHotbarSlots[slot].matches(key, scanCode)) {
                if (minecraft.player.getInventory().selected != slot) {
                    minecraft.player.getInventory().selected = slot;
                    onClose();
                }
                return true;
            }
        }
        return false;
    }

    private double localX(double x) { return (x - panel.x()) / menuScale; }
    private double localY(double y) { return (y - panel.y()) / menuScale; }

    @Override
    public void onClose() {
        minecraft.setScreen(null);
    }

    boolean uses(LocalGameSession session) { return this.session == session; }

    @Override
    public String gameName() { return title.getString(); }

    @Override
    public GamepadPoller gamepad() { return gamepad; }

    @Override
    public void suspendGameInput() {
        for (int key : heldKeys) session.key(key, false);
        heldKeys.clear();
        if (minecraft != null) mouse.release(minecraft);
        if (stylusDown) {
            session.stylus(stylus.x(), stylus.y(), false);
            stylusDown = false;
            setDragging(false);
        }
        gamepad.reset();
        input.releaseAll();
        input.clearKeyboardAnalog();
        input.sendAnalogZeros();
        waitForNeutralPad = true;
        setFocused(null);
    }

    @Override
    public void requestState(boolean save) {
        session.requestState(save, result -> minecraft.execute(() -> {
            if (minecraft.screen != this) return;
            notice = text(save
                    ? (result ? "manual_saved" : "save_failed")
                    : (result ? "manual_loaded" : "manual_load_failed"));
            noticeUntil = Util.getMillis() + 2400;
        }));
    }

    @Override
    public void requestCoreSettings(RetroCoreOptionsRequest request, Consumer<RetroCoreOptionsPacket> reply) {
        session.requestCoreSettings(request, response -> minecraft.execute(() -> {
            if (minecraft.screen == this) reply.accept(response);
        }));
    }

    @Override
    public void returnToLibrary() {
        if (leaving) return;
        leaving = true;
        if (menu.isOpen()) menu.onClose();
        updateMenuButton();
        session.close(true);
    }

    private void back(Component warning) {
        var screen = library.get();
        screen.handheld = handheld;
        screen.returned(warning);
        minecraft.setScreen(screen);
    }

    @Override
    protected void renderPanel(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        if (!menu.isOpen()) mouse.poll(minecraft);
        texture.update(minecraft, session.frame());
        super.renderPanel(graphics, mouseX, mouseY, delta);
        if (menu.isOpen()) {
            var content = new ViewportGraphics(minecraft, graphics, panel, menuScale);
            try {
                menu.render(content, (int) Math.floor(localX(mouseX)), (int) Math.floor(localY(mouseY)), delta);
            } finally {
                content.finish();
            }
        }
        if (notice != null && Util.getMillis() < noticeUntil) {
            var colors = phone.theme().content();
            var lines = font.split(notice, panel.width() - 12);
            int y = panel.bottom() - lines.size() * 10 - 7;
            graphics.fill(panel.x() + 2, y - 3, panel.right() - 2, panel.bottom() - 3, colors.card());
            for (var line : lines) {
                graphics.drawString(font, line, panel.x() + 6, y, colors.text(), false);
                y += 10;
            }
        }
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        super.renderBackground(graphics, mouseX, mouseY, delta);
        int x = panel.x();
        int y = panel.y();
        int w = menu.isOpen() ? Math.round(menu.videoWidth() * menuScale) : panel.width();
        graphics.fill(x, y, panel.right(), panel.bottom(), 0xFF0C110F);
        if (texture.id() != null && w > 1) {
            var video = videoBounds(w);
            graphics.blit(texture.id(), video.x(), video.y(), video.width(), video.height(),
                    0, 0, texture.width(), texture.height(), texture.width(), texture.height());
        }
        if (leaving || texture.id() == null) {
            var label = text(leaving ? "saving" : "loading");
            graphics.drawString(font, label, panel.x() + (panel.width() - font.width(label)) / 2,
                    panel.y() + panel.height() / 2 - 6, 0xFFF2F4F2, false);
        }
    }

    private Bounds videoBounds(int maxWidth) {
        float aspect = texture.aspect();
        int w = Math.min(maxWidth, Math.max(1, Math.round(panel.height() * aspect)));
        int h = Math.min(panel.height(), Math.max(1, Math.round(maxWidth / aspect)));
        return new Bounds(
                panel.x() + (maxWidth - w) / 2, panel.y() + (panel.height() - h) / 2, w, h);
    }

    @Override
    public void removed() {
        super.removed();
        suspendGameInput();
        if (menu.isOpen()) menu.onClose();
    }
}
