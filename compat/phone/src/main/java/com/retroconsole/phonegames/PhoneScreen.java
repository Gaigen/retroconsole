package com.retroconsole.phonegames;

import com.mojang.blaze3d.systems.RenderSystem;
import com.retroconsolemedia.api.client.PhoneAppContext;
import com.retroconsolemedia.api.client.PhoneAppWindow;
import com.retroconsolemedia.api.client.PhoneTheme;
import com.retroconsolemedia.api.client.PhoneOrientation;
import com.retroconsolemedia.client.PhoneHeldPointer;
import com.retroconsolemedia.client.PhoneOverlayScreen;
import com.retroconsolemedia.client.PhoneSharedScreen;
import net.minecraft.Util;
import net.minecraft.world.InteractionHand;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

abstract class PhoneScreen extends Screen implements PhoneOverlayScreen, PhoneSharedScreen {
    private static final ResourceLocation HOME_INDICATOR = PhoneGamesModule.id("textures/gui/home_indicator.png");
    private static final long LAUNCHER_TIMEOUT_MS = 1_500;
    protected final PhoneAppContext phone;
    protected final PhonePad pad = new PhonePad();
    protected PhoneAppWindow.Bounds panel;
    protected boolean handheld;
    protected final PhoneHeldPointer pointer;
    private final PhoneCanvas canvas = new PhoneCanvas();
    private int surfaceWidth;
    private int surfaceHeight;
    private long waitingForLauncherSince = -1;
    private boolean expandedPanelVisible;

    PhoneScreen(Component title, PhoneAppContext phone, boolean handheld, PhoneHeldPointer pointer) {
        super(title);
        this.phone = phone;
        this.handheld = handheld;
        this.pointer = pointer;
    }

    protected final void layout() {
        if (handheld) {
            boolean wide = phone.orientation() == PhoneOrientation.LANDSCAPE;
            surfaceWidth = wide ? 360 : 256;
            surfaceHeight = wide ? 200 : 460;
            panel = new PhoneAppWindow.Bounds(0, 0, surfaceWidth, surfaceHeight - 12);
        } else {
            panel = phone.window().viewport(width, height);
        }
    }

    protected final float responsiveScale(int maxWidth, int minHeight) {
        if (handheld) return Math.min(1.13f, (float) panel.height() / minHeight);
        double pixels = panel.width() * minecraft.getWindow().getGuiScale();
        int logicalWidth = Math.clamp((int) Math.round(pixels / 1.65), 240, maxWidth);
        return Math.min((float) panel.width() / logicalWidth, (float) panel.height() / minHeight);
    }

    @Override
    public boolean hidesHandsAndHud() { return !handheld; }

    @Override
    public PhoneHeldPointer heldPointer() { return handheld ? pointer : null; }

    @Override
    public boolean drawsHeldPanel() { return handheld; }

    @Override public InteractionHand sharedHand() { return phone.hand(); }

    @Override public PhoneAppWindow.Bounds sharedGlass() {
        return handheld ? null : phone.window().glass(width, height);
    }

    @Override
    public ResourceLocation heldPanelTexture() { return canvas.texture(); }

