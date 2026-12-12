package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;

/** Container-selection and single-source fetch rules. No ServerLevel or game world is needed. */
public final class StorageRegression {
    private StorageRegression() {
    }

    public static void run() {
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos sitePos = new BlockPos(2, 64, 2);
        BlockPos nearPos = new BlockPos(20, 64, 0);
        BlockPos farPos = new BlockPos(60, 64, 0);
        String planks = "minecraft:oak_planks";

        SimpleContainer siteStock = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 2));
        SimpleContainer nearStock = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 3));
        SimpleContainer farStock = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 4));
        var site = new TownStorage.ContainerSlot(sitePos, siteStock, true);
        var near = new TownStorage.ContainerSlot(nearPos, nearStock);
        var far = new TownStorage.ContainerSlot(farPos, farStock);

        // Replacing a chest at the same coordinates invalidates an in-flight pickup.
        var replacement = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 4));
        assert site.matches(siteStock);
        assert !site.matches(replacement) && !site.matches(null);
        var planner = new FetchPlanner();
        java.util.function.Supplier<List<TownStorage.ContainerSlot>> warehouses = () -> List.of(far, near);
        var local = planner.choose(site, () -> { throw new AssertionError("unnecessary warehouse scan"); },
                planks, origin, 0, pos -> pos);
        assert local.source() == site && local.stand().equals(sitePos);
        assert planner.choose(null, warehouses, planks, origin, 0, pos -> pos).source() == near;

        // A blocked route belongs to this worker and this specific container, not its coordinates.
        planner.defer(site, 10);
        assert planner.choose(site, warehouses, planks, origin, 11, pos -> pos.equals(nearPos) ? null : pos)
                .source() == far;
        assert new FetchPlanner().choose(site, warehouses, planks, origin, 11, pos -> pos).source() == site;
        var newChest = new TownStorage.ContainerSlot(sitePos, replacement, true);
        assert planner.choose(newChest, warehouses, planks, origin, 12, pos -> pos).source() == newChest;
        var blocked = planner.choose(site, warehouses, planks, origin, 209, pos -> {
            assert pos.equals(farPos);
            return null;
        });
        assert blocked.source() == null && blocked.stocked();
        assert planner.choose(site, warehouses, planks, origin, 210, pos -> pos).source() == site;
        assert !planner.choose(site, warehouses, "minecraft:glass", origin, 210, pos -> pos).stocked();
        assert siteStock.countItem(Items.OAK_PLANKS) == 2;

        // Preserve named materials while taking matching plain stacks from non-adjacent slots.
        var named = new ItemStack(Items.OAK_PLANKS, 4);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("reserved"));
        var mixed = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 2), named,
                new ItemStack(Items.OAK_PLANKS, 3));
        var plain = TownStorage.fetchFrom(mixed, planks, 7);
        assert plain.getCount() == 5 && !plain.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
        assert mixed.getItem(1).getCount() == 4 && mixed.countItem(Items.OAK_PLANKS) == 4;

        // A short source never borrows the remainder from another chest.
        SimpleContainer source = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 2));
        SimpleContainer other = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 5));
        ItemStack taken = TownStorage.fetchFrom(source, planks, 5);
        assert taken.getCount() == 2;
        assert TownStorage.count(List.of(source), planks) == 0;
        assert TownStorage.count(List.of(other), planks) == 5;

        // Once the original container is empty, a later fetch takes nothing at all.
        assert TownStorage.fetchFrom(source, planks, 1).isEmpty();
        assert TownStorage.count(List.of(other), planks) == 5;

        // The originally chosen container being empty is an empty fetch, not a fallback.
        SimpleContainer emptied = new SimpleContainer(1);
        assert TownStorage.fetchFrom(emptied, planks, 3).isEmpty();
        assert TownStorage.count(List.of(other), planks) == 5;

        // Reserved (renamed) materials are invisible to automation: never counted, fetched, extracted.
        ItemStack reserved = new ItemStack(Items.OAK_PLANKS, 4);
        reserved.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("reserved"));
        SimpleContainer reservedFirst = new SimpleContainer(reserved, new ItemStack(Items.OAK_PLANKS, 3));
        assert TownStorage.count(List.of(reservedFirst), planks) == 3;
        ItemStack plainFromMixed = TownStorage.fetchFrom(reservedFirst, planks, 3);
        assert plainFromMixed.getCount() == 3
                && !plainFromMixed.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
        assert reservedFirst.getItem(0).getCount() == 4;
        assert TownStorage.fetchFrom(reservedFirst, planks, 1).isEmpty();
        assert TownStorage.extract(List.of(reservedFirst), planks, 1).isEmpty();
        assert reservedFirst.getItem(0).getCount() == 4;

        // Pulling from a chest with a full backpack returns the remainder instead of deleting it.
        SimpleContainer sourceChest = new SimpleContainer(new ItemStack(Items.DIRT, 5));
        SimpleContainer fullBag = new SimpleContainer(1);
        fullBag.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
        ItemStack pulled = TownStorage.extract(List.of(sourceChest), "minecraft:dirt", 4);
        assert pulled.getCount() == 4;
        int fitLeftover = TownStorage.insertIntoInventory(fullBag, pulled);
        assert fitLeftover == 4;
        assert TownStorage.insert(List.of(sourceChest), pulled.copyWithCount(fitLeftover)) == 0;
        assert TownStorage.count(List.of(sourceChest), "minecraft:dirt") == 5;

        // Named and plain stacks never merge; the plain remainder still fills a free slot.
        SimpleContainer insertTarget = new SimpleContainer(2);
        insertTarget.setItem(0, reserved.copy());
        assert TownStorage.insert(List.of(insertTarget), new ItemStack(Items.OAK_PLANKS, 2)) == 0;
        assert insertTarget.countItem(Items.OAK_PLANKS) == 6;
        assert insertTarget.getItem(0).has(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
        assert !insertTarget.getItem(1).has(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
    }
}
