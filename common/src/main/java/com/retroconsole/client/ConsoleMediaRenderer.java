
package com.retroconsole.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.retroconsole.block.ConsoleState;
import com.retroconsole.block.ConsoleStyle;
import com.retroconsole.block.RetroConsoleBlock;
import com.retroconsole.block.RetroConsoleBlockEntity;
import com.retroconsole.style.RetroTone;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Draws the moving pieces over the baked chassis while a disc or cartridge loads. */
public final class ConsoleMediaRenderer implements BlockEntityRenderer<RetroConsoleBlockEntity> {
    private static final float UNIT = 1 / 16.0f;

    private record Motion(float hingeY, float hingeZ, float openingAngle, float trayTravel,
                          float mediaLift, float mediaTravel, boolean cartridge) {
        boolean hasHinge() {
            return openingAngle > 0;
        }

        boolean hasMechanism() {
            return hasHinge() || trayTravel != 0;
        }
    }

    private record Parts(ResourceLocation mechanism, ResourceLocation media) {}
    private record Chassis(Motion motion, Map<RetroTone, Parts> parts) {}

    private static final Map<ConsoleStyle, Chassis> CHASSIS = Map.of(
            ConsoleStyle.DISC_TOP, chassis(ConsoleStyle.DISC_TOP, new Motion(4.75f, 13.65f, 45, 0, 3.2f, -2f, false)),
            ConsoleStyle.DISC_WINDOW, chassis(ConsoleStyle.DISC_WINDOW, new Motion(5.1f, 13.2f, 45, 0, 3.2f, -2f, false)),
            ConsoleStyle.DISC_DRAWER, chassis(ConsoleStyle.DISC_DRAWER, new Motion(0, 0, 0, -8.5f, 3.25f, 0, false)),
            ConsoleStyle.CART_RECESS, chassis(ConsoleStyle.CART_RECESS, new Motion(0, 0, 0, 0, 3.25f, 0, true)),
            ConsoleStyle.CART_FRONT, chassis(ConsoleStyle.CART_FRONT, new Motion(6.92f, 1.36f, 82, 0, 0, -6f, true)),
            ConsoleStyle.CART_RAILS, chassis(ConsoleStyle.CART_RAILS, new Motion(0, 0, 0, 0, 0, -5f, true))
    );

    private static Chassis chassis(ConsoleStyle style, Motion motion) {
        Map<RetroTone, Parts> partsByTone = new EnumMap<>(RetroTone.class);
        String path = "block/console/" + style.getSerializedName() + "/motion/";
        for (RetroTone tone : RetroTone.values()) {
            String suffix = "_" + tone.getSerializedName();
            var mechanism = motion.hasMechanism()
                    ? ResourceLocation.fromNamespaceAndPath("retroconsole", path + "mechanism" + suffix)
                    : null;
            var media = ResourceLocation.fromNamespaceAndPath("retroconsole", path + "media" + suffix);
            partsByTone.put(tone, new Parts(mechanism, media));
        }
        return new Chassis(motion, Map.copyOf(partsByTone));
    }

    public static List<ResourceLocation> modelLocations() {
        var ids = new ArrayList<ResourceLocation>();
        for (Chassis chassis : CHASSIS.values()) {
            for (Parts parts : chassis.parts().values()) {
                if (parts.mechanism() != null) ids.add(parts.mechanism());
                ids.add(parts.media());
            }
        }
        return List.copyOf(ids);
    }

    private final ModelBlockRenderer modelRenderer;
    private final Function<ResourceLocation, BakedModel> lookup;

    public ConsoleMediaRenderer(BlockEntityRendererProvider.Context context,
                                Function<ResourceLocation, BakedModel> lookup) {
        modelRenderer = context.getBlockRenderDispatcher().getModelRenderer();
        this.lookup = lookup;
    }

    @Override
    public void render(RetroConsoleBlockEntity console, float partialTick, PoseStack poses,
                       MultiBufferSource buffers, int light, int overlay) {
        BlockState state = console.getBlockState();
        if (state.getValue(RetroConsoleBlock.CONSOLE_STATE) != ConsoleState.LOADING) return;

        Chassis chassis = CHASSIS.get(state.getValue(RetroConsoleBlock.STYLE));
        if (chassis == null) return;

        Parts parts = chassis.parts().get(state.getValue(RetroConsoleBlock.TONE));
        Motion motion = chassis.motion();
        float progress = console.loadingProgress(partialTick);
        boolean emptyPreview = motion.cartridge() && console.getRomId().isEmpty();
        float open = ease(progress, 0, 0.23f)
                * (1 - ease(progress, emptyPreview ? 0.87f : 0.72f, 1));
        var vertices = buffers.getBuffer(RenderType.entityCutout(TextureAtlas.LOCATION_BLOCKS));

        poses.pushPose();
        poses.translate(0.5f, 0, 0.5f);
        poses.mulPose(Axis.YP.rotationDegrees(180 - state.getValue(RetroConsoleBlock.FACING).toYRot()));
        poses.translate(-0.5f, 0, -0.5f);

        float trayOffset = motion.trayTravel() * open * UNIT;
        if (parts.mechanism() != null) {
            poses.pushPose();
            if (motion.hasHinge()) {
                float y = motion.hingeY() * UNIT;
                float z = motion.hingeZ() * UNIT;
                poses.translate(0, y, z);
                poses.mulPose(Axis.XP.rotationDegrees(motion.openingAngle() * open));
                poses.translate(0, -y, -z);
            } else {
                poses.translate(0, 0, trayOffset);
            }
            draw(poses, vertices, state, parts.mechanism(), light, overlay);
            poses.popPose();
        }

        float entry = 1 - ease(progress, 0.28f, 0.66f);
        float visibility = ease(progress, 0.17f, 0.30f);
        if (emptyPreview) {
            entry = Math.max(entry, ease(progress, 0.67f, 0.91f));
            visibility *= 1 - ease(progress, 0.82f, 0.96f);
        }
        if (visibility > 0) {
            poses.translate(0, motion.mediaLift() * entry * UNIT,
                    trayOffset + motion.mediaTravel() * entry * UNIT);
            if (visibility < 1) {
                poses.translate(0.5f, 0.28f, 0.5f);
                poses.scale(visibility, visibility, visibility);
                poses.translate(-0.5f, -0.28f, -0.5f);
            }
            draw(poses, vertices, state, parts.media(), light, overlay);
        }
        poses.popPose();
    }

    private void draw(PoseStack poses, VertexConsumer vertices, BlockState state,
                      ResourceLocation id, int light, int overlay) {
        BakedModel model = lookup.apply(id);
        modelRenderer.renderModel(poses.last(), vertices, state, model, 1, 1, 1, light, overlay);
    }

    private static float ease(float time, float start, float end) {
        float t = Mth.clamp((time - start) / (end - start), 0, 1);
        return t * t * (3 - 2 * t);
    }
}
