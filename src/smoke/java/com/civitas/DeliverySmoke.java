package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.block.StationBlock;
import com.civitas.client.TownScreen;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.registry.CivitasRegistry;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.DeliveryTransaction;
import com.civitas.town.MarketDelivery;
import com.civitas.town.MarketManager;
import com.civitas.town.MarketOrder;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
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
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * R73 real-client online-market order slice. One fresh isolated NEW world
 * places a completed real market and warehouse, a real hauler, and real
 * wheat/banknotes in the market containers. The player checks 32/33/64/65
 * distance quotes, fails an unaffordable order, orders wheat to a 40-block
 * destination through TownScreen, lets the real hauler pick up and deliver
 * it, then orders a second item and cancels it through the real Orders tab.
 * Normal save/restart keeps the same town, hauler, goods, cash, fee and
 * settled order status.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class DeliverySmoke {
    private static final String DELIVERY_SCENARIO = "delivery";
    private static final String RETURN_SCENARIO = "delivery-return";
    private static final String RECOVERY_SCENARIO = "delivery-recovery";
    private static final String WAIT_SCENARIO = "delivery-wait";
    private static final String WHEAT = "minecraft:wheat";
    private static final int TICK_RATE = 80;
    private static final int INITIAL_WHEAT = 17;
    private static final int INITIAL_MARKET_YUAN = 20;
    private static final int INITIAL_PLAYER_YUAN = 4;
    private static final int REAL_ORDER_PLAYER_YUAN = 20;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String returnStop = System.getProperty("civitas.deliveryReturnStop", "returning");
    private final String recoveryMode = System.getProperty("civitas.deliveryRecoveryMode", "");
    private final boolean returnCase = RETURN_SCENARIO.equals(scenario);
    private final boolean recoveryCase = RECOVERY_SCENARIO.equals(scenario);
    private final boolean waitCase = WAIT_SCENARIO.equals(scenario);
    private final String world = "DeliveryAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private volatile boolean started;
    private volatile boolean finished;
    private volatile boolean setup;
    private volatile boolean resumeChecked;
    private volatile boolean allowInsufficientAttempt;
    private volatile boolean allowRealOrder1;
    private volatile boolean allowRealOrder2;
    private volatile boolean allowCancelOrder2;
    private volatile boolean allowCancelCarried;
    private volatile boolean guiInsufficientRequested;
    private volatile boolean guiOrder1Requested;
    private volatile boolean guiOrder2Requested;
    private volatile boolean guiCancelRequested;
    private volatile String insufficientRequestId = "";
    private volatile String order1RequestId = "";
    private volatile String order2RequestId = "";
    private volatile String cancelRequestId = "";
    private int ticks;
    private int stage;
    private int stageSince;
    private int dropsAtSetup;
    private Town town;
    private BuildingInstance market;
    private BuildingInstance warehouse;
    private CitizenEntity hauler;
    private BlockPos marketStation;
    private BlockPos marketCore;
    private BlockPos destination;
    private BlockPos haulerStart;
    private int directionX;
    private int directionZ;
    private UUID order1Id;
    private UUID order2Id;
    private String markerDigest = "";
    private String returnResumePhase = "";
    private String returnSettledDigest = "";
    private boolean returnSawReturned;
    private int returnSettledTicks;
    private String recoveryOrderId = "";
    private boolean recoveryCancelSent;
    private boolean recoveryPendingSeen;
    private boolean recoveryFinalChecked;
    private int recoverySettledTicks;
    private String recoverySettledDigest = "";
    private String waitPhase = "";
    private String waitDigest = "";
    private long waitDeliveredTick;
    private int waitOccupiedSlots;
    private int waitDirtStacks;

    public DeliverySmoke() {
        if (run == null || !(DELIVERY_SCENARIO.equals(scenario)
                || RETURN_SCENARIO.equals(scenario) || RECOVERY_SCENARIO.equals(scenario)
                || WAIT_SCENARIO.equals(scenario))) {
            return;
        }
        if (!UUID.fromString(run).toString().equals(run)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void note(String message) {
        trace.append(ticks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("R73 DELIVERY {}", message);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        String text = event.getMessage().getString();
        chat.add(text);
        note("CLIENT CHAT " + text);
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
        if (!recoveryCase && resume == null && mc.screen instanceof TownScreen screen) {
            try {
                driveScreen(screen);
            } catch (ReflectiveOperationException | AssertionError failure) {
                finish("FAIL delivery screen " + failure);
            }
        }
    }

    private void driveScreen(TownScreen screen) throws ReflectiveOperationException {
        var snapshotField = TownScreen.class.getDeclaredField("snapshot");
        snapshotField.setAccessible(true);
        CompoundTag snapshot = (CompoundTag) snapshotField.get(screen);
        if (returnCase && allowCancelCarried && !guiCancelRequested) {
            if (!screen.isOrdersTab()) {
                press(screen, "订单");
                note("RETURN CLIENT opened carried order tab");
                return;
            }
            boolean pressed = pressFirst(screen, "取消");
            if (pressed) {
                cancelRequestId = screen.lastMarketRequestId();
                guiCancelRequested = true;
                note("RETURN CLIENT clicked carried cancel order=" + cancelRequestId);
            }
            return;
        }
        if (allowInsufficientAttempt && !guiInsufficientRequested
                && snapshot.getBoolean("deliveryInRange")
                && snapshot.getInt("playerCurrency") == INITIAL_PLAYER_YUAN
                && snapshot.getInt("deliveryDistanceFee") == 1
                && wheatRow(snapshot).getInt("stock") == INITIAL_WHEAT
                && wheatRow(snapshot).getInt("price") == 3
                && wheatRow(snapshot).getInt("deliveryTotal") == 5) {
            pressItemButton(screen, "订", WHEAT, MarketManager.goods().indexOf(WHEAT));
            insufficientRequestId = screen.lastMarketRequestId();
            guiInsufficientRequested = true;
            note("CLIENT clicked delivery order with 4 yuan request=" + insufficientRequestId);
        } else if (allowRealOrder1 && !guiOrder1Requested && !screen.isOrdersTab()
                && snapshot.getBoolean("deliveryInRange")
                && snapshot.getInt("playerCurrency") == REAL_ORDER_PLAYER_YUAN
                && snapshot.getInt("deliveryDistanceFee") == 1
                && wheatRow(snapshot).getInt("stock") == INITIAL_WHEAT
                && wheatRow(snapshot).getInt("price") == 3
                && wheatRow(snapshot).getInt("deliveryFee") == 2
                && wheatRow(snapshot).getInt("deliveryTotal") == 5) {
            pressItemButton(screen, "订", WHEAT, MarketManager.goods().indexOf(WHEAT));
            order1RequestId = screen.lastMarketRequestId();
            guiOrder1Requested = true;
            note("CLIENT clicked real delivery order request=" + order1RequestId
                    + " distance=" + snapshot.getDouble("deliveryDistance"));
        } else if (allowRealOrder2 && !guiOrder2Requested && !screen.isOrdersTab()
                && snapshot.getBoolean("deliveryInRange")
                && snapshot.getInt("playerCurrency") == 15
                && wheatRow(snapshot).getInt("stock") == 16
                && wheatRow(snapshot).getInt("price") == 4
                && wheatRow(snapshot).getInt("deliveryFee") == 2
                && wheatRow(snapshot).getInt("deliveryTotal") == 6
                && hasOrderStatus(snapshot, "DELIVERED")) {
            pressItemButton(screen, "订", WHEAT, MarketManager.goods().indexOf(WHEAT));
            order2RequestId = screen.lastMarketRequestId();
            guiOrder2Requested = true;
            note("CLIENT clicked second delivery order request=" + order2RequestId
                    + " stock=16 price=4 deliveryFee=2");
        } else if (allowCancelOrder2 && !guiCancelRequested) {
            if (!screen.isOrdersTab()) {
                press(screen, "订单");
                note("CLIENT opened orders tab");
            } else {
                boolean pressed = pressFirst(screen, "取消");
                if (pressed) {
                    cancelRequestId = screen.lastMarketRequestId();
                    guiCancelRequested = true;
                    note("CLIENT clicked cancel for order=" + cancelRequestId);
                }
            }
        }
    }

    private void server(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        ticks++;
        if (ticks > 5000) {
            finish("FAIL delivery timeout ticks=" + ticks + " stage=" + stage);
            return;
        }
        ServerLevel level = server.overworld();
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        try {
            if (resume == null && !setup) {
                if (ticks < 20) return;
                setup(level, player, server);
                setup = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            if (resume != null && !resumeChecked) {
                if (ticks < 20) return;
                if (recoveryCase) {
                    verifyRecoveryLoad(level, player, server);
                } else if (returnCase) {
                    verifyReturnRestart(level, player, server);
                } else if (waitCase) {
                    verifyWaitRestart(level, player, server);
                } else {
                    verifyRestart(level, player, server);
                }
                resumeChecked = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            if (resume == null) {
                if (recoveryCase) {
                    monitorRecoveryFresh(level, player, server);
                } else if (returnCase) {
                    monitorReturnFresh(level, player, server);
                } else if (waitCase) {
                    monitorWaitFresh(level, player, server);
                } else {
                    monitorFresh(level, player, server);
                }
            } else {
                if (recoveryCase) {
                    monitorRecoveryResume(level, player, server);
                } else if (returnCase) {
                    monitorReturnRestart(level, player, server);
                } else if (waitCase) {
                    monitorWaitRestart(level, player, server);
                } else {
                    monitorRestart(level, player);
                }
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("R73 delivery fixture failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "DeliverySmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "delivery fixture requires default NEW");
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
        // Put the market's physical core at the town centre so the 32/33/64/65
        // quote checks are governed only by market-to-destination distance
        // and the town's 64-block territory radius.
        market = placeCompleted(level, town, "market",
                town.center.getX() - 10, town.center.getZ() - 6);
        TownStorage.ensureContainers(level, town, warehouse);
        TownStorage.ensureContainers(level, town, market);
        warehouse.containersReady = true;
        market.containersReady = true;
        marketCore = market.corePos().immutable();
        // The market is placed around the town centre after founding, so move
        // the real hauler to a clear initial stand outside the yard before the
        // job starts. From there the test observes normal NEW pathfinding in
        // through the gate, pickup, and normal carrying navigation back out.
        var outward = TownStructures.doorFacing(market.facing);
        BlockPos outside = SitePlots.outsideEntrance(market);
        int haulerX = outside.getX() + outward.getStepX() * 4;
        int haulerZ = outside.getZ() + outward.getStepZ() * 4;
        int haulerY = TownStructures.terrainTop(level, haulerX, haulerZ) + 1;
        level.getChunkAt(new BlockPos(haulerX, haulerY, haulerZ));
        hauler.teleportTo(haulerX + 0.5D, haulerY, haulerZ + 0.5D);
        haulerStart = hauler.blockPosition().immutable();
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        check(!marketContainers.isEmpty(), "market has no physical containers");
        check(TownStorage.insert(marketContainers, new ItemStack(Items.WHEAT, INITIAL_WHEAT)) == 0,
                "seed market wheat");
        check(Banknotes.put(marketContainers, Banknotes.compose(INITIAL_MARKET_YUAN)).isEmpty(),
                "seed market cash");
        check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT, "initial market wheat");
        check(Banknotes.valueIn(marketContainers) == INITIAL_MARKET_YUAN, "initial market yuan");
        marketStation = findMarketStation(level, market);
        check(marketStation != null, "market station missing");
        setPlayerMain(player, Banknotes.compose(INITIAL_PLAYER_YUAN));
        check(playerMainYuan(player) == INITIAL_PLAYER_YUAN, "initial player yuan");
        destination = findDeliveryPoint(level, town, market, 40);
        directionX = Integer.signum(destination.getX() - marketCore.getX());
        directionZ = Integer.signum(destination.getZ() - marketCore.getZ());
        check(Math.abs(directionX) + Math.abs(directionZ) == 1, "delivery direction is not cardinal");
        teleportToPoint(player, destination);
        check(level.getBlockState(marketStation).getBlock() instanceof StationBlock, "market station block");
        var stationResult = level.getBlockState(marketStation).useWithoutItem(level, player,
                new BlockHitResult(Vec3.atCenterOf(marketStation), Direction.UP, marketStation, false));
        check(stationResult.consumesAction(), "market station did not open the town screen");
        note("ENTRY market station right-click result=" + stationResult + " station=" + marketStation);
        TownManager.openNearest(player, 4);
        dropsAtSetup = drops(level);
        stage = 0;
        stageSince = ticks;
        note("SETUP world=" + world + " mode=NEW town=" + town.id + " market=" + market.id
                + " marketCore=" + marketCore + " warehouse=" + warehouse.id
                + " hauler=" + hauler.getUUID() + " haulerStart=" + haulerStart
                + " destination=" + destination + " direction=" + directionX + "," + directionZ
                + " marketWheat=" + INITIAL_WHEAT + " marketYuan=" + INITIAL_MARKET_YUAN
                + " playerYuan=" + INITIAL_PLAYER_YUAN + " drops=" + dropsAtSetup
                + " deliveryRange=" + town.radius);
        if (returnCase) {
            setPlayerMain(player, Banknotes.compose(REAL_ORDER_PLAYER_YUAN));
            check(playerMainYuan(player) == REAL_ORDER_PLAYER_YUAN, "return fixture player yuan");
            TownManager.sendSnapshot(player, town);
            allowRealOrder1 = true;
            note("RETURN SETUP scenario=" + scenario + " stop=" + returnStop);
        } else if (waitCase) {
            setPlayerMain(player, Banknotes.compose(REAL_ORDER_PLAYER_YUAN));
            check(playerMainYuan(player) == REAL_ORDER_PLAYER_YUAN, "wait fixture player yuan");
            TownManager.sendSnapshot(player, town);
            allowRealOrder1 = true;
            note("WAIT SETUP scenario=" + scenario + " playerYuan=20 marketYuan=20 wheat=17");
        }
    }

    private void monitorFresh(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        switch (stage) {
            case 0 -> {
                if (ticks - stageSince < 12) return;
                CompoundTag snapshot = TownManager.createSnapshot(player, town);
                checkQuote(level, town, snapshot, 40, true, 2, 5);
                check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT
                        && Banknotes.valueIn(marketContainers) == INITIAL_MARKET_YUAN
                        && playerMainYuan(player) == INITIAL_PLAYER_YUAN, "initial market/player conservation");
                note("QUOTE PASS distance=40 base=1 distanceFee=1 totalFee=2 wheatPrice=3 orderTotal=5");
                teleportQuote(level, player, 32);
                TownManager.sendSnapshot(player, town);
                stage = 1;
                stageSince = ticks;
            }
            case 1 -> {
                if (ticks - stageSince < 8) return;
                checkQuote(level, town, TownManager.createSnapshot(player, town), 32, true, 1, 4);
                note("QUOTE BOUNDARY PASS distance=32 distanceFee=0 fee=1 total=4");
                teleportQuote(level, player, 33);
                TownManager.sendSnapshot(player, town);
                stage = 2;
                stageSince = ticks;
            }
            case 2 -> {
                if (ticks - stageSince < 8) return;
                checkQuote(level, town, TownManager.createSnapshot(player, town), 33, true, 2, 5);
                note("QUOTE BOUNDARY PASS distance=33 distanceFee=1 fee=2 total=5");
                teleportQuote(level, player, 64);
                TownManager.sendSnapshot(player, town);
                stage = 3;
                stageSince = ticks;
            }
            case 3 -> {
                if (ticks - stageSince < 8) return;
                checkQuote(level, town, TownManager.createSnapshot(player, town), 64, true, 2, 5);
                note("QUOTE BOUNDARY PASS distance=64 distanceFee=1 fee=2 total=5");
                teleportQuote(level, player, 65);
                TownManager.sendSnapshot(player, town);
                stage = 4;
                stageSince = ticks;
            }
            case 4 -> {
                if (ticks - stageSince < 8) return;
                CompoundTag snapshot = TownManager.createSnapshot(player, town);
                check(!snapshot.getBoolean("deliveryInRange"), "distance 65 should be out of range");
                check(snapshot.getInt("deliveryDistanceFee") == 2, "distance 65 surcharge");
                BlockPos pos = player.blockPosition();
                String badRequest = "market-order-out-of-range-" + run;
                String arg = WHEAT + "|" + INITIAL_WHEAT + "|3|" + badRequest + "|"
                        + pos.getX() + "|" + pos.getY() + "|" + pos.getZ() + "|3|6";
                TownManager.handleAction(player, action("market_order", arg));
                check(town.marketOrders.isEmpty(), "out-of-range order was accepted");
                check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT
                        && Banknotes.valueIn(marketContainers) == INITIAL_MARKET_YUAN
                        && playerMainYuan(player) == INITIAL_PLAYER_YUAN && drops(level) == dropsAtSetup,
                        "out-of-range rejection conservation");
                note("REJECT PASS out-of-range distance=65 orders=0 stock=17 cash=20 playerYuan=4 drops=0");
                teleportToPoint(player, destination);
                TownManager.sendSnapshot(player, town);
                allowInsufficientAttempt = true;
                stage = 5;
                stageSince = ticks;
            }
            case 5 -> {
                if (!guiInsufficientRequested) return;
                if (ticks - stageSince < 12) return;
                check(town.marketOrders.isEmpty(), "unaffordable order was accepted");
                check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT
                        && Banknotes.valueIn(marketContainers) == INITIAL_MARKET_YUAN
                        && playerMainYuan(player) == INITIAL_PLAYER_YUAN && drops(level) == dropsAtSetup,
                        "unaffordable rejection conservation");
                check(chatContains("需要 5 元"), "unaffordable warning missing from client chat");
                note("REJECT PASS insufficient funds request=" + insufficientRequestId
                        + " chat=需要5元 orders=0 stock=17 cash=20 playerYuan=4 drops=0");
                setPlayerMain(player, Banknotes.compose(REAL_ORDER_PLAYER_YUAN));
                check(playerMainYuan(player) == REAL_ORDER_PLAYER_YUAN, "refilled player yuan");
                allowInsufficientAttempt = false;
                allowRealOrder1 = true;
                TownManager.sendSnapshot(player, town);
                stage = 6;
                stageSince = ticks;
            }
            case 6 -> {
                if (!guiOrder1Requested || town.marketOrders.size() < 1) return;
                MarketOrder order = town.marketOrders.getFirst();
                check(order1RequestId.equals(order.id.toString()), "order1 request identity");
                check(order.status == MarketOrder.Status.QUEUED || order.status == MarketOrder.Status.ASSIGNED,
                        "order1 advanced too far before inspection: " + order.status);
                check(order.unitPrice == 3 && order.baseFee == 1 && order.distanceFee == 1
                        && order.total == 5, "order1 locked quote");
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 1,
                        "order1 reserved goods");
                check(MarketDelivery.reservedPaymentYuan(level, town, order) == 5,
                        "order1 reserved payment");
                check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT - 1,
                        "order1 market unreserved stock");
                check(playerMainYuan(player) == 15 && playerWheat(player) == 0 && playerHas(player, WHEAT, 0),
                        "order1 buyer payment/change");
                order1Id = order.id;
                allowRealOrder1 = false;
                note("ORDER ACCEPTED id=" + order.id + " status=" + order.status
                        + " stock=17->16 reservedGoods=1 reservedPayment=5 playerYuan=20->15");
                stage = 7;
                stageSince = ticks;
            }
            case 7 -> {
                if (ticks - stageSince > 1600) {
                    MarketOrder order = findOrder(town, order1Id);
                    throw new AssertionError("order1 delivery timeout status="
                            + (order == null ? "missing" : order.status + " reason=" + order.reason)
                            + " hauler=" + hauler.blockPosition() + " activity=" + hauler.activity());
                }
                MarketOrder order = findOrder(town, order1Id);
                if (order == null || order.status != MarketOrder.Status.DELIVERED) return;
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 0
                        && MarketDelivery.reservedPaymentYuan(level, town, order) == 0,
                        "order1 escrow left behind");
                check(MarketManager.stock(level, town, WHEAT) == 16
                        && MarketManager.price(level, town, WHEAT) == 4,
                        "order1 market stock/price");
                check(Banknotes.valueIn(marketContainers) == 23 && banknotesUnreserved(marketContainers) == 23,
                        "order1 market cash float");
                check(town.treasuryYuan == 2, "order1 delivery fee treasury");
                check(playerMainYuan(player) == 15 && playerWheat(player) == 1,
                        "order1 buyer goods/currency");
                check(hauler.countItem(WHEAT) == 0 && hauler.inventory().isEmpty(),
                        "order1 hauler cargo after delivery");
                check(drops(level) == dropsAtSetup, "order1 item drop");
                check(totalYuan(level, player) == INITIAL_MARKET_YUAN + REAL_ORDER_PLAYER_YUAN,
                        "order1 currency conservation");
                note("DELIVERED PASS id=" + order.id + " status=DELIVERED stock=16 price=4 "
                        + "marketYuan=20->23 treasury=0->2 playerYuan=15 playerWheat=1 "
                        + "hauler=" + hauler.blockPosition() + " drops=0");
                TownManager.sendSnapshot(player, town);
                allowRealOrder2 = true;
                stage = 8;
                stageSince = ticks;
            }
            case 8 -> {
                if (!guiOrder2Requested || town.marketOrders.size() < 2) return;
                MarketOrder order = findNewOrder(town, order1Id);
                if (order == null) return;
                check(order2RequestId.equals(order.id.toString()), "order2 request identity");
                check(order.status == MarketOrder.Status.QUEUED
                        || order.status == MarketOrder.Status.ASSIGNED, "order2 status");
                check(order != null && order.unitPrice == 4 && order.baseFee == 1 && order.distanceFee == 1
                        && order.total == 6, "order2 locked quote");
                check(order != null && MarketDelivery.reservedGoodsCount(level, town, order) == 1,
                        "order2 reserved goods");
                check(order != null && MarketDelivery.reservedPaymentYuan(level, town, order) == 6,
                        "order2 reserved payment");
                check(MarketManager.stock(level, town, WHEAT) == 15,
                        "order2 market stock");
                check(playerMainYuan(player) == 9 && playerWheat(player) == 1,
                        "order2 buyer payment");
                MarketOrder delivered = findOrder(town, order1Id);
                check(delivered != null && delivered.status == MarketOrder.Status.DELIVERED,
                        "order1 status changed when order2 accepted");
                order2Id = order.id;
                allowRealOrder2 = false;
                allowCancelOrder2 = true;
                TownManager.sendSnapshot(player, town);
                note("ORDER 2 ACCEPTED id=" + order.id + " status=" + order.status
                        + " stock=16->15 reservedGoods=1 reservedPayment=6 playerYuan=15->9");
                stage = 9;
                stageSince = ticks;
            }
            case 9 -> {
                if (ticks - stageSince > 1800) {
                    MarketOrder order = findOrder(town, order2Id);
                    throw new AssertionError("order2 cancel/refund timeout status="
                            + (order == null ? "missing" : order.status + " reason=" + order.reason)
                            + " hauler=" + hauler.blockPosition() + " cargo=" + hauler.countItem(WHEAT));
                }
                if (!guiCancelRequested) return;
                MarketOrder order = findOrder(town, order2Id);
                if (order == null || order.status != MarketOrder.Status.CANCELLED) return;
                check(order2Id.equals(order.id)
                        && cancelRequestId.equals(order2Id.toString()), "order2 cancel identity");
                check(order.cancelledTick >= order.createdTick, "order2 cancel tick");
                check(town.marketOrders.size() == 2, "order count after cancel");
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 0
                        && MarketDelivery.reservedPaymentYuan(level, town, order) == 0,
                        "order2 escrow left after cancel");
                check(MarketManager.stock(level, town, WHEAT) == 16
                        && MarketManager.price(level, town, WHEAT) == 4,
                        "order2 market stock/price after cancel");
                check(Banknotes.valueIn(marketContainers) == 23 && banknotesUnreserved(marketContainers) == 23,
                        "order2 market cash after cancel");
                check(town.treasuryYuan == 2, "order2 treasury after cancel");
                check(playerMainYuan(player) == 15 && playerWheat(player) == 1,
                        "order2 buyer currency/goods after cancel");
                check(hauler.countItem(WHEAT) == 0, "order2 hauler cargo after cancel");
                check(drops(level) == dropsAtSetup, "order2 item drop");
                check(totalYuan(level, player) == INITIAL_MARKET_YUAN + REAL_ORDER_PLAYER_YUAN,
                        "order2 currency conservation");
                check(totalWheat(level, player) == INITIAL_WHEAT, "order2 wheat conservation");
                check(banknotesReserved(marketContainers) == 0, "market contains leftover reserved banknotes");
                check(reservedStacks(marketContainers) == 0, "market contains leftover reserved stacks");
                note("CANCEL PASS id=" + order.id + " status=CANCELLED stock=16 price=4 "
                        + "marketYuan=23 treasury=2 playerYuan=15 playerWheat=1 reserved=0 drops=0");
                markerDigest = digest(level, player);
                saveMarker(level, player, order);
                TownSavedData.saveNow(server);
                finish("PASS DELIVERY STOP tick=" + ticks + " world=" + world + " mode=NEW"
                        + " distance=40 baseFee=1 distanceFee=1 totalFee=2 order1=" + order1Id
                        + " order2=" + order2Id + " playerYuan=15 marketYuan=23 treasury=2"
                        + " playerWheat=1 marketWheat=16 reserved=0 drops=0"
                        + " restart fixture ready " + run);
            }
            default -> {
            }
        }
    }

    /**
     * R75 delivery-wait slice. The real buyer orders through the market screen,
     * the real hauler picks up the wheat, then the buyer stays away from the
     * destination and finally stands there with a completely full main
     * inventory. The order must preserve escrow, cargo and cash without
     * dropping items or spamming chat; freeing one real slot resumes delivery
     * once. A normal save/reopen then proves the same state is stable.
     */
    private void monitorWaitFresh(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        if (!guiOrder1Requested) return;
        MarketOrder order = town.marketOrders.isEmpty() ? null : town.marketOrders.getFirst();
        if (order == null) return;
        if (order1Id == null) {
            check(order1RequestId.equals(order.id.toString()), "wait order request identity");
            check(order.status == MarketOrder.Status.QUEUED
                            || order.status == MarketOrder.Status.ASSIGNED,
                    "wait order initial status=" + order.status);
            check(order.unitPrice == 3 && order.baseFee == 1 && order.distanceFee == 1
                    && order.total == 5, "wait order locked quote");
            check(MarketDelivery.reservedGoodsCount(level, town, order) == 1
                            && MarketDelivery.reservedPaymentYuan(level, town, order) == 5,
                    "wait order escrow");
            check(MarketManager.stock(level, town, WHEAT) == 16
                    && playerMainYuan(player) == 15 && playerWheat(player) == 0,
                    "wait order creation conservation");
            order1Id = order.id;
            allowRealOrder1 = false;
            note("WAIT ORDER ACCEPTED id=" + order.id + " status=" + order.status
                    + " stock=17->16 reservedGoods=1 reservedPayment=5 playerYuan=20->15");
            stage = 1;
            stageSince = ticks;
            return;
        }
        order = findOrder(town, order1Id);
        check(order != null, "wait order disappeared");
        switch (stage) {
            case 1 -> {
                if (order.status != MarketOrder.Status.CARRYING) {
                    if (ticks - stageSince > 1200) {
                        throw new AssertionError("wait pickup timeout status=" + order.status
                                + " reason=" + order.reason + " hauler=" + hauler.blockPosition());
                    }
                    return;
                }
                check(hauler.countItem(WHEAT) == 1, "wait pickup real cargo");
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 0
                                && MarketDelivery.reservedPaymentYuan(level, town, order) == 5,
                        "wait pickup escrow");
                verifyWaitCarrying(level, player, order);
                note("WAIT CARRYING PASS id=" + order.id + " hauler=" + hauler.blockPosition()
                        + " haulerWheat=1 stock=16 price=4 reservedPayment=5 drops=0");
                teleportWaitAway(level, player);
                waitPhase = "";
                stage = 2;
                stageSince = ticks;
            }
            case 2 -> {
                if (!"far".equals(waitPhase)) {
                    if (!"等待收货人抵达收货点（8 格内）".equals(order.reason)) {
                        if (ticks - stageSince > 1600) {
                            throw new AssertionError("wait buyer-away timeout status=" + order.status
                                    + " reason=" + order.reason + " hauler=" + hauler.blockPosition()
                                    + " buyer=" + player.blockPosition());
                        }
                        return;
                    }
                    check(order.status == MarketOrder.Status.CARRYING
                                    && hauler.blockPosition().distSqr(destination) <= 36.0D,
                            "wait far state reached");
                    note("WAIT BUYER AWAY observed id=" + order.id + " reason=" + order.reason
                            + " hauler=" + hauler.blockPosition() + " haulerWheat=1"
                            + " marketCash=25 unreserved=20 reserved=5 drops=0");
                    waitPhase = "far";
                    stageSince = ticks;
                    return;
                }
                if (ticks - stageSince < 40) return;
                verifyWaitCarrying(level, player, order);
                check("等待收货人抵达收货点（8 格内）".equals(order.reason),
                        "wait buyer-away reason changed");
                check(chatCount("市场配送等待：等待收货人抵达收货点（8 格内）") == 1,
                        "wait buyer-away chat not exactly once");
                check(orderReason(TownManager.createSnapshot(player, town), order.id)
                                .equals(order.reason),
                        "wait buyer-away GUI reason mismatch");
                check(mainOccupiedSlots(player) < 36, "precondition: player needs free slots");
                int filled = fillPlayerMain(player);
                check(filled > 0 && mainOccupiedSlots(player) == 36,
                        "could not fill player main inventory");
                check(playerMainYuan(player) == 15 && playerWheat(player) == 0,
                        "fill inventory changed buyer money/goods");
                note("WAIT BUYER AWAY HOLD PASS ticks=40 chatOnce=true haulerWheat=1"
                        + " marketCash=25 reserved=5 drops=0 filledSlots=" + filled);
                teleportToPoint(player, destination);
                waitPhase = "";
                stage = 3;
                stageSince = ticks;
            }
            case 3 -> {
                if (!"full".equals(waitPhase)) {
                    if (!"收货人背包已满，等待空间".equals(order.reason)) {
                        if (ticks - stageSince > 240) {
                            throw new AssertionError("wait full-bag timeout status=" + order.status
                                    + " reason=" + order.reason + " occupied="
                                    + mainOccupiedSlots(player) + " buyer=" + player.blockPosition());
                        }
                        return;
                    }
                    verifyWaitCarrying(level, player, order);
                    check(mainOccupiedSlots(player) == 36, "wait full main inventory");
                    check(playerMainYuan(player) == 15 && playerWheat(player) == 0,
                            "wait full buyer goods");
                    note("WAIT FULL BAG observed id=" + order.id + " reason=" + order.reason
                            + " occupied=36 haulerWheat=1 marketCash=25 reserved=5 drops=0");
                    waitPhase = "full";
                    stageSince = ticks;
                    return;
                }
                if (ticks - stageSince < 40) return;
                verifyWaitCarrying(level, player, order);
                check("收货人背包已满，等待空间".equals(order.reason),
                        "wait full-bag reason changed");
                check(chatCount("市场配送等待：收货人背包已满，等待空间") == 1,
                        "wait full-bag chat not exactly once");
                check(orderReason(TownManager.createSnapshot(player, town), order.id)
                                .equals(order.reason),
                        "wait full-bag GUI reason mismatch");
                check(hauler.blockPosition().distSqr(destination) <= 36.0D,
                        "wait hauler did not reach destination");
                check(freeOneFillerSlot(player), "could not free real main slot");
                check(mainOccupiedSlots(player) == 35 && playerMainYuan(player) == 15
                                && playerWheat(player) == 0,
                        "free slot changed money/goods");
                note("WAIT FULL BAG HOLD PASS ticks=40 chatOnce=true occupied=36"
                        + " marketCash=25 reserved=5 drops=0 freedSlot=true");
                waitPhase = "";
                stage = 4;
                stageSince = ticks;
            }
            case 4 -> {
                if (order.status != MarketOrder.Status.DELIVERED) {
                    if (ticks - stageSince > 200) {
                        throw new AssertionError("wait resume delivery timeout status=" + order.status
                                + " reason=" + order.reason + " occupied="
                                + mainOccupiedSlots(player) + " hauler=" + hauler.blockPosition());
                    }
                    return;
                }
                if (!"settled".equals(waitPhase)) {
                    waitPhase = "settled";
                    stageSince = ticks;
                    return;
                }
                if (ticks - stageSince < 8) return;
                check(chatCount("市场配送送达") == 1, "wait delivery chat not exactly once");
                verifyWaitDelivered(level, player, order);
                waitPhase = "DELIVERED";
                waitDigest = digest(level, player);
                waitDeliveredTick = order.deliveredTick;
                waitOccupiedSlots = mainOccupiedSlots(player);
                waitDirtStacks = dirtStacks(player);
                check(waitOccupiedSlots == 36, "delivered order did not fill freed slot");
                saveWaitMarker(level, player, order);
                TownSavedData.saveNow(server);
                finish("PASS DELIVERY WAIT STOP tick=" + ticks + " world=" + world
                        + " mode=NEW town=" + town.id + " hauler=" + hauler.getUUID()
                        + " order=" + order.id + " status=DELIVERED stock=16 price=4"
                        + " marketYuan=23 treasury=2 playerYuan=15 playerWheat=1"
                        + " haulerWheat=0 reserved=0 occupied=36 drops=0"
                        + " buyerAwayWait=true fullBagWait=true resumedOnce=true"
                        + " chatOnce=true restart fixture ready " + run);
            }
            default -> {
            }
        }
    }

    private void verifyWaitCarrying(ServerLevel level, ServerPlayer player, MarketOrder order) {
        List<Container> containers = TownStorage.marketContainers(level, town);
        check(order.status == MarketOrder.Status.CARRYING, "wait carrying status");
        check(order.pickedTick > 0 && order.deliveredTick == 0 && order.cancelledTick == 0,
                "wait carrying timestamps");
        check(hauler.countItem(WHEAT) == 1, "wait carrying real wheat");
        check(MarketManager.stock(level, town, WHEAT) == 16
                        && MarketManager.price(level, town, WHEAT) == 4,
                "wait carrying market stock/price");
        check(MarketDelivery.reservedGoodsCount(level, town, order) == 0,
                "wait carrying no reserved goods");
        check(MarketDelivery.reservedPaymentYuan(level, town, order) == 5,
                "wait carrying reserved payment");
        check(Banknotes.valueIn(containers) == 25
                        && Banknotes.unreservedValueIn(containers) == 20,
                "wait carrying market cash");
        check(playerMainYuan(player) == 15 && playerWheat(player) == 0,
                "wait carrying buyer money/goods");
        check(town.treasuryYuan == 0, "wait carrying treasury");
        check(drops(level) == dropsAtSetup, "wait carrying drops");
        check(totalYuan(level, player) == 40, "wait carrying currency conservation");
        check(waitWheat(level, player) == INITIAL_WHEAT, "wait carrying wheat conservation");
        check(banknotesReserved(containers) > 0 && reservedStacks(containers) == 1,
                "wait carrying reserved market stacks");
    }

    private void verifyWaitDelivered(ServerLevel level, ServerPlayer player, MarketOrder order) {
        List<Container> containers = TownStorage.marketContainers(level, town);
        check(order.status == MarketOrder.Status.DELIVERED, "wait delivered status");
        check(order.pickedTick > 0 && order.deliveredTick >= order.pickedTick
                        && order.cancelledTick == 0, "wait delivered timestamps");
        check(hauler.countItem(WHEAT) == 0 && hauler.inventory().isEmpty(),
                "wait delivered hauler cargo");
        check(MarketManager.stock(level, town, WHEAT) == 16
                        && MarketManager.price(level, town, WHEAT) == 4,
                "wait delivered market stock/price");
        check(MarketDelivery.reservedGoodsCount(level, town, order) == 0
                        && MarketDelivery.reservedPaymentYuan(level, town, order) == 0,
                "wait delivered escrow");
        check(Banknotes.valueIn(containers) == 23
                        && Banknotes.unreservedValueIn(containers) == 23,
                "wait delivered market cash");
        check(playerMainYuan(player) == 15 && playerWheat(player) == 1,
                "wait delivered buyer value");
        check(town.treasuryYuan == 2, "wait delivered fee treasury");
        check(drops(level) == dropsAtSetup, "wait delivered drops");
        check(totalYuan(level, player) == 40, "wait delivered currency conservation");
        check(waitWheat(level, player) == INITIAL_WHEAT, "wait delivered wheat conservation");
        check(banknotesReserved(containers) == 0 && reservedStacks(containers) == 0,
                "wait delivered reserved stacks");
    }

    private void verifyWaitRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        Properties marker = loadWaitMarker(resume);
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")),
                "wait same town after restart");
        market = town.buildings.get(UUID.fromString(marker.getProperty("market")));
        warehouse = town.buildings.get(UUID.fromString(marker.getProperty("warehouse")));
        check(market != null && warehouse != null, "wait buildings after restart");
        hauler = findCitizen(level, UUID.fromString(marker.getProperty("hauler")));
        check(hauler != null && hauler.citizenName().equals(marker.getProperty("haulerName"))
                && "civitas:hauler".equals(hauler.jobId()), "wait same hauler after restart");
        marketCore = market.corePos().immutable();
        check(marketCore.toShortString().equals(marker.getProperty("marketCore")),
                "wait market origin after restart");
        destination = parsePos(marker.getProperty("destination"));
        order1Id = UUID.fromString(marker.getProperty("order"));
        dropsAtSetup = drops(marker);
        markerDigest = marker.getProperty("digest");
        waitPhase = marker.getProperty("phase");
        waitDeliveredTick = Long.parseLong(marker.getProperty("deliveredTick"));
        waitOccupiedSlots = Integer.parseInt(marker.getProperty("occupied"));
        waitDirtStacks = Integer.parseInt(marker.getProperty("dirt"));
        MarketOrder order = findOrder(town, order1Id);
        check(order != null, "wait order missing after restart");
        check("DELIVERED".equals(waitPhase), "wait restart marker phase");
        verifyWaitDelivered(level, player, order);
        check(order.deliveredTick == waitDeliveredTick, "wait delivered tick changed across restart");
        check(markerDigest.equals(digest(level, player)), "wait state drifted across restart");
        check(mainOccupiedSlots(player) == waitOccupiedSlots
                        && dirtStacks(player) == waitDirtStacks,
                "wait inventory layout drifted across restart");
        check(town.marketOrders.size() == 1, "wait order count after restart");
        note("WAIT RESTART LOAD PASS sameTown=true sameHauler=" + hauler.getUUID()
                + " order=" + order.id + " status=DELIVERED stock=16 price=4"
                + " marketYuan=23 treasury=2 playerYuan=15 playerWheat=1"
                + " occupied=" + waitOccupiedSlots + " dirt=" + waitDirtStacks
                + " deliveredTick=" + order.deliveredTick + " reserved=0 drops=0");
    }

    private void monitorWaitRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        if (ticks < 100) return;
        MarketOrder order = findOrder(town, order1Id);
        check(order != null, "wait restart order missing");
        verifyWaitDelivered(level, player, order);
        check(order.deliveredTick == waitDeliveredTick, "wait restart duplicated delivered tick");
        check(markerDigest.equals(digest(level, player)), "wait restart state changed after load");
        check(town.marketOrders.size() == 1, "wait restart duplicate order");
        check(mainOccupiedSlots(player) == waitOccupiedSlots
                        && dirtStacks(player) == waitDirtStacks,
                "wait restart inventory layout changed");
        note("WAIT RESTART STABLE PASS ticks=80 digest=" + markerDigest.substring(0, 12)
                + " noDuplicateDelivery=true noDuplicateFee=true noNewDrops=true");
        finish("PASS DELIVERY WAIT RESTART tick=" + ticks + " world=" + world
                + " mode=NEW sameTown=true sameHauler=" + hauler.getUUID()
                + " order=" + order.id + " status=DELIVERED deliveredTick=" + order.deliveredTick
                + " stock=16 price=4 marketYuan=23 treasury=2 playerYuan=15"
                + " playerWheat=1 occupied=" + waitOccupiedSlots + " reserved=0 drops=0");
    }

    private void teleportWaitAway(ServerLevel level, ServerPlayer player) {
        int x = destination.getX() + directionX * 12;
        int z = destination.getZ() + directionZ * 12;
        int y = TownStructures.terrainTop(level, x, z) + 1;
        level.getChunkAt(new BlockPos(x, y, z));
        player.teleportTo(x + 0.5D, y, z + 0.5D);
    }

    private static int fillPlayerMain(ServerPlayer player) {
        int filled = 0;
        for (int i = 0; i < 36; i++) {
            if (player.getInventory().getItem(i).isEmpty()) {
                player.getInventory().setItem(i, new ItemStack(Items.DIRT, 64));
                filled++;
            }
        }
        player.getInventory().setChanged();
        return filled;
    }

    private static boolean freeOneFillerSlot(ServerPlayer player) {
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(Items.DIRT)) {
                player.getInventory().setItem(i, ItemStack.EMPTY);
                player.getInventory().setChanged();
                return true;
            }
        }
        return false;
    }

    private static int mainOccupiedSlots(ServerPlayer player) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            if (!player.getInventory().getItem(i).isEmpty()) count++;
        }
        return count;
    }

    private static int dirtStacks(ServerPlayer player) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(Items.DIRT)) count++;
        }
        return count;
    }

    private static int waitWheat(ServerLevel level, ServerPlayer player) {
        Town town = townOf(player);
        return MarketManager.stock(level, town, WHEAT) + playerWheat(player)
                + (town == null ? 0 : activeHaulerWheat(level, town));
    }

    private static int activeHaulerWheat(ServerLevel level, Town town) {
        int count = 0;
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class),
                citizen -> town.id.equals(citizen.townId()) && "civitas:hauler".equals(citizen.jobId()))) {
            count += citizen.countItem(WHEAT);
        }
        return count;
    }

    private static String orderReason(CompoundTag snapshot, UUID orderId) {
        for (var element : snapshot.getList("marketOrders", 10)) {
            CompoundTag order = (CompoundTag) element;
            if (orderId.toString().equals(order.getString("id"))) {
                return order.getString("reason");
            }
        }
        return "";
    }

    private int chatCount(String fragment) {
        int count = 0;
        for (String line : chat) {
            if (line.contains(fragment)) count++;
        }
        return count;
    }

    private void saveWaitMarker(ServerLevel level, ServerPlayer player, MarketOrder order) {
        Properties marker = new Properties();
        marker.setProperty("phase", waitPhase);
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("market", market.id.toString());
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("hauler", hauler.getUUID().toString());
        marker.setProperty("haulerName", hauler.citizenName());
        marker.setProperty("marketCore", marketCore.toShortString());
        marker.setProperty("destination", destination.toShortString());
        marker.setProperty("order", order.id.toString());
        marker.setProperty("deliveredTick", Long.toString(order.deliveredTick));
        marker.setProperty("digest", waitDigest);
        marker.setProperty("occupied", Integer.toString(waitOccupiedSlots));
        marker.setProperty("dirt", Integer.toString(waitDirtStacks));
        marker.setProperty("drops", Integer.toString(dropsAtSetup));
        try (var out = Files.newOutputStream(Path.of("delivery-wait-" + run + ".txt"))) {
            marker.store(out, "R75 delivery wait checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not save delivery wait marker", failure);
        }
    }

    private Properties loadWaitMarker(String id) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("delivery-wait-" + id + ".txt"))) {
            marker.load(in);
            return marker;
        } catch (Exception failure) {
            throw new AssertionError("could not read delivery wait marker", failure);
        }
    }

    /**
     * R74 carried-return slice. The same real order is picked up by the real
     * hauler, then cancelled through the player's Orders page after the
     * courier has left the yard. The default stop point is RETURNING with the
     * real wheat in the hauler's inventory and the five-yuan payment still
     * reserved in the market. A second stop mode lets the same run settle and
     * re-open with the order already CANCELLED.
     */
    private void monitorReturnFresh(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        if (!guiOrder1Requested) return;
        MarketOrder order = order1Id == null
                ? (town.marketOrders.isEmpty() ? null : town.marketOrders.getFirst())
                : findOrder(town, order1Id);
        if (order == null) return;
        if (order1Id == null) {
            check(order1RequestId.equals(order.id.toString()), "return order request identity");
            check(order.unitPrice == 3 && order.baseFee == 1 && order.distanceFee == 1
                    && order.total == 5, "return order locked quote");
            check(MarketDelivery.reservedGoodsCount(level, town, order) == 1,
                    "return order reserved goods");
            check(MarketDelivery.reservedPaymentYuan(level, town, order) == 5,
                    "return order reserved payment");
            order1Id = order.id;
            note("RETURN ORDER ACCEPTED id=" + order.id + " status=" + order.status
                    + " stock=17->16 reservedGoods=1 reservedPayment=5 playerYuan=20->15");
        }
        if (!allowCancelCarried && order.status == MarketOrder.Status.CARRYING) {
            double marketDistanceSq = hauler.blockPosition().distSqr(market.corePos());
            if (!market.contains(hauler.blockPosition()) && marketDistanceSq >= 625.0D) {
                check(hauler.countItem(WHEAT) == 1, "carried hauler missing real wheat");
                allowCancelCarried = true;
                TownManager.sendSnapshot(player, town);
                note("RETURN CARRYING observed id=" + order.id + " hauler=" + hauler.blockPosition()
                        + " distanceSq=" + String.format(java.util.Locale.ROOT, "%.1f", marketDistanceSq)
                        + " haulerWheat=1 reservedPayment=5");
            }
            return;
        }
        if (!guiCancelRequested) return;
        if (order.status == MarketOrder.Status.RETURNING) {
            check(allowCancelCarried, "RETURNING before carried cancel");
            check(cancelRequestId.equals(order.id.toString()), "return cancel request identity");
            check(order.courier != null && order.courier.equals(hauler.getUUID()),
                    "returning order courier identity");
            verifyReturningState(level, player, order);
            note("RETURNING PASS id=" + order.id + " status=RETURNING haulerWheat=1 stock=16 price=4 "
                    + "marketYuan=25 unreservedYuan=20 reservedPayment=5 playerYuan=15 treasury=0 drops=0");
            if ("returning".equals(returnStop)) {
                markerDigest = digest(level, player);
                saveReturnMarker(level, player, order, "RETURNING");
                TownSavedData.saveNow(server);
                finish("PASS DELIVERY RETURN STOP tick=" + ticks + " world=" + world + " mode=NEW"
                        + " order=" + order.id + " status=RETURNING hauler=" + hauler.getUUID()
                        + " haulerWheat=1 stock=16 price=4 marketYuan=25 unreservedYuan=20"
                        + " reservedPayment=5 playerYuan=15 treasury=0 drops=0"
                        + " restart fixture ready " + run);
            }
            return;
        }
        if (order.status == MarketOrder.Status.RETURNED) {
            if (!returnSawReturned) {
                returnSawReturned = true;
                note("RETURNED observed id=" + order.id + " stock=17 price=3 haulerWheat=0"
                        + " reservedPayment=5 treasury=0");
            }
            return;
        }
        if (order.status == MarketOrder.Status.CANCELLED) {
            check(returnSawReturned, "order cancelled without returning goods first");
            verifyReturnSettled(level, player, order);
            String currentDigest = digest(level, player);
            if (returnSettledDigest.isEmpty()) {
                returnSettledDigest = currentDigest;
            }
            check(returnSettledDigest.equals(currentDigest), "refund state changed after settlement");
            returnSettledTicks++;
            if (!"settled".equals(returnStop)) {
                throw new AssertionError("return order settled before RETURNING checkpoint");
            }
            if (returnSettledTicks < 6) return;
            markerDigest = currentDigest;
            saveReturnMarker(level, player, order, "CANCELLED");
            TownSavedData.saveNow(server);
            finish("PASS DELIVERY RETURN SETTLED STOP tick=" + ticks + " world=" + world + " mode=NEW"
                    + " order=" + order.id + " status=CANCELLED stock=17 price=3 marketYuan=20"
                    + " playerYuan=20 playerWheat=0 haulerWheat=0 treasury=0 reserved=0 drops=0"
                    + " restart fixture ready " + run);
        }
    }

    private void verifyReturnRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        Properties marker = loadReturnMarker(resume);
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")),
                "same return town after restart");
        market = town.buildings.get(UUID.fromString(marker.getProperty("market")));
        warehouse = town.buildings.get(UUID.fromString(marker.getProperty("warehouse")));
        check(market != null && warehouse != null, "return buildings after restart");
        hauler = findCitizen(level, UUID.fromString(marker.getProperty("hauler")));
        check(hauler != null && hauler.citizenName().equals(marker.getProperty("haulerName"))
                && "civitas:hauler".equals(hauler.jobId()), "same return hauler after restart");
        marketCore = market.corePos().immutable();
        check(marketCore.toShortString().equals(marker.getProperty("marketCore")),
                "market origin after return restart");
        destination = parsePos(marker.getProperty("destination"));
        order1Id = UUID.fromString(marker.getProperty("order"));
        markerDigest = marker.getProperty("digest");
        returnResumePhase = marker.getProperty("phase");
        dropsAtSetup = drops(marker);
        MarketOrder order = findOrder(town, order1Id);
        check(order != null, "return order missing after restart");
        check(markerDigest.equals(digest(level, player)), "return state drifted across restart");
        if ("RETURNING".equals(returnResumePhase)) {
            check(order.status == MarketOrder.Status.RETURNING, "returning status persisted");
            verifyReturningState(level, player, order);
            note("RETURN RESTART LOAD PASS phase=RETURNING sameTown=true sameHauler="
                    + hauler.getUUID() + " order=" + order.id + " status=RETURNING haulerWheat=1"
                    + " stock=16 price=4 marketYuan=25 unreservedYuan=20 reservedPayment=5"
                    + " playerYuan=15 treasury=0 reservedGoods=0 drops=0");
        } else {
            check("CANCELLED".equals(returnResumePhase), "unknown return restart phase");
            check(order.status == MarketOrder.Status.CANCELLED, "cancelled status persisted");
            verifyReturnSettled(level, player, order);
            note("RETURN RESTART LOAD PASS phase=CANCELLED sameTown=true sameHauler="
                    + hauler.getUUID() + " order=" + order.id + " status=CANCELLED stock=17"
                    + " price=3 marketYuan=20 playerYuan=20 haulerWheat=0 treasury=0 reserved=0 drops=0");
        }
        returnSettledTicks = 0;
        returnSettledDigest = "";
        returnSawReturned = false;
    }

    private void monitorReturnRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        MarketOrder order = findOrder(town, order1Id);
        if (order == null) throw new AssertionError("return order disappeared after restart");
        if ("RETURNING".equals(returnResumePhase)) {
            if (order.status == MarketOrder.Status.RETURNED) {
                if (!returnSawReturned) {
                    returnSawReturned = true;
                    note("RETURN RESTART observed RETURNED id=" + order.id
                            + " stock=17 price=3 haulerWheat=0 reservedPayment=5 treasury=0");
                }
                return;
            }
            if (order.status != MarketOrder.Status.CANCELLED) return;
            check(returnSawReturned, "restarted return skipped RETURNED state");
            verifyReturnSettled(level, player, order);
            String currentDigest = digest(level, player);
            if (returnSettledDigest.isEmpty()) returnSettledDigest = currentDigest;
            check(returnSettledDigest.equals(currentDigest), "restarted refund changed after settlement");
            returnSettledTicks++;
            if (returnSettledTicks < 8) return;
            note("RETURN RESTART SETTLED PASS id=" + order.id + " status=CANCELLED"
                    + " stock=17 price=3 marketYuan=20 playerYuan=20 treasury=0"
                    + " refundedOnce=true feeSettled=false drops=0");
            finish("PASS DELIVERY RETURN RESTART tick=" + ticks + " world=" + world + " mode=NEW"
                    + " sameTown=true sameHauler=" + hauler.getUUID()
                    + " order=" + order.id + " status=CANCELLED stock=17 price=3"
                    + " marketYuan=20 playerYuan=20 playerWheat=0 haulerWheat=0"
                    + " treasury=0 reserved=0 drops=0");
        } else {
            if (ticks < 80) return;
            check(order.status == MarketOrder.Status.CANCELLED, "cancelled order changed on restart");
            verifyReturnSettled(level, player, order);
            check(markerDigest.equals(digest(level, player)), "cancelled order state changed after restart");
            note("RETURN RESTART STABLE PASS ticks=60 digest=" + markerDigest.substring(0, 12)
                    + " noDuplicateRefund=true noFeeSettlement=true");
            finish("PASS DELIVERY RETURN RESTART tick=" + ticks + " world=" + world + " mode=NEW"
                    + " sameTown=true sameHauler=" + hauler.getUUID()
                    + " order=" + order.id + " status=CANCELLED stock=17 price=3"
                    + " marketYuan=20 playerYuan=20 playerWheat=0 haulerWheat=0"
                    + " treasury=0 reserved=0 drops=0");
        }
    }

    /**
     * R74 controlled-interruption recovery: a real online delivery or a real
     * carried-cancel refund reaches DeliveryTransaction's pre-flush hook. That
     * hook persists only the player inventory, writes CRASH, and halts this
     * dedicated test JVM. The market chunks and town intent remain at the
     * durable pre-transition image, which recovery must complete exactly once.
     */
    private void monitorRecoveryFresh(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        if (!"deliver".equals(recoveryMode) && !"refund".equals(recoveryMode)) {
            throw new AssertionError("unknown delivery recovery mode " + recoveryMode);
        }
        if (ticks < 22) return;
        if (recoveryOrderId.isEmpty()) {
            check(town.marketPending == null, "fresh recovery fixture has pending transaction");
            setPlayerMain(player, Banknotes.compose(REAL_ORDER_PLAYER_YUAN));
            check(playerMainYuan(player) == REAL_ORDER_PLAYER_YUAN, "recovery player yuan");
            dropsAtSetup = drops(level);
            DeliveryTransaction.setTestHook(point -> {
                if (!(recoveryMode + ":preflush").equals(point)) return;
                try {
                    // Deliberately persist only the player image. The chunk
                    // containers and town order remain at the durable intent
                    // snapshot written before the transition began.
                    server.getPlayerList().saveAll();
                    saveRecoveryMarker(level, player);
                    String crash = "CRASH DELIVERY RECOVERY mode=" + recoveryMode
                            + " point=" + point + " world=" + world
                            + " town=" + town.id + " market=" + market.id
                            + " hauler=" + hauler.getUUID() + " order=" + recoveryOrderId
                            + " destination=" + destination.toShortString()
                            + " persisted=playerOnly restart fixture ready " + run;
                    Files.writeString(Path.of("result-" + run + ".txt"),
                            crash + "\n" + trace, StandardCharsets.UTF_8);
                } catch (Exception failure) {
                    Civitas.LOGGER.error("Could not write delivery recovery crash report", failure);
                }
                Runtime.getRuntime().halt(74);
            });
            UUID orderId = UUID.randomUUID();
            recoveryOrderId = orderId.toString();
            check(placeRecoveryOrder(level, player, orderId), "recovery order was not accepted");
            check(town.marketPending == null && town.marketOrders.size() == 1,
                    "recovery order escrow commit");
            note("RECOVERY ORDER CREATED mode=" + recoveryMode + " id=" + orderId
                    + " stock=" + MarketManager.stock(level, town, WHEAT)
                    + " price=" + MarketManager.price(level, town, WHEAT));
            return;
        }
        MarketOrder order = findOrder(town, order1Id == null
                ? UUID.fromString(recoveryOrderId) : order1Id);
        if (order == null) throw new AssertionError("recovery order missing");
        if (order1Id == null) order1Id = order.id;
        if ("refund".equals(recoveryMode) && !recoveryCancelSent
                && order.status == MarketOrder.Status.CARRYING) {
            check(hauler.countItem(WHEAT) == 1, "recovery cancel requires real carried wheat");
            TownManager.handleAction(player, action("market_order_cancel", order.id.toString()));
            recoveryCancelSent = true;
            note("RECOVERY CANCEL SENT id=" + order.id + " carrying=true haulerWheat=1");
        }
        if ("deliver".equals(recoveryMode) && order.status == MarketOrder.Status.DELIVERED) {
            throw new AssertionError("delivery reached DELIVERED without controlled interruption");
        }
        if ("refund".equals(recoveryMode) && order.status == MarketOrder.Status.CANCELLED) {
            throw new AssertionError("refund reached CANCELLED without controlled interruption");
        }
    }

    private void verifyRecoveryLoad(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        Properties marker = loadRecoveryMarker(resume);
        check(recoveryMode.equals(marker.getProperty("mode")), "recovery mode marker");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")),
                "recovery same town");
        market = town.buildings.get(UUID.fromString(marker.getProperty("market")));
        warehouse = town.buildings.get(UUID.fromString(marker.getProperty("warehouse")));
        check(market != null && warehouse != null, "recovery buildings");
        hauler = findCitizen(level, UUID.fromString(marker.getProperty("hauler")));
        check(hauler != null && "civitas:hauler".equals(hauler.jobId()), "recovery hauler");
        marketCore = market.corePos().immutable();
        destination = parsePos(marker.getProperty("destination"));
        order1Id = UUID.fromString(marker.getProperty("order"));
        recoveryOrderId = order1Id.toString();
        dropsAtSetup = drops(marker);
        recoverySettledDigest = "";
        recoverySettledTicks = 0;
        recoveryFinalChecked = false;
        note("RECOVERY LOAD mode=" + recoveryMode + " order=" + order1Id
                + " sameTown=true sameHauler=" + hauler.getUUID()
                + " pending=" + (town.marketPending != null));
    }

    private void monitorRecoveryResume(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        if (recoveryFinalChecked) return;
        MarketOrder order = findOrder(town, order1Id);
        check(order != null, "recovery order missing after restart");
        if (town.marketPending != null) {
            check(!town.marketPending.getBoolean("conflict"),
                    "delivery recovery blocked by conflicting evidence");
            recoveryPendingSeen = true;
            if (ticks > 600) {
                throw new AssertionError("delivery recovery still pending ticks=" + ticks
                        + " op=" + town.marketPending.getString("op"));
            }
            return;
        }
        verifyRecoveryFinalState(level, player, order);
        String current = digest(level, player);
        if (recoverySettledDigest.isEmpty()) {
            recoverySettledDigest = current;
        }
        check(recoverySettledDigest.equals(current), "recovered delivery drifted");
        recoverySettledTicks++;
        if (ticks < 50 || recoverySettledTicks < 8) return;
        verifyRecoveryContinuation(level, player);
        recoveryFinalChecked = true;
        verifyRecoveryFinalState(level, player, findOrder(town, order1Id));
        note("RECOVERY CONTINUATION PASS mode=" + recoveryMode
                + " replayRejected=true incompleteEvidenceBlocked=true newOrderCancelled=true"
                + " pendingSeen=" + recoveryPendingSeen);
        finish("PASS DELIVERY RECOVERY mode=" + recoveryMode + " tick=" + ticks
                + " world=" + world + " mode=NEW town=" + town.id + " hauler=" + hauler.getUUID()
                + " order=" + order1Id + " status=" + order.status
                + " stock=" + MarketManager.stock(level, town, WHEAT)
                + " price=" + MarketManager.price(level, town, WHEAT)
                + " playerYuan=" + playerMainYuan(player) + " playerWheat=" + playerWheat(player)
                + " marketYuan=" + Banknotes.valueIn(TownStorage.marketContainers(level, town))
                + " treasury=" + town.treasuryYuan + " reserved=0 drops=0"
                + " replayRejected=true incompleteEvidenceBlocked=true continued=true");
    }

    private boolean placeRecoveryOrder(ServerLevel level, ServerPlayer player, UUID id) {
        int stock = MarketManager.stock(level, town, WHEAT);
        int price = MarketManager.price(level, town, WHEAT);
        MarketDelivery.Quote quote = MarketDelivery.quote(level, town, destination, price);
        if (!quote.inRange()) return false;
        String arg = WHEAT + "|" + stock + "|" + price + "|" + id + "|"
                + destination.getX() + "|" + destination.getY() + "|" + destination.getZ()
                + "|" + quote.fee() + "|" + (price + quote.fee());
        TownManager.handleAction(player, action("market_order", arg));
        return findOrder(town, id) != null;
    }

    private void verifyRecoveryFinalState(ServerLevel level, ServerPlayer player, MarketOrder order) {
        List<Container> containers = TownStorage.marketContainers(level, town);
        check(order != null && town.marketPending == null, "recovery final pending/order");
        check(drops(level) == dropsAtSetup, "recovery drops");
        check(hauler.countItem(WHEAT) == 0, "recovery hauler cargo");
        if ("deliver".equals(recoveryMode)) {
            check(order.status == MarketOrder.Status.DELIVERED
                            && order.deliveredTick > 0 && order.pickedTick > 0
                            && order.cancelledTick == 0, "delivered recovery order state");
            check(MarketManager.stock(level, town, WHEAT) == 16
                            && MarketManager.price(level, town, WHEAT) == 4,
                    "delivered recovery stock/price");
            check(MarketDelivery.reservedGoodsCount(level, town, order) == 0
                            && MarketDelivery.reservedPaymentYuan(level, town, order) == 0,
                    "delivered recovery escrow");
            check(Banknotes.valueIn(containers) == 23
                            && Banknotes.unreservedValueIn(containers) == 23,
                    "delivered recovery market cash");
            check(playerMainYuan(player) == 15 && playerWheat(player) == 1,
                    "delivered recovery buyer value");
            check(town.treasuryYuan == 2, "delivered recovery fee");
        } else {
            check(order.status == MarketOrder.Status.CANCELLED
                            && order.pickedTick > 0 && order.cancelledTick >= order.pickedTick
                            && order.deliveredTick == 0, "refund recovery order state");
            check(MarketManager.stock(level, town, WHEAT) == 17
                            && MarketManager.price(level, town, WHEAT) == 3,
                    "refund recovery stock/price");
            check(MarketDelivery.reservedGoodsCount(level, town, order) == 0
                            && MarketDelivery.reservedPaymentYuan(level, town, order) == 0,
                    "refund recovery escrow");
            check(Banknotes.valueIn(containers) == 20
                            && Banknotes.unreservedValueIn(containers) == 20,
                    "refund recovery market cash");
            check(playerMainYuan(player) == 20 && playerWheat(player) == 0,
                    "refund recovery buyer value");
            check(town.treasuryYuan == 0, "refund recovery treasury");
        }
        check(banknotesReserved(containers) == 0 && reservedStacks(containers) == 0,
                "recovery reserved stacks");
        check(totalYuan(level, player) == INITIAL_MARKET_YUAN + REAL_ORDER_PLAYER_YUAN,
                "recovery currency conservation");
        check(MarketManager.stock(level, town, WHEAT) + playerWheat(player)
                + hauler.countItem(WHEAT) == INITIAL_WHEAT, "recovery wheat conservation");
    }

    private void verifyRecoveryContinuation(ServerLevel level, ServerPlayer player) {
        String before = digest(level, player);
        placeRecoveryOrder(level, player, order1Id);
        check(before.equals(digest(level, player)) && town.marketOrders.size() == 1,
                "recovery replay changed state");
        town.marketPending = new CompoundTag();
        try {
            placeRecoveryOrder(level, player, UUID.randomUUID());
            check(before.equals(digest(level, player)) && town.marketOrders.size() == 1
                            && town.marketPending != null,
                    "incomplete evidence allowed delivery write");
        } finally {
            town.marketPending = null;
        }
        UUID nextId = UUID.randomUUID();
        check(placeRecoveryOrder(level, player, nextId), "new delivery after recovery rejected");
        MarketOrder next = findOrder(town, nextId);
        check(next != null && (next.status == MarketOrder.Status.QUEUED
                        || next.status == MarketOrder.Status.ASSIGNED)
                        && MarketDelivery.reservedGoodsCount(level, town, next) == 1,
                "new delivery escrow after recovery");
        TownManager.handleAction(player, action("market_order_cancel", nextId.toString()));
        check(findOrder(town, nextId).status == MarketOrder.Status.CANCELLED
                        && town.marketPending == null && town.marketOrders.size() == 2,
                "new delivery cancel after recovery");
    }

    private void verifyReturningState(ServerLevel level, ServerPlayer player, MarketOrder order) {
        List<Container> containers = TownStorage.marketContainers(level, town);
        check(order.status == MarketOrder.Status.RETURNING, "status must still be RETURNING");
        check(order.pickedTick > 0 && order.deliveredTick == 0 && order.cancelledTick == 0,
                "returning order timestamps");
        check(order.total == 5 && order.subtotal == 3 && order.deliveryFee() == 2,
                "returning quote");
        check(hauler.countItem(WHEAT) == 1, "returning hauler must carry real wheat");
        check(MarketManager.stock(level, town, WHEAT) == 16 && MarketManager.price(level, town, WHEAT) == 4,
                "returning market stock/price");
        check(MarketDelivery.reservedGoodsCount(level, town, order) == 0,
                "no goods remain reserved in market");
        check(MarketDelivery.reservedPaymentYuan(level, town, order) == 5,
                "returning reserved payment");
        check(Banknotes.valueIn(containers) == 25 && Banknotes.unreservedValueIn(containers) == 20,
                "returning market cash/reserve");
        check(playerMainYuan(player) == 15 && playerWheat(player) == 0,
                "returning buyer value");
        check(town.treasuryYuan == 0, "no delivery fee may settle during return");
        check(drops(level) == dropsAtSetup, "returning drops");
        check(totalYuan(level, player) == INITIAL_MARKET_YUAN + REAL_ORDER_PLAYER_YUAN,
                "returning currency conservation");
        check(MarketManager.stock(level, town, WHEAT) + playerWheat(player)
                + hauler.countItem(WHEAT) == INITIAL_WHEAT, "returning wheat conservation");
    }

    private void verifyReturnSettled(ServerLevel level, ServerPlayer player, MarketOrder order) {
        List<Container> containers = TownStorage.marketContainers(level, town);
        check(order.status == MarketOrder.Status.CANCELLED, "status must be CANCELLED");
        check(order.pickedTick > 0 && order.cancelledTick >= order.pickedTick && order.deliveredTick == 0,
                "carried cancel timestamps");
        check(order.total == 5 && order.subtotal == 3 && order.deliveryFee() == 2,
                "cancelled quote remains locked");
        check(hauler.countItem(WHEAT) == 0, "cancelled hauler cargo");
        check(MarketDelivery.reservedGoodsCount(level, town, order) == 0
                        && MarketDelivery.reservedPaymentYuan(level, town, order) == 0,
                "cancel escrow leftovers");
        check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT
                        && MarketManager.price(level, town, WHEAT) == 3,
                "cancel restored market stock/price");
        check(Banknotes.valueIn(containers) == INITIAL_MARKET_YUAN
                        && Banknotes.unreservedValueIn(containers) == INITIAL_MARKET_YUAN,
                "cancel refunded market cash");
        check(playerMainYuan(player) == REAL_ORDER_PLAYER_YUAN && playerWheat(player) == 0,
                "cancel restored buyer cash and no goods");
        check(town.treasuryYuan == 0, "cancel must not settle delivery fee");
        check(banknotesReserved(containers) == 0 && reservedStacks(containers) == 0,
                "cancel reserved stacks");
        check(drops(level) == dropsAtSetup, "cancel drops");
        check(totalYuan(level, player) == INITIAL_MARKET_YUAN + REAL_ORDER_PLAYER_YUAN,
                "cancel currency conservation");
        check(MarketManager.stock(level, town, WHEAT) + playerWheat(player)
                + hauler.countItem(WHEAT) == INITIAL_WHEAT, "cancel wheat conservation");
    }

    private void verifyRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        Properties marker = loadMarker(resume);
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")), "same town after restart");
        market = town.buildings.get(UUID.fromString(marker.getProperty("market")));
        warehouse = town.buildings.get(UUID.fromString(marker.getProperty("warehouse")));
        check(market != null && warehouse != null, "buildings after restart");
        hauler = findCitizen(level, UUID.fromString(marker.getProperty("hauler")));
        check(hauler != null && hauler.citizenName().equals(marker.getProperty("haulerName"))
                && "civitas:hauler".equals(hauler.jobId()), "same hauler after restart");
        marketCore = market.corePos().immutable();
        destination = parsePos(marker.getProperty("destination"));
        order1Id = UUID.fromString(marker.getProperty("order1"));
        order2Id = UUID.fromString(marker.getProperty("order2"));
        markerDigest = marker.getProperty("digest");
        MarketOrder order1 = findOrder(town, order1Id);
        MarketOrder order2 = findOrder(town, order2Id);
        check(order1 != null && order1.status == MarketOrder.Status.DELIVERED, "order1 persisted delivered");
        check(order2 != null && order2.status == MarketOrder.Status.CANCELLED, "order2 persisted cancelled");
        check(MarketManager.stock(level, town, WHEAT) == 16 && MarketManager.price(level, town, WHEAT) == 4,
                "restart market stock/price");
        check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 23,
                "restart market cash");
        check(town.treasuryYuan == 2, "restart treasury");
        check(playerMainYuan(player) == 15 && playerWheat(player) == 1,
                "restart player goods/currency");
        check(hauler.countItem(WHEAT) == 0 && drops(level) == drops(marker),
                "restart hauler/drops");
        note("RESTART LOAD PASS sameTown=true sameHauler=" + hauler.getUUID()
                + " order1=DELIVERED order2=CANCELLED stock=16 price=4 marketYuan=23"
                + " treasury=2 playerYuan=15 playerWheat=1 reserved=0 drops=0");
    }

    private void monitorRestart(ServerLevel level, ServerPlayer player) {
        if (ticks < 80) return;
        check(markerDigest.equals(digest(level, player)), "restart state drifted");
        check(town.marketOrders.size() == 2, "restart order count");
        check(MarketDelivery.reservedGoodsCount(level, town, findOrder(town, order1Id)) == 0
                && MarketDelivery.reservedGoodsCount(level, town, findOrder(town, order2Id)) == 0,
                "restart reserved goods");
        note("RESTART STABLE PASS ticks=60 digest=" + markerDigest.substring(0, 12)
                + " noDuplicateDelivery=true noDuplicateRefund=true");
        finish("PASS DELIVERY RESTART tick=" + ticks + " world=" + world + " mode=NEW"
                + " sameTown=true sameHauler=" + hauler.getUUID()
                + " order1=DELIVERED order2=CANCELLED stock=16 price=4 marketYuan=23"
                + " treasury=2 playerYuan=15 playerWheat=1 reserved=0 drops=0");
    }

    private void checkQuote(ServerLevel level, Town town, CompoundTag snapshot, int expectedDistance,
                            boolean inRange, int expectedFee, int expectedTotal) {
        check(snapshot.getBoolean("deliveryInRange") == inRange, "delivery range at " + expectedDistance);
        check(Math.abs(snapshot.getDouble("deliveryDistance") - expectedDistance) < 0.01D,
                "delivery distance at " + expectedDistance + " got " + snapshot.getDouble("deliveryDistance"));
        check(snapshot.getInt("deliveryDistanceFee") == expectedFee - 1,
                "delivery surcharge at " + expectedDistance);
        CompoundTag wheat = wheatRow(snapshot);
        check(wheat.getInt("stock") == INITIAL_WHEAT && wheat.getInt("price") == 3,
                "wheat quote stock/price at " + expectedDistance);
        check(wheat.getInt("deliveryFee") == expectedFee && wheat.getInt("deliveryTotal") == expectedTotal,
                "wheat total fee at " + expectedDistance);
    }

    private void teleportQuote(ServerLevel level, ServerPlayer player, int distance) {
        int x = marketCore.getX() + directionX * distance;
        int z = marketCore.getZ() + directionZ * distance;
        int y = TownStructures.terrainTop(level, x, z) + 1;
        player.teleportTo(x + 0.5D, y, z + 0.5D);
        level.getChunkAt(new BlockPos(x, y, z));
    }

    private static void teleportToPoint(ServerPlayer player, BlockPos pos) {
        player.teleportTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D);
    }

    private static CompoundTag wheatRow(CompoundTag snapshot) {
        for (var element : snapshot.getList("market", 10)) {
            CompoundTag row = (CompoundTag) element;
            if (WHEAT.equals(row.getString("item"))) return row;
        }
        throw new AssertionError("market snapshot missing wheat");
    }

    private static boolean hasOrderStatus(CompoundTag snapshot, String status) {
        for (var element : snapshot.getList("marketOrders", 10)) {
            if (status.equals(((CompoundTag) element).getString("status"))) return true;
        }
        return false;
    }

    private static void press(TownScreen screen, String label) {
        for (var child : screen.children()) {
            if (child instanceof Button button && button.active
                    && label.equals(button.getMessage().getString())) {
                button.onPress();
                return;
            }
        }
        throw new AssertionError("missing button " + label);
    }

    private static boolean pressFirst(TownScreen screen, String label) {
        for (var child : screen.children()) {
            if (child instanceof Button button && button.active
                    && label.equals(button.getMessage().getString())) {
                button.onPress();
                return true;
            }
        }
        return false;
    }

    private static void pressItemButton(TownScreen screen, String label, String item, int itemIndex) {
        List<Button> buttons = new ArrayList<>();
        for (var child : screen.children()) {
            if (child instanceof Button button && label.equals(button.getMessage().getString())) {
                buttons.add(button);
            }
        }
        check(buttons.size() > itemIndex, "missing market button " + label + " for " + item);
        buttons.get(itemIndex).onPress();
    }

    private static CompoundTag action(String action, String arg) {
        CompoundTag tag = new CompoundTag();
        tag.putString("action", action);
        tag.putString("target", "");
        tag.putString("arg", arg == null ? "" : arg);
        return tag;
    }

    private BuildingInstance placeCompleted(ServerLevel level, Town town, String kind, int originX, int originZ) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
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

    private BlockPos findMarketStation(ServerLevel level, BuildingInstance building) {
        int[] size = building.footprint();
        for (int x = 0; x < size[0]; x++) {
            for (int z = 0; z < size[1]; z++) {
                for (int y = 0; y < building.type().sizeY(); y++) {
                    BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (level.getBlockState(pos).getBlock() instanceof StationBlock station
                            && "market".equals(station.kind())) {
                        return pos.immutable();
                    }
                }
            }
        }
        return null;
    }

    private BlockPos findDeliveryPoint(ServerLevel level, Town town, BuildingInstance market, int distance) {
        BlockPos core = market.corePos();
        for (Direction direction : List.of(Direction.WEST, Direction.EAST, Direction.SOUTH, Direction.NORTH)) {
            int x = core.getX() + direction.getStepX() * distance;
            int z = core.getZ() + direction.getStepZ() * distance;
            int y = TownStructures.terrainTop(level, x, z) + 1;
            BlockPos candidate = new BlockPos(x, y, z);
            double centerDistance = Math.hypot(x + 0.5D - (town.center.getX() + 0.5D),
                    z + 0.5D - (town.center.getZ() + 0.5D));
            if (centerDistance > town.radius - 2.0D || !level.getBlockState(candidate).isAir()) {
                continue;
            }
            boolean occupied = town.buildings.values().stream().anyMatch(building -> building.contains(candidate)
                    || building.contains(candidate.below()));
            if (!occupied && level.getBlockState(candidate.below()).isSolid()) {
                level.getChunkAt(candidate);
                return candidate;
            }
        }
        throw new AssertionError("no clear 40-block delivery point");
    }

    private static void setPlayerMain(ServerPlayer player, List<ItemStack> stacks) {
        clearPlayerMain(player);
        for (ItemStack stack : stacks) putPlayerMain(player, stack);
    }

    private static void clearPlayerMain(ServerPlayer player) {
        for (int i = 0; i < 36; i++) {
            player.getInventory().setItem(i, ItemStack.EMPTY);
        }
        player.getInventory().setChanged();
    }

    private static void putPlayerMain(ServerPlayer player, ItemStack stack) {
        if (stack.isEmpty()) return;
        for (int i = 0; i < 36; i++) {
            ItemStack slot = player.getInventory().getItem(i);
            if (slot.isEmpty()) {
                player.getInventory().setItem(i, stack.copy());
                player.getInventory().setChanged();
                return;
            }
            if (ItemStack.isSameItemSameComponents(slot, stack)) {
                int room = Math.min(slot.getMaxStackSize(), stack.getMaxStackSize()) - slot.getCount();
                if (room > 0) {
                    int move = Math.min(room, stack.getCount());
                    slot.grow(move);
                    stack.shrink(move);
                    if (stack.isEmpty()) {
                        player.getInventory().setChanged();
                        return;
                    }
                }
            }
        }
        throw new AssertionError("player main inventory full");
    }

    private static int playerMainYuan(ServerPlayer player) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            total += Banknotes.valueOf(player.getInventory().getItem(i));
        }
        return total;
    }

    private static boolean playerHas(ServerPlayer player, String itemId, int atLeast) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        if (id == null) return false;
        var item = BuiltInRegistries.ITEM.get(id);
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) count += stack.getCount();
        }
        return count >= atLeast;
    }

    private static int playerWheat(ServerPlayer player) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(Items.WHEAT)) count += stack.getCount();
        }
        return count;
    }

    private static int totalWheat(ServerLevel level, ServerPlayer player) {
        return MarketManager.stock(level, townOf(player), WHEAT) + playerWheat(player);
    }

    private static Town townOf(ServerPlayer player) {
        return TownSavedData.get(player.server).findTownOfPlayer(player.getUUID());
    }

    private static int drops(ServerLevel level) {
        return level.getEntities(net.minecraft.world.level.entity.EntityTypeTest.forClass(ItemEntity.class),
                entity -> entity.isAlive()).size();
    }

    private static int drops(Properties marker) {
        try {
            return Integer.parseInt(marker.getProperty("drops", "0"));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private static int totalYuan(ServerLevel level, ServerPlayer player) {
        Town town = townOf(player);
        return playerMainYuan(player) + Banknotes.valueIn(TownStorage.marketContainers(level, town))
                + Math.max(0, town.treasuryYuan);
    }

    private static int banknotesReserved(List<Container> containers) {
        int count = 0;
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (Banknotes.isMoney(stack) && TownStorage.isReserved(stack)) count += stack.getCount();
            }
        }
        return count;
    }

    private static int banknotesUnreserved(List<Container> containers) {
        return Banknotes.unreservedValueIn(containers);
    }

    private static int reservedStacks(List<Container> containers) {
        int count = 0;
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                if (TownStorage.isReserved(container.getItem(i))) count++;
            }
        }
        return count;
    }

    private MarketOrder findOrder(Town town, UUID id) {
        for (MarketOrder order : town.marketOrders) {
            if (order.id.equals(id)) return order;
        }
        return null;
    }

    private MarketOrder findNewOrder(Town town, UUID except) {
        for (MarketOrder order : town.marketOrders) {
            if (!order.id.equals(except)) return order;
        }
        return null;
    }

    private static CitizenEntity findCitizen(ServerLevel level, UUID id) {
        var entity = level.getEntity(id);
        return entity instanceof CitizenEntity citizen ? citizen : null;
    }

    private boolean chatContains(String fragment) {
        for (String line : chat) {
            if (line.contains(fragment)) return true;
        }
        return false;
    }

    private void saveMarker(ServerLevel level, ServerPlayer player, MarketOrder order2) {
        Properties marker = new Properties();
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("market", market.id.toString());
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("hauler", hauler.getUUID().toString());
        marker.setProperty("haulerName", hauler.citizenName());
        marker.setProperty("marketCore", marketCore.toShortString());
        marker.setProperty("destination", destination.toShortString());
        marker.setProperty("order1", order1Id.toString());
        marker.setProperty("order2", order2Id.toString());
        marker.setProperty("stock", Integer.toString(MarketManager.stock(level, town, WHEAT)));
        marker.setProperty("price", Integer.toString(MarketManager.price(level, town, WHEAT)));
        marker.setProperty("marketYuan", Integer.toString(Banknotes.valueIn(TownStorage.marketContainers(level, town))));
        marker.setProperty("treasury", Integer.toString(town.treasuryYuan));
        marker.setProperty("playerYuan", Integer.toString(playerMainYuan(player)));
        marker.setProperty("playerWheat", Integer.toString(playerWheat(player)));
        marker.setProperty("drops", Integer.toString(drops(level)));
        marker.setProperty("digest", markerDigest);
        marker.setProperty("order2Status", order2.status.name());
        try (var out = Files.newOutputStream(Path.of("delivery-" + run + ".txt"))) {
            marker.store(out, "R73 delivery real-client restart checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not save delivery marker", failure);
        }
    }

    private void saveReturnMarker(ServerLevel level, ServerPlayer player, MarketOrder order, String phase) {
        Properties marker = new Properties();
        List<Container> containers = TownStorage.marketContainers(level, town);
        marker.setProperty("phase", phase);
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("market", market.id.toString());
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("hauler", hauler.getUUID().toString());
        marker.setProperty("haulerName", hauler.citizenName());
        marker.setProperty("marketCore", marketCore.toShortString());
        marker.setProperty("destination", destination.toShortString());
        marker.setProperty("order", order.id.toString());
        marker.setProperty("status", order.status.name());
        marker.setProperty("stock", Integer.toString(MarketManager.stock(level, town, WHEAT)));
        marker.setProperty("price", Integer.toString(MarketManager.price(level, town, WHEAT)));
        marker.setProperty("marketYuan", Integer.toString(Banknotes.valueIn(containers)));
        marker.setProperty("marketUnreserved",
                Integer.toString(Banknotes.unreservedValueIn(containers)));
        marker.setProperty("reservedPayment",
                Integer.toString(MarketDelivery.reservedPaymentYuan(level, town, order)));
        marker.setProperty("haulerWheat", Integer.toString(hauler.countItem(WHEAT)));
        marker.setProperty("playerYuan", Integer.toString(playerMainYuan(player)));
        marker.setProperty("playerWheat", Integer.toString(playerWheat(player)));
        marker.setProperty("treasury", Integer.toString(town.treasuryYuan));
        marker.setProperty("drops", Integer.toString(drops(level)));
        marker.setProperty("digest", markerDigest);
        try (var out = Files.newOutputStream(Path.of("delivery-return-" + run + ".txt"))) {
            marker.store(out, "R74 carried delivery return checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not save return delivery marker", failure);
        }
    }

    private Properties loadReturnMarker(String id) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("delivery-return-" + id + ".txt"))) {
            marker.load(in);
            return marker;
        } catch (Exception failure) {
            throw new AssertionError("could not read return delivery marker", failure);
        }
    }

    private void saveRecoveryMarker(ServerLevel level, ServerPlayer player) {
        Properties marker = new Properties();
        marker.setProperty("mode", recoveryMode);
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("market", market.id.toString());
        marker.setProperty("warehouse", warehouse.id.toString());
        marker.setProperty("hauler", hauler.getUUID().toString());
        marker.setProperty("haulerName", hauler.citizenName());
        marker.setProperty("marketCore", marketCore.toShortString());
        marker.setProperty("destination", destination.toShortString());
        marker.setProperty("order", recoveryOrderId);
        marker.setProperty("drops", Integer.toString(dropsAtSetup));
        marker.setProperty("player", player.getUUID().toString());
        try (var out = Files.newOutputStream(Path.of("delivery-recovery-" + run + ".txt"))) {
            marker.store(out, "R74 delivery controlled interruption fixture");
        } catch (Exception failure) {
            throw new AssertionError("could not save delivery recovery marker", failure);
        }
    }

    private Properties loadRecoveryMarker(String id) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("delivery-recovery-" + id + ".txt"))) {
            marker.load(in);
            return marker;
        } catch (Exception failure) {
            throw new AssertionError("could not read delivery recovery marker", failure);
        }
    }

    private Properties loadMarker(String id) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("delivery-" + id + ".txt"))) {
            marker.load(in);
            return marker;
        } catch (Exception failure) {
            throw new AssertionError("could not read delivery marker", failure);
        }
    }

    private String digest(ServerLevel level, ServerPlayer player) {
        StringBuilder raw = new StringBuilder();
        raw.append(stateSummary(level, player));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private String stateSummary(ServerLevel level, ServerPlayer player) {
        Town current = TownSavedData.get(level.getServer()).findTownOfPlayer(player.getUUID());
        List<Container> containers = TownStorage.marketContainers(level, current);
        StringBuilder raw = new StringBuilder();
        raw.append("stock=").append(MarketManager.stock(level, current, WHEAT))
                .append(";price=").append(MarketManager.price(level, current, WHEAT))
                .append(";marketYuan=").append(Banknotes.valueIn(containers))
                .append(";marketUnreserved=").append(Banknotes.unreservedValueIn(containers))
                .append(";treasury=").append(current.treasuryYuan)
                .append(";playerYuan=").append(playerMainYuan(player))
                .append(";playerWheat=").append(playerWheat(player))
                .append(";haulerWheat=").append(hauler == null ? -1 : hauler.countItem(WHEAT))
                .append(";drops=").append(drops(level))
                .append(";orders=");
        for (MarketOrder order : current.marketOrders) {
            raw.append(order.id).append(':').append(order.status).append(',');
        }
        raw.append(";market=");
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (stack.isEmpty()) continue;
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                raw.append(id).append('*').append(stack.getCount())
                        .append(TownStorage.isReserved(stack) ? "R" : "").append(';');
            }
        }
        raw.append(";bag=");
        for (int i = 0; i < hauler.inventory().getContainerSize(); i++) {
            ItemStack stack = hauler.inventory().getItem(i);
            if (stack.isEmpty()) continue;
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            raw.append(id).append('*').append(stack.getCount()).append(';');
        }
        return raw.toString();
    }

    private static BlockPos parsePos(String raw) {
        String[] parts = raw.replace("(", "").replace(")", "").split(",");
        return new BlockPos(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
                Integer.parseInt(parts[2].trim()));
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write delivery fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
