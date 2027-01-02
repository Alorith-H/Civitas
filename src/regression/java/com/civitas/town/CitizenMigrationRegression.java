package com.civitas.town;

import com.civitas.city.DistrictManager;
import com.civitas.city.DistrictType;
import com.civitas.city.Era;
import com.civitas.city.EraManager;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

/**
 * Offline R100 immigration eligibility and emigration grace checks.
 */
public final class CitizenMigrationRegression {
    private CitizenMigrationRegression() {
    }

    public static void run() {
        for (int width : new int[]{17, 65, 129, 257}) {
            var visited = new java.util.BitSet();
            for (int i = 0; i < width * width; i++) visited.set(Planner.fieldIndex(i, width));
            assert visited.cardinality() == width * width && visited.length() == width * width;
        }
        assert BakeryProduction.allowGrainRun(true, false, true);
        assert BakeryProduction.allowGrainRun(false, true, true);
        assert !BakeryProduction.allowGrainRun(false, false, true);
        assert !BakeryProduction.allowGrainRun(false, true, false);
        assert TownManager.canStaffFarm(2, 0, 2, true, true);
        assert !TownManager.canStaffFarm(2, 0, 1, true, true);
        assert !TownManager.canStaffFarm(2, 1, 3, true, true);
        assert !TownManager.canStaffFarm(1, 0, 2, true, false);
        assert !TownManager.canStaffFarm(0, 0, 2, false, true);
        assert TownManager.canStaffFarm(2, 1, 2, false, false);
        assert CitizenMigration.immigrationEligible(true, 70, 5, 4, 8, -1L, 3L);
        assert !CitizenMigration.immigrationEligible(true, 69, 5, 4, 8, -1L, 3L);
        assert !CitizenMigration.immigrationEligible(true, 80, 4, 4, 8, -1L, 3L);
        assert !CitizenMigration.immigrationEligible(true, 80, 5, 4, 7, -1L, 3L);
        assert CitizenMigration.foodAvailable(8, 4);
        assert !CitizenMigration.foodAvailable(7, 4);
        String needs = CitizenMigration.guidance(1, 3, 2, 65);
        assert needs.contains("增建 3 床") && needs.contains("补 4 份") && needs.contains("提高 5 点");
        assert CitizenMigration.guidance(4, 3, 6, 70).contains("已满足");
        assert CitizenMigration.foodNeed(1) == 4;
        assert CitizenMigration.foodNeed(4) == 8;
        assert !CitizenMigration.immigrationEligible(false, 90, 8, 3, 20, -1L, 1L);
        assert !CitizenMigration.immigrationEligible(true, 90, 8, 3, 20, 5L, 5L);
        assert CitizenMigration.immigrationEligible(true, 90, 8, 3, 20, 4L, 5L);
        assert !CitizenMigration.immigrationEligible(true, 90, 30, 24, 100, -1L, 1L);

        assert CitizenMigration.inLowSatisfaction(25);
        assert CitizenMigration.inLowSatisfaction(0);
        assert !CitizenMigration.inLowSatisfaction(26);
        assert CitizenMigration.updateGrace(-1L, 25, 1000L) == 1000L;
        assert CitizenMigration.updateGrace(1000L, 20, 2000L) == 1000L;
        assert CitizenMigration.updateGrace(1000L, 26, 2000L) == -1L;
        assert !CitizenMigration.graceElapsed(1000L, 1000L + CitizenMigration.graceTicks() - 1);
        assert CitizenMigration.graceElapsed(1000L, 1000L + CitizenMigration.graceTicks());
        assert !CitizenMigration.graceElapsed(-1L, 999999L);

        assert CitizenMigration.canEmigrate(2);
        assert !CitizenMigration.canEmigrate(1);
        assert !CitizenMigration.canEmigrate(0);
        assert CitizenMigration.minecraftDay(0L) == 0L;
        assert CitizenMigration.minecraftDay(23999L) == 0L;
        assert CitizenMigration.minecraftDay(24000L) == 1L;
        assert CitizenMigration.spareHousing(4, 3);
        assert !CitizenMigration.spareHousing(3, 3);
        eraRequirements();
        charterGrant();
        foundingRations();
        risingRationDemand();
    }

