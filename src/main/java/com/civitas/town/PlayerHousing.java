package com.civitas.town;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerPlayer;

/** A residence is a bed assignment. Moving never changes the deed or the occupants of another bed. */
final class PlayerHousing {
    private PlayerHousing() {}

    private static int capacity(BuildingInstance home) {
        var type = home.type();
        return !home.isOperational() || type == null || type.lodging() ? 0 : type.effectiveHousing(home.level);
    }

    private static String current(Member member) {
        return member.homeId == null ? "" : member.homeId.toString();
    }

    static void describe(Town town, Member member, CompoundTag tag) {
        var occupancy = town.homeOccupancy();
        ListTag rows = new ListTag();
        for (var b : town.buildings.values()) {
            int beds = capacity(b);
            if (beds <= 0) continue;
            var row = new CompoundTag();
            row.putString("id", b.id.toString());
            row.putString("name", b.typeName() + " Lv." + b.level);
            row.putString("pos", b.corePos().toShortString());
            row.putInt("beds", beds);
            row.putInt("used", occupancy.getOrDefault(b.id, 0));
            rows.add(row);
        }
        tag.put("homes", rows);
        tag.putString("homeId", current(member));
        tag.putBoolean("autoHousing", member.autoHousing);
    }

    static String change(ServerPlayer player, Town town, CompoundTag tag) {
        var member = town.members.get(player.getUUID());
        if (member == null || player.isSpectator() || !player.isAlive()
                || !town.dimension.equals(player.level().dimension())
                || !town.id.toString().equals(tag.getString("townId"))
                || !tag.contains("from", 8) || !current(member).equals(tag.getString("from"))) {
            return "城镇、身份或住所已变化，请刷新。";
        }
        String action = tag.getString("arg");
        String result;
        switch (action) {
            case "move" -> {
                String id = tag.getString("target");
                var next = town.buildings.values().stream().filter(b -> b.id.toString().equals(id)).findFirst().orElse(null);
                if (next == null || capacity(next) <= 0) return "这处住宅已不可用。";
                if (next.id.equals(member.homeId)) return "已住在这里。";
                if (town.occupants(next.id) >= capacity(next)) return "住宅已满，原住所保留。";
                member.homeId = next.id;
                result = "已入住 " + next.typeName() + "。";
            }
            case "leave" -> {
                if (member.homeId == null) return "当前没有住所。";
                member.homeId = null;
                member.autoHousing = false;
                result = "已退住，暂停自动分配。";
            }
            case "auto" -> {
                if (member.autoHousing || member.homeId != null) return "无需自动分配。";
                member.autoHousing = true;
                member.homeId = town.findFreeHouse();
                result = member.homeId == null ? "暂无空床，已开启自动分配。" : "已自动分配住所。";
            }
            case "pause" -> {
                if (!member.autoHousing || member.homeId != null) return "仅在无住所时可暂停。";
                member.autoHousing = false;
                result = "已暂停自动分配。";
            }
            default -> { return "未知住所操作。"; }
        }
        TownManager.markDirty(player.serverLevel());
        return result;
    }
}
