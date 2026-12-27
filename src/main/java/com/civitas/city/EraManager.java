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

    /** Shared by the planner and the member-only proposal panel. */
    public record Goal(Era era, int population, int treasury) {
        public boolean metBy(Town town) {
            return town.citizenCount() >= population && town.treasuryYuan >= treasury;
        }
    }

    public static Goal goal(Town town) {
        if (town == null) return null;
        return switch (getEra(town)) {
            case PRIMITIVE -> new Goal(Era.TRADITIONAL, 8, 50_000);
            case TRADITIONAL -> new Goal(Era.INDUSTRIAL, 20, 200_000);
            case INDUSTRIAL -> new Goal(Era.MODERN, 40, 800_000);
            case MODERN -> null;
        };
    }

    public static boolean canAdvance(Town town) {
        Goal next = goal(town);
        return next != null && next.metBy(town);
    }

    public static boolean tryAdvance(Town town) {
        Goal next = goal(town);
        if (next == null || !next.metBy(town)) return false;
        Era previous = getEra(town);
        setEra(town, next.era());
        DistrictManager.onEraAdvanced(town, previous, next.era());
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
