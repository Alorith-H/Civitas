package com.civitas.city;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import net.minecraft.resources.ResourceLocation;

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
        return CivitasData.canonicalBuildings();
    }

    public static List<BuildingType> filterByEra(Era era) {
        List<BuildingType> result = new ArrayList<>();
        if (era == null) {
            return result;
        }
        for (BuildingType type : CivitasData.canonicalBuildings()) {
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
        for (BuildingType type : CivitasData.canonicalBuildings()) {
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

    public static Era eraOf(BuildingType type) {
        if (type == null) {
            return Era.PRIMITIVE;
        }
        return type.era() == null ? Era.PRIMITIVE : type.era();
    }
}
