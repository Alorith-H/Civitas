package com.civitas.entity;

import com.civitas.Civitas;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * The only way a citizen may break or place a block: within reach, with a clear
 * view, one block at a time. Site fences and other town markers are placed by
 * the town itself and do not come through here.
 */
public final class CitizenBlocks {
    public static final double REACH = 4.5D;

    private CitizenBlocks() {
    }

    public static boolean inReach(CitizenEntity citizen, BlockPos pos) {
        if (citizen == null || pos == null || !(citizen.level() instanceof ServerLevel level)) {
            return false;
        }
        Vec3 eye = citizen.getEyePosition();
        Vec3 center = Vec3.atCenterOf(pos);
        if (eye.distanceTo(center) > REACH) {
            return false;
        }
        BlockHitResult hit = level.clip(new ClipContext(eye, center, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, citizen));
        return hit.getType() == HitResult.Type.MISS || pos.equals(hit.getBlockPos());
    }

    public static void lookAt(CitizenEntity citizen, BlockPos pos) {
        Vec3 center = Vec3.atCenterOf(pos);
        citizen.getLookControl().setLookAt(center);
        double dx = center.x - citizen.getX();
        double dz = center.z - citizen.getZ();
        citizen.setYRot((float) (Math.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F);
        citizen.setYHeadRot(citizen.getYRot());
    }

    /** Vanilla-style break time. {@code -1} means the block cannot be broken. */
    public static int ticksToBreak(ServerLevel level, BlockPos pos, BlockState state, ItemStack tool) {
        float hardness = state.getDestroySpeed(level, pos);
        if (hardness < 0.0F) {
            return -1;
        }
        if (hardness == 0.0F) {
            return 1;
        }
        float speed = tool == null || tool.isEmpty() ? 1.0F : Math.max(1.0F, tool.getDestroySpeed(state));
        boolean harvest = tool != null && !tool.isEmpty() && tool.isCorrectToolForDrops(state);
        if (tool == null || tool.isEmpty()) {
            harvest = !state.requiresCorrectToolForDrops();
        }
        float ticks = hardness * (harvest ? 30.0F : 100.0F) / speed;
        int paced = Math.max(1, (int) Math.ceil(ticks / Math.max(1, Civitas.DEV_SPEED)));
        return paced;
    }

    /** Crack, arm swing and hit sound. Returns true on the tick the block is removed. */
    public static boolean tickBreak(ServerLevel level, CitizenEntity citizen, BlockPos pos,
                                    int progress, int total) {
        if (!inReach(citizen, pos)) {
            return false;
        }
        lookAt(citizen, pos);
        if (progress % 4 == 0) {
            citizen.swing(InteractionHand.MAIN_HAND);
        }
        BlockState state = level.getBlockState(pos);
        int crack = total <= 0 ? 9 : Math.min(9, progress * 10 / total);
        level.destroyBlockProgress(citizen.getId(), pos, crack);
        if (progress % 5 == 0 && !state.isAir()) {
            level.playSound(null, pos, state.getSoundType().getHitSound(), SoundSource.BLOCKS,
                    0.35F, 0.8F);
        }
        if (progress < total) {
            return false;
        }
        level.destroyBlockProgress(citizen.getId(), pos, -1);
        return destroy(level, citizen, pos);
    }

    public static boolean destroy(ServerLevel level, CitizenEntity citizen, BlockPos pos) {
        if (!inReach(citizen, pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return true;
        }
        List<ItemStack> drops = Block.getDrops(state, level, pos, level.getBlockEntity(pos),
                citizen, citizen.getMainHandItem());
        level.playSound(null, pos, state.getSoundType().getBreakSound(), SoundSource.BLOCKS, 1.0F, 1.0F);
        level.destroyBlock(pos, false, citizen);
        citizen.swing(InteractionHand.MAIN_HAND);
        for (ItemStack drop : drops) {
            if (drop.isEmpty()) {
                continue;
            }
            ItemEntity entity = new ItemEntity(level, pos.getX() + 0.5D, pos.getY() + 0.4D,
                    pos.getZ() + 0.5D, drop);
            entity.setThrower(citizen);
            entity.setPickUpDelay(5);
            level.addFreshEntity(entity);
        }
        if (!citizen.getMainHandItem().isEmpty()) {
            CitizenTools.damageTool(citizen, 1);
        }
        return true;
    }

    /** Place only into air or a replaceable plant. Never overwrites a solid block. */
    public static boolean place(ServerLevel level, CitizenEntity citizen, BlockPos pos, BlockState state) {
        if (!inReach(citizen, pos) || state == null || state.isAir()) {
            return false;
        }
        BlockState existing = level.getBlockState(pos);
        if (!existing.isAir() && !existing.canBeReplaced()) {
            return false;
        }
        lookAt(citizen, pos);
        citizen.swing(InteractionHand.MAIN_HAND);
        level.setBlock(pos, state, 3);
        level.playSound(null, pos, state.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 1.0F, 0.9F);
        return true;
    }

    public static boolean isPlayerDrop(ItemEntity item) {
        if (item == null) {
            return false;
        }
        return item.getOwner() instanceof Player;
    }
}
