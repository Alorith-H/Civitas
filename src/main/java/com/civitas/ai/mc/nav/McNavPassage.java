package com.civitas.ai.mc.nav;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Real-block passability for one standing cell: floor support, two blocks of
 * headroom, ladders, scaffolding, doors, fluids and unloaded chunks.
 */
public final class McNavPassage {
    public enum Kind {
        AIR,
        CLIMB,
        DOOR,
        FLUID,
        SOLID
    }

    private McNavPassage() {
    }

    public static Kind classify(BlockState state) {
        if (state == null || state.isAir()) {
            return Kind.AIR;
        }
        if (state.getBlock() instanceof LadderBlock || state.getBlock() instanceof ScaffoldingBlock) {
            return Kind.CLIMB;
        }
        if (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof TrapDoorBlock) {
            return Kind.DOOR;
        }
        if (state.liquid() || !state.getFluidState().isEmpty()) {
            return Kind.FLUID;
        }
        if (state.blocksMotion() || state.isSolid()) {
            return Kind.SOLID;
        }
        return Kind.AIR;
    }

    public static boolean forbiddenWood(BlockState state) {
        if (state == null) {
            return false;
        }
        return McNavMaterials.forbiddenWoodItem(
                BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
    }

    /**
     * Feet occupy {@code body} and the head occupies {@code head}. The floor is
     * the block under the feet. An unloaded column is never standable.
     */
    public static boolean canStand(boolean chunkLoaded, BlockState floor, BlockState body, BlockState head) {
        if (!chunkLoaded) {
            return false;
        }
        Kind bodyKind = classify(body);
        Kind headKind = classify(head);
        if (bodyKind == Kind.FLUID || headKind == Kind.FLUID) {
            return false;
        }
        if (!supports(classify(floor))) {
            return false;
        }
        return passable(bodyKind) && passable(headKind);
    }

    public static boolean canStand(ServerLevel level, BlockPos feet) {
        if (level == null || feet == null) {
            return false;
        }
        BlockPos head = feet.above();
        BlockPos floor = feet.below();
        boolean loaded = level.hasChunkAt(feet) && level.hasChunkAt(head) && level.hasChunkAt(floor);
        if (!loaded) {
            return false;
        }
        return canStand(true, level.getBlockState(floor), level.getBlockState(feet), level.getBlockState(head));
    }

    private static boolean supports(Kind kind) {
        return kind == Kind.SOLID || kind == Kind.CLIMB;
    }

    private static boolean passable(Kind kind) {
        return kind == Kind.AIR || kind == Kind.CLIMB || kind == Kind.DOOR;
    }
}
