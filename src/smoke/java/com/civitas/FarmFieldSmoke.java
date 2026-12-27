package com.civitas;

import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;

/** Start at harvest time. After setup the probe only observes production. */
final class FarmFieldSmoke {
    private final CropBlock wheat = (CropBlock) Blocks.WHEAT;
    private final Set<BlockPos> plots = new LinkedHashSet<>();
    private final Set<BlockPos> pending = new LinkedHashSet<>();
    private int completeSince;
    private int lastCount = -1;

    void setup(ServerLevel level, Town town, BuildingInstance farm) {
        for (var step : farm.type().buildSteps(farm.level)) {
            if (!step.state().is(wheat)) continue;
            BlockPos pos = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
            if (!plots.add(pos) || !level.getBlockState(pos).is(wheat)
                    || !level.getBlockState(pos.below()).is(Blocks.FARMLAND)) {
                throw new AssertionError("invalid plot " + pos);
            }
            level.setBlockAndUpdate(pos, wheat.getStateForAge(7));
        }
        if (plots.size() != 56 || TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:wheat") != 0)
            throw new AssertionError("unexpected field baseline " + plots.size());
        pending.addAll(plots);
    }

    String tick(ServerLevel level, Town town, int tick, Consumer<String> log) {
        if (level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) != 3
                || !level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)
                || level.getServer().tickRateManager().tickrate() != 20)
            throw new AssertionError("unexpected field clock");
        int missing = 0;
        for (BlockPos pos : plots) {
            var state = level.getBlockState(pos);
            if (!state.is(wheat) || !level.getBlockState(pos.below()).is(Blocks.FARMLAND)) missing++;
            else if (wheat.getAge(state) == 0) pending.remove(pos);
        }
        int stored = TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:wheat");
        String counts = "pending=" + pending.size() + " missing=" + missing + " stored=" + stored;
        if (tick % 200 == 0 || lastCount != pending.size()) {
            lastCount = pending.size();
            log.accept("FIELD " + tick + " " + counts + (pending.size() <= 3 ? " remaining=" + pending : ""));
            if (tick % 200 == 0) for (var c : town.aliveCitizens()) {
                if (level.getEntity(c.entityId) instanceof CitizenEntity e)
                    log.accept(c.jobId + " " + e.blockPosition() + " " + e.activity() + " wheat="
                            + e.countItem("minecraft:wheat") + " seed=" + e.countItem("minecraft:wheat_seeds"));
            }
        }
        if (pending.isEmpty() && missing == 0 && stored >= plots.size()) {
            if (completeSince == 0) completeSince = tick;
            if (tick - completeSince >= 100) return "PASS FARM-FIELD RUN tick=" + tick + " plots=" + plots.size() + " " + counts;
        } else completeSince = 0;
        if (tick >= 5200) throw new AssertionError("field timeout " + counts + " " + pending);
        return null;
    }
}
