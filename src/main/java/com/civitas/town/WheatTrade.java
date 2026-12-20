package com.civitas.town;

import com.civitas.Civitas;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** A validated, persisted wheat order is binding. Replay replaces complete inventory
 * images, never applies a delta to a possibly already settled order. */
public final class WheatTrade {
    private static final String ITEM = "minecraft:wheat";
    private static Consumer<String> checkpoint;

    private WheatTrade() {}

    public static void setTestHook(Consumer<String> hook) {
        checkpoint = hook;
    }

    private record Order(boolean buy, int amount, int stock, int price, String request) {
        int total() { return Math.multiplyExact(amount, price); }

        String simulate(List<Container> market, Container player) {
            List<Container> bag = List.of(player);
            var payer = buy ? bag : market;
            var seller = buy ? market : bag;
            if (buy && stock < amount) return "市场库存不足";
            ItemStack goods = buy ? TownStorage.extract(market, ITEM, amount) : ItemStack.EMPTY;
            Banknotes.Cash cash = Banknotes.take(payer, total());
            if (cash == null) return buy ? "钞票不足" : "市场没有足够的可用钞票支付货款";
            if (buy) {
                if (!Banknotes.put(seller, cash.paid()).isEmpty()) return "市场容器已满，无法收下货款";
            } else {
                if (!Banknotes.put(payer, cash.looseChange()).isEmpty()) return "市场容器已满，无法找零";
                goods = TownStorage.extract(bag, ITEM, amount);
            }
            if (goods.getCount() != amount) return "货物不足";
            if (TownStorage.insert(payer, goods) > 0) return buy ? "背包已满，无法装下商品" : "市场容器已满，无法收下货物";
            if (!Banknotes.put(bag, buy ? cash.looseChange() : cash.paid()).isEmpty()) {
                return buy ? "背包已满，无法找零" : "背包已满，无法收下货款";
            }
            return null;
        }
    }

    // Index zero is the player's 36 main slots. The remaining images are physical
    // block entities in the deterministic order used by TownStorage.containersOf.
    private static ListTag images(ServerLevel level, List<Container> containers) {
        ListTag all = new ListTag();
        for (Container container : containers) {
            ListTag slots = new ListTag();
            for (int i = 0; i < container.getContainerSize(); i++) {
                slots.add(container.getItem(i).saveOptional(level.registryAccess()));
            }
            all.add(slots);
        }
        return all;
    }

    private static List<Container> decode(ServerLevel level, ListTag images, List<Container> live) {
        if (images.size() != live.size()) throw new IllegalArgumentException("container count");
        List<Container> copies = new ArrayList<>();
        for (int i = 0; i < live.size(); i++) {
            ListTag slots = images.getList(i);
            if (slots.size() != live.get(i).getContainerSize()) throw new IllegalArgumentException("slot count");
            Container copy = new SimpleContainer(slots.size());
            for (int j = 0; j < slots.size(); j++) {
                CompoundTag slot = slots.getCompound(j);
                if (!slot.isEmpty()) copy.setItem(j, ItemStack.parse(level.registryAccess(), slot).orElseThrow());
            }
            copies.add(copy);
        }
        if (!images.equals(images(level, copies))) throw new IllegalArgumentException("invalid inventory");
        return copies;
    }

