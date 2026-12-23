package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.entity.CitizenEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Persisted all-or-nothing plans for a market delivery transition.
 *
 * <p>The real market, player and courier containers are captured as complete
 * absolute images before the intent is flushed. A controlled interruption can
 * therefore leave any individual container at its before or after image; the
 * recovery path completes every image to the after state and then commits the
 * matching order/treasury state. Evidence that is neither image, or a changed
 * order/receipt, is blocked instead of guessed. This complements the existing
 * wheat-trade and bread-meal plans in {@code town.marketPending}.</p>
 */
public final class DeliveryTransaction {
    static final String KIND = "deliveryTxn";
    private static final int VERSION = 1;
    private static final int MAX_MARKET_BOXES = 64;
    private static Consumer<String> checkpoint;

    private DeliveryTransaction() {
    }

    public static void setTestHook(Consumer<String> hook) {
        checkpoint = hook;
    }

    static boolean isDelivery(CompoundTag tag) {
        return tag != null && tag.getInt(KIND) == VERSION;
    }

    static List<Container> live(List<Container> market, ServerPlayer buyer, CitizenEntity courier) {
        List<Container> live = new ArrayList<>(market);
        if (buyer != null) {
            live.add(new MarketManager.PlayerMainContainer(buyer));
        }
        if (courier != null) {
            live.add(courier.inventory());
        }
        return live;
    }

    static boolean execute(ServerLevel level, Town town, String operation,
                           MarketOrder beforeOrder, MarketOrder afterOrder,
                           List<Container> market, ServerPlayer buyer, CitizenEntity courier,
                           ListTag before, ListTag after, int treasuryAfter, String receipt) {
        if (level == null || town == null || operation == null || afterOrder == null
                || market == null || market.isEmpty() || town.market() == null
                || town.marketPending != null) {
            return false;
        }
        List<Container> live = live(market, buyer, courier);
        if (!sameShape(before, live) || !sameShape(after, live)) {
            return false;
        }
        int treasuryBefore = town.treasuryYuan;
        UUID playerId = buyer == null ? null : buyer.getUUID();
        UUID courierId = courier == null ? null : courier.getUUID();
        BlockPos courierPos = courier == null ? null : courier.blockPosition().immutable();
        CompoundTag intent = intent(level, town, operation, beforeOrder, afterOrder,
                market, buyer != null, courier != null, playerId, courierId, courierPos,
                before, after, treasuryBefore, treasuryAfter, receipt);
        town.marketPending = intent;
        MarketImages.flush(level);
        try {
            apply(level, live, after);
            replaceOrder(town, afterOrder);
            town.treasuryYuan = Math.max(0, treasuryAfter);
            if (receipt != null && !receipt.isBlank()) {
                town.rememberMarketRequest(receipt);
            }
            if (!images(level, live).equals(after)) {
                throw new IllegalStateException("delivery after-image mismatch");
            }
            if (checkpoint != null) {
                checkpoint.accept(operation + ":preflush");
            }
            MarketImages.flush(level);
            town.marketPending = null;
            TownSavedData.saveNow(level.getServer());
            return true;
        } catch (RuntimeException failure) {
            Civitas.LOGGER.error("Delivery {} failed while intent remains pending", operation, failure);
            return false;
        }
    }