    private static void risingRationDemand() {
        var reminder = new FoundingRations.Reminder();
        assert reminder.next(100, () -> 4).equals(new FoundingRations.Notice(4, false));
        assert reminder.next(100, () -> { throw new AssertionError("duplicate check"); }) == null;
        assert reminder.next(199, () -> 5) == null;
        assert reminder.next(200, () -> 5).equals(new FoundingRations.Notice(5, true));
        assert reminder.next(300, () -> 0) == null;
        assert reminder.next(320, () -> 4) == null;
        assert reminder.next(340, () -> 5) == null;
        assert reminder.next(359, () -> { throw new AssertionError("early rescan"); }) == null;
        assert reminder.next(360, () -> 6).equals(new FoundingRations.Notice(6, true));
        assert reminder.next(6340, () -> 6) == null;
        assert reminder.next(6360, () -> 3).equals(new FoundingRations.Notice(3, false));
        assert reminder.afterMeal(6361, 2, () -> 2) == -1; // servings still available
        assert reminder.afterMeal(6362, 0, () -> -1) == -1; // unloaded worker
        assert reminder.afterMeal(6363, 0, () -> 1) == 1;
        assert reminder.next(6463, () -> 1) == null;
        assert reminder.afterMeal(6464, 2, () -> 0) == 0;
        assert reminder.afterMeal(6465, 0, () -> { throw new AssertionError("already acknowledged"); }) == -1;
        assert reminder.next(6564, () -> 1).equals(new FoundingRations.Notice(1, false));
        assert reminder.afterMeal(6565, 0, () -> 0) == 0;
        assert new FoundingRations.Reminder().next(6360, () -> 3).loaves() == 3;
    }

    private static void foundingRations() {
        var town = new Town(UUID.randomUUID(), "筹建", UUID.randomUUID(), Level.OVERWORLD, BlockPos.ZERO);
        var hall = new BuildingInstance(UUID.randomUUID(), ResourceLocation.fromNamespaceAndPath("civitas", "town_hall"),
                0, 0, 0, 0, BuildingStatus.CONSTRUCTION);
        hall.level = 1;
        hall.hasSiteChest = true;
        town.buildings.put(hall.id, hall);
        var worker = new CitizenRecord(UUID.randomUUID(), "工人", 1);
        var hauler = new CitizenRecord(UUID.randomUUID(), "搬运工", 2);
        town.citizens.put(worker.entityId, worker);
        town.citizens.put(hauler.entityId, hauler);
        worker.jobId = "civitas:builder";
        worker.satisfaction = 0;
        worker.wageArrears = 750;
        assert FoundingRations.site(town) == null;
        hall.recordHistory(1, "founded", "charter");
        assert FoundingRations.site(town) == hall;
        hauler.alive = false;
        assert FoundingRations.site(town) == null;
        hauler.alive = true;
        hall.hasSiteChest = false;
        assert FoundingRations.site(town) == null;
        hall.hasSiteChest = true;
        hall.status = BuildingStatus.COMPLETE;
        assert FoundingRations.site(town) == null;
        hall.status = BuildingStatus.CONSTRUCTION;
        town.foundingGrant = 0;
        assert FoundingRations.site(town) == null;
        assert FoundingRations.portions(worker, 0) == 0;
        worker.lowSatisfactionSince = 10617;
        assert FoundingRations.portions(worker, 0) == 2;
        assert FoundingRations.portions(worker, 24) == 2;
        assert FoundingRations.portions(worker, 25) == 1;
        assert FoundingRations.portions(worker, 69) == 1;
        assert FoundingRations.portions(worker, 70) == 0;
        int first = CitizenHappiness.compute(false, FoundingRations.RESTORE, true, 750, false);
        int second = CitizenHappiness.compute(false, 2 * FoundingRations.RESTORE, true, 750, false);
        assert CitizenMigration.updateGrace(10617, first, 79851) == 10617;
        assert CitizenMigration.updateGrace(10617, second, 79851) == -1;
        worker.jobId = "civitas:hauler";
        worker.satisfaction = 25;
        assert FoundingRations.portions(worker, 0) == 2;
        worker.satisfaction++;
        assert FoundingRations.portions(worker, 0) == 0;
        worker.satisfaction = 0;
        worker.wageArrears = 0;
        assert FoundingRations.portions(worker, 0) == 0;
        worker.wageArrears = 1;
        worker.jobId = "civitas:farmer";
        assert FoundingRations.portions(worker, 0) == 0;
    }

