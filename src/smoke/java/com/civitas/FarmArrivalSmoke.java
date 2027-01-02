package com.civitas;

import com.civitas.town.*;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Immutable R361 input. Only housing is supplied; no actor, inventory or migration edits. */
final class FarmArrivalSmoke {
    private static final Set<UUID> ORIGINAL = Set.of(UUID.fromString("71c83392-0103-4a63-8c8b-71a251ebb52e"),
            UUID.fromString("4f5f7aac-02b3-4576-bfd2-763ae62eb694"), UUID.fromString("501ed29d-e65b-4ffb-b1f8-b0a0f71da76d"));
    private int arrived;
    private boolean shortage;

    String tick(ServerLevel level, ServerPlayer player, Town town, int ticks, FarmMarketSmoke.Place place,
                Consumer<String> log) {
        var clock = level.getServer().tickRateManager();
        check(town.id.toString().equals("e755a90b-9f24-43e3-b193-b60e2c3de4b7")
                && town.citizens.keySet().containsAll(ORIGINAL)
                && town.hasMarketRequest("npc-food-4f5f7aac-02b3-4576-bfd2-763ae62eb694-1179-minecraft:bread"),
                "R361 identity or sale changed");
        int food = TownManager.foodCount(level, town);
        if (ticks == 30) {
            var tag = TownManager.createSnapshot(player, town);
            String hint = tag.getString("migrationHint");
            log.accept("ARRIVAL initial " + hint);
            check(town.citizenCount() == 3 && hint.contains("增建 4 床") && hint.contains("补 6 份")
                    && !CitizenMigration.immigrationEligible(level,town), "no-bed control");
            for (int i = 0; i < 5; i++)
                place.build(level, town, "house", town.center.getX()-32+i*14, town.center.getZ()+28);
            clock.setTickRate(60);
        }
        if (town.citizenCount() == 3) {
            if (ticks % 100 == 0) {
                var tag = TownManager.createSnapshot(player, town);
                String hint = tag.getString("migrationHint");
                log.accept("ARRIVAL stock=" + food + " mood=" + tag.getInt("averageSatisfaction") + " " + hint);
                if (food < 6 && tag.getInt("migrationBeds") > 0 && tag.getInt("averageSatisfaction") >= 70) {
                    check(!CitizenMigration.immigrationEligible(level,town) && hint.contains("补 " + (6-food) + " 份"),
                            "food control");
                    shortage = true;
                }
            }
            check(ticks < 6000, "no arrival");
            return null;
        }
        if (arrived == 0) {
            clock.setTickRate(20);
            arrived = ticks;
            check(shortage && food >= 6, "unearned arrival");
        }
        var newcomer = town.aliveCitizens().stream().filter(c -> !ORIGINAL.contains(c.entityId)).findFirst().orElseThrow();
        check(town.citizenCount() == 4 && newcomer.homeId != null && town.findBuilding(newcomer.homeId).isOperational()
                && newcomer.homeId.equals(TownManager.getCitizenPublic(level,newcomer.entityId).homeId())
                && town.lastImmigrationDay == CitizenMigration.minecraftDay(level.getDayTime())
                && !CitizenMigration.immigrationEligible(level,town), "housing or daily limit");
        if (ticks-arrived < 100) return null;
        return "PASS FARM-ARRIVAL RUN 3->4 food=" + food + " job=" + newcomer.jobId + " home=" + newcomer.homeId;
    }

    private static final UUID NEWCOMER = UUID.fromString("5abbb6b3-95b4-49a5-9bd7-d6616cf10aaa");
    private static final UUID HOME = UUID.fromString("69f66298-2bfe-4d27-be2f-1d74fd075359");
    private static final java.util.Map<UUID,Integer> BALANCES = java.util.Map.of(
            UUID.fromString("71c83392-0103-4a63-8c8b-71a251ebb52e"), 46767,
            UUID.fromString("4f5f7aac-02b3-4576-bfd2-763ae62eb694"), 43279,
            UUID.fromString("501ed29d-e65b-4ffb-b1f8-b0a0f71da76d"), 46714, NEWCOMER, 0);
    private boolean worked;

    String reopen(ServerLevel level, Town town, int ticks, Consumer<String> log) {
        check(level.getServer().tickRateManager().tickrate() == 20 && town.citizenCount() == 4
                && town.lastImmigrationDay == 0 && town.citizens.keySet().equals(BALANCES.keySet())
                && town.id.toString().equals("e755a90b-9f24-43e3-b193-b60e2c3de4b7"), "clock or population");
        check(town.marketRequests.size() == 1
                && town.hasMarketRequest("npc-food-4f5f7aac-02b3-4576-bfd2-763ae62eb694-1179-minecraft:bread")
                && Banknotes.valueIn(TownStorage.marketContainers(level,town)) == 6, "sale replay");
        for (var entry : BALANCES.entrySet()) {
            var entity = TownManager.getCitizenPublic(level, entry.getKey());
            check(entity != null && entity.savings() == entry.getValue()
                    && town.citizens.get(entry.getKey()).savings == entry.getValue(), "balance mismatch");
        }
        var worker = TownManager.getCitizenPublic(level, NEWCOMER);
        var record = town.citizens.get(NEWCOMER);
        check(HOME.equals(worker.homeId()) && HOME.equals(record.homeId) && town.findBuilding(HOME).isOperational()
                && "civitas:hauler".equals(worker.jobId()) && worker.jobId().equals(record.jobId), "home or job lost");
        int bread = MarketManager.stock(level, town, BakeryProduction.BREAD);
        int wheat = TownManager.warehouseCount(level, town, BakeryProduction.WHEAT);
        worked |= worker.countItem(BakeryProduction.WHEAT) > 0 || worker.countItem(BakeryProduction.BREAD) > 0;
        if (ticks == 30) check(bread == 6 && wheat == 23, "opening inventory");
        if (ticks == 30 || ticks % 100 == 0) log.accept("REOPEN bread=" + bread + " wheat=" + wheat
                + " newCarrier=" + worker.activity() + " carried=" + worked);
        check(ticks < 1200, "no new delivery");
        if (ticks < 630 || bread <= 6) return null;
        return "PASS FARM-REOPEN RUN ticks=" + ticks + " market=" + bread + " wheat=" + wheat + " newCarrierCargo=" + worked;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
