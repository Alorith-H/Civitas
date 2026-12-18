package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.NewTownCrew;
import com.civitas.ai.mc.NewTownLive;
import com.civitas.ai.mc.nav.McNavPassage;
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
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Real-client stage-3 slice: two builders, one supplier, two independent wall steps. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class BuilderCrewSmoke {
    private static final int TICK_RATE = 200;
    private static final int STALL_TICKS = 1200;
    private static final int SOURCE_STOCK = 4;
    private static final int LOCAL_X1 = 8;
    private static final int LOCAL_X2 = 9;
    private static final int LOCAL_Y = 1;
    private static final int LOCAL_Z = 1;
    private static final String PLANKS = "minecraft:oak_planks";
    private static final String SCAFFOLD = "minecraft:scaffolding";

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final boolean midStop = Boolean.getBoolean("civitas.crewMidStop");
    private final boolean leaveTest = Boolean.getBoolean("civitas.crewLeave");
    private final String world = "CrewAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private final Set<BlockPos> fixtureCells = new HashSet<>();
    private final List<NewTownCrew.Event> claimEvents = new ArrayList<>();
    private final List<NewTownCrew.Event> placedEvents = new ArrayList<>();
    private final List<NewTownCrew.Event> pickupEvents = new ArrayList<>();
    private final List<NewTownCrew.Event> supplyEvents = new ArrayList<>();
    private final List<NewTownCrew.Event> releaseEvents = new ArrayList<>();
    private boolean started;
    private volatile boolean finished;
    private long deadline;
    private int ticks;
    private int seenEvents;
    private int lastPlaced = -1;
    private Town town;
    private BuildingInstance site;
    private int firstIndex = -1;
    private int secondIndex = -1;
    private BlockPos firstPos;
    private BlockPos secondPos;
    private BlockState firstState;
    private BlockState secondState;
    private BlockPos siteChest;
    private BlockPos sourceChest;
    private String supplierId;
    private final Set<String> builderIds = new HashSet<>();
    private long baselinePlanks;
    private long baselineScaffold;
    private boolean restartChecked;
    private boolean midStopped;
    private boolean midResume;
    private boolean midResumeComplete;
    private int midResumeCompleteTick = -1;
    private int midStartPlaced = -1;
    private boolean midStartComplete;
    private int midStartHistory = -1;
    private int midStartBuildTasks = -1;
    private boolean leftBuilder;
    private String leftBuilderId;
    private int leftStep = -1;

    public BuilderCrewSmoke() {
        if (run == null || !"builder-crew".equals(scenario)) return;
        if (!UUID.fromString(run).toString().equals(run)) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
        NeoForge.EVENT_BUS.addListener(this::serverStarted);
        deadline = System.nanoTime() + 300_000_000_000L;
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen) {
            mc.setScreen(null);
        }
        if (finished || System.nanoTime() > deadline) { mc.stop(); return; }
        if (mc.getOverlay() != null) return;
        if (!started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                            .createWorldDimensions(), title);
        }
    }

    private void serverStarted(ServerStartedEvent event) {
        if (resume == null) return;
        try {
            Properties marker = loadMarker();
            if (!Boolean.parseBoolean(marker.getProperty("mid", "false"))) return;
            Town loadedTown = TownSavedData.get(event.getServer()).byId(UUID.fromString(marker.getProperty("town")));
            BuildingInstance loadedSite = loadedTown == null ? null
                    : loadedTown.buildings.get(UUID.fromString(marker.getProperty("site")));
            if (loadedSite == null) return;
            midStartPlaced = loadedSite.placedSteps;
            midStartComplete = loadedSite.status == BuildingStatus.COMPLETE;
            midStartHistory = (int) loadedSite.history.stream().filter(h -> "completed".equals(h.event)).count();
            midStartBuildTasks = loadedSite.buildTasks.size();
        } catch (Throwable failure) {
            Civitas.LOGGER.error("Could not read crew mid-start state", failure);
            finish("FAIL MIDSTART " + failure);
        }
    }

    private void server(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) return;
        ServerLevel level = server.overworld();
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        try {
            ticks++;
            if (resume != null) {
                if (ticks == 1 || restartChecked) {
                    verifyRestart(level);
                }
                return;
            }
            if (ticks < 20) return;
            if (ticks == 20) { setup(level, server, player); return; }
            monitor(level);
        } catch (Throwable failure) {
            Civitas.LOGGER.error("Builder crew smoke failed", failure);
            finish("FAIL " + failure);
        }
    }    private void setup(ServerLevel level, MinecraftServer server, ServerPlayer player) {
        BlockPos center = foundingCenter(level, player.blockPosition());
        check(center != null, "no flat founding site");
        Direction facing = player.getDirection();
        BlockPos click = center.relative(facing.getOpposite(), 8);
        player.teleportTo(click.getX() + 0.5D, TownStructures.terrainTop(level, click.getX(), click.getZ()) + 1.0D,
                click.getZ() + 0.5D);
        check(TownManager.foundTown(player, player.blockPosition(), "CrewSmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        site = town.buildingList().stream()
                .filter(b -> b.typeId != null && BuildingType.isKind(b.typeId, "town_hall"))
                .findFirst().orElse(null);
        check(site != null && site.type() != null, "hall site missing");
        List<BuildingType.BuildStep> steps = site.type().buildSteps(site.level);
        check(steps.size() == 1115, "town hall blueprint denominator changed: " + steps.size());
        for (int i = 0; i < steps.size(); i++) {
            BuildingType.BuildStep step = steps.get(i);
            if (step.x() == LOCAL_X1 && step.y() == LOCAL_Y && step.z() == LOCAL_Z) firstIndex = i;
            if (step.x() == LOCAL_X2 && step.y() == LOCAL_Y && step.z() == LOCAL_Z) secondIndex = i;
        }
        check(firstIndex >= 0 && secondIndex == firstIndex + 1,
                "crew target steps missing or not consecutive: " + firstIndex + "," + secondIndex);
        for (int i = 0; i < steps.size(); i++) {
            if (i == firstIndex || i == secondIndex) continue;
            TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(i));
            check(target != null, "missing fixture blueprint target " + i);
            placeBlueprintFixture(level, target);
            fixtureCells.add(target.pos().immutable());
            if (target.state().getBlock() instanceof net.minecraft.world.level.block.DoorBlock) {
                fixtureCells.add(target.pos().above().immutable());
            } else if (target.state().getBlock() instanceof net.minecraft.world.level.block.BedBlock
                    && target.state().getValue(net.minecraft.world.level.block.BedBlock.PART)
                            == net.minecraft.world.level.block.state.properties.BedPart.FOOT) {
                fixtureCells.add(target.pos().relative(
                        target.state().getValue(net.minecraft.world.level.block.BedBlock.FACING)).immutable());
            }
        }
        // Re-assert two-block fixture halves after every neighboring block exists.
        for (int i = 0; i < steps.size(); i++) {
            if (i == firstIndex || i == secondIndex) continue;
            TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(i));
            if (target != null && (target.doorLower()
                    || (target.state().getBlock() instanceof net.minecraft.world.level.block.BedBlock
                            && target.state().getValue(net.minecraft.world.level.block.BedBlock.PART)
                                    == net.minecraft.world.level.block.state.properties.BedPart.FOOT))) {
                placeBlueprintFixture(level, target);
            }
        }
        TownStructures.BuildTarget first = TownStructures.targetFor(site, steps.get(firstIndex));
        TownStructures.BuildTarget second = TownStructures.targetFor(site, steps.get(secondIndex));
        check(first != null && second != null, "crew target mapping missing");
        check(PLANKS.equals(first.itemId()) && PLANKS.equals(second.itemId()),
                "unexpected crew target items: " + first.itemId() + "," + second.itemId());
        firstPos = first.pos().immutable();
        secondPos = second.pos().immutable();
        firstState = first.state();
        secondState = second.state();
        check(!TownStructures.equivalent(level.getBlockState(firstPos), firstState), "first target already built");
        check(!TownStructures.equivalent(level.getBlockState(secondPos), secondState), "second target already built");
        int[] footprint = site.footprint();
        int height = site.type().sizeY();
        for (int x = site.originX; x < site.originX + footprint[0]; x++) {
            for (int z = site.originZ; z < site.originZ + footprint[1]; z++) {
                for (int y = site.originY; y < site.originY + height; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (fixtureCells.contains(pos) || pos.equals(firstPos) || pos.equals(secondPos)) continue;
                    BlockState state = level.getBlockState(pos);
                    if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
                            || state.is(Blocks.SHORT_GRASS) || state.is(net.minecraft.tags.BlockTags.FLOWERS)) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                    }
                }
            }
        }
        site.placedSteps = firstIndex;
        site.totalSteps = steps.size();
        site.status = BuildingStatus.CONSTRUCTION;
        siteChest = placePlayerSiteChest(level);
        sourceChest = placeSupplyChest(level);
        check(TownStorage.count(TownStorage.siteContainers(level, site), PLANKS) == 0, "site chest not empty");
        List<CitizenEntity> people = citizens(level);
        check(people.size() == 3, "expected 2 builders + 1 hauler, got " + people.size());
        for (CitizenEntity citizen : people) {
            String job = citizen.jobId() == null ? "" : citizen.jobId();
            if (job.contains("builder")) builderIds.add(citizen.getStringUUID());
            else if (supplierId == null) supplierId = citizen.getStringUUID();
            check(citizen.countItem(PLANKS) == 0, "citizen spawned with planks: " + citizen.citizenName());
            check(citizen.getMainHandItem().isEmpty(), "citizen spawned with held item");
        }
        check(builderIds.size() == 2, "expected two real builder jobs: " + builderIds);
        check(supplierId != null, "dedicated supplier job missing");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "new isolated crew world did not default to NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "NEW runtime is not driving crew world");
        for (CitizenEntity citizen : people) {
            check(!citizen.civitasLegacyGoalScheduled(), "legacy goal scheduled for " + citizen.citizenName());
        }
        verifyFixtureIntact(level, steps);
        if (leaveTest) {
            int leftover = TownStorage.insert(TownStorage.siteContainers(level, site), new ItemStack(Items.OAK_PLANKS, 2));
            check(leftover == 0, "could not pre-stock leave fallback site chest: leftover=" + leftover);
            note("CREW LEAVE pre-stocked real site chest with 2 planks for the remaining builder");
        }
        baselinePlanks = plankTotal(level);
        baselineScaffold = scaffoldTotal(level);
        check(baselineScaffold == 0L, "fixture baseline scaffold is not zero: " + baselineScaffold);
        check(containerCount(level, sourceChest, PLANKS) == SOURCE_STOCK, "source chest not stocked");
        note("CREW setup world=" + world + " totalSteps=1115 firstIndex=" + firstIndex + " secondIndex=" + secondIndex
                + " first=" + firstPos.toShortString() + " second=" + secondPos.toShortString()
                + " siteChest=" + siteChest.toShortString() + " sourceChest=" + sourceChest.toShortString()
                + " sourceStock=" + SOURCE_STOCK + " baselinePlanks=" + baselinePlanks
                + " baselineScaffold=" + baselineScaffold + " builders=" + builderNames(level)
                + " supplier=" + supplierName(level));
        server.tickRateManager().setTickRate(TICK_RATE);
    }

    private void verifyFixtureIntact(ServerLevel level, List<BuildingType.BuildStep> steps) {
        int missing = 0;
        List<String> examples = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            if (i == firstIndex || i == secondIndex) continue;
            TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(i));
            boolean ok = target != null
                    && TownStructures.equivalent(level.getBlockState(target.pos()), target.state());
            if (ok && target.doorLower()
                    && target.state().getBlock() instanceof net.minecraft.world.level.block.DoorBlock) {
                ok = level.getBlockState(target.pos().above()).getBlock()
                        instanceof net.minecraft.world.level.block.DoorBlock;
            }
            if (!ok) {
                missing++;
                if (examples.size() < 5) examples.add(i + ":" + (target == null ? "null" : target.itemId()
                        + "@" + target.pos().toShortString()));
            }
        }
        check(missing == 0, "prebuilt fixture has missing blocks=" + missing + " examples=" + examples);
    }

    private void monitor(ServerLevel level) {
        pollEvents(level);
        if (leaveTest && !leftBuilder && claimEvents.size() >= 2 && site.status != BuildingStatus.COMPLETE) {
            NewTownCrew.Event firstClaim = claimEvents.get(0);
            NewTownCrew.Event secondClaim = claimEvents.get(1);
            check(!firstClaim.actorId().equals(secondClaim.actorId()),
                    "leave fixture needs two different builders with claims");
            leftBuilder = true;
            leftBuilderId = firstClaim.actorId();
            leftStep = firstClaim.stepIndex();
            CitizenEntity leaving = citizens(level).stream()
                    .filter(citizen -> citizen.getStringUUID().equals(leftBuilderId))
                    .findFirst().orElse(null);
            check(leaving != null, "builder to leave missing: " + leftBuilderId);
            leaving.discard();
            note("CREW LEAVE removed actor=" + citizenLabel(level, leftBuilderId) + " uuid=" + leftBuilderId
                    + " claimStep=" + leftStep + " tick=" + ticks
                    + " people=" + inventorySummary(level));
        }
        if (midStop && !midStopped && placedEvents.size() == 1 && site.status != BuildingStatus.COMPLETE) {
            midStopped = true;
            verifyMidStop(level);
            saveMarker(level, true);
            // Freeze simulation before the next server tick so the saved world
            // is guaranteed to still be the one-placement midpoint.
            level.getServer().tickRateManager().setFrozen(true);
            note("CREW midway one placement saved; restart fixture ready " + run);
            finish("PASS MIDSTOP placed=" + site.placedSteps + "/" + site.totalSteps);
            return;
        }
        int placed = site.placedSteps;
        if (placed != lastPlaced) {
            lastPlaced = placed;
            note("CREW progress placed=" + placed + "/" + site.totalSteps + " status=" + site.status
                    + " source=" + chestSummary(level, sourceChest) + " siteChest=" + chestSummary(level, siteChest)
                    + " people=" + inventorySummary(level));
        }
        if (site.status == BuildingStatus.COMPLETE) {
            verifyCompletion(level);
            saveMarker(level, false);
            finish("PASS");
            return;
        }
        if (ticks > 20 + STALL_TICKS) {
            note("CREW STALL ticks=" + ticks + " placed=" + placed + "/" + site.totalSteps
                    + " source=" + chestSummary(level, sourceChest) + " siteChest=" + chestSummary(level, siteChest)
                    + " people=" + inventorySummary(level) + " events=" + seenEvents);
            finish("FAIL STALL placed=" + placed + "/" + site.totalSteps);
        }
    }

    private void pollEvents(ServerLevel level) {
        List<NewTownCrew.Event> events = NewTownLive.crewEvents(level, site.id);
        while (seenEvents < events.size()) {
            NewTownCrew.Event event = events.get(seenEvents++);
            String actor = citizenLabel(level, event.actorId());
            switch (event.action()) {
                case "claimed" -> {
                    claimEvents.add(event);
                    note("CREW EVENT claimed actor=" + actor + " uuid=" + event.actorId() + " tick=" + event.tick()
                            + " step=" + event.stepIndex() + " pos=" + shortPos(event.x(), event.y(), event.z())
                            + " item=" + event.itemId() + " source=" + chestSummary(level, sourceChest)
                            + " siteChest=" + chestSummary(level, siteChest) + " people=" + inventorySummary(level));
                }
                case "requested" -> note("CREW EVENT requested actor=" + actor + " uuid=" + event.actorId()
                        + " tick=" + event.tick() + " step=" + event.stepIndex() + " item=" + event.itemId()
                        + " count=" + event.count() + " detail=" + event.detail()
                        + " source=" + chestSummary(level, sourceChest) + " siteChest=" + chestSummary(level, siteChest)
                        + " people=" + inventorySummary(level));
                case "source-picked" -> {
                    pickupEvents.add(event);
                    note("CREW EVENT source-picked actor=" + actor + " uuid=" + event.actorId() + " tick=" + event.tick()
                            + " item=" + event.itemId() + " count=" + event.count()
                            + " source=" + chestSummary(level, sourceChest) + " siteChest=" + chestSummary(level, siteChest)
                            + " people=" + inventorySummary(level));
                }
                case "supplied" -> {
                    supplyEvents.add(event);
                    note("CREW EVENT supplied actor=" + actor + " uuid=" + event.actorId() + " tick=" + event.tick()
                            + " item=" + event.itemId() + " count=" + event.count()
                            + " source=" + chestSummary(level, sourceChest) + " siteChest=" + chestSummary(level, siteChest)
                            + " people=" + inventorySummary(level));
                }
                case "placed" -> {
                    placedEvents.add(event);
                    note("CREW PLACED actor=" + actor + " uuid=" + event.actorId() + " tick=" + event.tick()
                            + " step=" + event.stepIndex() + " pos=" + shortPos(event.x(), event.y(), event.z())
                            + " item=" + event.itemId() + " detail=" + event.detail()
                            + " inventory=" + citizenInventory(level, event.actorId())
                            + " allPeople=" + inventorySummary(level)
                            + " source=" + chestSummary(level, sourceChest) + " siteChest=" + chestSummary(level, siteChest));
                }
                case "released" -> {
                    releaseEvents.add(event);
                    note("CREW EVENT released actor=" + actor + " uuid=" + event.actorId()
                            + " tick=" + event.tick() + " step=" + event.stepIndex()
                            + " item=" + event.itemId() + " reason=" + event.detail());
                }
                default -> note("CREW EVENT " + event.action() + " actor=" + actor + " tick=" + event.tick()
                        + " step=" + event.stepIndex() + " item=" + event.itemId() + " count=" + event.count());
            }
        }
    }    private void verifyCompletion(ServerLevel level) {
        check(site.status == BuildingStatus.COMPLETE, "crew site is not complete");
        check(site.totalSteps == 1115 && site.placedSteps == site.totalSteps,
                "crew completion numerator mismatch: " + site.placedSteps + "/" + site.totalSteps);
        check(completions() == 1, "completion history count is " + completions());
        check(site.buildTasks.isEmpty(), "crew completion retained legacy buildTasks=" + site.buildTasks.size());
        check(citizenItemTotal(level, "minecraft:oak_door") == 0L, "crew completion left oak_door in inventory");
        check(TownStructures.equivalent(level.getBlockState(firstPos), firstState), "first crew target missing");
        check(TownStructures.equivalent(level.getBlockState(secondPos), secondState), "second crew target missing");
        long placeDelta = -1L;
        Set<String> placedWorkers = new HashSet<>();
        if (leaveTest) {
            check(leftBuilder && leftBuilderId != null && leftStep >= 0, "leave fixture never removed a builder");
            check(releaseEvents.stream().anyMatch(event -> event.actorId().equals(leftBuilderId)
                            && event.stepIndex() == leftStep),
                    "departed builder claim was not released: " + releaseEvents);
            check(placedEvents.stream().noneMatch(event -> event.actorId().equals(leftBuilderId)),
                    "departed builder emitted a crew placement after leaving: " + placedEvents);
            check(citizens(level).stream().noneMatch(citizen -> citizen.getStringUUID().equals(leftBuilderId)),
                    "departed builder still exists in the world");
            long remainingBuilders = citizens(level).stream()
                    .filter(citizen -> builderIds.contains(citizen.getStringUUID())).count();
            check(remainingBuilders == 1, "leave fixture expected one remaining builder, got " + remainingBuilders);
            check(pickupEvents.isEmpty() && supplyEvents.isEmpty(),
                    "leave fixture unexpectedly used crew supplier events: pickups=" + pickupEvents.size()
                            + " supplies=" + supplyEvents.size());
        } else {
            check(placedEvents.size() == 2, "expected two real placement events, got " + placedEvents.size());
            Set<BlockPos> placedPositions = new HashSet<>();
            for (NewTownCrew.Event event : placedEvents) {
                check(builderIds.contains(event.actorId()), "non-builder placed a block: " + event.actorId());
                check(placedWorkers.add(event.actorId()), "same builder placed both steps");
                placedPositions.add(new BlockPos(event.x(), event.y(), event.z()));
            }
            check(placedWorkers.equals(builderIds), "two different builders did not place: " + placedWorkers);
            check(placedPositions.equals(Set.of(firstPos, secondPos)), "placed positions mismatch: " + placedPositions);
            long firstPlaceTick = placedEvents.stream().mapToLong(NewTownCrew.Event::tick).min().orElseThrow();
            Set<String> claimedBeforePlace = new HashSet<>();
            for (NewTownCrew.Event event : claimEvents) {
                if (event.tick() <= firstPlaceTick) claimedBeforePlace.add(event.actorId());
            }
            check(claimedBeforePlace.containsAll(builderIds),
                    "both builders must hold claims before first placement: " + claimedBeforePlace);
            placeDelta = Math.abs(placedEvents.get(0).tick() - placedEvents.get(1).tick());
            check(placeDelta <= NewTownCrew.CLAIM_LEASE_TICKS,
                    "placements not in overlapping claim window: delta=" + placeDelta);
            check(!pickupEvents.isEmpty() && !supplyEvents.isEmpty(), "supplier did not use real source chest");
            for (NewTownCrew.Event event : pickupEvents) {
                check(supplierId.equals(event.actorId()), "non-supplier picked from source: " + event.actorId());
            }
            for (NewTownCrew.Event event : supplyEvents) {
                check(supplierId.equals(event.actorId()), "non-supplier deposited to site: " + event.actorId());
            }
        }
        int sourceLeft = containerCount(level, sourceChest, PLANKS);
        int siteLeft = containerCount(level, siteChest, PLANKS);
        int expectedSource = leaveTest ? SOURCE_STOCK : SOURCE_STOCK - 2;
        check(sourceLeft == expectedSource, "source chest stock after completion is " + sourceLeft);
        check(siteLeft == 0, "site chest should be empty after exact builder fetch: " + siteLeft);
        long carried = citizenItemTotal(level, PLANKS);
        check(carried == 0L, "citizens retained planks after completion: " + carried);
        long finalPlanks = plankTotal(level);
        check(finalPlanks == baselinePlanks, "oak_planks total changed: " + baselinePlanks + " -> " + finalPlanks);
        long finalScaffold = scaffoldTotal(level);
        check(finalScaffold == baselineScaffold && scaffoldBlocks(level) == 0,
                "scaffolding duplicated or left: " + baselineScaffold + " -> " + finalScaffold
                        + " blocks=" + scaffoldBlocks(level));
        note("CREW COMPLETE placed=1115/1115 history=1 leave=" + leaveTest
                + " placedEvents=" + placedEvents.size() + " released=" + releaseEvents.size()
                + " claimOverlapDelta=" + placeDelta + " sourceChest=" + chestSummary(level, sourceChest)
                + " siteChest=" + chestSummary(level, siteChest) + " carried=" + carried
                + " planks=" + baselinePlanks + "->" + finalPlanks
                + " scaffold=" + baselineScaffold + "->" + finalScaffold
                + " builders=" + placedWorkers + " supplier=" + supplierId
                + (leaveTest ? " left=" + leftBuilderId + " leftStep=" + leftStep : ""));
        note("CREW restart fixture ready " + run);
    }

    private void saveMarker(ServerLevel level, boolean mid) {
        Properties marker = new Properties();
        marker.setProperty("mid", Boolean.toString(mid));
        marker.setProperty("supplier", supplierId == null ? "" : supplierId);
        marker.setProperty("builders", String.join(",", builderIds));
        marker.setProperty("town", town.id.toString());
        marker.setProperty("site", site.id.toString());
        marker.setProperty("firstIndex", Integer.toString(firstIndex));
        marker.setProperty("secondIndex", Integer.toString(secondIndex));
        marker.setProperty("firstPos", Long.toString(firstPos.asLong()));
        marker.setProperty("secondPos", Long.toString(secondPos.asLong()));
        marker.setProperty("siteChest", Long.toString(siteChest.asLong()));
        marker.setProperty("sourceChest", Long.toString(sourceChest.asLong()));
        marker.setProperty("baselinePlanks", Long.toString(baselinePlanks));
        marker.setProperty("baselineScaffold", Long.toString(baselineScaffold));
        try (Writer writer = Files.newBufferedWriter(Path.of("crewai-" + run + ".txt"), StandardCharsets.UTF_8)) {
            marker.store(writer, "builder crew stage 3 slice fixture");
        } catch (Exception failure) {
            throw new AssertionError("could not write crew fixture marker", failure);
        }
    }

    private Properties loadMarker() {
        Properties marker = new Properties();
        Path path = Path.of("crewai-" + resume + ".txt");
        check(Files.isRegularFile(path), "crew fixture marker missing: " + path);
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            marker.load(reader);
        } catch (Exception failure) {
            throw new AssertionError("could not read crew fixture marker", failure);
        }
        return marker;
    }

    private void verifyRestart(ServerLevel level) {
        if (!restartChecked) {
            Properties marker = loadMarker();
            town = TownSavedData.get(level.getServer()).byId(UUID.fromString(marker.getProperty("town")));
            check(town != null, "town missing after crew restart");
            site = town.buildings.get(UUID.fromString(marker.getProperty("site")));
            check(site != null, "crew site missing after restart");
            firstIndex = Integer.parseInt(marker.getProperty("firstIndex"));
            secondIndex = Integer.parseInt(marker.getProperty("secondIndex"));
            firstPos = BlockPos.of(Long.parseLong(marker.getProperty("firstPos")));
            secondPos = BlockPos.of(Long.parseLong(marker.getProperty("secondPos")));
            siteChest = BlockPos.of(Long.parseLong(marker.getProperty("siteChest")));
            sourceChest = BlockPos.of(Long.parseLong(marker.getProperty("sourceChest")));
            baselinePlanks = Long.parseLong(marker.getProperty("baselinePlanks"));
            baselineScaffold = Long.parseLong(marker.getProperty("baselineScaffold"));
            supplierId = marker.getProperty("supplier", "");
            builderIds.clear();
            String savedBuilders = marker.getProperty("builders", "");
            if (!savedBuilders.isBlank()) {
                for (String id : savedBuilders.split(",")) {
                    if (!id.isBlank()) builderIds.add(id);
                }
            }
            List<BuildingType.BuildStep> steps = site.type().buildSteps(site.level);
            firstState = TownStructures.targetFor(site, steps.get(firstIndex)).state();
            secondState = TownStructures.targetFor(site, steps.get(secondIndex)).state();
            midResume = Boolean.parseBoolean(marker.getProperty("mid", "false"));
            restartChecked = true;
            if (midResume) {
                verifyMidResumeStart(level);
                return;
            }
            verifyRestartInvariants(level, "restart-30");
            note("CREW restart readback COMPLETE placed=" + site.placedSteps + "/" + site.totalSteps
                    + " history=" + completions() + " mode=NEW source=" + chestSummary(level, sourceChest)
                    + " siteChest=" + chestSummary(level, siteChest) + " people=" + inventorySummary(level));
        }
        if (midResume) {
            verifyMidResumeTick(level);
            return;
        }
        if (ticks < 70) return;
        verifyRestartInvariants(level, "restart-70");
        note("CREW restart duplicate check PASS after 40 ticks");
        finish("PASS");
    }

    private void verifyMidStop(ServerLevel level) {
        check(site.status == BuildingStatus.CONSTRUCTION, "mid-stop site unexpectedly complete");
        check(completions() == 0, "mid-stop settled early: " + completions());
        verifyFixtureIntact(level, site.type().buildSteps(site.level));
        boolean firstBuilt = TownStructures.equivalent(level.getBlockState(firstPos), firstState);
        boolean secondBuilt = TownStructures.equivalent(level.getBlockState(secondPos), secondState);
        check(firstBuilt ^ secondBuilt, "mid-stop must have exactly one built step");
        check(placedEvents.size() == 1, "mid-stop expected one placed event, got " + placedEvents.size());
        check(plankTotal(level) == baselinePlanks, "mid-stop plank total changed");
        check(scaffoldTotal(level) == baselineScaffold && scaffoldBlocks(level) == 0, "mid-stop scaffolding changed");
        note("CREW MIDSTOP one target built first=" + firstBuilt + " second=" + secondBuilt
                + " placed=" + site.placedSteps + "/" + site.totalSteps + " history=" + completions()
                + " source=" + chestSummary(level, sourceChest) + " siteChest=" + chestSummary(level, siteChest)
                + " people=" + inventorySummary(level));
    }

    private void verifyMidResumeStart(ServerLevel level) {
        check(!midStartComplete, "mid fixture was already complete at server start: placed=" + midStartPlaced);
        check(midStartHistory == 0, "mid fixture already had completion history at start: " + midStartHistory);
        check(midStartBuildTasks == 0, "mid fixture loaded legacy buildTasks=" + midStartBuildTasks);
        check(site.buildTasks.isEmpty(), "mid resume restored legacy buildTasks=" + site.buildTasks.size());
        if (site.status == BuildingStatus.COMPLETE) {
            verifyRestartInvariants(level, "mid-resume-loaded-complete");
            midResumeComplete = true;
            midResumeCompleteTick = ticks;
            note("CREW mid restart started incomplete savedPlaced=" + midStartPlaced
                    + " then completed before readback placed=" + site.placedSteps + "/" + site.totalSteps
                    + " history=" + completions() + " mode=NEW source=" + chestSummary(level, sourceChest)
                    + " siteChest=" + chestSummary(level, siteChest) + " people=" + inventorySummary(level));
            return;
        }
        check(site.status == BuildingStatus.CONSTRUCTION, "mid-resume site is not in construction");
        verifyFixtureIntact(level, site.type().buildSteps(site.level));
        check(completions() == 0, "mid-resume settled before completion: " + completions());
        boolean firstBuilt = TownStructures.equivalent(level.getBlockState(firstPos), firstState);
        boolean secondBuilt = TownStructures.equivalent(level.getBlockState(secondPos), secondState);
        check(firstBuilt ^ secondBuilt, "mid-resume did not retain exactly one built step");
        check(plankTotal(level) == baselinePlanks, "mid-resume plank total changed");
        check(scaffoldTotal(level) == baselineScaffold && scaffoldBlocks(level) == 0, "mid-resume scaffolding changed");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(level.getServer());
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "mid-resume lost NEW-only save data");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "mid-resume did not drive NEW runtime");
        note("CREW mid restart readback placed=" + site.placedSteps + "/" + site.totalSteps
                + " history=0 buildTasks=" + site.buildTasks.size()
                + " firstBuilt=" + firstBuilt + " secondBuilt=" + secondBuilt
                + " mode=NEW source=" + chestSummary(level, sourceChest)
                + " siteChest=" + chestSummary(level, siteChest) + " people=" + inventorySummary(level));
    }

    private void verifyMidResumeTick(ServerLevel level) {
        check(site.buildTasks.isEmpty(), "mid-resume legacy buildTasks appeared: " + site.buildTasks.size());
        if (site.status == BuildingStatus.CONSTRUCTION) {
            verifyFixtureIntact(level, site.type().buildSteps(site.level));
        }
        check(citizenItemTotal(level, "minecraft:oak_door") == 0L,
                "mid-resume picked up a door before its blueprint step: " + inventorySummary(level));
        if (midResumeComplete) {
            if (ticks < midResumeCompleteTick + 40) return;
            verifyRestartInvariants(level, "mid-resume-40");
            note("CREW mid restart duplicate check PASS after 40 ticks");
            finish("PASS");
            return;
        }
        pollEvents(level);
        if (site.status == BuildingStatus.COMPLETE) {
            verifyRestartInvariants(level, "mid-resume-complete");
            midResumeComplete = true;
            midResumeCompleteTick = ticks;
            note("CREW mid restart completion PASS placed=" + site.placedSteps + "/" + site.totalSteps
                    + " history=" + completions() + " source=" + chestSummary(level, sourceChest)
                    + " siteChest=" + chestSummary(level, siteChest) + " people=" + inventorySummary(level));
            return;
        }
        if (ticks > 30 + STALL_TICKS) {
            note("CREW mid STALL ticks=" + ticks + " placed=" + site.placedSteps + "/" + site.totalSteps
                    + " source=" + chestSummary(level, sourceChest) + " siteChest=" + chestSummary(level, siteChest)
                    + " people=" + inventorySummary(level));
            finish("FAIL STALL mid-resume placed=" + site.placedSteps + "/" + site.totalSteps);
        }
    }

    private void verifyRestartInvariants(ServerLevel level, String point) {
        check(site.status == BuildingStatus.COMPLETE, "restart lost completion at " + point);
        check(site.totalSteps == 1115 && site.placedSteps == site.totalSteps, "restart progress mismatch");
        check(completions() == 1, "restart changed completion history: " + completions());
        check(site.buildTasks.isEmpty(), "restart retained legacy buildTasks=" + site.buildTasks.size());
        check(citizenItemTotal(level, "minecraft:oak_door") == 0L, "restart left oak_door in inventory");
        check(TownStructures.equivalent(level.getBlockState(firstPos), firstState), "restart lost first target");
        check(TownStructures.equivalent(level.getBlockState(secondPos), secondState), "restart lost second target");
        check(containerCount(level, sourceChest, PLANKS) == SOURCE_STOCK - 2, "restart source chest changed");
        check(containerCount(level, siteChest, PLANKS) == 0, "restart site chest not empty");
        check(citizenItemTotal(level, PLANKS) == 0L, "restart left carried planks");
        check(plankTotal(level) == baselinePlanks, "restart plank total changed: " + baselinePlanks);
        check(scaffoldTotal(level) == baselineScaffold && scaffoldBlocks(level) == 0, "restart scaffolding changed");
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(level.getServer());
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "restart lost NEW-only save data");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "restart did not drive NEW runtime");
    }

    private static void placeBlueprintFixture(ServerLevel level, TownStructures.BuildTarget target) {
        BlockPos pos = target.pos();
        BlockState state = target.state();
        // applyPlacedTarget places both door/bed halves and refreshes neighbors so
        // prebuilt fixture halves survive a chunk save/reload instead of dropping.
        TownStructures.applyPlacedTarget(level, target);
    }    private BlockPos placePlayerSiteChest(ServerLevel level) {
        if (site.hasSiteChest) {
            Container existing = TownStorage.siteContainer(level, site);
            if (existing != null) return new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
        }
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
            int ground = TownStructures.terrainTop(level, candidate.getX(), candidate.getZ());
            BlockPos at = new BlockPos(candidate.getX(), ground + 1, candidate.getZ());
            if (site.contains(at) || site.contains(at.below())) continue;
            BlockState floor = level.getBlockState(at.below());
            BlockState state = level.getBlockState(at);
            if (!floor.getFluidState().isEmpty() || floor.isAir() || !(state.isAir() || state.canBeReplaced())) continue;
            boolean hasStand = false;
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                if (McNavPassage.canStand(level, at.relative(dir))) { hasStand = true; break; }
            }
            if (!hasStand) continue;
            chosen = at;
            break;
        }
        check(chosen != null, "no reachable outside site-chest position");
        SitePlots.placeChestBlock(level, chosen, out);
        SitePlots.rememberChest(site, chosen);
        TownSavedData.get(level.getServer()).setDirty();
        check(TownStorage.siteContainer(level, site) != null, "site chest was not created");
        return chosen.immutable();
    }

    private BlockPos placeSupplyChest(ServerLevel level) {
        Direction out = TownStructures.doorFacing(site.facing);
        Direction side = out.getClockWise();
        List<BlockPos> candidates = new ArrayList<>();
        for (int distance = 3; distance <= 8; distance++) {
            for (Direction dir : List.of(out, out.getOpposite(), side, side.getOpposite())) {
                candidates.add(siteChest.relative(dir, distance));
                candidates.add(SitePlots.outsideEntrance(site).relative(dir, distance));
            }
        }
        BlockPos chosen = null;
        for (BlockPos candidate : candidates) {
            int ground = TownStructures.terrainTop(level, candidate.getX(), candidate.getZ());
            BlockPos at = new BlockPos(candidate.getX(), ground + 1, candidate.getZ());
            if (at.equals(siteChest) || site.contains(at) || site.contains(at.below())) continue;
            BlockState floor = level.getBlockState(at.below());
            BlockState state = level.getBlockState(at);
            if (!floor.getFluidState().isEmpty() || floor.isAir() || !(state.isAir() || state.canBeReplaced())) continue;
            boolean hasStand = false;
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                if (McNavPassage.canStand(level, at.relative(dir))) { hasStand = true; break; }
            }
            if (!hasStand) continue;
            chosen = at;
            break;
        }
        check(chosen != null, "no reachable real source chest position");
        level.setBlock(chosen, Blocks.CHEST.defaultBlockState(), 3);
        Container container = TownStorage.containerAt(level, chosen);
        check(container != null, "source block is not a real container");
        int left = TownStorage.insert(List.of(container), new ItemStack(Items.OAK_PLANKS, SOURCE_STOCK));
        check(left == 0 && TownStorage.count(List.of(container), PLANKS) == SOURCE_STOCK,
                "could not stock real source chest");
        return chosen.immutable();
    }

    private static BlockPos foundingCenter(ServerLevel level, BlockPos around) {
        BuildingType hall = CivitasData.resolveBuilding("medieval_oak", "town_hall");
        if (hall == null) return null;
        int[] size = hall.rotateSize(0);
        int[] occ = TownStructures.occupiedLocal(hall, 1);
        for (int radius = 0; radius <= 256; radius += 8) {
            for (int dx = -radius; dx <= radius; dx += 8) {
                for (int dz = -radius; dz <= radius; dz += 8) {
                    if (radius > 0 && Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int cx = around.getX() + dx;
                    int cz = around.getZ() + dz;
                    int hallX = cx - size[0] / 2;
                    int hallZ = cz - size[1] / 2;
                    int x0 = hallX + occ[0];
                    int z0 = hallZ + occ[1];
                    int x1 = hallX + occ[2];
                    int z1 = hallZ + occ[3];
                    if (TownStructures.terrainSpan(level, x0, z0, x1, z1) > 4
                            || TownStructures.footprintWet(level, x0, z0, x1, z1)) continue;
                    return new BlockPos(cx, TownStructures.terrainTop(level, cx, cz) + 1, cz);
                }
            }
        }
        return null;
    }

    private List<CitizenEntity> citizens(ServerLevel level) {
        List<CitizenEntity> out = new ArrayList<>();
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class), e -> true)) {
            if (citizen.townId() != null && town != null && citizen.townId().equals(town.id)) out.add(citizen);
        }
        out.sort(Comparator.comparing(CitizenEntity::citizenName));
        return out;
    }

    private int completions() {
        return (int) site.history.stream().filter(h -> "completed".equals(h.event)).count();
    }

    private long citizenItemTotal(ServerLevel level, String itemId) {
        long total = 0L;
        var item = BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(itemId));
        for (CitizenEntity citizen : citizens(level)) {
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (stack.is(item)) total += stack.getCount();
            }
            if (citizen.getMainHandItem().is(item)) total += citizen.getMainHandItem().getCount();
        }
        return total;
    }

    private long plankTotal(ServerLevel level) {
        Region region = region();
        long total = 0L;
        Set<Container> seen = new HashSet<>();
        for (int x = region.x0; x <= region.x1; x++) {
            for (int y = region.y0; y <= region.y1; y++) {
                for (int z = region.z0; z <= region.z1; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(pos)) continue;
                    if (level.getBlockState(pos).is(Blocks.OAK_PLANKS)) total++;
                    if (level.getBlockEntity(pos) instanceof Container container && seen.add(container)) {
                        total += containerCount(container, PLANKS);
                    }
                }
            }
        }
        total += citizenItemTotal(level, PLANKS);
        AABB box = new AABB(region.x0, region.y0, region.z0, region.x1 + 1, region.y1 + 1, region.z1 + 1);
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (drop.getItem().is(Items.OAK_PLANKS)) total += drop.getItem().getCount();
        }
        return total;
    }

    private long scaffoldTotal(ServerLevel level) {
        Region region = region();
        long total = 0L;
        Set<Container> seen = new HashSet<>();
        for (int x = region.x0; x <= region.x1; x++) {
            for (int y = region.y0; y <= region.y1; y++) {
                for (int z = region.z0; z <= region.z1; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(pos)) continue;
                    if (level.getBlockState(pos).is(Blocks.SCAFFOLDING)) total++;
                    if (level.getBlockEntity(pos) instanceof Container container && seen.add(container)) {
                        total += containerCount(container, SCAFFOLD);
                    }
                }
            }
        }
        total += citizenItemTotal(level, SCAFFOLD);
        AABB box = new AABB(region.x0, region.y0, region.z0, region.x1 + 1, region.y1 + 1, region.z1 + 1);
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (drop.getItem().is(Items.SCAFFOLDING)) total += drop.getItem().getCount();
        }
        return total;
    }

    private int scaffoldBlocks(ServerLevel level) {
        Region region = region();
        int count = 0;
        for (int x = region.x0; x <= region.x1; x++) {
            for (int y = region.y0; y <= region.y1; y++) {
                for (int z = region.z0; z <= region.z1; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.SCAFFOLDING)) count++;
                }
            }
        }
        return count;
    }    private Region region() {
        BlockPos center = town.center != null ? town.center : site.corePos();
        int[] footprint = site.footprint();
        int radius = 36;
        int y0 = site.originY - 8;
        int y1 = site.originY + Math.max(site.type().sizeY(), footprint[0]) + 16;
        return new Region(center.getX() - radius, center.getZ() - radius,
                center.getX() + radius, center.getZ() + radius, y0, y1);
    }

    private int containerCount(ServerLevel level, BlockPos pos, String itemId) {
        Container container = TownStorage.containerAt(level, pos);
        return container == null ? 0 : containerCount(container, itemId);
    }

    private static int containerCount(Container container, String itemId) {
        return TownStorage.count(List.of(container), itemId);
    }

    private String chestSummary(ServerLevel level, BlockPos pos) {
        Container container = TownStorage.containerAt(level, pos);
        if (container == null) return "none";
        List<String> stacks = new ArrayList<>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty()) {
                stacks.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath() + ":" + stack.getCount());
            }
        }
        return stacks.isEmpty() ? "empty" : String.join(",", stacks);
    }

    private String citizenLabel(ServerLevel level, String id) {
        for (CitizenEntity citizen : citizens(level)) {
            if (citizen.getStringUUID().equals(id)) {
                return citizen.citizenName() + "/" + (citizen.jobId() == null ? "?" : citizen.jobId());
            }
        }
        return id;
    }

    private String citizenInventory(ServerLevel level, String id) {
        for (CitizenEntity citizen : citizens(level)) {
            if (citizen.getStringUUID().equals(id)) {
                return citizen.citizenName() + "{" + inventoryOf(citizen) + "}";
            }
        }
        return id + "{missing}";
    }

    private String inventorySummary(ServerLevel level) {
        List<String> out = new ArrayList<>();
        for (CitizenEntity citizen : citizens(level)) {
            out.add(citizen.citizenName() + "[" + (citizen.jobId() == null ? "" : citizen.jobId())
                    + "]{" + inventoryOf(citizen) + "}");
        }
        return String.join(" | ", out);
    }

    private static String inventoryOf(CitizenEntity citizen) {
        List<String> items = new ArrayList<>();
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            ItemStack stack = citizen.inventory().getItem(i);
            if (!stack.isEmpty()) {
                items.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath() + ":" + stack.getCount());
            }
        }
        ItemStack hand = citizen.getMainHandItem();
        if (!hand.isEmpty()) {
            items.add("hand=" + BuiltInRegistries.ITEM.getKey(hand.getItem()).getPath() + ":" + hand.getCount());
        }
        return items.isEmpty() ? "empty" : String.join(",", items);
    }

    private String builderNames(ServerLevel level) {
        List<String> out = new ArrayList<>();
        for (CitizenEntity citizen : citizens(level)) {
            if (builderIds.contains(citizen.getStringUUID())) {
                out.add(citizen.citizenName() + "/" + citizen.getStringUUID());
            }
        }
        return String.join(",", out);
    }

    private String supplierName(ServerLevel level) {
        for (CitizenEntity citizen : citizens(level)) {
            if (citizen.getStringUUID().equals(supplierId)) {
                return citizen.citizenName() + "/" + citizen.getStringUUID();
            }
        }
        return String.valueOf(supplierId);
    }

    private static String shortPos(int x, int y, int z) {
        return "(" + x + "," + y + "," + z + ")";
    }

    private void note(String message) {
        trace.append(ticks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("CREW {}", message);
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write crew fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Region(int x0, int z0, int x1, int z1, int y0, int y1) {
    }
}
