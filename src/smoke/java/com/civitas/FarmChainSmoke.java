package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.town.*;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;

/** Start with a planted, unripe blueprint. No debug jobs, stock, or crop state edits. */
final class FarmChainSmoke {
    private final Set<BlockPos> plots = new HashSet<>(), mature = new HashSet<>(), replanted = new HashSet<>();
    private final CropBlock crop = (CropBlock) Blocks.WHEAT;
    private final FarmMarketSmoke meal = new FarmMarketSmoke();
    private BuildingInstance farm;
    private boolean assigned, boxed, carried, stored, restored;

    void setup(ServerLevel level, Town town, BuildingInstance building) {
        var modes = CivitasAiSavedData.getIfPresent(level.getServer());
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "expected NEW");
        farm = building;
        for (var step : farm.type().buildSteps(farm.level)) {
            if (!step.state().is(crop)) continue;
            var pos = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
            var state = level.getBlockState(pos);
            check(state.is(crop) && crop.getAge(state) == 0 && level.getBlockState(pos.below()).is(Blocks.FARMLAND),
                    "not a newly planted field " + pos);
            plots.add(pos);
        }
        check(plots.size() >= 16 && town.workers("civitas:farmer") == 0 && town.npcWorkers("civitas:builder") >= 2,
                "unexpected starting field or crew " + plots.size());
        check(TownStorage.containersOf(level, farm).stream().allMatch(c -> c.isEmpty())
                && TownStorage.warehouseContainers(level, town).stream().allMatch(c -> c.isEmpty()), "preloaded boxes");
        for (var person : town.aliveCitizens()) {
            var npc = TownManager.getCitizenPublic(level, person.entityId);
            check(npc.countItem(BakeryProduction.WHEAT) == 0 && npc.countItem(BakeryProduction.BREAD) == 0,
                    "starting food cargo");
        }
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(600, level.getServer());
    }

    String tick(ServerLevel level, Town town, int tick, FarmMarketSmoke.Place place, Consumer<String> log) throws IOException {
        check(level.getServer().tickRateManager().tickrate() == 20, "unexpected clock");
        for (var pos : plots) {
            var state = level.getBlockState(pos);
            if (!state.is(crop)) continue;
            if (crop.isMaxAge(state)) mature.add(pos);
            else if (crop.getAge(state) == 0 && mature.contains(pos)) replanted.add(pos);
        }
        if (!restored && mature.size() >= plots.size() * 3 / 4) {
            level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(3, level.getServer());
            restored = true;
            log.accept("CHAIN randomTickSpeed restored=3 mature=" + mature.size());
        }
        if (!assigned) {
            check(tick < 1200, "farm never staffed");
            if (town.workers("civitas:farmer") == 0) return null;
            check(town.npcWorkers("civitas:builder") > 0, "lost last builder");
            meal.setup(level, town, place, log, farm);
            assigned = true;
        }
        int bin = TownStorage.count(TownStorage.containersOf(level, farm), BakeryProduction.WHEAT);
        int stock = TownManager.warehouseCount(level, town, BakeryProduction.WHEAT);
        if (bin > 0) boxed = true;
        if (boxed && !stored) {
            for (var person : town.aliveCitizens()) {
                if ("civitas:hauler".equals(person.jobId)
                        && TownManager.getCitizenPublic(level, person.entityId).countItem(BakeryProduction.WHEAT) > 0)
                    carried = true;
            }
        }
        if (stock > 0 && !stored) {
            check(carried && replanted.size() >= 3 && TownManager.foodCount(level,town) == 0, "grain provenance");
            stored = true;
            log.accept("CHAIN warehouse=" + stock + " ready=0 replanted=" + replanted.size());
        }
        if (tick % 200 == 0) log.accept("CHAIN mature=" + mature.size() + " replanted=" + replanted.size()
                + " bin=" + bin + " warehouse=" + stock);
        String paid = meal.tick(level, town, tick, log);
        if (paid == null) return null;
        check(stored && restored && paid.startsWith("PASS FARM-MARKET STOP "), "incomplete food chain");
        return "PASS FARM-CHAIN RUN plots=" + plots.size() + " replanted=" + replanted.size() + " " + paid.substring(22);
    }

    private static void check(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }
}
