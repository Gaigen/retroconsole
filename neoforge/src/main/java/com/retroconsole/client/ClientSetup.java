package com.retroconsole.client;

import com.retroconsole.RetroConsole;
import com.retroconsole.reg.ModBlockEntities;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.model.standalone.SimpleUnbakedStandaloneModel;
import net.neoforged.neoforge.client.model.standalone.StandaloneModelKey;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * Client-side setup: registers block entity renderers.
 * Key mappings are registered by ModKeys via its own @SubscribeEvent.
 */
@EventBusSubscriber(modid = RetroConsole.MOD_ID, value = Dist.CLIENT)
public class ClientSetup {
    private static final Map<Identifier, StandaloneModelKey<BlockStateModel>> MEDIA_MODELS =
            ConsoleMediaRenderer.modelLocations().stream().collect(Collectors.toUnmodifiableMap(
                    Function.identity(), id -> new StandaloneModelKey<>(id::toString)));

    @SubscribeEvent
    public static void registerModels(ModelEvent.RegisterStandalone event) {
        MEDIA_MODELS.forEach((id, key) -> event.register(key, SimpleUnbakedStandaloneModel.blockStateModel(id)));
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlockEntities.RETRO_CONSOLE_BE, context ->
                new ConsoleMediaRenderer(id -> Minecraft.getInstance().getModelManager()
                        .getStandaloneModel(MEDIA_MODELS.get(id))));
        event.registerBlockEntityRenderer(
                ModBlockEntities.SCREEN_BE,
                ScreenBlockEntityRenderer::new
        );
    }
}
