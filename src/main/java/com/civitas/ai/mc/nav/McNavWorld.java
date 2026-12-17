package com.civitas.ai.mc.nav;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.nav.BuildTargetRegistry;
import com.civitas.ai.nav.ControlArbiter;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.StandPoint;
import com.civitas.ai.nav.TemporaryAccess;
import com.civitas.entity.CitizenEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Places and removes only registered corridor cells. Blueprint cells tracked by
 * {@link BuildTargetRegistry} and any plank stair or slab are refused.
 */
public final class McNavWorld {
    private McNavWorld() {
    }

    public static boolean place(
            ServerLevel level,
            BuildTargetRegistry targets,
            String taskId,
            GridPos pos,
            TemporaryAccess.Material material) {
        if (level == null || pos == null || !McNavAccess.allowPlace(targets, dimension(level), pos, taskId, material)) {
            return false;
        }
        BlockPos blockPos = block(pos);
        if (!level.hasChunkAt(blockPos)) {
            return false;
        }
        BlockState existing = level.getBlockState(blockPos);
        if (!existing.isAir() && !existing.canBeReplaced()) {
            return false;
        }
        BlockState placed = placedState(material);
        if (placed == null) {
            return false;
        }
        return level.setBlock(blockPos, placed, 3);
    }

    /**
     * Removes one registered cell from the top down and returns its item to the
     * citizen when the backpack can take it. A mismatched world block is left
     * in place so a player edit is not deleted.
     */
    public static boolean dismantleCell(
            ServerLevel level,
            TemporaryAccess access,
            GridPos pos,
            CitizenEntity recipient) {
        if (level == null || access == null || pos == null) {
            return false;
        }
        if (occupied(level, pos)) {
            return false;
        }
        BlockPos blockPos = block(pos);
        if (!level.hasChunkAt(blockPos)) {
            return false;
        }
        BlockState state = level.getBlockState(blockPos);
        if (!matches(state, access.material())) {
            return false;
        }
        if (!level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3)) {
            return false;
        }
        refund(recipient, access.material().itemId());
        return true;
    }

    public static boolean occupied(ServerLevel level, GridPos pos) {
        if (level == null || pos == null || !level.hasChunkAt(block(pos))) {
            return false;
        }
        AABB box = new AABB(pos.x(), pos.y(), pos.z(), pos.x() + 1.0D, pos.y() + 1.0D, pos.z() + 1.0D);
        return !level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive).isEmpty();
    }

    /**
     * Issues a vanilla path only after the NEW token owns MOVE and LOOK. A
     * failed {@code moveTo} is not arrival.
     */
    public static boolean moveToStand(
            CitizenEntity citizen,
            ControlArbiter arbiter,
            ClaimToken token,
            StandPoint stand,
            double speed) {
        if (citizen == null || stand == null || !McNavControl.controlsOwned(arbiter, token)) {
            return false;
        }
        if (!(citizen.level() instanceof ServerLevel level) || !level.hasChunkAt(block(stand.cell()))) {
            return false;
        }
        BlockPos target = block(stand.cell());
        if (!McNavPassage.canStand(level, target)) {
            return false;
        }
        if (target.equals(citizen.blockPosition())) {
            return true;
        }
        // PathNavigation.moveTo(x,y,z,speed) uses accuracy 1, which marks an
        // adjacent goal as already reached and returns a zero-length path.
        // Exact cell targeting keeps one-block stand steps and work-cell
        // approaches movable.
        var path = citizen.getNavigation().createPath(
                stand.center().x(), stand.center().y(), stand.center().z(), 0);
        return path != null && citizen.getNavigation().moveTo(path, speed);
    }

    private static void refund(CitizenEntity recipient, String itemId) {
        if (recipient == null || !McNavMaterials.allowedCorridorItem(itemId)) {
            return;
        }
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        if (id == null) {
            return;
        }
        var item = BuiltInRegistries.ITEM.get(id);
        if (item == null || item == net.minecraft.world.item.Items.AIR) {
            return;
        }
        recipient.addItem(new ItemStack(item, 1));
    }

    private static boolean matches(BlockState state, TemporaryAccess.Material material) {
        if (state == null || material == null) {
            return false;
        }
        return material.itemId().equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
    }

    private static BlockState placedState(TemporaryAccess.Material material) {
        return switch (material) {
            case SCAFFOLD -> Blocks.SCAFFOLDING.defaultBlockState()
                    .setValue(ScaffoldingBlock.DISTANCE, 0)
                    .setValue(ScaffoldingBlock.BOTTOM, true);
            case LADDER -> Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.NORTH);
            case DIRT -> Blocks.DIRT.defaultBlockState();
            case COBBLESTONE -> Blocks.COBBLESTONE.defaultBlockState();
            case OAK_PLANKS -> null;
        };
    }

    private static BlockPos block(GridPos pos) {
        return new BlockPos(pos.x(), pos.y(), pos.z());
    }

    private static String dimension(ServerLevel level) {
        return level.dimension().location().toString();
    }
}
