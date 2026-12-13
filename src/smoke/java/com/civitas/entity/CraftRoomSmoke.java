package com.civitas.entity;

import com.civitas.town.BuildingInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

public final class CraftRoomSmoke {
    public static void run(ServerLevel level, BuildingInstance site, CitizenEntity worker,
                           BlockPos box, Container chest) {
        var start = worker.position();
        var bag = worker.inventory();
        String stairs = "minecraft:cobblestone_stairs";
        var named = new ItemStack(Items.DIRT, 7);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Reserved"));
        worker.moveTo(box.getX() + 0.5, box.getY(), box.getZ() - 1.5, 0, 0);
        level.setBlockAndUpdate(box.east(), Blocks.CRAFTING_TABLE.defaultBlockState());
        for (int i = 0; i < bag.getContainerSize(); i++) bag.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        bag.setItem(1, named.copy());
        var spare = new ItemStack(Items.BIRCH_LOG, 12);
        bag.setItem(2, spare.copy());
        int before = worker.countItem("minecraft:cobblestone");
        for (int i = 1; i < chest.getContainerSize(); i++) chest.setItem(i, new ItemStack(Items.STONE, 64));
        if (MaterialGatherer.tryFieldCraft(worker, stairs) || worker.civitasGoal.makeInventoryRoom(level, site, stairs)
                || worker.countItem("minecraft:cobblestone") != before || !ItemStack.matches(named, bag.getItem(1))) {
            throw new AssertionError("full containers must preserve ingredients and named stack");
        }
        chest.removeItemNoUpdate(1);
        if (!worker.civitasGoal.makeInventoryRoom(level, site, stairs) || !bag.getItem(2).isEmpty()
                || !ItemStack.matches(named, bag.getItem(1)) || !ItemStack.matches(spare, chest.getItem(1)) || chest.getItem(0).getCount() != 8
                || !MaterialGatherer.tryFieldCraft(worker, stairs) || worker.countItem(stairs) != 4
                || worker.countItem("minecraft:cobblestone") != before - 6) {
            throw new AssertionError("keep reserved items, return one spare stack and craft 6 cobblestone into 4 stairs");
        }
        for (int i = 1; i < chest.getContainerSize(); i++) chest.removeItemNoUpdate(i);
        bag.clearContent();
        level.setBlockAndUpdate(box.west(), Blocks.FURNACE.defaultBlockState());
        String pot = "minecraft:flower_pot";
        bag.setItem(0, new ItemStack(Items.CLAY_BALL, 4));
        bag.setItem(1, new ItemStack(Items.COAL, 4));
        for (int i = 2; i < bag.getContainerSize(); i++) bag.setItem(i, new ItemStack(Items.STONE, 64));
        if (MaterialGatherer.advanceInventorySteps(worker, pot) != 0 || worker.countItem("minecraft:coal") != 4
                || worker.countItem("minecraft:clay_ball") != 4 || worker.countItem("minecraft:brick") != 0) {
            throw new AssertionError("full inventory must not consume fuel or clay");
        }
        bag.removeItemNoUpdate(2);
        for (int i = 1; i <= 3; i++) {
            if (MaterialGatherer.advanceInventorySteps(worker, pot) != 2 || worker.countItem("minecraft:brick") != i
                    || worker.countItem("minecraft:coal") != 4 - i || worker.countItem("minecraft:clay_ball") != 4 - i) {
                throw new AssertionError("one clay ball and one unit of fuel per smelt");
            }
        }
        if (MaterialGatherer.advanceInventorySteps(worker, pot) != 1 || worker.countItem(pot) != 1
                || worker.countItem("minecraft:brick") != 0) {
            throw new AssertionError("three bricks produce one flower pot");
        }
        bag.clearContent();
        level.removeBlock(box.west(), false);
        level.removeBlock(box.east(), false);
        worker.moveTo(start.x, start.y, start.z, 0, 0);
    }
}
