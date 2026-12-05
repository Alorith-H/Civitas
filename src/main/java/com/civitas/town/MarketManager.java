package com.civitas.town;

import com.civitas.data.CivitasData;
import com.civitas.data.PlanningRules;
import com.civitas.entity.CitizenEntity;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A real item market: market barrels hold goods, civitas coins are money, prices float with stock. */
public final class MarketManager {
    private MarketManager() {
    }

    public static String currency() {
        return CivitasData.rules().currencyItem();
    }


    public static Item currencyItem() {
        ResourceLocation id = ResourceLocation.tryParse(currency());
        return id == null ? null : BuiltInRegistries.ITEM.get(id);
    }

    /** Personal savings plus any currency still carried in the backpack. */
    public static int funds(CitizenEntity citizen) {
        return Math.max(0, citizen.savings()) + citizen.countItem(currency());
    }

    /**
     * Pay {@code amount} of currency: debit personal savings first, then coins
     * in the backpack. Returns the physical coins so they can be placed into
     * a market barrel (money is not created from thin air).
     */
    public static ItemStack withdrawPayment(CitizenEntity citizen, int amount) {
        if (amount <= 0) {
            return ItemStack.EMPTY;
        }
        Item item = currencyItem();
        if (item == null) {
            return ItemStack.EMPTY;
        }
        int fromSavings = Math.min(amount, Math.max(0, citizen.savings()));
        citizen.addSavings(-fromSavings);
        int stillNeeded = amount - fromSavings;
        ItemStack fromPocket = stillNeeded > 0
                ? citizen.removeItem(currency(), stillNeeded)
                : ItemStack.EMPTY;
        int total = fromSavings + fromPocket.getCount();
        if (total <= 0) {
            return ItemStack.EMPTY;
        }
        return new ItemStack(item, total);
    }

    /** Credit a citizen's personal savings with real coins taken from a container. */
    public static void depositToSavings(CitizenEntity citizen, ItemStack coins) {
        if (coins == null || coins.isEmpty()) {
            return;
        }
        citizen.addSavings(coins.getCount());
        coins.setCount(0);
    }

    public static List<String> goods() {
        return new ArrayList<>(CivitasData.rules().marketGoods().keySet());
    }

    public static int stock(ServerLevel level, Town town, String itemId) {
        return TownStorage.count(TownStorage.marketContainers(level, town), itemId);
    }

    public static int price(ServerLevel level, Town town, String itemId) {
        int base = CivitasData.rules().marketGoods().getOrDefault(itemId, 2);
        int stock = stock(level, town, itemId);
        int target = Math.max(1, CivitasData.rules().marketTargetStock());
        double range = CivitasData.rules().marketPriceRange();
        double factor = 1.0D + ((target - stock) / (double) target) * range;
        factor = Math.max(0.35D, Math.min(3.0D, factor));
        return Math.max(1, (int) Math.round(base * factor));
    }

