package com.civitas.entity;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

public final class BuildReachSmoke {
    public static void run(ServerLevel level, UUID townId, BlockPos feet) {
        var worker = CitizenEntity.create(level, townId, "Reach", 0, "civitas:builder", null);
        worker.moveTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0, 0);
        BlockPos high = feet.above(5).east();
        if (!CitizenBlocks.inReach(worker, high)
                || !feet.equals(worker.civitasGoal.findReachStand(level, high, true))) {
            throw new AssertionError("visible fifth layer excluded from building");
        }
        if (worker.civitasGoal.findReachStand(level, high.above(), true) != null) {
            throw new AssertionError("unreachable sixth layer accepted");
        }
        level.setBlockAndUpdate(feet.above(3), Blocks.STONE.defaultBlockState());
        if (CitizenBlocks.inReach(worker, high)
                || feet.equals(worker.civitasGoal.findReachStand(level, high, true))) {
            throw new AssertionError("obstructed fifth layer accepted");
        }
        level.removeBlock(feet.above(3), false);
    }
}
