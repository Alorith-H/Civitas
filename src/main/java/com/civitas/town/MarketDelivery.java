package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.network.CivitasNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Player-facing online market orders with distance-based delivery fees.
 *
 * <p>The market's physical containers are the escrow: the ordered goods and
 * the buyer's real banknotes are kept there under an order-specific custom
 * name, which {@link TownStorage} treats as reserved and ordinary market
 * automation skips. Delivery removes the reserved goods only when a real
 * hauler has carried them to the quoted destination. The subtotal becomes
 * unreserved market money and the delivery fee becomes town treasury value,
 * so no physical or ledger yuan is created or lost.</p>
 */
public final class MarketDelivery {
    public static final double FREE_DISTANCE = 32.0D;
    public static final double DISTANCE_STEP = 32.0D;
    public static final double BASE_FEE_RATE = 0.03D;
    private static final String MARKER_PREFIX = "civitas.market_order/";
    private static final int MAX_ORDERS = 64;

    private MarketDelivery() {
    }

    public record Quote(double distance, boolean inRange, int baseFee, int distanceFee) {
        public int fee() {
            return baseFee + distanceFee;
        }
    }

    public static Quote quote(ServerLevel level, Town town, BlockPos destination, int unitPrice) {
        int base = baseFeeFor(unitPrice);
        if (level == null || town == null || destination == null) {
            return new Quote(0.0D, false, base, 0);
        }
        BuildingInstance market = town.market();
        if (market == null || market.status != BuildingStatus.COMPLETE || !market.isOperational()
                || !town.dimension.equals(level.dimension())) {
            return new Quote(0.0D, false, base, 0);
        }
        double distance = horizontalDistance(market, destination);
        int distanceFee = distanceFeeFor(distance);
        double centerDistance = Math.hypot(destination.getX() + 0.5D - (town.center.getX() + 0.5D),
                destination.getZ() + 0.5D - (town.center.getZ() + 0.5D));
        boolean inRange = distance <= Math.max(1, town.radius) + 1.0E-6D
                && centerDistance <= Math.max(1, town.radius) + 1.0E-6D;
        return new Quote(distance, inRange, base, distanceFee);
    }

    public static int baseFeeFor(int subtotal) {
        return Math.max(1, (int) Math.ceil(Math.max(0, subtotal) * BASE_FEE_RATE - 1.0E-9D));
    }

    public static int distanceFeeFor(double distance) {
        if (distance <= FREE_DISTANCE + 1.0E-6D) {
            return 0;
        }
        return (int) Math.ceil((distance - FREE_DISTANCE - 1.0E-6D) / DISTANCE_STEP);
    }

    private static double horizontalDistance(BuildingInstance market, BlockPos destination) {
        BlockPos origin = market.corePos();
        return Math.hypot(destination.getX() - origin.getX(), destination.getZ() - origin.getZ());
    }

