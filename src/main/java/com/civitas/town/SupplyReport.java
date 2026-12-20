package com.civitas.town;

import com.civitas.ai.mc.NewTownLive;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.stream.Collectors;

/** Shared, read-only view of next-step demand. Missing quantities belong to the group, never each site. */
public final class SupplyReport {
    private SupplyReport() {}

    public static boolean allowed(ServerPlayer player, Town town) {
        Member member = town == null ? null : town.members.get(player.getUUID());
        return member != null && member.role == Member.Role.FOUNDER && player.getUUID().equals(town.founder)
                && player.serverLevel().dimension().equals(town.dimension);
    }

    public static ListTag groups(ServerPlayer player, Town town) {
        ListTag result = new ListTag();
        if (!allowed(player, town)) return result;
        var level = player.serverLevel();
        var groups = NewTownLive.sharedSupplyLines(level, town).stream().collect(Collectors.groupingBy(
                NewTownLive.SupplyLine::item, LinkedHashMap::new, Collectors.toList()));
        if (groups.isEmpty()) return result;
        var warehouse = TownStorage.warehouseContainers(level, town);
        groups.forEach((item, lines) -> {
            CompoundTag group = new CompoundTag();
            ListTag sites = new ListTag();
            int transit = 0;
            for (var line : lines) {
                var site = line.site();
                CompoundTag row = new CompoundTag();
                row.putString("location", site.typeName() + " (" + site.originX + ", " + site.originY + ", " + site.originZ + ")");
                row.putBoolean("carried", line.inTransit());
                if (line.inTransit()) transit++;
                sites.add(row);
            }
            int stock = TownStorage.count(warehouse, item);
            int missing = Math.max(0, lines.size() - transit - stock);
            group.putString("item", item);
            group.put("sites", sites);
            group.putInt("transit", transit);
            group.putInt("stock", stock);
            group.putInt("missing", missing);
            if (missing > 0) {
                BlockPos box = NewTownLive.supplyBox(level, town, warehouse, item);
                if (box != null) group.putString("box", box.toShortString());
            }
            result.add(group);
        });
        return result;
    }
}
