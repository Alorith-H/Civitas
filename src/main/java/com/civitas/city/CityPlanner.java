package com.civitas.city;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.data.PlanningRules;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Town;
import com.civitas.town.TownEconomy;
import com.civitas.town.TownStorage;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;

import java.util.List;

/** Era- and district-aware wrapper over core town planning priorities. */
public final class CityPlanner {
    private CityPlanner() {
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("civitas", path);
    }

    public static BuildingType nextNeed(ServerLevel level, Town town) {
        if (level == null || town == null) {
            return null;
        }
        DistrictManager.ensureDefaultDistricts(town);
        Era era = EraManager.getEra(town);
        BuildingType byEra = nextByEra(level, town, era);
        if (byEra != null) {
            return byEra;
        }
        return nextCoreNeeds(level, town);
    }

    private static BuildingType nextByEra(ServerLevel level, Town town, Era era) {
        return switch (era) {
            // Builders first: without a hut (or hall starter slots) the crew sits unemployed.
            case PRIMITIVE -> firstMissing(town, id("builder_hut"), id("warehouse"));
            case TRADITIONAL -> {
                BuildingType market = firstMissing(town, id("market"));
                if (market != null) {
                    yield market;
                }
                BuildingType hall = firstMissing(town, id("town_hall"));
                if (hall != null) {
                    yield hall;
                }
                yield firstMissing(town, id("inn"));
            }
            case INDUSTRIAL -> firstMissing(town, id("mine"), id("lumber_camp"), id("farm"));
            case MODERN -> null;
        };
    }

    private static BuildingType nextCoreNeeds(ServerLevel level, Town town) {
        PlanningRules rules = CivitasData.rules();
        if (town.firstCompleted(id("builder_hut")) == null
                && !pendingOrBuilding(town, id("builder_hut"))) {
            return CivitasData.buildingOrNull(id("builder_hut"));
        }
        if (town.warehouse() == null && !pendingOrBuilding(town, id("warehouse"))) {
            return CivitasData.buildingOrNull(id("warehouse"));
        }
        if (town.freeBeds() <= rules.housingBuffer()) {
            ResourceLocation housingId = TownEconomy.pickHousingType(town);
            BuildingType housing = CivitasData.buildingOrNull(housingId);
            int cost = TownEconomy.landCost(housing);
            if (housing != null && !pendingOrBuilding(town, housingId)
                    && !TownEconomy.pickLandBuyers(town, cost).isEmpty()) {
                return housing;
            }
            if (town.inn() == null && !pendingOrBuilding(town, id("inn"))) {
                return CivitasData.buildingOrNull(id("inn"));
            }
        }
        if (foodCount(level, town) < Math.max(4, town.citizenCount() * rules.foodReservePerCitizen())
                && !pendingOrBuilding(town, id("farm"))) {
            return CivitasData.buildingOrNull(id("farm"));
        }
        if (town.mine() == null && !pendingOrBuilding(town, id("mine"))) {
            return CivitasData.buildingOrNull(id("mine"));
        }
        if (town.lumberCamp() == null && !pendingOrBuilding(town, id("lumber_camp"))) {
            return CivitasData.buildingOrNull(id("lumber_camp"));
        }
        if (town.market() == null && !pendingOrBuilding(town, id("market"))) {
            return CivitasData.buildingOrNull(id("market"));
        }
        return null;
    }

    private static BuildingType firstMissing(Town town, ResourceLocation... typeIds) {
        for (ResourceLocation typeId : typeIds) {
            if (town.firstCompleted(typeId) == null && !pendingOrBuilding(town, typeId)) {
                BuildingType type = CivitasData.buildingOrNull(typeId);
                if (type != null && EraManager.categoryUnlocked(town, type.category())) {
                    return type;
                }
            }
        }
        return null;
    }

    private static BuildingType firstMissing(Town town, ResourceLocation typeId) {
        BuildingType type = CivitasData.buildingOrNull(typeId);
        if (type != null && town.firstCompleted(typeId) == null && !pendingOrBuilding(town, typeId)) {
            return type;
        }
        return null;
    }

    private static boolean pendingOrBuilding(Town town, ResourceLocation typeId) {
        for (var proposal : town.proposals.values()) {
            if (proposal.typeId.equals(typeId)) {
                return true;
            }
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.typeId.equals(typeId) && building.status != BuildingStatus.COMPLETE) {
                return true;
            }
        }
        return false;
    }

    private static int foodCount(ServerLevel level, Town town) {
        int count = town.foodCount();
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        for (String food : CivitasData.rules().foods()) {
            for (Container container : warehouse) {
                count += countItem(container, food);
            }
        }
        return count;
    }

    private static int countItem(Container container, String itemId) {
        int total = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            var stack = container.getItem(slot);
            if (!stack.isEmpty() && itemId.equals(net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .getKey(stack.getItem()).toString())) {
                total += stack.getCount();
            }
        }
        return total;
    }

    public static int planningPriority(Town town, BuildingType type) {
        if (town == null || type == null) {
            return type == null ? 0 : type.priority();
        }
        Era era = EraManager.getEra(town);
        int bonus = switch (era) {
            case PRIMITIVE -> type.storage() || "construction".equals(type.category()) ? 20 : 0;
            case TRADITIONAL -> "commercial".equals(type.category()) || "civic".equals(type.category()) ? 20 : 0;
            case INDUSTRIAL -> "production".equals(type.category()) ? 20 : 0;
            default -> 0;
        };
        District district = DistrictManager.findDistrict(town, town.center.getX(), town.center.getZ());
        if (district != null && DistrictManager.policyAllows(town, type, district)) {
            bonus += 5;
        }
        return type.priority() + bonus;
    }
}