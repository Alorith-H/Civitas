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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Real-client acceptance for a fresh isolated NEW town hall on a newly
 * generated flat-preset world. It never trims the 1115-step blueprint, edits
 * terrain, or places blueprint blocks. After recording each explicit NPC
 * shortage, the fixture acts as the player: it places the real site chest once
 * and delivers matching items into that container. The runtime itself must
 * fetch, settle, carry, and place every block through the NEW executor.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class NaturalNewTownSmoke {
    private static final int TICK_RATE = 400;
    private static final int STALL_TICKS = 4800;
    private static final int SUPPLY_LOW_WATER = 16;
    private static final int STOCK_TARGET = 64;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final int hallMidStopAt = Integer.getInteger("civitas.hallMidStopAt", 0);
    private final String world = "SupplyAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private boolean started;
    private volatile boolean finished;
    private long deadline;
    private int ticks;
    private boolean midStopped;
    private boolean resumeInitialized;
    private boolean midResume;
    private int lastProgress = -1;
    private int lastProgressTick;
    private int lastStatusHash;
    private String lastWorkSignature = "";
    private Town town;
    private BuildingInstance site;
    private final Map<String, Integer> supplied = new LinkedHashMap<>();
    private final Map<String, Integer> blueprintNeed = new LinkedHashMap<>();
    private int scaffoldingSupplied;
    private int requestCount;
    private int supplyEvents;
    private BlockPos siteChest;
    private final List<String> builderIds = new ArrayList<>();
    private String haulerId;
    private int crewClaimEvents;
    private int crewPlaceEvents;
    private int crewRequestEvents;
    private int crewSupplierPickups;
    private int crewSupplierDeliveries;
    private int coopPairProofs;
    private String coopProof = "";
    private final Map<String, NewTownCrew.Event> activeCrewClaims = new LinkedHashMap<>();
    private final List<CrewPair> pendingCrewPairs = new ArrayList<>();

    private static final class CrewPair {
        final NewTownCrew.Event first;
        final NewTownCrew.Event second;
        boolean firstPlaced;
        boolean secondPlaced;
        boolean counted;

        CrewPair(NewTownCrew.Event first, NewTownCrew.Event second) {
            this.first = first;
            this.second = second;
        }

        boolean matches(NewTownCrew.Event a, NewTownCrew.Event b) {
            return (first.actorId().equals(a.actorId()) && first.stepIndex() == a.stepIndex()
                    && second.actorId().equals(b.actorId()) && second.stepIndex() == b.stepIndex())
                    || (first.actorId().equals(b.actorId()) && first.stepIndex() == b.stepIndex()
                    && second.actorId().equals(a.actorId()) && second.stepIndex() == a.stepIndex());
        }
    }

    public NaturalNewTownSmoke() {
        if (run == null || !"supplied-new".equals(scenario)) return;
        if (!UUID.fromString(run).toString().equals(run)) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::beforeTick);
        NeoForge.EVENT_BUS.addListener(this::server);
        deadline = System.nanoTime() + 1_200_000_000_000L;
    }

    private void beforeTick(ServerTickEvent.Pre event) {
        if (finished || (resume != null && !midResume) || ticks < 20 || town == null || site == null) return;
        MinecraftServer server = event.getServer();
        if (!world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) return;
        try {
            ServerLevel level = server.overworld();
            pollCrewEvents(level);
            if (coopSupplyPhase()) {
                fulfillCrewDemand(level);
                if (activeCrewClaims.isEmpty() && ticks - lastProgressTick > 400) {
                    supplyRequests(level);
                }
            } else {
                supplyRequests(level);
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("Natural NEW supply fixture failed", failure);
            finish("FAIL " + failure);
        }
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

    private void server(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) return;
        ServerLevel level = server.overworld();
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        try {
            ticks++;
            if (resume != null) {
                if (ticks < 30) return;
                if (!resumeInitialized) {
                    resumeInitialized = true;
                    verifyResumeStart(level);
                    if (!midResume) {
                        verifyRestart(level);
                        return;
                    }
                }
                if (midResume) {
                    monitor(level, server);
                } else {
                    verifyRestart(level);
                }
                return;
            }
            if (ticks < 20) return;
            if (ticks == 20) {
                setup(level, server, player);
                return;
            }
            monitor(level, server);
        } catch (Throwable failure) {
            Civitas.LOGGER.error("Natural NEW town smoke failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void setup(ServerLevel level, MinecraftServer server, ServerPlayer player) {
        BlockPos center = foundingCenter(level, player.blockPosition());
        check(center != null, "no dry gentle natural hall site found near spawn");
        Direction facing = player.getDirection();
        BlockPos click = center.relative(facing.getOpposite(), 8);
        player.teleportTo(click.getX() + 0.5D, TownStructures.terrainTop(level, click.getX(), click.getZ()) + 1.0D,
                click.getZ() + 0.5D);
        note("NATURAL staging player walked to natural site center=" + center.toShortString()
                + " click=" + click.toShortString() + " facing=" + facing + " no blocks edited");
        boolean founded = TownManager.foundTown(player, player.blockPosition(), "NaturalAiSmoke", "medieval_oak");
        check(founded, "natural world could not found a town");
        TownSavedData towns = TownSavedData.get(server);
        town = towns.findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        site = town.buildingList().stream()
                .filter(b -> b.typeId != null && BuildingType.isKind(b.typeId, "town_hall"))
                .findFirst().orElse(null);
        check(site != null && site.type() != null, "hall missing");
        int plan = site.type().buildSteps(1).size();
        check(site.totalSteps == plan, "saved denominator differs from blueprint: " + site.totalSteps + " vs " + plan);
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.hasTown(town.id)
                && ai.townMode(town.id) == ControlMode.NEW, "natural town was not explicit default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "NEW runtime is not driving natural world");
        check(!site.buildTasks.isEmpty() || site.type().buildSteps(site.level).size() == site.totalSteps,
                "unexpected blueprint plan shape");
        for (BuildingType.BuildStep step : site.type().buildSteps(site.level)) {
            TownStructures.BuildTarget planned = TownStructures.targetFor(site, step);
            if (planned == null || planned.itemId() == null || planned.itemId().isBlank()) continue;
            if (!TownStructures.equivalent(level.getBlockState(planned.pos()), planned.state())) {
                blueprintNeed.merge(planned.itemId(), 1, Integer::sum);
            }
        }
        siteChest = placePlayerSiteChest(level);
        note("NATURAL REQUEST #0 kind=high-access-support item=minecraft:scaffolding qty=64"
                + " reason=full-1115-blueprint access");
        int scaffoldAdded = deliver(level, "minecraft:scaffolding", 64);
        check(scaffoldAdded == 64, "site chest could not accept scaffolding kit: " + scaffoldAdded);
        scaffoldingSupplied = scaffoldAdded;
        note("NATURAL SUPPLY #0 item=minecraft:scaffolding inserted=" + scaffoldAdded
                + " allSupplied=" + suppliedTotal());
        server.tickRateManager().setTickRate(TICK_RATE);
        lastProgress = site.placedSteps;
        lastProgressTick = ticks;
        lastWorkSignature = workSignature(level);
        note("NATURAL setup world=" + world + " default=" + ai.defaultMode() + " town=" + ai.townMode(town.id)
                + " drives=true executor=NEW preset=FLAT totalSteps=" + site.totalSteps + " blueprintSteps=" + plan
                + " initialExisting=" + (plan - blueprintTotal())
                + " status=" + site.status + " origin=" + site.originX + "," + site.originY + "," + site.originZ
                + " chest=" + site.hasSiteChest + " tickRate=" + TICK_RATE);
        note("NATURAL blueprint-need total=" + blueprintTotal() + " items=" + blueprintNeed);
        note("NATURAL citizen snapshots " + people(level));
        captureTeam(level);
    }

    private void monitor(ServerLevel level, MinecraftServer server) {
        pollCrewEvents(level);
        int placed = site.placedSteps;
        if (placed != lastProgress) {
            lastProgress = placed;
            lastProgressTick = ticks;
        }
        String signature = workSignature(level);
        if (!signature.equals(lastWorkSignature)) {
            lastWorkSignature = signature;
            lastProgressTick = ticks;
        }
        int stateHash = (placed + "|" + site.status + "|" + target() + "|" + chest(level)).hashCode();
        if (ticks % 400 == 0) {
            lastStatusHash = stateHash;
            note("NATURAL state tick=" + ticks + " status=" + site.status + " placed=" + placed + "/" + site.totalSteps
                    + " target=" + target() + " chest=" + chest(level) + " people=" + people(level));
        }
        if (resume == null && hallMidStopAt > 0 && !midStopped
                && site.status == BuildingStatus.CONSTRUCTION
                && placed >= hallMidStopAt && coopPairProofs > 0) {
            midStopped = true;
            writeRunMarker(true);
            note("NATURAL MIDSTOP saved placed=" + placed + "/" + site.totalSteps
                    + " history=" + completions() + " buildTasks=" + site.buildTasks.size()
                    + " coopPairs=" + coopPairProofs + " calls=" + crewClaimEvents + "/" + crewPlaceEvents
                    + " chest=" + chest(level) + " people=" + people(level));
            note("NATURAL midway saved; restart fixture ready " + run);
            server.tickRateManager().setFrozen(true);
            finish("PASS MIDSTOP placed=" + placed + "/" + site.totalSteps);
            return;
        }
        if (site.status == BuildingStatus.COMPLETE) {
            int remainingScaffold = scaffoldBlocks(level);
            if (remainingScaffold > 0) {
                if (ticks % 400 == 0) {
                    note("NATURAL cleanup-wait placed=" + placed + "/" + site.totalSteps
                            + " scaffoldBlocks=" + remainingScaffold
                            + " scaffolding=" + chest(level) + " people=" + people(level));
                }
                return;
            }
            check(placed == site.totalSteps && site.totalSteps == 1115,
                    "completed numerator/denominator mismatch " + placed + "/" + site.totalSteps);
            check(completions() == 1, "completion history expected once, got " + completions());
            check(CivitasAiRuntime.get(level).isNewAiEnabled(town.id), "mode changed before completion");
            verifyCoopProof();
            verifyConservation(level, "completion");
            writeRunMarker(false);
            note("NATURAL COMPLETE " + placed + "/" + site.totalSteps + " history=" + completions()
                    + " chest=" + chest(level) + " people=" + people(level));
            note("NATURAL restart fixture ready " + run);
            finish("PASS");
            return;
        }
        if (ticks - lastProgressTick > STALL_TICKS) {
            note("NATURAL STALL no progress for " + STALL_TICKS + " ticks: placed=" + placed + "/" + site.totalSteps
                    + " status=" + site.status + " target=" + target() + " chest=" + chest(level)
                    + " people=" + people(level) + " world=" + world);
            finish("FAIL STALL placed=" + placed + "/" + site.totalSteps + " target=" + target());
        }
    }

    private void verifyResumeStart(ServerLevel level) {
        Properties marker = loadMarker();
        midResume = Boolean.parseBoolean(marker.getProperty("mid", "false"));
        if (!midResume) return;
        loadSupplyTotals(marker);
        town = TownSavedData.get(level.getServer()).byId(UUID.fromString(marker.getProperty("town")));
        check(town != null, "mid-resume town missing");
        site = town.buildings.get(UUID.fromString(marker.getProperty("site")));
        check(site != null && site.type() != null, "mid-resume hall missing");
        CivitasAiRuntime runtime = CivitasAiRuntime.get(level);
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(level.getServer());
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW
                && runtime.drivesThisLevel(), "mid-resume lost default NEW");
        check(site.status == BuildingStatus.CONSTRUCTION,
                "mid-resume site is not under construction: " + site.status);
        check(site.placedSteps > 0 && site.placedSteps < site.totalSteps,
                "mid-resume progress is not partial: " + site.placedSteps + "/" + site.totalSteps);
        check(site.buildTasks.isEmpty(), "mid-resume loaded legacy buildTasks=" + site.buildTasks.size());
        check(completions() == 0, "mid-resume had completion history=" + completions());
        for (CitizenEntity citizen : citizens(level)) {
            check(citizen.civitasNavSuppressing(), "mid-resume NEW citizen reattached legacy goal " + citizen.citizenName());
        }
        siteChest = placePlayerSiteChest(level);
        captureTeam(level);
        level.getServer().tickRateManager().setTickRate(TICK_RATE);
        lastProgress = site.placedSteps;
        lastProgressTick = ticks;
        lastWorkSignature = workSignature(level);
        note("NATURAL mid restart START placed=" + site.placedSteps + "/" + site.totalSteps
                + " history=" + completions() + " buildTasks=" + site.buildTasks.size()
                + " mode=NEW chest=" + chest(level) + " people=" + people(level));
        note("NATURAL mid restart coop pairs=" + coopPairProofs + " claims=" + crewClaimEvents
                + " places=" + crewPlaceEvents + " requests=" + crewRequestEvents + " proof=" + coopProof);
    }

    private void verifyRestart(ServerLevel level) {
        Properties marker = loadMarker();
        loadSupplyTotals(marker);
        town = TownSavedData.get(level.getServer()).byId(UUID.fromString(marker.getProperty("town")));
        check(town != null, "town missing after restart");
        site = town.buildings.get(UUID.fromString(marker.getProperty("site")));
        check(site != null, "hall missing after restart");
        CivitasAiRuntime runtime = CivitasAiRuntime.get(level);
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(level.getServer());
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW
                && runtime.drivesThisLevel(), "default NEW did not persist across restart");
        check(site.status == BuildingStatus.COMPLETE && site.placedSteps == 1115 && site.totalSteps == 1115,
                "natural hall completion changed after restart: " + site.status + " " + site.placedSteps + "/" + site.totalSteps);
        check(completions() == 1, "completion history duplicated after restart: " + completions());
        for (CitizenEntity citizen : citizens(level)) {
            check(citizen.civitasNavSuppressing(), "NEW citizen reattached legacy goal " + citizen.citizenName());
        }
        verifyConservation(level, "restart-" + ticks);
        if (ticks < 70) {
            if (ticks == 30) note("NATURAL restart readback COMPLETE 1115/1115 history=1 mode=NEW chest=" + chest(level));
            return;
        }
        check(completions() == 1 && site.placedSteps == 1115, "duplicate settlement during restart window");
        note("NATURAL restart duplicate check PASS after 40 ticks");
        finish("PASS");
    }

    private void captureTeam(ServerLevel level) {
        builderIds.clear();
        haulerId = null;
        List<String> jobs = new ArrayList<>();
        for (CitizenEntity citizen : citizens(level)) {
            String job = citizen.jobId() == null ? "" : citizen.jobId();
            jobs.add(citizen.citizenName() + "=" + job);
            if (job.contains("builder")) {
                builderIds.add(citizen.getStringUUID());
            } else if (haulerId == null) {
                haulerId = citizen.getStringUUID();
            }
        }
        check(builderIds.size() == 2, "cooperative hall requires two builders, got " + builderIds);
        check(haulerId != null, "cooperative hall requires a dedicated supplier/hauler: " + jobs);
        note("NATURAL team builders=" + builderIds + " supplier=" + haulerId + " jobs=" + jobs);
    }

    private void pollCrewEvents(ServerLevel level) {
        for (NewTownCrew.Event event : NewTownLive.drainCrewEvents(level, site.id)) {
            handleCrewEvent(level, event);
        }
    }

    private void handleCrewEvent(ServerLevel level, NewTownCrew.Event event) {
        switch (event.action()) {
            case "claimed" -> {
                crewClaimEvents++;
                check(builderIds.contains(event.actorId()), "non-builder claimed crew step: " + event.actorId());
                check(!activeCrewClaims.containsKey(event.actorId()),
                        "duplicate active crew claim for " + event.actorId());
                verifyCrewDependencies(level, event);
                for (NewTownCrew.Event other : activeCrewClaims.values()) {
                    if (other.actorId().equals(event.actorId()) || other.stepIndex() == event.stepIndex()
                            || (other.x() == event.x() && other.y() == event.y() && other.z() == event.z())) {
                        continue;
                    }
                    boolean exists = pendingCrewPairs.stream().anyMatch(pair -> pair.matches(event, other));
                    if (!exists) pendingCrewPairs.add(new CrewPair(event, other));
                }
                activeCrewClaims.put(event.actorId(), event);
            }
            case "placed" -> {
                crewPlaceEvents++;
                check(builderIds.contains(event.actorId()), "non-builder placed crew step: " + event.actorId());
                NewTownCrew.Event active = activeCrewClaims.get(event.actorId());
                if (active != null && active.stepIndex() == event.stepIndex()) {
                    activeCrewClaims.remove(event.actorId());
                }
                for (CrewPair pair : pendingCrewPairs) {
                    if (pair.first.actorId().equals(event.actorId())
                            && pair.first.stepIndex() == event.stepIndex()) {
                        pair.firstPlaced = true;
                    }
                    if (pair.second.actorId().equals(event.actorId())
                            && pair.second.stepIndex() == event.stepIndex()) {
                        pair.secondPlaced = true;
                    }
                    if (pair.firstPlaced && pair.secondPlaced && !pair.counted) {
                        pair.counted = true;
                        coopPairProofs++;
                        if (coopProof.isEmpty()) {
                            coopProof = "actors=" + pair.first.actorId() + "," + pair.second.actorId()
                                    + " steps=" + pair.first.stepIndex() + "@" + pair.first.x() + "," + pair.first.y() + "," + pair.first.z()
                                    + "/" + pair.second.stepIndex() + "@" + pair.second.x() + "," + pair.second.y() + "," + pair.second.z()
                                    + " claimTicks=" + pair.first.tick() + "," + pair.second.tick()
                                    + " placeTick=" + event.tick();
                            note("NATURAL COOP PAIR " + coopProof);
                        }
                    }
                }
            }
            case "released" -> {
                NewTownCrew.Event active = activeCrewClaims.get(event.actorId());
                if (active != null && active.stepIndex() == event.stepIndex()) {
                    activeCrewClaims.remove(event.actorId());
                }
            }
            case "requested" -> {
                crewRequestEvents++;
                if (crewRequestEvents <= 12 || crewRequestEvents % 50 == 0) {
                    note("NATURAL CREW REQUEST actor=" + event.actorId() + " step=" + event.stepIndex()
                            + " item=" + event.itemId() + " count=" + event.count()
                            + " detail=" + event.detail());
                }
            }
            case "source-picked" -> {
                crewSupplierPickups++;
                check(!builderIds.contains(event.actorId()), "builder picked supplier stock: " + event.actorId());
            }
            case "supplied" -> {
                crewSupplierDeliveries++;
                check(!builderIds.contains(event.actorId()), "builder supplied site chest: " + event.actorId());
            }
            default -> {
            }
        }
    }

    private boolean coopSupplyPhase() {
        if (site == null || site.status == BuildingStatus.COMPLETE || site.status == BuildingStatus.ACTIVE) {
            return false;
        }
        TownStructures.BuildTarget current = TownStructures.currentBuildTarget(site);
        return current != null && current.pos().getY() <= site.originY + NewTownCrew.MAX_DIRECT_STEP_Y;
    }

    private void fulfillCrewDemand(ServerLevel level) {
        Map<String, Integer> demand = NewTownLive.crewDemand(level, site.id);
        if (demand.isEmpty()) return;
        List<Container> containers = TownStorage.siteContainers(level, site);
        if (containers.isEmpty()) return;
        for (Map.Entry<String, Integer> entry : demand.entrySet()) {
            String itemId = entry.getKey();
            int already = TownStorage.count(containers, itemId);
            int count = entry.getValue() - already;
            if (count <= 0) continue;
            ResourceLocation id = ResourceLocation.tryParse(itemId);
            Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
            check(item != null && item != Items.AIR, "crew demanded unknown item " + itemId);
            int added = 0;
            int remaining = count;
            while (remaining > 0) {
                int batch = Math.min(remaining, Math.max(1, new ItemStack(item).getMaxStackSize()));
                int leftover = TownStorage.insert(containers, new ItemStack(item, batch));
                int moved = batch - leftover;
                if (moved <= 0) break;
                added += moved;
                remaining -= moved;
            }
            if (added > 0) {
                supplied.merge(itemId, added, Integer::sum);
                supplyEvents++;
                note("NATURAL CREW SUPPLY item=" + itemId + " demand=" + entry.getValue() + " inserted=" + added
                        + " depotAfter=" + TownStorage.count(containers, itemId)
                        + " allSupplied=" + suppliedTotal());
            }
        }
    }

    private void verifyCrewDependencies(ServerLevel level, NewTownCrew.Event event) {
        List<BuildingType.BuildStep> steps = site.type().buildSteps(site.level);
        check(event.stepIndex() >= 0 && event.stepIndex() < steps.size(),
                "crew claim step out of range: " + event.stepIndex());
        TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(event.stepIndex()));
        check(target != null && target.pos().getX() == event.x() && target.pos().getY() == event.y()
                        && target.pos().getZ() == event.z(),
                "crew claim position mismatch: " + event);
        for (int i = 0; i < steps.size(); i++) {
            if (i == event.stepIndex()) continue;
            TownStructures.BuildTarget lower = TownStructures.targetFor(site, steps.get(i));
            if (lower == null || lower.pos().getX() != event.x() || lower.pos().getZ() != event.z()
                    || lower.pos().getY() >= event.y()) continue;
            check(TownStructures.equivalent(level.getBlockState(lower.pos()), lower.state()),
                    "crew claim dependency unsatisfied step=" + event.stepIndex()
                            + " lower=" + i + "@" + lower.pos().toShortString());
        }
    }

    private void verifyCoopProof() {
        check(builderIds.size() == 2, "cooperative hall builder count changed: " + builderIds);
        check(coopPairProofs > 0, "no overlapping two-builder placement was recorded: claims="
                + crewClaimEvents + " placements=" + crewPlaceEvents + " requests=" + crewRequestEvents);
        note("NATURAL COOP SUMMARY providers=" + builderIds.size() + " supplier=" + haulerId
                + " pairProofs=" + coopPairProofs + " claims=" + crewClaimEvents + " places=" + crewPlaceEvents
                + " requests=" + crewRequestEvents + " supplierPickups=" + crewSupplierPickups
                + " supplierDeliveries=" + crewSupplierDeliveries + " proof=" + coopProof);
    }

    private BlockPos placePlayerSiteChest(ServerLevel level) {
        if (site.hasSiteChest) {
            Container existing = TownStorage.siteContainer(level, site);
            if (existing != null) {
                return new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
            }
        }
        Direction out = TownStructures.doorFacing(site.facing);
        Direction side = out.getClockWise();
        BlockPos base = SitePlots.outsideEntrance(site);
        // A player-placed logistics chest must remain reachable outside the
        // fence/building. The automatic chestAnchor can sit inside a recessed
        // porch and become walled off once upper layers are built.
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
            if (!floor.getFluidState().isEmpty() || floor.isAir()
                    || !(state.isAir() || state.canBeReplaced())) continue;
            boolean hasStand = false;
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                if (McNavPassage.canStand(level, at.relative(dir))) {
                    hasStand = true;
                    break;
                }
            }
            if (!hasStand) continue;
            chosen = at;
            break;
        }
        check(chosen != null, "no reachable outside site-chest position");
        SitePlots.placeChestBlock(level, chosen, out);
        SitePlots.rememberChest(site, chosen);
        TownSavedData.get(level.getServer()).setDirty();
        Container placed = TownStorage.siteContainer(level, site);
        check(placed != null, "player site chest was not created");
        note("NATURAL PLAYER-CHEST placed=" + chosen.toShortString()
                + " reachable=true outsideFence=true blueprintUnchanged=true");
        return chosen;
    }

    private int deliver(ServerLevel level, String itemId, int count) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null || item == Items.AIR) {
            throw new AssertionError("unknown requested item " + itemId);
        }
        List<Container> containers = TownStorage.siteContainers(level, site);
        int remaining = count;
        int inserted = 0;
        while (remaining > 0) {
            int batch = Math.min(remaining, Math.max(1, new ItemStack(item).getMaxStackSize()));
            int left = TownStorage.insert(containers, new ItemStack(item, batch));
            int moved = batch - left;
            if (moved <= 0) break;
            inserted += moved;
            remaining -= moved;
        }
        return inserted;
    }

    private void supplyRequests(ServerLevel level) {
        if (site.status == BuildingStatus.COMPLETE || siteChest == null) return;
        TownStructures.BuildTarget current = TownStructures.currentBuildTarget(site);
        if (current == null || current.itemId() == null || current.itemId().isBlank()) return;
        if (TownStructures.equivalent(level.getBlockState(current.pos()), current.state())) return;
        List<Container> containers = TownStorage.siteContainers(level, site);
        if (containers.isEmpty()) return;
        String itemId = current.itemId();
        int depot = TownStorage.count(containers, itemId);
        if (depot >= SUPPLY_LOW_WATER) return;
        int carried = 0;
        for (CitizenEntity citizen : citizens(level)) {
            carried += citizen.countItem(itemId);
        }
        int runNeed = currentRunNeed(level, itemId);
        int blueprintRemaining = remainingNeed(level, itemId);
        if (runNeed <= 0) return;
        int available = carried + depot;
        int room = runNeed - available;
        if (room <= 0) return;
        int desiredTotal = Math.min(runNeed, STOCK_TARGET);
        int addForTotal = Math.max(0, desiredTotal - available);
        int desiredDepot = Math.min(SUPPLY_LOW_WATER, room);
        int addForDepot = Math.max(0, desiredDepot - depot);
        int want = Math.min(room, Math.max(addForTotal, addForDepot));
        if (want <= 0) return;
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        check(item != null && item != Items.AIR, "blueprint requested unknown item " + itemId);
        int request = ++requestCount;
        note("NATURAL REQUEST #" + request + " item=" + itemId + " runNeed=" + runNeed
                + " blueprintRemaining=" + blueprintRemaining + " carried=" + carried
                + " depot=" + depot + " deliver=" + want
                + " target=" + current.pos().toShortString() + " activity=" + people(level));
        int leftover = TownStorage.insert(containers, new ItemStack(item, want));
        int inserted = want - leftover;
        if (inserted <= 0) {
            note("NATURAL SUPPLY-FULL #" + request + " item=" + itemId + " depot=" + depot);
            return;
        }
        supplied.merge(itemId, inserted, Integer::sum);
        supplyEvents++;
        note("NATURAL SUPPLY #" + request + " item=" + itemId + " inserted=" + inserted
                + " depotAfter=" + TownStorage.count(containers, itemId)
                + " itemSupplied=" + supplied.get(itemId) + " allSupplied=" + suppliedTotal()
                + " chest=" + current.pos().toShortString());
    }

    private int remainingNeed(ServerLevel level, String itemId) {
        if (site == null || site.type() == null) return 0;
        List<BuildingType.BuildStep> steps = site.type().buildSteps(site.level);
        int from = Math.max(0, Math.min(steps.size(), site.placedSteps));
        int need = 0;
        for (int i = from; i < steps.size(); i++) {
            BuildingType.BuildStep step = steps.get(i);
            if (!itemId.equals(step.requiredItem())) continue;
            TownStructures.BuildTarget target = TownStructures.targetFor(site, step);
            if (target != null && !TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) {
                need++;
            }
        }
        return need;
    }

    /** Consecutive non-existing steps of the current item, so no item leaks into the next run. */
    private int currentRunNeed(ServerLevel level, String itemId) {
        if (site == null || site.type() == null) return 0;
        List<BuildingType.BuildStep> steps = site.type().buildSteps(site.level);
        int from = Math.max(0, Math.min(steps.size(), site.placedSteps));
        int need = 0;
        for (int i = from; i < steps.size(); i++) {
            BuildingType.BuildStep step = steps.get(i);
            TownStructures.BuildTarget target = TownStructures.targetFor(site, step);
            if (target != null && TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) {
                continue;
            }
            if (!itemId.equals(step.requiredItem())) break;
            need++;
        }
        return need;
    }

    private void verifyConservation(ServerLevel level, String point) {
        check(site.placedSteps == site.totalSteps && site.status == BuildingStatus.COMPLETE,
                "conservation checked before complete");
        verifyBlueprint(level);
        int needTotal = blueprintTotal();
        int grantTotal = suppliedTotal();
        check(needTotal == grantTotal, "external supply total mismatch supplied=" + grantTotal
                + " blueprintNeed=" + needTotal + " details=" + supplied);
        for (Map.Entry<String, Integer> entry : blueprintNeed.entrySet()) {
            int got = supplied.getOrDefault(entry.getKey(), 0);
            check(got == entry.getValue(), "external supply differs for " + entry.getKey()
                    + ": supplied=" + got + " need=" + entry.getValue());
        }
        for (String item : supplied.keySet()) {
            check(supplied.get(item).equals(blueprintNeed.getOrDefault(item, 0)),
                    "unexpected supplied item " + item);
        }
        Map<String, Integer> residue = residualItems(level);
        for (String item : supplied.keySet()) {
            check(residue.getOrDefault(item, 0) == 0, "leftover supplied item " + item
                    + "=" + residue.get(item) + " residue=" + residue);
        }
        int scaffolding = scaffoldBlocks(level);
        int ladders = ladderBlocks(level);
        check(scaffolding == 0, "scaffolding blocks were not cleaned up: " + scaffolding);
        check(ladders == 0, "temporary ladders were not cleaned up: " + ladders);
        check(residue.getOrDefault("minecraft:scaffolding", 0) == scaffoldingSupplied,
                "scaffolding items not conserved supplied=" + scaffoldingSupplied
                        + " residual=" + residue.getOrDefault("minecraft:scaffolding", 0));
        check(residue.getOrDefault("minecraft:ladder", 0) == 0, "unexpected ladder residual");
        note("NATURAL CONSERVATION point=" + point + " externalSupplied=" + grantTotal
                + " blueprintNeed=" + needTotal + " supplied=" + supplied
                + " scaffoldingSupplied=" + scaffoldingSupplied + " residual=" + residue
                + " scaffoldBlocks=" + scaffolding + " ladderBlocks=" + ladders
                + " placements=" + site.placedSteps + " history=" + completions());
    }

    private void verifyBlueprint(ServerLevel level) {
        BuildingType type = site.type();
        check(type != null, "building type missing");
        List<BuildingType.BuildStep> steps = type.buildSteps(site.level);
        check(steps.size() == site.totalSteps && steps.size() == 1115,
                "blueprint denominator changed: " + steps.size() + "/" + site.totalSteps);
        int checked = 0;
        for (BuildingType.BuildStep step : steps) {
            TownStructures.BuildTarget target = TownStructures.targetFor(site, step);
            check(target != null, "missing target for step " + step);
            check(TownStructures.equivalent(level.getBlockState(target.pos()), target.state()),
                    "blueprint block missing at " + target.pos() + " wanted=" + target.itemId()
                            + " state=" + target.state() + " actual=" + level.getBlockState(target.pos()));
            checked++;
        }
        check(checked == 1115, "verified blueprint count " + checked);
    }

    private Map<String, Integer> residualItems(ServerLevel level) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Container container : TownStorage.siteContainers(level, site)) {
            addResidual(out, container);
        }
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            addResidual(out, container);
        }
        for (CitizenEntity citizen : citizens(level)) {
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (!stack.isEmpty()) out.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        stack.getCount(), Integer::sum);
            }
            ItemStack hand = citizen.getMainHandItem();
            if (!hand.isEmpty()) out.merge(BuiltInRegistries.ITEM.getKey(hand.getItem()).toString(),
                    hand.getCount(), Integer::sum);
        }
        AABB area = new AABB(town.center).inflate(160.0D, 48.0D, 160.0D);
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, area)) {
            ItemStack stack = drop.getItem();
            if (!stack.isEmpty()) out.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                    stack.getCount(), Integer::sum);
        }
        return out;
    }

    private static void addResidual(Map<String, Integer> out, Container container) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty()) out.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                    stack.getCount(), Integer::sum);
        }
    }

    private int scaffoldBlocks(ServerLevel level) {
        return countBlocks(level, Blocks.SCAFFOLDING);
    }

    private int ladderBlocks(ServerLevel level) {
        return countBlocks(level, Blocks.LADDER);
    }

    private int countBlocks(ServerLevel level, net.minecraft.world.level.block.Block block) {
        BuildingType type = site.type();
        if (type == null) return -1;
        int[] size = site.footprint();
        int count = 0;
        for (int x = site.originX - 4; x < site.originX + size[0] + 4; x++) {
            for (int z = site.originZ - 4; z < site.originZ + size[1] + 4; z++) {
                for (int y = site.originY - 4; y <= site.originY + type.sizeY() + 8; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (level.hasChunkAt(pos) && level.getBlockState(pos).is(block)) count++;
                }
            }
        }
        return count;
    }

    private void loadSupplyTotals(Properties marker) {
        blueprintNeed.clear();
        supplied.clear();
        for (String key : marker.stringPropertyNames()) {
            if (key.startsWith("need.")) {
                blueprintNeed.put(key.substring(5), Integer.parseInt(marker.getProperty(key)));
            } else if (key.startsWith("supplied.")) {
                supplied.put(key.substring(9), Integer.parseInt(marker.getProperty(key)));
            }
        }
        scaffoldingSupplied = Integer.parseInt(marker.getProperty("scaffolding", "0"));
        requestCount = Integer.parseInt(marker.getProperty("requests", "0"));
        supplyEvents = Integer.parseInt(marker.getProperty("supplyEvents", "0"));
        coopPairProofs = Integer.parseInt(marker.getProperty("coopPairs", "0"));
        coopProof = marker.getProperty("coopProof", "");
        crewClaimEvents = Integer.parseInt(marker.getProperty("crewClaims", "0"));
        crewPlaceEvents = Integer.parseInt(marker.getProperty("crewPlaces", "0"));
        crewRequestEvents = Integer.parseInt(marker.getProperty("crewRequests", "0"));
        crewSupplierPickups = Integer.parseInt(marker.getProperty("crewSupplierPickups", "0"));
        crewSupplierDeliveries = Integer.parseInt(marker.getProperty("crewSupplierDeliveries", "0"));
        check(coopPairProofs > 0 && !coopProof.isBlank(), "restart lost cooperative placement proof");
        check(Integer.parseInt(marker.getProperty("blueprintTotal", "-1")) == blueprintTotal(),
                "restart blueprint total changed");
        check(Integer.parseInt(marker.getProperty("suppliedTotal", "-1")) == suppliedTotal(),
                "restart supplied total changed");
    }

    private int blueprintTotal() {
        return blueprintNeed.values().stream().mapToInt(Integer::intValue).sum();
    }

    private int suppliedTotal() {
        return supplied.values().stream().mapToInt(Integer::intValue).sum();
    }

    private static BlockPos foundingCenter(ServerLevel level, BlockPos around) {
        BuildingType hall = CivitasData.resolveBuilding("medieval_oak", "town_hall");
        if (hall == null) return null;
        int[] size = hall.rotateSize(0);
        int[] occ = TownStructures.occupiedLocal(hall, 1);
        for (int radius = 0; radius <= 512; radius += 8) {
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
                            || TownStructures.footprintWet(level, x0, z0, x1, z1)) {
                        continue;
                    }
                    return new BlockPos(cx, TownStructures.terrainTop(level, cx, cz) + 1, cz);
                }
            }
        }
        return null;
    }

    private String workSignature(ServerLevel level) {
        int items = 0;
        int stacks = 0;
        for (CitizenEntity citizen : citizens(level)) {
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (!stack.isEmpty()) {
                    items += stack.getCount();
                    stacks++;
                }
            }
            if (!citizen.getMainHandItem().isEmpty()) items += citizen.getMainHandItem().getCount();
        }
        return site.placedSteps + "|" + target() + "|" + site.status + "|" + items + "|" + stacks + "|" + chest(level);
    }

    private String target() {
        TownStructures.BuildTarget target = TownStructures.currentBuildTarget(site);
        return target == null ? "null" : target.itemId() + "@" + target.pos().toShortString();
    }

    private int completions() {
        return (int) site.history.stream().filter(h -> "completed".equals(h.event)).count();
    }

    private String chest(ServerLevel level) {
        Container container = TownStorage.siteContainer(level, site);
        if (container == null) return "none";
        List<String> stacks = new ArrayList<>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) continue;
            stacks.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath() + ":" + stack.getCount());
        }
        return stacks.isEmpty() ? "empty" : String.join(",", stacks);
    }

    private List<CitizenEntity> citizens(ServerLevel level) {
        return level.getEntitiesOfClass(CitizenEntity.class, new AABB(town.center).inflate(160.0D))
                .stream().filter(c -> town.id.equals(c.townId())).collect(Collectors.toList());
    }

    private String people(ServerLevel level) {
        List<String> out = new ArrayList<>();
        for (CitizenEntity citizen : citizens(level)) {
            List<String> items = new ArrayList<>();
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (stack.isEmpty()) continue;
                items.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath() + ":" + stack.getCount());
            }
            ItemStack hand = citizen.getMainHandItem();
            if (!hand.isEmpty()) items.add("hand=" + BuiltInRegistries.ITEM.getKey(hand.getItem()).getPath() + ":" + hand.getCount());
            String nav = "-";
            var path = citizen.getNavigation().getPath();
            if (path != null) {
                if (path.isDone()) {
                    nav = "done";
                } else {
                    BlockPos nextPos = path.getNextNodePos();
                    nav = nextPos.toShortString() + ":" + path.getNextNodeIndex() + "/" + path.getNodeCount()
                            + " next=" + level.getBlockState(nextPos)
                            + " above=" + level.getBlockState(nextPos.above());
                }
            }
            out.add(citizen.citizenName() + "[" + citizen.activity() + "@" + citizen.blockPosition().toShortString()
                    + String.format(java.util.Locale.ROOT, " pos=%.2f,%.2f,%.2f", citizen.getX(), citizen.getY(), citizen.getZ())
                    + " col=" + citizen.horizontalCollision + " ground=" + citizen.onGround()
                    + " nav=" + nav + " {" + String.join(",", items) + "}]");
        }
        return String.join(" | ", out);
    }

    private void writeRunMarker(boolean mid) {
        Properties marker = new Properties();
        marker.setProperty("mid", Boolean.toString(mid));
        marker.setProperty("placed", Integer.toString(site.placedSteps));
        marker.setProperty("town", town.id.toString());
        marker.setProperty("site", site.id.toString());
        marker.setProperty("blueprintTotal", Integer.toString(blueprintTotal()));
        marker.setProperty("suppliedTotal", Integer.toString(suppliedTotal()));
        marker.setProperty("scaffolding", Integer.toString(scaffoldingSupplied));
        marker.setProperty("requests", Integer.toString(requestCount));
        marker.setProperty("supplyEvents", Integer.toString(supplyEvents));
        marker.setProperty("coopPairs", Integer.toString(coopPairProofs));
        marker.setProperty("coopProof", coopProof);
        marker.setProperty("crewClaims", Integer.toString(crewClaimEvents));
        marker.setProperty("crewPlaces", Integer.toString(crewPlaceEvents));
        marker.setProperty("crewRequests", Integer.toString(crewRequestEvents));
        marker.setProperty("crewSupplierPickups", Integer.toString(crewSupplierPickups));
        marker.setProperty("crewSupplierDeliveries", Integer.toString(crewSupplierDeliveries));
        for (Map.Entry<String, Integer> entry : blueprintNeed.entrySet()) {
            marker.setProperty("need." + entry.getKey(), entry.getValue().toString());
        }
        for (Map.Entry<String, Integer> entry : supplied.entrySet()) {
            marker.setProperty("supplied." + entry.getKey(), entry.getValue().toString());
        }
        storeMarker(marker);
    }

    private void storeMarker(Properties marker) {
        String markerKey = resume == null ? run : resume;
        try (Writer writer = Files.newBufferedWriter(Path.of("naturalai-" + markerKey + ".txt"), StandardCharsets.UTF_8)) {
            marker.store(writer, "natural NEW town acceptance fixture");
        } catch (Exception failure) {
            throw new AssertionError("could not write natural marker", failure);
        }
    }

    private Properties loadMarker() {
        Properties marker = new Properties();
        Path path = Path.of("naturalai-" + resume + ".txt");
        check(Files.isRegularFile(path), "natural marker missing: " + path);
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            marker.load(reader);
        } catch (Exception failure) {
            throw new AssertionError("could not read natural marker", failure);
        }
        return marker;
    }

    private void note(String message) {
        trace.append(ticks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("NATURALAI {}", message);
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write natural town report", failure);
        }
        finished = true;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