    public static Map<String, Integer> snapshot(ServerLevel level, Town town) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (String item : goods()) {
            result.put(item, price(level, town, item));
        }
        return result;
    }

    /** Seed a market with real goods at founding. */
    public static void seed(ServerLevel level, Town town, Map<String, Integer> goods) {
        BuildingInstance market = town.market();
        if (market == null) {
            return;
        }
        List<Container> containers = TownStorage.containersFor(level, market);
        for (Map.Entry<String, Integer> entry : goods.entrySet()) {
            ResourceLocation id = ResourceLocation.tryParse(entry.getKey());
            Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
            if (item == null || entry.getValue() <= 0) {
                continue;
            }
            TownStorage.insert(containers, new ItemStack(item, entry.getValue()));
        }
    }

    public static boolean playerBuy(ServerPlayer player, Town town, String itemId, int count) {
        ServerLevel level = player.serverLevel();
        BuildingInstance market = town.market();
        if (market == null || market.status != BuildingStatus.COMPLETE) {
            TownManager.msg(player, "§c城镇还没有已完工的市场。");
            return false;
        }
        int amount = Math.max(1, Math.min(16, count));
        int available = stock(level, town, itemId);
        if (available < amount) {
            TownManager.msg(player, "§c市场库存不足：只剩 " + available + " 个。");
            return false;
        }
        int unit = price(level, town, itemId);
        int total = unit * amount;
        String currency = currency();
        int paid = countIn(player.getInventory(), currency);
        if (paid < total) {
            TownManager.msg(player, "§c需要 " + total + " 个" + currencyName() + "，你只有 " + paid + " 个。");
            return false;
        }
        ItemStack goods = TownStorage.extract(TownStorage.marketContainers(level, town), itemId, amount);
        if (goods.isEmpty()) {
            TownManager.msg(player, "§c市场货物刚刚被买走了。");
            return false;
        }
        ItemStack money = TownStorage.extract(List.of(player.getInventory()), currency, total);
        if (money.isEmpty()) {
            // Put the goods back rather than creating or destroying items.
            TownStorage.insert(TownStorage.marketContainers(level, town), goods);
            TownManager.msg(player, "§c货币不足，交易取消。");
            return false;
        }
        TownStorage.insert(TownStorage.marketContainers(level, town), money);
        String goodsName = goods.getHoverName().getString();
        ItemStack delivered = goods.copy();
        give(player, delivered);
        TownManager.msg(player, "§a买入 " + goods.getCount() + " × " + goodsName
                + "，花费 " + total + " " + currencyName() + "（单价 " + unit + "）。");
        TownManager.markDirty(level);
        return true;
    }

    public static boolean playerSell(ServerPlayer player, Town town, String itemId, int count) {
        ServerLevel level = player.serverLevel();
        BuildingInstance market = town.market();
        if (market == null || market.status != BuildingStatus.COMPLETE) {
            TownManager.msg(player, "§c城镇还没有已完工的市场。");
            return false;
        }
        int amount = Math.max(1, Math.min(16, count));
        if (countIn(player.getInventory(), itemId) < amount) {
            TownManager.msg(player, "§c你背包里没有足够的 " + itemId + "。");
            return false;
        }
        int unit = price(level, town, itemId);
        int total = unit * amount;
        ItemStack payment = TownStorage.extract(TownStorage.marketContainers(level, town), currency(), total);
        if (payment.isEmpty() || payment.getCount() < total) {
            if (!payment.isEmpty()) {
                TownStorage.insert(TownStorage.marketContainers(level, town), payment);
            }
            TownManager.msg(player, "§c市场没有足够的" + currencyName() + "支付货款。");
            return false;
        }
        ItemStack goods = TownStorage.extract(List.of(player.getInventory()), itemId, amount);
        if (goods.isEmpty()) {
            TownStorage.insert(TownStorage.marketContainers(level, town), payment);
            return false;
        }
        TownStorage.insert(TownStorage.marketContainers(level, town), goods);
        give(player, payment);
        TownManager.msg(player, "§a卖出 " + amount + " × " + goods.getHoverName().getString()
                + "，得到 " + total + " " + currencyName() + "（单价 " + unit + "）。");
        TownManager.markDirty(level);
        return true;
    }

    public static boolean citizenBuy(CitizenEntity citizen, ServerLevel level, Town town,
                                     String itemId, int count) {
        int amount = Math.max(1, Math.min(8, count));
        if (stock(level, town, itemId) < amount) {
            return false;
        }
        int total = price(level, town, itemId) * amount;
        if (funds(citizen) < total) {
            return false;
        }
        ItemStack goods = TownStorage.extract(TownStorage.marketContainers(level, town), itemId, amount);
        if (goods.isEmpty()) {
            return false;
        }
        ItemStack money = withdrawPayment(citizen, total);
        if (money.isEmpty() || money.getCount() < total) {
            TownStorage.insert(TownStorage.marketContainers(level, town), goods);
            if (!money.isEmpty()) {
                depositToSavings(citizen, money);
            }
            return false;
        }
        TownStorage.insert(TownStorage.marketContainers(level, town), money);
        ItemStack leftover = citizen.addItem(goods);
        if (!leftover.isEmpty()) {
            net.minecraft.world.level.block.Block.popResource(level, citizen.blockPosition(), leftover);
        }
        TownManager.markDirty(level);
        return true;
    }

    /** Merchant restocks market from the warehouse, preserving item identity. */
    public static int restockFromWarehouse(ServerLevel level, Town town, int maxStacks) {
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        List<Container> market = TownStorage.marketContainers(level, town);
        int moved = 0;
        for (String itemId : goods()) {
            int current = TownStorage.count(market, itemId);
            int target = CivitasData.rules().marketTargetStock();
            if (current >= target) {
                continue;
            }
            int need = Math.min(target - current, maxStacks * 16);
            ItemStack stack = TownStorage.extract(warehouse, itemId, need);
            if (stack.isEmpty()) {
                continue;
            }
            int leftover = TownStorage.insert(market, stack);
            if (leftover > 0) {
                TownStorage.insert(warehouse, stack.copyWithCount(leftover));
            }
            moved += stack.getCount() - leftover;
        }
        return moved;
    }

    /** Move market earnings back to the warehouse treasury as real civitas coins. */
    public static int bankMarketCurrency(ServerLevel level, Town town, int max) {
        ItemStack money = TownStorage.extract(TownStorage.marketContainers(level, town), currency(), max);
        if (money.isEmpty()) {
            return 0;
        }
        int leftover = TownStorage.insert(TownStorage.warehouseContainers(level, town), money);
        if (leftover > 0) {
            TownStorage.insert(TownStorage.marketContainers(level, town), money.copyWithCount(leftover));
        }
        return money.getCount() - leftover;
    }

    public static int countIn(Container container, String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static void give(ServerPlayer player, ItemStack stack) {
        if (!player.getInventory().add(stack)) {
            player.drop(stack, false);
        }
    }

    public static String currencyName() {
        ResourceLocation id = ResourceLocation.tryParse(currency());
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        return item == null ? "货币" : new ItemStack(item).getHoverName().getString();
    }

    public static List<String> missingStock(ServerLevel level, Town town) {
        Set<String> missing = new LinkedHashSet<>();
        for (String item : goods()) {
            if (stock(level, town, item) <= 0) {
                missing.add(item);
            }
        }
        return new ArrayList<>(missing);
    }
}
