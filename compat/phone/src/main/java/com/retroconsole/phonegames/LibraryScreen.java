package com.retroconsole.phonegames;

import com.retroconsole.client.ModernCoreSelectScreen;
import com.retroconsole.config.RetroSettings;
import com.retroconsole.platform.OsUtil;
import com.retroconsolemedia.api.client.PhoneAppView;
import com.retroconsolemedia.api.client.PhoneHandset;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import com.retroconsole.library.RomLibrary;
import com.retroconsolemedia.api.client.PhoneAppContext;
import com.retroconsolemedia.api.client.PhoneOrientation;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.util.Locale;

import static com.retroconsole.phonegames.PhoneGamesModule.text;

/** Hosts RetroConsole's real library in phone coordinates. */
final class LibraryScreen extends PhoneScreen {
    private final ModernCoreSelectScreen library = new ModernCoreSelectScreen(null);
    private final PortableGames games;
    private float scale;
    private boolean dragging;
    private Component status;

    LibraryScreen(PhoneAppContext phone, PortableGames games) {
        super(text("title"), phone, phone.handheld(), pointer(phone));
        this.games = games;
        library.attachPortableLauncher(this::launch);
    }

    private static PhoneAppView.Pointer pointer(PhoneAppContext phone) {
        var player = Minecraft.getInstance().player;
        var handset = player == null ? ItemStack.EMPTY : player.getItemInHand(phone.hand());
        var identity = PhoneHandset.isPhone(handset) ? new PhoneHandset(handset) : null;
        return PhoneAppView.createPointer(stack -> identity != null && identity.matches(stack));
    }

    @Override
    protected void init() {
        layout();
        scale = responsiveScale(phone.orientation() == PhoneOrientation.LANDSCAPE ? 630 : 310, 184);
        library.init((int) Math.floor(panel.width() / scale), (int) Math.floor(panel.height() / scale));
        library.hideDesktopControls();
    }

    @Override
    protected void extractPanel(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        drawPanelBackground(graphics);
        int localX = (int) Math.floor(x(mouseX));
        int localY = (int) Math.floor(y(mouseY));
        try (var viewport = new PhoneViewport(graphics, panel, scale)) {
            library.extractBackground(graphics, localX, localY, delta);
            library.extractRenderState(graphics, localX, localY, delta);
        }
        if (status != null) {
            var theme = phone.theme().content();
            var lines = font.split(status, panel.width() - 12);
            int top = panel.bottom() - 7 - lines.size() * 10;
            graphics.fill(panel.x() + 2, top - 4, panel.right() - 2, panel.bottom() - 2, theme.card());
            for (var line : lines) {
                graphics.text(font, line, panel.x() + 6, top, theme.text(), false);
                top += 10;
            }
        }
    }

    private boolean launch(RomLibrary.Rom game, RomLibrary.Core core, boolean resume) {
        if (minecraft.player == null) return false;
        if (!OsUtil.isLinux() && !OsUtil.isWindows()) {
            status = text("unsupported");
            return false;
        }
        var path = LocalLibrary.corePath(core);
        if (path == null) {
            status = text("core_missing");
            return false;
        }
        String coreId = core.id().toLowerCase(Locale.ROOT);
        if (!RetroSettings.enable3ds() && coreId.contains("citra")) {
            status = Component.translatable("retroconsole.error.3ds_disabled");
            return false;
        }
        if (!Files.isRegularFile(game.path())) {
            status = text("open_failed");
            return false;
        }
        if (coreId.startsWith("dolphin_libretro") && RomLibrary.isPs2Iso(game.path())) {
            status = Component.translatable("retroconsole.error.dolphin_ps2");
            return false;
        }
        status = games.start(minecraft, phone.withHandheld(handheld), this, path, core.id(), game, resume);
        return status == null;
    }

    void returned(Component warning) {
        status = warning;
    }

    @Override
    public void tick() {
        if (handheld && (!PhoneHandset.canInteractInHand(minecraft)
                || !pointer.matches(minecraft.player.getMainHandItem()))) {
            minecraft.setScreen(null);
            return;
        }
        library.tick();
        pad.poll();
        if (!minecraft.isWindowActive()) return;
        forward(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_UP, GLFW.GLFW_KEY_UP);
        forward(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_DOWN, GLFW.GLFW_KEY_DOWN);
        forward(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_LEFT, GLFW.GLFW_KEY_LEFT);
        forward(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_RIGHT, GLFW.GLFW_KEY_RIGHT);
        forward(GLFW.GLFW_GAMEPAD_BUTTON_A, GLFW.GLFW_KEY_ENTER);
        forward(GLFW.GLFW_GAMEPAD_BUTTON_B, GLFW.GLFW_KEY_ESCAPE);
    }

    private void forward(int button, int key) {
        if (pad.pressed(button) && minecraft.screen == this) keyPressed(new KeyEvent(key, 0, 0));
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        var point = screenPoint(event.x(), event.y());
        if (event.button() == 0 && homeGesture(point.x(), point.y())) {
            onClose();
            return true;
        }
        if (!panelVisible() || !panel.contains(point.x(), point.y())) return false;
        status = null;
        dragging = library.mouseClicked(new MouseButtonEvent(x(point.x()), y(point.y()), event.buttonInfo()), doubleClick);
        return dragging;
    }

    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        var point = screenPoint(mouseX, mouseY);
        library.mouseMoved(x(point.x()), y(point.y()));
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        var point = screenPoint(event.x(), event.y());
        dragging = false;
        return library.mouseReleased(new MouseButtonEvent(x(point.x()), y(point.y()), event.buttonInfo()));
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (!dragging) return false;
        var point = screenPoint(event.x(), event.y());
        var previous = screenPoint(event.x() - dx, event.y() - dy);
        return library.mouseDragged(new MouseButtonEvent(x(point.x()), y(point.y()), event.buttonInfo()),
                x(point.x()) - x(previous.x()), y(point.y()) - y(previous.y()));
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        var point = screenPoint(mouseX, mouseY);
        return panelVisible() && panel.contains(point.x(), point.y()) && library.mouseScrolled(x(point.x()), y(point.y()), horizontal, vertical);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        status = null;
        if (key == GLFW.GLFW_KEY_ESCAPE && !library.hasLibraryPopup()) {
            onClose();
            return true;
        }
        return panelVisible() && library.keyPressed(event);
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        return library.keyReleased(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        return panelVisible() && library.charTyped(event);
    }

    private double x(double x) { return (x - panel.x()) / scale; }
    private double y(double y) { return (y - panel.y()) / scale; }

    @Override
    public void onClose() {
        minecraft.setScreen(handheld && !phone.handheld() ? null : phone.home());
    }
}
