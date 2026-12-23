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
 * R97 isolated NEW smoke: carried cancel enters RETURNING, save/reload keeps
 * the courier cargo, a full buyer inventory holds the escrowed refund, and
 * freeing space settles the exact refund once.
 *
 * <p>The historical {@code delivery-recovery} scenario remains the R74
 * controlled-crash fixture, so this round uses {@code delivery-returning}.</p>
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class DeliveryReturningSmoke {
    private static final String WHEAT = "minecraft:wheat";
    private static final int TICK_RATE = 80;
    private static final int INITIAL_WHEAT = 17;
    private static final int INITIAL_MARKET_YUAN = 20;
    private static final int INITIAL_PLAYER_YUAN = 20;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "DeliveryReturningAi-" + (resume == null ? run : resume);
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
    private UUID orderId;
    private int orderTotal;
    private int dropsAtSetup;
    private boolean rejectSent;
    private int pendingHoldTicks;
    private int settledHoldTicks;
    private int snapPlayerYuan;
    private int snapStock;
    private int snapMarketYuan;

    public DeliveryReturningSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"delivery-returning".equals(System.getProperty("civitas.smokeScenario", ""))) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        chat.add(event.getMessage().getString());
        note("CLIENT CHAT " + event.getMessage().getString());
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
            finish("FAIL DELIVERY-RETURNING timeout ticks=" + ticks + " phase=" + phase);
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
            Civitas.LOGGER.error("R97 delivery-returning fixture failed", failure);
            finish("FAIL DELIVERY-RETURNING phase=" + phase + " " + failure + "\n" + trace);
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "DeliveryReturningSmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "delivery-returning fixture requires default NEW");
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
        note("SETUP world=" + world + " town=" + town.id + " market=" + market.id
                + " hauler=" + hauler.getUUID() + " destination=" + destination);
    }

    private void monitorFresh(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        switch (phase) {
            case 0 -> {
                if (phaseTick < 8) return;
                orderId = placeOrder(level, player);
                MarketOrder order = findOrder(town, orderId);
                check(order != null, "order missing after create");
                orderTotal = order.total;
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 1, "escrow goods");
                check(MarketDelivery.reservedPaymentYuan(level, town, order) == orderTotal, "escrow payment");
                check(playerYuan(player) == INITIAL_PLAYER_YUAN - orderTotal, "buyer paid escrow");
                note("ORDER ACCEPTED id=" + orderId + " status=" + order.status + " total=" + orderTotal);
                next();
            }
            case 1 -> {
                MarketOrder order = findOrder(town, orderId);
                check(order != null, "order disappeared before pickup");
                if (order.status != MarketOrder.Status.CARRYING || hauler.countItem(WHEAT) < 1) {
                    if (phaseTick > 1800) {
                        throw new AssertionError("pickup timeout status=" + order.status
                                + " haulerWheat=" + hauler.countItem(WHEAT));
                    }
                    return;
                }
                if (market.contains(hauler.blockPosition())
                        || hauler.blockPosition().distSqr(market.corePos()) < 400.0D) {
                    if (phaseTick > 1800) {
                        throw new AssertionError("courier did not leave market while carrying");
                    }
                    return;
                }
                check(hauler.countItem(WHEAT) == 1, "courier carried wheat");
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 0, "goods left market after pickup");
                check(MarketDelivery.reservedPaymentYuan(level, town, order) == orderTotal, "payment still escrowed");
                note("CARRYING PASS id=" + order.id + " haulerWheat=1 reservedPayment=" + orderTotal
                        + " hauler=" + hauler.blockPosition());
                next();
            }
            case 2 -> {
                MarketOrder order = findOrder(town, orderId);
                check(order != null, "order disappeared before carried cancel");
                if (order.status == MarketOrder.Status.CARRYING) {
                    command(server, player, "civitas order cancel " + orderId);
                    return;
                }
                check(order.status == MarketOrder.Status.RETURNING, "carried cancel did not enter RETURNING");
                check(hauler.countItem(WHEAT) == 1, "RETURNING lost courier cargo");
                check(order.refundedYuan == 0, "refund settled before goods returned");
                note("RETURNING PASS id=" + order.id + " haulerWheat=1 playerYuan=" + playerYuan(player));
                next();
            }
            case 3 -> {
                MarketOrder order = findOrder(town, orderId);
                check(order != null && order.status == MarketOrder.Status.RETURNING,
                        "RETURNING changed before repeat cancel");
                if (!rejectSent) {
                    snapPlayerYuan = playerYuan(player);
                    snapStock = MarketManager.stock(level, town, WHEAT);
                    snapMarketYuan = Banknotes.valueIn(TownStorage.marketContainers(level, town));
                    command(server, player, "civitas order cancel " + orderId);
                    rejectSent = true;
                    return;
                }
                if (phaseTick < 8) return;
                check(playerYuan(player) == snapPlayerYuan, "repeat RETURNING cancel mutated yuan");
                check(MarketManager.stock(level, town, WHEAT) == snapStock, "repeat RETURNING cancel mutated stock");
                check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == snapMarketYuan,
                        "repeat RETURNING cancel mutated market yuan");
                check(findOrder(town, orderId).status == MarketOrder.Status.RETURNING, "repeat cancel left RETURNING");
                check(chatContains("正在退回市场"), "RETURNING repeat cancel rejection missing, chat=" + chat);
                int filled = fillMainBlockingRefund(player);
                check(mainOccupiedSlots(player) == 36, "could not fill buyer inventory");
                check(playerYuan(player) == INITIAL_PLAYER_YUAN - orderTotal, "fill changed buyer yuan");
                note("FULL BAG PASS filled=" + filled + " occupied=36 playerYuan=" + playerYuan(player));
                next();
            }
            case 4 -> {
                MarketOrder order = findOrder(town, orderId);
                check(order != null, "order disappeared before RETURNING save");
                check(order.status == MarketOrder.Status.RETURNING, "courier returned goods before save");
                check(hauler.countItem(WHEAT) == 1, "courier cargo missing before save");
                check(mainOccupiedSlots(player) == 36, "buyer inventory not full before save");
                check(order.refundedYuan == 0, "refund happened before save");
                String saved = town.id + "\n" + market.id + "\n" + warehouse.id + "\n" + hauler.getUUID() + "\n"
                        + orderId + "\n" + orderTotal + "\n" + playerYuan(player) + "\n"
                        + MarketManager.stock(level, town, WHEAT) + "\n"
                        + Banknotes.valueIn(TownStorage.marketContainers(level, town)) + "\n"
                        + MarketDelivery.reservedPaymentYuan(level, town, order) + "\n";
                try {
                    Files.writeString(Path.of("deliveryreturning-" + run + ".txt"), saved);
                } catch (Exception failure) {
                    throw new AssertionError("could not save returning marker", failure);
                }
                TownSavedData.saveNow(server);
                note("SAVE RETURNING " + saved.replace('\n', '|'));
                finish("PASS DELIVERY-RETURNING STOP tick=" + ticks + " restart fixture ready " + run
                        + " order=" + orderId + " status=RETURNING haulerWheat=1 occupied=36"
                        + " playerYuan=" + playerYuan(player) + " reservedPayment="
                        + MarketDelivery.reservedPaymentYuan(level, town, order) + "\n" + trace);
            }
            default -> {
            }
        }
    }

    private void restart(MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        if (town == null) {
            List<String> lines = Files.readAllLines(Path.of("deliveryreturning-" + resume + ".txt"));
            town = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
            check(town != null, "town missing after restart");
            market = town.buildings.get(UUID.fromString(lines.get(1).trim()));
            warehouse = town.buildings.get(UUID.fromString(lines.get(2).trim()));
            hauler = findCitizen(level, UUID.fromString(lines.get(3).trim()));
            check(market != null && warehouse != null && hauler != null, "fixture identity after restart");
            orderId = UUID.fromString(lines.get(4).trim());
            orderTotal = Integer.parseInt(lines.get(5).trim());
            snapPlayerYuan = Integer.parseInt(lines.get(6).trim());
            snapStock = Integer.parseInt(lines.get(7).trim());
            snapMarketYuan = Integer.parseInt(lines.get(8).trim());
            int reserved = Integer.parseInt(lines.get(9).trim());
            MarketOrder order = findOrder(town, orderId);
            check(order != null && order.status == MarketOrder.Status.RETURNING, "RETURNING not persisted");
            check(hauler.countItem(WHEAT) == 1, "courier cargo lost across reload");
            check(playerYuan(player) == snapPlayerYuan, "buyer yuan changed across reload");
            check(MarketDelivery.reservedPaymentYuan(level, town, order) == reserved, "escrow lost across reload");
            check(order.refundedYuan == 0, "refund ledger set before settlement");
            check(mainOccupiedSlots(player) == 36, "full inventory not persisted");
            dropsAtSetup = drops(level);
            note("RESTART LOAD RETURNING haulerWheat=1 playerYuan=" + snapPlayerYuan
                    + " reservedPayment=" + reserved + " occupied=36");
            server.tickRateManager().setTickRate(TICK_RATE);
        }
        MarketOrder order = findOrder(town, orderId);
        check(order != null, "order missing after restart");
        if (order.status == MarketOrder.Status.RETURNING) {
            if (ticks > 2000) {
                throw new AssertionError("return timeout hauler=" + hauler.blockPosition()
                        + " wheat=" + hauler.countItem(WHEAT));
            }
            return;
        }
        if (order.status == MarketOrder.Status.RETURNED
                || order.status == MarketOrder.Status.REFUND_PENDING) {
            check(hauler.countItem(WHEAT) == 0, "courier still carrying after return");
            check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT, "returned wheat not back in stock");
            check(playerYuan(player) == snapPlayerYuan, "pending refund paid into full inventory");
            check(order.refundedYuan == 0, "pending refund marked settled");
            check(MarketDelivery.reservedPaymentYuan(level, town, order) == orderTotal, "escrow released early");
            check(mainOccupiedSlots(player) == 36, "inventory no longer full during pending refund");
            check(drops(level) == dropsAtSetup, "refund dropped on ground");
            pendingHoldTicks++;
            if (pendingHoldTicks < 12) return;
            if (!rejectSent) {
                command(server, player, "civitas order cancel " + orderId);
                rejectSent = true;
                return;
            }
            if (pendingHoldTicks < 20) return;
            check(playerYuan(player) == snapPlayerYuan, "pending cancel mutated yuan");
            check(MarketDelivery.reservedPaymentYuan(level, town, order) == orderTotal,
                    "pending cancel released escrow");
            check(findOrder(town, orderId).refundedYuan == 0, "pending cancel settled refund");
            check(chatContains("不能重复取消") || chatContains("等待退款") || chatContains("已退回"),
                    "pending refund cancel rejection missing, chat=" + chat);
            note("PENDING REFUND PASS status=" + order.status + " refunded=0 reservedPayment="
                    + orderTotal + " playerYuan=" + playerYuan(player) + " stock=17");
            check(freeFillerSlots(player, 2), "could not free buyer slots");
            return;
        }
        if (order.status != MarketOrder.Status.CANCELLED) {
            if (ticks > 2400) {
                throw new AssertionError("refund settle timeout status=" + order.status
                        + " reason=" + order.reason);
            }
            return;
        }
        check(order.refundedYuan == orderTotal, "settled refund ledger " + order.refundedYuan);
        check(playerYuan(player) == INITIAL_PLAYER_YUAN, "settled buyer yuan " + playerYuan(player));
        check(MarketDelivery.reservedPaymentYuan(level, town, order) == 0, "escrow leftover after refund");
        check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT, "stock after refund");
        check(hauler.countItem(WHEAT) == 0, "hauler cargo after refund");
        check(totalYuan(level, player) == INITIAL_PLAYER_YUAN + INITIAL_MARKET_YUAN, "currency conservation");
        check(drops(level) == dropsAtSetup, "drop after refund");
        settledHoldTicks++;
        if (settledHoldTicks < 8) return;
        command(server, player, "civitas order cancel " + orderId);
        check(playerYuan(player) == INITIAL_PLAYER_YUAN, "post-settle cancel mutated yuan");
        check(findOrder(town, orderId).status == MarketOrder.Status.CANCELLED, "post-settle status changed");
        check(findOrder(town, orderId).refundedYuan == orderTotal, "post-settle refund ledger changed");
        finish("PASS DELIVERY-RETURNING RESTART tick=" + ticks + " status=CANCELLED refunded="
                + order.refundedYuan + " playerYuan=" + playerYuan(player)
                + " stock=" + MarketManager.stock(level, town, WHEAT)
                + " reserved=0 drops=0\n" + trace);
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

    private static int fillMainBlockingRefund(ServerPlayer player) {
        List<ItemStack> notes = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (Banknotes.isMoney(stack)) {
                notes.add(stack.copy());
                player.getInventory().setItem(i, ItemStack.EMPTY);
            }
        }
        int[] extraSlots = {36, 37, 38, 39, 40};
        int noteIndex = 0;
        for (int slot : extraSlots) {
            if (noteIndex >= notes.size()) break;
            check(player.getInventory().getItem(slot).isEmpty(), "extra slot occupied " + slot);
            player.getInventory().setItem(slot, notes.get(noteIndex++));
        }
        check(noteIndex == notes.size(), "could not stash buyer notes outside main inventory");
        int filled = 0;
        for (int i = 0; i < 36; i++) {
            player.getInventory().setItem(i, new ItemStack(Items.DIRT, 64));
            filled++;
        }
        player.getInventory().setChanged();
        return filled;
    }

    private static boolean freeFillerSlots(ServerPlayer player, int count) {
        int freed = 0;
        for (int i = 0; i < 36 && freed < count; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(Items.DIRT)) {
                player.getInventory().setItem(i, ItemStack.EMPTY);
                freed++;
            }
        }
        player.getInventory().setChanged();
        return freed >= count;
    }

    private static int mainOccupiedSlots(ServerPlayer player) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            if (!player.getInventory().getItem(i).isEmpty()) count++;
        }
        return count;
    }

    private static int playerYuan(ServerPlayer player) {
        int total = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            total += Banknotes.valueOf(player.getInventory().getItem(i));
        }
        return total;
    }

    private int totalYuan(ServerLevel level, ServerPlayer player) {
        return playerYuan(player) + Banknotes.valueIn(TownStorage.marketContainers(level, town))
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
        Civitas.LOGGER.info("R97 DELIVERY-RETURNING {}", message);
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
