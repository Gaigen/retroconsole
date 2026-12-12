package com.retroconsole.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/** A TV menu destination with a secondary value or description. */
final class TvMenuRow extends Button {
    private final String detail;
    private boolean selected;

    TvMenuRow(int x, int y, int width, int height, String title, String detail, Runnable action) {
        super(x, y, width, height, Component.literal(title), ignored -> action.run(), DEFAULT_NARRATION);
        this.detail = detail;
    }

    TvMenuRow selected(boolean selected) {
        this.selected = selected;
        return this;
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        boolean focus = active && isHoveredOrFocused();
        int border = focus ? 0xFFA8BBF3 : selected ? 0xFF809FDF : 0xFF3B465A;
        int fill = focus ? 0xFF293750 : selected ? 0xFF26334B : 0xFF202835;
        graphics.fill(x, y, x + w, y + h, border);
        graphics.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        if (selected) graphics.fill(x + 1, y + 1, x + 3, y + h - 1, 0xFF9BB7FF);

        Font font = Minecraft.getInstance().font;
        int textWidth = w - (active ? 25 : 16);
        String title = fit(font, getMessage().getString(), textWidth);
        float titleY = UiTypography.textY(y, h) - (detail.isEmpty() ? 0 : 6);
        UiTypography.drawAtY(graphics, font, UiTypography.text(title), x + 8, titleY,
                active || selected ? 0xFFF0F3FA : 0xFFB4BECD);
        if (!detail.isEmpty()) {
            String subtitle = UiTypography.fitBinding(font, detail, w - 16);
            UiTypography.drawAtY(graphics, font, UiTypography.bindingText(subtitle), x + 8,
                    UiTypography.bindingY(y, h) + 6, 0xFFBAC6DA);
        }
        if (active) {
            int arrowX = x + w - 12;
            int arrowY = y + h / 2 - (detail.isEmpty() ? 0 : 6);
            graphics.fill(arrowX, arrowY - 2, arrowX + 2, arrowY - 1, 0xFFB3C5F8);
            graphics.fill(arrowX + 2, arrowY - 1, arrowX + 4, arrowY + 1, 0xFFB3C5F8);
            graphics.fill(arrowX, arrowY + 1, arrowX + 2, arrowY + 2, 0xFFB3C5F8);
        }
    }

    static String fit(Font font, String text, int width) {
        if (UiTypography.width(font, text) <= width) return text;
        return UiTypography.trim(font, text, width - UiTypography.width(font, "…")) + "…";
    }
}
