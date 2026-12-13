package com.civitas.town;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;

public final class PerimeterSmoke {
    public static void run(ServerLevel level, BlockPos origin) {
        for (int facing = 0; facing < 4; facing++) {
            var hall = new BuildingInstance(UUID.randomUUID(),
                    ResourceLocation.parse("civitas:styles/medieval_oak/town_hall"),
                    origin.getX() - 12, origin.getY(), origin.getZ() - 12, facing, BuildingStatus.COMPLETE);
            int[] size = hall.footprint();
            for (int x = -1; x <= size[0]; x++) {
                for (int z = -1; z <= size[1]; z++) {
                    if (x == -1 || z == -1 || x == size[0] || z == size[1]) {
                        hall.ringPosts.add(new BlockPos(hall.originX + x, hall.originY, hall.originZ + z));
                    }
                }
            }
            var gap = hall.ringPosts.stream().filter(p -> SitePlots.isEntrance(hall, p.getX(), p.getZ())).toList();
            if (gap.size() != 2) throw new AssertionError("missing perimeter exit " + facing);
            var post = Blocks.OAK_FENCE.defaultBlockState();
            level.setBlockAndUpdate(gap.getFirst(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(gap.getLast(), post);
            if (SitePlots.repairClosedRing(level, hall, post) || !level.getBlockState(gap.getFirst()).is(Blocks.STONE)) {
                throw new AssertionError("modified entrance overwritten");
            }
            level.setBlockAndUpdate(gap.getFirst(), post);
            if (!SitePlots.repairClosedRing(level, hall, post) || SitePlots.repairClosedRing(level, hall, post)) {
                throw new AssertionError("legacy exit must be repaired once " + facing);
            }
            for (var pos : gap) {
                var gate = level.getBlockState(pos);
                if (!gate.is(Blocks.OAK_FENCE_GATE) || !gate.getValue(FenceGateBlock.OPEN)) {
                    throw new AssertionError("exit not open");
                }
                level.removeBlock(pos, false);
            }
        }
    }
}
