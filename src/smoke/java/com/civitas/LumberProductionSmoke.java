package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.LumberCampReplant;
import com.civitas.ai.mc.NewTownLive;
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
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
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
    private static final String MATURE_LOG_ITEM = "minecraft:oak_log";
    private static final String REPLANT_CARRY_STOP = "sapling-carried";
    private static final String TRUNK_CARRY_STOP = "trunk-carried";
    private static final int MATURE_IMMATURE_GUARD_TICKS = 80;
    private static final int MATURE_POST_DEPOSIT_STABLE_TICKS = 40;
    private static final int MAX_REACHABLE_TRUNK_OFFSET = 2;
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
    private final boolean layoutProbe = "lumber-replant-layout-off".equals(scenario)
            || "lumber-replant-layout-on".equals(scenario);
    private final boolean layoutRandomTicksOn = "lumber-replant-layout-on".equals(scenario);
    private final int layoutRandomTickSpeed = layoutRandomTicksOn ? 3 : 0;
    private final int layoutWindowTicks = layoutRandomTicksOn ? 12000 : 6000;
    private final boolean northGate = "lumber-replant-gate-north".equals(scenario);
    private final boolean blockedGate = "lumber-replant-gate-blocked".equals(scenario);
    private final boolean yardGateProbe = "lumber-replant-gate".equals(scenario) || northGate || blockedGate;
    private int gateBlockedAt = -1;
    private int gateRestoredAt = -1;
    private final boolean replantCycle = "lumber-replant-cycle".equals(scenario)
            || "lumber-replant-cycle-missing".equals(scenario)
            || "lumber-replant-cycle-occupied".equals(scenario) || yardGateProbe;
    private final boolean cycleMissingControl = "lumber-replant-cycle-missing".equals(scenario);
    private final boolean cycleOccupiedControl = "lumber-replant-cycle-occupied".equals(scenario);
    private final boolean matureSurplusSapling = "lumber-replant-trunk".equals(scenario)
            || (replantCycle && !cycleMissingControl);
    private final boolean cycleExpectsReplant = matureSurplusSapling && !cycleOccupiedControl;
    private final boolean replantTrunk = "lumber-replant-mature".equals(scenario)
            || "lumber-replant-trunk".equals(scenario) || replantCycle;
    private final boolean replantMature = replantTrunk;
    private final boolean replantScenario = replantPositive || replantMissing || replantOccupied || replantMature;
    private final boolean replantCarryStop = replantPositive && REPLANT_CARRY_STOP.equals(stopMode);
    private final boolean trunkCarryStop = replantTrunk && !replantCycle && TRUNK_CARRY_STOP.equals(stopMode);
    private final boolean restartedReplant = resume != null && replantPositive;
    private final boolean restartedTrunk = resume != null && replantTrunk;
    private final FarmSeedsSmoke seeds = "farm-seeds".equals(scenario) ? new FarmSeedsSmoke() : null;
    private final FarmGrowthSmoke growth = ("farm-growth".equals(scenario) || "farm-water".equals(scenario)
            || "farm-market".equals(scenario)) ? new FarmGrowthSmoke() : null;
    private final FarmFieldSmoke field = "farm-field".equals(scenario) ? new FarmFieldSmoke() : null;
    private final FarmProductionSmoke farmProbe = "farm".equals(scenario) ? new FarmProductionSmoke() : null;
    private final FarmReliefSmoke relief = "farm-relief".equals(scenario) ? new FarmReliefSmoke() : null;
    private final FarmChainSmoke chain = "farm-chain".equals(scenario) ? new FarmChainSmoke() : null;
    private final FarmArrivalSmoke arrival = ("farm-arrival".equals(scenario) || "farm-reopen".equals(scenario)) ? new FarmArrivalSmoke() : null;
    private final boolean toolScenario = arrival != null || chain != null || relief != null || "farm-site".equals(scenario) || seeds != null || growth != null || field != null || farmProbe != null || "lumber-production".equals(scenario)
            || "lumber-tool".equals(scenario) || "lumber-tool-short".equals(scenario)
            || "lumber-tool-blocked".equals(scenario) || replantScenario || layoutProbe || "lumber-yard".equals(scenario);
    private final boolean shortMaterial = "lumber-tool-short".equals(scenario);
    private final boolean blockedWorkbench = "lumber-tool-blocked".equals(scenario);
    private final boolean toolFailure = shortMaterial || blockedWorkbench;
    private final boolean restartedTool = resume != null && "lumber-tool".equals(scenario);
    private final boolean restartedLumber = restartedTool || restartedReplant || restartedTrunk;
    private final boolean surplusToolInputs = "lumber-tool".equals(scenario)
            && (restartedTool || "withdrawn".equals(stopMode));
    private final List<BlockPos> workbenches = new ArrayList<>();
    private BlockPos toolContainerPos;
    private final List<BlockPos> replantPlots = new ArrayList<>();
    private BlockPos replantTarget;
    private final List<LayoutPlot> layoutPlots = new ArrayList<>();
    private final Map<BlockPos, BlockState> layoutInitialPlotStates = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> layoutLastPlotStates = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> layoutBaselineRegion = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> layoutSoilBaseline = new LinkedHashMap<>();
    private final Map<BlockPos, String> layoutSoilTransitions = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> layoutSetupOccupancy = new LinkedHashMap<>();
    private final Map<BlockPos, String> layoutTreeFillPositions = new LinkedHashMap<>();
    private final Map<BlockPos, String> layoutStructureChanges = new LinkedHashMap<>();
    private final Map<BlockPos, String> layoutStructureShapeChanges = new LinkedHashMap<>();
    private final Map<BlockPos, String> layoutGroundChanges = new LinkedHashMap<>();
    private final Map<BlockPos, Boolean> layoutGrownPlots = new LinkedHashMap<>();
    private final Map<BlockPos, Boolean> layoutLeafReplacedPlots = new LinkedHashMap<>();
    private final Map<BlockPos, Boolean> layoutSaplingsUnderCanopy = new LinkedHashMap<>();
    private final Map<BlockPos, Boolean> layoutStageAdvancedPlots = new LinkedHashMap<>();
    private final Map<BlockPos, Boolean> layoutVanishedPlots = new LinkedHashMap<>();
    private final Map<BlockPos, Integer> layoutPlotStageEvents = new LinkedHashMap<>();
    private final Map<BlockPos, Integer> layoutPlotGrowthTick = new LinkedHashMap<>();
    private final Map<BlockPos, Long> layoutPlotGrowthGameTick = new LinkedHashMap<>();
    private int layoutInitialSaplings = -1;
    private int layoutInitialWarehouseSaplings = -1;
    private int layoutInitialWorkerSaplings = -1;
    private int layoutInitialDrops = -1;
    private int layoutInitialStage0 = -1;
    private int layoutInitialStage1 = -1;
    private int layoutInitialRegionBlocks = -1;
    private int layoutInitialRegionStructures = -1;
    private int layoutTreeScanMinX;
    private int layoutTreeScanMaxX;
    private int layoutTreeScanMinZ;
    private int layoutTreeScanMaxZ;
    private int layoutLastRegionScanTick = -1;
    private long layoutFirstStageGameTick = -1L;
    private long layoutFirstGrowthGameTick = -1L;
    private int layoutFirstStageTick = -1;
    private int layoutFirstGrowthTick = -1;
    private int layoutNpcOakDeposits;
    private int layoutNpcOakCarriedMax;
    private int layoutNpcOakDropsMax;
    private int layoutSaplingWithdrawals;
    private int layoutSaplingPlacements;
    private int layoutLastWorkerSaplings;
    private int layoutMaxWorkerSaplings;
    private int layoutLastWarehouseSaplings;
    private int layoutMaxWarehouseSaplings;
    private int layoutLastWarehouseOak = -1;
    private boolean layoutProbeSetupLogged;
    private int initialReplantBlocks = -1;
    private int initialReplantWarehouse = -1;
    private int initialReplantTotal = -1;
    private boolean replantWithdrawalSeen;
    private boolean replantHeldSeen;
    private boolean replantPlacementSeen;
    private int replantWithdrawTick = -1;
    private int replantPlacedTick = -1;
    private long replantPlacedGameTick = -1L;
    private BlockPos replantWithdrawWorkerPos;
    private BlockPos replantPlaceWorkerPos;
    private double minReplantDistanceSq = Double.MAX_VALUE;
    private int maxReplantHeld;
    private boolean replantRestartVerified;
    private boolean replantRestartHeldSeen;
    private final Map<BlockPos, BlockState> protectedStructureLogs = new LinkedHashMap<>();
    private int protectedOakLogs;
    private int protectedStructureLogCount;
    private boolean matureWithdrawSeen;
    private boolean matureHeldSeen;
    private boolean maturePlacedSeen;
    private boolean matureGuardComplete;
    private boolean matureGrowthSeen;
    private boolean matureChoppedSeen;
    private boolean matureCarryingSeen;
    private int matureWithdrawTick = -1;
    private int maturePlacedTick = -1;
    private int matureGrowthTick = -1;
    private int matureChoppedTick = -1;
    private int matureDepositTick = -1;
    private long matureWithdrawGameTick = -1L;
    private long maturePlacedGameTick = -1L;
    private long matureGrowthGameTick = -1L;
    private long matureChoppedGameTick = -1L;
    private BlockPos matureWithdrawWorkerPos;
    private BlockPos maturePlaceWorkerPos;
    private BlockPos matureChopWorkerPos;
    private BlockPos matureDepositContainer;
    private int matureGrowthAttempts = -1;
    private int matureTrunkLogs = -1;
    private int matureTreeLeaves = -1;
    private double matureMinTargetDistanceSq = Double.MAX_VALUE;
    private final Map<BlockPos, BlockState> matureTreeLogStates = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> matureVanillaReplacedPlots = new LinkedHashMap<>();
    private final Map<BlockPos, Integer> lastOakWarehouseCounts = new LinkedHashMap<>();
    private final Map<BlockPos, Boolean> reachedOakWarehousePositions = new LinkedHashMap<>();
    private final List<BlockPos> matureTrunkPositions = new ArrayList<>();
    private final List<MatureHarvest> matureHarvestEvents = new ArrayList<>();
    private final List<MatureDeposit> matureDepositEvents = new ArrayList<>();
    private int matureWarehouseSeen;
    private int matureStableTicks;
    private int matureLastProgressTick = -1;
    private boolean cycleOccupiedInjected;
    private boolean cycleReplantWithdrawSeen;
    private boolean cycleReplantHeldSeen;
    private boolean cycleReplantPlacedSeen;
    private int cycleReplantWithdrawTick = -1;
    private int cycleReplantPlacedTick = -1;
    private long cycleReplantWithdrawGameTick = -1L;
    private long cycleReplantPlacedGameTick = -1L;
    private BlockPos cycleReplantWithdrawWorkerPos;
    private BlockPos cycleReplantPlaceWorkerPos;
    private BlockPos yardGateGap;
    private BlockPos yardGateSide;
    private BlockState yardGateGapInitial;
    private BlockState yardGateSideInitial;
    private BlockPos yardGateLastPos;
    private BlockPos yardGateLastGatePos;
    private boolean yardGateInside;
    private boolean yardGateSeenOutside;
    private boolean yardGateSeenInside;
    private int yardGateEntries;
    private int yardGateExits;
    private int yardGateSaplingEntries;
    private int yardGateLogCarryExits;
    private int yardOffGateCrossings;
    private int yardOffGateSaplingCrossings;
    private int yardOffGateLogCarryCrossings;
    private final List<String> yardOffGateSamples = new ArrayList<>();
    private int yardGateFirstEntryTick = -1;
    private int yardGateFirstExitTick = -1;
    private final List<Integer> yardGateEntryTicks = new ArrayList<>();
    private final List<Integer> yardGateExitTicks = new ArrayList<>();
    private int fixtureOpenedCampDoors = -1;
    private final Map<BlockPos, String> yardGateFootprints = new LinkedHashMap<>();
    private final Map<BlockPos, String> yardGateRoofStates = new LinkedHashMap<>();
    private int initialToolPlanks = -1;
    private int initialToolSticks = -1;
    private boolean ingredientsHeldExact;
    private boolean toolCraftedSeen;
    private int firstToolCraftTick = -1;
    private int maxWoodenAxesSeen;
    private boolean workbenchConfirmed;
    private boolean resumeRestored;
    private boolean checkpointSaved;
    private boolean trunkRestartVerified;
    private boolean trunkRestartCarriedSeen;
    private int trunkHarvestsAtResume = -1;
    private int trunkDepositsAtResume = -1;
    private String lumberjackName = "";
    private String savedInventorySnapshot = "";
    private String savedTerrainDigest = "";
    private BlockPos checkpointWorkerPos;
    private double checkpointWorkerX;
    private double checkpointWorkerY;
    private double checkpointWorkerZ;
    private long withdrawalGameTick = -1L;
    private long replantWithdrawGameTick = -1L;
    private long craftGameTick = -1L;
    private long resumeGameTick = -1L;

    private record MatureHarvest(BlockPos pos, int tick, long gameTick, BlockPos workerPos,
                                 double distanceSq, int axeDamage) {
    }

    private record MatureDeposit(int total, int tick, long gameTick, BlockPos container,
                                 boolean workerInReach) {
    }

    private record LayoutPlot(BlockPos pos, int localX, int localZ, String row) {
    }

    public LumberProductionSmoke() {
        if (run == null || !toolScenario) {
            return;
        }
        if (!UUID.fromString(run).toString().equals(run)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::beforeTick);
        if (growth != null) NeoForge.EVENT_BUS.addListener(growth::chat);
        NeoForge.EVENT_BUS.addListener(this::server);
        deadline = System.nanoTime() + (growth != null ? 3_000_000_000_000L : layoutProbe ? 480_000_000_000L : 360_000_000_000L);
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
                    new WorldOptions(42L, false, false), access -> {
                        var dimensions = access.registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                                .createWorldDimensions();
                        if (relief != null) return dimensions.replaceOverworldGenerator(access,
                                FarmReliefSmoke.forest(access.registryOrThrow(Registries.BIOME)));
                        return chain == null && seeds == null && growth == null && field == null && farmProbe == null ? dimensions : dimensions.replaceOverworldGenerator(access,
                                FarmProductionSmoke.flat(access.registryOrThrow(Registries.BIOME)));
                    }, title);
        }
    }

    private void beforeTick(ServerTickEvent.Pre event) {
        if (finished || !restartedLumber || resumeRestored) {
            return;
        }
        MinecraftServer server = event.getServer();
        if (!world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        try {
            ServerLevel level = server.overworld();
            if (restartedTrunk) {
                restoreTrunkCheckpoint(level, server);
                verifyTrunkRestartStart(level, server);
            } else if (restartedReplant) {
                restoreReplantCheckpoint(level, server);
                verifyReplantRestartStart(level, server);
            } else {
                restoreToolCheckpoint(level, server);
                verifyRestartStart(level, server);
            }
            server.tickRateManager().setTickRate(TICK_RATE);
            resumeRestored = true;
        } catch (Throwable failure) {
            Civitas.LOGGER.error(restartedTrunk
                    ? "Lumber trunk restart fixture failed before tick"
                    : restartedReplant
                    ? "Lumber replant restart fixture failed before tick"
                    : "Lumber tool restart fixture failed before tick", failure);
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
            if (arrival != null) {
                if (ticks < 30) return;
                town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                String result = "farm-reopen".equals(scenario) ? arrival.reopen(level, town, ticks, this::note)
                        : arrival.tick(level, player, town, ticks, this::placeCompleted, this::note);
                if (result != null) finish(result);
                return;
            }
            if (relief != null) {
                if (ticks < 20) return;
                if (resume != null) {
                    if (ticks < 40) return;
                    town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    String result = relief.reopen(level, town, resume);
                    if (result != null) finish(result);
                } else if (town == null) {
                    if (relief.gather(level, player, ticks)) setup(level, server, player);
                } else {
                    String result = relief.tick(level, town, run);
                    if (result != null) finish(result);
                }
                return;
            }
            if (seeds != null && ticks > 20) {
                String result = seeds.tick(level, town, ticks, this::note);
                if (result != null) freezeAndFinish(server, result);
                return;
            }
            if (growth != null && ticks > 20) {
                String result = growth.tick(level, town, ticks, this::note);
                if (result != null) {
                    growth.restore(level, ticks);
                    freezeAndFinish(server, result);
                }
                return;
            }
            if (chain != null && ticks > 20) {
                String result = chain.tick(level, town, ticks, this::placeCompleted, this::note);
                if (result != null) finish(result);
                return;
            }
            if (field != null && ticks > 20) {
                String outcome = field.tick(level, town, ticks, this::note);
                if (outcome != null) freezeAndFinish(server, outcome);
                return;
            }
            if (farmProbe != null && (resume != null || ticks > 20)) {
                if (resume != null && ticks == 1) {
                    farmProbe.restore(level, player, resume);
                    server.tickRateManager().setTickRate(TICK_RATE);
                }
                String result = farmProbe.tick(level, player, ticks, run, this::note);
                if (result != null) freezeAndFinish(server, result);
                return;
            }
            if (restartedLumber) {
                if (!resumeRestored) {
                    if (restartedTrunk) {
                        restoreTrunkCheckpoint(level, server);
                        verifyTrunkRestartStart(level, server);
                    } else if (restartedReplant) {
                        restoreReplantCheckpoint(level, server);
                        verifyReplantRestartStart(level, server);
                    } else {
                        restoreToolCheckpoint(level, server);
                        verifyRestartStart(level, server);
                    }
                    server.tickRateManager().setTickRate(TICK_RATE);
                    resumeRestored = true;
                    note(restartedTrunk
                            ? "LUMBER-REPLANT-TRUNK restart restored after first runtime tick"
                            : restartedReplant
                            ? "LUMBER-REPLANT restart restored after first runtime tick"
                            : "LUMBER-TOOL restart restored after first runtime tick");
                }
                monitor(level, server);
                return;
            }
            if (ticks < 20) {
                return;
            }
            if (ticks == 20) {
                if (growth != null && resume != null) {
                    town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    growth.resume(level, town, this::placeCompleted, this::note);
                    return;
                }
                setup(level, server, player);
                return;
            }
            monitor(level, server);
        } catch (Throwable failure) {
            if (growth != null) growth.restore(level, ticks);
            Civitas.LOGGER.error("Lumber production fixture failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void setup(ServerLevel level, MinecraftServer server, ServerPlayer player) {
        check(stopMode.isBlank() || "lumber-tool".equals(scenario) || replantCarryStop || trunkCarryStop,
                "lumberStop only supports lumber-tool, lumber-replant sapling-carried or mature trunk-carried: "
                        + stopMode);
        check(!"withdrawn".equals(stopMode) || "lumber-tool".equals(scenario),
                "lumberStop=withdrawn requires scenario=lumber-tool");
        check(!REPLANT_CARRY_STOP.equals(stopMode) || replantPositive,
                "lumberStop=sapling-carried requires scenario=lumber-replant");
        check(!TRUNK_CARRY_STOP.equals(stopMode) || replantTrunk,
                "lumberStop=trunk-carried requires scenario=lumber-replant-trunk or lumber-replant-mature");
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
        if (layoutProbe) {
            for (BuildingInstance existing : town.buildings.values()) {
                if (existing != null && existing.type() != null) {
                    TownStructures.clearSite(level, existing, false);
                }
            }
        }
        town.buildings.clear();
        town.proposals.clear();
        town.stock.clear();
        town.stockMigrated = true;
        if (layoutProbe) {
            level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(layoutRandomTickSpeed, server);
            check(level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) == layoutRandomTickSpeed,
                    "could not set the isolated layout probe randomTickSpeed");
        }
        if (replantTrunk) {
            level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
            check(level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) == 0,
                    "could not isolate randomTickSpeed for the replant cycle fixture");
        }

        warehouse = placeCompleted(level, town, "warehouse",
                town.center.getX() - 42, town.center.getZ() - 8);
        if (relief != null) {
            var modes = CivitasAiSavedData.getIfPresent(server);
            check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                    && CivitasAiRuntime.get(level).drivesThisLevel(), "expected NEW");
            relief.bind(level, town, player);
            return;
        }
        if ("farm-site".equals(scenario)) {
            var modes = CivitasAiSavedData.getIfPresent(server);
            check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                    && CivitasAiRuntime.get(level).drivesThisLevel(), "farm-site requires NEW");
            placeCompleted(level, town, "town_hall", hall.originX, hall.originZ);
            com.civitas.town.FarmSiteSmoke.run(level, town, player);
            finish("PASS FARM-SITE RUN NEW changed=true approvals=1 food=0 charged=0");
            return;
        }
        if (seeds != null) {
            seeds.setup(level, town);
            return;
        }
        if (growth != null) {
            growth.setup(level, town, this::note);
            return;
        }
        if (chain != null || field != null || farmProbe != null) {
            var farm = placeCompleted(level, town, "farm", town.center.getX() + 10, town.center.getZ() - 8);
            if (chain != null) {
                chain.setup(level, town, farm);
                return;
            }
            if (field != null) {
                for (int i = 0; i < 2; i++) check(TownManager.debugSpawnCitizen(player, town, "civitas:farmer"), "farmer");
                check(town.workers("civitas:farmer") == 2, "missing farmers");
                field.setup(level, town, farm);
                return;
            }
            farmProbe.setup(level, player, town, farm, toolDockContainer(level));
            server.tickRateManager().setTickRate(TICK_RATE);
            return;
        }
        if ("lumber-yard".equals(scenario)) {
            CivitasAiSavedData modes = CivitasAiSavedData.getIfPresent(server);
            check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                    && CivitasAiRuntime.get(level).drivesThisLevel(), "yard fixture requires NEW");
            LumberYardSmoke.run(level, town, warehouse);
            finish("PASS LUMBER-YARD NEW levels=4 facings=4 completed=16 repaired=16 warehouse=pass");
            return;
        }
        lumberCamp = placeCompleted(level, town, "lumber_camp",
                town.center.getX() + 22, town.center.getZ() - 11);
        check(town.lumberCamp() != null && town.lumberCamp().id.equals(lumberCamp.id),
                "completed lumber camp was not found as the town lumber camp");
        check(lumberCamp.isOperational(), "lumber camp is not operational");
        check(town.jobSlots(JOB) >= 1, "lumber camp created no legitimate lumberjack job slot");
        if (replantScenario) {
            prepareReplantFixture(level);
        }
        if (yardGateProbe) {
            prepareYardGateProbe(level);
        }
        if (layoutProbe) {
            prepareLayoutProbe(level);
        }
        if (replantMature) {
            captureProtectedStructureLogs(level);
        }
        check(TownStorage.warehouseContainers(level, town).size() >= 1,
                "completed warehouse has no real containers");
        workbenches.addAll(craftingTablesInBuilding(level, warehouse));
        workbenches.addAll(craftingTablesInBuilding(level, lumberCamp));
        check(!workbenches.isEmpty(), "completed warehouse and lumber camp have no real crafting table");
        // The gate fixture must not open or modify any door for the NPC.
        int openedCampDoors = yardGateProbe ? 0 : openWoodenDoorsInBuilding(level, lumberCamp);
        fixtureOpenedCampDoors = openedCampDoors;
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
        if (replantMature) {
            check(townItemTotal(level, MATURE_LOG_ITEM) == 0,
                    "mature-tree fixture unexpectedly started with oak logs in town stock");
        }
        Container toolChest = toolDockContainer(level);
        check(toolChest instanceof BlockEntity, "warehouse dock container is missing");
        toolContainerPos = ((BlockEntity) toolChest).getBlockPos().immutable();
        int seededPlanks = layoutProbe ? 0 : shortMaterial ? 2 : surplusToolInputs ? RECIPE_PLANKS * 2 : RECIPE_PLANKS;
        int seededSticks = layoutProbe ? 0 : surplusToolInputs ? RECIPE_STICKS * 2 : RECIPE_STICKS;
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
            int seededSaplings = replantCarryStop ? 2
                    : matureSurplusSapling ? 2
                    : replantPositive || replantMature || replantOccupied ? 1 : 0;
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
        if (replantCycle) {
            verifyCycleReplantSeed(level, worker);
        }
        if (layoutProbe) {
            initialReplantBlocks = layoutInitialSaplings;
            initialReplantWarehouse = layoutInitialWarehouseSaplings;
            initialReplantTotal = layoutInitialSaplings + layoutInitialWarehouseSaplings;
            replantPlots.addAll(layoutPlots.stream().map(LayoutPlot::pos).toList());
            check(layoutProbeSetupLogged, "layout probe did not capture its authored nursery");
            check(worker.countItem(REPLANT_ITEM) == layoutInitialWorkerSaplings
                            && replantDropCount(level) == layoutInitialDrops
                            && replantWarehouseCount(level) == layoutInitialWarehouseSaplings,
                    "layout probe inventory changed between setup and first tick");
        }

        workerStart = worker.blockPosition().immutable();
        if (yardGateProbe) {
            yardGateLastPos = workerStart.immutable();
            yardGateInside = lumberCamp.contains(yardGateLastPos);
            check(!yardGateInside, "gate fixture worker started inside the lumber camp: "
                    + shortPos(yardGateLastPos));
            yardGateSeenOutside = true;
        }
        if (!replantMature && !layoutProbe) {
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
            check(workerStart.distSqr(sourcePos) > 16.0D, "lumberjack spawned already next to source log");
        }

        server.tickRateManager().setTickRate(TICK_RATE);
        if (replantMature) {
            matureLastProgressTick = ticks;
        }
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
                + (layoutProbe ? " layoutProbe=true randomTickSpeed="
                + level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING)
                + " windowTicks=" + layoutWindowTicks + " worldSeed=" + level.getSeed()
                + " gameTime=" + level.getGameTime() + " dayTime=" + level.getDayTime() : "")
                + (replantMature ? " matureLog=" + MATURE_LOG_ITEM
                + " protectedOakLogs=" + protectedOakLogs
                + " protectedStructureLogs=" + protectedStructureLogCount
                + " growthAccelerator=test-side-vanilla-bonemeal"
                + " randomTickSpeed=" + level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) : "")
                + (replantScenario ? " replantPlots=" + replantPlots.size()
                + " replantTarget=" + shortPos(replantTarget)
                + " initialReplantBlocks=" + initialReplantBlocks
                + " initialReplantWarehouse=" + initialReplantWarehouse
                + " initialReplantTotal=" + initialReplantTotal
                + " surplusSapling=" + (replantCarryStop || matureSurplusSapling) : ""));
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
        // The gate probe uses a nursery plot well inside the v23 footprint so the
        // lumberjack cannot service it from outside the perimeter. The ordinary
        // R54 cycle keeps its existing first-plot behavior unchanged.
        BlockPos wantedTarget = yardGateProbe
                ? TownStructures.worldPos(lumberCamp, 7, 1, 5).immutable()
                : replantPlots.getFirst().immutable();
        check(replantPlots.contains(wantedTarget),
                "replant fixture target is not one of the owned nursery plots: " + shortPos(wantedTarget));
        replantTarget = wantedTarget;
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

    /**
     * Record both rotated v23 openings before the NPC moves. Only the closure
     * scenario temporarily obstructs them, restoring the captured states.
     */
    private void prepareYardGateProbe(ServerLevel level) {
        check(lumberCamp.blueprintVersion >= 23,
                "yard gate probe requires the v23 single-ring blueprint, got " + lumberCamp.blueprintVersion);
        yardGateGap = SitePlots.perimeterEntrance(lumberCamp).immutable();
        Direction outward = TownStructures.doorFacing(lumberCamp.facing);
        yardGateSide = yardGateGap.relative(outward.getClockWise()).immutable();
        yardGateGapInitial = level.getBlockState(yardGateGap.above());
        yardGateSideInitial = level.getBlockState(yardGateSide.above());
        check(yardGateGapInitial.isAir() && yardGateSideInitial.isAir(),
                "v23 yard gate standing cells are not open: gap=" + shortPos(yardGateGap.above())
                        + " state=" + yardGateGapInitial + " side=" + shortPos(yardGateSide.above())
                        + " state=" + yardGateSideInitial);
        check(SitePlots.isEntrance(lumberCamp, yardGateGap.getX(), yardGateGap.getZ())
                        && SitePlots.isEntrance(lumberCamp, yardGateSide.getX(), yardGateSide.getZ()),
                "v23 yard gate cells are not recognized as the perimeter entrance");
        check(!lumberCamp.contains(yardGateGap.above()) && !lumberCamp.contains(yardGateSide.above()),
                "yard gate standing cells unexpectedly lie inside the building footprint");
        yardGateFootprints.clear();
        yardGateRoofStates.clear();
        for (int x = -2; x <= 22; x++) {
            for (int z = -2; z <= 25; z++) {
                BlockPos at = TownStructures.worldPos(lumberCamp, x, 0, z);
                yardGateFootprints.put(at.immutable(), level.getBlockState(at).getBlock().builtInRegistryHolder()
                        .key().location() + "|" + level.getBlockState(at.above()).getBlock()
                        .builtInRegistryHolder().key().location());
            }
        }
        for (int y = 4; y <= 7; y++) {
            for (int x = 0; x <= 20; x++) {
                for (int z = 0; z <= 22; z++) {
                    BlockPos at = TownStructures.worldPos(lumberCamp, x, y, z);
                    yardGateRoofStates.put(at.immutable(), level.getBlockState(at).getBlock()
                            .builtInRegistryHolder().key().location().toString());
                }
            }
        }
        note("LUMBER-REPLANT-GATE prepared gapGround=" + shortPos(yardGateGap) + " gapFeet="
                + shortPos(yardGateGap.above()) + " sideGround=" + shortPos(yardGateSide) + " sideFeet="
                + shortPos(yardGateSide.above()) + " gapState=" + yardGateGapInitial + " sideState="
                + yardGateSideInitial + " outward=" + outward + " openedCampDoors=0 target="
                + shortPos(replantTarget) + " targetInsideCamp=" + lumberCamp.contains(replantTarget));
    }

    private void monitorLayout(ServerLevel level, MinecraftServer server, CitizenEntity worker) {
        check(level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) == layoutRandomTickSpeed,
                "layout probe randomTickSpeed changed during the run");
        verifyProtectedStructureLogs(level, "nursery layout probe");
        int saplings = 0;
        int grownLogs = 0;
        int leafReplaced = 0;
        int stage0 = 0;
        int stage1 = 0;
        for (LayoutPlot plot : layoutPlots) {
            BlockState state = level.getBlockState(plot.pos());
            if (state.is(Blocks.OAK_SAPLING)) {
                saplings++;
                if (state.getValue(net.minecraft.world.level.block.SaplingBlock.STAGE) == 0) {
                    stage0++;
                } else {
                    stage1++;
                }
            } else if (state.is(Blocks.OAK_LOG)) {
                grownLogs++;
                if (!Boolean.TRUE.equals(layoutGrownPlots.get(plot.pos()))) {
                    recordLayoutNaturalGrowth(level, plot,
                            blockStateFingerprint(layoutInitialPlotStates.get(plot.pos())) + " -> "
                                    + blockStateFingerprint(state), ticks, level.getGameTime());
                }
            } else if (state.is(Blocks.OAK_LEAVES)) {
                leafReplaced++;
                layoutLeafReplacedPlots.put(plot.pos(), true);
            }
        }
        int warehouseSaplings = replantWarehouseCount(level);
        int carriedSaplings = worker.countItem(REPLANT_ITEM);
        int drops = replantDropCount(level);
        int total = saplings + warehouseSaplings + carriedSaplings + drops;
        layoutMaxWorkerSaplings = Math.max(layoutMaxWorkerSaplings, carriedSaplings);
        layoutMaxWarehouseSaplings = Math.max(layoutMaxWarehouseSaplings, warehouseSaplings);
        if (carriedSaplings > layoutLastWorkerSaplings) {
            layoutSaplingWithdrawals += carriedSaplings - layoutLastWorkerSaplings;
            note("LUMBER-NURSERY-LAYOUT npc-sapling-withdraw tick=" + ticks + " gameTick="
                    + level.getGameTime() + " worker=" + shortPos(worker.blockPosition())
                    + " workerSaplings=" + carriedSaplings + " warehouseSaplings=" + warehouseSaplings
                    + " activity=" + worker.activity());
        } else if (carriedSaplings < layoutLastWorkerSaplings) {
            layoutSaplingPlacements += layoutLastWorkerSaplings - carriedSaplings;
            note("LUMBER-NURSERY-LAYOUT npc-sapling-place tick=" + ticks + " gameTick="
                    + level.getGameTime() + " worker=" + shortPos(worker.blockPosition())
                    + " workerSaplings=" + carriedSaplings + " warehouseSaplings=" + warehouseSaplings
                    + " activity=" + worker.activity() + " states=" + layoutStateSummary(level));
        }
        layoutLastWorkerSaplings = carriedSaplings;
        layoutLastWarehouseSaplings = warehouseSaplings;
        int oakWarehouse = (int) oakWarehouseTotal(level);
        int oakCarried = worker.countItem(MATURE_LOG_ITEM);
        int oakDrops = itemDropCount(level, Items.OAK_LOG);
        layoutNpcOakCarriedMax = Math.max(layoutNpcOakCarriedMax, oakCarried);
        layoutNpcOakDropsMax = Math.max(layoutNpcOakDropsMax, oakDrops);
        if (oakWarehouse > layoutLastWarehouseOak) {
            layoutNpcOakDeposits += oakWarehouse - layoutLastWarehouseOak;
            note("LUMBER-NURSERY-LAYOUT npc-oak-deposit tick=" + ticks + " gameTick=" + level.getGameTime()
                    + " warehouseOakLogs=" + oakWarehouse + " worker=" + shortPos(worker.blockPosition())
                    + " workerOakCarried=" + oakCarried + " workerActivity=" + worker.activity());
        }
        layoutLastWarehouseOak = oakWarehouse;
        for (LayoutPlot plot : layoutPlots) {
            BlockState state = level.getBlockState(plot.pos());
            BlockState previous = layoutLastPlotStates.get(plot.pos());
            if (state.equals(previous)) {
                continue;
            }
            layoutLastPlotStates.put(plot.pos(), state);
            String transition = blockStateFingerprint(previous) + " -> " + blockStateFingerprint(state);
            if (state.is(Blocks.OAK_SAPLING) && previous.is(Blocks.OAK_SAPLING)) {
                int before = previous.getValue(net.minecraft.world.level.block.SaplingBlock.STAGE);
                int after = state.getValue(net.minecraft.world.level.block.SaplingBlock.STAGE);
                if (after > before) {
                    layoutStageAdvancedPlots.put(plot.pos(), true);
                    layoutPlotStageEvents.merge(plot.pos(), 1, Integer::sum);
                    if (layoutFirstStageTick < 0) {
                        layoutFirstStageTick = ticks;
                        layoutFirstStageGameTick = level.getGameTime();
                    }
                    note("LUMBER-NURSERY-LAYOUT stage-advance tick=" + ticks + " gameTick="
                            + level.getGameTime() + " pos=" + shortPos(plot.pos()) + " local="
                            + plot.localX() + "," + plot.localZ() + " row=" + plot.row()
                            + " transition=" + transition + " randomTickSpeed="
                            + level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING)
                            + " fixtureBonemealUsed=false");
                }
            } else if (state.is(Blocks.OAK_LOG) && previous.is(Blocks.OAK_SAPLING)) {
                recordLayoutNaturalGrowth(level, plot, transition, ticks, level.getGameTime());
            } else if (state.isAir() || state.canBeReplaced()) {
                if (state.isAir()) {
                    layoutVanishedPlots.put(plot.pos(), true);
                }
                note("LUMBER-NURSERY-LAYOUT plot-lost-sapling tick=" + ticks + " gameTick="
                        + level.getGameTime() + " pos=" + shortPos(plot.pos()) + " local="
                        + plot.localX() + "," + plot.localZ() + " row=" + plot.row() + " transition="
                        + transition + " warehouseSaplings=" + warehouseSaplings + " carriedSaplings="
                        + carriedSaplings + " drops=" + drops + " worker=" + shortPos(worker.blockPosition())
                        + " workerSapling=" + carriedSaplings + " activity=" + worker.activity());
            } else {
                note("LUMBER-NURSERY-LAYOUT plot-other-change tick=" + ticks + " gameTick="
                        + level.getGameTime() + " pos=" + shortPos(plot.pos()) + " row=" + plot.row()
                        + " transition=" + transition + " column=" + layoutColumnSummary(level, plot.pos())
                        + " below=" + blockStateFingerprint(level.getBlockState(plot.pos().below()))
                        + " worker=" + shortPos(worker.blockPosition()) + " workerSapling="
                        + carriedSaplings + " warehouseSapling=" + warehouseSaplings
                        + " drops=" + drops + " dropOak=" + oakDrops + " context="
                        + layoutPlotContext(level, plot.pos()));
            }
        }
        // Every authored plot is classified from its current block: oak sapling, oak log
        // grown from that sapling, or oak leaves that replaced the sapling slot (which is
        // allowed to be replaced by a neighbouring tree's vanilla canopy). A real removal
        // leaves the slot air/replaceable and must show up in inventory, drops or NPC
        // replant events instead of being silently counted as growth.
        check(total + grownLogs + leafReplaced == layoutInitialSaplings + layoutInitialWarehouseSaplings,
                "layout probe sapling stock drifted: saplings=" + saplings + " grownLogs=" + grownLogs
                        + " leafReplaced=" + leafReplaced + " warehouse=" + warehouseSaplings + " carried="
                        + carriedSaplings + " drops=" + drops + " expected="
                        + (layoutInitialSaplings + layoutInitialWarehouseSaplings) + " grownEvents="
                        + countLayoutFlags(layoutGrownPlots) + " withdrawals=" + layoutSaplingWithdrawals
                        + " placements=" + layoutSaplingPlacements + " tick=" + ticks + " gameTick="
                        + level.getGameTime() + " states=" + layoutStateSummary(level));
        if (ticks % 100 == 0 && ticks - layoutLastRegionScanTick >= 100) {
            scanLayoutRegion(level, worker);
            layoutLastRegionScanTick = ticks;
            if (ticks % 1000 == 0) {
                note("LUMBER-NURSERY-LAYOUT progress tick=" + ticks + " gameTick=" + level.getGameTime()
                        + " randomTickSpeed=" + level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING)
                        + " saplingBlocks=" + saplings + " grownLogBlocks=" + grownLogs
                        + " leafReplacedBlocks=" + leafReplaced + " stage0=" + stage0 + " stage1=" + stage1
                        + " warehouseSaplings=" + warehouseSaplings + " workerSaplings=" + carriedSaplings
                        + " drops=" + drops + " stageAdvancedPlots="
                        + countLayoutFlags(layoutStageAdvancedPlots) + " grownEvents="
                        + countLayoutFlags(layoutGrownPlots) + " saplingsUnderCanopy="
                        + countLayoutFlags(layoutSaplingsUnderCanopy)
                        + " vanished=" + countLayoutFlags(layoutVanishedPlots)
                        + " npcOakCarried=" + oakCarried + " warehouseOak=" + oakWarehouse
                        + " dropsOak=" + oakDrops + " worker=" + shortPos(worker.blockPosition())
                        + " activity=" + worker.activity() + " states=" + layoutStateSummary(level));
            }
        }
        if (ticks >= layoutWindowTicks) {
            scanLayoutRegion(level, worker);
            finishLayoutProbe(level, server, worker);
        }
    }

    private void scanLayoutRegion(ServerLevel level, CitizenEntity worker) {
        int structureChanges = 0;
        int shapeOnlyChanges = 0;
        for (Map.Entry<BlockPos, BlockState> entry : layoutBaselineRegion.entrySet()) {
            BlockPos pos = entry.getKey();
            BlockState expected = entry.getValue();
            BlockState current = level.getBlockState(pos);
            if (current.equals(expected)) {
                continue;
            }
            String now = blockStateFingerprint(expected) + " -> " + blockStateFingerprint(current);
            if (expected.getBlock() == current.getBlock()) {
                if (!now.equals(layoutStructureShapeChanges.get(pos))) {
                    layoutStructureShapeChanges.put(pos, now);
                    note("LUMBER-NURSERY-LAYOUT structure-shape-only tick=" + ticks + " gameTick="
                            + level.getGameTime() + " pos=" + shortPos(pos) + " sameBlock=true transition="
                            + now + " blockEntity=" + level.getBlockEntity(pos));
                }
                shapeOnlyChanges++;
            } else {
                if (!now.equals(layoutStructureChanges.get(pos))) {
                    layoutStructureChanges.put(pos, now);
                    note("LUMBER-NURSERY-LAYOUT structure-kind-change tick=" + ticks + " gameTick="
                            + level.getGameTime() + " pos=" + shortPos(pos) + " transition=" + now);
                }
                structureChanges++;
            }
        }
        // Authored soil is tracked separately: vanilla random ticks legitimately turn
        // grass blocks into dirt and back. Only a non-soil block taking an authored
        // soil cell is a structure/ground anomaly.
        for (Map.Entry<BlockPos, BlockState> entry : layoutSoilBaseline.entrySet()) {
            BlockPos pos = entry.getKey();
            BlockState expected = entry.getValue();
            BlockState current = level.getBlockState(pos);
            if (current.equals(expected)) {
                continue;
            }
            String now = blockStateFingerprint(expected) + " -> " + blockStateFingerprint(current);
            if (isLayoutNaturalSoil(current)) {
                if (layoutSoilTransitions.putIfAbsent(pos, now) == null) {
                    note("LUMBER-NURSERY-LAYOUT soil-natural-transition tick=" + ticks + " gameTick="
                            + level.getGameTime() + " pos=" + shortPos(pos) + " transition=" + now
                            + " insideAuthoredCamp=" + lumberCamp.contains(pos));
                }
            } else if (!now.equals(layoutGroundChanges.get(pos))) {
                layoutGroundChanges.put(pos, now);
                note("LUMBER-NURSERY-LAYOUT ground-anomaly tick=" + ticks + " gameTick="
                        + level.getGameTime() + " pos=" + shortPos(pos) + " transition=" + now
                        + " insideAuthoredCamp=" + lumberCamp.contains(pos));
            }
        }
        for (LayoutPlot plot : layoutPlots) {
            BlockPos ground = plot.pos().below();
            if (layoutSoilBaseline.containsKey(ground)) {
                continue;
            }
            BlockState current = level.getBlockState(ground);
            if (isLayoutNaturalSoil(current)) {
                continue;
            }
            String now = blockStateFingerprint(current);
            if (!now.equals(layoutGroundChanges.get(ground))) {
                layoutGroundChanges.put(ground, now);
                note("LUMBER-NURSERY-LAYOUT ground-anomaly tick=" + ticks + " gameTick=" + level.getGameTime()
                        + " plot=" + shortPos(plot.pos()) + " ground=" + shortPos(ground) + " state=" + now);
            }
        }
        int newTreePositions = 0;
        int scanMinX = layoutTreeScanMinX;
        int scanMaxX = layoutTreeScanMaxX;
        int scanMinZ = layoutTreeScanMinZ;
        int scanMaxZ = layoutTreeScanMaxZ;
        for (int x = scanMinX; x <= scanMaxX; x++) {
            for (int z = scanMinZ; z <= scanMaxZ; z++) {
                for (int dy = -1; dy <= 16; dy++) {
                    BlockPos pos = new BlockPos(x, lumberCamp.originY + dy, z);
                    if (layoutBaselineRegion.containsKey(pos) || isLayoutPlotOrGround(pos)) {
                        continue;
                    }
                    BlockState current = level.getBlockState(pos);
                    if (!(current.is(Blocks.OAK_LOG) || current.is(Blocks.OAK_LEAVES))) {
                        continue;
                    }
                    String previous = layoutTreeFillPositions.get(pos);
                    String now = blockStateFingerprint(current);
                    if (now.equals(previous)) {
                        continue;
                    }
                    boolean newPosition = previous == null;
                    layoutTreeFillPositions.put(pos.immutable(), now);
                    if (newPosition) {
                        newTreePositions++;
                        note("LUMBER-NURSERY-LAYOUT canopy-fill tick=" + ticks + " gameTick="
                                + level.getGameTime() + " pos=" + shortPos(pos) + " state=" + now
                                + " insideAuthoredCamp=" + lumberCamp.contains(pos) + " coversAuthoredPlot="
                                + (coveredLayoutPlots(pos) > 0) + " previouslyOccupied="
                                + layoutNonAirAtSetup(pos));
                    } else if (!previous.startsWith("minecraft:oak_leaves")) {
                        note("LUMBER-NURSERY-LAYOUT canopy-state-change tick=" + ticks + " gameTick="
                                + level.getGameTime() + " pos=" + shortPos(pos) + " transition=" + previous
                                + " -> " + now);
                    }
                }
            }
        }
        for (LayoutPlot plot : layoutPlots) {
            if (Boolean.TRUE.equals(layoutSaplingsUnderCanopy.get(plot.pos()))) {
                continue;
            }
            BlockState plotState = level.getBlockState(plot.pos());
            if (!plotState.is(Blocks.OAK_SAPLING)) {
                continue;
            }
            for (int dy = 1; dy <= 16; dy++) {
                BlockPos at = plot.pos().above(dy);
                BlockState state = level.getBlockState(at);
                if (state.is(Blocks.OAK_LOG) || state.is(Blocks.OAK_LEAVES)) {
                    layoutSaplingsUnderCanopy.put(plot.pos(), true);
                    note("LUMBER-NURSERY-LAYOUT sapling-under-canopy tick=" + ticks + " gameTick="
                            + level.getGameTime() + " pos=" + shortPos(plot.pos()) + " local="
                            + plot.localX() + "," + plot.localZ() + " row=" + plot.row() + " coveredBy="
                            + shortPos(at) + " state=" + blockStateFingerprint(state) + " plotState="
                            + blockStateFingerprint(plotState));
                    break;
                }
            }
        }
        if (ticks % 1000 == 0) {
            note("LUMBER-NURSERY-LAYOUT region-scan tick=" + ticks + " structureBaseline="
                    + layoutInitialRegionStructures + " structureKindChanged=" + structureChanges
                    + " structureShapeOnly=" + shapeOnlyChanges + " groundAnomalies="
                    + layoutGroundChanges.size() + " naturalSoilFirstTransitions="
                    + layoutSoilTransitions.size()
                    + " newTreePositionsSinceLastScan=" + newTreePositions + " treePositionsTracked="
                    + layoutTreeFillPositions.size() + " structureKindChanges="
                    + layoutStructureChanges.size() + " structureShapeOnlyKinds="
                    + layoutStructureShapeChanges.size());
        }
    }

    private boolean isLayoutPlotOrGround(BlockPos pos) {
        for (LayoutPlot plot : layoutPlots) {
            if (pos.equals(plot.pos()) || pos.equals(plot.pos().below())) {
                return true;
            }
        }
        return false;
    }

    /** True when the generated position was already occupied at setup and is not a tree column itself. */
    private boolean layoutNonAirAtSetup(BlockPos pos) {
        if (layoutBaselineRegion.containsKey(pos)) {
            return true;
        }
        BlockState original = layoutSetupOccupancy.get(pos);
        return original != null && !original.isAir();
    }

    private int coveredLayoutPlots(BlockPos pos) {
        int count = 0;
        for (LayoutPlot plot : layoutPlots) {
            if (plot.pos().getX() == pos.getX() && plot.pos().getZ() == pos.getZ()
                    && pos.getY() > plot.pos().getY()) {
                count++;
            }
        }
        return count;
    }

    private void finishLayoutProbe(ServerLevel level, MinecraftServer server, CitizenEntity worker) {
        int saplings = 0;
        int grownLogs = 0;
        int leafReplaced = 0;
        int stage0 = 0;
        int stage1 = 0;
        for (LayoutPlot plot : layoutPlots) {
            BlockState state = level.getBlockState(plot.pos());
            if (state.is(Blocks.OAK_SAPLING)) {
                saplings++;
                if (state.getValue(net.minecraft.world.level.block.SaplingBlock.STAGE) == 0) {
                    stage0++;
                } else {
                    stage1++;
                }
            } else if (state.is(Blocks.OAK_LOG)) {
                grownLogs++;
                if (!Boolean.TRUE.equals(layoutGrownPlots.get(plot.pos()))) {
                    recordLayoutNaturalGrowth(level, plot, "oak_sapling -> " + blockStateFingerprint(state),
                            ticks, level.getGameTime());
                }
            } else if (state.is(Blocks.OAK_LEAVES)) {
                leafReplaced++;
                layoutLeafReplacedPlots.put(plot.pos(), true);
            }
        }
        int warehouseSaplings = replantWarehouseCount(level);
        int carriedSaplings = worker.countItem(REPLANT_ITEM);
        int drops = replantDropCount(level);
        int advanced = countLayoutFlags(layoutStageAdvancedPlots);
        int vanished = countLayoutFlags(layoutVanishedPlots);
        int grown = countLayoutFlags(layoutGrownPlots);
        int underCanopy = countLayoutFlags(layoutSaplingsUnderCanopy);
        check(layoutStructureChanges.isEmpty(),
                "layout probe found authored building structure replaced or removed: "
                        + layoutStructureChangeSummary() + " ground=" + layoutGroundChangeSummary());
        check(layoutGroundChanges.isEmpty(),
                "layout probe found authored soil or a nursery plot foundation changed to a non-soil block: "
                        + layoutGroundChangeSummary());
        check(saplings + grownLogs + leafReplaced + warehouseSaplings + carriedSaplings + drops
                        == layoutInitialSaplings + layoutInitialWarehouseSaplings && drops == 0
                        && carriedSaplings == 0 && warehouseSaplings == layoutInitialWarehouseSaplings
                        && layoutSaplingWithdrawals == layoutSaplingPlacements
                        && layoutSaplingPlacements == countNpcReplantPlacements(),
                "layout probe final stock mismatch: saplingBlocks=" + saplings + " grownLogBlocks="
                        + grownLogs + " leafReplacedBlocks=" + leafReplaced + " warehouse="
                        + warehouseSaplings + " carried=" + carriedSaplings + " drops=" + drops
                        + " initial=" + layoutInitialSaplings + " withdrawals=" + layoutSaplingWithdrawals
                        + " placements="
                        + layoutSaplingPlacements + " placedAtAuthoredPlots=" + countNpcReplantPlacements()
                        + " states=" + layoutStateSummary(level));
        // Oak logs on the plots are real natural growth recorded from the vanilla random
        // tick transition (not inferred from the end state). Leaves may cover a plot slot
        // either from that grown tree's own canopy or from a neighbour; they are tracked
        // separately so neither case can hide a removed sapling.
        check(grownLogs <= grown && layoutNpcOakCarriedMax == 0 && layoutNpcOakDropsMax == 0
                        && layoutNpcOakDeposits == 0,
                "layout probe final growth ledger mismatch: saplings=" + saplings + " grownLogs="
                        + grownLogs + " leafReplaced=" + leafReplaced + " initial="
                        + layoutInitialSaplings + " grownEvents=" + grown + " stageAdvancedPlots="
                        + advanced + " vanished=" + vanished + " npcOakCarriedMax=" + layoutNpcOakCarriedMax
                        + " npcOakDropsMax=" + layoutNpcOakDropsMax + " npcOakWarehouseDeposits="
                        + layoutNpcOakDeposits);
        verifyProtectedStructureLogs(level, "nursery layout probe final");
        note("LUMBER-NURSERY-LAYOUT final tick=" + ticks + " gameTick=" + level.getGameTime()
                + " worldSeed=" + level.getSeed() + " randomTickSpeed="
                + level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) + " windowTicks="
                + layoutWindowTicks + " tickRate=" + TICK_RATE + " era=primitive level=1 facing=0"
                + " blueprintVersion=" + lumberCamp.type().blueprintVersion() + " campOrigin="
                + shortPos(new BlockPos(lumberCamp.originX, lumberCamp.originY, lumberCamp.originZ))
                + " footprint=" + lumberCamp.type().sizeX() + "x" + lumberCamp.type().sizeY() + "x"
                + lumberCamp.type().sizeZ() + " rows=" + layoutRowSummary(level) + " states="
                + layoutStateSummary(level) + " initialSaplings=" + layoutInitialSaplings
                + " finalSaplingBlocks=" + saplings + " stage0=" + stage0 + " stage1=" + stage1
                + " grownLogBlocks=" + grownLogs + " leafReplacedBlocks=" + leafReplaced + " warehouseSaplings="
                + layoutInitialWarehouseSaplings + "->"
                + warehouseSaplings + " carriedSaplings=" + carriedSaplings + " drops=" + drops
                + " naturalGrowthEvents=" + grown + " naturalGrowthSummary=" + layoutGrowthSummary()
                + " stageAdvancedPlots=" + advanced + " stageEvents="
                + layoutStageEventSummary() + " firstStageTick=" + layoutFirstStageTick + " firstStageGameTick="
                + layoutFirstStageGameTick + " firstGrowthTick=" + layoutFirstGrowthTick
                + " firstGrowthGameTick=" + layoutFirstGrowthGameTick + " saplingsUnderCanopy="
                + underCanopy + " saplingsUnderCanopySummary=" + layoutFlagSummary(layoutSaplingsUnderCanopy)
                + " leafReplacedSummary=" + layoutFlagSummary(layoutLeafReplacedPlots)
                + " vanishedPlots=" + vanished
                + " vanishedSummary=" + layoutFlagSummary(layoutVanishedPlots) + " npcSaplingWithdrawals="
                + layoutSaplingWithdrawals + " npcReplantPlacements=" + layoutSaplingPlacements
                + " npcReplantPlacementsAtAuthoredPlots=" + countNpcReplantPlacements()
                + " maxWorkerSaplings=" + layoutMaxWorkerSaplings + " maxWarehouseSaplings="
                + layoutMaxWarehouseSaplings + " npcOakCarriedMax=" + layoutNpcOakCarriedMax + " npcOakDropsMax="
                + layoutNpcOakDropsMax + " npcOakWarehouseDeposits=" + layoutNpcOakDeposits
                + " structureBaseline=" + layoutInitialRegionStructures + " structureKindChanged="
                + layoutStructureChanges.size() + " structureShapeOnly=" + layoutStructureShapeChanges.size()
                + " structureKindChanges=" + layoutStructureChangeSummary()
                + " authoredSoilBaseline=" + layoutSoilBaseline.size() + " naturalSoilFirstTransitions="
                + layoutSoilTransitions.size() + " naturalSoilTransitionSummary="
                + layoutSoilTransitionSummary()
                + " groundAnomalies=" + layoutGroundChanges.size() + " groundSummary="
                + layoutGroundChangeSummary() + " treePositionsTracked=" + layoutTreeFillPositions.size()
                + " treeFillSummary="
                + layoutTreeFillSummary() + " protectedStructureLogs=" + protectedStructureLogCount
                + " fixtureBonemealUsed=false fixtureManualBlocksPlacedAfterSetup=0 workerMoved="
                + workerMoved + " workerFinal=" + shortPos(worker.blockPosition()) + " workerActivity="
                + worker.activity() + " deterministicSeed=true");
        for (LayoutPlot plot : layoutPlots) {
            BlockState current = level.getBlockState(plot.pos());
            note("LUMBER-NURSERY-LAYOUT final-plot local=" + plot.localX() + "," + plot.localZ() + " row="
                    + plot.row() + " pos=" + shortPos(plot.pos()) + " initial="
                    + blockStateFingerprint(layoutInitialPlotStates.get(plot.pos())) + " final="
                    + blockStateFingerprint(current) + " stageAdvanced="
                    + layoutStageAdvancedPlots.get(plot.pos()) + " stageEvents="
                    + layoutPlotStageEvents.getOrDefault(plot.pos(), 0) + " grown="
                    + layoutGrownPlots.get(plot.pos())
                    + " growthTick=" + layoutPlotGrowthTick.getOrDefault(plot.pos(), -1) + " growthGameTick="
                    + layoutPlotGrowthGameTick.getOrDefault(plot.pos(), -1L) + " leafReplaced="
                    + layoutLeafReplacedPlots.get(plot.pos()) + " underCanopy="
                    + layoutSaplingsUnderCanopy.get(plot.pos()) + " ground="
                    + blockStateFingerprint(level.getBlockState(plot.pos().below())) + " column="
                    + layoutColumnSummary(level, plot.pos()) + " finalContext="
                    + layoutPlotContext(level, plot.pos()));
        }
        server.tickRateManager().setFrozen(true);
        finish("PASS LUMBER-NURSERY-LAYOUT-" + (layoutRandomTicksOn ? "ON" : "OFF") + " tick=" + ticks
                + " gameTick=" + level.getGameTime() + " worldSeed=" + level.getSeed() + " randomTickSpeed="
                + level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) + " era=primitive level=1 facing=0"
                + " blueprintVersion=" + lumberCamp.type().blueprintVersion() + " authoredSaplings="
                + layoutInitialSaplings + " finalSaplingBlocks=" + saplings + " stage0=" + stage0
                + " stage1=" + stage1 + " grownLogBlocks=" + grownLogs + " leafReplacedBlocks="
                + leafReplaced + " warehouseSaplings="
                + layoutInitialWarehouseSaplings + "->" + warehouseSaplings + " carriedSaplings="
                + carriedSaplings + " drops=" + drops + " naturalGrowthEvents=" + grown
                + " naturalGrowthSummary=" + layoutGrowthSummary()
                + " npcSaplingWithdrawals=" + layoutSaplingWithdrawals + " npcReplantPlacements="
                + layoutSaplingPlacements
                + " stageAdvancedPlots=" + advanced + " firstGrowthTick=" + layoutFirstGrowthTick
                + " firstGrowthGameTick=" + layoutFirstGrowthGameTick + " rows=" + layoutRowSummary(level)
                + " saplingsUnderCanopy=" + underCanopy + " leafReplacedSummary="
                + layoutFlagSummary(layoutLeafReplacedPlots) + " vanishedPlots=" + vanished
                + " structureKindChanged="
                + layoutStructureChanges.size() + " structureShapeOnly=" + layoutStructureShapeChanges.size()
                + " authoredSoilBaseline=" + layoutSoilBaseline.size() + " naturalSoilFirstTransitions="
                + layoutSoilTransitions.size()
                + " groundAnomalies=" + layoutGroundChanges.size()
                + " npcOakCarriedMax=" + layoutNpcOakCarriedMax + " npcOakDropsMax=" + layoutNpcOakDropsMax
                + " npcOakWarehouseDeposits=" + layoutNpcOakDeposits + " fixtureBonemealUsed=false");
    }

    private static int countLayoutFlags(Map<BlockPos, Boolean> flags) {
        int count = 0;
        for (Boolean value : flags.values()) {
            if (Boolean.TRUE.equals(value)) {
                count++;
            }
        }
        return count;
    }

    private void recordLayoutNaturalGrowth(ServerLevel level, LayoutPlot plot, String transition,
                                           int atTick, long atGameTick) {
        if (Boolean.TRUE.equals(layoutGrownPlots.get(plot.pos()))) {
            return;
        }
        layoutGrownPlots.put(plot.pos(), true);
        layoutPlotGrowthTick.put(plot.pos(), atTick);
        layoutPlotGrowthGameTick.put(plot.pos(), atGameTick);
        if (layoutFirstGrowthTick < 0) {
            layoutFirstGrowthTick = atTick;
            layoutFirstGrowthGameTick = atGameTick;
        }
        note("LUMBER-NURSERY-LAYOUT natural-growth tick=" + atTick + " gameTick=" + atGameTick
                + " pos=" + shortPos(plot.pos()) + " local=" + plot.localX() + "," + plot.localZ()
                + " row=" + plot.row() + " transition=" + transition + " randomTickSpeed="
                + level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) + " skyLight="
                + level.getMaxLocalRawBrightness(plot.pos().above()) + " below="
                + blockStateFingerprint(level.getBlockState(plot.pos().below()))
                + " vanillaGenerated=true fixtureBonemealUsed=false");
    }

    /** Authored plots that were not saplings at setup and hold an oak sapling at the end. */
    private int countNpcReplantPlacements() {
        int count = 0;
        for (LayoutPlot plot : layoutPlots) {
            if (Boolean.TRUE.equals(layoutVanishedPlots.get(plot.pos()))
                    && Boolean.TRUE.equals(layoutLastPlotStates.get(plot.pos()) == null ? Boolean.FALSE
                    : layoutLastPlotStates.get(plot.pos()).is(Blocks.OAK_SAPLING))) {
                count++;
            }
        }
        return count;
    }

    private String layoutRowSummary(ServerLevel level) {
        StringBuilder out = new StringBuilder();
        for (String row : List.of("far", "middle", "south")) {
            if (out.length() > 0) {
                out.append(';');
            }
            int plots = 0;
            int saplings = 0;
            int stage0 = 0;
            int stage1 = 0;
            int grown = 0;
            int advanced = 0;
            for (LayoutPlot plot : layoutPlots) {
                if (!row.equals(plot.row())) {
                    continue;
                }
                plots++;
                BlockState state = level.getBlockState(plot.pos());
                if (state.is(Blocks.OAK_SAPLING)) {
                    saplings++;
                    if (state.hasProperty(net.minecraft.world.level.block.SaplingBlock.STAGE)) {
                        if (state.getValue(net.minecraft.world.level.block.SaplingBlock.STAGE) == 0) {
                            stage0++;
                        } else {
                            stage1++;
                        }
                    }
                }
                if (Boolean.TRUE.equals(layoutGrownPlots.get(plot.pos()))) {
                    grown++;
                }
                if (Boolean.TRUE.equals(layoutStageAdvancedPlots.get(plot.pos()))) {
                    advanced++;
                }
            }
            out.append(row).append("[plots=").append(plots).append(" saplings=").append(saplings)
                    .append(" stage0=").append(stage0).append(" stage1=").append(stage1)
                    .append(" stageAdvanced=").append(advanced).append(" naturallyGrown=").append(grown)
                    .append(']');
        }
        return out.toString();
    }

    private String layoutStateSummary(ServerLevel level) {
        StringBuilder out = new StringBuilder();
        for (LayoutPlot plot : layoutPlots) {
            if (out.length() > 0) {
                out.append(';');
            }
            BlockState state = level.getBlockState(plot.pos());
            out.append(plot.localX()).append(',').append(plot.localZ()).append('=');
            if (state.is(Blocks.OAK_SAPLING)
                    && state.hasProperty(net.minecraft.world.level.block.SaplingBlock.STAGE)) {
                out.append("oak_sapling[stage=")
                        .append(state.getValue(net.minecraft.world.level.block.SaplingBlock.STAGE)).append(']');
            } else {
                out.append(blockStateFingerprint(state));
            }
        }
        return out.toString();
    }

    private String layoutFlagSummary(Map<BlockPos, Boolean> flags) {
        StringBuilder out = new StringBuilder("[");
        for (LayoutPlot plot : layoutPlots) {
            if (!Boolean.TRUE.equals(flags.get(plot.pos()))) {
                continue;
            }
            if (out.length() > 1) {
                out.append(';');
            }
            out.append(plot.localX()).append(',').append(plot.localZ()).append('@').append(plot.row());
        }
        return out.append(']').toString();
    }

    private String layoutStageEventSummary() {
        StringBuilder out = new StringBuilder("[");
        for (LayoutPlot plot : layoutPlots) {
            int events = layoutPlotStageEvents.getOrDefault(plot.pos(), 0);
            if (events <= 0) {
                continue;
            }
            if (out.length() > 1) {
                out.append(';');
            }
            out.append(plot.localX()).append(',').append(plot.localZ()).append('@').append(plot.row())
                    .append('=').append(events);
        }
        return out.append(']').toString();
    }

    private String layoutGrowthSummary() {
        StringBuilder out = new StringBuilder("[");
        for (LayoutPlot plot : layoutPlots) {
            if (!Boolean.TRUE.equals(layoutGrownPlots.get(plot.pos()))) {
                continue;
            }
            if (out.length() > 1) {
                out.append(';');
            }
            out.append(plot.localX()).append(',').append(plot.localZ()).append('@').append(plot.row())
                    .append(" tick=").append(layoutPlotGrowthTick.getOrDefault(plot.pos(), -1))
                    .append(" gameTick=").append(layoutPlotGrowthGameTick.getOrDefault(plot.pos(), -1L));
        }
        return out.append(']').toString();
    }

    private String layoutColumnSummary(ServerLevel level, BlockPos pos) {
        StringBuilder out = new StringBuilder();
        for (int dy = 1; dy <= 10; dy++) {
            BlockState state = level.getBlockState(pos.above(dy));
            if (state.isAir()) {
                continue;
            }
            if (out.length() > 0) {
                out.append('+');
            }
            out.append(dy).append(':').append(state.getBlock().builtInRegistryHolder().key().location());
        }
        return out.length() == 0 ? "clear" : out.toString();
    }

    private String layoutStructureChangeSummary() {
        StringBuilder out = new StringBuilder("[");
        int shown = 0;
        for (Map.Entry<BlockPos, String> entry : layoutStructureChanges.entrySet()) {
            if (shown++ >= 16) {
                out.append(";...");
                break;
            }
            if (out.length() > 1) {
                out.append(';');
            }
            out.append(shortPos(entry.getKey())).append('=').append(entry.getValue());
        }
        return out.append(']').toString();
    }

    private String layoutGroundChangeSummary() {
        StringBuilder out = new StringBuilder("[");
        for (Map.Entry<BlockPos, String> entry : layoutGroundChanges.entrySet()) {
            if (out.length() > 1) {
                out.append(';');
            }
            out.append(shortPos(entry.getKey())).append('=').append(entry.getValue());
        }
        return out.append(']').toString();
    }

    private String layoutSoilTransitionSummary() {
        StringBuilder out = new StringBuilder("[");
        int shown = 0;
        for (Map.Entry<BlockPos, String> entry : layoutSoilTransitions.entrySet()) {
            if (shown++ >= 16) {
                out.append(";...");
                break;
            }
            if (out.length() > 1) {
                out.append(';');
            }
            out.append(shortPos(entry.getKey())).append('=').append(entry.getValue());
        }
        return out.append(']').toString();
    }

    private static boolean isLayoutNaturalSoil(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM) || state.is(Blocks.ROOTED_DIRT)
                || state.is(Blocks.MUD) || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.FARMLAND) || state.is(Blocks.CLAY) || state.is(Blocks.GRAVEL);
    }

    private String layoutTreeFillSummary() {
        StringBuilder out = new StringBuilder("[");
        int shown = 0;
        for (Map.Entry<BlockPos, String> entry : layoutTreeFillPositions.entrySet()) {
            if (shown++ >= 24) {
                out.append(";...");
                break;
            }
            if (out.length() > 1) {
                out.append(';');
            }
            out.append(shortPos(entry.getKey())).append('=').append(entry.getValue());
        }
        return out.append(']').toString();
    }

    /**
     * Round 53 layout probe only: keep every authored nursery sapling untouched and
     * keep the built-in lumberjack active while vanilla random ticks run (or do not
     * run) on the real completed camp. Nothing here writes a target block, consumes
     * or creates a sapling, or steers the worker to one particular row.
     */
    private void prepareLayoutProbe(ServerLevel level) {
        BuildingType type = lumberCamp.type();
        check(type != null && type.blueprintVersion() == 23,
                "layout probe expected the shipped v23 lumber camp blueprint: "
                        + (type == null ? "null" : type.blueprintVersion()));
        check(lumberCamp.level == 1 && lumberCamp.facing == 0
                        && "primitive".equals(String.valueOf(type.era()).toLowerCase(java.util.Locale.ROOT)),
                "layout probe expected primitive level 1 facing 0: level=" + lumberCamp.level
                        + " facing=" + lumberCamp.facing + " era=" + (type == null ? "null" : type.era()));
        check(level.getSeed() == 42L && level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING)
                        == layoutRandomTickSpeed,
                "layout probe world seed or randomTickSpeed changed: seed=" + level.getSeed()
                        + " randomTickSpeed=" + level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING));
        int total = 0;
        layoutBaselineRegion.clear();
        layoutSoilBaseline.clear();
        for (BuildingType.BuildStep step : type.buildSteps(lumberCamp.level)) {
            BlockPos world = TownStructures.worldPos(lumberCamp, step.x(), step.y(), step.z());
            if (step.state().is(Blocks.OAK_SAPLING)) {
                total++;
            }
            if (!step.state().isAir() && !step.state().is(Blocks.OAK_SAPLING)) {
                captureLayoutBaselineStep(level, step.state(), world.immutable());
            }
        }
        check(total == 12, "layout probe expected twelve authored oak_sapling steps: " + total);
        for (BuildingInstance building : town.buildings.values()) {
            if (building == null || building.type() == null) {
                continue;
            }
            for (BuildingType.BuildStep step : building.type().buildSteps(building.level)) {
                if (!step.state().isAir() && !step.state().is(Blocks.OAK_SAPLING)) {
                    BlockPos world = TownStructures.worldPos(building, step.x(), step.y(), step.z()).immutable();
                    captureLayoutBaselineStep(level, step.state(), world);
                }
            }
        }
        layoutSetupOccupancy.clear();
        int treeScanMinX = Integer.MAX_VALUE;
        int treeScanMinZ = Integer.MAX_VALUE;
        int treeScanMaxX = Integer.MIN_VALUE;
        int treeScanMaxZ = Integer.MIN_VALUE;
        for (LumberCampReplant.Plot plot : LumberCampReplant.plots(town, lumberCamp)) {
            treeScanMinX = Math.min(treeScanMinX, plot.pos().getX());
            treeScanMinZ = Math.min(treeScanMinZ, plot.pos().getZ());
            treeScanMaxX = Math.max(treeScanMaxX, plot.pos().getX());
            treeScanMaxZ = Math.max(treeScanMaxZ, plot.pos().getZ());
        }
        check(treeScanMinX != Integer.MAX_VALUE, "layout probe found no authored nursery plots");
        layoutTreeScanMinX = treeScanMinX - 6;
        layoutTreeScanMaxX = treeScanMaxX + 6;
        layoutTreeScanMinZ = treeScanMinZ - 6;
        layoutTreeScanMaxZ = treeScanMaxZ + 6;
        for (int x = layoutTreeScanMinX; x <= layoutTreeScanMaxX; x++) {
            for (int z = layoutTreeScanMinZ; z <= layoutTreeScanMaxZ; z++) {
                for (int y = lumberCamp.originY - 1; y <= lumberCamp.originY + 16; y++) {
                    BlockPos pos = new BlockPos(x, y, z).immutable();
                    layoutSetupOccupancy.put(pos, level.getBlockState(pos));
                }
            }
        }
        layoutInitialRegionStructures = layoutBaselineRegion.size();
        layoutPlots.clear();
        layoutInitialPlotStates.clear();
        layoutLastPlotStates.clear();
        layoutGrownPlots.clear();
        layoutLeafReplacedPlots.clear();
        layoutSaplingsUnderCanopy.clear();
        layoutStageAdvancedPlots.clear();
        layoutVanishedPlots.clear();
        layoutPlotStageEvents.clear();
        layoutPlotGrowthTick.clear();
        layoutPlotGrowthGameTick.clear();
        layoutTreeFillPositions.clear();
        layoutStructureChanges.clear();
        layoutStructureShapeChanges.clear();
        layoutGroundChanges.clear();
        layoutSoilTransitions.clear();
        layoutInitialRegionBlocks = layoutBaselineRegion.size() + layoutSoilBaseline.size();
        layoutFirstStageTick = -1;
        layoutFirstStageGameTick = -1L;
        layoutFirstGrowthTick = -1;
        layoutFirstGrowthGameTick = -1L;
        layoutNpcOakDeposits = 0;
        layoutNpcOakCarriedMax = 0;
        layoutNpcOakDropsMax = 0;
        layoutSaplingWithdrawals = 0;
        layoutSaplingPlacements = 0;
        layoutLastWorkerSaplings = 0;
        layoutMaxWorkerSaplings = 0;
        layoutLastWarehouseSaplings = 0;
        layoutMaxWarehouseSaplings = 0;
        layoutInitialSaplings = 0;
        layoutInitialStage0 = 0;
        layoutInitialStage1 = 0;
        for (LumberCampReplant.Plot plot : LumberCampReplant.plots(town, lumberCamp)) {
            int localX = plot.pos().getX() - lumberCamp.originX;
            int localZ = plot.pos().getZ() - lumberCamp.originZ;
            String row = localZ == 1 ? "far" : localZ == 5 ? "middle" : localZ == 9 ? "south" : "other";
            check(localZ == 1 || localZ == 5 || localZ == 9,
                    "layout probe found a plot outside the three authored rows: localZ=" + localZ);
            LayoutPlot entry = new LayoutPlot(plot.pos().immutable(), localX, localZ, row);
            layoutPlots.add(entry);
            BlockState state = level.getBlockState(plot.pos());
            check(state.is(Blocks.OAK_SAPLING),
                    "authored nursery plot is not an oak_sapling at setup: " + shortPos(plot.pos())
                            + " state=" + state);
            layoutInitialPlotStates.put(entry.pos(), state);
            layoutLastPlotStates.put(entry.pos(), state);
            layoutInitialSaplings++;
            if (state.hasProperty(net.minecraft.world.level.block.SaplingBlock.STAGE)) {
                int stage = state.getValue(net.minecraft.world.level.block.SaplingBlock.STAGE);
                if (stage == 0) {
                    layoutInitialStage0++;
                } else if (stage == 1) {
                    layoutInitialStage1++;
                }
            }
            layoutGrownPlots.put(entry.pos(), false);
            layoutLeafReplacedPlots.put(entry.pos(), false);
            layoutSaplingsUnderCanopy.put(entry.pos(), false);
            layoutStageAdvancedPlots.put(entry.pos(), false);
            layoutVanishedPlots.put(entry.pos(), false);
            layoutPlotStageEvents.put(entry.pos(), 0);
        }
        check(layoutPlots.size() == 12 && layoutInitialSaplings == 12,
                "layout probe must start from the twelve authored oak saplings: plots=" + layoutPlots.size()
                        + " saplings=" + layoutInitialSaplings);
        layoutInitialRegionBlocks = layoutBaselineRegion.size() + layoutSoilBaseline.size();
        layoutInitialWarehouseSaplings = replantWarehouseCount(level);
        layoutInitialWorkerSaplings = 0;
        layoutInitialDrops = replantDropCount(level);
        layoutLastWarehouseOak = (int) oakWarehouseTotal(level);
        layoutLastRegionScanTick = ticks;
        layoutProbeSetupLogged = true;
        note("LUMBER-NURSERY-LAYOUT setup worldSeed=" + level.getSeed() + " randomTickSpeed="
                + level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING)
                + " tickRate=" + TICK_RATE + " era=primitive level=1 facing=0 blueprintVersion="
                + type.blueprintVersion() + " campOrigin=" + shortPos(new BlockPos(lumberCamp.originX,
                lumberCamp.originY, lumberCamp.originZ)) + " footprint=" + type.sizeX() + "x" + type.sizeY()
                + "x" + type.sizeZ() + " authoredSaplings=" + layoutInitialSaplings + " stage0="
                + layoutInitialStage0 + " stage1=" + layoutInitialStage1 + " warehouseSaplings="
                + layoutInitialWarehouseSaplings + " baselineAuthoredBlocks=" + layoutInitialRegionBlocks
                + " baselineAuthoredStructures=" + layoutInitialRegionStructures
                + " baselineAuthoredSoils=" + layoutSoilBaseline.size() + " windowTicks="
                + layoutWindowTicks + " gameTime=" + level.getGameTime() + " dayTime=" + level.getDayTime()
                + " growthPolicy=vanilla-random-tick-only-no-bonemeal-by-fixture"
                + " setupOccupancySamples=" + layoutSetupOccupancy.size()
                + " structureScan=" + layoutStructureScanSummary());
        for (LayoutPlot plot : layoutPlots) {
            note("LUMBER-NURSERY-LAYOUT plot-local=" + plot.localX() + "," + plot.localZ() + " row="
                    + plot.row() + " pos=" + shortPos(plot.pos()) + " initialState="
                    + blockStateFingerprint(level.getBlockState(plot.pos())) + " below="
                    + blockStateFingerprint(level.getBlockState(plot.pos().below())) + " skyLight="
                    + level.getMaxLocalRawBrightness(plot.pos().above()) + " chunkTicking="
                    + level.getChunkSource().isPositionTicking(plot.pos().asLong()) + " blockTicking="
                    + level.shouldTickBlocksAt(plot.pos()) + " localContext="
                    + layoutPlotContext(level, plot.pos()) + " column=" + layoutColumnSummary(level, plot.pos())
                    + " distanceToStructure=" + layoutDistanceToSouthNonFenceStructure(plot));
        }
    }

    private void captureLayoutBaselineStep(ServerLevel level, BlockState authored, BlockPos world) {
        BlockState actual = level.getBlockState(world);
        if (actual.isAir() || actual.is(Blocks.OAK_SAPLING)) {
            return;
        }
        if (isLayoutNaturalSoil(authored)) {
            layoutSoilBaseline.putIfAbsent(world, actual);
        } else {
            layoutBaselineRegion.putIfAbsent(world, actual);
        }
    }

    /** Authored structure positions around the nursery, measured in blueprint Z. */
    private String layoutStructureScanSummary() {
        int firstFenceZ = Integer.MAX_VALUE;
        int lastFenceZ = Integer.MIN_VALUE;
        int firstSouthStructureZ = Integer.MAX_VALUE;
        int firstSouthNonFenceZ = Integer.MAX_VALUE;
        int southNonFenceBlocks = 0;
        for (Map.Entry<BlockPos, BlockState> entry : layoutBaselineRegion.entrySet()) {
            BlockPos pos = entry.getKey();
            BlockState state = entry.getValue();
            if (!lumberCamp.contains(pos) || pos.getY() <= lumberCamp.originY) {
                continue;
            }
            int localZ = pos.getZ() - lumberCamp.originZ;
            if (state.is(Blocks.OAK_FENCE)) {
                firstFenceZ = Math.min(firstFenceZ, localZ);
                lastFenceZ = Math.max(lastFenceZ, localZ);
            }
            if (localZ >= 10) {
                firstSouthStructureZ = Math.min(firstSouthStructureZ, localZ);
                if (!state.is(Blocks.OAK_FENCE)) {
                    firstSouthNonFenceZ = Math.min(firstSouthNonFenceZ, localZ);
                    southNonFenceBlocks++;
                }
            }
        }
        return "nurseryRowLocalZ=far:1,middle:5,south:9 rowSpacingZ=4 fenceLocalZRange=" + (firstFenceZ == Integer.MAX_VALUE
                ? "none" : firstFenceZ + ".." + lastFenceZ) + " firstSouthAuthoredStructureLocalZ=" + firstSouthStructureZ
                + " firstSouthNonFenceStructureLocalZ=" + firstSouthNonFenceZ
                + " gapSouthPlotToFirstSouthStructureZ=" + (firstSouthStructureZ - 9)
                + " gapSouthPlotToFirstSouthNonFenceZ=" + (firstSouthNonFenceZ - 9)
                + " southNonFenceStructureBlocks=" + southNonFenceBlocks;
    }

    private String layoutDistanceToSouthNonFenceStructure(LayoutPlot plot) {
        int nearestDx = Integer.MAX_VALUE;
        int nearestDz = Integer.MAX_VALUE;
        int nearestDistance = Integer.MAX_VALUE;
        BlockPos nearest = null;
        for (Map.Entry<BlockPos, BlockState> entry : layoutBaselineRegion.entrySet()) {
            BlockPos pos = entry.getKey();
            BlockState state = entry.getValue();
            if (!lumberCamp.contains(pos) || state.is(Blocks.OAK_FENCE)) {
                continue;
            }
            if (pos.getZ() - lumberCamp.originZ < 10 || pos.getY() < plot.pos().getY()) {
                continue;
            }
            int dx = Math.abs(pos.getX() - plot.pos().getX());
            int dz = pos.getZ() - plot.pos().getZ();
            if (dx + dz < nearestDistance) {
                nearestDistance = dx + dz;
                nearestDx = dx;
                nearestDz = dz;
                nearest = pos;
            }
        }
        return "nearestSouthNonFenceStructure dx=" + nearestDx + " dz=" + nearestDz + " manhattan="
                + nearestDistance + " at=" + shortPos(nearest);
    }

    private String layoutPlotContext(ServerLevel level, BlockPos pos) {
        return "below=" + blockStateFingerprint(level.getBlockState(pos.below()))
                + ",sameYNorth=" + blockStateFingerprint(level.getBlockState(pos.north()))
                + ",sameYSouth=" + blockStateFingerprint(level.getBlockState(pos.south()))
                + ",westFenceColumn=" + blockStateFingerprint(level.getBlockState(pos.west()))
                + ",up2=" + blockStateFingerprint(level.getBlockState(pos.above(2)))
                + ",up3=" + blockStateFingerprint(level.getBlockState(pos.above(3)));
    }

    private void captureProtectedStructureLogs(ServerLevel level) {
        protectedStructureLogs.clear();
        protectedOakLogs = 0;
        for (BuildingInstance building : town.buildings.values()) {
            if (building == null || building.type() == null) {
                continue;
            }
            for (BuildingType.BuildStep step : building.type().buildSteps(building.level)) {
                if (!step.state().is(BlockTags.LOGS)) {
                    continue;
                }
                BlockPos pos = TownStructures.worldPos(building, step.x(), step.y(), step.z()).immutable();
                BlockState actual = level.getBlockState(pos);
                check(actual.is(BlockTags.LOGS),
                        "authored structure log missing in fixture setup at " + shortPos(pos) + ": " + actual);
                protectedStructureLogs.put(pos, actual);
                if (actual.is(Blocks.OAK_LOG)) {
                    protectedOakLogs++;
                }
            }
        }
        protectedStructureLogCount = protectedStructureLogs.size();
        check(protectedOakLogs > 0 && protectedStructureLogCount >= protectedOakLogs,
                "mature-tree fixture has no authored structure logs to protect");
    }

    private void verifyProtectedStructureLogs(ServerLevel level, String phase) {
        for (Map.Entry<BlockPos, BlockState> entry : protectedStructureLogs.entrySet()) {
            BlockState current = level.getBlockState(entry.getKey());
            check(current.equals(entry.getValue()),
                    "protected authored structure log changed during " + phase + " at "
                            + shortPos(entry.getKey()) + ": expected=" + entry.getValue()
                            + " actual=" + current);
        }
    }

    private BuildingInstance placeCompleted(ServerLevel level, Town town, String kind, int originX, int originZ) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        int facing = northGate && kind.equals("lumber_camp") ? 2 : 0;
        int[] size = type.rotateSize(facing);
        int originY = TownStructures.medianTerrain(level, originX, originZ,
                originX + size[0] - 1, originZ + size[1] - 1);
        level.getChunkAt(new BlockPos(originX, originY, originZ));
        level.getChunkAt(new BlockPos(originX + size[0] - 1, originY, originZ + size[1] - 1));
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(), originX, originY, originZ,
                facing, BuildingStatus.COMPLETE);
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
        if (layoutProbe) {
            monitorLayout(level, server, worker);
            return;
        }
        if (toolFailure) {
            monitorToolFailure(level, server, worker);
            return;
        }
        if (replantMature) {
            monitorMatureTrunk(level, worker);
            return;
        }
        observeReplant(level, worker);
        if (finished) {
            return;
        }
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
        } else if (restartedReplant) {
            finish("PASS LUMBER-REPLANT-RESTART tick=" + ticks + " sapling=" + REPLANT_ITEM
                    + " plots=12 target=" + shortPos(replantTarget)
                    + " authoredBlocks=11->12 warehouseSaplings=2->1"
                    + " heldAcrossRestart=oak_sapling*1 extraSaplingRemains=1"
                    + " withdrawGameTick=" + replantWithdrawGameTick + " resumeGameTick=" + resumeGameTick
                    + " placedGameTick=" + replantPlacedGameTick
                    + " withdrawTick=" + replantWithdrawTick + " placedTick=" + replantPlacedTick
                    + " withdrawWorker=" + shortPos(replantWithdrawWorkerPos)
                    + " placeWorker=" + shortPos(replantPlaceWorkerPos)
                    + " minDistanceSq=" + minReplantDistanceSq + " heldSeen=" + replantHeldSeen
                    + " inReachAtPlacement=true drops=0 crafted=" + WOODEN_AXE
                    + " logWarehouse=1 axeDamage=" + worker.getMainHandItem().getDamageValue());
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
        check(carried <= 1 && carried + warehouse <= initialReplantWarehouse,
                "replant fixture observed duplicate saplings: carried="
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
            replantWithdrawGameTick = level.getGameTime();
            note("LUMBER-REPLANT withdrawn tick=" + ticks + " worker=" + shortPos(replantWithdrawWorkerPos)
                    + " container=" + shortPos(toolContainerPos) + " carried=1 warehouse=" + warehouse
                    + " authoredBlocks=11 total=" + total);
            if (replantCarryStop && !restartedReplant && !checkpointSaved) {
                saveReplantCarriedCheckpoint(level, worker);
                return;
            }
        }
        BlockState targetState = level.getBlockState(replantTarget);
        if (replantPositive) {
            if (targetState.isAir()) {
                check(!replantPlacementSeen, "replanted target became air again");
                if (restartedReplant && carried > 0 && !replantRestartHeldSeen) {
                    replantRestartHeldSeen = true;
                    note("LUMBER-REPLANT restart carrying tick=" + ticks + " worker="
                            + shortPos(worker.blockPosition()) + " target=" + shortPos(replantTarget)
                            + " distanceSq=" + worker.distanceToSqr(replantTarget.getX() + 0.5D,
                            replantTarget.getY() + 0.5D, replantTarget.getZ() + 0.5D)
                            + " carried=1 warehouseExtra=" + warehouse + " blocks=11");
                }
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
                    check(carried == 0 && blocks == 12
                                    && warehouse == initialReplantWarehouse - 1 && drops == 0,
                            "replant placement did not consume exactly one carried sapling: carried=" + carried
                                    + " blocks=" + blocks + " warehouse=" + warehouse + " drops=" + drops);
                    check(CitizenBlocks.inReach(worker, replantTarget),
                            "oak sapling was placed outside the lumberjack's real interaction reach: worker="
                                    + shortPos(worker.blockPosition()) + " target=" + shortPos(replantTarget));
                    replantPlacementSeen = true;
                    replantPlacedTick = ticks;
                    replantPlacedGameTick = level.getGameTime();
                    replantPlaceWorkerPos = worker.blockPosition().immutable();
                    note("LUMBER-REPLANT placed tick=" + ticks + " worker=" + shortPos(replantPlaceWorkerPos)
                            + " target=" + shortPos(replantTarget) + " block=oak_sapling"
                            + " carried=0 warehouse=" + warehouse + " authoredBlocks=12 inReach=true total="
                            + total);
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

    private void monitorMatureTree(ServerLevel level, CitizenEntity worker) {
        observeMatureReplant(level, worker);
        if (finished) {
            return;
        }
        observeToolWorkflow(level, worker);
        if (finished) {
            return;
        }
        int oakCarried = worker.countItem(MATURE_LOG_ITEM);
        int oakDrops = itemDropCount(level, Items.OAK_LOG);
        Map<BlockPos, Integer> oakCounts = oakWarehouseCounts(level);
        long oakWarehouse = oakCounts.values().stream().mapToLong(Integer::longValue).sum();
        for (BlockPos pos : oakCounts.keySet()) {
            if (CitizenBlocks.inReach(worker, pos)) {
                reachedOakWarehousePositions.put(pos, true);
            }
        }
        if (oakCarried > 0) {
            check(matureChoppedSeen, "worker carried oak_log before a mature planted tree was chopped");
            check(oakCarried == 1, "worker carried duplicate or unexpected oak_log count: " + oakCarried);
            if (!matureCarryingSeen) {
                matureCarryingSeen = true;
                note("LUMBER-REPLANT-MATURE carried tick=" + ticks + " worker=" + shortPos(worker.blockPosition())
                        + " item=oak_log*1 target=" + shortPos(replantTarget) + " targetState="
                        + level.getBlockState(replantTarget).getBlock() + " dropCount=" + oakDrops);
            }
        }
        if (matureDepositTick < 0 && oakWarehouse > 0) {
            BlockPos changed = increasedContainer(lastOakWarehouseCounts, oakCounts);
            check(changed != null, "oak_log appeared in warehouse without an identifiable receiving container");
            check(oakWarehouse == 1, "unexpected oak_log count on first mature-tree deposit: " + oakWarehouse);
            boolean touched = CitizenBlocks.inReach(worker, changed)
                    || Boolean.TRUE.equals(reachedOakWarehousePositions.get(changed));
            check(touched, "lumberjack deposited oak_log without reaching the real warehouse container at "
                    + shortPos(changed));
            matureDepositTick = ticks;
            matureDepositContainer = changed.immutable();
            note("LUMBER-REPLANT-MATURE deposited tick=" + ticks + " container="
                    + shortPos(matureDepositContainer) + " worker=" + shortPos(worker.blockPosition())
                    + " item=oak_log warehouse=1 workerCarried=" + oakCarried + " drops=" + oakDrops);
        }
        if (ticks % 100 == 0) {
            note("LUMBER-REPLANT-MATURE progress tick=" + ticks + " target=" + shortPos(replantTarget)
                    + " targetState=" + level.getBlockState(replantTarget).getBlock() + " blocks="
                    + replantBlockCount(level) + " worker=" + shortPos(worker.blockPosition())
                    + " activity=" + worker.activity() + " oakCarried=" + oakCarried
                    + " oakWarehouse=" + oakWarehouse + " axes=" + woodenAxeTotal(level)
                    + " axeDamage=" + worker.getMainHandItem().getDamageValue());
        }
        if (matureDepositTick < 0) {
            check(ticks <= 20 + STALL_TICKS, "mature lumberjack production timed out at tick=" + ticks
                    + " worker=" + shortPos(worker.blockPosition()) + " target=" + shortPos(replantTarget)
                    + " targetState=" + level.getBlockState(replantTarget) + " activity=" + worker.activity()
                    + " oakCarried=" + oakCarried + " oakWarehouse=" + oakWarehouse
                    + " oakDrops=" + oakDrops + " axes=" + woodenAxeTotal(level)
                    + " grown=" + matureGrowthSeen + " treeLogs=" + matureTreeLogStates.size()
                    + " protectedLogsUnchanged=true");
            rememberOakWarehouse(oakCounts);
            return;
        }
        check(oakDrops == 0, "mature-tree oak_log item drops leaked: " + oakDrops);
        check(worker.countItem(MATURE_LOG_ITEM) == 0,
                "worker still carries oak_log after warehouse deposit: " + worker.countItem(MATURE_LOG_ITEM));
        check(oakWarehouse == 1, "warehouse oak_log count changed after first deposit: " + oakWarehouse);
        if (ticks < matureDepositTick + MATURE_POST_DEPOSIT_STABLE_TICKS) {
            rememberOakWarehouse(oakCounts);
            return;
        }
        verifyMatureTreeFinal(level, worker, oakCounts);
        finish("PASS LUMBER-REPLANT-MATURE tick=" + ticks + " sapling=minecraft:oak_sapling"
                + " log=" + MATURE_LOG_ITEM + " plots=12 samePlot=" + shortPos(replantTarget)
                + " stateTimeline=air->oak_sapling(tick" + maturePlacedTick + ")->oak_log(tick"
                + matureGrowthTick + ")->air(tick" + matureChoppedTick + ")"
                + " growth=test-side-vanilla-bonemeal calls=" + matureGrowthAttempts
                + " placedGameTick=" + maturePlacedGameTick + " growthGameTick=" + matureGrowthGameTick
                + " guardTicks=" + MATURE_IMMATURE_GUARD_TICKS + " treeLogs=" + matureTreeLogStates.size()
                + " trunk=" + matureTrunkLogs + " leaves=" + matureTreeLeaves
                + " remainingTreeLogs=" + (matureTreeLogStates.size() - 1)
                + " harvestedToWarehouse=" + oakWarehouse + " workerCarried=0 drops=0"
                + " protectedOakLogs=" + protectedOakLogs
                + " protectedStructureLogs=" + protectedStructureLogCount + " protectedUnchanged=true"
                + " withdrawTick=" + matureWithdrawTick + " chopTick=" + matureChoppedTick
                + " depositTick=" + matureDepositTick + " depositContainer=" + shortPos(matureDepositContainer)
                + " choppedBy=" + lumberjackId + " chopWorker=" + shortPos(matureChopWorkerPos)
                + " crafted=" + WOODEN_AXE + " axeDamage=" + worker.getMainHandItem().getDamageValue()
                + " saplings=12->11 postDepositStableTicks=" + MATURE_POST_DEPOSIT_STABLE_TICKS
                + " workerActivity=" + worker.activity());
        rememberOakWarehouse(oakCounts);
    }

    private void monitorMatureTrunk(ServerLevel level, CitizenEntity worker) {
        observeYardGate(level, worker);
        observeMatureReplant(level, worker);
        if (finished) {
            return;
        }
        observeToolWorkflow(level, worker);
        if (finished) {
            return;
        }
        int oakCarried = worker.countItem(MATURE_LOG_ITEM);
        int oakDrops = itemDropCount(level, Items.OAK_LOG);
        Map<BlockPos, Integer> oakCounts = oakWarehouseCounts(level);
        long oakWarehouse = oakCounts.values().stream().mapToLong(Integer::longValue).sum();
        for (BlockPos pos : oakCounts.keySet()) {
            if (CitizenBlocks.inReach(worker, pos)) {
                reachedOakWarehousePositions.put(pos, true);
            }
        }
        check(oakDrops == 0, "mature trunk fixture observed dropped oak_log: " + oakDrops);
        if (matureGrowthSeen) {
            observeMatureTrunkHarvests(level, worker, oakCarried);
            if (trunkCarryStop && !restartedTrunk && !checkpointSaved
                    && matureHarvestEvents.size() == 2
                    && matureDepositEvents.size() == 1
                    && matureWarehouseSeen == 1
                    && oakCarried == 1 && oakWarehouse == 1 && oakDrops == 0
                    && worker.getMainHandItem().is(Items.WOODEN_AXE)
                    && worker.getMainHandItem().getDamageValue() == 2) {
                saveTrunkCarriedCheckpoint(level, worker);
                return;
            }
            check(oakWarehouse >= matureWarehouseSeen,
                    "warehouse oak_log count decreased during trunk harvest: was=" + matureWarehouseSeen
                            + " now=" + oakWarehouse);
            if (oakWarehouse > matureWarehouseSeen) {
                check(oakWarehouse == matureWarehouseSeen + 1L,
                        "more than one oak_log entered the warehouse in one step: was=" + matureWarehouseSeen
                                + " now=" + oakWarehouse);
                check(oakCarried == 0,
                        "worker still carried oak_log on the tick one was deposited: " + oakCarried);
                check(matureDepositEvents.size() < matureHarvestEvents.size(),
                        "oak_log was deposited without a corresponding real trunk harvest: deposits="
                                + matureDepositEvents.size() + " harvests=" + matureHarvestEvents.size());
                BlockPos changed = increasedContainer(lastOakWarehouseCounts, oakCounts);
                check(changed != null, "oak_log appeared without an identifiable receiving container");
                boolean workerAtContainer = CitizenBlocks.inReach(worker, changed);
                boolean touched = workerAtContainer
                        || Boolean.TRUE.equals(reachedOakWarehousePositions.get(changed));
                check(touched, "lumberjack deposited oak_log without reaching the real warehouse container at "
                        + shortPos(changed));
                int total = matureWarehouseSeen + 1;
                matureDepositEvents.add(new MatureDeposit(total, ticks, level.getGameTime(),
                        changed.immutable(), workerAtContainer));
                matureWarehouseSeen = total;
                if (matureDepositTick < 0) {
                    matureDepositTick = ticks;
                    matureDepositContainer = changed.immutable();
                }
                matureLastProgressTick = ticks;
                note("LUMBER-REPLANT-MATURE trunk-deposited index=" + (total - 1) + " tick=" + ticks
                        + " gameTick=" + level.getGameTime() + " container=" + shortPos(changed)
                        + " worker=" + shortPos(worker.blockPosition()) + " workerInReach="
                        + workerAtContainer + " item=oak_log*1 warehouseTotal=" + total
                        + " workerCarried=0 drops=0");
            } else {
                check(oakWarehouse == matureWarehouseSeen,
                        "warehouse oak_log accounting did not advance with a deposit");
            }
            check(matureDepositEvents.size() <= matureHarvestEvents.size(),
                    "warehouse holds more harvested oak_logs than trunk removals: deposits="
                            + matureDepositEvents.size() + " harvests=" + matureHarvestEvents.size());
            int remaining = verifyMatureTrunkLogs(level, matureHarvestEvents.size());
            check(remaining == matureTreeLogStates.size() - matureHarvestEvents.size(),
                    "remaining tree log block count mismatch: remaining=" + remaining + " grown="
                            + matureTreeLogStates.size() + " harvested=" + matureHarvestEvents.size());
            long tracked = remaining + oakWarehouse + oakCarried + oakDrops;
            check(tracked == matureTreeLogStates.size(),
                    "mature trunk log conservation failed: worldRemaining=" + remaining
                            + " warehouse=" + oakWarehouse + " worker=" + oakCarried
                            + " drops=" + oakDrops + " grown=" + matureTreeLogStates.size());
        } else {
            check(oakCarried == 0 && oakWarehouse == 0 && oakDrops == 0,
                    "oak_log moved before the worker-planted tree grew: carried=" + oakCarried
                            + " warehouse=" + oakWarehouse + " drops=" + oakDrops);
        }
        if (ticks % 100 == 0) {
            note("LUMBER-REPLANT-MATURE trunk-progress tick=" + ticks + " target="
                    + shortPos(replantTarget) + " targetState=" + level.getBlockState(replantTarget).getBlock()
                    + " worker=" + shortPos(worker.blockPosition()) + " activity=" + worker.activity()
                    + " oakCarried=" + oakCarried + " oakWarehouse=" + oakWarehouse
                    + " harvested=" + matureHarvestEvents.size() + " deposited="
                    + matureDepositEvents.size() + " ownedRoot="
                    + LumberCampReplant.isOwnedMatureOakLog(level, town, lumberCamp, replantTarget)
                    + " harvestableRoot="
                    + LumberCampReplant.isHarvestableOwnedMatureOakTrunk(level, town, lumberCamp, replantTarget)
                    + " rootInReach=" + CitizenBlocks.inReach(worker, replantTarget)
                    + " rootPath=" + NewTownLive.logisticsPathReachable(level, lumberjackId, replantTarget)
                    + " axeDamage="
                    + worker.getMainHandItem().getDamageValue());
        }
        if (matureLastProgressTick >= 0) {
            check(ticks <= matureLastProgressTick + STALL_TICKS,
                    "mature trunk production timed out at tick=" + ticks + " lastProgress="
                            + matureLastProgressTick + " worker=" + shortPos(worker.blockPosition())
                            + " target=" + shortPos(replantTarget) + " targetState="
                            + level.getBlockState(replantTarget) + " activity=" + worker.activity()
                            + " oakCarried=" + oakCarried + " oakWarehouse=" + oakWarehouse
                            + " harvested=" + matureHarvestEvents.size() + " deposited="
                            + matureDepositEvents.size() + " axeDamage="
                            + worker.getMainHandItem().getDamageValue());
        }
        boolean idle = "\u9644\u8fd1\u6ca1\u6709\u53ef\u7528\u539f\u6728".equals(worker.activity());
        boolean settled = matureHarvestEvents.size() == MAX_REACHABLE_TRUNK_OFFSET + 1
                && matureDepositEvents.size() == matureHarvestEvents.size()
                && oakCarried == 0
                && oakWarehouse == matureDepositEvents.size()
                && idle
                && (!cycleExpectsReplant || cycleReplantPlacedSeen)
                && (!cycleOccupiedControl || cycleOccupiedInjected);
        matureStableTicks = settled ? matureStableTicks + 1 : 0;
        if (matureStableTicks >= MATURE_POST_DEPOSIT_STABLE_TICKS) {
            verifyMatureTrunkFinal(level, worker, oakCounts);
            if (replantCycle) {
                finishCycleOutcome(level, worker, oakCounts);
                rememberOakWarehouse(oakCounts);
                return;
            }
            finish("PASS LUMBER-REPLANT-TRUNK" + (restartedTrunk ? "-RESTART" : "")
                    + " tick=" + ticks + " sapling=minecraft:oak_sapling"
                    + " log=" + MATURE_LOG_ITEM + " plots=12 samePlot=" + shortPos(replantTarget)
                    + " stateTimeline=air->oak_sapling(tick" + maturePlacedTick + ")->oak_log(tick"
                    + matureGrowthTick + ")->air(tick" + matureChoppedTick + ")"
                    + " growth=test-side-vanilla-bonemeal calls=" + matureGrowthAttempts
                    + " placedGameTick=" + maturePlacedGameTick + " growthGameTick="
                    + matureGrowthGameTick + " guardTicks=" + MATURE_IMMATURE_GUARD_TICKS
                    + " treeLogs=" + matureTreeLogStates.size() + " trunk=" + matureTrunkLogs
                    + " leaves=" + matureTreeLeaves + " harvested=" + matureHarvestEvents.size()
                    + " remainingTreeLogs=" + (matureTreeLogStates.size() - matureHarvestEvents.size())
                    + " warehouseOakLogs=" + oakWarehouse + " workerCarried=0 drops=0"
                    + " harvests=" + matureHarvestSummary() + " deposits=" + matureDepositSummary()
                    + " withdrawTick=" + matureWithdrawTick + " placedTick=" + maturePlacedTick
                    + " choppedBy=" + lumberjackId + " crafted=" + WOODEN_AXE
                    + " axes=1 axeDamage=" + worker.getMainHandItem().getDamageValue()
                    + " durabilityUsed=" + worker.getMainHandItem().getDamageValue()
                    + " saplings=" + (12 + matureExtraSaplings()) + "->"
                    + (11 - matureVanillaReplacedPlots.size() + matureExtraSaplings())
                    + " extraSaplingWarehouse=" + replantWarehouseCount(level)
                    + " rootReplanted=" + cycleReplantPlacedSeen
                    + " vanillaReplacedNurseryPlots=" + matureVanillaReplacementSummary()
                    + " rootStillAir="
                    + level.getBlockState(replantTarget).isAir()
                    + " postDepositStableTicks=" + MATURE_POST_DEPOSIT_STABLE_TICKS
                    + " workerActivity=" + worker.activity()
                    + (restartedTrunk
                    ? " restarted=true resumeGameTick=" + resumeGameTick
                    + " sameWorker=" + lumberjackId
                    + " carriedAcrossRestart=oak_log*1 priorHarvests=" + trunkHarvestsAtResume
                    + " priorDeposits=" + trunkDepositsAtResume
                    + " harvestedAfterRestart=" + (matureHarvestEvents.size() - trunkHarvestsAtResume)
                    + " depositedAfterRestart=" + (matureDepositEvents.size() - trunkDepositsAtResume)
                    + " preRestartAxeDamage=2 axeDamageAfterRestart="
                    + worker.getMainHandItem().getDamageValue()
                    : ""));
        }
        rememberOakWarehouse(oakCounts);
    }

    private void observeMatureTrunkHarvests(ServerLevel level, CitizenEntity worker, int oakCarried) {
        int removed = 0;
        while (removed < matureTrunkPositions.size()) {
            BlockState current = level.getBlockState(matureTrunkPositions.get(removed));
            if (current.isAir()
                    || (cycleReplantPlacedSeen && removed == 0 && current.is(Blocks.OAK_SAPLING))
                    || (cycleOccupiedInjected && removed == 0 && current.is(Blocks.STONE))) {
                removed++;
                continue;
            }
            break;
        }
        check(removed >= matureHarvestEvents.size(),
                "an already-harvested trunk log reappeared: harvested=" + matureHarvestEvents.size()
                        + " contiguousAir=" + removed);
        check(removed <= matureHarvestEvents.size() + 1,
                "multiple or out-of-order trunk logs disappeared in one tick: harvested="
                        + matureHarvestEvents.size() + " contiguousAir=" + removed);
        if (removed <= matureHarvestEvents.size()) {
            return;
        }
        int index = matureHarvestEvents.size();
        BlockPos pos = matureTrunkPositions.get(index);
        BlockState original = matureTreeLogStates.get(pos);
        check(isVerticalOakLog(original),
                "trunk harvest target was not a recorded vertical oak_log: " + shortPos(pos));
        for (int i = 0; i < matureTrunkPositions.size(); i++) {
            BlockPos trunkPos = matureTrunkPositions.get(i);
            BlockState current = level.getBlockState(trunkPos);
            if (i < removed) {
                if (cycleReplantPlacedSeen && i == 0) {
                    check(current.is(Blocks.OAK_SAPLING),
                            "replanted cycle root was not a real oak_sapling: " + shortPos(trunkPos)
                                    + " state=" + current);
                } else if (cycleOccupiedInjected && i == 0) {
                    check(current.is(Blocks.STONE),
                            "occupied cycle root lost the injected real stone: " + shortPos(trunkPos)
                                    + " state=" + current);
                } else {
                    check(current.isAir(), "removed lower trunk log was replaced: " + shortPos(trunkPos)
                            + " state=" + current);
                }
            } else {
                check(current.equals(matureTreeLogStates.get(trunkPos)),
                        "upper or non-next trunk log changed at " + shortPos(trunkPos) + ": expected="
                                + matureTreeLogStates.get(trunkPos) + " actual=" + current);
            }
        }
        double distance = worker.distanceToSqr(pos.getX() + 0.5D, pos.getY() + 0.5D,
                pos.getZ() + 0.5D);
        boolean inReachAfterChop = CitizenBlocks.inReach(worker, pos);
        check(distance <= 36.0D && inReachAfterChop,
                "trunk log disappeared outside real reach: index=" + index + " pos=" + shortPos(pos)
                        + " distanceSq=" + distance + " inReach=" + inReachAfterChop + " worker="
                        + shortPos(worker.blockPosition()));
        check(matureChoppedSeen, "a trunk log disappeared before the root-harvest observer saw it");
        check(oakCarried == 1, "trunk log did not become exactly one carried oak_log: " + oakCarried);
        ItemStack axe = worker.getMainHandItem();
        int expectedDamage = matureHarvestEvents.size() + 1;
        check(axe.is(Items.WOODEN_AXE) && axe.isDamageableItem(),
                "trunk log was harvested without the real crafted wooden axe: " + axe);
        check(axe.getDamageValue() == expectedDamage,
                "wooden axe damage did not advance once per real trunk harvest: expected="
                        + expectedDamage + " actual=" + axe.getDamageValue());
        check(matureGrowthGameTick > 0L && level.getGameTime() > matureGrowthGameTick,
                "trunk log changed without following the recorded vanilla growth");
        matureHarvestEvents.add(new MatureHarvest(pos.immutable(), ticks, level.getGameTime(),
                worker.blockPosition().immutable(), distance, expectedDamage));
        matureCarryingSeen = true;
        matureLastProgressTick = ticks;
        note("LUMBER-REPLANT-MATURE trunk-harvested index=" + index + " pos=" + shortPos(pos)
                + " tick=" + ticks + " gameTick=" + level.getGameTime() + " worker="
                + shortPos(worker.blockPosition()) + " distanceSq=" + distance
                + " inReachAfterChop=true carried=oak_log*1 drops=0 axeDamage=" + expectedDamage
                + " order=owned-column-bottom-up");
    }

    private int verifyMatureTrunkLogs(ServerLevel level, int removed) {
        check(removed >= 0 && removed < matureTrunkPositions.size(),
                "nursery trunk harvest must leave at least one owned trunk log as its anchor: removed="
                        + removed + " trunk=" + matureTrunkPositions.size());
        int remaining = 0;
        for (int i = 0; i < matureTrunkPositions.size(); i++) {
            BlockPos pos = matureTrunkPositions.get(i);
            BlockState original = matureTreeLogStates.get(pos);
            check(isVerticalOakLog(original),
                    "recorded trunk position is not a vertical oak_log: " + shortPos(pos));
            BlockState current = level.getBlockState(pos);
            if (i < removed) {
                if (cycleReplantPlacedSeen && i == 0) {
                    check(current.is(Blocks.OAK_SAPLING),
                            "replanted cycle root was not a real oak_sapling: " + shortPos(pos)
                                    + " state=" + current);
                } else if (cycleOccupiedInjected && i == 0) {
                    check(current.is(Blocks.STONE),
                            "occupied cycle root lost the injected real stone: " + shortPos(pos)
                                    + " state=" + current);
                } else {
                    check(current.isAir(), "harvested trunk position was not air: " + shortPos(pos)
                            + " state=" + current);
                }
            } else {
                check(current.equals(original), "remaining trunk state changed at " + shortPos(pos)
                        + ": expected=" + original + " actual=" + current);
                remaining++;
            }
        }
        for (Map.Entry<BlockPos, BlockState> entry : matureTreeLogStates.entrySet()) {
            if (matureTrunkPositions.contains(entry.getKey())) {
                continue;
            }
            BlockState current = level.getBlockState(entry.getKey());
            check(current.equals(entry.getValue()),
                    "connected non-tree-column branch or neighbour log changed at " + shortPos(entry.getKey())
                            + ": expected=" + entry.getValue() + " actual=" + current);
            remaining++;
        }
        int actualOakLogs = 0;
        for (int dx = -8; dx <= 8; dx++) {
            for (int dz = -8; dz <= 8; dz++) {
                for (int dy = 0; dy <= 16; dy++) {
                    BlockPos pos = replantTarget.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos) || protectedStructureLogs.containsKey(pos)) {
                        continue;
                    }
                    if (level.getBlockState(pos).is(Blocks.OAK_LOG)) {
                        actualOakLogs++;
                    }
                }
            }
        }
        check(actualOakLogs == remaining,
                "world oak_log count differs from the recorded grown-tree remainder: actual="
                        + actualOakLogs + " recordedRemaining=" + remaining);
        return remaining;
    }

    private void verifyMatureTrunkFinal(ServerLevel level, CitizenEntity worker, Map<BlockPos, Integer> oakCounts) {
        verifyProtectedStructureLogs(level, "mature trunk final");
        check(matureWithdrawSeen && matureHeldSeen && maturePlacedSeen && matureGuardComplete && matureGrowthSeen,
                "mature trunk planted-growth chain incomplete: withdraw=" + matureWithdrawSeen
                        + " held=" + matureHeldSeen + " placed=" + maturePlacedSeen + " guard="
                        + matureGuardComplete + " grown=" + matureGrowthSeen);
        check(matureChoppedSeen && matureCarryingSeen && matureChopWorkerPos != null,
                "mature trunk harvest chain incomplete: root=" + matureChoppedSeen + " carried="
                        + matureCarryingSeen);
        int harvested = matureHarvestEvents.size();
        check(harvested >= 2, "fewer than two real oak_log blocks were harvested from the owned trunk: "
                + harvested);
        check(matureDepositEvents.size() == harvested,
                "not every harvested trunk log reached the real warehouse: harvested=" + harvested
                        + " deposits=" + matureDepositEvents.size());
        if (restartedTrunk) {
            check(trunkRestartVerified && trunkRestartCarriedSeen,
                    "mature trunk restart was not verified with the inherited carried oak_log: verified="
                            + trunkRestartVerified + " carried=" + trunkRestartCarriedSeen);
            check(trunkHarvestsAtResume == 2 && trunkDepositsAtResume == 1,
                    "mature trunk restart checkpoint accounting changed: harvests=" + trunkHarvestsAtResume
                            + " deposits=" + trunkDepositsAtResume);
            check(harvested > trunkHarvestsAtResume && matureDepositEvents.size() > trunkDepositsAtResume,
                    "restart did not continue harvesting and depositing the same owned trunk: harvested="
                            + harvested + " resumedHarvests=" + trunkHarvestsAtResume + " deposits="
                            + matureDepositEvents.size() + " resumedDeposits=" + trunkDepositsAtResume);
            check(matureDepositEvents.get(trunkDepositsAtResume).gameTick() > resumeGameTick,
                    "carried oak_log was not deposited after the restart: depositGameTick="
                            + matureDepositEvents.get(trunkDepositsAtResume).gameTick()
                            + " resumeGameTick=" + resumeGameTick);
        }
        check(harvested < matureTrunkPositions.size(),
                "fixture/runtime consumed the final trunk anchor: harvested=" + harvested + " trunk="
                        + matureTrunkPositions.size());
        check(maturePlacedGameTick > matureWithdrawGameTick && matureGrowthGameTick > maturePlacedGameTick,
                "mature trunk growth timeline is out of order: withdraw=" + matureWithdrawGameTick
                        + " placed=" + maturePlacedGameTick + " grown=" + matureGrowthGameTick);
        long previousGameTick = matureGrowthGameTick;
        for (int i = 0; i < matureHarvestEvents.size(); i++) {
            MatureHarvest harvest = matureHarvestEvents.get(i);
            check(harvest.gameTick() > previousGameTick,
                    "trunk harvest ticks are not strictly ordered at index=" + i);
            previousGameTick = harvest.gameTick();
            check(i < matureDepositEvents.size(), "missing deposit for trunk harvest index=" + i);
            MatureDeposit deposit = matureDepositEvents.get(i);
            check(deposit.gameTick() > harvest.gameTick(),
                    "trunk log was deposited before it was harvested at index=" + i);
            previousGameTick = deposit.gameTick();
        }
        int remaining = verifyMatureTrunkLogs(level, harvested);
        check(remaining == matureTreeLogStates.size() - harvested,
                "mature trunk remaining-log accounting mismatch: remaining=" + remaining + " grown="
                        + matureTreeLogStates.size() + " harvested=" + harvested);
        long oakWarehouse = oakCounts.values().stream().mapToLong(Integer::longValue).sum();
        int oakCarried = worker.countItem(MATURE_LOG_ITEM);
        int oakDrops = itemDropCount(level, Items.OAK_LOG);
        check(oakWarehouse == harvested && matureWarehouseSeen == harvested,
                "warehouse must contain exactly one real oak_log per trunk harvest: warehouse="
                        + oakWarehouse + " observed=" + matureWarehouseSeen + " harvested=" + harvested);
        check(oakCarried == 0, "lumberjack still carries harvested oak_log: " + oakCarried);
        check(oakDrops == 0, "harvested oak_log item drops leaked: " + oakDrops);
        check(remaining + oakWarehouse + oakCarried + oakDrops == matureTreeLogStates.size(),
                "mature trunk log conservation failed at final: remaining=" + remaining + " warehouse="
                        + oakWarehouse + " worker=" + oakCarried + " drops=" + oakDrops + " grown="
                        + matureTreeLogStates.size());
        check(townItemTotal(level, MATURE_LOG_ITEM) == harvested,
                "town-wide oak_log item total does not equal harvested trunk logs: items="
                        + townItemTotal(level, MATURE_LOG_ITEM) + " harvested=" + harvested);
        check(harvested == MAX_REACHABLE_TRUNK_OFFSET + 1 && matureWarehouseSeen == harvested,
                "reachable logs were not banked exactly once");
        for (BlockPos upper : matureTrunkPositions.subList(harvested, matureTrunkPositions.size())) {
            check(LumberCampReplant.isOwnedMatureOakLog(level, town, lumberCamp, upper)
                            && !LumberCampReplant.isHarvestableOwnedMatureOakTrunk(level, town, lumberCamp, upper),
                    "upper trunk lost protection at " + shortPos(upper));
        }
        BlockState root = level.getBlockState(replantTarget);
        check(cycleExpectsReplant ? root.is(Blocks.OAK_SAPLING)
                        : cycleOccupiedControl ? root.is(Blocks.STONE) : root.isAir(),
                "unexpected root after harvest: " + root);
        if (cycleExpectsReplant) {
            check(cycleReplantHeldSeen && cycleReplantPlacedSeen
                            && cycleReplantWithdrawGameTick > matureDepositEvents.getLast().gameTick()
                            && cycleReplantPlacedGameTick > cycleReplantWithdrawGameTick
                            && cycleReplantWithdrawWorkerPos.distSqr(cycleReplantPlaceWorkerPos) > 64.0D,
                    "missing warehouse-to-plot trip after banking the last log");
        }
        int blocks = replantBlockCount(level);
        int warehouseSaplings = replantWarehouseCount(level);
        int carriedSaplings = worker.countItem(REPLANT_ITEM);
        int saplingDrops = replantDropCount(level);
        int expectedExtraSaplings = matureExtraSaplings() - (cycleExpectsReplant ? 1 : 0);
        int expectedPlotSaplings = 11 - matureVanillaReplacedPlots.size() + (cycleExpectsReplant ? 1 : 0);
        check(blocks == expectedPlotSaplings
                        && warehouseSaplings == expectedExtraSaplings && carriedSaplings == 0
                        && saplingDrops == 0,
                "trunk harvest sapling conservation failed: blocks=" + blocks + " warehouseSaplings="
                        + warehouseSaplings + " expectedExtra=" + expectedExtraSaplings + " carried="
                        + carriedSaplings + " drops=" + saplingDrops + " expectedBlocks="
                        + expectedPlotSaplings + " vanillaReplaced=" + matureVanillaReplacementSummary());
        int extraAtSource = 0;
        int extraTotal = 0;
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            int count = TownStorage.count(List.of(container), REPLANT_ITEM);
            extraTotal += count;
            if (container instanceof BlockEntity blockEntity
                    && blockEntity.getBlockPos().equals(toolContainerPos)) {
                extraAtSource = count;
            }
        }
        check(extraTotal == expectedExtraSaplings && extraAtSource == expectedExtraSaplings,
                "warehouse sapling control mismatch: total=" + extraTotal + " atSource=" + extraAtSource
                        + " expected=" + expectedExtraSaplings + " source=" + shortPos(toolContainerPos));
        check(townItemTotal(level, TOOL_PLANKS) == expectedResidualPlanks()
                        && townItemTotal(level, TOOL_STICK) == expectedResidualSticks()
                        && worker.countItem(TOOL_PLANKS) == 0 && worker.countItem(TOOL_STICK) == 0,
                "tool recipe ingredients were not consumed exactly: planks="
                        + townItemTotal(level, TOOL_PLANKS) + " sticks=" + townItemTotal(level, TOOL_STICK));
        check(toolCraftedSeen && ingredientsHeldExact && workbenchConfirmed,
                "real wood-axe crafting chain incomplete: crafted=" + toolCraftedSeen + " ingredientsHeld="
                        + ingredientsHeldExact + " workbench=" + workbenchConfirmed);
        check(woodenAxeTotal(level) == 1 && maxWoodenAxesSeen <= 1,
                "wooden axe count mismatch: now=" + woodenAxeTotal(level) + " maxSeen=" + maxWoodenAxesSeen);
        ItemStack axe = worker.getMainHandItem();
        check(axe.is(Items.WOODEN_AXE) && axe.isDamageableItem(),
                "lumberjack is not holding the real crafted wooden axe: " + axe);
        check(axe.getDamageValue() == harvested && axe.getDamageValue() < axe.getMaxDamage(),
                "wooden axe durability mismatch after sequential trunk harvest: damage="
                        + axe.getDamageValue() + " harvested=" + harvested + " max=" + axe.getMaxDamage());
        check("\u9644\u8fd1\u6ca1\u6709\u53ef\u7528\u539f\u6728".equals(worker.activity()),
                "worker still pursues an unreachable upper log or another tree after deposit: "
                        + worker.activity());
        check(tallyLumberjacks(level, false) == 1, "expected exactly one legitimate lumberjack");
        check(town.lumberCamp() != null && town.lumberCamp().isOperational(),
                "lumber camp was not operational at mature trunk completion");
        check(TownStorage.warehouseContainers(level, town).size() >= 1,
                "real warehouse containers disappeared");
        int protectedBranches = matureTreeLogStates.size() - matureTrunkPositions.size();
        note("LUMBER-REPLANT-TRUNK accounting grown=" + matureTreeLogStates.size() + " trunkColumn="
                + matureTrunkPositions.size() + " harvested=" + harvested + " remainingTree=" + remaining
                + " warehouse=" + oakWarehouse + " worker=0 drops=0"
                + " nonTrunkLogsProtectedUnchanged=" + protectedBranches
                + " protectedOakLogs=" + protectedOakLogs + " protectedStructureLogs="
                + protectedStructureLogCount + " allProtectedStatesIdentical=true"
                + " saplingsBlocks=" + blocks + " extraWarehouseSapling=" + extraAtSource
                + " vanillaReplacedNurseryPlots=" + matureVanillaReplacementSummary()
                + " axeType=" + WOODEN_AXE + " axes=1 axeDamage=" + axe.getDamageValue()
                + " durabilityUsed=" + axe.getDamageValue() + " toolInputs=oak_planks*3+stick*2 residual="
                + townItemTotal(level, TOOL_PLANKS) + "/" + townItemTotal(level, TOOL_STICK)
                + " minTargetDistanceSq=" + matureMinTargetDistanceSq);
    }

    private String matureHarvestSummary() {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < matureHarvestEvents.size(); i++) {
            MatureHarvest event = matureHarvestEvents.get(i);
            if (i > 0) {
                out.append(';');
            }
            out.append(i).append('@').append(shortPos(event.pos())).append(" tick=").append(event.tick())
                    .append(" gameTick=").append(event.gameTick()).append(" worker=")
                    .append(shortPos(event.workerPos())).append(" distanceSq=").append(event.distanceSq())
                    .append(" axeDamage=").append(event.axeDamage());
        }
        return out.append(']').toString();
    }

    private String matureDepositSummary() {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < matureDepositEvents.size(); i++) {
            MatureDeposit event = matureDepositEvents.get(i);
            if (i > 0) {
                out.append(';');
            }
            out.append(i).append(" tick=").append(event.tick()).append(" gameTick=")
                    .append(event.gameTick()).append(" container=").append(shortPos(event.container()))
                    .append(" inReach=").append(event.workerInReach());
        }
        return out.append(']').toString();
    }

    private int matureExtraSaplings() {
        return matureSurplusSapling ? 1 : 0;
    }

    private void finishCycleOutcome(ServerLevel level, CitizenEntity worker, Map<BlockPos, Integer> oakCounts) {
        check(replantCycle, "cycle outcome requires the cycle scenario");
        if (cycleExpectsReplant) {
            check(cycleReplantWithdrawSeen && cycleReplantHeldSeen && cycleReplantPlacedSeen
                            && level.getBlockState(replantTarget).is(Blocks.OAK_SAPLING),
                    "cycle did not complete the real warehouse withdrawal and root replant: withdrawn="
                            + cycleReplantWithdrawSeen + " held=" + cycleReplantHeldSeen + " placed="
                            + cycleReplantPlacedSeen + " root=" + level.getBlockState(replantTarget));
        } else if (cycleMissingControl) {
            check(level.getBlockState(replantTarget).isAir() && !cycleReplantWithdrawSeen
                            && !cycleReplantHeldSeen && !cycleReplantPlacedSeen,
                    "missing-sapling cycle control replanted or withdrew a sapling: root="
                            + level.getBlockState(replantTarget));
        } else {
            check(cycleOccupiedInjected && level.getBlockState(replantTarget).is(Blocks.STONE)
                            && !cycleReplantPlacedSeen && !cycleReplantWithdrawSeen
                            && !cycleReplantHeldSeen && worker.countItem(REPLANT_ITEM) == 0,
                    "occupied cycle control did not preserve its occupant and stock: injected="
                            + cycleOccupiedInjected + " placed=" + cycleReplantPlacedSeen + " root="
                            + level.getBlockState(replantTarget) + " carried="
                            + worker.countItem(REPLANT_ITEM));
        }
        if (yardGateProbe) {
            StringBuilder footprintChanges = new StringBuilder();
            int footprintChanged = 0;
            for (Map.Entry<BlockPos, String> entry : yardGateFootprints.entrySet()) {
                BlockPos at = entry.getKey();
                String now = level.getBlockState(at).getBlock().builtInRegistryHolder().key().location() + "|"
                        + level.getBlockState(at.above()).getBlock().builtInRegistryHolder().key().location();
                if (!entry.getValue().equals(now)) {
                    footprintChanged++;
                    if (footprintChanges.length() < 300) {
                        footprintChanges.append(shortPos(at)).append(':').append(entry.getValue()).append("->")
                                .append(now).append(';');
                    }
                }
            }
            StringBuilder roofChanges = new StringBuilder();
            int roofChanged = 0;
            for (Map.Entry<BlockPos, String> entry : yardGateRoofStates.entrySet()) {
                String now = level.getBlockState(entry.getKey()).getBlock().builtInRegistryHolder().key().location()
                        .toString();
                if (!entry.getValue().equals(now)) {
                    roofChanged++;
                    if (roofChanges.length() < 300) {
                        roofChanges.append(shortPos(entry.getKey())).append(':').append(entry.getValue())
                                .append("->").append(now).append(';');
                    }
                }
            }
            note("LUMBER-REPLANT-GATE diagnostics footprintChanged=" + footprintChanged + " ["
                    + footprintChanges + "] roofChanged=" + roofChanged + " [" + roofChanges + "]");
            check(fixtureOpenedCampDoors == 0,
                    "gate fixture must not open camp doors itself: opened=" + fixtureOpenedCampDoors);
            if (northGate) {
                check(TownStructures.doorFacing(lumberCamp.facing) == Direction.NORTH, "expected north gate");
            }
            if (blockedGate) {
                check(gateRestoredAt == gateBlockedAt + 80 && gateBlockedAt >= 0
                                && yardGateExitTicks.stream().anyMatch(t -> t > gateRestoredAt
                                && t < matureDepositEvents.getFirst().tick()),
                        "first cargo did not leave after the gate reopened");
            }
            check(yardGateSeenOutside && yardGateSeenInside && yardGateEntries >= 1,
                    "lumberjack never completed a real outside->v23-gate->inside trip: outside="
                            + yardGateSeenOutside + " inside=" + yardGateSeenInside + " entries="
                            + yardGateEntries + " exits=" + yardGateExits + " entryTicks=" + yardGateEntryTicks
                            + " exitTicks=" + yardGateExitTicks + " last=" + shortPos(yardGateLastPos));
            check(yardGateSaplingEntries >= 1,
                    "lumberjack did not enter through the v23 gate carrying the real sapling: saplingEntries="
                            + yardGateSaplingEntries + " logCarryExits=" + yardGateLogCarryExits);
            check(yardOffGateCrossings == 0 && yardGateExits >= 1 && yardGateLogCarryExits >= 1,
                    "lumberjack used an off-gate route instead of leaving through the v23 gate: offGateCrossings="
                            + yardOffGateCrossings + " exits=" + yardGateExits + " logCarryExits="
                            + yardGateLogCarryExits + " samples=" + yardOffGateSamples);
            check(yardGateGapInitial.equals(level.getBlockState(yardGateGap.above()))
                            && yardGateSideInitial.equals(level.getBlockState(yardGateSide.above())),
                    "yard gate standing cells changed during NPC traversal: gap="
                            + level.getBlockState(yardGateGap.above()) + " side="
                            + level.getBlockState(yardGateSide.above()));
            note("LUMBER-REPLANT-GATE final openedCampDoors=" + fixtureOpenedCampDoors + " entries="
                    + yardGateEntries + " exits=" + yardGateExits + " entryTicks=" + yardGateEntryTicks
                    + " exitTicks=" + yardGateExitTicks + " saplingEntries=" + yardGateSaplingEntries
                    + " logCarryExits=" + yardGateLogCarryExits + " offGateCrossings=" + yardOffGateCrossings
                    + " offGateSaplingCrossings=" + yardOffGateSaplingCrossings + " offGateLogCarryCrossings="
                    + yardOffGateLogCarryCrossings + " offGateSamples=" + yardOffGateSamples
                    + " gapFeet=" + shortPos(yardGateGap.above())
                    + " sideFeet=" + shortPos(yardGateSide.above()) + " gapState="
                    + level.getBlockState(yardGateGap.above()) + " sideState="
                    + level.getBlockState(yardGateSide.above()) + " target=" + shortPos(replantTarget));
        }
        int harvested = matureHarvestEvents.size();
        int remaining = matureTreeLogStates.size() - harvested;
        long oakWarehouse = oakCounts.values().stream().mapToLong(Integer::longValue).sum();
        note("LUMBER-REPLANT-CYCLE accounting grown=" + matureTreeLogStates.size() + " trunkColumn="
                + matureTrunkPositions.size() + " reachableHarvested=" + harvested + " remainingTree="
                + remaining + " warehouse=" + oakWarehouse + " workerCarried="
                + worker.countItem(MATURE_LOG_ITEM) + " drops=0"
                + " saplingsBlocks=" + replantBlockCount(level) + " warehouseSaplings="
                + replantWarehouseCount(level) + " root=" + level.getBlockState(replantTarget).getBlock()
                + " harvests=" + matureHarvestSummary() + " deposits=" + matureDepositSummary()
                + " axeDamage=" + worker.getMainHandItem().getDamageValue());
        finish("PASS LUMBER-REPLANT-CYCLE" + (yardGateProbe ? "-GATE"
                : cycleMissingControl ? "-MISSING" : cycleOccupiedControl ? "-OCCUPIED" : "")
                + " tick=" + ticks + " sapling=minecraft:oak_sapling log=" + MATURE_LOG_ITEM
                + " plots=12 samePlot=" + shortPos(replantTarget)
                + " growth=test-side-vanilla-bonemeal calls=" + matureGrowthAttempts
                + " treeLogs=" + matureTreeLogStates.size() + " trunk=" + matureTrunkLogs
                + " leaves=" + matureTreeLeaves + " harvested=" + harvested + " remainingTreeLogs="
                + remaining + " warehouseOakLogs=" + oakWarehouse + " workerCarried=0 drops=0"
                + " harvests=" + matureHarvestSummary() + " deposits=" + matureDepositSummary()
                + " axeDamage=" + worker.getMainHandItem().getDamageValue()
                + " saplingsBlocks=" + replantBlockCount(level) + " warehouseSaplings="
                + replantWarehouseCount(level) + " root=" + level.getBlockState(replantTarget).getBlock()
                + " rootStillAir=" + level.getBlockState(replantTarget).isAir()
                + " rootReplanted=" + level.getBlockState(replantTarget).is(Blocks.OAK_SAPLING)
                + " replantWithdrawTick=" + cycleReplantWithdrawTick + " replantPlacedTick="
                + cycleReplantPlacedTick + " replantWithdrawWorker="
                + shortPos(cycleReplantWithdrawWorkerPos) + " replantPlaceWorker="
                + shortPos(cycleReplantPlaceWorkerPos)
                + " postDepositStableTicks=" + MATURE_POST_DEPOSIT_STABLE_TICKS
                + " workerActivity=" + worker.activity()
                + (yardGateProbe ? " yardGate=pass openedCampDoors=" + fixtureOpenedCampDoors + " entries="
                + yardGateEntries + " exits=" + yardGateExits + " entryTicks=" + yardGateEntryTicks
                + " exitTicks=" + yardGateExitTicks + " saplingEntries=" + yardGateSaplingEntries
                + " logCarryExits=" + yardGateLogCarryExits + " offGateCrossings=" + yardOffGateCrossings
                + " offGateSaplingCrossings=" + yardOffGateSaplingCrossings + " offGateLogCarryCrossings="
                + yardOffGateLogCarryCrossings + " offGateSamples=" + yardOffGateSamples
                + " gapFeet=" + shortPos(yardGateGap.above())
                + " sideFeet=" + shortPos(yardGateSide.above()) + " gateIntact="
                + (yardGateGapInitial.equals(level.getBlockState(yardGateGap.above()))
                && yardGateSideInitial.equals(level.getBlockState(yardGateSide.above()))) : ""));
    }

    private static boolean isVerticalOakLog(BlockState state) {
        return state != null && state.is(Blocks.OAK_LOG)
                && state.hasProperty(RotatedPillarBlock.AXIS)
                && state.getValue(RotatedPillarBlock.AXIS) == Direction.Axis.Y;
    }

    private void observeMatureReplant(ServerLevel level, CitizenEntity worker) {
        verifyProtectedStructureLogs(level, "mature-tree replant/harvest");
        int blocks = replantBlockCount(level);
        int warehouse = replantWarehouseCount(level);
        int carried = worker.countItem(REPLANT_ITEM);
        int drops = replantDropCount(level);
        long total = blocks + warehouse + carried + drops;
        int extraSaplings = matureExtraSaplings();
        long expectedSaplings = matureGrowthSeen
                ? 11L - matureVanillaReplacedPlots.size() + extraSaplings
                : 12L + extraSaplings;
        check(total == expectedSaplings,
                "mature-tree sapling conversion conservation drift: blocks=" + blocks
                        + " warehouse=" + warehouse + " carried=" + carried + " drops=" + drops
                        + " total=" + total + " expected=" + expectedSaplings
                        + " grown=" + matureGrowthSeen + " tick=" + ticks
                        + " plots=" + replantPlotStateSummary(level));
        check(carried <= 1 && warehouse <= 1 + extraSaplings,
                "mature-tree fixture observed duplicate saplings: carried=" + carried + " warehouse=" + warehouse);
        BlockState targetState = level.getBlockState(replantTarget);
        if (!matureGrowthSeen) {
            if (!matureWithdrawSeen && carried > 0) {
                check(CitizenBlocks.inReach(worker, toolContainerPos),
                        "lumberjack withdrew sapling away from the real warehouse container at "
                                + shortPos(worker.blockPosition()) + " container=" + shortPos(toolContainerPos));
                check(warehouse == extraSaplings && blocks == 11,
                        "sapling withdrawal was not a real one-for-one transfer: blocks=" + blocks
                                + " warehouse=" + warehouse + " carried=" + carried);
                matureWithdrawSeen = true;
                matureWithdrawTick = ticks;
                matureWithdrawGameTick = level.getGameTime();
                matureWithdrawWorkerPos = worker.blockPosition().immutable();
                matureLastProgressTick = ticks;
                note("LUMBER-REPLANT-MATURE withdrawn tick=" + ticks + " worker="
                        + shortPos(matureWithdrawWorkerPos) + " container=" + shortPos(toolContainerPos)
                        + " carried=oak_sapling*1 warehouseSaplings=" + warehouse
                        + " authoredBlocks=11 total=" + total);
            }
            if (carried > 0) {
                matureHeldSeen = true;
                double distance = worker.distanceToSqr(replantTarget.getX() + 0.5D,
                        replantTarget.getY() + 0.5D, replantTarget.getZ() + 0.5D);
                matureMinTargetDistanceSq = Math.min(matureMinTargetDistanceSq, distance);
            }
            if (targetState.is(Blocks.OAK_SAPLING)) {
                if (!maturePlacedSeen) {
                    check(matureWithdrawSeen && matureWithdrawTick >= 0,
                            "oak sapling appeared at mature-tree plot without a real warehouse withdrawal");
                    check(carried == 0 && blocks == 12 && warehouse == extraSaplings && drops == 0,
                            "mature-tree sapling placement did not consume exactly one carried item: carried="
                                    + carried + " blocks=" + blocks + " warehouse=" + warehouse + " drops=" + drops);
                    check(CitizenBlocks.inReach(worker, replantTarget),
                            "mature-tree sapling was placed outside real interaction reach: worker="
                                    + shortPos(worker.blockPosition()) + " target=" + shortPos(replantTarget));
                    maturePlacedSeen = true;
                    maturePlacedTick = ticks;
                    maturePlacedGameTick = level.getGameTime();
                    maturePlaceWorkerPos = worker.blockPosition().immutable();
                    matureLastProgressTick = ticks;
                    note("LUMBER-REPLANT-MATURE placed tick=" + ticks + " worker="
                            + shortPos(maturePlaceWorkerPos) + " target=" + shortPos(replantTarget)
                            + " state=air->oak_sapling carriedSaplings=0 warehouseSaplings=" + warehouse
                            + " authoredBlocks=12"
                            + " inReach=true gameTick=" + maturePlacedGameTick);
                }
                check(blocks == 12 && warehouse == extraSaplings && carried == 0 && drops == 0,
                        "unripe sapling stock changed before growth: blocks=" + blocks + " warehouse="
                                + warehouse + " carried=" + carried + " drops=" + drops);
                check(worker.countItem(MATURE_LOG_ITEM) == 0 && oakWarehouseTotal(level) == 0
                                && itemDropCount(level, Items.OAK_LOG) == 0,
                        "oak_log appeared while the authored plot still held an immature sapling");
                if (maturePlacedSeen && ticks >= maturePlacedTick + MATURE_IMMATURE_GUARD_TICKS
                        && !matureGrowthSeen) {
                    matureGuardComplete = true;
                    note("LUMBER-REPLANT-MATURE immature-guard tick=" + ticks + " target="
                            + shortPos(replantTarget) + " state=oak_sapling heldTicks="
                            + (ticks - maturePlacedTick) + " worker=" + shortPos(worker.blockPosition())
                            + " activity=" + worker.activity() + " oakCarried=0 oakWarehouse=0 drops=0"
                            + " saplings=12 structureLogsUnchanged=true");
                    accelerateMatureGrowth(level);
                }
            } else if (targetState.isAir()) {
                check(!maturePlacedSeen, "restored mature-tree sapling disappeared before vanilla growth");
            } else {
                throw new AssertionError("mature-tree plot changed to unexpected pre-growth block: " + targetState);
            }
            return;
        }
        if (matureChoppedSeen) {
            observeRootRefill(level, worker, targetState, blocks, warehouse, carried, drops);
            return;
        }
        if (targetState.is(Blocks.OAK_LOG)) {
            check(!matureChoppedSeen, "grown oak root reappeared after harvest");
            check(matureTreeLogStates.containsKey(replantTarget),
                    "grown oak root is not part of the vanilla-generated tree record");
            double distance = worker.distanceToSqr(replantTarget.getX() + 0.5D,
                    replantTarget.getY() + 0.5D, replantTarget.getZ() + 0.5D);
            matureMinTargetDistanceSq = Math.min(matureMinTargetDistanceSq, distance);
            check(worker.countItem(MATURE_LOG_ITEM) == 0 && oakWarehouseTotal(level) == 0
                            && itemDropCount(level, Items.OAK_LOG) == 0,
                    "oak_log moved before the planted mature tree root was chopped");
        } else if (targetState.isAir()) {
            if (!matureChoppedSeen) {
                int carriedLogs = worker.countItem(MATURE_LOG_ITEM);
                check(carriedLogs == 1,
                        "mature planted tree root disappeared without the worker carrying exactly one oak_log: carried="
                                + carriedLogs + " worker=" + shortPos(worker.blockPosition()));
                double distance = worker.distanceToSqr(replantTarget.getX() + 0.5D,
                        replantTarget.getY() + 0.5D, replantTarget.getZ() + 0.5D);
                check(distance <= 36.0D && CitizenBlocks.inReach(worker, replantTarget),
                        "mature planted tree root was chopped outside the worker's real reach: distanceSq="
                                + distance + " worker=" + shortPos(worker.blockPosition()) + " target="
                                + shortPos(replantTarget));
                matureMinTargetDistanceSq = Math.min(matureMinTargetDistanceSq, distance);
                matureChoppedSeen = true;
                matureChoppedTick = ticks;
                matureChoppedGameTick = level.getGameTime();
                matureChopWorkerPos = worker.blockPosition().immutable();
                note("LUMBER-REPLANT-MATURE harvested tick=" + ticks + " worker="
                        + shortPos(matureChopWorkerPos) + " target=" + shortPos(replantTarget)
                        + " state=oak_log->air workerCarried=oak_log*1 distanceSq=" + distance
                        + " inReachAfterChop=true axeDamage=" + worker.getMainHandItem().getDamageValue()
                        + " gameTick=" + matureChoppedGameTick + " drops=0");
            }
        } else {
            throw new AssertionError("mature-tree plot changed to unexpected post-growth block: " + targetState);
        }
    }

    private void probeGateClosure(ServerLevel level, CitizenEntity worker, BlockPos pos) {
        if (gateRestoredAt >= 0 || (gateBlockedAt < 0 && worker.countItem(MATURE_LOG_ITEM) == 0)) {
            return;
        }
        BlockPos gap = yardGateGap.above();
        BlockPos side = yardGateSide.above();
        if (gateBlockedAt < 0) {
            check(pos.distSqr(gap) > 16 && pos.distSqr(side) > 16
                            && level.getBlockState(gap).equals(yardGateGapInitial)
                            && level.getBlockState(side).equals(yardGateSideInitial), "unsafe gate closure");
            gateBlockedAt = ticks;
            for (BlockPos cell : List.of(gap, side)) {
                level.setBlockAndUpdate(cell, Blocks.OAK_FENCE.defaultBlockState());
            }
            note("LUMBER-GATE blocked tick=" + ticks + " worker=" + shortPos(pos) + " carried=1 warehouse=0");
        }
        check(level.getBlockState(gap).is(Blocks.OAK_FENCE) && level.getBlockState(side).is(Blocks.OAK_FENCE)
                        && lumberCamp.contains(pos) && worker.countItem(MATURE_LOG_ITEM) == 1
                        && oakWarehouseTotal(level) == 0 && itemDropCount(level, Items.OAK_LOG) == 0,
                "blocked gate or cargo changed at tick=" + ticks + " worker=" + shortPos(pos));
        if (ticks == gateBlockedAt + 80) {
            level.setBlockAndUpdate(gap, yardGateGapInitial);
            level.setBlockAndUpdate(side, yardGateSideInitial);
            gateRestoredAt = ticks;
            note("LUMBER-GATE restored tick=" + ticks + " worker=" + shortPos(pos) + " carried=1 warehouse=0");
        }
    }

    /**
     * Observe actual NEW navigation of the dedicated lumberjack. Every change of
     * the camp footprint must be through one of the two real v23 gate cells.
     * The closure probe changes only the route, never the NPC or cargo.
     */
    private void observeYardGate(ServerLevel level, CitizenEntity worker) {
        if (!yardGateProbe) {
            return;
        }
        BlockPos pos = worker.blockPosition().immutable();
        if (blockedGate) {
            probeGateClosure(level, worker, pos);
        }
        if (pos.equals(yardGateLastPos)) {
            return;
        }
        boolean inside = lumberCamp.contains(pos);
        if (inside != yardGateInside) {
            BlockPos gapFeet = yardGateGap.above();
            BlockPos sideFeet = yardGateSide.above();
            boolean viaGap = pos.equals(gapFeet) || yardGateLastPos.equals(gapFeet);
            boolean viaSide = pos.equals(sideFeet) || yardGateLastPos.equals(sideFeet);
            int carriedLog = worker.countItem(MATURE_LOG_ITEM);
            int carriedSapling = worker.countItem(REPLANT_ITEM);
            long warehouseLogs = oakWarehouseTotal(level);
            int warehouseSaplings = replantWarehouseCount(level);
            if (!viaGap && !viaSide) {
                // Preserve every observed non-gate crossing rather than hiding it
                // behind the required real gate entry. Acceptance is reported
                // separately from this raw navigation observation.
                yardOffGateCrossings++;
                if (carriedSapling > 0) {
                    yardOffGateSaplingCrossings++;
                }
                if (carriedLog > 0) {
                    yardOffGateLogCarryCrossings++;
                }
                String sample = (inside ? "in:" : "out:") + shortPos(yardGateLastPos) + "->" + shortPos(pos)
                        + "@" + ticks;
                if (yardOffGateSamples.size() < 24) {
                    yardOffGateSamples.add(sample);
                }
                note("LUMBER-REPLANT-GATE off-gate-crossing tick=" + ticks + " gameTick=" + level.getGameTime()
                        + " direction=" + (inside ? "entered" : "left") + " from=" + shortPos(yardGateLastPos)
                        + " to=" + shortPos(pos) + " workerCarriedLog=" + carriedLog + " workerCarriedSapling="
                        + carriedSapling + " warehouseOakLogs=" + warehouseLogs + " warehouseSaplings="
                        + warehouseSaplings + " activity=" + worker.activity() + " gap=" + shortPos(gapFeet)
                        + " side=" + shortPos(sideFeet) + " localFrom=" + yardLocal(yardGateLastPos)
                        + " localTo=" + yardLocal(pos));
            } else if (inside) {
                BlockPos gateCell = viaGap ? gapFeet : sideFeet;
                yardGateLastGatePos = gateCell;
                yardGateEntries++;
                if (yardGateFirstEntryTick < 0) {
                    yardGateFirstEntryTick = ticks;
                }
                yardGateEntryTicks.add(ticks);
                yardGateSeenInside = true;
                if (carriedSapling > 0) {
                    yardGateSaplingEntries++;
                }
                note("LUMBER-REPLANT-GATE entered tick=" + ticks + " gameTick=" + level.getGameTime()
                        + " from=" + shortPos(yardGateLastPos) + " to=" + shortPos(pos) + " via="
                        + shortPos(gateCell) + " workerCarriedLog=" + carriedLog + " workerCarriedSapling="
                        + carriedSapling + " warehouseOakLogs=" + warehouseLogs + " warehouseSaplings="
                        + warehouseSaplings + " activity=" + worker.activity());
            } else {
                BlockPos gateCell = viaGap ? gapFeet : sideFeet;
                yardGateLastGatePos = gateCell;
                yardGateExits++;
                if (yardGateFirstExitTick < 0) {
                    yardGateFirstExitTick = ticks;
                }
                yardGateExitTicks.add(ticks);
                if (carriedLog > 0) {
                    yardGateLogCarryExits++;
                }
                note("LUMBER-REPLANT-GATE exited tick=" + ticks + " gameTick=" + level.getGameTime()
                        + " from=" + shortPos(yardGateLastPos) + " to=" + shortPos(pos) + " via="
                        + shortPos(gateCell) + " workerCarriedLog=" + carriedLog + " workerCarriedSapling="
                        + carriedSapling + " warehouseOakLogs=" + warehouseLogs + " warehouseSaplings="
                        + warehouseSaplings + " activity=" + worker.activity());
            }
        }
        yardGateLastPos = pos;
        yardGateInside = inside;
    }

    private String yardLocal(BlockPos pos) {
        int[] local = lumberCamp.type().unrotate(pos.getX() - lumberCamp.originX,
                pos.getZ() - lumberCamp.originZ, lumberCamp.facing);
        return local[0] + "," + local[1];
    }

    private void observeRootRefill(ServerLevel level, CitizenEntity worker, BlockState root,
                                   int blocks, int warehouse, int carried, int drops) {
        int requiredLogs = MAX_REACHABLE_TRUNK_OFFSET + 1;
        boolean banked = matureHarvestEvents.size() == requiredLogs
                && oakWarehouseTotal(level) == requiredLogs && worker.countItem(MATURE_LOG_ITEM) == 0;
        if (cycleOccupiedControl && !cycleOccupiedInjected && banked) {
            check(root.isAir() && warehouse == 1 && carried == 0, "root or stock changed before occupation");
            check(level.setBlock(replantTarget, Blocks.STONE.defaultBlockState(), 3),
                    "could not occupy the emptied nursery root");
            root = level.getBlockState(replantTarget);
            cycleOccupiedInjected = true;
            note("LUMBER-REPLANT-CYCLE occupied tick=" + ticks + " target=" + shortPos(replantTarget)
                    + " state=" + root + " warehouseSaplings=" + warehouse);
        }
        if (cycleExpectsReplant && !cycleReplantWithdrawSeen && carried == 1) {
            check(banked && matureDepositEvents.size() == requiredLogs && root.isAir()
                            && warehouse == 0 && CitizenBlocks.inReach(worker, toolContainerPos),
                    "sapling taken before banking, away from the source, or with an occupied root");
            cycleReplantWithdrawSeen = true;
            cycleReplantHeldSeen = true;
            cycleReplantWithdrawTick = ticks;
            cycleReplantWithdrawGameTick = level.getGameTime();
            cycleReplantWithdrawWorkerPos = worker.blockPosition().immutable();
            matureLastProgressTick = ticks;
            note("LUMBER-REPLANT-CYCLE withdrawn tick=" + ticks + " worker=" + shortPos(worker.blockPosition())
                    + " container=" + shortPos(toolContainerPos) + " warehouseSaplings=0 carried=1");
        }
        if (cycleExpectsReplant && !cycleReplantPlacedSeen && root.is(Blocks.OAK_SAPLING)) {
            check(cycleReplantHeldSeen && banked && carried == 0 && CitizenBlocks.inReach(worker, replantTarget),
                    "root refilled without a carried sapling or outside reach");
            cycleReplantPlacedSeen = true;
            cycleReplantPlacedTick = ticks;
            cycleReplantPlacedGameTick = level.getGameTime();
            cycleReplantPlaceWorkerPos = worker.blockPosition().immutable();
            matureLastProgressTick = ticks;
            note("LUMBER-REPLANT-CYCLE placed tick=" + ticks + " worker=" + shortPos(worker.blockPosition())
                    + " target=" + shortPos(replantTarget) + " state=air->oak_sapling inReach=true");
        }
        check(cycleOccupiedInjected ? root.is(Blocks.STONE)
                        : cycleReplantPlacedSeen ? root.is(Blocks.OAK_SAPLING) : root.isAir(),
                "unexpected change to harvested root: " + root);
        check(drops == 0 && carried == (cycleReplantWithdrawSeen && !cycleReplantPlacedSeen ? 1 : 0)
                        && warehouse == matureExtraSaplings() - (cycleReplantWithdrawSeen ? 1 : 0)
                        && blocks == 11 - matureVanillaReplacedPlots.size() + (cycleReplantPlacedSeen ? 1 : 0),
                "sapling ledger drift: plots=" + blocks + " warehouse=" + warehouse
                        + " carried=" + carried + " drops=" + drops);
    }

    private void accelerateMatureGrowth(ServerLevel level) {
        check(level.getBlockState(replantTarget).is(Blocks.OAK_SAPLING),
                "growth accelerator requires the worker-planted oak sapling at " + shortPos(replantTarget));
        Map<BlockPos, BlockState> plotSnapshot = new LinkedHashMap<>();
        for (BlockPos plot : replantPlots) {
            if (plot.equals(replantTarget)) {
                continue;
            }
            BlockState state = level.getBlockState(plot);
            check(state.is(Blocks.OAK_SAPLING),
                    "pre-growth nursery plot is not an authored oak_sapling at " + shortPos(plot)
                            + ": " + state);
            plotSnapshot.put(plot.immutable(), state);
        }
        matureTrunkPositions.clear();
        matureHarvestEvents.clear();
        matureDepositEvents.clear();
        matureWarehouseSeen = 0;
        matureStableTicks = 0;
        int attempts = 0;
        while (level.getBlockState(replantTarget).is(Blocks.OAK_SAPLING) && attempts < 128) {
            boolean accepted = BoneMealItem.growCrop(new ItemStack(Items.BONE_MEAL), level, replantTarget);
            attempts++;
            check(accepted, "vanilla BoneMealItem.growCrop rejected the worker-planted oak sapling");
        }
        BlockState grown = level.getBlockState(replantTarget);
        check(grown.is(Blocks.OAK_LOG),
                "vanilla bonemeal did not grow the worker-planted sapling into an oak trunk: " + grown);
        matureVanillaReplacedPlots.clear();
        for (Map.Entry<BlockPos, BlockState> entry : plotSnapshot.entrySet()) {
            BlockState after = level.getBlockState(entry.getKey());
            if (after.equals(entry.getValue())) {
                continue;
            }
            check(after.is(Blocks.OAK_LOG) || after.is(Blocks.OAK_LEAVES),
                    "vanilla oak growth changed a neighbouring nursery plot to a non-tree block at "
                            + shortPos(entry.getKey()) + ": before=" + entry.getValue()
                            + " after=" + after);
            matureVanillaReplacedPlots.put(entry.getKey().immutable(), after);
        }
        check(grown.hasProperty(RotatedPillarBlock.AXIS)
                        && grown.getValue(RotatedPillarBlock.AXIS) == Direction.Axis.Y,
                "vanilla-grown oak root is not a vertical oak_log: " + grown);
        int trunk = 1;
        for (int dy = 1; dy <= 8; dy++) {
            BlockState above = level.getBlockState(replantTarget.above(dy));
            if (!above.is(Blocks.OAK_LOG) || !above.hasProperty(RotatedPillarBlock.AXIS)
                    || above.getValue(RotatedPillarBlock.AXIS) != Direction.Axis.Y) {
                break;
            }
            trunk++;
        }
        check(trunk >= 4, "vanilla oak is not a mature multi-log trunk: trunk=" + trunk);
        int leaves = 0;
        matureTreeLogStates.clear();
        for (int dx = -8; dx <= 8; dx++) {
            for (int dz = -8; dz <= 8; dz++) {
                for (int dy = 0; dy <= 16; dy++) {
                    BlockPos pos = replantTarget.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (state.is(Blocks.OAK_LEAVES)) {
                        leaves++;
                    }
                    if (state.is(BlockTags.LOGS) && !protectedStructureLogs.containsKey(pos)) {
                        matureTreeLogStates.put(pos.immutable(), state);
                    }
                }
            }
        }
        check(leaves > 0, "vanilla-grown oak produced no oak leaves");
        check(matureTreeLogStates.containsKey(replantTarget)
                        && matureTreeLogStates.get(replantTarget).equals(grown),
                "vanilla-generated tree record is missing its root");
        for (Map.Entry<BlockPos, BlockState> entry : matureTreeLogStates.entrySet()) {
            check(entry.getValue().is(Blocks.OAK_LOG),
                    "vanilla growth at the oak nursery produced a non-oak log at "
                            + shortPos(entry.getKey()) + ": " + entry.getValue());
        }
        for (int offset = 0; offset < trunk; offset++) {
            BlockPos pos = replantTarget.above(offset).immutable();
            BlockState recorded = matureTreeLogStates.get(pos);
            check(recorded != null && isVerticalOakLog(recorded),
                    "vanilla trunk position is missing from the non-structure log record: " + shortPos(pos)
                            + " recorded=" + recorded);
            matureTrunkPositions.add(pos);
        }
        check(matureTreeLogStates.size() >= trunk,
                "vanilla-generated tree log record is smaller than its trunk: "
                        + matureTreeLogStates.size() + "/" + trunk);
        verifyProtectedStructureLogs(level, "vanilla sapling growth");
        matureGrowthAttempts = attempts;
        matureTrunkLogs = trunk;
        matureTreeLeaves = leaves;
        matureGrowthTick = ticks;
        matureGrowthGameTick = level.getGameTime();
        matureGrowthSeen = true;
        matureLastProgressTick = ticks;
        note("LUMBER-REPLANT-MATURE vanilla-growth tick=" + ticks + " accelerator=test-side-vanilla-bonemeal"
                + " api=BoneMealItem.growCrop boneMealCalls=" + attempts + " target="
                + shortPos(replantTarget) + " state=oak_sapling->oak_log gameTick=" + matureGrowthGameTick
                + " trunkLogs=" + trunk + " treeLogs=" + matureTreeLogStates.size()
                + " oakLeaves=" + leaves + " structureLogsUnchanged=true"
                + " vanillaReplacedNurseryPlots=" + matureVanillaReplacementSummary()
                + " note=fixture-accelerated-growth-not-NPC-auto-fertilization");
    }

    private String matureVanillaReplacementSummary() {
        if (matureVanillaReplacedPlots.isEmpty()) {
            return "0";
        }
        StringBuilder out = new StringBuilder();
        out.append(matureVanillaReplacedPlots.size()).append('[');
        boolean first = true;
        for (Map.Entry<BlockPos, BlockState> entry : matureVanillaReplacedPlots.entrySet()) {
            if (!first) {
                out.append(';');
            }
            first = false;
            out.append(shortPos(entry.getKey())).append('=')
                    .append(entry.getValue().getBlock().builtInRegistryHolder().key().location());
        }
        return out.append(']').toString();
    }

    private void verifyMatureTreeFinal(ServerLevel level, CitizenEntity worker, Map<BlockPos, Integer> oakCounts) {
        verifyProtectedStructureLogs(level, "final");
        check(matureWithdrawSeen && matureHeldSeen && maturePlacedSeen && matureGuardComplete && matureGrowthSeen,
                "mature-tree planted-growth chain incomplete: withdraw=" + matureWithdrawSeen
                        + " held=" + matureHeldSeen + " placed=" + maturePlacedSeen
                        + " guard=" + matureGuardComplete + " grown=" + matureGrowthSeen);
        check(maturePlacedGameTick > matureWithdrawGameTick && matureGrowthGameTick > maturePlacedGameTick
                        && matureChoppedGameTick > matureGrowthGameTick,
                "mature-tree state timeline is out of order: withdraw=" + matureWithdrawGameTick
                        + " placed=" + maturePlacedGameTick + " grown=" + matureGrowthGameTick
                        + " chopped=" + matureChoppedGameTick);
        check(matureChoppedSeen && matureCarryingSeen && matureDepositTick >= 0
                        && matureChopWorkerPos != null && matureDepositContainer != null,
                "mature-tree harvest/deposit chain incomplete: chopped=" + matureChoppedSeen
                        + " carried=" + matureCarryingSeen + " depositTick=" + matureDepositTick);
        check(level.getBlockState(replantTarget).isAir(),
                "mature planted root was not removed from its owned plot: " + level.getBlockState(replantTarget));
        long oakWarehouse = oakCounts.values().stream().mapToLong(Integer::longValue).sum();
        check(oakWarehouse == 1, "warehouse must contain exactly one harvested oak_log: " + oakWarehouse);
        check(worker.countItem(MATURE_LOG_ITEM) == 0,
                "lumberjack still carries harvested oak_log: " + worker.countItem(MATURE_LOG_ITEM));
        int oakDrops = itemDropCount(level, Items.OAK_LOG);
        check(oakDrops == 0, "harvested oak_log item drops leaked: " + oakDrops);
        int remainingTreeLogs = 0;
        for (Map.Entry<BlockPos, BlockState> entry : matureTreeLogStates.entrySet()) {
            if (entry.getKey().equals(replantTarget)) {
                continue;
            }
            BlockState current = level.getBlockState(entry.getKey());
            check(current.equals(entry.getValue()),
                    "a non-target log of the grown oak changed unexpectedly at " + shortPos(entry.getKey())
                            + ": expected=" + entry.getValue() + " actual=" + current);
            remainingTreeLogs++;
        }
        check(remainingTreeLogs == matureTreeLogStates.size() - 1,
                "tree log accounting mismatch: remaining=" + remainingTreeLogs + " grown="
                        + matureTreeLogStates.size());
        check(remainingTreeLogs + oakWarehouse + worker.countItem(MATURE_LOG_ITEM) + oakDrops
                        == matureTreeLogStates.size(),
                "mature-tree log conservation failed: remaining=" + remainingTreeLogs + " warehouse="
                        + oakWarehouse + " worker=" + worker.countItem(MATURE_LOG_ITEM) + " drops=" + oakDrops
                        + " grown=" + matureTreeLogStates.size());
        check("\u9644\u8fd1\u6ca1\u6709\u53ef\u7528\u539f\u6728".equals(worker.activity()),
                "worker still pursues the remaining planted-tree logs after root deposit: " + worker.activity());
        int blocks = replantBlockCount(level);
        int warehouseSaplings = replantWarehouseCount(level);
        int carriedSaplings = worker.countItem(REPLANT_ITEM);
        int saplingDrops = replantDropCount(level);
        int expectedPlotSaplings = 11 - matureVanillaReplacedPlots.size();
        check(blocks == expectedPlotSaplings && warehouseSaplings == 0 && carriedSaplings == 0
                        && saplingDrops == 0,
                "mature-tree sapling accounting after natural conversion failed: blocks=" + blocks
                        + " warehouse=" + warehouseSaplings + " carried=" + carriedSaplings
                        + " drops=" + saplingDrops + " expectedBlocks=" + expectedPlotSaplings
                        + " vanillaReplaced=" + matureVanillaReplacementSummary());
        check(tallyLumberjacks(level, false) == 1, "expected exactly one legitimate lumberjack");
        check(town.lumberCamp() != null && town.lumberCamp().isOperational(),
                "lumber camp was not operational at mature-tree completion");
        check(town.jobSlots(JOB) >= 1, "legitimate lumberjack job slot disappeared");
        check(TownStorage.warehouseContainers(level, town).size() >= 1,
                "real warehouse containers disappeared");
        check(CitizenBlocks.inReach(worker, matureDepositContainer)
                        || Boolean.TRUE.equals(reachedOakWarehousePositions.get(matureDepositContainer)),
                "worker was not near the oak_log receiving warehouse container");
        check(toolCraftedSeen && ingredientsHeldExact && workbenchConfirmed,
                "real wood-axe crafting chain incomplete before mature harvest: crafted=" + toolCraftedSeen
                        + " ingredientsHeld=" + ingredientsHeldExact + " workbench=" + workbenchConfirmed);
        check(townItemTotal(level, TOOL_PLANKS) == expectedResidualPlanks()
                        && townItemTotal(level, TOOL_STICK) == expectedResidualSticks()
                        && worker.countItem(TOOL_PLANKS) == 0 && worker.countItem(TOOL_STICK) == 0,
                "tool recipe ingredients were not consumed exactly: planks="
                        + townItemTotal(level, TOOL_PLANKS) + " sticks=" + townItemTotal(level, TOOL_STICK));
        check(woodenAxeTotal(level) == 1 && maxWoodenAxesSeen <= 1,
                "wooden axe count mismatch: now=" + woodenAxeTotal(level) + " maxSeen=" + maxWoodenAxesSeen);
        ItemStack axe = worker.getMainHandItem();
        check(axe.is(Items.WOODEN_AXE) && axe.isDamageableItem(),
                "lumberjack is not holding the real crafted wooden axe: " + axe);
        check(axe.getDamageValue() == 1 && axe.getDamageValue() < axe.getMaxDamage(),
                "wooden axe durability after one mature oak chop mismatch: damage=" + axe.getDamageValue()
                        + " max=" + axe.getMaxDamage());
        note("LUMBER-REPLANT-MATURE accounting worldGrown=" + matureTreeLogStates.size()
                + " remainingTree=" + remainingTreeLogs + " warehouse=1 worker=0 drops=0"
                + " protectedOakLogs=" + protectedOakLogs + " protectedStructureLogs="
                + protectedStructureLogCount + " allProtectedStatesIdentical=true"
                + " saplingsBefore=12 saplingsAfter=" + (blocks + warehouseSaplings + carriedSaplings + saplingDrops)
                + " toolInputs=oak_planks*3+stick*2->wooden_axe*1 residual="
                + townItemTotal(level, TOOL_PLANKS) + "/" + townItemTotal(level, TOOL_STICK)
                + " minTargetDistanceSq=" + matureMinTargetDistanceSq);
    }

    private void rememberOakWarehouse(Map<BlockPos, Integer> counts) {
        lastOakWarehouseCounts.clear();
        lastOakWarehouseCounts.putAll(counts);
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
            int expectedWarehouse = initialReplantWarehouse - 1;
            check(initialReplantBlocks == 11 && initialReplantWarehouse >= 1
                            && initialReplantTotal == initialReplantBlocks + initialReplantWarehouse,
                    "positive replant input changed: blocks=" + initialReplantBlocks
                            + " warehouse=" + initialReplantWarehouse + " total=" + initialReplantTotal);
            if (restartedReplant) {
                check(initialReplantWarehouse == 2 && initialReplantTotal == 13,
                        "replant restart requires one withdrawn and one surplus sapling: warehouse="
                                + initialReplantWarehouse + " total=" + initialReplantTotal);
                check(replantRestartVerified && replantRestartHeldSeen,
                        "replant restart was not verified carrying the inherited sapling: verified="
                                + replantRestartVerified + " heldAfterResume=" + replantRestartHeldSeen);
            } else {
                check(initialReplantWarehouse == 1 && initialReplantTotal == 12,
                        "ordinary positive replant input changed: warehouse=" + initialReplantWarehouse
                                + " total=" + initialReplantTotal);
            }
            check(replantPlacementSeen && level.getBlockState(replantTarget).is(Blocks.OAK_SAPLING),
                    "target oak sapling was not actually restored");
            check(blocks == 12 && warehouse == expectedWarehouse && carried == 0
                            && replantWithdrawalSeen && replantHeldSeen,
                    "positive replant chain incomplete: blocks=" + blocks + " warehouse=" + warehouse
                            + " expectedWarehouse=" + expectedWarehouse
                            + " carried=" + carried + " withdrawn=" + replantWithdrawalSeen
                            + " held=" + replantHeldSeen);
            check(replantWithdrawTick >= 0 && replantPlacedTick >= 0
                            && replantWithdrawGameTick >= 0 && replantPlacedGameTick > replantWithdrawGameTick,
                    "replant placement did not follow withdrawal: withdrawTick=" + replantWithdrawTick
                            + " placedTick=" + replantPlacedTick + " withdrawGameTick=" + replantWithdrawGameTick
                            + " placedGameTick=" + replantPlacedGameTick);
            check(replantWithdrawWorkerPos != null && replantPlaceWorkerPos != null
                            && replantWithdrawWorkerPos.distSqr(replantPlaceWorkerPos) > 64.0D,
                    "lumberjack did not walk from the warehouse to the camp plot: withdrawWorker="
                            + shortPos(replantWithdrawWorkerPos) + " placeWorker="
                            + shortPos(replantPlaceWorkerPos));
            if (restartedReplant) {
                note("LUMBER-REPLANT-RESTART PASS tick=" + ticks + " target=" + shortPos(replantTarget)
                        + " blocks=11->12 warehouseSaplings=2->1 carried=1->0 extraRemains=1"
                        + " withdrawGameTick=" + replantWithdrawGameTick + " resumeGameTick=" + resumeGameTick
                        + " placedGameTick=" + replantPlacedGameTick + " drops=0 inReachAtPlacement=true");
            } else {
                note("LUMBER-REPLANT PASS tick=" + ticks + " sapling=" + REPLANT_ITEM
                        + " target=" + shortPos(replantTarget) + " plots=12 blocks=11->12"
                        + " warehouseSaplings=1->0 carried=0 drops=0 withdrawTick=" + replantWithdrawTick
                        + " placedTick=" + replantPlacedTick + " withdrawWorker="
                        + shortPos(replantWithdrawWorkerPos) + " placeWorker="
                        + shortPos(replantPlaceWorkerPos) + " minDistanceSq=" + minReplantDistanceSq
                        + " realContainerAtWithdraw=true inReachAtPlacement=true");
            }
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

    private void saveTrunkCarriedCheckpoint(ServerLevel level, CitizenEntity worker) {
        check(trunkCarryStop && !restartedTrunk, "trunk carry checkpoint mode mismatch");
        check(replantTrunk, "trunk carry checkpoint requires a mature owned trunk scenario");
        check(matureGrowthSeen && matureWithdrawSeen && matureHeldSeen && maturePlacedSeen
                        && matureGuardComplete && matureChoppedSeen && matureCarryingSeen,
                "trunk checkpoint reached before the real plant/grow/chop chain completed: grown="
                        + matureGrowthSeen + " withdraw=" + matureWithdrawSeen + " held=" + matureHeldSeen
                        + " placed=" + maturePlacedSeen + " guard=" + matureGuardComplete + " root="
                        + matureChoppedSeen + " carried=" + matureCarryingSeen);
        check(matureHarvestEvents.size() == 2 && matureDepositEvents.size() == 1
                        && matureWarehouseSeen == 1 && matureDepositEvents.getFirst().total() == 1,
                "trunk checkpoint expected two real trunk harvests and one prior deposit: harvests="
                        + matureHarvestEvents.size() + " deposits=" + matureDepositEvents.size()
                        + " warehouseSeen=" + matureWarehouseSeen);
        check(matureHarvestEvents.get(0).pos().equals(matureTrunkPositions.get(0))
                        && matureHarvestEvents.get(1).pos().equals(matureTrunkPositions.get(1))
                        && matureHarvestEvents.get(0).axeDamage() == 1
                        && matureHarvestEvents.get(1).axeDamage() == 2
                        && matureHarvestEvents.get(1).gameTick() > matureDepositEvents.getFirst().gameTick(),
                "trunk checkpoint harvest/deposit order or axe accounting mismatch");
        long oakWarehouse = oakWarehouseTotal(level);
        int oakCarried = worker.countItem(MATURE_LOG_ITEM);
        int oakDrops = itemDropCount(level, Items.OAK_LOG);
        check(oakWarehouse == 1 && oakCarried == 1 && oakDrops == 0,
                "trunk checkpoint must carry one oak_log while one is already in the real warehouse: carried="
                        + oakCarried + " warehouse=" + oakWarehouse + " drops=" + oakDrops);
        int remaining = verifyMatureTrunkLogs(level, 2);
        check(remaining == matureTreeLogStates.size() - 2,
                "trunk checkpoint remaining tree log mismatch: remaining=" + remaining + " grown="
                        + matureTreeLogStates.size());
        check(remaining + oakWarehouse + oakCarried + oakDrops == matureTreeLogStates.size(),
                "trunk checkpoint log conservation failed: remaining=" + remaining + " warehouse="
                        + oakWarehouse + " carried=" + oakCarried + " drops=" + oakDrops + " grown="
                        + matureTreeLogStates.size());
        check(level.getBlockState(replantTarget).isAir(),
                "trunk checkpoint emptied root plot was wrongly replanted: " + level.getBlockState(replantTarget));
        int blocks = replantBlockCount(level);
        int warehouseSaplings = replantWarehouseCount(level);
        int carriedSaplings = worker.countItem(REPLANT_ITEM);
        int saplingDrops = replantDropCount(level);
        int expectedExtraSaplings = matureExtraSaplings();
        int expectedPlotSaplings = 11 - matureVanillaReplacedPlots.size();
        check(blocks == expectedPlotSaplings && warehouseSaplings == expectedExtraSaplings
                        && carriedSaplings == 0 && saplingDrops == 0
                        && blocks + warehouseSaplings + carriedSaplings + saplingDrops
                        == expectedPlotSaplings + expectedExtraSaplings,
                "trunk checkpoint sapling conservation failed: blocks=" + blocks + " warehouse="
                        + warehouseSaplings + " carried=" + carriedSaplings + " drops=" + saplingDrops
                        + " expectedBlocks=" + expectedPlotSaplings + " expectedExtra="
                        + expectedExtraSaplings);
        int extraAtSource = 0;
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            if (container instanceof BlockEntity blockEntity
                    && blockEntity.getBlockPos().equals(toolContainerPos)) {
                extraAtSource = TownStorage.count(List.of(container), REPLANT_ITEM);
            }
        }
        check(extraAtSource == expectedExtraSaplings,
                "trunk checkpoint surplus sapling control moved from the real source container: expected="
                        + expectedExtraSaplings + " actual=" + extraAtSource);
        check(townItemTotal(level, TOOL_PLANKS) == expectedResidualPlanks()
                        && townItemTotal(level, TOOL_STICK) == expectedResidualSticks()
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        == expectedResidualPlanks()
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                        == expectedResidualSticks()
                        && worker.countItem(TOOL_PLANKS) == 0 && worker.countItem(TOOL_STICK) == 0,
                "trunk checkpoint tool ingredients changed: planks=" + townItemTotal(level, TOOL_PLANKS)
                        + " sticks=" + townItemTotal(level, TOOL_STICK));
        check(toolCraftedSeen && ingredientsHeldExact && workbenchConfirmed,
                "trunk checkpoint lost real crafting chain proof: crafted=" + toolCraftedSeen
                        + " ingredients=" + ingredientsHeldExact + " workbench=" + workbenchConfirmed);
        check(woodenAxeTotal(level) == 1 && maxWoodenAxesSeen <= 1,
                "trunk checkpoint wooden axe count mismatch: total=" + woodenAxeTotal(level)
                        + " maxSeen=" + maxWoodenAxesSeen);
        ItemStack axe = worker.getMainHandItem();
        check(axe.is(Items.WOODEN_AXE) && axe.isDamageableItem() && axe.getDamageValue() == 2,
                "trunk checkpoint must hold the single crafted wooden axe with damage 2: main=" + axe
                        + " damage=" + axe.getDamageValue());
        check(dropCount(level) == 0 && ingredientDropCount(level) == 0,
                "trunk checkpoint leaked real log or tool drops: logs=" + dropCount(level)
                        + " ingredients=" + ingredientDropCount(level));
        verifyProtectedStructureLogs(level, "trunk checkpoint");
        check(workerMoved, "trunk checkpoint worker never moved from spawn");
        savedInventorySnapshot = inventorySnapshot(worker);
        savedTerrainDigest = trunkStateDigest(level, new ArrayList<>(matureTreeLogStates.keySet()));
        checkpointWorkerPos = worker.blockPosition().immutable();
        checkpointWorkerX = worker.getX();
        checkpointWorkerY = worker.getY();
        checkpointWorkerZ = worker.getZ();
        lumberjackName = worker.citizenName();
        checkpointSaved = true;
        saveTrunkMarker(level, worker);
        note("LUMBER-REPLANT-TRUNK checkpoint saved worker=" + lumberjackName + "/" + lumberjackId
                + " job=" + worker.jobId() + " inventory=" + savedInventorySnapshot
                + " carried=oak_log*1 warehouseOakLogs=" + oakWarehouse + " priorHarvests="
                + matureHarvestEvents.size() + " priorDeposits=" + matureDepositEvents.size()
                + " harvests=" + matureHarvestSummary() + " deposits=" + matureDepositSummary()
                + " axeDamage=2 axes=1 remainingTreeLogs=" + remaining + " grownTreeLogs="
                + matureTreeLogStates.size() + " trunk=" + matureTrunkLogs + " treeLogs="
                + matureTreeLogStates.size() + " leaves=" + matureTreeLeaves
                + " rootAir=true saplings=blocks*" + blocks + "+warehouse*" + warehouseSaplings
                + "+extraSource*" + extraAtSource + " drops=0 protectedOakLogs=" + protectedOakLogs
                + " protectedStructureLogs=" + protectedStructureLogCount
                + " terrainDigest=" + savedTerrainDigest.substring(0, 12)
                + " workerPos=" + shortPos(checkpointWorkerPos) + " workerExact=(" + checkpointWorkerX
                + "," + checkpointWorkerY + "," + checkpointWorkerZ + ") gameTick=" + level.getGameTime());
        freezeAndFinish(level.getServer(), "PASS LUMBER-REPLANT-TRUNK-STOP tick=" + ticks
                + " worker=" + lumberjackId + " carried=oak_log*1 warehouseOakLogs=1"
                + " priorHarvests=2 priorDeposits=1 remainingTreeLogs=" + remaining
                + " trunk=" + matureTrunkLogs + " treeLogs=" + matureTreeLogStates.size()
                + " rootAir=true saplings=blocks*" + blocks + "+warehouse*" + warehouseSaplings
                + "+extraSource*" + extraAtSource + " axeDamage=2 axes=1 drops=0 gameTick="
                + level.getGameTime() + " restart fixture ready " + run);
    }

    private void saveTrunkMarker(ServerLevel level, CitizenEntity worker) {
        Properties marker = new Properties();
        marker.setProperty("mode", "lumber-replant-trunk-carried");
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("lumberCamp", lumberCamp.id.toString());
        marker.setProperty("lumberjack", lumberjackId);
        marker.setProperty("lumberjackName", lumberjackName);
        marker.setProperty("workerStart", Long.toString(workerStart.asLong()));
        marker.setProperty("checkpointWorkerPos", Long.toString(checkpointWorkerPos.asLong()));
        marker.setProperty("checkpointX", Double.toString(checkpointWorkerX));
        marker.setProperty("checkpointY", Double.toString(checkpointWorkerY));
        marker.setProperty("checkpointZ", Double.toString(checkpointWorkerZ));
        marker.setProperty("toolContainer", Long.toString(toolContainerPos.asLong()));
        marker.setProperty("initialPlanks", Integer.toString(initialToolPlanks));
        marker.setProperty("initialSticks", Integer.toString(initialToolSticks));
        marker.setProperty("initialReplantBlocks", Integer.toString(initialReplantBlocks));
        marker.setProperty("initialReplantWarehouse", Integer.toString(initialReplantWarehouse));
        marker.setProperty("initialReplantTotal", Integer.toString(initialReplantTotal));
        marker.setProperty("replantTarget", Long.toString(replantTarget.asLong()));
        marker.setProperty("inventory", savedInventorySnapshot);
        marker.setProperty("terrainDigest", savedTerrainDigest);
        marker.setProperty("protected.count", Integer.toString(protectedStructureLogs.size()));
        marker.setProperty("plot.count", Integer.toString(replantPlots.size()));
        for (int i = 0; i < replantPlots.size(); i++) {
            BlockPos plot = replantPlots.get(i);
            marker.setProperty("plot." + i + ".pos", Long.toString(plot.asLong()));
            marker.setProperty("plot." + i + ".state",
                    blockStateFingerprint(level.getBlockState(plot)));
        }
        marker.setProperty("workbench.count", Integer.toString(workbenches.size()));
        for (int i = 0; i < workbenches.size(); i++) {
            marker.setProperty("workbench." + i, Long.toString(workbenches.get(i).asLong()));
        }
        marker.setProperty("trunk.count", Integer.toString(matureTrunkPositions.size()));
        for (int i = 0; i < matureTrunkPositions.size(); i++) {
            marker.setProperty("trunk." + i, Long.toString(matureTrunkPositions.get(i).asLong()));
        }
        marker.setProperty("treeLog.count", Integer.toString(matureTreeLogStates.size()));
        int treeIndex = 0;
        for (Map.Entry<BlockPos, BlockState> entry : matureTreeLogStates.entrySet()) {
            marker.setProperty("treeLog." + treeIndex + ".pos", Long.toString(entry.getKey().asLong()));
            marker.setProperty("treeLog." + treeIndex + ".original",
                    blockStateFingerprint(entry.getValue()));
            marker.setProperty("treeLog." + treeIndex + ".current",
                    blockStateFingerprint(level.getBlockState(entry.getKey())));
            treeIndex++;
        }
        marker.setProperty("vanilla.count", Integer.toString(matureVanillaReplacedPlots.size()));
        int vanillaIndex = 0;
        for (Map.Entry<BlockPos, BlockState> entry : matureVanillaReplacedPlots.entrySet()) {
            marker.setProperty("vanilla." + vanillaIndex + ".pos", Long.toString(entry.getKey().asLong()));
            marker.setProperty("vanilla." + vanillaIndex + ".state",
                    blockStateFingerprint(entry.getValue()));
            vanillaIndex++;
        }
        marker.setProperty("harvest.count", Integer.toString(matureHarvestEvents.size()));
        for (int i = 0; i < matureHarvestEvents.size(); i++) {
            MatureHarvest harvest = matureHarvestEvents.get(i);
            marker.setProperty("harvest." + i + ".pos", Long.toString(harvest.pos().asLong()));
            marker.setProperty("harvest." + i + ".tick", Integer.toString(harvest.tick()));
            marker.setProperty("harvest." + i + ".gameTick", Long.toString(harvest.gameTick()));
            marker.setProperty("harvest." + i + ".workerPos", Long.toString(harvest.workerPos().asLong()));
            marker.setProperty("harvest." + i + ".distanceSq", Double.toString(harvest.distanceSq()));
            marker.setProperty("harvest." + i + ".axeDamage", Integer.toString(harvest.axeDamage()));
        }
        marker.setProperty("deposit.count", Integer.toString(matureDepositEvents.size()));
        for (int i = 0; i < matureDepositEvents.size(); i++) {
            MatureDeposit deposit = matureDepositEvents.get(i);
            marker.setProperty("deposit." + i + ".total", Integer.toString(deposit.total()));
            marker.setProperty("deposit." + i + ".tick", Integer.toString(deposit.tick()));
            marker.setProperty("deposit." + i + ".gameTick", Long.toString(deposit.gameTick()));
            marker.setProperty("deposit." + i + ".container", Long.toString(deposit.container().asLong()));
            marker.setProperty("deposit." + i + ".inReach", Boolean.toString(deposit.workerInReach()));
        }
        marker.setProperty("matureWithdrawTick", Integer.toString(matureWithdrawTick));
        marker.setProperty("maturePlacedTick", Integer.toString(maturePlacedTick));
        marker.setProperty("matureGrowthTick", Integer.toString(matureGrowthTick));
        marker.setProperty("matureChoppedTick", Integer.toString(matureChoppedTick));
        marker.setProperty("matureDepositTick", Integer.toString(matureDepositTick));
        marker.setProperty("matureWithdrawGameTick", Long.toString(matureWithdrawGameTick));
        marker.setProperty("maturePlacedGameTick", Long.toString(maturePlacedGameTick));
        marker.setProperty("matureGrowthGameTick", Long.toString(matureGrowthGameTick));
        marker.setProperty("matureChoppedGameTick", Long.toString(matureChoppedGameTick));
        marker.setProperty("matureGrowthAttempts", Integer.toString(matureGrowthAttempts));
        marker.setProperty("matureTrunkLogs", Integer.toString(matureTrunkLogs));
        marker.setProperty("matureTreeLeaves", Integer.toString(matureTreeLeaves));
        marker.setProperty("matureMinTargetDistanceSq", Double.toString(matureMinTargetDistanceSq));
        marker.setProperty("matureWithdrawWorkerPos", Long.toString(matureWithdrawWorkerPos.asLong()));
        marker.setProperty("maturePlaceWorkerPos", Long.toString(maturePlaceWorkerPos.asLong()));
        marker.setProperty("matureChopWorkerPos", Long.toString(matureChopWorkerPos.asLong()));
        marker.setProperty("firstToolCraftTick", Integer.toString(firstToolCraftTick));
        marker.setProperty("craftGameTick", Long.toString(craftGameTick));
        marker.setProperty("withdrawalGameTick", Long.toString(withdrawalGameTick));
        try (Writer writer = Files.newBufferedWriter(Path.of("lumber-trunk-" + run + ".txt"),
                StandardCharsets.UTF_8)) {
            marker.store(writer, "round 52 lumberjack carried oak trunk checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not write lumber trunk marker", failure);
        }
        TownSavedData.get(level.getServer()).setDirty();
    }

    private Properties loadTrunkMarker() {
        Properties marker = new Properties();
        Path path = Path.of("lumber-trunk-" + resume + ".txt");
        check(Files.isRegularFile(path), "lumber trunk marker missing: " + path);
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            marker.load(reader);
        } catch (Exception failure) {
            throw new AssertionError("could not read lumber trunk marker", failure);
        }
        return marker;
    }

    private void restoreTrunkCheckpoint(ServerLevel level, MinecraftServer server) {
        Properties marker = loadTrunkMarker();
        check("lumber-replant-trunk-carried".equals(marker.getProperty("mode")),
                "lumber trunk marker mode mismatch: " + marker.getProperty("mode"));
        check(resume.equals(marker.getProperty("worldId")),
                "lumber trunk marker world mismatch: " + marker.getProperty("worldId") + " vs " + resume);
        town = TownSavedData.get(server).byId(UUID.fromString(marker.getProperty("town")));
        check(town != null, "town missing after lumber trunk restart");
        warehouse = town.buildings.get(UUID.fromString(marker.getProperty("warehouse")));
        lumberCamp = town.buildings.get(UUID.fromString(marker.getProperty("lumberCamp")));
        check(warehouse != null && warehouse.status == BuildingStatus.COMPLETE && warehouse.isOperational(),
                "warehouse missing or not operational after lumber trunk restart");
        check(lumberCamp != null && lumberCamp.isOperational() && town.lumberCamp() != null
                        && town.lumberCamp().id.equals(lumberCamp.id),
                "lumber camp missing or not operational after lumber trunk restart");
        replantPlots.clear();
        replantPlots.addAll(LumberCampReplant.plots(town, lumberCamp).stream()
                .map(LumberCampReplant.Plot::pos).toList());
        int savedPlots = Integer.parseInt(marker.getProperty("plot.count", "-1"));
        check(savedPlots == 12 && replantPlots.size() == 12,
                "lumber trunk plot count changed across restart: saved=" + savedPlots
                        + " now=" + replantPlots.size());
        for (int i = 0; i < savedPlots; i++) {
            BlockPos saved = BlockPos.of(Long.parseLong(marker.getProperty("plot." + i + ".pos"))).immutable();
            check(saved.equals(replantPlots.get(i)),
                    "lumber trunk plot position changed at " + i + ": saved=" + shortPos(saved)
                            + " now=" + shortPos(replantPlots.get(i)));
            String expectedState = marker.getProperty("plot." + i + ".state");
            String actualState = blockStateFingerprint(level.getBlockState(saved));
            check(expectedState != null && expectedState.equals(actualState),
                    "lumber trunk plot state changed across restart at " + shortPos(saved) + ": saved="
                            + expectedState + " now=" + actualState);
        }
        replantTarget = BlockPos.of(Long.parseLong(marker.getProperty("replantTarget"))).immutable();
        check(replantTarget.equals(replantPlots.getFirst()),
                "lumber trunk target is not the first owned camp plot: " + shortPos(replantTarget));
        lumberjackId = marker.getProperty("lumberjack", "");
        lumberjackName = marker.getProperty("lumberjackName", "");
        check(!lumberjackId.isBlank() && !lumberjackName.isBlank(),
                "lumber trunk marker lost worker identity");
        workerStart = BlockPos.of(Long.parseLong(marker.getProperty("workerStart"))).immutable();
        checkpointWorkerPos = BlockPos.of(Long.parseLong(marker.getProperty("checkpointWorkerPos"))).immutable();
        checkpointWorkerX = Double.parseDouble(marker.getProperty("checkpointX"));
        checkpointWorkerY = Double.parseDouble(marker.getProperty("checkpointY"));
        checkpointWorkerZ = Double.parseDouble(marker.getProperty("checkpointZ"));
        check(Double.isFinite(checkpointWorkerX) && Double.isFinite(checkpointWorkerY)
                        && Double.isFinite(checkpointWorkerZ),
                "lumber trunk marker lost exact worker position");
        toolContainerPos = BlockPos.of(Long.parseLong(marker.getProperty("toolContainer"))).immutable();
        initialToolPlanks = Integer.parseInt(marker.getProperty("initialPlanks"));
        initialToolSticks = Integer.parseInt(marker.getProperty("initialSticks"));
        check(initialToolPlanks == RECIPE_PLANKS && initialToolSticks == RECIPE_STICKS,
                "lumber trunk marker lost ordinary tool input counts: " + initialToolPlanks + "/"
                        + initialToolSticks);
        initialReplantBlocks = Integer.parseInt(marker.getProperty("initialReplantBlocks"));
        initialReplantWarehouse = Integer.parseInt(marker.getProperty("initialReplantWarehouse"));
        initialReplantTotal = Integer.parseInt(marker.getProperty("initialReplantTotal"));
        int expectedSpareSaplings = matureExtraSaplings();
        check(initialReplantBlocks == 11 && initialReplantWarehouse == 1 + expectedSpareSaplings
                        && initialReplantTotal == 11 + initialReplantWarehouse,
                "lumber trunk marker lost surplus-sapling input: blocks=" + initialReplantBlocks
                        + " warehouse=" + initialReplantWarehouse + " total=" + initialReplantTotal);
        savedInventorySnapshot = marker.getProperty("inventory", "");
        savedTerrainDigest = marker.getProperty("terrainDigest", "");
        check(!savedInventorySnapshot.isBlank() && !savedTerrainDigest.isBlank(),
                "lumber trunk marker lost inventory or world fingerprint");
        matureWithdrawTick = Integer.parseInt(marker.getProperty("matureWithdrawTick"));
        maturePlacedTick = Integer.parseInt(marker.getProperty("maturePlacedTick"));
        matureGrowthTick = Integer.parseInt(marker.getProperty("matureGrowthTick"));
        matureChoppedTick = Integer.parseInt(marker.getProperty("matureChoppedTick"));
        matureDepositTick = Integer.parseInt(marker.getProperty("matureDepositTick"));
        matureWithdrawGameTick = Long.parseLong(marker.getProperty("matureWithdrawGameTick"));
        maturePlacedGameTick = Long.parseLong(marker.getProperty("maturePlacedGameTick"));
        matureGrowthGameTick = Long.parseLong(marker.getProperty("matureGrowthGameTick"));
        matureChoppedGameTick = Long.parseLong(marker.getProperty("matureChoppedGameTick"));
        check(maturePlacedGameTick > matureWithdrawGameTick && matureGrowthGameTick > maturePlacedGameTick
                        && matureChoppedGameTick > matureGrowthGameTick,
                "lumber trunk marker growth timeline is out of order");
        matureGrowthAttempts = Integer.parseInt(marker.getProperty("matureGrowthAttempts"));
        matureTrunkLogs = Integer.parseInt(marker.getProperty("matureTrunkLogs"));
        matureTreeLeaves = Integer.parseInt(marker.getProperty("matureTreeLeaves"));
        matureMinTargetDistanceSq = Double.parseDouble(marker.getProperty("matureMinTargetDistanceSq"));
        matureWithdrawWorkerPos = BlockPos.of(Long.parseLong(marker.getProperty("matureWithdrawWorkerPos"))).immutable();
        maturePlaceWorkerPos = BlockPos.of(Long.parseLong(marker.getProperty("maturePlaceWorkerPos"))).immutable();
        matureChopWorkerPos = BlockPos.of(Long.parseLong(marker.getProperty("matureChopWorkerPos"))).immutable();
        firstToolCraftTick = Integer.parseInt(marker.getProperty("firstToolCraftTick"));
        craftGameTick = Long.parseLong(marker.getProperty("craftGameTick"));
        withdrawalGameTick = Long.parseLong(marker.getProperty("withdrawalGameTick"));
        workbenches.clear();
        workbenches.addAll(craftingTablesInBuilding(level, warehouse));
        workbenches.addAll(craftingTablesInBuilding(level, lumberCamp));
        int savedTables = Integer.parseInt(marker.getProperty("workbench.count", "-1"));
        check(savedTables == workbenches.size() && savedTables > 0,
                "workbench count changed across lumber trunk restart: saved=" + savedTables
                        + " now=" + workbenches.size());
        for (int i = 0; i < savedTables; i++) {
            BlockPos saved = BlockPos.of(Long.parseLong(marker.getProperty("workbench." + i))).immutable();
            check(saved.equals(workbenches.get(i)),
                    "workbench position changed across lumber trunk restart at " + i + ": saved="
                            + shortPos(saved) + " now=" + shortPos(workbenches.get(i)));
        }
        captureProtectedStructureLogs(level);
        int savedProtected = Integer.parseInt(marker.getProperty("protected.count", "-1"));
        check(savedProtected == protectedStructureLogCount,
                "protected structure log count changed across lumber trunk restart: saved=" + savedProtected
                        + " now=" + protectedStructureLogCount);
        List<BlockPos> treeLogPositions = new ArrayList<>();
        int savedTreeLogs = Integer.parseInt(marker.getProperty("treeLog.count", "-1"));
        check(savedTreeLogs > 0, "lumber trunk marker lost recorded tree logs");
        for (int i = 0; i < savedTreeLogs; i++) {
            BlockPos pos = BlockPos.of(Long.parseLong(marker.getProperty("treeLog." + i + ".pos"))).immutable();
            check(!treeLogPositions.contains(pos), "lumber trunk marker repeated tree log " + shortPos(pos));
            treeLogPositions.add(pos);
        }
        matureTrunkPositions.clear();
        int savedTrunk = Integer.parseInt(marker.getProperty("trunk.count", "-1"));
        check(savedTrunk >= 4 && savedTrunk <= savedTreeLogs,
                "lumber trunk marker lost mature trunk positions: trunk=" + savedTrunk
                        + " treeLogs=" + savedTreeLogs);
        for (int i = 0; i < savedTrunk; i++) {
            BlockPos pos = BlockPos.of(Long.parseLong(marker.getProperty("trunk." + i))).immutable();
            check(pos.equals(replantTarget.above(i)),
                    "lumber trunk column position changed at " + i + ": saved=" + shortPos(pos)
                            + " expected=" + shortPos(replantTarget.above(i)));
            check(treeLogPositions.contains(pos), "lumber trunk position missing from log record " + shortPos(pos));
            matureTrunkPositions.add(pos);
        }
        String currentDigest = trunkStateDigest(level, treeLogPositions);
        check(savedTerrainDigest.equals(currentDigest),
                "lumber trunk restart changed checkpointed plots, tree logs or protected structure logs: saved="
                        + savedTerrainDigest.substring(0, 12) + " now=" + currentDigest.substring(0, 12));
        matureTreeLogStates.clear();
        for (int i = 0; i < savedTreeLogs; i++) {
            BlockPos pos = treeLogPositions.get(i);
            String original = marker.getProperty("treeLog." + i + ".original");
            String expectedCurrent = marker.getProperty("treeLog." + i + ".current");
            BlockState actual = level.getBlockState(pos);
            check(blockStateFingerprint(actual).equals(expectedCurrent),
                    "lumber tree log state changed across restart at " + shortPos(pos) + ": saved="
                            + expectedCurrent + " now=" + blockStateFingerprint(actual));
            if (actual.isAir()) {
                BlockState originalState = verticalOakLogState();
                check(original.equals(blockStateFingerprint(originalState)),
                        "harvested trunk log had an unexpected original record at " + shortPos(pos) + ": "
                                + original);
                matureTreeLogStates.put(pos, originalState);
            } else {
                check(blockStateFingerprint(actual).equals(original),
                        "remaining tree log original state changed at " + shortPos(pos) + ": recorded="
                                + original + " actual=" + blockStateFingerprint(actual));
                matureTreeLogStates.put(pos, actual);
            }
        }
        check(matureTreeLogStates.size() == savedTreeLogs,
                "lumber tree log record size changed across restart");
        for (BlockPos trunkPos : matureTrunkPositions) {
            check(isVerticalOakLog(matureTreeLogStates.get(trunkPos)),
                    "restored trunk position is not a vertical oak_log record: " + shortPos(trunkPos));
        }
        matureVanillaReplacedPlots.clear();
        int savedVanilla = Integer.parseInt(marker.getProperty("vanilla.count", "-1"));
        for (int i = 0; i < savedVanilla; i++) {
            BlockPos pos = BlockPos.of(Long.parseLong(marker.getProperty("vanilla." + i + ".pos"))).immutable();
            String expected = marker.getProperty("vanilla." + i + ".state");
            BlockState actual = level.getBlockState(pos);
            check(replantPlots.contains(pos), "vanilla-replaced plot is not an owned nursery plot: "
                    + shortPos(pos));
            check(blockStateFingerprint(actual).equals(expected),
                    "vanilla-replaced plot state changed across restart at " + shortPos(pos) + ": saved="
                            + expected + " now=" + blockStateFingerprint(actual));
            matureVanillaReplacedPlots.put(pos, actual);
        }
        for (BlockPos plot : replantPlots) {
            if (plot.equals(replantTarget)) {
                continue;
            }
            BlockState plotState = level.getBlockState(plot);
            if (!plotState.is(Blocks.OAK_SAPLING)) {
                check(matureVanillaReplacedPlots.containsKey(plot),
                        "unrecorded nursery plot changed to a non-sapling block across restart at "
                                + shortPos(plot) + ": " + plotState);
            }
        }
        matureHarvestEvents.clear();
        int harvestCount = Integer.parseInt(marker.getProperty("harvest.count", "-1"));
        check(harvestCount == 2 && harvestCount < savedTrunk,
                "lumber trunk checkpoint harvest count mismatch: harvests=" + harvestCount
                        + " trunk=" + savedTrunk);
        for (int i = 0; i < harvestCount; i++) {
            BlockPos pos = BlockPos.of(Long.parseLong(marker.getProperty("harvest." + i + ".pos"))).immutable();
            int tick = Integer.parseInt(marker.getProperty("harvest." + i + ".tick"));
            long gameTick = Long.parseLong(marker.getProperty("harvest." + i + ".gameTick"));
            BlockPos workerPos = BlockPos.of(Long.parseLong(marker.getProperty("harvest." + i + ".workerPos"))).immutable();
            double distanceSq = Double.parseDouble(marker.getProperty("harvest." + i + ".distanceSq"));
            int axeDamage = Integer.parseInt(marker.getProperty("harvest." + i + ".axeDamage"));
            check(pos.equals(matureTrunkPositions.get(i)) && axeDamage == i + 1,
                    "lumber trunk harvest marker mismatch at index=" + i + ": pos=" + shortPos(pos)
                            + " axeDamage=" + axeDamage);
            check(gameTick > matureGrowthGameTick && (i == 0
                            || gameTick > matureHarvestEvents.get(i - 1).gameTick()),
                    "lumber trunk harvest marker timeline mismatch at index=" + i);
            matureHarvestEvents.add(new MatureHarvest(pos, tick, gameTick, workerPos, distanceSq, axeDamage));
        }
        matureDepositEvents.clear();
        int depositCount = Integer.parseInt(marker.getProperty("deposit.count", "-1"));
        check(depositCount == 1,
                "lumber trunk checkpoint deposit count mismatch: deposits=" + depositCount);
        for (int i = 0; i < depositCount; i++) {
            int total = Integer.parseInt(marker.getProperty("deposit." + i + ".total"));
            int tick = Integer.parseInt(marker.getProperty("deposit." + i + ".tick"));
            long gameTick = Long.parseLong(marker.getProperty("deposit." + i + ".gameTick"));
            BlockPos container = BlockPos.of(Long.parseLong(marker.getProperty("deposit." + i + ".container"))).immutable();
            boolean inReach = Boolean.parseBoolean(marker.getProperty("deposit." + i + ".inReach"));
            check(total == i + 1, "lumber trunk deposit total marker mismatch at index=" + i);
            check(i < matureHarvestEvents.size() && gameTick > matureHarvestEvents.get(i).gameTick()
                            && (i == 0 || gameTick > matureDepositEvents.get(i - 1).gameTick()),
                    "lumber trunk deposit marker timeline mismatch at index=" + i);
            matureDepositEvents.add(new MatureDeposit(total, tick, gameTick, container, inReach));
        }
        matureWarehouseSeen = depositCount;
        matureDepositTick = matureDepositEvents.getFirst().tick();
        matureDepositContainer = matureDepositEvents.getFirst().container();
        matureWithdrawSeen = true;
        matureHeldSeen = true;
        maturePlacedSeen = true;
        matureGuardComplete = true;
        matureGrowthSeen = true;
        matureChoppedSeen = true;
        matureCarryingSeen = true;
        maxReplantHeld = 1;
        maxWoodenAxesSeen = 1;
        toolCraftedSeen = true;
        ingredientsHeldExact = true;
        workbenchConfirmed = true;
        matureLastProgressTick = ticks;
        matureStableTicks = 0;
        checkpointSaved = true;
        note("LUMBER-REPLANT-TRUNK restart loaded marker worker=" + lumberjackName + "/" + lumberjackId
                + " inventory=" + savedInventorySnapshot + " carried=oak_log*1 warehouseOakLogs=1"
                + " priorHarvests=" + matureHarvestEvents.size() + " priorDeposits="
                + matureDepositEvents.size() + " treeLogs=" + matureTreeLogStates.size()
                + " remaining=" + (matureTreeLogStates.size() - harvestCount) + " trunk="
                + matureTrunkPositions.size() + " axeDamage=2 saplings=" + matureVanillaReplacementSummary()
                + " target=" + shortPos(replantTarget) + " checkpointWorkerPos="
                + shortPos(checkpointWorkerPos));
    }

    private void verifyTrunkRestartStart(ServerLevel level, MinecraftServer server) {
        CitizenEntity worker = findCitizen(level, lumberjackId);
        check(worker != null, "same lumberjack missing after trunk restart: " + lumberjackId);
        check(JOB.equals(worker.jobId()), "trunk restart changed lumberjack job: " + worker.jobId());
        check(lumberjackName.equals(worker.citizenName()),
                "trunk restart changed lumberjack name: " + worker.citizenName() + " vs " + lumberjackName);
        check(tallyLumberjacks(level, false) == 1,
                "trunk restart expected exactly one legitimate lumberjack");
        check(!worker.civitasLegacyGoalScheduled(), "trunk restart scheduled legacy goal for lumberjack");
        check(town.lumberCamp() != null && town.lumberCamp().isOperational() && town.jobSlots(JOB) > 0,
                "trunk restart lost operating lumber camp or job slot");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "lumber trunk restart lost default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "lumber trunk restart lost NEW runtime");
        check(warehouseContainerPositions(level).contains(toolContainerPos),
                "trunk restart lost real warehouse container at " + shortPos(toolContainerPos));
        check(!workbenches.isEmpty(), "trunk restart lost real workbenches");
        for (BlockPos table : workbenches) {
            check(level.getBlockState(table).is(Blocks.CRAFTING_TABLE),
                    "trunk restart lost real crafting table at " + shortPos(table));
        }
        check(matureGrowthSeen && matureChoppedSeen && matureCarryingSeen
                        && matureHarvestEvents.size() == 2 && matureDepositEvents.size() == 1,
                "trunk restart marker state mismatch");
        long oakWarehouse = oakWarehouseTotal(level);
        int oakCarried = worker.countItem(MATURE_LOG_ITEM);
        int oakDrops = itemDropCount(level, Items.OAK_LOG);
        check(oakWarehouse == 1 && oakCarried == 1 && oakDrops == 0,
                "trunk restart lost inherited carried oak_log or warehouse record: carried=" + oakCarried
                        + " warehouse=" + oakWarehouse + " drops=" + oakDrops);
        ItemStack axe = worker.getMainHandItem();
        check(axe.is(Items.WOODEN_AXE) && axe.isDamageableItem() && axe.getDamageValue() == 2,
                "trunk restart did not preserve the single crafted axe at damage 2: main=" + axe
                        + " damage=" + axe.getDamageValue());
        check(woodenAxeTotal(level) == 1 && maxWoodenAxesSeen == 1,
                "trunk restart duplicated or lost the wooden axe: total=" + woodenAxeTotal(level)
                        + " maxSeen=" + maxWoodenAxesSeen);
        int remaining = verifyMatureTrunkLogs(level, 2);
        check(remaining == matureTreeLogStates.size() - 2,
                "trunk restart remaining tree log mismatch: remaining=" + remaining + " grown="
                        + matureTreeLogStates.size());
        check(remaining + oakWarehouse + oakCarried + oakDrops == matureTreeLogStates.size(),
                "trunk restart log conservation failed: remaining=" + remaining + " warehouse="
                        + oakWarehouse + " carried=" + oakCarried + " drops=" + oakDrops + " grown="
                        + matureTreeLogStates.size());
        check(level.getBlockState(replantTarget).isAir(),
                "trunk restart wrongly replanted the emptied root while a trunk remains: "
                        + level.getBlockState(replantTarget));
        int blocks = replantBlockCount(level);
        int warehouseSaplings = replantWarehouseCount(level);
        int carriedSaplings = worker.countItem(REPLANT_ITEM);
        int saplingDrops = replantDropCount(level);
        int expectedExtraSaplings = matureExtraSaplings();
        int expectedPlotSaplings = 11 - matureVanillaReplacedPlots.size();
        check(blocks == expectedPlotSaplings && warehouseSaplings == expectedExtraSaplings
                        && carriedSaplings == 0 && saplingDrops == 0
                        && blocks + warehouseSaplings + carriedSaplings + saplingDrops
                        == expectedPlotSaplings + expectedExtraSaplings,
                "trunk restart sapling conservation failed: blocks=" + blocks + " warehouse="
                        + warehouseSaplings + " carried=" + carriedSaplings + " drops=" + saplingDrops
                        + " expectedBlocks=" + expectedPlotSaplings + " expectedExtra="
                        + expectedExtraSaplings);
        int extraAtSource = 0;
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            if (container instanceof BlockEntity blockEntity
                    && blockEntity.getBlockPos().equals(toolContainerPos)) {
                extraAtSource = TownStorage.count(List.of(container), REPLANT_ITEM);
            }
        }
        check(extraAtSource == expectedExtraSaplings,
                "trunk restart moved the surplus sapling control: expected=" + expectedExtraSaplings
                        + " actual=" + extraAtSource);
        check(townItemTotal(level, TOOL_PLANKS) == expectedResidualPlanks()
                        && townItemTotal(level, TOOL_STICK) == expectedResidualSticks()
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        == expectedResidualPlanks()
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                        == expectedResidualSticks()
                        && worker.countItem(TOOL_PLANKS) == 0 && worker.countItem(TOOL_STICK) == 0,
                "trunk restart changed tool ingredients: planks=" + townItemTotal(level, TOOL_PLANKS)
                        + " sticks=" + townItemTotal(level, TOOL_STICK));
        check(dropCount(level) == 0 && ingredientDropCount(level) == 0,
                "trunk restart leaked or injected drops: logs=" + dropCount(level)
                        + " ingredients=" + ingredientDropCount(level));
        check(savedInventorySnapshot.equals(inventorySnapshot(worker)),
                "trunk restart changed worker inventory: saved=" + savedInventorySnapshot + " now="
                        + inventorySnapshot(worker));
        double workerDeltaSq = worker.position().distanceToSqr(checkpointWorkerX, checkpointWorkerY, checkpointWorkerZ);
        check(workerDeltaSq <= 4.0D,
                "trunk restart teleported the worker entity: savedExact=(" + checkpointWorkerX + ","
                        + checkpointWorkerY + "," + checkpointWorkerZ + ") nowExact=" + worker.position()
                        + " deltaSq=" + workerDeltaSq + " savedBlock=" + shortPos(checkpointWorkerPos)
                        + " loadedBlock=" + shortPos(worker.blockPosition()));
        workerMoved = !worker.blockPosition().equals(workerStart);
        check(workerMoved, "trunk restart worker position did not preserve prior movement");
        check(level.getGameTime() > matureGrowthGameTick,
                "trunk restart world time did not continue after recorded growth");
        verifyProtectedStructureLogs(level, "trunk restart");
        trunkRestartVerified = true;
        trunkRestartCarriedSeen = oakCarried == 1;
        trunkHarvestsAtResume = matureHarvestEvents.size();
        trunkDepositsAtResume = matureDepositEvents.size();
        resumeGameTick = level.getGameTime();
        matureLastProgressTick = ticks;
        matureStableTicks = 0;
        note("LUMBER-REPLANT-TRUNK restart verified sameWorker=" + worker.citizenName() + "/"
                + worker.jobId() + "#" + lumberjackId.substring(0, 8) + " inventory="
                + inventorySnapshot(worker) + " carriedAcrossRestart=oak_log*1 warehouseOakLogs="
                + oakWarehouse + " priorHarvests=" + trunkHarvestsAtResume + " priorDeposits="
                + trunkDepositsAtResume + " remainingTreeLogs=" + remaining + " trunk="
                + matureTrunkPositions.size() + " axeDamage=2 axes=1 rootAir=true noRefill=true"
                + " noReplant=true saplingsPlots=" + blocks + " extraSourceSapling=" + extraAtSource
                + " drops=0 terrainDigestUnchanged=true protectedStructureLogs="
                + protectedStructureLogCount + " rawPositionDeltaSq=" + workerDeltaSq
                + " savedBlock=" + shortPos(checkpointWorkerPos) + " loadedBlock="
                + shortPos(worker.blockPosition()) + " workerExact=" + worker.position()
                + " gameTick=" + resumeGameTick);
    }

    private void saveReplantCarriedCheckpoint(ServerLevel level, CitizenEntity worker) {
        check(replantCarryStop && !restartedReplant, "replant carry checkpoint mode mismatch");
        check(replantPositive, "replant carry checkpoint requires the positive scenario");
        check(worker.countItem(REPLANT_ITEM) == 1, "replant checkpoint must carry exactly one sapling: "
                + worker.countItem(REPLANT_ITEM));
        replantHeldSeen = true;
        check(replantWithdrawalSeen && replantHeldSeen && replantWithdrawTick >= 0
                        && replantWithdrawGameTick >= 0,
                "replant checkpoint reached before the real withdrawal was observed");
        check(replantBlockCount(level) == 11 && level.getBlockState(replantTarget).isAir(),
                "replant checkpoint target or authored blocks changed: target="
                        + level.getBlockState(replantTarget) + " blocks=" + replantBlockCount(level));
        check(replantWarehouseCount(level) == initialReplantWarehouse - 1,
                "replant checkpoint warehouse should retain one surplus sapling: warehouse="
                        + replantWarehouseCount(level) + " initial=" + initialReplantWarehouse);
        check(replantDropCount(level) == 0 && replantTrackedTotal(level, worker) == initialReplantTotal,
                "replant checkpoint is not conserved: blocks=" + replantBlockCount(level)
                        + " warehouse=" + replantWarehouseCount(level) + " carried="
                        + worker.countItem(REPLANT_ITEM) + " drops=" + replantDropCount(level)
                        + " total=" + replantTrackedTotal(level, worker));
        check(CitizenBlocks.inReach(worker, toolContainerPos),
                "replant checkpoint withdrawal was not made at the real warehouse container");
        check(townItemTotal(level, TOOL_PLANKS) == initialToolPlanks
                        && townItemTotal(level, TOOL_STICK) == initialToolSticks
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS)
                        == initialToolPlanks
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                        == initialToolSticks,
                "replant checkpoint unexpectedly consumed tool materials");
        check(woodenAxeTotal(level) == 0 && worker.countItem(WOODEN_AXE) == 0,
                "replant checkpoint unexpectedly already holds or owns a wooden axe");
        check(warehouseTotal(level) == 0 && dropCount(level) == 0 && ingredientDropCount(level) == 0,
                "replant checkpoint already has harvested logs or leaked drops");
        check(level.getBlockState(sourcePos).is(Blocks.SPRUCE_LOG) && workerMoved,
                "replant checkpoint source log is missing or the worker never walked to the warehouse");
        savedInventorySnapshot = inventorySnapshot(worker);
        savedTerrainDigest = replantTerrainDigest(level);
        checkpointWorkerPos = worker.blockPosition().immutable();
        checkpointWorkerX = worker.getX();
        checkpointWorkerY = worker.getY();
        checkpointWorkerZ = worker.getZ();
        lumberjackName = worker.citizenName();
        checkpointSaved = true;
        saveReplantMarker(level, worker);
        note("LUMBER-REPLANT checkpoint saved worker=" + lumberjackName + "/" + lumberjackId
                + " job=" + worker.jobId() + " inventory=" + savedInventorySnapshot
                + " carriedSapling=1 authoredBlocks=11 warehouseSaplings=" + replantWarehouseCount(level)
                + " targetAir=true total=" + replantTrackedTotal(level, worker)
                + " terrainDigest=" + savedTerrainDigest.substring(0, 12)
                + " workerPos=" + shortPos(checkpointWorkerPos) + " workerExact=(" + checkpointWorkerX + ","
                + checkpointWorkerY + "," + checkpointWorkerZ + ") gameTick=" + level.getGameTime());
        freezeAndFinish(level.getServer(), "PASS LUMBER-REPLANT-CARRY-STOP tick=" + ticks
                + " worker=" + lumberjackId + " held=oak_sapling*1 authoredBlocks=11"
                + " warehouseSaplings=1 extraSapling=1 targetAir=true drops=0 gameTick="
                + level.getGameTime() + " restart fixture ready " + run);
    }

    private void saveReplantMarker(ServerLevel level, CitizenEntity worker) {
        Properties marker = new Properties();
        marker.setProperty("mode", "lumber-replant-sapling-carried");
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("lumberCamp", lumberCamp.id.toString());
        marker.setProperty("lumberjack", lumberjackId);
        marker.setProperty("lumberjackName", lumberjackName);
        marker.setProperty("workerStart", Long.toString(workerStart.asLong()));
        marker.setProperty("checkpointWorkerPos", Long.toString(checkpointWorkerPos.asLong()));
        marker.setProperty("checkpointX", Double.toString(worker.getX()));
        marker.setProperty("checkpointY", Double.toString(worker.getY()));
        marker.setProperty("checkpointZ", Double.toString(worker.getZ()));
        marker.setProperty("toolContainer", Long.toString(toolContainerPos.asLong()));
        marker.setProperty("source", Long.toString(sourcePos.asLong()));
        marker.setProperty("initialPlanks", Integer.toString(initialToolPlanks));
        marker.setProperty("initialSticks", Integer.toString(initialToolSticks));
        marker.setProperty("initialReplantBlocks", Integer.toString(initialReplantBlocks));
        marker.setProperty("initialReplantWarehouse", Integer.toString(initialReplantWarehouse));
        marker.setProperty("initialReplantTotal", Integer.toString(initialReplantTotal));
        marker.setProperty("replantTarget", Long.toString(replantTarget.asLong()));
        marker.setProperty("inventory", savedInventorySnapshot);
        marker.setProperty("terrainDigest", savedTerrainDigest);
        marker.setProperty("replantWithdrawTick", Integer.toString(replantWithdrawTick));
        marker.setProperty("withdrawalGameTick", Long.toString(replantWithdrawGameTick));
        marker.setProperty("replantPlot.count", Integer.toString(replantPlots.size()));
        for (int i = 0; i < replantPlots.size(); i++) {
            marker.setProperty("replantPlot." + i, Long.toString(replantPlots.get(i).asLong()));
        }
        marker.setProperty("workbench.count", Integer.toString(workbenches.size()));
        for (int i = 0; i < workbenches.size(); i++) {
            marker.setProperty("workbench." + i, Long.toString(workbenches.get(i).asLong()));
        }
        try (Writer writer = Files.newBufferedWriter(Path.of("lumber-replant-" + run + ".txt"),
                StandardCharsets.UTF_8)) {
            marker.store(writer, "round 49 lumberjack carried sapling checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not write lumber replant marker", failure);
        }
        TownSavedData.get(level.getServer()).setDirty();
    }

    private Properties loadReplantMarker() {
        Properties marker = new Properties();
        Path path = Path.of("lumber-replant-" + resume + ".txt");
        check(Files.isRegularFile(path), "lumber replant marker missing: " + path);
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            marker.load(reader);
        } catch (Exception failure) {
            throw new AssertionError("could not read lumber replant marker", failure);
        }
        return marker;
    }

    private void restoreReplantCheckpoint(ServerLevel level, MinecraftServer server) {
        Properties marker = loadReplantMarker();
        check("lumber-replant-sapling-carried".equals(marker.getProperty("mode")),
                "lumber replant marker mode mismatch: " + marker.getProperty("mode"));
        check(resume.equals(marker.getProperty("worldId")),
                "lumber replant marker world mismatch: " + marker.getProperty("worldId") + " vs " + resume);
        town = TownSavedData.get(server).byId(UUID.fromString(marker.getProperty("town")));
        check(town != null, "town missing after lumber replant restart");
        warehouse = town.buildings.get(UUID.fromString(marker.getProperty("warehouse")));
        lumberCamp = town.buildings.get(UUID.fromString(marker.getProperty("lumberCamp")));
        check(warehouse != null && warehouse.status == BuildingStatus.COMPLETE && warehouse.isOperational(),
                "warehouse missing or not operational after lumber replant restart");
        check(lumberCamp != null && lumberCamp.isOperational() && town.lumberCamp() != null
                        && town.lumberCamp().id.equals(lumberCamp.id),
                "lumber camp missing or not operational after lumber replant restart");
        replantPlots.clear();
        replantPlots.addAll(LumberCampReplant.plots(town, lumberCamp).stream()
                .map(LumberCampReplant.Plot::pos).toList());
        int savedPlots = Integer.parseInt(marker.getProperty("replantPlot.count", "-1"));
        check(savedPlots == 12 && replantPlots.size() == 12,
                "lumber replant plot count changed across restart: saved=" + savedPlots
                        + " now=" + replantPlots.size());
        for (int i = 0; i < savedPlots; i++) {
            BlockPos saved = BlockPos.of(Long.parseLong(marker.getProperty("replantPlot." + i))).immutable();
            check(saved.equals(replantPlots.get(i)),
                    "lumber replant plot changed across restart at " + i + ": "
                            + shortPos(saved) + " vs " + shortPos(replantPlots.get(i)));
        }
        replantTarget = BlockPos.of(Long.parseLong(marker.getProperty("replantTarget"))).immutable();
        check(replantTarget.equals(replantPlots.getFirst()),
                "lumber replant target is not the first owned camp plot: " + shortPos(replantTarget));
        lumberjackId = marker.getProperty("lumberjack", "");
        lumberjackName = marker.getProperty("lumberjackName", "");
        check(!lumberjackId.isBlank() && !lumberjackName.isBlank(),
                "lumber replant marker lost worker identity");
        workerStart = BlockPos.of(Long.parseLong(marker.getProperty("workerStart"))).immutable();
        checkpointWorkerPos = BlockPos.of(Long.parseLong(marker.getProperty("checkpointWorkerPos"))).immutable();
        checkpointWorkerX = Double.parseDouble(marker.getProperty("checkpointX"));
        checkpointWorkerY = Double.parseDouble(marker.getProperty("checkpointY"));
        checkpointWorkerZ = Double.parseDouble(marker.getProperty("checkpointZ"));
        check(Double.isFinite(checkpointWorkerX) && Double.isFinite(checkpointWorkerY)
                        && Double.isFinite(checkpointWorkerZ),
                "lumber replant marker lost exact worker position");
        replantWithdrawWorkerPos = checkpointWorkerPos;
        toolContainerPos = BlockPos.of(Long.parseLong(marker.getProperty("toolContainer"))).immutable();
        sourcePos = BlockPos.of(Long.parseLong(marker.getProperty("source"))).immutable();
        initialToolPlanks = Integer.parseInt(marker.getProperty("initialPlanks"));
        initialToolSticks = Integer.parseInt(marker.getProperty("initialSticks"));
        check(initialToolPlanks == RECIPE_PLANKS && initialToolSticks == RECIPE_STICKS,
                "lumber replant marker lost ordinary tool input counts: "
                        + initialToolPlanks + "/" + initialToolSticks);
        initialReplantBlocks = Integer.parseInt(marker.getProperty("initialReplantBlocks"));
        initialReplantWarehouse = Integer.parseInt(marker.getProperty("initialReplantWarehouse"));
        initialReplantTotal = Integer.parseInt(marker.getProperty("initialReplantTotal"));
        check(initialReplantBlocks == 11 && initialReplantWarehouse == 2 && initialReplantTotal == 13,
                "lumber replant marker lost surplus-sapling checkpoint: blocks=" + initialReplantBlocks
                        + " warehouse=" + initialReplantWarehouse + " total=" + initialReplantTotal);
        savedInventorySnapshot = marker.getProperty("inventory", "");
        savedTerrainDigest = marker.getProperty("terrainDigest", "");
        check(!savedInventorySnapshot.isBlank() && !savedTerrainDigest.isBlank(),
                "lumber replant marker lost inventory or terrain fingerprint");
        replantWithdrawTick = Integer.parseInt(marker.getProperty("replantWithdrawTick"));
        replantWithdrawGameTick = Long.parseLong(marker.getProperty("withdrawalGameTick"));
        workbenches.clear();
        workbenches.addAll(craftingTablesInBuilding(level, warehouse));
        workbenches.addAll(craftingTablesInBuilding(level, lumberCamp));
        int savedTables = Integer.parseInt(marker.getProperty("workbench.count", "-1"));
        check(savedTables == workbenches.size() && savedTables > 0,
                "workbench count changed across lumber replant restart: saved=" + savedTables
                        + " now=" + workbenches.size());
        for (int i = 0; i < savedTables; i++) {
            BlockPos saved = BlockPos.of(Long.parseLong(marker.getProperty("workbench." + i))).immutable();
            check(saved.equals(workbenches.get(i)),
                    "workbench position changed across lumber replant restart at " + i + ": "
                            + shortPos(saved) + " vs " + shortPos(workbenches.get(i)));
        }
        checkpointSaved = true;
        replantWithdrawalSeen = true;
        replantHeldSeen = true;
        maxReplantHeld = 1;
        note("LUMBER-REPLANT restart loaded marker worker=" + lumberjackName + "/" + lumberjackId
                + " inventory=" + savedInventorySnapshot + " carriedSapling=1"
                + " expectedWarehouseExtra=1 authoredBlocks=" + initialReplantBlocks
                + " total=" + initialReplantTotal + " target=" + shortPos(replantTarget)
                + " checkpointWorkerPos=" + shortPos(checkpointWorkerPos)
                + " savedWithdrawGameTick=" + replantWithdrawGameTick);
    }

    private void verifyReplantRestartStart(ServerLevel level, MinecraftServer server) {
        CitizenEntity worker = findCitizen(level, lumberjackId);
        check(worker != null, "same lumberjack missing after replant restart: " + lumberjackId);
        check(JOB.equals(worker.jobId()), "replant restart changed lumberjack job: " + worker.jobId());
        check(lumberjackName.equals(worker.citizenName()),
                "replant restart changed lumberjack name: " + worker.citizenName() + " vs " + lumberjackName);
        check(tallyLumberjacks(level, false) == 1, "replant restart expected exactly one legitimate lumberjack");
        check(!worker.civitasLegacyGoalScheduled(), "replant restart scheduled legacy goal for lumberjack");
        check(town.lumberCamp() != null && town.lumberCamp().isOperational() && town.jobSlots(JOB) > 0,
                "replant restart lost operating lumber camp or job slot");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "lumber replant restart lost default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "lumber replant restart lost NEW runtime");
        check(warehouseContainerPositions(level).contains(toolContainerPos),
                "replant restart lost real warehouse container at " + shortPos(toolContainerPos));
        check(!workbenches.isEmpty(), "replant restart lost real workbenches");
        for (BlockPos table : workbenches) {
            check(level.getBlockState(table).is(Blocks.CRAFTING_TABLE),
                    "replant restart lost real crafting table at " + shortPos(table));
        }
        int blocks = replantBlockCount(level);
        int warehouseSaplings = replantWarehouseCount(level);
        int carried = worker.countItem(REPLANT_ITEM);
        int drops = replantDropCount(level);
        check(level.getBlockState(replantTarget).isAir() && !replantPlacementSeen,
                "replant restart target was filled before verification: " + level.getBlockState(replantTarget));
        check(blocks == initialReplantBlocks && warehouseSaplings == initialReplantWarehouse - 1
                        && carried == 1 && drops == 0 && replantTrackedTotal(level, worker) == initialReplantTotal,
                "replant restart lost or duplicated the carried sapling: blocks=" + blocks
                        + " warehouse=" + warehouseSaplings + " carried=" + carried + " drops=" + drops
                        + " total=" + replantTrackedTotal(level, worker) + " expected=" + initialReplantTotal);
        check(savedInventorySnapshot.equals(inventorySnapshot(worker)),
                "replant restart changed worker inventory: saved=" + savedInventorySnapshot
                        + " now=" + inventorySnapshot(worker));
        check(woodenAxeTotal(level) == 0 && worker.countItem(WOODEN_AXE) == 0,
                "replant restart fabricated or equipped a wooden axe before verification");
        check(TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_PLANKS) == initialToolPlanks
                        && TownStorage.count(TownStorage.warehouseContainers(level, town), TOOL_STICK)
                        == initialToolSticks && worker.countItem(TOOL_PLANKS) == 0
                        && worker.countItem(TOOL_STICK) == 0 && townItemTotal(level, TOOL_PLANKS)
                        == initialToolPlanks && townItemTotal(level, TOOL_STICK) == initialToolSticks,
                "replant restart changed ordinary tool inputs before lumber work resumed");
        check(warehouseTotal(level) == 0 && dropCount(level) == 0 && ingredientDropCount(level) == 0,
                "replant restart injected or lost harvested logs/tool ingredients: logs="
                        + warehouseTotal(level) + " logDrops=" + dropCount(level) + " ingredientDrops="
                        + ingredientDropCount(level));
        workerMoved = !worker.blockPosition().equals(workerStart);
        check(level.getBlockState(sourcePos).is(Blocks.SPRUCE_LOG) && workerMoved,
                "replant restart changed the source log or forgot prior worker movement");
        double workerDeltaSq = worker.position().distanceToSqr(checkpointWorkerX, checkpointWorkerY, checkpointWorkerZ);
        check(workerDeltaSq <= 4.0D,
                "replant restart teleported the worker entity: savedExact=(" + checkpointWorkerX + ","
                        + checkpointWorkerY + "," + checkpointWorkerZ + ") nowExact=" + worker.position()
                        + " deltaSq=" + workerDeltaSq + " savedBlock=" + shortPos(checkpointWorkerPos)
                        + " loadedBlock=" + shortPos(worker.blockPosition()));
        check(savedTerrainDigest.equals(replantTerrainDigest(level)),
                "replant restart modified an owned plot or its surrounding terrain");
        check(workerMoved, "replant restart worker position did not preserve prior movement");
        replantWithdrawalSeen = true;
        replantHeldSeen = true;
        maxReplantHeld = Math.max(maxReplantHeld, carried);
        replantRestartVerified = true;
        resumeGameTick = level.getGameTime();
        note("LUMBER-REPLANT restart verified sameWorker=" + worker.citizenName() + "/" + worker.jobId() + "#"
                + lumberjackId.substring(0, 8) + " inventory=" + inventorySnapshot(worker)
                + " carriedSapling=1 warehouseExtraSapling=" + warehouseSaplings + " authoredBlocks=" + blocks
                + " targetAir=true terrainDigestUnchanged=true sourceIntact=true drops=0 noRefill=true"
                + " noRedeploy=true rawPositionDeltaSq=" + workerDeltaSq + " savedBlock="
                + shortPos(checkpointWorkerPos) + " loadedBlock=" + shortPos(worker.blockPosition())
                + " workerExact=" + worker.position() + " gameTick=" + resumeGameTick
                + " savedWithdrawalGameTick=" + replantWithdrawGameTick);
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

    private String replantTerrainDigest(ServerLevel level) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (int i = 0; i < replantPlots.size(); i++) {
                BlockPos plot = replantPlots.get(i);
                digest.update((i + " plot=" + plot.asLong() + " state=" + level.getBlockState(plot) + "\n")
                        .getBytes(StandardCharsets.UTF_8));
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            if (dx == 0 && dy == 0 && dz == 0) {
                                continue;
                            }
                            BlockPos around = plot.offset(dx, dy, dz);
                            String sample = dx + "," + dy + "," + dz + "="
                                    + level.getBlockState(around) + "\n";
                            digest.update(sample.getBytes(StandardCharsets.UTF_8));
                        }
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception failure) {
            throw new AssertionError("could not fingerprint replant plots and surroundings", failure);
        }
    }

    private static BlockState verticalOakLogState() {
        return Blocks.OAK_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
    }

    private static String blockStateFingerprint(BlockState state) {
        String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .getKey(state.getBlock()).toString();
        List<Map.Entry<Property<?>, Comparable<?>>> values =
                new ArrayList<Map.Entry<Property<?>, Comparable<?>>>(state.getValues().entrySet());
        if (values.isEmpty()) {
            return id;
        }
        values.sort(Comparator.comparing(entry -> entry.getKey().getName()));
        StringBuilder out = new StringBuilder(id).append('[');
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(values.get(i).getKey().getName()).append('=')
                    .append(values.get(i).getValue());
        }
        return out.append(']').toString();
    }

    private String trunkStateDigest(ServerLevel level, List<BlockPos> treeLogPositions) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            List<BlockPos> plots = new ArrayList<>(replantPlots);
            plots.sort(Comparator.comparingLong(BlockPos::asLong));
            for (BlockPos plot : plots) {
                digest.update(("plot=" + plot.asLong() + "="
                        + blockStateFingerprint(level.getBlockState(plot)) + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            List<BlockPos> treeLogs = new ArrayList<>(treeLogPositions);
            treeLogs.sort(Comparator.comparingLong(BlockPos::asLong));
            for (BlockPos log : treeLogs) {
                digest.update(("treeLog=" + log.asLong() + "="
                        + blockStateFingerprint(level.getBlockState(log)) + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            List<BlockPos> protectedLogs = new ArrayList<>(protectedStructureLogs.keySet());
            protectedLogs.sort(Comparator.comparingLong(BlockPos::asLong));
            for (BlockPos log : protectedLogs) {
                digest.update(("protected=" + log.asLong() + "="
                        + blockStateFingerprint(level.getBlockState(log)) + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception failure) {
            throw new AssertionError("could not fingerprint lumber trunk checkpoint state", failure);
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

    private void verifyCycleReplantSeed(ServerLevel level, CitizenEntity worker) {
        check(replantCycle, "cycle seed verification requires the cycle scenario");
        int expectedWarehouse = cycleMissingControl ? 1 : 2;
        check(initialReplantBlocks == 11 && initialReplantWarehouse == expectedWarehouse
                        && initialReplantTotal == 11 + expectedWarehouse,
                "cycle fixture inputs changed: blocks=" + initialReplantBlocks
                        + " warehouse=" + initialReplantWarehouse + " total=" + initialReplantTotal);
        check(replantWarehouseCount(level) == expectedWarehouse && worker.countItem(REPLANT_ITEM) == 0
                        && replantBlockCount(level) == 11 && replantDropCount(level) == 0,
                "cycle fixture sapling stock is not real/conserved: warehouse="
                        + replantWarehouseCount(level) + " blocks=" + replantBlockCount(level)
                        + " carried=" + worker.countItem(REPLANT_ITEM));
        check(level.getBlockState(replantTarget).isAir(),
                "cycle fixture target is not prepared: " + level.getBlockState(replantTarget));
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

    private String replantPlotStateSummary(ServerLevel level) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < replantPlots.size(); i++) {
            if (i > 0) {
                out.append(';');
            }
            BlockPos pos = replantPlots.get(i);
            out.append(i).append('@').append(shortPos(pos)).append('=')
                    .append(level.getBlockState(pos).getBlock().builtInRegistryHolder().key().location());
        }
        return out.append(']').toString();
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

    private int itemDropCount(ServerLevel level, net.minecraft.world.item.Item item) {
        AABB box = new AABB(town.center).inflate(96.0D, 48.0D, 96.0D);
        int total = 0;
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (drop.getItem().is(item)) {
                total += drop.getItem().getCount();
            }
        }
        return total;
    }

    private Map<BlockPos, Integer> oakWarehouseCounts(ServerLevel level) {
        Map<BlockPos, Integer> counts = new LinkedHashMap<>();
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            if (container instanceof BlockEntity blockEntity) {
                BlockPos pos = blockEntity.getBlockPos().immutable();
                counts.put(pos, TownStorage.count(List.of(container), MATURE_LOG_ITEM));
            }
        }
        return counts;
    }

    private long oakWarehouseTotal(ServerLevel level) {
        return TownStorage.count(TownStorage.warehouseContainers(level, town), MATURE_LOG_ITEM);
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