    static void recover(MinecraftServer server, Town town, CompoundTag tag) {
        if (server == null || town == null || !isDelivery(tag) || tag.getBoolean("conflict")) {
            return;
        }
        ServerLevel level = server.getLevel(town.dimension);
        if (level == null || town.market() == null || !tag.hasUUID("market")
                || !town.market().id.equals(tag.getUUID("market"))
                || !town.dimension.location().toString().equals(tag.getString("dimension"))) {
            return;
        }
        ListTag layout = tag.getList("layout", Tag.TAG_COMPOUND);
        if (layout.isEmpty() || layout.size() > MAX_MARKET_BOXES) {
            block(level, town, tag, "invalid layout");
            return;
        }
        for (int i = 0; i < layout.size(); i++) {
            CompoundTag cell = layout.getCompound(i);
            if (!cell.contains("pos")) {
                block(level, town, tag, "missing layout position");
                return;
            }
            level.getChunkAt(BlockPos.of(cell.getLong("pos")));
        }
        if (tag.getBoolean("withCourier")) {
            if (!tag.hasUUID("courier") || !tag.contains("courierPos")) {
                block(level, town, tag, "missing courier evidence");
                return;
            }
            level.getChunkAt(BlockPos.of(tag.getLong("courierPos")));
        }
        UUID buyerId = tag.contains("player") ? tag.getUUID("player") : null;
        ServerPlayer buyer = buyerId == null ? null : server.getPlayerList().getPlayer(buyerId);
        if (tag.getBoolean("withPlayer") && (buyer == null || buyer.serverLevel() != level)) {
            return;
        }
        CitizenEntity courier = null;
        if (tag.getBoolean("withCourier")) {
            var found = level.getEntity(tag.getUUID("courier"));
            if (!(found instanceof CitizenEntity citizen) || !citizen.isAlive()) {
                return;
            }
            courier = citizen;
        }
        List<Container> market = TownStorage.marketContainers(level, town);
        if (market.size() != tag.getInt("marketCount") || market.isEmpty()) {
            block(level, town, tag, "market containers unavailable");
            return;
        }
        List<Container> live = live(market, buyer, courier);
        MarketOrder beforeOrder;
        MarketOrder afterOrder;
        try {
            if (tag.getBoolean("newOrder")) {
                beforeOrder = null;
            } else {
                beforeOrder = MarketOrder.load(tag.getCompound("orderBefore"));
                if (beforeOrder == null) throw new IllegalArgumentException("before order");
            }
            afterOrder = MarketOrder.load(tag.getCompound("orderAfter"));
            if (afterOrder == null) throw new IllegalArgumentException("after order");
        } catch (RuntimeException invalid) {
            block(level, town, tag, "invalid order evidence");
            return;
        }
        if (!validTransition(tag.getString("op"), beforeOrder, afterOrder,
                tag.getBoolean("newOrder"), tag.getBoolean("withPlayer"), tag.getBoolean("withCourier"))) {
            block(level, town, tag, "invalid transition");
            return;
        }
        ListTag before = tag.getList("before", Tag.TAG_LIST);
        ListTag after = tag.getList("after", Tag.TAG_LIST);
        if (!sameShape(before, live) || !sameShape(after, live)) {
            block(level, town, tag, "container shape");
            return;
        }
        int treasuryBefore = tag.getInt("treasuryBefore");
        int treasuryAfter = tag.getInt("treasuryAfter");
        String receipt = tag.getString("receipt");
        CompoundTag verified;
        try {
            verified = intent(level, town, tag.getString("op"), beforeOrder, afterOrder,
                    market, tag.getBoolean("withPlayer"), tag.getBoolean("withCourier"),
                    buyerId, tag.contains("courier") ? tag.getUUID("courier") : null,
                    tag.contains("courierPos") ? BlockPos.of(tag.getLong("courierPos")) : null,
                    before, after, treasuryBefore, treasuryAfter, receipt);
        } catch (RuntimeException invalid) {
            block(level, town, tag, "layout mismatch");
            return;
        }
        if (!verified.equals(tag)) {
            block(level, town, tag, "intent mismatch");
            return;
        }
        MarketOrder current = findOrder(town, afterOrder.id);
        // `reason` is a player-facing progress hint and ordinary delivery AI
        // updates it while the order is still CARRYING/RETURNING/ASSIGNED.
        // Only the order identity, quoted amounts, status, holder and transition
        // ticks are transaction evidence; treating a transient hint as financial
        // evidence would block an otherwise complete recovery.
        boolean beforeOrderMatches = beforeOrder == null
                ? current == null : sameOrderEvidence(current, beforeOrder);
        boolean afterOrderMatches = sameOrderEvidence(current, afterOrder);
        if (!beforeOrderMatches && !afterOrderMatches) {
            Civitas.LOGGER.warn("Delivery order evidence mismatch id={} current={} before={} after={}",
                    afterOrder.id, current == null ? "<missing>" : current.save(),
                    beforeOrder == null ? "<new>" : beforeOrder.save(), afterOrder.save());
            block(level, town, tag, "order changed");
            return;
        }
        if (town.treasuryYuan != treasuryBefore && town.treasuryYuan != treasuryAfter) {
            block(level, town, tag, "treasury changed");
            return;
        }
        ListTag actual = images(level, live);
        for (int i = 0; i < live.size(); i++) {
            if (!actual.get(i).equals(before.get(i)) && !actual.get(i).equals(after.get(i))) {
                block(level, town, tag, "container evidence mismatch at " + i);
                return;
            }
        }
        apply(level, live, after);
        replaceOrder(town, afterOrder);
        town.treasuryYuan = Math.max(0, treasuryAfter);
        if (!receipt.isBlank()) {
            town.rememberMarketRequest(receipt);
        }
        if (!images(level, live).equals(after)) {
            throw new IllegalStateException("recovered delivery mismatch");
        }
        if (checkpoint != null) {
            checkpoint.accept("recover:" + tag.getString("op") + ":preflush");
        }
        MarketImages.flush(level);
        town.marketPending = null;
        TownSavedData.saveNow(server);
        Civitas.LOGGER.info("Recovered delivery {} order={} buyer={} courier={}",
                tag.getString("op"), afterOrder.id, buyerId,
                tag.contains("courier") ? tag.getUUID("courier") : null);
    }

