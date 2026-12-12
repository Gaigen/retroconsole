package com.retroconsole.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.client.input.MouseButtonEvent;

/** Keeps the native editor, its caret and its selection in the same centered line. */
final class TvSearchBox extends EditBox {
    private static final int TEXT_INSET = 4;

    TvSearchBox(Font font, int x, int y, int width, int height, Component label) {
        super(UiTypography.editingFont(font), x, y, width, height, label);
        setBordered(false);
    }

    @Override
    public int getInnerWidth() {
        return Math.max(0, super.getInnerWidth() - 2 * TEXT_INSET);
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        super.onClick(new MouseButtonEvent(event.x() - TEXT_INSET, event.y(), event.buttonInfo()), doubleClick);
    }

    @Override
    public void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        int x = getX();
        int y = getY();
        int right = x + getWidth();
        int bottom = y + getHeight();
        graphics.fill(x - 1, y - 1, right + 1, bottom + 1, isFocused() ? 0xFFFFFFFF : 0xFFA0A0A0);
        graphics.fill(x, y, right, bottom, 0xFF000000);

        graphics.pose().pushMatrix();
        try {
            graphics.pose().translate(TEXT_INSET, UiTypography.textY(y, getHeight()) - y);
            super.extractWidgetRenderState(graphics, mouseX - TEXT_INSET, mouseY, delta);
        } finally {
            graphics.pose().popMatrix();
        }
    }
}
