package com.civitas.client;

import com.civitas.entity.SiteFenceEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;

/** Draws the same yellow-black hoarding model, without a solid block in the world. */
public final class SiteFenceEntityRenderer extends EntityRenderer<SiteFenceEntity> {
    private final BlockRenderDispatcher blocks;

    public SiteFenceEntityRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.blocks = context.getBlockRenderDispatcher();
    }

    @Override
    public void render(SiteFenceEntity entity, float yaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffer, int packedLight) {
        poseStack.pushPose();
        poseStack.translate(-0.5D, 0.0D, -0.5D);
        blocks.renderSingleBlock(entity.fenceState(), poseStack, buffer, packedLight, OverlayTexture.NO_OVERLAY);
        poseStack.popPose();
        super.render(entity, yaw, partialTick, poseStack, buffer, packedLight);
    }

    @Override
    public ResourceLocation getTextureLocation(SiteFenceEntity entity) {
        return ResourceLocation.fromNamespaceAndPath("civitas", "textures/block/site_fence.png");
    }
}
