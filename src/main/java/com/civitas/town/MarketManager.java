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
import net.minecraft.world.entity.player.Player;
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
        var payment = paymentFrom(citizen.inventory(), amount, fromSavings);
        if (payment != null) citizen.addSavings(-fromSavings);
        return payment;
    }

    static Banknotes.Cash paymentFrom(Container inventory, int amount, int fromSavings) {
        int stillNeeded = amount - fromSavings;
        Banknotes.Cash pocket = stillNeeded > 0
                ? Banknotes.take(List.of(inventory), stillNeeded)
                : new Banknotes.Cash(List.of(), List.of());
        if (stillNeeded > 0 && pocket == null) {
            return null;
        }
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
        return priceForStock(itemId, stock(level, town, itemId));
    }

    static int priceForStock(String itemId, int stock) {
        int base = CivitasData.rules().marketGoods().getOrDefault(itemId, 2);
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

    /**
     * The trade request sent by the market screen. A GUI request carries the
     * stock and price the player actually saw, plus one request id. Command
     * requests keep the older single-item form and use the live quote.
     */
    private record Request(String itemId, Integer quotedStock, Integer quotedPrice, String requestId) {
    }

    private record ContainerSnapshot(List<ItemStack> market, List<ItemStack> player) {
        static ContainerSnapshot capture(List<Container> market, Container player) {
            List<ItemStack> marketStacks = new ArrayList<>();
            for (Container container : market) {
                for (int i = 0; i < container.getContainerSize(); i++) {
                    marketStacks.add(container.getItem(i).copy());
                }
            }
            List<ItemStack> playerStacks = new ArrayList<>();
            for (int i = 0; i < player.getContainerSize(); i++) {
                playerStacks.add(player.getItem(i).copy());
            }
            return new ContainerSnapshot(marketStacks, playerStacks);
        }

        void restore(List<Container> market, Container player) {
            int index = 0;
            for (Container container : market) {
                for (int i = 0; i < container.getContainerSize(); i++) {
                    container.setItem(i, this.market.get(index++).copy());
                }
                container.setChanged();
            }
            for (int i = 0; i < player.getContainerSize(); i++) {
                player.setItem(i, this.player.get(i).copy());
            }
            player.setChanged();
        }
    }

    /**
     * A player's real main inventory (36 slots), deliberately excluding armor
     * and offhand slots so a market trade can never consume or fill equipment.
     */
    static final class PlayerMainContainer implements Container {
        private final ServerPlayer player;

        PlayerMainContainer(ServerPlayer player) {
            this.player = player;
        }

        @Override
        public int getContainerSize() {
            return 36;
        }

        @Override
        public boolean isEmpty() {
            for (int i = 0; i < 36; i++) {
                if (!player.getInventory().getItem(i).isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            return slot >= 0 && slot < 36 ? player.getInventory().getItem(slot) : ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItem(int slot, int count) {
            return slot >= 0 && slot < 36 ? player.getInventory().removeItem(slot, count) : ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            return slot >= 0 && slot < 36 ? player.getInventory().removeItemNoUpdate(slot) : ItemStack.EMPTY;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            if (slot >= 0 && slot < 36) {
                player.getInventory().setItem(slot, stack);
            }
        }

        @Override
        public void setChanged() {
            player.getInventory().setChanged();
        }

        @Override
        public boolean stillValid(Player player) {
            return player == this.player && player.isAlive();
        }

        @Override
        public void clearContent() {
            for (int i = 0; i < 36; i++) {
                player.getInventory().setItem(i, ItemStack.EMPTY);
            }
            player.getInventory().setChanged();
        }
    }

    private static Request parseRequest(ServerPlayer player, String raw) {
        if (raw == null || raw.isBlank()) {
            TownManager.msg(player, "§c无效的交易请求。");
            return null;
        }
        String[] parts = raw.split("\\|", -1);
        if (parts.length == 1) {
            return new Request(parts[0].trim(), null, null, null);
        }
        if (parts.length != 4 || parts[0].isBlank() || parts[3].isBlank()) {
            TownManager.msg(player, "§c无效的交易请求。");
            return null;
        }
        try {
            int stock = Integer.parseInt(parts[1]);
            int price = Integer.parseInt(parts[2]);
            if (stock < 0 || price < 1) {
                TownManager.msg(player, "§c无效的交易报价。");
                return null;
            }
            return new Request(parts[0].trim(), stock, price, parts[3].trim());
        } catch (NumberFormatException failure) {
            TownManager.msg(player, "§c无效的交易报价。");
            return null;
        }
    }

    private static BuildingInstance checkedMarket(ServerPlayer player, Town town, String itemId) {
        BuildingInstance market = town.market();
        if (market == null || market.status != BuildingStatus.COMPLETE || !market.isOperational()) {
            TownManager.msg(player, "§c城镇还没有已完工的市场。");
            return null;
        }
        if (!town.isMember(player.getUUID())) {
            TownManager.msg(player, "§c只有城镇成员可以交易市场。");
            return null;
        }
        if (!town.dimension.equals(player.serverLevel().dimension())) {
            TownManager.msg(player, "§c你不在市场所在的维度。");
            return null;
        }
        double distance = player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(market.corePos()));
        if (distance > 24.0D * 24.0D) {
            TownManager.msg(player, "§c离市场太远，请走到市场 24 格内再交易。");
            return null;
        }
        if (!CivitasData.rules().marketGoods().containsKey(itemId)) {
            TownManager.msg(player, "§c市场不出售或收购该物品。");
            return null;
        }
        return market;
    }

    private static boolean validateQuote(ServerPlayer player, Request request, int stock, int price) {
        if (request.quotedStock() != null
                && (request.quotedStock() != stock || request.quotedPrice() != price)) {
            TownManager.msg(player, "§c报价已过期，请查看最新价格后重试。");
            return false;
        }
        return true;
    }

    public static boolean playerBuy(ServerPlayer player, Town town, String itemId, int count) {
        Request request = parseRequest(player, itemId);
        if (request == null) {
            return false;
        }
        itemId = request.itemId();
        ServerLevel level = player.serverLevel();
        BuildingInstance market = checkedMarket(player, town, itemId);
        if (market == null) {
            return false;
        }
        if (town.marketPending != null) {
            TownManager.msg(player, "§c市场有待核对的交易，暂时无法买卖。");
            return false;
        }
        int amount = Math.max(1, Math.min(16, count));
        if (request.requestId() != null && town.hasMarketRequest(request.requestId())) {
            TownManager.msg(player, "§c重复的交易请求，已忽略。");
            return false;
        }
        int available = stock(level, town, itemId);
        int unit = price(level, town, itemId);
        if (!validateQuote(player, request, available, unit)) {
            return false;
        }
        if (available < amount) {
            TownManager.msg(player, "§c市场库存不足：只剩 " + available + " 个。");
            return false;
        }
        int total = unit * amount;
        Container main = new PlayerMainContainer(player);
        int paid = Banknotes.valueIn(List.of(main));
        if (paid < total) {
            TownManager.msg(player, "§c需要 " + total + " 元，你只有 " + paid + " 元。");
            return false;
        }
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        if (itemId.equals("minecraft:wheat")) {
            return WheatTrade.execute(player, town, marketContainers, main, request.requestId(),
                    true, amount, available, unit);
        }
        ContainerSnapshot snapshot = ContainerSnapshot.capture(marketContainers, main);
        ItemStack goods = TownStorage.extract(marketContainers, itemId, amount);
        if (goods.isEmpty() || goods.getCount() != amount) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c市场货物刚刚被买走了，交易取消。");
            return false;
        }
        Banknotes.Cash money = Banknotes.take(List.of(main), total);
        if (money == null) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c钞票不足，交易取消。");
            return false;
        }
        if (!Banknotes.put(marketContainers, money.paid()).isEmpty()) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c市场容器已满，无法收下货款，交易取消。");
            return false;
        }
        if (TownStorage.insert(List.of(main), goods.copy()) > 0) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c背包已满，无法装下商品，交易取消。");
            return false;
        }
        if (!Banknotes.put(List.of(main), money.looseChange()).isEmpty()) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c背包已满，无法找零，交易取消。");
            return false;
        }
        String goodsName = goods.getHoverName().getString();
        if (request.requestId() != null) {
            town.rememberMarketRequest(request.requestId());
        }
        TownManager.msg(player, "§a买入 " + goods.getCount() + " × " + goodsName
                + "，花费 " + total + " 元（单价 " + unit + " 元）。");
        TownManager.markDirty(level);
        return true;
    }

    public static boolean playerSell(ServerPlayer player, Town town, String itemId, int count) {
        Request request = parseRequest(player, itemId);
        if (request == null) {
            return false;
        }
        itemId = request.itemId();
        ServerLevel level = player.serverLevel();
        BuildingInstance market = checkedMarket(player, town, itemId);
        if (market == null) {
            return false;
        }
        if (town.marketPending != null) {
            TownManager.msg(player, "§c市场有待核对的交易，暂时无法买卖。");
            return false;
        }
        int amount = Math.max(1, Math.min(16, count));
        if (request.requestId() != null && town.hasMarketRequest(request.requestId())) {
            TownManager.msg(player, "§c重复的交易请求，已忽略。");
            return false;
        }
        int available = stock(level, town, itemId);
        int unit = price(level, town, itemId);
        if (!validateQuote(player, request, available, unit)) {
            return false;
        }
        Container main = new PlayerMainContainer(player);
        int owned = TownStorage.count(List.of(main), itemId);
        String goodsName = itemName(itemId);
        if (owned < amount) {
            TownManager.msg(player, "§c你背包里没有足够的 " + goodsName + "（需要 " + amount + "，现有 " + owned + "）。");
            return false;
        }
        int total = unit * amount;
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        int marketMoney = Banknotes.unreservedValueIn(marketContainers);
        if (marketMoney < total) {
            TownManager.msg(player, "§c市场没有足够的钞票支付货款（需要 " + total + " 元，市场只有 " + marketMoney + " 元）。");
            return false;
        }
        if (itemId.equals("minecraft:wheat")) {
            return WheatTrade.execute(player, town, marketContainers, main, request.requestId(),
                    false, amount, available, unit);
        }
        ContainerSnapshot snapshot = ContainerSnapshot.capture(marketContainers, main);
        Banknotes.Cash payment = Banknotes.take(marketContainers, total);
        if (payment == null) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c市场没有足够的可用钞票支付货款，交易取消。");
            return false;
        }
        if (!Banknotes.put(marketContainers, payment.looseChange()).isEmpty()) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c市场容器已满，无法找零，交易取消。");
            return false;
        }
        ItemStack goods = TownStorage.extract(List.of(main), itemId, amount);
        if (goods.isEmpty() || goods.getCount() != amount) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c背包里的货物不足，交易取消。");
            return false;
        }
        if (TownStorage.insert(marketContainers, goods.copy()) > 0) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c市场容器已满，无法收下货物，交易取消。");
            return false;
        }
        if (!Banknotes.put(List.of(main), payment.paid()).isEmpty()) {
            snapshot.restore(marketContainers, main);
            TownManager.msg(player, "§c背包已满，无法收下货款，交易取消。");
            return false;
        }
        int rate = Math.max(0, Math.min(30, town.marketTaxPercent));
        int tax = rate == 0 ? 0 : Math.max(1, (total * rate + 99) / 100);
        if (tax > 0) {
            Banknotes.Cash taxCash = Banknotes.take(List.of(main), tax);
            if (taxCash == null || !Banknotes.put(List.of(main), taxCash.looseChange()).isEmpty()) {
                snapshot.restore(marketContainers, main);
                TownManager.msg(player, "§c无法完成税款结算，交易取消。");
                return false;
            }
            town.creditTreasury(tax);
        }
        if (request.requestId() != null) {
            town.rememberMarketRequest(request.requestId());
        }
        TownManager.msg(player, "§a卖出 " + amount + " × " + goods.getHoverName().getString()
                + "，净得 " + (total - tax) + " 元（税 " + tax + " 元，税率 "
                + town.marketTaxPercent + "%，财政余额 " + town.treasuryYuan + " 元）。");
        TownManager.markDirty(level);
        return true;
    }

    private static String itemName(String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        return item == null || item == net.minecraft.world.item.Items.AIR
                ? itemId : new ItemStack(item).getHoverName().getString();
    }

    public static boolean citizenBuy(CitizenEntity citizen, ServerLevel level, Town town,
                                     String itemId, int count) {
        if (town != null && town.marketPending != null) return false;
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
        // Abstract payment: savings → town treasury. No physical notes moved into market chests.
        if (citizen.savings() < total) {
            TownStorage.insert(TownStorage.marketContainers(level, town), goods);
            return false;
        }
        citizen.addSavings(-total);
        town.creditTreasury(total);
        ItemStack leftover = citizen.addItem(goods);
        if (!leftover.isEmpty()) {
            net.minecraft.world.level.block.Block.popResource(level, citizen.blockPosition(), leftover);
        }
        TownManager.markDirty(level);
        return true;
    }

    /**
     * One atomic NEW-economy purchase for an employed citizen: pay the live
     * price into the market's real containers, take one real edible item from
     * market stock, and consume it from the citizen's backpack. Either the
     * whole purchase and meal commit, or market containers, backpack and
     * savings are restored exactly. A persisted request id makes a replayed
     * purchase a no-op, including after a restart.
     */
    public static boolean citizenBuyAndConsume(CitizenEntity citizen, ServerLevel level, Town town,
                                               String itemId, String requestId) {
        if (town != null && town.marketPending != null) return false;
        if (citizen == null || level == null || town == null || itemId == null || itemId.isBlank()) {
            return false;
        }
        BuildingInstance market = town.market();
        if (market == null || !market.isOperational() || market.status != BuildingStatus.COMPLETE) {
            return false;
        }
        if (!town.dimension.equals(level.dimension())) {
            return false;
        }
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null || item == net.minecraft.world.item.Items.AIR
                || !CivitasData.rules().marketGoods().containsKey(itemId)
                || !com.civitas.entity.CitizenBlocks.edible(new ItemStack(item))) {
            return false;
        }
        if (requestId == null || requestId.isBlank() || town.hasMarketRequest(requestId)) {
            return false;
        }
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        if (marketContainers.isEmpty() || stock(level, town, itemId) < 1) {
            return false;
        }
        int unit = price(level, town, itemId);
        if (unit <= 0 || funds(citizen) < unit) {
            return false;
        }
        if (itemId.equals("minecraft:bread")) {
            return BreadMeal.buy(level, town, citizen, marketContainers, unit, requestId);
        }
        ContainerSnapshot snapshot = ContainerSnapshot.capture(marketContainers, citizen.inventory());
        int oldSavings = citizen.savings();
        int oldHunger = citizen.hunger();
        int oldSatisfaction = citizen.satisfaction();
        boolean committed = false;
        try {
            ItemStack goods = TownStorage.extract(marketContainers, itemId, 1);
            if (goods.isEmpty() || goods.getCount() != 1) {
                return false;
            }
            Banknotes.Cash money = withdrawPayment(citizen, unit);
            if (money == null || money.paidYuan() != unit) {
                return false;
            }
            if (!Banknotes.put(marketContainers, money.paid()).isEmpty()) {
                return false;
            }
            if (TownStorage.insertIntoInventory(citizen.inventory(), goods.copy()) != 0) {
                return false;
            }
            if (!Banknotes.put(List.of(citizen.inventory()), money.looseChange()).isEmpty()) {
                return false;
            }
            ItemStack eaten = citizen.removeItem(itemId, 1);
            if (eaten.isEmpty() || eaten.getCount() != 1) {
                return false;
            }
            citizen.setHunger(Math.min(100, citizen.hunger() + 45));
            citizen.adjustSatisfaction(3);
            citizen.setActivity("在市场买并吃掉 " + eaten.getHoverName().getString());
            CitizenRecord record = town.citizens.get(citizen.getUUID());
            if (record != null) {
                // Entity and record are both authoritative at different times:
                // syncCitizen restores a higher record balance into the entity,
                // so the spent amount must be mirrored immediately.
                record.savings = citizen.savings();
                record.hunger = citizen.hunger();
                record.activity = citizen.activity();
            }
            town.rememberMarketRequest(requestId);
            TownManager.markDirty(level);
            committed = true;
            return true;
        } finally {
            if (!committed) {
                snapshot.restore(marketContainers, citizen.inventory());
                citizen.setSavings(oldSavings);
                citizen.setHunger(oldHunger);
                citizen.setSatisfaction(oldSatisfaction);
            }
        }
    }

    /** Merchant restocks market from the warehouse, preserving item identity. */
    public static int restockFromWarehouse(ServerLevel level, Town town, int maxStacks) {
        if (town != null && town.marketPending != null) return 0;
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
        if (town != null && town.marketPending != null) return 0;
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
            if (!stack.isEmpty() && stack.is(item) && !TownStorage.isReserved(stack)) {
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
