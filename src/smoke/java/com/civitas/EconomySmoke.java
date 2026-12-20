package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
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
import net.minecraft.network.chat.Component;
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
 * R64 real-client wage-to-food slice. A fresh isolated NEW world gets one real
 * completed warehouse and market. The fixture supplies real banknotes and real
 * bread; the runtime must absorb only the warehouse float, pay a real wage,
 * let the employed citizen walk to the real market, buy and eat one loaf,
 * leave the price in the market chest, and persist all of that across restart.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class EconomySmoke {
    private static final String BREAD = "minecraft:bread";
    private static final int TICK_RATE = 80;
    private static final int INITIAL_WAREHOUSE_YUAN = 250;
    private static final int INITIAL_BREAD = 19;
    private static final int START_HUNGER = 10;
    private static final int FED_HUNGER = 55;
    private static final int WAGE = 250;
    private static final int BREAD_PRICE_BEFORE = 4;
    private static final int BREAD_PRICE_AFTER = 5;
    private static final long WAGE_PERIOD = 24000L;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "EconomyAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private boolean started;
    private volatile boolean finished;
    private volatile boolean setup;
    private volatile boolean resumeChecked;
    private int ticks;
    private int stage;
    private long stageSince;
    private Town town;
    private BuildingInstance market;
    private BuildingInstance warehouse;
    private CitizenEntity worker;
    private BlockPos workerStart;
    private BlockPos marketContainerPos;
    private String requestId = "";
    private String markerDigest = "";
    private boolean noMarketSeen;
    private boolean noFoodSeen;
    private boolean noMoneySeen;
    private boolean wagePaidSeen;
    private boolean movedSeen;
    private boolean arrivedSeen;
    private boolean boughtSeen;
    private boolean floatPreservedSeen;
    private int arrivalTick = -1;
    private long wageSlotBefore = -1L;

    private final boolean recovery = "meal-recovery".equals(scenario);
    private final String point = System.getProperty("civitas.marketRecoveryMode", "");

    public EconomySmoke() {
        if (run == null || (!recovery && !"economy".equals(scenario))) {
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
        Civitas.LOGGER.info("R64 ECONOMY {}", message);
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
                if (recovery) {
                    check(point.equals("paid") || point.equals("eaten") || point.equals("conflict"), "invalid checkpoint");
                    com.civitas.town.BreadMeal.setTestHook(at -> {
                        if (at.equals(point.equals("conflict") ? "paid" : point)) interruptMeal(level, server);
                    });
                }
                setup = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            if (resume != null && !resumeChecked) {
                if (ticks < 20) {
                    return;
                }
                if (recovery && point.equals("conflict") && ticks < 100) return;
                verifyRestart(level, server);
                resumeChecked = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            if (resume == null) {
                monitorFresh(level, server);
            } else {
                if (recovery) verifyNextMeal(level);
                else monitorRestart(level, server);
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("R64 economy fixture failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "EconomySmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "economy fixture requires default NEW");
        // Isolate one real employed citizen. Other opening citizens and the
        // town hall construction site are fixture setup, not part of the meal.
        worker = null;
        for (var record : new ArrayList<>(town.citizens.values())) {
            var entity = level.getEntity(record.entityId);
            if (worker == null && entity instanceof CitizenEntity citizen
                    && "civitas:builder".equals(citizen.jobId())) {
                worker = citizen;
            } else if (entity != null) {
                entity.discard();
            }
        }
        check(worker != null, "no real employed citizen");
        town.citizens.values().removeIf(record -> !record.entityId.equals(worker.getUUID()));
        CitizenRecord record = town.citizens.get(worker.getUUID());
        check(record != null && "civitas:builder".equals(record.jobId), "worker record/job");
        // Clear opening money/items so the only wage is the real notes below.
        worker.inventory().clearContent();
        worker.setMainHandItem(ItemStack.EMPTY);
        worker.setSavings(0);
        record.savings = 0;
        record.openingGranted = true;
        record.hunger = 80;
        worker.setHunger(80);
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
        // Real finished buildings and real opening stock. No runtime mint.
        warehouse = placeCompleted(level, town, "warehouse", town.center.getX() - 42, town.center.getZ() - 8);
        // Building is complete, so TownManager's next tick would mark containers
        // ready and absorb notes as legacy float. Prepare them explicitly now so
        // the seeded notes are ordinary real stock, not a legacy migration.
        TownStorage.ensureContainers(level, town, warehouse);
        warehouse.containersReady = true;
        List<Container> warehouseContainers = TownStorage.warehouseContainers(level, town);
        check(!warehouseContainers.isEmpty(), "warehouse has no physical containers");
        check(Banknotes.pour(warehouseContainers, INITIAL_WAREHOUSE_YUAN) == INITIAL_WAREHOUSE_YUAN,
                "seed real warehouse notes");
        check(Banknotes.valueIn(warehouseContainers) == INITIAL_WAREHOUSE_YUAN, "initial warehouse yuan");
        check(town.treasuryYuan == 0, "fresh treasury must start empty before real float");
        workerStart = worker.blockPosition().immutable();
        wageSlotBefore = Banknotes.wageSlot(level.getDayTime());
        // Stage 0: no market at all. A hungry citizen waits; nothing is created.
        setHungry(level);
        stage = 0;
        stageSince = ticks;
        note("SETUP world=" + world + " mode=NEW town=" + town.id + " worker=" + worker.getUUID()
                + " name=" + worker.citizenName() + " job=" + worker.jobId() + " warehouse=" + warehouse.id
                + " warehouseContainers=" + warehouseContainers.size() + " warehouseYuan="
                + INITIAL_WAREHOUSE_YUAN + " workerStart=" + workerStart + " hunger=" + worker.hunger()
                + " workerYuan=0 bread=0 treasury=0");
    }

    private void setHungry(ServerLevel level) {
        worker.setHunger(START_HUNGER);
        CitizenRecord record = town.citizens.get(worker.getUUID());
        if (record != null) {
            record.hunger = START_HUNGER;
        }
        TownManager.markDirty(level);
    }

    private BuildingInstance placeCompleted(ServerLevel level, Town town, String kind, int originX, int originZ) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        int facing = 0;
        int[] size = type.rotateSize(facing);
        int originY = TownStructures.medianTerrain(level, originX, originZ, originX + size[0] - 1, originZ + size[1] - 1);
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

    private void monitorFresh(ServerLevel level, MinecraftServer server) {
        CitizenRecord record = town.citizens.get(worker.getUUID());
        check(record != null, "worker record disappeared");
        switch (stage) {
            case 0 -> {
                // No operational market: the hungry citizen must not mint food,
                // and the real warehouse banknotes stay untouched until wage day.
                if (ticks - stageSince < 30) {
                    return;
                }
                check(town.market() == null, "market unexpectedly exists");
                check(worker.hunger() == START_HUNGER && worker.activity().contains("等待运营市场"),
                        "no-market wait reason: hunger=" + worker.hunger() + " activity=" + worker.activity());
                check(worker.inventory().isEmpty() && worker.savings() == 0 && record.savings == 0,
                        "no-market changed worker");
                check(drops(level).isEmpty() && Banknotes.valueIn(TownStorage.warehouseContainers(level, town))
                        == INITIAL_WAREHOUSE_YUAN, "no-market conservation");
                noMarketSeen = true;
                note("NO-MARKET PASS hunger=10 activity=" + worker.activity()
                        + " workerItems=0 workerYuan=0 warehouseYuan=250 drops=0");
                market = placeCompleted(level, town, "market", town.center.getX() + 4, town.center.getZ() - 8);
                check(town.market() != null && market.isOperational(), "market not operational");
                setHungry(level);
                stage = 1;
                stageSince = ticks;
            }
            case 1 -> {
                // Market exists but has no food yet.
                if (ticks - stageSince < 30) {
                    return;
                }
                check(MarketManager.stock(level, town, BREAD) == 0, "market bread not empty");
                check(worker.hunger() == START_HUNGER && worker.activity().contains("等待市场食物"),
                        "no-food wait reason: hunger=" + worker.hunger() + " activity=" + worker.activity());
                check(worker.inventory().isEmpty() && worker.savings() == 0 && record.savings == 0,
                        "no-food changed worker");
                check(drops(level).isEmpty(), "no-food drops");
                noFoodSeen = true;
                note("NO-FOOD PASS activity=" + worker.activity() + " workerItems=0 workerYuan=0 bread=0 drops=0");
                List<Container> marketContainers = TownStorage.marketContainers(level, town);
                check(TownStorage.insert(marketContainers, new ItemStack(Items.BREAD, INITIAL_BREAD)) == 0,
                        "seed real bread");
                check(MarketManager.stock(level, town, BREAD) == INITIAL_BREAD
                        && MarketManager.price(level, town, BREAD) == BREAD_PRICE_BEFORE, "initial bread/price");
                setHungry(level);
                stage = 2;
                stageSince = ticks;
            }
            case 2 -> {
                // Bread is available but the worker has no money yet.
                if (ticks - stageSince < 30) {
                    return;
                }
                check(worker.hunger() == START_HUNGER && worker.activity().contains("缺钱买食物"),
                        "no-money wait reason: hunger=" + worker.hunger() + " activity=" + worker.activity());
                check(MarketManager.stock(level, town, BREAD) == INITIAL_BREAD
                        && Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 0,
                        "no-money changed market");
                check(worker.inventory().isEmpty() && worker.savings() == 0 && record.savings == 0,
                        "no-money changed worker");
                check(drops(level).isEmpty(), "no-money drops");
                noMoneySeen = true;
                note("NO-MONEY PASS activity=" + worker.activity() + " bread=19 marketYuan=0 workerYuan=0 drops=0");
                // Pay the real wage through the normal day-time slot and normal
                // TownManager tick. Advance to the next wage slot only.
                worker.setHunger(80);
                record.hunger = 80;
                long nextSlot = wageSlotBefore + 1;
                level.setDayTime(nextSlot * WAGE_PERIOD);
                stage = 3;
                stageSince = ticks;
            }
            case 3 -> {
                if (town.wagesPaid < 1 && ticks - stageSince < 100) {
                    return;
                }
                check(town.wagesPaid == 1, "wagesPaid=" + town.wagesPaid);
                check(worker.savings() == WAGE && record.savings == WAGE, "worker wage savings="
                        + worker.savings() + "/" + record.savings);
                check(town.treasuryYuan == 0, "treasury after wage=" + town.treasuryYuan);
                check(Banknotes.valueIn(TownStorage.warehouseContainers(level, town)) == 0, "warehouse notes not absorbed");
                wagePaidSeen = true;
                note("WAGE PASS wagesPaid=1 workerYuan=" + worker.savings() + " recordYuan=" + record.savings
                        + " treasury=0 warehouseYuan=0 absorbed=250 dayTime=" + level.getDayTime());
                setHungry(level);
                stage = 4;
                stageSince = ticks;
            }
            case 4 -> monitorMeal(level, record, false);
            default -> {
            }
        }
    }

    private void monitorMeal(ServerLevel level, CitizenRecord record, boolean restarted) {
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        int bread = MarketManager.stock(level, town, BREAD);
        int marketYuan = Banknotes.valueIn(marketContainers);
        int price = MarketManager.price(level, town, BREAD);
        if (!boughtSeen) {
            if (!movedSeen && !worker.blockPosition().equals(workerStart)) {
                movedSeen = true;
                note("MOVE worker=" + worker.getUUID() + " from=" + workerStart + " to=" + worker.blockPosition()
                        + " activity=" + worker.activity());
            }
            if (worker.activity().contains("去市场")) {
                check(marketContainerPos != null || (marketContainerPos = marketContainerWith(level, BREAD)) != null,
                        "no market container with bread");
            }
            if (marketContainerPos != null && !arrivedSeen && CitizenBlocks.inReach(worker, marketContainerPos)) {
                arrivedSeen = true;
                arrivalTick = ticks;
                check(worker.onGround(), "worker not on ground at market");
                note("ARRIVE worker=" + worker.getUUID() + " workerPos=" + worker.blockPosition()
                        + " container=" + marketContainerPos + " inReach=true onGround=" + worker.onGround()
                        + " activity=" + worker.activity());
            }
            check(ticks - stageSince < 1200, "meal timeout bread=" + bread + " yuan=" + marketYuan
                    + " savings=" + worker.savings() + " hunger=" + worker.hunger()
                    + " workerPos=" + worker.blockPosition() + " activity=" + worker.activity());
            if (bread == INITIAL_BREAD - 1 && marketYuan == BREAD_PRICE_BEFORE
                    && worker.savings() == WAGE - BREAD_PRICE_BEFORE && record.savings == worker.savings()) {
                check(town.marketRequests.size() == 1, "expected exactly one recorded NPC purchase request");
                requestId = town.marketRequests.iterator().next();
                boughtSeen = true;
                stageSince = ticks;
                note("MEAL PASS worker=" + worker.getUUID() + " item=bread qty=1 price=4"
                        + " bread=19->18 marketYuan=0->4 workerYuan=250->246 recordYuan=246"
                        + " workerBread=0 hunger=10->55 drops=" + drops(level).size()
                        + " price=4->" + price + " arrivedTick=" + arrivalTick + " request=" + requestId);
            }
            return;
        }
        // The meal must be exactly once and the market float must survive a
        // later wage cycle (the treasury is empty, so no new wage is paid).
        if (restarted) {
            if (ticks - stageSince < 100) {
                return;
            }
            check(bread == INITIAL_BREAD - 1 && marketYuan == BREAD_PRICE_BEFORE
                    && worker.savings() == WAGE - BREAD_PRICE_BEFORE && record.savings == worker.savings()
                    && worker.hunger() == FED_HUNGER, "restart drift");
            check(town.wagesPaid == 1 && town.treasuryYuan == 0, "restart duplicate wage");
            check(drops(level).isEmpty(), "restart drops");
            // Replaying the same persisted request must be rejected without a
            // second purchase even if the citizen is hungry again.
            setHungry(level);
            String replay = requestId;
            int beforeBread = bread;
            int beforeYuan = marketYuan;
            int beforeSavings = worker.savings();
            boolean replayAccepted = MarketManager.citizenBuyAndConsume(worker, level, town, BREAD, replay);
            check(!replayAccepted && MarketManager.stock(level, town, BREAD) == beforeBread
                    && Banknotes.valueIn(marketContainers) == beforeYuan && worker.savings() == beforeSavings
                    && worker.hunger() == START_HUNGER && record.savings == beforeSavings,
                    "replayed request changed state");
            // Restore the fed state after the explicit replay probe.
            worker.setHunger(FED_HUNGER);
            record.hunger = FED_HUNGER;
            note("RESTART PASS sameTown=true sameWorker=" + worker.getUUID() + " job=" + worker.jobId()
                    + " bread=18 marketYuan=4 workerYuan=246 recordYuan=246 hunger=55 wagesPaid=1"
                    + " treasury=0 drops=0 persistedRequest=true replayRejected=true");
            finish("PASS ECONOMY RESTART tick=" + ticks + " world=" + world + " mode=NEW"
                    + " worker=" + worker.getUUID() + " wage=250 bread=18 marketYuan=4 workerYuan=246"
                    + " hunger=55 price=5 wagesPaid=1 drops=0 replayRejected=true");
            return;
        }
        if (ticks - stageSince < 30) {
            return;
        }
        check(bread == INITIAL_BREAD - 1 && marketYuan == BREAD_PRICE_BEFORE
                && worker.savings() == WAGE - BREAD_PRICE_BEFORE && record.savings == worker.savings()
                && worker.hunger() == FED_HUNGER && price == BREAD_PRICE_AFTER,
                "meal final state bread=" + bread + " yuan=" + marketYuan + " savings=" + worker.savings()
                        + " hunger=" + worker.hunger() + " price=" + price);
        check(worker.inventory().isEmpty(), "worker still holds bread");
        check(drops(level).isEmpty(), "meal drops");
        check(totalYuan(level) == INITIAL_WAREHOUSE_YUAN, "yuan conservation " + totalYuan(level));
        check(totalBread(level) == INITIAL_BREAD - 1, "bread conservation " + totalBread(level));
        check(town.hasMarketRequest(requestId), "request not recorded");
        // Advance one more wage slot: wages fail (treasury empty), but the old
        // absorbNotesIntoTreasury would have stolen this market float.
        long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
        level.setDayTime(nextSlot * WAGE_PERIOD);
        floatPreservedSeen = true;
        note("CONSERVATION PASS yuanTotal=250 breadTotal=18 workerInventory=0 drops=0 request=" + requestId);
        saveMarker(level, record);
        note("STOP saved before restart request=" + requestId + " digest=" + markerDigest.substring(0, 12)
                + " marketFloat=4");
        TownSavedData.saveNow(level.getServer());
        finish("PASS ECONOMY STOP tick=" + ticks + " world=" + world + " mode=NEW"
                + " worker=" + worker.getUUID() + " job=" + worker.jobId() + " wage=250"
                + " bread=19->18 marketYuan=0->4 workerYuan=250->246 hunger=10->55 price=4->5"
                + " drops=0 yuanTotal=250 breadTotal=18 request=" + requestId
                + " restart fixture ready " + run);
    }

    private void monitorRestart(ServerLevel level, MinecraftServer server) {
        CitizenRecord record = town.citizens.get(worker.getUUID());
        check(record != null, "worker record missing after restart");
        // First wait a full extra wage slot with an empty treasury: the market's
        // 4 yuan float must not be absorbed into the treasury.
        if (!floatPreservedSeen) {
            if (ticks < 80) {
                return;
            }
            check(town.wagesPaid == 1 && town.treasuryYuan == 0, "post-restart wage/treasury drift");
            check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == BREAD_PRICE_BEFORE
                    && Banknotes.valueIn(TownStorage.warehouseContainers(level, town)) == 0,
                    "market float absorbed or warehouse notes appeared");
            floatPreservedSeen = true;
            stageSince = ticks;
            note("FLOAT PRESERVED marketYuan=4 treasury=0 wagesPaid=1 after extra wage slot dayTime="
                    + level.getDayTime());
            return;
        }
        monitorMeal(level, record, true);
    }

    private void interruptMeal(ServerLevel level, MinecraftServer server) {
        check(town.marketPending != null && worker.getUUID().equals(town.marketPending.getUUID("worker")),
                "wrong meal worker");
        requestId = town.marketPending.getString("request");
        CitizenRecord record = town.citizens.get(worker.getUUID());
        boolean paid = !point.equals("eaten");
        check(!town.hasMarketRequest(requestId) && record.savings == WAGE && record.hunger == START_HUNGER
                && worker.savings() == 246 && worker.hunger() == (paid ? 10 : 55)
                && worker.inventory().countItem(Items.BREAD) == (paid ? 1 : 0)
                && MarketManager.stock(level, town, BREAD) == 18 && totalYuan(level) == WAGE
                && Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 4
                && drops(level).isEmpty(), "unexpected meal checkpoint");
        check(marketContainerPos != null && CitizenBlocks.inReach(worker, marketContainerPos), "not at market");
        // Invalid combination: bread is still in the bag but hunger is neither
        // the documented starting value nor the completed meal value.
        if (point.equals("conflict")) worker.setHunger(11);
        saveMarker(level, record);
        server.saveAllChunks(false, true, false);
        TownSavedData.saveNow(server);
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), "CRASH MEAL point=" + point + " worker="
                    + worker.getUUID() + " request=" + requestId + " savings=246 record=250 market=4 bread=18 bag="
                    + worker.inventory().countItem(Items.BREAD) + " hunger=" + worker.hunger()
                    + " restart fixture ready " + run + "\n" + trace);
        } catch (java.io.IOException failure) {
            throw new AssertionError(failure);
        }
        Runtime.getRuntime().halt(69);
    }

    private void verifyNextMeal(ServerLevel level) {
        check(ticks < 600 && totalYuan(level) == WAGE && town.wagesPaid == 1 && drops(level).isEmpty(),
                "money, wage, drops or timeout");
        if (ticks <= 100) {
            check(totalBread(level) == 18 && worker.savings() == 246 && worker.hunger() == 55
                    && town.marketRequests.size() == 1, "duplicate meal");
            if (ticks == 100) setHungry(level);
            return;
        }
        if (town.marketRequests.size() < 2) return;
        CitizenRecord record = town.citizens.get(worker.getUUID());
        check(town.marketRequests.size() == 2 && town.hasMarketRequest(requestId)
                && town.marketPending == null && record.savings == 241 && worker.savings() == 241
                && record.hunger == 55 && worker.hunger() == 55 && totalBread(level) == 17
                && worker.inventory().isEmpty() && MarketManager.stock(level, town, BREAD) == 17
                && Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 9, "second meal");
        finish("PASS MEAL RECOVERY " + point + " worker=" + worker.getUUID()
                + " meals=2 bread=17 savings=241 cash=9 total=250 hunger=55 drops=0");
    }

    private void saveMarker(ServerLevel level, CitizenRecord record) {
        Properties marker = new Properties();
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("market", market.id.toString());
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("worker", worker.getUUID().toString());
        marker.setProperty("workerName", worker.citizenName());
        marker.setProperty("workerJob", worker.jobId());
        marker.setProperty("requestId", requestId);
        marker.setProperty("bread", Integer.toString(MarketManager.stock(level, town, BREAD)));
        marker.setProperty("price", Integer.toString(MarketManager.price(level, town, BREAD)));
        marker.setProperty("marketYuan", Integer.toString(Banknotes.valueIn(TownStorage.marketContainers(level, town))));
        marker.setProperty("workerYuan", Integer.toString(worker.savings()));
        marker.setProperty("recordYuan", Integer.toString(record.savings));
        marker.setProperty("hunger", Integer.toString(worker.hunger()));
        marker.setProperty("wagesPaid", Long.toString(town.wagesPaid));
        marker.setProperty("treasury", Integer.toString(town.treasuryYuan));
        marker.setProperty("lastWageDay", Long.toString(town.lastWageDay));
        marker.setProperty("dayTime", Long.toString(level.getDayTime()));
        marker.setProperty("marketContainer", marketContainerPos == null ? "" : marketContainerPos.toShortString());
        markerDigest = digest(TownStorage.marketContainers(level, town), worker.inventory());
        marker.setProperty("digest", markerDigest);
        try (var out = Files.newOutputStream(Path.of("economy-" + run + ".txt"))) {
            marker.store(out, "R64 wage-to-food real-client restart checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not save economy marker", failure);
        }
    }

    private void verifyRestart(ServerLevel level, MinecraftServer server) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("economy-" + resume + ".txt"))) {
            marker.load(in);
        } catch (Exception failure) {
            throw new AssertionError("could not read economy marker", failure);
        }
        TownSavedData data = TownSavedData.get(server);
        var player = server.getPlayerList().getPlayers().getFirst();
        town = data.findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")), "same town after restart");
        market = town.market();
        check(market != null && market.id.toString().equals(marker.getProperty("market"))
                && market.isOperational(), "same market after restart");
        warehouse = town.warehouse();
        check(warehouse != null && warehouse.id.toString().equals(marker.getProperty("warehouse")),
                "same warehouse after restart");
        UUID workerId = UUID.fromString(marker.getProperty("worker"));
        var entity = level.getEntity(workerId);
        check(entity instanceof CitizenEntity citizen, "same worker entity after restart");
        worker = (CitizenEntity) entity;
        check(worker.citizenName().equals(marker.getProperty("workerName"))
                && worker.jobId().equals(marker.getProperty("workerJob")), "same worker identity/job");
        CitizenRecord record = town.citizens.get(workerId);
        check(record != null, "worker record after restart");
        requestId = marker.getProperty("requestId");
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        if (recovery && point.equals("conflict")) {
            check(town.marketPending != null && town.marketPending.getBoolean("conflict")
                    && requestId.equals(town.marketPending.getString("request"))
                    && !MarketManager.citizenBuyAndConsume(worker, level, town, BREAD, "new-" + run)
                    && town.marketRequests.isEmpty() && !town.hasMarketRequest(requestId)
                    && digest(marketContainers, worker.inventory()).equals(marker.getProperty("digest"))
                    && worker.hunger() == 11 && record.hunger == 10 && record.savings == 250
                    && worker.savings() == 246 && totalYuan(level) == 250 && totalBread(level) == 19
                    && worker.inventory().countItem(Items.BREAD) == 1 && drops(level).isEmpty(), "unsafe recovery");
            finish("PASS MEAL CONFLICT locked worker=" + workerId + " unchanged ticks=" + ticks);
            return;
        }
        if (!recovery) check(digest(marketContainers, worker.inventory()).equals(marker.getProperty("digest")),
                "market/worker inventory digest after restart");
        check(MarketManager.stock(level, town, BREAD) == 18
                && MarketManager.price(level, town, BREAD) == BREAD_PRICE_AFTER, "bread/price after restart");
        check(Banknotes.valueIn(marketContainers) == BREAD_PRICE_BEFORE, "market float after restart");
        check(worker.savings() == 246 && record.savings == 246, "savings after restart");
        check(worker.hunger() == FED_HUNGER && record.hunger == FED_HUNGER, "hunger after restart");
        check(town.wagesPaid == 1 && town.treasuryYuan == 0, "wage/treasury after restart");
        check(town.hasMarketRequest(requestId), "request id not persisted");
        check(worker.inventory().isEmpty() && drops(level).isEmpty(), "worker inventory/drops after restart");
        check(totalYuan(level) == INITIAL_WAREHOUSE_YUAN && totalBread(level) == INITIAL_BREAD - 1,
                "conservation after restart");
        marketContainerPos = marketContainerPos(marker.getProperty("marketContainer"));
        markerDigest = marker.getProperty("digest");
        boughtSeen = true;
        arrivedSeen = true;
        movedSeen = true;
        if (recovery) {
            check(town.marketPending == null && town.marketRequests.size() == 1, "unresolved meal");
            check(!MarketManager.citizenBuyAndConsume(worker, level, town, BREAD, requestId), "replayed meal");
            note("RECOVERED worker=" + workerId + " request=" + requestId
                    + " savings=246 record=246 hunger=55 bread=18 market=4 replayRejected=true");
            return;
        }
        // Move to the next wage slot so an empty-treasury wage tick runs again.
        long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
        level.setDayTime(nextSlot * WAGE_PERIOD);
        note("RESTART LOAD PASS sameTown=true sameWorker=" + worker.getUUID() + " bread=18 marketYuan=4"
                + " workerYuan=246 hunger=55 wagesPaid=1 persistedRequest=true digest="
                + markerDigest.substring(0, 12));
    }

    private BlockPos marketContainerPos(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parts = raw.replace("(", "").replace(")", "").split(",");
        return new BlockPos(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
                Integer.parseInt(parts[2].trim()));
    }

    private BlockPos marketContainerWith(ServerLevel level, String itemId) {
        for (Container container : TownStorage.marketContainers(level, town)) {
            if (container instanceof BlockEntity block && TownStorage.count(List.of(container), itemId) > 0) {
                return block.getBlockPos().immutable();
            }
        }
        return null;
    }

    private int totalYuan(ServerLevel level) {
        return Banknotes.valueIn(TownStorage.marketContainers(level, town))
                + Banknotes.valueIn(TownStorage.warehouseContainers(level, town))
                + worker.savings() + Banknotes.valueIn(List.of(worker.inventory())) + town.treasuryYuan;
    }

    private int totalBread(ServerLevel level) {
        return MarketManager.stock(level, town, BREAD) + worker.inventory().countItem(Items.BREAD)
                + TownStorage.count(TownStorage.warehouseContainers(level, town), BREAD);
    }

    private static List<ItemEntity> drops(ServerLevel level) {
        return level.getEntitiesOfClass(ItemEntity.class, new AABB(level.getSharedSpawnPos()).inflate(256),
                e -> !e.isRemoved());
    }

    private static String digest(List<Container> market, Container workerInventory) {
        StringBuilder raw = new StringBuilder();
        for (Container container : market) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                raw.append("m").append(i).append('=').append(stack.isEmpty() ? "-"
                        : stack.getItem() + "*" + stack.getCount()).append(';');
            }
        }
        raw.append("|worker|");
        for (int i = 0; i < workerInventory.getContainerSize(); i++) {
            ItemStack stack = workerInventory.getItem(i);
            raw.append(i).append('=').append(stack.isEmpty() ? "-"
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

    private void freezeAndFinish(MinecraftServer server, String outcome) {
        server.tickRateManager().setFrozen(true);
        finish(outcome);
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write economy fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }
}
