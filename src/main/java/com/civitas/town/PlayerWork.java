package com.civitas.town;

import com.civitas.data.BuildingType;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/** Synchronous player work. Only committed output counts towards contribution. */
final class PlayerWork {
    private PlayerWork() {}

    private record Plot(BuildingInstance farm, BlockPos pos, CropBlock crop) {}

    private static Plot ripe(ServerPlayer player, Town town) {
        ServerLevel level = player.serverLevel();
        Plot best = null;
        double distance = 36;
        for (var farm : town.buildings.values()) {
            if (!farm.isOperational() || !BuildingType.isKind(farm.typeId, "farm") || farm.type() == null) continue;
            for (var step : farm.type().buildSteps(farm.level)) {
                if (!step.state().is(Blocks.WHEAT) && !step.state().is(Blocks.CARROTS)) continue;
                BlockPos pos = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
                double d = player.distanceToSqr(Vec3.atCenterOf(pos));
                if (d > distance || !level.isLoaded(pos) || !farm.contains(pos)
                        || !level.getBlockState(pos.below()).is(Blocks.FARMLAND)) continue;
                var state = level.getBlockState(pos);
                if (!state.is(step.state().getBlock()) || !(state.getBlock() instanceof CropBlock crop)
                        || !crop.isMaxAge(state) || !level.mayInteract(player, pos)) continue;
                if (town.buildings.values().stream().anyMatch(b -> b != farm && b.contains(pos))) continue;
                best = new Plot(farm, pos, crop);
                distance = d;
            }
        }
        return best;
    }

    private static List<Container> barrels(ServerLevel level, BuildingInstance farm) {
        List<Container> boxes = new ArrayList<>();
        for (var step : farm.type().buildSteps(farm.level)) {
            if (!step.state().is(Blocks.BARREL)) continue;
            var pos = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
            if (level.isLoaded(pos) && level.getBlockState(pos).is(Blocks.BARREL)
                    && level.getBlockEntity(pos) instanceof Container box && !boxes.contains(box)) boxes.add(box);
        }
        return boxes;
    }

    static int harvest(ServerPlayer player, Town town) {
        var hoe = player.getMainHandItem();
        if (!(hoe.getItem() instanceof HoeItem)) return reject(player, "请主手持锄头收割。");
        Plot plot = ripe(player, town);
        if (plot == null) return reject(player, "六格内没有可收割的成熟农场作物。");
        ServerLevel level = player.serverLevel();
        var drops = Block.getDrops(level.getBlockState(plot.pos), level, plot.pos, null, player, hoe);
        var seed = plot.crop == Blocks.WHEAT ? Items.WHEAT_SEEDS : Items.CARROT;
        boolean sow = false;
        int harvested = 0;
        for (ItemStack stack : drops) {
            if (!sow && stack.is(seed)) {
                stack.shrink(1);
                sow = true;
            }
            if (stack.is(Items.WHEAT) || stack.is(Items.CARROT)) harvested += stack.getCount();
        }
        if (harvested == 0) return reject(player, "本次无可入库收成。");

        // Fit the entire batch, including excess seeds, before touching the plot.
        var boxes = barrels(level, plot.farm);
        List<Container> preview = new ArrayList<>();
        for (var box : boxes) {
            var copy = new SimpleContainer(box.getContainerSize());
            for (int i = 0; i < box.getContainerSize(); i++) copy.setItem(i, box.getItem(i).copy());
            preview.add(copy);
        }
        for (var stack : drops) {
            if (TownStorage.insertUnreserved(preview, stack) != 0) return reject(player, "农场木桶空间不足，作物保留。");
        }
        var next = sow ? plot.crop.getStateForAge(0) : Blocks.AIR.defaultBlockState();
        if (!level.setBlockAndUpdate(plot.pos, next)) return reject(player, "收割未成功。");
        for (var stack : drops) TownStorage.insertUnreserved(boxes, stack);
        hoe.hurtAndBreak(1, player, EquipmentSlot.MAINHAND);
        TownManager.msg(player, "§a收成 " + harvested + " 件已存入农场木桶，" + (sow ? "已补种。" : "未获得种子。"));
        return harvested;
    }

    private static int reject(ServerPlayer player, String text) {
        TownManager.msg(player, "§e" + text);
        return 0;
    }
}
