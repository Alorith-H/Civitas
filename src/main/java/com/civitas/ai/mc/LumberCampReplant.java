package com.civitas.ai.mc;

import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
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
