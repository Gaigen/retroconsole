package com.retroconsole.phonegames;

import com.retroconsolemedia.api.client.PhoneAppWindow.Bounds;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** Applies the phone clip and the offset of the embedded RetroConsole controls. */
final class PhoneViewport implements AutoCloseable {
    private final GuiGraphicsExtractor graphics;

    PhoneViewport(GuiGraphicsExtractor graphics, Bounds bounds, float scale) {
        this.graphics = graphics;
        graphics.enableScissor(bounds.x(), bounds.y(), bounds.right(), bounds.bottom());
        graphics.pose().pushMatrix().translate(bounds.x(), bounds.y()).scale(scale);
    }

    @Override
    public void close() {
        graphics.pose().popMatrix();
        graphics.disableScissor();
    }
}