    public static boolean create(ServerPlayer player, Town town, String raw) {
        if (player == null || town == null || raw == null || raw.isBlank()) {
            return false;
        }
        String[] parts = raw.split("\\|", -1);
        if (parts.length != 9) {
            TownManager.msg(player, "§c无效的配送订单请求。");
            return false;
        }
        String itemId = parts[0].trim();
        String requestId = parts[3].trim();
        UUID orderId;
        int quotedStock;
        int quotedPrice;
        int destX;
        int destY;
        int destZ;
        int quotedFee;
        int quotedTotal;
        try {
            quotedStock = Integer.parseInt(parts[1]);
            quotedPrice = Integer.parseInt(parts[2]);
            orderId = UUID.fromString(requestId);
            destX = Integer.parseInt(parts[4]);
            destY = Integer.parseInt(parts[5]);
            destZ = Integer.parseInt(parts[6]);
            quotedFee = Integer.parseInt(parts[7]);
            quotedTotal = Integer.parseInt(parts[8]);
        } catch (IllegalArgumentException invalid) {
            TownManager.msg(player, "§c无效的配送报价。");
            return false;
        }
        ServerLevel level = player.serverLevel();
        BuildingInstance market = town.market();
        if (market == null || market.status != BuildingStatus.COMPLETE || !market.isOperational()) {
            TownManager.msg(player, "§c城镇还没有已完工的市场。");
            return false;
        }
        if (!town.isMember(player.getUUID())) {
            TownManager.msg(player, "§c只有城镇成员可以使用市场配送。");
            return false;
        }
        if (!town.dimension.equals(level.dimension())) {
            TownManager.msg(player, "§c你不在市场所在的维度。");
            return false;
        }
        if (town.marketPending != null) {
            TownManager.msg(player, "§c市场有待核对的交易，暂时无法下单。");
            return false;
        }
        if (town.hasMarketRequest(requestId)) {
            TownManager.msg(player, "§c重复的配送订单请求，已忽略。");
            return false;
        }
        if (activeOrderCount(town) >= MAX_ORDERS) {
            TownManager.msg(player, "§c待处理订单太多，请先等待或取消已有订单。");
            return false;
        }
        if (!CivitasData.rules().marketGoods().containsKey(itemId) || item(itemId) == null) {
            TownManager.msg(player, "§c市场不出售该物品。");
            return false;
        }
        int available = MarketManager.stock(level, town, itemId);
        int unit = MarketManager.price(level, town, itemId);
        if (quotedStock < 0 || quotedPrice < 1
                || quotedStock != available || quotedPrice != unit) {
            TownManager.msg(player, "§c报价已过期，请重新打开市场页确认价格和库存。");
            return false;
        }
        if (available < 1) {
            TownManager.msg(player, "§c市场库存不足。");
            return false;
        }
        BlockPos destination = new BlockPos(destX, destY, destZ);
        Quote quote = quote(level, town, destination, unit);
        if (!quote.inRange()) {
            TownManager.msg(player, "§c收货点超出城镇配送范围（市场 " + town.radius + " 格内）。");
            return false;
        }
        if (quote.fee() != quotedFee || unit + quote.fee() != quotedTotal) {
            TownManager.msg(player, "§c配送报价已变化，请重新查看并确认。");
            return false;
        }
        int total;
        try {
            total = Math.addExact(unit, quote.fee());
        } catch (ArithmeticException overflow) {
            TownManager.msg(player, "§c配送报价过大，暂时无法下单。");
            return false;
        }
        MarketManager.PlayerMainContainer main = new MarketManager.PlayerMainContainer(player);
        int funds = Banknotes.valueIn(List.of(main));
        if (funds < total) {
            TownManager.msg(player, "§c需要 " + total + " 元（商品 " + unit + " + 配送费 "
                    + quote.fee() + "），你背包里只有 " + funds + " 元。");
            return false;
        }
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        if (marketContainers.isEmpty()) {
            TownManager.msg(player, "§c市场的实体容器不可用。");
            return false;
        }
        List<Container> live = DeliveryTransaction.live(marketContainers, player, null);
        ListTag before = MarketImages.images(level, live);
        List<Container> after = MarketImages.decode(level, before, live);
        List<Container> marketAfter = after.subList(0, marketContainers.size());
        Container mainAfter = after.getLast();
        String error = null;
        try {
            ItemStack goods = TownStorage.extract(marketAfter, itemId, 1);
            if (goods.isEmpty() || goods.getCount() != 1) {
                error = "市场货物刚刚被买走了";
            } else {
                Banknotes.Cash cash = Banknotes.take(List.of(mainAfter), total);
                if (cash == null || cash.paidYuan() != total) {
                    error = "背包里的钞票不足";
                } else if (!cash.looseChange().isEmpty()
                        && !Banknotes.put(List.of(mainAfter), cash.looseChange()).isEmpty()) {
                    error = "背包已满，无法收下找零";
                } else {
                    ItemStack reservedGoods = marked(goods, orderId);
                    if (TownStorage.insert(marketAfter, reservedGoods) > 0) {
                        error = "市场容器已满，无法托管商品";
                    } else {
                        List<ItemStack> reservedMoney = new ArrayList<>();
                        for (ItemStack stack : cash.paid()) {
                            reservedMoney.add(marked(stack, orderId));
                        }
                        if (!Banknotes.put(marketAfter, reservedMoney).isEmpty()) {
                            error = "市场容器已满，无法托管货款";
                        }
                    }
                }
            }
        } catch (RuntimeException failure) {
            error = "托管交易异常";
            Civitas.LOGGER.warn("Market delivery order {} failed safely", orderId, failure);
        }
        if (error != null) {
            TownManager.msg(player, "§c" + error + "，订单未创建。");
            return false;
        }
        ListTag afterImages = MarketImages.images(level, after);
        MarketOrder order = new MarketOrder(orderId, player.getUUID(), itemId, 1, unit,
                quote.baseFee(), quote.distanceFee(), quote.distance(), destination);
        order.createdTick = level.getGameTime();
        order.reason = "等待搬运工";
        if (!DeliveryTransaction.execute(level, town, "create", null, order,
                marketContainers, player, null, before, afterImages,
                town.treasuryYuan, requestId)) {
            TownManager.msg(player, "§c托管交易未能持久化，订单未创建。");
            return false;
        }
        trimFinished(town);
        TownManager.msg(player, "§a线上订单已受理：1 × " + itemName(itemId)
                + "，送至 " + destination.toShortString() + "；距离 " + formatDistance(quote.distance())
                + " 格，商品 " + unit + " + 配送费 " + quote.fee() + "（基础 "
                + quote.baseFee() + " + 距离 " + quote.distanceFee() + "）= 共 " + total
                + " 元，已真实托管。等待搬运工取货。");
        Civitas.LOGGER.info("R73 delivery created id={} buyer={} item={} dest={} distance={} "
                        + "price={} baseFee={} distanceFee={} total={}",
                order.id, order.buyer, order.itemId, order.destination, order.distance,
                order.unitPrice, order.baseFee, order.distanceFee, order.total);
        return true;
    }

