package com.retroconsole.phonegames;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

final class GameTexture {
    private DynamicTexture texture;
    private ResourceLocation id;
    private int width, height;
    private long sequence;

    void update(Minecraft minecraft, LocalGameSession.Frame frame) {
        frame.read((pixels, w, h, sequence) -> {
            if (texture == null || w != width || h != height) {
                close(minecraft);
                texture = new DynamicTexture(w, h, false);
                id = minecraft.getTextureManager().register("phone_games_frame", texture);
                width = w;
                height = h;
            }
            var image = texture.getPixels();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int argb = pixels[y * w + x];
                    int abgr = 0xFF000000 | ((argb & 0xFF) << 16) | (argb & 0xFF00) | ((argb >>> 16) & 0xFF);
                    image.setPixelRGBA(x, y, abgr);
                }
            }
            texture.upload();
            this.sequence = sequence;
        }, sequence);
    }

    void close(Minecraft minecraft) {
        if (id != null) minecraft.getTextureManager().release(id);
        id = null;
        texture = null;
        sequence = 0;
    }

    ResourceLocation id() { return id; }
    float aspect() { return (float) width / height; }
    int width() { return width; }
    int height() { return height; }
}
