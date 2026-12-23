package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.MarketDelivery;
import com.civitas.town.MarketManager;
import com.civitas.town.MarketOrder;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * R96 isolated NEW smoke: place a real escrowed online order, cancel it
 * through {@code /civitas order cancel}, prove exact refund and goods
 * conservation, reject a second cancel, complete a second delivery, reject
 * cancel of the delivered order, then save/reload without replay.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class DeliveryCancelSmoke {
    private static final String WHEAT = "minecraft:wheat";
    private static final int TICK_RATE = 80;
    private static final int INITIAL_WHEAT = 17;
    private static final int INITIAL_MARKET_YUAN = 20;
    private static final int INITIAL_PLAYER_YUAN = 20;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "DeliveryCancelAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private boolean started;
    private boolean finished;
    private boolean setup;
    private int ticks;
    private int phase;
    private int phaseTick;
    private Town town;
    private BuildingInstance market;
    private BuildingInstance warehouse;
    private CitizenEntity hauler;
    private BlockPos destination;
    private UUID cancelOrderId;
    private UUID deliveredOrderId;
    private int dropsAtSetup;
    private int cancelTotal;
    private int deliveredTotal;
    private int deliveredFee;
    private boolean rejectCommandsSent;
    private boolean deliveredRejectSent;
    private int snapPlayerYuan;
    private int snapPlayerWheat;
    private int snapStock;
    private int snapMarketYuan;
    private int snapTreasury;

    public DeliveryCancelSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"delivery-cancel".equals(System.getProperty("civitas.smokeScenario", ""))) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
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
        if (resume == null && !started && mc.screen instanceof TitleScreen title) {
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
        ticks++;
        if (ticks > 5000) {
            finish("FAIL DELIVERY-CANCEL timeout ticks=" + ticks + " phase=" + phase);
            return;
        }
        ServerLevel level = server.overworld();
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        try {
            if (resume != null) {
                restart(server, level, player);
                return;
            }
            if (!setup) {
                if (ticks < 20) return;
                setup(level, player, server);
                setup = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            phaseTick++;
            monitorFresh(level, player, server);
        } catch (Throwable failure) {
            Civitas.LOGGER.error("R96 delivery-cancel fixture failed", failure);
            finish("FAIL DELIVERY-CANCEL phase=" + phase + " " + failure + "\n" + trace);
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "DeliveryCancelSmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "delivery-cancel fixture requires default NEW");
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
                town.center.getX() - 10, town.center.getZ() - 6);
        TownStorage.ensureContainers(level, town, warehouse);
        TownStorage.ensureContainers(level, town, market);
        warehouse.containersReady = true;
        market.containersReady = true;
        var outward = TownStructures.doorFacing(market.facing);
        BlockPos outside = SitePlots.outsideEntrance(market);
        int haulerX = outside.getX() + outward.getStepX() * 4;
        int haulerZ = outside.getZ() + outward.getStepZ() * 4;
        int haulerY = TownStructures.terrainTop(level, haulerX, haulerZ) + 1;
        level.getChunkAt(new BlockPos(haulerX, haulerY, haulerZ));
        hauler.teleportTo(haulerX + 0.5D, haulerY, haulerZ + 0.5D);
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        check(!marketContainers.isEmpty(), "market has no physical containers");
        check(TownStorage.insert(marketContainers, new ItemStack(Items.WHEAT, INITIAL_WHEAT)) == 0,
                "seed market wheat");
        check(Banknotes.put(marketContainers, Banknotes.compose(INITIAL_MARKET_YUAN)).isEmpty(),
                "seed market cash");
        setPlayerMain(player, Banknotes.compose(INITIAL_PLAYER_YUAN));
        destination = findDeliveryPoint(level, town, market, 40);
        player.teleportTo(destination.getX() + 0.5D, destination.getY(), destination.getZ() + 0.5D);
        dropsAtSetup = drops(level);
        check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT, "initial market wheat");
        check(Banknotes.valueIn(marketContainers) == INITIAL_MARKET_YUAN, "initial market yuan");
        check(playerMainYuan(player) == INITIAL_PLAYER_YUAN, "initial player yuan");
        note("SETUP world=" + world + " town=" + town.id + " market=" + market.id
                + " hauler=" + hauler.getUUID() + " destination=" + destination
                + " wheat=" + INITIAL_WHEAT + " marketYuan=" + INITIAL_MARKET_YUAN
                + " playerYuan=" + INITIAL_PLAYER_YUAN);
    }

    private void monitorFresh(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        switch (phase) {
            case 0 -> {
                if (phaseTick < 8) return;
                cancelOrderId = placeOrder(level, player);
                MarketOrder order = findOrder(town, cancelOrderId);
                check(order != null, "cancel order missing after create");
                check(order.status == MarketOrder.Status.QUEUED || order.status == MarketOrder.Status.ASSIGNED,
                        "cancel order advanced too far: " + order.status);
                cancelTotal = order.total;
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 1, "escrow goods");
                check(MarketDelivery.reservedPaymentYuan(level, town, order) == cancelTotal, "escrow payment");
                check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT - 1, "unreserved stock after order");
                check(playerMainYuan(player) == INITIAL_PLAYER_YUAN - cancelTotal, "buyer paid escrow");
                check(hauler.countItem(WHEAT) == 0, "hauler cargo before cancel");
                note("ORDER ACCEPTED id=" + cancelOrderId + " status=" + order.status
                        + " total=" + cancelTotal + " reservedGoods=1 reservedPayment=" + cancelTotal
                        + " playerYuan=" + playerMainYuan(player));
                next();
            }
            case 1 -> {
                MarketOrder order = findOrder(town, cancelOrderId);
                check(order != null, "cancel order disappeared");
                if (order.status == MarketOrder.Status.QUEUED && phaseTick < 40) {
                    return;
                }
                if (order.status == MarketOrder.Status.ASSIGNED && order.courier == null && phaseTick < 40) {
                    return;
                }
                if (order.status == MarketOrder.Status.CARRYING) {
                    command(server, player, "civitas order cancel " + cancelOrderId);
                    return;
                }
                if (order.status == MarketOrder.Status.RETURNING
                        || order.status == MarketOrder.Status.RETURNED) {
                    if (phaseTick > 1800) {
                        throw new AssertionError("carried cancel timeout status=" + order.status
                                + " reason=" + order.reason);
                    }
                    return;
                }
                if (order.status != MarketOrder.Status.CANCELLED) {
                    if (order.courier != null) {
                        note("COURIER ASSIGNED id=" + order.id + " courier=" + order.courier
                                + " status=" + order.status);
                    }
                    command(server, player, "civitas order cancel " + cancelOrderId);
                    return;
                }
                verifyCancelled(level, player, order, INITIAL_PLAYER_YUAN, INITIAL_WHEAT, INITIAL_MARKET_YUAN, 0);
                check(chatContains("订单已取消") || chatContains("退款完成"),
                        "cancel chat missing, chat=" + chat);
                note("CANCEL PASS id=" + order.id + " status=CANCELLED refunded=" + order.refundedYuan
                        + " courier=" + order.courier + " playerYuan=" + playerMainYuan(player)
                        + " stock=" + MarketManager.stock(level, town, WHEAT)
                        + " haulerWheat=" + hauler.countItem(WHEAT));
                next();
            }
            case 2 -> {
                if (!rejectCommandsSent) {
                    snapPlayerYuan = playerMainYuan(player);
                    snapStock = MarketManager.stock(level, town, WHEAT);
                    snapMarketYuan = Banknotes.valueIn(TownStorage.marketContainers(level, town));
                    snapTreasury = town.treasuryYuan;
                    command(server, player, "civitas order cancel " + cancelOrderId);
                    command(server, player, "civitas order cancel " + UUID.randomUUID());
                    command(server, player, "civitas order cancel not-a-uuid");
                    rejectCommandsSent = true;
                    return;
                }
                if (phaseTick < 8) return;
                check(playerMainYuan(player) == snapPlayerYuan, "repeat cancel mutated player yuan");
                check(MarketManager.stock(level, town, WHEAT) == snapStock, "repeat cancel mutated stock");
                check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == snapMarketYuan,
                        "repeat cancel mutated market yuan");
                check(town.treasuryYuan == snapTreasury, "repeat cancel mutated treasury");
                MarketOrder order = findOrder(town, cancelOrderId);
                check(order != null && order.status == MarketOrder.Status.CANCELLED
                                && order.refundedYuan == cancelTotal,
                        "repeat cancel changed cancelled order");
                check(chatContains("不能重复取消") || chatContains("已经取消"),
                        "repeat cancel rejection missing, chat=" + chat);
                check(chatContains("找不到这个订单"), "unknown order rejection missing, chat=" + chat);
                note("REJECT PASS repeat/unknown cancel playerYuan=" + snapPlayerYuan + " stock=" + snapStock);
                next();
            }
            case 3 -> {
                deliveredOrderId = placeOrder(level, player);
                MarketOrder order = findOrder(town, deliveredOrderId);
                check(order != null, "delivery order missing");
                deliveredTotal = order.total;
                deliveredFee = order.deliveryFee();
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 1, "delivery escrow goods");
                check(MarketDelivery.reservedPaymentYuan(level, town, order) == deliveredTotal,
                        "delivery escrow payment");
                note("DELIVERY ORDER ACCEPTED id=" + deliveredOrderId + " total=" + deliveredTotal
                        + " fee=" + deliveredFee);
                next();
            }
            case 4 -> {
                MarketOrder order = findOrder(town, deliveredOrderId);
                check(order != null, "delivery order disappeared");
                if (order.status != MarketOrder.Status.DELIVERED) {
                    if (phaseTick > 1800) {
                        throw new AssertionError("delivery timeout status=" + order.status
                                + " reason=" + order.reason + " hauler=" + hauler.blockPosition());
                    }
                    return;
                }
                check(playerWheat(player) == 1, "delivered wheat missing");
                check(playerMainYuan(player) == INITIAL_PLAYER_YUAN - deliveredTotal, "delivered buyer yuan");
                check(town.treasuryYuan == deliveredFee, "delivery fee treasury");
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 0
                                && MarketDelivery.reservedPaymentYuan(level, town, order) == 0,
                        "delivered escrow leftover");
                note("DELIVERED PASS id=" + order.id + " playerYuan=" + playerMainYuan(player)
                        + " playerWheat=1 treasury=" + town.treasuryYuan
                        + " stock=" + MarketManager.stock(level, town, WHEAT));
                next();
            }
            case 5 -> {
                if (!deliveredRejectSent) {
                    snapPlayerYuan = playerMainYuan(player);
                    snapPlayerWheat = playerWheat(player);
                    snapStock = MarketManager.stock(level, town, WHEAT);
                    snapMarketYuan = Banknotes.valueIn(TownStorage.marketContainers(level, town));
                    snapTreasury = town.treasuryYuan;
                    command(server, player, "civitas order cancel " + deliveredOrderId);
                    deliveredRejectSent = true;
                    return;
                }
                if (phaseTick < 8) return;
                check(playerMainYuan(player) == snapPlayerYuan && playerWheat(player) == snapPlayerWheat,
                        "delivered cancel mutated buyer");
                check(MarketManager.stock(level, town, WHEAT) == snapStock, "delivered cancel mutated stock");
                check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == snapMarketYuan,
                        "delivered cancel mutated market yuan");
                check(town.treasuryYuan == snapTreasury, "delivered cancel mutated treasury");
                MarketOrder order = findOrder(town, deliveredOrderId);
                check(order != null && order.status == MarketOrder.Status.DELIVERED, "delivered status changed");
                check(chatContains("已经送达"), "delivered cancel rejection missing, chat=" + chat);
                check(totalYuan(level, player) == INITIAL_PLAYER_YUAN + INITIAL_MARKET_YUAN,
                        "currency conservation after delivery");
                check(totalWheat(level, player) == INITIAL_WHEAT, "wheat conservation after delivery");
                check(drops(level) == dropsAtSetup, "item drop");
                String saved = town.id + "\n" + market.id + "\n" + warehouse.id + "\n" + hauler.getUUID() + "\n"
                        + cancelOrderId + "\n" + deliveredOrderId + "\n"
                        + playerMainYuan(player) + "\n" + playerWheat(player) + "\n"
                        + MarketManager.stock(level, town, WHEAT) + "\n"
                        + Banknotes.valueIn(TownStorage.marketContainers(level, town)) + "\n"
                        + town.treasuryYuan + "\n" + cancelTotal + "\n" + deliveredTotal + "\n";
                try {
                    Files.writeString(Path.of("deliverycancel-" + run + ".txt"), saved);
                } catch (Exception failure) {
                    throw new AssertionError("could not save cancel marker", failure);
                }
                TownSavedData.saveNow(server);
                note("SAVE " + saved.replace('\n', '|'));
                finish("PASS DELIVERY-CANCEL STOP tick=" + ticks + " restart fixture ready " + run
                        + " cancel=" + cancelOrderId + " delivered=" + deliveredOrderId
                        + " playerYuan=" + playerMainYuan(player) + " playerWheat=" + playerWheat(player)
                        + " stock=" + MarketManager.stock(level, town, WHEAT)
                        + " treasury=" + town.treasuryYuan + "\n" + trace);
            }
            default -> {
            }
        }
    }

    private void restart(MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("deliverycancel-" + resume + ".txt"));
        town = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(town != null, "town missing after restart");
        market = town.buildings.get(UUID.fromString(lines.get(1).trim()));
        warehouse = town.buildings.get(UUID.fromString(lines.get(2).trim()));
        hauler = findCitizen(level, UUID.fromString(lines.get(3).trim()));
        check(market != null && warehouse != null && hauler != null, "fixture identity after restart");
        cancelOrderId = UUID.fromString(lines.get(4).trim());
        deliveredOrderId = UUID.fromString(lines.get(5).trim());
        int playerYuan = Integer.parseInt(lines.get(6).trim());
        int playerWheat = Integer.parseInt(lines.get(7).trim());
        int stock = Integer.parseInt(lines.get(8).trim());
        int marketYuan = Integer.parseInt(lines.get(9).trim());
        int treasury = Integer.parseInt(lines.get(10).trim());
        cancelTotal = Integer.parseInt(lines.get(11).trim());
        deliveredTotal = Integer.parseInt(lines.get(12).trim());
        MarketOrder cancelled = findOrder(town, cancelOrderId);
        MarketOrder delivered = findOrder(town, deliveredOrderId);
        if (ticks == 5) {
            check(cancelled != null && cancelled.status == MarketOrder.Status.CANCELLED
                            && cancelled.refundedYuan == cancelTotal,
                    "cancelled order not persisted");
            check(delivered != null && delivered.status == MarketOrder.Status.DELIVERED,
                    "delivered order not persisted");
            check(playerMainYuan(player) == playerYuan && playerWheat(player) == playerWheat,
                    "player balances changed after restart");
            check(MarketManager.stock(level, town, WHEAT) == stock, "stock changed after restart");
            check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == marketYuan,
                    "market yuan changed after restart");
            check(town.treasuryYuan == treasury, "treasury changed after restart");
            check(hauler.countItem(WHEAT) == 0, "hauler cargo after restart");
            note("RESTART LOAD cancel=CANCELLED delivered=DELIVERED playerYuan=" + playerYuan
                    + " stock=" + stock + " treasury=" + treasury);
        }
        if (ticks < 20) return;
        if (!rejectCommandsSent) {
            command(server, player, "civitas order cancel " + cancelOrderId);
            command(server, player, "civitas order cancel " + deliveredOrderId);
            rejectCommandsSent = true;
            return;
        }
        if (ticks < 28) return;
        check(playerMainYuan(player) == playerYuan && playerWheat(player) == playerWheat,
                "reload cancel mutated buyer");
        check(MarketManager.stock(level, town, WHEAT) == stock, "reload cancel mutated stock");
        check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == marketYuan,
                "reload cancel mutated market yuan");
        check(town.treasuryYuan == treasury, "reload cancel mutated treasury");
        check(findOrder(town, cancelOrderId).status == MarketOrder.Status.CANCELLED, "cancel status drifted");
        check(findOrder(town, deliveredOrderId).status == MarketOrder.Status.DELIVERED, "delivered status drifted");
        check(MarketDelivery.reservedGoodsCount(level, town, cancelled) == 0
                        && MarketDelivery.reservedPaymentYuan(level, town, cancelled) == 0,
                "reload reserved leftover");
        finish("PASS DELIVERY-CANCEL RESTART tick=" + ticks + " cancel=CANCELLED delivered=DELIVERED"
                + " playerYuan=" + playerMainYuan(player) + " playerWheat=" + playerWheat(player)
                + " stock=" + MarketManager.stock(level, town, WHEAT)
                + " treasury=" + town.treasuryYuan + " refunded=" + cancelled.refundedYuan + "\n" + trace);
    }

    private UUID placeOrder(ServerLevel level, ServerPlayer player) {
        int stock = MarketManager.stock(level, town, WHEAT);
        int price = MarketManager.price(level, town, WHEAT);
        MarketDelivery.Quote quote = MarketDelivery.quote(level, town, destination, price);
        check(quote.inRange(), "destination out of range");
        UUID requestId = UUID.randomUUID();
        String arg = WHEAT + "|" + stock + "|" + price + "|" + requestId + "|"
                + destination.getX() + "|" + destination.getY() + "|" + destination.getZ()
                + "|" + quote.fee() + "|" + (price + quote.fee());
        check(MarketDelivery.create(player, town, arg), "real online order create failed");
        return requestId;
    }

    private void verifyCancelled(ServerLevel level, ServerPlayer player, MarketOrder order,
                                 int expectedPlayerYuan, int expectedStock, int expectedMarketYuan,
                                 int expectedTreasury) {
        check(order.status == MarketOrder.Status.CANCELLED, "order not cancelled");
        check(order.refundedYuan == order.total, "refund ledger " + order.refundedYuan);
        check(order.courier == null, "courier still assigned after cancel");
        check(order.cancelledTick >= order.createdTick, "cancel tick");
        check(MarketDelivery.reservedGoodsCount(level, town, order) == 0
                        && MarketDelivery.reservedPaymentYuan(level, town, order) == 0,
                "escrow leftover after cancel");
        check(playerMainYuan(player) == expectedPlayerYuan, "refund player yuan " + playerMainYuan(player));
        check(playerWheat(player) == 0, "cancel gave goods to buyer");
        check(MarketManager.stock(level, town, WHEAT) == expectedStock, "stock after cancel");
        check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == expectedMarketYuan,
                "market yuan after cancel");
        check(town.treasuryYuan == expectedTreasury, "treasury after cancel");
        check(hauler.countItem(WHEAT) == 0, "hauler still carrying after cancel");
        check(drops(level) == dropsAtSetup, "drop after cancel");
        check(totalYuan(level, player) == INITIAL_PLAYER_YUAN + INITIAL_MARKET_YUAN, "currency conservation");
        check(totalWheat(level, player) == INITIAL_WHEAT, "wheat conservation");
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
        for (int i = 0; i < 36; i++) {
            player.getInventory().setItem(i, ItemStack.EMPTY);
        }
        for (ItemStack stack : stacks) {
            check(player.getInventory().add(stack.copy()), "inventory full while giving notes");
        }
        player.getInventory().setChanged();
    }

    private static int playerMainYuan(ServerPlayer player) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            total += Banknotes.valueOf(player.getInventory().getItem(i));
        }
        return total;
    }

    private static int playerWheat(ServerPlayer player) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(Items.WHEAT)) count += stack.getCount();
        }
        return count;
    }

    private int totalWheat(ServerLevel level, ServerPlayer player) {
        return MarketManager.stock(level, town, WHEAT) + playerWheat(player) + hauler.countItem(WHEAT);
    }

    private int totalYuan(ServerLevel level, ServerPlayer player) {
        return playerMainYuan(player) + Banknotes.valueIn(TownStorage.marketContainers(level, town))
                + Math.max(0, town.treasuryYuan);
    }

    private static int drops(ServerLevel level) {
        return level.getEntities(net.minecraft.world.level.entity.EntityTypeTest.forClass(ItemEntity.class),
                entity -> entity.isAlive()).size();
    }

    private MarketOrder findOrder(Town town, UUID id) {
        for (MarketOrder order : town.marketOrders) {
            if (order.id.equals(id)) return order;
        }
        return null;
    }

    private static CitizenEntity findCitizen(ServerLevel level, UUID id) {
        var entity = level.getEntity(id);
        return entity instanceof CitizenEntity citizen ? citizen : null;
    }

    private void command(MinecraftServer server, ServerPlayer player, String command) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withEntity(player), command);
        note("CMD /" + command);
    }

    private boolean chatContains(String fragment) {
        for (String line : chat) {
            if (line.contains(fragment)) return true;
        }
        return false;
    }

    private void next() {
        phase++;
        phaseTick = 0;
    }

    private void note(String message) {
        trace.append(ticks).append(" [p").append(phase).append("] ").append(message).append("\n");
        Civitas.LOGGER.info("R96 DELIVERY-CANCEL {}", message);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private void finish(String result) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), result + "\n");
        } catch (Exception ignored) {
        }
        finished = true;
    }
}
