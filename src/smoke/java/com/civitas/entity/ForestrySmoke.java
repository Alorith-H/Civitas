package com.civitas.entity;

import com.civitas.town.Town;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

public final class ForestrySmoke {
    public static void run(ServerLevel level, Town town, BlockPos feet) {
        BlockPos high = feet.above(5);
        BlockPos oak = feet.east(2);
        BlockPos birch = feet.west(3);
        for (BlockPos p : java.util.List.of(high, oak, birch))
            level.setBlockAndUpdate(p, Blocks.OAK_LOG.defaultBlockState());
        String wood = "minecraft:oak_log";
        if (!oak.equals(MaterialGatherer.findTarget(level, town, wood, feet, 6))
                || !birch.equals(MaterialGatherer.findTarget(level, town, wood, feet, 6, oak::equals)))
            throw new AssertionError("nearest available log");
        level.removeBlock(high, false);
        var worker = CitizenEntity.create(level, town.id, "Forestry", 0, "civitas:builder", null);
        worker.moveTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0, 0);
        for (BlockPos p : java.util.List.of(oak, birch)) {
            level.removeBlock(p, false);
            level.setBlockAndUpdate(p.below(), Blocks.DIRT.defaultBlockState());
            var log = (p.equals(oak) ? Blocks.OAK_LOG : Blocks.BIRCH_LOG).defaultBlockState();
            worker.civitasGoal.noteReplantAfterLog(level, p, log);
            worker.civitasGoal.noteReplantAfterLog(level, p, log);
            worker.civitasGoal.noteReplantAfterLog(level, p.above(), log);
        }
        CompoundTag tag = new CompoundTag();
        worker.addAdditionalSaveData(tag);
        worker.civitasGoal.replants.load(new CompoundTag());
        worker.readAdditionalSaveData(tag);
        if (worker.civitasGoal.replants.nearby(level, feet).size() != 2) throw new AssertionError("stump NBT");
        worker.addItem(new ItemStack(Items.BIRCH_SAPLING));
        if (!worker.civitasGoal.tryPendingReplant(level, town) || !level.getBlockState(birch).is(Blocks.BIRCH_SAPLING)
                || !level.getBlockState(oak).isAir() || !worker.getMainHandItem().isEmpty()
                || worker.countItem("minecraft:birch_sapling") != 0) throw new AssertionError("birch accounting");
        worker.addItem(new ItemStack(Items.OAK_SAPLING));
        worker.setMainHandItem(new ItemStack(Items.STONE_AXE));
        if (!worker.civitasGoal.tryPendingReplant(level, town) || !level.getBlockState(oak).is(Blocks.OAK_SAPLING)
                || !worker.getMainHandItem().is(Items.STONE_AXE) || worker.civitasGoal.tryPendingReplant(level, town))
            throw new AssertionError("oak accounting");
        for (BlockPos p : java.util.List.of(oak, birch)) {
            level.removeBlock(p, false);
            level.setBlockAndUpdate(p.below(), Blocks.STONE.defaultBlockState());
        }
        BlockPos wall = feet.east();
        for (int i = 0; i < 5; i++) level.setBlockAndUpdate(wall.above(i), Blocks.STONE.defaultBlockState());
        if (!CitizenBlocks.inReach(worker, wall.above(5))) throw new AssertionError("exposed wall side");
        if (CitizenBlocks.inReach(worker, wall.above(7))) throw new AssertionError("beyond reach");
        if (CitizenBlocks.inReach(worker, wall.east())) throw new AssertionError("through solid wall");
        for (int i = 0; i < 5; i++) level.removeBlock(wall.above(i), false);
    }
}
