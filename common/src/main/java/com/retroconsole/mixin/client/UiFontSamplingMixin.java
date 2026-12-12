package com.retroconsole.mixin.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GlyphRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GlyphRenderState.class)
abstract class UiFontSamplingMixin {
    @Inject(method = "textureSetup", at = @At("HEAD"), cancellable = true)
    private void retroconsole$filterUiFont(CallbackInfoReturnable<TextureSetup> result) {
        var glyph = (GlyphRenderState) (Object) this;
        var texture = glyph.renderable().textureView();
        if (texture == null) return;
        String label = texture.texture().getLabel();
        // These TTF atlases are rescaled when RetroConsole is embedded in the phone.
        if (label.startsWith("retroconsole:ui_") || label.startsWith("retroconsole:bindings_")) {
            result.setReturnValue(TextureSetup.singleTextureWithLightmap(
                    texture, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)));
        }
    }
}
