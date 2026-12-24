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
            boolean upgrading = b.status == BuildingStatus.UPGRADING && b.type() != null
                    && !b.type().lodging() && b.type().effectiveHousing(b.level) > 0;
            if (beds <= 0 && !upgrading) continue;
            var row = new CompoundTag();
            row.putString("id", b.id.toString());
            row.putString("name", b.typeName() + " Lv." + b.level);
            row.putString("pos", b.corePos().toShortString());
            row.putInt("beds", upgrading ? b.type().effectiveHousing(b.level) : beds);
            row.putBoolean("upgrading", upgrading);
            row.putInt("used", occupancy.getOrDefault(b.id, 0));
            rows.add(row);
        }
        tag.put("homes", rows);
        tag.putString("homeId", current(member));
        tag.putBoolean("autoHousing", member.autoHousing);
    }

    static void handle(ServerPlayer player, Town town, CompoundTag tag) {
        String action = tag.getString("arg");
        if (!action.equals("plan") && !action.equals("supply") && !action.equals("upgrade")) {
            String message = change(player, town, tag);
            var reply = TownManager.createSnapshot(player, town);
            reply.putString("homeNotice", message);
            com.civitas.network.CivitasNetwork.sendSnapshot(player, reply);
            return;
        }
        var member = town.members.get(player.getUUID());
        String selected = tag.getString("home");
        var home = town.buildings.values().stream().filter(b -> b.id.toString().equals(selected)).findFirst().orElse(null);
        var level = player.serverLevel();
        CompoundTag plan = new CompoundTag();
        String result;
        if (member == null || home == null || !current(member).equals(tag.getString("from"))
                || (!home.id.equals(member.homeId) && !town.isManager(player.getUUID()))
                || home.type() == null || home.type().lodging() || home.type().effectiveHousing(home.level) <= 0
                || !town.id.toString().equals(tag.getString("townId")) || player.isSpectator() || !player.isAlive()
                || !town.dimension.equals(level.dimension())) {
            result = "住所或身份已变化，请刷新。";
        } else {
            result = manageUpgrade(player, town, home, tag, plan);
        }
        var reply = TownManager.createSnapshot(player, town);
        if (!plan.isEmpty()) reply.put("homePlan", plan);
        reply.putString("homeNotice", result);
        com.civitas.network.CivitasNetwork.sendSnapshot(player, reply);
    }

    private static String manageUpgrade(ServerPlayer player, Town town, BuildingInstance home,
                                        CompoundTag tag, CompoundTag plan) {
        var level = player.serverLevel();
        int target = home.level + 1;
        if ((home.status != BuildingStatus.COMPLETE && home.status != BuildingStatus.ACTIVE) || !home.canUpgrade()) {
            return home.status == BuildingStatus.UPGRADING ? "正在升级，进度 " + home.upgradePlaced + "/" + home.upgradeTotal
                    : "当前住宅无法升级。";
        }
        var bill = TownStructures.upgradeMaterials(home, target);
        if (bill.isEmpty()) return "没有可用升级方案。";
        var missing = TownManager.missingMaterials(level, town, home, bill);
        String result = "补料存入共享仓库，不预留。由镇长或官员开工。";
        String action = tag.getString("arg");
        if (!action.equals("plan")) {
            if (tag.getInt("level") != home.level || player.distanceToSqr(
                    net.minecraft.world.phys.Vec3.atCenterOf(home.corePos())) > 32 * 32) {
                result = "等级变化或距离过远，请在住所 32 格内操作。";
            } else if (action.equals("upgrade")) {
                if (!town.isManager(player.getUUID())) result = "需要镇长或官员权限。";
                else if (!missing.isEmpty()) result = "材料不足，暂不能开工。";
                else {
                    com.civitas.city.ConstructionManager.startUpgrade(level, town, home, target);
                    if (home.status != BuildingStatus.UPGRADING) return "升级未启动。";
                    TownManager.markDirty(level);
                    return "已开始原地升级至 " + target + " 级，可到工地页查看。";
                }
            } else {
                var held = player.getMainHandItem();
                String item = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
                int amount = Math.min(held.getCount(), missing.getOrDefault(item, 0));
                if (amount == 0 || !item.equals(tag.getString("target")) || TownStorage.isReserved(held)) {
                    result = "请主手持有仍缺少的非命名材料。";
                } else {
                    int moved = amount - TownStorage.insertUnreserved(
                            TownStorage.warehouseContainers(level, town), held.copyWithCount(amount));
                    held.shrink(moved);
                    result = moved > 0 ? "已存入共享仓库 " + moved + " 件。" : "仓库无可用空间。";
                    missing = TownManager.missingMaterials(level, town, home, bill);
                }
            }
        }
        plan.putString("id", home.id.toString());
        plan.putInt("level", home.level);
        plan.putString("pos", home.corePos().toShortString());
        plan.putBoolean("ready", missing.isEmpty());
        var rows = new ListTag();
        for (var entry : bill.entrySet()) {
            var row = new CompoundTag();
            row.putString("item", entry.getKey());
            row.putInt("required", entry.getValue());
            row.putInt("missing", missing.getOrDefault(entry.getKey(), 0));
            rows.add(row);
        }
        plan.put("materials", rows);
        return result;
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
