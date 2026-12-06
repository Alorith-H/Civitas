package com.civitas.city;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Read-only facade over data-pack building definitions with era-aware filtering. */
public final class BlueprintRegistry {
    private BlueprintRegistry() {
    }

    public static BuildingType get(ResourceLocation id) {
        return CivitasData.buildingOrNull(id);
    }

    public static Collection<BuildingType> all() {
        return CivitasData.allBuildings();
    }

    public static List<BuildingType> filterByEra(Era era) {
        List<BuildingType> result = new ArrayList<>();
        if (era == null) {
            return result;
        }
        for (BuildingType type : CivitasData.allBuildings()) {
            if (eraOf(type).rank() <= era.rank()) {
                result.add(type);
            }
        }
        return result;
    }

    public static List<BuildingType> filterByCategory(String category) {
        List<BuildingType> result = new ArrayList<>();
        if (category == null || category.isBlank()) {
            return result;
        }
        for (BuildingType type : CivitasData.allBuildings()) {
            if (category.equalsIgnoreCase(type.category())) {
                result.add(type);
            }
        }
        return result;
    }

    public static boolean isCompatible(BuildingType from, BuildingType to) {
        if (from == null || to == null) {
            return false;
        }
        if (!from.category().equalsIgnoreCase(to.category())) {
            return false;
        }
        if (eraOf(to).rank() < eraOf(from).rank()) {
            return false;
        }
        return footprintCompatible(from, to);
    }

    public static boolean footprintCompatible(BuildingType from, BuildingType to) {
        int fromArea = Math.max(1, from.footprintArea());
        int toArea = to.footprintArea();
        return toArea <= fromArea * 1.5D;
    }

    static Era eraOf(BuildingType type) {
        if (type == null) {
            return Era.PRIMITIVE;
        }
        try {
            Method eraMethod = type.getClass().getMethod("era");
            Object value = eraMethod.invoke(type);
            if (value instanceof Era era) {
                return era;
            }
            if (value instanceof String raw) {
                return Era.parse(raw);
            }
        } catch (ReflectiveOperationException ignored) {
            // BuildingType.era() will be added when data packs tag buildings by era.
        }
        return inferEraFromCategory(type.category());
    }

    private static Era inferEraFromCategory(String category) {
        if (category == null) {
            return Era.PRIMITIVE;
        }
        return switch (category.toLowerCase()) {
            case "commercial" -> Era.TRADITIONAL;
            case "production", "logistics" -> Era.INDUSTRIAL;
            default -> Era.PRIMITIVE;
        };
    }
}