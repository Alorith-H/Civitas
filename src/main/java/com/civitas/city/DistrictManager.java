package com.civitas.city;

import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class DistrictManager {
    private static final Map<UUID, List<District>> TOWN_DISTRICTS = new LinkedHashMap<>();
    private static final Map<UUID, UUID> BUILDING_DISTRICT = new LinkedHashMap<>();

    private DistrictManager() {
    }

    public static List<District> districts(Town town) {
        if (town == null) {
            return List.of();
        }
        return TOWN_DISTRICTS.computeIfAbsent(town.id, id -> new ArrayList<>());
    }

    public static void ensureDefaultDistricts(Town town) {
        if (town == null) {
            return;
        }
        List<District> list = districts(town);
        if (!list.isEmpty()) {
            return;
        }
        BlockPos center = town.center;

        District civic = new District(UUID.randomUUID(), DistrictType.CIVIC, "市政核心", center, 16);
        District.seedDefaultCategories(civic);
        civic.stylePreference = EraManager.getEra(town);
        list.add(civic);

        int residentialRadius = Math.min(Math.max(town.radius, 24), 48);
        District residential = new District(UUID.randomUUID(), DistrictType.RESIDENTIAL, "内环住宅", center,
                residentialRadius);
        District.seedDefaultCategories(residential);
        list.add(residential);

        District agricultural = new District(UUID.randomUUID(), DistrictType.AGRICULTURAL, "外围农业", center,
                Math.max(town.radius, 56));
        District.seedDefaultCategories(agricultural);
        list.add(agricultural);

        TOWN_DISTRICTS.put(town.id, list);
    }

    public static District findDistrict(Town town, int x, int z) {
        if (town == null) {
            return null;
        }
        ensureDefaultDistricts(town);
        List<District> ordered = new ArrayList<>(districts(town));
        ordered.sort(Comparator.comparingInt(d -> d.radius));
        District best = null;
        for (District district : ordered) {
            if (district.contains(x, z)) {
                best = district;
            }
        }
        return best;
    }

    public static District findDistrict(Town town, BuildingInstance building) {
        if (building == null) {
            return null;
        }
        BlockPos core = building.corePos();
        return findDistrict(town, core.getX(), core.getZ());
    }

    public static void assignBuilding(Town town, BuildingInstance building) {
        if (town == null || building == null) {
            return;
        }
        District district = findDistrict(town, building);
        if (district != null) {
            BUILDING_DISTRICT.put(building.id, district.id);
        }
    }

    public static District districtOfBuilding(BuildingInstance building) {
        if (building == null) {
            return null;
        }
        UUID districtId = BUILDING_DISTRICT.get(building.id);
        if (districtId == null) {
            return null;
        }
        for (List<District> list : TOWN_DISTRICTS.values()) {
            for (District district : list) {
                if (district.id.equals(districtId)) {
                    return district;
                }
            }
        }
        return null;
    }

    public static boolean policyAllows(BuildingType type, District district) {
        if (type == null || district == null) {
            return true;
        }
        if (!district.allowedCategories.isEmpty()
                && !district.allowedCategories.contains(type.category().toLowerCase())) {
            return false;
        }
        return BlueprintRegistry.eraOf(type).rank() <= district.stylePreference.rank();
    }

    public static boolean policyAllows(Town town, BuildingType type, District district) {
        if (type == null) {
            return false;
        }
        if (district == null) {
            return EraManager.categoryUnlocked(town, type.category());
        }
        if (!district.allowedCategories.isEmpty()
                && !containsCategory(district, type.category())) {
            return false;
        }
        Era townEra = EraManager.getEra(town);
        return BlueprintRegistry.eraOf(type).rank() <= townEra.rank();
    }

    private static boolean containsCategory(District district, String category) {
        String lower = category == null ? "" : category.toLowerCase();
        for (String allowed : district.allowedCategories) {
            if (allowed.equalsIgnoreCase(lower)) {
                return true;
            }
        }
        return false;
    }

    public static void saveTown(CompoundTag townTag, Town town) {
        if (townTag == null || town == null) {
            return;
        }
        EraManager.saveTown(townTag, town);
        List<District> list = districts(town);
        ListTag districtList = new ListTag();
        for (District district : list) {
            districtList.add(district.save());
        }
        townTag.put("districts", districtList);
    }

    public static void loadTown(CompoundTag townTag, Town town) {
        if (townTag == null || town == null) {
            return;
        }
        EraManager.loadTown(townTag, town);
        List<District> list = new ArrayList<>();
        for (var element : townTag.getList("districts", 10)) {
            list.add(District.load((CompoundTag) element));
        }
        if (!list.isEmpty()) {
            TOWN_DISTRICTS.put(town.id, list);
        }
        for (BuildingInstance building : town.buildings.values()) {
            assignBuilding(town, building);
        }
    }
}