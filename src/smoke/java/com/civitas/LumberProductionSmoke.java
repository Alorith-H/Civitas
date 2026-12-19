package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Minimal real-client fixture for the dedicated NEW lumberjack slice.
 *
 * Exactly one legitimate civitas:lumberjack is spawned after one completed
 * civitas:lumber_camp creates its normal job slot. One completed warehouse is
 * the only real shared item destination. One real spruce_log source block is
 * placed outside town buildings; the NEW runtime must walk a real citizen to
 * it, break it, carry the resulting item in the real backpack, and put it into
 * a real warehouse container. Nothing is prefilled and no target block is
 * placed by the test.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class LumberProductionSmoke {
    private static final int TICK_RATE = 80;
    private static final int STALL_TICKS = 1200;
    private static final String JOB = "civitas:lumberjack";
    private static final String ITEM = "minecraft:spruce_log";
    private static final String TOOL_PLANKS = "minecraft:oak_planks";
    private static final String TOOL_STICK = "minecraft:stick";
    private static final String WOODEN_AXE = "minecraft:wooden_axe";

    private final String run = System.getProperty("civitas.smoke");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "LumberAi-" + (run == null ? "invalid" : run);
    private final StringBuilder trace = new StringBuilder();

    private boolean started;
    private volatile boolean finished;
    private long deadline;
    private int ticks;
    private Town town;
    private BuildingInstance warehouse;
    private BuildingInstance lumberCamp;
    private BlockPos sourcePos;
    private String lumberjackId = "";
    private BlockPos workerStart;
    private boolean workerMoved;
    private int sourceGoneTick = -1;
    private double minSourceDistance = Double.MAX_VALUE;
    private BlockPos sourceGoneWorkerPos;
    private boolean holdingSeen;
    private int depositTick = -1;
    private BlockPos depositPos;
    private final Map<BlockPos, Integer> lastWarehouseCounts = new LinkedHashMap<>();
    private final Map<BlockPos, Boolean> reachedWarehousePositions = new LinkedHashMap<>();
    private final boolean toolScenario = "lumber-production".equals(scenario)
            || "lumber-tool".equals(scenario) || "lumber-tool-short".equals(scenario)
            || "lumber-tool-blocked".equals(scenario);
    private final boolean shortMaterial = "lumber-tool-short".equals(scenario);
    private final boolean blockedWorkbench = "lumber-tool-blocked".equals(scenario);
    private final boolean toolFailure = shortMaterial || blockedWorkbench;
    private final List<BlockPos> workbenches = new ArrayList<>();
    private BlockPos toolContainerPos;
    private int initialToolPlanks = -1;
    private int initialToolSticks = -1;
    private boolean ingredientsHeldExact;
    private boolean toolCraftedSeen;
    private int firstToolCraftTick = -1;
    private int maxWoodenAxesSeen;
    private boolean workbenchConfirmed;

    public LumberProductionSmoke() {
        if (run == null || !toolScenario) {
            return;
        }
        if (!UUID.fromString(run).toString().equals(run)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
        deadline = System.nanoTime() + 360_000_000_000L;
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen) {
            mc.setScreen(null);
        }
        if (finished || System.nanoTime() > deadline) {
            mc.stop();
            return;
        }
        if (mc.getOverlay() != null) {
            return;
        }
        if (!started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings,
                    new WorldOptions(42L, false, false), access ->
                            access.registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                                    .createWorldDimensions(), title);
        }
    }

    private void server(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        ServerLevel level = server.overworld();
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        try {
            ticks++;
            if (ticks < 20) {
                return;
            }
            if (ticks == 20) {
                setup(level, server, player);
                return;
            }
            monitor(level, server);
        } catch (Throwable failure) {
            Civitas.LOGGER.error("Lumber production fixture failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void setup(ServerLevel level, MinecraftServer server, ServerPlayer player) {
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "LumberSmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        BuildingInstance hall = town.buildingList().stream()
                .filter(b -> b.typeId != null && BuildingType.isKind(b.typeId, "town_hall"))
                .findFirst().orElse(null);
        check(hall != null, "founded hall site missing");
        SitePlots.removeSiteFence(level, hall);
        town.buildings.clear();
        town.proposals.clear();
        town.stock.clear();
        town.stockMigrated = true;

        warehouse = placeCompleted(level, town, "warehouse",
                town.center.getX() - 42, town.center.getZ() - 8);
        lumberCamp = placeCompleted(level, town, "lumber_camp",
                town.center.getX() + 22, town.center.getZ() - 11);
        check(town.lumberCamp() != null && town.lumberCamp().id.equals(lumberCamp.id),
                "completed lumber camp was not found as the town lumber camp");
        check(lumberCamp.isOperational(), "lumber camp is not operational");
        check(town.jobSlots(JOB) >= 1, "lumber camp created no legitimate lumberjack job slot");
        check(TownStorage.warehouseContainers(level, town).size() >= 1,
                "completed warehouse has no real containers");
        workbenches.addAll(craftingTablesInBuilding(level, warehouse));
        workbenches.addAll(craftingTablesInBuilding(level, lumberCamp));
        check(!workbenches.isEmpty(), "completed warehouse and lumber camp have no real crafting table");
        int openedCampDoors = openWoodenDoorsInBuilding(level, lumberCamp);
        if (blockedWorkbench) {
            sealCraftingTables(level, workbenches);
            for (BlockPos pos : workbenches) {
                check(level.getBlockState(pos).is(Blocks.CRAFTING_TABLE),
                        "blocked fixture removed a real crafting table: " + shortPos(pos));
            }
        }

        check(TownManager.debugSpawnCitizen(player, town, JOB), "could not spawn legitimate lumberjack");
        check(tallyLumberjacks(level, true) == 1, "expected exactly one spawned legitimate lumberjack");
        CitizenEntity worker = findCitizen(level, lumberjackId);
        check(worker != null, "spawned lumberjack missing");
        check(JOB.equals(worker.jobId()), "spawned citizen is not a lumberjack: " + worker.jobId());
        check(!worker.civitasLegacyGoalScheduled(), "legacy goal scheduled for lumberjack");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "isolated world did not use default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "NEW runtime not driving isolated world");
        check(warehouseTotal(level) == 0, "warehouse unexpectedly started with spruce logs");
        check(worker.countItem(ITEM) == 0, "lumberjack unexpectedly started with a log");
        check(worker.getMainHandItem().isEmpty() && worker.countItem(WOODEN_AXE) == 0,
                "lumberjack unexpectedly started with an axe");
        Container toolChest = toolDockContainer(level);
        check(toolChest instanceof BlockEntity, "warehouse dock container is missing");
        toolContainerPos = ((BlockEntity) toolChest).getBlockPos().immutable();
        int seededPlanks = shortMaterial ? 2 : 3;
        int seededSticks = 2;
        check(TownStorage.insert(List.of(toolChest), new ItemStack(Items.OAK_PLANKS, seededPlanks)) == 0,
                "could not seed real oak planks into the tool container");
        check(TownStorage.insert(List.of(toolChest), new ItemStack(Items.STICK, seededSticks)) == 0,
                "could not seed real sticks into the tool container");
        initialToolPlanks = seededPlanks;
        initialToolSticks = seededSticks;
        check(townItemTotal(level, TOOL_PLANKS) == seededPlanks
                        && townItemTotal(level, TOOL_STICK) == seededSticks,
                "seeded tool ingredients were not real/conserved");
        check(woodenAxeTotal(level) == 0, "fixture unexpectedly started with a wooden axe");
        check(worker.countItem(TOOL_PLANKS) == 0 && worker.countItem(TOOL_STICK) == 0,
                "lumberjack unexpectedly started carrying tool ingredients");

        int sx = town.center.getX();
        int sz = town.center.getZ() + 14;
        int groundY = TownStructures.terrainTop(level, sx, sz);
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos ground = new BlockPos(sx + dx, groundY, sz + dz);
                level.setBlock(ground, Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                for (int dy = 1; dy <= 4; dy++) {
                    level.setBlock(ground.above(dy), Blocks.AIR.defaultBlockState(), 2);
                }
            }
        }
        sourcePos = new BlockPos(sx, groundY + 1, sz).immutable();
        level.setBlock(sourcePos, Blocks.SPRUCE_LOG.defaultBlockState(), 3);
        check(level.getBlockState(sourcePos).is(Blocks.SPRUCE_LOG), "source log was not placed");
        check(!insideAnyBuilding(sourcePos), "source log overlaps a town building");
        workerStart = worker.blockPosition().immutable();
        check(workerStart.distSqr(sourcePos) > 16.0D, "lumberjack spawned already next to source log");

        server.tickRateManager().setTickRate(TICK_RATE);
        note("LUMBER setup world=" + world + " town=" + town.name + " townId=" + town.id
                + " warehouse=" + warehouse.id + " containers=" + warehouseContainerPositions(level).size()
                + " lumberCamp=" + lumberCamp.id + " jobSlots=" + town.jobSlots(JOB)
                + " lumberjack=" + worker.citizenName() + "/" + lumberjackId
                + " workerStart=" + shortPos(workerStart) + " source=" + shortPos(sourcePos)
                + " item=" + ITEM + " prefilledTarget=0"
                + " workbenches=" + workbenches + " openedCampDoors=" + openedCampDoors
                + " toolContainer=" + shortPos(toolContainerPos)
                + " initialPlanks=" + initialToolPlanks + " initialSticks=" + initialToolSticks
                + " initialAxes=0 mode=" + scenario);
    }

    private BuildingInstance placeCompleted(ServerLevel level, Town town, String kind, int originX, int originZ) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        int[] size = type.rotateSize(0);
        int originY = TownStructures.medianTerrain(level, originX, originZ,
                originX + size[0] - 1, originZ + size[1] - 1);
        level.getChunkAt(new BlockPos(originX, originY, originZ));
        level.getChunkAt(new BlockPos(originX + size[0] - 1, originY, originZ + size[1] - 1));
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(), originX, originY, originZ,
                0, BuildingStatus.COMPLETE);
        building.level = 1;
        building.totalSteps = type.buildSteps(1).size();
        building.placedSteps = building.totalSteps;
        building.createdTick = level.getGameTime();
        building.landPaid = true;
        town.buildings.put(building.id, building);
        TownStructures.placeInstant(level, building);
        check(building.status == BuildingStatus.COMPLETE, kind + " did not complete in fixture");
        return building;
    }

    private void monitor(ServerLevel level, MinecraftServer server) {
        CitizenEntity worker = findCitizen(level, lumberjackId);
        check(worker != null, "lumberjack entity disappeared");
        check(JOB.equals(worker.jobId()), "lumberjack job changed to " + worker.jobId());
        check(!worker.civitasLegacyGoalScheduled(), "legacy goal became scheduled during test");
        if (!worker.blockPosition().equals(workerStart)) {
            workerMoved = true;
        }
        if (toolFailure) {
            monitorToolFailure(level, server, worker);
            return;
        }
        observeToolWorkflow(level, worker);
        Map<BlockPos, Integer> counts = warehouseCounts(level);
        for (BlockPos pos : counts.keySet()) {
            if (CitizenBlocks.inReach(worker, pos)) {
                reachedWarehousePositions.put(pos, true);
            }
        }
        if (worker.countItem(ITEM) > 0) {
            holdingSeen = true;
        }
        if (sourceGoneTick < 0) {
            BlockState state = level.getBlockState(sourcePos);
            double distance = worker.distanceToSqr(sourcePos.getX() + 0.5D, sourcePos.getY() + 0.5D,
                    sourcePos.getZ() + 0.5D);
            if (state.is(Blocks.SPRUCE_LOG)) {
                if (distance < minSourceDistance) {
                    minSourceDistance = distance;
                }
            } else {
                check(state.isAir(), "source log changed to unexpected block " + state);
                sourceGoneTick = ticks;
                sourceGoneWorkerPos = worker.blockPosition().immutable();
                // Production code checked CitizenBlocks.inReach immediately before chopping.
                // The entity's fractional position can be closer than its integer BlockPos,
                // so allow a generous six-block sanity bound here and log the exact distance.
                check(distance <= 36.0D, "source log disappeared while worker was too far: " + distance);
                check(workerMoved, "lumberjack never moved from spawn");
                note("LUMBER source removed tick=" + ticks + " worker=" + shortPos(sourceGoneWorkerPos)
                        + " workerStart=" + shortPos(workerStart) + " moved=" + workerMoved
                        + " distanceSq=" + distance);
            }
        }
        long total = counts.values().stream().mapToInt(Integer::intValue).sum();
        if (depositTick < 0 && total > 0) {
            BlockPos changed = increasedContainer(lastWarehouseCounts, counts);
            check(changed != null, "warehouse gained an item without an identifiable container");
            boolean touched = CitizenBlocks.inReach(worker, changed)
                    || Boolean.TRUE.equals(reachedWarehousePositions.get(changed));
            check(touched, "lumberjack deposited without reaching the warehouse container at " + shortPos(changed));
            depositTick = ticks;
            depositPos = changed.immutable();
            note("LUMBER deposited tick=" + ticks + " container=" + shortPos(depositPos)
                    + " worker=" + shortPos(worker.blockPosition()) + " total=" + total
                    + " holdingSeen=" + holdingSeen + " sourceGone=" + (sourceGoneTick >= 0));
        }
        if (depositTick < 0) {
            check(ticks <= 20 + STALL_TICKS, "lumberjack production timed out at tick=" + ticks
                    + " worker=" + shortPos(worker.blockPosition()) + " source=" + level.getBlockState(sourcePos)
                    + " inventory=" + worker.countItem(ITEM) + " warehouse=" + total
                    + " activity=" + worker.activity() + " tools=" + worker.countItem(WOODEN_AXE)
                    + " underfoot=" + level.getBlockState(worker.blockPosition()).getBlock()
                    + " ahead=" + level.getBlockState(worker.blockPosition().east()).getBlock());
            lastWarehouseCounts.clear();
            lastWarehouseCounts.putAll(counts);
            return;
        }
        if (ticks < depositTick + 20) {
            lastWarehouseCounts.clear();
            lastWarehouseCounts.putAll(counts);
            return;
        }
        verifyFinal(level, worker, counts);
        note("LUMBER PASS tick=" + ticks + " sourceGone=" + sourceGoneTick + " depositTick=" + depositTick
                + " warehouse=" + total + " workerMoved=" + workerMoved + " holdingSeen=" + holdingSeen
                + " minSourceDistanceSq=" + minSourceDistance + " drops=" + dropCount(level)
                + " crafted=" + WOODEN_AXE + " craftTick=" + firstToolCraftTick
                + " axeDamage=" + worker.getMainHandItem().getDamageValue()
                + " axeTotal=" + woodenAxeTotal(level) + " toolIngredientsLeft="
                + (townItemTotal(level, TOOL_PLANKS) + townItemTotal(level, TOOL_STICK)));
        finish("PASS LUMBER-TOOL-DEPOSIT tick=" + ticks + " item=" + ITEM + " sourceBlockBroken=1"
                + " workerMoved=true holdingSeen=true warehouse=1 drops=0 crafted=" + WOODEN_AXE
                + " ingredients=oak_planks*3+stick*2 axes=1 durabilityUsed=1");
        lastWarehouseCounts.clear();
        lastWarehouseCounts.putAll(counts);
    }

    private void verifyFinal(ServerLevel level, CitizenEntity worker, Map<BlockPos, Integer> counts) {
        check(sourceGoneTick >= 0, "source log was never broken");
        check(level.getBlockState(sourcePos).isAir(), "source block reappeared");
        check(holdingSeen, "worker was never observed carrying the harvested log");
        check(worker.countItem(ITEM) == 0, "worker still carries spruce_log: " + worker.countItem(ITEM));
        check(warehouseTotal(level) == 1, "warehouse item count is not one: " + warehouseTotal(level));
        check(dropCount(level) == 0, "spruce_log item drops leaked: " + dropCount(level));
        check(tallyLumberjacks(level, false) == 1, "expected exactly one legitimate lumberjack");
        check(town.lumberCamp() != null && town.lumberCamp().isOperational(),
                "lumber camp was not operational at completion");
        check(town.jobSlots(JOB) >= 1, "legitimate lumberjack job slot disappeared");
        check(TownStorage.warehouseContainers(level, town).size() >= 1,
                "real warehouse containers disappeared");
        check(CitizenBlocks.inReach(worker, depositPos)
                        || Boolean.TRUE.equals(reachedWarehousePositions.get(depositPos)),
                "worker was not near the receiving warehouse container");
        check(toolCraftedSeen && ingredientsHeldExact && workbenchConfirmed,
                "real wood-axe crafting chain incomplete: crafted=" + toolCraftedSeen
                        + " ingredientsHeld=" + ingredientsHeldExact + " workbench=" + workbenchConfirmed);
        check(townItemTotal(level, TOOL_PLANKS) == 0 && townItemTotal(level, TOOL_STICK) == 0
                        && worker.countItem(TOOL_PLANKS) == 0 && worker.countItem(TOOL_STICK) == 0,
                "tool recipe ingredients were not consumed exactly: planks="
                        + townItemTotal(level, TOOL_PLANKS) + " sticks=" + townItemTotal(level, TOOL_STICK)
                        + " workerPlanks=" + worker.countItem(TOOL_PLANKS)
                        + " workerSticks=" + worker.countItem(TOOL_STICK));
        check(woodenAxeTotal(level) == 1 && maxWoodenAxesSeen <= 1,
                "wooden axe count mismatch: now=" + woodenAxeTotal(level)
                        + " maxSeen=" + maxWoodenAxesSeen);
        ItemStack axe = worker.getMainHandItem();
        check(axe.is(Items.WOODEN_AXE) && axe.isDamageableItem(),
                "lumberjack is not holding the real crafted wooden axe: " + axe);
        check(axe.getDamageValue() == 1 && axe.getDamageValue() < axe.getMaxDamage(),
                "wooden axe durability after one log chop mismatch: damage=" + axe.getDamageValue()
                        + " max=" + axe.getMaxDamage());
        long placedInput = 1; // the one fixture block of real spruce_log placed in the world
        long tracked = warehouseTotal(level) + worker.countItem(ITEM) + dropCount(level);
        check(tracked == placedInput, "real item conservation failed: tracked=" + tracked
                + " input=" + placedInput + " warehouse=" + warehouseTotal(level)
                + " worker=" + worker.countItem(ITEM) + " drops=" + dropCount(level));
    }

    private void observeToolWorkflow(ServerLevel level, CitizenEntity worker) {
        long planks = townItemTotal(level, TOOL_PLANKS);
        long sticks = townItemTotal(level, TOOL_STICK);
        int workerPlanks = worker.countItem(TOOL_PLANKS);
        int workerSticks = worker.countItem(TOOL_STICK);
        int axes = (int) woodenAxeTotal(level);
        ItemStack main = worker.getMainHandItem();
        if (ticks % 100 == 0) {
            note("LUMBER-TOOL progress tick=" + ticks + " worker=" + shortPos(worker.blockPosition())
                    + " activity=" + worker.activity() + " navDone=" + worker.getNavigation().isDone()
                    + " workbenches=" + workbenches
                    + " workerPlanks=" + workerPlanks + " workerSticks=" + workerSticks
                    + " axes=" + axes + " block=" + level.getBlockState(worker.blockPosition()).getBlock());
        }
        if (!toolCraftedSeen) {
            check(main.is(Items.WOODEN_AXE)
                            || (planks == initialToolPlanks && sticks == initialToolSticks),
                    "tool ingredients were lost or duplicated before crafting: planks=" + planks
                            + "/" + initialToolPlanks + " sticks=" + sticks + "/" + initialToolSticks
                            + " workerPlanks=" + workerPlanks + " workerSticks=" + workerSticks
                            + " drops=" + ingredientDropCount(level));
            check(ingredientDropCount(level) == 0, "tool ingredients were dropped before crafting");
            if (workerPlanks == 3 && workerSticks == 2 && !ingredientsHeldExact) {
                ingredientsHeldExact = true;
                note("LUMBER-TOOL worker withdrew exact ingredients planks=" + workerPlanks
                        + " sticks=" + workerSticks + " warehousePlanks="
                        + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        + " warehouseSticks="
                        + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                        + " worker=" + shortPos(worker.blockPosition()));
            }
            if (main.is(Items.WOODEN_AXE)) {
                check(ingredientsHeldExact, "wooden axe appeared without first carrying exact ingredients");
                check(planks == 0 && sticks == 0 && workerPlanks == 0 && workerSticks == 0,
                        "tool ingredients were not consumed exactly by the craft: planks=" + planks
                                + " sticks=" + sticks + " workerPlanks=" + workerPlanks
                                + " workerSticks=" + workerSticks);
                check(axes == 1, "first craft produced wrong wooden axe count: " + axes);
                check(main.getDamageValue() == 0,
                        "freshly crafted wooden axe did not start undamaged: " + main.getDamageValue());
                boolean atTable = false;
                for (BlockPos table : workbenches) {
                    if (level.getBlockState(table).is(Blocks.CRAFTING_TABLE)
                            && CitizenBlocks.inReach(worker, table)) {
                        atTable = true;
                        break;
                    }
                }
                check(atTable, "wooden axe was crafted away from every real camp crafting table");
                workbenchConfirmed = true;
                toolCraftedSeen = true;
                firstToolCraftTick = ticks;
                maxWoodenAxesSeen = axes;
                note("LUMBER-TOOL crafted wooden_axe tick=" + ticks + " worker=" + shortPos(worker.blockPosition())
                        + " realWorkbench=true ingredientsConsumed=true axes=1 damage=0");
            }
            return;
        }
        maxWoodenAxesSeen = Math.max(maxWoodenAxesSeen, axes);
        check(axes <= 1, "wooden axe was crafted more than once after a usable axe existed: " + axes);
        check(planks == 0 && sticks == 0 && workerPlanks == 0 && workerSticks == 0,
                "tool ingredients reappeared after the axe was crafted: planks=" + planks
                        + " sticks=" + sticks + " workerPlanks=" + workerPlanks + " workerSticks=" + workerSticks);
        check(ingredientDropCount(level) == 0, "tool ingredients dropped after crafting");
    }

    private void monitorToolFailure(ServerLevel level, MinecraftServer server, CitizenEntity worker) {
        int planks = (int) townItemTotal(level, TOOL_PLANKS);
        int sticks = (int) townItemTotal(level, TOOL_STICK);
        int axes = (int) woodenAxeTotal(level);
        check(planks == initialToolPlanks && sticks == initialToolSticks,
                "failure control changed real ingredients: planks=" + planks + "/" + initialToolPlanks
                        + " sticks=" + sticks + "/" + initialToolSticks);
        check(ingredientDropCount(level) == 0, "failure control dropped tool ingredients");
        check(worker.countItem(TOOL_PLANKS) == 0 && worker.countItem(TOOL_STICK) == 0,
                "worker withdrew ingredients before a complete reachable tool craft was possible: planks="
                        + worker.countItem(TOOL_PLANKS) + " sticks=" + worker.countItem(TOOL_STICK));
        check(axes == 0 && worker.getMainHandItem().isEmpty() && worker.countItem(WOODEN_AXE) == 0,
                "failure control fabricated or equipped a wooden axe: axes=" + axes);
        check(level.getBlockState(sourcePos).is(Blocks.SPRUCE_LOG),
                "lumberjack harvested a real log without a crafted axe");
        check(!workbenches.isEmpty(), "failure control lost recorded workbenches");
        for (BlockPos table : workbenches) {
            check(level.getBlockState(table).is(Blocks.CRAFTING_TABLE),
                    "failure control removed real crafting table at " + shortPos(table));
        }
        if (ticks % 200 == 0) {
            note("LUMBER-TOOL failure-control progress tick=" + ticks + " mode=" + scenario
                    + " axes=0 sourceIntact=true planks=" + planks + " sticks=" + sticks
                    + " worker=" + shortPos(worker.blockPosition()) + " activity=" + worker.activity());
        }
        if (ticks >= 620) {
            check(dropCount(level) == 0, "failure control dropped target logs");
            note("LUMBER-TOOL failure-control PASS mode=" + scenario + " tick=" + ticks
                    + " axes=0 sourceIntact=true planks=" + planks + " sticks=" + sticks
                    + " workerHeld=0 drops=0 workbenchBlocks=" + workbenches.size()
                    + " sealedWorkbenches=" + blockedWorkbench);
            finish("PASS LUMBER-TOOL-" + (shortMaterial ? "SHORT" : "BLOCKED") + " tick=" + ticks
                    + " mode=" + scenario + " axes=0 sourceIntact=true planks=" + planks
                    + " sticks=" + sticks + " workerWithdrew=0 drops=0");
        }
    }

    private List<BlockPos> craftingTablesInBuilding(ServerLevel level, BuildingInstance building) {
        List<BlockPos> found = new ArrayList<>();
        if (building == null || building.type() == null) {
            return found;
        }
        int[] size = building.footprint();
        int height = building.type().sizeY();
        for (int x = building.originX; x < building.originX + size[0]; x++) {
            for (int y = building.originY; y < building.originY + height; y++) {
                for (int z = building.originZ; z < building.originZ + size[1]; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
                        found.add(pos.immutable());
                    }
                }
            }
        }
        found.sort(Comparator.comparingInt((BlockPos p) -> p.getX())
                .thenComparingInt(BlockPos::getY).thenComparingInt(BlockPos::getZ));
        return found;
    }

    private int openWoodenDoorsInBuilding(ServerLevel level, BuildingInstance building) {
        int opened = 0;
        int[] size = building.footprint();
        int height = building.type() == null ? 0 : building.type().sizeY();
        for (int x = building.originX; x < building.originX + size[0]; x++) {
            for (int y = building.originY; y < building.originY + height; y++) {
                for (int z = building.originZ; z < building.originZ + size[1]; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = level.getBlockState(pos);
                    if (state.getBlock() instanceof DoorBlock && !state.getValue(DoorBlock.OPEN)) {
                        level.setBlock(pos, state.setValue(DoorBlock.OPEN, true), 3);
                        opened++;
                    }
                }
            }
        }
        return opened;
    }

    private void sealCraftingTables(ServerLevel level, List<BlockPos> tables) {
        for (BlockPos table : tables) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        BlockPos seal = table.offset(dx, dy, dz);
                        if (!tables.contains(seal) && level.getBlockState(seal).isAir()) {
                            level.setBlock(seal, Blocks.STONE.defaultBlockState(), 3);
                        }
                    }
                }
            }
        }
    }

    private Container toolDockContainer(ServerLevel level) {
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            if (container instanceof BlockEntity blockEntity) {
                BlockPos pos = blockEntity.getBlockPos();
                if (pos.getX() == warehouse.originX + 19 && pos.getZ() == warehouse.originZ + 13) {
                    return container;
                }
            }
        }
        return null;
    }

    private long townItemTotal(ServerLevel level, String itemId) {
        long total = TownStorage.count(TownStorage.warehouseContainers(level, town), itemId);
        var id = net.minecraft.resources.ResourceLocation.tryParse(itemId);
        var item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
        if (item == null) {
            return total;
        }
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class), ignored -> true)) {
            if (town == null || !town.id.equals(citizen.townId())) {
                continue;
            }
            total += citizen.countItem(itemId);
            if (citizen.getMainHandItem().is(item)) {
                total += citizen.getMainHandItem().getCount();
            }
            if (citizen.getOffhandItem().is(item)) {
                total += citizen.getOffhandItem().getCount();
            }
        }
        AABB box = new AABB(town.center).inflate(96.0D, 48.0D, 96.0D);
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (drop.getItem().is(item)) {
                total += drop.getItem().getCount();
            }
        }
        return total;
    }

    private long woodenAxeTotal(ServerLevel level) {
        return townItemTotal(level, WOODEN_AXE);
    }

    private int ingredientDropCount(ServerLevel level) {
        AABB box = new AABB(town.center).inflate(96.0D, 48.0D, 96.0D);
        int total = 0;
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (drop.getItem().is(Items.OAK_PLANKS) || drop.getItem().is(Items.STICK)) {
                total += drop.getItem().getCount();
            }
        }
        return total;
    }

    private Map<BlockPos, Integer> warehouseCounts(ServerLevel level) {
        Map<BlockPos, Integer> counts = new LinkedHashMap<>();
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            if (container instanceof BlockEntity blockEntity) {
                BlockPos pos = blockEntity.getBlockPos().immutable();
                counts.put(pos, TownStorage.count(List.of(container), ITEM));
            }
        }
        return counts;
    }

    private List<BlockPos> warehouseContainerPositions(ServerLevel level) {
        List<BlockPos> positions = new ArrayList<>();
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            if (container instanceof BlockEntity blockEntity) {
                positions.add(blockEntity.getBlockPos().immutable());
            }
        }
        positions.sort(Comparator.comparingInt((BlockPos p) -> p.getX())
                .thenComparingInt((BlockPos p) -> p.getY())
                .thenComparingInt((BlockPos p) -> p.getZ()));
        return positions;
    }

    private long warehouseTotal(ServerLevel level) {
        return TownStorage.count(TownStorage.warehouseContainers(level, town), ITEM);
    }

    private long dropCount(ServerLevel level) {
        AABB box = new AABB(town.center).inflate(96.0D, 48.0D, 96.0D);
        int total = 0;
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            ItemStack stack = drop.getItem();
            if (stack.is(net.minecraft.world.item.Items.SPRUCE_LOG)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private int tallyLumberjacks(ServerLevel level, boolean assignId) {
        int count = 0;
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class), ignored -> true)) {
            if (town == null || !town.id.equals(citizen.townId()) || !JOB.equals(citizen.jobId())) {
                continue;
            }
            count++;
            if (assignId) {
                lumberjackId = citizen.getStringUUID();
            }
        }
        return count;
    }

    private CitizenEntity findCitizen(ServerLevel level, String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class), ignored -> true)) {
            if (id.equals(citizen.getStringUUID())) {
                return citizen;
            }
        }
        return null;
    }

    private boolean insideAnyBuilding(BlockPos pos) {
        for (BuildingInstance building : town.buildings.values()) {
            if (building != null && building.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    private static BlockPos increasedContainer(Map<BlockPos, Integer> before, Map<BlockPos, Integer> after) {
        for (Map.Entry<BlockPos, Integer> entry : after.entrySet()) {
            int old = before.getOrDefault(entry.getKey(), 0);
            if (entry.getValue() > old) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static String shortPos(BlockPos pos) {
        return pos == null ? "null" : "(" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ")";
    }

    private void note(String message) {
        trace.append(ticks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("{}", message);
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write lumber production fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
