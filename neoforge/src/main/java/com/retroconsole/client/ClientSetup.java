package com.retroconsole.client;

import com.retroconsole.RetroConsole;
import com.retroconsole.reg.ModBlockEntities;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;

/**
 * Client-side setup: registers block entity renderers.
 * Key mappings are registered by ModKeys via its own @SubscribeEvent.
 */
@EventBusSubscriber(modid = RetroConsole.MOD_ID, value = Dist.CLIENT)
public class ClientSetup {

    private static ModelResourceLocation standalone(ResourceLocation id) {
        return new ModelResourceLocation(id, ModelResourceLocation.STANDALONE_VARIANT);
    }

    @SubscribeEvent
    public static void registerModels(ModelEvent.RegisterAdditional event) {
        ConsoleMediaRenderer.modelLocations().forEach(id -> event.register(standalone(id)));
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlockEntities.RETRO_CONSOLE_BE, context ->
                new ConsoleMediaRenderer(context, id -> Minecraft.getInstance().getModelManager().getModel(standalone(id))));
        event.registerBlockEntityRenderer(
                ModBlockEntities.SCREEN_BE,
                ScreenBlockEntityRenderer::new
        );
    }
}