    public static boolean list(ServerPlayer player, Town town) {
        if (player == null || town == null) {
            return false;
        }
        if (!TownRoles.isMember(town, player.getUUID())) {
            TownManager.msg(player, "§c只有城镇成员可以查看配送订单。");
            return false;
        }
        TownManager.msg(player, "§6=== 线上配送订单 ===");
        if (town.marketOrders.isEmpty()) {
            TownManager.msg(player, "§7当前没有配送订单。");
            return true;
        }
        List<MarketOrder> orders = new ArrayList<>(town.marketOrders);
        orders.sort(Comparator.comparingLong((MarketOrder order) -> order.createdTick).reversed());
        int shown = 0;
        for (MarketOrder order : orders) {
            if (shown >= 12) break;
            TownManager.msg(player, "§f" + order.id + " §7" + itemName(order.itemId)
                    + " ×" + order.count + " §e" + order.statusLabel()
                    + " §7共 " + order.total + " 元"
                    + (order.refundedYuan > 0 ? " 已退 " + order.refundedYuan + " 元"
                    : (order.status == MarketOrder.Status.REFUND_PENDING
                    || order.status == MarketOrder.Status.RETURNED
                    ? " 待退 " + order.total + " 元" : ""))
                    + (order.reason == null || order.reason.isBlank() ? "" : " §8" + order.reason));
            shown++;
        }
        return true;
    }

    public static boolean cancel(ServerPlayer player, Town town, String raw) {
        if (player == null || town == null || raw == null || raw.isBlank()) {
            return false;
        }
        UUID orderId;
        try {
            orderId = UUID.fromString(raw.trim());
        } catch (IllegalArgumentException invalid) {
            TownManager.msg(player, "§c无效的订单编号。");
            return false;
        }
        MarketOrder order = findOrder(town, orderId);
        if (order == null) {
            TownManager.msg(player, "§c找不到这个订单。");
            return false;
        }
        boolean buyerActor = order.buyer.equals(player.getUUID());
        boolean manager = TownRoles.isManager(town, player.getUUID());
        if (!TownRoles.isMember(town, player.getUUID()) || (!buyerActor && !manager)) {
            TownManager.msg(player, "§c只有买家、镇长或官员可以取消这个市场订单。");
            return false;
        }
        if (order.status == MarketOrder.Status.DELIVERED) {
            TownManager.msg(player, "§e订单已经送达，不能取消。");
            return false;
        }
        if (order.status == MarketOrder.Status.CANCELLED) {
            TownManager.msg(player, "§e订单已经取消并完成退款，不能重复取消。");
            return false;
        }
        ServerLevel level = player.serverLevel();
        if (!town.dimension.equals(level.dimension())) {
            TownManager.msg(player, "§c你不在市场所在维度。");
            return false;
        }
        if (town.marketPending != null) {
            TownManager.msg(player, "§c市场有待核对的交易，暂时不能取消订单。");
            return false;
        }
        if (order.status == MarketOrder.Status.CARRYING) {
            order.status = MarketOrder.Status.RETURNING;
            order.reason = "取消已受理，等待搬运工退回市场";
            TownManager.markDirty(level);
            TownManager.msg(player, "§e取消已受理：搬运工携带商品中，先退回市场再退款。");
            notifyBuyer(level, order, player, "§e你的配送订单取消已受理：搬运工将先把商品退回市场。");
            return true;
        }
        if (order.status == MarketOrder.Status.RETURNING) {
            TownManager.msg(player, "§e商品正在退回市场，退回后再退款。");
            return false;
        }
        if (order.status == MarketOrder.Status.REFUND_PENDING) {
            TownManager.msg(player, "§e订单正在等待退款结算，不能重复取消。");
            return false;
        }
        ServerPlayer buyer = level.getServer().getPlayerList().getPlayer(order.buyer);
        if (order.status == MarketOrder.Status.RETURNED) {
            if (buyer == null || buyer.serverLevel() != level) {
                markRefundPending(level, town, order, "等待收货人上线领取退款");
                TownManager.msg(player, "§e商品已退回，退款等待买家上线后自动结算。");
                return false;
            }
            return refundReturned(buyer, town, order, player);
        }
        // QUEUED or ASSIGNED: unreserve goods immediately. If the buyer cannot
        // receive the physical notes, keep the escrow and persist REFUND_PENDING.
        if (buyer == null || buyer.serverLevel() != level || !canReceiveRefund(level, town, buyer, order)) {
            return holdUnpicked(player, town, order, buyer == null || buyer.serverLevel() != level
                    ? "买家离线，商品已释放，退款等待上线后结算"
                    : "买家背包已满，商品已释放，退款等待空间后结算");
        }
        return cancelUnpicked(buyer, town, order, player);
    }

