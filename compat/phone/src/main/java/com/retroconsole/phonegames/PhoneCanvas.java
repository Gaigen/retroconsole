package com.retroconsole.phonegames;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11C;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Renders the active screen into the glass, with GUI coordinates independent of window scale. */
final class PhoneCanvas {
    private static final int SCALE = 2;
    private static final AtomicInteger NEXT_TEXTURE = new AtomicInteger();

    private final ResourceLocation texture = PhoneGamesModule.id("panel/" + NEXT_TEXTURE.incrementAndGet());
    private TextureTarget target;

    ResourceLocation texture() {
        return target == null ? null : texture;
    }

    void render(Minecraft game, GuiGraphics outer, int width, int height, Consumer<GuiGraphics> draw) {
        outer.flush();
        var projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        var sorting = RenderSystem.getVertexSorting();
        var modelView = RenderSystem.getModelViewStack();
        try {
            resize(game, width * SCALE, height * SCALE);
            target.clear(Minecraft.ON_OSX);
            target.bindWrite(true);
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, width, height, 0, 1000, 21000),
                    VertexSorting.ORTHOGRAPHIC_Z);
            modelView.pushPose();
            modelView.setIdentity();
            modelView.translate(0, 0, -11000);
            RenderSystem.applyModelViewMatrix();
            try {
                var graphics = new CanvasGraphics(game, outer, width, height);
                draw.accept(graphics);
                graphics.flush();
            } finally {
                modelView.popPose();
                RenderSystem.applyModelViewMatrix();
            }
        } finally {
            RenderSystem.disableScissor();
            RenderSystem.setProjectionMatrix(projection, sorting);
            game.getMainRenderTarget().bindWrite(true);
        }
    }

    private void resize(Minecraft game, int width, int height) {
        if (target == null) {
            target = new TextureTarget(width, height, true, Minecraft.ON_OSX);
            target.setClearColor(0, 0, 0, 1);
            game.getTextureManager().register(texture, new AbstractTexture() {
                @Override public int getId() { return target.getColorTextureId(); }
                @Override public void releaseId() {}
                @Override public void load(ResourceManager resources) {}
            });
        } else if (target.width != width || target.height != height) {
            target.resize(width, height, Minecraft.ON_OSX);
        } else {
            return;
        }
        target.setFilterMode(GL11C.GL_LINEAR);
    }

    void close(Minecraft game) {
        if (target == null) return;
        game.getTextureManager().release(texture);
        target.destroyBuffers();
        target = null;
    }

    static final class CanvasGraphics extends GuiGraphics {
        final int framebufferHeight;
        final double pixelScale = SCALE;
        private final int width;
        private final int height;

        CanvasGraphics(Minecraft game, GuiGraphics outer, int width, int height) {
            super(game, outer.bufferSource());
            this.width = width;
            this.height = height;
            this.framebufferHeight = height * SCALE;
        }

        @Override public int guiWidth() { return width; }
        @Override public int guiHeight() { return height; }
    }
}