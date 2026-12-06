package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.data.JobType;
import com.civitas.data.PlanningRules;
import com.civitas.entity.CitizenEntity;
import com.civitas.network.CivitasNetwork;
import com.civitas.registry.CivitasRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** All server-side operations of the town loop. */
public final class TownManager {
    private static final String[] NAMES = {
            "林川", "苏禾", "周砚", "顾晚", "陆青", "沈石", "温宁", "程野",
            "叶舟", "白榆", "江岚", "许禾", "秦桑", "闻溪", "唐枣", "宁安",
            "韩棠", "方舟", "孟秋", "罗川", "夏柳", "裴野", "安然", "贺兰",
            "楚歌", "阮青", "纪云", "莫言", "蓝川", "宋微", "傅山", "简宁"
    };

    private TownManager() {
    }

    public static void markDirty(ServerLevel level) {
        TownSavedData.get(level.getServer()).setDirty();
    }

    public static void msg(ServerPlayer player, String text) {
        player.sendSystemMessage(Component.literal(text));
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("civitas", path);
    }

    public static void openNearest(ServerPlayer player) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            town = data.findNear(player.serverLevel().dimension(), player.getX(), player.getZ(), 96.0D);
        }
        if (town == null) {
            msg(player, "§e附近没有 Civitas 城镇。请使用奠基契约或 /civitas found <名称>。");
            return;
        }
        openOverview(player, town);
    }

    public static void openOverview(ServerPlayer player, Town town) {
        CivitasNetwork.sendSnapshot(player, createSnapshot(player, town));
    }

    // ------------------------------------------------------------------
    // Founding
    // ------------------------------------------------------------------

    public static boolean foundTown(ServerPlayer player, BlockPos clicked) {
        return foundTown(player, clicked, null);
    }

    public static boolean foundTown(ServerPlayer player, BlockPos clicked, String requestedName) {
        ServerLevel level = player.serverLevel();
        TownSavedData data = TownSavedData.get(player.server);
        if (data.findTownOfPlayer(player.getUUID()) != null) {
            msg(player, "§c你已经属于一座城镇。第一版每个玩家只能建立/加入一座城镇。");
            return false;
        }
        BlockPos center = player.blockPosition().relative(player.getDirection(), 8);
        Town existing = data.findNear(level.dimension(), center.getX(), center.getZ(), 96.0D);
        if (existing != null) {
            msg(player, "§c这里离 “" + existing.name + "” 太近，请换一个地方奠基。");
            return false;
        }
        BuildingType hall = CivitasData.buildingOrNull(id("town_hall"));
        if (hall == null) {
            msg(player, "§c建筑数据未加载（town_hall 缺失）。请检查数据包并重新加载世界。");
            return false;
        }

        int centerY = TownStructures.surfaceY(level, center.getX(), center.getZ());
        center = new BlockPos(center.getX(), centerY, center.getZ());
        String townName = requestedName == null || requestedName.isBlank()
                ? player.getName().getString() + "的城镇" : requestedName.trim();
        if (townName.length() > 32) {
            townName = townName.substring(0, 32);
        }
        prepareTownSite(level, center, 40, centerY);
        Town town = new Town(UUID.randomUUID(), townName, player.getUUID(), level.dimension(), center);
        PlanningRules rules = CivitasData.rules();
        town.radius = rules.territoryRadius();

        if (!placeStarterLayout(level, town)) {
            msg(player, "§c初始建筑摆放失败，请换一块更开阔平整的地方。");
            return false;
        }
        BuildingInstance hallBuilding = town.townHall();
        if (hallBuilding == null) {
            msg(player, "§c大厅建造失败，请换一块更平整的地方。");
            return false;
        }

        seedStarterStock(level, town);
        TownEconomy.seedStarterTreasury(level, town);
        BuildingInstance mine = town.mine();
        if (mine != null) {
            TownStructures.prepareMine(level, town, mine);
        }
        BuildingInstance lumber = town.lumberCamp();
        if (lumber != null) {
            TownStructures.ensureLumberGrove(level, town, lumber);
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.typeId.equals(id("farm"))) {
                TownStructures.decorateFarmYard(level, town, building);
            } else if (building.typeId.equals(id("market"))) {
                TownStructures.decorateMarketYard(level, town, building);
            } else if (building.typeId.equals(id("warehouse"))) {
                TownStructures.decorateWarehouseYard(level, town, building);
            } else if (building.typeId.equals(id("builder_hut"))) {
                TownStructures.decorateBuilderYard(level, town, building);
            } else if (building.type() != null && "housing".equals(building.type().category())) {
                TownStructures.decorateHouseYard(level, town, building);
            }
        }

        Member founder = new Member(player.getUUID(), player.getName().getString(), Member.Role.FOUNDER);
        founder.joinedAt = level.getGameTime();
        UUID playerHome = town.findFreeHouse();
        founder.homeId = playerHome;
        town.members.put(player.getUUID(), founder);

        int spawned = 0;
        spawned += spawnCitizen(level, town, "civitas:farmer", "初始农民") != null ? 1 : 0;
        spawned += spawnCitizen(level, town, "civitas:builder", "初始建筑工") != null ? 1 : 0;
        spawned += spawnCitizen(level, town, "civitas:hauler", "初始搬运工") != null ? 1 : 0;
        spawned += spawnCitizen(level, town, "civitas:miner", "初始矿工") != null ? 1 : 0;
        spawned += spawnCitizen(level, town, "civitas:lumberjack", "初始伐木工") != null ? 1 : 0;
        spawned += spawnCitizen(level, town, "civitas:merchant", "初始商人") != null ? 1 : 0;
        TownEconomy.linkStarterRelations(town);
        for (CitizenRecord record : town.aliveCitizens()) {
            record.homeId = null;
            record.tenure = "";
            TownEconomy.assignHomeSmart(level, town, record);
        }

        town.lastWageDay = Banknotes.wageSlot(level.getDayTime());
        town.lastMigrationTick = level.getGameTime();
        town.lastPlanTick = level.getGameTime() - rules.planIntervalTicks();
        town.nextCitizenVariant = spawned;
        data.add(town);
        data.setDirty();

        msg(player, "§a城镇 “" + town.name + "” 已奠基！");
        msg(player, "§7大厅位于 §f" + hallBuilding.corePos().getX() + ", "
                + hallBuilding.corePos().getY() + ", " + hallBuilding.corePos().getZ()
                + "§7。右键城镇核心或使用 §f城镇手册 §7打开总览。");
        msg(player, "§7已生成 " + spawned + " 名市民；仓库存有初始物资。先用 §f/civitas supplies §7可再补一批。");
        msg(player, "§7仓库与市场都是真实木桶，可直接打开存取；市民会自己合成工具并工作。");
        Civitas.LOGGER.info("Town {} founded at {} by {}", town.name, center, player.getName().getString());
        openOverview(player, town);
        return true;
    }

    /** All starter goods enter real barrels; no numeric stock is ever used. */
    private static void seedStarterStock(ServerLevel level, Town town) {
        Map<String, Integer> stock = new LinkedHashMap<>();
        stock.put("minecraft:oak_planks", 320);
        stock.put("minecraft:oak_log", 128);
        stock.put("minecraft:oak_stairs", 160);
        stock.put("minecraft:oak_door", 8);
        stock.put("minecraft:glass_pane", 64);
        stock.put("minecraft:red_bed", 8);
        stock.put("minecraft:cobblestone", 320);
        stock.put("minecraft:spruce_planks", 96);
        stock.put("minecraft:spruce_log", 64);
        stock.put("minecraft:spruce_stairs", 80);
        stock.put("minecraft:spruce_door", 4);
        stock.put("minecraft:birch_planks", 64);
        stock.put("minecraft:birch_log", 32);
        stock.put("minecraft:birch_stairs", 48);
        stock.put("minecraft:birch_door", 2);
        stock.put("minecraft:stone_bricks", 48);
        stock.put("minecraft:smooth_stone", 32);
        stock.put("minecraft:glass", 16);
        stock.put("minecraft:lantern", 16);
        stock.put("minecraft:oak_slab", 48);
        stock.put("minecraft:spruce_slab", 32);
        stock.put("minecraft:birch_slab", 24);
        stock.put("minecraft:stone_brick_slab", 24);
        stock.put("minecraft:campfire", 8);
        stock.put("minecraft:stonecutter", 2);
        stock.put("minecraft:grindstone", 2);
        stock.put("minecraft:furnace", 2);
        stock.put("minecraft:smoker", 2);
        stock.put("minecraft:lectern", 1);
        stock.put("minecraft:bookshelf", 4);
        stock.put("minecraft:loom", 2);
        stock.put("minecraft:anvil", 2);
        stock.put("minecraft:ladder", 4);
        stock.put("minecraft:stripped_oak_log", 8);
        stock.put("minecraft:cobblestone_wall", 8);
        stock.put("minecraft:chest", 4);
        stock.put("minecraft:carved_pumpkin", 2);
        stock.put("minecraft:bell", 1);
        stock.put("minecraft:iron_bars", 16);
        stock.put("minecraft:cauldron", 2);
        stock.put("minecraft:oak_fence", 48);
        stock.put("minecraft:oak_fence_gate", 4);
        stock.put("minecraft:composter", 2);
        stock.put("minecraft:hay_block", 8);
        stock.put("minecraft:red_carpet", 24);
        stock.put("minecraft:brown_carpet", 16);
        stock.put("minecraft:white_carpet", 24);
        stock.put("minecraft:cyan_carpet", 16);
        stock.put("minecraft:green_carpet", 16);
        stock.put("minecraft:light_gray_carpet", 32);
        stock.put("minecraft:brown_bed", 8);
        stock.put("minecraft:smooth_stone", 64);
        stock.put("minecraft:quartz_block", 32);
        stock.put("minecraft:quartz_slab", 24);
        stock.put("minecraft:quartz_stairs", 16);
        stock.put("minecraft:sea_lantern", 8);
        stock.put("minecraft:bookshelf", 16);
        stock.put("minecraft:flower_pot", 8);
        stock.put("minecraft:wheat_seeds", 64);
        stock.put("minecraft:dirt", 192);
        stock.put("minecraft:water_bucket", 2);
        stock.put("minecraft:crafting_table", 2);
        stock.put("minecraft:barrel", 12);
        stock.put("minecraft:stick", 64);
        stock.put("minecraft:bread", 16);
        stock.put("minecraft:wheat", 16);
        stock.put("minecraft:carrot", 16);
        stock.put("minecraft:torch", 24);
        stock.put("minecraft:coal", 16);
        stock.put("minecraft:iron_ingot", 8);
        stock.put("minecraft:oak_sapling", 8);
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        for (Map.Entry<String, Integer> entry : stock.entrySet()) {
            ResourceLocation id = ResourceLocation.tryParse(entry.getKey());
            Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
            if (item == null || item == Blocks.AIR.asItem()) {
                continue;
            }
            int leftover = TownStorage.insert(warehouse, new ItemStack(item, entry.getValue()));
            if (leftover > 0) {
                BuildingInstance warehouseBuilding = town.warehouse();
                BlockPos drop = warehouseBuilding == null ? town.center.above(2)
                        : warehouseBuilding.corePos().above(2);
                level.addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(level,
                        drop.getX() + 0.5D, drop.getY(), drop.getZ() + 0.5D,
                        new ItemStack(item, leftover)));
            }
        }
        Banknotes.pour(warehouse, 128);
        // Market stock is real too: take food out of the warehouse and put it in market barrels.
        Map<String, Integer> marketSeed = new LinkedHashMap<>();
        marketSeed.put("minecraft:bread", 4);
        marketSeed.put("minecraft:wheat", 4);
        marketSeed.put("minecraft:carrot", 4);
        marketSeed.put("minecraft:oak_log", 4);
        marketSeed.put("minecraft:coal", 4);
        marketSeed.put("minecraft:iron_ingot", 2);
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        for (Map.Entry<String, Integer> entry : marketSeed.entrySet()) {
            ItemStack goods = TownStorage.extract(warehouse, entry.getKey(), entry.getValue());
            if (goods.isEmpty()) {
                continue;
            }
            int leftover = TownStorage.insert(marketContainers, goods);
            if (leftover > 0) {
                TownStorage.insert(warehouse, goods.copyWithCount(leftover));
            }
        }
        Banknotes.Cash floatCash = Banknotes.take(warehouse, 20);
        if (floatCash != null) {
            List<ItemStack> unfitted = Banknotes.put(marketContainers, floatCash.paid());
            Banknotes.put(warehouse, unfitted);
            Banknotes.put(warehouse, floatCash.looseChange());
        }
        town.stockMigrated = true;
        Civitas.LOGGER.info("Seeded real starter barrels for town {} ({} warehouse slots, {} market slots)",
                town.name, warehouse.size(), marketContainers.size());
    }

    private static BuildingInstance instantBuildAtOffset(ServerLevel level, Town town, String path,
                                                         int dx, int dz, int facing, String reason) {
        BuildingType type = CivitasData.buildingOrNull(id(path));
        if (type == null) {
            Civitas.LOGGER.warn("Starter building {} missing from data packs", path);
            return null;
        }
        return instantBuild(level, town, type, town.center.getX() + dx, town.center.getZ() + dz, facing, reason);
    }

    /**
     * Grade a starter site that stays flat under the buildings, then slopes
     * out to meet the natural hillside or shoreline. The old hard circular
     * cut left floating dirt and trees at the rim; the blend ring and a
     * floating-block sweep are there to avoid that.
     */
    private static void prepareTownSite(ServerLevel level, BlockPos center, int radius, int baseY) {
        int coreRadius = radius;
        int outerRadius = radius + 16;
        int cleared = 0;
        int outerSq = outerRadius * outerRadius;
        for (int dx = -outerRadius; dx <= outerRadius; dx++) {
            for (int dz = -outerRadius; dz <= outerRadius; dz++) {
                int distSq = dx * dx + dz * dz;
                if (distSq > outerSq) {
                    continue;
                }
                int x = center.getX() + dx;
                int z = center.getZ() + dz;
                BlockPos probe = new BlockPos(x, baseY, z);
                if (!level.hasChunkAt(probe)) {
                    continue;
                }
                int natural = TownStructures.surfaceY(level, x, z);
                double dist = Math.sqrt(distSq);
                double t = 0.0D;
                if (dist > coreRadius) {
                    t = (dist - coreRadius) / (double) (outerRadius - coreRadius);
                    t = t * t * (3.0D - 2.0D * t);
                }
                int target = (int) Math.round(baseY + (natural - baseY) * t);
                target = Math.max(level.getMinBuildHeight() + 3, target);
                cleared += gradeColumn(level, x, z, target, natural);
            }
        }
        int stripped = stripFloatingTerrain(level, center, outerRadius + 6);
        Civitas.LOGGER.info("Prepared Civitas starter site at {} ({} blocks graded, {} floating blocks removed)",
                center, cleared, stripped);
    }

    /**
     * Shape one column so the walking surface sits at {@code standY}. Water
     * columns become a short sand beach and are not filled into a land pier.
     */
    private static int gradeColumn(ServerLevel level, int x, int z, int standY, int naturalY) {
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState dirt = Blocks.DIRT.defaultBlockState();
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        BlockState sand = Blocks.SAND.defaultBlockState();
        BlockState stone = Blocks.STONE.defaultBlockState();
        int changed = 0;
        boolean watery = columnTouchesWater(level, x, z, naturalY);
        int clearTop = Math.max(Math.max(naturalY, standY) + 16, standY + 8);
        for (int y = standY; y <= clearTop; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState existing = level.getBlockState(pos);
            if (existing.isAir()) {
                continue;
            }
            if (watery && !existing.getFluidState().isEmpty() && y < naturalY) {
                continue;
            }
            level.setBlock(pos, air, 2);
            changed++;
        }
        int groundY = standY - 1;
        if (watery && groundY >= naturalY - 1) {
            // Keep the shoreline at the water surface instead of paving over it.
            groundY = Math.min(groundY, naturalY - 2);
        }
        int fillDownTo = groundY - 6;
        for (int y = groundY; y >= fillDownTo; y--) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState existing = level.getBlockState(pos);
            boolean empty = existing.isAir() || !existing.getFluidState().isEmpty()
                    || existing.is(Blocks.GRASS_BLOCK) || existing.is(Blocks.SAND)
                    || existing.is(Blocks.DIRT) || existing.is(Blocks.SHORT_GRASS)
                    || existing.is(Blocks.TALL_GRASS);
            if (!empty && y < groundY) {
                break;
            }
            BlockState fill;
            if (y == groundY) {
                fill = watery ? sand : grass;
            } else if (y <= groundY - 4) {
                fill = stone;
            } else {
                fill = watery ? sand : dirt;
            }
            if (existing != fill) {
                level.setBlock(pos, fill, 2);
                changed++;
            }
        }
        return changed;
    }

    private static boolean columnTouchesWater(ServerLevel level, int x, int z, int naturalY) {
        for (int y = naturalY + 2; y >= naturalY - 4; y--) {
            if (!level.getBlockState(new BlockPos(x, y, z)).getFluidState().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** Shave dirt, grass, logs and leaves that were left hanging after the grade. */
    private static int stripFloatingTerrain(ServerLevel level, BlockPos center, int radius) {
        int stripped = 0;
        int minY = Math.max(level.getMinBuildHeight() + 1, center.getY() - 24);
        int maxY = center.getY() + 32;
        for (int pass = 0; pass < 3; pass++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx * dx + dz * dz > radius * radius) {
                        continue;
                    }
                    int x = center.getX() + dx;
                    int z = center.getZ() + dz;
                    if (!level.hasChunkAt(new BlockPos(x, center.getY(), z))) {
                        continue;
                    }
                    for (int y = minY; y <= maxY; y++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        BlockState state = level.getBlockState(pos);
                        if (!isLooseTerrain(state)) {
                            continue;
                        }
                        BlockState below = level.getBlockState(pos.below());
                        if (below.isAir() || !below.getFluidState().isEmpty() || isLooseLeaves(below)) {
                            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                            stripped++;
                        }
                    }
                }
            }
        }
        return stripped;
    }

    private static boolean isLooseLeaves(BlockState state) {
        return state.is(net.minecraft.tags.BlockTags.LEAVES);
    }

    private static boolean isLooseTerrain(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.ROOTED_DIRT) || state.is(Blocks.PODZOL) || state.is(Blocks.SAND)
                || state.is(Blocks.SNOW) || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
                || state.is(Blocks.FERN) || state.is(net.minecraft.tags.BlockTags.LEAVES)
                || state.is(net.minecraft.tags.BlockTags.LOGS) || state.is(net.minecraft.tags.BlockTags.FLOWERS);
    }


    private static boolean placeStarterLayout(ServerLevel level, Town town) {
        BuildingType hall = CivitasData.buildingOrNull(id("town_hall"));
        if (hall == null) {
            return false;
        }
        if (instantBuild(level, town, hall, town.center.getX(), town.center.getZ(), 0, "初始大厅") == null) {
            return false;
        }
        // Doors face the central paths. Gaps are large enough that footprints never touch.
        Object[][] layout = {
                {"house", -20, 10, 1, "初始橡木双人宅"},
                {"house_birch", 20, 10, 3, "初始白桦小宅"},
                {"house_spruce", -22, -10, 1, "初始云杉木屋"},
                {"house_stone", 22, -10, 3, "初始石砖雅居"},
                {"house_family", 0, -28, 0, "初始四人宅"},
                {"inn", 0, 28, 2, "初始旅馆"},
                {"warehouse", -28, -28, 0, "初始仓库"},
                {"farm", 28, 28, 2, "初始农田"},
                {"builder_hut", 28, -28, 0, "初始建造工棚"},
                {"market", -28, 28, 2, "初始市场"},
                {"mine", 32, 0, 3, "初始矿场"},
                {"lumber_camp", -32, 0, 1, "初始伐木场"},
        };
        for (Object[] row : layout) {
            if (instantBuildAtOffset(level, town, (String) row[0], (Integer) row[1], (Integer) row[2],
                    (Integer) row[3], (String) row[4]) == null) {
                Civitas.LOGGER.warn("Starter {} could not be placed", row[0]);
            }
        }
        TownStructures.paveTownRoads(level, town);
        TownStructures.paveTownPlaza(level, town);
        return town.townHall() != null;
    }

    public static int relayoutTown(ServerPlayer player, Town town) {
        ServerLevel level = player.serverLevel();
        java.util.ArrayList<ItemStack> saved = new java.util.ArrayList<>();
        for (BuildingInstance building : town.buildings.values()) {
            for (Container container : TownStorage.containersOf(level, building)) {
                for (int i = 0; i < container.getContainerSize(); i++) {
                    ItemStack stack = container.getItem(i);
                    if (!stack.isEmpty()) {
                        saved.add(stack.copy());
                        container.setItem(i, ItemStack.EMPTY);
                    }
                }
            }
        }
        for (BuildingInstance building : new java.util.ArrayList<>(town.buildings.values())) {
            TownStructures.clearSite(level, building);
            level.setBlockAndUpdate(building.corePos(), Blocks.AIR.defaultBlockState());
        }
        town.buildings.clear();
        town.proposals.clear();
        prepareTownSite(level, town.center, 40, town.center.getY());
        if (!placeStarterLayout(level, town)) {
            msg(player, "§c重新排布失败，未能放下大厅。箱内物品已尝试送回仓库。");
        }
        BuildingInstance mine = town.mine();
        if (mine != null) {
            TownStructures.prepareMine(level, town, mine);
        }
        BuildingInstance lumber = town.lumberCamp();
        if (lumber != null) {
            TownStructures.ensureLumberGrove(level, town, lumber);
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.typeId.equals(id("farm"))) {
                TownStructures.decorateFarmYard(level, town, building);
            } else if (building.typeId.equals(id("market"))) {
                TownStructures.decorateMarketYard(level, town, building);
            } else if (building.typeId.equals(id("warehouse"))) {
                TownStructures.decorateWarehouseYard(level, town, building);
            } else if (building.typeId.equals(id("builder_hut"))) {
                TownStructures.decorateBuilderYard(level, town, building);
            } else if (building.type() != null && "housing".equals(building.type().category())) {
                TownStructures.decorateHouseYard(level, town, building);
            }
        }
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        for (ItemStack stack : saved) {
            int leftover = TownStorage.insert(warehouse, stack);
            if (leftover > 0) {
                BlockPos drop = town.center.above(2);
                level.addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(level,
                        drop.getX() + 0.5D, drop.getY(), drop.getZ() + 0.5D,
                        stack.copyWithCount(leftover)));
            }
        }
        town.stockMigrated = true;
        for (CitizenRecord record : town.citizens.values()) {
            record.homeId = town.findFreeHouse();
        }
        for (Member member : town.members.values()) {
            member.homeId = town.findFreeHouse();
        }
        net.minecraft.world.phys.AABB area = new net.minecraft.world.phys.AABB(
                town.center.getX() - town.radius, town.center.getY() - 32, town.center.getZ() - town.radius,
                town.center.getX() + town.radius, town.center.getY() + 32, town.center.getZ() + town.radius);
        int parade = 0;
        for (var entity : level.getEntitiesOfClass(com.civitas.entity.CitizenEntity.class, area)) {
            if (!town.id.equals(entity.townId())) {
                continue;
            }
            java.util.UUID home = town.findFreeHouse();
            entity.setHomeId(home);
            // The rebuild can leave someone inside a new wall. Put them back on
            // open ground here. CitizenGoal.fail() still never teleports.
            BlockPos spot = findParadeSpot(level, town, parade++);
            entity.getNavigation().stop();
            entity.moveTo(spot.getX() + 0.5D, spot.getY(), spot.getZ() + 0.5D, entity.getYRot(), 0.0F);
            entity.setActivity("重排后站在路面上");
            Civitas.LOGGER.info("Relayout parked {} on the street at {}", entity.citizenName(), spot);
        }
        markDirty(level);
        msg(player, "§a已按新的村庄布局重排建筑：地板与路面齐平，房屋互不重叠，住宅里有床，台地边缘坡向周围地形。箱内存货已转移到仓库。");
        return town.buildings.size();
    }

    private static BuildingInstance instantBuild(ServerLevel level, Town town, BuildingType type,
                                                 int centerX, int centerZ, int facing, String reason) {
        int[] size = type.rotateSize(facing);
        int originX = centerX - size[0] / 2;
        int originZ = centerZ - size[1] / 2;
        int originY = TownStructures.groundY(level, centerX, centerZ);
        if (TownStructures.overlaps(town, type, originX, originY, originZ, facing,
                Math.max(3, CivitasData.rules().minDistanceBetweenBuildings()), null)
                || TownStructures.doorBlocked(town, type, originX, originY, originZ, facing)) {
            Civitas.LOGGER.warn("Refusing overlapping starter {} at {},{},{}", type.name(), originX, originY, originZ);
            return null;
        }
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(),
                originX, originY, originZ, facing, BuildingStatus.COMPLETE);
        building.totalSteps = type.buildSteps().size();
        building.createdTick = level.getGameTime();
        TownStructures.placeInstant(level, building);
        building.landPaid = true; // municipal / starter — no citizen land fee
        town.buildings.put(building.id, building);
        Civitas.LOGGER.info("Placed starter {} for town at {}", type.name(), building.corePos());
        return building;
    }

    // ------------------------------------------------------------------
    // Citizens
    // ------------------------------------------------------------------

    private static String nextName(Town town) {
        int variant = town.nextCitizenVariant++;
        if (variant < NAMES.length) {
            return NAMES[variant];
        }
        return NAMES[variant % NAMES.length] + (variant / NAMES.length + 1);
    }

    private static CitizenEntity spawnCitizen(ServerLevel level, Town town, String preferredJob, String reason) {
        String name = nextName(town);
        String job = preferredJob;
        if (job == null || job.isBlank()) {
            job = chooseJobGap(town).map(JobType::id).map(ResourceLocation::toString).orElse("");
        }
        if (!job.isBlank() && !town.hasFreeJobSlot(job)) {
            job = chooseJobGap(town).map(JobType::id).map(ResourceLocation::toString).orElse("");
        }
        CitizenEntity entity = CitizenEntity.create(level, town.id, name, town.nextCitizenVariant, job, null);
        if (entity == null) {
            return null;
        }
        BlockPos spawn = findSpawnPos(level, town);
        entity.moveTo(spawn.getX() + 0.5D, spawn.getY() + 0.05D, spawn.getZ() + 0.5D,
                level.getRandom().nextFloat() * 360.0F, 0.0F);
        if (!level.addFreshEntity(entity)) {
            return null;
        }
        CitizenRecord record = new CitizenRecord(entity.getUUID(), name, town.nextCitizenVariant);
        record.jobId = job;
        record.satisfaction = 60;
        int openingYuan = TownEconomy.rollOpeningFunds();
        record.savings = openingYuan;
        entity.setSavings(openingYuan);
        town.citizens.put(record.entityId, record);
        TownEconomy.assignHomeSmart(level, town, record);
        if (record.rents()) {
            record.activity = "刚迁入，暂住旅馆（启动资金 " + openingYuan + " 元）";
        } else if (record.homeId != null) {
            record.activity = "刚迁入，入住住宅（启动资金 " + openingYuan + " 元）";
        } else {
            record.activity = "刚迁入，暂无床位（启动资金 " + openingYuan + " 元）";
        }
        entity.setActivity(record.activity);
        markDirty(level);
        Civitas.LOGGER.info("Citizen {} ({}) joined town {} ({}) appearance={} arms, offline skin UUID seed",
                name, job, town.name, reason, entity.isSlim() ? "slim" : "wide");
        return entity;
    }

    private static Optional<JobType> chooseJobGap(Town town) {
        List<JobType> jobs = new ArrayList<>(CivitasData.allJobs());
        jobs.sort(Comparator.comparingInt(job -> switch (job.action()) {
            case FARM -> 0;
            case MINE -> 1;
            case LUMBER -> 2;
            case HAUL -> 3;
            case MERCHANT -> 4;
            case BUILD -> 5;
        }));
        for (JobType job : jobs) {
            if (town.jobSlots(job.id()) > town.workers(job.id().toString())) {
                return Optional.of(job);
            }
        }
        return Optional.empty();
    }

    /** An open street cell outside every building footprint. */
    private static BlockPos findParadeSpot(ServerLevel level, Town town, int slot) {
        for (int radius = 8; radius <= 22; radius++) {
            int steps = Math.max(8, radius * 6);
            for (int i = 0; i < steps; i++) {
                double angle = (i + slot * 5) * Math.PI * 2.0D / steps;
                int x = town.center.getX() + (int) Math.round(Math.cos(angle) * radius);
                int z = town.center.getZ() + (int) Math.round(Math.sin(angle) * radius);
                if (!level.hasChunkAt(new BlockPos(x, town.center.getY(), z))) {
                    continue;
                }
                int y = TownStructures.surfaceY(level, x, z);
                BlockPos pos = new BlockPos(x, y, z);
                if (!level.getBlockState(pos).isAir() || !level.getBlockState(pos.above()).isAir()) {
                    continue;
                }
                BlockState below = level.getBlockState(pos.below());
                if (below.isAir() || !below.getFluidState().isEmpty()) {
                    continue;
                }
                if (coveredByBuilding(town, pos)) {
                    continue;
                }
                return pos;
            }
        }
        return new BlockPos(town.center.getX(), TownStructures.surfaceY(level, town.center.getX(), town.center.getZ()),
                town.center.getZ());
    }

    private static boolean coveredByBuilding(Town town, BlockPos pos) {
        for (BuildingInstance building : town.buildings.values()) {
            if (building.contains(pos) || building.contains(pos.below())) {
                return true;
            }
        }
        return false;
    }

    private static BlockPos findSpawnPos(ServerLevel level, Town town) {
        RandomSource random = level.getRandom();
        for (int attempt = 0; attempt < 20; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2.0D;
            int radius = 4 + random.nextInt(6);
            int x = town.center.getX() + (int) Math.round(Math.cos(angle) * radius);
            int z = town.center.getZ() + (int) Math.round(Math.sin(angle) * radius);
            if (!level.hasChunkAt(new BlockPos(x, town.center.getY(), z))) {
                continue;
            }
            int y = TownStructures.surfaceY(level, x, z);
            BlockPos pos = new BlockPos(x, y, z);
            if (level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir()) {
                return pos;
            }
        }
        return town.center.above(2);
    }

    public static void syncCitizen(CitizenEntity citizen) {
        Town town = citizen.town();
        if (town == null) {
            return;
        }
        CitizenRecord record = town.citizens.get(citizen.getUUID());
        if (record == null) {
            return;
        }
        boolean changed = false;
        if (!record.name.equals(citizen.citizenName())) {
            record.name = citizen.citizenName();
            changed = true;
        }
        if (!record.jobId.equals(citizen.jobId())) {
            record.jobId = citizen.jobId();
            changed = true;
        }
        if ((record.homeId == null) != (citizen.homeId() == null)
                || (record.homeId != null && !record.homeId.equals(citizen.homeId()))) {
            record.homeId = citizen.homeId();
            changed = true;
        }
        // Savings: if the record was credited while the entity was unloaded
        // (daily wages), apply the pending deposit. Otherwise the live entity
        // is the source of truth.
        if (record.savings > citizen.savings()) {
            citizen.setSavings(record.savings);
            changed = true;
        } else if (record.savings != citizen.savings()) {
            record.savings = citizen.savings();
            changed = true;
        }
        if (record.hunger != citizen.hunger() || record.energy != citizen.energy()
                || !record.activity.equals(citizen.activity())) {
            changed = true;
        }
        record.hunger = citizen.hunger();
        record.energy = citizen.energy();
        record.activity = citizen.activity();
        int satisfaction = 35;
        BuildingInstance home = record.homeId == null ? null : town.findBuilding(record.homeId);
        if (home != null && home.status == BuildingStatus.COMPLETE) {
            satisfaction += 20;
        }
        if (record.jobId != null && !record.jobId.isBlank()) {
            satisfaction += 15;
        } else {
            satisfaction -= 10;
        }
        if (foodCount(citizen.level() instanceof ServerLevel serverLevel ? serverLevel : null, town) > 0) {
            satisfaction += 10;
        } else {
            satisfaction -= 20;
        }
        if (record.hunger >= 60) {
            satisfaction += 10;
        } else if (record.hunger < 30) {
            satisfaction -= 15;
        }
        if (record.activity.contains("受阻") || record.activity.contains("饥饿")) {
            satisfaction -= 10;
        }
        satisfaction = Math.max(0, Math.min(100, satisfaction));
        if (record.satisfaction != satisfaction) {
            changed = true;
        }
        record.satisfaction = satisfaction;
        citizen.setSatisfaction(satisfaction);
        if (changed) {
            if (citizen.level() instanceof ServerLevel serverLevel) {
                markDirty(serverLevel);
            }
        }
    }

    public static void addContribution(Town town, CitizenEntity citizen, int amount) {
        if (amount <= 0) {
            return;
        }
        town.totalContribution += amount;
        CitizenRecord record = town.citizens.get(citizen.getUUID());
        if (record != null) {
            record.contribution += amount;
        }
    }

    public static void onCitizenDeath(CitizenEntity citizen, net.minecraft.world.damagesource.DamageSource source) {
        Town town = citizen.town();
        if (town == null) {
            return;
        }
        CitizenRecord record = town.citizens.get(citizen.getUUID());
        if (record != null) {
            record.alive = false;
            record.activity = "已死亡";
            if (citizen.level() instanceof ServerLevel level) {
                markDirty(level);
                notifyTown(level, town, "§c市民 " + record.name + " 去世了。");
            }
        }
    }

    // ------------------------------------------------------------------
    // Tick
    // ------------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        int stride = Math.max(1, 20 / Civitas.DEV_SPEED);
        if (server.getTickCount() % stride != 0) {
            return;
        }
        TownSavedData data = TownSavedData.get(server);
        for (Town town : data.towns()) {
            ServerLevel level = server.getLevel(town.dimension);
            if (level == null) {
                continue;
            }
            tickTown(level, town);
        }
    }

    private static void tickTown(ServerLevel level, Town town) {
        long now = level.getGameTime();
        town.radius = Math.max(town.radius, CivitasData.rules().territoryRadius());
        TownStorage.ensureTownContainers(level, town);
        if (now % 200L == 0L) {
            TownStructures.ensureTownDoors(level, town);
        }

        for (BuildingInstance building : town.buildingList()) {
            if (building.status != BuildingStatus.AWAITING_MATERIALS) {
                continue;
            }
            BuildingType type = building.type();
            if (type == null) {
                continue;
            }
            Map<String, Integer> missing = missingMaterials(level, town, type.buildMaterials());
            if (missing.isEmpty()) {
                building.paidMaterials.clear();
                building.paidMaterials.putAll(type.buildMaterials());
                TownStructures.startConstruction(level, building);
                markDirty(level);
                notifyTown(level, town, "§a材料已备齐：" + type.name() + " 开始施工。");
            } else {
                ensureWaitingMarker(level, building);
            }
        }

        PlanningRules rules = CivitasData.rules();
        if (town.autoApprove) {
            for (Proposal proposal : town.proposalList()) {
                if (now - proposal.createdTick >= Math.max(1, rules.autoApproveDelayTicks() / Civitas.DEV_SPEED)) {
                    approveProposal(town, proposal.id, null, true, level);
                }
            }
        }

        if (now - town.lastPlanTick >= Math.max(1L, rules.planIntervalTicks() / Civitas.DEV_SPEED)) {
            town.lastPlanTick = now;
            maybePlan(level, town);
            markDirty(level);
        }

        if (now % 600L == 0L) {
            maintainProductionSites(level, town);
        }
        distributeWages(level, town);
        TownEconomy.collectInnRent(level, town);
        TownEconomy.radiateAspiration(town);
        tryOwnerUpgrades(level, town);
        assignHomes(level, town);
        assignJobs(level, town);
        tryMigration(level, town, now);
    }

    private static void maintainProductionSites(ServerLevel level, Town town) {
        BuildingInstance mine = town.mine();
        if (mine != null && mine.status == BuildingStatus.COMPLETE) {
            int ores = 0;
            BuildingType type = mine.type();
            if (type != null) {
                int[] size = type.rotateSize(mine.facing);
                for (int x = -6; x <= 6; x++) {
                    for (int z = -6; z <= 6; z++) {
                        for (int y = -3; y <= 3; y++) {
                            BlockPos pos = new BlockPos(mine.originX + size[0] / 2 + x,
                                    mine.originY + y, mine.originZ + size[1] / 2 + z);
                            if (level.isLoaded(pos) && (level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.COAL_ORE)
                                    || level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.IRON_ORE)
                                    || level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.COPPER_ORE))) {
                                ores++;
                            }
                        }
                    }
                }
            }
            if (ores < 6) {
                TownStructures.refillMineOres(level, town, mine, 10);
            }
        }
        BuildingInstance lumber = town.lumberCamp();
        if (lumber != null && lumber.status == BuildingStatus.COMPLETE) {
            boolean hasTree = false;
            int[] size = lumber.type() == null ? new int[]{1, 1} : lumber.type().rotateSize(lumber.facing);
            for (int x = -24; x <= 24 && !hasTree; x += 2) {
                for (int z = -24; z <= 24 && !hasTree; z += 2) {
                    BlockPos pos = new BlockPos(lumber.originX + size[0] / 2 + x,
                            lumber.originY + 2, lumber.originZ + size[1] / 2 + z);
                    if (level.isLoaded(pos) && isLog(level.getBlockState(pos))) {
                        hasTree = true;
                    }
                }
            }
            if (!hasTree) {
                TownStructures.ensureLumberGrove(level, town, lumber);
            }
        }
    }

    private static void ensureWaitingMarker(ServerLevel level, BuildingInstance building) {
        BlockPos pos = building.corePos();
        if (level.isLoaded(pos) && level.getBlockState(pos).isAir()) {
            level.setBlockAndUpdate(pos, CivitasRegistry.BLUEPRINT_MARKER.get().defaultBlockState());
        }
    }

    private static void maybePlan(ServerLevel level, Town town) {
        PlanningRules rules = CivitasData.rules();
        if (town.proposals.size() >= rules.maxPendingProposals()) {
            town.plannerStatus = "提案已满，等待审批";
            return;
        }
        BuildingType target = null;
        String reason = "";
        if (town.warehouse() == null && !pendingOrBuilding(town, id("warehouse"))) {
            target = CivitasData.buildingOrNull(id("warehouse"));
            reason = "物流中心缺失，需要一个仓库";
        } else if (town.firstCompleted(id("builder_hut")) == null
                && !pendingOrBuilding(town, id("builder_hut"))) {
            target = CivitasData.buildingOrNull(id("builder_hut"));
            reason = "没有建造工棚，需要一处施工基地";
        } else if (town.freeBeds() <= rules.housingBuffer()) {
            ResourceLocation housingId = TownEconomy.pickHousingType(town);
            BuildingType housing = CivitasData.buildingOrNull(housingId);
            int cost = TownEconomy.landCost(housing);
            if (housing != null && !pendingOrBuilding(town, housingId)
                    && !TownEconomy.pickLandBuyers(town, cost).isEmpty()) {
                target = housing;
                reason = "住房不足：已用 " + town.bedsUsed() + "/" + town.housingCapacity()
                        + "，拟建" + housing.name() + "（地价约 " + cost + " 元）";
            } else if (town.inn() == null && !pendingOrBuilding(town, id("inn"))) {
                target = CivitasData.buildingOrNull(id("inn"));
                reason = "市民买不起宅基地，需要扩建旅馆";
            }
        } else if (foodCount(level, town) < Math.max(4, town.citizenCount() * rules.foodReservePerCitizen())
                && !pendingOrBuilding(town, id("farm"))) {
            target = CivitasData.buildingOrNull(id("farm"));
            reason = "食物储备偏低：现有 " + foodCount(level, town) + " 份";
        } else if (town.mine() == null && !pendingOrBuilding(town, id("mine"))) {
            target = CivitasData.buildingOrNull(id("mine"));
            reason = "没有矿场，缺少石料与矿石来源";
        } else if (town.lumberCamp() == null && !pendingOrBuilding(town, id("lumber_camp"))) {
            target = CivitasData.buildingOrNull(id("lumber_camp"));
            reason = "没有伐木场，缺少原木来源";
        } else if (town.market() == null && !pendingOrBuilding(town, id("market"))) {
            target = CivitasData.buildingOrNull(id("market"));
            reason = "没有市场，市民无法买卖，经济循环不完整";
        }

        if (target == null) {
            town.plannerStatus = "当前需求已满足，等待人口或物资变化";
            return;
        }
        Proposal proposal = Planner.propose(level, town, target, reason);
        if (proposal == null) {
            // Core is full or outer ring is too rough: expand the flat pad and try once more.
            int expand = Math.min(town.radius - 2, 48);
            prepareTownSite(level, town.center, expand, town.center.getY());
            proposal = Planner.propose(level, town, target, reason);
        }
        if (proposal == null) {
            town.plannerStatus = "找不到合法地块；请清理周边或扩大可用平地";
            Civitas.LOGGER.warn("Planner failed to find a site for {} in town {}", target.id(), town.name);
            return;
        }
        town.proposals.put(proposal.id, proposal);
        TownStructures.placePreview(level, proposal);
        town.plannerStatus = "已提出：" + target.name() + " @ "
                + proposal.originX + "," + proposal.originY + "," + proposal.originZ;
        markDirty(level);
        notifyTown(level, town, "§e规划提案：在 §f" + proposal.originX + "," + proposal.originY + ","
                + proposal.originZ + " §e建造 §f" + target.name() + "§e（" + reason + "）。请打开总览审批。");
        Civitas.LOGGER.info("Proposal {} at {} for town {}", target.id(), proposal.corePos(), town.name);
        if (town.autoApprove) {
            notifyTown(level, town, "§7自动审批已开启，提案将在数秒后自动开工。");
        }
    }

    private static boolean pendingOrBuilding(Town town, ResourceLocation typeId) {
        for (Proposal proposal : town.proposals.values()) {
            if (proposal.typeId.equals(typeId)) {
                return true;
            }
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.typeId.equals(typeId) && building.status != BuildingStatus.COMPLETE) {
                return true;
            }
        }
        return false;
    }

    /**
     * Daily wage is real currency taken from warehouse barrels and credited to
     * the worker's personal savings (or the player's inventory). The coins stay
     * conserved: they leave the treasury and enter the account. If the treasury
     * is empty, nobody is paid.
     */
    private static void distributeWages(ServerLevel level, Town town) {
        long day = Banknotes.wageSlot(level.getDayTime());
        if (town.lastWageDay == day) {
            return;
        }
        town.lastWageDay = day;
        int paid = 0;
        int due = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.jobId == null || record.jobId.isBlank()) {
                continue;
            }
            int wage = TownEconomy.jobWage(record.jobId);
            if (wage <= 0) {
                continue;
            }
            due++;
            CitizenEntity citizen = getCitizen(level, record.entityId);
            List<Container> treasury = TownStorage.warehouseContainers(level, town);
            Banknotes.Cash money = Banknotes.take(treasury, wage);
            if (money != null) {
                int yuan = money.paidYuan();
                if (citizen != null) {
                    citizen.addSavings(yuan);
                    record.savings = citizen.savings();
                    for (ItemStack loose : money.looseChange()) {
                        ItemStack left = citizen.addItem(loose);
                        if (!left.isEmpty()) {
                            net.minecraft.world.level.block.Block.popResource(level, citizen.blockPosition(), left);
                        }
                    }
                } else {
                    record.savings = Math.max(0, record.savings) + yuan;
                    Banknotes.put(treasury, money.looseChange());
                }
                record.satisfaction = Math.min(100, record.satisfaction + 2);
                record.activity = "领到工资 " + yuan + " 元，已存入存款";
                paid++;
            } else {
                record.satisfaction = Math.max(0, record.satisfaction - 8);
                record.activity = "未领到工资：仓库没有钞票";
            }
        }
        for (Member member : town.members.values()) {
            if (member.jobId == null || member.jobId.isBlank()) {
                continue;
            }
            int wage = TownEconomy.jobWage(member.jobId);
            if (wage <= 0) {
                continue;
            }
            due++;
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(member.playerId);
            if (player == null) {
                continue;
            }
            Banknotes.Cash money = Banknotes.take(TownStorage.warehouseContainers(level, town), wage);
            if (money != null) {
                for (ItemStack stack : money.paid()) {
                    if (!player.getInventory().add(stack)) {
                        player.drop(stack, false);
                    }
                }
                for (ItemStack stack : money.looseChange()) {
                    if (!player.getInventory().add(stack)) {
                        player.drop(stack, false);
                    }
                }
                paid++;
            }
        }
        town.wagesPaid += paid;
        if (due > 0) {
            Civitas.LOGGER.info("Town {} daily wages: {}/{} workers paid", town.name, paid, due);
        }
        markDirty(level);
    }

    private static void assignHomes(ServerLevel level, Town town) {
        boolean changed = false;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.homeId == null) {
                TownEconomy.assignHomeSmart(level, town, record);
                if (record.homeId != null) {
                    changed = true;
                }
            }
        }
        for (Member member : town.members.values()) {
            if (member.homeId == null) {
                UUID home = town.findFreeHouse();
                if (home != null) {
                    member.homeId = home;
                    changed = true;
                }
            }
        }
        if (changed) {
            markDirty(level);
        }
    }

    private static void assignJobs(ServerLevel level, Town town) {
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.jobId != null && !record.jobId.isBlank()) {
                continue;
            }
            Optional<JobType> gap = chooseJobGap(town);
            if (gap.isEmpty()) {
                return;
            }
            record.jobId = gap.get().id().toString();
            CitizenEntity entity = getCitizen(level, record.entityId);
            if (entity != null) {
                entity.setJobId(record.jobId);
            }
            markDirty(level);
        }
    }

    static CitizenEntity getCitizenPublic(ServerLevel level, UUID uuid) {
        return getCitizen(level, uuid);
    }

    private static CitizenEntity getCitizen(ServerLevel level, UUID uuid) {
        if (level.getEntity(uuid) instanceof CitizenEntity citizen) {
            return citizen;
        }
        return null;
    }

    private static void tryMigration(ServerLevel level, Town town, long now) {
        if (now - town.lastMigrationTick < 1200L) {
            return;
        }
        if (town.citizenCount() >= 24) {
            return;
        }
        if (town.freeBeds() <= 0) {
            return;
        }
        int food = foodCount(level, town);
        if (food < Math.max(4, town.citizenCount() * 2)) {
            return;
        }
        double averageSatisfaction = 0;
        int count = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            averageSatisfaction += record.satisfaction;
            count++;
        }
        if (count > 0) {
            averageSatisfaction /= count;
        }
        if (averageSatisfaction < 40.0D) {
            return;
        }
        CitizenEntity citizen = spawnCitizen(level, town, "", "住房与食物吸引了新市民");
        if (citizen != null) {
            town.lastMigrationTick = now;
            notifyTown(level, town, "§a新市民 " + citizen.citizenName() + " 迁入了城镇。");
        }
    }

    // ------------------------------------------------------------------
    // Approval / construction
    // ------------------------------------------------------------------

    public static boolean approveProposal(Town town, UUID proposalId, ServerPlayer actor, boolean automated,
                                          ServerLevel level) {
        Proposal proposal = town.proposals.get(proposalId);
        if (proposal == null) {
            if (actor != null) {
                msg(actor, "§c该提案已不存在。");
            }
            return false;
        }
        if (!automated && (actor == null || !town.isManager(actor.getUUID()))) {
            if (actor != null) {
                msg(actor, "§c只有创始人或官员可以审批。");
            }
            return false;
        }
        BuildingType type = proposal.type();
        if (type == null) {
            if (actor != null) {
                msg(actor, "§c建筑类型数据缺失：" + proposal.typeId);
            }
            return false;
        }
        TownStructures.removePreview(level, proposal);
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(),
                proposal.originX, proposal.originY, proposal.originZ, proposal.facing,
                BuildingStatus.AWAITING_MATERIALS);
        building.totalSteps = type.buildSteps().size();
        building.createdTick = level.getGameTime();
        if (type.effectiveHousing(1) > 0 && !type.lodging()) {
            int cost = TownEconomy.landCost(type);
            java.util.List<CitizenRecord> buyers = TownEconomy.pickLandBuyers(town, cost);
            if (buyers.isEmpty() || !TownEconomy.chargeLand(level, town, building, buyers)) {
                if (actor != null) {
                    msg(actor, "§c没有市民凑齐地价 " + cost + " 元，无法批准宅基地。");
                }
                // Restore preview so the proposal is not lost silently.
                TownStructures.placePreview(level, proposal);
                return false;
            }
            notifyTown(level, town, "§6宅基地成交：" + type.name() + " 占地 "
                    + type.footprintArea() + " 格，地价 " + cost + " 元已入城镇金库。");
        } else if (type.lodging()) {
            building.landPaid = true;
        }
        town.proposals.remove(proposal.id);
        town.buildings.put(building.id, building);
        Map<String, Integer> missing = missingMaterials(level, town, type.buildMaterials());
        if (missing.isEmpty()) {
            building.paidMaterials.putAll(type.buildMaterials());
            TownStructures.startConstruction(level, building);
            notifyTown(level, town, (automated ? "§a[自动审批] " : "§a[已批准] ") + type.name()
                    + " 开工；建筑工会从仓库木桶逐块领取真实建材。");
        } else {
            ensureWaitingMarker(level, building);
            notifyTown(level, town, (automated ? "§e[自动审批] " : "§e[已批准] ") + type.name()
                    + " 已立项，但材料不足，等待补货：" + formatMaterials(missing));
        }
        markDirty(level);
        Civitas.LOGGER.info("Approved proposal {} -> building {} ({})", proposalId, building.id, type.id());
        return true;
    }

    public static boolean rejectProposal(Town town, UUID proposalId, ServerPlayer actor, ServerLevel level) {
        Proposal proposal = town.proposals.get(proposalId);
        if (proposal == null) {
            if (actor != null) {
                msg(actor, "§c该提案已不存在。");
            }
            return false;
        }
        if (actor != null && !town.isManager(actor.getUUID())) {
            msg(actor, "§c只有创始人或官员可以驳回。");
            return false;
        }
        TownStructures.removePreview(level, proposal);
        town.proposals.remove(proposalId);
        markDirty(level);
        notifyTown(level, town, "§7提案已驳回：" + proposal.typeName() + " @ "
                + proposal.originX + "," + proposal.originY + "," + proposal.originZ);
        return true;
    }

    public static void repaveRoads(ServerPlayer player, Town town) {
        ServerLevel level = player.serverLevel();
        TownStructures.paveTownRoads(level, town);
        TownStructures.paveTownPlaza(level, town);
        msg(player, "§a已重铺土径、路灯与中心石砖广场。");
        markDirty(level);
    }

    public static void onBuildingCompleted(ServerLevel level, Town town, BuildingInstance building,
                                           CitizenEntity builder) {
        if (building.status != BuildingStatus.COMPLETE) {
            return;
        }
        markDirty(level);
        notifyTown(level, town, "§a建筑完工：" + building.typeName() + "。岗位/容量已生效。");
        TownStorage.ensureContainers(level, town, building);
        TownStructures.clearDoorPorch(level, building);
        TownStructures.paveRoadToCenter(level, town, building);
        if (building.typeId.equals(id("mine"))) {
            TownStructures.prepareMine(level, town, building);
        } else if (building.typeId.equals(id("lumber_camp"))) {
            TownStructures.ensureLumberGrove(level, town, building);
        } else if (building.typeId.equals(id("farm"))) {
            TownStructures.decorateFarmYard(level, town, building);
        } else if (building.typeId.equals(id("market"))) {
            TownStructures.decorateMarketYard(level, town, building);
        } else if (building.typeId.equals(id("warehouse"))) {
            TownStructures.decorateWarehouseYard(level, town, building);
        } else if (building.typeId.equals(id("builder_hut"))) {
            TownStructures.decorateBuilderYard(level, town, building);
        } else if (building.typeId.equals(id("house"))) {
            TownStructures.decorateHouseYard(level, town, building);
        }
        assignJobs(level, town);
        assignHomes(level, town);
        if (builder != null) {
            TownManager.addContribution(town, builder, 25);
        }
        Civitas.LOGGER.info("Building {} completed in town {}", building.typeName(), town.name);
    }

    public static void addStockToTown(ServerLevel level, Town town, String itemId, int count) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null || count <= 0) {
            return;
        }
        int leftover = TownStorage.insert(TownStorage.warehouseContainers(level, town), new ItemStack(item, count));
        if (leftover > 0) {
            BuildingInstance warehouse = town.warehouse();
            BlockPos drop = warehouse == null ? town.center.above(2) : warehouse.corePos().above(2);
            while (leftover > 0) {
                int part = Math.min(64, leftover);
                level.addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(level,
                        drop.getX() + 0.5D, drop.getY() + 0.5D, drop.getZ() + 0.5D,
                        new ItemStack(item, part)));
                leftover -= part;
            }
        }
        markDirty(level);
    }

    // ------------------------------------------------------------------
    // Player actions
    // ------------------------------------------------------------------

    public static void handleAction(ServerPlayer player, CompoundTag tag) {
        ServerLevel level = player.serverLevel();
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            town = data.findNear(level.dimension(), player.getX(), player.getZ(), 96.0D);
        }
        if (town == null) {
            msg(player, "§c附近没有你的城镇。");
            return;
        }
        String action = tag.getString("action");
        String target = tag.getString("target");
        String arg = tag.getString("arg");
        switch (action) {
            case "refresh" -> {
            }
            case "approve" -> {
                if (!town.isManager(player.getUUID())) {
                    msg(player, "§c只有创始人或官员可以审批。");
                } else {
                    try {
                        validateProposal(town, UUID.fromString(target), player, true, level);
                    } catch (IllegalArgumentException ex) {
                        msg(player, "§c无效提案。");
                    }
                }
            }
            case "reject" -> {
                if (!town.isManager(player.getUUID())) {
                    msg(player, "§c只有创始人或官员可以驳回。");
                } else {
                    try {
                        rejectProposal(town, UUID.fromString(target), player, level);
                    } catch (IllegalArgumentException ex) {
                        msg(player, "§c无效提案。");
                    }
                }
            }
            case "toggle_auto" -> {
                if (!town.isManager(player.getUUID())) {
                    msg(player, "§c只有创始人或官员可以修改设置。");
                } else {
                    town.autoApprove = !town.autoApprove;
                    markDirty(level);
                    notifyTown(level, town, "自动审批：" + (town.autoApprove ? "§a开" : "§c关"));
                }
            }
            case "join" -> joinTown(player, town, level);
            case "job" -> takeJob(player, town, arg, level);
            case "eat" -> eatFromTown(player, town);
            case "deposit_food" -> depositFood(player, town, level);
            case "work" -> playerWork(player, town, level);
            case "market_buy" -> MarketManager.playerBuy(player, town, arg, 1);
            case "market_sell" -> MarketManager.playerSell(player, town, arg, 1);
            case "upgrade" -> upgradeNearest(player, town, level);
            case "innrate" -> {
                int rate = 40;
                try { rate = Integer.parseInt(arg); } catch (Exception ignored) {}
                setInnRate(player, town, rate);
            }
            case "roads" -> repaveRoads(player, town);
            default -> msg(player, "§c未知操作：" + action);
        }
        sendSnapshot(player, town);
    }

    private static void validateProposal(Town town, UUID id, ServerPlayer actor, boolean approve,
                                         ServerLevel level) {
        if (approve) {
            approveProposal(town, id, actor, false, level);
        } else {
            rejectProposal(town, id, actor, level);
        }
    }

    private static void joinTown(ServerPlayer player, Town town, ServerLevel level) {
        if (town.isMember(player.getUUID())) {
            msg(player, "§e你已经是该城镇成员。");
            return;
        }
        Member member = new Member(player.getUUID(), player.getName().getString(), Member.Role.CITIZEN);
        member.joinedAt = level.getGameTime();
        member.homeId = town.findFreeHouse();
        town.members.put(player.getUUID(), member);
        markDirty(level);
        notifyTown(level, town, "§a" + player.getName().getString() + " 登记为城镇市民。");
    }

    public static void commandJoin(ServerPlayer player, Town town) {
        joinTown(player, town, player.serverLevel());
    }

    public static void setAutoApprove(Town town, boolean value, ServerPlayer player, ServerLevel level) {
        town.autoApprove = value;
        markDirty(level);
        notifyTown(level, town, "自动审批：" + (value ? "§a开" : "§c关"));
    }

    public static void forcePlanning(ServerLevel level, Town town) {
        town.lastPlanTick = level.getGameTime() - CivitasData.rules().planIntervalTicks();
        markDirty(level);
    }

    public static boolean commandTakeJob(ServerPlayer player, Town town, String jobId) {
        Member member = town.members.get(player.getUUID());
        if (member == null) {
            msg(player, "§c先登记为城镇成员才能接取工作。");
            return false;
        }
        JobType job = CivitasData.jobOrNull(jobId);
        if (job == null) {
            msg(player, "§c未知职业：" + jobId);
            return false;
        }
        int slots = town.jobSlots(job.id());
        int workers = town.workers(job.id().toString());
        boolean already = job.id().toString().equals(member.jobId);
        if (slots <= 0) {
            msg(player, "§c还没有提供该职业的已完工建筑。");
            return false;
        }
        member.jobId = job.id().toString();
        markDirty(player.serverLevel());
        if (!already && workers >= slots) {
            msg(player, "§e岗位已满，你以志愿者身份接取工作：§f" + job.name() + "§e。");
        } else {
            msg(player, "§a已接取工作：§f" + job.name());
        }
        return true;
    }

    private static void takeJob(ServerPlayer player, Town town, String jobId, ServerLevel level) {
        Member member = town.members.get(player.getUUID());
        if (member == null) {
            msg(player, "§c先登记为城镇成员才能接取工作。");
            return;
        }
        JobType job = CivitasData.jobOrNull(jobId);
        if (job == null) {
            msg(player, "§c未知职业：" + jobId);
            return;
        }
        int slots = town.jobSlots(job.id());
        int workers = town.workers(job.id().toString());
        boolean already = job.id().toString().equals(member.jobId);
        if (slots <= 0) {
            msg(player, "§c还没有提供该职业的已完工建筑。");
            return;
        }
        member.jobId = job.id().toString();
        markDirty(level);
        notifyTown(level, town, "§a" + player.getName().getString() + " 接取了工作：" + job.name());
        if (!already && workers >= slots) {
            msg(player, "§e岗位 " + job.name() + " 已满员，你以志愿者身份加入，仍可产生有效贡献。");
        } else {
            msg(player, "§a已接取工作：§f" + job.name() + "§a。走到对应建筑附近，打开总览点“工作一次”即可贡献。");
        }
    }

    private static void eatFromTown(ServerPlayer player, Town town) {
        if (!town.isMember(player.getUUID())) {
            msg(player, "§c只有城镇成员可以领取口粮。");
            return;
        }
        ServerLevel level = player.serverLevel();
        ItemStack food = ItemStack.EMPTY;
        for (String candidate : CivitasData.rules().foods()) {
            food = TownStorage.extract(TownStorage.warehouseContainers(level, town), candidate, 1);
            if (!food.isEmpty()) {
                break;
            }
            food = TownStorage.extract(TownStorage.marketContainers(level, town), candidate, 1);
            if (!food.isEmpty()) {
                break;
            }
        }
        if (food.isEmpty()) {
            msg(player, "§c仓库和市场里都没有食物。");
            return;
        }
        if (!player.getInventory().add(food)) {
            player.drop(food, false);
        }
        player.getFoodData().eat(4, 0.4F);
        markDirty(level);
        msg(player, "§a从仓库领取了真实口粮：" + food.getHoverName().getString() + "。");
    }

    private static void depositFood(ServerPlayer player, Town town, ServerLevel level) {
        if (!town.isMember(player.getUUID())) {
            msg(player, "§c只有城镇成员可以存入物资。");
            return;
        }
        int total = 0;
        var inventory = player.getInventory();
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (id == null || !CivitasData.rules().isFood(id.toString())) {
                continue;
            }
            int count = stack.getCount();
            int leftover = TownStorage.insert(warehouse, stack);
            int moved = count - leftover;
            if (moved > 0) {
                total += moved;
                if (leftover <= 0) {
                    inventory.setItem(i, ItemStack.EMPTY);
                } else {
                    stack.setCount(leftover);
                    inventory.setItem(i, stack);
                }
            }
        }
        if (total <= 0) {
            msg(player, "§e背包里没有可存入仓库的食物，或仓库已满。");
            return;
        }
        Member member = town.members.get(player.getUUID());
        if (member != null) {
            member.contribution += total;
        }
        town.totalContribution += total;
        markDirty(level);
        msg(player, "§a已存入真实仓库 " + total + " 份食物，贡献 +" + total + "。");
    }

    private static void playerWork(ServerPlayer player, Town town, ServerLevel level) {
        if (!town.isMember(player.getUUID())) {
            msg(player, "§c只有城镇成员可以工作。");
            return;
        }
        Member member = town.members.get(player.getUUID());
        JobType job = CivitasData.jobOrNull(member.jobId);
        if (job == null) {
            msg(player, "§e先在“工作”页接取一项工作。");
            return;
        }
        int contribution = 0;
        switch (job.action()) {
            case FARM -> {
                BuildingInstance farm = nearestWithin(player, town, id("farm"), 24.0D);
                if (farm == null || farm.status != BuildingStatus.COMPLETE) {
                    msg(player, "§e附近没有已完工的农田（需在农田 24 格内）。");
                    return;
                }
                if (!(player.getMainHandItem().getItem() instanceof net.minecraft.world.item.HoeItem)) {
                    msg(player, "§e你需要手持锄头才能耕作。");
                    return;
                }
                ItemStack produced = new ItemStack(net.minecraft.world.item.Items.WHEAT, 2);
                int leftover = TownStorage.insert(TownStorage.containersFor(level, farm), produced);
                int made = produced.getCount() - leftover;
                if (leftover > 0) {
                    player.getInventory().add(produced.copyWithCount(leftover));
                }
                contribution = made;
                msg(player, "§a你在农田劳作，把 " + made + " 份小麦放进农田木桶。");
            }
            case BUILD -> {
                BuildingInstance site = nearestConstruction(player, town, 24.0D);
                if (site == null) {
                    msg(player, "§e附近没有正在施工的工地。");
                    return;
                }
                if (site.status == BuildingStatus.AWAITING_MATERIALS) {
                    msg(player, "§e工地等待材料：" + formatMaterials(missingMaterials(level, town,
                            site.type() == null ? Map.of() : site.type().buildMaterials())));
                    return;
                }
                TownStructures.BuildTarget target = TownStructures.currentBuildTarget(site);
                if (target == null) {
                    msg(player, "§e工地没有待放置方块。");
                    return;
                }
                if (player.distanceToSqr(Vec3.atCenterOf(target.pos())) > 36.0D) {
                    msg(player, "§e走到目标方块 6 格内再放置。");
                    return;
                }
                ItemStack held = player.getMainHandItem();
                ResourceLocation needed = ResourceLocation.tryParse(target.itemId());
                if (held.isEmpty() || needed == null || !BuiltInRegistries.ITEM.getKey(held.getItem()).equals(needed)) {
                    msg(player, "§e请手持 1 个 " + target.itemId() + " 再放置。");
                    return;
                }
                held.shrink(1);
                boolean done = TownStructures.placeTarget(level, site, target);
                contribution = 1;
                msg(player, done ? "§a你完成了最后一块施工！" : "§a你亲手放置了一块 " + target.itemId()
                        + "，进度 " + Math.round(site.progress() * 100) + "%");
                if (done) {
                    onBuildingCompleted(level, town, site, null);
                }
            }
            case HAUL -> {
                BuildingInstance source = nearestContainerSource(player, town, 24.0D);
                if (source == null) {
                    msg(player, "§e附近没有装有货物的产地木桶。");
                    return;
                }
                int total = 0;
                List<Container> sourceContainers = TownStorage.containersFor(level, source);
                for (Container container : sourceContainers) {
                    for (int i = 0; i < container.getContainerSize(); i++) {
                        ItemStack stack = container.getItem(i);
                        if (stack.isEmpty()) {
                            continue;
                        }
                        ItemStack moved = container.removeItem(i, stack.getCount());
                        container.setChanged();
                        int leftover = TownStorage.insert(TownStorage.warehouseContainers(level, town), moved);
                        if (leftover > 0) {
                            TownStorage.insert(List.of(container), moved.copyWithCount(leftover));
                        }
                        total += moved.getCount() - leftover;
                    }
                }
                contribution = total;
                msg(player, "§a你把 " + total + " 件真实货物从 " + source.typeName() + " 木桶搬进了仓库。");
            }
            case MINE -> {
                if (!(player.getMainHandItem().getItem() instanceof net.minecraft.world.item.PickaxeItem)) {
                    msg(player, "§e你需要手持镐子才能挖矿。");
                    return;
                }
                BlockPos ore = findMineTarget(player, town, 16.0D);
                if (ore == null) {
                    msg(player, "§e矿场范围内没有可挖的矿石。");
                    return;
                }
                BlockState state = level.getBlockState(ore);
                List<ItemStack> drops = net.minecraft.world.level.block.Block.getDrops(state, level, ore, null);
                level.destroyBlock(ore, false);
                int count = 0;
                for (ItemStack drop : drops) {
                    count += drop.getCount();
                    if (!player.getInventory().add(drop)) {
                        player.drop(drop, false);
                    }
                }
                contribution = count;
                msg(player, "§a你挖掉了 " + state.getBlock().getName().getString() + "，获得 " + count + " 件矿石。");
            }
            case LUMBER -> {
                if (!(player.getMainHandItem().getItem() instanceof net.minecraft.world.item.AxeItem)) {
                    msg(player, "§e你需要手持斧头才能伐木。");
                    return;
                }
                BlockPos log = findTreeLog(player, town, 24.0D, wantedLogType(level, town));
                if (log == null) {
                    msg(player, "§e附近没有需要的木材树木。");
                    return;
                }
                BlockState state = level.getBlockState(log);
                List<ItemStack> drops = net.minecraft.world.level.block.Block.getDrops(state, level, log, null);
                level.destroyBlock(log, false);
                int count = 0;
                for (ItemStack drop : drops) {
                    count += drop.getCount();
                    if (!player.getInventory().add(drop)) {
                        player.drop(drop, false);
                    }
                }
                contribution = count;
                msg(player, "§a你砍下 " + count + " 段原木，请放回仓库。");
            }
            case MERCHANT -> {
                int moved = MarketManager.restockFromWarehouse(level, town, 2);
                int banked = MarketManager.bankMarketCurrency(level, town, 16);
                contribution = moved + banked;
                msg(player, "§a你给市场补了 " + moved + " 件商品，并把 " + banked + " 元钞票送回仓库。");
            }
        }
        if (contribution > 0) {
            member.contribution += contribution;
            town.totalContribution += contribution;
            markDirty(level);
        }
    }

    private static BuildingInstance nearestWithin(ServerPlayer player, Town town, ResourceLocation type,
                                                  double range) {
        BuildingInstance best = null;
        double bestDistance = range * range;
        for (BuildingInstance building : town.buildings.values()) {
            if (building.typeId.equals(type) && building.status == BuildingStatus.COMPLETE) {
                double distance = player.distanceToSqr(Vec3.atCenterOf(building.corePos()));
                if (distance <= bestDistance) {
                    bestDistance = distance;
                    best = building;
                }
            }
        }
        return best;
    }

    private static BuildingInstance nearestConstruction(ServerPlayer player, Town town, double range) {
        BuildingInstance best = null;
        double bestDistance = range * range;
        for (BuildingInstance building : town.buildings.values()) {
            if (building.status != BuildingStatus.COMPLETE) {
                double distance = player.distanceToSqr(Vec3.atCenterOf(building.corePos()));
                if (distance <= bestDistance) {
                    bestDistance = distance;
                    best = building;
                }
            }
        }
        return best;
    }

    private static BuildingInstance nearestBuffered(ServerPlayer player, Town town, double range) {
        BuildingInstance best = null;
        double bestDistance = range * range;
        for (BuildingInstance building : town.buildings.values()) {
            if (building.status == BuildingStatus.COMPLETE && !building.buffer.isEmpty()) {
                double distance = player.distanceToSqr(Vec3.atCenterOf(building.corePos()));
                if (distance <= bestDistance) {
                    bestDistance = distance;
                    best = building;
                }
            }
        }
        return best;
    }

    private static BuildingInstance nearestContainerSource(ServerPlayer player, Town town, double range) {
        BuildingInstance best = null;
        double bestDistance = range * range;
        for (BuildingInstance building : town.buildings.values()) {
            BuildingType type = building.type();
            if (building.status != BuildingStatus.COMPLETE || type == null || type.storage()) {
                continue;
            }
            if (TownStorage.total(TownStorage.containersFor(player.serverLevel(), building)) <= 0) {
                continue;
            }
            double distance = player.distanceToSqr(Vec3.atCenterOf(building.corePos()));
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = building;
            }
        }
        return best;
    }

    private static BlockPos findMineTarget(ServerPlayer player, Town town, double range) {
        BuildingInstance mine = town.mine();
        if (mine == null) {
            return null;
        }
        BlockPos best = null;
        double bestDistance = range * range;
        for (int dx = -10; dx <= 10; dx++) {
            for (int dz = -10; dz <= 10; dz++) {
                for (int dy = -4; dy <= 4; dy++) {
                    BlockPos pos = mine.corePos().offset(dx, dy, dz);
                    if (!player.serverLevel().isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = player.serverLevel().getBlockState(pos);
                    if (!isMineableOre(state)) {
                        continue;
                    }
                    double distance = player.distanceToSqr(Vec3.atCenterOf(pos));
                    if (distance <= bestDistance) {
                        bestDistance = distance;
                        best = pos;
                    }
                }
            }
        }
        return best;
    }

    public static boolean isMineableOre(BlockState state) {
        return state.is(net.minecraft.world.level.block.Blocks.COAL_ORE)
                || state.is(net.minecraft.world.level.block.Blocks.DEEPSLATE_COAL_ORE)
                || state.is(net.minecraft.world.level.block.Blocks.IRON_ORE)
                || state.is(net.minecraft.world.level.block.Blocks.DEEPSLATE_IRON_ORE)
                || state.is(net.minecraft.world.level.block.Blocks.COPPER_ORE)
                || state.is(net.minecraft.world.level.block.Blocks.DEEPSLATE_COPPER_ORE)
                || state.is(net.minecraft.world.level.block.Blocks.STONE)
                || state.is(net.minecraft.world.level.block.Blocks.DEEPSLATE)
                || state.is(net.minecraft.world.level.block.Blocks.COBBLESTONE);
    }

    public static boolean isLog(BlockState state) {
        return state.is(net.minecraft.tags.BlockTags.LOGS);
    }

    public static String wantedLogType(ServerLevel level, Town town) {
        for (Proposal proposal : town.proposalList()) {
            for (String item : proposal.materials.keySet()) {
                String log = logForPlank(item);
                if (log != null) {
                    return log;
                }
            }
        }
        for (BuildingInstance building : town.buildingList()) {
            BuildingType type = building.type();
            if (type == null || building.status == BuildingStatus.COMPLETE) {
                continue;
            }
            for (String item : type.buildMaterials().keySet()) {
                String log = logForPlank(item);
                if (log != null) {
                    return log;
                }
            }
        }
        return "minecraft:oak_log";
    }

    private static String logForPlank(String item) {
        if (item.endsWith("_planks")) {
            return "minecraft:" + item.substring("minecraft:".length(), item.length() - "_planks".length()) + "_log";
        }
        if (item.endsWith("_log")) {
            return item;
        }
        return null;
    }

    private static BlockPos findTreeLog(ServerPlayer player, Town town, double range, String logType) {
        ResourceLocation wanted = ResourceLocation.tryParse(logType);
        BlockPos best = null;
        double bestDistance = range * range;
        BlockPos origin = player.blockPosition();
        for (int dx = -28; dx <= 28; dx++) {
            for (int dz = -28; dz <= 28; dz++) {
                for (int dy = -2; dy <= 12; dy++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!player.serverLevel().isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = player.serverLevel().getBlockState(pos);
                    if (!isLog(state)) {
                        continue;
                    }
                    ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                    if (wanted != null && !wanted.equals(id)) {
                        continue;
                    }
                    if (insideAnyBuilding(town, pos)) {
                        continue;
                    }
                    double distance = player.distanceToSqr(Vec3.atCenterOf(pos));
                    if (distance <= bestDistance) {
                        bestDistance = distance;
                        best = pos;
                    }
                }
            }
        }
        return best;
    }

    private static boolean insideAnyBuilding(Town town, BlockPos pos) {
        for (BuildingInstance building : town.buildings.values()) {
            if (building.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    public static int foodCount(ServerLevel level, Town town) {
        if (level == null) {
            return 0;
        }
        int count = 0;
        List<Container> containers = new ArrayList<>(TownStorage.warehouseContainers(level, town));
        containers.addAll(TownStorage.marketContainers(level, town));
        for (String food : CivitasData.rules().foods()) {
            count += TownStorage.count(containers, food);
        }
        return count;
    }

    public static int stockTotal(ServerLevel level, Town town) {
        return TownStorage.total(TownStorage.warehouseContainers(level, town));
    }

    public static int warehouseCount(ServerLevel level, Town town, String itemId) {
        return TownStorage.countWarehouse(level, town, itemId);
    }

    public static Map<String, Integer> missingMaterials(ServerLevel level, Town town,
                                                        Map<String, Integer> materials) {
        Map<String, Integer> missing = new LinkedHashMap<>();
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        for (Map.Entry<String, Integer> entry : materials.entrySet()) {
            int lacking = entry.getValue() - TownStorage.count(warehouse, entry.getKey());
            if (lacking > 0) {
                missing.put(entry.getKey(), lacking);
            }
        }
        return missing;
    }


    private static void tryOwnerUpgrades(ServerLevel level, Town town) {
        for (BuildingInstance building : town.buildings.values()) {
            if (building.status != BuildingStatus.COMPLETE || !building.canUpgrade()) {
                continue;
            }
            BuildingType type = building.type();
            if (type == null || !"housing".equals(type.category())) {
                continue;
            }
            if (TownEconomy.tryOwnerFundedUpgrade(level, town, building)) {
                notifyTown(level, town, "§a住户出资升级 " + building.typeName()
                        + "，追求更现代精致的居所。");
                break;
            }
        }
    }

    public static void setInnRate(ServerPlayer player, Town town, int rate) {
        if (!town.isManager(player.getUUID()) && !player.hasPermissions(2)) {
            msg(player, "§c只有创始人或官员可以调整旅馆房价。");
            return;
        }
        town.innNightlyRate = Math.max(1, Math.min(5000, rate));
        markDirty(player.serverLevel());
        msg(player, "§a旅馆每晚房价已设为 " + town.innNightlyRate + " 元。");
        notifyTown(player.serverLevel(), town, "§e市长调整旅馆房价为每晚 " + town.innNightlyRate + " 元。");
    }

    public static void upgradeNearest(ServerPlayer player, Town town, ServerLevel level) {
        if (!town.isManager(player.getUUID()) && !player.hasPermissions(2)) {
            msg(player, "§c只有创始人、官员或管理员可以发起升级。");
            return;
        }
        BuildingInstance best = null;
        double bestDistance = 32.0D * 32.0D;
        for (BuildingInstance building : town.buildings.values()) {
            if (!building.canUpgrade()) {
                continue;
            }
            double distance = player.distanceToSqr(Vec3.atCenterOf(building.corePos()));
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = building;
            }
        }
        if (best == null) {
            msg(player, "§e附近没有可升级的已完工建筑（或已达最高等级）。");
            return;
        }
        int target = best.level + 1;
        Map<String, Integer> required = TownStructures.upgradeMaterials(best, target);
        Map<String, Integer> missing = missingMaterials(level, town, required);
        if (!missing.isEmpty()) {
            msg(player, "§e升级 " + best.typeName() + " 到 " + target + " 级缺少材料：" + formatMaterials(missing));
            return;
        }
        TownStructures.startUpgrade(level, best, target);
        markDirty(level);
        notifyTown(level, town, "§a开始升级 " + best.typeName() + " 至 " + target
                + " 级；建筑工会逐块取料施工。");
    }

    public static void giveSupplies(ServerPlayer player, Town town) {
        ServerLevel level = player.serverLevel();
        addStockToTown(level, town, "minecraft:oak_planks", 192);
        addStockToTown(level, town, "minecraft:oak_stairs", 96);
        addStockToTown(level, town, "minecraft:glass_pane", 32);
        addStockToTown(level, town, "minecraft:red_bed", 4);
        addStockToTown(level, town, "minecraft:spruce_planks", 96);
        addStockToTown(level, town, "minecraft:spruce_log", 48);
        addStockToTown(level, town, "minecraft:spruce_stairs", 64);
        addStockToTown(level, town, "minecraft:spruce_door", 4);
        addStockToTown(level, town, "minecraft:birch_planks", 64);
        addStockToTown(level, town, "minecraft:birch_log", 24);
        addStockToTown(level, town, "minecraft:birch_stairs", 48);
        addStockToTown(level, town, "minecraft:birch_door", 2);
        addStockToTown(level, town, "minecraft:cobblestone", 160);
        addStockToTown(level, town, "minecraft:stone_bricks", 64);
        addStockToTown(level, town, "minecraft:smooth_stone", 64);
        addStockToTown(level, town, "minecraft:glass", 64);
        addStockToTown(level, town, "minecraft:lantern", 12);
        addStockToTown(level, town, "minecraft:oak_slab", 32);
        addStockToTown(level, town, "minecraft:spruce_slab", 24);
        addStockToTown(level, town, "minecraft:birch_slab", 16);
        addStockToTown(level, town, "minecraft:stone_brick_slab", 16);
        addStockToTown(level, town, "minecraft:campfire", 6);
        addStockToTown(level, town, "minecraft:stonecutter", 1);
        addStockToTown(level, town, "minecraft:grindstone", 1);
        addStockToTown(level, town, "minecraft:furnace", 1);
        addStockToTown(level, town, "minecraft:smoker", 1);
        addStockToTown(level, town, "minecraft:lectern", 1);
        addStockToTown(level, town, "minecraft:bookshelf", 4);
        addStockToTown(level, town, "minecraft:loom", 1);
        addStockToTown(level, town, "minecraft:anvil", 1);
        addStockToTown(level, town, "minecraft:ladder", 4);
        addStockToTown(level, town, "minecraft:stripped_oak_log", 4);
        addStockToTown(level, town, "minecraft:cobblestone_wall", 4);
        addStockToTown(level, town, "minecraft:chest", 2);
        addStockToTown(level, town, "minecraft:carved_pumpkin", 1);
        addStockToTown(level, town, "minecraft:bell", 1);
        addStockToTown(level, town, "minecraft:iron_bars", 8);
        addStockToTown(level, town, "minecraft:cauldron", 1);
        addStockToTown(level, town, "minecraft:oak_fence", 32);
        addStockToTown(level, town, "minecraft:oak_fence_gate", 2);
        addStockToTown(level, town, "minecraft:composter", 2);
        addStockToTown(level, town, "minecraft:hay_block", 4);
        addStockToTown(level, town, "minecraft:red_carpet", 16);
        addStockToTown(level, town, "minecraft:brown_carpet", 12);
        addStockToTown(level, town, "minecraft:white_carpet", 16);
        addStockToTown(level, town, "minecraft:flower_pot", 4);
        addStockToTown(level, town, "minecraft:white_wool", 4);
        addStockToTown(level, town, "minecraft:wheat_seeds", 48);
        addStockToTown(level, town, "minecraft:dirt", 96);
        addStockToTown(level, town, "minecraft:water_bucket", 1);
        addStockToTown(level, town, "minecraft:crafting_table", 1);
        addStockToTown(level, town, "minecraft:barrel", 8);
        addStockToTown(level, town, "minecraft:oak_door", 4);
        addStockToTown(level, town, "minecraft:stick", 32);
        addStockToTown(level, town, "minecraft:bread", 16);
        addStockToTown(level, town, "minecraft:wheat", 16);
        Banknotes.pour(TownStorage.warehouseContainers(level, town), 32);
        addStockToTown(level, town, "minecraft:coal", 16);
        addStockToTown(level, town, "minecraft:iron_ingot", 8);
        addStockToTown(level, town, "minecraft:torch", 16);
        markDirty(level);
        msg(player, "§a已把调试物资作为真实物品放进仓库木桶；仓库满时掉落在仓库门口。");
    }

    public static boolean debugSpawnCitizen(ServerPlayer player, Town town, String jobId) {
        String job = jobId;
        if (job == null || job.isBlank()) {
            job = chooseJobGap(town).map(JobType::id).map(ResourceLocation::toString).orElse("");
        }
        CitizenEntity citizen = spawnCitizen(player.serverLevel(), town, job, "调试生成");
        if (citizen == null) {
            msg(player, "§c市民生成失败。");
            return false;
        }
        msg(player, "§a已生成市民：" + citizen.citizenName() + "（" + town.jobDisplayName(citizen.jobId()) + "）");
        return true;
    }

    public static boolean debugApproveFirst(ServerPlayer player, Town town) {
        if (!town.isManager(player.getUUID()) && !player.hasPermissions(2)) {
            msg(player, "§c没有审批权限。");
            return false;
        }
        List<Proposal> proposals = town.proposalList();
        if (proposals.isEmpty()) {
            msg(player, "§e没有等待审批的提案。");
            return false;
        }
        return approveProposal(town, proposals.get(0).id, player, false, player.serverLevel());
    }

    public static boolean debugRejectFirst(ServerPlayer player, Town town) {
        if (!town.isManager(player.getUUID()) && !player.hasPermissions(2)) {
            msg(player, "§c没有审批权限。");
            return false;
        }
        List<Proposal> proposals = town.proposalList();
        if (proposals.isEmpty()) {
            msg(player, "§e没有等待审批的提案。");
            return false;
        }
        return rejectProposal(town, proposals.get(0).id, player, player.serverLevel());
    }

    public static void commandWork(ServerPlayer player) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            town = data.findNear(player.serverLevel().dimension(), player.getX(), player.getZ(), 96.0D);
        }
        if (town == null) {
            msg(player, "§c附近没有你的城镇。");
            return;
        }
        playerWork(player, town, player.serverLevel());
        sendSnapshot(player, town);
    }

    public static boolean debugPropose(ServerPlayer player, Town town, String rawType) {
        String type = rawType == null ? "" : rawType;
        if (!type.contains(":")) {
            type = "civitas:" + type;
        }
        ResourceLocation id = ResourceLocation.tryParse(type);
        BuildingType buildingType = id == null ? null : CivitasData.buildingOrNull(id);
        if (buildingType == null) {
            msg(player, "§c未知建筑类型：" + rawType);
            return false;
        }
        Proposal proposal = Planner.propose(player.serverLevel(), town, buildingType, "调试规划：玩家请求");
        if (proposal == null) {
            msg(player, "§c规划者找不到合法地块。");
            return false;
        }
        town.proposals.put(proposal.id, proposal);
        TownStructures.placePreview(player.serverLevel(), proposal);
        town.plannerStatus = "调试提案：" + buildingType.name();
        markDirty(player.serverLevel());
        notifyTown(player.serverLevel(), town, "§e规划者为 " + buildingType.name() + " 提出了调试提案，请审批。");
        return true;
    }

    public static void debugMakeHungry(ServerPlayer player, Town town) {
        for (CitizenRecord record : town.aliveCitizens()) {
            record.hunger = 10;
            CitizenEntity entity = player.serverLevel().getEntity(record.entityId) instanceof CitizenEntity citizen
                    ? citizen : null;
            if (entity != null) {
                entity.setHunger(10);
            }
        }
        markDirty(player.serverLevel());
        msg(player, "§e已把市民的饥饿值调低，观察他们是否前往仓库进食。");
    }

    public static boolean debugAbandon(ServerPlayer player, Town town) {
        if (!town.founder.equals(player.getUUID()) && !player.hasPermissions(2)) {
            msg(player, "§c只有创始人或管理员可以废弃城镇。");
            return false;
        }
        TownSavedData data = TownSavedData.get(player.server);
        data.remove(town.id);
        data.setDirty();
        TownSavedData.saveNow(player.server);
        msg(player, "§e城镇数据已移除。已建方块保留，可在别处重新奠基。");
        return true;
    }

    public static String formatMaterials(Map<String, Integer> materials) {
        if (materials.isEmpty()) {
            return "无";
        }
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, Integer> entry : materials.entrySet()) {
            if (!builder.isEmpty()) {
                builder.append("、");
            }
            String path = entry.getKey();
            int colon = path.indexOf(':');
            if (colon >= 0) {
                path = path.substring(colon + 1);
            }
            builder.append(path).append("×").append(entry.getValue());
        }
        return builder.toString();
    }

    private static void notifyTown(ServerLevel level, Town town, String message) {
        for (Member member : town.members.values()) {
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(member.playerId);
            if (player != null) {
                msg(player, message);
            }
        }
    }

    public static void sendSnapshot(ServerPlayer player, Town town) {
        CivitasNetwork.sendSnapshot(player, createSnapshot(player, town));
    }

    // ------------------------------------------------------------------
    // Snapshot for the client GUI
    // ------------------------------------------------------------------

    public static CompoundTag createSnapshot(ServerPlayer player, Town town) {
        ServerLevel level = player.serverLevel();
        CompoundTag tag = new CompoundTag();
        Member member = town.members.get(player.getUUID());
        tag.putString("townName", town.name);
        tag.putBoolean("member", member != null);
        tag.putString("role", member == null ? "访客" : member.role.display());
        tag.putBoolean("canManage", member != null && member.role.canManage());
        tag.putBoolean("autoApprove", town.autoApprove);
        tag.putInt("population", town.citizenCount());
        tag.putInt("memberCount", town.members.size());
        tag.putInt("housingCapacity", town.housingCapacity());
        tag.putInt("bedsUsed", town.bedsUsed());
        tag.putInt("innNightlyRate", town.innNightlyRate);
        tag.putInt("food", foodCount(level, town));
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        tag.putInt("stockTotal", TownStorage.total(warehouse));
        tag.putInt("warehouseBarrels", warehouse.size());
        tag.putLong("wagesPaid", town.wagesPaid);
        tag.putLong("contributions", town.totalContribution);
        tag.putString("planner", town.plannerStatus);
        tag.putInt("centerX", town.center.getX());
        tag.putInt("centerY", town.center.getY());
        tag.putInt("centerZ", town.center.getZ());
        tag.putInt("radius", town.radius);
        tag.putString("playerJob", member == null || member.jobId == null || member.jobId.isBlank()
                ? "待业" : town.jobDisplayName(member.jobId));
        tag.putString("playerHome", member == null ? "无" : town.buildingName(member.homeId));
        tag.putLong("playerContribution", member == null ? 0 : member.contribution);
        tag.putInt("averageSatisfaction", averageSatisfaction(town));
        tag.putString("currency", MarketManager.currency());
        tag.putString("currencyName", MarketManager.currencyName());
        tag.putInt("playerCurrency", Banknotes.valueIn(List.of(player.getInventory())));
        tag.putInt("treasuryYuan", Banknotes.valueIn(warehouse));

        tag.put("stock", itemList(TownStorage.aggregate(warehouse)));

        ListTag proposalList = new ListTag();
        for (Proposal proposal : town.proposalList()) {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("id", proposal.id);
            entry.putString("type", proposal.typeName());
            entry.putInt("x", proposal.originX);
            entry.putInt("y", proposal.originY);
            entry.putInt("z", proposal.originZ);
            entry.putString("facing", proposal.facingName());
            entry.putString("reason", proposal.reason);
            Map<String, Integer> missing = missingMaterials(level, town, proposal.materials);
            entry.putBoolean("enough", missing.isEmpty());
            entry.putString("missing", formatMaterials(missing));
            ListTag mats = new ListTag();
            for (Map.Entry<String, Integer> material : proposal.materials.entrySet()) {
                CompoundTag mat = new CompoundTag();
                mat.putString("item", material.getKey());
                mat.putInt("need", material.getValue());
                mat.putInt("have", TownStorage.count(warehouse, material.getKey()));
                mats.add(mat);
            }
            entry.put("materials", mats);
            proposalList.add(entry);
        }
        tag.put("proposals", proposalList);

        ListTag buildingList = new ListTag();
        for (BuildingInstance building : town.buildingList()) {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("id", building.id);
            entry.putString("type", building.typeName());
            entry.putString("status", building.status.display());
            entry.putInt("progress", (int) Math.round(building.progress() * 100));
            entry.putInt("x", building.corePos().getX());
            entry.putInt("y", building.corePos().getY());
            entry.putInt("z", building.corePos().getZ());
            entry.putInt("level", building.level);
            BuildingType type = building.type();
            entry.putInt("maxLevel", type == null ? 1 : type.maxLevel());
            entry.putBoolean("canUpgrade", building.canUpgrade());
            entry.putBoolean("upgrading", building.status == BuildingStatus.UPGRADING);
            entry.putInt("stored", TownStorage.total(TownStorage.containersFor(level, building)));
            int jobs = 0;
            if (type != null) {
                for (int slots : type.effectiveJobs(building.level).values()) {
                    jobs += slots;
                }
            }
            entry.putInt("jobs", jobs);
            buildingList.add(entry);
        }
        tag.put("buildings", buildingList);

        ListTag citizenList = new ListTag();
        for (CitizenRecord record : town.citizenList()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("name", record.name);
            entry.putString("job", town.jobDisplayName(record.jobId));
            entry.putString("home", town.buildingName(record.homeId));
            entry.putString("activity", record.activity);
            entry.putInt("hunger", record.hunger);
            entry.putInt("energy", record.energy);
            entry.putInt("satisfaction", record.satisfaction);
            entry.putInt("savings", record.savings);
            entry.putLong("contribution", record.contribution);
            CitizenEntity entity = getCitizen(level, record.entityId);
            if (entity != null) {
                entry.put("inventory", containerList(entity.inventory()));
                ItemStack held = entity.getMainHandItem();
                entry.putString("held", held.isEmpty() ? "" :
                        BuiltInRegistries.ITEM.getKey(held.getItem()).toString());
            } else {
                entry.put("inventory", new ListTag());
            }
            citizenList.add(entry);
        }
        tag.put("citizens", citizenList);

        ListTag memberList = new ListTag();
        for (Member m : town.members.values()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("name", m.name);
            entry.putString("role", m.role.display());
            entry.putString("job", town.jobDisplayName(m.jobId));
            entry.putString("home", town.buildingName(m.homeId));
            entry.putLong("contribution", m.contribution);
            memberList.add(entry);
        }
        tag.put("members", memberList);

        ListTag jobList = new ListTag();
        for (JobType job : CivitasData.allJobs()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("id", job.id().toString());
            entry.putString("name", job.name());
            entry.putString("description", job.description());
            entry.putString("action", job.action().name());
            entry.putInt("slots", town.jobSlots(job.id()));
            entry.putInt("workers", town.workers(job.id().toString()));
            jobList.add(entry);
        }
        tag.put("jobs", jobList);
        tag.putString("playerJobId", member == null ? "" : member.jobId);

        ListTag marketList = new ListTag();
        for (String item : MarketManager.goods()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("item", item);
            entry.putInt("stock", MarketManager.stock(level, town, item));
            entry.putInt("price", MarketManager.price(level, town, item));
            marketList.add(entry);
        }
        tag.put("market", marketList);
        tag.putBoolean("marketOpen", town.market() != null && town.market().status == BuildingStatus.COMPLETE);

        tag.put("playerInventory", containerList(player.getInventory()));
        return tag;
    }

    private static ListTag itemList(Map<String, Integer> items) {
        ListTag result = new ListTag();
        int shown = 0;
        for (Map.Entry<String, Integer> entry : TownStorage.sorted(items)) {
            if (shown++ >= 54) {
                break;
            }
            CompoundTag item = new CompoundTag();
            item.putString("item", entry.getKey());
            item.putInt("count", entry.getValue());
            result.add(item);
        }
        return result;
    }

    private static ListTag containerList(Container container) {
        ListTag result = new ListTag();
        int shown = 0;
        for (int i = 0; i < container.getContainerSize() && shown < 36; i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            CompoundTag item = new CompoundTag();
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            item.putString("item", id == null ? "" : id.toString());
            item.putInt("count", stack.getCount());
            result.add(item);
            shown++;
        }
        return result;
    }

    private static int averageSatisfaction(Town town) {
        int total = 0;
        int count = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            total += record.satisfaction;
            count++;
        }
        return count == 0 ? 0 : total / count;
    }
}
