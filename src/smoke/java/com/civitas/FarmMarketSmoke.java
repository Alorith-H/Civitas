package com.civitas;

import com.civitas.entity.CitizenEntity;
import com.civitas.town.BakeryProduction;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.MarketManager;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;

/** Real grain and savings from a completed growth copy. The shops and hunger are test conditions. */
final class FarmMarketSmoke {
    @FunctionalInterface
    interface Place {
        BuildingInstance build(ServerLevel level, Town town, String kind, int x, int z);
    }

    private static final String WHEAT = BakeryProduction.WHEAT;
    private static final String BREAD = BakeryProduction.BREAD;
    private static final Path RECEIPT = Path.of("farm-meal.txt");
    private final String run = System.getProperty("civitas.smoke");
    private final String stop = System.getProperty("civitas.mealStop");
    private CitizenEntity customer, carrier;
    private BuildingInstance bakery, market;
    private Place place;
    private int funds, cash, price, previousStock, previousCargo;
    private boolean picked, supplied, baked, transported, offered;
    private String purchase;

    boolean restarting() {
        return stop != null;
    }

    void setup(ServerLevel level, Town town, Place place, Consumer<String> log) throws IOException {
        setup(level, town, place, log, null);
    }

    private BuildingInstance fresh;

    void setup(ServerLevel level, Town town, Place place, Consumer<String> log, BuildingInstance fresh) throws IOException {
        this.fresh = fresh;
        this.place = place;
        for (var record : town.aliveCitizens()) {
            if (!(level.getEntity(record.entityId) instanceof CitizenEntity e)) continue;
            if ("civitas:builder".equals(record.jobId)) customer = e;
            if ("civitas:hauler".equals(record.jobId)) carrier = e;
        }
        check(customer != null && carrier != null, "missing farm crew");
        previousStock = TownStorage.count(TownStorage.warehouseContainers(level, town), WHEAT);
        previousCargo = carrier.countItem(WHEAT);
        if (restarting()) {
            bakery = town.firstCompletedKind("bakery");
            market = town.market();
            check(bakery != null && market != null && BakeryProduction.isEnabled(level, bakery), "shops not restored");
            var saved = Files.readAllLines(RECEIPT);
            check(saved.size() == 3 && saved.getFirst().equals(stop), "wrong sale marker");
            purchase = saved.get(1);
            check(saved.get(2).equals(balance(level, town)), "changed accounts or workers on restart");
            verifyPaid(town);
            log.accept("MEAL restored " + saved.get(2));
            return;
        }
        check(town.market() == null && town.firstCompletedKind("bakery") == null, "unexpected shops");
        check((fresh == null ? previousStock >= 56 : previousStock == 0 && previousCargo == 0) && customer.countItem(BREAD) == 0 && carrier.countItem(BREAD) == 0,
                "expected unprocessed harvest");
        funds = MarketManager.funds(customer);
        check(funds > 0, "customer has no existing funds");
        bakery = place.build(level, town, "bakery", town.center.getX() - 19, town.center.getZ() - 36);
        check(BakeryProduction.isEnabled(level, bakery), "bakery station offline");
        check(input(level) == 0 && output(level) == 0, "preloaded bakery");
        log.accept("MEAL fixture added bakery, no market, grain=" + previousStock + " savings=" + funds);
    }

