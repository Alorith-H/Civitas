package com.civitas.city;

import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

/** Deferred wall slices reopen; unreachable heads rotate then rise bottom-up. */
public final class WallRetrySmoke {
    private WallRetrySmoke() {
    }

    public static void run(ServerLevel level) {
        var house = new BuildingInstance(UUID.randomUUID(),
                ResourceLocation.parse("civitas:house"),
                0, 64, 0, 0, BuildingStatus.CONSTRUCTION);
        ConstructionManager.ensureTasks(house);
        if (!ConstructionManager.phaseHasWork(house)) {
            throw new AssertionError("house must open walls/foundation work");
        }
        String phase = null;
        for (BuildTask task : house.buildTasks) {
            if (!task.done && !task.steps.isEmpty()) {
                phase = task.phase;
                break;
            }
        }
        long now = 10_000L;
        for (BuildTask task : house.buildTasks) {
            if (phase.equals(task.phase) && !task.done && !task.steps.isEmpty()) {
                task.retryAfter = now + 800L;
            }
        }
        UUID worker = UUID.randomUUID();
        BuildTask claimed = ConstructionManager.claim(house, worker, now);
        if (claimed == null || claimed.retryAfter != 0) {
            throw new AssertionError("all-deferred phase must reopen the soonest slice");
        }

        // Two wall indices: higher Y first, then lower — rotate then sort.
        var plan = house.type().buildSteps(1);
        Integer low = null;
        Integer high = null;
        for (int i = 0; i < plan.size(); i++) {
            var step = plan.get(i);
            if (!step.state().is(Blocks.OAK_PLANKS) || step.y() < 2) {
                continue;
            }
            if (low == null || step.y() < plan.get(low).y()) {
                low = i;
            }
            if (high == null || step.y() > plan.get(high).y()) {
                high = i;
            }
        }
        if (low == null || high == null || low.equals(high)) {
            throw new AssertionError("need distinct plank heights");
        }
        BuildTask slice = new BuildTask();
        slice.phase = "walls";
        slice.steps.add(high);
        slice.steps.add(low);
        slice.claim = worker;
        slice.claimUntil = now + 400L;
        house.buildTasks.clear();
        house.buildTasks.add(slice);
        BlockPos head = com.civitas.town.TownStructures.targetFor(house, plan.get(high)).pos();
        ConstructionManager.noteUnreachable(house, head, worker, now);
        if (slice.steps.getFirst() != low) {
            throw new AssertionError("after nostand rotate, lower course must lead: " + slice.steps);
        }
        if (slice.retryAfter <= now) {
            throw new AssertionError("unreachable head must defer the slice");
        }
    }
}
