package com.civitas;

import com.civitas.entity.CitizenEntity;
import com.civitas.town.BakeryProduction;
import com.civitas.town.Banknotes;
import com.civitas.town.BreadMeal;
import com.civitas.town.BuildingInstance;
import com.civitas.town.CitizenMigration;
import com.civitas.town.MarketManager;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;

/** Observe a mature field and two initially empty, operational shops. No inventory or needs writes. */
final class NaturalMealSmoke {
    private static final String BREAD = BakeryProduction.BREAD, WHEAT = BakeryProduction.WHEAT;
    private static final Path RECEIPT = Path.of("natural-meal.txt");
    private final Map<UUID, CitizenEntity> residents = new LinkedHashMap<>();
    private final Map<UUID, String> orders = new LinkedHashMap<>();
    private final Map<UUID, Integer> beforeHunger = new LinkedHashMap<>();
    private final Map<UUID, Integer> balances = new LinkedHashMap<>();
    private BuildingInstance bakery;
    private CitizenEntity carrier;
    private int ledger, cash, lastGrain, lastCargo, lastInput, baked, lastShelf;
    private boolean picked, supplied, inTransit, offered;
    private String saved;

    void begin(ServerLevel level, Town town, String resume) throws IOException {
        bakery = town.firstCompletedKind("bakery");
        check(BakeryProduction.isEnabled(level, bakery) && town.market() != null, "operational shops");
        check(town.citizenCount() == 3 && town.foundingGrant == 500000, "founders");
        for (var record : town.aliveCitizens()) {
            CitizenEntity citizen = (CitizenEntity) level.getEntity(record.entityId);
            check(citizen != null && citizen.savings() > 0 && citizen.savings() == record.savings, "resident");
            residents.put(record.entityId, citizen);
            balances.put(record.entityId, record.savings);
            beforeHunger.put(record.entityId, citizen.hunger());
            if ("civitas:hauler".equals(record.jobId)) carrier = citizen;
        }
        check(carrier != null, "hauler");
        cash = cash(level, town);
        ledger = CitizenMigration.moneyLedger(town) + cash;
        if (resume != null) {
            var lines = Files.readAllLines(RECEIPT);
            check(lines.size() == 5 && lines.getFirst().equals(resume), "wrong world");
            saved = lines.get(1);
            for (String line : lines.subList(2, 5)) {
                var pair = line.split(" ");
                orders.put(UUID.fromString(pair[0]), pair[1]);
            }
            verifyRestart(level, town);
            return;
        }
        check(TownManager.foodCount(level, town) == 0 && cash == 0 && input(level) == 0 && output(level) == 0,
                "preloaded food or cash");
        check(residents.values().stream().allMatch(c -> c.hunger() == 80 && c.inventory().isEmpty()), "initial state");
        // Inspect the existing transaction boundary. Never alter its state.
        BreadMeal.setTestHook(stage -> {
            if (!"paid".equals(stage)) return;
            var tag = town.marketPending;
            UUID id = tag.getUUID("worker");
            var buyer = residents.get(id);
            int price = tag.getInt("price");
            String key = tag.getString("request");
            check(buyer != null && key.startsWith("npc-food-" + id + "-") && key.endsWith("-" + BREAD)
                    && price > 0 && tag.getInt("hunger") < 30 && tag.getInt("hunger") == buyer.hunger()
                    && tag.getInt("savings") == balances.get(id) && buyer.savings() == balances.get(id) - price
                    && cash(level, town) == cash + price && buyer.countItem(BREAD) == 1
                    && orders.putIfAbsent(id, key) == null, "payment " + key);
            cash += price;
            balances.put(id, buyer.savings());
            Civitas.LOGGER.info("NATURAL paid {} price={} hunger={} cash={}", id, price, buyer.hunger(), cash);
        });
    }

