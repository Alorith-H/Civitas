package com.civitas.city;

import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ConstructionManager {
    private ConstructionManager() {
    }

    public static void startConstruction(ServerLevel level, Town town, BuildingInstance building) {
        if (level == null || building == null) {
            return;
        }
        BuildingLifecycleManager.recordHistory(building, "construction_start", building.typeId.toString());
        TownStructures.startConstruction(level, building);
        ensureTasks(building);
        DistrictManager.assignBuilding(town, building);
    }

    public static void startUpgrade(ServerLevel level, Town town, BuildingInstance building, int targetLevel) {
        if (level == null || building == null || targetLevel <= building.level) {
            return;
        }
        BuildingLifecycleManager.recordHistory(building, "upgrade_start", "level " + targetLevel);
        BuildingLifecycleManager.transition(building, BuildingStatus.UPGRADING);
        TownStructures.startUpgrade(level, building, targetLevel);
        ensureTasks(building);
        DistrictManager.assignBuilding(town, building);
    }

    public static Map<String, Integer> materialShortfall(Town town, BuildingInstance building) {
        Map<String, Integer> shortfall = new LinkedHashMap<>();
        if (town == null || building == null) {
            return shortfall;
        }
        BuildingType type = building.type();
        if (type == null) {
            return shortfall;
        }
        Map<String, Integer> required = new LinkedHashMap<>(type.buildMaterials());
        for (Map.Entry<String, Integer> entry : required.entrySet()) {
            String item = entry.getKey();
            int need = entry.getValue();
            int have = town.stockCount(item);
            have += building.buffer.getOrDefault(item, 0);
            have += building.paidMaterials.getOrDefault(item, 0);
            int lacking = need - have;
            if (lacking > 0) {
                shortfall.put(item, lacking);
            }
        }
        return shortfall;
    }

    public static boolean materialsReady(Town town, BuildingInstance building) {
        return materialShortfall(town, building).isEmpty();
    }

    private static final List<String> PHASES = List.of("foundation", "walls", "roof", "interior", "decor");

    /** Split the current blueprint into non-overlapping slices. Safe to call again. */
    public static void ensureTasks(BuildingInstance building) {
        if (building == null || building.type() == null) {
            return;
        }
        if (!building.buildTasks.isEmpty()) {
            boolean open = false;
            for (BuildTask task : building.buildTasks) {
                if (!task.done && !task.steps.isEmpty()) {
                    open = true;
                    break;
                }
            }
            if (open) {
                return;
            }
            building.buildTasks.clear();
        }
        BuildingType type = building.type();
        int view = building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0
                ? building.upgradeTarget : Math.max(1, building.level);
        List<BuildingType.BuildStep> steps = type.buildSteps(view);
        Map<String, BuildTask> buckets = new LinkedHashMap<>();
        for (int i = 0; i < steps.size(); i++) {
            BuildingType.BuildStep step = steps.get(i);
            if (step.state().isAir()) {
                continue;
            }
            if (building.status == BuildingStatus.UPGRADING) {
                BlockState now = type.stateAt(Math.max(1, building.level), step.x(), step.y(), step.z());
                if (now.getBlock() == step.state().getBlock()) {
                    continue;
                }
            }
            String phase = phaseOf(step);
            int regionX = Math.floorDiv(step.x(), 4);
            int regionZ = Math.floorDiv(step.z(), 4);
            String key = phase + ":" + regionX + ":" + regionZ;
            BuildTask task = buckets.computeIfAbsent(key, ignored -> {
                BuildTask created = new BuildTask();
                created.phase = phase;
                return created;
            });
            task.steps.add(i);
        }
        for (String phase : PHASES) {
            for (BuildTask task : buckets.values()) {
                if (phase.equals(task.phase) && !task.steps.isEmpty()) {
                    building.buildTasks.add(task);
                }
            }
        }
        building.totalSteps = 0;
        for (BuildTask task : building.buildTasks) {
            building.totalSteps += task.steps.size();
        }
    }

    public static BuildTask claim(BuildingInstance building, UUID citizenId, long now) {
        if (building == null || citizenId == null) {
            return null;
        }
        ensureTasks(building);
        String phase = openPhase(building);
        if (phase == null) {
            return null;
        }
        BuildTask mine = null;
        for (BuildTask task : building.buildTasks) {
            if (task.done || !phase.equals(task.phase)) {
                continue;
            }
            if (citizenId.equals(task.claim) && task.claimUntil > now) {
                mine = task;
                break;
            }
        }
        if (mine == null) {
            for (BuildTask task : building.buildTasks) {
                if (task.done || !phase.equals(task.phase)) {
                    continue;
                }
                if (task.claim != null && task.claimUntil > now && !task.claim.equals(citizenId)) {
                    continue;
                }
                mine = task;
                break;
            }
        }
        if (mine == null) {
            return null;
        }
        mine.claim = citizenId;
        mine.claimUntil = now + 400L;
        return mine;
    }

    /** True while this exact cell is still an unfinished step. Stable across ticks. */
    public static boolean stillOpen(ServerLevel level, BuildingInstance building, BlockPos pos) {
        if (building == null || pos == null || building.type() == null) {
            return false;
        }
        if (building.buildTasks.isEmpty()) {
            TownStructures.BuildTarget current = TownStructures.currentBuildTarget(building);
            return current != null && current.pos().equals(pos);
        }
        int view = building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0
                ? building.upgradeTarget : Math.max(1, building.level);
        java.util.List<BuildingType.BuildStep> steps = building.type().buildSteps(view);
        for (BuildTask task : building.buildTasks) {
            if (task.done) {
                continue;
            }
            for (int index : task.steps) {
                if (index < 0 || index >= steps.size()) {
                    continue;
                }
                BlockPos stepPos = TownStructures.worldPos(building, steps.get(index).x(),
                        steps.get(index).y(), steps.get(index).z());
                if (stepPos.equals(pos)) {
                    BlockState existing = level.getBlockState(pos);
                    return !TownStructures.equivalent(existing, TownStructures.targetFor(building, steps.get(index)).state());
                }
            }
        }
        return false;
    }

    public static TownStructures.BuildTarget nextOpen(ServerLevel level, BuildingInstance building, BuildTask task) {
        if (building == null || task == null || building.type() == null) {
            return null;
        }
        int view = building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0
                ? building.upgradeTarget : Math.max(1, building.level);
        List<BuildingType.BuildStep> steps = building.type().buildSteps(view);
        var iterator = task.steps.iterator();
        while (iterator.hasNext()) {
            int index = iterator.next();
            if (index < 0 || index >= steps.size()) {
                iterator.remove();
                continue;
            }
            TownStructures.BuildTarget target = TownStructures.targetFor(building, steps.get(index));
            BlockState existing = level.getBlockState(target.pos());
            if (TownStructures.equivalent(existing, target.state())) {
                iterator.remove();
                building.placedSteps++;
                continue;
            }
            return target;
        }
        task.done = true;
        task.claim = null;
        return null;
    }

    public static boolean completeAt(ServerLevel level, BuildingInstance building, BlockPos pos) {
        if (building == null || pos == null) {
            return false;
        }
        int view = building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0
                ? building.upgradeTarget : Math.max(1, building.level);
        BuildingType type = building.type();
        if (type == null) {
            return false;
        }
        List<BuildingType.BuildStep> steps = type.buildSteps(view);
        boolean allDone = true;
        for (BuildTask task : building.buildTasks) {
            var iterator = task.steps.iterator();
            while (iterator.hasNext()) {
                int index = iterator.next();
                if (index < 0 || index >= steps.size()) {
                    iterator.remove();
                    continue;
                }
                BlockPos stepPos = TownStructures.worldPos(building, steps.get(index).x(),
                        steps.get(index).y(), steps.get(index).z());
                if (stepPos.equals(pos)) {
                    iterator.remove();
                    building.placedSteps++;
                }
            }
            if (task.steps.isEmpty()) {
                task.done = true;
                task.claim = null;
            }
            if (!task.done) {
                allDone = false;
            }
        }
        if (building.buildTasks.isEmpty()) {
            return false;
        }
        return allDone;
    }

    public static String statusLine(Town town, BuildingInstance building) {
        if (building == null || building.buildTasks.isEmpty()) {
            return "";
        }
        int left = 0;
        int total = Math.max(1, building.totalSteps);
        Map<String, Integer> busy = new LinkedHashMap<>();
        for (BuildTask task : building.buildTasks) {
            left += task.steps.size();
            if (!task.done && task.claim != null && task.claimUntil > 0) {
                String name = "市民";
                if (town != null) {
                    for (CitizenRecord record : town.citizens.values()) {
                        if (task.claim.equals(record.entityId)) {
                            name = record.name == null ? name : record.name;
                            break;
                        }
                    }
                }
                busy.merge(name, 1, Integer::sum);
            }
        }
        int done = Math.max(0, total - left);
        int percent = (int) Math.round(100.0D * done / total);
        String phase = openPhase(building);
        StringBuilder workers = new StringBuilder();
        busy.forEach((name, count) -> {
            if (!workers.isEmpty()) {
                workers.append("、");
            }
            workers.append(name).append(count > 1 ? "×" + count : "");
        });
        return "进度 " + percent + "%，工序 " + (phase == null ? "收尾" : phaseName(phase))
                + (workers.isEmpty() ? "，暂无人认领" : "，" + workers + " 在做");
    }

    private static String openPhase(BuildingInstance building) {
        for (String phase : PHASES) {
            for (BuildTask task : building.buildTasks) {
                if (!task.done && phase.equals(task.phase) && !task.steps.isEmpty()) {
                    return phase;
                }
            }
        }
        return null;
    }

    private static String phaseOf(BuildingType.BuildStep step) {
        BlockState state = step.state();
        String name = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        if (state.is(Blocks.LANTERN) || state.is(Blocks.TORCH) || state.is(Blocks.SOUL_LANTERN)
                || name.contains("carpet") || name.contains("flower_pot") || name.contains("banner")) {
            return "decor";
        }
        if (step.door() || name.contains("bed") || name.contains("chest") || name.contains("barrel")
                || name.contains("furnace") || name.contains("crafting_table") || name.contains("lectern")
                || name.contains("anvil") || name.contains("ladder") || name.contains("sign")) {
            return "interior";
        }
        if ((name.contains("stairs") || name.contains("slab")) && step.y() >= 3) {
            return "roof";
        }
        if (step.y() == 0) {
            return "foundation";
        }
        return "walls";
    }

    private static String phaseName(String phase) {
        return switch (phase) {
            case "foundation" -> "地基";
            case "walls" -> "墙体";
            case "roof" -> "屋顶";
            case "interior" -> "内部";
            case "decor" -> "装饰";
            default -> phase;
        };
    }
}