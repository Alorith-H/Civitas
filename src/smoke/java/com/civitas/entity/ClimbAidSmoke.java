package com.civitas.entity;

import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;

/** Builders place ladders against a wall to reach a high cell. */
public final class ClimbAidSmoke {
    private ClimbAidSmoke() {
    }

    public static void run(ServerLevel level, UUID townId, BlockPos origin) {
        // Wall column y=0..4 solid; y=5 is the high cell to place.
        BlockPos base = origin;
        level.setBlockAndUpdate(base.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(base.east().below(), Blocks.STONE.defaultBlockState());
        for (int y = 0; y < 5; y++) {
            level.setBlockAndUpdate(base.above(y), Blocks.OAK_PLANKS.defaultBlockState());
            level.setBlockAndUpdate(base.east().above(y), Blocks.AIR.defaultBlockState());
        }
        level.setBlockAndUpdate(base.above(5), Blocks.AIR.defaultBlockState());
        BlockPos high = base.above(5);
        var site = new BuildingInstance(UUID.randomUUID(),
                ResourceLocation.parse("civitas:house"),
                origin.getX() - 2, origin.getY(), origin.getZ() - 2, 0, BuildingStatus.CONSTRUCTION);
        var worker = CitizenEntity.create(level, townId, "Climb", 0, "civitas:builder", null);
        worker.moveTo(base.east().getX() + 0.5, base.getY(), base.east().getZ() + 0.5, 0, 0);
        worker.addItem(new ItemStack(Items.LADDER, 8));
        worker.civitasGoal.forceBuildTravel(site, high);
        worker.civitasGoal.scaffoldCount = 0;
        if (!worker.civitasGoal.prepareHighAccess(level, site, high)) {
            throw new AssertionError("prepareHighAccess must place climb aids");
        }
        boolean sawLadder = false;
        for (int y = 0; y < 5; y++) {
            var state = level.getBlockState(base.east().above(y));
            if (state.is(Blocks.LADDER)) {
                sawLadder = true;
                if (state.getValue(LadderBlock.FACING) != Direction.EAST) {
                    throw new AssertionError("ladder must face away from the wall, got "
                            + state.getValue(LadderBlock.FACING));
                }
            }
        }
        if (!sawLadder) {
            throw new AssertionError("expected a ladder column beside the wall");
        }
        // Craft path: planks → sticks → ladders (needs a nearby table).
        level.setBlockAndUpdate(base.east(3), Blocks.CRAFTING_TABLE.defaultBlockState());
        level.setBlockAndUpdate(base.east(3).below(), Blocks.STONE.defaultBlockState());
        var crafter = CitizenEntity.create(level, townId, "CraftClimb", 0, "civitas:builder", null);
        crafter.moveTo(base.east(3).getX() + 0.5, base.getY(), base.east(3).getZ() + 0.5, 0, 0);
        crafter.addItem(new ItemStack(Items.OAK_PLANKS, 16));
        if (MaterialGatherer.advanceInventorySteps(crafter, "minecraft:ladder") < 1
                || crafter.countItem("minecraft:ladder") < 1) {
            throw new AssertionError("ladder must craft from sticks/planks");
        }

        // Dirt pads must be recorded and dug away after use.
        BlockPos padBase = origin.west(4);
        level.setBlockAndUpdate(padBase.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(padBase, Blocks.AIR.defaultBlockState());
        var cleaner = CitizenEntity.create(level, townId, "PadClean", 0, "civitas:builder", null);
        cleaner.moveTo(padBase.getX() + 0.5, padBase.getY(), padBase.getZ() + 0.5, 0, 0);
        cleaner.addItem(new ItemStack(Items.DIRT, 4));
        cleaner.civitasGoal.scaffoldCount = 0;
        cleaner.civitasGoal.climbPads.clear();
        BlockPos highPad = padBase.above(3);
        level.setBlockAndUpdate(highPad, Blocks.OAK_PLANKS.defaultBlockState());
        // The pad test is beyond the main platform. No floating support or
        // block in the worker's head is allowed while neighbors are air.
        cleaner.civitasGoal.prepareHighAccess(level, site, highPad);
        if (!cleaner.civitasGoal.climbPads.isEmpty() || cleaner.countItem("minecraft:dirt") != 4
                || !level.getBlockState(padBase.above()).isAir())
            throw new AssertionError("unsupported pad or head obstruction");
        level.setBlockAndUpdate(padBase.north().below(), Blocks.STONE.defaultBlockState());
        if (!cleaner.civitasGoal.prepareHighAccess(level, site, highPad)) {
            throw new AssertionError("dirt pad prepareHighAccess should place a pad");
        }
        if (cleaner.civitasGoal.climbPads.isEmpty()) {
            throw new AssertionError("dirt pads must be tracked for cleanup");
        }
        var tag = new net.minecraft.nbt.CompoundTag();
        cleaner.civitasGoal.savePads(tag);
        cleaner.civitasGoal.loadPads(new net.minecraft.nbt.CompoundTag());
        cleaner.civitasGoal.loadPads(tag);
        if (cleaner.civitasGoal.climbPads.size() != 1) throw new AssertionError("personal pad reload");
        var town = com.civitas.town.TownSavedData.get(level.getServer()).byId(townId);
        town.buildings.put(site.id, site);
        BlockPos step = padBase.north();
        if (!level.getBlockState(step).is(Blocks.DIRT) || cleaner.countItem("minecraft:dirt") != 3)
            throw new AssertionError("step support or accounting");
        level.setBlockAndUpdate(step, Blocks.COBBLESTONE.defaultBlockState());
        cleaner.civitasGoal.cleanupClimbPads(level);
        if (!level.getBlockState(step).is(Blocks.COBBLESTONE) || !cleaner.civitasGoal.climbPads.isEmpty())
            throw new AssertionError("replacement block must survive cleanup");
        level.removeBlock(step, false);
        cleaner.civitasGoal.prepareHighAccess(level, site, highPad);
        if (!level.getBlockState(step).is(Blocks.DIRT)) throw new AssertionError("second step missing");
        // Step off any pad underfoot, then dig.
        cleaner.moveTo(padBase.east().getX() + 0.5, padBase.getY(), padBase.east().getZ() + 0.5, 0, 0);
        level.setBlockAndUpdate(padBase.east().below(), Blocks.STONE.defaultBlockState());
        boolean cleaned = false;
        for (int i = 0; i < 8; i++) {
            if (cleaner.civitasGoal.cleanupClimbPads(level)) {
                cleaned = true;
            }
            if (cleaner.civitasGoal.climbPads.isEmpty()) {
                break;
            }
        }
        if (!cleaned && !cleaner.civitasGoal.climbPads.isEmpty()) {
            throw new AssertionError("cleanupClimbPads must dig temporary dirt pads");
        }
        if (!level.isEmptyBlock(step)) throw new AssertionError("pad still in world");
        town.buildings.remove(site.id);
        for (BlockPos left : cleaner.civitasGoal.climbPads) {
            var leftState = level.getBlockState(left);
            if (leftState.is(Blocks.DIRT) || leftState.is(Blocks.COBBLESTONE)) {
                throw new AssertionError("dirt/cobble climb pad left behind at " + left.toShortString());
            }
        }
    }
}
