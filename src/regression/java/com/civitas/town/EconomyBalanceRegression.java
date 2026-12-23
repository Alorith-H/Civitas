package com.civitas.town;

import com.civitas.data.CivitasData;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Deterministic 21-day Stage 5 economy and order-flow benchmark.
 * Uses the live pricing, tax, wage, delivery-fee, relief and budget formulas
 * and asserts closed currency/inventory ledgers every simulated day.
 */
public final class EconomyBalanceRegression {
    private static final int DAYS = 21;
    private static final String WHEAT = "minecraft:wheat";
    private static final int TAX_PERCENT = 10;
    private static final UUID TOWN_ID = UUID.fromString("00000000-0000-4000-8000-000000000098");
    private static final UUID MAYOR_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private EconomyBalanceRegression() {
    }

    public static void run() {
        long started = System.nanoTime();
        Town town = new Town(TOWN_ID, "BalanceTown", MAYOR_ID, Level.OVERWORLD, BlockPos.ZERO);
        town.marketTaxPercent = TAX_PERCENT;
        town.treasuryYuan = 400;
        town.procurementBudget = 80;
        town.reliefBudget = 60;

        Citizen worker = citizen("仓管", "civitas:hauler", 40);
        Citizen baker = citizen("厨工", "civitas:baker", 20);
        Citizen needy = citizen("待业", "", 10);
        List<Citizen> citizens = List.of(worker, baker, needy);
        for (Citizen citizen : citizens) {
            town.citizens.put(citizen.record.entityId, citizen.record);
        }

        Ledger ledger = new Ledger();
        ledger.marketWheat = 24;
        ledger.warehouseWheat = 12;
        ledger.playerWheat = 8;
        ledger.marketYuan = 120;
        ledger.playerYuan = 80;
        int initialMoney = money(town, citizens, ledger);
        int initialWheat = wheat(ledger);
        int peakArrearsCount = 0;
        int peakArrearsAmount = 0;
        int reliefTriggers = 0;
        int ordersCompleted = 0;
        int ordersCancelled = 0;
        int ordersBacklog = 0;
        int consumedWheat = 0;
        List<Long> dayNanos = new ArrayList<>();

        for (int day = 1; day <= DAYS; day++) {
            long dayStart = System.nanoTime();
            int wheatPrice = MarketManager.priceForStock(WHEAT, ledger.marketWheat);
            assert wheatPrice >= 1 : "wheat price collapsed";

            // Player sells one wheat if the market can pay the live quote.
            if (ledger.playerWheat > 0 && ledger.marketYuan >= wheatPrice) {
                int tax = taxOn(wheatPrice, town.marketTaxPercent);
                ledger.playerWheat--;
                ledger.marketWheat++;
                ledger.marketYuan -= wheatPrice;
                ledger.playerYuan += wheatPrice - tax;
                town.creditTreasury(tax);
                town.taxCollected += tax;
            }

            // Citizens buy and consume one wheat when they can afford the live quote.
            wheatPrice = MarketManager.priceForStock(WHEAT, ledger.marketWheat);
            for (Citizen citizen : citizens) {
                if (ledger.marketWheat <= 0 || citizen.record.savings < wheatPrice) {
                    continue;
                }
                citizen.record.savings -= wheatPrice;
                ledger.marketWheat--;
                ledger.marketYuan += wheatPrice;
                consumedWheat++;
            }

            // Online delivery: even days complete, day 7 holds a pending refund,
            // other odd days cancel before pickup.
            wheatPrice = MarketManager.priceForStock(WHEAT, ledger.marketWheat);
            int fee = MarketDelivery.baseFeeFor(wheatPrice) + MarketDelivery.distanceFeeFor(40.0D);
            int total = wheatPrice + fee;
            MarketOrder order = new MarketOrder(UUID.fromString(String.format(
                    "00000000-0000-4000-8000-%012d", day)), MAYOR_ID, WHEAT, 1, wheatPrice,
                    MarketDelivery.baseFeeFor(wheatPrice), MarketDelivery.distanceFeeFor(40.0D),
                    40.0D, new BlockPos(40, 64, 0));
            assert order.total == total : "delivery quote drifted";
            if (ledger.marketWheat > 0 && ledger.playerYuan >= total) {
                ledger.playerYuan -= total;
                ledger.marketWheat--;
                ledger.escrowYuan += total;
                ledger.reservedWheat++;
                town.marketOrders.add(order);
                if (day == 7) {
                    ledger.reservedWheat--;
                    ledger.marketWheat++;
                    order.status = MarketOrder.Status.REFUND_PENDING;
                    order.refundedYuan = 0;
                    order.courier = null;
                } else if (day % 2 == 0) {
                    ledger.reservedWheat--;
                    ledger.playerWheat++;
                    ledger.escrowYuan -= total;
                    ledger.marketYuan += wheatPrice;
                    town.creditTreasury(fee);
                    order.status = MarketOrder.Status.DELIVERED;
                    ordersCompleted++;
                } else {
                    ledger.reservedWheat--;
                    ledger.marketWheat++;
                    ledger.escrowYuan -= total;
                    ledger.playerYuan += total;
                    order.status = MarketOrder.Status.CANCELLED;
                    order.refundedYuan = total;
                    ordersCancelled++;
                }
            } else {
                ordersBacklog++;
            }
            if (day == 8) {
                MarketOrder pending = town.marketOrders.get(town.marketOrders.size() - 2);
                assert pending.status == MarketOrder.Status.REFUND_PENDING;
                assert pending.refundedYuan == 0;
                ledger.escrowYuan -= pending.total;
                ledger.playerYuan += pending.total;
                pending.status = MarketOrder.Status.CANCELLED;
                pending.refundedYuan = pending.total;
                ordersCancelled++;
            }

            // Mayor procurement of one warehouse wheat from the player, budget permitting.
            wheatPrice = MarketManager.priceForStock(WHEAT, ledger.marketWheat);
            int procureCost = wheatPrice;
            if (ledger.playerWheat > 0 && town.treasuryYuan >= procureCost
                    && (town.procurementBudget < 0 || town.procurementBudget >= procureCost)) {
                ledger.playerWheat--;
                ledger.warehouseWheat++;
                town.debitTreasury(procureCost);
                ledger.playerYuan += procureCost;
                town.procurementExpense += procureCost;
                if (town.procurementBudget >= 0) {
                    town.procurementBudget -= procureCost;
                }
            }

            // Restock one warehouse wheat into the market when stock is thin.
            if (ledger.warehouseWheat > 0 && ledger.marketWheat < CivitasData.rules().marketTargetStock()) {
                ledger.warehouseWheat--;
                ledger.marketWheat++;
            }

            // Payroll then arrears back-pay, matching TownManager order.
            settleArrears(town, citizens);
            for (Citizen citizen : citizens) {
                if (citizen.record.jobId == null || citizen.record.jobId.isBlank()) {
                    continue;
                }
                int wage = TownEconomy.jobWage(citizen.record.jobId);
                if (wage <= 0) {
                    continue;
                }
                if (town.debitTreasury(wage)) {
                    town.wageExpense += wage;
                    citizen.record.savings += wage;
                } else {
                    citizen.record.wageArrears += wage;
                }
            }

            // Poverty relief for the unemployed citizen, respecting the live cap/threshold.
            if (needy.record.savings < TownManager.RELIEF_POVERTY_THRESHOLD
                    && town.treasuryYuan >= 20
                    && (town.reliefBudget < 0 || town.reliefBudget >= 20)
                    && 20 <= TownManager.MAX_RELIEF_PER_GRANT) {
                town.debitTreasury(20);
                needy.record.savings += 20;
                town.reliefExpense += 20;
                if (town.reliefBudget >= 0) {
                    town.reliefBudget -= 20;
                }
                reliefTriggers++;
            }

            int arrearsCount = 0;
            int arrearsAmount = 0;
            for (Citizen citizen : citizens) {
                if (citizen.record.wageArrears > 0) {
                    arrearsCount++;
                    arrearsAmount += citizen.record.wageArrears;
                }
            }
            peakArrearsCount = Math.max(peakArrearsCount, arrearsCount);
            peakArrearsAmount = Math.max(peakArrearsAmount, arrearsAmount);

            int dayMoney = money(town, citizens, ledger);
            int dayWheat = wheat(ledger) + consumedWheat;
            assert dayMoney == initialMoney : "currency leaked on day " + day
                    + " initial=" + initialMoney + " now=" + dayMoney;
            assert dayWheat == initialWheat : "inventory leaked on day " + day
                    + " initial=" + initialWheat + " now=" + dayWheat;
            assert ledger.reservedWheat == 0 : "reserved wheat leftover on day " + day;
            assert ledger.escrowYuan == 0 || day == 7 : "escrow leftover on day " + day;
            dayNanos.add(System.nanoTime() - dayStart);
        }

        int finalMoney = money(town, citizens, ledger);
        int finalWheat = wheat(ledger) + consumedWheat;
        assert finalMoney == initialMoney : "end currency " + finalMoney + " != " + initialMoney;
        assert finalWheat == initialWheat : "end wheat " + finalWheat + " != " + initialWheat;
        assert ledger.escrowYuan == 0 && ledger.reservedWheat == 0 : "end escrow leftover";
        long elapsed = System.nanoTime() - started;
        double avgMs = dayNanos.stream().mapToLong(Long::longValue).average().orElse(0.0D) / 1_000_000.0D;
        assert elapsed / 1_000_000.0D < 2000.0D : "balance regression exceeded 2s";
        assert avgMs < 50.0D : "average simulated day exceeded 50ms";

        int endingArrearsCount = 0;
        int endingArrearsAmount = 0;
        for (Citizen citizen : citizens) {
            if (citizen.record.wageArrears > 0) {
                endingArrearsCount++;
                endingArrearsAmount += citizen.record.wageArrears;
            }
        }
        System.out.println("Civitas economy balance regression passed: days=" + DAYS
                + " money=" + initialMoney + "->" + finalMoney
                + " wheat=" + initialWheat + "->" + (wheat(ledger)) + "+consumed=" + consumedWheat
                + " treasury=" + town.treasuryYuan
                + " tax=" + town.taxCollected
                + " wages=" + town.wageExpense
                + " relief=" + town.reliefExpense
                + " procurement=" + town.procurementExpense
                + " peakArrears=" + peakArrearsCount + "/" + peakArrearsAmount
                + " endArrears=" + endingArrearsCount + "/" + endingArrearsAmount
                + " reliefTriggers=" + reliefTriggers
                + " orders completed=" + ordersCompleted
                + " cancelled=" + ordersCancelled
                + " backlog=" + ordersBacklog
                + " runtimeMs=" + String.format(java.util.Locale.ROOT, "%.3f", elapsed / 1_000_000.0D)
                + " avgMsPerDay=" + String.format(java.util.Locale.ROOT, "%.3f", avgMs));
    }

