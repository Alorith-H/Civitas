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

    private static BuildingType resolve(Town town, String kind) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        return type != null && EraManager.categoryUnlocked(town, type.category())
                && EraManager.blueprintEraAllowed(town, BlueprintRegistry.eraOf(type)) ? type : null;
    }

    public static BuildingType nextNeed(ServerLevel level, Town town) {
        if (level == null || town == null) {
            return null;
        }
        DistrictManager.ensureDefaultDistricts(town);
        Era era = EraManager.getEra(town);
        if (era.rank() >= Era.TRADITIONAL.rank() && town.firstCompletedKind("farm") != null
                && town.firstCompletedKind("warehouse") != null) {
            // The same haulers take warehouse wheat to the bakery and sell the bread at market.
            BuildingType outlet = firstMissing(town, "market", "bakery");
            if (outlet != null) return outlet;
        }
        BuildingType byEra = nextByEra(level, town, era);
        if (byEra != null) {
            return byEra;
        }
        return nextCoreNeeds(level, town);
    }

    private static BuildingType nextByEra(ServerLevel level, Town town, Era era) {
        return switch (era) {
            // Warehouse first so early gather overflow has chests before the hut finishes.
            case PRIMITIVE -> firstMissing(town, "warehouse", "builder_hut");
            case TRADITIONAL -> {
                BuildingType market = firstMissing(town, "market");
                if (market != null) {
                    yield market;
                }
                BuildingType hall = firstMissing(town, "town_hall");
                if (hall != null) {
                    yield hall;
                }
                yield firstMissing(town, "inn");
            }
            case INDUSTRIAL -> firstMissing(town, "mine", "lumber_camp", "farm");
            case MODERN -> null;
        };
    }

    private static BuildingType nextCoreNeeds(ServerLevel level, Town town) {
        PlanningRules rules = CivitasData.rules();
        // Raise warehouse ahead of builder hut so storage lands before workshop capacity.
        BuildingType basics = firstMissing(town, "warehouse", "builder_hut");
        if (basics != null) return basics;
        if (town.freeBeds() <= rules.housingBuffer()) {
            ResourceLocation housingId = TownEconomy.pickHousingType(town);
            String housingKind = BuildingType.kindOf(housingId);
            BuildingType housing = resolve(town, housingKind);
            int cost = TownEconomy.landCost(housing);
            if (housing != null && !pendingOrBuilding(town, housingKind)
                    && !TownEconomy.pickLandBuyers(town, cost).isEmpty()) {
                return housing;
            }
            // A full settlement without a land buyer still needs food. A locked
            // inn must not take every planning turn in the primitive era.
            BuildingType lodging = firstMissing(town, "inn");
            if (lodging != null) return lodging;
        }
        if (foodCount(level, town) < Math.max(4, town.citizenCount() * rules.foodReservePerCitizen())
                && !pendingOrBuilding(town, "farm")) {
            BuildingType farm = resolve(town, "farm");
            if (farm != null) return farm;
        }
        return firstMissing(town, "mine", "lumber_camp", "market");
    }

    private static BuildingType firstMissing(Town town, String... kinds) {
        for (String kind : kinds) {
            if (town.firstCompletedKind(kind) == null && !pendingOrBuilding(town, kind)) {
                BuildingType type = resolve(town, kind);
                if (type != null) {
                    return type;
                }
            }
        }
        return null;
    }

    private static boolean pendingOrBuilding(Town town, String kind) {
        for (var proposal : town.proposals.values()) {
            if (BuildingType.isKind(proposal.typeId, kind)) {
                return true;
            }
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (BuildingType.isKind(building.typeId, kind) && building.status != BuildingStatus.COMPLETE) {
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
            case PRIMITIVE -> type.storage() ? 40 : ("construction".equals(type.category()) ? 20 : 0);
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
