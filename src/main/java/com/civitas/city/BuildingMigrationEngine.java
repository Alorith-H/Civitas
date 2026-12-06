package com.civitas.city;

import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Chooses and begins building migrations/upgrades. Building ids are never discarded on failure.
 */
public final class BuildingMigrationEngine {
    private static final Map<UUID, ResourceLocation> RELOCATE_TARGETS = new LinkedHashMap<>();

    private BuildingMigrationEngine() {
    }

    public static UpgradeMode decideMode(Town town, BuildingInstance building, BuildingType target) {
        if (town == null || building == null || target == null) {
            return UpgradeMode.IN_PLACE;
        }
        BuildingType current = building.type();
        if (current == null) {
            return UpgradeMode.REBUILD;
        }
        District district = DistrictManager.findDistrict(town, building);
        if (isHistorical(building, district)) {
            return UpgradeMode.IN_PLACE;
        }
        if ("housing".equalsIgnoreCase(current.category()) || current.housing() > 0) {
            return UpgradeMode.IN_PLACE;
        }
        if (district != null && district.type == DistrictType.INDUSTRIAL) {
            return UpgradeMode.REBUILD;
        }
        if (district != null) {
            UpgradeMode preferred = district.type.preferredMode();
            if (preferred == UpgradeMode.REBUILD && district.allowDemolition) {
                return UpgradeMode.REBUILD;
            }
        }
        int fromArea = Math.max(1, current.footprintArea());
        int toArea = target.footprintArea();
        if (toArea > fromArea * 1.5D) {
            return UpgradeMode.RELOCATE;
        }
        if (toArea < fromArea * 0.6D && district != null && district.type == DistrictType.NEW_DEVELOPMENT) {
            return UpgradeMode.RELOCATE;
        }
        return district != null && district.preferInPlace ? UpgradeMode.IN_PLACE : UpgradeMode.REBUILD;
    }

    public static boolean beginInPlaceUpgrade(ServerLevel level, Town town, BuildingInstance building,
                                              BuildingType target) {
        if (level == null || building == null || target == null || !sameCategory(building, target)) {
            return false;
        }
        if (!BlueprintRegistry.isCompatible(building.type(), target)) {
            return false;
        }
        BuildingLifecycleManager.recordHistory(building, "upgrade_in_place", target.id().toString());
        building.typeId = target.id();
        if (building.status == BuildingStatus.COMPLETE && building.canUpgrade()) {
            TownStructures.startUpgrade(level, building, building.level + 1);
        } else if (building.status == BuildingStatus.COMPLETE) {
            BuildingLifecycleManager.transition(building, BuildingStatus.UPGRADING);
        }
        DistrictManager.assignBuilding(town, building);
        return true;
    }

    public static boolean beginRebuild(ServerLevel level, Town town, BuildingInstance building,
                                       BuildingType target) {
        if (level == null || building == null || target == null) {
            return false;
        }
        District district = DistrictManager.findDistrict(town, building);
        if (district != null && !district.allowDemolition && district.protectionLevel >= 70) {
            return false;
        }
        UUID preservedId = building.id;
        BuildingLifecycleManager.recordHistory(building, "rebuild_start",
                "snapshot type=" + building.typeId + " -> " + target.id());
        building.typeId = target.id();
        building.placedSteps = 0;
        building.totalSteps = 0;
        building.buffer.clear();
        building.paidMaterials.clear();
        building.containersReady = false;
        building.upgradeTarget = 0;
        building.upgradePlaced = 0;
        building.upgradeTotal = 0;
        TownStructures.clearSite(level, building);
        ConstructionManager.startConstruction(level, town, building);
        building.id = preservedId;
        BuildingLifecycleManager.transition(building, BuildingStatus.CONSTRUCTION);
        DistrictManager.assignBuilding(town, building);
        return true;
    }

    public static boolean prepareRelocate(Town town, BuildingInstance building, BuildingType target) {
        if (town == null || building == null || target == null) {
            return false;
        }
        RELOCATE_TARGETS.put(building.id, target.id());
        BuildingLifecycleManager.recordHistory(building, "relocate_prepare", target.id().toString());
        // RELOCATION_PENDING will map to a dedicated BuildingStatus later; track logically for now.
        return BuildingLifecycleManager.markRelocationPending(building, target.id().toString());
    }

    public static ResourceLocation relocateTarget(BuildingInstance building) {
        return building == null ? null : RELOCATE_TARGETS.get(building.id);
    }

    public static void clearRelocateTarget(BuildingInstance building) {
        if (building != null) {
            RELOCATE_TARGETS.remove(building.id);
            BuildingLifecycleManager.clearRelocationPending(building);
        }
    }

    private static boolean isHistorical(BuildingInstance building, District district) {
        if (building.historical || building.status == BuildingStatus.HISTORICAL) {
            return true;
        }
        if (district != null && (district.type == DistrictType.OLD_TOWN || district.protectionLevel >= 85)) {
            return true;
        }
        ResourceLocation id = building.typeId;
        return id != null && "town_hall".equals(id.getPath());
    }

    private static boolean sameCategory(BuildingInstance building, BuildingType target) {
        BuildingType current = building.type();
        return current != null && current.category().equalsIgnoreCase(target.category());
    }
}