    private static void settleArrears(Town town, List<Citizen> citizens) {
        for (Citizen citizen : citizens) {
            int owed = Math.max(0, citizen.record.wageArrears);
            if (owed <= 0 || town.treasuryYuan <= 0) {
                continue;
            }
            int pay = Math.min(owed, town.treasuryYuan);
            if (pay <= 0 || !town.debitTreasury(pay)) {
                break;
            }
            town.wageExpense += pay;
            citizen.record.savings += pay;
            citizen.record.wageArrears = owed - pay;
        }
    }

    private static int taxOn(int gross, int percent) {
        int rate = Math.max(0, Math.min(30, percent));
        return rate == 0 ? 0 : Math.max(1, (gross * rate + 99) / 100);
    }

    private static int money(Town town, List<Citizen> citizens, Ledger ledger) {
        int total = town.treasuryYuan + ledger.playerYuan + ledger.marketYuan + ledger.escrowYuan;
        for (Citizen citizen : citizens) {
            total += citizen.record.savings;
        }
        return total;
    }

    private static int wheat(Ledger ledger) {
        return ledger.marketWheat + ledger.warehouseWheat + ledger.playerWheat
                + ledger.reservedWheat;
    }

    private static Citizen citizen(String name, String jobId, int savings) {
        CitizenRecord record = new CitizenRecord(UUID.randomUUID(), name, 0);
        record.jobId = jobId;
        record.savings = savings;
        record.openingGranted = true;
        return new Citizen(record);
    }

    private record Citizen(CitizenRecord record) {
    }

    private static final class Ledger {
        int marketWheat;
        int warehouseWheat;
        int playerWheat;
        int reservedWheat;
        int marketYuan;
        int playerYuan;
        int escrowYuan;
    }
}
