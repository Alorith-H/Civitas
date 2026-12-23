package com.civitas.entity;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;

import static com.civitas.entity.TravelProgress.Action.*;

public final class Regression {
    public static void main(String[] args) {
        if (!Regression.class.desiredAssertionStatus()) {
            throw new IllegalStateException("Enable assertions for regression checks");
        }
        travel();
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        cadence();
        crafting();
        smelting();
        com.civitas.client.VisualRegression.run();
        com.civitas.data.ConstructionRegression.run();
        com.civitas.town.StorageRegression.run();
        com.civitas.town.RampRegression.run();
        com.civitas.ai.mc.AiBridgeRegression.run();
        com.civitas.ai.mc.nav.McNavRegression.run();
        com.civitas.ai.mc.settle.McSettleRegression.run();
        com.civitas.ai.mc.supply.McSupplyRegression.run();
        com.civitas.ai.mc.build.McBuildRegression.run();
        com.civitas.ai.mc.need.McNeedRegression.run();
        com.civitas.ai.mc.NewTownRegression.run();
        com.civitas.town.EconomyBalanceRegression.run();
        com.civitas.town.CitizenHappinessRegression.run();
        com.civitas.town.CitizenMigrationRegression.run();
        com.civitas.town.TownChronicleRegression.run();
        com.civitas.town.CitizenRelationsRegression.run();
        com.civitas.town.CitizenGatheringRegression.run();
        com.civitas.town.TownDecreeRegression.run();
        com.civitas.town.TownRolesRegression.run();
        System.out.println("Civitas regression passed: travel, crafting, smelting, skins, construction, storage, ramps, cadence, ai bridge, nav, settle, supply, build, need, new town, economy balance, citizen happiness, citizen migration, town chronicle, citizen relations, citizen gathering, town decrees, town roles");
    }

    private static void cadence() {
        for (int period : new int[]{10, 20, 200}) {
            for (int parity = 0; parity <= 1; parity++) {
                int pulses = 0;
                for (int t = parity + 2; t <= 2000 + parity; t += 2)
                    if (CitizenGoal.crossed(t - 2, t, period)) pulses++;
                assert pulses == 2000 / period;
            }
            assert !CitizenGoal.crossed(-1, 200, period);
            assert !CitizenGoal.crossed(200, 200, period);
            assert !CitizenGoal.crossed(200, 1, period);
        }
    }

    private static void travel() {
        var progress = new TravelProgress();
        assert progress.sample(true, true) == CONTINUE;
        assert progress.sample(true, true) == SIDESTEP;
        assert progress.sample(true, true) == CONTINUE;
        assert progress.sample(true, true) == REPATH;
        assert progress.sample(true, true) == RETRY_TARGET;
        assert progress.stuckTicks() == 0;
        for (int i = 0; i < 20; i++) {
            assert progress.sample(true, false) != RETRY_TARGET;
        }
        progress.reset();
        progress.sample(true, true);
        assert progress.sample(false, true) == CONTINUE && progress.stuckTicks() == 0;
    }

