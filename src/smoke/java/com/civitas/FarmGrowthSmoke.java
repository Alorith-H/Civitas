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
    private final boolean supplyPlanks = Boolean.getBoolean("civitas.supplyHoePlanks");
    private volatile int reminders, hoeRequests;
    private int hoeRequestedAt, suppliedPlanks;
    private boolean craftedHoe;
    private int waitSince;

    void chat(net.neoforged.neoforge.client.event.ClientChatReceivedEvent event) {
        String message = event.getMessage().getString();
        if (message.contains("镇长补给请求") && message.contains("water_bucket")) reminders++;
        if (message.contains("镇长补给请求") && message.contains("农场")
                && message.contains("wooden_hoe×1") && message.contains("任意木板×4")) hoeRequests++;
    }
    private final Set<BlockPos> plots = new LinkedHashSet<>();
    private final Set<BlockPos> mature = new LinkedHashSet<>();
    private final Set<BlockPos> replanted = new LinkedHashSet<>();
    private BuildingInstance farm;
    private int progress = -1, changedAt, firstComplete, initialBuckets, lastEmpty = -1;
    private long start;
    private final boolean reload = Boolean.getBoolean("civitas.growthReload");
    private final FarmMarketSmoke meal = "farm-market".equals(System.getProperty("civitas.smokeScenario"))
            ? new FarmMarketSmoke() : null;
    private final boolean harvest = Boolean.getBoolean("civitas.continueHarvest");
    private int initialWheat;
    private int roofDirt = -1, restartWheat, stalledSince, lastStock;
    private String restartState;
    private boolean crewChecked;

    private int heldAndStored(ServerLevel level, Town town, String item) {
        int total = TownStorage.count(TownStorage.siteAndWarehouse(level, town, farm), item);
        for (var c : town.aliveCitizens()) if (level.getEntity(c.entityId) instanceof CitizenEntity e)
            total += e.countItem(item);
        return total;
    }

    private void checkHoeSupply(ServerLevel level, Town town, int tick, Consumer<String> log) {
        if (!supplyPlanks || craftedHoe) return;
        if (hoeRequests > 1) throw new AssertionError("duplicate hoe request after supply");
        if (hoeRequests == 0) return;
        if (hoeRequestedAt == 0) hoeRequestedAt = tick;
        if (suppliedPlanks == 0) {
            if (tick - hoeRequestedAt < 200) return;
            if (heldAndStored(level, town, "minecraft:wooden_hoe") != 0
                    || heldAndStored(level, town, "minecraft:stick") != 0
                    || heldAndStored(level, town, "minecraft:spruce_planks") != 0)
                throw new AssertionError("unexpected initial tool supplies");
            if (TownStorage.insert(TownStorage.warehouseContainers(level, town),
                    new ItemStack(net.minecraft.world.item.Items.SPRUCE_PLANKS, 4)) != 0)
                throw new AssertionError("requested planks overflow");
            suppliedPlanks = 4;
            log.accept("GROWTH mayor fixture supplied 4 requested spruce planks at " + tick);
        }
        if (tick % 20 != 0) return;
        int hoes = heldAndStored(level, town, "minecraft:wooden_hoe");
        if (hoes == 1) {
            int planks = heldAndStored(level, town, "minecraft:spruce_planks");
            int sticks = heldAndStored(level, town, "minecraft:stick");
            if (planks != 0 || sticks != 2) throw new AssertionError("wrong hoe cost " + planks + "/" + sticks);
            craftedHoe = true;
            log.accept("GROWTH crafted hoe=1 sticks=2 planks=0 requests=" + hoeRequests);
        } else if (hoes > 1 || tick - hoeRequestedAt >= 4800) {
            throw new AssertionError("hoe production stalled or duplicated count=" + hoes);
        }
    }

    private String identity(ServerLevel level, Town town) {
        if (!farm.isOperational() || farm.placedSteps != 952 || farm.totalSteps != 952 || farm.hasSiteChest
                || com.civitas.ai.mc.NewTownAccessSavedData.get(level.getServer()).find(farm.id) != null
                || town.npcWorkers("civitas:farmer") != 1 || town.npcWorkers("civitas:builder") != 1
                || town.npcWorkers("civitas:hauler") != 1 || heldAndStored(level, town, "minecraft:bucket") != 14)
            throw new AssertionError("farm state or crew changed");
        for (var c : town.aliveCitizens()) {
            if (!(level.getEntity(c.entityId) instanceof CitizenEntity e) || !c.jobId.equals(e.jobId()))
                throw new AssertionError("missing worker or inconsistent job " + c.entityId);
        }
        int water = 0;
        for (var step : farm.type().buildSteps(farm.level)) {
            if (!step.state().is(Blocks.WATER)) continue;
            var pos = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
            if (!level.getBlockState(pos).is(Blocks.WATER) || !level.getFluidState(pos).isSource())
                throw new AssertionError("missing water at " + pos);
            water++;
        }
        if (water != 14 || plots.size() != 56) throw new AssertionError("farm layout changed");
        for (var p : plots) {
            var soil = level.getBlockState(p.below());
            if (!level.getBlockState(p).is(Blocks.WHEAT) || !soil.is(Blocks.FARMLAND)
                    || soil.getValue(net.minecraft.world.level.block.FarmBlock.MOISTURE) == 0)
                throw new AssertionError("damaged field at " + p);
        }
        return "farm=" + farm.id + " crew=" + town.aliveCitizens().stream()
                .map(c -> c.entityId + "/" + c.jobId).sorted().toList()
                + " dirt=" + heldAndStored(level, town, "minecraft:dirt") + " buckets=14 water=" + water;
    }

    private void verifyReceipt(ServerLevel level, Town town, Consumer<String> log) {
        if (level.getServer().tickRateManager().tickrate() != 20)
            throw new AssertionError("restart did not start at normal speed");
        restartWheat = TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:wheat");
        restartState = identity(level, town);
        String expected = " GROWTH receipt " + restartState + " wheat=" + restartWheat;
        try {
            var lines = java.nio.file.Files.readAllLines(java.nio.file.Path.of("growth-proof.txt"));
            if (restartWheat < 56 || !lines.getFirst().startsWith("PASS FARM-GROWTH RUN ")
                    || lines.stream().noneMatch(line -> line.endsWith(expected)))
                throw new AssertionError("saved farm does not match receipt " + expected);
        } catch (java.io.IOException ex) {
            throw new AssertionError("cannot read growth proof", ex);
        }
        log.accept("GROWTH loaded " + restartState + " wheat=" + restartWheat);
    }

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

    void resume(ServerLevel level, Town town, FarmMarketSmoke.Place place, Consumer<String> log)
            throws java.io.IOException {
        if (town == null || shortage) throw new AssertionError("invalid construction restart");
        var farms = town.buildingList().stream().filter(b ->
                com.civitas.data.BuildingType.isKind(b.typeId, "farm")).toList();
        if (farms.size() != 1) throw new AssertionError("ambiguous farm");
        farm = farms.getFirst();
        if (farm.isOperational() != (reload || harvest) || farm.totalSteps != 952 || farm.placedSteps <= 0)
            throw new AssertionError("wrong farm phase");
        var ai = CivitasAiSavedData.getIfPresent(level.getServer());
        if (ai == null || ai.townMode(town.id) != ControlMode.NEW || !CivitasAiRuntime.get(level).drivesThisLevel())
            throw new AssertionError("expected restored NEW control");
        for (var step : farm.type().buildSteps(1)) {
            if (step.state().is(Blocks.WHEAT)) plots.add(TownStructures.worldPos(farm, step.x(), step.y(), step.z()));
        }
        if (reload) {
            if (meal == null || !meal.restarting()) verifyReceipt(level, town, log);
            else identity(level, town);
            if (meal != null) meal.setup(level, town, place, log);
            start = System.nanoTime();
            return;
        }
        initialBuckets = 14;
        if (harvest) {
            if (supplyPlanks) throw new AssertionError("cannot resupply a harvest copy");
            lastEmpty = heldAndStored(level, town, "minecraft:bucket");
            initialWheat = TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:wheat");
            roofDirt = heldAndStored(level, town, "minecraft:dirt");
            log.accept("GROWTH resampling all plots from zero " + identity(level, town) + " wheat=" + initialWheat);
        }
        if (farm.placedSteps == 934) roofDirt = heldAndStored(level, town, "minecraft:dirt");
        log.accept("GROWTH resume " + farm.id + " step=" + farm.placedSteps + " no new supplies");
        level.getServer().tickRateManager().setTickRate(RATE);
        start = System.nanoTime();
    }

    String tick(ServerLevel level, Town town, int tick, Consumer<String> log) throws java.io.IOException {
        if (level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) != 3
                || !level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT))
            throw new AssertionError("changed growth or daylight");
        if (reload) {
            if (level.getServer().tickRateManager().tickrate() != 20)
                throw new AssertionError("restart tick rate changed");
            if (meal != null) return meal.tick(level, town, tick, log);
            if (tick < 620) return null;
            int stock = TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:wheat");
            if (stock < restartWheat || !identity(level, town).equals(restartState))
                throw new AssertionError("farm changed across normal restart");
            return "PASS FARM-GROWTH RESTART " + farm.id + " ticks=600 wheat=" + restartWheat + "->" + stock;
        }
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
            if (!harvest) log.accept("GROWTH finished building at " + tick);
        }
        checkHoeSupply(level, town, tick, log);
        if (!crewChecked && tick - firstComplete >= 600) {
            int dirt = heldAndStored(level, town, "minecraft:dirt");
            int buckets = heldAndStored(level, town, "minecraft:bucket");
            int farmers = town.npcWorkers("civitas:farmer");
            int builders = town.npcWorkers("civitas:builder");
            int haulers = town.npcWorkers("civitas:hauler");
            log.accept("GROWTH after roof dirt=" + dirt + " before=" + roofDirt + " buckets=" + buckets
                    + " farmers=" + farmers + " builders=" + builders + " haulers=" + haulers);
            if ((roofDirt >= 0 && dirt != roofDirt) || buckets != initialBuckets)
                throw new AssertionError("unrecovered construction supplies");
            if (farmers != 1 || builders != 1 || haulers != 1)
                throw new AssertionError("farm staffing after construction");
            crewChecked = true;
        }
        int present = 0, ripe = 0, beforeReplant = replanted.size();
        var crop = (CropBlock) Blocks.WHEAT;
        for (var p : plots) {
            var s = level.getBlockState(p);
            if (!s.is(crop)) continue;
            present++;
            if (crop.isMaxAge(s)) {
                mature.add(p);
                ripe++;
            }
            if (crop.getAge(s) == 0 && mature.contains(p)) replanted.add(p);
        }
        if (stalledSince == 0 || ripe == 0 || replanted.size() > beforeReplant) stalledSince = tick;
        if (tick % 100 == 0) {
            int stock = TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:wheat");
            if (stock > lastStock) stalledSince = tick;
            lastStock = stock;
            if (tick - stalledSince >= 24000 && ripe > 0)
                throw new AssertionError("harvest stalled ripe=" + ripe + " replanted=" + replanted.size());
            if (tick % 1000 == 0) log.accept("GROWTH mature=" + mature.size() + " replanted="
                    + replanted.size() + " present=" + present + " wheat=" + stock);
            if (tick % 10000 == 0) {
                var pending = plots.stream().filter(p -> !replanted.contains(p))
                        .map(p -> p.toShortString() + " " + level.getBlockState(p)).toList();
                log.accept("GROWTH pending " + pending);
            }
            if (crewChecked && present == plots.size() && replanted.size() == plots.size()
                    && stock - initialWheat >= plots.size()) {
                if (supplyPlanks && !craftedHoe) throw new AssertionError("missing requested hoe craft");
                log.accept("GROWTH receipt " + identity(level, town) + " wheat=" + stock);
                return "PASS FARM-GROWTH RUN tick=" + tick + " built=" + (harvest ? "previous" : firstComplete)
                        + " replanted=" + present + " wheat=" + stock + " initial=" + initialWheat
                        + " requestedPlanks=" + suppliedPlanks;
            }
        }
        if (tick - firstComplete > 240000) throw new AssertionError("natural growth timeout " + replanted.size());
        return null;
    }

    void restore(ServerLevel level, int ticks) {
        level.getServer().tickRateManager().setTickRate(20);
        Civitas.LOGGER.info("TEST RATE target={} actual={} restored={}", reload ? 20 : RATE, (ticks - 20) * 1e9 / (System.nanoTime() - start),
                level.getServer().tickRateManager().tickrate());
    }
}
