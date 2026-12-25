package com.civitas.town;

import com.civitas.entity.CitizenEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

/** Player interactions never claim an NPC task or change its navigation or cargo. */
public final class PlayerSocial {
    private PlayerSocial() {}

    private record Visit(Town town, CitizenRecord record, CitizenEntity entity) {}

    private static Town memberTown(ServerPlayer player) {
        Town town = TownSavedData.get(player.server).findTownOfPlayer(player.getUUID());
        if (town == null || !town.isMember(player.getUUID()) || player.isSpectator() || !player.isAlive()
                || !town.dimension.equals(player.level().dimension())) {
            reject(player, "请在自己的城镇与市民互动。");
            return null;
        }
        return town;
    }

    private static Visit visit(ServerPlayer player, String name) {
        Town town = memberTown(player);
        if (town == null) return null;
        Visit match = null;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (!name.equals(record.name) && !name.equals(record.entityId.toString())) continue;
            CitizenEntity entity = TownManager.getCitizenPublic(player.serverLevel(), record.entityId);
            if (entity == null || !entity.isAlive() || !town.id.equals(entity.townId())
                    || player.distanceToSqr(entity) > 16 || !player.hasLineOfSight(entity)) continue;
            if (match != null) {
                reject(player, "附近有同名市民，请单独靠近其中一人。");
                return null;
            }
            match = new Visit(town, record, entity);
        }
        if (match == null) {
            reject(player, "请在四格内面对可见的本镇市民，并核对姓名。");
            return null;
        }
        if (CitizenGathering.busy(town, match.record, player.serverLevel())) {
            reject(player, "这位市民正在忙，请稍后再来。");
            return null;
        }
        return match;
    }

    public static int gift(ServerPlayer player, String name) {
        Visit visit = visit(player, name);
        if (visit == null) return 0;
        var hand = player.getMainHandItem();
        if (!hand.is(Items.POPPY)) return reject(player, "请在主手拿一朵虞美人。");
        long now = player.serverLevel().getGameTime();
        if (visit.record.giftUntil > now) return reject(player, "上次收到的花还很新鲜。");
        hand.shrink(1);
        visit.record.giftUntil = now + 24000L;
        int mood = CitizenHappiness.apply(player.serverLevel(), visit.town, visit.record);
        TownManager.markDirty(player.serverLevel());
        TownManager.msg(player, "§a" + visit.record.name + " 收到了虞美人，满意度加成 5 持续一个游戏日，当前 " + mood + "。");
        return 1;
    }

    public static int meal(ServerPlayer player, String name) {
        Visit visit = visit(player, name);
        if (visit == null) return 0;
        var bread = player.getMainHandItem();
        if (!bread.is(Items.BREAD) || bread.getCount() < 2) return reject(player, "共餐需要主手持有两个面包。");
        if (!player.getFoodData().needsFood()) return reject(player, "你已经吃饱了。");
        if (visit.entity.hunger() >= 100) return reject(player, "这位市民已经吃饱了。");

        // Use the live citizen as the source, then update the town's view immediately.
        bread.shrink(2);
        player.getFoodData().eat(5, 0.6F);
        visit.entity.setHunger(visit.entity.hunger() + 45);
        visit.record.hunger = visit.entity.hunger();
        CitizenHappiness.apply(player.serverLevel(), visit.town, visit.record);
        TownManager.markDirty(player.serverLevel());
        TownManager.msg(player, "§a与 " + visit.record.name + " 共餐，各吃了一个面包。饱食度：你 "
                + player.getFoodData().getFoodLevel() + "/20，市民 " + visit.record.hunger + "/100。");
        return 1;
    }

    public static int join(ServerPlayer player) {
        return join(player, null);
    }

    private static java.util.List<CitizenRecord> guests(Town town, net.minecraft.server.level.ServerLevel level,
                                                         BuildingInstance place) {
        return town.aliveCitizens().stream()
                .filter(c -> place.id.equals(c.gatherPlaceId) && !CitizenGathering.busy(town, c, level))
                .filter(c -> CitizenGathering.gatheredAt(level, c, place)).toList();
    }

    static void gathering(ServerPlayer player, Town town, net.minecraft.nbt.CompoundTag tag) {
        if (!town.id.toString().equals(tag.getString("townId")) || memberTown(player) != town) return;
        var level = player.serverLevel();
        boolean attempt = "join".equals(tag.getString("arg"));
        boolean joined = attempt && join(player, tag.getString("target")) == 1;
        var reply = TownManager.createSnapshot(player, town);
        var list = new net.minecraft.nbt.ListTag();
        boolean allowed = TownDecrees.gatheringAllowed(town, level.getDayTime());
        boolean attended = town.members.get(player.getUUID()).lastGatheringDay >= CitizenMigration.minecraftDay(level.getDayTime());
        for (var place : CitizenGathering.publicPlaces(town)) {
            var row = new net.minecraft.nbt.CompoundTag();
            var pos = place.anchorPos();
            row.putString("id", place.id.toString());
            row.putString("name", place.typeName());
            row.putString("pos", pos.toShortString());
            boolean here = CitizenGathering.atPlace(level, player.blockPosition(), place);
            int count = guests(town, level, place).size();
            row.putInt("guests", count);
            row.putBoolean("ready", allowed && !attended && here && count >= 2);
            row.putString("state", !here ? "请到场" : count < 2 ? "等候市民" : "已到场");
            list.add(row);
        }
        reply.put("gatherings", list);
        reply.putString("gatherStatus", joined ? "参加成功，已记入编年" : attended ? "今天已经参加过集会"
                : !allowed ? "法令或宵禁期间禁止集会" : attempt ? "现场已变化，请重新确认" : "到场后刷新，至少需要两位空闲市民");
        com.civitas.network.CivitasNetwork.sendSnapshot(player, reply);
    }

    private static int join(ServerPlayer player, String target) {
        Town town = memberTown(player);
        if (town == null) return 0;
        var level = player.serverLevel();
        if (!TownDecrees.gatheringAllowed(town, level.getDayTime())) {
            return reject(player, "当前法令不允许聚集。");
        }
        long day = CitizenMigration.minecraftDay(level.getDayTime());
        Member member = town.members.get(player.getUUID());
        if (member.lastGatheringDay >= day) return reject(player, "今天已经参加过集会了。");

        var places = CitizenGathering.publicPlaces(town);
        places.sort(java.util.Comparator.comparingDouble(p -> player.blockPosition().distSqr(p.anchorPos())));
        for (BuildingInstance place : places) {
            if (target != null && !place.id.toString().equals(target)) continue;
            if (!CitizenGathering.atPlace(level, player.blockPosition(), place)) continue;
            var guests = guests(town, level, place);
            if (guests.size() < 2) continue;
            int improved = 0;
            for (int i = 0; i < guests.size(); i++) {
                for (int j = i + 1; j < guests.size(); j++) {
                    var a = guests.get(i).entityId;
                    var b = guests.get(j).entityId;
                    int before = CitizenRelations.score(town, a, b);
                    int after = CitizenRelations.applyDelta(town, a, b, CitizenGathering.GATHER_GAIN, day);
                    if (after > before) improved++;
                }
            }
            member.lastGatheringDay = day;
            CitizenHappiness.refreshTown(level, town);
            String text = player.getGameProfile().getName() + " 与 " + guests.size() + " 位市民在 "
                    + place.typeName() + " 参加集会，" + improved + " 对市民关系改善。";
            TownChronicle.record(level, town, "gathering", "gathering:" + player.getUUID() + ":" + day, text);
            TownManager.markDirty(level);
            TownManager.msg(player, "§a" + text);
            return 1;
        }
        return reject(player, "请到至少两名空闲市民已经聚集的市场、旅馆或市政厅。");
    }

    private static int reject(ServerPlayer player, String reason) {
        TownManager.msg(player, "§c" + reason);
        return 0;
    }
}
