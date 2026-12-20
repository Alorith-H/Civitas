package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.entity.CitizenEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** One binding bread order. The citizen's first inventory image includes the
 * purchased loaf until the second step consumes it. Recovery assigns absolute
 * values so even a second interruption cannot apply the hunger delta twice. */
public final class BreadMeal {
    private static final String ITEM = "minecraft:bread";
    private static Consumer<String> checkpoint;

    private BreadMeal() {}

    public static void setTestHook(Consumer<String> hook) {
        checkpoint = hook;
    }

    static boolean pending(Town town) {
        return town.marketPending != null && town.marketPending.contains("meal");
    }

    public static boolean locked(Town town, UUID id) {
        return pending(town) && (!town.marketPending.hasUUID("worker")
                || town.marketPending.getUUID("worker").equals(id));
    }

    private record Plan(CompoundTag tag, List<Container> paid, List<Container> eaten,
                        int balance, int hunger, int satisfaction) {}

    private static List<Container> inventories(CitizenEntity worker, List<Container> boxes) {
        List<Container> live = new ArrayList<>(boxes);
        live.addFirst(worker.inventory());
        return live;
    }

    private static Plan plan(ServerLevel level, Town town, CitizenEntity worker, List<Container> live,
                             ListTag before, String key, int price, int savings, int hunger, int satisfaction) {
        if (key.isBlank() || key.length() > 256 || savings < 0 || hunger < 0 || hunger > 100
                || satisfaction < 0 || satisfaction > 100 || price <= 0) return null;
        var paid = MarketImages.decode(level, before, live);
        var market = paid.subList(1, paid.size());
        var pocket = List.of(paid.getFirst());
        int stock = TownStorage.count(market, ITEM);
        if (stock < 1 || price != MarketManager.priceForStock(ITEM, stock)) return null;
        ItemStack loaf = TownStorage.extract(market, ITEM, 1);
        if (loaf.getCount() != 1) return null;
        int debit = Math.min(price, savings);
        var money = MarketManager.paymentFrom(paid.getFirst(), price, debit);
        if (money == null || money.paidYuan() != price || !Banknotes.put(market, money.paid()).isEmpty()
                || TownStorage.insertIntoInventory(pocket.getFirst(), loaf) != 0
                || !Banknotes.put(pocket, money.looseChange()).isEmpty()) return null;
        ListTag delivered = MarketImages.images(level, paid);
        var eaten = MarketImages.decode(level, delivered, live);
        if (TownStorage.extract(List.of(eaten.getFirst()), ITEM, 1).getCount() != 1) return null;

        CompoundTag tag = new CompoundTag();
        tag.putInt("meal", 1);
        tag.putUUID("worker", worker.getUUID());
        tag.putUUID("town", town.id);
        tag.putUUID("market", town.market().id);
        tag.putString("dimension", level.dimension().location().toString());
        tag.putString("request", key);
        tag.putString("item", ITEM);
        tag.putInt("stock", stock);
        tag.putInt("price", price);
        tag.putInt("savings", savings);
        tag.putInt("hunger", hunger);
        tag.putInt("satisfaction", satisfaction);
        MarketImages.addLayout(tag, live.subList(1, live.size()));
        tag.put("before", before);
        tag.put("paid", delivered);
        tag.put("eaten", MarketImages.images(level, eaten));
        return new Plan(tag, paid, eaten, savings - debit, Math.min(100, hunger + 45),
                Math.min(100, satisfaction + 3));
    }

    static boolean buy(ServerLevel level, Town town, CitizenEntity worker, List<Container> boxes,
                       int price, String key) {
        CitizenRecord record = town.citizens.get(worker.getUUID());
        if (record == null || !town.id.equals(worker.townId()) || !worker.isAlive()
                || record.savings > worker.savings()) return false;
        var live = inventories(worker, boxes);
        Plan plan = plan(level, town, worker, live, MarketImages.images(level, live), key,
                price, worker.savings(), worker.hunger(), worker.satisfaction());
        if (plan == null) return false;
        record.hunger = worker.hunger();
        record.savings = worker.savings();
        town.marketPending = plan.tag;
        MarketImages.flush(level);
        apply(live, plan.paid);
        worker.setSavings(plan.balance);
        if (checkpoint != null) checkpoint.accept("paid");
        finish(level, town, worker, record, live, plan, true);
        return true;
    }