    public static boolean markRefundPending(ServerLevel level, Town town, MarketOrder order, String reason) {
        if (order == null) return false;
        boolean changed = false;
        if (order.status == MarketOrder.Status.RETURNED) {
            order.status = MarketOrder.Status.REFUND_PENDING;
            order.refundedYuan = 0;
            changed = true;
        }
        if (order.status != MarketOrder.Status.REFUND_PENDING
                && order.status != MarketOrder.Status.RETURNED) {
            return false;
        }
        if (reason != null && !reason.isBlank() && !reason.equals(order.reason)) {
            order.reason = reason;
            changed = true;
        }
        if (changed && level != null && town != null) {
            TownManager.markDirty(level);
            ServerPlayer buyer = order.buyer == null ? null
                    : level.getServer().getPlayerList().getPlayer(order.buyer);
            if (buyer != null && buyer.serverLevel() == level) {
                TownManager.msg(buyer, "§e市场配送等待：" + order.reason);
            }
        }
        return changed;
    }

    private static boolean canReceiveRefund(ServerLevel level, Town town, ServerPlayer buyer, MarketOrder order) {
        if (level == null || town == null || buyer == null || order == null) return false;
        List<Container> market = TownStorage.marketContainers(level, town);
        if (market.isEmpty() || reservedPaymentValue(market, order) != order.total) return false;
        List<Container> live = DeliveryTransaction.live(market, buyer, null);
        ListTag snapshot = MarketImages.images(level, live);
        List<Container> decoded = MarketImages.decode(level, snapshot, live);
        Container main = decoded.getLast();
        List<ItemStack> preview = new ArrayList<>();
        for (Container container : decoded.subList(0, market.size())) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && Banknotes.isMoney(stack) && isMarked(stack, order.id)) {
                    preview.add(unmarked(stack));
                }
            }
        }
        return Banknotes.valueOf(preview) == order.total && Banknotes.put(List.of(main), preview).isEmpty();
    }

    private static boolean holdUnpicked(ServerPlayer actor, Town town, MarketOrder order, String reason) {
        ServerLevel level = actor.serverLevel();
        List<Container> market = TownStorage.marketContainers(level, town);
        if (market.isEmpty()) {
            TownManager.msg(actor, "§c市场实体容器不可用，无法取消。");
            return false;
        }
        if (!hasReservedGoods(market, order) || reservedPaymentValue(market, order) != order.total) {
            TownManager.msg(actor, "§c托管记录不完整，暂不退款或取消；请保留现场等待核对。");
            return false;
        }
        ListTag before = MarketImages.images(level, market);
        List<Container> marketAfter = MarketImages.decode(level, before, market);
        if (!unreserveGoods(marketAfter, order)) {
            TownManager.msg(actor, "§c无法释放托管商品，订单保持有效。");
            return false;
        }
        MarketOrder after = copyOrder(order);
        after.status = MarketOrder.Status.REFUND_PENDING;
        after.refundedYuan = 0;
        after.courier = null;
        after.reason = reason;
        if (!DeliveryTransaction.execute(level, town, "hold", order, after,
                market, null, null, before, MarketImages.images(level, marketAfter),
                town.treasuryYuan, null)) {
            TownManager.msg(actor, "§c取消失败：托管交易尚未完成恢复，请稍后重试。");
            return false;
        }
        TownManager.msg(actor, "§e取消已受理：托管商品已释放，" + order.total
                + " 元退款仍保留在市场托管中，等待买家领取。");
        notifyBuyer(level, order, actor, "§e你的订单已取消受理：商品已释放，退款等待你领取。");
        Civitas.LOGGER.info("R97 delivery hold unpicked id={} actor={} buyer={} pendingRefund={}",
                order.id, actor.getUUID(), order.buyer, order.total);
        return true;
    }

    private static boolean cancelUnpicked(ServerPlayer buyer, Town town, MarketOrder order,
                                          ServerPlayer actor) {
        ServerLevel level = buyer.serverLevel();
        List<Container> market = TownStorage.marketContainers(level, town);
        if (market.isEmpty()) {
            TownManager.msg(actor, "§c市场实体容器不可用，无法退款。");
            return false;
        }
        if (!hasReservedGoods(market, order) || reservedPaymentValue(market, order) != order.total) {
            TownManager.msg(actor, "§c托管记录不完整，暂不退款或取消；请保留现场等待核对。");
            return false;
        }
        List<Container> live = DeliveryTransaction.live(market, buyer, null);
        ListTag before = MarketImages.images(level, live);
        List<Container> afterContainers = MarketImages.decode(level, before, live);
        List<Container> marketAfter = afterContainers.subList(0, market.size());
        Container mainAfter = afterContainers.getLast();
        boolean goodsUnreserved = unreserveGoods(marketAfter, order);
        List<ItemStack> refund = removeMarkedPayments(marketAfter, order);
        int refunded = Banknotes.valueOf(refund);
        List<ItemStack> leftovers = refunded == order.total
                ? Banknotes.put(List.of(mainAfter), refund)
                : List.of(new ItemStack(net.minecraft.world.item.Items.STONE));
        if (!goodsUnreserved || refunded != order.total || !leftovers.isEmpty()) {
            TownManager.msg(actor, "§c无法退回订单款项（买家背包可能已满），订单保持有效。");
            return false;
        }
        MarketOrder after = copyOrder(order);
        after.status = MarketOrder.Status.CANCELLED;
        after.cancelledTick = level.getGameTime();
        after.refundedYuan = order.total;
        after.courier = null;
        after.reason = "已取消，真实货款已退回";
        if (!DeliveryTransaction.execute(level, town, "cancel", order, after,
                market, buyer, null, before, MarketImages.images(level, afterContainers),
                town.treasuryYuan, null)) {
            TownManager.msg(actor, "§c取消失败：托管交易尚未完成恢复，请稍后重试。");
            return false;
        }
        TownManager.msg(actor, "§a订单已取消：托管商品已释放，货款和配送费共 "
                + order.total + " 元已退回买家。");
        notifyBuyer(level, order, actor, "§a订单已取消：托管商品已释放，货款和配送费共 "
                + order.total + " 元已退回。");
        Civitas.LOGGER.info("R96 delivery cancelled unpicked id={} actor={} buyer={} refunded={} marketStockRestored=1",
                order.id, actor.getUUID(), order.buyer, order.total);
        return true;
    }

    public static boolean pickup(ServerLevel level, Town town, MarketOrder order, CitizenEntity courier) {
        if (level == null || town == null || order == null || courier == null
                || order.status != MarketOrder.Status.ASSIGNED || town.marketPending != null) {
            return false;
        }
        List<Container> market = TownStorage.marketContainers(level, town);
        if (market.isEmpty()) return false;
        if (!hasReservedGoods(market, order) || reservedPaymentValue(market, order) != order.total) {
            noteWait(level, town, order, "托管记录不完整，等待核对");
            return false;
        }
        List<Container> live = DeliveryTransaction.live(market, null, courier);
        ListTag before = MarketImages.images(level, live);
        List<Container> afterContainers = MarketImages.decode(level, before, live);
        List<Container> marketAfter = afterContainers.subList(0, market.size());
        Container courierAfter = afterContainers.getLast();
        ItemStack goods = removeOneMarkedGoods(marketAfter, order);
        if (goods.isEmpty()) {
            noteWait(level, town, order, "订单货物等待核对");
            return false;
        }
        ItemStack carried = unmarked(goods);
        if (TownStorage.insert(List.of(courierAfter), carried) > 0) {
            noteWait(level, town, order, "搬运工背包已满，等待取货");
            return false;
        }
        MarketOrder after = copyOrder(order);
        after.status = MarketOrder.Status.CARRYING;
        after.pickedTick = level.getGameTime();
        after.reason = "搬运工已取货，正在配送";
        if (!DeliveryTransaction.execute(level, town, "pickup", order, after,
                market, null, courier, before, MarketImages.images(level, afterContainers),
                town.treasuryYuan, null)) {
            noteWait(level, town, order, "取货交易等待恢复");
            return false;
        }
        Civitas.LOGGER.info("R73 delivery pickup id={} courier={} pos={}",
                order.id, courier.getUUID(), courier.blockPosition());
        return true;
    }

    public static boolean deliver(ServerLevel level, Town town, MarketOrder order,
                                  ServerPlayer buyer, CitizenEntity courier) {
        if (level == null || town == null || order == null || buyer == null || courier == null
                || order.status != MarketOrder.Status.CARRYING || town.marketPending != null) {
            if (order != null && order.status == MarketOrder.Status.CARRYING
                    && town != null && town.marketPending != null) {
                noteWait(level, town, order, "等待市场交易核对");
            }
            return false;
        }
        if (!order.buyer.equals(buyer.getUUID()) || buyer.serverLevel() != level) {
            noteWait(level, town, order, "等待收货人进入本维度");
            return false;
        }
        List<Container> market = TownStorage.marketContainers(level, town);
        if (market.isEmpty()) {
            noteWait(level, town, order, "市场区块未加载，等待读取托管货款");
            return false;
        }
        List<Container> courierBag = List.of(courier.inventory());
        if (TownStorage.count(courierBag, order.itemId) < order.count) {
            noteWait(level, town, order, "搬运工携货证据缺失，等待核对");
            return false;
        }
        if (reservedPaymentValue(market, order) != order.total) {
            noteWait(level, town, order, "托管货款证据不完整，等待核对");
            return false;
        }
        List<Container> live = DeliveryTransaction.live(market, buyer, courier);
        ListTag before = MarketImages.images(level, live);
        List<Container> afterContainers = MarketImages.decode(level, before, live);
        List<Container> marketAfter = afterContainers.subList(0, market.size());
        Container playerAfter = afterContainers.get(market.size());
        Container courierAfter = afterContainers.getLast();
        ItemStack goods = TownStorage.extract(List.of(courierAfter), order.itemId, order.count);
        boolean accepted = goods.getCount() == order.count
                && TownStorage.insert(List.of(playerAfter), goods.copy()) == 0;
        List<ItemStack> paid = removeMarkedPayments(marketAfter, order);
        boolean moneyOk = paid.isEmpty() ? order.total == 0
                : Banknotes.valueOf(paid) == order.total;
        if (accepted && moneyOk) {
            List<ItemStack> settlement = Banknotes.compose(order.subtotal);
            if (!Banknotes.put(marketAfter, settlement).isEmpty()) {
                moneyOk = false;
            }
        } else {
            moneyOk = false;
        }
        if (!accepted || !moneyOk) {
            noteWait(level, town, order,
                    !accepted ? "收货人背包已满，等待空间" : "市场无法结清货款，等待空间");
            return false;
        }
        int treasuryAfter;
        try {
            treasuryAfter = Math.addExact(town.treasuryYuan, order.deliveryFee());
        } catch (ArithmeticException overflow) {
            noteWait(level, town, order, "财政余额无法结算配送费");
            return false;
        }
        MarketOrder after = copyOrder(order);
        after.status = MarketOrder.Status.DELIVERED;
        after.deliveredTick = level.getGameTime();
        after.reason = "已送达并完成结算";
        if (!DeliveryTransaction.execute(level, town, "deliver", order, after,
                market, buyer, courier, before, MarketImages.images(level, afterContainers),
                treasuryAfter, null)) {
            noteWait(level, town, order, "送达结算等待恢复");
            return false;
        }
        TownManager.msg(buyer, "§a市场配送送达：1 × " + itemName(order.itemId)
                + "，已签收。商品货款 " + order.subtotal + " 元入市场，配送费 "
                + order.deliveryFee() + " 元入城镇财政。");
        Civitas.LOGGER.info("R73 delivery delivered id={} buyer={} courier={} dest={} "
                        + "subtotal={} fee={} marketUnreservedYuan={} treasury={}",
                order.id, order.buyer, courier.getUUID(), order.destination,
                order.subtotal, order.deliveryFee(),
                Banknotes.valueIn(market), town.treasuryYuan);
        return true;
    }

    public static boolean depositReturn(ServerLevel level, Town town, MarketOrder order,
                                        CitizenEntity courier) {
        if (level == null || town == null || order == null || courier == null
                || order.status != MarketOrder.Status.RETURNING || town.marketPending != null) {
            return false;
        }
        List<Container> market = TownStorage.marketContainers(level, town);
        if (market.isEmpty()) return false;
        List<Container> live = DeliveryTransaction.live(market, null, courier);
        ListTag before = MarketImages.images(level, live);
        List<Container> afterContainers = MarketImages.decode(level, before, live);
        List<Container> marketAfter = afterContainers.subList(0, market.size());
        Container courierAfter = afterContainers.getLast();
        ItemStack goods = TownStorage.extract(List.of(courierAfter), order.itemId, order.count);
        if (goods.getCount() != order.count || TownStorage.insertUnreserved(marketAfter, goods) > 0) {
            noteWait(level, town, order, "市场没有空位接受退回商品");
            return false;
        }
        MarketOrder after = copyOrder(order);
        after.status = MarketOrder.Status.RETURNED;
        after.reason = "商品已退回市场，等待退款";
        if (!DeliveryTransaction.execute(level, town, "return", order, after,
                market, null, courier, before, MarketImages.images(level, afterContainers),
                town.treasuryYuan, null)) {
            noteWait(level, town, order, "退回商品等待恢复");
            return false;
        }
        Civitas.LOGGER.info("R73 delivery returned id={} courier={} marketStock={}",
                order.id, courier.getUUID(), MarketManager.stock(level, town, order.itemId));
        return true;
    }

    public static boolean refundReturned(ServerPlayer player, Town town, MarketOrder order) {
        return refundReturned(player, town, order, player);
    }

    private static boolean refundReturned(ServerPlayer buyer, Town town, MarketOrder order,
                                          ServerPlayer actor) {
        if (buyer == null || town == null || order == null
                || (order.status != MarketOrder.Status.RETURNED
                && order.status != MarketOrder.Status.REFUND_PENDING)
                || town.marketPending != null) {
            return false;
        }
        ServerLevel level = buyer.serverLevel();
        List<Container> market = TownStorage.marketContainers(level, town);
        if (market.isEmpty() || reservedPaymentValue(market, order) != order.total) {
            noteWait(level, town, order, "市场区块未加载或退款证据不完整，等待核对");
            return false;
        }
        List<Container> live = DeliveryTransaction.live(market, buyer, null);
        ListTag before = MarketImages.images(level, live);
        List<Container> afterContainers = MarketImages.decode(level, before, live);
        List<Container> marketAfter = afterContainers.subList(0, market.size());
        Container playerAfter = afterContainers.getLast();
        List<ItemStack> refund = removeMarkedPayments(marketAfter, order);
        if (Banknotes.valueOf(refund) != order.total
                || !Banknotes.put(List.of(playerAfter), refund).isEmpty()) {
            markRefundPending(level, town, order, order.pickedTick > 0
                    ? "退款等待背包空间（商品已退回市场）"
                    : "退款等待背包空间（商品已释放）");
            if (actor != null && actor != buyer) {
                TownManager.msg(actor, "§c退款等待买家背包空间。");
            }
            return false;
        }
        MarketOrder after = copyOrder(order);
        after.status = MarketOrder.Status.CANCELLED;
        after.cancelledTick = level.getGameTime();
        after.refundedYuan = order.total;
        after.courier = null;
        after.reason = "商品退回后已原路退款";
        if (!DeliveryTransaction.execute(level, town, "refund", order, after,
                market, buyer, null, before, MarketImages.images(level, afterContainers),
                town.treasuryYuan, null)) {
            noteWait(level, town, order, "退款交易等待恢复");
            return false;
        }
        TownManager.msg(buyer, "§a退款完成：" + order.total + " 元已退回。");
        if (actor != null && !actor.getUUID().equals(buyer.getUUID())) {
            TownManager.msg(actor, "§a退款完成：" + order.total + " 元已退回买家。");
        }
        Civitas.LOGGER.info("R96 delivery refunded after return id={} refunded={}",
                order.id, order.total);
        return true;
    }

    private static void notifyBuyer(ServerLevel level, MarketOrder order, ServerPlayer actor, String message) {
        if (level == null || order == null || order.buyer == null || message == null) {
            return;
        }
        if (actor != null && order.buyer.equals(actor.getUUID())) {
            return;
        }
        ServerPlayer buyer = level.getServer().getPlayerList().getPlayer(order.buyer);
        if (buyer != null && buyer.serverLevel() == level) {
            TownManager.msg(buyer, message);
        }
    }

    /**
     * Persist and surface one stable waiting reason. Repeated ticks with the
     * same reason do not chat-spam the buyer. A changed reason is pushed to an
     * online buyer's existing TownScreen in-place so an open Orders tab stays
     * accurate while a delivery waits for the player, the market chunk or bag
     * space to become available.
     */
    public static boolean noteWait(ServerLevel level, Town town, MarketOrder order, String reason) {
        if (order == null || reason == null || reason.isBlank()
                || reason.equals(order.reason)) {
            return false;
        }
        order.reason = reason;
        if (level == null || town == null) {
            return true;
        }
        TownManager.markDirty(level);
        ServerPlayer buyer = order.buyer == null ? null
                : level.getServer().getPlayerList().getPlayer(order.buyer);
        if (buyer != null && buyer.serverLevel() == level) {
            TownManager.msg(buyer, "§e市场配送等待：" + reason);
            CompoundTag snapshot = TownManager.createSnapshot(buyer, town);
            snapshot.putBoolean("passiveUpdate", true);
            CivitasNetwork.sendSnapshot(buyer, snapshot);
        }
        return true;
    }

    /** Position of the real market container holding this order's reserved goods. */
    public static BlockPos reservedGoodsPos(ServerLevel level, Town town, MarketOrder order) {
        if (level == null || town == null || order == null) return null;
        for (Container container : TownStorage.marketContainers(level, town)) {
            if (!(container instanceof BlockEntity block)) continue;
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (isMarked(stack, order.id) && stack.is(item(order.itemId))
                        && !Banknotes.isMoney(stack) && stack.getCount() >= order.count) {
                    return block.getBlockPos().immutable();
                }
            }
        }
        return null;
    }

    /** A real market container with unreserved space for an item being returned. */
    public static BlockPos returnDepositPos(ServerLevel level, Town town, MarketOrder order) {
        if (level == null || town == null || order == null) return null;
        ItemStack one = new ItemStack(item(order.itemId));
        for (Container container : TownStorage.marketContainers(level, town)) {
            if (container instanceof BlockEntity block
                    && TownStorage.fitsUnreserved(container, one)) {
                return block.getBlockPos().immutable();
            }
        }
        return null;
    }

    public static ListTag snapshot(ServerLevel level, Town town) {
        ListTag result = new ListTag();
        List<MarketOrder> orders = new ArrayList<>(town.marketOrders);
        orders.sort(Comparator.comparingLong((MarketOrder order) -> order.createdTick).reversed());
        for (int i = 0; i < Math.min(12, orders.size()); i++) {
            MarketOrder order = orders.get(i);
            CompoundTag entry = new CompoundTag();
            entry.putString("id", order.id.toString());
            entry.putString("item", order.itemId);
            entry.putInt("count", order.count);
            entry.putString("status", order.status.name());
            entry.putString("statusLabel", order.statusLabel());
            entry.putInt("price", order.unitPrice);
            entry.putInt("subtotal", order.subtotal);
            entry.putInt("baseFee", order.baseFee);
            entry.putInt("distanceFee", order.distanceFee);
            entry.putInt("deliveryFee", order.deliveryFee());
            entry.putInt("total", order.total);
            entry.putDouble("distance", order.distance);
            entry.putInt("x", order.destination.getX());
            entry.putInt("y", order.destination.getY());
            entry.putInt("z", order.destination.getZ());
            entry.putBoolean("active", order.active());
            entry.putBoolean("cancellable", order.status == MarketOrder.Status.QUEUED
                    || order.status == MarketOrder.Status.ASSIGNED
                    || order.status == MarketOrder.Status.CARRYING
                    || order.status == MarketOrder.Status.RETURNED);
            entry.putInt("refunded", order.refundedYuan);
            entry.putInt("pendingRefund", order.status == MarketOrder.Status.REFUND_PENDING
                    || order.status == MarketOrder.Status.RETURNED ? order.total : 0);
            entry.putString("reason", order.reason == null ? "" : order.reason);
            if (order.courier != null) entry.putString("courier", order.courier.toString());
            entry.putLong("created", order.createdTick);
            result.add(entry);
        }
        return result;
    }

    /** Read-only diagnostics for regression fixtures and logs. */
    public static int reservedGoodsCount(ServerLevel level, Town town, MarketOrder order) {
        if (level == null || town == null || order == null) return 0;
        int count = 0;
        for (Container container : TownStorage.marketContainers(level, town)) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (isMarked(stack, order.id) && stack.is(item(order.itemId))
                        && !Banknotes.isMoney(stack)) {
                    count += stack.getCount();
                }
            }
        }
        return count;
    }

    public static int reservedPaymentYuan(ServerLevel level, Town town, MarketOrder order) {
        if (level == null || town == null || order == null) return 0;
        return reservedPaymentValue(TownStorage.marketContainers(level, town), order);
    }

    private static boolean hasReservedGoods(List<Container> market, MarketOrder order) {
        int count = 0;
        for (Container container : market) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (isMarked(stack, order.id) && stack.is(item(order.itemId))
                        && !Banknotes.isMoney(stack)) {
                    count += stack.getCount();
                }
            }
        }
        return count >= order.count;
    }

    private static int reservedPaymentValue(List<Container> market, MarketOrder order) {
        int value = 0;
        for (Container container : market) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && Banknotes.isMoney(stack) && isMarked(stack, order.id)) {
                    value += Banknotes.valueOf(stack);
                }
            }
        }
        return value;
    }

    private static boolean unreserveGoods(List<Container> market, MarketOrder order) {
        boolean changed = false;
        for (Container container : market) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (isMarked(stack, order.id) && stack.is(item(order.itemId))
                        && !Banknotes.isMoney(stack)) {
                    container.setItem(i, unmarked(stack));
                    container.setChanged();
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static ItemStack removeOneMarkedGoods(List<Container> market, MarketOrder order) {
        for (Container container : market) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (isMarked(stack, order.id) && stack.is(item(order.itemId))
                        && !Banknotes.isMoney(stack)) {
                    return container.removeItem(i, stack.getCount());
                }
            }
        }
        return ItemStack.EMPTY;
    }

    private static List<ItemStack> removeMarkedPayments(List<Container> market, MarketOrder order) {
        List<ItemStack> removed = new ArrayList<>();
        for (Container container : market) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && Banknotes.isMoney(stack) && isMarked(stack, order.id)) {
                    ItemStack taken = container.removeItem(i, stack.getCount());
                    if (!taken.isEmpty()) removed.add(unmarked(taken));
                    container.setChanged();
                }
            }
        }
        return removed;
    }

    private static MarketOrder findOrder(Town town, UUID id) {
        for (MarketOrder order : town.marketOrders) {
            if (order.id.equals(id)) return order;
        }
        return null;
    }

    private static int activeOrderCount(Town town) {
        int count = 0;
        for (MarketOrder order : town.marketOrders) {
            if (order.active()) count++;
        }
        return count;
    }

    private static void trimFinished(Town town) {
        java.util.Iterator<MarketOrder> iterator = town.marketOrders.iterator();
        while (iterator.hasNext() && town.marketOrders.size() > MAX_ORDERS) {
            if (iterator.next().finished()) {
                iterator.remove();
            }
        }
    }

    private static ItemStack marked(ItemStack stack, UUID orderId) {
        ItemStack copy = stack.copy();
        copy.set(DataComponents.CUSTOM_NAME, Component.literal(MARKER_PREFIX + orderId));
        return copy;
    }

    private static ItemStack unmarked(ItemStack stack) {
        ItemStack copy = stack.copy();
        copy.remove(DataComponents.CUSTOM_NAME);
        return copy;
    }

    private static boolean isMarked(ItemStack stack, UUID orderId) {
        return stack != null && !stack.isEmpty() && stack.has(DataComponents.CUSTOM_NAME)
                && (MARKER_PREFIX + orderId).equals(
                stack.get(DataComponents.CUSTOM_NAME).getString());
    }

    private static Item item(String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        if (id == null) return null;
        Item item = BuiltInRegistries.ITEM.get(id);
        return item == null || item == net.minecraft.world.item.Items.AIR ? null : item;
    }

    public static String itemName(String itemId) {
        Item item = item(itemId);
        return item == null ? itemId : new ItemStack(item).getHoverName().getString();
    }

    public static String formatDistance(double distance) {
        return String.format(java.util.Locale.ROOT, "%.1f", distance);
    }

    private static MarketOrder copyOrder(MarketOrder order) {
        MarketOrder copy = MarketOrder.load(order.save());
        if (copy == null) {
            throw new IllegalStateException("invalid delivery order snapshot");
        }
        return copy;
    }
}
