package com.retroconsole.phonegames;

import com.retroconsolemedia.api.client.PhoneAppContext;
import com.retroconsolemedia.api.client.PhoneAppCanvas;
import com.retroconsolemedia.api.client.PhoneAppWindow;
import com.retroconsolemedia.api.client.PhoneTheme;
import com.retroconsolemedia.api.client.PhoneOrientation;
import com.retroconsolemedia.api.client.PhoneAppView;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionHand;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

abstract class PhoneScreen extends Screen implements PhoneAppView, PhoneAppView.Glass {
    private static final long LAUNCHER_TIMEOUT_MS = 1_500;
    protected final PhoneAppContext phone;
    protected final PhonePad pad = new PhonePad();
    protected PhoneAppWindow.Bounds panel;
    protected boolean handheld;
    protected final PhoneAppView.Pointer pointer;
    private final PhoneAppCanvas canvas = new PhoneAppCanvas();
    private int surfaceWidth;
    private int surfaceHeight;
    private long waitingForLauncherSince = -1;
    private boolean expandedPanelVisible;

    PhoneScreen(Component title, PhoneAppContext phone, boolean handheld, PhoneAppView.Pointer pointer) {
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
    public PhoneAppView.Pointer heldPointer() { return handheld ? pointer : null; }

    @Override
    public boolean drawsHeldPanel() { return handheld; }

    @Override public InteractionHand sharedHand() { return phone.hand(); }

    @Override public PhoneAppWindow.Bounds sharedGlass() {
        return handheld ? null : phone.window().glass(width, height);
    }

    @Override
    public Identifier heldPanelTexture() { return canvas.texture(); }

    @Override
    public final void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (!handheld) {
            expandedPanelVisible = drawExpandedFrame(graphics, mouseX, mouseY, delta);
            if (expandedPanelVisible) extractPanel(graphics, mouseX, mouseY, delta);
        } else if (drawsHeldPanel()) {
            var mouse = screenPoint(mouseX, mouseY);
            canvas.render(minecraft, graphics, surfaceWidth, surfaceHeight,
                    target -> extractPanel(target, (int) mouse.x(), (int) mouse.y(), delta));
        }
    }

    private boolean drawExpandedFrame(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        var home = phone.home();
        long now = Util.getMillis();
        if (!(home instanceof PhoneAppView)
                || waitingForLauncherSince >= 0 && now - waitingForLauncherSince >= LAUNCHER_TIMEOUT_MS) {
            phone.window().draw(graphics, width, height);
            return true;
        }

        if (phone.window().drawAppLayout(graphics, width, height)) {
            waitingForLauncherSince = -1;
            return true;
        }

        if (waitingForLauncherSince < 0) waitingForLauncherSince = now;
        // Keep the previous launcher visible while the app frame is prepared.
        home.extractRenderState(graphics, mouseX, mouseY, delta);
        return false;
    }

    protected final boolean panelVisible() {
        return handheld || expandedPanelVisible;
    }

    protected void extractPanel(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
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
    public final void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        // The panel draws its background on the glass during extraction.
    }

    protected void drawPanelBackground(GuiGraphicsExtractor graphics) {
        if (handheld) {
            var theme = phone.theme().content();
            graphics.fill(0, panel.bottom(), surfaceWidth, surfaceHeight, theme.background());
            graphics.fill(surfaceWidth / 2 - 19, surfaceHeight - 7,
                    surfaceWidth / 2 + 19, surfaceHeight - 5, theme.mutedText());
        }
        graphics.fill(panel.x(), panel.y(), panel.right(), panel.bottom(), phone.theme().content().background());
    }

    protected final boolean homeGesture(double x, double y) {
        if (handheld) return y >= panel.bottom() && y < surfaceHeight && Math.abs(x - surfaceWidth / 2.0) < 38;
        return phone.window().homeGesture(width, height, x, y);
    }

    protected final Button button(Component text, int x, int y, int w, int h, boolean primary, Button.OnPress action) {
        return addRenderableWidget(new Button(x, y, w, h, text, action, narration -> narration.get()) {
            @Override
            protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                PhoneTheme theme = phone.theme();
                int fill = !active ? theme.content().subdued() :
                        primary ? (isHovered ? theme.primary().hover() : theme.primary().fill()) :
                                (isHovered ? theme.content().subdued() : theme.content().card());
                int ink = !active ? theme.content().mutedText() :
                        primary ? theme.primary().text() : theme.content().text();
                graphics.fill(getX(), getY(), getRight(), getBottom(), fill);
                if (isFocused()) {
                    graphics.outline(getX(), getY(), getWidth(), getHeight(), theme.primary().focus());
                }
                String label = font.plainSubstrByWidth(getMessage().getString(), getWidth() - 6);
                graphics.text(font, label, getX() + (getWidth() - font.width(label)) / 2,
                        getY() + (getHeight() - 8) / 2, ink, false);
            }
        });
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
