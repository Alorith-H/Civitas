package com.civitas.city;

import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import net.minecraft.server.level.ServerLevel;

import java.util.LinkedHashMap;
import java.util.Map;

public final class ConstructionManager {
    private ConstructionManager() {
    }

    public static void startConstruction(ServerLevel level, Town town, BuildingInstance building) {
        if (level == null || building == null) {
            return;
        }
        BuildingLifecycleManager.recordHistory(building, "construction_start", building.typeId.toString());
        TownStructures.startConstruction(level, building);
        DistrictManager.assignBuilding(town, building);
    }

    public static void startUpgrade(ServerLevel level, Town town, BuildingInstance building, int targetLevel) {
        if (level == null || building == null || targetLevel <= building.level) {
            return;
        }
        BuildingLifecycleManager.recordHistory(building, "upgrade_start", "level " + targetLevel);
        BuildingLifecycleManager.transition(building, BuildingStatus.UPGRADING);
        TownStructures.startUpgrade(level, building, targetLevel);
        DistrictManager.assignBuilding(town, building);
    }

    public static Map<String, Integer> materialShortfall(Town town, BuildingInstance building) {
        Map<String, Integer> shortfall = new LinkedHashMap<>();
        if (town == null || building == null) {
            return shortfall;
        }
        BuildingType type = building.type();
        if (type == null) {
            return shortfall;
        }
        Map<String, Integer> required = new LinkedHashMap<>(type.buildMaterials());
        for (Map.Entry<String, Integer> entry : required.entrySet()) {
            String item = entry.getKey();
            int need = entry.getValue();
            int have = town.stockCount(item);
            have += building.buffer.getOrDefault(item, 0);
            have += building.paidMaterials.getOrDefault(item, 0);
            int lacking = need - have;
            if (lacking > 0) {
                shortfall.put(item, lacking);
            }
        }
        return shortfall;
    }

    public static boolean materialsReady(Town town, BuildingInstance building) {
        return materialShortfall(town, building).isEmpty();
    }
}