package com.civitas;

import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.extensions.IEntityExtension;

/** Observe one real seed transfer on an unassisted charter. Never move or supply items. */
final class FoundingSeedSmoke {
    private static final String SEEDS = "minecraft:wheat_seeds";
    private CitizenEntity carrier, grower;
    private int sent, picked, initial, remaining;

    private static boolean planted(ServerLevel level, CitizenEntity worker, BuildingInstance site) {
        var data = ((IEntityExtension) (net.minecraft.world.entity.Entity) worker).getPersistentData();
        long[] cells = data.getLongArray("civitas_seed_plot_" + site.id);
        if (cells.length != 3 || Arrays.stream(cells).distinct().count() != 3) return false;
        for (long packed : cells) {
            var soil = BlockPos.of(packed);
            if (!level.isLoaded(soil) || !level.getBlockState(soil).is(Blocks.FARMLAND)
                    || !level.getBlockState(soil.above()).is(Blocks.WHEAT)) return false;
        }
        return true;
    }

    String tick(ServerLevel level, Town town, BuildingInstance hall, String run, String world,
                int tick, int limit) throws IOException {
        if (world == null || tick > limit || town.foundingGrant >= 0 || town.citizenCount() != 3
                || !TownStorage.foundationDepot(level, hall))
            throw new AssertionError("seed handoff unavailable at " + tick + " sent=" + sent + " picked=" + picked);
        int boxed = TownStorage.count(TownStorage.siteContainers(level, hall), SEEDS);
        if (carrier == null) {
            if (tick < 20 || tick % 5 != 0 || boxed != 0) return null;
            var target = TownStructures.currentBuildTarget(hall);
            if (target == null || !("minecraft:poppy".equals(target.itemId())
                    || "minecraft:dandelion".equals(target.itemId()))) return null;
            CitizenEntity donor = null, owner = null;
            for (var record : town.aliveCitizens()) {
                if (!(level.getEntity(record.entityId) instanceof CitizenEntity worker)) return null;
                if ("civitas:hauler".equals(worker.jobId())) donor = worker;
                else if ("civitas:builder".equals(worker.jobId()) && worker.countItem(SEEDS) == 1
                        && planted(level, worker, hall)) owner = worker;
            }
            if (donor == null || owner == null || donor.countItem(SEEDS) < 2) return null;
            carrier = donor;
            grower = owner;
            initial = carrier.countItem(SEEDS);
            if (initial > 9) throw new AssertionError("requires a single batch");
            String mark = world + " " + town.id + " " + hall.id + " " + carrier.getUUID() + " "
                    + grower.getUUID() + " " + initial;
            Files.writeString(Path.of("seed-handoff-" + run + ".txt"), mark, StandardOpenOption.CREATE_NEW);
            Civitas.LOGGER.info("SEED trial {} step={}", mark, hall.placedSteps);
        }
        if (!carrier.isAlive() || !grower.isAlive() || !planted(level, grower, hall))
            throw new AssertionError("missing worker or crop");
        int from = carrier.countItem(SEEDS), to = grower.countItem(SEEDS);
        int batch = initial - 1;
        if (sent == 0 && from == 1 && boxed == batch && to == 1) sent = tick;
        if (sent > 0 && picked == 0 && from == 1 && boxed == 0 && to == batch + 1) {
            picked = tick;
            remaining = batch;
        }
        if (picked == 0) {
            if (to != 1 || from + boxed != batch + 1 || from != (sent == 0 ? batch + 1 : 1))
                throw new AssertionError("unexpected seed stock before pickup " + from + "/" + boxed + "/" + to);
        } else {
            if (from != 1 || boxed != 0 || to < 1 || to > remaining + 1 || to < remaining)
                throw new AssertionError("unexpected seed stock after pickup " + from + "/" + boxed + "/" + to);
            remaining = to - 1;
            if (remaining == 0) return "PASS SEED " + world + " " + run + " sent=" + sent + " picked=" + picked
                    + " fed=" + batch + " retained=1+1 stored=0 crops=3";
        }
        return null;
    }
}
