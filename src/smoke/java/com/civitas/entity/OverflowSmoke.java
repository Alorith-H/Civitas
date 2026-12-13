package com.civitas.entity;

import com.civitas.town.BuildingInstance;
import com.civitas.town.FetchPlanner;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

public final class OverflowSmoke {
    public static void run(ServerLevel level, Town town, BuildingInstance site, CitizenEntity worker,
                           BlockPos box, Container chest) {
        var start = worker.position();
        worker.moveTo(box.getX() + 0.5, box.getY(), box.getZ() - 2.5, 0, 0);
        var bag = worker.inventory();
        for (int i = 0; i < bag.getContainerSize(); i++) bag.setItem(i, new ItemStack(Items.STONE, 64));
        bag.setItem(0, new ItemStack(Items.CHEST, 2));
        for (int i = 1; i < chest.getContainerSize(); i++) chest.setItem(i, new ItemStack(Items.STONE, 64));
        worker.setMainHandItem(new ItemStack(Items.STONE_PICKAXE));
        level.setBlockAndUpdate(box.east(), Blocks.BARREL.defaultBlockState());
        var barrel = TownStorage.containerAt(level, box.east());
        barrel.setItem(0, new ItemStack(Items.CLAY, 15));
        String clay = "minecraft:clay";
        if (!worker.civitasGoal.makeInventoryRoom(level, site, clay)
                || worker.countItem("minecraft:chest") != 1 || !worker.getMainHandItem().is(Items.STONE_PICKAXE))
            throw new AssertionError("overflow placement must pay one chest and keep the tool");
        var slots = TownStorage.siteSlots(level, site);
        if (slots.size() != 2 || TownStorage.countSite(level, site, clay) != 0)
            throw new AssertionError("unmarked neighbor counted as storage");
        var extra = slots.getLast();
        if (!worker.civitasGoal.makeInventoryRoom(level, site, clay)
                || extra.container().countItem(Items.CHEST) != 1 || barrel.countItem(Items.CHEST) != 0)
            throw new AssertionError("overflow deposit");
        extra.container().setItem(1, new ItemStack(Items.CLAY, 6));
        var planner = new FetchPlanner();
        var pickup = planner.choose(level, town, site, clay, worker.blockPosition(), pos -> pos);
        if (!extra.equals(pickup.source()) || !extra.pos().equals(pickup.stand())
                || TownStorage.countSite(level, site, clay) != 6) throw new AssertionError("overflow-only pickup");
        chest.setItem(1, new ItemStack(Items.CLAY, 2));
        var rerouted = planner.choose(level, town, site, clay, worker.blockPosition(),
                pos -> pos.equals(box) ? null : pos);
        if (!extra.equals(rerouted.source())) throw new AssertionError("blocked primary fallback");
        extra.container().clearContent();
        level.removeBlock(extra.pos(), false);
        level.setBlockAndUpdate(extra.pos(), Blocks.CHEST.defaultBlockState());
        if (TownStorage.currentSiteSlot(level, site, extra) || TownStorage.siteSlots(level, site).size() != 1
                || barrel.countItem(Items.CLAY) != 15) throw new AssertionError("replacement or barrel adopted");
        barrel.clearContent();
        level.removeBlock(box.east(), false);
        level.removeBlock(extra.pos(), false);
        for (int i = 1; i < chest.getContainerSize(); i++) chest.removeItemNoUpdate(i);
        bag.clearContent();
        worker.setMainHandItem(ItemStack.EMPTY);
        worker.moveTo(start.x, start.y, start.z, 0, 0);
    }
}
