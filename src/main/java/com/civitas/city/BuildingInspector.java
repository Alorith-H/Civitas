package com.civitas.city;

import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.TownStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

public final class BuildingInspector {
    private BuildingInspector() {
    }

    public static boolean validateFootprint(ServerLevel level, BuildingInstance building) {
        if (level == null || building == null) {
            return false;
        }
        BuildingType type = building.type();
        if (type == null) {
            return false;
        }
        int[] size = building.footprint();
        for (int dx = 0; dx < size[0]; dx++) {
            for (int dz = 0; dz < size[1]; dz++) {
                int wx = building.originX + dx;
                int wz = building.originZ + dz;
                if (!level.hasChunkAt(new BlockPos(wx, building.originY, wz))) {
                    return false;
                }
            }
        }
        return true;
    }

    public static boolean validateComplete(ServerLevel level, BuildingInstance building) {
        if (level == null || building == null || building.status != BuildingStatus.COMPLETE) {
            return false;
        }
        BuildingType type = building.type();
        if (type == null) {
            return false;
        }
        BlockPos anchor = building.anchorPos();
        if (!level.hasChunkAt(anchor)) {
            return false;
        }
        BlockState expected = type.stateAt(building.level, type.anchorX(), type.anchorY(), type.anchorZ());
        BlockState actual = level.getBlockState(anchor);
        if (expected.isAir() || !actual.is(expected.getBlock())) {
            return false;
        }
        return doorsHaveAir(level, building);
    }

    public static int scoreQuality(ServerLevel level, BuildingInstance building) {
        if (!validateFootprint(level, building)) {
            return 0;
        }
        BuildingType type = building.type();
        if (type == null) {
            return 0;
        }
        int score = 40;
        if (validateComplete(level, building)) {
            score += 30;
        }
        int placed = 0;
        int expected = type.buildSteps(building.level).size();
        for (BuildingType.BuildStep step : type.buildSteps(building.level)) {
            BlockPos pos = worldPos(building, step.x(), step.y(), step.z());
            if (!level.hasChunkAt(pos)) {
                continue;
            }
            BlockState expectedState = step.state();
            BlockState actual = level.getBlockState(pos);
            if (step.door() && actual.getBlock() instanceof DoorBlock) {
                placed++;
            } else if (!step.door() && !expectedState.isAir() && actual.is(expectedState.getBlock())) {
                placed++;
            } else if (expectedState.isAir() && actual.isAir()) {
                placed++;
            }
        }
        if (expected > 0) {
            score += (int) Math.round(30.0D * placed / expected);
        }
        return Math.min(100, Math.max(0, score));
    }

    private static boolean doorsHaveAir(ServerLevel level, BuildingInstance building) {
        BuildingType type = building.type();
        if (type == null) {
            return true;
        }
        for (BuildingType.BuildStep step : type.buildSteps(building.level)) {
            if (!step.door()) {
                continue;
            }
            BlockPos door = worldPos(building, step.x(), step.y(), step.z());
            if (!level.hasChunkAt(door)) {
                return false;
            }
            BlockState state = level.getBlockState(door);
            if (!(state.getBlock() instanceof DoorBlock)) {
                return false;
            }
            Direction out = doorFacing(building.facing);
            BlockPos front = door.relative(out, 1);
            if (state.hasProperty(DoorBlock.HALF) && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER) {
                BlockPos above = door.above();
                BlockState upper = level.getBlockState(above);
                if (upper.getBlock() instanceof DoorBlock) {
                    front = above.relative(out, 1);
                }
            }
            if (!level.hasChunkAt(front)) {
                return false;
            }
            if (!level.getBlockState(front).isAir()) {
                return false;
            }
        }
        return true;
    }

    private static BlockPos worldPos(BuildingInstance building, int localX, int localY, int localZ) {
        return TownStructures.worldPos(building, localX, localY, localZ);
    }

    private static Direction doorFacing(int facing) {
        return switch (facing & 3) {
            case 1 -> Direction.EAST;
            case 2 -> Direction.NORTH;
            case 3 -> Direction.WEST;
            default -> Direction.SOUTH;
        };
    }
}
