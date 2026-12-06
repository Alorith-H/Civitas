package com.civitas.util;

import com.civitas.data.BuildingType;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Roof stairs face toward open air in the blueprint, so gables work even when
 * the building footprint is larger than the roof (e.g. farm fields + shed).
 */
public final class StairFacing {
    private StairFacing() {
    }

    public static Direction localOutward(BuildingType type, int x, int y, int z) {
        return localOutward(type, 1, x, y, z);
    }

    public static Direction localOutward(BuildingType type, int level, int x, int y, int z) {
        if (type == null) {
            return Direction.NORTH;
        }
        boolean northOpen = !solid(type, level, x, y, z - 1);
        boolean southOpen = !solid(type, level, x, y, z + 1);
        if (northOpen != southOpen) {
            return northOpen ? Direction.NORTH : Direction.SOUTH;
        }
        boolean westOpen = !solid(type, level, x - 1, y, z);
        boolean eastOpen = !solid(type, level, x + 1, y, z);
        if (westOpen != eastOpen) {
            return westOpen ? Direction.WEST : Direction.EAST;
        }
        // Contiguous roof band: face away from the band's center along Z first.
        int minZ = z;
        int maxZ = z;
        while (solid(type, level, x, y, minZ - 1)) {
            minZ--;
        }
        while (solid(type, level, x, y, maxZ + 1)) {
            maxZ++;
        }
        if (maxZ > minZ) {
            int mid = (minZ + maxZ) / 2;
            return z <= mid ? Direction.NORTH : Direction.SOUTH;
        }
        int midX = (type.sizeX() - 1) / 2;
        return x <= midX ? Direction.WEST : Direction.EAST;
    }

    private static boolean solid(BuildingType type, int level, int x, int y, int z) {
        BlockState state = type.stateAt(level, x, y, z);
        return state != null && !state.isAir();
    }
}
