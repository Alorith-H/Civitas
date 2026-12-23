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
 * R98 isolated NEW Stage 5 wrap-up: taxed market sell, a completed delivery,
 * unpicked full-inventory cancel into REFUND_PENDING, save/reload, then
 * automatic one-time refund settlement.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class EconomyStage5FinalSmoke {
    private static final String WHEAT = "minecraft:wheat";
    private static final int TICK_RATE = 80;
    private static final long WAGE_PERIOD = 24000L;
    private static final int INITIAL_WHEAT = 17;
    private static final int INITIAL_MARKET_YUAN = 40;
    private static final int INITIAL_PLAYER_YUAN = 40;
    private static final int INITIAL_PLAYER_WHEAT = 2;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "EconomyStage5FinalAi-" + (resume == null ? run : resume);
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
    private UUID pendingOrderId;
    private UUID deliveredOrderId;
    private int pendingTotal;
    private int dropsAtSetup;
    private int sellTax;
    private int snapPlayerYuan;
    private int snapStock;
    private int snapTreasury;
    private long snapTax;
    private boolean rejectSent;
    private int settledHoldTicks;

    public EconomyStage5FinalSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"economy-stage5-final".equals(System.getProperty("civitas.smokeScenario", ""))) {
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
            finish("FAIL ECONOMY-STAGE5-FINAL timeout ticks=" + ticks + " phase=" + phase);
            return;
        }
        ServerLevel level = server.overworld();
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        try {
            freezeWages(level);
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
            Civitas.LOGGER.error("R98 economy-stage5-final fixture failed", failure);
            finish("FAIL ECONOMY-STAGE5-FINAL phase=" + phase + " " + failure + "\n" + trace);
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "EconomyStage5FinalSmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "economy-stage5-final fixture requires default NEW");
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
        hauler.setSavings(0);
        record.savings = 0;
        record.openingGranted = true;
        record.hunger = 80;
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
        hauler.teleportTo(haulerX + 0.5D, haulerY, haulerZ + 0.5D);
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        check(TownStorage.insert(marketContainers, new ItemStack(Items.WHEAT, INITIAL_WHEAT)) == 0, "seed wheat");
        check(Banknotes.put(marketContainers, Banknotes.compose(INITIAL_MARKET_YUAN)).isEmpty(), "seed cash");
        clearMain(player);
        for (ItemStack stack : Banknotes.compose(INITIAL_PLAYER_YUAN)) {
            check(player.getInventory().add(stack), "give notes");
        }
        check(player.getInventory().add(new ItemStack(Items.WHEAT, INITIAL_PLAYER_WHEAT)), "give wheat");
        destination = findDeliveryPoint(level, town, market, 40);
        player.teleportTo(destination.getX() + 0.5D, destination.getY(), destination.getZ() + 0.5D);
        dropsAtSetup = drops(level);
        note("SETUP town=" + town.id + " market=" + market.id + " hauler=" + hauler.getUUID());
    }

    private void monitorFresh(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        switch (phase) {
            case 0 -> {
                if (phaseTick < 6) return;
                command(server, player, "civitas finance tax 10");
                check(town.marketTaxPercent == 10, "tax not set");
                BlockPos marketCore = market.corePos();
                player.teleportTo(marketCore.getX() + 0.5D, marketCore.getY(), marketCore.getZ() + 0.5D);
                int price = MarketManager.price(level, town, WHEAT);
                sellTax = Math.max(1, (price * 10 + 99) / 100);
                int notesBefore = playerYuan(player);
                int wheatBefore = playerWheat(player);
                long taxBefore = town.taxCollected;
                int treasuryBefore = town.treasuryYuan;
                command(server, player, "civitas market sell wheat");
                check(playerWheat(player) == wheatBefore - 1, "sell wheat count");
                check(town.taxCollected == taxBefore + sellTax, "tax collected");
                check(town.treasuryYuan == treasuryBefore + sellTax, "treasury tax");
                check(playerYuan(player) == notesBefore + price - sellTax, "sell net");
                note("SELL PASS price=" + price + " tax=" + sellTax + " treasury=" + town.treasuryYuan);
                player.teleportTo(destination.getX() + 0.5D, destination.getY(), destination.getZ() + 0.5D);
                next();
            }
            case 1 -> {
                deliveredOrderId = placeOrder(level, player);
                MarketOrder order = findOrder(town, deliveredOrderId);
                check(order != null, "delivery order missing");
                note("DELIVERY ORDER id=" + deliveredOrderId + " total=" + order.total);
                next();
            }
            case 2 -> {
                MarketOrder order = findOrder(town, deliveredOrderId);
                check(order != null, "delivery order disappeared");
                player.teleportTo(destination.getX() + 0.5D, destination.getY(), destination.getZ() + 0.5D);
                if (order.status != MarketOrder.Status.DELIVERED) {
                    if (phaseTick > 1800) {
                        throw new AssertionError("delivery timeout status=" + order.status
                                + " reason=" + order.reason);
                    }
                    return;
                }
                check(playerWheat(player) >= 1, "delivered wheat missing");
                note("DELIVERED PASS id=" + order.id + " treasury=" + town.treasuryYuan
                        + " stock=" + MarketManager.stock(level, town, WHEAT));
                next();
            }
            case 3 -> {
                pendingOrderId = placeOrder(level, player);
                MarketOrder order = findOrder(town, pendingOrderId);
                check(order != null, "pending order missing");
                check(order.status == MarketOrder.Status.QUEUED || order.status == MarketOrder.Status.ASSIGNED,
                        "pending order advanced too far: " + order.status);
                pendingTotal = order.total;
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 1, "pending escrow goods");
                check(MarketDelivery.reservedPaymentYuan(level, town, order) == pendingTotal, "pending escrow pay");
                fillMainBlockingRefund(player);
                check(mainOccupiedSlots(player) == 36, "main inventory not full");
                command(server, player, "civitas order cancel " + pendingOrderId);
                next();
            }
            case 4 -> {
                MarketOrder order = findOrder(town, pendingOrderId);
                check(order != null, "pending order disappeared");
                if (order.status != MarketOrder.Status.REFUND_PENDING) {
                    if (phaseTick < 8) return;
                    throw new AssertionError("expected REFUND_PENDING, got " + order.status);
                }
                check(order.refundedYuan == 0, "pending refund already settled");
                check(MarketDelivery.reservedGoodsCount(level, town, order) == 0, "goods still reserved");
                check(MarketDelivery.reservedPaymentYuan(level, town, order) == pendingTotal, "escrow released early");
                check(drops(level) == dropsAtSetup, "refund dropped");
                command(server, player, "civitas finance");
                command(server, player, "civitas order");
                note("REFUND_PENDING PASS id=" + order.id + " reserved=0 escrow=" + pendingTotal
                        + " playerYuan=" + playerYuan(player) + " tax=" + town.taxCollected
                        + " treasury=" + town.treasuryYuan);
                next();
            }
            case 5 -> {
                if (phaseTick < 8) return;
                check(chatContains("待退") || chatContains("待退款"), "order list missing pending refund, chat=" + chat);
                check(chatContains("税率") || chatContains("财政"), "finance summary missing, chat=" + chat);
                MarketOrder pending = findOrder(town, pendingOrderId);
                MarketOrder delivered = findOrder(town, deliveredOrderId);
                check(pending != null && pending.status == MarketOrder.Status.REFUND_PENDING, "pending drifted");
                check(delivered != null && delivered.status == MarketOrder.Status.DELIVERED, "delivered drifted");
                String saved = town.id + "\n" + market.id + "\n" + warehouse.id + "\n" + hauler.getUUID() + "\n"
                        + pendingOrderId + "\n" + deliveredOrderId + "\n" + pendingTotal + "\n"
                        + playerYuan(player) + "\n" + MarketManager.stock(level, town, WHEAT) + "\n"
                        + town.treasuryYuan + "\n" + town.taxCollected + "\n" + town.marketTaxPercent + "\n"
                        + sellTax + "\n";
                try {
                    Files.writeString(Path.of("economystage5final-" + run + ".txt"), saved);
                } catch (Exception failure) {
                    throw new AssertionError("could not save final marker", failure);
                }
                TownSavedData.saveNow(server);
                finish("PASS ECONOMY-STAGE5-FINAL STOP tick=" + ticks + " restart fixture ready " + run
                        + " pending=" + pendingOrderId + " delivered=" + deliveredOrderId
                        + " tax=" + town.taxCollected + " treasury=" + town.treasuryYuan
                        + " stock=" + MarketManager.stock(level, town, WHEAT) + "\n" + trace);
            }
            default -> {
            }
        }
    }

    private void restart(MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        if (town == null) {
            List<String> lines = Files.readAllLines(Path.of("economystage5final-" + resume + ".txt"));
            town = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
            check(town != null, "town missing after restart");
            market = town.buildings.get(UUID.fromString(lines.get(1).trim()));
            warehouse = town.buildings.get(UUID.fromString(lines.get(2).trim()));
            hauler = findCitizen(level, UUID.fromString(lines.get(3).trim()));
            pendingOrderId = UUID.fromString(lines.get(4).trim());
            deliveredOrderId = UUID.fromString(lines.get(5).trim());
            pendingTotal = Integer.parseInt(lines.get(6).trim());
            snapPlayerYuan = Integer.parseInt(lines.get(7).trim());
            snapStock = Integer.parseInt(lines.get(8).trim());
            snapTreasury = Integer.parseInt(lines.get(9).trim());
            snapTax = Long.parseLong(lines.get(10).trim());
            int taxPercent = Integer.parseInt(lines.get(11).trim());
            sellTax = Integer.parseInt(lines.get(12).trim());
            MarketOrder pending = findOrder(town, pendingOrderId);
            MarketOrder delivered = findOrder(town, deliveredOrderId);
            check(pending != null && pending.status == MarketOrder.Status.REFUND_PENDING
                            && pending.refundedYuan == 0, "REFUND_PENDING not persisted");
            check(delivered != null && delivered.status == MarketOrder.Status.DELIVERED, "delivered not persisted");
            check(playerYuan(player) == snapPlayerYuan, "player yuan changed across reload");
            check(MarketManager.stock(level, town, WHEAT) == snapStock, "stock changed across reload");
            check(town.treasuryYuan == snapTreasury, "treasury changed across reload");
            check(town.taxCollected == snapTax && town.marketTaxPercent == taxPercent, "tax ledger changed");
            check(MarketDelivery.reservedPaymentYuan(level, town, pending) == pendingTotal, "escrow lost");
            check(MarketDelivery.reservedGoodsCount(level, town, pending) == 0, "goods re-reserved");
            dropsAtSetup = drops(level);
            note("RESTART LOAD pending=REFUND_PENDING delivered=DELIVERED tax=" + snapTax
                    + " treasury=" + snapTreasury + " stock=" + snapStock);
            server.tickRateManager().setTickRate(TICK_RATE);
        }
        MarketOrder pending = findOrder(town, pendingOrderId);
        check(pending != null, "pending order missing after restart");
        if (pending.status == MarketOrder.Status.REFUND_PENDING) {
            check(playerYuan(player) == snapPlayerYuan, "pending refund paid while inventory full");
            check(MarketDelivery.reservedPaymentYuan(level, town, pending) == pendingTotal, "escrow drifted");
            if (!rejectSent) {
                command(server, player, "civitas order cancel " + pendingOrderId);
                rejectSent = true;
                return;
            }
            if (ticks < 20) return;
            check(pending.refundedYuan == 0 && pending.status == MarketOrder.Status.REFUND_PENDING,
                    "repeat pending cancel mutated order");
            check(freeFillerSlots(player, 2), "could not free buyer slots");
            note("POST-RELOAD pending hold PASS, freed slots");
            return;
        }
        if (pending.status != MarketOrder.Status.CANCELLED) {
            if (ticks > 80) {
                throw new AssertionError("refund settle timeout status=" + pending.status);
            }
            return;
        }
        check(pending.refundedYuan == pendingTotal, "settled refund ledger");
        check(playerYuan(player) == snapPlayerYuan + pendingTotal, "settled buyer yuan");
        check(MarketDelivery.reservedPaymentYuan(level, town, pending) == 0, "escrow leftover");
        check(MarketManager.stock(level, town, WHEAT) == snapStock, "stock changed after refund");
        check(town.treasuryYuan == snapTreasury && town.taxCollected == snapTax, "ledger changed after refund");
        check(findOrder(town, deliveredOrderId).status == MarketOrder.Status.DELIVERED, "delivered drifted");
        check(drops(level) == dropsAtSetup, "drop after refund");
        settledHoldTicks++;
        if (settledHoldTicks < 8) return;
        command(server, player, "civitas order cancel " + pendingOrderId);
        check(playerYuan(player) == snapPlayerYuan + pendingTotal, "post-settle cancel mutated yuan");
        check(findOrder(town, pendingOrderId).status == MarketOrder.Status.CANCELLED, "status changed");
        finish("PASS ECONOMY-STAGE5-FINAL RESTART tick=" + ticks + " pending=CANCELLED refunded="
                + pending.refundedYuan + " playerYuan=" + playerYuan(player)
                + " stock=" + MarketManager.stock(level, town, WHEAT)
                + " tax=" + town.taxCollected + " treasury=" + town.treasuryYuan + "\n" + trace);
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

    private void freezeWages(ServerLevel level) {
        if (town != null) {
            town.lastWageDay = Banknotes.wageSlot(level.getDayTime());
        }
        long slot = Banknotes.wageSlot(level.getDayTime());
        level.setDayTime(1000L + slot * WAGE_PERIOD);
    }

    private BuildingInstance placeCompleted(ServerLevel level, Town town, String kind, int originX, int originZ) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        int facing = 0;
        int[] size = type.rotateSize(facing);
        int originY = TownStructures.medianTerrain(level, originX, originZ,
                originX + size[0] - 1, originZ + size[1] - 1);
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

    private static void clearMain(ServerPlayer player) {
        for (int i = 0; i < 36; i++) {
            player.getInventory().setItem(i, ItemStack.EMPTY);
        }
    }

    private static void fillMainBlockingRefund(ServerPlayer player) {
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
        for (int i = 0; i < 36; i++) {
            if (player.getInventory().getItem(i).isEmpty()) {
                player.getInventory().setItem(i, new ItemStack(Items.DIRT, 64));
            }
        }
        player.getInventory().setChanged();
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

    private static int playerWheat(ServerPlayer player) {
        int count = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(Items.WHEAT)) count += stack.getCount();
        }
        return count;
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
        Civitas.LOGGER.info("R98 ECONOMY-STAGE5-FINAL {}", message);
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
