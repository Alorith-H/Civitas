package com.civitas;

import com.civitas.entity.CitizenEntity;
import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/** Observes the saved survival town. Only the r205-porch copy starts at the blocked entrance. */
final class DoubleHouseSmoke {
    private final Map<BlockPos, Block> porch = new HashMap<>();
    private boolean outside;
    private boolean inside;
    private boolean placed;

    // Integrated servers can run several movement ticks before the player joins.
    void beforeMove(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof CitizenEntity citizen
                && citizen.getStringUUID().equals("492ee4a5-fff2-4548-9a37-d5c23250e314")) {
            outside = citizen.getZ() >= 172 && citizen.countItem("minecraft:spruce_log") == 7;
            Civitas.LOGGER.info("Porch start {} logs={}", citizen.position(), citizen.countItem("minecraft:spruce_log"));
        }
    }

    private int sleepSamples;
    private boolean morningReady;
    private String initialAccounts;
    private java.util.List<BlockPos> assignedBeds;

    void checkFamily(ServerLevel level, Town town, com.civitas.town.BuildingInstance home,
                     int ticks, int duration, boolean observeNight) throws java.io.IOException {
        if (ticks % 10 != 0 && ticks <= duration) return;
        var records = town.aliveCitizens().stream().filter(c -> home.id.equals(c.homeId))
                .sorted(java.util.Comparator.comparing(c -> !c.entityId.equals(home.ownerId))).toList();
        if (!home.isOperational() || home.placedSteps != 394 || home.totalSteps != 394
                || !home.landPaid || home.history.stream().filter(h -> "completed".equals(h.event)).count() != 1
                || records.size() != 2 || town.occupants(home.id) != 2 || !home.ownerId.equals(records.getFirst().entityId)
                || !records.getLast().entityId.toString().equals("f5455cd2-4449-45d7-9493-af91d1ae8c45"))
            throw new AssertionError("double occupancy " + town.homeOccupancy() + " status=" + home.status);
        if (assignedBeds == null) {
            assignedBeds = home.type().buildSteps(home.level).stream().map(step -> TownStructures.targetFor(home,step))
                    .filter(c -> c != null && c.state().is(Blocks.RED_BED)
                            && c.state().getValue(net.minecraft.world.level.block.BedBlock.PART)
                            == net.minecraft.world.level.block.state.properties.BedPart.FOOT)
                    .map(c -> c.pos()).distinct().toList();
            if (assignedBeds.size() != 2) throw new AssertionError("bed plan " + assignedBeds);
            Civitas.LOGGER.info("Family owner={} beds={} dayTime={} accounts={} jobs={}",home.ownerId,assignedBeds,
                    level.getDayTime(),town.aliveCitizens().stream().map(c->c.savings).toList(),records.stream().map(c->c.jobId).toList());
        }
        String accounts = home.id + " " + home.ownerId + " " + town.treasuryYuan + " " + town.wageExpense + " "
                + town.aliveCitizens().stream().map(c -> c.entityId + "/" + c.homeId + "/" + c.tenure + "/" + c.savings)
                        .sorted().toList();
        var receipt = java.nio.file.Path.of("family-accounts.txt");
        if (initialAccounts == null) {
            if (java.nio.file.Files.exists(receipt)) initialAccounts = java.nio.file.Files.readString(receipt);
            else if (observeNight) initialAccounts = accounts;
            else throw new AssertionError("missing previous family accounts");
        }
        if (!accounts.equals(initialAccounts)) throw new AssertionError("family finances/registration changed " + accounts);
        boolean bothSleeping = true, bothReady = true;
        for (int i = 0; i < records.size(); i++) {
            var c = records.get(i);
            if (!(level.getEntity(c.entityId) instanceof CitizenEntity worker) || !home.id.equals(worker.homeId())
                    || !c.owns() || !"civitas:builder".equals(c.jobId) || !c.jobId.equals(worker.jobId())
                    || c.savings != worker.savings())
                throw new AssertionError("resident record mismatch " + c.entityId + " " + c.tenure + " " + c.jobId);
            var foot = assignedBeds.get(i);
            var bed = level.getBlockState(foot);
            if (!bed.is(Blocks.RED_BED)) throw new AssertionError("lost bed " + foot);
            if (worker.isSleeping() && (worker.getSleepingPos().filter(foot::equals).isEmpty()
                    || !bed.getValue(net.minecraft.world.level.block.BedBlock.OCCUPIED)))
                throw new AssertionError("wrong bed " + worker.getSleepingPos() + " expected " + foot);
            bothSleeping &= worker.isSleeping();
            // The saved hall is east of the house. Crossing just the gate isn't
            // enough: a worker can pivot back against the fence before landing.
            bothReady &= worker.getBlockX() >= 120 && !worker.isSleeping()
                    && !bed.getValue(net.minecraft.world.level.block.BedBlock.OCCUPIED)
                    && "待命".equals(worker.activity());
            if (ticks == 20 || ticks % 2000 == 0 || ticks > duration)
                Civitas.LOGGER.info("Family resident={} time={} pos={} sleep={} act={}",c.entityId,
                        level.getDayTime()%24000,worker.blockPosition(),worker.getSleepingPos(),worker.activity());
        }
        if (bothSleeping) {
            if (++sleepSamples == 6) Civitas.LOGGER.info("Family sleeping together on distinct beds {}",assignedBeds);
        } else if (sleepSamples < 6) sleepSamples = 0;
        if (sleepSamples >= 6 && bothReady && !com.civitas.ai.mc.need.McNeedWorld.night(level.getDayTime()) && !morningReady) {
            morningReady = true;
            Civitas.LOGGER.info("Family exited {}",records.stream().map(c -> level.getEntity(c.entityId).position()).toList());
            Civitas.LOGGER.info("Family awake, beds released, both builders available time={}",level.getDayTime());
        }
        if (ticks > duration) {
            if (observeNight && !morningReady) throw new AssertionError("pair night incomplete samples=" + sleepSamples);
            if (observeNight && !java.nio.file.Files.exists(receipt)) java.nio.file.Files.writeString(receipt,accounts);
            Civitas.LOGGER.info("Family accounts verified {}", accounts);
        }
    }

    void checkPorch(ServerLevel level, Town town, int ticks, int duration) {
        var house = town.buildingList().stream().filter(h -> h.typeId.getPath().equals("house_double"))
                .findFirst().orElseThrow();
        var worker = (CitizenEntity) level.getEntity(house.ownerId);
        if (worker == null) throw new AssertionError("missing builder");
        var cell = TownStructures.targetFor(house, house.type().buildSteps(house.level).get(276));
        int logs = worker.countItem("minecraft:spruce_log");
        if (ticks == 1) {
            if (!outside || !level.getBlockState(new BlockPos(103,69,172)).is(Blocks.DIRT_PATH))
                throw new AssertionError("expected original porch checkpoint " + worker.position());
            for (var pos : BlockPos.betweenClosed(new BlockPos(100,69,169), new BlockPos(110,73,172)))
                porch.put(pos.immutable(), level.getBlockState(pos).getBlock());
        }
        if (house.contains(worker.blockPosition()) && worker.getZ() < 169) inside = true;
        if (!placed && house.placedSteps > 276) {
            if (!inside || !level.getBlockState(cell.pos()).equals(cell.state()) || logs != 6)
                throw new AssertionError("porch crossing or log payment " + worker.position() + " stock=" + logs);
            placed = true;
            Civitas.LOGGER.info("Porch crossing verified at tick {} position={} logs=7->6",ticks,worker.position());
        }
        if (ticks > duration) {
            if (!placed) throw new AssertionError("stalled on path " + worker.position());
            porch.forEach((pos, block) -> {
                if (!level.getBlockState(pos).is(block)) throw new AssertionError("porch changed at " + pos);
            });
        }
    }
}
