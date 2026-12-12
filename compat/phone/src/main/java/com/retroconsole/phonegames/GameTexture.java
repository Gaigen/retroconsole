package com.retroconsole.phonegames;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

final class GameTexture {
    private DynamicTexture texture;
    private Identifier id;
    private int width, height;
    private long sequence;

    void update(Minecraft minecraft, LocalGameSession.Frame frame) {
        frame.read((pixels, w, h, sequence) -> {
            if (texture == null || w != width || h != height) {
                close(minecraft);
                id = PhoneGamesModule.id("frame/" + java.util.UUID.randomUUID());
                texture = new DynamicTexture(id.toString(), w, h, false);
                minecraft.getTextureManager().register(id, texture);
                width = w;
                height = h;
            }
            var image = texture.getPixels();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    image.setPixel(x, y, pixels[y * w + x] | 0xFF000000);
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

    Identifier id() { return id; }
    float aspect() { return (float) width / height; }
    int width() { return width; }
    int height() { return height; }
}
