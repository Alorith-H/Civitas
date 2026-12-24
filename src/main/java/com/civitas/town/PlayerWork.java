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

    private static Plot findPlot(ServerPlayer player, Town town, Block planting) {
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
                var crop = (CropBlock) step.state().getBlock();
                if (planting == null) {
                    if (!state.is(crop) || !crop.isMaxAge(state)) continue;
                } else if (crop != planting || !state.isAir() || !crop.defaultBlockState().canSurvive(level, pos)) {
                    continue;
                }
                if (!level.mayInteract(player, pos)) continue;
                if (town.buildings.values().stream().anyMatch(b -> b != farm && b.contains(pos))) continue;
                best = new Plot(farm, pos, crop);
                distance = d;
            }
        }
        return best;
    }

    private static List<Container> boxes(ServerLevel level, BuildingInstance building, boolean barrelsOnly) {
        List<Container> boxes = new ArrayList<>();
        for (var step : building.type().buildSteps(building.level)) {
            if (!step.state().is(Blocks.BARREL) && (barrelsOnly || !step.state().is(Blocks.CHEST))) continue;
            var pos = TownStructures.worldPos(building, step.x(), step.y(), step.z());
            if (level.isLoaded(pos) && level.getBlockState(pos).is(step.state().getBlock())
                    && level.getBlockEntity(pos) instanceof Container box && !boxes.contains(box)) boxes.add(box);
        }
        return boxes;
    }

    static boolean canHelp(Town town, Member member, com.civitas.data.JobType job) {
        if (member == null || job == null || job.id().toString().equals(member.jobId)) return false;
        return switch (job.action()) {
            case FARM, HAUL -> town.workers(job.id().toString()) < town.jobSlots(job.id());
            default -> false;
        };
    }

    private static boolean output(BuildingInstance source, ItemStack stack) {
        if (stack.isEmpty() || TownStorage.isReserved(stack)) return false;
        if (BuildingType.isKind(source.typeId, "bakery")) return stack.is(Items.BREAD);
        if (BuildingType.isKind(source.typeId, "farm")) {
            return stack.is(Items.WHEAT) || stack.is(Items.CARROT) || stack.is(Items.WHEAT_SEEDS);
        }
        return true;
    }

    static int haul(ServerPlayer player, Town town) {
        ServerLevel level = player.serverLevel();
        var sample = player.getMainHandItem();
        var sources = town.buildings.values().stream()
                .filter(b -> b.isOperational() && b.type() != null && !b.type().storage()
                        && "production".equals(b.type().category()))
                .filter(b -> player.distanceToSqr(Vec3.atCenterOf(b.corePos())) <= 24 * 24)
                .sorted(java.util.Comparator.comparingDouble(b -> player.distanceToSqr(Vec3.atCenterOf(b.corePos()))))
                .toList();
        if (sources.isEmpty()) return reject(player, "请靠近二十四格内的运营产地。");
        List<Container> warehouse = new ArrayList<>();
        for (var b : town.buildings.values()) {
            if (b.isOperational() && b.type() != null && b.type().storage()) warehouse.addAll(boxes(level, b, false));
        }
        if (warehouse.isEmpty()) return reject(player, "没有可用的仓库箱桶。");
        boolean matched = false;
        for (var source : sources) {
            for (var box : boxes(level, source, false)) {
                if (warehouse.contains(box)) continue;
                for (int i = 0; i < box.getContainerSize(); i++) {
                    var stack = box.getItem(i);
                    if (!output(source, stack) || (!sample.isEmpty() && !stack.is(sample.getItem()))) continue;
                    matched = true;
                    int count = Math.min(16, stack.getCount());
                    var batch = stack.copyWithCount(count);
                    int moved = count - TownStorage.insertUnreserved(warehouse, batch);
                    if (moved == 0) continue;
                    // Both ends are real chest/barrel slots on the same server thread.
                    box.removeItem(i, moved);
                    box.setChanged();
                    TownManager.msg(player, "§a从" + source.typeName() + "搬入仓库：" + batch.getHoverName().getString()
                            + " × " + moved + "，贡献 +" + moved + "。");
                    return moved;
                }
            }
        }
        return reject(player, matched ? "仓库放不下这些货物。" : "没有匹配的产物，空手工作可自动选货。");
    }

    private static ItemStack supply(List<Container> boxes, net.minecraft.world.item.Item item, int limit) {
        for (var box : boxes) {
            for (int slot = 0; slot < box.getContainerSize(); slot++) {
                var stack = box.getItem(slot);
                if (!stack.is(item) || TownStorage.isReserved(stack)) continue;
                ItemStack taken = box.removeItem(slot, Math.min(limit, stack.getCount()));
                box.setChanged();
                return taken;
            }
        }
        return ItemStack.EMPTY;
    }

    static int smelt(ServerPlayer player, Town town) {
        var level = player.serverLevel();
        var warehouse = town.buildings.values().stream()
                .filter(b -> b.isOperational() && b.type() != null && b.type().storage() && b.contains(player.blockPosition()))
                .findFirst().orElse(null);
        if (warehouse == null) return reject(player, "请进入运营仓库，在普通熔炉旁工作。");
        var origin = player.blockPosition();
        var pos = BlockPos.betweenClosedStream(origin.offset(-4, -4, -4), origin.offset(4, 4, 4))
                .filter(p -> warehouse.contains(p) && p.distSqr(origin) <= 16 && level.isLoaded(p)
                        && level.getBlockState(p).is(Blocks.FURNACE) && level.mayInteract(player, p))
                .map(BlockPos::immutable).min(java.util.Comparator.comparingDouble(origin::distSqr)).orElse(null);
        if (pos == null || !(level.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace)) {
            return reject(player, "请在仓库内放置普通熔炉，靠近四格内再工作。");
        }
        var storage = boxes(level, warehouse, false);
        var output = furnace.getItem(2);
        if (!output.isEmpty()) {
            if (TownStorage.isReserved(output)) return reject(player, "熔炉成品已保留。");
            int moved = output.getCount() - TownStorage.insertUnreserved(storage, output);
            if (moved == 0) return reject(player, "仓库已满，成品留在炉内。");
            furnace.removeItem(2, moved);
            furnace.setChanged();
            TownManager.msg(player, "§a熔炉成品入仓 " + moved + " 件，贡献 +" + moved + "。");
            return moved;
        }
        var input = furnace.getItem(0);
        if (TownStorage.isReserved(input)) return reject(player, "炉内原料已保留。");
        var fuel = furnace.getItem(1);
        boolean burning = level.getBlockState(pos).getValue(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT);
        if (TownStorage.isReserved(fuel)) return reject(player, "燃料已保留。");
        boolean needFuel = !burning && fuel.isEmpty();
        var fuelItem = TownStorage.count(storage, "minecraft:coal") > 0 ? Items.COAL : Items.CHARCOAL;
        if (needFuel && fuelItem == Items.CHARCOAL && TownStorage.count(storage, "minecraft:charcoal") == 0) {
            return reject(player, "仓库缺少煤炭或木炭。");
        }
        var materials = List.of(Items.RAW_IRON, Items.SAND, Items.COBBLESTONE, Items.STONE);
        if (!input.isEmpty()) {
            if (!needFuel) return reject(player, "炉内已有原料和热源，请等待烧制。");
            if (!materials.contains(input.getItem())) return reject(player, "该原料请手动补充燃料。");
            furnace.setItem(1, supply(storage, fuelItem, 1));
            furnace.setChanged();
            TownManager.msg(player, "§a已给冷炉补充一份" + fuelItem.getDescription().getString() + "。");
            return 0;
        }
        var sample = player.getMainHandItem();
        for (var item : materials) {
            if (!sample.isEmpty() && !sample.is(item)) continue;
            var batch = supply(storage, item, 8);
            if (batch.isEmpty()) continue;
            if (needFuel) furnace.setItem(1, supply(storage, fuelItem, 1));
            furnace.setItem(0, batch);
            furnace.setChanged();
            TownManager.msg(player, "§a装炉 " + batch.getCount() + " 件。烧制后再次工作收取成品。");
            return 0;
        }
        return reject(player, "仓库缺少匹配原料。空手自动选择，或持粗铁、沙子、圆石、石头指定。");
    }

    static int extract(ServerPlayer player, Town town, boolean mining) {
        var level = player.serverLevel();
        var tool = player.getMainHandItem();
        if (player.isCreative()) return reject(player, "创造模式不结算采集贡献。");
        if (mining ? !(tool.getItem() instanceof net.minecraft.world.item.PickaxeItem)
                : !(tool.getItem() instanceof net.minecraft.world.item.AxeItem)) {
            return reject(player, mining ? "请主手持镐。" : "请主手持斧。");
        }
        var hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        if (!(hit instanceof net.minecraft.world.phys.BlockHitResult block)
                || hit.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) {
            return reject(player, "请靠近并瞄准要采集的方块。");
        }
        BlockPos pos = block.getBlockPos();
        if (!level.isLoaded(pos) || !level.mayInteract(player, pos)
                || !level.getWorldBorder().isWithinBounds(pos)
                || !pos.atY(town.center.getY()).closerThan(town.center, town.radius + 1.0)) {
            return reject(player, "目标不在本镇可作业范围内。");
        }
        for (var nearby : TownSavedData.get(player.server).towns()) {
            if (nearby.dimension.equals(level.dimension())
                    && nearby.buildings.values().stream().anyMatch(b -> b.contains(pos))) {
                return reject(player, "建筑与工地范围内不能采集。");
            }
        }
        var state = level.getBlockState(pos);
        if (mining) {
            boolean inMine = town.buildings.values().stream().anyMatch(b -> b.isOperational()
                    && BuildingType.isKind(b.typeId, "mine") && Math.abs(pos.getX() - b.corePos().getX()) <= 10
                    && Math.abs(pos.getZ() - b.corePos().getZ()) <= 10 && Math.abs(pos.getY() - b.corePos().getY()) <= 4);
            if (!inMine || !TownManager.isMineableOre(state)) return reject(player, "请瞄准运营矿场周边的矿石或岩石。");
            if (!player.hasCorrectToolForDrops(state)) return reject(player, "镐的等级不足，矿石已保留。");
        } else {
            if (town.jobSlots("civitas:lumberjack") == 0) return reject(player, "伐木场已停用。");
            String wanted = TownManager.wantedLogType(level, town);
            if (!TownManager.isLog(state) || !net.minecraft.core.registries.BuiltInRegistries.BLOCK
                    .getKey(state.getBlock()).toString().equals(wanted)) {
                return reject(player, "当前需要 " + wanted + "，请瞄准对应原木。");
            }
        }
        // Let the normal player break path handle protection, tool wear, enchantments and drops.
        if (!player.gameMode.destroyBlock(pos) || level.getBlockState(pos).is(state.getBlock())) {
            return reject(player, "采集未成功。");
        }
        TownManager.msg(player, "§a已采集 " + state.getBlock().getName().getString() + "，贡献 +1，请拾取掉落物。");
        return 1;
    }

    static int farm(ServerPlayer player, Town town) {
        var hand = player.getMainHandItem();
        if (hand.is(Items.WHEAT_SEEDS) || hand.is(Items.CARROT)) {
            if (TownStorage.isReserved(hand)) return reject(player, "不会播种已命名的保留物品。");
            Plot plot = findPlot(player, town, hand.is(Items.CARROT) ? Blocks.CARROTS : Blocks.WHEAT);
            if (plot == null) return reject(player, "六格内没有适合该种子的空耕地。");
            if (!player.serverLevel().setBlockAndUpdate(plot.pos, plot.crop.getStateForAge(0))) {
                return reject(player, "播种未成功。");
            }
            hand.shrink(1);
            TownManager.msg(player, "§a已播种 " + plot.crop.getName().getString() + "，收成入桶时计贡献。");
            return 0;
        }
        return harvest(player, town);
    }

    private static int harvest(ServerPlayer player, Town town) {
        var hoe = player.getMainHandItem();
        if (!(hoe.getItem() instanceof HoeItem)) return reject(player, "请主手持锄头收割，或手持小麦种子、胡萝卜播种。");
        Plot plot = findPlot(player, town, null);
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
        var boxes = boxes(level, plot.farm, true);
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
