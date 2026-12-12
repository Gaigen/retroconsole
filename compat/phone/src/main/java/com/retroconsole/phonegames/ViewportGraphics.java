package com.retroconsole.phonegames;

import com.mojang.blaze3d.systems.RenderSystem;
import com.retroconsolemedia.api.client.PhoneAppWindow;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayDeque;
import java.util.Deque;

/** Gives the embedded RetroConsole controls a viewport in either render target. */
final class ViewportGraphics extends GuiGraphics {
    private final PhoneAppWindow.Bounds bounds;
    private final float scale;
    private final double pixels;
    private final int framebufferHeight;
    private final Deque<PhoneAppWindow.Bounds> clips = new ArrayDeque<>();

    ViewportGraphics(Minecraft game, GuiGraphics parent, PhoneAppWindow.Bounds bounds, float scale) {
        super(game, parent.bufferSource());
        this.bounds = bounds;
        this.scale = scale;
        if (parent instanceof PhoneCanvas.CanvasGraphics canvas) {
            framebufferHeight = canvas.framebufferHeight;
            pixels = canvas.pixelScale;
        } else {
            framebufferHeight = game.getWindow().getHeight();
            pixels = game.getWindow().getGuiScale();
        }
        parent.flush();
        clips.push(bounds);
        applyClip(bounds);
        pose().translate(bounds.x(), bounds.y(), 0);
        pose().scale(scale, scale, 1);
    }

    @Override public int guiWidth() { return (int) Math.floor(bounds.width() / scale); }
    @Override public int guiHeight() { return (int) Math.floor(bounds.height() / scale); }

    @Override
    public void enableScissor(int left, int top, int right, int bottom) {
        var outer = clips.peek();
        int x0 = Math.max(outer.x(), bounds.x() + (int) Math.floor(left * scale));
        int y0 = Math.max(outer.y(), bounds.y() + (int) Math.floor(top * scale));
        int x1 = Math.min(outer.right(), bounds.x() + (int) Math.ceil(right * scale));
        int y1 = Math.min(outer.bottom(), bounds.y() + (int) Math.ceil(bottom * scale));
        var inside = new PhoneAppWindow.Bounds(x0, y0, Math.max(0, x1 - x0), Math.max(0, y1 - y0));
        clips.push(inside);
        applyClip(inside);
    }

    @Override
    public void disableScissor() {
        if (clips.size() > 1) clips.pop();
        applyClip(clips.peek());
    }

    @Override
    public boolean containsPointInScissor(int x, int y) {
        return clips.peek().contains(bounds.x() + x * scale, bounds.y() + y * scale);
    }

    void finish() {
        flush();
        RenderSystem.disableScissor();
    }

    private void applyClip(PhoneAppWindow.Bounds clip) {
        flush();
        int left = (int) Math.floor(clip.x() * pixels);
        int right = (int) Math.ceil(clip.right() * pixels);
        int top = (int) Math.floor(clip.y() * pixels);
        int bottom = (int) Math.ceil(clip.bottom() * pixels);
        RenderSystem.enableScissor(left, framebufferHeight - bottom, right - left, bottom - top);
    }
}