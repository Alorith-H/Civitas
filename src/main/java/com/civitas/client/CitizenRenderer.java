package com.civitas.client;

import com.civitas.entity.CitizenEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.resources.ResourceLocation;

/** Citizens use the exact vanilla player model, in wide (Steve) or slim (Alex) form. */
public final class CitizenRenderer extends LivingEntityRenderer<CitizenEntity, PlayerModel<CitizenEntity>> {
    private final PlayerModel<CitizenEntity> wide;
    private final PlayerModel<CitizenEntity> slim;

    public CitizenRenderer(EntityRendererProvider.Context context) {
        super(context, new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER), false), 0.5F);
        this.wide = this.model;
        this.slim = new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER_SLIM), true);
        addLayer(new ItemInHandLayer<>(this, context.getItemInHandRenderer()));
    }

    @Override
    public void render(CitizenEntity entity, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffer, int packedLight) {
        this.model = entity.isSlim() ? slim : wide;
        this.model.setAllVisible(true);
        this.model.rightArmPose = HumanoidModel.ArmPose.EMPTY;
        this.model.leftArmPose = HumanoidModel.ArmPose.EMPTY;
        ItemStack main = entity.getMainHandItem();
        ItemStack off = entity.getOffhandItem();
        boolean rightHanded = entity.getMainArm() == HumanoidArm.RIGHT;
        poseArm(rightHanded, main);
        poseArm(!rightHanded, off);
        super.render(entity, entityYaw, partialTick, poseStack, buffer, packedLight);
    }

    private void poseArm(boolean right, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        HumanoidModel.ArmPose pose = stack.getItem() instanceof BlockItem
                ? HumanoidModel.ArmPose.BLOCK : HumanoidModel.ArmPose.ITEM;
        if (right) {
            this.model.rightArmPose = pose;
        } else {
            this.model.leftArmPose = pose;
        }
    }

    @Override
    public ResourceLocation getTextureLocation(CitizenEntity entity) {
        return CitizenSkins.texture(entity);
    }
}