    private static void charterGrant() {
        var town = new Town(UUID.randomUUID(), "建镇", UUID.randomUUID(), Level.OVERWORLD, BlockPos.ZERO);
        var hall = new BuildingInstance(UUID.randomUUID(), ResourceLocation.fromNamespaceAndPath("civitas", "town_hall"),
                0, 0, 0, 0, BuildingStatus.COMPLETE);
        town.buildings.put(hall.id, hall);
        hall.placedSteps = hall.totalSteps = 42;
        assert TownEconomy.settleFoundingGrant(town, hall, 500_000) == 0;
        hall.recordHistory(1, "founded", "charter");
        hall.placedSteps--;
        assert TownEconomy.settleFoundingGrant(town, hall, 500_000) == 0;
        hall.placedSteps++;
        hall.level = 2;
        assert TownEconomy.settleFoundingGrant(town, hall, 500_000) == 0;
        hall.level = 1;
        hall.status = BuildingStatus.CONSTRUCTION;
        assert TownEconomy.settleFoundingGrant(town, hall, 500_000) == 0;
        hall.status = BuildingStatus.COMPLETE;
        assert town.foundingGrant == -1 && town.treasuryYuan == 0;
        var pending = town.save();
        assert TownEconomy.settleFoundingGrant(town, hall, 500_000) == 500_000;
        assert town.treasuryYuan == 500_000 && town.foundingGrant == 500_000;
        assert town.debitTreasury(500_000);
        var reopened = Town.load(town.save());
        var same = reopened.buildings.get(hall.id);
        assert TownEconomy.settleFoundingGrant(reopened, same, 500_000) == 0;
        assert reopened.treasuryYuan == 0 && reopened.foundingGrant == 500_000;
        var disabled = Town.load(pending);
        assert TownEconomy.settleFoundingGrant(disabled, disabled.buildings.get(hall.id), 0) == 0;
        assert disabled.foundingGrant == 0 && disabled.treasuryYuan == 0;
        assert TownEconomy.settleFoundingGrant(disabled, disabled.buildings.get(hall.id), 500_000) == 0;
        var nearLimit = Town.load(pending);
        nearLimit.treasuryYuan = Integer.MAX_VALUE - 2;
        assert TownEconomy.settleFoundingGrant(nearLimit, nearLimit.buildings.get(hall.id), 500_000) == 2;
        assert nearLimit.treasuryYuan == Integer.MAX_VALUE && nearLimit.foundingGrant == 2;
    }

    private static void eraRequirements() {
        var town = new Town(UUID.randomUUID(), "进阶", UUID.randomUUID(), Level.OVERWORLD, BlockPos.ZERO);
        DistrictManager.ensureDefaultDistricts(town);
        assert EraManager.goal(town).equals(new EraManager.Goal(Era.TRADITIONAL, 8, 50_000));
        town.treasuryYuan = 50_000;
        for (int i = 0; i < 8; i++) {
            assert !EraManager.tryAdvance(town);
            var record = new CitizenRecord(UUID.randomUUID(), "居民" + i, i);
            town.citizens.put(record.entityId, record);
        }
        assert EraManager.canAdvance(town);
        var last = town.aliveCitizens().iterator().next();
        last.alive = false;
        assert !EraManager.canAdvance(town);
        last.alive = true;
        town.treasuryYuan--;
        assert !EraManager.tryAdvance(town);
        assert !EraManager.categoryUnlocked(town, "commercial");
        town.treasuryYuan++;
        assert EraManager.tryAdvance(town);
        assert EraManager.categoryUnlocked(town, "commercial");
        assert town.treasuryYuan == 50_000;
        assert !EraManager.tryAdvance(town);
        assert town.districts.stream().filter(d -> d.type == DistrictType.COMMERCIAL).count() == 1;
        assert EraManager.goal(town).equals(new EraManager.Goal(Era.INDUSTRIAL, 20, 200_000));
        town.cityEra = Era.INDUSTRIAL;
        assert EraManager.goal(town).equals(new EraManager.Goal(Era.MODERN, 40, 800_000));
        town.cityEra = Era.MODERN;
        assert EraManager.goal(town) == null && !EraManager.tryAdvance(town);
    }
}
