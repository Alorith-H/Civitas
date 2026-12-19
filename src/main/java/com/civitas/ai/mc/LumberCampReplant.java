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
    // Existing ground-oriented LiveBody approach search spans feet y -2..+2.
    // Nursery soil is at plot level, so only offsets 0..2 are exposed for harvest.
    private static final int MAX_SEQUENTIAL_HARVEST_OFFSET = 2;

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
            if (isPlantableMissing(level, camp, plot)) {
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
                return isPlantableMissing(level, camp, plot);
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
            OwnedTrunk trunk = matureOakTrunk(level, camp, plot.pos());
            if (trunk != null && connectedOakLog(level, trunk.anchor(), pos)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Only the lowest remaining vertical log directly above an owned nursery plot
     * may be harvested. The worker must take these logs bottom-up; horizontal
     * branches and all higher trunk logs remain protected. At least one vertical
     * trunk log is always retained as the in-world anchor for the planted tree.
     */
    public static boolean isHarvestableOwnedMatureOakTrunk(ServerLevel level, Town town, BuildingInstance camp,
                                                           BlockPos pos) {
        if (level == null || pos == null || !isVerticalOakLog(level.getBlockState(pos))) {
            return false;
        }
        for (Plot plot : plots(town, camp)) {
            OwnedTrunk trunk = matureOakTrunk(level, camp, plot.pos());
            int offset = trunk == null ? Integer.MAX_VALUE : trunk.anchor().getY() - plot.pos().getY();
            if (trunk != null && trunk.remainingLogs() >= 2
                    && offset <= MAX_SEQUENTIAL_HARVEST_OFFSET && pos.equals(trunk.anchor())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Finds the lowest remaining vertical trunk log above an owned plot. Before
     * harvest the assay starts at the plot itself; after bottom-up harvesting it
     * permits only the air prefix left by those removals, followed by the remaining
     * vertical oak-log column and its real oak canopy. An occupied root may
     * preserve protection of upper logs but cannot enable harvesting.
     */
    private static OwnedTrunk matureOakTrunk(ServerLevel level, BuildingInstance camp, BlockPos plotPos) {
        if (!level.hasChunkAt(plotPos)) {
            return null;
        }
        BlockState atPlot = level.getBlockState(plotPos);
        boolean occupiedRoot = !atPlot.isAir() && !isVerticalOakLog(atPlot);
        if (columnHasAuthoredLog(camp, plotPos)) {
            return null;
        }
        int firstOffset = -1;
        for (int offset = occupiedRoot ? 1 : 0; offset <= 12; offset++) {
            BlockState state = level.getBlockState(plotPos.above(offset));
            if (isVerticalOakLog(state)) {
                firstOffset = offset;
                break;
            }
            if (!state.isAir()) {
                return null;
            }
        }
        if (firstOffset < 0 || (occupiedRoot && firstOffset <= MAX_SEQUENTIAL_HARVEST_OFFSET)) {
            return null;
        }
        int trunk = 0;
        for (int offset = firstOffset; offset <= 12; offset++) {
            if (!isVerticalOakLog(level.getBlockState(plotPos.above(offset)))) {
                break;
            }
            trunk++;
        }
        // An untouched tree must prove a real multi-log trunk. After lower logs were
        // removed, even the final remaining vertical log still anchors ownership.
        if ((firstOffset == 0 && trunk < 3) || trunk < 1) {
            return null;
        }
        int topY = plotPos.getY() + firstOffset + trunk - 1;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                for (int dy = -3; dy <= 1; dy++) {
                    BlockPos leaf = new BlockPos(plotPos.getX() + dx, topY + dy, plotPos.getZ() + dz);
                    if (level.getBlockState(leaf).is(Blocks.OAK_LEAVES)) {
                        return new OwnedTrunk(plotPos.above(firstOffset).immutable(), trunk);
                    }
                }
            }
        }
        return null;
    }

    private record OwnedTrunk(BlockPos anchor, int remainingLogs) {
    }

    /**
     * The shipped lumber camp has open nursery columns. Refuse ownership if a
     * building blueprint step puts a real log in the exact same column above a plot.
     */
    private static boolean columnHasAuthoredLog(BuildingInstance camp, BlockPos plotPos) {
        if (camp == null || camp.type() == null) {
            return false;
        }
        for (BuildingType.BuildStep step : camp.type().buildSteps(camp.level)) {
            if (!step.state().is(net.minecraft.tags.BlockTags.LOGS)) {
                continue;
            }
            BlockPos authored = TownStructures.worldPos(camp, step.x(), step.y(), step.z());
            if (authored.getX() == plotPos.getX() && authored.getZ() == plotPos.getZ()
                    && authored.getY() >= plotPos.getY()) {
                return true;
            }
        }
        return false;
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

    private static boolean isPlantableMissing(ServerLevel level, BuildingInstance camp, Plot plot) {
        BlockPos pos = plot.pos();
        if (!level.isLoaded(pos) || !level.getBlockState(pos).isAir()) {
            return false;
        }
        OwnedTrunk trunk = matureOakTrunk(level, camp, pos);
        return (trunk == null || trunk.anchor().getY() - pos.getY() > MAX_SEQUENTIAL_HARVEST_OFFSET)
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