    private static boolean validTransition(String operation, MarketOrder before, MarketOrder after,
                                           boolean newOrder, boolean withPlayer, boolean withCourier) {
        if (operation == null || after == null || after.id == null) return false;
        if (before != null && !before.id.equals(after.id)) return false;
        return switch (operation) {
            case "create" -> newOrder && withPlayer && !withCourier
                    && after.status == MarketOrder.Status.QUEUED;
            case "pickup" -> !newOrder && !withPlayer && withCourier
                    && before != null && before.status == MarketOrder.Status.ASSIGNED
                    && after.status == MarketOrder.Status.CARRYING;
            case "deliver" -> !newOrder && withPlayer && withCourier
                    && before != null && before.status == MarketOrder.Status.CARRYING
                    && after.status == MarketOrder.Status.DELIVERED;
            case "cancel" -> !newOrder && withPlayer && !withCourier
                    && before != null
                    && (before.status == MarketOrder.Status.QUEUED
                    || before.status == MarketOrder.Status.ASSIGNED)
                    && after.status == MarketOrder.Status.CANCELLED;
            case "hold" -> !newOrder && !withPlayer && !withCourier
                    && before != null
                    && (before.status == MarketOrder.Status.QUEUED
                    || before.status == MarketOrder.Status.ASSIGNED)
                    && after.status == MarketOrder.Status.REFUND_PENDING;
            case "return" -> !newOrder && !withPlayer && withCourier
                    && before != null && before.status == MarketOrder.Status.RETURNING
                    && after.status == MarketOrder.Status.RETURNED;
            case "refund" -> !newOrder && withPlayer && !withCourier
                    && before != null
                    && (before.status == MarketOrder.Status.RETURNED
                    || before.status == MarketOrder.Status.REFUND_PENDING)
                    && after.status == MarketOrder.Status.CANCELLED;
            default -> false;
        };
    }

