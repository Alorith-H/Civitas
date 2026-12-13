package com.civitas.entity;

import com.civitas.town.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Exercise real collision shapes, a paid flight, worker handover and cleanup. */
public final class RampSmoke {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError("ramp: " + message);
    }
    private static void stand(CitizenEntity worker, BlockPos p) {
        worker.moveTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5, 0, 0);
    }

    public static void run(ServerLevel level, Town town, ServerPlayer player, BlockPos o) {
        BuildingInstance site = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:house"),
                o.getX(), o.getY(), o.getZ(), 0, BuildingStatus.CONSTRUCTION);
        town.buildings.put(site.id, site);
        List<BlockPos> fixture = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(o.offset(-10, 0, -10), o.offset(23, 0, 23))) {
            fixture.add(p.immutable());
            level.setBlock(p, Blocks.STONE.defaultBlockState(), 2);
        }
        for (var step : site.type().buildSteps(1)) {
            BlockPos deck = TownStructures.worldPos(site, step.x(), step.y(), step.z());
            if (deck.getY() != o.getY() + 5) continue;
            level.setBlock(deck, Blocks.STONE.defaultBlockState(), 2);
            fixture.add(deck);
        }
        var ramp = site.ramp;
        check(ramp.plan(level, town, site, site.corePos().above(6), o.above()), "no exterior flight");
        int cost = ramp.size();
        check(cost >= 3 && cost < 24, "unbounded cost");
        var first = CitizenEntity.create(level, town.id, "First", 0, "civitas:builder", null);
        var second = CitizenEntity.create(level, town.id, "Second", 0, "civitas:builder", null);
        BlockPos chest = o.offset(-7, 1, -7);
        level.setBlockAndUpdate(chest, Blocks.CHEST.defaultBlockState());
        SitePlots.rememberChest(site, chest);
        var stock = TownStorage.containerAt(level, chest);
        ItemStack named = new ItemStack(Items.OAK_PLANKS, 5);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Reserved"));
        stock.setItem(0, named);
        stock.setItem(1, new ItemStack(Items.OAK_PLANKS, cost + 4));
        stand(first, chest.east());
        var source = new RampSupply();
        long now = level.getGameTime();
        check(ramp.acquire(first.getUUID(), now), "initial lease");
        check(!ramp.acquire(second.getUUID(), now), "double lease");
        check(source.supply(level, town, site, second, p -> p).collected() == 0, "foreign pickup");
        for (int i = 0; i < first.inventory().getContainerSize(); i++)
            first.inventory().setItem(i, new ItemStack(Items.STONE, 64));
        check(source.supply(level, town, site, first, p -> p).issue() == WorkRamp.Issue.FULL, "full bag");
        first.inventory().clearContent();
        check(source.supply(level, town, site, first, p -> p).collected() == cost, "bill of materials");
        check(stock.getItem(0).getCount() == 5 && stock.getItem(1).getCount() == 4, "reserved or excess stock");
        first.setMainHandItem(new ItemStack(Items.STONE_AXE));
        stand(first, ramp.entry());
        check(first.civitasGoal.workRamp(level, town, site) && ramp.built() == 1, "first step");
        check(first.getMainHandItem().is(Items.STONE_AXE), "tool lost");
        site = BuildingInstance.load(site.save());
        town.buildings.put(site.id, site);
        ramp = site.ramp;
        check(ramp.built() == 1 && ramp.acquire(second.getUUID(), now), "handover after reload");
        second.addItem(first.removeItem(WorkRamp.MATERIAL, cost - 1));
        for (int i = 1; i < cost; i++) {
            stand(second, ramp.workStand());
            BlockPos p = ramp.next();
            check(second.civitasGoal.workRamp(level, town, site) && ramp.built() == i + 1, "tread " + i + " at " + p);
            check(level.getBlockState(p).is(Blocks.OAK_PLANKS), "missing tread");
        }
        check(ramp.ready() && second.countItem(WorkRamp.MATERIAL) == 0, "unpaid flight");
        check(level.getBlockState(ramp.landing().below()).is(Blocks.STONE), "deck overwritten");
        var waypoint = ramp.waypoint(level, ramp.entry(), ramp.landing());
        check(waypoint != null && waypoint.getY() > ramp.entry().getY()
                && level.getBlockState(waypoint.below()).is(Blocks.OAK_PLANKS), "ramp staging");
        var snapshot = TownManager.createSnapshot(player, town).getList("sites", 10).getCompound(0);
        check(snapshot.getInt("laid") == cost && snapshot.getInt("stairs") == cost
                && snapshot.getInt("boards") == 4, "site dashboard");
        site.status = BuildingStatus.COMPLETE;
        ramp.retire();
        BlockPos changed = ramp.next();
        level.setBlockAndUpdate(changed, Blocks.COBBLESTONE.defaultBlockState());
        for (int i = cost; i > 0; i--) {
            stand(second, ramp.workStand());
            BlockPos next = ramp.next();
            if (ramp.owns(next) && !CitizenBlocks.inReach(second, next)) {
                // The replaced top covers the crosspiece. Walk to a proven side stand.
                check(second.civitasGoal.workRamp(level, town, site) && ramp.built() == i, "blind removal");
                stand(second, ramp.entry());
                BlockPos side = second.civitasGoal.findReachStand(level, next, true);
                if (side == null) {
                    // An unspawned test citizen has no ticked ground navigation.
                    for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                        BlockPos test = new BlockPos(next.getX(), o.getY() + 1, next.getZ()).relative(dir);
                        if (level.isEmptyBlock(test) && CitizenBlocks.clearSight(level, test, next, second)) {
                            side = test;
                            break;
                        }
                    }
                }
                check(side != null && !side.below().equals(next), "no side access at " + next);
                stand(second, side);
            }
            check(second.civitasGoal.workRamp(level, town, site) && ramp.built() == i - 1,
                    "cleanup " + i + " pos=" + next + " feet=" + second.blockPosition()
                            + " issue=" + ramp.issue() + " activity=" + second.activity());
        }
        check(!ramp.active() && second.countItem(WorkRamp.MATERIAL) == cost - 1, "recovery balance");
        check(level.getBlockState(changed).is(Blocks.COBBLESTONE), "replacement removed");
        level.removeBlock(changed, false);
        stock.clearContent();
        level.removeBlock(chest, false);
        town.buildings.remove(site.id);
        for (BlockPos p : fixture) level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
    }
}
