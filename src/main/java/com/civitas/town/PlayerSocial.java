package com.civitas.town;

import com.civitas.entity.CitizenEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

/** Player interactions never claim an NPC task or change its navigation or cargo. */
public final class PlayerSocial {
    private PlayerSocial() {}

    private record Visit(Town town, CitizenRecord record, CitizenEntity entity) {}

    private static Visit visit(ServerPlayer player, String name) {
        Town town = TownSavedData.get(player.server).findTownOfPlayer(player.getUUID());
        if (town == null || !town.isMember(player.getUUID()) || player.isSpectator() || !player.isAlive()
                || !town.dimension.equals(player.level().dimension())) {
            reject(player, "请在自己的城镇与市民互动。");
            return null;
        }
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
        TownManager.msg(player, "§a" + name + " 收到了虞美人，满意度加成 5 持续一个游戏日，当前 " + mood + "。");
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

    private static int reject(ServerPlayer player, String reason) {
        TownManager.msg(player, "§c" + reason);
        return 0;
    }
}