    private static CompoundTag intent(ServerLevel level, Town town, String operation,
                                      MarketOrder beforeOrder, MarketOrder afterOrder,
                                      List<Container> market, boolean withPlayer, boolean withCourier,
                                      UUID playerId, UUID courierId, BlockPos courierPos,
                                      ListTag before, ListTag after, int treasuryBefore,
                                      int treasuryAfter, String receipt) {
        CompoundTag tag = new CompoundTag();
        tag.putInt(KIND, VERSION);
        tag.putString("op", operation);
        tag.putUUID("town", town.id);
        tag.putUUID("market", town.market().id);
        tag.putString("dimension", town.dimension.location().toString());
        tag.putInt("marketCount", market.size());
        tag.putBoolean("withPlayer", withPlayer);
        tag.putBoolean("withCourier", withCourier);
        tag.putBoolean("newOrder", beforeOrder == null);
        if (withPlayer && playerId != null) tag.putUUID("player", playerId);
        if (withCourier && courierId != null) tag.putUUID("courier", courierId);
        if (withCourier && courierPos != null) tag.putLong("courierPos", courierPos.asLong());
        if (beforeOrder != null) tag.put("orderBefore", beforeOrder.save());
        tag.put("orderAfter", afterOrder.save());
        tag.putInt("treasuryBefore", Math.max(0, treasuryBefore));
        tag.putInt("treasuryAfter", Math.max(0, treasuryAfter));
        if (receipt != null && !receipt.isBlank()) tag.putString("receipt", receipt);
        MarketImages.addLayout(tag, market);
        tag.put("before", before);
        tag.put("after", after);
        return tag;
    }

    private static boolean sameShape(ListTag images, List<Container> live) {
        if (images.size() != live.size()) return false;
        for (int i = 0; i < live.size(); i++) {
            if (images.getList(i).size() != live.get(i).getContainerSize()) return false;
        }
        return true;
    }

    private static ListTag images(ServerLevel level, List<Container> live) {
        return MarketImages.images(level, live);
    }

    private static void apply(ServerLevel level, List<Container> live, ListTag image) {
        List<Container> expected = MarketImages.decode(level, image, live);
        for (int i = 0; i < live.size(); i++) {
            Container dst = live.get(i);
            Container src = expected.get(i);
            for (int slot = 0; slot < dst.getContainerSize(); slot++) {
                ItemStack target = src.getItem(slot);
                if (!ItemStack.matches(dst.getItem(slot), target)) {
                    dst.setItem(slot, target.copy());
                }
            }
            dst.setChanged();
        }
    }

    private static MarketOrder findOrder(Town town, UUID id) {
        for (MarketOrder order : town.marketOrders) {
            if (order.id.equals(id)) return order;
        }
        return null;
    }

    private static void replaceOrder(Town town, MarketOrder after) {
        town.marketOrders.removeIf(order -> order.id.equals(after.id));
        MarketOrder restored = MarketOrder.load(after.save());
        if (restored == null) throw new IllegalStateException("invalid delivery order state");
        town.marketOrders.add(restored);
    }

    private static boolean sameOrderEvidence(MarketOrder current, MarketOrder expected) {
        if (current == null || expected == null) return false;
        return current.id.equals(expected.id)
                && current.buyer.equals(expected.buyer)
                && current.itemId.equals(expected.itemId)
                && current.count == expected.count
                && current.unitPrice == expected.unitPrice
                && current.subtotal == expected.subtotal
                && current.baseFee == expected.baseFee
                && current.distanceFee == expected.distanceFee
                && current.total == expected.total
                && Double.compare(current.distance, expected.distance) == 0
                && current.destination.equals(expected.destination)
                && current.status == expected.status
                && java.util.Objects.equals(current.courier, expected.courier)
                && current.createdTick == expected.createdTick
                && current.pickedTick == expected.pickedTick
                && current.deliveredTick == expected.deliveredTick
                && current.cancelledTick == expected.cancelledTick
                && current.refundedYuan == expected.refundedYuan;
    }

    private static void block(ServerLevel level, Town town, CompoundTag tag, String reason) {
        tag.putBoolean("conflict", true);
        town.marketPending = tag;
        TownSavedData.saveNow(level.getServer());
        Civitas.LOGGER.warn("Blocked delivery transaction for town {}: {}", town.id, reason);
    }
}
