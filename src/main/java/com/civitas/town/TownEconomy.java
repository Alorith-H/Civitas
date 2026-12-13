package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.data.JobType;
import com.civitas.data.PlanningRules;
import com.civitas.entity.CitizenEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Land sales, inn rent, opening capital, job wages, and lifestyle aspiration
 * radiating from higher-level homes.
 */
public final class TownEconomy {
    private TownEconomy() {
    }

    /** Town hall, warehouse, workshops, inns and other non-home buildings belong to the mayor. */
    public static boolean isPublicFacility(BuildingType type) {
        if (type == null) {
            return false;
        }
        if (type.lodging()) {
            return true;
        }
        if ("housing".equals(type.category())) {
            return false;
        }
        return type.effectiveHousing(1) <= 0;
    }

    public static void assignMayorIfPublic(Town town, BuildingInstance building) {
        if (town == null || building == null || !isPublicFacility(building.type())) {
            return;
        }
        if (town.founder != null) {
            building.ownerId = town.founder;
            building.landPaid = true;
        }
    }

    public static String ownerLabel(Town town, BuildingInstance building) {
        if (town == null || building == null) {
            return "未登记";
        }
        if (isPublicFacility(building.type())) {
            Member mayor = town.founder == null ? null : town.members.get(town.founder);
            return mayor == null || mayor.name == null || mayor.name.isBlank()
                    ? "镇长" : "镇长 " + mayor.name;
        }
        if (building.ownerId == null) {
            return "未登记";
        }
        CitizenRecord citizen = town.citizens.get(building.ownerId);
        if (citizen != null && citizen.name != null) {
            return citizen.name;
        }
        Member member = town.members.get(building.ownerId);
        return member == null ? "市民" : member.name;
    }

    public static int landCost(BuildingType type) {
        if (type == null || type.lodging()) {
            return 0;
        }
        return type.footprintArea() * Math.max(1, CivitasData.rules().landPricePerBlock());
    }

    public static int dailyFoodBudget() {
        PlanningRules rules = CivitasData.rules();
        int bread = rules.marketGoods().getOrDefault("minecraft:bread", 4);
        return Math.max(8, bread * 2);
    }

    /** Spare cash after keeping a food buffer for several days. */
    public static int spareFunds(CitizenRecord record) {
        int buffer = dailyFoodBudget() * CivitasData.rules().foodBudgetDays();
        return Math.max(0, record.savings - buffer);
    }

    public static int jobWage(String jobId) {
        JobType job = CivitasData.jobOrNull(jobId);
        if (job != null && job.dailyWage() > 0) {
            return job.dailyWage();
        }
        return CivitasData.rules().wageAmount();
    }

    public static int rollOpeningFunds() {
        PlanningRules rules = CivitasData.rules();
        int min = rules.openingFundsMin();
        int max = rules.openingFundsMax();
        if (max <= min) {
            return min;
        }
        return ThreadLocalRandom.current().nextInt(min, max + 1);
    }

    public static void seedStarterTreasury(ServerLevel level, Town town) {
        int yuan = CivitasData.rules().starterTreasury();
        if (yuan <= 0) {
            return;
        }
        town.creditTreasury(yuan);
        // Absorb any leftover physical notes from older saves into the ledger.
        TownStorage.absorbNotesIntoTreasury(level, town);
    }

    /**
     * Charge land fee from one or more buyers (related households may pool).
     * Notes go into the town warehouse (town property). Returns false if short.
     */
    public static boolean chargeLand(ServerLevel level, Town town, BuildingInstance building,
                                    List<CitizenRecord> buyers) {
        BuildingType type = building.type();
        int cost = landCost(type);
        if (cost <= 0) {
            building.landPaid = true;
            return true;
        }
        if (buyers == null || buyers.isEmpty()) {
            return false;
        }
        int pooled = 0;
        for (CitizenRecord buyer : buyers) {
            pooled += Math.max(0, buyer.savings);
        }
        if (pooled < cost) {
            return false;
        }
        int remaining = cost;
        for (CitizenRecord buyer : buyers) {
            if (remaining <= 0) {
                break;
            }
            int pay = Math.min(remaining, Math.max(0, buyer.savings));
            if (pay <= 0) {
                continue;
            }
            buyer.savings -= pay;
            CitizenEntity entity = TownManager.getCitizenPublic(level, buyer.entityId);
            if (entity != null) {
                entity.setSavings(buyer.savings);
            }
            remaining -= pay;
        }
        town.creditTreasury(cost);
        building.landPaid = true;
        building.ownerId = buyers.get(0).entityId;
        for (CitizenRecord buyer : buyers) {
            buyer.tenure = "OWN";
            buyer.homeId = building.id;
            CitizenEntity entity = TownManager.getCitizenPublic(level, buyer.entityId);
            if (entity != null) {
                entity.setHomeId(building.id);
            }
        }
        return true;
    }

