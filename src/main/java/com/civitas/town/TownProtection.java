package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.level.BlockEvent;

/** Protects registered functional building anchors from ordinary player breaking. */
public final class TownProtection {
    private TownProtection() {
    }

    public static void onBreak(BlockEvent.BreakEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        TownSavedData data = TownSavedData.getIfPresent(level.getServer());
        if (data == null) {
            return;
        }
        BlockPos pos = event.getPos();
        for (Town town : data.towns()) {
            if (!town.dimension.equals(level.dimension())) {
                continue;
            }
            for (BuildingInstance building : town.buildingList()) {
                if (building.anchorPos().equals(pos)) {
                    event.setCanceled(true);
                    if (event.getPlayer() instanceof ServerPlayer player) {
                        player.sendSystemMessage(Component.literal("§c建筑功能方块受城镇保护。"));
                    }
                    return;
                }
            }
        }
    }
}
