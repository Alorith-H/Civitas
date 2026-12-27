package com.civitas.town;

import com.civitas.city.DistrictManager;
import com.civitas.city.DistrictType;
import com.civitas.city.Era;
import com.civitas.city.EraManager;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Offline R100 immigration eligibility and emigration grace checks.
 */
public final class CitizenMigrationRegression {
    private CitizenMigrationRegression() {
    }

    public static void run() {
        assert CitizenMigration.immigrationEligible(true, 70, 5, 4, 8, -1L, 3L);
        assert !CitizenMigration.immigrationEligible(true, 69, 5, 4, 8, -1L, 3L);
        assert !CitizenMigration.immigrationEligible(true, 80, 4, 4, 8, -1L, 3L);
        assert !CitizenMigration.immigrationEligible(true, 80, 5, 4, 7, -1L, 3L);
        assert CitizenMigration.foodAvailable(8, 4);
        assert !CitizenMigration.foodAvailable(7, 4);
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