    String tick(ServerLevel level, Town town, int tick, String run, String resume) throws IOException {
        check(town.foundingGrant == 500000 && town.treasuryYuan + town.wageExpense == town.foundingGrant
                && ledger == CitizenMigration.moneyLedger(town) + cash(level, town) && town.citizenCount() == 3
                && cash == cash(level, town) && town.marketPending == null, "money ledger");
        if (resume != null) {
            verifyRestart(level, town);
            if (tick < 800) return null;
            for (var entry : residents.entrySet()) {
                int delta = beforeHunger.get(entry.getKey()) - entry.getValue().hunger();
                check(delta == 3 || delta == 4, "hunger did not continue across reload " + delta);
            }
            return "PASS NATURAL-MEAL RESTART " + resume + " meal orders=3 cash=" + cash + " tick=" + tick;
        }
        int stock = TownStorage.countWarehouse(level, town, WHEAT);
        int grain = carrier.countItem(WHEAT), loaf = carrier.countItem(BREAD);
        int input = input(level), output = output(level), shelf = MarketManager.stock(level, town, BREAD);
        if (!picked && lastGrain - stock == 3 && grain - lastCargo == 3) {
            picked = true;
            Civitas.LOGGER.info("NATURAL warehouse {}->{} cargo={}", lastGrain, stock, grain);
        }
        if (picked && input == 3) supplied = true;
        if (supplied && lastInput == 3 && input == 0) baked++;
        if (baked > 0 && loaf == 1) inTransit = true;
        if (inTransit && shelf > lastShelf) offered = true;
        check(baked == output + loaf + shelf + orders.size(), "bread " + baked + " != "
                + output + "+" + loaf + "+" + shelf + "+" + orders.size());
        for (var entry : residents.entrySet()) {
            var id = entry.getKey();
            var c = entry.getValue();
            int previous = beforeHunger.put(id, c.hunger());
            int delta = c.hunger() - previous;
            check(c.hunger() == town.citizens.get(id).hunger && c.savings() == balances.get(id)
                    && (delta == 0 || delta == -1
                    || (delta == 44 || delta == 45) && orders.containsKey(id) && town.hasMarketRequest(orders.get(id))
                    && c.hunger() > 30 && c.countItem(BREAD) == 0), "needs or payment " + id + " delta=" + delta);
        }
        if (tick % 500 == 0) Civitas.LOGGER.info("NATURAL tick={} warehouse={} cargo={} input={} output={} bread={} shelf={} paid={} hunger={} carrier={} {}",
                tick, stock, grain, input, output, loaf, shelf, cash, beforeHunger.values(), carrier.blockPosition(), carrier.activity());
        lastGrain = stock;
        lastCargo = grain;
        lastInput = input;
        lastShelf = shelf;
        if (tick > 17500) throw new AssertionError("natural meal timeout");
        if (orders.size() < 3) return null;
        check(offered && tick >= 10200 && baked >= 3, "premature sale");
        BreadMeal.setTestHook(null);
        saved = balance(town);
        verifyRestart(level, town);
        List<String> lines = new ArrayList<>(List.of(run, saved));
        orders.forEach((id, key) -> lines.add(id + " " + key));
        Files.write(RECEIPT, lines);
        return "PASS NATURAL-MEAL STOP restart fixture ready " + run + " meal baked=" + baked + " orders=3 cash="
                + cash + " hunger=" + beforeHunger.values() + " tick=" + tick;
    }

    private void verifyRestart(ServerLevel level, Town town) {
        check(orders.size() == 3 && saved.equals(balance(town)) && cash(level, town) == cash, "duplicate payment");
        for (var entry : residents.entrySet()) {
            var c = entry.getValue();
            check(orders.containsKey(entry.getKey()) && town.hasMarketRequest(orders.get(entry.getKey()))
                    && c.hunger() > 30 && c.savings() == town.citizens.get(entry.getKey()).savings, "lost meal");
        }
    }

    private String balance(Town town) {
        return town.id + " " + town.market().id + " " + bakery.id + " " + cash + " "
                + residents.values().stream().map(c -> c.getUUID() + "=" + c.savings()).sorted().toList();
    }

    private static int cash(ServerLevel level, Town town) {
        return Banknotes.valueIn(TownStorage.marketContainers(level, town));
    }

    private int input(ServerLevel level) {
        Container box = TownStorage.containerAt(level, BakeryProduction.inputPos(bakery));
        return TownStorage.count(List.of(box), WHEAT);
    }

    private int output(ServerLevel level) {
        Container box = TownStorage.containerAt(level, BakeryProduction.outputPos(bakery));
        return TownStorage.count(List.of(box), BREAD);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
