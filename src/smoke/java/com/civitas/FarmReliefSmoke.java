package com.civitas;

import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.flat.*;
import net.minecraft.world.phys.AABB;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.UUID;
import java.util.List;
import java.util.Optional;

/** Only the warehouse, worker position, household budget distribution and hunger are fixture inputs. */
final class FarmReliefSmoke {
    private BlockPos start;
    private ItemEntity apple;
    private CitizenEntity diner, sibling;
    private int leaves, elapsed, total, eaten;
    private CitizenRecord record, other;

    static FlatLevelSource forest(Registry<Biome> biomes) {
        var flat = new FlatLevelGeneratorSettings(Optional.empty(), biomes.getHolderOrThrow(Biomes.FOREST), List.of());
        flat.getLayersInfo().add(new FlatLayerInfo(1, Blocks.BEDROCK));
        flat.getLayersInfo().add(new FlatLayerInfo(63, Blocks.DIRT));
        flat.getLayersInfo().add(new FlatLayerInfo(1, Blocks.GRASS_BLOCK));
        flat.updateLayers();
        flat.setDecoration();
        return new FlatLevelSource(flat);
    }

    boolean gather(ServerLevel level, ServerPlayer player, int tick) {
        require(tick < 300, "apple pickup timeout");
        if (start == null) {
            start = player.blockPosition();
            player.setGameMode(GameType.SURVIVAL);
            require(player.getInventory().countItem(Items.APPLE) == 0, "unexpected apple");
            for (var pos : BlockPos.betweenClosed(new BlockPos(start.getX()-42, 2, start.getZ()-42),
                    new BlockPos(start.getX()+42, 12, start.getZ()+42))) {
                if (!level.hasChunkAt(pos) || !level.getBlockState(pos).is(Blocks.OAK_LEAVES)
                        || !level.isEmptyBlock(pos.above()) || !level.isEmptyBlock(pos.above(2))) continue;
                player.teleportTo(pos.getX()+0.5, pos.getY()+1, pos.getZ()+0.5);
                if (!player.gameMode.destroyBlock(pos.immutable())) continue;
                leaves++;
                var drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(2),
                        item -> item.getItem().is(Items.APPLE));
                if (!drops.isEmpty()) {
                    apple = drops.getFirst();
                    break;
                }
            }
            require(apple != null, "no apple dropped from " + leaves + " exposed oak leaves");
        }
        if (player.getInventory().countItem(Items.APPLE) == 0) {
            player.teleportTo(apple.getX(), apple.getY(), apple.getZ());
            apple.playerTouch(player);
            return false;
        }
        player.teleportTo(start.getX()+0.5, start.getY(), start.getZ()+0.5);
        return true;
    }

    void bind(ServerLevel level, Town town, ServerPlayer player) {
        require(TownManager.foodCount(level, town) == 0 && player.getInventory().countItem(Items.APPLE) == 1,
                "expected one collected apple and empty warehouse");
        var action = new CompoundTag();
        action.putString("action", "deposit_food");
        TownManager.handleAction(player, action);
        require(player.getInventory().countItem(Items.APPLE) == 0 && TownManager.foodCount(level, town) == 1
                && TownManager.warehouseCount(level, town, "minecraft:apple") == 1, "deposit failed");
        player.getFoodData().setFoodLevel(10);
        action.putString("action", "eat");
        TownManager.handleAction(player, action);
        require(player.getFoodData().getFoodLevel() == 10 && TownManager.foodCount(level, town) == 0
                && player.getInventory().countItem(Items.APPLE) == 1, "claim must only transfer");
        action.putString("action", "deposit_food");
        TownManager.handleAction(player, action);
        require(player.getInventory().countItem(Items.APPLE) == 0 && TownManager.foodCount(level, town) == 1,
                "redeposit failed");
        var box = TownStorage.warehouseContainers(level, town).stream().filter(c -> TownStorage.mealSlot(c)>=0)
                .findFirst().orElseThrow();
        var pos = ((BlockEntity)box).getBlockPos();
        var people = town.aliveCitizens().iterator();
        record = people.next();
        other = people.next();
        diner = TownManager.getCitizenPublic(level, record.entityId);
        sibling = TownManager.getCitizenPublic(level, other.entityId);
        total = diner.savings() + sibling.savings();
        require(total >= 4, "insufficient initial cash");
        budget(4);
        town.reliefEnabled = true;
        diner.setHunger(record.hunger = 10);
        for (var p : BlockPos.betweenClosed(pos.offset(-2,-1,-2), pos.offset(2,1,2))) {
            if (!level.isEmptyBlock(p) || !level.isEmptyBlock(p.above()) || !level.getBlockState(p.below()).isSolid()) continue;
            diner.moveTo(p.getX()+0.5,p.getY(),p.getZ()+0.5);
            if (CitizenBlocks.inReach(diner,pos)) return;
        }
        throw new IllegalStateException("no space at meal box");
    }

    private void budget(int yuan) {
        diner.setSavings(record.savings = yuan);
        sibling.setSavings(other.savings = total-yuan);
        require(MarketManager.funds(diner) == yuan, "unexpected pocket money");
    }

    String tick(ServerLevel level, Town town, String run) throws IOException {
        elapsed++;
        int meals = TownManager.foodCount(level, town);
        require(elapsed < 800, "no meal hunger=" + diner.hunger() + " worker=" + diner.blockPosition());
        require(diner.savings()+sibling.savings() == total, "cash changed");
        if (elapsed <= 60) {
            require(meals == 1 && diner.hunger() <= 10, "unauthorized meal at " + elapsed);
            if (elapsed == 30) {
                town.reliefEnabled = false;
                budget(3);
            }
            if (elapsed == 60) town.reliefEnabled = true;
            return null;
        }
        require(MarketManager.funds(diner) == 3, "relief charged");
        if (meals == 1 && eaten == 0) return null;
        require(meals == 0 && TownManager.warehouseCount(level,town,"minecraft:apple") == 0
                && diner.hunger() >= 50 && diner.hunger() <= 55 && record.hunger == diner.hunger(),
                "invalid meal hunger=" + diner.hunger() + " record=" + record.hunger + " stock=" + meals);
        if (eaten == 0) {
            require(diner.hunger() == 55, "wrong initial restoration");
            eaten = elapsed;
        }
        // Observe one natural 200-tick decrement before saving, away from the next boundary.
        if (elapsed-eaten < 80 || elapsed < 220) return null;
        require(diner.hunger() == 54, "expected exactly one natural hunger decrement");
        require(level.getServer().tickRateManager().tickrate() == 20, "expected normal speed");
        Files.write(Path.of("relief-" + run + ".txt"), List.of(town.id.toString(), town.warehouse().id.toString(),
                record.entityId.toString(), other.entityId.toString(), String.valueOf(total), String.valueOf(diner.hunger())));
        return "PASS FARM-RELIEF STOP restart fixture ready " + run + " NEW leaves=" + leaves
                + " apples=1->0 hunger=10->55->" + diner.hunger() + " cash=3 blocked=4,disabled tick=" + eaten;
    }

    String reopen(ServerLevel level, Town town, String id) throws IOException {
        if (elapsed++ == 0) {
            var receipt = Files.readAllLines(Path.of("relief-" + id + ".txt"));
            require(town.id.toString().equals(receipt.get(0)) && town.warehouse().id.toString().equals(receipt.get(1)),
                    "wrong town or warehouse");
            record = town.citizens.get(UUID.fromString(receipt.get(2)));
            other = town.citizens.get(UUID.fromString(receipt.get(3)));
            diner = TownManager.getCitizenPublic(level, record.entityId);
            sibling = TownManager.getCitizenPublic(level, other.entityId);
            total = Integer.parseInt(receipt.get(4));
            require(diner.hunger() == Integer.parseInt(receipt.get(5)), "hunger changed across save");
        }
        require(level.getServer().tickRateManager().tickrate() == 20 && town.reliefEnabled
                && !TownStorage.warehouseContainers(level, town).isEmpty()
                && TownManager.foodCount(level, town) == 0 && TownManager.warehouseCount(level,town,"minecraft:apple") == 0
                && MarketManager.funds(diner) == 3 && diner.savings()+sibling.savings() == total
                && diner.hunger() == record.hunger && diner.hunger() == 54,
                "relief state lost or replayed");
        return elapsed < 100 ? null : "PASS FARM-RELIEF RESTART " + id + " stock=0 cash=3 hunger=" + diner.hunger();
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
