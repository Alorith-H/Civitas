package com.civitas.ai.mc;

import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Narrow replant plot ownership for the NEW dedicated-lumberjack slice.
 *
 * <p>Only the active, operational lumber camp's own authored {@code oak_sapling}
 * blueprint cells are plots. This deliberately excludes every other camp block
 * (logs, planks, workstations, paths), arbitrary surrounding world positions,
 * non-operational sites, and any cell covered by another town building.</p>
 */
public final class LumberCampReplant {
    public static final String OAK_SAPLING_ITEM = "minecraft:oak_sapling";

    public record Plot(BlockPos pos, BlockState state) {
    }

    private LumberCampReplant() {
    }

    /** Deterministic, explicit nursery plots belonging only to this town's active lumber camp. */
    public static List<Plot> plots(Town town, BuildingInstance camp) {
        if (town == null || camp == null || camp.type() == null || !camp.isOperational()
                || !BuildingType.isKind(camp.typeId, "lumber_camp")
                || town.lumberCamp() != camp) {
            return List.of();
        }
        BuildingType type = camp.type();
        List<Plot> result = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        for (BuildingType.BuildStep step : type.buildSteps(camp.level)) {
            if (!step.state().is(Blocks.OAK_SAPLING)) {
                continue;
            }
            BlockPos pos = TownStructures.worldPos(camp, step.x(), step.y(), step.z());
            if (!camp.contains(pos) || seen.contains(pos) || insideOtherBuilding(town, camp, pos)) {
                continue;
            }
            seen.add(pos);
            result.add(new Plot(pos.immutable(), Blocks.OAK_SAPLING.defaultBlockState()));
        }
        result.sort((left, right) -> {
            int x = Integer.compare(left.pos().getX(), right.pos().getX());
            if (x != 0) {
                return x;
            }
            int y = Integer.compare(left.pos().getY(), right.pos().getY());
            return y != 0 ? y : Integer.compare(left.pos().getZ(), right.pos().getZ());
        });
        return List.copyOf(result);
    }

    /**
     * Empty authored plots where a real oak sapling can currently survive.
     * Any non-air occupant is treated as occupied and is never overwritten.
     */
    public static List<Plot> plantableMissingPlots(ServerLevel level, Town town, BuildingInstance camp) {
        if (level == null) {
            return List.of();
        }
        List<Plot> result = new ArrayList<>();
        for (Plot plot : plots(town, camp)) {
            if (isPlantableMissing(level, plot)) {
                result.add(plot);
            }
        }
        return List.copyOf(result);
    }

    public static boolean isPlantableMissingPlot(ServerLevel level, Town town, BuildingInstance camp,
                                                  BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        for (Plot plot : plots(town, camp)) {
            if (plot.pos().equals(pos)) {
                return isPlantableMissing(level, plot);
            }
        }
        return false;
    }

    /**
     * True for any log that is physically connected to the mature oak grown at one
     * of this active camp's own authored sapling plots. The whole planted tree is
     * protected from wild-wood selection, including branches that leave the camp's
     * footprint or tall trunk logs above the building's authored height. Once the
     * root is harvested, the remaining connected trunk stays protected instead of
     * becoming unreachable wild wood.
     */
    public static boolean isOwnedMatureOakLog(ServerLevel level, Town town, BuildingInstance camp,
                                               BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        for (Plot plot : plots(town, camp)) {
            BlockPos anchor = matureOakTrunkAnchor(level, plot.pos());
            if (anchor != null && connectedOakLog(level, anchor, pos)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Only the original owned plot coordinate may be harvested, and only while that
     * coordinate itself is the root of a vertical, leaf-bearing mature oak trunk.
     * Generated branches and upper trunk logs are never independently harvestable.
     */
    public static boolean isHarvestableOwnedMatureOakRoot(ServerLevel level, Town town, BuildingInstance camp,
                                                          BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        for (Plot plot : plots(town, camp)) {
            if (plot.pos().equals(pos)) {
                return isVerticalOakLog(level.getBlockState(pos))
                        && pos.equals(matureOakTrunkAnchor(level, pos));
            }
        }
        return false;
    }

    /**
     * Finds the lowest remaining vertical trunk log above an owned plot and verifies
     * a real multi-log oak trunk plus oak canopy. Before harvest this is the root;
     * after harvesting the root it is the first remaining trunk log, which keeps the
     * rest of that planted tree reserved for its owner plot rather than wild wood.
     */
    private static BlockPos matureOakTrunkAnchor(ServerLevel level, BlockPos plotPos) {
        if (!level.hasChunkAt(plotPos)) {
            return null;
        }
        BlockState atPlot = level.getBlockState(plotPos);
        int firstOffset;
        if (isVerticalOakLog(atPlot)) {
            firstOffset = 0;
        } else if (atPlot.isAir()) {
            firstOffset = 1;
        } else {
            return null;
        }
        BlockPos anchor = plotPos.above(firstOffset);
        if (!isVerticalOakLog(level.getBlockState(anchor))) {
            return null;
        }
        int trunk = 0;
        for (int offset = firstOffset; offset <= firstOffset + 12; offset++) {
            if (!isVerticalOakLog(level.getBlockState(plotPos.above(offset)))) {
                break;
            }
            trunk++;
        }
        if (trunk < 3) {
            return null;
        }
        int topY = plotPos.getY() + firstOffset + trunk - 1;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                for (int dy = -3; dy <= 1; dy++) {
                    BlockPos leaf = new BlockPos(plotPos.getX() + dx, topY + dy, plotPos.getZ() + dz);
                    if (level.getBlockState(leaf).is(Blocks.OAK_LEAVES)) {
                        return anchor;
                    }
                }
            }
        }
        return null;
    }

    private static boolean connectedOakLog(ServerLevel level, BlockPos anchor, BlockPos candidate) {
        if (anchor.equals(candidate)) {
            return true;
        }
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> seen = new HashSet<>();
        queue.add(anchor);
        seen.add(anchor);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < 128) {
            BlockPos current = queue.removeFirst();
            for (Direction direction : Direction.values()) {
                BlockPos next = current.relative(direction);
                if (Math.abs(next.getX() - anchor.getX()) > 12
                        || Math.abs(next.getZ() - anchor.getZ()) > 12
                        || next.getY() < anchor.getY() - 1 || next.getY() > anchor.getY() + 16
                        || seen.contains(next) || !level.getBlockState(next).is(Blocks.OAK_LOG)) {
                    continue;
                }
                if (next.equals(candidate)) {
                    return true;
                }
                seen.add(next.immutable());
                queue.addLast(next.immutable());
            }
        }
        return false;
    }

    private static boolean isVerticalOakLog(BlockState state) {
        return state != null && state.is(Blocks.OAK_LOG)
                && state.hasProperty(RotatedPillarBlock.AXIS)
                && state.getValue(RotatedPillarBlock.AXIS) == Direction.Axis.Y;
    }

    private static boolean isPlantableMissing(ServerLevel level, Plot plot) {
        BlockPos pos = plot.pos();
        return level.isLoaded(pos)
                && level.getBlockState(pos).isAir()
                && plot.state().canSurvive(level, pos);
    }

    private static boolean insideOtherBuilding(Town town, BuildingInstance camp, BlockPos pos) {
        for (BuildingInstance other : town.buildings.values()) {
            if (other != null && other != camp && other.contains(pos)) {
                return true;
            }
        }
        return false;
    }
}
