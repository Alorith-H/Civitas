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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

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
        Vec3 closest = closestOnBlock(eye, pos);
        if (eye.distanceToSqr(closest) > REACH * REACH) {
            return false;
        }
        return visibleFace(level, eye, pos, citizen);
    }

    /** A leaf on the way to {@code target}, close enough to chop. Logs stay the real target. */
    public static BlockPos blockingLeaf(CitizenEntity citizen, BlockPos target) {
        if (citizen == null || target == null || !(citizen.level() instanceof ServerLevel level)) {
            return null;
        }
        Vec3 eye = citizen.getEyePosition();
        Vec3 end = closestOnBlock(eye, target);
        Vec3 delta = end.subtract(eye);
        double length = delta.length();
        if (length < 0.05D) {
            return null;
        }
        Vec3 step = delta.scale(0.25D / length);
        Vec3 at = eye;
        BlockPos leaf = null;
        for (double walked = 0.0D; walked < length; walked += 0.25D) {
            BlockPos pos = BlockPos.containing(at);
            if (pos.equals(target)) {
                break;
            }
            BlockState state = level.getBlockState(pos);
            if (state.is(net.minecraft.tags.BlockTags.LEAVES)) {
                if (inReach(citizen, pos)) {
                    leaf = pos;
                }
            } else if (!state.isAir() && !state.canBeReplaced() && state.blocksMotion()) {
                return leaf;
            }
            at = at.add(step);
        }
        return leaf;
    }

    /** Whether a citizen standing on {@code stand} could touch {@code block}. */
    public static boolean couldReach(BlockPos stand, BlockPos block) {
        return couldReach(stand, block, 0.0D);
    }

    /**
     * Like {@link #couldReach(BlockPos, BlockPos)} but requires the block to be within
     * {@code REACH - margin}. Vanilla path navigation stops up to about a block short of its
     * final node, so a stand that only just touches the reach limit leaves the citizen out of
     * range when it actually parks — and the worker then retries the same stand forever.
     */
    public static boolean couldReach(BlockPos stand, BlockPos block, double margin) {
        if (stand == null || block == null) {
            return false;
        }
        Vec3 eye = new Vec3(stand.getX() + 0.5D, stand.getY() + 1.62D, stand.getZ() + 0.5D);
        double limit = Math.max(0.5D, REACH - margin);
        return eye.distanceToSqr(closestOnBlock(eye, block)) <= limit * limit;
    }

    /**
     * Whether a citizen standing on {@code stand} would actually see {@code block}.
     * {@link #couldReach} only measures distance; a wall corner can leave a cell in
     * range but occluded, so placement would fail forever from that spot.
     */
    public static boolean clearSight(ServerLevel level, BlockPos stand, BlockPos block, net.minecraft.world.entity.Entity viewer) {
        if (level == null || stand == null || block == null || !couldReach(stand, block)) {
            return false;
        }
        Vec3 eye = new Vec3(stand.getX() + 0.5D, stand.getY() + 1.62D, stand.getZ() + 0.5D);
        return visibleFace(level, eye, block, viewer);
    }

    private static boolean visibleFace(ServerLevel level, Vec3 eye, BlockPos pos, net.minecraft.world.entity.Entity viewer) {
        Vec3 closest = closestOnBlock(eye, pos);
        Vec3 center = Vec3.atCenterOf(pos);
        Vec3 toward = center.subtract(closest);
        Vec3 aim = toward.lengthSqr() < 1.0E-6 ? center : closest.add(toward.normalize().scale(0.05D));
        if (clearRay(level, eye, pos, aim, viewer)) return true;
        // A diagonal ray through the lower edge can clip the course below.
        // Aim just inside the exposed side, still within normal interaction range.
        if (eye.y > pos.getY() + 1.0) {
            // Aim into an open floor cell from the lip of the neighboring block.
            Vec3 top = center.add(0, 0.499, 0);
            if (eye.distanceToSqr(top) <= REACH * REACH && clearRay(level, eye, pos, top, viewer)) return true;
            Vec3 rim = new Vec3(closest.x + toward.x * 0.15, top.y, closest.z + toward.z * 0.15);
            if (eye.distanceToSqr(rim) <= REACH * REACH && clearRay(level, eye, pos, rim, viewer)) return true;
            // The top may be covered, but the near vertical side can still be exposed.
            Vec3 face = new Vec3(closest.x + toward.x * 0.002, center.y, closest.z + toward.z * 0.002);
            return eye.distanceToSqr(face) <= REACH * REACH && clearRay(level, eye, pos, face, viewer);
        }
        if (eye.y >= pos.getY()) return false;
        Vec3 side = new Vec3(closest.x + toward.x * 0.002, pos.getY() + 0.15, closest.z + toward.z * 0.002);
        return eye.distanceToSqr(side) <= REACH * REACH && clearRay(level, eye, pos, side, viewer);
    }

    private static boolean clearRay(ServerLevel level, Vec3 eye, BlockPos pos, Vec3 aim, net.minecraft.world.entity.Entity viewer) {
        Vec3 from = eye;
        Vec3 direction = aim.subtract(eye);
        if (direction.lengthSqr() < 1.0E-6) {
            return false;
        }
        direction = direction.normalize();
        for (int hop = 0; hop < 12; hop++) {
            BlockHitResult hit = level.clip(new ClipContext(from, aim, ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE, viewer));
            if (hit.getType() == HitResult.Type.MISS || pos.equals(hit.getBlockPos())) {
                return true;
            }
            BlockState blocking = level.getBlockState(hit.getBlockPos());
            boolean soft = blocking.isAir() || blocking.canBeReplaced()
                    || blocking.is(net.minecraft.tags.BlockTags.LEAVES)
                    || !blocking.blocksMotion();
            if (!soft) {
                return false;
            }
            // Step past the whole soft block. Nudging a few centimetres can leave
            // the next clip starting inside the same leaf cube and exhaust the
            // hop budget before the ray ever reaches a trunk inside its canopy.
            from = hit.getLocation().add(direction.scale(softExitDistance(level, blocking,
                    hit.getBlockPos(), hit.getLocation(), direction) + 0.08D));
            if (from.distanceToSqr(aim) < 0.01D) {
                return true;
            }
        }
        return false;
    }

    private static double softExitDistance(ServerLevel level, BlockState state, BlockPos pos,
                                           Vec3 from, Vec3 direction) {
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (shape.isEmpty()) {
            return 0.0D;
        }
        AABB box = shape.bounds().move(pos);
        double exit = Double.POSITIVE_INFINITY;
        if (Math.abs(direction.x) > 1.0E-9D) {
            exit = Math.min(exit, ((direction.x > 0.0D ? box.maxX : box.minX) - from.x) / direction.x);
        }
        if (Math.abs(direction.y) > 1.0E-9D) {
            exit = Math.min(exit, ((direction.y > 0.0D ? box.maxY : box.minY) - from.y) / direction.y);
        }
        if (Math.abs(direction.z) > 1.0E-9D) {
            exit = Math.min(exit, ((direction.z > 0.0D ? box.maxZ : box.minZ) - from.z) / direction.z);
        }
        return Double.isFinite(exit) ? Math.max(0.0D, exit) : 0.0D;
    }

    private static Vec3 closestOnBlock(Vec3 point, BlockPos pos) {
        double x = clamp(point.x, pos.getX(), pos.getX() + 1.0D);
        double y = clamp(point.y, pos.getY(), pos.getY() + 1.0D);
        double z = clamp(point.z, pos.getZ(), pos.getZ() + 1.0D);
        return new Vec3(x, y, z);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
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
        if (!claimBreak(pos, citizen.getUUID())) {
            return false;
        }
        List<ItemStack> drops = Block.getDrops(state, level, pos, level.getBlockEntity(pos),
                citizen, citizen.getMainHandItem());
        level.playSound(null, pos, state.getSoundType().getBreakSound(), SoundSource.BLOCKS, 1.0F, 1.0F);
        boolean removed = level.destroyBlock(pos, false, citizen);
        releaseBreak(pos);
        // A harvested kelp tip leaves its source water behind. Still require
        // successful removal before handing over the actual vanilla drops.
        BlockState after = level.getBlockState(pos);
        if (!removed || !(after.isAir() || state.is(Blocks.KELP)
                && after.is(Blocks.WATER) && after.getFluidState().isSource())) {
            return false;
        }
        citizen.swing(InteractionHand.MAIN_HAND);
        for (ItemStack drop : drops) {
            if (drop.isEmpty()) {
                continue;
            }
            ItemStack leftover = citizen.addItem(drop);
            if (leftover.isEmpty()) {
                continue;
            }
            ItemEntity entity = new ItemEntity(level, pos.getX() + 0.5D, pos.getY() + 0.4D,
                    pos.getZ() + 0.5D, leftover);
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
        if (!level.setBlock(pos, state, 3) || !level.getBlockState(pos).is(state.getBlock())) return false;
        level.playSound(null, pos, state.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 1.0F, 0.9F);
        return true;
    }

    private static final java.util.Map<BlockPos, java.util.UUID> BREAKING = new java.util.HashMap<>();

    /** One citizen settles each block. A second caller gets nothing. */
    public static boolean claimBreak(BlockPos pos, java.util.UUID citizenId) {
        if (pos == null || citizenId == null) {
            return false;
        }
        java.util.UUID holder = BREAKING.get(pos);
        if (holder != null && !holder.equals(citizenId)) {
            return false;
        }
        BREAKING.put(pos.immutable(), citizenId);
        return true;
    }

    public static void releaseBreak(BlockPos pos) {
        if (pos != null) {
            BREAKING.remove(pos);
        }
    }

    /** True when the stack is edible (FOOD component), regardless of who dropped it. */
    public static boolean edible(net.minecraft.world.item.ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && stack.getItem().components().has(net.minecraft.core.component.DataComponents.FOOD);
    }

    public static boolean isPlayerDrop(ItemEntity item) {
        if (item == null) {
            return false;
        }
        return item.getOwner() instanceof Player;
    }
}
