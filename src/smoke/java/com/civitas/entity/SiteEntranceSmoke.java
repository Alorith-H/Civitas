package com.civitas.entity;

import com.civitas.city.ConstructionManager;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.SitePlots;
import com.civitas.town.TownStructures;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

/** Builder outside a ringed plot must stage through the perimeter exit. */
public final class SiteEntranceSmoke {
    private SiteEntranceSmoke() {
    }

    public static void run(ServerLevel level, UUID townId, BlockPos origin) {
        var hall = new BuildingInstance(UUID.randomUUID(),
                ResourceLocation.parse("civitas:styles/medieval_oak/town_hall"),
                origin.getX(), origin.getY(), origin.getZ(), 0, BuildingStatus.CONSTRUCTION);
        int[] size = hall.footprint();
        for (int x = -1; x <= size[0]; x++) {
            for (int z = -1; z <= size[1]; z++) {
                if (x == -1 || z == -1 || x == size[0] || z == size[1]) {
                    hall.ringPosts.add(new BlockPos(hall.originX + x, hall.originY, hall.originZ + z));
                }
            }
        }
        BlockPos gap = SitePlots.perimeterEntrance(hall);
        BlockPos outside = SitePlots.outsideEntrance(hall);
        Direction out = TownStructures.doorFacing(hall.facing);
        if (!outside.equals(gap.relative(out))) {
            throw new AssertionError("outside entrance must step out from the gap");
        }
        // Place a standable floor at the exit and a target cell inside the ring.
        level.setBlockAndUpdate(outside.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(outside, Blocks.AIR.defaultBlockState());
        BlockPos inside = new BlockPos(hall.originX + size[0] / 2, origin.getY(), hall.originZ + size[1] / 2);
        level.setBlockAndUpdate(inside.below(), Blocks.STONE.defaultBlockState());
        // West of the plot, away from the south-facing exit.
        BlockPos west = new BlockPos(hall.originX - 4, origin.getY(), hall.originZ + size[1] / 2);
        level.setBlockAndUpdate(west.below(), Blocks.STONE.defaultBlockState());
        var worker = CitizenEntity.create(level, townId, "Gate", 0, "civitas:builder", null);
        worker.moveTo(west.getX() + 0.5, west.getY(), west.getZ() + 0.5, 0, 0);
        worker.civitasGoal.forceBuildTravel(hall, inside);
        BlockPos via = worker.civitasGoal.siteEntranceWaypoint(level, inside);
        if (via == null) {
            throw new AssertionError("west approach must request the perimeter exit");
        }
        if (Math.abs(via.getX() - outside.getX()) > 2 || Math.abs(via.getZ() - outside.getZ()) > 2) {
            throw new AssertionError("waypoint " + via + " not near exit " + outside);
        }
        // Standing at the gate clears the waypoint so travel continues inward.
        worker.moveTo(outside.getX() + 0.5, outside.getY(), outside.getZ() + 0.5, 0, 0);
        if (worker.civitasGoal.siteEntranceWaypoint(level, inside) != null) {
            throw new AssertionError("at the exit the builder must go straight in");
        }
        // Wall slices must claim lower courses before upper ones.
        var house = new BuildingInstance(UUID.randomUUID(),
                ResourceLocation.parse("civitas:house"),
                origin.getX() + 20, origin.getY(), origin.getZ(), 0, BuildingStatus.CONSTRUCTION);
        ConstructionManager.ensureTasks(house);
        boolean sawWalls = false;
        for (var task : house.buildTasks) {
            if (!"walls".equals(task.phase) || task.steps.size() < 2) {
                continue;
            }
            sawWalls = true;
            var plan = house.type().buildSteps(1);
            int prevY = Integer.MIN_VALUE;
            for (int index : task.steps) {
                int y = plan.get(index).y();
                if (y < prevY) {
                    throw new AssertionError("walls must rise bottom-up, saw " + prevY + " then " + y);
                }
                prevY = y;
            }
        }
        if (!sawWalls) {
            throw new AssertionError("house must produce wall tasks");
        }
    }
}