    @Override
    public final void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        if (!handheld) {
            expandedPanelVisible = drawExpandedFrame(graphics, mouseX, mouseY, delta);
            if (expandedPanelVisible) renderPanel(graphics, mouseX, mouseY, delta);
        } else if (drawsHeldPanel()) {
            var mouse = screenPoint(mouseX, mouseY);
            canvas.render(minecraft, graphics, surfaceWidth, surfaceHeight,
                    target -> renderPanel(target, (int) mouse.x(), (int) mouse.y(), delta));
        }
    }

    private boolean drawExpandedFrame(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        var home = phone.home();
        long now = Util.getMillis();
        if (!(home instanceof PhoneOverlayScreen)
                || waitingForLauncherSince >= 0 && now - waitingForLauncherSince >= LAUNCHER_TIMEOUT_MS) {
            phone.window().draw(graphics, width, height);
            return true;
        }

        if (phone.window().drawLauncher(graphics, width, height)) {
            waitingForLauncherSince = -1;
            drawPhoneIndicators(graphics);
            return true;
        }

        if (waitingForLauncherSince < 0) waitingForLauncherSince = now;
        // Keep the previous launcher visible while Chromium prepares the app frame.
        // drawLauncher has already dimmed the world, so skip the launcher's duplicate backdrop.
        var previousFrame = new GuiGraphics(minecraft, graphics.bufferSource()) {
            @Override
            public void fill(int left, int top, int right, int bottom, int color) {
                if (left != 0 || top != 0 || right != width || bottom != height) {
                    super.fill(left, top, right, bottom, color);
                }
            }
        };
        home.render(previousFrame, mouseX, mouseY, delta);
        previousFrame.flush();
        return false;
    }

    protected final boolean panelVisible() {
        return handheld || expandedPanelVisible;
    }

    protected void renderPanel(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        super.render(graphics, mouseX, mouseY, delta);
    }

    protected final Point screenPoint(double x, double y) {
        if (!handheld) return new Point(x, y);
        var point = pointer.point(x, y, width, height);
        return point == null ? new Point(-10000, -10000) : new Point(point.x() * surfaceWidth, point.y() * surfaceHeight);
    }

    protected record Point(double x, double y) {}

    @Override
    public void removed() {
        canvas.close(minecraft);
        pointer.reset();
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        if (handheld) {
            var theme = phone.theme().content();
            graphics.fill(0, panel.bottom(), surfaceWidth, surfaceHeight, theme.background());
            graphics.fill(surfaceWidth / 2 - 19, surfaceHeight - 7,
                    surfaceWidth / 2 + 19, surfaceHeight - 5, theme.mutedText());
        }
        graphics.fill(panel.x(), panel.y(), panel.right(), panel.bottom(), phone.theme().content().background());
    }

    private void drawPhoneIndicators(GuiGraphics graphics) {
        var glass = phone.window().glass(width, height);

        // Pocket Slate's app frame hides its launcher children. Restore only the status row.
        graphics.enableScissor(glass.x(), glass.y(), glass.right(), panel.y());
        try {
            phone.window().draw(graphics, width, height);
        } finally {
            graphics.disableScissor();
        }

        // Match the launcher's 44 by 3 design-pixel pill within the home gesture area.
        float scale = Math.max(.25f, (panel.y() - glass.y()) / 25f);
        int pillWidth = Math.max(1, Math.round(44 * scale));
        int pillHeight = Math.max(1, Math.round(3 * scale));
        int pillX = glass.x() + (glass.width() - pillWidth) / 2;
        int pillY = panel.bottom() + Math.round(12 * scale) - (pillHeight + 1) / 2;
        int ink = phone.theme().content().text();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        graphics.setColor((ink >> 16 & 255) / 255f, (ink >> 8 & 255) / 255f, (ink & 255) / 255f, .75f);
        try {
            graphics.blit(HOME_INDICATOR, pillX, pillY, pillWidth, pillHeight, 0, 0, 88, 6, 88, 6);
        } finally {
            graphics.setColor(1f, 1f, 1f, 1f);
            RenderSystem.disableBlend();
        }
    }

    protected final boolean homeGesture(double x, double y) {
        if (handheld) return y >= panel.bottom() && y < surfaceHeight && Math.abs(x - surfaceWidth / 2.0) < 38;
        return phone.window().homeGesture(width, height, x, y);
    }

    protected final Button button(Component text, int x, int y, int w, int h, boolean primary, Button.OnPress action) {
        return addRenderableWidget(new Button(x, y, w, h, text, action, narration -> narration.get()) {
            @Override
            protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
                PhoneTheme theme = phone.theme();
                int fill = !active ? theme.content().subdued() :
                        primary ? (isHovered ? theme.primary().hover() : theme.primary().fill()) :
                                (isHovered ? theme.content().subdued() : theme.content().card());
                int ink = !active ? theme.content().mutedText() :
                        primary ? theme.primary().text() : theme.content().text();
                graphics.fill(getX(), getY(), getRight(), getBottom(), fill);
                if (isFocused()) {
                    graphics.renderOutline(getX(), getY(), getWidth(), getHeight(), theme.primary().focus());
                }
                String label = font.plainSubstrByWidth(getMessage().getString(), getWidth() - 6);
                graphics.drawString(font, label, getX() + (getWidth() - font.width(label)) / 2,
                        getY() + (getHeight() - 8) / 2, ink, false);
            }
        });
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