    private static void apply(List<Container> live, List<Container> expected) {
        for (int i = 0; i < live.size(); i++) {
            Container dst = live.get(i);
            for (int j = 0; j < dst.getContainerSize(); j++) {
                ItemStack target = expected.get(i).getItem(j);
                if (!ItemStack.matches(dst.getItem(j), target)) {
                    dst.setItem(j, target.copy());
                    dst.setChanged();
                }
            }
        }
    }

    private static void finish(ServerLevel level, Town town, CitizenEntity worker, CitizenRecord record,
                               List<Container> live, Plan plan, boolean fresh) {
        apply(live, plan.eaten);
        worker.setSavings(plan.balance);
        worker.setHunger(plan.hunger);
        worker.setSatisfaction(plan.satisfaction);
        worker.setActivity("在市场买并吃掉 " + net.minecraft.world.item.Items.BREAD.getDescription().getString());
        if (!MarketImages.images(level, live).equals(plan.tag.get("eaten"))) {
            throw new IllegalStateException("bread inventory mismatch");
        }
        if (fresh && checkpoint != null) checkpoint.accept("eaten");
        record.savings = plan.balance;
        record.hunger = plan.hunger;
        record.satisfaction = plan.satisfaction;
        record.activity = worker.activity();
        String key = plan.tag.getString("request");
        town.mealReceipts.add(key);
        town.rememberMarketRequest(key);
        MarketImages.flush(level);
        town.marketPending = null;
        TownSavedData.saveNow(level.getServer());
    }

    static void recover(MinecraftServer server, Town town, CompoundTag tag) {
        ServerLevel level = server.getLevel(town.dimension);
        if (level == null || !tag.hasUUID("worker") || town.market() == null || !town.market().isOperational()) return;
        UUID id = tag.getUUID("worker");
        CitizenRecord record = town.citizens.get(id);
        if (record == null || !(level.getEntity(id) instanceof CitizenEntity worker)
                || !worker.isAlive() || !town.id.equals(worker.townId())) return;
        var live = inventories(worker, TownStorage.marketContainers(level, town));
        if (live.size() != tag.getList("layout", 10).size() + 1) return;
        ListTag before = tag.getList("before", 9);
        int oldBalance = tag.getInt("savings");
        int oldHunger = tag.getInt("hunger");
        int oldMood = tag.getInt("satisfaction");
        String key = tag.getString("request");
        Plan plan = plan(level, town, worker, live, before, key, tag.getInt("price"), oldBalance, oldHunger, oldMood);
        if (plan == null || !plan.tag.equals(tag)) return;

        // The entity and each block entity can be saved at different times.
        // Inside one entity, require a complete image from one known phase.
        ListTag actual = MarketImages.images(level, live);
        ListTag paid = tag.getList("paid", 9);
        ListTag eaten = tag.getList("eaten", 9);
        boolean initial = actual.get(0).equals(before.get(0)) && worker.savings() == oldBalance
                && worker.hunger() == oldHunger && worker.satisfaction() == oldMood;
        boolean carrying = actual.get(0).equals(paid.get(0)) && worker.savings() == plan.balance
                && worker.hunger() == oldHunger && worker.satisfaction() == oldMood;
        boolean consumed = actual.get(0).equals(eaten.get(0)) && worker.savings() == plan.balance
                && worker.hunger() == plan.hunger && worker.satisfaction() == plan.satisfaction;
        boolean committed = town.mealReceipts.contains(key);
        boolean valid = (initial || carrying || consumed)
                && record.savings == (committed ? plan.balance : oldBalance)
                && record.hunger == (committed ? plan.hunger : oldHunger)
                && town.hasMarketRequest(key) == committed;
        for (int i = 1; i < live.size(); i++) {
            valid &= actual.get(i).equals(before.get(i)) || actual.get(i).equals(eaten.get(i));
        }
        if (!valid) {
            tag.putBoolean("conflict", true);
            TownSavedData.saveNow(server);
            Civitas.LOGGER.warn("Blocked conflicting bread order {}", key);
            return;
        }
        Civitas.LOGGER.info("Recovering bread order {} carrying={} consumed={} committed={}", key, carrying, consumed, committed);
        finish(level, town, worker, record, live, plan, false);
    }
}
