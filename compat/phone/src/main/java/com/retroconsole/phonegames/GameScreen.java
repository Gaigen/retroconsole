package com.retroconsole.phonegames;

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
import com.retroconsolemedia.api.client.PhoneAppView;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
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
        super(Component.literal(game.displayName()), phone, handheld, PhoneAppView.createPointer(matches, true));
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
        menu.resize((int) Math.floor(panel.width() / menuScale), (int) Math.floor(panel.height() / menuScale));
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
    public PhoneAppView.Pointer heldPointer() {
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
            if (pad.pressed(GLFW.GLFW_GAMEPAD_BUTTON_B)) menu.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
            else if (pad.pressed(GLFW.GLFW_GAMEPAD_BUTTON_A)) menu.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
            else if (pad.pressed(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_UP)) menu.keyPressed(new KeyEvent(GLFW.GLFW_KEY_UP, 0, 0));
            else if (pad.pressed(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_DOWN)) menu.keyPressed(new KeyEvent(GLFW.GLFW_KEY_DOWN, 0, 0));
        }

        if (menu.isOpen()) return;
        if (pad.retroButtons() == 0) waitForNeutralPad = false;
        if (!waitForNeutralPad) gamepad.poll();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (mouse.isActive()) {
            if (key == GLFW.GLFW_KEY_DELETE || ModKeys.isActiveAndMatches(ModKeys.OPEN_MENU, event)
                    || ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, event)) {
                showMenu(ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, event));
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
        if (!handheld && !menu.isOpen() && PhoneAppView.isHeldControlKey(event) && canPlayInHand.test(minecraft)) {
            suspendGameInput();
            handheld = true;
            pointer.reset();
            rebuildWidgets();
            return true;
        }
        boolean toggle = ModKeys.isActiveAndMatches(ModKeys.OPEN_MENU, event)
                || ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, event);
        if (toggle && key == toggleHeld) return true;
        if (toggle) toggleHeld = key;

        if (menu.isOpen()) {
            menu.keyPressed(event);
            return true;
        }
        if (selectHotbar(event)) return true;
        if (session.status() != LocalGameSession.Status.PLAYING) return super.keyPressed(event);
        if (toggle) {
            showMenu(ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, event));
            return true;
        }
        if (ModKeys.isActiveAndMatches(ModKeys.SAVE_STATE, event)) {
            requestState(true);
            return true;
        }
        if (ModKeys.isActiveAndMatches(ModKeys.LOAD_STATE, event)) {
            requestState(false);
            return true;
        }
        return input.handleKeyPressed(event) || super.keyPressed(event);
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        int key = event.key();
        if (toggleHeld == key) toggleHeld = GLFW.GLFW_KEY_UNKNOWN;
        if (mouse.isActive()) {
            int retroKey = KeyboardMapper.toRetroKey(key);
            if (heldKeys.remove(retroKey)) session.key(retroKey, false);
            return true;
        }
        if (menu.isOpen()) return menu.keyReleased(event);
        return input.handleKeyReleased(event) || super.keyReleased(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        return menu.isOpen() && menu.charTyped(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (mouse.isActive()) {
            mouse.setButton(event.button(), true);
            return true;
        }
        if (handheld && !menu.isOpen()) {
            if (event.button() != 0 || !pointer.hitsMenuButton(event.x(), event.y(), width, height)) return false;
            showMenu(false);
            return true;
        }
        var point = screenPoint(event.x(), event.y());
        if (event.button() == 0 && homeGesture(point.x(), point.y())) {
            onClose();
            return true;
        }
        if (menu.isOpen()) {
            return panel.contains(point.x(), point.y()) && menu.mouseClicked(new MouseButtonEvent(localX(point.x()), localY(point.y()), event.buttonInfo()), doubleClick);
        }
        if (super.mouseClicked(event, doubleClick)) return true;
        if (event.button() != 0 || !panelVisible() || texture.id() == null) return false;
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
    public boolean mouseReleased(MouseButtonEvent event) {
        if (mouse.isActive()) {
            mouse.setButton(event.button(), false);
            return true;
        }
        if (stylusDown && event.button() == 0) {
            sendStylus(screenPoint(event.x(), event.y()), false);
            stylusDown = false;
            setDragging(false);
            return true;
        }
        if (menu.isOpen()) {
            var point = screenPoint(event.x(), event.y());
            return menu.mouseReleased(new MouseButtonEvent(localX(point.x()), localY(point.y()), event.buttonInfo()));
        }
        return !handheld && super.mouseReleased(event);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (menu.isOpen()) {
            var point = screenPoint(event.x(), event.y());
            var previous = screenPoint(event.x() - dx, event.y() - dy);
            return menu.mouseDragged(new MouseButtonEvent(localX(point.x()), localY(point.y()), event.buttonInfo()),
                    localX(point.x()) - localX(previous.x()), localY(point.y()) - localY(previous.y()));
        }
        if (mouse.isActive()) return true;
        if (stylusDown && event.button() == 0) {
            sendStylus(screenPoint(event.x(), event.y()), true);
            return true;
        }
        return !handheld && super.mouseDragged(event, dx, dy);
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
        inventory.setSelectedSlot(Math.floorMod(inventory.getSelectedSlot() + (vertical > 0 ? -1 : 1), minecraft.options.keyHotbarSlots.length));
        onClose();
        return true;
    }

    private void sendStylus(Point point, boolean pressed) {
        var video = videoBounds(panel.width());
        stylus = PointerMapper.fromScreen(point.x(), point.y(), video.x(), video.y(), video.width(), video.height());
        session.stylus(stylus.x(), stylus.y(), pressed);
    }

    private boolean selectHotbar(KeyEvent event) {
        if (minecraft.player == null) return false;
        for (int slot = 0; slot < minecraft.options.keyHotbarSlots.length; slot++) {
            if (minecraft.options.keyHotbarSlots[slot].matches(event)) {
                if (minecraft.player.getInventory().getSelectedSlot() != slot) {
                    minecraft.player.getInventory().setSelectedSlot(slot);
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
    protected void extractPanel(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (!menu.isOpen()) mouse.poll(minecraft);
        texture.update(minecraft, session.frame());
        drawPanelBackground(graphics);
        super.extractPanel(graphics, mouseX, mouseY, delta);
        if (menu.isOpen()) {
            try (var viewport = new PhoneViewport(graphics, panel, menuScale)) {
                menu.extractRenderState(graphics, (int) Math.floor(localX(mouseX)), (int) Math.floor(localY(mouseY)), delta);
            }
        }
        if (notice != null && Util.getMillis() < noticeUntil) {
            var colors = phone.theme().content();
            var lines = font.split(notice, panel.width() - 12);
            int y = panel.bottom() - lines.size() * 10 - 7;
            graphics.fill(panel.x() + 2, y - 3, panel.right() - 2, panel.bottom() - 3, colors.card());
            for (var line : lines) {
                graphics.text(font, line, panel.x() + 6, y, colors.text(), false);
                y += 10;
            }
        }
    }

    @Override
    protected void drawPanelBackground(GuiGraphicsExtractor graphics) {
        super.drawPanelBackground(graphics);
        int x = panel.x();
        int y = panel.y();
        int w = menu.isOpen() ? Math.round(menu.videoWidth() * menuScale) : panel.width();
        graphics.fill(x, y, panel.right(), panel.bottom(), 0xFF0C110F);
        if (texture.id() != null && w > 1) {
            var video = videoBounds(w);
            graphics.blit(texture.id(), video.x(), video.y(), video.right(), video.bottom(), 0, 1, 0, 1);
        }
        if (leaving || texture.id() == null) {
            var label = text(leaving ? "saving" : "loading");
            graphics.text(font, label, panel.x() + (panel.width() - font.width(label)) / 2,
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
