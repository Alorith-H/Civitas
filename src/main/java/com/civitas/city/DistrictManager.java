package com.civitas.city;

import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * City districts and zoning policy. Persisted on {@link Town#districts}.
 */
public final class DistrictManager {
    private DistrictManager() {
    }

    public static List<District> districts(Town town) {
        if (town == null) {
            return List.of();
        }
        return town.districts;
    }

    public static void ensureDefaultDistricts(Town town) {
        if (town == null) {
            return;
        }
        if (!town.districts.isEmpty()) {
            return;
        }
        BlockPos center = town.center;
        Era era = EraManager.getEra(town);

        District civic = new District(UUID.randomUUID(), DistrictType.CIVIC, "市政核心", center, 16);
        District.seedDefaultCategories(civic);
        civic.stylePreference = era;
        civic.protectionLevel = 80;
        civic.allowDemolition = false;
        town.districts.add(civic);

        District residential = new District(UUID.randomUUID(), DistrictType.RESIDENTIAL, "内环住宅", center,
                Math.min(Math.max(town.radius, 24), 48));
        District.seedDefaultCategories(residential);
        residential.stylePreference = era;
        town.districts.add(residential);

        District agricultural = new District(UUID.randomUUID(), DistrictType.AGRICULTURAL, "外围农业", center,
                Math.max(town.radius, 56));
        District.seedDefaultCategories(agricultural);
        agricultural.stylePreference = era;
        town.districts.add(agricultural);

        if (era.rank() >= Era.TRADITIONAL.rank()) {
            District commercial = new District(UUID.randomUUID(), DistrictType.COMMERCIAL, "市集商业", center, 28);
            District.seedDefaultCategories(commercial);
            commercial.stylePreference = era;
            town.districts.add(commercial);
        }
        if (era.rank() >= Era.INDUSTRIAL.rank()) {
            District industrial = new District(UUID.randomUUID(), DistrictType.INDUSTRIAL, "工业园区",
                    center.offset(40, 0, 0), 32);
            District.seedDefaultCategories(industrial);
            industrial.stylePreference = era;
            industrial.preferInPlace = false;
            industrial.allowDemolition = true;
            town.districts.add(industrial);
        }
        if (era.rank() >= Era.MODERN.rank()) {
            District neu = new District(UUID.randomUUID(), DistrictType.NEW_DEVELOPMENT, "新开发区",
                    center.offset(-40, 0, 40), 36);
            District.seedDefaultCategories(neu);
            neu.stylePreference = Era.MODERN;
            town.districts.add(neu);
            // Old core becomes protected old town.
            civic.type = DistrictType.OLD_TOWN;
            civic.name = "老城区";
            civic.protectionLevel = 95;
            civic.allowDemolition = false;
        }
    }

    public static void onEraAdvanced(Town town, Era previous, Era next) {
        if (town == null || next == null) {
            return;
        }
        // Preserve existing districts; append era-specific zones and raise style prefs.
        for (District district : town.districts) {
            if (district.stylePreference == null || district.stylePreference.rank() < next.rank()) {
                if (district.type != DistrictType.OLD_TOWN && district.protectionLevel < 80) {
                    district.stylePreference = next;
                }
            }
        }
        if (next == Era.TRADITIONAL && town.districts.stream().noneMatch(d -> d.type == DistrictType.COMMERCIAL)) {
            District commercial = new District(UUID.randomUUID(), DistrictType.COMMERCIAL, "市集商业",
                    town.center, 28);
            District.seedDefaultCategories(commercial);
            commercial.stylePreference = next;
            town.districts.add(commercial);
        }
        if (next == Era.INDUSTRIAL && town.districts.stream().noneMatch(d -> d.type == DistrictType.INDUSTRIAL)) {
            District industrial = new District(UUID.randomUUID(), DistrictType.INDUSTRIAL, "工业园区",
                    town.center.offset(40, 0, 0), 32);
            District.seedDefaultCategories(industrial);
            industrial.stylePreference = next;
            industrial.preferInPlace = false;
            industrial.allowDemolition = true;
            town.districts.add(industrial);
        }
        if (next == Era.MODERN) {
            for (District district : town.districts) {
                if (district.type == DistrictType.CIVIC && district.protectionLevel >= 70) {
                    district.type = DistrictType.OLD_TOWN;
                    district.name = "老城区";
                    district.allowDemolition = false;
                    district.protectionLevel = Math.max(district.protectionLevel, 90);
                }
            }
            if (town.districts.stream().noneMatch(d -> d.type == DistrictType.NEW_DEVELOPMENT)) {
                District neu = new District(UUID.randomUUID(), DistrictType.NEW_DEVELOPMENT, "新开发区",
                        town.center.offset(-40, 0, 40), 36);
                District.seedDefaultCategories(neu);
                neu.stylePreference = Era.MODERN;
                town.districts.add(neu);
            }
            // Mark long-lived civic buildings historical.
            for (BuildingInstance building : town.buildings.values()) {
                if (building.isOperational() && building.type() != null
                        && "civic".equals(building.type().category())
                        && building.builtEra != null
                        && building.builtEra.rank() <= Era.TRADITIONAL.rank()) {
                    BuildingLifecycleManager.protectHistorical(building);
                }
            }
        }
    }

    public static District findDistrict(Town town, int x, int z) {
        if (town == null) {
            return null;
        }
        ensureDefaultDistricts(town);
        // Prefer the most specific (smallest) containing district. Using the
        // outermost zone made the agricultural ring swallow the civic core and
        // reject construction/housing proposals after founding.
        List<District> ordered = new ArrayList<>(town.districts);
        ordered.sort(Comparator.comparingInt((District d) -> d.radius)
                .thenComparing(d -> d.name == null ? "" : d.name));
        for (District district : ordered) {
            if (district.contains(x, z)) {
                return district;
            }
        }
        return null;
    }

    public static District findDistrict(Town town, BuildingInstance building) {
        if (building == null) {
            return null;
        }
        if (building.districtId != null) {
            for (District district : districts(town)) {
                if (district.id.equals(building.districtId)) {
                    return district;
                }
            }
        }
        BlockPos core = building.corePos();
        return findDistrict(town, core.getX(), core.getZ());
    }

    public static void assignBuilding(Town town, BuildingInstance building) {
        if (town == null || building == null) {
            return;
        }
        District district = findDistrict(town, building.corePos().getX(), building.corePos().getZ());
        if (district != null) {
            building.districtId = district.id;
        }
    }

    public static District byId(Town town, UUID districtId) {
        if (town == null || districtId == null) {
            return null;
        }
        for (District district : town.districts) {
            if (district.id.equals(districtId)) {
                return district;
            }
        }
        return null;
    }

    public static boolean policyAllows(BuildingType type, District district) {
        if (type == null || district == null) {
            return true;
        }
        if (!district.allowedCategories.isEmpty()
                && !allowsCategory(district, type)) {
            return false;
        }
        return BlueprintRegistry.eraOf(type).rank() <= district.stylePreference.rank();
    }

    public static boolean policyAllows(Town town, BuildingType type, District district) {
        if (type == null) {
            return false;
        }
        if (!EraManager.categoryUnlocked(town, type.category())) {
            return false;
        }
        if (district == null) {
            return EraManager.blueprintEraAllowed(town, BlueprintRegistry.eraOf(type));
        }
        if (!district.allowedCategories.isEmpty() && !allowsCategory(district, type)) {
            return false;
        }
        Era townEra = EraManager.getEra(town);
        return BlueprintRegistry.eraOf(type).rank() <= townEra.rank();
    }

    private static boolean allowsCategory(District district, BuildingType type) {
        if (containsCategory(district, type.category())) return true;
        // The default civic core often has no room beyond the hall itself.
        // Recognize the original residential preset without rewriting saved policies.
        return district.type == DistrictType.RESIDENTIAL && "内环住宅".equals(district.name)
                && district.allowedCategories.equals(java.util.Set.of("housing", "lodging"))
                && "builder_hut".equals(type.kind()) && "construction".equals(type.category());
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
        ListTag districtList = new ListTag();
        for (District district : town.districts) {
            districtList.add(district.save());
        }
        townTag.put("districts", districtList);
    }

    public static void loadTown(CompoundTag townTag, Town town) {
        if (townTag == null || town == null) {
            return;
        }
        town.districts.clear();
        for (var element : townTag.getList("districts", 10)) {
            town.districts.add(District.load((CompoundTag) element));
        }
        if (town.districts.isEmpty()) {
            ensureDefaultDistricts(town);
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.districtId == null) {
                assignBuilding(town, building);
            }
        }
    }
}
