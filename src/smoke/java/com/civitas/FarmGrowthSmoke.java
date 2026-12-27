package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;

/** Warehouse-supplied construction. No crops, finished farm, or initial wheat in the fixture. */
final class FarmGrowthSmoke {
    private static final int RATE = 120;
    private final boolean shortage = "farm-water".equals(System.getProperty("civitas.smokeScenario"));
    private volatile int reminders;
    private int waitSince;

    void chat(net.neoforged.neoforge.client.event.ClientChatReceivedEvent event) {
        String message = event.getMessage().getString();
        if (message.contains("镇长补给请求") && message.contains("water_bucket")) reminders++;
    }
    private final Set<BlockPos> plots = new LinkedHashSet<>();
    private final Set<BlockPos> mature = new LinkedHashSet<>();
    private final Set<BlockPos> replanted = new LinkedHashSet<>();
    private BuildingInstance farm;
    private int progress = -1, changedAt, firstComplete, initialBuckets, lastEmpty = -1;
    private long start;

    void setup(ServerLevel level, Town town, Consumer<String> log) {
        var server = level.getServer();
        var ai = CivitasAiSavedData.getIfPresent(server);
        if (ai == null || ai.townMode(town.id) != ControlMode.NEW || !CivitasAiRuntime.get(level).drivesThisLevel())
            throw new AssertionError("expected NEW control");
        var type = CivitasData.resolveBuilding(town, "farm");
        int x = town.center.getX() + 10, z = town.center.getZ() - 8;
        int y = TownStructures.terrainTop(level, x, z);
        farm = new BuildingInstance(UUID.randomUUID(), type.id(), x, y, z, 0, BuildingStatus.AWAITING_MATERIALS);
        farm.createdTick = level.getGameTime();
        farm.landPaid = true;
        var stock = TownStorage.warehouseContainers(level, town);
        for (var material : type.buildMaterials().entrySet()) {
            if (shortage && material.getKey().equals("minecraft:water_bucket")) continue;
            var id = ResourceLocation.parse(material.getKey());
            var item = BuiltInRegistries.ITEM.get(id);
            var stack = new ItemStack(item, material.getValue());
            if (stack.isEmpty() || TownStorage.insert(stock, stack) != 0)
                throw new AssertionError("warehouse supply " + material);
        }
        for (var step : type.buildSteps(1)) {
            if (step.state().is(Blocks.WHEAT)) plots.add(TownStructures.worldPos(farm, step.x(), step.y(), step.z()));
        }
        if (plots.size() != 56 || TownStorage.count(stock, "minecraft:wheat") != 0
                || TownStorage.count(stock, "minecraft:wheat_seeds") != 56)
            throw new AssertionError("farm baseline " + type.buildMaterials());
        initialBuckets = TownStorage.count(stock, "minecraft:water_bucket");
        if (initialBuckets != (shortage ? 0 : 14)) throw new AssertionError("initial bucket count");
        log.accept("GROWTH supplied warehouse only " + type.buildMaterials());
        farm.paidMaterials.putAll(type.buildMaterials());
        town.buildings.put(farm.id, farm);
        TownStructures.startConstruction(level, farm);
        if (farm.totalSteps != 952 || farm.placedSteps != 0) throw new AssertionError("construction baseline");
        server.tickRateManager().setTickRate(RATE);
        start = System.nanoTime();
    }

    void resume(ServerLevel level, Town town, Consumer<String> log) {
        if (town == null || shortage) throw new AssertionError("invalid construction restart");
        var farms = town.buildingList().stream().filter(b ->
                com.civitas.data.BuildingType.isKind(b.typeId, "farm")).toList();
        if (farms.size() != 1) throw new AssertionError("ambiguous farm");
        farm = farms.getFirst();
        if (farm.isOperational() || farm.totalSteps != 952 || farm.placedSteps <= 0)
            throw new AssertionError("not a pending farm");
        for (var step : farm.type().buildSteps(1)) {
            if (step.state().is(Blocks.WHEAT)) plots.add(TownStructures.worldPos(farm, step.x(), step.y(), step.z()));
        }
        initialBuckets = 14;
        log.accept("GROWTH resume " + farm.id + " step=" + farm.placedSteps + " no new supplies");
        level.getServer().tickRateManager().setTickRate(RATE);
        start = System.nanoTime();
    }

