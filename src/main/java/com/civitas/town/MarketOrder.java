package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

import java.util.UUID;

/**
 * A real market delivery order. Goods and payment stay in the market's
 * physical containers under an order-specific custom name until a hauler
 * carries the goods to the buyer. The order record stores only identity,
 * destination, locked quote and progress; items and banknotes are never
 * represented as numeric balances here.
 */
public final class MarketOrder {
    public enum Status {
        QUEUED,
        ASSIGNED,
        CARRYING,
        RETURNING,
        RETURNED,
        REFUND_PENDING,
        DELIVERED,
        CANCELLED
    }

    public final UUID id;
    public final UUID buyer;
    public final String itemId;
    public final int count;
    public final int unitPrice;
    public final int subtotal;
    public final int baseFee;
    public final int distanceFee;
    public final int total;
    public final double distance;
    public final BlockPos destination;
    public Status status;
    public UUID courier;
    public long createdTick;
    public long pickedTick;
    public long deliveredTick;
    public long cancelledTick;
    /** Exact yuan refunded when this order reached CANCELLED. Old saves default to 0. */
    public int refundedYuan;
    public String reason = "";

    public MarketOrder(UUID id, UUID buyer, String itemId, int count, int unitPrice,
                       int baseFee, int distanceFee, double distance, BlockPos destination) {
        this.id = id;
        this.buyer = buyer;
        this.itemId = itemId;
        this.count = Math.max(1, count);
        this.unitPrice = unitPrice;
        this.subtotal = Math.multiplyExact(unitPrice, this.count);
        this.baseFee = Math.max(1, baseFee);
        this.distanceFee = Math.max(0, distanceFee);
        this.total = Math.addExact(this.subtotal, this.baseFee + this.distanceFee);
        this.distance = Math.max(0.0D, distance);
        this.destination = destination.immutable();
        this.status = Status.QUEUED;
    }

    public int deliveryFee() {
        return baseFee + distanceFee;
    }

    public boolean active() {
        return status == Status.QUEUED || status == Status.ASSIGNED || status == Status.CARRYING
                || status == Status.RETURNING || status == Status.RETURNED
                || status == Status.REFUND_PENDING;
    }

    public boolean finished() {
        return status == Status.DELIVERED || status == Status.CANCELLED;
    }

    public String statusLabel() {
        return switch (status) {
            case QUEUED -> "等待搬运工";
            case ASSIGNED -> "搬运工前往市场";
            case CARRYING -> "正在配送";
            case RETURNING -> "取消中：退回市场";
            case RETURNED -> "货已退回，等待退款";
            case REFUND_PENDING -> "待退款：托管货款仍保留";
            case DELIVERED -> "已送达";
            case CANCELLED -> "已取消并退款";
        };
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("id", id);
        tag.putUUID("buyer", buyer);
        tag.putString("item", itemId);
        tag.putInt("count", count);
        tag.putInt("price", unitPrice);
        tag.putInt("baseFee", baseFee);
        tag.putInt("distanceFee", distanceFee);
        tag.putDouble("distance", distance);
        tag.putInt("destX", destination.getX());
        tag.putInt("destY", destination.getY());
        tag.putInt("destZ", destination.getZ());
        tag.putString("status", status.name());
        if (courier != null) tag.putUUID("courier", courier);
        tag.putLong("created", createdTick);
        tag.putLong("picked", pickedTick);
        tag.putLong("delivered", deliveredTick);
        tag.putLong("cancelled", cancelledTick);
        tag.putInt("refunded", Math.max(0, refundedYuan));
        tag.putString("reason", reason == null ? "" : reason);
        return tag;
    }

    public static MarketOrder load(CompoundTag tag) {
        try {
            Status status = Status.valueOf(tag.getString("status"));
            int count = tag.getInt("count");
            int price = tag.getInt("price");
            if (count < 1 || count > 16 || price < 1) return null;
            MarketOrder order = new MarketOrder(tag.getUUID("id"), tag.getUUID("buyer"),
                    tag.getString("item"), count, price, tag.getInt("baseFee"),
                    tag.getInt("distanceFee"), tag.getDouble("distance"),
                    new BlockPos(tag.getInt("destX"), tag.getInt("destY"), tag.getInt("destZ")));
            if (order.total != Math.addExact(Math.multiplyExact(price, count),
                    tag.getInt("baseFee") + tag.getInt("distanceFee"))) {
                return null;
            }
            order.status = status;
            order.courier = tag.hasUUID("courier") ? tag.getUUID("courier") : null;
            order.createdTick = tag.getLong("created");
            order.pickedTick = tag.getLong("picked");
            order.deliveredTick = tag.getLong("delivered");
            order.cancelledTick = tag.getLong("cancelled");
            order.refundedYuan = Math.max(0, tag.getInt("refunded"));
            order.reason = tag.getString("reason");
            return order;
        } catch (RuntimeException invalid) {
            return null;
        }
    }
}
