package com.civitas.city;

import com.civitas.town.Town;
import net.minecraft.nbt.CompoundTag;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Town era progression. Eras unlock blueprint style packs and district policies;
 * they never force-replace existing buildings.
 */
public final class EraManager {
    private EraManager() {
    }

    public static Era getEra(Town town) {
        if (town == null || town.cityEra == null) {
            return Era.PRIMITIVE;
        }
        return town.cityEra;
    }

    public static void setEra(Town town, Era era) {
        if (town == null || era == null) {
            return;
        }
        town.cityEra = era;
    }

    public static boolean canAdvance(Town town) {
        if (town == null) {
            return false;
        }
        Era next = nextEra(getEra(town));
        if (next == null) {
            return false;
        }
        return town.citizenCount() >= thresholdFor(next)
                && town.treasuryYuan >= treasuryThreshold(next);
    }

    public static boolean tryAdvance(Town town) {
        if (!canAdvance(town)) {
            return false;
        }
        Era next = nextEra(getEra(town));
        if (next == null) {
            return false;
        }
        Era previous = getEra(town);
        setEra(town, next);
        DistrictManager.onEraAdvanced(town, previous, next);
        return true;
    }

    /**
     * Categories available for new proposals at this era.
     * Stage-1 natural settlements already need housing, farms and logistics.
     */
    public static Set<String> unlockedBuildingCategories(Era era) {
        Set<String> categories = new LinkedHashSet<>();
        if (era == null) {
            era = Era.PRIMITIVE;
        }
        categories.add("civic");
        categories.add("housing");
        categories.add("logistics");
        categories.add("construction");
        categories.add("food");
        categories.add("production");
        if (era.rank() >= Era.TRADITIONAL.rank()) {
            categories.add("lodging");
            categories.add("commercial");
        }
        if (era.rank() >= Era.INDUSTRIAL.rank()) {
            categories.add("industrial");
            categories.add("transport");
        }
        if (era.rank() >= Era.MODERN.rank()) {
            categories.add("misc");
            categories.add("office");
        }
        return categories;
    }

    public static boolean categoryUnlocked(Town town, String category) {
        if (category == null || category.isBlank()) {
            return true;
        }
        String key = category.toLowerCase();
        // Map existing datapack categories onto unlock buckets.
        if ("farm".equals(key) || "food_source".equals(key)) {
            key = "food";
        }
        if ("mine".equals(key) || "lumber".equals(key) || "lumber_camp".equals(key)) {
            key = "production";
        }
        if ("builder_hut".equals(key)) {
            key = "construction";
        }
        if ("market".equals(key)) {
            key = "commercial";
        }
        if ("inn".equals(key)) {
            key = "lodging";
        }
        if ("warehouse".equals(key)) {
            key = "logistics";
        }
        if ("town_hall".equals(key)) {
            key = "civic";
        }
        Set<String> unlocked = unlockedBuildingCategories(getEra(town));
        return unlocked.contains(key) || unlocked.contains(category);
    }

    public static boolean blueprintEraAllowed(Town town, Era blueprintEra) {
        if (blueprintEra == null) {
            return true;
        }
        return blueprintEra.rank() <= getEra(town).rank();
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

    private static int treasuryThreshold(Era era) {
        return switch (era) {
            case TRADITIONAL -> 50_000;
            case INDUSTRIAL -> 200_000;
            case MODERN -> 800_000;
            default -> 0;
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
        } else {
            setEra(town, Era.PRIMITIVE);
        }
    }
}
