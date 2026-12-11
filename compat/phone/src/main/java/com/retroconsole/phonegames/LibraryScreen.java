package com.retroconsole.phonegames;

import com.retroconsole.client.ModernCoreSelectScreen;
import com.retroconsole.config.RetroSettings;
import com.retroconsole.platform.OsUtil;
import com.retroconsolemedia.PhoneItem;
import com.retroconsolemedia.client.PhoneHeldPointer;
import com.retroconsolemedia.client.PhoneOverlayScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import com.retroconsole.library.RomLibrary;
import com.retroconsolemedia.api.client.PhoneAppContext;
import com.retroconsolemedia.api.client.PhoneOrientation;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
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

    private static PhoneHeldPointer pointer(PhoneAppContext phone) {
        var player = Minecraft.getInstance().player;
        var handset = player == null ? ItemStack.EMPTY : player.getItemInHand(phone.hand());
        var id = PhoneItem.handsetId(handset);
        return new PhoneHeldPointer(stack -> stack == handset || id != null && id.equals(PhoneItem.handsetId(stack)), false);
    }

    @Override
    protected void init() {
        layout();
        scale = responsiveScale(phone.orientation() == PhoneOrientation.LANDSCAPE ? 630 : 310, 184);
        library.init(minecraft, (int) Math.floor(panel.width() / scale), (int) Math.floor(panel.height() / scale));
        library.hideDesktopControls();
    }

    @Override
    protected void renderPanel(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        renderBackground(graphics, mouseX, mouseY, delta);
        var content = new ViewportGraphics(minecraft, graphics, panel, scale);
        try {
            library.render(content, (int) Math.floor(x(mouseX)), (int) Math.floor(y(mouseY)), delta);
        } finally {
            content.finish();
        }
        if (status != null) {
            var theme = phone.theme().content();
            var lines = font.split(status, panel.width() - 12);
            int top = panel.bottom() - 7 - lines.size() * 10;
            graphics.fill(panel.x() + 2, top - 4, panel.right() - 2, panel.bottom() - 2, theme.card());
            for (var line : lines) {
                graphics.drawString(font, line, panel.x() + 6, top, theme.text(), false);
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
        if (handheld && (!PhoneOverlayScreen.canInteractWithHeldPhone(minecraft)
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
        if (pad.pressed(button) && minecraft.screen == this) keyPressed(key, 0, 0);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        var point = screenPoint(mouseX, mouseY);
        if (button == 0 && homeGesture(point.x(), point.y())) {
            onClose();
            return true;
        }
        if (!panelVisible() || !panel.contains(point.x(), point.y())) return false;
        status = null;
        dragging = library.mouseClicked(x(point.x()), y(point.y()), button);
        return dragging;
    }

    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        var point = screenPoint(mouseX, mouseY);
        library.mouseMoved(x(point.x()), y(point.y()));
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        var point = screenPoint(mouseX, mouseY);
        dragging = false;
        return library.mouseReleased(x(point.x()), y(point.y()), button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (!dragging) return false;
        var point = screenPoint(mouseX, mouseY);
        var previous = screenPoint(mouseX - dx, mouseY - dy);
        return library.mouseDragged(x(point.x()), y(point.y()), button,
                x(point.x()) - x(previous.x()), y(point.y()) - y(previous.y()));
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        var point = screenPoint(mouseX, mouseY);
        return panelVisible() && panel.contains(point.x(), point.y()) && library.mouseScrolled(x(point.x()), y(point.y()), horizontal, vertical);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        status = null;
        if (key == GLFW.GLFW_KEY_ESCAPE && !library.hasLibraryPopup()) {
            onClose();
            return true;
        }
        return panelVisible() && library.keyPressed(key, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int key, int scanCode, int modifiers) {
        return library.keyReleased(key, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return panelVisible() && library.charTyped(character, modifiers);
    }

    private double x(double x) { return (x - panel.x()) / scale; }
    private double y(double y) { return (y - panel.y()) / scale; }

    @Override
    public void onClose() {
        minecraft.setScreen(handheld && !phone.handheld() ? null : phone.home());
    }
}
