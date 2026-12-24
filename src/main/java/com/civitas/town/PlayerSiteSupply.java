package com.civitas.town;

import com.civitas.city.ConstructionManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Deposit only the item selected by the player, against the live outstanding bill. */
final class PlayerSiteSupply {
    private PlayerSiteSupply() {}

    private static boolean active(BuildingInstance site) {
        return site != null && site.type() != null && site.hasSiteChest && switch (site.status) {
            case CONSTRUCTION, UNDER_CONSTRUCTION, AWAITING_MATERIALS, UPGRADING -> true;
            default -> false;
        };
    }

    private static BlockPos box(BuildingInstance site) {
        return new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
    }

    static void describe(CompoundTag row, BuildingInstance site) {
        row.putString("siteId", site.id.toString());
        if (active(site)) {
            row.putLong("supplyBox", box(site).asLong());
            row.putString("boxPos", box(site).toShortString());
        }
    }

    static String deposit(ServerPlayer player, Town town, CompoundTag request) {
        var level = player.serverLevel();
        if (!town.id.toString().equals(request.getString("townId")) || !town.isMember(player.getUUID())
                || !town.dimension.equals(level.dimension()) || player.isSpectator() || !player.isAlive()) {
            return "城镇或成员身份已变更。";
        }
        var site = town.buildings.values().stream()
                .filter(b -> b.id.toString().equals(request.getString("target"))).findFirst().orElse(null);
        if (!active(site) || !request.contains("box", 4) || request.getLong("box") != box(site).asLong()) {
            return "工地或补料箱已变化，请刷新。";
        }
        var pos = box(site);
        if (!level.isLoaded(pos) || player.distanceToSqr(Vec3.atCenterOf(pos)) > 36
                || !level.mayInteract(player, pos)) return "请靠近工地箱六格内补料。";
        if (!(level.getBlockEntity(pos) instanceof ChestBlockEntity)
                && !(level.getBlockEntity(pos) instanceof BarrelBlockEntity)) return "工地箱不可用。";
        var held = player.getMainHandItem();
        var key = BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
        if (held.isEmpty() || TownStorage.isReserved(held) || !key.equals(request.getString("arg"))) {
            return "请手持未命名的所需材料。";
        }
        var bill = ConstructionManager.outstanding(level, site);
        int need = TownManager.missingMaterials(level, town, site, bill).getOrDefault(key, 0);
        if (need <= 0) return "此材料已足够或不在清单内。";
        var boxes = TownStorage.siteContainers(level, site);
        var sample = held.copyWithCount(1);
        int moved = move(boxes, held, need);
        if (request.getBoolean("batch")) {
            for (var stack : player.getInventory().items) {
                if (moved >= need) break;
                if (stack != held && ItemStack.isSameItemSameComponents(stack, sample)) {
                    moved += move(boxes, stack, need - moved);
                }
            }
        }
        if (moved == 0) return "工地箱已满，未扣材料。";
        player.getInventory().setChanged();
        return "已补 " + sample.getHoverName().getString() + " × " + moved + "，还缺 " + (need - moved) + "。";
    }

    private static int move(List<Container> boxes, ItemStack source, int limit) {
        int count = Math.min(source.getCount(), limit);
        int moved = count - TownStorage.insertUnreserved(boxes, source.copyWithCount(count));
        source.shrink(moved);
        return moved;
    }
}
