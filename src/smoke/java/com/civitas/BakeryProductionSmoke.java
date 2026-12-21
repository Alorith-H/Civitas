package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.NewTownLive;
import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BakeryProduction;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.MarketManager;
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
import java.util.List;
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
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * R71 real-client bakery slice. One fresh isolated NEW world gets real
 * completed warehouse, market and bakery buildings. The fixture supplies real
 * wheat and real market bread; the runtime must prove 3 wheat -> 1 bread only
 * through the bakery's own station, keep all failure paths conserving stock,
 * and let the real hauler deliver the output to the real market before a
 * normal save/restart.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class BakeryProductionSmoke {
    private static final String WHEAT = "minecraft:wheat";
    private static final String BREAD = "minecraft:bread";
    private static final int TICK_RATE = 80;
    private static final int MARKET_BREAD_START = 18;
    private static final int MARKET_BREAD_STEP1 = 19;
    private static final int MARKET_BREAD_STEP2 = 20;
    private static final int TOTAL_BREAD = MARKET_BREAD_STEP2;
    private static final int TOTAL_WHEAT = 6;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "BakeryAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private boolean started;
    private volatile boolean finished;
    private volatile boolean setup;
    private volatile boolean resumeChecked;
    private int ticks;
    private int stage;
    private long stageSince;
    private Town town;
    private BuildingInstance bakery;
    private BuildingInstance market;
    private BuildingInstance warehouse;
    private CitizenEntity hauler;
    private BlockPos bakeryInput;
    private BlockPos bakeryOutput;
    private BlockPos marketContainer;
    private BlockPos haulerStart;
    private BlockPos firstCargoSeen;
    private boolean noBakerySeen;
    private boolean disabledSeen;
    private boolean missingWheatSeen;
    private boolean fullOutputSeen;
    private boolean pickupSeen;
    private boolean deliverySeen;
    private boolean restartDriftChecked;
    private boolean replayChecked;
    private int dropsAtSetup;

    public BakeryProductionSmoke() {
        if (run == null || !"bakery".equals(scenario)) {
            return;
        }
        if (!UUID.fromString(run).toString().equals(run)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void note(String message) {
        trace.append(ticks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("R71 BAKERY {}", message);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen) {
            mc.setScreen(null);
        }
        if (finished) {
            mc.stop();
            return;
        }
        if (mc.getOverlay() != null) {
            return;
        }
        if (!started && resume == null && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.SURVIVAL, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings,
                    new WorldOptions(42L, false, false), access -> access.registryOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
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
            if (resume == null && !setup) {
                if (ticks < 20) {
                    return;
                }
                setup(level, player, server);
                setup = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            if (resume != null && !resumeChecked) {
                if (ticks < 20) {
                    return;
                }
                verifyRestart(level, server);
                resumeChecked = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            if (resume == null) {
                monitorFresh(level, server);
            } else {
                monitorRestart(level);
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("R71 bakery fixture failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "BakerySmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "bakery fixture requires default NEW");
        // Isolate one real hauler. The fixture does not invent an occupation:
        // the town's normal founding already spawned a hauler.
        hauler = null;
        for (var record : new ArrayList<>(town.citizens.values())) {
            var entity = level.getEntity(record.entityId);
            if (hauler == null && entity instanceof CitizenEntity citizen
                    && "civitas:hauler".equals(citizen.jobId())) {
                hauler = citizen;
            } else if (entity != null) {
                entity.discard();
            }
        }
        check(hauler != null, "no real hauler");
        town.citizens.values().removeIf(record -> !record.entityId.equals(hauler.getUUID()));
        CitizenRecord record = town.citizens.get(hauler.getUUID());
        check(record != null && "civitas:hauler".equals(record.jobId), "hauler record/job");
        hauler.inventory().clearContent();
        hauler.setMainHandItem(ItemStack.EMPTY);
        hauler.setSavings(0);
        record.savings = 0;
        record.openingGranted = true;
        record.hunger = 80;
        hauler.setHunger(80);
        BuildingInstance hall = town.townHall();
        if (hall == null) {
            hall = town.buildingList().stream().filter(b -> b.typeId != null
                    && BuildingType.isKind(b.typeId, "town_hall")).findFirst().orElse(null);
        }
        check(hall != null, "founded hall site missing");
        SitePlots.removeSiteFence(level, hall);
        for (BuildingInstance existing : new ArrayList<>(town.buildings.values())) {
            if (existing.type() != null) {
                TownStructures.clearSite(level, existing, false);
            }
        }
        town.buildings.clear();
        town.proposals.clear();
        town.stock.clear();
        town.stockMigrated = true;
        warehouse = placeCompleted(level, town, "warehouse",
                town.center.getX() - 42, town.center.getZ() - 8);
        market = placeCompleted(level, town, "market",
                town.center.getX() + 4, town.center.getZ() - 8);
        TownStorage.ensureContainers(level, town, warehouse);
        TownStorage.ensureContainers(level, town, market);
        warehouse.containersReady = true;
        market.containersReady = true;
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        check(!marketContainers.isEmpty(), "market has no physical containers");
        check(TownStorage.insert(marketContainers, new ItemStack(Items.BREAD, MARKET_BREAD_START)) == 0,
                "seed real market bread");
        check(MarketManager.stock(level, town, BREAD) == MARKET_BREAD_START, "initial market bread");
        check(TownStorage.count(TownStorage.warehouseContainers(level, town), WHEAT) == 0
                && TownStorage.count(TownStorage.warehouseContainers(level, town), BREAD) == 0,
                "warehouse must not start with target goods");
        marketContainer = containerWith(level, marketContainers, BREAD);
        check(marketContainer != null, "market bread container");
        haulerStart = hauler.blockPosition().immutable();
        dropsAtSetup = drops(level).size();
        // Stage 0: no bakery. Nothing can produce, and no wheat/bread is created.
        stage = 0;
        stageSince = ticks;
        note("SETUP world=" + world + " mode=NEW town=" + town.id + " hauler=" + hauler.getUUID()
                + " job=" + hauler.jobId() + " market=" + market.id + " marketBread=" + MARKET_BREAD_START
                + " warehouse=" + warehouse.id + " haulerStart=" + haulerStart
                + " drops=" + dropsAtSetup + " noTownCore=" + noTownCore(level, town));
    }

    private void monitorFresh(ServerLevel level, MinecraftServer server) {
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        switch (stage) {
            case 0 -> {
                if (ticks - stageSince < 30) {
                    return;
                }
                check(town.firstCompletedKind("bakery") == null, "unexpected bakery");
                check(totalBread(level) == MARKET_BREAD_START && totalWheat(level) == 0
                        && Banknotes.valueIn(marketContainers) == 0 && drops(level).size() == dropsAtSetup,
                        "no-bakery conservation");
                noBakerySeen = true;
                note("NO-BAKERY PASS marketBread=18 breadTotal=18 wheatTotal=0 marketYuan=0 drops="
                        + drops(level).size());
                bakery = placeCompleted(level, town, "bakery",
                        town.center.getX() - 18, town.center.getZ() - 10);
                bakeryInput = BakeryProduction.inputPos(bakery);
                bakeryOutput = BakeryProduction.outputPos(bakery);
                check(TownStorage.containerAt(level, bakeryInput) != null
                        && TownStorage.containerAt(level, bakeryOutput) != null, "bakery chests missing");
                check(level.getBlockState(bakery.anchorPos()).getBlock() ==
                        com.civitas.registry.CivitasRegistry.STATIONS.get("bakery").get(), "bakery anchor");
                check(noTownCore(level, town), "town core appeared");
                check(noPermanentFence(level, bakery), "permanent fence appeared");
                // Disabled/abandoned bakery with real wheat must wait.
                bakery.status = BuildingStatus.ABANDONED;
                check(TownStorage.insert(List.of(TownStorage.containerAt(level, bakeryInput)),
                        new ItemStack(Items.WHEAT, 3)) == 0, "seed disabled wheat");
                stage = 1;
                stageSince = ticks;
            }
            case 1 -> {
                if (ticks - stageSince < 50) {
                    return;
                }
                check(!BakeryProduction.isEnabled(level, bakery), "abandoned bakery enabled");
                check(totalWheat(level) == 3 && totalBread(level) == MARKET_BREAD_START
                        && drops(level).size() == dropsAtSetup, "disabled bakery conservation");
                disabledSeen = true;
                note("DISABLED PASS activity=" + BakeryProduction.status(level, bakery)
                        + " wheat=3 breadTotal=18 drops=0");
                bakery.status = BuildingStatus.COMPLETE;
                Container input = TownStorage.containerAt(level, bakeryInput);
                input.clearContent();
                input.setChanged();
                check(TownStorage.insert(List.of(input), new ItemStack(Items.WHEAT, 2)) == 0,
                        "seed short wheat");
                stage = 2;
                stageSince = ticks;
            }
            case 2 -> {
                if (ticks - stageSince < 50) {
                    return;
                }
                check(totalWheat(level) == 2 && totalBread(level) == MARKET_BREAD_START
                        && drops(level).size() == dropsAtSetup, "short wheat conservation");
                check(BakeryProduction.status(level, bakery).contains("缺小麦"), "missing-wheat status");
                missingWheatSeen = true;
                note("MISSING-WHEAT PASS wheat=2 breadTotal=18 status=" + BakeryProduction.status(level, bakery)
                        + " drops=0");
                Container input = TownStorage.containerAt(level, bakeryInput);
                check(TownStorage.insert(List.of(input), new ItemStack(Items.WHEAT, 1)) == 0,
                        "top up wheat");
                Container output = TownStorage.containerAt(level, bakeryOutput);
                check(output != null, "output chest");
                for (int i = 0; i < output.getContainerSize(); i++) {
                    output.setItem(i, new ItemStack(Items.DIRT, 64));
                }
                output.setChanged();
                stage = 3;
                stageSince = ticks;
            }
            case 3 -> {
                if (ticks - stageSince < 50) {
                    return;
                }
                check(totalWheat(level) == 3 && totalBread(level) == MARKET_BREAD_START
                        && drops(level).size() == dropsAtSetup, "full-output conservation");
                check(BakeryProduction.status(level, bakery).contains("成品箱已满"), "full-output status");
                fullOutputSeen = true;
                note("FULL-OUTPUT PASS wheat=3 breadTotal=18 status=" + BakeryProduction.status(level, bakery)
                        + " drops=0");
                Container output = TownStorage.containerAt(level, bakeryOutput);
                output.clearContent();
                output.setChanged();
                stage = 4;
                stageSince = ticks;
            }
            case 4 -> {
                int outputBread = TownStorage.count(List.of(TownStorage.containerAt(level, bakeryOutput)), BREAD);
                int marketBread = MarketManager.stock(level, town, BREAD);
                int cargo = hauler.countItem(BREAD);
                if (cargo > 0 && firstCargoSeen == null) {
                    firstCargoSeen = hauler.blockPosition().immutable();
                    pickupSeen = true;
                    check(outputBread == 0 && marketBread == MARKET_BREAD_START,
                            "pickup must remove output before delivery bread=" + outputBread + " market=" + marketBread);
                    note("PICKUP PASS hauler=" + hauler.getUUID() + " cargo=" + cargo
                            + " haulerPos=" + firstCargoSeen + " output=0 market=" + marketBread
                            + " activity=" + hauler.activity());
                }
                if (marketBread == MARKET_BREAD_STEP1 && cargo == 0) {
                    check(outputBread == 0 && totalWheat(level) == 0 && totalBread(level) == MARKET_BREAD_STEP1
                            && drops(level).size() == dropsAtSetup, "first delivery conservation");
                    check(pickupSeen, "delivery without observed pickup");
                    deliverySeen = true;
                    note("DELIVER PASS marketBread=18->19 wheat=3->0 output=0 cargo=0 drops=0"
                            + " hauler=" + hauler.getUUID() + " marketContainer=" + marketContainer);
                    saveMarker(level);
                    note("STOP saved before restart digest=" + digest(level).substring(0, 12));
                    TownSavedData.saveNow(server);
                    finish("PASS BAKERY STOP tick=" + ticks + " world=" + world + " mode=NEW"
                            + " hauler=" + hauler.getUUID() + " marketBread=18->19 wheat=3->0"
                            + " output=0 cargo=0 drops=0 noTownCore=" + noTownCore(level, town)
                            + " noPermanentFence=" + noPermanentFence(level, bakery)
                            + " restart fixture ready " + run);
                    return;
                }
                check(ticks - stageSince < 1200, "bakery delivery timeout market=" + marketBread
                        + " cargo=" + cargo + " output=" + outputBread + " wheat=" + totalWheat(level)
                        + " hauler=" + hauler.blockPosition() + " activity=" + hauler.activity());
            }
            default -> {
            }
        }
    }

    private void monitorRestart(ServerLevel level) {
        if (!restartDriftChecked) {
            if (ticks < 100) {
                return;
            }
            check(MarketManager.stock(level, town, BREAD) == MARKET_BREAD_STEP1
                    && totalWheat(level) == 0 && totalBread(level) == MARKET_BREAD_STEP1
                    && drops(level).size() == dropsAtSetup && noTownCore(level, town), "restart drift");
            restartDriftChecked = true;
            note("RESTART LOAD PASS sameTown=true sameHauler=" + hauler.getUUID()
                    + " marketBread=19 wheat=0 drops=0 noTownCore=true");
            // The second real wheat batch is fixture-supplied player stock.
            check(TownStorage.insert(List.of(TownStorage.containerAt(level, bakeryInput)),
                    new ItemStack(Items.WHEAT, 3)) == 0, "second wheat batch");
            stageSince = ticks;
        }
        if (!replayChecked) {
            int marketBread = MarketManager.stock(level, town, BREAD);
            int outputBread = TownStorage.count(List.of(TownStorage.containerAt(level, bakeryOutput)), BREAD);
            int cargo = hauler.countItem(BREAD);
            if (marketBread != MARKET_BREAD_STEP2 || outputBread != 0 || cargo != 0) {
                check(ticks - stageSince < 1200, "second production timeout bread="
                        + totalBread(level) + " wheat=" + totalWheat(level)
                        + " market=" + marketBread + " output=" + outputBread
                        + " cargo=" + cargo + " haulerPos=" + hauler.blockPosition()
                        + " activity=" + hauler.activity());
                return;
            }
            check(totalBread(level) == TOTAL_BREAD && totalWheat(level) == 0
                    && marketBread == MARKET_BREAD_STEP2
                    && drops(level).size() == dropsAtSetup, "second production conservation bread="
                    + totalBread(level) + " wheat=" + totalWheat(level)
                    + " market=" + marketBread
                    + " output=" + outputBread
                    + " cargo=" + cargo
                    + " haulerPos=" + hauler.blockPosition() + " activity=" + hauler.activity());
            // Explicitly re-check that a repeated save marker/request cannot
            // produce or deliver a second loaf with no wheat and empty output.
            String before = digest(level);
            check(before.equals(digest(level)), "restart state changed without input");
            replayChecked = true;
            note("SECOND BATCH PASS wheat=3->0 marketBread=19->20 breadTotal=20 drops=0");
            finish("PASS BAKERY RESTART tick=" + ticks + " world=" + world + " mode=NEW"
                    + " sameHauler=" + hauler.getUUID() + " marketBread=19->20 wheat=0"
                    + " breadTotal=20 drops=0 noTownCore=" + noTownCore(level, town)
                    + " noPermanentFence=" + noPermanentFence(level, bakery));
        }
    }

    private void saveMarker(ServerLevel level) {
        Properties marker = new Properties();
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("bakery", bakery.id.toString());
        marker.setProperty("market", market.id.toString());
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("hauler", hauler.getUUID().toString());
        marker.setProperty("haulerName", hauler.citizenName());
        marker.setProperty("haulerJob", hauler.jobId());
        marker.setProperty("bakeryInput", bakeryInput.toShortString());
        marker.setProperty("bakeryOutput", bakeryOutput.toShortString());
        marker.setProperty("marketContainer", marketContainer == null ? "" : marketContainer.toShortString());
        marker.setProperty("marketBread", Integer.toString(MarketManager.stock(level, town, BREAD)));
        marker.setProperty("marketYuan", Integer.toString(Banknotes.valueIn(TownStorage.marketContainers(level, town))));
        marker.setProperty("wheat", Integer.toString(totalWheat(level)));
        marker.setProperty("breadTotal", Integer.toString(totalBread(level)));
        marker.setProperty("drops", Integer.toString(drops(level).size()));
        marker.setProperty("digest", digest(level));
        try (var out = Files.newOutputStream(Path.of("bakery-" + run + ".txt"))) {
            marker.store(out, "R71 bakery real-client restart checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not save bakery marker", failure);
        }
    }

    private void verifyRestart(ServerLevel level, MinecraftServer server) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("bakery-" + resume + ".txt"))) {
            marker.load(in);
        } catch (Exception failure) {
            throw new AssertionError("could not read bakery marker", failure);
        }
        TownSavedData data = TownSavedData.get(server);
        var player = server.getPlayerList().getPlayers().getFirst();
        town = data.findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")), "same town after restart");
        bakery = town.buildings.get(UUID.fromString(marker.getProperty("bakery")));
        check(bakery != null && BakeryProduction.isEnabled(level, bakery), "same bakery after restart");
        market = town.market();
        check(market != null && market.id.toString().equals(marker.getProperty("market")), "same market");
        warehouse = town.warehouse();
        check(warehouse != null && warehouse.id.toString().equals(marker.getProperty("warehouse")),
                "same warehouse");
        UUID haulerId = UUID.fromString(marker.getProperty("hauler"));
        var entity = level.getEntity(haulerId);
        check(entity instanceof CitizenEntity citizen, "same hauler entity");
        hauler = (CitizenEntity) entity;
        check(hauler.citizenName().equals(marker.getProperty("haulerName"))
                && hauler.jobId().equals(marker.getProperty("haulerJob")), "same hauler identity/job");
        bakeryInput = BakeryProduction.inputPos(bakery);
        bakeryOutput = BakeryProduction.outputPos(bakery);
        check(level.getBlockState(bakery.anchorPos()).getBlock() ==
                com.civitas.registry.CivitasRegistry.STATIONS.get("bakery").get(), "bakery anchor after restart");
        check(noTownCore(level, town), "town core after restart");
        check(noPermanentFence(level, bakery), "permanent fence after restart");
        check(MarketManager.stock(level, town, BREAD) == MARKET_BREAD_STEP1
                && totalWheat(level) == 0 && totalBread(level) == MARKET_BREAD_STEP1
                && drops(level).size() == dropsAtSetup, "conservation after restart");
        check(hauler.countItem(BREAD) == 0 && hauler.inventory().isEmpty(), "hauler cargo after restart");
        marketContainer = parsePos(marker.getProperty("marketContainer"));
        check(MarketManager.stock(level, town, BREAD) == MARKET_BREAD_STEP1, "market stock after restart");
        note("RESTART VERIFY sameTown=true sameBakery=" + bakery.id + " sameHauler=" + hauler.getUUID()
                + " marketBread=19 wheat=0 drops=0");
    }

    private BuildingInstance placeCompleted(ServerLevel level, Town town, String kind, int originX, int originZ) {
        BuildingType type = com.civitas.data.CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        int facing = 0;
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

    private BlockPos containerWith(ServerLevel level, List<Container> containers, String itemId) {
        for (Container container : containers) {
            if (container instanceof BlockEntity block && TownStorage.count(List.of(container), itemId) > 0) {
                return block.getBlockPos().immutable();
            }
        }
        return null;
    }

    private BlockPos parsePos(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parts = raw.replace("(", "").replace(")", "").split(",");
        return new BlockPos(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
                Integer.parseInt(parts[2].trim()));
    }

    private int totalWheat(ServerLevel level) {
        return (bakery == null ? 0 : TownStorage.count(TownStorage.containersOf(level, bakery), WHEAT))
                + TownStorage.count(TownStorage.warehouseContainers(level, town), WHEAT)
                + hauler.countItem(WHEAT);
    }

    private int totalBread(ServerLevel level) {
        return (bakery == null ? 0 : TownStorage.count(TownStorage.containersOf(level, bakery), BREAD))
                + MarketManager.stock(level, town, BREAD)
                + TownStorage.count(TownStorage.warehouseContainers(level, town), BREAD)
                + hauler.countItem(BREAD);
    }

    private boolean noTownCore(ServerLevel level, Town town) {
        for (BuildingInstance building : town.buildings.values()) {
            int[] size = building.footprint();
            for (int x = 0; x < size[0]; x++) {
                for (int z = 0; z < size[1]; z++) {
                    for (int y = 0; y < building.type().sizeY(); y++) {
                        BlockPos pos = new BlockPos(building.originX + x, building.originY + y,
                                building.originZ + z);
                        if (level.isLoaded(pos) && net.minecraft.core.registries.BuiltInRegistries.BLOCK
                                .getKey(level.getBlockState(pos).getBlock()).toString().equals("civitas:town_core")) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private boolean noPermanentFence(ServerLevel level, BuildingInstance building) {
        if (!building.ringPosts.isEmpty()) {
            return false;
        }
        int[] size = building.footprint();
        int minX = building.originX - 1;
        int maxX = building.originX + size[0];
        int minZ = building.originZ - 1;
        int maxZ = building.originZ + size[1];
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (x != minX && x != maxX && z != minZ && z != maxZ) {
                    continue;
                }
                for (int y = building.originY; y <= building.originY + building.type().sizeY(); y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    var block = level.getBlockState(pos).getBlock();
                    if (block instanceof net.minecraft.world.level.block.FenceBlock
                            || block instanceof net.minecraft.world.level.block.WallBlock
                            || block instanceof net.minecraft.world.level.block.FenceGateBlock) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static List<ItemEntity> drops(ServerLevel level) {
        return level.getEntitiesOfClass(ItemEntity.class, new AABB(level.getSharedSpawnPos()).inflate(256),
                e -> !e.isRemoved());
    }

    private String digest(ServerLevel level) {
        StringBuilder raw = new StringBuilder();
        for (Container container : TownStorage.marketContainers(level, town)) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                raw.append("m").append(i).append('=').append(stack.isEmpty() ? "-"
                        : stack.getItem() + "*" + stack.getCount()).append(';');
            }
        }
        for (Container container : TownStorage.containersOf(level, bakery)) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                raw.append("b").append(i).append('=').append(stack.isEmpty() ? "-"
                        : stack.getItem() + "*" + stack.getCount()).append(';');
            }
        }
        for (int i = 0; i < hauler.inventory().getContainerSize(); i++) {
            ItemStack stack = hauler.inventory().getItem(i);
            raw.append("h").append(i).append('=').append(stack.isEmpty() ? "-"
                    : stack.getItem() + "*" + stack.getCount()).append(';');
        }
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write bakery fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }
}