    private static void crafting() {
        var full = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 9));
        assert !MaterialGatherer.craft(full, "minecraft:chest");
        assert !MaterialGatherer.craft(full, "minecraft:crafting_table");
        assert !MaterialGatherer.craft(full, "minecraft:stick");
        assert full.countItem(Items.OAK_PLANKS) == 9;

        var partial = new SimpleContainer(new ItemStack(Items.GLASS, 7), new ItemStack(Items.GLASS_PANE, 60));
        assert !MaterialGatherer.craft(partial, "minecraft:glass_pane");
        assert partial.countItem(Items.GLASS) == 7 && partial.countItem(Items.GLASS_PANE) == 60;

        var freed = new SimpleContainer(new ItemStack(Items.OAK_LOG));
        assert MaterialGatherer.craft(freed, "minecraft:oak_planks");
        assert freed.countItem(Items.OAK_PLANKS) == 4;
        assert MaterialGatherer.craft(freed, "minecraft:crafting_table");
        assert freed.countItem(Items.CRAFTING_TABLE) == 1;

        var nested = new SimpleContainer(2);
        nested.setItem(0, new ItemStack(Items.OAK_PLANKS, 4));
        assert !MaterialGatherer.craft(nested, "minecraft:oak_fence");
        assert nested.countItem(Items.OAK_PLANKS) == 4 && nested.countItem(Items.STICK) == 0;
        nested.setItem(0, new ItemStack(Items.OAK_PLANKS, 6));
        assert MaterialGatherer.craft(nested, "minecraft:oak_fence");
        assert nested.countItem(Items.OAK_FENCE) == 3 && nested.countItem(Items.STICK) == 2;

        // Renamed (reserved) materials are never used as ingredients, and nothing is consumed on failure.
        var reservedBag = new SimpleContainer(new ItemStack(Items.OAK_LOG), new ItemStack(Items.OAK_LOG));
        reservedBag.getItem(0).set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("reserved"));
        assert MaterialGatherer.craft(reservedBag, "minecraft:oak_planks");
        assert reservedBag.getItem(0).getCount() == 1; // reserved log untouched
        assert reservedBag.countItem(Items.OAK_PLANKS) == 4;
        assert MaterialGatherer.craft(reservedBag, "minecraft:oak_planks") == false;
        assert reservedBag.getItem(0).getCount() == 1;

        // Stone-family stairs are shaped from their own material, not from planks: a
        // house that needs cobblestone_stairs used to wait for 6 oak planks forever.
        var stone = new SimpleContainer(new ItemStack(Items.COBBLESTONE, 6));
        assert MaterialGatherer.craft(stone, "minecraft:cobblestone_stairs");
        assert stone.countItem(Items.COBBLESTONE_STAIRS) == 4 && stone.countItem(Items.COBBLESTONE) == 0;
        var stoneShort = new SimpleContainer(new ItemStack(Items.COBBLESTONE, 5));
        assert !MaterialGatherer.craft(stoneShort, "minecraft:cobblestone_stairs");
        assert stoneShort.countItem(Items.COBBLESTONE) == 5;
        assert MaterialGatherer.resolve("minecraft:cobblestone_stairs").itemId()
                .equals("minecraft:cobblestone");
        assert MaterialGatherer.craftIngredients("minecraft:cobblestone_stairs").getFirst().itemId()
                .equals("minecraft:cobblestone");
        assert MaterialGatherer.craftIngredients("minecraft:cobblestone_stairs").getFirst().count() == 6;
        assert MaterialGatherer.craftIngredients("minecraft:oak_stairs").getFirst().itemId()
                .equals("minecraft:oak_planks");
        assert com.civitas.town.SupplyRequest.kindForItem("minecraft:cobblestone_stairs")
                == com.civitas.town.SupplyRequest.Kind.MINE;
        assert com.civitas.town.SupplyRequest.kindForItem("minecraft:oak_stairs")
                == com.civitas.town.SupplyRequest.Kind.CHOP;
    }

    private static void smelting() {
        var bag = new SimpleContainer(new ItemStack(Items.SAND, 2), new ItemStack(Items.COAL, 2));
        assert !MaterialGatherer.smelt(bag, "minecraft:sand", "minecraft:glass");
        assert bag.countItem(Items.SAND) == 2 && bag.countItem(Items.COAL) == 2;
        bag.setItem(0, new ItemStack(Items.SAND));
        assert MaterialGatherer.smelt(bag, "minecraft:sand", "minecraft:glass");
        assert bag.countItem(Items.GLASS) == 1 && bag.countItem(Items.COAL) == 1;

        var shared = new SimpleContainer(new ItemStack(Items.OAK_LOG));
        assert !MaterialGatherer.smelt(shared, "minecraft:oak_log", "minecraft:charcoal");
        assert shared.countItem(Items.OAK_LOG) == 1;
    }
}
