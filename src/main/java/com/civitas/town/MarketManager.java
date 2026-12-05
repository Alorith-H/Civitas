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

/** A real item market: barrels hold goods and yuan notes, prices float with stock. */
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

    /** Personal savings plus the face value of notes still in the backpack. */
    public static int funds(CitizenEntity citizen) {
        return Math.max(0, citizen.savings()) + Banknotes.valueIn(List.of(citizen.inventory()));
    }

    /**
     * Pay {@code amount} yuan. Savings are spent first and turned back into notes.
     * Pocket notes make up the rest. The returned notes are what must be placed
     * into the market; loose change that did not fit the backpack is included in
     * the cash record so the caller can drop it instead of deleting yuan.
     */
    public static Banknotes.Cash withdrawPayment(CitizenEntity citizen, int amount) {
        if (amount <= 0) {
            return null;
        }
        int fromSavings = Math.min(amount, Math.max(0, citizen.savings()));
        int stillNeeded = amount - fromSavings;
        Banknotes.Cash pocket = stillNeeded > 0
                ? Banknotes.take(List.of(citizen.inventory()), stillNeeded)
                : new Banknotes.Cash(List.of(), List.of());
        if (stillNeeded > 0 && pocket == null) {
            return null;
        }
        citizen.addSavings(-fromSavings);
        List<ItemStack> paid = new ArrayList<>();
        paid.addAll(Banknotes.compose(fromSavings));
        if (pocket != null) {
            paid.addAll(pocket.paid());
        }
        List<ItemStack> loose = pocket == null ? List.of() : pocket.looseChange();
        return new Banknotes.Cash(paid, loose);
    }

    /** Credit savings with the face value of notes, then clear those stacks. */
    public static void depositToSavings(CitizenEntity citizen, ItemStack notes) {
        if (notes == null || notes.isEmpty()) {
            return;
        }
        citizen.addSavings(Banknotes.valueOf(notes));
        notes.setCount(0);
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
        int paid = Banknotes.valueIn(List.of(player.getInventory()));
        if (paid < total) {
            TownManager.msg(player, "§c需要 " + total + " 元，你只有 " + paid + " 元。");
            return false;
        }
        ItemStack goods = TownStorage.extract(TownStorage.marketContainers(level, town), itemId, amount);
        if (goods.isEmpty()) {
            TownManager.msg(player, "§c市场货物刚刚被买走了。");
            return false;
        }
        Banknotes.Cash money = Banknotes.take(List.of(player.getInventory()), total);
        if (money == null) {
            TownStorage.insert(TownStorage.marketContainers(level, town), goods);
            TownManager.msg(player, "§c钞票不足，交易取消。");
            return false;
        }
        List<ItemStack> unfitted = Banknotes.put(TownStorage.marketContainers(level, town), money.paid());
        giveAll(player, unfitted);
        giveAll(player, money.looseChange());
        String goodsName = goods.getHoverName().getString();
        give(player, goods.copy());
        TownManager.msg(player, "§a买入 " + goods.getCount() + " × " + goodsName
                + "，花费 " + total + " 元（单价 " + unit + "）。");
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
        Banknotes.Cash payment = Banknotes.take(TownStorage.marketContainers(level, town), total);
        if (payment == null) {
            TownManager.msg(player, "§c市场没有足够的钞票支付货款。");
            return false;
        }
        ItemStack goods = TownStorage.extract(List.of(player.getInventory()), itemId, amount);
        if (goods.isEmpty()) {
            Banknotes.put(TownStorage.marketContainers(level, town), payment.paid());
            Banknotes.put(TownStorage.marketContainers(level, town), payment.looseChange());
            return false;
        }
        TownStorage.insert(TownStorage.marketContainers(level, town), goods);
        giveAll(player, payment.paid());
        Banknotes.put(TownStorage.marketContainers(level, town), payment.looseChange());
        TownManager.msg(player, "§a卖出 " + amount + " × " + goods.getHoverName().getString()
                + "，得到 " + total + " 元（单价 " + unit + "）。");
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
        Banknotes.Cash money = withdrawPayment(citizen, total);
        if (money == null || money.paidYuan() < total) {
            TownStorage.insert(TownStorage.marketContainers(level, town), goods);
            if (money != null) {
                for (ItemStack stack : money.paid()) {
                    depositToSavings(citizen, stack);
                }
            }
            return false;
        }
        List<ItemStack> unfitted = Banknotes.put(TownStorage.marketContainers(level, town), money.paid());
        for (ItemStack stack : unfitted) {
            ItemStack back = citizen.addItem(stack);
            if (!back.isEmpty()) {
                net.minecraft.world.level.block.Block.popResource(level, citizen.blockPosition(), back);
            }
        }
        for (ItemStack stack : money.looseChange()) {
            ItemStack back = citizen.addItem(stack);
            if (!back.isEmpty()) {
                net.minecraft.world.level.block.Block.popResource(level, citizen.blockPosition(), back);
            }
        }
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

    /** Move market notes back to the warehouse treasury. Returns yuan moved. */
    public static int bankMarketCurrency(ServerLevel level, Town town, int maxStacks) {
        return Banknotes.moveStacks(TownStorage.marketContainers(level, town),
                TownStorage.warehouseContainers(level, town), maxStacks);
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
        return "元";
    }

    private static void giveAll(ServerPlayer player, List<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            give(player, stack.copy());
        }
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
