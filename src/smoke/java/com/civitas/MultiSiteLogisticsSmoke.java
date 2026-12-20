package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.NewTownLive;
import com.civitas.ai.mc.NewTownLogistics;
import com.civitas.city.BuildTask;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.flat.FlatLayerInfo;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Stage-4A real-client fixture: one town, two simultaneous house sites, one
 * completed shared warehouse, two builders and one dedicated hauler.
 *
 * The isolated fixture prebuilds each house blueprint except two consecutive
 * low wall steps. Test input only places real target items into real warehouse
 * containers after both sites request them; NEW actors perform every active
 * placement, warehouse pickup and site-chest delivery.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class MultiSiteLogisticsSmoke {
    private static final int TICK_RATE = 80;
    private static final int STALL_TICKS = 1600;
    private static final int TOTAL_ACTIVE_STEPS = 4;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final boolean midStop = Boolean.getBoolean("civitas.multiMidStop");
    private final boolean carryStop = Boolean.getBoolean("civitas.multiCarryStop");
    private final String fourBMode = System.getProperty("civitas.fourBMode", "");
    private final boolean panelMode = "panel-list".equals(fourBMode);
    private volatile CompoundTag panel;
    private volatile boolean flippedPanel;
    private volatile boolean sawTransit;
    private boolean panelOpened;
    private final boolean mixedList = panelMode || "mixed-list".equals(fourBMode);
    private boolean awaitingList;
    private int mixedStage;
    private final boolean triple = Boolean.getBoolean("civitas.multiTriple");
    private final String noticeMode = System.getProperty("civitas.multiNotice", "");
    private final boolean listMode = "list".equals(noticeMode);
    private final List<String> supplyChat = new CopyOnWriteArrayList<>();
    private boolean queriedCargo;
    private boolean queriedEmpty;
    private final String gatherMode = System.getProperty("civitas.multiGather", "");
    private final String lumberFlowMode = System.getProperty("civitas.multiLumber", "");
    private final String mineFlowMode = System.getProperty("civitas.multiMine", "");
    private final boolean lumberCarryStop = "carry".equals(System.getProperty("civitas.multiLumberStop", ""));
    private final String world = "MultiAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private final Set<String> builderIds = new LinkedHashSet<>();
    private final List<NewTownLogistics.Event> events = new ArrayList<>();
    private final Map<String, Set<String>> placeActors = new LinkedHashMap<>();

    private boolean started;
    private volatile boolean finished;
    private long deadline;
    private int ticks;
    private int seenEvents;
    private long lastProgressTick;
    private String lastSignature = "";
    private int completeTick = -1;
    private int resumeCompleteTick = -1;
    private boolean initialSupplied;
    private boolean finalSupplied;
    private boolean resumeSupplied;
    private boolean carryMarkerSaved;
    private boolean fourBInitialSupplied;
    private boolean fourBFinalSupplied;
    private boolean fourBStarvationChecked;
    private boolean fourBUnreachableChecked;
    private boolean fourBCarrySealed;
    private boolean fourBCarryReturnChecked;
    private boolean fourBUnsealed;
    private boolean fourBPathCutPlaced;
    private boolean fourBPathHoldStarted;
    private boolean fourBPathRestored;
    private int fourBPathHoldStartTick = -1;
    private int fourBPathHoldPickups = -1;
    private boolean resumePathProbeVerified;
    private boolean tripleInitialSupplied;
    private boolean tripleCarrySaved;
    private boolean triplePartialReady;
    private int triplePartialTick = -1;
    private boolean tripleSecondSupplied;
    private boolean noticeCaptured;
    private int noticeHoldStartTick = -1;
    private boolean noticeSupplied;
    private final List<String> clientNotices = new CopyOnWriteArrayList<>();
    private final List<BlockPos> gatherSources = new ArrayList<>();
    private final List<NewTownLogistics.Event> gatherEvents = new ArrayList<>();
    private int seenGatherEvents;
    private boolean gatherHarvested;
    private boolean gatherSeenWorkerStock;
    private boolean gatherSeenChestStock;
    private int gatherNoticeTick = -1;
    private boolean gatherPlayerSupplied;
    private BlockState gatherTargetState1;
    private BlockState gatherTargetState2;
    private String lumberjackId = "";
    private BuildingInstance lumberCamp;
    private BlockPos lumberToolInputPos;
    private boolean lumberToolCraftedSeen;
    private Block lumberSourceBlock;
    private BlockPos lumberjackStart;
    private final List<BlockPos> lumberSources = new ArrayList<>();
    private boolean lumberjackMoved;
    private boolean lumberHoldingSeen;
    private boolean warehouseStockSeen;
    private boolean haulerCarrySeen;
    private boolean siteAChestStockSeen;
    private boolean siteBChestStockSeen;
    private boolean builderHandSeen;
    private long firstHarvestGameTick = -1L;
    private long firstWarehouseGameTick = -1L;
    private long firstHaulerGameTick = -1L;
    private long firstChestAGameTick = -1L;
    private long firstChestBGameTick = -1L;
    private long firstBuilderGameTick = -1L;
    private boolean lumberChainLogged;
    private boolean lumberCarryCheckpointSaved;
    private BlockPos lumberHarvestedPos;
    private BuildingInstance operationalMine;
    private String minerId = "";
    private BlockPos minerStart;
    private BlockPos mineToolDock;
    private final Map<BlockPos, BlockState> mineOriginalStone = new LinkedHashMap<>();
    private int mineStoneBefore;
    private boolean mineSawPickaxe;
    private boolean mineSawHoldingCobble;
    private boolean mineSawDeposit;
    private boolean mineSawHaulerPickup;
    private boolean mineSawHaulerCarry;
    private boolean mineSawWarehouse;
    private boolean mineSawSiteChest;
    private boolean mineSawBuilderHold;
    private boolean mineSupplyGiven;
    private boolean mineMissingChecked;
    private int mineMissingStartTick = -1;
    private int mineCraftedTick = -1;
    private int mineFirstHarvestTick = -1;
    private int mineHaulerTick = -1;
    private int mineChestTick = -1;
    private int mineBuilderTick = -1;
    private int mineWoodBefore;
    private int mineStickBefore;
    private int mineCobbleMined;
    private int mineCobblePlaced;
    private int minePickaxeDamage;
    private boolean minePickaxeCraftedOnce;
    private int minePeakLoad;
    private int mineStoneDestroyed;
    private int mineNoticesAtSupply = -1;
    private int mineShortageEventsAtSupply = -1;
    private final Map<BlockPos, BlockState> mineQuarryObserved = new LinkedHashMap<>();
    private int mineMinerReachChecks;
    private int mineHaulerPickupTick = -1;
    private int mineDepositTick = -1;
    private int mineHaulerWarehouseTick = -1;
    private boolean mineIngredientsSeen;
    private final Map<BlockPos, BlockState> mineControls = new LinkedHashMap<>();
    private final List<NewTownLogistics.Event> mineLegEvents = new ArrayList<>();

    private Town town;
    private BuildingInstance siteA;
    private BuildingInstance siteB;
    private BuildingInstance siteC;
    private BuildingInstance warehouse;
    private BlockPos siteAChest;
    private BlockPos siteBChest;
    private BlockPos siteCChest;
    private BlockPos targetA1;
    private BlockPos targetA2;
    private BlockPos targetB1;
    private BlockPos targetB2;
    private BlockPos targetC1;
    private BlockPos targetC2;
    private int firstIndexA = -1;
    private int secondIndexA = -1;
    private int firstIndexB = -1;
    private int secondIndexB = -1;
    private int firstIndexC = -1;
    private int secondIndexC = -1;
    private String targetItem = "";
    private Item targetItemObj;
    private String targetItemB = "";
    private Item targetItemBObj;
    private String haulerId = "";
    private long externalSupplied;
    private long externalSuppliedB;
    private String markerMode = "";
    private final List<BlockPos> unreachableBarrier = new ArrayList<>();
    private final Map<BlockPos, BlockState> sealedOriginals = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> pathBarrierOriginals = new LinkedHashMap<>();
    private long containerCacheTick = -1L;
    private List<Container> warehouseCache = List.of();

    public MultiSiteLogisticsSmoke() {
        if (run == null || (!"multi-site".equals(scenario) && !"multi-site-4b".equals(scenario))) {
            return;
        }
        if (!UUID.fromString(run).toString().equals(run)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
        deadline = System.nanoTime() + 360_000_000_000L;
    }

    private boolean fourB() {
        return "multi-site-4b".equals(scenario);
    }

    private boolean lumberFlow() {
        return "flow".equals(lumberFlowMode);
    }

    private boolean mineFlow() {
        return "flow".equals(mineFlowMode);
    }

    private boolean tripleMode() {
        return triple || siteC != null;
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
        if (panelMode && mc.screen instanceof com.civitas.client.TownScreen screen) {
            try {
                inspectPanel(screen);
            } catch (ReflectiveOperationException | AssertionError failure) {
                finish("FAIL panel " + failure);
                return;
            }
        }
        if (!started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings,
                    new WorldOptions(42L, false, false), access -> {
                        var dimensions = access.registryOrThrow(Registries.WORLD_PRESET)
                                .getOrThrow(WorldPresets.FLAT).createWorldDimensions();
                        if (!mineFlow() && !lumberFlow()) return dimensions;
                        var flat = new FlatLevelGeneratorSettings(java.util.Optional.empty(),
                                access.registryOrThrow(Registries.BIOME).getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS),
                                List.of());
                        flat.getLayersInfo().add(new FlatLayerInfo(1, Blocks.BEDROCK));
                        flat.getLayersInfo().add(new FlatLayerInfo(64, Blocks.STONE));
                        flat.getLayersInfo().add(new FlatLayerInfo(1, Blocks.GRASS_BLOCK));
                        flat.updateLayers();
                        return dimensions.replaceOverworldGenerator(access, new FlatLevelSource(flat));
                    }, title);
        }
    }

    private void inspectPanel(com.civitas.client.TownScreen screen) throws ReflectiveOperationException {
        var tab = screen.getClass().getDeclaredField("tab");
        tab.setAccessible(true);
        if (tab.getInt(screen) != 6) {
            press(screen, "补货");
            return;
        }
        var field = screen.getClass().getDeclaredField("supplyReply");
        field.setAccessible(true);
        CompoundTag reply = (CompoundTag) field.get(screen);
        if (reply == null || reply.equals(panel)) return;
        check(reply.contains("supplies"), "mayor denied");
        var groups = reply.getList("supplies", 10);
        if (groups.size() == 2 && !flippedPanel) {
            press(screen, "下一页");
            flippedPanel = true;
        }
        for (var entry : groups) {
            if (((CompoundTag) entry).getInt("transit") > 0) sawTransit = true;
        }
        note("CLIENT PANEL " + reply);
        panel = reply;
    }

    private static void press(com.civitas.client.TownScreen screen, String label) {
        for (var child : screen.children()) {
            if (child instanceof net.minecraft.client.gui.components.Button button && button.active
                    && label.equals(button.getMessage().getString())) {
                button.onPress();
                return;
            }
        }
        throw new AssertionError("missing button " + label);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        String text = event.getMessage().getString();
        if ((listMode || mixedList) && text.contains("[工地补给]")) {
            supplyChat.add(text);
            note("CLIENT SUPPLY " + text);
        }
        if (text.contains("镇长补给请求")) {
            clientNotices.add(text);
            note("CLIENT CHAT " + text);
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
            if (resume != null) {
                if (ticks == 1) {
                    restoreFromMarker(level);
                    verifyResumeStart(level);
                    server.tickRateManager().setTickRate(TICK_RATE);
                    lastProgressTick = ticks;
                    lastSignature = stateSignature(level);
                    return;
                }
                monitorResume(level, server);
                return;
            }
            if (ticks < 20) {
                return;
            }
            if (ticks == 20) {
                setup(level, server, player);
                return;
            }
            if (mineFlow()) {
                monitorMineFlow(level, server);
            } else if (!lumberFlowMode.isBlank()) {
                monitorLumberFlow(level, server);
            } else if (!gatherMode.isBlank()) {
                monitorGather(level, server);
            } else if (triple) {
                monitorTriple(level, server);
            } else if (!noticeMode.isBlank() && !listMode) {
                monitorNotice(level, server);
            } else if (fourB()) {
                monitorFourB(level, server);
            } else {
                monitorFresh(level, server);
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("Multi-site fixture failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void setup(ServerLevel level, MinecraftServer server, ServerPlayer player) {
        // Keep the warehouse corner that reproduced a finished path without actual reach.
        BlockPos center = foundingCenter(level, lumberFlow() ? new BlockPos(4, 2, -2) : player.blockPosition());
        check(center != null, "no flat founding center");
        Direction facing = player.getDirection();
        BlockPos click = center.relative(facing.getOpposite(), 8);
        player.teleportTo(click.getX() + 0.5D,
                TownStructures.terrainTop(level, click.getX(), click.getZ()) + 1.0D,
                click.getZ() + 0.5D);
        check(TownManager.foundTown(player, player.blockPosition(), "MultiSiteSmoke", "medieval_oak"),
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
        if (!lumberFlowMode.isBlank() && !lumberFlow()) {
            throw new AssertionError("unknown multiLumber mode: " + lumberFlowMode);
        }
        if (!mineFlowMode.isBlank() && !mineFlow()) {
            throw new AssertionError("unknown multiMine mode: " + mineFlowMode);
        }
        check(!(lumberFlow() && !gatherMode.isBlank()), "lumber flow cannot combine with gather mode");
        check(!(mineFlow() && (lumberFlow() || !gatherMode.isBlank() || !noticeMode.isBlank()
                        || triple || midStop || carryStop || fourB())),
                "mine flow must not combine with other fixture modes");
        check(!lumberFlow() || (noticeMode.isBlank() && !triple && !midStop && !carryStop),
                "lumber flow must not combine with notice/triple/restart stop modes");
        check(!lumberCarryStop || lumberFlow(), "multiLumberStop=carry requires multiLumber=flow");
        if (!gatherMode.isBlank()) {
            setupGatherFixture(level, server, player);
            return;
        }

        BuildingType warehouseType = CivitasData.resolveBuilding(town, "warehouse");
        check(warehouseType != null, "warehouse blueprint missing");
        int[] wsize = warehouseType.rotateSize(0);
        int wx = town.center.getX() - wsize[0] / 2;
        int wz = town.center.getZ() + 24;
        int wy = TownStructures.medianTerrain(level, wx, wz, wx + wsize[0] - 1, wz + wsize[1] - 1);
        warehouse = new BuildingInstance(UUID.randomUUID(), warehouseType.id(), wx, wy, wz, 0,
                BuildingStatus.COMPLETE);
        warehouse.level = 1;
        warehouse.totalSteps = warehouseType.buildSteps(1).size();
        warehouse.placedSteps = warehouse.totalSteps;
        warehouse.createdTick = level.getGameTime();
        warehouse.landPaid = true;
        town.buildings.put(warehouse.id, warehouse);
        TownStructures.placeInstant(level, warehouse);
        check(warehouse.status == BuildingStatus.COMPLETE, "warehouse fixture did not complete");
        check(!TownStorage.warehouseContainers(level, town).isEmpty(), "real shared warehouse has no containers");

        if (mineFlow()) {
            setupMineFixture(level, server, player, warehouseType);
            return;
        }

        if (lumberFlow()) {
            Container toolDock = lumberToolContainer(level);
            check(toolDock != null, "warehouse has no real tool-material dock container");
            check(TownStorage.insert(List.of(toolDock), new ItemStack(Items.OAK_PLANKS, 3)) == 0
                            && TownStorage.insert(List.of(toolDock), new ItemStack(Items.STICK, 2)) == 0,
                    "could not stage real wooden axe ingredients in the warehouse dock");
            lumberToolInputPos = ((BlockEntity) toolDock).getBlockPos().immutable();
            BuildingType campType = CivitasData.resolveBuilding(town, "lumber_camp");
            check(campType != null, "lumber_camp blueprint missing");
            int[] csize = campType.rotateSize(0);
            int lx = town.center.getX() - csize[0] / 2;
            int lz = town.center.getZ() + 56;
            int ly = TownStructures.medianTerrain(level, lx, lz, lx + csize[0] - 1, lz + csize[1] - 1);
            level.getChunkAt(new BlockPos(lx, ly, lz));
            level.getChunkAt(new BlockPos(lx + csize[0] - 1, ly, lz + csize[1] - 1));
            lumberCamp = new BuildingInstance(UUID.randomUUID(), campType.id(), lx, ly, lz, 0,
                    BuildingStatus.COMPLETE);
            lumberCamp.level = 1;
            lumberCamp.totalSteps = campType.buildSteps(1).size();
            lumberCamp.placedSteps = lumberCamp.totalSteps;
            lumberCamp.createdTick = level.getGameTime();
            lumberCamp.landPaid = true;
            town.buildings.put(lumberCamp.id, lumberCamp);
            TownStructures.placeInstant(level, lumberCamp);
            check(lumberCamp.status == BuildingStatus.COMPLETE, "lumber camp fixture did not complete");
            check(town.lumberCamp() != null && town.lumberCamp().id.equals(lumberCamp.id),
                    "completed lumber camp was not indexed as the town lumber camp");
            check(lumberCamp.isOperational() && town.jobSlots("civitas:lumberjack") > 0,
                    "lumber camp fixture has no legitimate lumberjack slot");
        }

        if (triple) {
            BuildingType roleHutType = CivitasData.resolveBuilding(town, "builder_hut");
            check(roleHutType != null, "builder_hut blueprint missing for triple role-slot fixture");
            int[] hutSize = roleHutType.rotateSize(0);
            int hutX = town.center.getX() - hutSize[0] / 2;
            int hutZ = town.center.getZ() - 64;
            int hutY = TownStructures.medianTerrain(level, hutX, hutZ,
                    hutX + hutSize[0] - 1, hutZ + hutSize[1] - 1);
            BuildingInstance roleHut = new BuildingInstance(UUID.randomUUID(), roleHutType.id(),
                    hutX, hutY, hutZ, 0, BuildingStatus.COMPLETE);
            roleHut.level = 4;
            roleHut.totalSteps = roleHutType.buildSteps(roleHut.level).size();
            roleHut.placedSteps = roleHut.totalSteps;
            roleHut.createdTick = level.getGameTime();
            roleHut.landPaid = true;
            town.buildings.put(roleHut.id, roleHut);
            TownStructures.placeInstant(level, roleHut);
            check(roleHut.status == BuildingStatus.COMPLETE, "triple role-slot builder hut did not complete");
            check(town.jobSlots("civitas:builder") > town.workers("civitas:builder"),
                    "triple builder role-slot fixture has no free legitimate builder slot");
            note("MULTISITE TRIPLE role-slot fixture builderHut=" + roleHut.id + " level=" + roleHut.level
                    + " jobSlots=" + town.jobSlots("civitas:builder")
                    + " workers=" + town.workers("civitas:builder"));
        }

        BuildingType houseType = CivitasData.resolveBuilding(town, "house");
        check(houseType != null, "house blueprint missing");
        List<BuildingType.BuildStep> houseSteps = houseType.buildSteps(1);
        int[] pairA = chooseTargetPair(houseType, houseSteps, null);
        check(pairA != null && pairA[1] == pairA[0] + 1, "house target pair is not consecutive");
        String pairAItem = houseSteps.get(pairA[0]).requiredItem();
        int[] pairB = fourB() ? chooseTargetPair(houseType, houseSteps, pairAItem) : pairA;
        check(pairB != null && pairB[1] == pairB[0] + 1, "site B target pair is not consecutive");
        int az = Math.floorDiv(town.center.getZ() - 20, 16) * 16 + 3;
        int ax = Math.floorDiv(town.center.getX() - 32, 16) * 16 + 3;
        int bx = Math.floorDiv(town.center.getX() + 20, 16) * 16 + 3;
        int bz = az;
        siteA = createActiveSite(level, houseType, houseSteps, pairA, ax, az, level.getGameTime() + 1);
        siteB = createActiveSite(level, houseType, houseSteps, pairB, bx, bz, level.getGameTime() + 2);
        int cx = (ax + bx) / 2;
        siteC = triple ? createActiveSite(level, houseType, houseSteps, pairA, cx, az, level.getGameTime() + 3) : null;
        siteAChest = placeSiteChest(level, siteA);
        siteBChest = placeSiteChest(level, siteB);
        siteCChest = triple ? placeSiteChest(level, siteC) : null;
        firstIndexA = pairA[0];
        secondIndexA = pairA[1];
        firstIndexB = pairB[0];
        secondIndexB = pairB[1];
        firstIndexC = pairA[0];
        secondIndexC = pairA[1];
        targetA1 = targetAt(siteA, houseSteps, firstIndexA).pos().immutable();
        targetA2 = targetAt(siteA, houseSteps, secondIndexA).pos().immutable();
        targetB1 = targetAt(siteB, houseSteps, firstIndexB).pos().immutable();
        targetB2 = targetAt(siteB, houseSteps, secondIndexB).pos().immutable();
        targetC1 = triple ? targetAt(siteC, houseSteps, firstIndexC).pos().immutable() : null;
        targetC2 = triple ? targetAt(siteC, houseSteps, secondIndexC).pos().immutable() : null;
        targetItem = targetAt(siteA, houseSteps, firstIndexA).itemId();
        targetItemObj = itemOrNull(targetItem);
        targetItemB = targetAt(siteB, houseSteps, firstIndexB).itemId();
        targetItemBObj = itemOrNull(targetItemB);
        check(targetItemObj != null && targetItemBObj != null
                        && targetItemObj != net.minecraft.world.item.Items.AIR
                        && targetItemBObj != net.minecraft.world.item.Items.AIR,
                "invalid target items: " + targetItem + " / " + targetItemB);
        check(targetItem.equals(targetAt(siteA, houseSteps, secondIndexA).itemId())
                        && targetItemB.equals(targetAt(siteB, houseSteps, secondIndexB).itemId()),
                "within-site active pairs do not share one material");
        check(fourB() ? !targetItem.equals(targetItemB) : targetItem.equals(targetItemB),
                "unexpected material relation between the two sites: " + targetItem + " / " + targetItemB);
        check(triple ? targetItem.equals(targetAt(siteC, houseSteps, firstIndexC).itemId())
                        && targetItem.equals(targetAt(siteC, houseSteps, secondIndexC).itemId()) : true,
                "triple site C does not use the same active material as A/B");
        check(level.getBlockState(targetA1).isAir() && level.getBlockState(targetA2).isAir()
                        && level.getBlockState(targetB1).isAir() && level.getBlockState(targetB2).isAir()
                        && (!triple || (level.getBlockState(targetC1).isAir() && level.getBlockState(targetC2).isAir())),
                "active target cells were not left for NEW builders");
        check(missingBlueprintSteps(level, siteA) == 2 && missingBlueprintSteps(level, siteB) == 2
                        && (!triple || missingBlueprintSteps(level, siteC) == 2),
                "fixture must leave exactly two active steps per site");
        check(TownStorage.countSite(level, siteA, targetItem) == 0
                        && TownStorage.countSite(level, siteB, targetItemB) == 0
                        && (!triple || TownStorage.countSite(level, siteC, targetItem) == 0),
                "site chests started with target material");
        check(warehouseItemCount(level, targetItem) == 0 && warehouseItemCount(level, targetItemB) == 0
                        && citizenItemTotal(level, targetItem) == 0 && citizenItemTotal(level, targetItemB) == 0,
                "target material leaked before player supply");
        if (listMode) check(carryStop, "list scenario requires multiCarryStop");
        if (!listMode && !noticeMode.isBlank() && !"available".equals(noticeMode) && !"missing".equals(noticeMode)) {
            throw new AssertionError("unknown notice mode: " + noticeMode);
        }
        if ("available".equals(noticeMode)) {
            Container siteChest = TownStorage.containerAt(level, siteAChest);
            check(siteChest != null, "notice available fixture site A chest missing");
            int left = TownStorage.insert(List.of(siteChest), new ItemStack(targetItemObj, 2));
            check(left == 0, "notice available fixture could not stage site chest: " + left);
            siteChest.setChanged();
            externalSupplied += 2;
            note("MULTISITE NOTICE fixture-stock source=siteA chest count=2 totalA=" + externalSupplied);
            supplyWarehouse(level, 2, "notice available shared stock");
            note("MULTISITE NOTICE available fixture prefilled siteAChest=2 warehouse=2 total=4"
                    + " before first NEW request");
        }

        if (triple) {
            check(TownManager.debugSpawnCitizen(player, town, "civitas:builder"),
                    "could not spawn third real builder for triple fixture");
        }
        if (lumberFlow()) {
            check(TownManager.debugSpawnCitizen(player, town, "civitas:lumberjack"),
                    "could not spawn legitimate lumberjack");
        }
        List<CitizenEntity> people = citizens(level);
        int expectedPeople = (triple || lumberFlow()) ? 4 : 3;
        check(people.size() == expectedPeople, "expected " + (lumberFlow() ? "2 builders + 1 hauler + 1 lumberjack"
                        : triple ? "3 builders + 1 hauler" : "2 builders + 1 hauler") + ", got " + people.size());
        for (CitizenEntity citizen : people) {
            String job = citizen.jobId() == null ? "" : citizen.jobId();
            if (job.contains("builder")) {
                builderIds.add(citizen.getStringUUID());
            } else if (job.contains("hauler")) {
                check(haulerId.isBlank(), "multiple dedicated haulers in fixture");
                haulerId = citizen.getStringUUID();
            } else if (job.contains("lumberjack")) {
                check(lumberFlow(), "unexpected lumberjack in non-lumber fixture");
                check(lumberjackId.isBlank(), "multiple dedicated lumberjacks in fixture");
                lumberjackId = citizen.getStringUUID();
            }
            check(citizen.countItem(targetItem) == 0 && citizen.countItem(targetItemB) == 0,
                    "citizen spawned with target material: " + citizen.citizenName());
        }
        check(builderIds.size() == (triple ? 3 : 2) && !haulerId.isBlank(),
                "missing builders or one hauler: builders=" + builderIds.size());
        if (lumberFlow()) {
            check(!lumberjackId.isBlank(), "legitimate lumberjack missing");
            check(town.workers("civitas:lumberjack") == 1, "expected exactly one town lumberjack, got "
                    + town.workers("civitas:lumberjack"));
            CitizenEntity lumberjack = findCitizen(level, lumberjackId);
            check(lumberjack != null && "civitas:lumberjack".equals(lumberjack.jobId()),
                    "spawned lumberjack has wrong identity/job");
            lumberjackStart = lumberjack.blockPosition().immutable();
        }
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "isolated world did not use default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "NEW runtime not driving isolated world");
        for (CitizenEntity citizen : people) {
            check(!citizen.civitasLegacyGoalScheduled(), "legacy goal scheduled for " + citizen.citizenName());
        }
        if (lumberFlow()) {
            placeLumberFlowSources(level);
        }
        if (fourB() && "path-before".equals(fourBMode)) {
            placePathCut(level, siteAChest);
        }
        note("MULTISITE setup world=" + world + " town=" + town.name + " townId=" + town.id
                + " siteA=" + siteA.id + " siteB=" + siteB.id
                + (triple ? " siteC=" + siteC.id : "") + " warehouse=" + warehouse.id
                + " warehouseContainers=" + TownStorage.warehouseContainers(level, town).size()
                + " totalStepsA=" + siteA.totalSteps + " totalStepsB=" + siteB.totalSteps
                + " firstIndexA=" + firstIndexA + " secondIndexA=" + secondIndexA
                + " firstIndexB=" + firstIndexB + " secondIndexB=" + secondIndexB
                + " targetItemA=" + targetItem + " targetItemB=" + targetItemB
                + " targetA=" + shortPos(targetA1) + "/" + shortPos(targetA2)
                + " targetB=" + shortPos(targetB1) + "/" + shortPos(targetB2)
                + " chestA=" + shortPos(siteAChest) + " chestB=" + shortPos(siteBChest)
                + " builders=" + builderNames(level) + " hauler=" + citizenLabel(level, haulerId)
                + " externalSupplied=0 mode=" + (lumberFlow() ? "lumber-" + lumberFlowMode
                        : triple ? "triple"
                        : !noticeMode.isBlank() ? "notice-" + noticeMode
                        : fourB() ? "4b-" + fourBMode
                        : carryStop ? "carry-stop" : midStop ? "mid-stop" : "complete"));
        if (lumberFlow()) {
            note("MULTISITE LUMBER setup camp=" + lumberCamp.id + " campLevel=" + lumberCamp.level
                    + " jobSlots=" + town.jobSlots("civitas:lumberjack")
                    + " lumberjack=" + citizenLabel(level, lumberjackId)
                    + " lumberjackStart=" + shortPos(lumberjackStart)
                    + " sourceBlock=" + targetItem + " sources=" + lumberSources
                    + " initialWarehouse=" + warehouseTargetCount(level)
                    + " initialChestA=" + siteAChestCount(level)
                    + " initialChestB=" + siteBChestCount(level)
                    + " initialCitizens=" + citizenTargetTotal(level)
                    + " toolFixture=oak_planks*3+stick*2@" + shortPos(lumberToolInputPos)
                    + " externalSupplyAllowed=false");
        }
        if (triple) {
            note("MULTISITE TRIPLE setup totalSteps=" + siteA.totalSteps + "/" + siteB.totalSteps + "/" + siteC.totalSteps
                    + " prebuiltPerSite=" + (siteA.totalSteps - 2)
                    + " activePerSite=2 firstIndex=" + firstIndexA + "/" + firstIndexB + "/" + firstIndexC
                    + " targetItem=" + targetItem + " targetC=" + shortPos(targetC1) + "/" + shortPos(targetC2)
                    + " chestC=" + shortPos(siteCChest) + " builders=3 spawnedThirdVia=TownManager.debugSpawnCitizen");
        }
        if (fourB() && "unreachable".equals(fourBMode)) {
            sealSiteChest(level, siteAChest);
            note("MULTISITE 4B sealed siteA chest=" + shortPos(siteAChest)
                    + " barrierBlocks=" + unreachableBarrier.size());
        }
        server.tickRateManager().setTickRate(TICK_RATE);
        lastProgressTick = ticks;
        lastSignature = stateSignature(level);
    }

    private void placeLumberFlowSources(ServerLevel level) {
        check(targetItem.equals(targetItemB), "lumber flow requires one shared target log; got "
                + targetItem + " / " + targetItemB);
        check(targetItem.endsWith("_log") || targetItem.endsWith("_stem"),
                "lumber flow target is not a raw log/stem: " + targetItem);
        ResourceLocation id = ResourceLocation.tryParse(targetItem);
        Block block = id == null ? Blocks.AIR : BuiltInRegistries.BLOCK.get(id);
        check(block != Blocks.AIR && block.defaultBlockState().is(net.minecraft.tags.BlockTags.LOGS),
                "lumber flow target block is not a real log block: " + targetItem);
        check(warehouseTargetCount(level) == 0 && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                        && citizenTargetTotal(level) == 0,
                "lumber flow target material started nonzero: warehouse=" + warehouseTargetCount(level)
                        + " chestA=" + siteAChestCount(level) + " chestB=" + siteBChestCount(level)
                        + " carried=" + citizenTargetTotal(level));
        lumberSourceBlock = block;
        // Compact 2x2 real source stand east-south of the town center, clear of
        // the warehouse/site travel corridor and far enough from the standard
        // 4..9 block spawn ring that the worker must really walk.
        int baseX = town.center.getX() + 12;
        int baseZ = town.center.getZ() + 12;
        int[][] offsets = {{0, 0}, {1, 0}, {0, 1}, {1, 1}};
        for (int i = 0; i < TOTAL_ACTIVE_STEPS; i++) {
            int x = baseX + offsets[i][0];
            int z = baseZ + offsets[i][1];
            int ground = TownStructures.terrainTop(level, x, z);
            BlockPos pos = new BlockPos(x, ground + 1, z);
            check(!insideAnyBuilding(pos) && !insideAnyBuilding(pos.below()),
                    "lumber flow source overlaps a town building: " + shortPos(pos));
            level.setBlock(pos.below(), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
            level.setBlock(pos, block.defaultBlockState(), 3);
            check(level.getBlockState(pos).is(block),
                    "could not place real lumber source at " + shortPos(pos));
            lumberSources.add(pos.immutable());
        }
        check(lumberSourceRemaining(level) == lumberSources.size(),
                "lumber sources did not all place: " + lumberSourceRemaining(level) + "/" + lumberSources.size());
        note("MULTISITE LUMBER real sources=" + lumberSources + " item=" + targetItem
                + " count=" + lumberSources.size() + " initialWarehouse=0 initialChests=0 initialCarried=0");
    }

    /**
     * Round-61 mine-to-site fixture. It prebuilds one warehouse and one
     * operational mine on 64 layers of generated stone, then
     * leaves two active cobblestone steps per house_double worksite for NEW
     * builders. No cobblestone or pickaxe/tool material starts in any world
     * inventory. The test side only supplies the requested real planks/sticks
     * once the miner has been observed waiting without them.
     */
    private void setupMineFixture(ServerLevel level, MinecraftServer server, ServerPlayer player,
                                  BuildingType warehouseType) {
        BuildingType mineType = CivitasData.resolveBuilding(town, "mine");
        check(mineType != null, "mine blueprint missing");
        int[] msize = mineType.rotateSize(0);
        int mx = town.center.getX() - msize[0] / 2;
        int mz = town.center.getZ() + 56;
        int my = TownStructures.medianTerrain(level, mx, mz, mx + msize[0] - 1, mz + msize[1] - 1);
        level.getChunkAt(new BlockPos(mx, my, mz));
        level.getChunkAt(new BlockPos(mx + msize[0] - 1, my, mz + msize[1] - 1));
        operationalMine = new BuildingInstance(UUID.randomUUID(), mineType.id(), mx, my, mz, 0,
                BuildingStatus.COMPLETE);
        operationalMine.level = 1;
        operationalMine.totalSteps = mineType.buildSteps(1).size();
        operationalMine.placedSteps = operationalMine.totalSteps;
        operationalMine.createdTick = level.getGameTime();
        operationalMine.landPaid = true;
        operationalMine.blueprintVersion = mineType.blueprintVersion();
        town.buildings.put(operationalMine.id, operationalMine);
        TownStructures.placeInstant(level, operationalMine);
        check(operationalMine.status == BuildingStatus.COMPLETE, "mine fixture did not complete");
        check(town.mine() != null && town.mine().id.equals(operationalMine.id),
                "completed mine was not indexed as the town mine");
        check(operationalMine.isOperational() && town.jobSlots("civitas:miner") > 0,
                "mine fixture has no legitimate miner slot");
        check(!TownStorage.containersFor(level, operationalMine).isEmpty(),
                "mine fixture has no real production container");
        TownStructures.prepareMine(level, town, operationalMine);
        BlockPos surface = TownStructures.worldPos(operationalMine, 6, 0, 7);
        check(surface.getY() == level.getMinBuildHeight() + 65
                && level.getBlockState(surface.below(65)).is(Blocks.BEDROCK), "wrong mine world depth");
        for (int depth = 1; depth <= 64; depth++) {
            check(level.getBlockState(surface.below(depth)).is(Blocks.STONE), "missing natural stone " + depth);
        }
        note("MINE-FLOW seed=42 bedrock=1 stone=64 grass=1 surface=" + surface);
        for (int[] cell : new int[][]{{6,-1,6},{6,-1,5},{6,-2,5},{6,-1,4}}) {
            BlockPos pos = TownStructures.worldPos(operationalMine, cell[0], cell[1], cell[2]);
            check(level.getBlockState(pos).is(Blocks.STONE), "expected generated stone " + pos);
            mineOriginalStone.put(pos, level.getBlockState(pos));
        }
        mineStoneBefore = mineOriginalStone.size();
        for (int x = 2; x <= 8; x++) for (int z = 2; z <= 8; z++) {
            for (int y = -3; y <= 4; y++) {
                BlockPos pos = TownStructures.worldPos(operationalMine, x, y, z);
                mineQuarryObserved.put(pos, level.getBlockState(pos));
            }
        }
        for (int[] cell : new int[][]{{5,-1,5},{6,-1,9},{5,1,-3}}) {
            BlockPos pos = TownStructures.worldPos(operationalMine, cell[0], cell[1], cell[2]);
            if (cell[1] > 0) level.setBlock(pos, Blocks.STONE.defaultBlockState(), 3);
            check(level.getBlockState(pos).is(Blocks.STONE), "missing control " + pos);
            mineControls.put(pos, level.getBlockState(pos));
            mineQuarryObserved.put(pos, level.getBlockState(pos));
        }
        check(TownStructures.nextMineStep(level, town, operationalMine) != null, "no shaft entrance");
        note("MINE-FLOW shaft seam=" + mineOriginalStone.keySet() + " controls=" + mineControls);
        // A mine's own cobblestone is its buried layer-0 foundation. Use a
        // normal above-ground house blueprint for the two active cobblestone
        // placements, while the operational mine remains the real stone
        // source. The two missing steps need not be adjacent: the built prefix
        // advances over the prebuilt middle steps and exposes the second one.
        BuildingType siteType = CivitasData.resolveBuilding(town, "house_double");
        check(siteType != null, "house_double blueprint missing for mine-flow sites");
        List<BuildingType.BuildStep> steps = siteType.buildSteps(1);
        int[] pairA = chooseCobblePair(steps, null);
        check(pairA != null && pairA[0] < pairA[1], "house_double blueprint has no two accessible cobblestone steps");
        int az = Math.floorDiv(town.center.getZ() - 20, 16) * 16 + 3;
        int ax = Math.floorDiv(town.center.getX() - 32, 16) * 16 + 3;
        int bx = Math.floorDiv(town.center.getX() + 20, 16) * 16 + 3;
        int bz = az;
        siteA = createActiveSite(level, siteType, steps, pairA, ax, az, level.getGameTime() + 1);
        siteB = createActiveSite(level, siteType, steps, pairA, bx, bz, level.getGameTime() + 2);
        siteAChest = placeSiteChest(level, siteA);
        siteBChest = placeSiteChest(level, siteB);
        firstIndexA = pairA[0];
        secondIndexA = pairA[1];
        firstIndexB = pairA[0];
        secondIndexB = pairA[1];
        targetA1 = targetAt(siteA, steps, firstIndexA).pos().immutable();
        targetA2 = targetAt(siteA, steps, secondIndexA).pos().immutable();
        targetB1 = targetAt(siteB, steps, firstIndexB).pos().immutable();
        targetB2 = targetAt(siteB, steps, secondIndexB).pos().immutable();
        targetItem = targetAt(siteA, steps, firstIndexA).itemId();
        targetItemObj = itemOrNull(targetItem);
        targetItemB = targetItem;
        targetItemBObj = targetItemObj;
        check("minecraft:cobblestone".equals(targetItem), "mine active pair is not cobblestone: " + targetItem);
        check(level.getBlockState(targetA1).isAir() && level.getBlockState(targetA2).isAir()
                        && level.getBlockState(targetB1).isAir() && level.getBlockState(targetB2).isAir(),
                "mine-flow active house targets were not left open for NEW builders");
        check(missingBlueprintSteps(level, siteA) == 2 && missingBlueprintSteps(level, siteB) == 2,
                "mine fixture must leave exactly two active steps per site");
        check(warehouseItemCount(level, "minecraft:cobblestone") == 0
                        && TownStorage.countSite(level, siteA, targetItem) == 0
                        && TownStorage.countSite(level, siteB, targetItem) == 0
                        && citizenItemTotal(level, targetItem) == 0
                        && TownStorage.count(TownStorage.containersFor(level, operationalMine), targetItem) == 0
                        && TownStorage.count(warehouseContainers(level), "minecraft:wooden_pickaxe") == 0
                        && citizenItemTotal(level, "minecraft:wooden_pickaxe") == 0,
                "mine fixture started with cobblestone or pickaxe stock");
        check(TownManager.debugSpawnCitizen(player, town, "civitas:miner"),
                "could not spawn legitimate miner");
        List<CitizenEntity> people = citizens(level);
        check(people.size() == 4, "expected 2 builders + 1 hauler + 1 miner, got " + people.size());
        for (CitizenEntity citizen : people) {
            String job = citizen.jobId() == null ? "" : citizen.jobId();
            if (job.contains("builder")) {
                builderIds.add(citizen.getStringUUID());
            } else if (job.contains("hauler")) {
                haulerId = citizen.getStringUUID();
            } else if (job.contains("miner")) {
                minerId = citizen.getStringUUID();
                minerStart = citizen.blockPosition().immutable();
            }
        }
        check(builderIds.size() == 2 && !haulerId.isBlank() && !minerId.isBlank(),
                "mine fixture roles incomplete: builders=" + builderIds.size());
        check(town.workers("civitas:miner") == 1, "expected exactly one real town miner");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "isolated mine world did not use default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "NEW runtime not driving isolated mine world");
        for (CitizenEntity citizen : people) {
            check(!citizen.civitasLegacyGoalScheduled(), "legacy goal scheduled for " + citizen.citizenName());
        }
        // Deliberately leave the shared warehouse without planks/sticks and
        // record the miner's wait before the test side simulates mayor supply.
        mineWoodBefore = TownStorage.count(warehouseContainers(level), "minecraft:oak_planks");
        mineStickBefore = TownStorage.count(warehouseContainers(level), "minecraft:stick");
        note("MINE-FLOW setup world=" + world + " town=" + town.id + " mine=" + operationalMine.id
                + " siteBlueprint=" + siteType.id()
                + " sites=" + siteA.id + "/" + siteB.id + " totalSteps=" + steps.size() + "/" + steps.size()
                + " prebuiltPerSite=" + (steps.size() - 2) + " activePerSite=2 pair=" + pairA[0] + "," + pairA[1]
                + " targetItem=" + targetItem + " targetA=" + shortPos(targetA1) + "/" + shortPos(targetA2)
                + " targetB=" + shortPos(targetB1) + "/" + shortPos(targetB2)
                + " chestA=" + shortPos(siteAChest) + " chestB=" + shortPos(siteBChest)
                + " builders=" + builderNames(level) + " hauler=" + citizenLabel(level, haulerId)
                + " miner=" + citizenLabel(level, minerId) + " minerStart=" + shortPos(minerStart)
                + " initialWarehouse=" + warehouseItemCount(level, "minecraft:cobblestone")
                + " initialMineBox=" + TownStorage.count(TownStorage.containersFor(level, operationalMine), targetItem)
                + " initialChestA=" + siteAChestCount(level) + " initialChestB=" + siteBChestCount(level)
                + " initialCitizenCobble=" + citizenItemTotal(level, "minecraft:cobblestone")
                + " initialTool=0 initialPlanks=" + mineWoodBefore + " initialSticks=" + mineStickBefore
                + " externalCobbleAllowed=false mode=NEW");
        server.tickRateManager().setTickRate(TICK_RATE);
        lastProgressTick = ticks;
        lastSignature = stateSignature(level);
    }

    private static int[] chooseCobblePair(List<BuildingType.BuildStep> steps, String excluded) {
        int first = -1;
        for (int i = 0; i + 1 < steps.size(); i++) {
            BuildingType.BuildStep a = steps.get(i);
            if (a.requiredItem() != null && "minecraft:cobblestone".equals(a.requiredItem())
                    && (excluded == null || !excluded.equals(a.requiredItem()))
                    && !a.door() && a.y() >= 1) {
                if (first < 0) {
                    first = i;
                } else if (a.x() != steps.get(first).x() || a.y() != steps.get(first).y()
                        || a.z() != steps.get(first).z()) {
                    return new int[]{first, i};
                }
            }
        }
        return null;
    }

    private boolean insideAnyBuilding(BlockPos pos) {
        if (town == null || pos == null) {
            return false;
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building != null && building.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    private int lumberSourceRemaining(ServerLevel level) {
        if (level == null || lumberSourceBlock == null) {
            return lumberSources.size();
        }
        int remaining = 0;
        for (BlockPos pos : lumberSources) {
            if (level.getBlockState(pos).is(lumberSourceBlock)) {
                remaining++;
            }
        }
        return remaining;
    }

    private int lumberDropCount(ServerLevel level) {
        if (town == null || targetItemObj == null) {
            return 0;
        }
        AABB box = new AABB(town.center).inflate(96.0D, 48.0D, 96.0D);
        int total = 0;
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (drop.getItem().is(targetItemObj)) {
                total += drop.getItem().getCount();
            }
        }
        return total;
    }

    private void monitorLumberFlow(ServerLevel level, MinecraftServer server) {
        pollEvents(level);
        updateProgress(level);
        CitizenEntity lumberjack = findCitizen(level, lumberjackId);
        check(lumberjack != null && "civitas:lumberjack".equals(lumberjack.jobId()),
                "legitimate lumberjack missing or job changed");
        check(lumberCamp != null && town.lumberCamp() != null && town.lumberCamp().isOperational(),
                "lumber camp stopped operating during production");
        check(town.jobSlots("civitas:lumberjack") > 0, "lumberjack job slot disappeared");
        if (!lumberjack.blockPosition().equals(lumberjackStart)) {
            lumberjackMoved = true;
        }
        int remaining = lumberSourceRemaining(level);
        if (remaining < lumberSources.size() && firstHarvestGameTick < 0) {
            firstHarvestGameTick = level.getGameTime();
            note("LUMBER-FLOW source harvested gameTick=" + firstHarvestGameTick + " remaining=" + remaining
                    + "/" + lumberSources.size() + " worker=" + shortPos(lumberjack.blockPosition())
                    + " moved=" + lumberjackMoved);
        }
        int workerLogs = lumberjack.countItem(targetItem);
        if (!lumberToolCraftedSeen && lumberjack.getMainHandItem().is(Items.WOODEN_AXE)) {
            lumberToolCraftedSeen = true;
            note("LUMBER-FLOW lumberjack holds real wooden_axe gameTick=" + level.getGameTime()
                    + " worker=" + shortPos(lumberjack.blockPosition())
                    + " damage=" + lumberjack.getMainHandItem().getDamageValue()
                    + " toolInputRemaining=" + TownStorage.count(warehouseContainers(level), "minecraft:oak_planks")
                    + "/" + TownStorage.count(warehouseContainers(level), "minecraft:stick"));
        }
        if (workerLogs > 0) {
            if (!lumberHoldingSeen) {
                note("LUMBER-FLOW lumberjack holding item=" + targetItem + " count=" + workerLogs
                        + " gameTick=" + level.getGameTime() + " worker=" + shortPos(lumberjack.blockPosition()));
            }
            lumberHoldingSeen = true;
        }
        int warehouse = warehouseTargetCount(level);
        if (lumberCarryStop && !lumberCarryCheckpointSaved) {
            int chestA = siteAChestCount(level);
            int chestB = siteBChestCount(level);
            int carried = citizenTargetTotal(level);
            int drops = lumberDropCount(level);
            int placed = activePlaced(level);
            if (remaining == lumberSources.size() - 1 && workerLogs == 1
                    && carried == 1 && warehouse == 0 && chestA == 0 && chestB == 0 && drops == 0
                    && placed == 0 && siteA.status == BuildingStatus.CONSTRUCTION
                    && siteB.status == BuildingStatus.CONSTRUCTION
                    && siteA.placedSteps == firstIndexA && siteB.placedSteps == firstIndexB
                    && completions(siteA) == 0 && completions(siteB) == 0) {
                lumberHarvestedPos = firstHarvestedLumberSource(level);
                check(lumberHarvestedPos != null, "lumber carry checkpoint has no harvested source position");
                verifyLumberCarryCheckpoint(level, lumberjack, remaining, workerLogs);
                lumberCarryCheckpointSaved = true;
                saveMarker(level, "lumber-carry");
                note("LUMBER-FLOW carry checkpoint saved worker=" + citizenLabel(level, lumberjackId)
                        + " carried=1 sourcesLeft=" + remaining + "/" + lumberSources.size()
                        + " warehouse=0 chestA=0 chestB=0 drops=0 placed=0/4 harvested="
                        + shortPos(lumberHarvestedPos));
                freezeAndFinish(server, "PASS LUMBER-CARRYSTOP tick=" + ticks
                        + " worker=" + lumberjackId + " carried=1 sourcesLeft=" + remaining
                        + "/" + lumberSources.size() + " warehouse=0 chestA=0 chestB=0 drops=0"
                        + " placed=0/4 restart fixture ready " + run);
                return;
            }
        }
        if (ticks % 100 == 0) {
            note("LUMBER-FLOW progress ticks=" + ticks + " worker=" + shortPos(lumberjack.blockPosition())
                    + " activity=" + lumberjack.activity() + " holding=" + workerLogs
                    + " sourcesLeft=" + remaining + " warehouse=" + warehouse);
        }
        if (warehouse > 0) {
            if (!warehouseStockSeen) {
                firstWarehouseGameTick = level.getGameTime();
                note("LUMBER-FLOW real warehouse stock item=" + targetItem + " count=" + warehouse
                        + " gameTick=" + firstWarehouseGameTick + " containers=" + warehouseContainers(level).size());
            }
            warehouseStockSeen = true;
        }
        int haulerCarry = haulerTargetCount(level);
        if (haulerCarry > 0) {
            if (!haulerCarrySeen) {
                firstHaulerGameTick = level.getGameTime();
                note("LUMBER-FLOW real hauler carrying item=" + targetItem + " count=" + haulerCarry
                        + " actor=" + citizenLabel(level, haulerId) + " gameTick=" + firstHaulerGameTick);
            }
            haulerCarrySeen = true;
        }
        int chestA = siteAChestCount(level);
        if (chestA > 0) {
            if (!siteAChestStockSeen) {
                firstChestAGameTick = level.getGameTime();
                note("LUMBER-FLOW siteA real chest stock item=" + targetItem + " count=" + chestA
                        + " gameTick=" + firstChestAGameTick);
            }
            siteAChestStockSeen = true;
        }
        int chestB = siteBChestCount(level);
        if (chestB > 0) {
            if (!siteBChestStockSeen) {
                firstChestBGameTick = level.getGameTime();
                note("LUMBER-FLOW siteB real chest stock item=" + targetItemB + " count=" + chestB
                        + " gameTick=" + firstChestBGameTick);
            }
            siteBChestStockSeen = true;
        }
        if (!builderHandSeen) {
            for (String builder : builderIds) {
                int held = citizenTargetCount(level, builder);
                if (held > 0) {
                    builderHandSeen = true;
                    firstBuilderGameTick = level.getGameTime();
                    note("LUMBER-FLOW real builder holding item=" + targetItem + " count=" + held
                            + " actor=" + citizenLabel(level, builder) + " gameTick=" + firstBuilderGameTick);
                    break;
                }
            }
        }
        if (!lumberChainLogged) {
            List<NewTownLogistics.Event> chain = findLumberFlowChain();
            if (!chain.isEmpty()) {
                lumberChainLogged = true;
                note("LUMBER-FLOW ordered chain harvestGameTick=" + firstHarvestGameTick
                        + " warehouseGameTick=" + firstWarehouseGameTick
                        + " pickupTick=" + chain.get(0).tick() + " deliveredTick=" + chain.get(1).tick()
                        + " fetchedTick=" + chain.get(2).tick() + " placedTick=" + chain.get(3).tick()
                        + " site=" + siteLabel(chain.get(0).siteId()) + " item=" + targetItem
                        + " actors=" + citizenLabel(level, chain.get(0).actorId()) + "/"
                        + citizenLabel(level, chain.get(2).actorId()));
            }
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("LUMBER-FLOW both sites complete; stability window started");
            } else if (ticks >= completeTick + 20) {
                verifyLumberFinal(level);
                freezeAndFinish(server, "PASS LUMBER-FLOW tick=" + ticks + " item=" + targetItem
                        + " sourceBlocks=" + lumberSources.size() + " produced=4 placed=4 history=1/1 external=0");
                return;
            }
        }
        checkStall(level, "lumber-flow");
    }

    private void monitorMineFlow(ServerLevel level, MinecraftServer server) {
        pollEvents(level);
        pollMineLegEvents(level);
        updateProgress(level);
        CitizenEntity miner = findCitizen(level, minerId);
        check(miner != null && "civitas:miner".equals(miner.jobId()),
                "legitimate miner missing or job changed");
        check(operationalMine != null && town.mine() != null && town.mine().isOperational(),
                "mine stopped operating during production");
        check(town.jobSlots("civitas:miner") > 0, "miner job slot disappeared");
        List<Container> warehouse = warehouseContainers(level);
        List<Container> mineBoxes = TownStorage.containersFor(level, operationalMine);
        int stoneNow = stoneRemaining(level);
        int mineBoxCobble = TownStorage.count(mineBoxes, "minecraft:cobblestone");
        int warehouseCobble = TownStorage.count(warehouse, "minecraft:cobblestone");
        int carried = citizenItemTotal(level, "minecraft:cobblestone");
        int chestA = siteAChestCount(level);
        int chestB = siteBChestCount(level);
        int placed = activePlaced(level);
        int drops = targetDropCount(level, Items.COBBLESTONE);
        auditMineQuarryTick(level, miner, stoneNow);
        int visibleNow = placed + chestA + chestB + warehouseCobble + mineBoxCobble + carried + drops;
        check(mineStoneDestroyed == visibleNow,
                "cobblestone stock exceeds real mining: destroyed=" + mineStoneDestroyed
                        + " visible=" + visibleNow + " placed=" + placed + " carried=" + carried
                        + " warehouse=" + warehouseCobble + " mineBox=" + mineBoxCobble
                        + " chestA=" + chestA + " chestB=" + chestB + " drops=" + drops);
        int wood = TownStorage.count(warehouse, "minecraft:oak_planks");
        int stick = TownStorage.count(warehouse, "minecraft:stick");

        // Missing-material control: before any external planks/sticks exist,
        // the miner must neither invent a pickaxe nor touch any stone.
        if (!mineSupplyGiven) {
            if (mineMissingStartTick < 0) {
                mineMissingStartTick = ticks;
                note("MINE-FLOW missing-material wait started tick=" + ticks + " gameTick=" + level.getGameTime()
                        + " miner=" + citizenLabel(level, minerId)
                        + " held=" + inventorySummary(level) + " authorizedStone=" + stoneNow
                        + " warehouseCobble=" + warehouseCobble + " mineBoxCobble=" + mineBoxCobble);
            }
            check(!miner.getMainHandItem().is(Items.WOODEN_PICKAXE)
                            && citizenItemTotal(level, "minecraft:wooden_pickaxe") == 0,
                    "miner produced a pickaxe without real planks/sticks");
            check(mineStoneDestroyed == 0 && mineBoxCobble == 0 && warehouseCobble == 0
                            && carried == 0 && placed == 0 && drops == 0,
                    "missing-material wait changed stone or cobblestone stock: destroyed="
                            + mineStoneDestroyed + " carried=" + carried + " mineBox=" + mineBoxCobble);
            if (!mineMissingChecked && ticks >= mineMissingStartTick + 60) {
                mineMissingChecked = true;
                check(mineStoneDestroyed == 0 && mineBoxCobble == 0 && warehouseCobble == 0,
                        "missing-material wait did not remain stable for 60 ticks");
                check(clientNotices.size() <= 2,
                        "missing-tool-material wait spammed the mayor: " + clientNotices);
                mineNoticesAtSupply = clientNotices.size();
                mineShortageEventsAtSupply = (int) events.stream()
                        .filter(e -> "shortage-notice".equals(e.action())).count();
                SupplyContainer dock = chooseWarehouseContainer(level);
                check(dock != null, "no accessible real warehouse dock for mayor tool-material supply");
                int leftWood = TownStorage.insert(List.of(dock.container()), new ItemStack(Items.OAK_PLANKS, 3));
                int leftStick = TownStorage.insert(List.of(dock.container()), new ItemStack(Items.STICK, 2));
                check(leftWood == 0 && leftStick == 0, "warehouse rejected real planks/sticks: "
                        + leftWood + "/" + leftStick);
                mineToolDock = dock.pos();
                mineSupplyGiven = true;
                note("MINE-FLOW MAYOR-SUPPLY tool-materials only item=minecraft:oak_planks*3+minecraft:stick*2"
                        + " into=" + shortPos(dock.pos()) + " tick=" + ticks
                        + " gameTick=" + level.getGameTime() + " cobbleSupplied=0");
            }
        }

        if (mineSupplyGiven && !mineIngredientsSeen && miner.countItem("minecraft:oak_planks") == 3
                && miner.countItem("minecraft:stick") == 2) {
            check(wood == 0 && stick == 0 && com.civitas.entity.CitizenBlocks.inReach(miner, mineToolDock),
                    "mine tool pickup was not a real dock withdrawal");
            mineIngredientsSeen = true;
            note("MINE-FLOW withdrew 3+2 from " + mineToolDock + " tick=" + ticks);
        }
        if (!mineSawPickaxe && miner.getMainHandItem().is(Items.WOODEN_PICKAXE)) {
            check(mineIngredientsSeen && miner.countItem("minecraft:oak_planks") == 0
                    && miner.countItem("minecraft:stick") == 0 && miner.getMainHandItem().getDamageValue() == 0,
                    "pickaxe recipe input mismatch");
            check(BlockPos.betweenClosedStream(miner.blockPosition().offset(-5,-5,-5),
                    miner.blockPosition().offset(5,5,5)).anyMatch(p -> level.getBlockState(p).is(Blocks.CRAFTING_TABLE)
                    && com.civitas.entity.CitizenBlocks.inReach(miner, p)), "missing reachable crafting table");
            mineSawPickaxe = true;
            minePickaxeCraftedOnce = true;
            mineCraftedTick = ticks;
            minePickaxeDamage = miner.getMainHandItem().getDamageValue();
            note("MINE-FLOW pickaxe-crafted tick=" + ticks + " gameTick=" + level.getGameTime()
                    + " actor=" + citizenLabel(level, minerId) + " item=minecraft:wooden_pickaxe"
                    + " damage=" + minePickaxeDamage + " maxDamage=" + miner.getMainHandItem().getMaxDamage()
                    + " planksRemaining=" + wood + " sticksRemaining=" + stick
                    + " at=" + shortPos(miner.blockPosition()));
        }
        // The tool is crafted exactly once: while it stays in hand or the
        // miner has not lost it, no second pickaxe may exist.
        if (mineSawPickaxe) {
            int pickaxes = citizens(level).stream().mapToInt(c -> (c.getMainHandItem().is(Items.WOODEN_PICKAXE) ? 1 : 0)
                    + (c.getOffhandItem().is(Items.WOODEN_PICKAXE) ? 1 : 0)).sum() + citizenItemTotal(level, "minecraft:wooden_pickaxe")
                    + TownStorage.count(warehouse, "minecraft:wooden_pickaxe");
            check(pickaxes <= 1, "duplicate wooden pickaxe detected: " + pickaxes);
            if (miner.getMainHandItem().is(Items.WOODEN_PICKAXE)) {
                int damage = miner.getMainHandItem().getDamageValue();
                check(damage >= minePickaxeDamage, "pickaxe damage moved backwards");
                minePickaxeDamage = damage;
            }
        }

        if (miner.countItem("minecraft:cobblestone") > minePeakLoad) {
            minePeakLoad = miner.countItem("minecraft:cobblestone");
            note("MINE-FLOW batch=" + minePeakLoad + " miner=" + miner.blockPosition() + " tick=" + ticks);
        }
        if (miner.countItem("minecraft:cobblestone") > 0) {
            if (!mineSawHoldingCobble) {
                mineSawHoldingCobble = true;
                note("MINE-FLOW miner-holding real cobblestone count="
                        + miner.countItem("minecraft:cobblestone") + " tick=" + ticks
                        + " gameTick=" + level.getGameTime() + " at=" + shortPos(miner.blockPosition()));
            }
        }
        if (mineBoxCobble > 0) {
            if (!mineSawDeposit) {
                check(minePeakLoad == TOTAL_ACTIVE_STEPS && mineBoxCobble + haulerItemCount(level, "minecraft:cobblestone") == TOTAL_ACTIVE_STEPS,
                        "expected one trip for all four stones, peak=" + minePeakLoad + " box=" + mineBoxCobble);
                mineSawDeposit = true;
                mineDepositTick = ticks;
                note("MINE-FLOW mine-box-deposit item=minecraft:cobblestone count=" + mineBoxCobble
                        + " tick=" + ticks + " gameTick=" + level.getGameTime()
                        + " containers=" + mineBoxes.size());
            }
        }
        int haulerCarried = haulerItemCount(level, "minecraft:cobblestone");
        if (haulerCarried > 0) {
            if (!mineSawHaulerCarry) {
                mineSawHaulerCarry = true;
                mineHaulerTick = ticks;
                mineHaulerPickupTick = ticks;
                note("MINE-FLOW hauler-carry item=minecraft:cobblestone count=" + haulerCarried
                        + " actor=" + citizenLabel(level, haulerId) + " tick=" + ticks
                        + " gameTick=" + level.getGameTime() + " at=" + shortPos(findCitizen(level, haulerId).blockPosition()));
            }
        }
        if (warehouseCobble > 0) {
            if (!mineSawWarehouse) {
                mineSawWarehouse = true;
                mineHaulerWarehouseTick = ticks;
                note("MINE-FLOW warehouse-stock item=minecraft:cobblestone count=" + warehouseCobble
                        + " tick=" + ticks + " gameTick=" + level.getGameTime());
            }
        }
        if (chestA > 0 || chestB > 0) {
            if (!mineSawSiteChest) {
                mineSawSiteChest = true;
                mineChestTick = ticks;
                note("MINE-FLOW site-chest-stock A=" + chestA + " B=" + chestB
                        + " tick=" + ticks + " gameTick=" + level.getGameTime());
            }
        }
        if (!mineSawBuilderHold) {
            for (String builder : builderIds) {
                int held = citizenItemCount(level, builder, "minecraft:cobblestone");
                if (held > 0) {
                    mineSawBuilderHold = true;
                    mineBuilderTick = ticks;
                    note("MINE-FLOW builder-holding item=minecraft:cobblestone count=" + held
                            + " actor=" + citizenLabel(level, builder) + " tick=" + ticks
                            + " gameTick=" + level.getGameTime());
                    break;
                }
            }
        }
        if (ticks % 100 == 0) {
            note("MINE-FLOW progress ticks=" + ticks + " miner=" + shortPos(miner.blockPosition())
                    + " activity=" + miner.activity() + " pickaxe="
                    + (miner.getMainHandItem().is(Items.WOODEN_PICKAXE)
                            ? "damage=" + miner.getMainHandItem().getDamageValue() : "none")
                    + " stone=" + stoneNow + "/" + mineStoneBefore + " mineBox=" + mineBoxCobble
                    + " warehouse=" + warehouseCobble + " chestA=" + chestA + " chestB=" + chestB
                    + " placed=" + placed + "/4");
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("MINE-FLOW both sites complete; stability window started");
            } else if (ticks >= completeTick + 20) {
                verifyMineFinal(level);
                freezeAndFinish(server, "PASS MINE-FLOW tick=" + ticks
                        + " item=minecraft:cobblestone mined=" + mineCobbleMined
                        + " placed=" + mineCobblePlaced
                        + " history=1/1 externalCobble=0");
                return;
            }
        }
        checkStall(level, "mine-flow");
    }

    private int stoneRemaining(ServerLevel level) {
        return (int) mineOriginalStone.keySet().stream().filter(p -> level.getBlockState(p).is(Blocks.STONE)).count();
    }

    private void auditMineQuarryTick(ServerLevel level, CitizenEntity miner, int stoneNow) {
        for (var cell : mineQuarryObserved.entrySet()) {
            BlockPos pos = cell.getKey();
            BlockState before = cell.getValue(), after = level.getBlockState(pos);
            if (before.equals(after)) continue;
            boolean tile = before.is(Blocks.DEEPSLATE_TILES) && pos.getX() == operationalMine.originX + 6
                    && pos.getZ() >= operationalMine.originZ + 4 && pos.getZ() <= operationalMine.originZ + 7;
            check(after.isAir() && (tile || mineOriginalStone.containsKey(pos))
                    && com.civitas.entity.CitizenBlocks.inReach(miner, pos), "unauthorized change " + pos + before + after + " tick=" + ticks + " workers=" + citizens(level).stream().map(c -> c.blockPosition().toString()).toList());
            check(miner.getMainHandItem().is(Items.WOODEN_PICKAXE)
                    && miner.getMainHandItem().getDamageValue() == ++minePickaxeDamage, "shaft durability");
            if (!tile) {
                mineStoneDestroyed++;
                mineMinerReachChecks++;
                if (mineFirstHarvestTick < 0) mineFirstHarvestTick = ticks;
                check(miner.blockPosition().getY() <= operationalMine.originY - (mineStoneDestroyed == 4 ? 2 : 0), "surface mining");
            }
            note("MINE-FLOW dig=" + before + " pos=" + pos + " miner=" + miner.blockPosition()
                    + " damage=" + minePickaxeDamage + " stoneLeft=" + stoneNow + " tick=" + ticks);
            cell.setValue(after);
        }
    }

    private void pollMineLegEvents(ServerLevel level) {
        List<NewTownLogistics.Event> all = NewTownLive.drainMineLogisticsEvents(level, town.id);
        mineLegEvents.addAll(all);
        for (NewTownLogistics.Event event : all) {
            note("MINE-LEG tick=" + event.tick() + " action=" + event.action()
                    + " actor=" + citizenLabel(level, event.actorId()) + " item=" + event.itemId()
                    + " count=" + event.count() + " pos=" + shortPos(event.x(), event.y(), event.z())
                    + " detail=" + event.detail());
            if ("mine-picked".equals(event.action())) {
                mineSawHaulerPickup = true;
            }
        }
    }

    private void verifyMineFinal(ServerLevel level) {
        check(siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE,
                "mine flow sites are not complete");
        check(siteA.placedSteps == siteA.totalSteps && siteB.placedSteps == siteB.totalSteps,
                "mine flow completion numerator mismatch: " + siteA.placedSteps + "/" + siteA.totalSteps
                        + " " + siteB.placedSteps + "/" + siteB.totalSteps);
        check(siteA.buildTasks.isEmpty() && siteB.buildTasks.isEmpty(), "legacy buildTasks appeared");
        check(completions(siteA) == 1 && completions(siteB) == 1,
                "mine flow completion history mismatch: " + completions(siteA) + "/" + completions(siteB));
        int placed = activePlaced(level);
        check(placed == TOTAL_ACTIVE_STEPS, "mine flow active placements=" + placed + "/" + TOTAL_ACTIVE_STEPS);
        List<Container> warehouse = warehouseContainers(level);
        List<Container> mineBoxes = TownStorage.containersFor(level, operationalMine);
        int stoneNow = stoneRemaining(level);
        int destroyed = mineStoneDestroyed;
        int warehouseCobble = TownStorage.count(warehouse, "minecraft:cobblestone");
        int mineBoxCobble = TownStorage.count(mineBoxes, "minecraft:cobblestone");
        int carried = citizenItemTotal(level, "minecraft:cobblestone");
        int chestA = siteAChestCount(level);
        int chestB = siteBChestCount(level);
        int drops = targetDropCount(level, Items.COBBLESTONE);
        check(mineSawPickaxe && minePickaxeCraftedOnce, "no real crafted wooden pickaxe was observed");
        check(mineSawHoldingCobble && mineSawDeposit && mineSawHaulerPickup && mineSawHaulerCarry
                        && mineSawWarehouse && mineSawSiteChest && mineSawBuilderHold,
                "mine flow real state chain incomplete: pickaxe=" + mineSawPickaxe
                        + " holding=" + mineSawHoldingCobble + " deposit=" + mineSawDeposit
                        + " haulerPickup=" + mineSawHaulerPickup
                        + " haulerCarry=" + mineSawHaulerCarry + " warehouse=" + mineSawWarehouse
                        + " siteChest=" + mineSawSiteChest + " builder=" + mineSawBuilderHold);
        check(mineMinerReachChecks == destroyed && minePickaxeDamage == destroyed + 4 && destroyed == 4,
                "pickaxe damage does not match real mining actions: damage=" + minePickaxeDamage
                        + " destroyed=" + destroyed + " reachVerified=" + mineMinerReachChecks);
        check(carried == 0 && drops == 0,
                "mine flow loose cobblestone: carried=" + carried + " drops=" + drops);
        check(externalSupplied == 0 && externalSuppliedB == 0,
                "test supplied cobblestone in mine flow: " + externalSupplied + "/" + externalSuppliedB);
        int wood = TownStorage.count(warehouse, "minecraft:oak_planks");
        int stick = TownStorage.count(warehouse, "minecraft:stick");
        int pickaxes = citizens(level).stream().mapToInt(c -> (c.getMainHandItem().is(Items.WOODEN_PICKAXE) ? 1 : 0)
                    + (c.getOffhandItem().is(Items.WOODEN_PICKAXE) ? 1 : 0)).sum() + citizenItemTotal(level, "minecraft:wooden_pickaxe")
                + TownStorage.count(warehouse, "minecraft:wooden_pickaxe");
        check(wood == mineWoodBefore && stick == mineStickBefore && pickaxes == 1,
                "tool material accounting mismatch: planks=" + wood + " sticks=" + stick
                        + " pickaxes=" + pickaxes);
        int accounted = placed + warehouseCobble + mineBoxCobble + chestA + chestB + carried + drops;
        check(destroyed == accounted,
                "cobblestone conservation failed: mined=" + destroyed + " accounted=" + accounted
                        + " placed=" + placed + " warehouse=" + warehouseCobble + " mineBox=" + mineBoxCobble
                        + " chestA=" + chestA + " chestB=" + chestB + " carried=" + carried + " drops=" + drops);
        mineCobbleMined = destroyed;
        mineCobblePlaced = placed;
        check(citizenItemTotal(level, "minecraft:deepslate_tiles") + TownStorage.count(mineBoxes, "minecraft:deepslate_tiles") == 4
                && targetDropCount(level, Items.DEEPSLATE_TILES) == 0, "shaft tile accounting");
        check(mineNoticesAtSupply >= 0
                        && clientNotices.size() == mineNoticesAtSupply,
                "mayor shortage notice changed after tool-material supply: before=" + mineNoticesAtSupply
                        + " after=" + clientNotices.size() + " " + clientNotices);
        check((int) events.stream().filter(e -> "shortage-notice".equals(e.action())).count()
                        == mineShortageEventsAtSupply,
                "server shortage-notice event fired after tool-material supply");
        // The regular warehouse->site evidence must still be a real hauler,
        // real site chests, real builders, and one settlement per site.
        verifyEventEvidence(level, 2, false);
        check(mineFirstHarvestTick >= 0 && mineCraftedTick >= 0
                        && mineCraftedTick <= mineFirstHarvestTick
                        && mineFirstHarvestTick <= mineDepositTick
                        && mineDepositTick <= mineHaulerPickupTick
                        && mineHaulerPickupTick <= mineHaulerTick
                        && mineHaulerTick <= mineHaulerWarehouseTick
                        && mineHaulerWarehouseTick <= mineChestTick
                        && mineChestTick <= mineBuilderTick,
                "mine flow temporal order mismatch: craft=" + mineCraftedTick
                        + " harvest=" + mineFirstHarvestTick + " deposit=" + mineDepositTick
                        + " haulerPickup=" + mineHaulerPickupTick + " haulerCarry=" + mineHaulerTick
                        + " warehouse=" + mineHaulerWarehouseTick + " chest=" + mineChestTick
                        + " builder=" + mineBuilderTick);
        long pickEvents = mineLegEvents.stream().filter(e -> "mine-picked".equals(e.action())).count();
        long depositEvents = mineLegEvents.stream().filter(e -> "mine-deposited".equals(e.action())).count();
        check(pickEvents == TOTAL_ACTIVE_STEPS && depositEvents == TOTAL_ACTIVE_STEPS && depositEvents == pickEvents,
                "mine leg events mismatch: picked=" + pickEvents + " deposited=" + depositEvents);
        for (NewTownLogistics.Event event : mineLegEvents) {
            check(haulerId.equals(event.actorId()) && "minecraft:cobblestone".equals(event.itemId()),
                    "mine leg event has wrong actor/item: " + event);
        }
        note("MINE-FLOW verified initialAuthorizedStone=" + mineOriginalStone.size()
                + " authorizedStoneLeft=" + stoneNow + " mined=" + destroyed
                + " placed=" + placed + " warehouse=" + warehouseCobble + " mineBox=" + mineBoxCobble
                + " chestA=" + chestA + " chestB=" + chestB + " carried=" + carried + " drops=" + drops
                + " externalCobble=0 toolMaterials=oak_planks*3+stick*2"
                + " pickaxeDamage=" + minePickaxeDamage
                + " peakLoad=" + minePeakLoad + " monitoredCells=" + mineQuarryObserved.size()
                + " pickEvents=" + pickEvents + " depositEvents=" + depositEvents
                + " history=" + completions(siteA) + "/" + completions(siteB)
                + " miner=" + citizenLabel(level, minerId) + " hauler=" + citizenLabel(level, haulerId));
    }

    private BlockPos firstHarvestedLumberSource(ServerLevel level) {
        if (level == null || lumberSourceBlock == null) {
            return null;
        }
        for (BlockPos pos : lumberSources) {
            if (!level.getBlockState(pos).is(lumberSourceBlock)) {
                return pos.immutable();
            }
        }
        return null;
    }

    private void verifyLumberCarryCheckpoint(ServerLevel level, CitizenEntity lumberjack,
                                             int remaining, int workerLogs) {
        check(lumberjack != null && "civitas:lumberjack".equals(lumberjack.jobId()),
                "carry checkpoint lost legitimate lumberjack");
        check(lumberCamp != null && town.lumberCamp() != null && town.lumberCamp().isOperational()
                        && town.jobSlots("civitas:lumberjack") > 0,
                "carry checkpoint lost lumber camp or job slot");
        check(lumberjackMoved, "lumberjack did not move before harvesting");
        check(remaining == lumberSources.size() - 1,
                "carry checkpoint source count mismatch: " + remaining + "/" + lumberSources.size());
        check(lumberHarvestedPos != null && level.getBlockState(lumberHarvestedPos).isAir(),
                "carry checkpoint harvested source did not disappear: " + shortPos(lumberHarvestedPos));
        check(workerLogs == 1 && lumberjack.countItem(targetItem) == 1,
                "carry checkpoint lumberjack did not hold one real log: " + workerLogs);
        int warehouse = warehouseTargetCount(level);
        int chestA = siteAChestCount(level);
        int chestB = siteBChestCount(level);
        int carried = citizenTargetTotal(level);
        int drops = lumberDropCount(level);
        int placed = activePlaced(level);
        check(warehouse == 0 && chestA == 0 && chestB == 0 && carried == 1 && drops == 0,
                "carry checkpoint stock mismatch: warehouse=" + warehouse + " chestA=" + chestA
                        + " chestB=" + chestB + " carried=" + carried + " drops=" + drops);
        check(placed == 0 && siteA.status == BuildingStatus.CONSTRUCTION
                        && siteB.status == BuildingStatus.CONSTRUCTION
                        && siteA.placedSteps == firstIndexA && siteB.placedSteps == firstIndexB
                        && completions(siteA) == 0 && completions(siteB) == 0,
                "carry checkpoint placed or settled early: " + stateSummary(level));
        check(externalSupplied == 0 && externalSuppliedB == 0,
                "carry checkpoint used external supply: " + externalSupplied + "/" + externalSuppliedB);
        long accounted = placed + warehouse + chestA + chestB + carried + drops;
        check(remaining + accounted == lumberSources.size(),
                "carry checkpoint conservation failed: remaining=" + remaining + " accounted=" + accounted
                        + " sources=" + lumberSources.size());
        check(firstHarvestGameTick >= 0L, "carry checkpoint recorded no harvest tick");
        note("LUMBER-FLOW checkpoint state worker=" + citizenLabel(level, lumberjackId)
                + " carried=" + workerLogs + " remainingSources=" + remaining
                + " warehouse=" + warehouse + " chestA=" + chestA + " chestB=" + chestB
                + " drops=" + drops + " activePlaced=" + placed + " harvested="
                + shortPos(lumberHarvestedPos) + " external=0 conserved=true");
    }

    private List<NewTownLogistics.Event> findLumberFlowChain() {
        if (haulerId.isBlank()) {
            return List.of();
        }
        for (int i = 0; i < events.size(); i++) {
            NewTownLogistics.Event pickup = events.get(i);
            if (!"picked-up".equals(pickup.action()) || !haulerId.equals(pickup.actorId())
                    || !targetItem.equals(pickup.itemId()) || pickup.count() != 1
                    || !pickup.detail().contains("warehouse->carry") || pickup.siteId().isBlank()) {
                continue;
            }
            String siteId = pickup.siteId();
            for (int j = i + 1; j < events.size(); j++) {
                NewTownLogistics.Event delivered = events.get(j);
                if (!"delivered".equals(delivered.action()) || !haulerId.equals(delivered.actorId())
                        || !siteId.equals(delivered.siteId()) || !targetItem.equals(delivered.itemId())
                        || delivered.count() != 1 || !delivered.detail().contains("carry->siteChest")) {
                    continue;
                }
                for (int k = j + 1; k < events.size(); k++) {
                    NewTownLogistics.Event fetched = events.get(k);
                    if (!"fetched".equals(fetched.action()) || !siteId.equals(fetched.siteId())
                            || !targetItem.equals(fetched.itemId()) || fetched.count() != 1
                            || !builderIds.contains(fetched.actorId())
                            || !fetched.detail().contains("siteChest->builder")) {
                        continue;
                    }
                    for (int l = k + 1; l < events.size(); l++) {
                        NewTownLogistics.Event placed = events.get(l);
                        if ("placed".equals(placed.action()) && siteId.equals(placed.siteId())
                                && targetItem.equals(placed.itemId()) && placed.count() == 1
                                && fetched.actorId().equals(placed.actorId())
                                && placed.detail().contains("placed=")) {
                            return List.of(pickup, delivered, fetched, placed);
                        }
                    }
                }
            }
        }
        return List.of();
    }

    private void verifyLumberFinal(ServerLevel level) {
        check(siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE,
                "lumber flow sites are not complete");
        check(siteA.placedSteps == siteA.totalSteps && siteB.placedSteps == siteB.totalSteps,
                "lumber flow completion numerator mismatch");
        check(siteA.buildTasks.isEmpty() && siteB.buildTasks.isEmpty(), "legacy buildTasks appeared");
        check(completions(siteA) == 1 && completions(siteB) == 1,
                "lumber flow completion history mismatch: " + completions(siteA) + "/" + completions(siteB));
        int placed = activePlaced(level);
        check(placed == TOTAL_ACTIVE_STEPS, "lumber flow active placements=" + placed + "/" + TOTAL_ACTIVE_STEPS);
        int remaining = lumberSourceRemaining(level);
        check(remaining == 0, "real source logs remain: " + remaining + "/" + lumberSources.size());
        check(externalSupplied == 0 && externalSuppliedB == 0,
                "test/new player supply was used in lumber flow: " + externalSupplied + "/" + externalSuppliedB);
        int warehouse = warehouseTargetCount(level);
        int chestA = siteAChestCount(level);
        int chestB = siteBChestCount(level);
        int carried = citizenTargetTotal(level);
        int drops = lumberDropCount(level);
        check(warehouse == 0 && chestA == 0 && chestB == 0 && carried == 0 && drops == 0,
                "lumber flow residual stock: warehouse=" + warehouse + " chestA=" + chestA
                        + " chestB=" + chestB + " carried=" + carried + " drops=" + drops);
        check(town.stock.getOrDefault(targetItem, 0) == 0
                        && town.stock.getOrDefault(targetItemB, 0) == 0,
                "lumber flow leaked into legacy numeric stock");
        long accounted = placed + warehouse + chestA + chestB + carried + drops;
        check(accounted == lumberSources.size(),
                "lumber flow conservation failed: sources=" + lumberSources.size() + " accounted=" + accounted
                        + " placed=" + placed + " warehouse=" + warehouse + " carried=" + carried + " drops=" + drops);
        check(lumberjackMoved && lumberHoldingSeen && warehouseStockSeen && haulerCarrySeen
                        && siteAChestStockSeen && siteBChestStockSeen && builderHandSeen,
                "lumber flow real state chain incomplete: moved=" + lumberjackMoved
                        + " lumberjackHeld=" + lumberHoldingSeen + " warehouse=" + warehouseStockSeen
                        + " hauler=" + haulerCarrySeen + " chestA=" + siteAChestStockSeen
                        + " chestB=" + siteBChestStockSeen + " builder=" + builderHandSeen);
        List<NewTownLogistics.Event> chain = findLumberFlowChain();
        check(!chain.isEmpty(), "no ordered pickup->delivered->fetched->placed chain for one site/item");
        check(firstHarvestGameTick >= 0 && firstWarehouseGameTick >= firstHarvestGameTick
                        && firstHaulerGameTick >= firstWarehouseGameTick
                        && firstBuilderGameTick >= 0
                        && chain.get(0).tick() >= firstWarehouseGameTick
                        && chain.get(1).tick() >= chain.get(0).tick()
                        && chain.get(2).tick() >= chain.get(1).tick()
                        && chain.get(3).tick() >= chain.get(2).tick(),
                "lumber flow temporal order mismatch: harvest=" + firstHarvestGameTick
                        + " warehouse=" + firstWarehouseGameTick + " hauler=" + firstHaulerGameTick
                        + " chain=" + chain.stream().map(NewTownLogistics.Event::tick).toList());
        verifyEventEvidence(level, 2, false);
        check(clientNotices.isEmpty(),
                "mayor shortage notice fired during completed lumber flow: " + clientNotices);
        check(events.stream().noneMatch(e -> "shortage-notice".equals(e.action())),
                "server shortage-notice event fired during completed lumber flow");
        CitizenEntity lumberjack = findCitizen(level, lumberjackId);
        check(lumberjack != null && "civitas:lumberjack".equals(lumberjack.jobId()),
                "legitimate lumberjack missing at completion");
        check(lumberCamp != null && town.lumberCamp() != null && town.lumberCamp().isOperational()
                        && town.jobSlots("civitas:lumberjack") > 0,
                "lumber camp/job slot missing at completion");
        note("LUMBER-FLOW verified sources=" + lumberSources.size() + " harvested="
                + (lumberSources.size() - remaining) + " external=0 warehouse=" + warehouse
                + " chestA=" + chestA + " chestB=" + chestB + " carried=" + carried + " drops=" + drops
                + " activePlaced=" + placed + " history=" + completions(siteA) + "/" + completions(siteB)
                + " sourcePositionsGone=true worker=" + citizenLabel(level, lumberjackId));
    }
    private void setupGatherFixture(ServerLevel level, MinecraftServer server, ServerPlayer player) {
        check("reachable".equals(gatherMode) || "blocked".equals(gatherMode),
                "unknown gather mode: " + gatherMode);
        BuildingType houseType = CivitasData.resolveBuilding(town, "house");
        check(houseType != null, "house blueprint missing");
        List<BuildingType.BuildStep> steps = houseType.buildSteps(1);
        int[] pair = chooseTargetPair(houseType, steps, null);
        check(pair != null && pair[1] == pair[0] + 1, "gather target pair is not consecutive");
        targetItem = steps.get(pair[0]).requiredItem();
        check(targetItem != null && (targetItem.endsWith("_log") || targetItem.endsWith("_stem")),
                "gather fixture requires a raw log target, got " + targetItem);
        targetItemObj = itemOrNull(targetItem);
        check(targetItemObj != null && targetItemObj != net.minecraft.world.item.Items.AIR,
                "invalid gather target item: " + targetItem);
        targetItemB = targetItem;
        targetItemBObj = targetItemObj;
        int az = Math.floorDiv(town.center.getZ() - 20, 16) * 16 + 3;
        int ax = Math.floorDiv(town.center.getX() - 32, 16) * 16 + 3;
        siteA = createActiveSite(level, houseType, steps, pair, ax, az, level.getGameTime() + 1);
        firstIndexA = pair[0];
        secondIndexA = pair[1];
        siteA.placedSteps = 0;
        siteA.totalSteps = 1;
        TownStructures.BuildTarget first = targetAt(siteA, steps, firstIndexA);
        TownStructures.BuildTarget second = targetAt(siteA, steps, secondIndexA);
        targetA1 = first.pos().immutable();
        targetA2 = second.pos().immutable();
        gatherTargetState1 = first.state();
        gatherTargetState2 = second.state();
        TownStructures.applyPlacedTarget(level, second);
        check(level.getBlockState(targetA1).isAir()
                        && TownStructures.equivalent(level.getBlockState(targetA2), gatherTargetState2),
                "gather fixture did not leave exactly one active cell");
        check(missingBlueprintSteps(level, siteA) == 1,
                "gather fixture must leave exactly one active step, got " + missingBlueprintSteps(level, siteA));
        BuildTask task = new BuildTask();
        task.phase = "walls";
        task.steps.add(firstIndexA);
        siteA.buildTasks.add(task);
        siteAChest = placeSiteChest(level, siteA);
        check(TownStorage.countSite(level, siteA, targetItem) == 0, "gather site chest started stocked");
        check(TownStorage.count(TownStorage.warehouseContainers(level, town), targetItem) == 0,
                "gather fixture unexpectedly has warehouse stock");

        var logBlock = BuiltInRegistries.BLOCK.get(ResourceLocation.tryParse(targetItem));
        check(logBlock != Blocks.AIR, "raw log block missing: " + targetItem);
        int rawX = siteA.originX - 6;
        int rawZ = siteA.originZ + 3;
        int ground = TownStructures.terrainTop(level, rawX, rawZ);
        BlockPos logA = new BlockPos(rawX, ground + 1, rawZ);
        check(!siteA.contains(logA), "gather log fixture overlaps the site");
        level.setBlock(logA.below(), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
        level.setBlock(logA, logBlock.defaultBlockState(), 3);
        gatherSources.add(logA.immutable());
        if ("reachable".equals(gatherMode)) {
            note("GATHER setup reachable log=" + shortPos(logA) + " block=" + targetItem + " stock=0");
        } else {
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                level.setBlock(logA.relative(dir), Blocks.STONE.defaultBlockState(), 3);
            }
            level.setBlock(logA.above(), Blocks.STONE.defaultBlockState(), 3);
            note("GATHER setup blocked log=" + shortPos(logA) + " block=" + targetItem
                    + " barrier=5 stock=0");
        }

        List<CitizenEntity> people = citizens(level);
        check(people.size() == 3, "expected 2 builders + 1 hauler, got " + people.size());
        for (CitizenEntity citizen : people) {
            String job = citizen.jobId() == null ? "" : citizen.jobId();
            if (job.contains("builder")) {
                builderIds.add(citizen.getStringUUID());
            } else if (job.contains("hauler")) {
                check(haulerId.isBlank(), "multiple dedicated haulers in gather fixture");
                haulerId = citizen.getStringUUID();
            }
            check(citizen.countItem(targetItem) == 0, "citizen spawned with target material");
        }
        check(builderIds.size() == 2 && !haulerId.isBlank(), "gather fixture actors missing");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "gather fixture world did not use default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "NEW runtime not driving gather fixture");
        for (CitizenEntity citizen : people) {
            check(!citizen.civitasLegacyGoalScheduled(), "legacy goal scheduled for " + citizen.citizenName());
        }
        note("GATHER setup world=" + world + " town=" + town.name + " siteA=" + siteA.id
                + " totalSteps=1 targets=" + shortPos(targetA1) + "/prebuilt" + shortPos(targetA2)
                + " chest=" + shortPos(siteAChest) + " item=" + targetItem
                + " mode=NEW fallback=NewTownBrain.gather builders=" + builderNames(level)
                + " hauler=" + citizenLabel(level, haulerId));
        server.tickRateManager().setTickRate(TICK_RATE);
        lastProgressTick = ticks;
    }

    private BuildingInstance createActiveSite(ServerLevel level, BuildingType type,
                                              List<BuildingType.BuildStep> steps, int[] pair,
                                              int originX, int originZ, long createdTick) {
        int[] size = type.rotateSize(0);
        int originY = TownStructures.medianTerrain(level, originX, originZ,
                originX + size[0] - 1, originZ + size[1] - 1);
        BuildingInstance site = new BuildingInstance(UUID.randomUUID(), type.id(), originX, originY, originZ,
                0, BuildingStatus.CONSTRUCTION);
        site.level = 1;
        site.placedSteps = pair[0];
        site.totalSteps = steps.size();
        site.createdTick = createdTick;
        site.landPaid = true;
        site.blueprintVersion = type.blueprintVersion();
        town.buildings.put(site.id, site);
        for (int i = 0; i < steps.size(); i++) {
            if (i == pair[0] || i == pair[1]) {
                continue;
            }
            TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(i));
            if (target != null) {
                TownStructures.applyPlacedTarget(level, target);
            }
        }
        for (int i = 0; i < steps.size(); i++) {
            if (i == pair[0] || i == pair[1]) {
                continue;
            }
            TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(i));
            if (target != null && (target.doorLower()
                    || (target.state().getBlock() instanceof BedBlock
                    && target.state().getValue(BedBlock.PART) == BedPart.FOOT))) {
                TownStructures.applyPlacedTarget(level, target);
            }
        }
        return site;
    }

    private static int[] chooseTargetPair(BuildingType type, List<BuildingType.BuildStep> steps,
                                          String excludedItem) {
        int preferredZ = Math.max(0, type.sizeZ() - 2);
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i + 1 < steps.size(); i++) {
                BuildingType.BuildStep a = steps.get(i);
                BuildingType.BuildStep b = steps.get(i + 1);
                if (a.y() != 1 || b.y() != 1 || a.door() || b.door()) {
                    continue;
                }
                if (a.requiredItem() == null || a.requiredItem().isBlank()
                        || !a.requiredItem().equals(b.requiredItem())) {
                    continue;
                }
                if (excludedItem != null && excludedItem.equals(a.requiredItem())) {
                    continue;
                }
                if (a.x() == b.x() && a.z() == b.z()) {
                    continue;
                }
                if (a.state().getBlock() instanceof BedBlock || b.state().getBlock() instanceof BedBlock) {
                    continue;
                }
                if (pass == 0 && (a.z() != preferredZ || b.z() != preferredZ)) {
                    continue;
                }
                return new int[]{i, i + 1};
            }
        }
        return null;
    }

    private BlockPos placeSiteChest(ServerLevel level, BuildingInstance site) {
        Direction out = TownStructures.doorFacing(site.facing);
        Direction side = out.getClockWise();
        BlockPos base = SitePlots.outsideEntrance(site);
        List<BlockPos> candidates = new ArrayList<>();
        candidates.add(base.relative(side));
        candidates.add(base.relative(side.getOpposite()));
        candidates.add(base.relative(out).relative(side));
        candidates.add(base.relative(out).relative(side.getOpposite()));
        candidates.add(base.relative(out));
        candidates.add(base.relative(side, 2));
        candidates.add(base.relative(side.getOpposite(), 2));
        BlockPos chosen = null;
        for (BlockPos candidate : candidates) {
            if (!level.hasChunkAt(candidate) || site.contains(candidate) || site.contains(candidate.below())) {
                continue;
            }
            int ground = TownStructures.terrainTop(level, candidate.getX(), candidate.getZ());
            BlockPos at = new BlockPos(candidate.getX(), ground + 1, candidate.getZ());
            if (!level.isLoaded(at) || site.contains(at) || site.contains(at.below())) {
                continue;
            }
            BlockState floor = level.getBlockState(at.below());
            BlockState state = level.getBlockState(at);
            if (floor.getFluidState().isEmpty() && !floor.isAir() && (state.isAir() || state.canBeReplaced())) {
                chosen = at;
                break;
            }
        }
        check(chosen != null, "no site chest position for " + site.id);
        SitePlots.placeChestBlock(level, chosen, out);
        SitePlots.rememberChest(site, chosen);
        TownStorage.containerAt(level, chosen).setChanged();
        TownSavedData.get(level.getServer()).setDirty();
        return chosen.immutable();
    }

    private void sealSiteChest(ServerLevel level, BlockPos chest) {
        unreachableBarrier.clear();
        sealedOriginals.clear();
        for (int dy = 0; dy <= 2; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos pos = chest.offset(dx, dy, dz);
                    if (pos.equals(chest)) {
                        continue;
                    }
                    BlockState original = level.getBlockState(pos);
                    level.setBlock(pos, Blocks.STONE.defaultBlockState(), 3);
                    if (level.getBlockState(pos).is(Blocks.STONE)) {
                        BlockPos saved = pos.immutable();
                        sealedOriginals.put(saved, original);
                        unreachableBarrier.add(saved);
                    }
                }
            }
        }
        check(unreachableBarrier.size() >= 20, "site A unreachable barrier was not created");
    }

    private void unsealSiteChest(ServerLevel level) {
        int restored = 0;
        for (BlockPos pos : unreachableBarrier) {
            BlockState original = sealedOriginals.get(pos);
            if (original == null) {
                continue;
            }
            level.setBlock(pos, original, 3);
            check(level.getBlockState(pos).equals(original),
                    "sealed-box cell did not restore original BlockState at " + shortPos(pos));
            restored++;
        }
        note("MULTISITE 4B unsealed siteA chest=" + shortPos(siteAChest)
                + " restored=" + restored + " originalBlockStates=true");
        unreachableBarrier.clear();
        sealedOriginals.clear();
    }

    private void placePathCut(ServerLevel level, BlockPos chest) {
        check(pathBarrierOriginals.isEmpty(), "real path barrier is already active");
        int cx = chest.getX();
        int cz = chest.getZ();
        int y0 = chest.getY();
        int exposed = 0;

        // Keep a small pocket around the chest exposed, while isolating that pocket
        // from the hauler with a real five-block-high obstacle ring. Preserve every
        // changed cell's original state so this remains a reversible world test.
        for (int dy = 0; dy <= 2; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos pos = new BlockPos(cx + dx, y0 + dy, cz + dz);
                    if (pos.equals(chest) || isActiveTargetPos(pos)) {
                        continue;
                    }
                    BlockState original = level.getBlockState(pos);
                    if (!original.isAir() && !original.canBeReplaced()) {
                        pathBarrierOriginals.putIfAbsent(pos.immutable(), original);
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                        exposed++;
                    }
                }
            }
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos floor = new BlockPos(cx + dx, y0 - 1, cz + dz);
                BlockState original = level.getBlockState(floor);
                if (!original.isFaceSturdy(level, floor, Direction.UP)) {
                    pathBarrierOriginals.putIfAbsent(floor.immutable(), original);
                    level.setBlock(floor, Blocks.STONE.defaultBlockState(), 3);
                    exposed++;
                }
            }
        }

        int placed = 0;
        int skippedSolid = 0;
        int skippedTarget = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (Math.abs(dx) != 2 && Math.abs(dz) != 2) {
                    continue;
                }
                for (int dy = -1; dy <= 3; dy++) {
                    BlockPos pos = new BlockPos(cx + dx, y0 + dy, cz + dz);
                    if (pos.equals(chest) || pos.equals(siteAChest) || pos.equals(siteBChest)
                            || isActiveTargetPos(pos)) {
                        skippedTarget++;
                        continue;
                    }
                    BlockState original = level.getBlockState(pos);
                    if (!original.isAir() && !original.canBeReplaced()) {
                        skippedSolid++;
                        continue;
                    }
                    pathBarrierOriginals.putIfAbsent(pos.immutable(), original);
                    level.setBlock(pos, Blocks.STONE.defaultBlockState(), 3);
                    check(level.getBlockState(pos).is(Blocks.STONE),
                            "could not place real path-cut wall at " + shortPos(pos));
                    placed++;
                }
            }
        }
        check(skippedTarget == 0, "active target intersected real path-cut boundary: " + skippedTarget);
        check(placed + skippedSolid >= 70, "real path-cut wall was incomplete: placed=" + placed
                + " skippedExistingSolid=" + skippedSolid);
        note("MULTISITE 4B real path-cut placed=" + placed + " skippedExistingSolid=" + skippedSolid
                + " pocketChanges=" + exposed + " size=5x5 ring y=5 center=" + shortPos(cx, y0, cz)
                + " trackedOriginalStates=" + pathBarrierOriginals.size());
    }

    private void restorePathCut(ServerLevel level) {
        check(!pathBarrierOriginals.isEmpty(), "no active path barrier to restore");
        int restored = 0;
        for (Map.Entry<BlockPos, BlockState> entry : new ArrayList<>(pathBarrierOriginals.entrySet())) {
            BlockPos pos = entry.getKey();
            BlockState original = entry.getValue();
            level.setBlock(pos, original, 3);
            check(level.getBlockState(pos).equals(original),
                    "path-cut cell did not restore original BlockState at " + shortPos(pos));
            restored++;
        }
        pathBarrierOriginals.clear();
        note("MULTISITE 4B real path-cut restored=" + restored + " originalBlockStates=true");
    }

    private boolean isActiveTargetPos(BlockPos pos) {
        return pos.equals(targetA1) || pos.equals(targetA2)
                || pos.equals(targetB1) || pos.equals(targetB2);
    }

    private void verifyPathCutProbe(ServerLevel level, String phase) {
        check(!pathBarrierOriginals.isEmpty(), "path barrier is not active during probe " + phase);
        boolean exposedA = NewTownLive.logisticsLocallyExposed(level, haulerId, siteAChest);
        boolean pathA = NewTownLive.logisticsPathReachable(level, haulerId, siteAChest);
        boolean pathB = NewTownLive.logisticsPathReachable(level, haulerId, siteBChest);
        boolean exposedB = NewTownLive.logisticsLocallyExposed(level, haulerId, siteBChest);
        boolean bodyPresent = NewTownLive.logisticsBodyPresent(level, haulerId);
        note("MULTISITE 4B path probe phase=" + phase + " bodyPresent=" + bodyPresent
                + " hauler=" + haulerId + " " + NewTownLive.logisticsBodySnapshot(level, haulerId)
                + " exposedA=" + exposedA + " exposedB=" + exposedB
                + " pathA=" + pathA + " pathB=" + pathB);
        check(exposedA, "site A chest is not locally exposed because of sealed box: phase=" + phase);
        check(!pathA, "site A real path is still reachable through path cut: phase=" + phase);
        check(pathB, "control site B real path unexpectedly unreachable: phase=" + phase);
    }

    private void monitorTriple(ServerLevel level, MinecraftServer server) {
        pollEvents(level);
        updateProgress(level);
        if (!tripleInitialSupplied) {
            if (hasRequest(siteA) && hasRequest(siteB) && hasRequest(siteC)) {
                tripleInitialSupplied = true;
                supplyWarehouse(level, 3, "triple initial shared stock");
                note("MULTISITE TRIPLE initial requests=3 supply=3 warehouse=3 sharedItem=" + targetItem);
            }
            checkStall(level, "triple-wait-three-requests");
            return;
        }
        if (!tripleCarrySaved) {
            if (pickupEvents().size() == 1 && haulerTargetCount(level) == 1
                    && warehouseTargetCount(level) == 2) {
                verifyTripleCheckpoint(level);
                tripleCarrySaved = true;
                saveMarker(level, "triple-mid");
                note("MULTISITE TRIPLE carry checkpoint saved pendingWarehouse=2 carried=1 external=3");
                freezeAndFinish(server, "PASS TRIPLE-MIDSTOP tick=" + ticks
                        + " pendingWarehouse=2 carried=1 restart fixture ready " + run);
                return;
            }
            checkStall(level, "triple-wait-first-pickup");
            return;
        }
        checkStall(level, "triple-after-checkpoint");
    }

    private void verifyTripleCheckpoint(ServerLevel level) {
        check(hasRequest(siteA) && hasRequest(siteB) && hasRequest(siteC),
                "triple checkpoint did not have all three NPC requests");
        check(siteA.status == BuildingStatus.CONSTRUCTION && siteB.status == BuildingStatus.CONSTRUCTION
                        && siteC.status == BuildingStatus.CONSTRUCTION,
                "triple checkpoint sites are not unfinished");
        check(siteA.placedSteps == firstIndexA && siteB.placedSteps == firstIndexB
                        && siteC.placedSteps == firstIndexC && activePlacedTriple(level) == 0
                        && completions(siteA) == 0 && completions(siteB) == 0 && completions(siteC) == 0,
                "triple checkpoint placed or settled early: " + stateSummary(level));
        check(externalSupplied == 3 && externalSuppliedB == 0,
                "triple checkpoint external supply mismatch: " + externalSupplied + "/" + externalSuppliedB);
        check(warehouseTargetCount(level) == 2 && haulerTargetCount(level) == 1
                        && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                        && siteCChestCount(level) == 0 && citizenTargetTotal(level) == 1
                        && targetDropCount(level) == 0,
                "triple checkpoint pending/carried stock mismatch: " + stateSummary(level));
        check(pickupEvents().size() == 1, "triple checkpoint expected one real pickup, got " + pickupEvents().size());
        note("MULTISITE TRIPLE checkpoint verified requests=3 pendingWarehouse=2 carried=1 placed=0/6"
                + " external=3 builders=" + builderIds.size());
    }

    private void monitorResumeTriple(ServerLevel level, MinecraftServer server) {
        pollEvents(level);
        updateProgress(level);
        if (!triplePartialReady) {
            if (siteA.placedSteps == firstIndexA + 1 && siteB.placedSteps == firstIndexB + 1
                    && siteC.placedSteps == firstIndexC + 1) {
                verifyTriplePartial(level);
                triplePartialReady = true;
                triplePartialTick = ticks;
                note("MULTISITE TRIPLE partial proof sites=1/1/1 active=3/6 warehouse=0"
                        + " carryRecovered=true waitingForMoreStock=true");
            }
            checkStall(level, "triple-resume-wait-partial");
            return;
        }
        if (!tripleSecondSupplied) {
            if (ticks < triplePartialTick + 40) {
                verifyTripleWaitStable(level, false);
                return;
            }
            verifyTripleWaitStable(level, true);
            tripleSecondSupplied = true;
            supplyWarehouse(level, 3, "triple second shared stock");
            note("MULTISITE TRIPLE second supply=3 external=6 warehouse=3 after observable wait="
                    + (ticks - triplePartialTick));
            return;
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE
                && siteC.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("MULTISITE TRIPLE all three complete; stability window started");
            } else if (ticks >= completeTick + 20) {
                verifyTripleFinal(level);
                freezeAndFinish(server, "PASS TRIPLE tick=" + ticks + " history=1/1/1 external=6");
            }
        }
        checkStall(level, "triple-wait-final");
    }

    private void verifyTriplePartial(ServerLevel level) {
        check(siteA.status == BuildingStatus.CONSTRUCTION && siteB.status == BuildingStatus.CONSTRUCTION
                        && siteC.status == BuildingStatus.CONSTRUCTION
                        && siteA.placedSteps == firstIndexA + 1 && siteB.placedSteps == firstIndexB + 1
                        && siteC.placedSteps == firstIndexC + 1 && activePlacedTriple(level) == 3,
                "triple partial placement mismatch: " + stateSummary(level));
        check(completions(siteA) == 0 && completions(siteB) == 0 && completions(siteC) == 0,
                "triple partial settled a site early");
        check(externalSupplied == 3 && haulerTargetCount(level) == 0
                        && warehouseTargetCount(level) == 0 && siteAChestCount(level) == 0
                        && siteBChestCount(level) == 0 && siteCChestCount(level) == 0
                        && citizenTargetTotal(level) == 0 && targetDropCount(level) == 0,
                "triple partial stock not conserved: " + stateSummary(level));
        check(countItemEvents("carry-recovered", targetItem) == 1,
                "triple resume did not recover one carried real item");
        verifyTripleEventEvidence(level, 1, 2, true);
    }

    private void verifyTripleWaitStable(ServerLevel level, boolean logWait) {
        check(siteA.status == BuildingStatus.CONSTRUCTION && siteB.status == BuildingStatus.CONSTRUCTION
                        && siteC.status == BuildingStatus.CONSTRUCTION
                        && siteA.placedSteps == firstIndexA + 1 && siteB.placedSteps == firstIndexB + 1
                        && siteC.placedSteps == firstIndexC + 1 && activePlacedTriple(level) == 3
                        && completions(siteA) == 0 && completions(siteB) == 0 && completions(siteC) == 0,
                "triple wait state changed under shortage: " + stateSummary(level));
        check(externalSupplied == 3 && warehouseTargetCount(level) == 0
                        && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                        && siteCChestCount(level) == 0 && haulerTargetCount(level) == 0
                        && citizenTargetTotal(level) == 0 && targetDropCount(level) == 0,
                "triple shortage leaked or duplicated stock: " + stateSummary(level));
        if (logWait) {
            CitizenEntity hauler = findCitizen(level, haulerId);
            check(hauler != null, "triple wait lost hauler");
            String activity = hauler.activity() == null ? "" : hauler.activity();
            check(activity.contains("等待共享仓库补料"),
                    "triple shortage was not observable as waiting: " + activity);
            note("MULTISITE TRIPLE partial-wait PASS heldTicks=" + (ticks - triplePartialTick)
                    + " placed=3/6 sites=1/1/1 warehouse=0 external=3 activity=" + activity);
        }
    }

    private void verifyTripleFinal(ServerLevel level) {
        check(siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE
                        && siteC.status == BuildingStatus.COMPLETE,
                "triple sites are not all complete: " + stateSummary(level));
        check(siteA.placedSteps == siteA.totalSteps && siteB.placedSteps == siteB.totalSteps
                        && siteC.placedSteps == siteC.totalSteps
                        && siteA.buildTasks.isEmpty() && siteB.buildTasks.isEmpty() && siteC.buildTasks.isEmpty(),
                "triple completion numerator/legacy queue mismatch");
        check(completions(siteA) == 1 && completions(siteB) == 1 && completions(siteC) == 1,
                "triple completion history mismatch: " + completions(siteA) + "/" + completions(siteB)
                        + "/" + completions(siteC));
        check(activePlacedA(level) == 2 && activePlacedB(level) == 2 && activePlacedC(level) == 2
                        && activePlacedTriple(level) == 6,
                "triple active targets not all placed: " + activePlacedTriple(level) + "/6");
        check(externalSupplied == 6 && externalSuppliedB == 0,
                "triple external supply mismatch: " + externalSupplied + "/" + externalSuppliedB);
        int accounted = activePlacedTriple(level) + warehouseTargetCount(level)
                + siteAChestCount(level) + siteBChestCount(level) + siteCChestCount(level)
                + citizenTargetTotal(level) + targetDropCount(level);
        check(warehouseTargetCount(level) == 0 && siteAChestCount(level) == 0
                        && siteBChestCount(level) == 0 && siteCChestCount(level) == 0
                        && citizenTargetTotal(level) == 0 && targetDropCount(level) == 0
                        && accounted == 6,
                "triple final stock not conserved: accounted=" + accounted + " " + stateSummary(level));
        verifyTripleEventEvidence(level, 2, 5, true);
        note("MULTISITE TRIPLE verified final placedA=" + siteA.placedSteps + "/" + siteA.totalSteps
                + " placedB=" + siteB.placedSteps + "/" + siteB.totalSteps
                + " placedC=" + siteC.placedSteps + "/" + siteC.totalSteps
                + " history=1/1/1 active=6/6 prebuilt=273x3 external=6 warehouse=0 chests=0 drops=0");
    }

    private void verifyTripleEventEvidence(ServerLevel level, int perSite, int expectedPickups,
                                           boolean requireRecovered) {
        Set<Long> warehousePositions = new HashSet<>();
        for (Container container : warehouseContainers(level)) {
            if (container instanceof BlockEntity blockEntity) {
                warehousePositions.add(blockEntity.getBlockPos().asLong());
            }
        }
        check(!warehousePositions.isEmpty(), "triple warehouse positions missing from evidence");
        String idA = siteA.id.toString();
        String idB = siteB.id.toString();
        String idC = siteC.id.toString();
        int pickups = 0;
        int deliveredA = 0;
        int deliveredB = 0;
        int deliveredC = 0;
        int fetchedA = 0;
        int fetchedB = 0;
        int fetchedC = 0;
        int placedA = 0;
        int placedB = 0;
        int placedC = 0;
        boolean recovered = false;
        placeActors.clear();
        for (NewTownLogistics.Event event : events) {
            long pos = new BlockPos(event.x(), event.y(), event.z()).asLong();
            switch (event.action()) {
                case "requested" -> {
                    check((idA.equals(event.siteId()) || idB.equals(event.siteId()) || idC.equals(event.siteId()))
                                    && expectedSiteItem(event.siteId()).equals(event.itemId()),
                            "triple requested event has wrong site/item: " + event);
                }
                case "picked-up" -> {
                    pickups++;
                    check(haulerId.equals(event.actorId()), "triple non-hauler pickup: " + event);
                    check(targetItem.equals(event.itemId()) && warehousePositions.contains(pos),
                            "triple pickup was not from a real warehouse container: " + event);
                }
                case "delivered" -> {
                    check(targetItem.equals(event.itemId()) && haulerId.equals(event.actorId()),
                            "triple delivery wrong item/actor: " + event);
                    if (idA.equals(event.siteId())) {
                        deliveredA++;
                        check(siteAChest.asLong() == pos, "triple A delivery wrong chest: " + event);
                    } else if (idB.equals(event.siteId())) {
                        deliveredB++;
                        check(siteBChest.asLong() == pos, "triple B delivery wrong chest: " + event);
                    } else if (idC.equals(event.siteId())) {
                        deliveredC++;
                        check(siteCChest.asLong() == pos, "triple C delivery wrong chest: " + event);
                    } else {
                        throw new AssertionError("triple delivery named unknown site: " + event);
                    }
                }
                case "fetched" -> {
                    check(targetItem.equals(event.itemId()) && builderIds.contains(event.actorId()),
                            "triple fetch wrong item/actor: " + event);
                    if (idA.equals(event.siteId())) {
                        fetchedA++;
                        check(siteAChest.asLong() == pos, "triple A fetch wrong chest: " + event);
                    } else if (idB.equals(event.siteId())) {
                        fetchedB++;
                        check(siteBChest.asLong() == pos, "triple B fetch wrong chest: " + event);
                    } else if (idC.equals(event.siteId())) {
                        fetchedC++;
                        check(siteCChest.asLong() == pos, "triple C fetch wrong chest: " + event);
                    } else {
                        throw new AssertionError("triple fetch named unknown site: " + event);
                    }
                }
                case "placed" -> {
                    check(targetItem.equals(event.itemId()) && builderIds.contains(event.actorId()),
                            "triple place wrong item/actor: " + event);
                    if (idA.equals(event.siteId())) {
                        placedA++;
                        check(pos == targetA1.asLong() || pos == targetA2.asLong(),
                                "triple A placed outside active target: " + event);
                    } else if (idB.equals(event.siteId())) {
                        placedB++;
                        check(pos == targetB1.asLong() || pos == targetB2.asLong(),
                                "triple B placed outside active target: " + event);
                    } else if (idC.equals(event.siteId())) {
                        placedC++;
                        check(pos == targetC1.asLong() || pos == targetC2.asLong(),
                                "triple C placed outside active target: " + event);
                    } else {
                        throw new AssertionError("triple placement named unknown site: " + event);
                    }
                    placeActors.computeIfAbsent(event.siteId(), ignored -> new LinkedHashSet<>())
                            .add(event.actorId());
                }
                case "carry-recovered" -> {
                    recovered = true;
                    check(haulerId.equals(event.actorId()) && targetItem.equals(event.itemId()),
                            "triple recovery wrong actor/item: " + event);
                    check(idA.equals(event.siteId()) || idB.equals(event.siteId()) || idC.equals(event.siteId()),
                            "triple recovery unknown site: " + event);
                }
                default -> {
                }
            }
        }
        check(pickups == expectedPickups, "triple pickup event count expected=" + expectedPickups
                + " actual=" + pickups);
        check(deliveredA == perSite && deliveredB == perSite && deliveredC == perSite,
                "triple delivery counts expected=" + perSite + " actual="
                        + deliveredA + "/" + deliveredB + "/" + deliveredC);
        check(fetchedA == perSite && fetchedB == perSite && fetchedC == perSite,
                "triple fetch counts expected=" + perSite + " actual="
                        + fetchedA + "/" + fetchedB + "/" + fetchedC);
        check(placedA == perSite && placedB == perSite && placedC == perSite,
                "triple place counts expected=" + perSite + " actual="
                        + placedA + "/" + placedB + "/" + placedC);
        Set<String> actorsA = placeActors.getOrDefault(idA, Set.of());
        Set<String> actorsB = placeActors.getOrDefault(idB, Set.of());
        Set<String> actorsC = placeActors.getOrDefault(idC, Set.of());
        check(actorsA.size() == 1 && actorsB.size() == 1 && actorsC.size() == 1,
                "each triple site must have one stable real builder: A=" + actorsA + " B=" + actorsB
                        + " C=" + actorsC);
        Set<String> allActors = new LinkedHashSet<>();
        allActors.addAll(actorsA);
        allActors.addAll(actorsB);
        allActors.addAll(actorsC);
        check(allActors.size() == 3, "three triple sites did not use three distinct builders: " + allActors);
        if (requireRecovered) {
            check(recovered, "triple restart did not recover a carried real item route");
        }
        note("MULTISITE TRIPLE evidence pickups=" + pickups + " delivered=" + deliveredA + "/" + deliveredB
                + "/" + deliveredC + " fetched=" + fetchedA + "/" + fetchedB + "/" + fetchedC
                + " placed=" + placedA + "/" + placedB + "/" + placedC
                + " actorsA=" + citizenLabel(level, actorsA.iterator().next())
                + " actorsB=" + citizenLabel(level, actorsB.iterator().next())
                + " actorsC=" + citizenLabel(level, actorsC.iterator().next())
                + " recovered=" + recovered);
    }

    private void monitorNotice(ServerLevel level, MinecraftServer server) {
        pollEvents(level);
        updateProgress(level);
        if ("available".equals(noticeMode)) {
            check(shortageNoticeEvents().isEmpty(),
                    "mayor notice fired while real site/warehouse stock was available: "
                            + shortageNoticeEvents());
            monitorNoticeAvailable(level, server);
            return;
        }
        monitorNoticeMissing(level, server);
    }

    private void monitorNoticeAvailable(ServerLevel level, MinecraftServer server) {
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("MULTISITE NOTICE available both sites complete; stability window started");
            } else if (ticks >= completeTick + 20) {
                check(shortageNoticeEvents().isEmpty(),
                        "available-stock fixture emitted mayor shortage notice: " + shortageNoticeEvents());
                verifyFinalState(level, 4, 0, false);
                verifyNoticeAvailableEvents();
                note("MULTISITE NOTICE available PASS notices=0 placed=4/4 history=1/1 external=4"
                        + " siteChestA=0 warehouse=0 drops=0");
                freezeAndFinish(server, "PASS NOTICE-AVAILABLE tick=" + ticks
                        + " notices=0 external=4 history=1/1");
            }
        }
        checkStall(level, "notice-available-completion");
    }

    private void monitorNoticeMissing(ServerLevel level, MinecraftServer server) {
        if (!noticeCaptured) {
            List<NewTownLogistics.Event> notices = shortageNoticeEvents();
            if (hasRequest(siteA) && hasRequest(siteB) && notices.size() >= 2) {
                check(notices.size() == 2, "unexpected shortage notices before hold: " + notices.size());
                NewTownLogistics.Event first = notices.get(0);
                NewTownLogistics.Event second = notices.get(1);
                verifyNoticeEvent(level, first, siteA);
                verifyNoticeEvent(level, second, siteB);
                check(warehouseTargetCount(level) == 0 && siteAChestCount(level) == 0
                                && siteBChestCount(level) == 0 && haulerTargetCount(level) == 0
                                && citizenTargetTotal(level) == 0 && activePlaced(level) == 0
                                && completions(siteA) == 0 && completions(siteB) == 0,
                        "shortage notice fired although real stock existed: " + stateSummary(level));
                verifyNoticeUi(level, server);
                noticeCaptured = true;
                noticeHoldStartTick = ticks;
                lastProgressTick = ticks;
                note("MULTISITE NOTICE missing captured notices=2 sites=2 requestCount=1 item="
                        + targetItem + " warehouse=0 active=0/4 external=0");
            }
            checkStall(level, "notice-waiting-shortage");
            return;
        }
        if (!noticeSupplied) {
            if (ticks < noticeHoldStartTick + 40) {
                verifyNoticeHold(level);
                return;
            }
            verifyNoticeHold(level);
            note("MULTISITE NOTICE shortage hold PASS ticks=" + (ticks - noticeHoldStartTick)
                    + " notices=" + shortageNoticeEvents().size() + " warehouse=0 active=0/4");
            supplyWarehouse(level, 4, "notice requested restock");
            noticeSupplied = true;
            return;
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("MULTISITE NOTICE missing both sites complete; stability window started");
            } else if (ticks >= completeTick + 20) {
                check(shortageNoticeEvents().size() == 2,
                        "shortage notices changed after restock: " + shortageNoticeEvents().size());
                verifyFinalState(level, 4, 2, false);
                note("MULTISITE NOTICE missing final notices=2 placed=4/4 history=1/1 external=4"
                        + " warehouse=0 chests=0 hauler=0 drops=0");
                freezeAndFinish(server, "PASS NOTICE-MISSING tick=" + ticks
                        + " notices=2 external=4 history=1/1");
            }
        }
        checkStall(level, "notice-waiting-completion");
    }

    private List<NewTownLogistics.Event> shortageNoticeEvents() {
        return events.stream().filter(e -> "shortage-notice".equals(e.action())).toList();
    }

    private void verifyNoticeEvent(ServerLevel level, NewTownLogistics.Event event, BuildingInstance site) {
        check(site.id.toString().equals(event.siteId()), "notice named wrong site: " + event);
        check(expectedSiteItem(event.siteId()).equals(event.itemId()), "notice named wrong item: " + event);
        check(event.count() == 1, "notice count should be the one-item NPC request: " + event);
        check(builderIds.contains(event.actorId()), "notice actor is not a real builder: " + event);
        String coords = "(" + site.originX + ", " + site.originY + ", " + site.originZ + ")";
        String material = TownManager.formatMaterials(new LinkedHashMap<>(Map.of(targetItem, 1)));
        check(event.detail().contains("recipient=" + town.founder), "notice was not bound to mayor/founder: "
                + event.detail());
        check(event.detail().contains(site.typeName()) && event.detail().contains(coords)
                        && event.detail().contains(material),
                "notice did not identify site/item/count: " + event.detail());
        note("MULTISITE NOTICE event site=" + siteLabel(event.siteId()) + " item=" + event.itemId()
                + " count=" + event.count() + " actor=" + citizenLabel(level, event.actorId())
                + " detail=" + event.detail());
    }

    private void verifyNoticeUi(ServerLevel level, MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        CompoundTag snapshot = TownManager.createSnapshot(player, town);
        net.minecraft.nbt.ListTag sites = snapshot.getList("sites", 10);
        int shown = 0;
        for (int i = 0; i < sites.size(); i++) {
            CompoundTag siteTag = sites.getCompound(i);
            net.minecraft.nbt.ListTag mats = siteTag.getList("materials", 10);
            for (int j = 0; j < mats.size(); j++) {
                CompoundTag mat = mats.getCompound(j);
                if (targetItem.equals(mat.getString("item")) && mat.getInt("lack") > 0
                        && mat.getInt("need") > 0) {
                    shown++;
                    break;
                }
            }
        }
        check(shown >= 2, "existing town site UI did not expose both material gaps: shown=" + shown);
        note("MULTISITE NOTICE UI snapshot tab=5 sites=" + sites.size() + " targetGapSites=" + shown
                + " item=" + targetItem);
    }

    private void verifyNoticeHold(ServerLevel level) {
        check(shortageNoticeEvents().size() == 2,
                "same shortage spammed mayor while waiting: " + shortageNoticeEvents().size());
        check(warehouseTargetCount(level) == 0 && siteAChestCount(level) == 0
                        && siteBChestCount(level) == 0 && haulerTargetCount(level) == 0
                        && citizenTargetTotal(level) == 0 && targetDropCount(level) == 0
                        && activePlaced(level) == 0 && completions(siteA) == 0 && completions(siteB) == 0,
                "shortage wait state changed before restock: " + stateSummary(level));
    }

    private void verifyNoticeAvailableEvents() {
        int pickups = 0;
        int fetchedA = 0;
        int fetchedB = 0;
        int placedA = 0;
        int placedB = 0;
        String idA = siteA.id.toString();
        String idB = siteB.id.toString();
        for (NewTownLogistics.Event event : events) {
            switch (event.action()) {
                case "picked-up" -> pickups++;
                case "fetched" -> {
                    if (idA.equals(event.siteId())) fetchedA++;
                    if (idB.equals(event.siteId())) fetchedB++;
                }
                case "placed" -> {
                    if (idA.equals(event.siteId())) placedA++;
                    if (idB.equals(event.siteId())) placedB++;
                }
                default -> {
                }
            }
        }
        check(pickups >= 2, "warehouse source did not perform real pickups for the non-prefilled site: "
                + pickups);
        check(fetchedA == 2 && fetchedB == 2 && placedA == 2 && placedB == 2,
                "available fixture did not complete both active steps: fetched=" + fetchedA + "/" + fetchedB
                        + " placed=" + placedA + "/" + placedB);
        note("MULTISITE NOTICE available evidence pickups=" + pickups + " fetched=" + fetchedA + "/" + fetchedB
                + " placed=" + placedA + "/" + placedB + " notices=0");
    }

    private void monitorGather(ServerLevel level, MinecraftServer server) {
        pollGatherEvents(level);
        if (siteA == null) {
            return;
        }
        int chest = siteAChestCount(level);
        int carried = citizenTargetTotal(level);
        if (chest > 0) {
            gatherSeenChestStock = true;
        }
        if (carried > 0) {
            gatherSeenWorkerStock = true;
        }
        boolean sourcePresent = gatherSourcePresent(level);
        if (!sourcePresent) {
            gatherHarvested = true;
        }
        String signature = siteA.status + ":" + siteA.placedSteps + ":" + chest + ":" + carried + ":" + sourcePresent;
        if (!signature.equals(lastSignature)) {
            lastSignature = signature;
            lastProgressTick = ticks;
        }
        if ("reachable".equals(gatherMode)) {
            monitorGatherReachable(level, server);
        } else {
            monitorGatherBlocked(level, server);
        }
    }

    private void monitorGatherReachable(ServerLevel level, MinecraftServer server) {
        check(clientNotices.isEmpty(), "mayor shortage notice fired while reachable logs existed: " + clientNotices);
        check(gatherNoticeEventCount() == 0, "gather fallback emitted a shortage event despite reachable log");
        if (siteA.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                verifyGatherFinal(level, false);
                note("GATHER reachable site completed; stability window started");
            } else if (ticks >= completeTick + 20) {
                verifyGatherFinal(level, false);
                note("GATHER reachable PASS notices=0 harvested=" + gatherHarvested
                        + " workerStock=" + gatherSeenWorkerStock + " chestStock=" + gatherSeenChestStock
                        + " placed=1/1 history=1");
                freezeAndFinish(server, "PASS GATHER-REACHABLE tick=" + ticks
                        + " notices=0 harvested=1 placed=1/1 history=1");
            }
        }
        checkGatherTimeout(level, "reachable");
    }

    private void monitorGatherBlocked(ServerLevel level, MinecraftServer server) {
        if (!gatherPlayerSupplied) {
            int notices = gatherNoticeEventCount();
            if (notices == 1 && clientNotices.size() == 1) {
                NewTownLogistics.Event event = gatherEvents.stream()
                        .filter(e -> "shortage-notice".equals(e.action())).findFirst().orElseThrow();
                verifyGatherNotice(event);
                check(siteA.status == BuildingStatus.CONSTRUCTION && siteA.placedSteps == 0
                                && !targetBuilt(level, siteA, firstIndexA)
                                && gatherSourcePresent(level) && siteAChestCount(level) == 0
                                && citizenTargetTotal(level) == 0,
                        "blocked gather state changed before player supply: source=" + gatherSourcePresent(level)
                                + " placed=" + siteA.placedSteps + " chest=" + siteAChestCount(level));
                if (gatherNoticeTick < 0) {
                    gatherNoticeTick = ticks;
                    note("GATHER blocked notice visible notices=1 clientChat=" + clientNotices.get(0));
                }
                if (ticks < gatherNoticeTick + 40) {
                    return;
                }
                Container chest = TownStorage.containerAt(level, siteAChest);
                check(chest != null, "blocked gather site chest missing");
                int left = TownStorage.insert(List.of(chest), new ItemStack(targetItemObj, 1));
                check(left == 0, "blocked gather player supply rejected: leftover=" + left);
                chest.setChanged();
                gatherPlayerSupplied = true;
                note("GATHER blocked player supplied 1 real " + targetItem
                        + " into site chest after notice hold=" + (ticks - gatherNoticeTick));
                return;
            }
            check(notices <= 1 && clientNotices.size() <= 1,
                    "blocked gather emitted duplicate notices: server=" + notices + " client=" + clientNotices);
            checkGatherTimeout(level, "blocked-waiting-notice");
            return;
        }
        check(gatherNoticeEventCount() == 1 && clientNotices.size() == 1,
                "blocked gather notice changed after supply: server=" + gatherNoticeEventCount()
                        + " client=" + clientNotices);
        if (siteA.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                verifyGatherFinal(level, true);
                note("GATHER blocked site completed after real player supply; stability window started");
            } else if (ticks >= completeTick + 20) {
                verifyGatherFinal(level, true);
                note("GATHER blocked PASS notices=1 playerSupplied=1 placed=1/1 history=1"
                        + " sealedSourceRemaining=true");
                freezeAndFinish(server, "PASS GATHER-BLOCKED tick=" + ticks
                        + " notices=1 playerSupplied=1 placed=1/1 history=1");
            }
        }
        checkGatherTimeout(level, "blocked-after-supply");
    }

    private void checkGatherTimeout(ServerLevel level, String stage) {
        if (ticks > 20 + STALL_TICKS) {
            finish("FAIL STALL gather-" + stage + " ticks=" + ticks + " placed=" + siteA.placedSteps
                    + "/" + siteA.totalSteps + " status=" + siteA.status + " source=" + gatherSourcePresent(level)
                    + " chest=" + siteAChestCount(level) + " carried=" + citizenTargetTotal(level)
                    + " serverNotices=" + gatherNoticeEventCount() + " clientNotices=" + clientNotices);
        }
    }

    private void pollGatherEvents(ServerLevel level) {
        List<NewTownLogistics.Event> all = NewTownLive.gatherNoticeEvents(level, siteA.id);
        while (seenGatherEvents < all.size()) {
            NewTownLogistics.Event event = all.get(seenGatherEvents++);
            gatherEvents.add(event);
            note("GATHER EVENT action=" + event.action() + " site=" + event.siteId()
                    + " item=" + event.itemId() + " count=" + event.count()
                    + " detail=" + event.detail());
        }
    }

    private int gatherNoticeEventCount() {
        return (int) gatherEvents.stream().filter(e -> "shortage-notice".equals(e.action())).count();
    }

    private void verifyGatherNotice(NewTownLogistics.Event event) {
        check(siteA.id.toString().equals(event.siteId()), "gather notice named wrong site: " + event);
        check(targetItem.equals(event.itemId()), "gather notice named wrong item: " + event);
        check(event.count() == 1, "gather notice count must be one: " + event);
        String material = TownManager.formatMaterials(new LinkedHashMap<>(Map.of(targetItem, 1)));
        String coords = "(" + siteA.originX + ", " + siteA.originY + ", " + siteA.originZ + ")";
        check(event.detail().contains("recipient=" + town.founder), "gather notice not bound to mayor: "
                + event.detail());
        check(event.detail().contains(siteA.typeName()) && event.detail().contains(coords)
                        && event.detail().contains(material),
                "gather notice missing site/item/count: " + event.detail());
        check(clientNotices.getFirst().contains("镇长补给请求")
                        && clientNotices.getFirst().contains(material),
                "client-visible gather notice missing detail: " + clientNotices);
    }

    private boolean gatherSourcePresent(ServerLevel level) {
        if (gatherSources.isEmpty()) {
            return false;
        }
        var block = BuiltInRegistries.BLOCK.get(ResourceLocation.tryParse(targetItem));
        return block != Blocks.AIR && level.getBlockState(gatherSources.getFirst()).is(block);
    }

    private int gatherDropCount(ServerLevel level) {
        if (town == null || siteA == null || targetItemObj == null) {
            return 0;
        }
        int minX = Math.min(siteA.originX, town.center.getX()) - 32;
        int minZ = Math.min(siteA.originZ, town.center.getZ()) - 32;
        int maxX = Math.max(siteA.originX + 32, town.center.getX() + 32);
        int maxZ = Math.max(siteA.originZ + 32, town.center.getZ() + 32);
        int maxY = Math.max(siteA.originY, town.center.getY()) + 24;
        AABB box = new AABB(minX, level.getMinBuildHeight(), minZ, maxX, maxY, maxZ);
        int total = 0;
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (drop.getItem().is(targetItemObj)) {
                total += drop.getItem().getCount();
            }
        }
        return total;
    }

    private void verifyGatherFinal(ServerLevel level, boolean blocked) {
        check(siteA.status == BuildingStatus.COMPLETE, "gather site is not complete: " + siteA.status);
        check(siteA.placedSteps == 1 && siteA.totalSteps == 1,
                "gather completion numerator mismatch: " + siteA.placedSteps + "/" + siteA.totalSteps);
        check(completions(siteA) == 1, "gather completion history count=" + completions(siteA));
        check(siteA.buildTasks.stream().allMatch(t -> t.done && t.steps.isEmpty()),
                "gather buildTasks not exhausted");
        check(targetBuilt(level, siteA, firstIndexA), "gather target was not built");
        check(TownStructures.equivalent(level.getBlockState(targetA2), gatherTargetState2),
                "gather prebuilt second fixture cell changed");
        check(siteAChestCount(level) == 0 && citizenTargetTotal(level) == 0 && gatherDropCount(level) == 0,
                "gather final stock not conserved: chest=" + siteAChestCount(level)
                        + " carried=" + citizenTargetTotal(level) + " drops=" + gatherDropCount(level));
        if (blocked) {
            check(gatherSourcePresent(level), "blocked log was unexpectedly removed by runtime");
            check(gatherPlayerSupplied && gatherNoticeEventCount() == 1 && clientNotices.size() == 1,
                    "blocked gather notice/supply evidence missing");
        } else {
            check(!gatherSourcePresent(level) && gatherHarvested,
                    "reachable log was not harvested by runtime");
            check(gatherSeenWorkerStock && gatherSeenChestStock,
                    "real log->worker->site-chest production was not observed: worker=" + gatherSeenWorkerStock
                            + " chest=" + gatherSeenChestStock);
            check(clientNotices.isEmpty() && gatherNoticeEventCount() == 0,
                    "reachable gather unexpectedly prompted mayor");
        }
    }

    private void querySupply(MinecraftServer server) {
        ServerPlayer mayor = server.getPlayerList().getPlayers().getFirst();
        server.getCommands().performPrefixedCommand(mayor.createCommandSourceStack(), "civitas shortages");
    }

    private boolean supplyReply(int offset, int transit, int stock) {
        if (supplyChat.size() < offset + 3) return false;
        List<String> rows = supplyChat.subList(offset, offset + 2);
        for (BuildingInstance site : List.of(siteA, siteB)) {
            String location = site.typeName() + " (" + site.originX + ", " + site.originY + ", " + site.originZ + ")";
            check(rows.stream().anyMatch(row -> row.contains(location)
                    && row.contains(targetItemObj.getDescription().getString() + "×1")),
                    "missing site or item " + location + " in " + rows);
        }
        check(rows.stream().filter(row -> row.contains("在途")).count() == transit, "wrong transit rows " + rows);
        check(supplyChat.get(offset + 2).contains(targetItem + " 当前步需求 2 在途 " + transit
                + " 共享仓库存量 " + stock + " §a还需补入共享仓库 " + (2 - transit - stock)),
                "wrong shared stock accounting " + supplyChat);
        return true;
    }

    private void monitorFresh(ServerLevel level, MinecraftServer server) {
        pollEvents(level);
        updateProgress(level);
        if (!initialSupplied) {
            if (hasRequest(siteA) && hasRequest(siteB)) {
                if (listMode) {
                    if (!queriedEmpty) {
                        querySupply(server);
                        queriedEmpty = true;
                    }
                    if (!supplyReply(0, 0, 0)) {
                        checkStall(level, "waiting-mayor-list");
                        return;
                    }
                }
                initialSupplied = true;
                if (listMode) {
                    supplyWarehouse(level, 1, "partial shared stock");
                    querySupply(server);
                    supplyWarehouse(level, 1, "balance of both-site request");
                    querySupply(server);
                } else {
                    supplyWarehouse(level, midStop || carryStop ? 2 : 3, "both-site request");
                }
            }
            checkStall(level, "waiting-initial-request");
            return;
        }
        if (carryStop) {
            if (!carryMarkerSaved && !pickupEvents().isEmpty() && citizenTargetCount(level, haulerId) > 0) {
                check(externalSupplied == 2, "carry stop external supply mismatch: " + externalSupplied);
                check(warehouseTargetCount(level) == 1, "carry stop warehouse should retain one item");
                check(citizenTargetCount(level, haulerId) == 1, "carry stop hauler should carry one item");
                check(siteAChestCount(level) == 0 && siteBChestCount(level) == 0,
                        "carry stop site chests should still be empty");
                check(siteA.placedSteps == firstIndexA && siteB.placedSteps == firstIndexB,
                        "carry stop must happen before any active placement");
                checkConserved(level, 2, 0, 1, 1, 0);
                if (listMode) {
                    if (!queriedCargo) {
                        querySupply(server);
                        queriedCargo = true;
                    }
                    if (!supplyReply(3, 0, 1) || !supplyReply(6, 0, 2) || !supplyReply(9, 1, 1)) return;
                }
                carryMarkerSaved = true;
                saveMarker(level, "carry");
                note("MULTISITE carry-stop saved mode=carry warehouse=1 hauler=1 placed=0/4");
                freezeAndFinish(server, "PASS CARRYSTOP tick=" + ticks + " restart fixture ready " + run);
            }
            checkStall(level, "waiting-carry-pickup");
            return;
        }
        if (midStop) {
            if (siteA.status == BuildingStatus.CONSTRUCTION && siteB.status == BuildingStatus.CONSTRUCTION
                    && siteA.placedSteps == firstIndexA + 1 && siteB.placedSteps == firstIndexB + 1
                    && warehouseTargetCount(level) == 0 && haulerTargetCount(level) == 0
                    && siteAChestCount(level) == 0 && siteBChestCount(level) == 0) {
                checkConserved(level, 2, 2, 0, 0, 0);
                saveMarker(level, "mid");
                note("MULTISITE mid-stop saved mode=mid placed=2/4 warehouse=0 hauler=0");
                freezeAndFinish(server, "PASS MIDSTOP tick=" + ticks + " restart fixture ready " + run);
            }
            checkStall(level, "waiting-mid-progress");
            return;
        }
        if (!finalSupplied) {
            boolean completeA = siteA.status == BuildingStatus.COMPLETE;
            boolean completeB = siteB.status == BuildingStatus.COMPLETE;
            if (completeA ^ completeB) {
                BuildingInstance partial = completeA ? siteB : siteA;
                int partialFirst = completeA ? firstIndexB : firstIndexA;
                if (partial.status == BuildingStatus.CONSTRUCTION
                        && partial.placedSteps == partialFirst + 1
                        && warehouseTargetCount(level) == 0 && haulerTargetCount(level) == 0
                        && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                        && citizenTargetTotal(level) == 0) {
                    checkConserved(level, 3, 3, 0, 0, 0);
                    finalSupplied = true;
                    note("MULTISITE partial-stock proof oneComplete=" + (completeA ? "siteA" : "siteB")
                            + " otherPlaced=1/2 warehouse=0 supplied=3");
                    supplyWarehouse(level, 1, "remaining-site request");
                }
            }
            checkStall(level, "waiting-partial-proof");
            return;
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("MULTISITE both sites complete; waiting 20 ticks for duplicate settlement check");
            } else if (ticks >= completeTick + 20) {
                verifyFinalState(level, 4, 2, false);
                saveMarker(level, "complete");
                note("MULTISITE complete evidence external=4 placed=4 warehouse=0 chests=0 hauler=0 drops=0");
                freezeAndFinish(server, "PASS COMPLETE tick=" + ticks + " restart fixture ready " + run);
            }
        }
        checkStall(level, "waiting-final-completion");
    }

    private boolean readMixedList(ServerLevel level, MinecraftServer server, int rows) {
        if (panelMode) {
            if (!panelOpened) {
                ServerPlayer mayor = server.getPlayerList().getPlayers().getFirst();
                var member = town.members.get(mayor.getUUID());
                var role = member.role;
                try {
                    member.role = com.civitas.town.Member.Role.OFFICIAL;
                    check(!com.civitas.town.SupplyReport.allowed(mayor, town)
                            && com.civitas.town.SupplyReport.groups(mayor, town).isEmpty(), "official saw private data");
                } finally {
                    member.role = role;
                }
                note("PANEL official denied; opening civitas gui");
                server.getCommands().performPrefixedCommand(mayor.createCommandSourceStack(), "civitas gui");
                panelOpened = true;
            }
            CompoundTag reply = panel;
            if (reply == null) return false;
            var groups = reply.getList("supplies", 10);
            if (groups.size() != rows / 2) return false;
            for (var entry : groups) {
                var group = (CompoundTag) entry;
                if (group.getInt("missing") != 1 || !group.contains("box")) return false;
            }
        }
        if (!awaitingList) {
            supplyChat.clear();
            querySupply(server);
            awaitingList = true;
        }
        checkStall(level, "mixed-list-reply-" + mixedStage);
        if (supplyChat.size() < rows) return false;
        check(supplyChat.size() == rows, "unexpected supply rows " + supplyChat);
        awaitingList = false;
        return true;
    }

    private SupplyContainer listedBox(ServerLevel level, boolean forB, int stock) {
        BuildingInstance site = forB ? siteB : siteA;
        Item item = forB ? targetItemBObj : targetItemObj;
        String id = forB ? targetItemB : targetItem;
        String location = site.typeName() + " (" + site.originX + ", " + site.originY + ", " + site.originZ + ")";
        check(supplyChat.stream().anyMatch(row -> row.contains(location)
                && row.contains(item.getDescription().getString() + "×1") && row.contains("待送")),
                "missing waiting site " + location + " " + supplyChat);
        String summary = supplyChat.stream().filter(row -> row.contains(id + " 当前步需求 1 在途 0 共享仓库存量 "
                + stock + " §a还需补入共享仓库 " + (1 - stock))).findFirst()
                .orElseThrow(() -> new AssertionError("wrong per-item totals " + supplyChat));
        if (stock == 1) {
            check(!summary.contains("建议投放箱"), "stocked item still requests delivery");
            return null;
        }
        if (panelMode) {
            var groups = panel.getList("supplies", 10);
            boolean match = false;
            for (var entry : groups) {
                var group = (CompoundTag) entry;
                var sites = group.getList("sites", 10);
                if (id.equals(group.getString("item")) && sites.size() == 1
                        && sites.getCompound(0).getString("location").equals(location)
                        && !sites.getCompound(0).getBoolean("carried") && group.getInt("missing") == 1
                        && group.getInt("stock") == 0 && group.getInt("transit") == 0
                        && summary.endsWith("建议投放箱 (" + group.getString("box") + ")")) match = true;
            }
            check(match, "panel and command disagree " + panel);
        }
        for (Container box : warehouseContainers(level)) {
            if (box instanceof BlockEntity block && summary.endsWith("建议投放箱 (" + block.getBlockPos().toShortString() + ")")) {
                return new SupplyContainer(box, block.getBlockPos());
            }
        }
        throw new AssertionError("no real warehouse box matches " + summary);
    }

    private void verifyMixedStock(ServerLevel level) {
        check(externalSupplied == 0 && externalSuppliedB == 1 && warehouseItemCount(level, targetItem) == 0
                && warehouseItemCount(level, targetItemB) == 1 && activePlaced(level) == 0
                && completions(siteA) == 0 && completions(siteB) == 0, "mixed stock changed " + stateSummary(level));
        for (String id : List.of(targetItem, targetItemB)) {
            check(citizenItemTotal(level, id) == 0 && TownStorage.countSite(level, siteA, id) == 0
                    && TownStorage.countSite(level, siteB, id) == 0 && targetDropCount(level, itemOrNull(id)) == 0,
                    "unaccounted mixed material " + id);
        }
    }

    private void monitorMixed(ServerLevel level, MinecraftServer server) {
        checkStall(level, "mixed-list-" + mixedStage);
        if (ticks % 200 == 0) note("MIXED stage=" + mixedStage + " " + stateSummary(level));
        if (mixedStage == 0) {
            if (!NewTownLive.logisticsBodyReady(level, haulerId)) {
                if (ticks % 10 == 1) note("MIXED waiting for navigation " + NewTownLive.logisticsBodySnapshot(level, haulerId));
                return;
            }
            if (!hasRequest(siteA) || !hasRequest(siteB) || !readMixedList(level, server, 4)) return;
            listedBox(level, false, 0);
            if (resume == null) {
                supplyItem(level, targetItemBObj, targetItemB, 1, true, "first B request", listedBox(level, true, 0));
                verifyMixedStock(level);
                if (panelMode) {
                    mixedStage++;
                    return;
                }
                saveMarker(level, "mixed-list");
                freezeAndFinish(server, "PASS MIXED-STOCK restart fixture ready " + run);
                return;
            }
            listedBox(level, true, 1);
            mixedStage++;
        } else if (mixedStage == 1) {
            if (activePlacedB(level) != 1 || !readMixedList(level, server, 4)) return;
            listedBox(level, false, 0);
            supplyItem(level, targetItemBObj, targetItemB, 1, true, "second B request", listedBox(level, true, 0));
            mixedStage++;
        } else if (mixedStage == 2 || mixedStage == 3) {
            if (siteB.status != BuildingStatus.COMPLETE || activePlacedA(level) != mixedStage - 2
                    || !readMixedList(level, server, 2)) return;
            check(completions(siteB) == 1 && activePlacedB(level) == 2 && completions(siteA) == 0,
                    "B should finish while A waits");
            note("MIXED B complete, A placed=" + activePlacedA(level) + " externalA=" + externalSupplied);
            supplyItem(level, targetItemObj, targetItem, 1, false, "remaining A request", listedBox(level, false, 0));
            mixedStage++;
        } else if (siteA.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) completeTick = ticks;
            if (ticks < completeTick + 20 || !readMixedList(level, server, 1)) return;
            check(supplyChat.getFirst().contains("当前没有待送"), "stale mixed list " + supplyChat);
            verifyFourBFinal(level, 2);
            check(TownStorage.countSite(level, siteA, targetItemB) == 0 && TownStorage.countSite(level, siteB, targetItem) == 0,
                    "mixed delivery in wrong chest");
            if (panelMode) {
                check(flippedPanel && sawTransit && panel.getList("supplies", 10).isEmpty(), "missing panel evidence");
                note("PANEL paged=true transit=true empty=true");
            }
            freezeAndFinish(server, "PASS MIXED-LIST tick=" + ticks + " historyA=1 historyB=1");
        }
    }

    private void monitorFourB(ServerLevel level, MinecraftServer server) {
        pollEvents(level);
        updateProgress(level);
        if (mixedList) {
            monitorMixed(level, server);
            return;
        }
        if ("path-before".equals(fourBMode)) {
            monitorFourBPathBefore(level, server);
            return;
        }
        if ("path-after-pickup".equals(fourBMode)) {
            monitorFourBPathAfterPickup(level, server);
            return;
        }
        if ("path-after-pickup-restart".equals(fourBMode)) {
            monitorFourBPathAfterPickupRestart(level, server);
            return;
        }
        if (!"starvation".equals(fourBMode) && !"unreachable".equals(fourBMode)
                && !"carry-blocked".equals(fourBMode)) {
            throw new AssertionError("unknown 4B mode: " + fourBMode);
        }
        if (!fourBInitialSupplied) {
            if (hasRequest(siteA) && hasRequest(siteB)) {
                fourBInitialSupplied = true;
                if ("starvation".equals(fourBMode)) {
                    supplyItem(level, targetItemBObj, targetItemB, 2, true, "4b starvation B only");
                } else if ("unreachable".equals(fourBMode)) {
                    supplyItem(level, targetItemObj, targetItem, 2, false, "4b unreachable A stocked");
                    supplyItem(level, targetItemBObj, targetItemB, 2, true, "4b unreachable B stocked");
                } else {
                    supplyItem(level, targetItemObj, targetItem, 2, false, "4b carry-blocked A initial");
                }
            }
            checkStall(level, "4b-waiting-initial-request");
            return;
        }
        if ("starvation".equals(fourBMode)) {
            if (!fourBStarvationChecked) {
                if (siteB.status == BuildingStatus.COMPLETE && completions(siteB) == 1
                        && siteA.status == BuildingStatus.CONSTRUCTION
                        && siteA.placedSteps == firstIndexA
                        && activePlacedA(level) == 0 && activePlacedB(level) == 2) {
                    check(externalSupplied == 0 && externalSuppliedB == 2,
                            "starvation supply accounting mismatch: " + externalSupplied + "/" + externalSuppliedB);
                    check(completions(siteA) == 0, "starved site A settled early");
                    check(warehouseItemCount(level, targetItem) == 0
                                    && warehouseItemCount(level, targetItemB) == 0
                                    && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                                    && citizenItemTotal(level, targetItem) == 0
                                    && citizenItemTotal(level, targetItemB) == 0
                                    && targetDropCount(level, targetItemObj) == 0
                                    && targetDropCount(level, targetItemBObj) == 0,
                            "starvation material not conserved after B completion");
                    fourBStarvationChecked = true;
                    note("MULTISITE 4B starvation proof siteB complete=2/2 historyB=1 siteA placed=0/2 waiting"
                            + " externalA=0 externalB=2 warehouseA=0 warehouseB=0");
                    supplyItem(level, targetItemObj, targetItem, 2, false, "4b starvation release A");
                }
                checkStall(level, "4b-starvation-waiting-B");
                return;
            }
            if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
                if (completeTick < 0) {
                    completeTick = ticks;
                    note("MULTISITE 4B starvation both complete; stability window started");
                } else if (ticks >= completeTick + 20) {
                    verifyFourBFinal(level, 2);
                    freezeAndFinish(server, "PASS 4B-STARVATION tick=" + ticks + " historyA=1 historyB=1");
                }
            }
            checkStall(level, "4b-starvation-waiting-final");
            return;
        }
        if ("unreachable".equals(fourBMode)) {
            if (!fourBUnreachableChecked) {
                if (siteB.status == BuildingStatus.COMPLETE && completions(siteB) == 1
                        && siteA.status == BuildingStatus.CONSTRUCTION
                        && siteA.placedSteps == firstIndexA
                        && activePlacedA(level) == 0 && activePlacedB(level) == 2) {
                    check(externalSupplied == 2 && externalSuppliedB == 2,
                            "unreachable supply accounting mismatch: " + externalSupplied + "/" + externalSuppliedB);
                    check(completions(siteA) == 0, "unreachable site A settled early");
                    check(warehouseItemCount(level, targetItem) == 2
                                    && warehouseItemCount(level, targetItemB) == 0
                                    && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                                    && citizenItemTotal(level, targetItem) == 0
                                    && citizenItemTotal(level, targetItemB) == 0
                                    && targetDropCount(level, targetItemObj) == 0
                                    && targetDropCount(level, targetItemBObj) == 0,
                            "unreachable-site inventory mismatch");
                    check(events.stream().noneMatch(e -> "picked-up".equals(e.action())
                                    && targetItem.equals(e.itemId())),
                            "hauler picked up an item for the unreachable site and hoarded it");
                    fourBUnreachableChecked = true;
                    fourBUnsealed = true;
                    note("MULTISITE 4B unreachable proof siteB complete=2/2 historyB=1 siteA placed=0/2 waiting"
                            + " warehouseA=2 warehouseB=0 noA_Pickup=true");
                    unsealSiteChest(level);
                }
                checkStall(level, "4b-unreachable-waiting-B");
                return;
            }
            if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
                if (completeTick < 0) {
                    completeTick = ticks;
                    note("MULTISITE 4B unreachable both complete after unseal; stability window started");
                } else if (ticks >= completeTick + 20) {
                    verifyFourBFinal(level, 2);
                    freezeAndFinish(server, "PASS 4B-UNREACHABLE tick=" + ticks + " historyA=1 historyB=1");
                }
            }
            checkStall(level, "4b-unreachable-waiting-final");
            return;
        }

        if (!fourBCarrySealed) {
            boolean picked = events.stream().anyMatch(e -> "picked-up".equals(e.action())
                    && targetItem.equals(e.itemId()) && haulerId.equals(e.actorId()));
            if (picked && haulerItemCount(level, targetItem) == 1) {
                sealSiteChest(level, siteAChest);
                fourBCarrySealed = true;
                note("MULTISITE 4B sealed siteA after real pickup chest=" + shortPos(siteAChest)
                        + " barrierBlocks=" + unreachableBarrier.size() + " carriedA=1");
                supplyItem(level, targetItemBObj, targetItemB, 2, true, "4b carry-blocked B stock");
            }
            checkStall(level, "4b-carry-blocked-waiting-pickup");
            return;
        }
        if (!fourBCarryReturnChecked) {
            if (siteB.status == BuildingStatus.COMPLETE && completions(siteB) == 1
                    && siteA.status == BuildingStatus.CONSTRUCTION
                    && siteA.placedSteps == firstIndexA
                    && activePlacedA(level) == 0 && activePlacedB(level) == 2) {
                check(externalSupplied == 2 && externalSuppliedB == 2,
                        "carry-blocked supply accounting mismatch: " + externalSupplied + "/" + externalSuppliedB);
                check(completions(siteA) == 0, "carry-blocked site A settled early");
                check(warehouseItemCount(level, targetItem) == 2
                                && warehouseItemCount(level, targetItemB) == 0
                                && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                                && citizenItemTotal(level, targetItem) == 0
                                && citizenItemTotal(level, targetItemB) == 0
                                && targetDropCount(level, targetItemObj) == 0
                                && targetDropCount(level, targetItemBObj) == 0,
                        "carry-blocked inventory mismatch after return and B completion: " + stateSummary(level));
                check(events.stream().anyMatch(e -> "delivery-blocked".equals(e.action())
                                && targetItem.equals(e.itemId()) && haulerId.equals(e.actorId())),
                        "blocked carried route was not recorded");
                check(events.stream().anyMatch(e -> "returned".equals(e.action())
                                && targetItem.equals(e.itemId()) && haulerId.equals(e.actorId())),
                        "carried A item was not returned to the real warehouse");
                verifyReturnedToWarehouseEvidence(level);
                check(events.stream().noneMatch(e -> ("delivered".equals(e.action())
                                || "fetched".equals(e.action()) || "placed".equals(e.action()))
                                && targetItem.equals(e.itemId())),
                        "blocked site A received or placed material before unseal");
                fourBCarryReturnChecked = true;
                fourBUnsealed = true;
                note("MULTISITE 4B carry-blocked proof siteB complete=2/2 historyB=1 siteA placed=0/2 waiting"
                        + " returnedA=1 warehouseA=2 warehouseB=0 noCrossChest=true");
                unsealSiteChest(level);
            }
            checkStall(level, "4b-carry-blocked-waiting-B");
            return;
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("MULTISITE 4B carry-blocked both complete after unseal; stability window started");
            } else if (ticks >= completeTick + 20) {
                verifyFourBFinal(level, 2);
                verifyReturnedToWarehouseEvidence(level);
                freezeAndFinish(server, "PASS 4B-CARRY-BLOCKED tick=" + ticks + " historyA=1 historyB=1");
            }
        }
        checkStall(level, "4b-carry-blocked-waiting-final");
    }

    private void monitorFourBPathBefore(ServerLevel level, MinecraftServer server) {
        if (!fourBInitialSupplied) {
            if (hasRequest(siteA) && hasRequest(siteB)) {
                if (!NewTownLive.logisticsBodyReady(level, haulerId)) {
                    check(ticks < 60, "hauler live body not grounded at tick=" + ticks
                            + " actor=" + haulerId + " " + NewTownLive.logisticsBodySnapshot(level, haulerId)
                            + " bodies=" + NewTownLive.logisticsBodyIds(level));
                    return;
                }
                verifyPathCutProbe(level, "before-supply");
                fourBInitialSupplied = true;
                supplyItem(level, targetItemObj, targetItem, 2, false, "4b path-before A stocked");
                supplyItem(level, targetItemBObj, targetItemB, 2, true, "4b path-before B stocked");
            }
            checkStall(level, "4b-path-before-wait-request");
            return;
        }
        if (!fourBPathHoldStarted) {
            if (siteB.status == BuildingStatus.COMPLETE && completions(siteB) == 1) {
                verifyPathBlockedProof(level, "path-before-B-complete", 0);
                fourBPathHoldStarted = true;
                fourBPathHoldStartTick = ticks;
                fourBPathHoldPickups = 0;
                note("MULTISITE 4B path-before proof siteB complete=2/2 historyB=1 siteA placed=0/2 waiting"
                        + " exposedA=true pathA=false holdStart=30");
            }
            checkStall(level, "4b-path-before-wait-B");
            return;
        }
        if (!fourBPathRestored) {
            if (ticks < fourBPathHoldStartTick + 30) {
                return;
            }
            verifyPathHoldNoTheft(level, 0);
            restorePathCut(level);
            fourBPathRestored = true;
            return;
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("MULTISITE 4B path-before both complete after real path restore; stability window started");
            } else if (ticks >= completeTick + 20) {
                check(pathBarrierOriginals.isEmpty(), "path-before barrier map not empty at finish");
                verifyFourBFinal(level, 2);
                freezeAndFinish(server, "PASS 4B-PATH-BEFORE tick=" + ticks + " historyA=1 historyB=1");
            }
        }
        checkStall(level, "4b-path-before-wait-final");
    }

    private void monitorFourBPathAfterPickup(ServerLevel level, MinecraftServer server) {
        if (!fourBInitialSupplied) {
            if (hasRequest(siteA) && hasRequest(siteB)
                    && NewTownLive.logisticsBodyPresent(level, haulerId)) {
                fourBInitialSupplied = true;
                supplyItem(level, targetItemObj, targetItem, 2, false, "4b path-after-pickup A initial");
            }
            checkStall(level, "4b-path-after-wait-request");
            return;
        }
        if (!fourBPathCutPlaced) {
            boolean pickedA = events.stream().anyMatch(e -> "picked-up".equals(e.action())
                    && targetItem.equals(e.itemId()) && haulerId.equals(e.actorId()));
            if (pickedA && haulerItemCount(level, targetItem) == 1) {
                placePathCut(level, siteAChest);
                verifyPathCutProbe(level, "after-pickup");
                fourBPathCutPlaced = true;
                note("MULTISITE 4B path-cut placed after real pickup chest=" + shortPos(siteAChest)
                        + " barrierCells=" + pathBarrierOriginals.size() + " carriedA=1");
                supplyItem(level, targetItemBObj, targetItemB, 2, true, "4b path-after-pickup B stocked");
            }
            checkStall(level, "4b-path-after-wait-pickup");
            return;
        }
        if (!fourBPathHoldStarted) {
            if (siteB.status == BuildingStatus.COMPLETE && completions(siteB) == 1) {
                int pickupsA = countItemEvents("picked-up", targetItem);
                check(pickupsA == 1, "path-after expected one real A pickup before hold, got " + pickupsA);
                verifyPathBlockedProof(level, "path-after-B-complete", 1);
                fourBPathHoldStarted = true;
                fourBPathHoldStartTick = ticks;
                fourBPathHoldPickups = pickupsA;
                note("MULTISITE 4B path-after-pickup proof siteB complete=2/2 historyB=1 siteA placed=0/2 waiting"
                        + " returnedA=1 exposedA=true pathA=false aPickups=" + pickupsA + " holdStart=30");
            }
            checkStall(level, "4b-path-after-wait-B");
            return;
        }
        if (!fourBPathRestored) {
            if (ticks < fourBPathHoldStartTick + 30) {
                return;
            }
            verifyPathHoldNoTheft(level, fourBPathHoldPickups);
            restorePathCut(level);
            fourBPathRestored = true;
            return;
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("MULTISITE 4B path-after both complete after real path restore; stability window started");
            } else if (ticks >= completeTick + 20) {
                check(pathBarrierOriginals.isEmpty(), "path-after barrier map not empty at finish");
                verifyReturnedToWarehouseEvidence(level);
                verifyFourBFinal(level, 2);
                freezeAndFinish(server, "PASS 4B-PATH-AFTER-PICKUP tick=" + ticks + " historyA=1 historyB=1");
            }
        }
        checkStall(level, "4b-path-after-wait-final");
    }

    private void monitorFourBPathAfterPickupRestart(ServerLevel level, MinecraftServer server) {
        if (!fourBInitialSupplied) {
            if (hasRequest(siteA) && hasRequest(siteB)
                    && NewTownLive.logisticsBodyPresent(level, haulerId)) {
                fourBInitialSupplied = true;
                supplyItem(level, targetItemObj, targetItem, 2, false, "4b path-restart A initial");
            }
            checkStall(level, "4b-path-restart-wait-request");
            return;
        }
        if (!fourBPathCutPlaced) {
            boolean pickedA = events.stream().anyMatch(e -> "picked-up".equals(e.action())
                    && targetItem.equals(e.itemId()) && haulerId.equals(e.actorId()));
            if (pickedA && haulerItemCount(level, targetItem) == 1) {
                placePathCut(level, siteAChest);
                verifyPathCutProbe(level, "restart-before-save");
                fourBPathCutPlaced = true;
                note("MULTISITE 4B path-restart cut placed after real pickup chest=" + shortPos(siteAChest)
                        + " barrierCells=" + pathBarrierOriginals.size() + " carriedA=1");
                supplyItem(level, targetItemBObj, targetItemB, 2, true, "4b path-restart B stocked");
            }
            checkStall(level, "4b-path-restart-wait-pickup");
            return;
        }
        if (countItemEvents("delivery-blocked", targetItem) >= 1) {
            verifyBlockedCarryCheckpoint(level);
            saveMarker(level, "path-after-blocked");
            note("MULTISITE 4B blocked-carry checkpoint saved barrierCells=" + pathBarrierOriginals.size()
                    + " carriedA=1 warehouseA=1 warehouseB=2 pathA=false");
            freezeAndFinish(server, "PASS 4B-PATH-BLOCKED-CHECKPOINT tick=" + ticks
                    + " restart fixture ready " + run);
            return;
        }
        checkStall(level, "4b-path-restart-wait-blocked");
    }

    private void verifyBlockedCarryCheckpoint(ServerLevel level) {
        check(siteA.status == BuildingStatus.CONSTRUCTION && siteB.status == BuildingStatus.CONSTRUCTION,
                "path-restart checkpoint sites are not unfinished");
        check(siteA.placedSteps == firstIndexA && siteB.placedSteps == firstIndexB
                        && activePlacedA(level) == 0 && activePlacedB(level) == 0,
                "path-restart checkpoint unexpectedly placed a target");
        check(completions(siteA) == 0 && completions(siteB) == 0,
                "path-restart checkpoint settled a site early");
        check(externalSupplied == 2 && externalSuppliedB == 2,
                "path-restart checkpoint external supply mismatch: A=" + externalSupplied
                        + " B=" + externalSuppliedB);
        check(haulerItemCount(level, targetItem) == 1 && haulerItemCount(level, targetItemB) == 0,
                "path-restart checkpoint hauler carry mismatch: " + stateSummary(level));
        check(citizenItemTotal(level, targetItem) == 1 && citizenItemTotal(level, targetItemB) == 0,
                "path-restart checkpoint citizen stock mismatch: " + stateSummary(level));
        check(warehouseItemCount(level, targetItem) == 1 && warehouseItemCount(level, targetItemB) == 2,
                "path-restart checkpoint warehouse mismatch: " + stateSummary(level));
        check(siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                        && targetDropCount(level, targetItemObj) == 0
                        && targetDropCount(level, targetItemBObj) == 0,
                "path-restart checkpoint chest/drop mismatch: " + stateSummary(level));
        check(!pathBarrierOriginals.isEmpty(), "path-restart checkpoint lost barrier originals");
        verifyPathCutProbe(level, "blocked-checkpoint");
    }

    private void verifyPathBlockedProof(ServerLevel level, String phase, int expectedAPickups) {
        check(siteB.status == BuildingStatus.COMPLETE && completions(siteB) == 1
                        && siteB.placedSteps == siteB.totalSteps && activePlacedB(level) == 2,
                "path-blocked control site B did not complete: phase=" + phase);
        check(siteA.status == BuildingStatus.CONSTRUCTION && completions(siteA) == 0
                        && siteA.placedSteps == firstIndexA && activePlacedA(level) == 0,
                "path-blocked site A progressed through disconnected path: phase=" + phase);
        check(externalSupplied == 2 && externalSuppliedB == 2,
                "path-blocked supply accounting mismatch: " + externalSupplied + "/" + externalSuppliedB);
        check(warehouseItemCount(level, targetItem) == 2
                        && warehouseItemCount(level, targetItemB) == 0
                        && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                        && citizenItemTotal(level, targetItem) == 0
                        && citizenItemTotal(level, targetItemB) == 0
                        && targetDropCount(level, targetItemObj) == 0
                        && targetDropCount(level, targetItemBObj) == 0,
                "path-blocked inventory mismatch: " + stateSummary(level));
        int pickupsA = countItemEvents("picked-up", targetItem);
        check(pickupsA == expectedAPickups,
                "path-blocked A pickups expected=" + expectedAPickups + " actual=" + pickupsA);
        if (expectedAPickups > 0) {
            check(countItemEvents("delivery-blocked", targetItem) >= 1,
                    "blocked carried route was not recorded for A");
            check(countItemEvents("returned", targetItem) == 1,
                    "blocked carried A item was not returned exactly once");
            verifyReturnedToWarehouseEvidence(level);
            check(events.stream().noneMatch(e -> ("delivered".equals(e.action())
                            || "fetched".equals(e.action()) || "placed".equals(e.action()))
                            && targetItem.equals(e.itemId())),
                    "blocked A item crossed into a chest or placement before path restore");
        } else {
            check(countItemEvents("picked-up", targetItem) == 0,
                    "blocked A item was picked up before path restore");
        }
        verifyPathCutProbe(level, phase);
        note("MULTISITE 4B path-blocked proof phase=" + phase + " siteB=2/2 historyB=1 siteA=0/2 waiting"
                + " exposedA=true pathA=false warehouseA=2 warehouseB=0 aPickups=" + pickupsA);
    }

    private void verifyResumedBlockedProof(ServerLevel level, String phase) {
        check(siteB.status == BuildingStatus.COMPLETE && completions(siteB) == 1
                        && siteB.placedSteps == siteB.totalSteps && activePlacedB(level) == 2,
                "resumed blocked proof control site B did not complete");
        check(siteA.status == BuildingStatus.CONSTRUCTION && completions(siteA) == 0
                        && siteA.placedSteps == firstIndexA && activePlacedA(level) == 0,
                "resumed blocked proof site A progressed before path restore");
        check(externalSupplied == 2 && externalSuppliedB == 2,
                "resumed blocked proof external supply mismatch: " + externalSupplied + "/" + externalSuppliedB);
        check(warehouseItemCount(level, targetItem) == 2 && warehouseItemCount(level, targetItemB) == 0
                        && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                        && citizenItemTotal(level, targetItem) == 0
                        && citizenItemTotal(level, targetItemB) == 0
                        && targetDropCount(level, targetItemObj) == 0
                        && targetDropCount(level, targetItemBObj) == 0,
                "resumed blocked proof inventory mismatch: " + stateSummary(level));
        check(countItemEvents("picked-up", targetItem) == 0,
                "resumed blocked route picked A before path restore: "
                        + countItemEvents("picked-up", targetItem));
        check(countItemEvents("delivery-blocked", targetItem) >= 1,
                "resumed blocked route did not record delivery-blocked after restart");
        check(countItemEvents("returned", targetItem) == 1,
                "resumed carried A item was not returned exactly once: "
                        + countItemEvents("returned", targetItem));
        verifyReturnedToWarehouseEvidence(level);
        check(events.stream().noneMatch(e -> ("delivered".equals(e.action())
                        || "fetched".equals(e.action()) || "placed".equals(e.action()))
                        && targetItem.equals(e.itemId())),
                "resumed carried A item crossed into A chest/placement before path restore");
        verifyPathCutProbe(level, phase);
        note("MULTISITE 4B resumed path-blocked proof phase=" + phase
                + " returnedA=1 siteB=2/2 historyB=1 siteA=0/2 waiting warehouseA=2 warehouseB=0");
    }

    private void verifyPathHoldNoTheft(ServerLevel level, int expectedAPickups) {
        int heldTicks = ticks - fourBPathHoldStartTick;
        check(heldTicks >= 20 && heldTicks <= 40, "path hold window out of 20-40 ticks: " + heldTicks);
        check(siteA.status == BuildingStatus.CONSTRUCTION && completions(siteA) == 0
                        && siteA.placedSteps == firstIndexA && activePlacedA(level) == 0,
                "path hold allowed site A to progress");
        check(haulerItemCount(level, targetItem) == 0
                        && warehouseItemCount(level, targetItem) == 2
                        && warehouseItemCount(level, targetItemB) == 0,
                "path hold changed A/B stock: " + stateSummary(level));
        check(countItemEvents("picked-up", targetItem) == expectedAPickups,
                "path hold added an A pickup: expected=" + expectedAPickups
                        + " actual=" + countItemEvents("picked-up", targetItem));
        verifyPathCutProbe(level, "after-" + heldTicks + "-tick-hold");
        note("MULTISITE 4B path hold PASS heldTicks=" + heldTicks + " aPickups=" + expectedAPickups
                + " warehouseA=2 siteA=0/2 noTheft=true");
    }

    private int countItemEvents(String action, String itemId) {
        return (int) events.stream().filter(e -> action.equals(e.action()) && itemId.equals(e.itemId())).count();
    }

    private void verifyFourBFinal(ServerLevel level, int minPlacesPerSite) {
        check(siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE,
                "4B sites are not both complete");
        check(siteA.placedSteps == siteA.totalSteps && siteB.placedSteps == siteB.totalSteps,
                "4B completion numerator mismatch");
        check(siteA.buildTasks.isEmpty() && siteB.buildTasks.isEmpty(), "4B legacy buildTasks appeared");
        check(completions(siteA) == 1 && completions(siteB) == 1,
                "4B completion history mismatch: A=" + completions(siteA) + " B=" + completions(siteB));
        check(activePlacedA(level) == 2 && activePlacedB(level) == 2,
                "4B active targets not all placed: A=" + activePlacedA(level) + " B=" + activePlacedB(level));
        check(externalSupplied == 2 && externalSuppliedB == 2,
                "4B external supply mismatch: A=" + externalSupplied + " B=" + externalSuppliedB);
        check(warehouseItemCount(level, targetItem) == 0 && warehouseItemCount(level, targetItemB) == 0
                        && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                        && citizenItemTotal(level, targetItem) == 0 && citizenItemTotal(level, targetItemB) == 0
                        && targetDropCount(level, targetItemObj) == 0
                        && targetDropCount(level, targetItemBObj) == 0,
                "4B target items not conserved: " + stateSummary(level));
        verifyEventEvidence(level, minPlacesPerSite, false);
        note("MULTISITE 4B verified final " + stateSummary(level)
                + " externalA=" + externalSupplied + " externalB=" + externalSuppliedB);
    }

    private void verifyReturnedToWarehouseEvidence(ServerLevel level) {
        Set<Long> warehousePositions = new HashSet<>();
        for (Container container : warehouseContainers(level)) {
            if (container instanceof BlockEntity blockEntity) {
                warehousePositions.add(blockEntity.getBlockPos().asLong());
            }
        }
        boolean found = events.stream().anyMatch(e -> "returned".equals(e.action())
                && haulerId.equals(e.actorId()) && targetItem.equals(e.itemId())
                && warehousePositions.contains(new BlockPos(e.x(), e.y(), e.z()).asLong()));
        check(found, "returned carried item did not go into a real warehouse container");
        note("MULTISITE 4B returned-to-warehouse evidence actor=" + citizenLabel(level, haulerId)
                + " item=" + targetItem + " realWarehouseContainer=true");
    }

    private void restoreFromMarker(ServerLevel level) {
        Properties marker = loadMarker();
        markerMode = marker.getProperty("mode", "");
        town = TownSavedData.get(level.getServer()).byId(UUID.fromString(marker.getProperty("town")));
        check(town != null, "town missing after restart");
        siteA = town.buildings.get(UUID.fromString(marker.getProperty("siteA")));
        siteB = town.buildings.get(UUID.fromString(marker.getProperty("siteB")));
        String savedSiteC = marker.getProperty("siteC");
        siteC = savedSiteC == null ? null : town.buildings.get(UUID.fromString(savedSiteC));
        warehouse = town.buildings.get(UUID.fromString(marker.getProperty("warehouse")));
        check(siteA != null && siteB != null && warehouse != null, "fixture buildings missing after restart");
        siteAChest = BlockPos.of(Long.parseLong(marker.getProperty("chestA")));
        siteBChest = BlockPos.of(Long.parseLong(marker.getProperty("chestB")));
        targetA1 = BlockPos.of(Long.parseLong(marker.getProperty("targetA1")));
        targetA2 = BlockPos.of(Long.parseLong(marker.getProperty("targetA2")));
        targetB1 = BlockPos.of(Long.parseLong(marker.getProperty("targetB1")));
        targetB2 = BlockPos.of(Long.parseLong(marker.getProperty("targetB2")));
        firstIndexA = Integer.parseInt(marker.getProperty("firstIndexA"));
        secondIndexA = Integer.parseInt(marker.getProperty("secondIndexA"));
        firstIndexB = Integer.parseInt(marker.getProperty("firstIndexB"));
        secondIndexB = Integer.parseInt(marker.getProperty("secondIndexB"));
        if (savedSiteC != null) {
            check(siteC != null, "third fixture site missing after restart");
            siteCChest = BlockPos.of(Long.parseLong(marker.getProperty("chestC")));
            targetC1 = BlockPos.of(Long.parseLong(marker.getProperty("targetC1")));
            targetC2 = BlockPos.of(Long.parseLong(marker.getProperty("targetC2")));
            firstIndexC = Integer.parseInt(marker.getProperty("firstIndexC"));
            secondIndexC = Integer.parseInt(marker.getProperty("secondIndexC"));
        }
        String savedTargetA = marker.getProperty("targetItemA",
                marker.getProperty("targetItem", ""));
        String savedTargetB = marker.getProperty("targetItemB", savedTargetA);
        targetItem = savedTargetA;
        targetItemObj = itemOrNull(targetItem);
        targetItemB = savedTargetB;
        targetItemBObj = itemOrNull(targetItemB);
        check(targetItemObj != null && targetItemObj != net.minecraft.world.item.Items.AIR,
                "target item missing after restart: " + targetItem);
        check(targetItemBObj != null && targetItemBObj != net.minecraft.world.item.Items.AIR,
                "second target item missing after restart: " + targetItemB);
        haulerId = marker.getProperty("hauler", "");
        builderIds.clear();
        String savedBuilders = marker.getProperty("builders", "");
        if (!savedBuilders.isBlank()) {
            for (String id : savedBuilders.split(",")) {
                if (!id.isBlank()) {
                    builderIds.add(id);
                }
            }
        }
        externalSupplied = Long.parseLong(marker.getProperty("externalA",
                marker.getProperty("external", "0")));
        externalSuppliedB = Long.parseLong(marker.getProperty("externalB", "0"));
        restorePathBarrierMarker(level, marker);
        restoreLumberMarker(level, marker);
        note("MULTISITE restart loaded marker mode=" + markerMode + " externalA=" + externalSupplied
                + " externalB=" + externalSuppliedB
                + " siteA=" + siteA.placedSteps + "/" + siteA.totalSteps + " " + siteA.status
                + " siteB=" + siteB.placedSteps + "/" + siteB.totalSteps + " " + siteB.status
                + (siteC != null ? " siteC=" + siteC.placedSteps + "/" + siteC.totalSteps + " " + siteC.status : "")
                + " warehouseA=" + warehouseItemCount(level, targetItem)
                + " warehouseB=" + warehouseItemCount(level, targetItemB)
                + " chestA=" + siteAChestCount(level) + " chestB=" + siteBChestCount(level)
                + (siteC != null ? " chestC=" + siteCChestCount(level) : "")
                + " haulerA=" + citizenItemCount(level, haulerId, targetItem)
                + " barrierCells=" + pathBarrierOriginals.size());
    }

    private void restoreLumberMarker(ServerLevel level, Properties marker) {
        String savedLumberjack = marker.getProperty("lumberjack");
        if (savedLumberjack == null || savedLumberjack.isBlank()) {
            return;
        }
        lumberjackId = savedLumberjack;
        String savedStart = marker.getProperty("lumberjackStart");
        if (savedStart != null && !savedStart.isBlank()) {
            lumberjackStart = BlockPos.of(Long.parseLong(savedStart)).immutable();
        }
        String savedCamp = marker.getProperty("lumberCamp");
        if (savedCamp != null && !savedCamp.isBlank()) {
            lumberCamp = town.buildings.get(UUID.fromString(savedCamp));
        }
        if (lumberCamp == null) {
            lumberCamp = town.lumberCamp();
        }
        int count = Integer.parseInt(marker.getProperty("lumberSourceCount", "0"));
        check(count == TOTAL_ACTIVE_STEPS, "lumber restart marker source count mismatch: " + count);
        lumberSources.clear();
        for (int i = 0; i < count; i++) {
            String saved = marker.getProperty("lumberSource." + i);
            check(saved != null && !saved.isBlank(), "lumber restart marker missing source " + i);
            lumberSources.add(BlockPos.of(Long.parseLong(saved)).immutable());
        }
        String savedHarvested = marker.getProperty("lumberHarvested");
        if (savedHarvested != null && !savedHarvested.isBlank()) {
            lumberHarvestedPos = BlockPos.of(Long.parseLong(savedHarvested)).immutable();
        }
        String savedHarvestTick = marker.getProperty("firstHarvestGameTick");
        if (savedHarvestTick != null && !savedHarvestTick.isBlank()) {
            firstHarvestGameTick = Long.parseLong(savedHarvestTick);
        }
        ResourceLocation blockId = ResourceLocation.tryParse(targetItem);
        Block sourceBlock = blockId == null ? Blocks.AIR : BuiltInRegistries.BLOCK.get(blockId);
        check(sourceBlock != Blocks.AIR && sourceBlock.defaultBlockState().is(net.minecraft.tags.BlockTags.LOGS),
                "lumber restart marker has invalid source block: " + targetItem);
        lumberSourceBlock = sourceBlock;
    }

    private void restorePathBarrierMarker(ServerLevel level, Properties marker) {
        pathBarrierOriginals.clear();
        int count = Integer.parseInt(marker.getProperty("barrier.count", "0"));
        for (int i = 0; i < count; i++) {
            String posText = marker.getProperty("barrier." + i + ".pos");
            String stateText = marker.getProperty("barrier." + i + ".state");
            check(posText != null && stateText != null, "incomplete barrier marker entry " + i);
            BlockPos pos = BlockPos.of(Long.parseLong(posText)).immutable();
            BlockState original = decodeBlockState(level, stateText);
            BlockState current = level.getBlockState(pos);
            check(current.is(Blocks.STONE) || current.isAir(),
                    "persisted path barrier cell changed unexpectedly at " + shortPos(pos)
                            + " state=" + current);
            pathBarrierOriginals.put(pos, original);
        }
    }

    private static String encodeBlockState(BlockState state) {
        CompoundTag tag = NbtUtils.writeBlockState(state);
        return Base64.getEncoder().encodeToString(tag.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static BlockState decodeBlockState(ServerLevel level, String encoded) {
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded);
            CompoundTag tag = TagParser.parseTag(new String(decoded, StandardCharsets.UTF_8));
            return NbtUtils.readBlockState(level.holderLookup(Registries.BLOCK), tag);
        } catch (Exception failure) {
            throw new AssertionError("could not decode saved block state", failure);
        }
    }

    private void verifyLumberCarryRestart(ServerLevel level) {
        check(!lumberjackId.isBlank(), "lumber restart marker lost worker identity");
        CitizenEntity lumberjack = findCitizen(level, lumberjackId);
        check(lumberjack != null && "civitas:lumberjack".equals(lumberjack.jobId()),
                "lumber restart lost same legitimate lumberjack: " + lumberjackId);
        check(lumberCamp != null && town.lumberCamp() != null && town.lumberCamp().isOperational()
                        && town.jobSlots("civitas:lumberjack") > 0,
                "lumber restart lost operating camp or job slot");
        check(lumberSources.size() == TOTAL_ACTIVE_STEPS,
                "lumber restart lost source positions: " + lumberSources.size());
        int remaining = lumberSourceRemaining(level);
        check(remaining == lumberSources.size() - 1,
                "lumber restart source count changed: " + remaining + "/" + lumberSources.size());
        check(lumberHarvestedPos != null && lumberSources.contains(lumberHarvestedPos)
                        && level.getBlockState(lumberHarvestedPos).isAir(),
                "lumber restart revived or misplaced harvested source: " + shortPos(lumberHarvestedPos));
        int workerLogs = lumberjack.countItem(targetItem);
        int carried = citizenTargetTotal(level);
        check(workerLogs == 1 && carried == 1,
                "lumber restart did not preserve same worker's one log: worker=" + workerLogs
                        + " total=" + carried);
        int warehouse = warehouseTargetCount(level);
        int chestA = siteAChestCount(level);
        int chestB = siteBChestCount(level);
        int drops = lumberDropCount(level);
        int placed = activePlaced(level);
        check(warehouse == 0 && chestA == 0 && chestB == 0 && drops == 0,
                "lumber restart injected or lost target stock: warehouse=" + warehouse + " chestA=" + chestA
                        + " chestB=" + chestB + " drops=" + drops);
        check(placed == 0 && siteA.status == BuildingStatus.CONSTRUCTION
                        && siteB.status == BuildingStatus.CONSTRUCTION
                        && siteA.placedSteps == firstIndexA && siteB.placedSteps == firstIndexB
                        && completions(siteA) == 0 && completions(siteB) == 0
                        && level.getBlockState(targetA1).isAir() && level.getBlockState(targetA2).isAir()
                        && level.getBlockState(targetB1).isAir() && level.getBlockState(targetB2).isAir(),
                "lumber restart placed or settled early: " + stateSummary(level));
        check(externalSupplied == 0 && externalSuppliedB == 0,
                "lumber restart external supply changed: " + externalSupplied + "/" + externalSuppliedB);
        long accounted = placed + warehouse + chestA + chestB + carried + drops;
        check(remaining + accounted == lumberSources.size(),
                "lumber restart conservation mismatch: remaining=" + remaining + " accounted=" + accounted
                        + " sources=" + lumberSources.size());
        check(firstHarvestGameTick >= 0L, "lumber restart lost pre-save harvest tick");
        check(lumberjackStart != null && !lumberjack.blockPosition().equals(lumberjackStart),
                "lumber restart worker position did not record real movement");
        lumberjackMoved = true;
        lumberHoldingSeen = true;
        note("LUMBER-FLOW restart checkpoint worker=" + citizenLabel(level, lumberjackId)
                + " carried=1 workerPos=" + shortPos(lumberjack.blockPosition())
                + " sourcesLeft=" + remaining + "/" + lumberSources.size()
                + " harvestedGone=" + shortPos(lumberHarvestedPos)
                + " warehouse=0 chestA=0 chestB=0 drops=0 placed=0/4 external=0 noRespawnedSource=true");
    }

    private void verifyResumeStart(ServerLevel level) {
        int expectedBuilders = tripleMode() ? 3 : 2;
        int expectedCitizens = (tripleMode() || "lumber-carry".equals(markerMode)) ? 4 : 3;
        check(builderIds.size() == expectedBuilders && !haulerId.isBlank(), "restored actors missing: builders="
                + builderIds.size());
        check(citizens(level).size() >= expectedCitizens, "restored world lost citizens");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(level.getServer());
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "restart lost default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "restart lost NEW runtime");
        for (CitizenEntity citizen : citizens(level)) {
            check(!citizen.civitasLegacyGoalScheduled(), "restart scheduled legacy goal");
        }
        if ("lumber-carry".equals(markerMode)) {
            verifyLumberCarryRestart(level);
        } else if ("complete".equals(markerMode)) {
            check(siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE,
                    "complete restart lost status");
            check(completions(siteA) == 1 && completions(siteB) == 1,
                    "complete restart completion count changed");
            checkConserved(level, 4, 4, 0, 0, 0);
            resumeCompleteTick = ticks;
            note("MULTISITE restart-complete verified historyA=1 historyB=1 warehouse=0 chests=0 drops=0");
        } else if ("mid".equals(markerMode)) {
            check(siteA.status == BuildingStatus.CONSTRUCTION && siteB.status == BuildingStatus.CONSTRUCTION,
                    "mid restart sites are not unfinished");
            check(siteA.placedSteps == firstIndexA + 1 && siteB.placedSteps == firstIndexB + 1,
                    "mid restart lost one placed step per site: " + siteA.placedSteps + "," + siteB.placedSteps);
            check(completions(siteA) == 0 && completions(siteB) == 0, "mid restart settled early");
            check(warehouseTargetCount(level) == 0 && haulerTargetCount(level) == 0
                            && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                            && citizenTargetTotal(level) == 0 && targetDropCount(level) == 0,
                    "mid restart item was duplicated or lost");
            checkConserved(level, 2, 2, 0, 0, 0);
            note("MULTISITE restart-mid verified placed=1+1 external=2 noSupplement");
        } else if ("carry".equals(markerMode)) {
            check(siteA.status == BuildingStatus.CONSTRUCTION && siteB.status == BuildingStatus.CONSTRUCTION,
                    "carry restart sites are not unfinished");
            check(siteA.placedSteps == firstIndexA && siteB.placedSteps == firstIndexB,
                    "carry restart unexpectedly placed a target");
            check(haulerTargetCount(level) == 1, "carry restart lost hauler's real carried item: "
                    + haulerTargetCount(level));
            check(warehouseTargetCount(level) == 1, "carry restart warehouse count changed: "
                    + warehouseTargetCount(level));
            check(siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                            && citizenTargetTotal(level) == 1 && targetDropCount(level) == 0,
                    "carry restart item not conserved in hauler inventory");
            checkConserved(level, 2, 0, 1, 1, 0);
            note("MULTISITE restart-carry verified warehouse=1 hauler=1 placed=0 conserved");
        } else if ("triple-mid".equals(markerMode)) {
            check(siteC != null, "triple restart marker lost site C");
            check(siteA.status == BuildingStatus.CONSTRUCTION && siteB.status == BuildingStatus.CONSTRUCTION
                            && siteC.status == BuildingStatus.CONSTRUCTION,
                    "triple restart sites are not unfinished");
            check(siteA.placedSteps == firstIndexA && siteB.placedSteps == firstIndexB
                            && siteC.placedSteps == firstIndexC && activePlacedTriple(level) == 0
                            && completions(siteA) == 0 && completions(siteB) == 0 && completions(siteC) == 0,
                    "triple restart placed or settled early: " + stateSummary(level));
            check(externalSupplied == 3 && externalSuppliedB == 0,
                    "triple restart external supply changed: " + externalSupplied + "/" + externalSuppliedB);
            check(warehouseTargetCount(level) == 2 && haulerTargetCount(level) == 1
                            && siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                            && siteCChestCount(level) == 0 && citizenTargetTotal(level) == 1
                            && targetDropCount(level) == 0,
                    "triple restart pending/carried stock changed: " + stateSummary(level));
            check(builderIds.size() == 3, "triple restart lost third real builder");
            note("MULTISITE TRIPLE restart verified pendingWarehouse=2 carried=1 external=3 sites=0/6"
                    + " builders=3 conserved");
        } else if ("mixed-list".equals(markerMode)) {
            verifyMixedStock(level);
        } else if ("path-after-blocked".equals(markerMode)) {
            check(siteA.status == BuildingStatus.CONSTRUCTION && siteB.status == BuildingStatus.CONSTRUCTION,
                    "path-blocked restart sites are not unfinished");
            check(siteA.placedSteps == firstIndexA && siteB.placedSteps == firstIndexB
                            && activePlacedA(level) == 0 && activePlacedB(level) == 0,
                    "path-blocked restart unexpectedly placed an active target");
            check(completions(siteA) == 0 && completions(siteB) == 0,
                    "path-blocked restart settled a site early");
            check(externalSupplied == 2 && externalSuppliedB == 2,
                    "path-blocked restart external supply changed: A=" + externalSupplied
                            + " B=" + externalSuppliedB);
            check(haulerItemCount(level, targetItem) == 1 && haulerItemCount(level, targetItemB) == 0,
                    "path-blocked restart lost the carried A item: " + stateSummary(level));
            check(warehouseItemCount(level, targetItem) == 1 && warehouseItemCount(level, targetItemB) == 2,
                    "path-blocked restart warehouse stock changed: " + stateSummary(level));
            check(siteAChestCount(level) == 0 && siteBChestCount(level) == 0
                            && citizenItemTotal(level, targetItem) == 1
                            && citizenItemTotal(level, targetItemB) == 0
                            && targetDropCount(level, targetItemObj) == 0
                            && targetDropCount(level, targetItemBObj) == 0,
                    "path-blocked restart item not conserved across checkpoint: " + stateSummary(level));
            check(!pathBarrierOriginals.isEmpty(), "path-blocked restart lost barrier originals");
            checkConserved(level, 2, 0, 1, 1, 0);
            note("MULTISITE restart-path-blocked verified barrierCells=" + pathBarrierOriginals.size()
                    + " carriedA=1 warehouseA=1 warehouseB=2 placed=0/4 conserved");
        } else {
            throw new AssertionError("unknown restart marker mode: " + markerMode);
        }
    }

    private void monitorResumeLumber(ServerLevel level, MinecraftServer server) {
        CitizenEntity lumberjack = findCitizen(level, lumberjackId);
        check(lumberjack != null && "civitas:lumberjack".equals(lumberjack.jobId()),
                "resumed legitimate lumberjack missing or job changed");
        check(lumberCamp != null && town.lumberCamp() != null && town.lumberCamp().isOperational()
                        && town.jobSlots("civitas:lumberjack") > 0,
                "resumed lumber camp stopped operating");
        if (lumberjackStart != null && !lumberjack.blockPosition().equals(lumberjackStart)) {
            lumberjackMoved = true;
        }
        int remaining = lumberSourceRemaining(level);
        int workerLogs = lumberjack.countItem(targetItem);
        if (workerLogs > 0) {
            lumberHoldingSeen = true;
        }
        if (ticks % 100 == 0) {
            note("LUMBER-FLOW resume progress ticks=" + ticks + " worker=" + shortPos(lumberjack.blockPosition())
                    + " activity=" + lumberjack.activity() + " holding=" + workerLogs
                    + " sourcesLeft=" + remaining + " warehouse=" + warehouseTargetCount(level));
        }
        int warehouse = warehouseTargetCount(level);
        if (warehouse > 0) {
            if (!warehouseStockSeen) {
                firstWarehouseGameTick = level.getGameTime();
                note("LUMBER-FLOW resume real warehouse stock item=" + targetItem + " count=" + warehouse
                        + " gameTick=" + firstWarehouseGameTick + " containers="
                        + warehouseContainers(level).size() + " worker=" + citizenLabel(level, lumberjackId));
            }
            warehouseStockSeen = true;
        }
        int haulerCarry = haulerTargetCount(level);
        if (haulerCarry > 0) {
            if (!haulerCarrySeen) {
                firstHaulerGameTick = level.getGameTime();
                note("LUMBER-FLOW resume real hauler carrying item=" + targetItem + " count=" + haulerCarry
                        + " actor=" + citizenLabel(level, haulerId) + " gameTick=" + firstHaulerGameTick);
            }
            haulerCarrySeen = true;
        }
        int chestA = siteAChestCount(level);
        if (chestA > 0) {
            if (!siteAChestStockSeen) {
                firstChestAGameTick = level.getGameTime();
                note("LUMBER-FLOW resume siteA real chest stock item=" + targetItem + " count=" + chestA
                        + " gameTick=" + firstChestAGameTick);
            }
            siteAChestStockSeen = true;
        }
        int chestB = siteBChestCount(level);
        if (chestB > 0) {
            if (!siteBChestStockSeen) {
                firstChestBGameTick = level.getGameTime();
                note("LUMBER-FLOW resume siteB real chest stock item=" + targetItem + " count=" + chestB
                        + " gameTick=" + firstChestBGameTick);
            }
            siteBChestStockSeen = true;
        }
        if (!builderHandSeen) {
            for (String builder : builderIds) {
                int held = citizenTargetCount(level, builder);
                if (held > 0) {
                    builderHandSeen = true;
                    firstBuilderGameTick = level.getGameTime();
                    note("LUMBER-FLOW resume real builder holding item=" + targetItem + " count=" + held
                            + " actor=" + citizenLabel(level, builder) + " gameTick=" + firstBuilderGameTick);
                    break;
                }
            }
        }
        if (!lumberChainLogged) {
            List<NewTownLogistics.Event> chain = findLumberFlowChain();
            if (!chain.isEmpty()) {
                lumberChainLogged = true;
                note("LUMBER-FLOW resume ordered chain harvestGameTick=" + firstHarvestGameTick
                        + " warehouseGameTick=" + firstWarehouseGameTick
                        + " pickupTick=" + chain.get(0).tick() + " deliveredTick=" + chain.get(1).tick()
                        + " fetchedTick=" + chain.get(2).tick() + " placedTick=" + chain.get(3).tick()
                        + " site=" + siteLabel(chain.get(0).siteId()) + " item=" + targetItem
                        + " actors=" + citizenLabel(level, chain.get(0).actorId()) + "/"
                        + citizenLabel(level, chain.get(2).actorId()));
            }
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("LUMBER-FLOW resume both sites complete; stability window started");
            } else if (ticks >= completeTick + 20) {
                verifyLumberFinal(level);
                freezeAndFinish(server, "PASS RESTART-LUMBER-CARRY tick=" + ticks
                        + " item=" + targetItem + " sourceBlocks=" + lumberSources.size()
                        + " produced=4 placed=4 history=1/1 external=0 sameWorker=" + lumberjackId);
                return;
            }
        }
        checkStall(level, "lumber-resume");
    }

    private void monitorResume(ServerLevel level, MinecraftServer server) {
        pollEvents(level);
        updateProgress(level);
        if ("lumber-carry".equals(markerMode)) {
            monitorResumeLumber(level, server);
            return;
        }
        if ("complete".equals(markerMode)) {
            if (ticks < resumeCompleteTick + 40) {
                return;
            }
            verifyFinalState(level, 4, 0, false);
            note("MULTISITE restart duplicate check PASS after 40 ticks historyA=" + completions(siteA)
                    + " historyB=" + completions(siteB));
            freezeAndFinish(server, "PASS RESTART-COMPLETE tick=" + ticks);
            return;
        }
        if ("triple-mid".equals(markerMode)) {
            monitorResumeTriple(level, server);
            return;
        }
        if ("mixed-list".equals(markerMode)) {
            monitorMixed(level, server);
            return;
        }
        if ("path-after-blocked".equals(markerMode)) {
            monitorResumePathBlocked(level, server);
            return;
        }
        if ("mid".equals(markerMode)) {
            if (!resumeSupplied) {
                if (siteA.placedSteps == firstIndexA + 1 && siteB.placedSteps == firstIndexB + 1
                        && hasRequest(siteA) && hasRequest(siteB)) {
                    resumeSupplied = true;
                    supplyWarehouse(level, 2, "restart both-site second request");
                }
                checkStall(level, "restart-mid-waiting-request");
                return;
            }
            if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
                if (completeTick < 0) {
                    completeTick = ticks;
                    note("MULTISITE restart-mid both complete; stability window started");
                } else if (ticks >= completeTick + 20) {
                    verifyFinalState(level, 4, 1, false);
                    freezeAndFinish(server, "PASS RESTART-MID tick=" + ticks + " historyA=1 historyB=1");
                }
            }
            checkStall(level, "restart-mid-waiting-complete");
            return;
        }
        if ("carry".equals(markerMode)) {
            if (!resumeSupplied) {
                if (listMode && !queriedCargo && NewTownLive.logisticsBodyReady(level, haulerId)
                        && citizenTargetCount(level, haulerId) == 1 && hasRequest(siteA) && hasRequest(siteB)) {
                    querySupply(server);
                    queriedCargo = true;
                }
                if (siteA.placedSteps == firstIndexA + 1 && siteB.placedSteps == firstIndexB + 1
                        && warehouseTargetCount(level) == 0 && haulerTargetCount(level) == 0
                        && hasRequest(siteA) && hasRequest(siteB)) {
                    if (listMode) {
                        check(queriedCargo && supplyReply(0, 1, 1), "missing resumed cargo report " + supplyChat);
                        if (!queriedEmpty) {
                            querySupply(server);
                            queriedEmpty = true;
                        }
                        if (!supplyReply(3, 0, 0)) {
                            checkStall(level, "waiting-second-list");
                            return;
                        }
                    }
                    resumeSupplied = true;
                    supplyWarehouse(level, 2, "restart after carried delivery");
                }
                checkStall(level, "restart-carry-waiting-recovery");
                return;
            }
            if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
                if (completeTick < 0) {
                    completeTick = ticks;
                    note("MULTISITE restart-carry both complete; stability window started");
                    if (listMode) querySupply(server);
                } else if (ticks >= completeTick + 20) {
                    if (listMode) check(supplyChat.size() == 7 && supplyChat.get(6).contains("当前没有待送"),
                            "stale supply report " + supplyChat);
                    verifyFinalState(level, 4, 2, true);
                    freezeAndFinish(server, "PASS RESTART-CARRY tick=" + ticks + " historyA=1 historyB=1");
                }
            }
            checkStall(level, "restart-carry-waiting-complete");
        }
    }

    private void monitorResumePathBlocked(ServerLevel level, MinecraftServer server) {
        if (!resumePathProbeVerified) {
            if (!NewTownLive.logisticsBodyReady(level, haulerId)) {
                checkStall(level, "restart-path-blocked-wait-body");
                return;
            }
            verifyPathCutProbe(level, "restart-start");
            check(haulerItemCount(level, targetItem) == 1
                            && warehouseItemCount(level, targetItem) == 1
                            && warehouseItemCount(level, targetItemB) == 2,
                    "path-blocked restart changed before route recovery: " + stateSummary(level));
            resumePathProbeVerified = true;
            note("MULTISITE 4B restart blocked-carry probe " + stateSummary(level)
                    + " barrierCells=" + pathBarrierOriginals.size()
                    + " carriedAcrossRestart=true exposedA=true pathA=false");
        }
        if (!fourBPathHoldStarted) {
            if (siteB.status == BuildingStatus.COMPLETE && completions(siteB) == 1) {
                verifyResumedBlockedProof(level, "restart-B-complete");
                fourBPathHoldStarted = true;
                fourBPathHoldStartTick = ticks;
                fourBPathHoldPickups = 0;
                note("MULTISITE 4B restart-blocked proof returnedA=1 siteB=2/2 historyB=1"
                        + " siteA=0/2 waiting exposedA=true pathA=false holdStart=30");
            }
            checkStall(level, "restart-path-blocked-wait-B");
            return;
        }
        if (!fourBPathRestored) {
            if (ticks < fourBPathHoldStartTick + 30) {
                return;
            }
            verifyPathHoldNoTheft(level, 0);
            restorePathCut(level);
            fourBPathRestored = true;
            return;
        }
        if (siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE) {
            if (completeTick < 0) {
                completeTick = ticks;
                note("MULTISITE 4B restart-blocked both complete after real path restore; stability window started");
            } else if (ticks >= completeTick + 20) {
                check(pathBarrierOriginals.isEmpty(), "restart-blocked barrier map not empty at finish");
                verifyReturnedToWarehouseEvidence(level);
                verifyFourBFinal(level, 2);
                freezeAndFinish(server, "PASS 4B-RESTART-PATH-BLOCKED tick=" + ticks
                        + " historyA=1 historyB=1");
            }
        }
        checkStall(level, "restart-path-blocked-wait-final");
    }

    private void pollEvents(ServerLevel level) {
        List<NewTownLogistics.Event> all = NewTownLive.logisticsEvents(level, town.id);
        while (seenEvents < all.size()) {
            NewTownLogistics.Event event = all.get(seenEvents++);
            events.add(event);
            note("MULTISITE EVENT tick=" + event.tick() + " action=" + event.action()
                    + " site=" + siteLabel(event.siteId()) + " actor=" + citizenLabel(level, event.actorId())
                    + " item=" + event.itemId() + " count=" + event.count()
                    + " pos=" + shortPos(event.x(), event.y(), event.z())
                    + " detail=" + event.detail() + " | " + stateSummary(level));
        }
    }

    private List<Container> warehouseContainers(ServerLevel level) {
        if (containerCacheTick != ticks) {
            containerCacheTick = ticks;
            warehouseCache = List.copyOf(TownStorage.warehouseContainers(level, town));
        }
        return warehouseCache;
    }

    private record SupplyContainer(Container container, BlockPos pos) {
    }

    private SupplyContainer chooseWarehouseContainer(ServerLevel level) {
        List<Container> ordered = new ArrayList<>(warehouseContainers(level));
        ordered.sort(Comparator.comparingInt((Container c) -> c instanceof BlockEntity be
                ? -be.getBlockPos().getZ() : Integer.MAX_VALUE));
        for (Container container : ordered) {
            if (!(container instanceof BlockEntity be)) {
                continue;
            }
            BlockPos pos = be.getBlockPos();
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                if (com.civitas.ai.mc.nav.McNavPassage.canStand(level, pos.relative(dir))) {
                    return new SupplyContainer(container, pos.immutable());
                }
            }
        }
        return null;
    }

    private Container lumberToolContainer(ServerLevel level) {
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            if (container instanceof BlockEntity be
                    && be.getBlockPos().getX() == warehouse.originX + 19
                    && be.getBlockPos().getZ() == warehouse.originZ + 13) {
                return container;
            }
        }
        return null;
    }

    private void supplyWarehouse(ServerLevel level, int count, String reason) {
        supplyItem(level, targetItemObj, targetItem, count, false, reason);
    }

    private void supplyItem(ServerLevel level, Item itemObj, String itemId, int count,
                            boolean forSiteB, String reason) {
        supplyItem(level, itemObj, itemId, count, forSiteB, reason, chooseWarehouseContainer(level));
    }

    private void supplyItem(ServerLevel level, Item itemObj, String itemId, int count,
                            boolean forSiteB, String reason, SupplyContainer chosen) {
        check(chosen != null, "no accessible real warehouse container for player supply");
        int leftover = TownStorage.insert(List.of(chosen.container()), new ItemStack(itemObj, count));
        check(leftover == 0, "real warehouse rejected player supply: leftover=" + leftover);
        if (forSiteB) {
            externalSuppliedB += count;
        } else {
            externalSupplied += count;
        }
        note("MULTISITE PLAYER-SUPPLY reason=" + reason + " site=" + (forSiteB ? "B" : "A")
                + " item=" + itemId + " count=" + count
                + " totalA=" + externalSupplied + " totalB=" + externalSuppliedB
                + " warehouseA=" + warehouseItemCount(level, targetItem)
                + " warehouseB=" + warehouseItemCount(level, targetItemB)
                + " containers=" + warehouseContainers(level).size()
                + " container=" + shortPos(chosen.pos()));
    }

    private boolean hasRequest(BuildingInstance site) {
        String id = site.id.toString();
        String expected = expectedSiteItem(id);
        return events.stream().anyMatch(e -> "requested".equals(e.action())
                && id.equals(e.siteId()) && expected.equals(e.itemId()));
    }

    private String expectedSiteItem(String siteId) {
        if (siteA != null && siteA.id.toString().equals(siteId)) {
            return targetItem;
        }
        if (siteB != null && siteB.id.toString().equals(siteId)) {
            return targetItemB;
        }
        if (siteC != null && siteC.id.toString().equals(siteId)) {
            return targetItem;
        }
        return "";
    }

    private List<NewTownLogistics.Event> pickupEvents() {
        return events.stream().filter(e -> "picked-up".equals(e.action())).toList();
    }

    private void checkStall(ServerLevel level, String stage) {
        if (ticks - lastProgressTick > STALL_TICKS) {
            finish("FAIL STALL stage=" + stage + " ticks=" + ticks + " state=" + stateSummary(level));
        }
    }

    private void updateProgress(ServerLevel level) {
        if (ticks % 5 != 0) {
            return;
        }
        String signature = stateSignature(level);
        if (!signature.equals(lastSignature)) {
            lastSignature = signature;
            lastProgressTick = ticks;
        }
    }

    private String stateSignature(ServerLevel level) {
        if (town == null || siteA == null || siteB == null) {
            return "";
        }
        String base = siteA.status + ":" + siteA.placedSteps + ":" + completions(siteA)
                + "|" + siteB.status + ":" + siteB.placedSteps + ":" + completions(siteB)
                + "|w" + warehouseCombinedCount(level) + "|ca" + siteAChestCount(level)
                + "|cb" + siteBChestCount(level) + "|h" + haulerCombinedCount(level)
                + "|c" + citizenCombinedTotal(level);
        if (siteC != null) {
            base += "|" + siteC.status + ":" + siteC.placedSteps + ":" + completions(siteC)
                    + "|cc" + siteCChestCount(level) + "|p" + activePlacedTriple(level);
        }
        if (mineFlow()) {
            base += "|mc" + citizenItemTotal(level, "minecraft:cobblestone")
                    + "|mw" + warehouseItemCount(level, "minecraft:cobblestone")
                    + "|mm" + TownStorage.count(TownStorage.containersFor(level, operationalMine),
                    "minecraft:cobblestone")
                    + "|ms" + stoneRemaining(level)
                    + "|mp" + inventorySummary(level);
        }
        return base;
    }

    private String stateSummary(ServerLevel level) {
        CitizenEntity haulerCitizen = findCitizen(level, haulerId);
        String haulerState = haulerCitizen == null ? "missing"
                : shortPos(haulerCitizen.blockPosition()) + "/" + haulerCitizen.activity()
                + "/navDone=" + haulerCitizen.getNavigation().isDone();
        String base = "placedA=" + siteA.placedSteps + "/" + siteA.totalSteps
                + " statusA=" + siteA.status + " historyA=" + completions(siteA)
                + " placedB=" + siteB.placedSteps + "/" + siteB.totalSteps
                + " statusB=" + siteB.status + " historyB=" + completions(siteB);
        if (siteC != null) {
            base += " placedC=" + siteC.placedSteps + "/" + siteC.totalSteps
                    + " statusC=" + siteC.status + " historyC=" + completions(siteC)
                    + " activePlaced=" + activePlacedTriple(level) + "/6";
        }
        return base + " warehouse=" + warehouseCombinedCount(level)
                + " chestA=" + siteAChestCount(level) + " chestB=" + siteBChestCount(level)
                + (siteC != null ? " chestC=" + siteCChestCount(level) : "")
                + " hauler=" + haulerCombinedCount(level) + " haulerState=" + haulerState
                + " citizens=" + citizenCombinedTotal(level) + " drops=" + targetDropCombinedCount(level)
                + " inventories=" + inventorySummary(level);
    }

    private void verifyFinalState(ServerLevel level, long expectedExternal, int minPlacesPerSite,
                                  boolean requireRecovered) {
        check(siteA.status == BuildingStatus.COMPLETE && siteB.status == BuildingStatus.COMPLETE,
                "both sites are not complete");
        check(siteA.placedSteps == siteA.totalSteps && siteB.placedSteps == siteB.totalSteps,
                "completion numerator mismatch");
        check(siteA.buildTasks.isEmpty() && siteB.buildTasks.isEmpty(), "legacy buildTasks appeared");
        check(completions(siteA) == 1 && completions(siteB) == 1,
                "completion history mismatch: A=" + completions(siteA) + " B=" + completions(siteB));
        check(activePlaced(level) == TOTAL_ACTIVE_STEPS,
                "active target blocks remain missing after completion: " + activePlaced(level) + "/4");
        checkConserved(level, expectedExternal, 4, 0, 0, 0);
        if (minPlacesPerSite > 0) {
            verifyEventEvidence(level, minPlacesPerSite, requireRecovered);
        }
        note("MULTISITE verified final state " + stateSummary(level) + " external=" + externalSupplied);
    }

    private void checkConserved(ServerLevel level, long expectedExternal, int expectedPlaced,
                                int expectedWarehouse, int expectedCarried, int expectedDrops) {
        int placed = activePlaced(level);
        int warehouse = warehouseTargetCount(level);
        int chestA = siteAChestCount(level);
        int chestB = siteBChestCount(level);
        int carried = citizenTargetTotal(level);
        int drops = targetDropCount(level);
        long accounted = placed + warehouse + chestA + chestB + carried + drops;
        check(placed == expectedPlaced, "active placed mismatch: expected=" + expectedPlaced + " actual=" + placed
                + " A=" + missingSteps(level, siteA) + " B=" + missingSteps(level, siteB));
        check(warehouse == expectedWarehouse, "warehouse count mismatch: " + warehouse);
        check(carried == expectedCarried, "citizen/carry count mismatch: " + carried);
        check(drops == expectedDrops, "loose target drops mismatch: " + drops);
        check(accounted == expectedExternal && externalSupplied == expectedExternal,
                "target-item conservation failed: supplied=" + externalSupplied + " accounted=" + accounted
                        + " placed=" + placed + " warehouse=" + warehouse + " chestA=" + chestA
                        + " chestB=" + chestB + " carried=" + carried + " drops=" + drops);
    }

    private void verifyEventEvidence(ServerLevel level, int minPlacesPerSite, boolean requireRecovered) {
        Set<Long> warehousePositions = new HashSet<>();
        for (Container container : warehouseContainers(level)) {
            if (container instanceof BlockEntity blockEntity) {
                warehousePositions.add(blockEntity.getBlockPos().asLong());
            }
        }
        check(!warehousePositions.isEmpty(), "warehouse positions missing from evidence");
        String idA = siteA.id.toString();
        String idB = siteB.id.toString();
        int pickups = 0;
        int deliveredA = 0;
        int deliveredB = 0;
        int fetchedA = 0;
        int fetchedB = 0;
        int placedA = 0;
        int placedB = 0;
        boolean recovered = false;
        placeActors.clear();
        for (NewTownLogistics.Event event : events) {
            long pos = new BlockPos(event.x(), event.y(), event.z()).asLong();
            switch (event.action()) {
                case "requested" -> {
                    check((idA.equals(event.siteId()) || idB.equals(event.siteId()))
                            && expectedSiteItem(event.siteId()).equals(event.itemId()),
                            "requested event has wrong site/item: " + event);
                }
                case "picked-up" -> {
                    pickups++;
                    check(haulerId.equals(event.actorId()), "non-hauler picked up material: " + event);
                    check(expectedSiteItem(event.siteId()).equals(event.itemId()),
                            "pickup was routed with wrong site/item: " + event);
                    check(warehousePositions.contains(pos),
                            "pickup was not from a real warehouse container: " + event);
                }
                case "delivered" -> {
                    if (idA.equals(event.siteId())) {
                        deliveredA++;
                        check(targetItem.equals(event.itemId()) && siteAChest.asLong() == pos,
                                "site A delivery reached wrong chest/item: " + event);
                    } else if (idB.equals(event.siteId())) {
                        deliveredB++;
                        check(targetItemB.equals(event.itemId()) && siteBChest.asLong() == pos,
                                "site B delivery reached wrong chest/item: " + event);
                    } else {
                        throw new AssertionError("delivery named unknown site: " + event);
                    }
                    check(haulerId.equals(event.actorId()), "non-hauler delivered material: " + event);
                }
                case "fetched" -> {
                    if (idA.equals(event.siteId())) {
                        fetchedA++;
                        check(targetItem.equals(event.itemId()) && siteAChest.asLong() == pos,
                                "site A builder fetched wrong chest/item: " + event);
                    } else if (idB.equals(event.siteId())) {
                        fetchedB++;
                        check(targetItemB.equals(event.itemId()) && siteBChest.asLong() == pos,
                                "site B builder fetched wrong chest/item: " + event);
                    }
                }
                case "placed" -> {
                    if (idA.equals(event.siteId())) {
                        placedA++;
                        check(targetItem.equals(event.itemId())
                                        && (pos == targetA1.asLong() || pos == targetA2.asLong()),
                                "site A placed outside its active targets: " + event);
                    } else if (idB.equals(event.siteId())) {
                        placedB++;
                        check(targetItemB.equals(event.itemId())
                                        && (pos == targetB1.asLong() || pos == targetB2.asLong()),
                                "site B placed outside its active targets: " + event);
                    }
                    check(builderIds.contains(event.actorId()), "non-builder placed a target: " + event);
                    placeActors.computeIfAbsent(event.siteId(), ignored -> new LinkedHashSet<>())
                            .add(event.actorId());
                }
                case "carry-recovered" -> {
                    recovered = true;
                    check(haulerId.equals(event.actorId()), "non-hauler recovered route");
                }
                default -> {
                }
            }
        }
        check(pickups >= (requireRecovered ? 1 : minPlacesPerSite),
                "not enough real warehouse pickups: " + pickups);
        check(deliveredA >= minPlacesPerSite && deliveredB >= minPlacesPerSite,
                "deliveries missing: A=" + deliveredA + " B=" + deliveredB);
        check(fetchedA >= minPlacesPerSite && fetchedB >= minPlacesPerSite,
                "site fetches missing: A=" + fetchedA + " B=" + fetchedB);
        check(placedA >= minPlacesPerSite && placedB >= minPlacesPerSite,
                "placements missing: A=" + placedA + " B=" + placedB);
        Set<String> actorsA = placeActors.getOrDefault(idA, Set.of());
        Set<String> actorsB = placeActors.getOrDefault(idB, Set.of());
        check(actorsA.size() == 1 && actorsB.size() == 1,
                "each site should be built by one stable real builder: A=" + actorsA + " B=" + actorsB);
        check(!actorsA.equals(actorsB), "both sites were not built by distinct builders");
        if (requireRecovered) {
            check(recovered, "carried-mid-delivery restart did not recover a route from real inventory");
        }
        note("MULTISITE evidence pickups=" + pickups + " delivered=" + deliveredA + "/" + deliveredB
                + " fetched=" + fetchedA + "/" + fetchedB + " placed=" + placedA + "/" + placedB
                + " actorsA=" + citizenLabel(level, actorsA.iterator().next())
                + " actorsB=" + citizenLabel(level, actorsB.iterator().next())
                + " recovered=" + recovered);
    }

    private int missingBlueprintSteps(ServerLevel level, BuildingInstance site) {
        if (site == null || site.type() == null) {
            return Integer.MAX_VALUE;
        }
        int missing = 0;
        for (BuildingType.BuildStep step : site.type().buildSteps(site.level)) {
            TownStructures.BuildTarget target = TownStructures.targetFor(site, step);
            if (target != null && !TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) {
                missing++;
            }
        }
        return missing;
    }

    private int activePlaced(ServerLevel level) {
        return activePlacedA(level) + activePlacedB(level);
    }

    private int activePlacedA(ServerLevel level) {
        return (targetBuilt(level, siteA, firstIndexA) ? 1 : 0)
                + (targetBuilt(level, siteA, secondIndexA) ? 1 : 0);
    }

    private int activePlacedB(ServerLevel level) {
        return (targetBuilt(level, siteB, firstIndexB) ? 1 : 0)
                + (targetBuilt(level, siteB, secondIndexB) ? 1 : 0);
    }

    private int activePlacedC(ServerLevel level) {
        return (targetBuilt(level, siteC, firstIndexC) ? 1 : 0)
                + (targetBuilt(level, siteC, secondIndexC) ? 1 : 0);
    }

    private int activePlacedTriple(ServerLevel level) {
        return activePlacedA(level) + activePlacedB(level) + activePlacedC(level);
    }

    private boolean targetBuilt(ServerLevel level, BuildingInstance site, int stepIndex) {
        if (site == null || site.type() == null) {
            return false;
        }
        List<BuildingType.BuildStep> steps = site.type().buildSteps(site.level);
        if (stepIndex < 0 || stepIndex >= steps.size()) {
            return false;
        }
        TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(stepIndex));
        return target != null && TownStructures.equivalent(level.getBlockState(target.pos()), target.state());
    }

    private List<String> missingSteps(ServerLevel level, BuildingInstance site) {
        List<String> out = new ArrayList<>();
        if (site == null || site.type() == null) {
            return out;
        }
        List<BuildingType.BuildStep> steps = site.type().buildSteps(site.level);
        for (int i = 0; i < steps.size(); i++) {
            TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(i));
            if (target != null && !TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) {
                if (out.size() < 6) {
                    out.add(i + ":" + target.itemId() + "@" + shortPos(target.pos())
                            + "=" + BuiltInRegistries.BLOCK.getKey(level.getBlockState(target.pos()).getBlock()));
                }
            }
        }
        return out;
    }

    private int completions(BuildingInstance site) {
        return site == null ? 0 : (int) site.history.stream().filter(h -> "completed".equals(h.event)).count();
    }

    private int warehouseTargetCount(ServerLevel level) {
        return warehouseItemCount(level, targetItem);
    }

    private int warehouseItemCount(ServerLevel level, String itemId) {
        return TownStorage.count(warehouseContainers(level), itemId);
    }

    private int warehouseCombinedCount(ServerLevel level) {
        int total = 0;
        for (String item : uniqueTargetItems()) {
            total += warehouseItemCount(level, item);
        }
        return total;
    }

    private int siteAChestCount(ServerLevel level) {
        return TownStorage.countSite(level, siteA, targetItem);
    }

    private int siteBChestCount(ServerLevel level) {
        return TownStorage.countSite(level, siteB, targetItemB);
    }

    private int siteCChestCount(ServerLevel level) {
        return siteC == null ? 0 : TownStorage.countSite(level, siteC, targetItem);
    }

    private int haulerTargetCount(ServerLevel level) {
        return haulerItemCount(level, targetItem);
    }

    private int haulerItemCount(ServerLevel level, String itemId) {
        return citizenItemCount(level, haulerId, itemId);
    }

    private int haulerCombinedCount(ServerLevel level) {
        int total = 0;
        for (String item : uniqueTargetItems()) {
            total += haulerItemCount(level, item);
        }
        return total;
    }

    private int citizenTargetCount(ServerLevel level, String id) {
        return citizenItemCount(level, id, targetItem);
    }

    private int citizenItemCount(ServerLevel level, String id, String itemId) {
        CitizenEntity citizen = findCitizen(level, id);
        return citizen == null ? 0 : citizen.countItem(itemId);
    }

    private int citizenTargetTotal(ServerLevel level) {
        return citizenItemTotal(level, targetItem);
    }

    private int citizenItemTotal(ServerLevel level, String itemId) {
        int total = 0;
        for (CitizenEntity citizen : citizens(level)) {
            total += citizen.countItem(itemId);
        }
        return total;
    }

    private int citizenCombinedTotal(ServerLevel level) {
        int total = 0;
        for (String item : uniqueTargetItems()) {
            total += citizenItemTotal(level, item);
        }
        return total;
    }

    private int targetDropCount(ServerLevel level) {
        return targetDropCount(level, targetItemObj);
    }

    private int targetDropCombinedCount(ServerLevel level) {
        int total = 0;
        for (Item item : uniqueTargetItemObjects()) {
            total += targetDropCount(level, item);
        }
        return total;
    }

    private int targetDropCount(ServerLevel level, Item itemObj) {
        if (town == null || itemObj == null) {
            return 0;
        }
        int minX = Math.min(siteA.originX, siteB.originX) - 16;
        int minZ = Math.min(siteA.originZ, siteB.originZ) - 16;
        int maxX = Math.max(siteA.originX + 16, town.center.getX() + 24);
        int maxZ = Math.max(siteA.originZ + 16, town.center.getZ() + 48);
        if (siteC != null) {
            minX = Math.min(minX, siteC.originX - 16);
            minZ = Math.min(minZ, siteC.originZ - 16);
            maxX = Math.max(maxX, siteC.originX + 16);
            maxZ = Math.max(maxZ, siteC.originZ + 16);
        }
        if (operationalMine != null) maxZ = Math.max(maxZ, operationalMine.originZ + 32);
        int minY = level.getMinBuildHeight();
        int maxY = Math.max(siteA.originY, warehouse.originY) + 24;
        AABB box = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
        int total = 0;
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (drop.getItem().is(itemObj)) {
                total += drop.getItem().getCount();
            }
        }
        return total;
    }

    private List<String> uniqueTargetItems() {
        if (targetItemB == null || targetItemB.isBlank() || targetItem.equals(targetItemB)) {
            return List.of(targetItem);
        }
        return List.of(targetItem, targetItemB);
    }

    private List<Item> uniqueTargetItemObjects() {
        if (targetItemBObj == null || targetItemObj == targetItemBObj) {
            return List.of(targetItemObj);
        }
        return List.of(targetItemObj, targetItemBObj);
    }

    private List<CitizenEntity> citizens(ServerLevel level) {
        List<CitizenEntity> out = new ArrayList<>();
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class), ignored -> true)) {
            if (citizen.townId() != null && town != null && citizen.townId().equals(town.id)) {
                out.add(citizen);
            }
        }
        out.sort(Comparator.comparing(CitizenEntity::citizenName));
        return out;
    }

    private CitizenEntity findCitizen(ServerLevel level, String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (CitizenEntity citizen : citizens(level)) {
            if (id.equals(citizen.getStringUUID())) {
                return citizen;
            }
        }
        return null;
    }

    private String builderNames(ServerLevel level) {
        List<String> names = new ArrayList<>();
        for (CitizenEntity citizen : citizens(level)) {
            if (builderIds.contains(citizen.getStringUUID())) {
                names.add(citizen.citizenName() + "/" + citizen.getStringUUID());
            }
        }
        return String.join(",", names);
    }

    private String citizenLabel(ServerLevel level, String id) {
        CitizenEntity citizen = findCitizen(level, id);
        return citizen == null ? id : citizen.citizenName() + "/" + (citizen.jobId() == null ? "?" : citizen.jobId())
                + "#" + id.substring(0, Math.min(8, id.length()));
    }

    private String siteLabel(String id) {
        if (siteA != null && siteA.id.toString().equals(id)) {
            return "A:" + id.substring(0, Math.min(8, id.length()));
        }
        if (siteB != null && siteB.id.toString().equals(id)) {
            return "B:" + id.substring(0, Math.min(8, id.length()));
        }
        if (siteC != null && siteC.id.toString().equals(id)) {
            return "C:" + id.substring(0, Math.min(8, id.length()));
        }
        return id;
    }

    private String inventorySummary(ServerLevel level) {
        List<String> values = new ArrayList<>();
        for (CitizenEntity citizen : citizens(level)) {
            List<String> items = new ArrayList<>();
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (!stack.isEmpty()) {
                    items.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath() + ":" + stack.getCount());
                }
            }
            values.add(citizen.citizenName() + "[" + (citizen.jobId() == null ? "" : citizen.jobId())
                    + "]{" + (items.isEmpty() ? "empty" : String.join(",", items)) + "}");
        }
        return String.join("|", values);
    }

    private static TownStructures.BuildTarget targetAt(BuildingInstance site, List<BuildingType.BuildStep> steps,
                                                       int index) {
        TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(index));
        check(target != null, "missing blueprint target " + index);
        return target;
    }

    private static BlockPos foundingCenter(ServerLevel level, BlockPos around) {
        BuildingType hall = CivitasData.resolveBuilding("medieval_oak", "town_hall");
        if (hall == null) {
            return null;
        }
        int[] size = hall.rotateSize(0);
        int[] occ = TownStructures.occupiedLocal(hall, 1);
        for (int radius = 0; radius <= 256; radius += 8) {
            for (int dx = -radius; dx <= radius; dx += 8) {
                for (int dz = -radius; dz <= radius; dz += 8) {
                    if (radius > 0 && Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    int cx = around.getX() + dx;
                    int cz = around.getZ() + dz;
                    int hallX = cx - size[0] / 2;
                    int hallZ = cz - size[1] / 2;
                    int x0 = hallX + occ[0];
                    int z0 = hallZ + occ[1];
                    int x1 = hallX + occ[2];
                    int z1 = hallZ + occ[3];
                    if (TownStructures.terrainSpan(level, x0, z0, x1, z1) > 4
                            || TownStructures.footprintWet(level, x0, z0, x1, z1)) {
                        continue;
                    }
                    return new BlockPos(cx, TownStructures.terrainTop(level, cx, cz) + 1, cz);
                }
            }
        }
        return null;
    }

    private static Item itemOrNull(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key == null ? null : BuiltInRegistries.ITEM.get(key);
    }

    private static String shortPos(int x, int y, int z) {
        return "(" + x + "," + y + "," + z + ")";
    }

    private static String shortPos(BlockPos pos) {
        return shortPos(pos.getX(), pos.getY(), pos.getZ());
    }

    private void saveMarker(ServerLevel level, String mode) {
        Properties marker = new Properties();
        marker.setProperty("mode", mode);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("siteA", siteA.id.toString());
        marker.setProperty("siteB", siteB.id.toString());
        if (siteC != null) {
            marker.setProperty("siteC", siteC.id.toString());
        }
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("chestA", Long.toString(siteAChest.asLong()));
        marker.setProperty("chestB", Long.toString(siteBChest.asLong()));
        marker.setProperty("targetA1", Long.toString(targetA1.asLong()));
        marker.setProperty("targetA2", Long.toString(targetA2.asLong()));
        marker.setProperty("targetB1", Long.toString(targetB1.asLong()));
        marker.setProperty("targetB2", Long.toString(targetB2.asLong()));
        marker.setProperty("firstIndexA", Integer.toString(firstIndexA));
        marker.setProperty("secondIndexA", Integer.toString(secondIndexA));
        marker.setProperty("firstIndexB", Integer.toString(firstIndexB));
        marker.setProperty("secondIndexB", Integer.toString(secondIndexB));
        if (siteC != null) {
            marker.setProperty("chestC", Long.toString(siteCChest.asLong()));
            marker.setProperty("targetC1", Long.toString(targetC1.asLong()));
            marker.setProperty("targetC2", Long.toString(targetC2.asLong()));
            marker.setProperty("firstIndexC", Integer.toString(firstIndexC));
            marker.setProperty("secondIndexC", Integer.toString(secondIndexC));
        }
        marker.setProperty("targetItem", targetItem);
        marker.setProperty("targetItemA", targetItem);
        marker.setProperty("targetItemB", targetItemB);
        marker.setProperty("external", Long.toString(externalSupplied));
        marker.setProperty("externalA", Long.toString(externalSupplied));
        marker.setProperty("externalB", Long.toString(externalSuppliedB));
        marker.setProperty("hauler", haulerId);
        marker.setProperty("builders", String.join(",", builderIds.stream().sorted().toList()));
        if (!lumberjackId.isBlank()) {
            marker.setProperty("lumberjack", lumberjackId);
            if (lumberjackStart != null) {
                marker.setProperty("lumberjackStart", Long.toString(lumberjackStart.asLong()));
            }
            if (lumberCamp != null) {
                marker.setProperty("lumberCamp", lumberCamp.id.toString());
            }
            marker.setProperty("lumberSourceCount", Integer.toString(lumberSources.size()));
            for (int i = 0; i < lumberSources.size(); i++) {
                marker.setProperty("lumberSource." + i, Long.toString(lumberSources.get(i).asLong()));
            }
            if (lumberHarvestedPos != null) {
                marker.setProperty("lumberHarvested", Long.toString(lumberHarvestedPos.asLong()));
            }
            marker.setProperty("firstHarvestGameTick", Long.toString(firstHarvestGameTick));
        }
        int barrierIndex = 0;
        for (Map.Entry<BlockPos, BlockState> entry : pathBarrierOriginals.entrySet()) {
            marker.setProperty("barrier." + barrierIndex + ".pos", Long.toString(entry.getKey().asLong()));
            marker.setProperty("barrier." + barrierIndex + ".state", encodeBlockState(entry.getValue()));
            barrierIndex++;
        }
        marker.setProperty("barrier.count", Integer.toString(barrierIndex));
        try (Writer writer = Files.newBufferedWriter(Path.of("multisite-" + run + ".txt"), StandardCharsets.UTF_8)) {
            marker.store(writer, "stage-4 multi-site acceptance fixture");
        } catch (Exception failure) {
            throw new AssertionError("could not write multi-site marker", failure);
        }
        TownSavedData.get(level.getServer()).setDirty();
    }

    private Properties loadMarker() {
        Properties marker = new Properties();
        Path path = Path.of("multisite-" + resume + ".txt");
        check(Files.isRegularFile(path), "multi-site marker missing: " + path);
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            marker.load(reader);
        } catch (Exception failure) {
            throw new AssertionError("could not read multi-site marker", failure);
        }
        return marker;
    }

    private void freezeAndFinish(MinecraftServer server, String outcome) {
        server.tickRateManager().setFrozen(true);
        finish(outcome);
    }

    private void note(String message) {
        trace.append(ticks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("MULTISITE {}", message);
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write multi-site fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
