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
    // Integrated servers can run several movement ticks before the player joins.
    void beforeMove(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof CitizenEntity citizen
                && citizen.getStringUUID().equals("492ee4a5-fff2-4548-9a37-d5c23250e314")) {
            outside = citizen.getZ() >= 172 && citizen.countItem("minecraft:spruce_log") == 7;
            Civitas.LOGGER.info("Porch start {} logs={}", citizen.position(), citizen.countItem("minecraft:spruce_log"));
        }
    }

    private boolean placed;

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
