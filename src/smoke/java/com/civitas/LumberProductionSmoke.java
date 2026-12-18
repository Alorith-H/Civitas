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
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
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

    public LumberProductionSmoke() {
        if (run == null || !"lumber-production".equals(scenario)) {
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
                + " item=" + ITEM + " prefilled=0");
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
                    + " activity=" + worker.activity());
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
                + " minSourceDistanceSq=" + minSourceDistance + " drops=" + dropCount(level));
        finish("PASS LUMBER-DEPOSIT tick=" + ticks + " item=" + ITEM + " sourceBlockBroken=1"
                + " workerMoved=true holdingSeen=true warehouse=1 drops=0");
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
        long placedInput = 1; // the one fixture block of real spruce_log placed in the world
        long tracked = warehouseTotal(level) + worker.countItem(ITEM) + dropCount(level);
        check(tracked == placedInput, "real item conservation failed: tracked=" + tracked
                + " input=" + placedInput + " warehouse=" + warehouseTotal(level)
                + " worker=" + worker.countItem(ITEM) + " drops=" + dropCount(level));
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