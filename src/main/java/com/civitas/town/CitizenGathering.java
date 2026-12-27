package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.pathfinder.Path;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * R104 leisure gathering at real operational public places. There is no plaza
 * blueprint in this codebase; {@code market}, {@code inn} and {@code town_hall}
 * are the public places that exist. Choice is nearest, then building id.
 */
public final class CitizenGathering {
    public static final double GATHER_RADIUS = 6.0D;
    public static final int GATHER_GAIN = 2;

    private CitizenGathering() {
    }

    public static boolean isPublicPlace(BuildingInstance building) {
        if (building == null || !building.isOperational() || building.typeId == null) {
            return false;
        }
        return BuildingType.isKind(building.typeId, "market")
                || BuildingType.isKind(building.typeId, "inn")
                || BuildingType.isKind(building.typeId, "town_hall");
    }

    public static List<BuildingInstance> publicPlaces(Town town) {
        List<BuildingInstance> places = new ArrayList<>();
        if (town == null) {
            return places;
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (isPublicPlace(building)) {
                places.add(building);
            }
        }
        places.sort(Comparator.comparing(building -> building.id));
        return places;
    }

    public static BuildingInstance choosePlace(Town town, BlockPos from) {
        return choosePlace(town, from, null, null);
    }

    public static BuildingInstance choosePlace(Town town, BlockPos from, ServerLevel level, CitizenEntity citizen) {
        BuildingInstance best = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos origin = from == null ? BlockPos.ZERO : from;
        for (BuildingInstance place : publicPlaces(town)) {
            if (level != null && citizen != null && !reachable(level, citizen, place)) {
                continue;
            }
            double dist = origin.distSqr(place.anchorPos());
            if (best == null || dist < bestDist
                    || (dist == bestDist && place.id.compareTo(best.id) < 0)) {
                best = place;
                bestDist = dist;
            }
        }
        return best;
    }

    public static boolean busy(Town town, CitizenRecord record, ServerLevel level) {
        if (record == null || !record.alive) {
            return true;
        }
        if (PoliceDuty.onDuty(record) || PoliceDuty.isPolice(record)) {
            return true;
        }
        if (record.hunger < CitizenHappiness.HUNGRY_HUNGER) {
            return true;
        }
        String activity = record.activity == null ? "" : record.activity;
        if (sleeping(activity) || eating(activity) || working(activity) || delivering(activity)) {
            return true;
        }
        if (town != null) {
            for (MarketOrder order : town.marketOrders) {
                if (order != null && record.entityId.equals(order.courier)) {
                    return true;
                }
            }
        }
        if (level != null) {
            CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
            if (entity != null && (entity.isSleeping() || working(entity.activity()))) {
                return true;
            }
        }
        return false;
    }

    public static boolean sleeping(String activity) {
        return activity != null && (activity.contains("睡觉") || activity.contains("上床")
                || activity.contains("就地休息") || activity.contains("回家休息"));
    }

    public static boolean eating(String activity) {
        return activity != null && (activity.contains("用餐") || activity.contains("买食物")
                || activity.contains("采购食材") || activity.contains("饥饿") || activity.contains("口粮"));
    }

    public static boolean working(String activity) {
        if (activity == null || activity.isBlank()) {
            return false;
        }
        return activity.contains("整地") || activity.contains("填坑") || activity.contains("清理地面")
                || activity.contains("熔炉") || activity.contains("出炉") || activity.contains("补种")
                || activity.contains("采地表材料") || activity.contains("可达树木")
                || activity.contains("砌筑") || activity.contains("临时阶梯") || activity.contains("屋脊")
                || activity.contains("施工") || activity.contains("工地") || activity.contains("建造")
                || activity.contains("去仓库领取住宅木料") || activity.contains("搬运") || activity.contains("农田") || activity.contains("砍")
                || activity.contains("收割成熟小麦") || activity.contains("经农场大门")
                || activity.contains("交存收成") || activity.contains("取农场小麦")
                || activity.contains("烘焙用小麦") || activity.contains("送小麦到烘焙坊")
                || activity.contains("去面包房取面包") || activity.contains("把面包运到市场")
                || activity.contains("领取木锄") || activity.contains("领取种子") || activity.contains("去收繁种小麦")
                || activity.contains("挖") || activity.contains("合成") || activity.contains("前往工作")
                || activity.contains("接取工作") || activity.contains("巡逻") || activity.contains("执勤");
    }

    public static boolean delivering(String activity) {
        return activity != null && (activity.contains("配送") || activity.contains("送达")
                || activity.contains("取货"));
    }

    public static boolean gatheredAt(ServerLevel level, CitizenRecord record, BuildingInstance place) {
        if (level == null || record == null || place == null) {
            return false;
        }
        CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
        if (entity == null) {
            return false;
        }
        return atPlace(level, entity.blockPosition(), place);
    }

    static boolean atPlace(ServerLevel level, BlockPos position, BuildingInstance place) {
        BlockPos stand = standNear(level, place);
        return (stand != null && position.distSqr(stand) <= GATHER_RADIUS * GATHER_RADIUS)
                || position.distSqr(place.anchorPos()) <= GATHER_RADIUS * GATHER_RADIUS;
    }

    public static int gatheredCount(ServerLevel level, Town town, BuildingInstance place) {
        int count = 0;
        if (town == null || place == null) {
            return 0;
        }
        for (CitizenRecord record : town.aliveCitizens()) {
            if (place.id.equals(record.gatherPlaceId) && (level == null || gatheredAt(level, record, place))) {
                count++;
            }
        }
        return count;
    }

