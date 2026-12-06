package com.civitas.city;

import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.CitizenRecord;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

import java.util.UUID;

/** One claim per site task. Shared stations and sawing go through here. */
public final class SiteBoard {
    private SiteBoard() {
    }

    public static boolean claim(BuildingInstance site, String key, UUID citizenId, long now, long ticks) {
        if (site == null || key == null || citizenId == null) {
            return false;
        }
        UUID owner = site.taskOwner.get(key);
        long until = site.taskUntil.getOrDefault(key, 0L);
        if (owner != null && !owner.equals(citizenId) && until > now) {
            return false;
        }
        site.taskOwner.put(key, citizenId);
        site.taskUntil.put(key, now + ticks);
        return true;
    }

    public static int countTables(ServerLevel level, BuildingInstance site, int radius) {
        if (level == null || site == null) {
            return 0;
        }
        BlockPos origin = site.corePos();
        int count = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -3; dy <= 6; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    public static int tablesInHands(Town town, ServerLevel level) {
        if (town == null) {
            return 0;
        }
        int count = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            CitizenEntity citizen = TownManager.getCitizenPublic(level, record.entityId);
            if (citizen == null) {
                continue;
            }
            count += held(citizen, "minecraft:crafting_table");
        }
        return count;
    }

    public static int held(CitizenEntity citizen, String itemId) {
        if (citizen == null) {
            return 0;
        }
        int count = citizen.countItem(itemId);
        var key = net.minecraft.resources.ResourceLocation.tryParse(itemId);
        if (key != null && key.equals(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(
                citizen.getMainHandItem().getItem()))) {
            count += citizen.getMainHandItem().getCount();
        }
        if (key != null && key.equals(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(
                citizen.getOffhandItem().getItem()))) {
            count += citizen.getOffhandItem().getCount();
        }
        return count;
    }
}
