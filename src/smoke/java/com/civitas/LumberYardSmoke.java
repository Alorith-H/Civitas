package com.civitas;

import com.civitas.city.Era;
import com.civitas.data.CivitasData;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.WallBlock;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Real flat NEW world, one disjoint plot per level and facing. */
final class LumberYardSmoke {
    static void run(ServerLevel level, Town town, BuildingInstance warehouse) {
        // The warehouse has no door block. Its fallback remains the middle of the front edge.
        require(TownStructures.firstDoor(warehouse) == null && SitePlots.perimeterEntrance(warehouse).equals(
                local(warehouse, warehouse.type().sizeX() / 2, warehouse.type().sizeZ()).below()),
                "warehouse entrance changed");
        var type = CivitasData.resolveBuilding(town, "lumber_camp");
        for (int tier = 1; tier <= 4; tier++) {
            for (int facing = 0; facing < 4; facing++) {
                int x = town.center.getX() + 22 + facing * 30;
                int z = town.center.getZ() - 56 + (tier - 1) * 30;
                for (int dx = -3; dx <= 29; dx += 16) {
                    for (int dz = -3; dz <= 29; dz += 16) {
                        level.getChunkAt(new BlockPos(x + dx, 0, z + dz));
                    }
                }
                var camp = new BuildingInstance(UUID.randomUUID(), type.id(), x, warehouse.originY, z,
                        facing, BuildingStatus.AWAITING_MATERIALS);
                camp.level = tier;
                camp.builtEra = Era.values()[tier - 1];
                town.buildings.put(camp.id, camp);
                BlockPos gap = local(camp, 10, 23).below();
                require(SitePlots.perimeterEntrance(camp).equals(gap)
                        && SitePlots.outsideEntrance(camp).equals(local(camp, 10, 24).below()),
                        "misaligned approach " + gap);
                require(!SitePlots.reservedGround(town, gap.getX(), gap.getZ()), "reserved gate " + gap);
                var saved = camp.save();
                saved.putInt("blueprintVersion", 22);
                require(SitePlots.perimeterEntrance(BuildingInstance.load(saved)).equals(local(camp, 6, 23).below()),
                        "legacy doorway moved " + gap);
                SitePlots.placeSiteFence(level, camp);
                require(camp.ringPosts.size() == 90 && !camp.ringPosts.contains(gap.above())
                        && !camp.ringPosts.contains(local(camp, 9, 23)), "hoarding " + gap);
                TownStructures.placeInstant(level, camp);
                require(SitePlots.perimeterEntrance(BuildingInstance.load(camp.save())).equals(gap),
                        "reloaded entrance moved " + gap);
                verify(level, camp);
                level.setBlockAndUpdate(local(camp, 2, -1), Blocks.AIR.defaultBlockState());
                SitePlots.gentleBorder(level, camp);
                verify(level, camp);
            }
        }
    }

    private static BlockPos local(BuildingInstance camp, int x, int z) {
        return TownStructures.worldPos(camp, x, 1, z);
    }

    private static void verify(ServerLevel level, BuildingInstance camp) {
        int saplings = 0;
        for (int x = -1; x <= 21; x++) {
            for (int z = -1; z <= 23; z++) {
                BlockPos pos = local(camp, x, z);
                var state = level.getBlockState(pos);
                boolean gate = z == 23 && (x == 9 || x == 10);
                if (x == -1 || x == 21 || z == -1 || z == 23) {
                    require(SitePlots.isEntrance(camp, pos.getX(), pos.getZ()) == gate, "gap " + pos);
                    if (!gate) {
                        require(camp.level == 1 ? state.is(Blocks.OAK_FENCE) : state.is(Blocks.COBBLESTONE_WALL),
                                "wrong border " + pos + " " + state);
                    }
                } else if (z <= 10) {
                    require(!(state.getBlock() instanceof FenceBlock || state.getBlock() instanceof WallBlock),
                            "duplicate nursery border " + pos);
                    if (state.is(Blocks.OAK_SAPLING)) saplings++;
                }
            }
        }
        require(saplings == 12, "sapling count " + saplings);
        for (int x = 9; x <= 10; x++) {
            for (int z = 21; z <= 25; z++) {
                BlockPos p = local(camp, x, z);
                require(clear(level, p), "blocked entrance " + p);
            }
        }
        for (int x = 5; x <= 6; x++) {
            for (int z = 21; z <= 22; z++) {
                BlockPos p = local(camp, x, z);
                require(level.getBlockState(p).is(Blocks.OAK_LOG)
                        && level.getBlockState(p.above()).is(Blocks.STRIPPED_OAK_LOG), "log pile " + p);
            }
        }
        BlockPos shed = local(camp, 6, 18);
        require(level.getBlockState(shed).is(Blocks.OAK_DOOR)
                && level.getBlockState(shed.above()).is(Blocks.OAK_DOOR), "shed door " + shed);
        // Allow the operable door only. Stay inside the plot so no outside detour can mask a blockage.
        Set<BlockPos> seen = new HashSet<>();
        var queue = new ArrayDeque<BlockPos>();
        queue.add(local(camp, 10, 22));
        while (!queue.isEmpty()) {
            BlockPos p = queue.remove();
            if (!camp.contains(p) || !seen.add(p)) continue;
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos next = p.relative(dir);
                if (next.equals(shed) || clear(level, next)) queue.add(next);
            }
        }
        for (BlockPos target : Set.of(local(camp, 6, 19), local(camp, 6, 16),
                local(camp, 5, 15), local(camp, 13, 17), local(camp, 10, 5))) {
            require(seen.contains(target), "unreachable " + target);
        }
    }

    private static boolean clear(ServerLevel level, BlockPos p) {
        return level.isEmptyBlock(p) && level.isEmptyBlock(p.above())
                && level.getBlockState(p.below()).isFaceSturdy(level, p.below(), Direction.UP);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
