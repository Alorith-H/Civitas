package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.LumberCampReplant;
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
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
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
    private static final String REPLANT_ITEM = LumberCampReplant.OAK_SAPLING_ITEM;
    private static final int RECIPE_PLANKS = 3;
    private static final int RECIPE_STICKS = 2;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String stopMode = System.getProperty("civitas.lumberStop", "");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "LumberAi-" + (run == null ? "invalid" : resume == null ? run : resume);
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
    private final boolean replantPositive = "lumber-replant".equals(scenario);
    private final boolean replantMissing = "lumber-replant-missing".equals(scenario);
    private final boolean replantOccupied = "lumber-replant-occupied".equals(scenario);
    private final boolean replantScenario = replantPositive || replantMissing || replantOccupied;
    private final boolean toolScenario = "lumber-production".equals(scenario)
            || "lumber-tool".equals(scenario) || "lumber-tool-short".equals(scenario)
            || "lumber-tool-blocked".equals(scenario) || replantScenario;
    private final boolean shortMaterial = "lumber-tool-short".equals(scenario);
    private final boolean blockedWorkbench = "lumber-tool-blocked".equals(scenario);
    private final boolean toolFailure = shortMaterial || blockedWorkbench;
    private final boolean restartedTool = resume != null && "lumber-tool".equals(scenario);
    private final boolean surplusToolInputs = "lumber-tool".equals(scenario)
            && (restartedTool || "withdrawn".equals(stopMode));
    private final List<BlockPos> workbenches = new ArrayList<>();
    private BlockPos toolContainerPos;
    private final List<BlockPos> replantPlots = new ArrayList<>();
    private BlockPos replantTarget;
    private int initialReplantBlocks = -1;
    private int initialReplantWarehouse = -1;
    private int initialReplantTotal = -1;
    private boolean replantWithdrawalSeen;
    private boolean replantHeldSeen;
    private boolean replantPlacementSeen;
    private int replantWithdrawTick = -1;
    private int replantPlacedTick = -1;
    private BlockPos replantWithdrawWorkerPos;
    private BlockPos replantPlaceWorkerPos;
    private double minReplantDistanceSq = Double.MAX_VALUE;
    private int maxReplantHeld;
    private int initialToolPlanks = -1;
    private int initialToolSticks = -1;
    private boolean ingredientsHeldExact;
    private boolean toolCraftedSeen;
    private int firstToolCraftTick = -1;
    private int maxWoodenAxesSeen;
    private boolean workbenchConfirmed;
    private boolean resumeRestored;
    private boolean checkpointSaved;
    private String lumberjackName = "";
    private String savedInventorySnapshot = "";
    private String savedTerrainDigest = "";
    private BlockPos checkpointWorkerPos;
    private long withdrawalGameTick = -1L;
    private long craftGameTick = -1L;
    private long resumeGameTick = -1L;

    public LumberProductionSmoke() {
        if (run == null || !toolScenario) {
            return;
        }
        if (!UUID.fromString(run).toString().equals(run)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::beforeTick);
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
        if (!started && resume == null && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings,
                    new WorldOptions(42L, false, false), access ->
                            access.registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                                    .createWorldDimensions(), title);
        }
    }

    private void beforeTick(ServerTickEvent.Pre event) {
        if (finished || !restartedTool || resumeRestored) {
            return;
        }
        MinecraftServer server = event.getServer();
        if (!world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        try {
            ServerLevel level = server.overworld();
            restoreToolCheckpoint(level, server);
            verifyRestartStart(level, server);
            server.tickRateManager().setTickRate(TICK_RATE);
            resumeRestored = true;
        } catch (Throwable failure) {
            Civitas.LOGGER.error("Lumber tool restart fixture failed before tick", failure);
            finish("FAIL " + failure);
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
            if (restartedTool) {
                if (!resumeRestored) {
                    restoreToolCheckpoint(level, server);
                    verifyRestartStart(level, server);
                    server.tickRateManager().setTickRate(TICK_RATE);
                    resumeRestored = true;
                    note("LUMBER-TOOL restart restored after first runtime tick");
                }
                monitor(level, server);
                return;
            }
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
        check(stopMode.isBlank() || "lumber-tool".equals(scenario),
                "lumberStop only supports the lumber-tool scenario: " + stopMode);
        check(!"withdrawn".equals(stopMode) || "lumber-tool".equals(scenario),
                "lumberStop=withdrawn requires scenario=lumber-tool");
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
        if (replantScenario) {
            prepareReplantFixture(level);
        }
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
        int seededPlanks = shortMaterial ? 2 : surplusToolInputs ? RECIPE_PLANKS * 2 : RECIPE_PLANKS;
        int seededSticks = surplusToolInputs ? RECIPE_STICKS * 2 : RECIPE_STICKS;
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
        if (replantScenario) {
            int seededSaplings = replantPositive || replantOccupied ? 1 : 0;
            if (seededSaplings > 0) {
                check(TownStorage.insert(List.of(toolChest), new ItemStack(Items.OAK_SAPLING, seededSaplings)) == 0,
                        "could not seed real oak sapling into the tool container");
            }
            initialReplantWarehouse = seededSaplings;
            initialReplantTotal = initialReplantBlocks + initialReplantWarehouse;
            check(worker.countItem(REPLANT_ITEM) == 0,
                    "lumberjack unexpectedly started carrying an oak sapling");
            check(replantBlockCount(level) == initialReplantBlocks
                            && replantWarehouseCount(level) == initialReplantWarehouse
                            && replantDropCount(level) == 0
                            && replantTrackedTotal(level, worker) == initialReplantTotal,
                    "replant fixture initial state is not conserved: blocks=" + replantBlockCount(level)
                            + " warehouse=" + replantWarehouseCount(level) + " carried="
                            + worker.countItem(REPLANT_ITEM) + " drops=" + replantDropCount(level)
                            + " total=" + replantTrackedTotal(level, worker) + " expected=" + initialReplantTotal);
        }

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
                + " initialAxes=0 surplusToolInputs=" + surplusToolInputs
                + " stopMode=" + stopMode + " mode=" + scenario
                + (replantScenario ? " replantPlots=" + replantPlots.size()
                + " replantTarget=" + shortPos(replantTarget)
                + " initialReplantBlocks=" + initialReplantBlocks
                + " initialReplantWarehouse=" + initialReplantWarehouse
                + " initialReplantTotal=" + initialReplantTotal : ""));
    }

    private void prepareReplantFixture(ServerLevel level) {
        replantPlots.addAll(LumberCampReplant.plots(town, lumberCamp).stream()
                .map(LumberCampReplant.Plot::pos).toList());
        check(replantPlots.size() == 12,
                "lumber camp blueprint must declare exactly twelve owned oak sapling plots: " + replantPlots.size());
        for (BlockPos pos : replantPlots) {
            check(lumberCamp.contains(pos), "lumber camp plot is outside its own footprint: " + shortPos(pos));
            check(!insideOtherBuilding(pos, lumberCamp),
                    "lumber camp plot overlaps another town building: " + shortPos(pos));
            check(level.getBlockState(pos).is(Blocks.OAK_SAPLING),
                    "completed lumber camp is missing its authored sapling at " + shortPos(pos)
                            + ": " + level.getBlockState(pos));
        }
        replantTarget = replantPlots.getFirst().immutable();
        BlockState replacement = replantOccupied
                ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
        level.setBlock(replantTarget, replacement, 3);
        check(replantOccupied ? level.getBlockState(replantTarget).is(Blocks.STONE)
                        : level.getBlockState(replantTarget).isAir(),
                "fixture could not prepare replant target at " + shortPos(replantTarget));
        initialReplantBlocks = replantBlockCount(level);
        check(initialReplantBlocks == 11,
                "fixture expected eleven remaining authored saplings: " + initialReplantBlocks);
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
        observeReplant(level, worker);
        observeToolWorkflow(level, worker);
        if (finished) {
            return;
        }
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
                + (townItemTotal(level, TOOL_PLANKS) + townItemTotal(level, TOOL_STICK))
                + (replantScenario ? " replantMode=" + scenario
                + " replantBlock=" + level.getBlockState(replantTarget).getBlock()
                + " replantBlocks=" + replantBlockCount(level)
                + " replantWarehouse=" + replantWarehouseCount(level)
                + " replantDrops=" + replantDropCount(level) : ""));
        if (restartedTool) {
            finish("PASS LUMBER-TOOL-RESTART tick=" + ticks + " item=" + ITEM + " sourceBlockBroken=1"
                    + " sameWorker=" + lumberjackId + " heldAcrossRestart=oak_planks*3+stick*2"
                    + " secondWithdraw=0 warehouse=1 drops=0 crafted=" + WOODEN_AXE
                    + " axeDamage=" + worker.getMainHandItem().getDamageValue()
                    + " axes=1 residual=oak_planks*" + expectedResidualPlanks()
                    + "+stick*" + expectedResidualSticks() + " durabilityUsed=1");
        } else if (replantPositive) {
            finish("PASS LUMBER-REPLANT tick=" + ticks + " sapling=" + REPLANT_ITEM
                    + " plots=12 target=" + shortPos(replantTarget)
                    + " authoredBlocks=11->12 warehouseBefore=1 warehouseAfter=0"
                    + " withdrawnTick=" + replantWithdrawTick + " placedTick=" + replantPlacedTick
                    + " withdrawWorker=" + shortPos(replantWithdrawWorkerPos)
                    + " placeWorker=" + shortPos(replantPlaceWorkerPos)
                    + " minDistanceSq=" + minReplantDistanceSq + " heldSeen=" + replantHeldSeen
                    + " inReachAtPlacement=true drops=0 crafted=" + WOODEN_AXE
                    + " logWarehouse=1 axeDamage=" + worker.getMainHandItem().getDamageValue());
        } else if (replantMissing) {
            finish("PASS LUMBER-REPLANT-MISSING tick=" + ticks + " sapling=" + REPLANT_ITEM
                    + " plots=12 target=" + shortPos(replantTarget) + " targetStillAir=true"
                    + " authoredBlocks=11 warehouseSaplings=0 withdrawn=0 held=0 drops=0"
                    + " crafted=" + WOODEN_AXE + " logWarehouse=1");
        } else if (replantOccupied) {
            finish("PASS LUMBER-REPLANT-OCCUPIED tick=" + ticks + " sapling=" + REPLANT_ITEM
                    + " plots=12 target=" + shortPos(replantTarget) + " targetStillStone=true"
                    + " authoredBlocks=11 warehouseSaplings=1 withdrawn=0 held=0 drops=0"
                    + " crafted=" + WOODEN_AXE + " logWarehouse=1");
        } else {
            finish("PASS LUMBER-TOOL-DEPOSIT tick=" + ticks + " item=" + ITEM + " sourceBlockBroken=1"
                    + " workerMoved=true holdingSeen=true warehouse=1 drops=0 crafted=" + WOODEN_AXE
                    + " ingredients=oak_planks*3+stick*2 axes=1 durabilityUsed=1");
        }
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
        check(townItemTotal(level, TOOL_PLANKS) == expectedResidualPlanks()
                        && townItemTotal(level, TOOL_STICK) == expectedResidualSticks()
                        && worker.countItem(TOOL_PLANKS) == 0 && worker.countItem(TOOL_STICK) == 0,
                "tool recipe ingredients were not consumed exactly: planks="
                        + townItemTotal(level, TOOL_PLANKS) + " sticks=" + townItemTotal(level, TOOL_STICK)
                        + " expectedPlanks=" + expectedResidualPlanks()
                        + " expectedSticks=" + expectedResidualSticks()
                        + " workerPlanks=" + worker.countItem(TOOL_PLANKS)
                        + " workerSticks=" + worker.countItem(TOOL_STICK));
        check(TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        == expectedResidualPlanks()
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                        == expectedResidualSticks(),
                "residual tool material changed in warehouse: planks="
                        + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        + " sticks=" + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK));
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
        verifyReplantFinal(level, worker);
    }

    private void observeReplant(ServerLevel level, CitizenEntity worker) {
        if (!replantScenario) {
            return;
        }
        int blocks = replantBlockCount(level);
        int warehouse = replantWarehouseCount(level);
        int carried = worker.countItem(REPLANT_ITEM);
        int drops = replantDropCount(level);
        long total = replantTrackedTotal(level, worker);
        check(total == initialReplantTotal, "replant inventory conservation drift: blocks=" + blocks
                + " warehouse=" + warehouse + " carried=" + carried + " drops=" + drops
                + " total=" + total + " expected=" + initialReplantTotal);
        check(carried <= 1 && carried + warehouse <= 1, "replant fixture observed duplicate saplings: carried="
                + carried + " warehouse=" + warehouse + " blocks=" + blocks);
        maxReplantHeld = Math.max(maxReplantHeld, carried);
        if (carried > 0 && !replantWithdrawalSeen) {
            check(replantPositive, "negative replant control withdrew a sapling: " + scenario);
            check(CitizenBlocks.inReach(worker, toolContainerPos),
                    "lumberjack withdrew sapling away from the real warehouse container at "
                            + shortPos(worker.blockPosition()) + " container=" + shortPos(toolContainerPos));
            check(warehouse == initialReplantWarehouse - 1 && blocks == 11,
                    "sapling withdrawal was not a real one-for-one transfer: blocks=" + blocks
                            + " warehouse=" + warehouse + " carried=" + carried);
            replantWithdrawalSeen = true;
            replantWithdrawTick = ticks;
            replantWithdrawWorkerPos = worker.blockPosition().immutable();
            note("LUMBER-REPLANT withdrawn tick=" + ticks + " worker=" + shortPos(replantWithdrawWorkerPos)
                    + " container=" + shortPos(toolContainerPos) + " carried=1 warehouse=0"
                    + " authoredBlocks=11 total=" + total);
        }
        BlockState targetState = level.getBlockState(replantTarget);
        if (replantPositive) {
            if (targetState.isAir()) {
                check(!replantPlacementSeen, "replanted target became air again");
                if (carried > 0) {
                    double distance = worker.distanceToSqr(replantTarget.getX() + 0.5D,
                            replantTarget.getY() + 0.5D, replantTarget.getZ() + 0.5D);
                    minReplantDistanceSq = Math.min(minReplantDistanceSq, distance);
                    if (!replantHeldSeen) {
                        replantHeldSeen = true;
                        note("LUMBER-REPLANT carrying tick=" + ticks + " worker=" + shortPos(worker.blockPosition())
                                + " target=" + shortPos(replantTarget) + " distanceSq=" + distance
                                + " carried=1 warehouse=0 blocks=11");
                    }
                }
            } else {
                check(targetState.is(Blocks.OAK_SAPLING),
                        "replant target changed to unexpected occupied block: " + targetState);
                if (!replantPlacementSeen) {
                    check(replantWithdrawalSeen && replantWithdrawTick >= 0,
                            "oak sapling appeared without a real warehouse withdrawal");
                    check(carried == 0 && blocks == 12 && warehouse == 0 && drops == 0,
                            "replant placement did not consume exactly one carried sapling: carried=" + carried
                                    + " blocks=" + blocks + " warehouse=" + warehouse + " drops=" + drops);
                    check(CitizenBlocks.inReach(worker, replantTarget),
                            "oak sapling was placed outside the lumberjack's real interaction reach: worker="
                                    + shortPos(worker.blockPosition()) + " target=" + shortPos(replantTarget));
                    replantPlacementSeen = true;
                    replantPlacedTick = ticks;
                    replantPlaceWorkerPos = worker.blockPosition().immutable();
                    note("LUMBER-REPLANT placed tick=" + ticks + " worker=" + shortPos(replantPlaceWorkerPos)
                            + " target=" + shortPos(replantTarget) + " block=oak_sapling"
                            + " carried=0 warehouse=0 authoredBlocks=12 inReach=true total=" + total);
                }
            }
        } else if (replantMissing) {
            check(targetState.isAir(), "missing-stock control changed the empty target: " + targetState);
            check(!replantWithdrawalSeen && carried == 0 && warehouse == 0,
                    "missing-stock control consumed or withdrew a sapling: carried=" + carried
                            + " warehouse=" + warehouse);
        } else if (replantOccupied) {
            check(targetState.is(Blocks.STONE), "occupied control overwrote the existing block: " + targetState);
            check(!replantWithdrawalSeen && carried == 0 && warehouse == initialReplantWarehouse,
                    "occupied control withdrew a sapling despite target occupancy: carried=" + carried
                            + " warehouse=" + warehouse);
        }
    }

    private void verifyReplantFinal(ServerLevel level, CitizenEntity worker) {
        if (!replantScenario) {
            return;
        }
        int blocks = replantBlockCount(level);
        int warehouse = replantWarehouseCount(level);
        int carried = worker.countItem(REPLANT_ITEM);
        int drops = replantDropCount(level);
        long total = replantTrackedTotal(level, worker);
        check(total == initialReplantTotal && drops == 0,
                "replant final conservation failed: blocks=" + blocks + " warehouse=" + warehouse
                        + " carried=" + carried + " drops=" + drops + " total=" + total
                        + " expected=" + initialReplantTotal);
        check(maxReplantHeld <= 1, "lumberjack carried duplicate saplings: max=" + maxReplantHeld);
        if (replantPositive) {
            check(initialReplantTotal == 12, "positive replant input changed: " + initialReplantTotal);
            check(replantPlacementSeen && level.getBlockState(replantTarget).is(Blocks.OAK_SAPLING),
                    "target oak sapling was not actually restored");
            check(blocks == 12 && warehouse == 0 && carried == 0
                            && replantWithdrawalSeen && replantHeldSeen,
                    "positive replant chain incomplete: blocks=" + blocks + " warehouse=" + warehouse
                            + " carried=" + carried + " withdrawn=" + replantWithdrawalSeen
                            + " held=" + replantHeldSeen);
            check(replantWithdrawTick >= 0 && replantPlacedTick > replantWithdrawTick,
                    "replant placement did not follow withdrawal: withdrawTick=" + replantWithdrawTick
                            + " placedTick=" + replantPlacedTick);
            check(replantWithdrawWorkerPos != null && replantPlaceWorkerPos != null
                            && replantWithdrawWorkerPos.distSqr(replantPlaceWorkerPos) > 64.0D,
                    "lumberjack did not walk from the warehouse to the camp plot: withdrawWorker="
                            + shortPos(replantWithdrawWorkerPos) + " placeWorker="
                            + shortPos(replantPlaceWorkerPos));
            note("LUMBER-REPLANT PASS tick=" + ticks + " sapling=" + REPLANT_ITEM
                    + " target=" + shortPos(replantTarget) + " plots=12 blocks=11->12"
                    + " warehouseSaplings=1->0 carried=0 drops=0 withdrawTick=" + replantWithdrawTick
                    + " placedTick=" + replantPlacedTick + " withdrawWorker="
                    + shortPos(replantWithdrawWorkerPos) + " placeWorker="
                    + shortPos(replantPlaceWorkerPos) + " minDistanceSq=" + minReplantDistanceSq
                    + " realContainerAtWithdraw=true inReachAtPlacement=true");
        } else if (replantMissing) {
            check(initialReplantTotal == 11, "missing-stock replant input changed: " + initialReplantTotal);
            check(level.getBlockState(replantTarget).isAir() && blocks == 11 && warehouse == 0 && carried == 0,
                    "missing-stock control changed target or sapling stock: target="
                            + level.getBlockState(replantTarget) + " blocks=" + blocks + " warehouse=" + warehouse
                            + " carried=" + carried);
            check(!replantWithdrawalSeen && !replantHeldSeen && replantWithdrawTick < 0 && replantPlacedTick < 0,
                    "missing-stock control observed a sapling withdrawal or placement");
            note("LUMBER-REPLANT-MISSING PASS tick=" + ticks + " target=" + shortPos(replantTarget)
                    + " targetStillAir=true blocks=11 warehouse=0 carried=0 drops=0 withdrawn=0");
        } else if (replantOccupied) {
            check(initialReplantTotal == 12, "occupied replant input changed: " + initialReplantTotal);
            check(level.getBlockState(replantTarget).is(Blocks.STONE) && blocks == 11
                            && warehouse == 1 && carried == 0,
                    "occupied control changed target or sapling stock: target="
                            + level.getBlockState(replantTarget) + " blocks=" + blocks + " warehouse=" + warehouse
                            + " carried=" + carried);
            check(!replantWithdrawalSeen && !replantHeldSeen && replantWithdrawTick < 0 && replantPlacedTick < 0,
                    "occupied control observed a sapling withdrawal or placement");
            note("LUMBER-REPLANT-OCCUPIED PASS tick=" + ticks + " target=" + shortPos(replantTarget)
                    + " targetStillStone=true blocks=11 warehouse=1 carried=0 drops=0 withdrawn=0");
        }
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
            if (restartedTool && !main.is(Items.WOODEN_AXE)) {
                check(savedInventorySnapshot.equals(inventorySnapshot(worker)),
                        "ingredients or backpack changed after restart before crafting: saved="
                                + savedInventorySnapshot + " now=" + inventorySnapshot(worker));
                check(workerPlanks == RECIPE_PLANKS && workerSticks == RECIPE_STICKS,
                        "restart changed inherited ingredients: planks=" + workerPlanks
                                + " sticks=" + workerSticks + " saved=" + savedInventorySnapshot);
                check(TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                                == expectedResidualPlanks()
                                && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                                == expectedResidualSticks(),
                        "restart withdrew a second recipe from the warehouse: planks="
                                + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                                + " sticks=" + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                                + " expected=" + expectedResidualPlanks() + "/" + expectedResidualSticks());
            }
            if (workerPlanks == RECIPE_PLANKS && workerSticks == RECIPE_STICKS && !ingredientsHeldExact) {
                ingredientsHeldExact = true;
                withdrawalGameTick = level.getGameTime();
                note("LUMBER-TOOL worker withdrew exact ingredients planks=" + workerPlanks
                        + " sticks=" + workerSticks + " warehousePlanks="
                        + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        + " warehouseSticks="
                        + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                        + " worker=" + shortPos(worker.blockPosition()));
                if ("withdrawn".equals(stopMode) && !restartedTool && !checkpointSaved) {
                    saveToolWithdrawalCheckpoint(level, worker);
                    return;
                }
            }
            if (main.is(Items.WOODEN_AXE)) {
                check(ingredientsHeldExact, "wooden axe appeared without first carrying exact ingredients");
                check(planks == expectedResidualPlanks() && sticks == expectedResidualSticks()
                                && workerPlanks == 0 && workerSticks == 0,
                        "tool ingredients were not consumed exactly by the craft: planks=" + planks
                                + " sticks=" + sticks + " workerPlanks=" + workerPlanks
                                + " workerSticks=" + workerSticks + " expectedResidual="
                                + expectedResidualPlanks() + "/" + expectedResidualSticks());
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
                craftGameTick = level.getGameTime();
                maxWoodenAxesSeen = axes;
                note("LUMBER-TOOL crafted wooden_axe tick=" + ticks + " worker=" + shortPos(worker.blockPosition())
                        + " realWorkbench=true ingredientsConsumed=true axes=1 damage=0"
                        + " restarted=" + restartedTool + " craftGameTick=" + craftGameTick);
            }
            return;
        }
        maxWoodenAxesSeen = Math.max(maxWoodenAxesSeen, axes);
        check(axes <= 1, "wooden axe was crafted more than once after a usable axe existed: " + axes);
        check(planks == expectedResidualPlanks() && sticks == expectedResidualSticks()
                        && workerPlanks == 0 && workerSticks == 0,
                "tool ingredients reappeared after the axe was crafted: planks=" + planks
                        + " sticks=" + sticks + " workerPlanks=" + workerPlanks + " workerSticks=" + workerSticks
                        + " expectedResidual=" + expectedResidualPlanks() + "/" + expectedResidualSticks());
        check(TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        == expectedResidualPlanks()
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                        == expectedResidualSticks(),
                "warehouse tool material changed after crafting: planks="
                        + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        + " sticks=" + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK));
        check(ingredientDropCount(level) == 0, "tool ingredients dropped after crafting");
    }

    private int expectedResidualPlanks() {
        return initialToolPlanks - RECIPE_PLANKS;
    }

    private int expectedResidualSticks() {
        return initialToolSticks - RECIPE_STICKS;
    }

    private void saveToolWithdrawalCheckpoint(ServerLevel level, CitizenEntity worker) {
        check("withdrawn".equals(stopMode) && !restartedTool, "tool withdrawal checkpoint mode mismatch");
        check(surplusToolInputs, "tool withdrawal checkpoint requires surplus real ingredients");
        check(ingredientsHeldExact, "tool withdrawal checkpoint reached before exact withdrawal");
        check(worker.countItem(TOOL_PLANKS) == RECIPE_PLANKS
                        && worker.countItem(TOOL_STICK) == RECIPE_STICKS,
                "tool withdrawal checkpoint lacks exact recipe in backpack: planks="
                        + worker.countItem(TOOL_PLANKS) + " sticks=" + worker.countItem(TOOL_STICK));
        check(worker.getMainHandItem().isEmpty() && woodenAxeTotal(level) == 0
                        && worker.countItem(WOODEN_AXE) == 0,
                "tool withdrawal checkpoint already has an axe: main=" + worker.getMainHandItem()
                        + " total=" + woodenAxeTotal(level));
        check(townItemTotal(level, TOOL_PLANKS) == initialToolPlanks
                        && townItemTotal(level, TOOL_STICK) == initialToolSticks,
                "tool withdrawal checkpoint changed total ingredients: planks="
                        + townItemTotal(level, TOOL_PLANKS) + "/" + initialToolPlanks + " sticks="
                        + townItemTotal(level, TOOL_STICK) + "/" + initialToolSticks);
        check(TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        == expectedResidualPlanks()
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                        == expectedResidualSticks(),
                "tool withdrawal checkpoint warehouse residual mismatch: planks="
                        + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        + " sticks=" + TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK));
        check(warehouseTotal(level) == 0, "tool withdrawal checkpoint unexpectedly deposited logs: "
                + warehouseTotal(level));
        check(level.getBlockState(sourcePos).is(Blocks.SPRUCE_LOG),
                "tool withdrawal checkpoint source log is missing: " + level.getBlockState(sourcePos));
        check(dropCount(level) == 0 && ingredientDropCount(level) == 0,
                "tool withdrawal checkpoint leaked drops: logs=" + dropCount(level)
                        + " ingredients=" + ingredientDropCount(level));
        check(workerMoved, "tool withdrawal checkpoint worker never moved");
        savedInventorySnapshot = inventorySnapshot(worker);
        savedTerrainDigest = terrainDigest(level, sourcePos);
        checkpointWorkerPos = worker.blockPosition().immutable();
        lumberjackName = worker.citizenName();
        checkpointSaved = true;
        saveToolMarker(level, worker);
        note("LUMBER-TOOL withdrawal checkpoint saved worker=" + lumberjackName + "/" + lumberjackId
                + " job=" + worker.jobId() + " inventory=" + savedInventorySnapshot
                + " warehouseLeft=oak_planks*" + expectedResidualPlanks() + "+stick*" + expectedResidualSticks()
                + " axes=0 sourceIntact=true terrainDigest=" + savedTerrainDigest.substring(0, 12)
                + " workerPos=" + shortPos(checkpointWorkerPos) + " gameTick=" + level.getGameTime());
        freezeAndFinish(level.getServer(), "PASS LUMBER-TOOL-WITHDRAWAL-STOP tick=" + ticks
                + " worker=" + lumberjackId + " held=oak_planks*" + RECIPE_PLANKS + "+stick*" + RECIPE_STICKS
                + " warehouseLeft=oak_planks*" + expectedResidualPlanks() + "+stick*" + expectedResidualSticks()
                + " axes=0 sourceIntact=true drops=0 gameTick=" + level.getGameTime()
                + " restart fixture ready " + run);
    }

    private void saveToolMarker(ServerLevel level, CitizenEntity worker) {
        Properties marker = new Properties();
        marker.setProperty("mode", "lumber-tool-withdrawn");
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("lumberCamp", lumberCamp.id.toString());
        marker.setProperty("lumberjack", lumberjackId);
        marker.setProperty("lumberjackName", lumberjackName);
        marker.setProperty("workerStart", Long.toString(workerStart.asLong()));
        marker.setProperty("checkpointWorkerPos", Long.toString(checkpointWorkerPos.asLong()));
        marker.setProperty("toolContainer", Long.toString(toolContainerPos.asLong()));
        marker.setProperty("source", Long.toString(sourcePos.asLong()));
        marker.setProperty("initialPlanks", Integer.toString(initialToolPlanks));
        marker.setProperty("initialSticks", Integer.toString(initialToolSticks));
        marker.setProperty("inventory", savedInventorySnapshot);
        marker.setProperty("terrainDigest", savedTerrainDigest);
        marker.setProperty("withdrawalTick", Integer.toString(ticks));
        marker.setProperty("withdrawalGameTick", Long.toString(withdrawalGameTick));
        marker.setProperty("workbench.count", Integer.toString(workbenches.size()));
        for (int i = 0; i < workbenches.size(); i++) {
            marker.setProperty("workbench." + i, Long.toString(workbenches.get(i).asLong()));
        }
        try (Writer writer = Files.newBufferedWriter(Path.of("lumber-" + run + ".txt"), StandardCharsets.UTF_8)) {
            marker.store(writer, "round 47 lumberjack tool withdrawal checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not write lumber tool marker", failure);
        }
        TownSavedData.get(level.getServer()).setDirty();
    }

    private Properties loadToolMarker() {
        Properties marker = new Properties();
        Path path = Path.of("lumber-" + resume + ".txt");
        check(Files.isRegularFile(path), "lumber tool marker missing: " + path);
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            marker.load(reader);
        } catch (Exception failure) {
            throw new AssertionError("could not read lumber tool marker", failure);
        }
        return marker;
    }

    private void restoreToolCheckpoint(ServerLevel level, MinecraftServer server) {
        Properties marker = loadToolMarker();
        check("lumber-tool-withdrawn".equals(marker.getProperty("mode")),
                "lumber tool marker mode mismatch: " + marker.getProperty("mode"));
        check(resume.equals(marker.getProperty("worldId")),
                "lumber tool marker world mismatch: " + marker.getProperty("worldId") + " vs " + resume);
        town = TownSavedData.get(server).byId(UUID.fromString(marker.getProperty("town")));
        check(town != null, "town missing after lumber tool restart");
        warehouse = town.buildings.get(UUID.fromString(marker.getProperty("warehouse")));
        lumberCamp = town.buildings.get(UUID.fromString(marker.getProperty("lumberCamp")));
        check(warehouse != null && warehouse.status == BuildingStatus.COMPLETE && warehouse.isOperational(),
                "warehouse missing or not operational after lumber tool restart");
        check(lumberCamp != null && lumberCamp.isOperational() && town.lumberCamp() != null
                        && town.lumberCamp().id.equals(lumberCamp.id),
                "lumber camp missing or not operational after lumber tool restart");
        lumberjackId = marker.getProperty("lumberjack", "");
        lumberjackName = marker.getProperty("lumberjackName", "");
        check(!lumberjackId.isBlank() && !lumberjackName.isBlank(),
                "lumber tool marker lost worker identity");
        workerStart = BlockPos.of(Long.parseLong(marker.getProperty("workerStart"))).immutable();
        checkpointWorkerPos = BlockPos.of(Long.parseLong(marker.getProperty("checkpointWorkerPos"))).immutable();
        toolContainerPos = BlockPos.of(Long.parseLong(marker.getProperty("toolContainer"))).immutable();
        sourcePos = BlockPos.of(Long.parseLong(marker.getProperty("source"))).immutable();
        initialToolPlanks = Integer.parseInt(marker.getProperty("initialPlanks"));
        initialToolSticks = Integer.parseInt(marker.getProperty("initialSticks"));
        check(initialToolPlanks == RECIPE_PLANKS * 2 && initialToolSticks == RECIPE_STICKS * 2,
                "lumber tool marker lost surplus-input checkpoint: " + initialToolPlanks + "/" + initialToolSticks);
        savedInventorySnapshot = marker.getProperty("inventory", "");
        savedTerrainDigest = marker.getProperty("terrainDigest", "");
        check(!savedInventorySnapshot.isBlank() && !savedTerrainDigest.isBlank(),
                "lumber tool marker lost inventory or terrain fingerprint");
        withdrawalGameTick = Long.parseLong(marker.getProperty("withdrawalGameTick"));
        workbenches.clear();
        workbenches.addAll(craftingTablesInBuilding(level, warehouse));
        workbenches.addAll(craftingTablesInBuilding(level, lumberCamp));
        int savedTables = Integer.parseInt(marker.getProperty("workbench.count", "-1"));
        check(savedTables == workbenches.size() && savedTables > 0,
                "workbench count changed across lumber tool restart: saved=" + savedTables
                        + " now=" + workbenches.size());
        for (int i = 0; i < savedTables; i++) {
            BlockPos saved = BlockPos.of(Long.parseLong(marker.getProperty("workbench." + i))).immutable();
            check(saved.equals(workbenches.get(i)),
                    "workbench position changed across lumber tool restart at " + i + ": "
                            + shortPos(saved) + " vs " + shortPos(workbenches.get(i)));
        }
        checkpointSaved = true;
        ingredientsHeldExact = true;
        note("LUMBER-TOOL restart loaded marker worker=" + lumberjackName + "/" + lumberjackId
                + " inventory=" + savedInventorySnapshot + " initial=oak_planks*" + initialToolPlanks
                + "+stick*" + initialToolSticks + " expectedWarehouseLeft=oak_planks*" + expectedResidualPlanks()
                + "+stick*" + expectedResidualSticks() + " toolContainer=" + shortPos(toolContainerPos)
                + " source=" + shortPos(sourcePos)
                + " checkpointWorkerPos=" + shortPos(checkpointWorkerPos)
                + " workbenches=" + workbenches.size() + " savedGameTick=" + marker.getProperty("withdrawalGameTick"));
    }

    private void verifyRestartStart(ServerLevel level, MinecraftServer server) {
        CitizenEntity worker = findCitizen(level, lumberjackId);
        check(worker != null, "same lumberjack missing after restart: " + lumberjackId);
        check(JOB.equals(worker.jobId()), "restart changed lumberjack job: " + worker.jobId());
        check(lumberjackName.equals(worker.citizenName()),
                "restart changed lumberjack name: " + worker.citizenName() + " vs " + lumberjackName);
        check(tallyLumberjacks(level, false) == 1, "restart expected exactly one legitimate lumberjack");
        check(!worker.civitasLegacyGoalScheduled(), "restart scheduled legacy goal for lumberjack");
        check(town.lumberCamp() != null && town.lumberCamp().isOperational() && town.jobSlots(JOB) > 0,
                "restart lost operating lumber camp or job slot");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "lumber tool restart lost default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "lumber tool restart lost NEW runtime");
        check(warehouseContainerPositions(level).contains(toolContainerPos),
                "restart lost real tool material container at " + shortPos(toolContainerPos));
        check(!workbenches.isEmpty(), "restart lost real workbenches");
        for (BlockPos table : workbenches) {
            check(level.getBlockState(table).is(Blocks.CRAFTING_TABLE),
                    "restart lost real crafting table at " + shortPos(table));
        }
        int workerPlanks = worker.countItem(TOOL_PLANKS);
        int workerSticks = worker.countItem(TOOL_STICK);
        int warehousePlanks = (int) TownStorage.count(
                TownStorage.warehouseContainers(level, town), TOOL_PLANKS);
        int warehouseSticks = (int) TownStorage.count(
                TownStorage.warehouseContainers(level, town), TOOL_STICK);
        check(workerPlanks == RECIPE_PLANKS && workerSticks == RECIPE_STICKS,
                "restart lost inherited recipe ingredients: planks=" + workerPlanks + " sticks=" + workerSticks);
        check(savedInventorySnapshot.equals(inventorySnapshot(worker)),
                "restart changed worker inventory: saved=" + savedInventorySnapshot + " now="
                        + inventorySnapshot(worker));
        check(worker.getMainHandItem().isEmpty() && woodenAxeTotal(level) == 0
                        && worker.countItem(WOODEN_AXE) == 0,
                "restart fabricated or equipped an axe before verification: main=" + worker.getMainHandItem()
                        + " total=" + woodenAxeTotal(level));
        check(warehousePlanks == expectedResidualPlanks() && warehouseSticks == expectedResidualSticks(),
                "restart changed real warehouse stock: planks=" + warehousePlanks + " sticks=" + warehouseSticks
                        + " expected=" + expectedResidualPlanks() + "/" + expectedResidualSticks());
        check(townItemTotal(level, TOOL_PLANKS) == initialToolPlanks
                        && townItemTotal(level, TOOL_STICK) == initialToolSticks,
                "restart changed total tool materials: planks=" + townItemTotal(level, TOOL_PLANKS)
                        + "/" + initialToolPlanks + " sticks=" + townItemTotal(level, TOOL_STICK)
                        + "/" + initialToolSticks);
        check(ingredientDropCount(level) == 0 && dropCount(level) == 0 && warehouseTotal(level) == 0,
                "restart injected or lost drops/logs: ingredientDrops=" + ingredientDropCount(level)
                        + " logDrops=" + dropCount(level) + " warehouseLogs=" + warehouseTotal(level));
        check(level.getBlockState(sourcePos).is(Blocks.SPRUCE_LOG),
                "restart changed source log before harvest: " + level.getBlockState(sourcePos));
        check(savedTerrainDigest.equals(terrainDigest(level, sourcePos)),
                "restart fixture modified terrain around source log");
        workerMoved = !worker.blockPosition().equals(workerStart);
        check(workerMoved, "restart worker position did not preserve prior movement");
        resumeGameTick = level.getGameTime();
        note("LUMBER-TOOL restart verified sameWorker=" + worker.citizenName() + "/" + worker.jobId() + "#"
                + lumberjackId.substring(0, 8) + " inventory=" + inventorySnapshot(worker)
                + " warehouseLeft=oak_planks*" + warehousePlanks + "+stick*" + warehouseSticks
                + " axes=0 sourceIntact=true terrainDigestUnchanged=true drops=0 noRefill=true"
                + " workerPos=" + shortPos(worker.blockPosition()) + " gameTick=" + resumeGameTick
                + " savedWithdrawalGameTick=" + withdrawalGameTick);
    }

    private static String inventorySnapshot(CitizenEntity worker) {
        List<String> slots = new ArrayList<>();
        for (int i = 0; i < worker.inventory().getContainerSize(); i++) {
            ItemStack stack = worker.inventory().getItem(i);
            if (!stack.isEmpty()) {
                slots.add(i + "#" + stackFingerprint(stack));
            }
        }
        return "main=" + stackFingerprint(worker.getMainHandItem()) + ";off="
                + stackFingerprint(worker.getOffhandItem()) + ";slots=" + String.join(",", slots);
    }

    private static String stackFingerprint(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "empty";
        }
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem())
                + "x" + stack.getCount() + "(damage=" + stack.getDamageValue() + ")";
    }

    private static String terrainDigest(ServerLevel level, BlockPos center) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -1; dy <= 3; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        BlockPos pos = center.offset(dx, dy, dz);
                        String sample = dx + "," + dy + "," + dz + "="
                                + level.getBlockState(pos) + "\n";
                        digest.update(sample.getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception failure) {
            throw new AssertionError("could not fingerprint terrain", failure);
        }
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

    private int replantBlockCount(ServerLevel level) {
        int total = 0;
        for (BlockPos pos : replantPlots) {
            if (level.getBlockState(pos).is(Blocks.OAK_SAPLING)) {
                total++;
            }
        }
        return total;
    }

    private int replantWarehouseCount(ServerLevel level) {
        return (int) TownStorage.count(TownStorage.warehouseContainers(level, town), REPLANT_ITEM);
    }

    private int replantDropCount(ServerLevel level) {
        AABB box = new AABB(town.center).inflate(96.0D, 48.0D, 96.0D);
        int total = 0;
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (drop.getItem().is(Items.OAK_SAPLING)) {
                total += drop.getItem().getCount();
            }
        }
        return total;
    }

    private long replantTrackedTotal(ServerLevel level, CitizenEntity worker) {
        return replantBlockCount(level) + replantWarehouseCount(level)
                + worker.countItem(REPLANT_ITEM) + replantDropCount(level);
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

    private boolean insideOtherBuilding(BlockPos pos, BuildingInstance owner) {
        for (BuildingInstance building : town.buildings.values()) {
            if (building != null && building != owner && building.contains(pos)) {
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

    private void freezeAndFinish(MinecraftServer server, String outcome) {
        server.tickRateManager().setFrozen(true);
        finish(outcome);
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
