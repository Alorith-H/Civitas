package com.civitas.entity;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

public final class FenceEdgeSmoke {
    public static void run(ServerLevel level, UUID townId, BlockPos fence) {
        var worker = CitizenEntity.create(level, townId, "Edge", 0, "civitas:builder", null);
        var landing = fence.east();
        var floor = level.getBlockState(landing.below());
        level.setBlockAndUpdate(fence, Blocks.OAK_FENCE.defaultBlockState());
        worker.moveTo(fence.getX() + 0.95, fence.getY(), fence.getZ() + 0.5, 0, 0);
        level.removeBlock(landing.below(), false);
        if (worker.civitasGoal.stepOffFenceEdge(level)) throw new AssertionError("unsafe drop");
        level.setBlockAndUpdate(landing.below(), floor);
        level.setBlockAndUpdate(landing.above(), Blocks.STONE.defaultBlockState());
        if (worker.civitasGoal.stepOffFenceEdge(level)) throw new AssertionError("blocked escape");
        level.removeBlock(landing.above(), false);
        if (!worker.civitasGoal.stepOffFenceEdge(level)
                || worker.getMoveControl().getWantedX() != landing.getX() + 0.5
                || !level.getBlockState(fence).is(Blocks.OAK_FENCE)) {
            throw new AssertionError("must retreat to the same side and preserve the fence");
        }
        level.removeBlock(fence, false);
    }
}
