package com.retroconsole.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.retroconsole.client.ConsoleMediaRenderer;
import net.minecraft.client.resources.model.ModelDiscovery;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Map;

@Mixin(ModelManager.class)
abstract class ConsoleMediaModelsMixin {
    @WrapOperation(method = "discoverModelDependencies", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/resources/model/ModelDiscovery;resolve()Ljava/util/Map;"))
    private static Map<Identifier, ResolvedModel> retroconsole$discoverConsoleMedia(
            ModelDiscovery discovery, Operation<Map<Identifier, ResolvedModel>> original) {
        discovery.addRoot(resolver -> ConsoleMediaRenderer.modelLocations().forEach(resolver::markDependency));
        return original.call(discovery);
    }
}