    public static List<CitizenRecord> pickLandBuyers(Town town, int cost) {
        List<CitizenRecord> homeless = new ArrayList<>();
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.homeId == null || record.rents()) {
                homeless.add(record);
            }
        }
        homeless.sort(Comparator.comparingInt((CitizenRecord r) -> r.savings).reversed());
        for (CitizenRecord lead : homeless) {
            List<CitizenRecord> group = new ArrayList<>();
            group.add(lead);
            if (lead.relatedTo != null) {
                CitizenRecord kin = town.citizens.get(lead.relatedTo);
                if (kin != null && kin.alive && (kin.homeId == null || kin.rents())) {
                    group.add(kin);
                }
            }
            int pooled = group.stream().mapToInt(r -> Math.max(0, r.savings)).sum();
            if (pooled >= cost) {
                return group;
            }
        }
        return List.of();
    }

    public static void assignHomeSmart(ServerLevel level, Town town, CitizenRecord record) {
        if (record.homeId != null) {
            return;
        }
        UUID shared = town.findFreeHouseFor(record);
        if (shared != null && !town.isLodging(shared)) {
            record.homeId = shared;
            record.tenure = "OWN";
            BuildingInstance home = town.buildings.get(shared);
            if (home != null && home.ownerId == null) {
                home.ownerId = record.entityId;
                home.landPaid = true;
            }
            syncEntityHome(level, record);
            return;
        }
        UUID inn = town.findInnBed();
        if (inn != null) {
            record.homeId = inn;
            record.tenure = "RENT";
            syncEntityHome(level, record);
        }
    }

    private static void syncEntityHome(ServerLevel level, CitizenRecord record) {
        CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
        if (entity != null) {
            entity.setHomeId(record.homeId);
        }
    }

    public static void collectInnRent(ServerLevel level, Town town) {
        long day = Banknotes.wageSlot(level.getDayTime());
        int rate = Math.max(1, town.innNightlyRate);
        for (CitizenRecord record : town.aliveCitizens()) {
            if (!record.rents() || record.homeId == null || !town.isLodging(record.homeId)) {
                continue;
            }
            if (record.lastRentDay == day) {
                continue;
            }
            record.lastRentDay = day;
            if (record.savings >= rate) {
                record.savings -= rate;
                town.creditTreasury(rate);
                CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
                if (entity != null) {
                    entity.setSavings(record.savings);
                    entity.setActivity("支付旅馆房费 " + rate + " 元");
                }
                record.activity = "支付旅馆房费 " + rate + " 元";
            } else {
                record.satisfaction = Math.max(0, record.satisfaction - 6);
                record.activity = "付不起旅馆房费（" + rate + " 元/晚）";
                // Soft eviction: clear home so they re-seek next tick.
                record.homeId = null;
                record.tenure = "";
                syncEntityHome(level, record);
            }
        }
    }

    /**
     * Higher-level buildings inspire nearby homeowners to want the same lifestyle.
     */
    public static void radiateAspiration(Town town) {
        int radius = CivitasData.rules().aspirationRadius();
        int radiusSq = radius * radius;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.homeId == null || record.rents()) {
                continue;
            }
            BuildingInstance home = town.buildings.get(record.homeId);
            if (home == null || home.status != BuildingStatus.COMPLETE) {
                continue;
            }
            int bestNeighbor = home.level;
            BlockPos homeCore = home.corePos();
            for (BuildingInstance other : town.buildings.values()) {
                if (other.id.equals(home.id) || other.status != BuildingStatus.COMPLETE) {
                    continue;
                }
                BuildingType type = other.type();
                if (type == null || type.lodging()) {
                    continue;
                }
                if (type.effectiveHousing(other.level) <= 0 && !"housing".equals(type.category())) {
                    // Civic / commercial landmarks still inspire a little.
                    if (!"civic".equals(type.category()) && !"commercial".equals(type.category())) {
                        continue;
                    }
                }
                if (other.level <= home.level) {
                    continue;
                }
                if (other.corePos().distSqr(homeCore) > radiusSq) {
                    continue;
                }
                bestNeighbor = Math.max(bestNeighbor, other.level);
            }
            if (bestNeighbor > home.level) {
                int bump = 8 + (bestNeighbor - home.level) * 10;
                record.aspiration = Math.min(100, record.aspiration + bump);
                if (record.aspiration >= 55 && record.activity != null
                        && !record.activity.contains("向往")) {
                    record.activity = "向往附近更精致的住所";
                }
            } else {
                record.aspiration = Math.max(0, record.aspiration - 1);
            }
        }
    }

    /**
     * Owner with spare cash and aspiration funds a housing upgrade from personal savings,
     * buying materials into the town warehouse for the builder to place.
     */
    public static boolean tryOwnerFundedUpgrade(ServerLevel level, Town town, BuildingInstance building) {
        BuildingType type = building.type();
        if (type == null || !building.canUpgrade() || type.lodging()) {
            return false;
        }
        if (!"housing".equals(type.category())) {
            return false;
        }
        CitizenRecord owner = null;
        if (building.ownerId != null) {
            owner = town.citizens.get(building.ownerId);
        }
        if (owner == null || !owner.alive) {
            // Fallback: richest occupant.
            for (CitizenRecord record : town.aliveCitizens()) {
                if (building.id.equals(record.homeId) && record.owns()) {
                    if (owner == null || record.savings > owner.savings) {
                        owner = record;
                    }
                }
            }
        }
        if (owner == null || owner.aspiration < 40) {
            return false;
        }
        int target = building.level + 1;
        var materials = TownStructures.upgradeMaterials(building, target);
        int materialCost = estimateMaterialCost(level, town, materials);
        int spare = spareFunds(owner);
        if (spare < materialCost || materialCost <= 0) {
            return false;
        }
        // Pay into treasury conceptually, then stock materials in warehouse.
        owner.savings -= materialCost;
        CitizenEntity entity = TownManager.getCitizenPublic(level, owner.entityId);
        if (entity != null) {
            entity.setSavings(owner.savings);
            entity.setActivity("出资升级住宅至 " + target + " 级");
        }
        owner.activity = "出资升级住宅至 " + target + " 级";
        owner.aspiration = Math.max(0, owner.aspiration - 25);
        town.creditTreasury(materialCost);
        stockUpgradeMaterials(level, town, materials);
        TownStructures.startUpgrade(level, building, target);
        return true;
    }

    private static int estimateMaterialCost(ServerLevel level, Town town,
                                            java.util.Map<String, Integer> materials) {
        int total = 0;
        for (var entry : materials.entrySet()) {
            int unit = CivitasData.rules().marketGoods().getOrDefault(entry.getKey(), 12);
            total += unit * entry.getValue();
        }
        return Math.max(50, total);
    }

    private static void stockUpgradeMaterials(ServerLevel level, Town town,
                                              java.util.Map<String, Integer> materials) {
        for (var entry : materials.entrySet()) {
            TownManager.addStockToTown(level, town, entry.getKey(), entry.getValue());
        }
    }

    public static void linkStarterRelations(Town town) {
        List<CitizenRecord> list = new ArrayList<>(town.aliveCitizens());
        if (list.size() < 2) {
            return;
        }
        String[] kinds = {"relative", "friend", "colleague"};
        for (int i = 0; i + 1 < list.size(); i += 2) {
            CitizenRecord a = list.get(i);
            CitizenRecord b = list.get(i + 1);
            String kind = kinds[i / 2 % kinds.length];
            if ("colleague".equals(kind) && a.jobId != null && !a.jobId.isBlank()) {
                b.jobId = a.jobId;
            }
            a.relatedTo = b.entityId;
            b.relatedTo = a.entityId;
            a.relation = kind;
            b.relation = kind;
        }
    }

    public static ResourceLocation pickHousingType(Town town) {
        // Prefer variety: count existing housing styles, pick underused family/variant.
        String[] options = {
                "house", "house_double", "house_birch", "house_spruce", "house_stone", "house_family"
        };
        int bestScore = Integer.MAX_VALUE;
        BuildingType fallback = CivitasData.resolveBuilding(town, "house");
        ResourceLocation best = fallback == null
                ? ResourceLocation.fromNamespaceAndPath("civitas", "house") : fallback.id();
        for (String path : options) {
            BuildingType type = CivitasData.resolveBuilding(town, path);
            if (type == null) {
                continue;
            }
            ResourceLocation id = type.id();
            int count = 0;
            for (BuildingInstance building : town.buildings.values()) {
                if (BuildingType.isKind(building.typeId, path)) {
                    count++;
                }
            }
            // Family homes when many people share relations / shortage is large.
            int score = count * 10;
            if ("house_family".equals(path) && town.freeBeds() > 2) {
                score -= 3;
            }
            if (score < bestScore) {
                bestScore = score;
                best = id;
            }
        }
        return best;
    }
}
