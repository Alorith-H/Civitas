package com.civitas.city;

import com.civitas.town.Town;
import net.minecraft.nbt.CompoundTag;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class EraManager {
    private static final Map<UUID, Era> TOWN_ERAS = new LinkedHashMap<>();

    private EraManager() {
    }

    public static Era getEra(Town town) {
        if (town == null) {
            return Era.PRIMITIVE;
        }
        return TOWN_ERAS.getOrDefault(town.id, Era.PRIMITIVE);
    }

    public static void setEra(Town town, Era era) {
        if (town == null || era == null) {
            return;
        }
        TOWN_ERAS.put(town.id, era);
    }

    public static boolean canAdvance(Town town) {
        if (town == null) {
            return false;
        }
        Era current = getEra(town);
        Era next = nextEra(current);
        if (next == null) {
            return false;
        }
        int citizens = town.citizenCount();
        return citizens >= thresholdFor(next);
    }

    public static boolean tryAdvance(Town town) {
        if (!canAdvance(town)) {
            return false;
        }
        Era next = nextEra(getEra(town));
        if (next == null) {
            return false;
        }
        setEra(town, next);
        return true;
    }

    public static Set<String> unlockedBuildingCategories(Era era) {
        Set<String> categories = new LinkedHashSet<>();
        if (era == null) {
            era = Era.PRIMITIVE;
        }
        categories.add("construction");
        categories.add("logistics");
        if (era.rank() >= Era.TRADITIONAL.rank()) {
            categories.add("civic");
            categories.add("housing");
            categories.add("lodging");
            categories.add("commercial");
        }
        if (era.rank() >= Era.INDUSTRIAL.rank()) {
            categories.add("production");
        }
        if (era.rank() >= Era.MODERN.rank()) {
            categories.add("misc");
        }
        return categories;
    }

    public static boolean categoryUnlocked(Town town, String category) {
        return unlockedBuildingCategories(getEra(town)).contains(category);
    }

    private static Era nextEra(Era current) {
        return switch (current) {
            case PRIMITIVE -> Era.TRADITIONAL;
            case TRADITIONAL -> Era.INDUSTRIAL;
            case INDUSTRIAL -> Era.MODERN;
            case MODERN -> null;
        };
    }

    private static int thresholdFor(Era era) {
        return switch (era) {
            case TRADITIONAL -> 8;
            case INDUSTRIAL -> 20;
            case MODERN -> 40;
            default -> Integer.MAX_VALUE;
        };
    }

    public static void saveTown(CompoundTag townTag, Town town) {
        if (townTag == null || town == null) {
            return;
        }
        townTag.putString("cityEra", getEra(town).saveId());
    }

    public static void loadTown(CompoundTag townTag, Town town) {
        if (townTag == null || town == null) {
            return;
        }
        if (townTag.contains("cityEra")) {
            setEra(town, Era.parse(townTag.getString("cityEra")));
        }
    }
}