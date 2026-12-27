package com.civitas;

import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Reproduce the last two wheat cells of a row without filling workers' inventories. */
final class FarmSeedsSmoke {
    private static final String SEEDS = "minecraft:wheat_seeds";
    private static final int START = 457;
    private BuildingInstance site;
    private Container stock;
    private final BlockPos[] cells = new BlockPos[2];
    private boolean carried, delivered, building;
    private long start;

    void setup(ServerLevel level, Town town) {
        var type = CivitasData.resolveBuilding(town, "farm");
        int x = town.center.getX() + 10, z = town.center.getZ() - 8;
        site = new BuildingInstance(UUID.randomUUID(), type.id(), x, TownStructures.terrainTop(level, x, z), z,
                0, BuildingStatus.AWAITING_MATERIALS);
        site.createdTick = level.getGameTime();
        town.buildings.put(site.id, site);
        TownStructures.startConstruction(level, site);
        var plan = type.buildSteps(1);
        for (int i = 0; i < START; i++) {
            var t = TownStructures.targetFor(site, plan.get(i));
            if (t != null) TownStructures.applyPlacedTarget(level, t);
        }
        site.placedSteps = START;
        for (int i = 0; i < cells.length; i++) {
            var t = TownStructures.targetFor(site, plan.get(START + i));
            if (t == null || !SEEDS.equals(t.itemId()) || !level.isEmptyBlock(t.pos())
                    || !level.getBlockState(t.pos().below()).is(Blocks.FARMLAND))
                throw new AssertionError("invalid seed checkpoint " + t);
            cells[i] = t.pos();
        }
        var out = TownStructures.doorFacing(site.facing);
        var gate = SitePlots.outsideEntrance(site);
        BlockPos drop = gate.relative(out.getClockWise());
        drop = new BlockPos(drop.getX(), site.originY + 1, drop.getZ());
        var source = drop.relative(out, 4);
        for (var p : List.of(drop, source)) {
            if (site.contains(p) || !level.isEmptyBlock(p)) throw new AssertionError("blocked fixture chest " + p);
            SitePlots.placeChestBlock(level, p, out);
        }
        SitePlots.rememberChest(site, drop);
        stock = (Container) level.getBlockEntity(source);
        if (stock == null || TownStorage.siteContainer(level, site) == null
                || TownStorage.insert(List.of(stock), new ItemStack(Items.WHEAT_SEEDS, 2)) != 0)
            throw new AssertionError("missing seed supply");
        start = System.nanoTime();
    }

    String tick(ServerLevel level, Town town, int tick, Consumer<String> log) {
        if (level.getServer().tickRateManager().tickrate() != 20) throw new AssertionError("expected normal tick rate");
        int source = TownStorage.count(List.of(stock), SEEDS);
        int depot = TownStorage.count(TownStorage.siteContainers(level, site), SEEDS);
        int bag = 0, planted = 0;
        for (var p : cells) if (level.getBlockState(p).is(Blocks.WHEAT)) planted++;
        for (var c : town.aliveCitizens()) if (level.getEntity(c.entityId) instanceof CitizenEntity e) {
            int n = e.countItem(SEEDS);
            bag += n;
            carried |= n > 0 && c.jobId.equals("civitas:hauler");
            building |= n > 0 && c.jobId.equals("civitas:builder");
            if (tick % 200 == 0) log.accept("SEED " + c.jobId + " " + e.blockPosition() + " " + e.activity() + " x" + n);
        }
        delivered |= depot > 0;
        String state = "step=" + site.placedSteps + " supply=" + source + " site=" + depot + " bags=" + bag + " planted=" + planted;
        if (tick % 100 == 0) log.accept("SEED " + state);
        if (source + depot + bag + planted != 2) throw new AssertionError("seed conservation " + state);
        if (planted == 2 && site.placedSteps >= START + 2 && carried && delivered && building) {
            Civitas.LOGGER.info("TEST RATE target=20 actual={} restored=20.0", (tick - 20) * 1e9 / (System.nanoTime() - start));
            return "PASS FARM-SEEDS RUN tick=" + tick + " " + state;
        }
        if (tick > 2400) throw new AssertionError("seed handover " + state + " carried=" + carried
                + " delivered=" + delivered + " builder=" + building);
        return null;
    }
}