    String tick(ServerLevel level, Town town, int tick, Consumer<String> log) {
        if (level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) != 3
                || !level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT))
            throw new AssertionError("changed growth or daylight");
        if (progress != farm.placedSteps) {
            progress = farm.placedSteps;
            changedAt = tick;
        }
        if (shortage) {
            if (reminders > 1) throw new AssertionError("water request flood " + reminders);
            if (initialBuckets == 0 && reminders == 1) {
                var target = TownStructures.currentBuildTarget(farm);
                if (target == null || !target.state().is(Blocks.WATER) || level.getBlockState(target.pos()).is(Blocks.WATER))
                    throw new AssertionError("water placed without stock");
                if (waitSince == 0) waitSince = tick;
                if (tick - waitSince >= 200) {
                    if (TownStorage.insert(TownStorage.warehouseContainers(level, town),
                            new ItemStack(net.minecraft.world.item.Items.WATER_BUCKET)) != 0)
                        throw new AssertionError("water supply overflow");
                    initialBuckets = 1;
                    log.accept("GROWTH supplied one requested water bucket at " + tick);
                }
            }
            if (tick > 8000) throw new AssertionError("water timeout reminders=" + reminders);
        }
        if (tick % 50 == 0 && !farm.isOperational()) {
            var boxes = TownStorage.siteAndWarehouse(level, town, farm);
            int full = TownStorage.count(boxes, "minecraft:water_bucket");
            int empty = TownStorage.count(boxes, "minecraft:bucket");
            String spruce = "minecraft:spruce_log";
            int logs = TownStorage.count(boxes, spruce);
            for (var c : town.aliveCitizens()) if (level.getEntity(c.entityId) instanceof CitizenEntity e) {
                full += e.countItem("minecraft:water_bucket");
                empty += e.countItem("minecraft:bucket");
                logs += e.countItem(spruce);
            }
            if (tick % 500 == 0) {
                var steps = farm.type().buildSteps(farm.level);
                long posts = steps.subList(progress, steps.size()).stream()
                        .filter(step -> spruce.equals(step.requiredItem())).count();
                if (logs < posts || progress >= 850 && progress <= 890)
                    log.accept("GROWTH spruce stock+bags=" + logs + " remaining posts=" + posts + " step=" + progress);
            }
            if (full + empty != initialBuckets)
                throw new AssertionError("lost bucket at " + progress + " full=" + full + " empty=" + empty);
            if (lastEmpty != empty) log.accept("GROWTH water buckets=" + full + " returned=" + empty + " step=" + progress);
            lastEmpty = empty;
            if (shortage && empty == 1 && progress > 39) {
                var first = farm.type().buildSteps(1).stream().filter(step -> step.state().is(Blocks.WATER))
                        .findFirst().orElseThrow();
                var pos = TownStructures.worldPos(farm, first.x(), first.y(), first.z());
                if (!level.getFluidState(pos).isSource()) throw new AssertionError("no real water source");
                return "PASS FARM-WATER RUN tick=" + tick + " requests=" + reminders + " returned=" + empty;
            }
        }
        if (tick % 500 == 0) {
            var target = TownStructures.currentBuildTarget(farm);
            String item = target == null ? "minecraft:wheat" : target.itemId();
            log.accept("GROWTH tick=" + tick + " steps=" + progress + "/" + farm.totalSteps
                    + " time=" + level.getDayTime() % 24000 + " target=" + target
                    + " stock=" + TownStorage.count(TownStorage.warehouseContainers(level, town), item)
                    + " site=" + TownStorage.count(TownStorage.siteContainers(level, farm), item)
                    + (target == null ? "" : " block=" + level.getBlockState(target.pos()) + " below=" + level.getBlockState(target.pos().below())));
            for (var c : town.aliveCitizens()) if (level.getEntity(c.entityId) instanceof CitizenEntity e)
                log.accept("GROWTH " + c.jobId + " " + e.blockPosition() + " " + e.activity()
                        + " path=" + (e.getNavigation().getPath() == null ? "-" : e.getNavigation().getPath().getTarget())
                        + " held=" + e.countItem(item) + " seeds=" + e.countItem("minecraft:wheat_seeds"));
        }
        if (!farm.isOperational()) {
            if (tick - changedAt >= 16000 || tick >= 60000) throw new AssertionError("construction stopped " + progress);
            return null;
        }
        if (firstComplete == 0) {
            firstComplete = tick;
            if (lastEmpty < 2) throw new AssertionError("irrigation not paid");
            log.accept("GROWTH finished building at " + tick);
        }
        int present = 0;
        var crop = (CropBlock) Blocks.WHEAT;
        for (var p : plots) {
            var s = level.getBlockState(p);
            if (!s.is(crop)) continue;
            present++;
            if (crop.isMaxAge(s)) mature.add(p);
            if (crop.getAge(s) == 0 && mature.contains(p)) replanted.add(p);
        }
        if (tick % 100 == 0) {
            int stock = TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:wheat");
            if (tick % 1000 == 0) log.accept("GROWTH mature=" + mature.size() + " replanted="
                    + replanted.size() + " present=" + present + " wheat=" + stock);
            if (present == plots.size() && replanted.size() == plots.size() && stock >= plots.size())
                return "PASS FARM-GROWTH RUN tick=" + tick + " built=" + firstComplete + " replanted=" + present + " wheat=" + stock;
        }
        if (tick - firstComplete > 120000) throw new AssertionError("natural growth timeout " + replanted.size());
        return null;
    }

    void restore(ServerLevel level, int ticks) {
        level.getServer().tickRateManager().setTickRate(20);
        Civitas.LOGGER.info("TEST RATE target={} actual={} restored={}", RATE, (ticks - 20) * 1e9 / (System.nanoTime() - start),
                level.getServer().tickRateManager().tickrate());
    }
}
