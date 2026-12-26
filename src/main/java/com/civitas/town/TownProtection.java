package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.level.BlockEvent;

/** Building protection for player breaks and creeper explosions. */
public final class TownProtection {
    private TownProtection() {
    }

    public static void onDetonate(net.neoforged.neoforge.event.level.ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level)
                || !(event.getExplosion().getDirectSourceEntity() instanceof net.minecraft.world.entity.monster.Creeper)
                || event.getAffectedBlocks().isEmpty()) return;
        var data = TownSavedData.getIfPresent(level.getServer());
        if (data == null) return;
        for (Town town : data.towns()) {
            if (!town.dimension.equals(level.dimension())) continue;
            for (var b : town.buildingList()) {
                if (b.type() == null || b.status == null || b.status == BuildingStatus.PLANNED
                        || b.status == BuildingStatus.DESTROYED || b.status == BuildingStatus.ABANDONED) continue;
                int[] size = b.footprint();
                var front = SitePlots.outsideEntrance(b);
                event.getAffectedBlocks().removeIf(p -> protectedFromCreeper(p, b, size, front));
            }
        }
    }

    private static boolean protectedFromCreeper(BlockPos p, BuildingInstance b, int[] size, BlockPos front) {
        int x = p.getX(), y = p.getY(), z = p.getZ();
        if (b.hasSiteChest && Math.abs(x - b.siteChestX) <= 3 && Math.abs(z - b.siteChestZ) <= 3
                && Math.abs(y - b.siteChestY) <= 3) return true;
        if (Math.abs(x - front.getX()) <= 2 && Math.abs(z - front.getZ()) <= 2
                && Math.abs(y - front.getY()) <= 5) return true;
        return y >= b.originY - 2 && y < b.originY + b.type().sizeY()
                && x >= b.originX - 1 && x <= b.originX + size[0]
                && z >= b.originZ - 1 && z <= b.originZ + size[1];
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