    String tick(ServerLevel level, Town town, int tick, Consumer<String> log) throws IOException {
        if (restarting()) {
            if (tick < 620) return null;
            verifyPaid(town);
            check(Files.readAllLines(RECEIPT).get(2).equals(balance(level, town)), "sale charged twice");
            return "PASS FARM-MARKET RESTART ticks=600 " + balance(level, town);
        }
        int stock = TownStorage.count(TownStorage.warehouseContainers(level, town), WHEAT);
        int cargo = carrier.countItem(WHEAT);
        int input = input(level), output = output(level), loaf = carrier.countItem(BREAD);
        if (market == null) {
            check(stock >= previousStock && input == 0 && output == 0 && loaf == 0, "production without a market");
            if (tick >= 120) {
                market = place.build(level, town, "market", town.center.getX() + 7, town.center.getZ() - 36);
                TownStorage.ensureContainers(level, town, market);
                var boxes = TownStorage.marketContainers(level, town);
                check(!boxes.isEmpty() && TownStorage.count(boxes, BREAD) == 0, "market initial stock");
                cash = Banknotes.valueIn(boxes);
                log.accept("MEAL no-market control passed, empty market opened, cash=" + cash);
            }
        } else {
            if (!picked && previousStock - stock == 3 && cargo - previousCargo == 3) {
                if (fresh != null) {
                    int pending = TownStorage.count(TownStorage.containersOf(level, fresh), WHEAT);
                    check(pending > 0, "first batch did not precede farm backlog");
                    log.accept("CHAIN priority while farm holds " + pending);
                }
                picked = true;
                log.accept("MEAL warehouse " + previousStock + "->" + stock + " carrier=" + cargo);
            }
            if (picked && !supplied && input == 3) {
                supplied = true;
                log.accept("MEAL input=3 cargo=" + cargo);
            }
            if (supplied && !baked && input == 0 && output + loaf == 1) {
                baked = true;
                log.accept("MEAL baked one loaf");
            }
            if (baked && loaf == 1) transported = true;
            int onSale = MarketManager.stock(level, town, BREAD);
            if (!offered && onSale > 0) {
                check(picked && supplied && baked && transported && onSale == 1 && loaf == 0,
                        "unverified movement of bread");
                price = MarketManager.price(level, town, BREAD);
                check(price > 0 && funds >= price && MarketManager.funds(customer) == funds, "funds before sale");
                offered = true;
                customer.setHunger(15);
                town.citizens.get(customer.getUUID()).hunger = 15;
                log.accept("MEAL one loaf for sale price=" + price + " customer hunger set to 15");
            }
            if (offered && MarketManager.funds(customer) < funds) {
                check(funds - MarketManager.funds(customer) == price, "wrong debit");
                check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) - cash == price, "wrong credit");
                check(customer.hunger() >= 59 && customer.countItem(BREAD) == 0 && onSale == 0, "unconsumed loaf");
                String prefix = "npc-food-" + customer.getStringUUID() + "-";
                purchase = town.marketRequests.stream().filter(key -> key.startsWith(prefix) && key.endsWith("-" + BREAD))
                        .findFirst().orElseThrow(() -> new AssertionError("missing NPC bread order"));
                verifyPaid(town);
                String saved = balance(level, town);
                Files.write(RECEIPT, List.of(run, purchase, saved));
                log.accept("MEAL paid price=" + price + " hunger=" + customer.hunger() + " " + saved);
                return "PASS FARM-MARKET STOP tick=" + tick + " wheat=3 bread=1 price=" + price
                        + " restart fixture ready " + run;
            }
            if (offered) price = MarketManager.price(level, town, BREAD);
            if (tick % 200 == 0) log.accept("MEAL tick=" + tick + " warehouse=" + stock + " cargo=" + cargo
                    + " input=" + input + " output=" + output + " loaf=" + loaf + " market=" + onSale
                    + " carrier=" + carrier.blockPosition() + " " + carrier.activity()
                    + " customer=" + customer.blockPosition() + " " + customer.activity());
        }
        previousStock = stock;
        previousCargo = cargo;
        if (tick > 4800) throw new AssertionError("meal delivery timeout");
        return null;
    }

    private void verifyPaid(Town town) {
        var record = town.citizens.get(customer.getUUID());
        check(town.marketPending == null && town.hasMarketRequest(purchase), "missing committed meal receipt");
        check(customer.savings() == record.savings && customer.hunger() > 30, "customer state mismatch");
    }

    private String balance(ServerLevel level, Town town) {
        return "buyer=" + customer.getUUID() + " carrier=" + carrier.getUUID() + " funds=" + MarketManager.funds(customer)
                + " marketCash=" + Banknotes.valueIn(TownStorage.marketContainers(level, town));
    }

    private int input(ServerLevel level) {
        Container box = TownStorage.containerAt(level, BakeryProduction.inputPos(bakery));
        check(box != null, "missing bakery input");
        return TownStorage.count(List.of(box), WHEAT);
    }

    private int output(ServerLevel level) {
        Container box = TownStorage.containerAt(level, BakeryProduction.outputPos(bakery));
        check(box != null, "missing bakery output");
        return TownStorage.count(List.of(box), BREAD);
    }

    private static void check(boolean pass, String error) {
        if (!pass) throw new AssertionError(error);
    }
}
