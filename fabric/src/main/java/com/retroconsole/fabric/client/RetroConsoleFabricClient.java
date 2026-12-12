package com.retroconsole.fabric.client;

import com.retroconsole.client.ClientAccess;
import com.retroconsole.client.ConsoleMediaRenderer;
import com.retroconsole.client.ModKeys;
import com.retroconsole.client.ScreenBlockEntityRenderer;
import com.retroconsole.reg.ModBlockEntities;
import java.util.HashMap;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.model.loading.v1.ExtraModelKey;
import net.fabricmc.fabric.api.client.model.loading.v1.FabricModelManager;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.model.loading.v1.SimpleUnbakedExtraModel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.resources.Identifier;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;

/**
 * Fabric client entrypoint, the counterpart of the NeoForge
 * {@code ClientLifecycle} + {@code ClientSetup} + {@code NeoForgeKeys} trio.
 */
public final class RetroConsoleFabricClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        FabricClientPlatform.init();
        registerKeys();
        FabricClientNetwork.register();

        var mediaModels = new HashMap<Identifier, ExtraModelKey<BlockStateModel>>();
        for (Identifier id : ConsoleMediaRenderer.modelLocations()) {
            mediaModels.put(id, ExtraModelKey.create(id::toString));
        }
        ModelLoadingPlugin.register(context -> mediaModels.forEach((id, key) ->
                context.addModel(key, SimpleUnbakedExtraModel.blockStateModel(id))));
        BlockEntityRendererRegistry.register(ModBlockEntities.RETRO_CONSOLE_BE, context ->
                new ConsoleMediaRenderer(id -> ((FabricModelManager) Minecraft.getInstance().getModelManager())
                        .getModel(mediaModels.get(id))));
        BlockEntityRendererRegistry.register(ModBlockEntities.SCREEN_BE, ScreenBlockEntityRenderer::new);

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> ClientAccess.firePlayerJoin());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ClientAccess.firePlayerLeave());
        ClientTickEvents.END_CLIENT_TICK.register(client -> ClientAccess.fireClientTick());
    }

    private void registerKeys() {
        for (KeyMapping mapping : ModKeys.ALL) {
            KeyMappingHelper.registerKeyMapping(mapping);
        }
    }
}