    private static CompoundTag header(Town town, ServerPlayer player, List<Container> boxes, Order order) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("version", 1);
        tag.putUUID("town", town.id);
        tag.putUUID("market", town.market().id);
        tag.putUUID("player", player.getUUID());
        tag.putString("dimension", town.dimension.location().toString());
        tag.putString("item", ITEM);
        tag.putString("request", order.request);
        tag.putBoolean("buy", order.buy);
        tag.putInt("amount", order.amount);
        tag.putInt("stock", order.stock);
        tag.putInt("price", order.price);
        tag.putInt("total", order.total());
        ListTag layout = new ListTag();
        for (Container box : boxes) {
            BlockEntity entity = (BlockEntity) box;
            CompoundTag entry = new CompoundTag();
            entry.putLong("pos", entity.getBlockPos().asLong());
            entry.putString("block", entity.getBlockState().toString());
            layout.add(entry);
        }
        tag.put("layout", layout);
        return tag;
    }

    static boolean execute(ServerPlayer player, Town town, List<Container> boxes, Container main,
                           String request, boolean buy, int amount, int stock, int price) {
        ServerLevel level = player.serverLevel();
        if (request == null) request = UUID.randomUUID().toString();
        if (request.length() > 128 || boxes.isEmpty() || price > Integer.MAX_VALUE / amount) return false;
        Order order = new Order(buy, amount, stock, price, request);
        List<Container> live = new ArrayList<>(boxes);
        live.addFirst(main);
        ListTag before = images(level, live);
        List<Container> after = decode(level, before, live);
        String error = order.simulate(after.subList(1, after.size()), after.getFirst());
        if (error != null) {
            TownManager.msg(player, "§c" + error + "，交易取消。");
            return false;
        }
        CompoundTag intent = header(town, player, boxes, order);
        intent.put("before", before);
        intent.put("after", images(level, after));
        town.marketPending = intent;
        flush(level);
        settle(level, town, live, after, order, true);
        TownManager.msg(player, (buy ? "§a买入 " : "§a卖出 ") + amount + " × "
                + net.minecraft.world.item.Items.WHEAT.getDescription().getString()
                + (buy ? "，花费 " : "，得到 ") + order.total() + " 元（单价 " + price + " 元）。");
        return true;
    }

    private static void flush(ServerLevel level) {
        MinecraftServer server = level.getServer();
        TownManager.markDirty(level);
        server.getPlayerList().saveAll();
        server.saveAllChunks(false, true, false);
        TownSavedData.saveNow(server);
    }

    private static void settle(ServerLevel level, Town town, List<Container> live, List<Container> after,
                               Order order, boolean fresh) {
        for (int i = 0; i < live.size(); i++) {
            Container dst = live.get(i);
            for (int j = 0; j < dst.getContainerSize(); j++) {
                ItemStack target = after.get(i).getItem(j);
                if (!ItemStack.matches(dst.getItem(j), target)) dst.setItem(j, target.copy());
            }
            dst.setChanged();
            if (fresh && i == 0 && checkpoint != null) checkpoint.accept("player");
        }
        if (!images(level, live).equals(town.marketPending.get("after"))) {
            throw new IllegalStateException("market settlement mismatch");
        }
        if (fresh && checkpoint != null) checkpoint.accept("both");
        town.wheatReceipts.add(order.request);
        town.rememberMarketRequest(order.request);
        flush(level);
        if (fresh && checkpoint != null) checkpoint.accept("committed");
        town.marketPending = null;
        TownSavedData.saveNow(level.getServer());
    }

    public static void recover(MinecraftServer server) {
        var data = TownSavedData.getIfPresent(server);
        if (data == null) return;
        for (Town town : data.towns()) {
            CompoundTag tag = town.marketPending;
            if (tag == null || tag.getBoolean("conflict") || server.getTickCount() % 10 != 0) continue;
            try {
                ServerPlayer player = server.getPlayerList().getPlayer(tag.getUUID("player"));
                if (player == null || player.serverLevel() != server.getLevel(town.dimension)
                        || town.market() == null || !town.market().isOperational()) continue;
                resume(player, town, tag);
            } catch (RuntimeException badEvidence) {
                if (server.getTickCount() % 200 == 0) Civitas.LOGGER.warn("Blocked wheat order for {}", town.id, badEvidence);
            }
        }
    }

    private static void resume(ServerPlayer player, Town town, CompoundTag tag) {
        ServerLevel level = player.serverLevel();
        List<Container> boxes = TownStorage.marketContainers(level, town);
        if (boxes.isEmpty()) return;
        Order order = new Order(tag.getBoolean("buy"), tag.getInt("amount"), tag.getInt("stock"),
                tag.getInt("price"), tag.getString("request"));
        if (order.amount < 1 || order.amount > 16 || order.request.isBlank() || order.request.length() > 128
                || order.price != MarketManager.priceForStock(ITEM, order.stock)) return;
        List<Container> live = new ArrayList<>(boxes);
        live.addFirst(new MarketManager.PlayerMainContainer(player));
        ListTag before = tag.getList("before", 9);
        List<Container> after = decode(level, before, live);
        List<Container> market = after.subList(1, after.size());
        if (TownStorage.count(market, ITEM) != order.stock || order.simulate(market, after.getFirst()) != null) return;
        ListTag expected = images(level, after);
        CompoundTag verified = header(town, player, boxes, order);
        verified.put("before", before);
        verified.put("after", expected);
        if (!verified.equals(tag)) return;
        ListTag actual = images(level, live);
        for (int i = 0; i < live.size(); i++) {
            if (!actual.get(i).equals(before.get(i)) && !actual.get(i).equals(expected.get(i))) {
                // Do not retry after somebody later makes the slots look plausible.
                tag.putBoolean("conflict", true);
                TownSavedData.saveNow(level.getServer());
                Civitas.LOGGER.warn("Wheat order {} blocked by inventory conflict at index {}", order.request, i);
                return;
            }
        }
        Civitas.LOGGER.info("Recovering wheat order {} committed={} playerAfter={} allAfter={}",
                order.request, town.hasMarketRequest(order.request), actual.get(0).equals(expected.get(0)), actual.equals(expected));
        settle(level, town, live, after, order, false);
    }
}
