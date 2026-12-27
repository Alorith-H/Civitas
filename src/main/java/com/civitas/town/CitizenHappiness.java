package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenEntity;
import net.minecraft.server.level.ServerLevel;

/**
 * R99 deterministic citizen happiness. Reuses the persisted {@link CitizenRecord#satisfaction}
 * field (0–100) instead of introducing a second mood value. Every factor is read from
 * real town/citizen state; there is no random drift.
 *
 * <p>Hunger uses the citizen 0–100 scale: well-fed is {@code hunger >= 70}, hungry/starving
 * is {@code hunger < 30} (the existing eat / navigation threshold).</p>
 */
public final class CitizenHappiness {
    public static final int BASE = 50;
    public static final int WELL_FED_HUNGER = 70;
    public static final int HUNGRY_HUNGER = 30;
    public static final int MIN = 0;
    public static final int MAX = 100;

    private CitizenHappiness() {
    }

    public static int clamp(int value) {
        return Math.max(MIN, Math.min(MAX, value));
    }

    public static boolean wellFed(int hunger) {
        return hunger >= WELL_FED_HUNGER;
    }

    public static boolean hungry(int hunger) {
        return hunger < HUNGRY_HUNGER;
    }

    public static boolean employed(CitizenRecord record) {
        return record != null && record.jobId != null && !record.jobId.isBlank();
    }

    /**
     * Pure formula used by production ticks and offline regression.
     */
    public static int compute(boolean housed, int hunger, boolean employed, int wageArrears, boolean policeSafety) {
        int happiness = BASE;
        happiness += housed ? 15 : -15;
        if (wellFed(hunger)) {
            happiness += 15;
        } else if (hungry(hunger)) {
            happiness -= 20;
        }
        if (!employed) {
            happiness -= 10;
        } else if (wageArrears > 0) {
            happiness -= 15;
        } else {
            happiness += 10;
        }
        if (policeSafety) {
            happiness += 10;
        }
        return clamp(happiness);
    }

    public static int compute(Town town, CitizenRecord record, boolean policeSafety) {
        if (record == null) {
            return BASE;
        }
        return compute(housed(town, record), record.hunger, employed(record),
                Math.max(0, record.wageArrears), policeSafety);
    }

    /**
     * Assigned to a real operational house/inn, or the town's operational housing
     * capacity covers every living citizen.
     */
    public static boolean housed(Town town, CitizenRecord record) {
        if (town == null || record == null) {
            return false;
        }
        if (record.homeId != null) {
            BuildingInstance home = town.findBuilding(record.homeId);
            BuildingType type = home == null ? null : home.type();
            if (home != null && home.isOperational() && type != null && type.effectiveHousing(home.level) > 0) {
                return true;
            }
        }
        int capacity = CitizenMigration.citizenBeds(town);
        return capacity > 0 && capacity >= town.citizenCount();
    }

    /** At least one operational police station with an active on-duty officer. */
    public static boolean policeSafetyActive(ServerLevel level, Town town) {
        if (level == null || town == null) {
            return false;
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (!PoliceDuty.isEnabled(level, building)) {
                continue;
            }
            for (CitizenRecord record : town.aliveCitizens()) {
                if (PoliceDuty.onDuty(record) && building.id.equals(record.policeStationId)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static int apply(ServerLevel level, Town town, CitizenRecord record) {
        if (town == null || record == null) {
            return BASE;
        }
        boolean safety = policeSafetyActive(level, town);
        int happiness = compute(town, record, safety);
        if (CitizenRelations.hasFriend(town, record.entityId)) {
            happiness += CitizenRelations.FRIEND_HAPPINESS;
        }
        if (level != null && record.giftUntil > level.getGameTime()) happiness += 5;
        happiness = clamp(happiness);
        record.satisfaction = happiness;
        if (level != null) {
            CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
            if (entity != null) {
                entity.setSatisfaction(happiness);
            }
        }
        return happiness;
    }

    public static void refreshTown(ServerLevel level, Town town) {
        if (town == null) {
            return;
        }
        boolean changed = false;
        for (CitizenRecord record : town.aliveCitizens()) {
            int before = record.satisfaction;
            int after = apply(level, town, record);
            if (before != after) {
                changed = true;
            }
        }
        if (changed && level != null) {
            TownManager.markDirty(level);
        }
    }

    public static Snapshot snapshot(Town town) {
        Snapshot snap = new Snapshot();
        if (town == null) {
            return snap;
        }
        int total = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            snap.citizens++;
            total += clamp(record.satisfaction);
            if (housed(town, record)) {
                snap.housed++;
            } else {
                snap.homeless++;
            }
            if (wellFed(record.hunger)) {
                snap.wellFed++;
            } else if (hungry(record.hunger)) {
                snap.hungry++;
            }
            if (!employed(record)) {
                snap.unemployed++;
            } else {
                snap.employed++;
                if (record.wageArrears > 0) {
                    snap.arrears++;
                }
            }
        }
        snap.average = snap.citizens == 0 ? 0 : total / snap.citizens;
        snap.band = band(snap.average);
        return snap;
    }

    public static String band(int average) {
        if (average >= 80) {
            return "繁荣";
        }
        if (average >= 60) {
            return "稳定";
        }
        if (average >= 40) {
            return "不满";
        }
        return "动荡";
    }

    public static final class Snapshot {
        public int citizens;
        public int average;
        public int housed;
        public int homeless;
        public int wellFed;
        public int hungry;
        public int employed;
        public int unemployed;
        public int arrears;
        public String band = "动荡";
    }
}