    public static boolean sameGathering(ServerLevel level, Town town, CitizenRecord left, CitizenRecord right) {
        if (left == null || right == null || left.gatherPlaceId == null
                || !left.gatherPlaceId.equals(right.gatherPlaceId)) {
            return false;
        }
        BuildingInstance place = town == null ? null : town.findBuilding(left.gatherPlaceId);
        if (!isPublicPlace(place)) {
            return false;
        }
        if (level == null) {
            return true;
        }
        return gatheredAt(level, left, place) && gatheredAt(level, right, place);
    }

    public static void tick(ServerLevel level, Town town) {
        if (town == null) {
            return;
        }
        boolean changed = false;
        boolean allowed = TownDecrees.gatheringAllowed(town, level == null ? 0L : level.getDayTime());
        for (CitizenRecord record : town.aliveCitizens()) {
            UUID before = record.gatherPlaceId;
            if (!allowed || busy(town, record, level)) {
                record.gatherPlaceId = null;
                if (!allowed) {
                    releaseIdle(level, record);
                }
            } else {
                CitizenEntity entity = level == null ? null : TownManager.getCitizenPublic(level, record.entityId);
                BlockPos from = entity != null ? entity.blockPosition()
                        : (town.center == null ? BlockPos.ZERO : town.center);
                BuildingInstance chosen = choosePlace(town, from, level, entity);
                record.gatherPlaceId = chosen == null ? null : chosen.id;
                if (chosen != null && entity != null && level != null) {
                    drive(level, entity, record, chosen);
                }
            }
            if ((before == null) != (record.gatherPlaceId == null)
                    || (before != null && !before.equals(record.gatherPlaceId))) {
                changed = true;
            }
        }
        if (changed && level != null) {
            TownManager.markDirty(level);
        }
    }

    public static List<String> socialLines(ServerLevel level, Town town) {
        List<String> lines = new ArrayList<>();
        for (BuildingInstance place : publicPlaces(town)) {
            lines.add(place.typeName() + " 聚集 " + gatheredCount(level, town, place));
        }
        return lines;
    }

    static boolean reachable(ServerLevel level, CitizenEntity citizen, BuildingInstance place) {
        if (level == null || citizen == null || place == null) {
            return false;
        }
        BlockPos stand = standNear(level, place);
        if (stand == null || !level.isLoaded(stand) || !level.isLoaded(citizen.blockPosition())) {
            return false;
        }
        if (citizen.blockPosition().distSqr(stand) <= GATHER_RADIUS * GATHER_RADIUS) {
            return true;
        }
        Path path = citizen.getNavigation().createPath(stand, 0);
        return path != null;
    }

    static BlockPos standNear(ServerLevel level, BuildingInstance place) {
        if (level == null || place == null) {
            return null;
        }
        BlockPos anchor = place.anchorPos();
        if (standable(level, anchor)) {
            return anchor;
        }
        for (int r = 1; r <= 3; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos candidate = anchor.offset(dx, 0, dz);
                    if (standable(level, candidate)) {
                        return candidate;
                    }
                    BlockPos below = candidate.below();
                    if (standable(level, below)) {
                        return below;
                    }
                    BlockPos above = candidate.above();
                    if (standable(level, above)) {
                        return above;
                    }
                }
            }
        }
        return anchor;
    }

    private static boolean standable(ServerLevel level, BlockPos pos) {
        return level.isLoaded(pos)
                && level.getBlockState(pos).isAir()
                && level.getBlockState(pos.above()).isAir()
                && !level.getBlockState(pos.below()).isAir();
    }

    private static void releaseIdle(ServerLevel level, CitizenRecord record) {
        if (record == null) {
            return;
        }
        String activity = record.activity == null ? "" : record.activity;
        if (!(activity.contains("聚会") || activity.contains("集会"))) {
            return;
        }
        record.activity = "在城镇内闲逛";
        if (level == null) {
            return;
        }
        CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
        if (entity != null) {
            entity.getNavigation().stop();
            entity.setActivity("在城镇内闲逛");
        }
    }

    private static void drive(ServerLevel level, CitizenEntity entity, CitizenRecord record, BuildingInstance place) {
        if (gatheredAt(level, record, place)) {
            entity.getNavigation().stop();
            String arrived = arriveActivity(place);
            entity.setActivity(arrived);
            record.activity = arrived;
            return;
        }
        BlockPos stand = standNear(level, place);
        BlockPos anchor = stand == null ? place.anchorPos() : stand;
        entity.getNavigation().moveTo(anchor.getX() + 0.5D, anchor.getY(), anchor.getZ() + 0.5D, 0.65D);
        String walking = walkActivity(place);
        entity.setActivity(walking);
        record.activity = walking;
    }

    static String walkActivity(BuildingInstance place) {
        if (BuildingType.isKind(place.typeId, "market")) {
            return "去市场聚会";
        }
        if (BuildingType.isKind(place.typeId, "inn")) {
            return "去旅馆聚会";
        }
        return "去大厅集会";
    }

    static String arriveActivity(BuildingInstance place) {
        if (BuildingType.isKind(place.typeId, "market")) {
            return "在市场聚会";
        }
        if (BuildingType.isKind(place.typeId, "inn")) {
            return "在旅馆聚会";
        }
        return "在大厅集会";
    }
}
