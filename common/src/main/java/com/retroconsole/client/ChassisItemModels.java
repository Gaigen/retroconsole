package com.retroconsole.client;

import com.retroconsole.block.ConsoleStyle;
import com.retroconsole.reg.ModBlocks;
import com.retroconsole.style.RetroTone;
import com.retroconsole.style.ScreenDesign;
import net.minecraft.client.renderer.item.ItemProperties;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.item.ItemStack;

/** Uses the appearance stored on a picked-up block to select its item model. */
public final class ChassisItemModels {
    private ChassisItemModels() {}

    public static void register() {
        var tones = RetroTone.values();
        var styles = ConsoleStyle.values();
        var designs = ScreenDesign.values();
        ItemProperties.register(ModBlocks.RETRO_CONSOLE_ITEM, ResourceLocation.fromNamespaceAndPath("retroconsole", "tone"),
                (stack, level, entity, seed) -> value(stack, "tone", tones));
        ItemProperties.register(ModBlocks.RETRO_CONSOLE_ITEM, ResourceLocation.fromNamespaceAndPath("retroconsole", "style"),
                (stack, level, entity, seed) -> value(stack, "style", styles));
        ItemProperties.register(ModBlocks.SCREEN_ITEM, ResourceLocation.fromNamespaceAndPath("retroconsole", "design"),
                (stack, level, entity, seed) -> value(stack, "design", designs));
    }

    private static float value(ItemStack stack, String key, StringRepresentable[] values) {
        var state = stack.get(DataComponents.BLOCK_STATE);
        if (state == null) return 0;
        String actual = state.properties().get(key);
        for (int i = 1; i < values.length; i++) {
            if (values[i].getSerializedName().equals(actual)) {
                return (float) i / (values.length - 1);
            }
        }
        return 0;
    }
}
