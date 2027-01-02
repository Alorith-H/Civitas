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
        openNearest(player, 0);
    }

    /** Opens the town screen on the given tab (0 overview … 5 sites). */
    public static void openNearest(ServerPlayer player, int tab) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            town = data.findNear(player.serverLevel().dimension(), player.getX(), player.getZ(), 96.0D);
        }
        if (town == null) {
            msg(player, "§e附近没有 Civitas 城镇。请用原木和泥土合成奠基契约，手持契约右键地面。");
            return;
        }
        town.guiTab = Math.max(0, Math.min(7, tab));
        openOverview(player, town);
    }

    public static void openOverview(ServerPlayer player, Town town) {
        CivitasNetwork.sendSnapshot(player, createSnapshot(player, town));
    }

    // ------------------------------------------------------------------
    // Founding
    // ------------------------------------------------------------------

    public static boolean foundTown(ServerPlayer player, BlockPos clicked) {
        return foundTown(player, clicked, null, null);
    }

    public static boolean foundTown(ServerPlayer player, BlockPos clicked, String requestedName) {
        return foundTown(player, clicked, requestedName, null);
    }

    public static boolean foundTown(ServerPlayer player, BlockPos clicked, String requestedName, String styleId) {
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
        String chosenStyle = styleId;
        if (chosenStyle == null || chosenStyle.isBlank()) {
            chosenStyle = SitePlots.scanStyle(level, center.getX(), center.getZ());
        } else if (CivitasData.styleOrNull(chosenStyle) == null
                && CivitasData.resolveBuilding(chosenStyle, "town_hall") == null) {
            msg(player, "§c未知殖民地风格：" + chosenStyle + "。用 /civitas styles 查看。");
            return false;
        }
        BuildingType hall = CivitasData.resolveBuilding(chosenStyle, "town_hall");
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
        Town town = new Town(UUID.randomUUID(), townName, player.getUUID(), level.dimension(), center);
        town.colonyStyle = chosenStyle == null ? "" : chosenStyle;
        PlanningRules rules = CivitasData.rules();
        town.radius = rules.territoryRadius();
        // New towns wait for the player. Existing saves keep whatever "auto" they already stored.
        town.autoApprove = false;

        if (!placeHallSite(level, town)) {
            msg(player, "§c市政厅工地选址失败，请换一块稍平整的地方。");
            return false;
        }
        BuildingInstance hallBuilding = null;
        for (BuildingInstance building : town.buildings.values()) {
            if (BuildingType.isKind(building.typeId, "town_hall")) {
                hallBuilding = building;
                break;
            }
        }
        if (hallBuilding == null) {
            msg(player, "§c市政厅工地创建失败，请换一块稍平整的地方。");
            return false;
        }

        com.civitas.city.DistrictManager.ensureDefaultDistricts(town);
        com.civitas.city.EraManager.setEra(town, com.civitas.city.Era.PRIMITIVE);
        hallBuilding.builtEra = com.civitas.city.Era.PRIMITIVE;
        hallBuilding.blueprintVersion = hallBuilding.type() == null ? 1 : hallBuilding.type().blueprintVersion();
        hallBuilding.recordHistory(level.getGameTime(), "founded", "empty town hall site");
        com.civitas.city.DistrictManager.assignBuilding(town, hallBuilding);

        Member founder = new Member(player.getUUID(), player.getName().getString(), Member.Role.FOUNDER);
        founder.joinedAt = level.getGameTime();
        founder.homeId = null;
        town.members.put(player.getUUID(), founder);

        int spawned = 0;
        spawned += spawnCitizen(level, town, "civitas:builder", "初始建筑工") != null ? 1 : 0;
        spawned += spawnCitizen(level, town, "civitas:builder", "初始建筑工") != null ? 1 : 0;
        spawned += spawnCitizen(level, town, "civitas:hauler", "初始搬运工") != null ? 1 : 0;
        TownEconomy.linkStarterRelations(town);
        for (CitizenRecord record : town.aliveCitizens()) {
            record.homeId = null;
            record.tenure = "";
            record.openingGranted = true;
            CitizenEntity citizen = getCitizen(level, record.entityId);
            if (citizen != null) {
                citizen.inventory().clearContent();
                citizen.setMainHandItem(net.minecraft.world.item.ItemStack.EMPTY);
                if (record.savings <= 0) {
                    int opening = TownEconomy.rollOpeningFunds();
                    record.savings = opening;
                }
                citizen.setSavings(record.savings);
            }
        }

        town.lastWageDay = Banknotes.wageSlot(level.getDayTime());
        town.lastMigrationTick = level.getGameTime();
        town.lastPlanTick = level.getGameTime();
        town.nextCitizenVariant = spawned;
        com.civitas.ai.mc.CivitasAiRuntime.registerNewTown(level, town.id,
                level.dimension().location().toString(), player.getScoreboardName());
        data.add(town);
        data.setDirty();

        var stylePack = CivitasData.styleOrNull(town.colonyStyle);
        String styleLabel = stylePack == null ? town.colonyStyle : stylePack.name();
        msg(player, "§a城镇 “" + town.name + "” 已奠基。自动审批：§c关§a。");
        msg(player, "§7殖民地风格：§f" + styleLabel + "§7（按周围林木选择，可用 /civitas found style 指定）。");
        msg(player, "§7没有现成建筑、工具和材料。市政厅是草地上围出的 1 级工地，占地按最高级预留，不会垫土。");
        if (town.plannerStatus != null && town.plannerStatus.startsWith("选址")) {
            msg(player, "§e" + town.plannerStatus);
        }
        msg(player, "§7工地在 §f" + hallBuilding.originX + ", " + hallBuilding.originY + ", "
                + hallBuilding.originZ + "§7。市民会空手砍树、做工作台和工地箱，再自己备料。");
        msg(player, "§7往工地箱里放材料或工具可以加快进度。右键施工围栏或工地箱可查看还缺什么。");
        msg(player, "§7已生成 " + spawned + " 名空手市民。市政厅建成后才会提出其他建筑。");
        Civitas.LOGGER.info("Town {} founded at {} by {} (empty hall site, style={})", town.name, center,
                player.getName().getString(), town.colonyStyle);
        openOverview(player, town);
        return true;
    }

    /**
     * Starter goods fill real hall chests first. Anything that does not fit stays in
     * {@link Town#stock} and migrates into new warehouse chests later — never spilled
     * as illegal oversized ItemEntities on the floor.
     */
    private static void seedStarterStock(ServerLevel level, Town town) {
        Map<String, Integer> stock = new LinkedHashMap<>();
        // Build priority: cover warehouse (spruce + stone) then farm/house. Overflow stays in Town.stock.
        stock.put("minecraft:stripped_spruce_log", 160);
        stock.put("minecraft:spruce_planks", 160);
        stock.put("minecraft:spruce_stairs", 96);
        stock.put("minecraft:spruce_slab", 48);
        stock.put("minecraft:spruce_log", 64);
        stock.put("minecraft:spruce_door", 6);
        stock.put("minecraft:spruce_trapdoor", 16);
        stock.put("minecraft:spruce_fence", 24);
        stock.put("minecraft:stone_bricks", 96);
        stock.put("minecraft:andesite", 32);
        stock.put("minecraft:cobblestone", 192);
        stock.put("minecraft:smooth_stone", 48);
        stock.put("minecraft:stone_brick_slab", 24);
        stock.put("minecraft:oak_planks", 192);
        stock.put("minecraft:oak_log", 64);
        stock.put("minecraft:oak_stairs", 96);
        stock.put("minecraft:oak_slab", 48);
        stock.put("minecraft:oak_door", 8);
        stock.put("minecraft:oak_fence", 32);
        stock.put("minecraft:oak_fence_gate", 4);
        stock.put("minecraft:stripped_oak_log", 16);
        stock.put("minecraft:birch_planks", 48);
        stock.put("minecraft:birch_log", 24);
        stock.put("minecraft:birch_stairs", 32);
        stock.put("minecraft:birch_slab", 16);
        stock.put("minecraft:birch_door", 2);
        stock.put("minecraft:glass_pane", 64);
        stock.put("minecraft:glass", 16);
        stock.put("minecraft:lantern", 16);
        stock.put("minecraft:torch", 32);
        stock.put("minecraft:campfire", 6);
        stock.put("minecraft:chest", 16);
        stock.put("minecraft:crafting_table", 4);
        stock.put("minecraft:furnace", 2);
        stock.put("minecraft:smoker", 2);
        stock.put("minecraft:stonecutter", 1);
        stock.put("minecraft:grindstone", 1);
        stock.put("minecraft:loom", 1);
        stock.put("minecraft:anvil", 1);
        stock.put("minecraft:ladder", 8);
        stock.put("minecraft:cobblestone_wall", 16);
        stock.put("minecraft:iron_bars", 16);
        stock.put("minecraft:red_bed", 8);
        stock.put("minecraft:brown_bed", 4);
        stock.put("minecraft:white_carpet", 16);
        stock.put("minecraft:light_gray_carpet", 16);
        stock.put("minecraft:brown_carpet", 24);
        stock.put("minecraft:bookshelf", 8);
        stock.put("minecraft:lectern", 1);
        stock.put("minecraft:bell", 1);
        stock.put("minecraft:flower_pot", 6);
        stock.put("minecraft:hay_block", 8);
        stock.put("minecraft:composter", 2);
        stock.put("minecraft:cauldron", 2);
        stock.put("minecraft:wheat_seeds", 48);
        stock.put("minecraft:dirt", 96);
        stock.put("minecraft:water_bucket", 2);
        stock.put("minecraft:stick", 32);
        stock.put("minecraft:bread", 16);
        stock.put("minecraft:wheat", 16);
        stock.put("minecraft:carrot", 16);
        stock.put("minecraft:coal", 16);
        stock.put("minecraft:iron_ingot", 8);
        stock.put("minecraft:oak_sapling", 8);
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        int spilledToLedger = 0;
        for (Map.Entry<String, Integer> entry : stock.entrySet()) {
            ResourceLocation id = ResourceLocation.tryParse(entry.getKey());
            Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
            if (item == null || item == Blocks.AIR.asItem()) {
                continue;
            }
            int leftover = TownStorage.insert(warehouse, new ItemStack(item, entry.getValue()));
            if (leftover > 0) {
                town.addStock(entry.getKey(), leftover);
                spilledToLedger += leftover;
            }
        }
        town.stockMigrated = town.stock.isEmpty();
        TownStorage.absorbNotesIntoTreasury(level, town);
        Civitas.LOGGER.info("Seeded starter chests for town {} ({} containers, {} items held as ledger reserve)",
                town.name, warehouse.size(), spilledToLedger);
    }

    private static BuildingInstance instantBuildAtOffset(ServerLevel level, Town town, String path,
                                                         int dx, int dz, int facing, String reason) {
        BuildingType type = CivitasData.buildingOrNull(id(path));
        if (type == null) {
            Civitas.LOGGER.warn("Starter building {} missing from data packs", path);
            return null;
        }
        int[] size = type.rotateSize(facing);
        int centerX = town.center.getX() + dx;
        int centerZ = town.center.getZ() + dz;
        int originX = centerX - size[0] / 2;
        int originZ = centerZ - size[1] / 2;
        int originY = TownStructures.resolveFloorY(level, type, originX, originZ, facing,
                TownStructures.groundY(level, centerX, centerZ));
        return instantBuild(level, town, type, centerX, centerZ, originY, facing, reason);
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


    /** Fence the reserved hall on the real grass. Do not move terrain. */
    private static boolean placeHallSite(ServerLevel level, Town town) {
        BuildingType hall = CivitasData.resolveBuilding(town, "town_hall");
        if (hall == null) {
            return false;
        }
        int[] hallSize = hall.rotateSize(0);
        int[] occ = TownStructures.occupiedLocal(hall, 1);
        int[] spot = null;
        int cx = town.center.getX();
        int cz = town.center.getZ();
        for (int radius = 0; radius <= 48 && spot == null; radius += 2) {
            for (int dx = -radius; dx <= radius && spot == null; dx += 2) {
                for (int dz = -radius; dz <= radius; dz += 2) {
                    if (radius > 0 && Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    int hallX = cx + dx - hallSize[0] / 2;
                    int hallZ = cz + dz - hallSize[1] / 2;
                    int x0 = hallX + occ[0];
                    int z0 = hallZ + occ[1];
                    int x1 = hallX + occ[2];
                    int z1 = hallZ + occ[3];
                    if (TownStructures.terrainSpan(level, x0, z0, x1, z1) > 4) {
                        continue;
                    }
                    if (TownStructures.footprintWet(level, x0, z0, x1, z1)) {
                        continue;
                    }
                    spot = new int[]{hallX, hallZ, x0, z0, x1, z1, dx, dz};
                    break;
                }
            }
        }
        if (spot == null) {
            return false;
        }
        int originX = spot[0];
        int originZ = spot[1];
        int originY = TownStructures.medianTerrain(level, spot[2], spot[3], spot[4], spot[5]);
        if (spot[6] != 0 || spot[7] != 0) {
            town.plannerStatus = "选址已从脚下移到更平的地方（" + originX + ", " + originY + ", " + originZ + "）";
        }
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), hall.id(),
                originX, originY, originZ, 0, BuildingStatus.AWAITING_MATERIALS);
        building.level = 1;
        building.totalSteps = hall.buildSteps(1).size();
        building.createdTick = level.getGameTime();
        building.landPaid = true;
        TownEconomy.assignMayorIfPublic(town, building);
        town.buildings.put(building.id, building);
        SitePlots.placeSiteFence(level, building);
        return true;
    }

    private static boolean placeStarterLayout(ServerLevel level, Town town) {
        BuildingType hall = CivitasData.resolveBuilding(town, "town_hall");
        if (hall == null) {
            return false;
        }
        int[] spot = findClusterOrigin(level, town, hall);
        if (spot == null) {
            return false;
        }
        int hallX = spot[0];
        int hallZ = spot[1];
        int[] hallSize = hall.rotateSize(0);
        if (placeAtOrigin(level, town, hall, hallX, hallZ, 0, "初始大厅") == null) {
            return false;
        }
        int gap = 3;
        int hallSouth = hallZ + hallSize[1] - 1;
        BuildingType warehouse = CivitasData.resolveBuilding(town, "warehouse");
        if (warehouse != null) {
            int[] size = warehouse.rotateSize(0);
            int originX = hallX + hallSize[0] + gap;
            int originZ = hallSouth - size[1] + 1;
            placeAtOrigin(level, town, warehouse, originX, originZ, 0, "初始仓库");
        }
        BuildingType hut = CivitasData.resolveBuilding(town, "builder_hut");
        if (hut != null) {
            int[] size = hut.rotateSize(0);
            int originX = hallX - gap - size[0];
            int originZ = hallSouth - size[1] + 1;
            placeAtOrigin(level, town, hut, originX, originZ, 0, "初始工坊");
        }
        BuildingType house = CivitasData.resolveBuilding(town, "house");
        if (house != null) {
            // Door faces north, onto the street that runs along the hall's south side.
            int[] size = house.rotateSize(2);
            int originX = hallX + hallSize[0] / 2 - size[0] / 2;
            int originZ = hallSouth + 1 + gap;
            placeAtOrigin(level, town, house, originX, originZ, 2, "初始住宅");
        }
        TownStructures.paveTownRoads(level, town);
        TownStructures.paveTownPlaza(level, town);
        for (BuildingInstance building : town.buildings.values()) {
            if (building.type() != null && "housing".equals(building.type().category())) {
                TownStructures.decorateHouseYard(level, town, building);
            }
        }
        return town.townHall() != null;
    }

    /**
     * Shift the starter row off the shoreline. The hall, warehouse, hut and
     * house must all sit on dry ground before any of them is placed.
     */
    private static int[] findClusterOrigin(ServerLevel level, Town town, BuildingType hall) {
        BuildingType warehouse = CivitasData.resolveBuilding(town, "warehouse");
        BuildingType hut = CivitasData.resolveBuilding(town, "builder_hut");
        BuildingType house = CivitasData.resolveBuilding(town, "house");
        int[] hallSize = hall.rotateSize(0);
        int gap = 3;
        int cx = town.center.getX();
        int cz = town.center.getZ();
        for (boolean wantHut : new boolean[]{true, false}) {
            for (int radius = 0; radius <= 48; radius += 2) {
                for (int dx = -radius; dx <= radius; dx += 2) {
                    for (int dz = -radius; dz <= radius; dz += 2) {
                        if (radius > 0 && Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                            continue;
                        }
                        int hallX = cx + dx - hallSize[0] / 2;
                        int hallZ = cz + dz - hallSize[1] / 2;
                        if (!TownStructures.padAcceptable(level, hall, hallX, hallZ, 0)) {
                            continue;
                        }
                        int hallSouth = hallZ + hallSize[1] - 1;
                        boolean ok = warehouse == null || TownStructures.padAcceptable(level, warehouse,
                                hallX + hallSize[0] + gap,
                                hallSouth - warehouse.rotateSize(0)[1] + 1, 0);
                        if (ok && wantHut && hut != null) {
                            int[] size = hut.rotateSize(0);
                            ok = TownStructures.padAcceptable(level, hut,
                                    hallX - gap - size[0], hallSouth - size[1] + 1, 0);
                        }
                        if (ok && house != null) {
                            int[] size = house.rotateSize(2);
                            ok = TownStructures.padAcceptable(level, house,
                                    hallX + hallSize[0] / 2 - size[0] / 2, hallSouth + 1 + gap, 2);
                        }
                        if (ok) {
                            return new int[]{hallX, hallZ};
                        }
                    }
                }
            }
        }
        return null;
    }

    private static BuildingInstance placeAtOrigin(ServerLevel level, Town town, BuildingType type,
                                                  int originX, int originZ, int facing, String reason) {
        int[] size = type.rotateSize(facing);
        int centerX = originX + size[0] / 2;
        int centerZ = originZ + size[1] / 2;
        int originY = TownStructures.resolveFloorY(level, type, originX, originZ, facing,
                TownStructures.groundY(level, centerX, centerZ));
        int graded = TownStructures.gradeBuildingPad(level, type, originX, originY, originZ, facing);
        if (graded < 0) {
            Civitas.LOGGER.warn("Skipping {} — slope or water at {},{}", type.name(), originX, originZ);
            return null;
        }
        return instantBuild(level, town, type, centerX, centerZ, originY, facing, reason);
    }

    /** Cut a dirt pillar left by an older founding, then put the fence back on the grass. */
    public static int resiteTown(ServerPlayer player, Town town) {
        if (player == null || town == null) {
            return 0;
        }
        ServerLevel level = player.serverLevel();
        int shaved = 0;
        int sites = 0;
        for (BuildingInstance building : town.buildingList()) {
            if (building.status == BuildingStatus.COMPLETE || building.status == BuildingStatus.ACTIVE) {
                continue;
            }
            if (building.type() == null) {
                continue;
            }
            int[] size = building.footprint();
            int x0 = building.originX;
            int z0 = building.originZ;
            int x1 = building.originX + size[0] - 1;
            int z1 = building.originZ + size[1] - 1;
            SitePlots.removeSiteFence(level, building);
            SitePlots.forgetRing(building);
            shaved += TownStructures.shaveAboveMedian(level, x0, z0, x1, z1);
            building.originY = TownStructures.medianTerrain(level, x0, z0, x1, z1);
            SitePlots.placeSiteFence(level, building);
            sites++;
        }
        markDirty(level);
        msg(player, "§a已削平 " + sites + " 处未完工地的多余泥土（" + shaved
                + " 格），施工围栏重新放在现地面上。请再看一眼，必要时手动补几格。");
        return 1;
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
            TownStructures.clearSite(level, building, true);
        }
        town.buildings.clear();
        town.proposals.clear();
        if (!placeStarterLayout(level, town)) {
            msg(player, "§c重新排布失败，未能放下大厅。箱内物品已尝试送回仓库。");
            markDirty(level);
            return 0;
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
            if (BuildingType.isKind(building.typeId, "farm")) {
                TownStructures.decorateFarmYard(level, town, building);
            } else if (BuildingType.isKind(building.typeId, "market")) {
                TownStructures.decorateMarketYard(level, town, building);
            } else if (BuildingType.isKind(building.typeId, "warehouse")) {
                TownStructures.decorateWarehouseYard(level, town, building);
            } else if (BuildingType.isKind(building.typeId, "builder_hut")) {
                TownStructures.decorateBuilderYard(level, town, building);
            } else if (building.type() != null && "housing".equals(building.type().category())) {
                TownStructures.decorateHouseYard(level, town, building);
            }
        }
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        for (ItemStack stack : saved) {
            int leftover = TownStorage.insert(warehouse, stack);
            if (leftover > 0) {
                ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
                if (itemId != null) {
                    town.addStock(itemId.toString(), leftover);
                }
            }
        }
        town.stockMigrated = town.stock.isEmpty();
        // Sweep litter left by older oversized seed drops, then refill if chests are bare.
        clearNearbyItemEntities(level, town.center, Math.max(24, town.radius));
        if (saved.isEmpty()) {
            seedStarterStock(level, town);
        }
        for (CitizenRecord record : town.citizens.values()) {
            record.homeId = town.findFreeHouse();
        }
        for (Member member : town.members.values()) {
            member.homeId = member.autoHousing ? town.findFreeHouse() : null;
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
                                                 int centerX, int centerZ, int originY, int facing, String reason) {
        int[] size = type.rotateSize(facing);
        int originX = centerX - size[0] / 2;
        int originZ = centerZ - size[1] / 2;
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
        TownEconomy.assignMayorIfPublic(town, building);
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
        return spawnCitizen(level, town, preferredJob, reason, true);
    }

    private static CitizenEntity spawnCitizen(ServerLevel level, Town town, String preferredJob, String reason,
                                              boolean grantOpening) {
        String name = nextName(town);
        String job = preferredJob;
        if (job == null || job.isBlank()) {
            job = chooseJobGap(town).map(JobType::id).map(ResourceLocation::toString).orElse("");
        }
        // Foundation crew keeps builder/hauler even before their workplace exists.
        boolean foundationCrew = reason != null && reason.startsWith("初始");
        if (!job.isBlank() && !town.hasFreeJobSlot(job) && !foundationCrew) {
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
        int openingYuan = grantOpening ? TownEconomy.rollOpeningFunds() : 0;
        record.savings = openingYuan;
        record.openingGranted = true;
        entity.setSavings(openingYuan);
        town.citizens.put(record.entityId, record);
        TownEconomy.assignHomeSmart(level, town, record);
        if (record.rents()) {
            record.activity = grantOpening
                    ? "刚迁入，暂住旅馆（启动资金 " + openingYuan + " 元）"
                    : "刚迁入，暂住旅馆";
        } else if (record.homeId != null) {
            record.activity = grantOpening
                    ? "刚迁入，入住住宅（启动资金 " + openingYuan + " 元）"
                    : "刚迁入，入住住宅";
        } else {
            record.activity = grantOpening
                    ? "刚迁入，暂无床位（启动资金 " + openingYuan + " 元）"
                    : "刚迁入，暂无床位";
        }
        entity.setActivity(record.activity);
        markDirty(level);
        Civitas.LOGGER.info("Citizen {} ({}) joined town {} ({}) appearance={} arms, offline skin UUID seed",
                name, job, town.name, reason, entity.isSlim() ? "slim" : "wide");
        return entity;
    }

    private static Optional<JobType> chooseJobGap(Town town) {
        List<JobType> jobs = new ArrayList<>(CivitasData.allJobs());
        boolean needBuilders = needsConstructionWorkers(town);
        jobs.sort(Comparator.comparingInt(job -> {
            int base = switch (job.action()) {
                case BUILD -> needBuilders ? -1 : 5;
                case HAUL -> needBuilders ? 0 : 3;
                case FARM -> 1;
                case MINE -> 2;
                case LUMBER -> 3;
                case SMELT -> 3;
                case MERCHANT -> 4;
                case POLICE -> 9;
            };
            return base;
        }));
        for (JobType job : jobs) {
            // Police posts are filled only by PoliceDuty from an enabled real police station.
            if (job.action() == JobType.Action.POLICE) {
                continue;
            }
            if (town.jobSlots(job.id()) > town.workers(job.id().toString())) {
                return Optional.of(job);
            }
        }
        // Early game: keep at least one builder employed so the first workplaces can be raised.
        if (needBuilders) {
            JobType builder = CivitasData.jobOrNull(id("builder"));
            if (builder != null && town.npcWorkers(builder.id().toString()) < 2) {
                return Optional.of(builder);
            }
        }
        return Optional.empty();
    }

    private static boolean needsConstructionWorkers(Town town) {
        return town.firstCompletedKind("builder_hut") == null || hasPendingConstruction(town);
    }

    private static boolean hasPendingConstruction(Town town) {
        for (Proposal proposal : town.proposals.values()) {
            if (proposal != null) {
                return true;
            }
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.status.underWorks()) {
                return true;
            }
        }
        return false;
    }

    /** An open street cell outside every building footprint. */
    private static void clearNearbyItemEntities(ServerLevel level, BlockPos center, int radius) {
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(
                center.getX() - radius, center.getY() - 16, center.getZ() - radius,
                center.getX() + radius, center.getY() + 24, center.getZ() + radius);
        int removed = 0;
        for (net.minecraft.world.entity.item.ItemEntity item
                : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box)) {
            if (item.isAlive()) {
                item.discard();
                removed++;
            }
        }
        if (removed > 0) {
            Civitas.LOGGER.info("Cleared {} ground item entities near {}", removed, center);
        }
    }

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
        // A stale record must not refund a meal while the entity is loading.
        if (town != null && BreadMeal.locked(town, citizen.getUUID())) return;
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
        int beforeHappiness = record.satisfaction;
        int satisfaction = CitizenHappiness.apply(
                citizen.level() instanceof ServerLevel serverLevel ? serverLevel : null, town, record);
        if (beforeHappiness != satisfaction) {
            changed = true;
        }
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
            CitizenRelations.removeCitizen(town, citizen.getUUID());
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
        // tick() samples server ticks, while saved world time may have any offset
        // after a reload. Use the same clock so maintenance cannot be skipped forever.
        int maintenanceTick = level.getServer().getTickCount();
        if (maintenanceTick % 200 == 0) {
            TownStructures.ensureTownDoors(level, town);
            for (BuildingInstance building : town.buildingList()) {
                // Never touch a building whose chunks are not loaded: placing fences or
                // adopting/clearing the site chest must only happen around a loaded plot.
                if (!level.isLoaded(building.corePos())) {
                    continue;
                }
                if (building.status == BuildingStatus.COMPLETE || building.status == BuildingStatus.ACTIVE) {
                    if (maintenanceTick % 600 == 0) {
                        SitePlots.gentleBorder(level, building);
                    }
                } else if (building.type() != null && building.status != BuildingStatus.UPGRADING
                        && building.status != BuildingStatus.UNDER_RENOVATION) {
                    SitePlots.placeSiteFence(level, building);
                    SitePlots.adoptChest(level, building);
                }
            }
        }

        for (BuildingInstance building : town.buildingList()) {
            if (building.status != BuildingStatus.AWAITING_MATERIALS) {
                continue;
            }
            BuildingType type = building.type();
            if (type == null) {
                continue;
            }
            Map<String, Integer> missing = missingMaterials(level, town, building, type.buildMaterials());
            boolean ready = missing.isEmpty() || building.hasSiteChest;
            if (ready) {
                building.paidMaterials.clear();
                building.paidMaterials.putAll(type.buildMaterials());
                if (building.placedSteps > 0 && building.buildTasks.isEmpty()) {
                    // NEW crews can already have built a prefix before the chest arrived.
                    building.status = BuildingStatus.CONSTRUCTION;
                    building.totalSteps = type.buildSteps(building.level).size();
                    building.containersReady = false;
                    if (TownStructures.reconcileBuiltPrefix(level, building)) {
                        onBuildingCompleted(level, town, building, null);
                        continue;
                    }
                } else {
                    TownStructures.startConstruction(level, building);
                }
                markDirty(level);
                notifyTown(level, town, missing.isEmpty()
                        ? "§a材料已备齐：" + type.name() + " 开始施工。"
                        : "§a" + type.name() + " 工地箱已就位，建筑工按到货的材料逐块施工。");
            } else {
                ensureWaitingMarker(level, building);
                SitePlots.placeSiteFence(level, building);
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

        if (maintenanceTick % 600 == 0) {
            maintainProductionSites(level, town);
        }
        // Reconcile police duty before payroll so suspended officers are not paid.
        PoliceDuty.reconcile(level, town, now);
        settleWageArrears(level, town);
        distributeWages(level, town);
        TownEconomy.collectInnRent(level, town);
        TownEconomy.radiateAspiration(town);
        tryOwnerUpgrades(level, town);
        assignHomes(level, town);
        assignJobs(level, town);
        PoliceDuty.reconcile(level, town, now);
        CitizenGathering.tick(level, town);
        CitizenRelations.tick(level, town);
        CitizenHappiness.refreshTown(level, town);
        updateFiscalCrisisWarning(level, town);
        CitizenMigration.tick(level, town, now);
    }

    private static void maintainProductionSites(ServerLevel level, Town town) {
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
        BlockPos pos = TownStructures.coreMarkerPos(building);
        if (level.isLoaded(pos) && level.getBlockState(pos).isAir()) {
            level.setBlockAndUpdate(pos, CivitasRegistry.BLUEPRINT_MARKER.get().defaultBlockState());
        }
    }

    static void maybePlan(ServerLevel level, Town town) {
        PlanningRules rules = CivitasData.rules();
        if (town.firstCompletedKind("town_hall") == null) {
            town.plannerStatus = "市政厅尚未建成，暂不提出其他建筑";
            return;
        }
        com.civitas.city.DistrictManager.ensureDefaultDistricts(town);
        if (com.civitas.city.EraManager.tryAdvance(town)) {
            notifyTown(level, town, "§a城镇升至 §f"
                    + com.civitas.city.EraManager.getEra(town).display()
                    + "§a。可规划新设施，已有建筑保留原等级。");
            markDirty(level);
        }
        // Advancing the era does not consume a proposal slot.
        if (town.proposals.size() >= rules.maxPendingProposals()) {
            town.plannerStatus = "提案已满，等待审批";
            return;
        }

        BuildingType target = com.civitas.city.CityPlanner.nextNeed(level, town);
        // Give other needs one planning turn after a failed farm search.
        town.farmSearchHint = "";
        String reason = town.plannerStatus;
        if (target == null) {
            town.plannerStatus = "当前需求已满足，等待人口或物资变化";
            return;
        }
        if (!com.civitas.city.EraManager.categoryUnlocked(town, target.category())
                || !com.civitas.city.EraManager.blueprintEraAllowed(town,
                com.civitas.city.BlueprintRegistry.eraOf(target))) {
            town.plannerStatus = "城镇等级未解锁：" + target.name();
            return;
        }
        reason = "城镇等级 " + com.civitas.city.EraManager.getEra(town).display()
                + " 规划需求：" + target.name();

        Proposal proposal = Planner.propose(level, town, target, reason);
        if (proposal == null) {
            if (BuildingType.isKind(target.id(), "farm")) {
                town.plannerStatus = town.farmSearchHint;
                return;
            }
            town.plannerStatus = "找不到合法地块；请清理周边或换缓坡地形";
            Civitas.LOGGER.warn("Planner failed to find a site for {} in town {}", target.id(), town.name);
            return;
        }
        if (!proposalAllowed(town, proposal, target)) {
            town.plannerStatus = "城区政策不允许在此建造 " + target.name();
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
        String kind = BuildingType.kindOf(typeId);
        for (Proposal proposal : town.proposals.values()) {
            if (BuildingType.isKind(proposal.typeId, kind)) {
                return true;
            }
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (BuildingType.isKind(building.typeId, kind) && building.status != BuildingStatus.COMPLETE) {
                return true;
            }
        }
        return false;
    }

    /**
     * Daily wage is drawn from the abstract town treasury into personal savings.
     * No physical note items are created or destroyed. Unpaid eligible wages
     * accrue on the citizen arrears ledger and are settled later from real funds.
     */
    private static void distributeWages(ServerLevel level, Town town) {
        long day = Banknotes.wageSlot(level.getDayTime());
        if (town.lastWageDay == day) {
            return;
        }
        town.lastWageDay = day;
        TownStorage.absorbNotesIntoTreasury(level, town);
        long arrearsBefore = town.totalWageArrears();
        settleWageArrears(level, town);
        int paid = 0;
        int due = 0;
        int accrued = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.jobId == null || record.jobId.isBlank()) {
                continue;
            }
            int wage = TownEconomy.jobWage(record.jobId);
            if (wage <= 0) {
                continue;
            }
            // Suspended police keep the job id but receive no wage and accrue no arrears.
            if (PoliceDuty.isPolice(record) && !PoliceDuty.eligibleForWage(level, town, record)) {
                continue;
            }
            due++;
            if (town.debitTreasury(wage)) {
                town.wageExpense += wage;
                creditCitizenSavings(level, record, wage);
                record.activity = "领到工资 " + wage + " 元，已存入存款";
                paid++;
            } else {
                accrueWageArrears(record, wage);
                accrued += wage;
                record.activity = "欠薪 " + record.wageArrears + " 元";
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
            if (town.debitTreasury(wage)) {
                town.wageExpense += wage;
                // Credit as abstract message; optional notes only if player already holds them.
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§a已从城镇金库领取工资 §f" + wage + " §a元（记入城镇账目）。"));
                paid++;
            }
        }
        town.wagesPaid += paid;
        if (due > 0) {
            Civitas.LOGGER.info("Town {} daily wages: {}/{} workers paid, arrears={}",
                    town.name, paid, due, town.totalWageArrears());
        }
        if (accrued > 0) {
            TownChronicle.record(level, town, "arrears_accrued", "arrears_accrued:" + day,
                    "工资欠薪计提 " + accrued + " 元");
        }
        if (arrearsBefore > 0L && town.totalWageArrears() == 0L) {
            TownChronicle.record(level, town, "arrears_settled", "arrears_settled:" + day,
                    "工资欠薪已全部补发");
        }
        markDirty(level);
    }

    /**
     * Pay down persisted wage arrears from the real town treasury. Partial
     * settlement is allowed; the treasury never goes negative and no money is
     * created. Suspended or unemployed citizens keep previously accrued arrears
     * and can still be repaid, but they do not accrue new amounts here.
     */
    private static void settleWageArrears(ServerLevel level, Town town) {
        if (town.treasuryYuan <= 0) {
            return;
        }
        boolean changed = false;
        for (CitizenRecord record : town.aliveCitizens()) {
            int owed = Math.max(0, record.wageArrears);
            if (owed <= 0) {
                continue;
            }
            int available = Math.max(0, town.treasuryYuan);
            if (available <= 0) {
                break;
            }
            int pay = Math.min(owed, available);
            if (pay <= 0 || !town.debitTreasury(pay)) {
                break;
            }
            town.wageExpense += pay;
            creditCitizenSavings(level, record, pay);
            record.wageArrears = owed - pay;
            if (record.wageArrears <= 0) {
                record.wageArrears = 0;
                record.activity = "补发欠薪 " + pay + " 元，已存入存款";
            } else {
                record.activity = "补发欠薪 " + pay + " 元，仍欠 " + record.wageArrears + " 元";
            }
            town.wagesPaid++;
            changed = true;
            Civitas.LOGGER.info("Town {} back-paid {} yuan wage arrears to {}, remaining={}",
                    town.name, pay, record.name, record.wageArrears);
        }
        if (changed) {
            markDirty(level);
        }
    }

    private static void accrueWageArrears(CitizenRecord record, int wage) {
        if (record == null || wage <= 0) {
            return;
        }
        long next = (long) Math.max(0, record.wageArrears) + wage;
        record.wageArrears = next > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) next;
    }

    private static void creditCitizenSavings(ServerLevel level, CitizenRecord record, int amount) {
        if (record == null || amount <= 0) {
            return;
        }
        CitizenEntity citizen = getCitizen(level, record.entityId);
        if (citizen != null) {
            citizen.addSavings(amount);
            record.savings = citizen.savings();
        } else {
            record.savings = Math.max(0, record.savings) + amount;
        }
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
            if (member.homeId == null && member.autoHousing) {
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
                continue;
            }
            record.jobId = gap.get().id().toString();
            CitizenEntity entity = getCitizen(level, record.entityId);
            if (entity != null) {
                entity.setJobId(record.jobId);
                entity.setActivity("接取工作：" + gap.get().name());
            }
            markDirty(level);
            Civitas.LOGGER.info("Assigned job {} to unemployed citizen {} in {}",
                    record.jobId, record.name, town.name);
        }
        reassignFarmers(level, town);
    }

    /** In a shortage keep one operational farm staffed without taking the last builder. */
    static boolean canStaffFarm(int slots, int farmers, int builders, boolean busy, boolean shortFood) {
        return slots > farmers && builders > 1 && (!busy || farmers == 0 && shortFood);
    }

    private static void reassignFarmers(ServerLevel level, Town town) {
        int slots = town.jobSlots("civitas:farmer");
        int farmers = town.workers("civitas:farmer");
        // A missing hut still gives builders hiring priority, but is not a real
        // work order. An idle second builder can tend an already finished farm.
        boolean busy = hasPendingConstruction(town);
        if (slots <= farmers || town.npcWorkers("civitas:builder") <= 1) return;
        boolean shortFood = busy && !CitizenMigration.foodAvailable(foodCount(level, town), town.citizenCount());
        for (CitizenRecord record : town.aliveCitizens()) {
            if (!canStaffFarm(slots, farmers, town.npcWorkers("civitas:builder"), busy, shortFood)) {
                break;
            }
            if (!"civitas:builder".equals(record.jobId)) {
                continue;
            }
            CitizenEntity entity = getCitizen(level, record.entityId);
            if (busy && (entity == null || !entity.inventory().isEmpty())) continue;
            record.jobId = "civitas:farmer";
            farmers++;
            if (entity != null) {
                entity.setJobId(record.jobId);
                entity.setActivity("接取工作：农夫");
            }
            markDirty(level);
            Civitas.LOGGER.info("Assigned job civitas:farmer to builder {} in {}", record.name, town.name);
        }
    }

    public static CitizenEntity getCitizenPublic(ServerLevel level, UUID uuid) {
        return getCitizen(level, uuid);
    }

    private static CitizenEntity getCitizen(ServerLevel level, UUID uuid) {
        if (level.getEntity(uuid) instanceof CitizenEntity citizen) {
            return citizen;
        }
        return null;
    }

    /** R100 immigrant: registered citizen with no printed opening funds. */
    public static CitizenEntity spawnImmigrant(ServerLevel level, Town town) {
        return spawnCitizen(level, town, "", "住房与食物吸引了新市民", false);
    }

    public static void notifyTownPublic(ServerLevel level, Town town, String message) {
        notifyTown(level, town, message);
    }

    // ------------------------------------------------------------------
    // Approval / construction
    // ------------------------------------------------------------------

    private static boolean proposalAllowed(Town town, Proposal proposal, BuildingType type) {
        int[] size = type.rotateSize(proposal.facing);
        var district = com.civitas.city.DistrictManager.findDistrict(town,
                proposal.originX + size[0] / 2, proposal.originZ + size[1] / 2);
        return com.civitas.city.DistrictManager.policyAllows(town, type, district);
    }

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
        // A pending preview is not permission to build. Policy can change
        // between planning and the player's click (or the automatic approval).
        boolean field = BuildingType.isKind(type.id(), "farm");
        boolean allowed = proposalAllowed(town, proposal, type);
        if (!allowed && (!field || actor == null || automated)) {
            if (actor != null) msg(actor, "§e城镇等级或城区政策不允许在此建造 " + type.name()
                    + "。原提案保留，未扣款。");
            return false;
        }
        int[] pad = type.rotateSize(proposal.facing);
        for (int x = proposal.originX >> 4; x <= (proposal.originX + pad[0] - 1) >> 4; x++) {
            for (int z = proposal.originZ >> 4; z <= (proposal.originZ + pad[1] - 1) >> 4; z++) {
                if (!level.hasChunk(x, z)) {
                    if (actor != null) msg(actor, "§e地块未完全加载，请靠近后再批准。原提案保留，未扣款。");
                    return false;
                }
            }
        }
        TownStructures.removePreview(level, proposal);
        // Revalidate before charging land. An approval never follows a change of address.
        boolean valid;
        if (field) {
            town.proposals.remove(proposal.id);
            try {
                valid = allowed && TownStructures.siteUsable(level, town, type, proposal.originX, proposal.originY,
                        proposal.originZ, proposal.facing);
            } finally {
                town.proposals.put(proposal.id, proposal);
            }
        } else valid = TownStructures.gradeable(level, type, proposal.originX, proposal.originZ, proposal.facing);
        if (!valid) {
            Proposal next = null;
            if (!automated && actor != null) {
                town.proposals.remove(proposal.id);
                try {
                    next = Planner.propose(level, town, type, proposal.reason);
                    if (next != null && !proposalAllowed(town, next, type)) next = null;
                } finally {
                    if (next == null) town.proposals.put(proposal.id, proposal);
                }
            }
            if (next != null) {
                // A new farm site gets a fresh review period even with auto approval enabled.
                if (!field) next.createdTick = proposal.createdTick;
                town.proposals.put(next.id, next);
                TownStructures.placePreview(level, next);
                markDirty(level);
                if (field) town.plannerStatus = "农场已改址，待重新批准 " + next.originX + "," + next.originZ;
                msg(actor, (field ? "§e农场地块已失效，未扣款。新选址 " : "§e原地块无法整平，未扣款。新选址 ") + next.originX + ", " + next.originZ + "，请查看后重新批准。");
            } else {
                TownStructures.placePreview(level, proposal);
                if (field && actor != null) {
                    town.plannerStatus = town.farmSearchHint.replace("将继续找地", "再点批准可继续找地");
                    msg(actor, "§e" + town.plannerStatus + "。原提案保留，未扣款。");
                } else if (actor != null) msg(actor, "§c地块过陡，暂无合适新址。原提案保留，未扣款。");
            }
            return false;
        }
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(),
                proposal.originX, proposal.originY, proposal.originZ, proposal.facing,
                BuildingStatus.AWAITING_MATERIALS);
        building.blueprintVersion = type.blueprintVersion();
        building.totalSteps = type.buildSteps().size();
        building.createdTick = level.getGameTime();
        if (type.effectiveHousing(1) > 0 && !type.lodging()) {
            int cost = TownEconomy.landCost(type);
            if (town.treasuryYuan > Integer.MAX_VALUE - cost) {
                if (actor != null) msg(actor, "§c金库余额将超出上限，未收取地价。");
                TownStructures.placePreview(level, proposal);
                return false;
            }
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
        int graded = TownStructures.gradeBuildingPad(level, type,
                proposal.originX, proposal.originY, proposal.originZ, proposal.facing);
        if (graded < 0) {
            if (actor != null) {
                msg(actor, "§c地块太陡或有水，无法整平，换一块地再提。");
            }
            TownStructures.placePreview(level, proposal);
            return false;
        }
        // gradeBuildingPad returns the number of blocks changed, not the floor Y.`r`n        // The proposal already carries the resolved floor, and grading is done relative to it.
        town.proposals.remove(proposal.id);
        TownEconomy.assignMayorIfPublic(town, building);
        town.buildings.put(building.id, building);
        SitePlots.placeSiteFence(level, building);
        Map<String, Integer> missing = missingMaterials(level, town, building, type.buildMaterials());
        if (missing.isEmpty()) {
            building.paidMaterials.putAll(type.buildMaterials());
            TownStructures.startConstruction(level, building);
            notifyTown(level, town, (automated ? "§a[自动审批] " : "§a[已批准] ") + type.name()
                    + " 开工；建筑工优先从工地箱取料。");
        } else {
            ensureWaitingMarker(level, building);
            notifyTown(level, town, (automated ? "§e[自动审批] " : "§e[已批准] ") + type.name()
                    + " 已用施工围栏圈出。市民会自己备料，或由专岗送到工地箱。还缺："
                    + formatMaterials(missing));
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
        if (!building.isOperational() && building.status != BuildingStatus.COMPLETE
                && building.status != BuildingStatus.ACTIVE) {
            return;
        }
        building.status = BuildingStatus.COMPLETE;
        building.workClaimCitizen = null;
        building.builtEra = com.civitas.city.EraManager.getEra(town);
        if (building.type() != null) {
            building.blueprintVersion = building.type().blueprintVersion();
        }
        boolean firstCompletion = building.history.stream().noneMatch(entry -> "completed".equals(entry.event));
        if (firstCompletion) {
            building.recordHistory(level.getGameTime(), "completed", building.typeId.toString());
            TownChronicle.record(level, town, "completed", "completed:" + building.id,
                    "建筑完工：" + building.typeName());
            int grant = TownEconomy.settleFoundingGrant(town, building, CivitasData.rules().starterTreasury());
            if (grant > 0) {
                String message = "首座市政厅完工，建镇契约一次性拨款 " + grant + " 元已入金库。";
                TownChronicle.record(level, town, "founding_grant", "founding_grant:" + town.id, message);
                building.recordHistory(level.getGameTime(), "founding_grant", "system " + grant);
                Civitas.LOGGER.info("Charter grant town={} hall={} source=system yuan={}", town.id, building.id, grant);
                notifyTown(level, town, "§a" + message);
            }
        }
        com.civitas.city.DistrictManager.assignBuilding(town, building);
        com.civitas.city.BuildingInspector.validateComplete(level, building);
        markDirty(level);
        notifyTown(level, town, "§a建筑完工：" + building.typeName() + "。岗位/容量已生效。");
        TownStorage.ensureContainers(level, town, building);
        TownStructures.clearDoorPorch(level, building);
        TownStructures.paveRoadToCenter(level, town, building);
        if (BuildingType.isKind(building.typeId, "mine")) {
            TownStructures.prepareMine(level, town, building);
        } else if (BuildingType.isKind(building.typeId, "lumber_camp")) {
            TownStructures.ensureLumberGrove(level, town, building);
        } else if (BuildingType.isKind(building.typeId, "farm")) {
            TownStructures.decorateFarmYard(level, town, building);
        } else if (BuildingType.isKind(building.typeId, "market")) {
            TownStructures.decorateMarketYard(level, town, building);
        } else if (BuildingType.isKind(building.typeId, "warehouse")) {
            TownStructures.decorateWarehouseYard(level, town, building);
        } else if (BuildingType.isKind(building.typeId, "builder_hut")) {
            TownStructures.decorateBuilderYard(level, town, building);
        } else if (BuildingType.isKind(building.typeId, "house")
                || (building.type() != null && "housing".equals(building.type().category()))) {
            TownStructures.decorateHouseYard(level, town, building);
        }
        assignJobs(level, town);
        assignHomes(level, town);
        if (builder != null) {
            TownManager.addContribution(town, builder, 25);
        }
        Civitas.LOGGER.info("Building {} completed in town {}", building.typeName(), town.name);
    }

    /** Finalize an in-place upgrade without rebuilding the house or re-decorating its yard. */
    public static void onBuildingUpgraded(ServerLevel level, Town town, BuildingInstance building) {
        if (level == null || town == null || building == null || building.status != BuildingStatus.COMPLETE) {
            return;
        }
        if (building.history.stream().anyMatch(entry -> "upgraded".equals(entry.event)
                && entry.detail.startsWith("level " + building.level))) {
            return;
        }
        building.workClaimCitizen = null;
        building.builtEra = com.civitas.city.EraManager.getEra(town);
        if (building.type() != null) {
            building.blueprintVersion = building.type().blueprintVersion();
        }
        building.recordHistory(level.getGameTime(), "upgraded", "level " + building.level);
        com.civitas.city.DistrictManager.assignBuilding(town, building);
        com.civitas.city.BuildingInspector.validateComplete(level, building);
        if (building.ramp.active() && !building.ramp.retiring()) {
            building.ramp.retire();
        }
        TownStorage.ensureContainers(level, town, building);
        markDirty(level);
        notifyTown(level, town, "§a建筑升级完成：" + building.typeName() + " 已达到 " + building.level + " 级。 ");
        assignJobs(level, town);
        assignHomes(level, town);
        Civitas.LOGGER.info("Building {} upgraded to level {} in town {}", building.typeName(), building.level, town.name);
    }

    public static void addStockToTown(ServerLevel level, Town town, String itemId, int count) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null || count <= 0) {
            return;
        }
        int leftover = count;
        // 先塞在建工地的工地箱：建筑工只从工地箱/仓库取料，放在别处他们拿不到。
        for (BuildingInstance site : town.buildingList()) {
            if (leftover <= 0) {
                break;
            }
            if (site.hasSiteChest && site.placedSteps < site.totalSteps
                    && (buildingNeeds(site, item) || CivitasData.rules().isFood(itemId))) {
                Container chest = TownStorage.siteContainer(level, site);
                if (chest != null) {
                    leftover = TownStorage.insert(java.util.List.of(chest), new ItemStack(item, leftover));
                }
            }
        }
        if (leftover > 0) {
            leftover = TownStorage.insert(TownStorage.warehouseContainers(level, town), new ItemStack(item, leftover));
        }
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

    /** 工地图纸里还要用到这个物品吗？工地箱只收本建筑需要的料，免得被杂物占满。 */
    private static boolean buildingNeeds(BuildingInstance building, Item item) {
        if (building == null || building.type() == null) {
            return false;
        }
        int view = building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0
                ? building.upgradeTarget : Math.max(1, building.level);
        for (BuildingType.BuildStep step : building.type().buildSteps(view)) {
            var target = TownStructures.targetFor(building, step);
            if (target != null && target.state() != null && target.state().getBlock().asItem() == item) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Player actions
    // ------------------------------------------------------------------

    public static int changeOfficer(ServerPlayer player, Town town, String target, boolean add) {
        long tick = player.serverLevel().getGameTime();
        var outcome = add
                ? TownRoles.appointOfficer(town, player.getUUID(), target, tick)
                : TownRoles.removeOfficer(town, player.getUUID(), target, tick);
        if (!outcome.ok) {
            TownManager.msg(player, "§c" + outcome.message);
            return 0;
        }
        if (outcome.changed) {
            TownChronicle.record(player.serverLevel(), town, "role",
                    outcome.chronicleKey, outcome.chronicleText);
            TownManager.markDirty(player.serverLevel());
        }
        TownManager.msg(player, "§a" + outcome.message);
        return 1;
    }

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
            case "gathering" -> {
                PlayerSocial.gathering(player, town, tag);
                return;
            }
            case "site_supply" -> {
                String message = PlayerSiteSupply.deposit(player, town, tag);
                var reply = createSnapshot(player, town);
                reply.putString("supplyNotice", message);
                reply.putString("supplySite", target);
                CivitasNetwork.sendSnapshot(player, reply);
                return;
            }
            case "supply_report" -> {
                CompoundTag reply = new CompoundTag();
                reply.putBoolean("supplyReply", true);
                reply.putString("townId", target);
                if (town.id.toString().equals(target) && SupplyReport.allowed(player, town)) {
                    reply.put("supplies", SupplyReport.groups(player, town));
                }
                CivitasNetwork.sendSnapshot(player, reply);
                return;
            }
            case "refresh" -> {
            }
            case "officer_add", "officer_remove" -> {
                if (!town.id.toString().equals(arg) || !TownRoles.isMember(town, player.getUUID())) {
                    msg(player, "§c城镇或成员身份已变更，请刷新。");
                } else {
                    try {
                        String id = UUID.fromString(target).toString();
                        if (!id.equals(target)) throw new IllegalArgumentException();
                        changeOfficer(player, town, id, action.equals("officer_add"));
                    } catch (IllegalArgumentException invalid) {
                        msg(player, "§c无效成员编号。");
                    }
                }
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
            case "decree" -> {
                boolean valid = town.id.toString().equals(tag.getString("townId"))
                        && TownDecrees.names().contains(target);
                boolean ok = valid && changeDecree(player, town, target, arg) == 1;
                CompoundTag reply = createSnapshot(player, town);
                reply.putString("decreeNotice", ok ? "已确认，当前值如下" : "修改被拒绝，请检查权限、城镇和输入值");
                CivitasNetwork.sendSnapshot(player, reply);
                return;
            }
            case "join" -> joinTown(player, town, level);
            case "job" -> takeJob(player, town, arg, level);
            case "eat" -> eatFromTown(player, town);
            case "deposit_food" -> depositFood(player, town, level);
            case "work" -> playerWork(player, town, level);
            case "housing" -> {
                PlayerHousing.handle(player, town, tag);
                return;
            }
            case "leave_job" -> {
                Member worker = town.members.get(player.getUUID());
                if (worker == null || target.isBlank() || !target.equals(worker.jobId)
                        || !town.id.toString().equals(tag.getString("townId"))) {
                    msg(player, "§e职业或城镇已变化，请刷新岗位。");
                } else {
                    worker.jobId = "";
                    markDirty(level);
                    msg(player, "§a已辞去本职，保留贡献，可继续临时帮工。");
                }
            }
            case "help_job" -> {
                JobType job = CivitasData.jobOrNull(target);
                if (!town.id.toString().equals(tag.getString("townId"))
                        || !PlayerWork.canHelp(town, town.members.get(player.getUUID()), job)) {
                    msg(player, "§e城镇或岗位已变更，当前无法帮工。");
                } else {
                    playerWork(player, town, level, job);
                }
            }
            case "market_buy" -> MarketManager.playerBuy(player, town, arg, 1);
            case "market_sell" -> MarketManager.playerSell(player, town, arg, 1);
            case "market_order" -> MarketDelivery.create(player, town, arg);
            case "market_order_cancel" -> MarketDelivery.cancel(player, town, arg);
            case "finance" -> showFinance(player, town);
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

    private static void showFinance(ServerPlayer player, Town town) {
        if (!TownRoles.canView(town, player.getUUID())) {
            msg(player, "§c你不是该城镇成员，无法查看财政。");
            return;
        }
        msg(player, financeSummary(player.serverLevel(), town, player.getUUID()));
    }

    public static String financeSummary(ServerLevel level, Town town) {
        return financeSummary(level, town, null);
    }

    public static String financeSummary(ServerLevel level, Town town, UUID viewer) {
        int obligations = activeDailyWageObligations(level, town);
        return "§6财政概览 §f税率 " + town.marketTaxPercent + "% §f财政余额 "
                + town.treasuryYuan + " 元 §f累计税收 " + town.taxCollected + " 元 §f累计工资 "
                + town.wagesPaid + " 元 §f工资支出 " + town.wageExpense + " 元 §f当前欠薪 "
                + town.totalWageArrears() + " 元 §f累计捐赠 " + town.donationIncome
                + " 元 §f累计救济 " + town.reliefExpense
                + " 元 §f累计采购 " + town.procurementExpense
                + " 元 §f采购预算 " + budgetLabel(town.procurementBudget)
                + " §f救济预算 " + budgetLabel(town.reliefBudget)
                + (viewer == null ? "" : " §f我的声望 " + town.reputationOf(viewer))
                + " §f财政状态 " + town.fiscalStatus(obligations);
    }

    private static String budgetLabel(int budget) {
        return budget < 0 ? "不限" : budget + " 元";
    }

    public static int activeDailyWageObligations(ServerLevel level, Town town) {
        int due = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.jobId == null || record.jobId.isBlank()) {
                continue;
            }
            int wage = TownEconomy.jobWage(record.jobId);
            if (wage <= 0) {
                continue;
            }
            if (PoliceDuty.isPolice(record) && (level == null || !PoliceDuty.eligibleForWage(level, town, record))) {
                continue;
            }
            due += wage;
        }
        for (Member member : town.members.values()) {
            if (member.jobId == null || member.jobId.isBlank()) {
                continue;
            }
            int wage = TownEconomy.jobWage(member.jobId);
            if (wage > 0) {
                due += wage;
            }
        }
        return due;
    }

    /**
     * Convert real player banknotes into the abstract town treasury. Physical
     * notes leave the inventory; the treasury ledger increases by the same yuan.
     */
    public static boolean donateToTreasury(ServerPlayer player, Town town, int amount) {
        if (player == null || town == null) {
            return false;
        }
        if (amount <= 0) {
            msg(player, "§c捐赠金额必须是正整数。");
            return false;
        }
        if (!town.isMember(player.getUUID())) {
            msg(player, "§c只有本城镇成员可以向金库捐赠。");
            return false;
        }
        if (town.treasuryYuan > Integer.MAX_VALUE - amount) {
            msg(player, "§c金库余额将溢出，捐赠取消。");
            return false;
        }
        var inventory = player.getInventory();
        int available = Banknotes.valueIn(List.of(inventory));
        if (available < amount) {
            msg(player, "§c背包纸币不足：需要 " + amount + " 元，现有 " + available + " 元。");
            return false;
        }
        ItemStack[] snapshot = new ItemStack[inventory.getContainerSize()];
        for (int i = 0; i < snapshot.length; i++) {
            snapshot[i] = inventory.getItem(i).copy();
        }
        Banknotes.Cash cash = Banknotes.take(List.of(inventory), amount);
        if (cash == null || cash.paidYuan() != amount) {
            restoreInventory(inventory, snapshot);
            msg(player, "§c无法从背包中准确取出 " + amount + " 元纸币，捐赠取消。");
            return false;
        }
        if (!Banknotes.put(List.of(inventory), cash.looseChange()).isEmpty()) {
            restoreInventory(inventory, snapshot);
            msg(player, "§c背包空间不足，无法找零，捐赠取消。");
            return false;
        }
        int after = Banknotes.valueIn(List.of(inventory));
        if (after != available - amount) {
            restoreInventory(inventory, snapshot);
            msg(player, "§c纸币扣款与捐赠金额不一致，捐赠取消。");
            return false;
        }
        town.creditTreasury(amount);
        town.donationIncome += amount;
        long reputationGain = amount / 10L;
        town.addReputation(player.getUUID(), reputationGain);
        markDirty(player.serverLevel());
        msg(player, "§a已向城镇金库捐赠 " + amount + " 元。财政余额 " + town.treasuryYuan
                + " 元，累计捐赠 " + town.donationIncome + " 元，声望 +" + reputationGain + "。");
        return true;
    }

    /** Per-grant relief cap in yuan. Documented R92 test value. */
    public static final int MAX_RELIEF_PER_GRANT = 100;
    /** Citizens at or above this savings balance are not eligible for relief. */
    public static final int RELIEF_POVERTY_THRESHOLD = 100;
    /** One Minecraft day of game time; persisted so reload cannot bypass it. */
    public static final long RELIEF_COOLDOWN_TICKS = 24000L;

    /**
     * Mayor-only limited relief from real treasury into a needy citizen's savings.
     * Rejects leave treasury, savings, ledger and cooldown unchanged.
     */
    public static boolean grantRelief(ServerPlayer player, Town town, String citizenName, int amount) {
        if (player == null || town == null) {
            return false;
        }
        if (!TownRoles.isMayor(town, player.getUUID())) {
            msg(player, "§c只有镇长可以发放救济。");
            return false;
        }
        if (!TownDecrees.reliefEnabled(town)) {
            msg(player, "§c本镇法令关闭了救济。");
            return false;
        }
        if (citizenName == null || citizenName.isBlank()) {
            msg(player, "§c请指定要救济的市民名字。");
            return false;
        }
        if (amount <= 0) {
            msg(player, "§c救济金额必须是正整数。");
            return false;
        }
        if (amount > MAX_RELIEF_PER_GRANT) {
            msg(player, "§c单次救济不能超过 " + MAX_RELIEF_PER_GRANT + " 元。");
            return false;
        }
        CitizenRecord target = findCitizenByName(town, citizenName);
        if (target == null) {
            msg(player, "§c找不到市民：" + citizenName);
            return false;
        }
        if (!target.alive) {
            msg(player, "§c该市民已不在城镇中，不能发放救济。");
            return false;
        }
        if (target.savings >= RELIEF_POVERTY_THRESHOLD) {
            msg(player, "§c" + target.name + " 存款已达到 " + RELIEF_POVERTY_THRESHOLD
                    + " 元，不符合救济条件。");
            return false;
        }
        long now = player.serverLevel().getGameTime();
        if (target.lastReliefTick >= 0L && now - target.lastReliefTick < RELIEF_COOLDOWN_TICKS) {
            msg(player, "§c" + target.name + " 仍在救济冷却中，不能重复领取。");
            return false;
        }
        if (town.treasuryYuan < amount) {
            msg(player, "§c城镇金库不足：需要 " + amount + " 元，现有 " + town.treasuryYuan + " 元。");
            return false;
        }
        if (town.reliefBudget >= 0 && amount > town.reliefBudget) {
            msg(player, "§c救济预算不足：需要 " + amount + " 元，剩余 " + town.reliefBudget + " 元。");
            return false;
        }
        if (target.savings > Integer.MAX_VALUE - amount) {
            msg(player, "§c市民存款将溢出，救济取消。");
            return false;
        }
        if (!town.debitTreasury(amount)) {
            msg(player, "§c城镇金库扣款失败，救济取消。");
            return false;
        }
        creditCitizenSavings(player.serverLevel(), target, amount);
        town.reliefExpense += amount;
        if (town.reliefBudget >= 0) {
            town.reliefBudget -= amount;
        }
        target.lastReliefTick = now;
        target.activity = "领到救济 " + amount + " 元，已存入存款";
        markDirty(player.serverLevel());
        msg(player, "§a已向 " + target.name + " 发放救济 " + amount + " 元。财政余额 "
                + town.treasuryYuan + " 元，累计救济 " + town.reliefExpense + " 元。");
        TownChronicle.record(player.serverLevel(), town, "relief",
                "relief:" + target.entityId + ":" + now,
                "向 " + target.name + " 发放救济 " + amount + " 元");
        return true;
    }

    /**
     * Mayor-only public procurement: take real plain goods from the mayor's
     * inventory into operational warehouse containers and pay real banknotes
     * from the town treasury. Rejects leave inventory, warehouse, treasury and
     * the procurement ledger unchanged.
     */
    public static boolean procureGoods(ServerPlayer player, Town town, String rawItemId, int count, int unitPrice) {
        if (player == null || town == null) {
            return false;
        }
        if (!TownRoles.isMayor(town, player.getUUID())) {
            msg(player, "§c只有镇长可以进行公共采购。");
            return false;
        }
        if (count <= 0) {
            msg(player, "§c采购数量必须是正整数。");
            return false;
        }
        if (unitPrice <= 0) {
            msg(player, "§c采购单价必须是正整数。");
            return false;
        }
        long totalLong = (long) count * (long) unitPrice;
        if (totalLong <= 0L || totalLong > Integer.MAX_VALUE) {
            msg(player, "§c采购总价溢出，采购取消。");
            return false;
        }
        int total = (int) totalLong;
        if (town.treasuryYuan < total) {
            msg(player, "§c城镇金库不足：需要 " + total + " 元，现有 " + town.treasuryYuan + " 元。");
            return false;
        }
        if (town.procurementExpense > Long.MAX_VALUE - total) {
            msg(player, "§c累计采购将溢出，采购取消。");
            return false;
        }
        if (town.procurementBudget >= 0 && total > town.procurementBudget) {
            msg(player, "§c采购预算不足：需要 " + total + " 元，剩余 " + town.procurementBudget + " 元。");
            return false;
        }
        String itemId = normalizeProcureItem(rawItemId);
        ResourceLocation key = ResourceLocation.tryParse(itemId);
        Item item = key == null ? null : BuiltInRegistries.ITEM.getOptional(key).orElse(null);
        if (item == null || item == net.minecraft.world.item.Items.AIR) {
            msg(player, "§c未知物品：" + (rawItemId == null ? "" : rawItemId));
            return false;
        }
        if (Banknotes.unitOf(itemId) > 0) {
            msg(player, "§c不能把纸币或硬币当作公共采购货物。");
            return false;
        }
        ServerLevel level = player.serverLevel();
        MarketManager.PlayerMainContainer inventory = new MarketManager.PlayerMainContainer(player);
        ItemStack prototype = new ItemStack(item);
        int owned = countPlain(inventory, prototype);
        if (owned < count) {
            msg(player, "§c背包里没有足够的未改动物品（需要 " + count + "，现有 " + owned + "）。");
            return false;
        }
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        if (warehouse.isEmpty()) {
            msg(player, "§c城镇没有可运营的真实仓库，无法收货。");
            return false;
        }
        if (!warehouseCanAccept(warehouse, prototype, count)) {
            msg(player, "§c仓库空间不足，无法完整收下 " + count + " 件货物。");
            return false;
        }
        if (!inventoryCanAcceptNotesAfterRemoval(inventory, prototype, count, total)) {
            msg(player, "§c背包空间不足，无法收下采购货款，采购取消。");
            return false;
        }

        ItemStack[] inventorySnapshot = snapshotContainer(inventory);
        List<ItemStack[]> warehouseSnapshot = snapshotContainers(warehouse);
        int treasuryBefore = town.treasuryYuan;
        long expenseBefore = town.procurementExpense;
        int budgetBefore = town.procurementBudget;
        int warehouseBefore = TownStorage.count(warehouse, itemId);
        int notesBefore = Banknotes.valueIn(List.of(inventory));
        try {
            ItemStack goods = extractPlain(inventory, prototype, count);
            if (goods.isEmpty() || goods.getCount() != count
                    || !ItemStack.isSameItemSameComponents(goods, prototype)) {
                restoreProcurement(inventory, inventorySnapshot, warehouse, warehouseSnapshot,
                        town, treasuryBefore, expenseBefore, budgetBefore);
                msg(player, "§c无法从背包准确取出货物，采购取消。");
                return false;
            }
            if (TownStorage.insertUnreserved(warehouse, goods.copy()) > 0) {
                restoreProcurement(inventory, inventorySnapshot, warehouse, warehouseSnapshot,
                        town, treasuryBefore, expenseBefore, budgetBefore);
                msg(player, "§c仓库无法完整收下货物，采购取消。");
                return false;
            }
            if (!town.debitTreasury(total)) {
                restoreProcurement(inventory, inventorySnapshot, warehouse, warehouseSnapshot,
                        town, treasuryBefore, expenseBefore, budgetBefore);
                msg(player, "§c城镇金库扣款失败，采购取消。");
                return false;
            }
            if (!Banknotes.put(List.of(inventory), Banknotes.compose(total)).isEmpty()) {
                restoreProcurement(inventory, inventorySnapshot, warehouse, warehouseSnapshot,
                        town, treasuryBefore, expenseBefore, budgetBefore);
                msg(player, "§c背包无法收下采购货款，采购取消。");
                return false;
            }
            if (countPlain(inventory, prototype) != owned - count
                    || TownStorage.count(warehouse, itemId) != warehouseBefore + count
                    || Banknotes.valueIn(List.of(inventory)) != notesBefore + total
                    || town.treasuryYuan != treasuryBefore - total) {
                restoreProcurement(inventory, inventorySnapshot, warehouse, warehouseSnapshot,
                        town, treasuryBefore, expenseBefore, budgetBefore);
                msg(player, "§c采购结算核对失败，已回滚。");
                return false;
            }
            town.procurementExpense = expenseBefore + total;
            if (town.procurementBudget >= 0) {
                town.procurementBudget -= total;
            }
            markDirty(level);
            msg(player, "§a已采购 " + count + " × " + itemId + "，单价 " + unitPrice
                    + " 元，合计 " + total + " 元。财政余额 " + town.treasuryYuan
                    + " 元，累计采购 " + town.procurementExpense + " 元。");
            return true;
        } catch (RuntimeException failed) {
            restoreProcurement(inventory, inventorySnapshot, warehouse, warehouseSnapshot,
                    town, treasuryBefore, expenseBefore, budgetBefore);
            msg(player, "§c采购过程异常，已回滚。");
            return false;
        }
    }

    private static String normalizeProcureItem(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    private static boolean isPlainGoods(ItemStack stack, ItemStack prototype) {
        return stack != null && !stack.isEmpty() && !TownStorage.isReserved(stack)
                && ItemStack.isSameItemSameComponents(stack, prototype);
    }

    private static int countPlain(Container inventory, ItemStack prototype) {
        int count = 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (isPlainGoods(stack, prototype)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static ItemStack extractPlain(Container inventory, ItemStack prototype, int requested) {
        int remaining = requested;
        for (int i = 0; i < inventory.getContainerSize() && remaining > 0; i++) {
            ItemStack stack = inventory.getItem(i);
            if (!isPlainGoods(stack, prototype)) {
                continue;
            }
            int take = Math.min(remaining, stack.getCount());
            ItemStack removed = inventory.removeItem(i, take);
            remaining -= removed.getCount();
        }
        inventory.setChanged();
        if (remaining > 0) {
            return ItemStack.EMPTY;
        }
        return prototype.copyWithCount(requested);
    }

    private static boolean warehouseCanAccept(List<Container> containers, ItemStack prototype, int count) {
        int remaining = count;
        int max = Math.min(64, prototype.getMaxStackSize());
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
                ItemStack slot = container.getItem(i);
                if (slot.isEmpty()) {
                    remaining -= max;
                } else if (isPlainGoods(slot, prototype)) {
                    remaining -= Math.max(0, max - slot.getCount());
                }
            }
        }
        return remaining <= 0;
    }

    private static boolean inventoryCanAcceptNotesAfterRemoval(Container inventory, ItemStack prototype,
                                                              int count, int total) {
        ItemStack[] simulated = snapshotContainer(inventory);
        int remaining = count;
        for (int i = 0; i < simulated.length && remaining > 0; i++) {
            ItemStack stack = simulated[i];
            if (!isPlainGoods(stack, prototype)) {
                continue;
            }
            int take = Math.min(remaining, stack.getCount());
            if (take >= stack.getCount()) {
                simulated[i] = ItemStack.EMPTY;
            } else {
                simulated[i] = stack.copyWithCount(stack.getCount() - take);
            }
            remaining -= take;
        }
        if (remaining > 0) {
            return false;
        }
        for (ItemStack note : Banknotes.compose(total)) {
            if (!simulateInsert(simulated, note)) {
                return false;
            }
        }
        return true;
    }

    private static boolean simulateInsert(ItemStack[] slots, ItemStack input) {
        int remaining = input.getCount();
        int max = Math.min(64, input.getMaxStackSize());
        for (int i = 0; i < slots.length && remaining > 0; i++) {
            ItemStack slot = slots[i];
            if (slot.isEmpty() || !ItemStack.isSameItemSameComponents(slot, input)) {
                continue;
            }
            int room = Math.min(max, slot.getMaxStackSize()) - slot.getCount();
            if (room <= 0) {
                continue;
            }
            int moved = Math.min(room, remaining);
            slots[i] = slot.copyWithCount(slot.getCount() + moved);
            remaining -= moved;
        }
        for (int i = 0; i < slots.length && remaining > 0; i++) {
            if (!slots[i].isEmpty()) {
                continue;
            }
            int moved = Math.min(max, remaining);
            slots[i] = input.copyWithCount(moved);
            remaining -= moved;
        }
        return remaining <= 0;
    }

    private static ItemStack[] snapshotContainer(Container container) {
        ItemStack[] snapshot = new ItemStack[container.getContainerSize()];
        for (int i = 0; i < snapshot.length; i++) {
            snapshot[i] = container.getItem(i).copy();
        }
        return snapshot;
    }

    private static List<ItemStack[]> snapshotContainers(List<Container> containers) {
        List<ItemStack[]> snapshots = new ArrayList<>();
        for (Container container : containers) {
            snapshots.add(snapshotContainer(container));
        }
        return snapshots;
    }

    private static void restoreContainers(List<Container> containers, List<ItemStack[]> snapshots) {
        for (int c = 0; c < containers.size(); c++) {
            Container container = containers.get(c);
            ItemStack[] snapshot = snapshots.get(c);
            for (int i = 0; i < snapshot.length; i++) {
                container.setItem(i, snapshot[i].copy());
            }
            container.setChanged();
        }
    }

    private static void restoreProcurement(Container inventory, ItemStack[] inventorySnapshot,
                                           List<Container> warehouse, List<ItemStack[]> warehouseSnapshot,
                                           Town town, int treasuryBefore, long expenseBefore, int budgetBefore) {
        for (int i = 0; i < inventorySnapshot.length; i++) {
            inventory.setItem(i, inventorySnapshot[i].copy());
        }
        inventory.setChanged();
        restoreContainers(warehouse, warehouseSnapshot);
        town.treasuryYuan = treasuryBefore;
        town.procurementExpense = expenseBefore;
        town.procurementBudget = budgetBefore;
    }

    public static boolean setMarketTax(ServerPlayer player, Town town, int percent) {
        if (player == null || town == null) {
            return false;
        }
        if (!TownRoles.isMayor(town, player.getUUID())) {
            msg(player, "§c只有镇长可以调整税率。");
            return false;
        }
        if (percent < Town.MIN_MARKET_TAX_PERCENT || percent > Town.MAX_MARKET_TAX_PERCENT) {
            msg(player, "§c税率必须是 " + Town.MIN_MARKET_TAX_PERCENT + " 到 "
                    + Town.MAX_MARKET_TAX_PERCENT + " 之间的整数。");
            return false;
        }
        town.marketTaxPercent = percent;
        markDirty(player.serverLevel());
        msg(player, "§a市场税率已设为 " + town.marketTaxPercent + "%。");
        return true;
    }

    public static boolean setFinanceBudget(ServerPlayer player, Town town, String category, Integer amount, boolean clear) {
        if (player == null || town == null) {
            return false;
        }
        if (!TownRoles.isMayor(town, player.getUUID())) {
            msg(player, "§c只有镇长可以调整财政预算。");
            return false;
        }
        if (category == null || category.isBlank()) {
            msg(player, "§c请指定预算类别：procurement 或 relief。");
            return false;
        }
        boolean procurement = "procurement".equals(category);
        boolean relief = "relief".equals(category);
        if (!procurement && !relief) {
            msg(player, "§c未知预算类别：" + category + "。可用 procurement 或 relief。");
            return false;
        }
        if (!clear) {
            if (amount == null || amount < 0) {
                msg(player, "§c预算金额必须是大于等于 0 的整数，或使用 off 取消上限。");
                return false;
            }
        }
        int value = clear ? -1 : amount;
        if (procurement) {
            town.procurementBudget = value;
        } else {
            town.reliefBudget = value;
        }
        markDirty(player.serverLevel());
        String label = procurement ? "采购预算" : "救济预算";
        msg(player, "§a" + label + "已设为 " + budgetLabel(value) + "。");
        return true;
    }

    private static CitizenRecord findCitizenByName(Town town, String citizenName) {
        CitizenRecord found = null;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.name != null && record.name.equals(citizenName)) {
                if (found != null) {
                    return null;
                }
                found = record;
            }
        }
        return found;
    }

    private static void restoreInventory(net.minecraft.world.entity.player.Inventory inventory, ItemStack[] snapshot) {
        for (int i = 0; i < snapshot.length; i++) {
            inventory.setItem(i, snapshot[i]);
        }
        inventory.setChanged();
    }

    private static void updateFiscalCrisisWarning(ServerLevel level, Town town) {
        String status = town.fiscalStatus(activeDailyWageObligations(level, town));
        if (!"危机".equals(status)) {
            if (town.fiscalCrisisWarned) {
                town.fiscalCrisisWarned = false;
                markDirty(level);
            }
            return;
        }
        if (town.fiscalCrisisWarned || town.founder == null) {
            return;
        }
        ServerPlayer mayor = level.getServer().getPlayerList().getPlayer(town.founder);
        if (mayor == null) {
            return;
        }
        town.fiscalCrisisWarned = true;
        markDirty(level);
        msg(mayor, "§c财政危机：城镇金库为 0，仍有在职工资义务或欠薪。请补充金库资金或使用 /civitas finance donate <金额>。");
        TownChronicle.record(level, town, "crisis",
                "crisis:" + town.id + ":" + CitizenMigration.minecraftDay(level.getDayTime()),
                "财政危机：金库为 0，仍有工资义务或欠薪");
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

    public static int changeDecree(ServerPlayer player, Town town, String name, String value) {
        if (!TownDecrees.canView(town, player.getUUID())) {
            msg(player, "§c只有城镇成员可以操作法令。");
            return 0;
        }
        ServerLevel level = player.serverLevel();
        var outcome = TownDecrees.apply(town, player.getUUID(), name, value, level.getGameTime());
        if (outcome.changed) {
            TownChronicle.record(level, town, "decree", outcome.chronicleKey, outcome.chronicleText);
            markDirty(level);
        }
        msg(player, (outcome.ok ? "§a" : "§c") + outcome.message);
        return outcome.ok ? 1 : 0;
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
        List<Container> boxes = new ArrayList<>(TownStorage.warehouseContainers(level, town));
        boxes.addAll(TownStorage.marketContainers(level, town));
        for (Container box : boxes) {
            food = TownStorage.takeMeal(box);
            if (!food.isEmpty()) break;
        }
        if (food.isEmpty()) {
            msg(player, "§c仓库和市场里都没有食物。");
            return;
        }
        String name = food.getHoverName().getString();
        if (!player.getInventory().add(food)) {
            player.drop(food, false);
        }
        // Claiming transfers the serving. Only the vanilla eating action restores hunger.
        markDirty(level);
        msg(player, "§a已领取口粮：" + name + "。食用后恢复饥饿值。");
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
        playerWork(player, town, level, null);
    }

    private static void playerWork(ServerPlayer player, Town town, ServerLevel level, JobType temporary) {
        if (!town.isMember(player.getUUID()) || !town.dimension.equals(level.dimension())
                || player.isSpectator() || !player.isAlive()) {
            msg(player, "§c请以本镇成员身份在城镇所在维度工作。");
            return;
        }
        Member member = town.members.get(player.getUUID());
        JobType job = temporary == null ? CivitasData.jobOrNull(member.jobId) : temporary;
        if (job == null) {
            msg(player, "§e先在“工作”页接取一项工作。");
            return;
        }
        int contribution = 0;
        switch (job.action()) {
            case FARM -> contribution = PlayerWork.farm(player, town);
            case BUILD -> {
                BuildingInstance site = nearestConstruction(player, town, 24.0D);
                if (site == null) {
                    msg(player, "§e附近没有正在施工的工地。");
                    return;
                }
                if (site.status == BuildingStatus.AWAITING_MATERIALS) {
                    msg(player, "§e工地等待材料：" + formatMaterials(missingMaterials(level, town, site,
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
                target = target.forExisting(level.getBlockState(target.pos()));
                ResourceLocation needed = target.itemId() == null ? null : ResourceLocation.tryParse(target.itemId());
                if (held.isEmpty() || needed == null || !BuiltInRegistries.ITEM.getKey(held.getItem()).equals(needed)) {
                    msg(player, "§e请手持 1 个 " + target.itemId() + " 再放置。");
                    return;
                }
                var result = TownStructures.placeTarget(level, site, target);
                if (result == TownStructures.Placement.BLOCKED) {
                    msg(player, "§e目标位置被阻挡，未消耗建材。");
                    return;
                }
                if (result.consumed()) {
                    held.shrink(1);
                    contribution = 1;
                    msg(player, result.finished() ? "§a你完成了最后一块施工！" : "§a已放置 " + target.itemId()
                            + "，进度 " + Math.round(site.progress() * 100) + "%");
                } else {
                    msg(player, "§a这一格已完成，未消耗建材。");
                }
                if (result.finished()) {
                    onBuildingCompleted(level, town, site, null);
                }
            }
            case HAUL -> contribution = PlayerWork.haul(player, town);
            case MINE -> contribution = PlayerWork.extract(player, town, true);
            case LUMBER -> contribution = PlayerWork.extract(player, town, false);
            case MERCHANT -> {
                int moved = MarketManager.restockFromWarehouse(level, town, 2);
                int banked = MarketManager.bankMarketCurrency(level, town, 16);
                contribution = moved + banked;
                msg(player, "§a你给市场补了 " + moved + " 件商品，并把 " + banked + " 元钞票送回仓库。");
            }
            case SMELT -> contribution = PlayerWork.smelt(player, town);
        }
        if (contribution > 0) {
            member.contribution += contribution;
            town.totalContribution += contribution;
            markDirty(level);
        }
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

    public static int foodCount(ServerLevel level, Town town) {
        if (level == null) {
            return 0;
        }
        int count = 0;
        List<Container> containers = new ArrayList<>(TownStorage.warehouseContainers(level, town));
        containers.addAll(TownStorage.marketContainers(level, town));
        var seen = new java.util.HashSet<BlockPos>();
        for (Container box : containers) {
            if (box instanceof net.minecraft.world.level.block.entity.BlockEntity block && !seen.add(block.getBlockPos())) continue;
            for (int slot = 0; slot < box.getContainerSize(); slot++) {
                ItemStack stack = box.getItem(slot);
                if (TownStorage.readyMeal(stack)) count += stack.getCount();
            }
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
        return missingMaterials(level, town, null, materials);
    }

    /** Site chest first, then warehouse. Player items in the site chest count immediately. */
    public static Map<String, Integer> missingMaterials(ServerLevel level, Town town, BuildingInstance site,
                                                        Map<String, Integer> materials) {
        Map<String, Integer> missing = new LinkedHashMap<>();
        List<Container> stock = TownStorage.siteAndWarehouse(level, town, site);
        for (Map.Entry<String, Integer> entry : materials.entrySet()) {
            int lacking = entry.getValue() - TownStorage.count(stock, entry.getKey());
            if (lacking > 0) {
                missing.put(entry.getKey(), lacking);
            }
        }
        return missing;
    }

    /** Before a site chest exists the builder's ordinary backpack is the usable destination. */
    public static void requestFoundationPlanks(ServerLevel level, Town town, BuildingInstance site,
                                                CitizenEntity maker, String plank, int missing, boolean chest) {
        if (site.hasSiteChest || !site.status.underWorks() || !BuildingType.isKind(site.typeId, "town_hall")
                || !maker.isAlive() || !town.id.equals(maker.townId()) || town.founder == null
                || missing <= 0 || missing > (chest ? 8 : 4)) return;
        Member founder = town.members.get(town.founder);
        if (founder == null || founder.role != Member.Role.FOUNDER) return;
        ServerPlayer mayor = level.getServer().getPlayerList().getPlayer(town.founder);
        if (mayor == null || mayor.serverLevel() != level) return;
        String key = chest ? "foundation-chest" : "foundation-table";
        long now = level.getGameTime();
        if (now < site.shortageReminderAt.getOrDefault(key, 0L)) return;
        site.shortageReminderAt.put(key, now + 1200L);
        msg(mayor, "§e[Civitas] 镇长补给请求：" + site.typeName()
                + " §7(" + site.originX + ", " + site.originY + ", " + site.originZ + ") §e制作"
                + (chest ? "工地箱" : "工作台") + "缺 §f" + formatMaterials(Map.of(plank, missing))
                + "§e；右键建筑工「" + maker.citizenName() + "」，将木板放入其背包。");
    }

    /**
     * Sends one missing-material request only to the elected mayor (the town founder).
     * Never broadcasts the request to every member: if the founder is offline or the
     * founder record is missing, callers receive an empty string and no message is sent.
     */
    public static String notifyMayorMaterialShortage(ServerLevel level, Town town, BuildingInstance site,
                                                     String itemId, int missing) {
        return notifyMayorMaterialShortage(level, town, site, itemId, missing, 0, false);
    }

    /** A request is resolved by the installed block, regardless of who supplied the material. */
    public static void confirmLanternProgress(ServerLevel level, Town town, BuildingInstance site) {
        int step = site.lanternNoticeStep;
        if (step < 0 || site.placedSteps <= step || !level.dimension().equals(town.dimension)) return;
        if (site.type() == null || town.founder == null) return;
        var plan = site.type().buildSteps(site.level);
        var target = step < plan.size() ? TownStructures.targetFor(site, plan.get(step)) : null;
        if (target != null && !level.isLoaded(target.pos())) return;
        site.lanternNoticeStep = -1;
        TownSavedData.get(level.getServer()).setDirty();
        if (target == null || !"minecraft:lantern".equals(target.itemId())
                || !TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) return;
        // The cooldown belongs to the resolved request. A neighbouring lantern can need a different amount.
        site.shortageReminderAt.remove("minecraft:lantern");
        Member mayor = town.members.get(town.founder);
        var player = level.getServer().getPlayerList().getPlayer(town.founder);
        if (mayor != null && mayor.role == Member.Role.FOUNDER && player != null)
            msg(player, "§a[Civitas] " + site.typeName() + "已装好灯笼（" + target.pos().toShortString()
                    + "），施工进度 " + site.placedSteps + "/" + site.totalSteps + "。");
    }

    public static String notifyMayorFlowerShortage(ServerLevel level, Town town, BuildingInstance site,
                                                   String itemId, int missing) {
        if (!"minecraft:poppy".equals(itemId) && !"minecraft:dandelion".equals(itemId)) return "";
        String sent = notifyMayorMaterialShortage(level, town, site, itemId, missing, 0, true);
        if (!sent.isBlank()) site.flowerNoticeStep = site.placedSteps;
        return sent;
    }

    /** Resolve the on-screen request only once the specific cell exists in the world.
     *  The grower may have found compost without the mayor's help. */
    public static void confirmFlowerProgress(ServerLevel level, Town town, BuildingInstance site) {
        int step = site.flowerNoticeStep;
        if (step < 0 || site.placedSteps <= step) return;
        site.flowerNoticeStep = -1;
        if (site.type() == null || town.founder == null || !level.dimension().equals(town.dimension)) return;
        var plan = site.type().buildSteps(site.level);
        if (step >= plan.size()) return;
        var target = TownStructures.targetFor(site, plan.get(step));
        if (target == null || target.itemId() == null || !level.isLoaded(target.pos())
                || !TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) return;
        String name = switch (target.itemId()) {
            case "minecraft:poppy" -> "虞美人";
            case "minecraft:dandelion" -> "蒲公英";
            default -> null;
        };
        Member mayor = town.members.get(town.founder);
        var player = level.getServer().getPlayerList().getPlayer(town.founder);
        if (name != null && mayor != null && mayor.role == Member.Role.FOUNDER && player != null)
            msg(player, "§a[Civitas] " + site.typeName() + "已种下" + name + "（" + target.pos().toShortString()
                    + "），施工进度 " + site.placedSteps + "/" + site.totalSteps + "。");
    }

    public static void notifyMayorHoeShortage(ServerLevel level, Town town, BuildingInstance farm, int planks) {
        notifyMayorMaterialShortage(level, town, farm, "minecraft:wooden_hoe", 1, planks, false);
    }

    public static String notifyMayorLanternShortage(ServerLevel level, Town town, BuildingInstance site,
                                                    int availableNuggets) {
        if (availableNuggets >= 8) return "";
        return notifyMayorMaterialShortage(level, town, site, "minecraft:lantern", 1,
                8 - Math.max(0, availableNuggets), false);
    }

    private static String notifyMayorMaterialShortage(ServerLevel level, Town town, BuildingInstance site,
                                                      String itemId, int missing, int alternativeCount, boolean growing) {
        if (level == null || town == null || town.founder == null || site == null || site.type() == null
                || itemId == null || itemId.isBlank() || missing <= 0) {
            return "";
        }
        Member mayor = town.members.get(town.founder);
        if (mayor == null || mayor.role != Member.Role.FOUNDER) {
            return "";
        }
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(town.founder);
        if (player == null) {
            return "";
        }
        long now = level.getGameTime();
        if (now < site.shortageReminderAt.getOrDefault(itemId, 0L)) return "";
        site.shortageReminderAt.put(itemId, now + 1200L);
        String materials = formatMaterials(new LinkedHashMap<>(Map.of(itemId, missing)));
        if ("minecraft:wooden_hoe".equals(itemId) && alternativeCount > 0) {
            materials += "（也可补任意木板×" + alternativeCount + "，农民会制作木锄）";
        } else if ("minecraft:lantern".equals(itemId) && site.hasSiteChest
                && !(BuildingType.isKind(site.typeId, "town_hall") && town.citizenCount() == 1
                && TownStorage.foundationDepot(level, site))) {
            String iron = com.civitas.ai.mc.NewTownLive.canSmeltLanternIron(level, town, site) ? "铁锭或粗铁" : "铁锭";
            String nuggets = alternativeCount > 0 ? "，也可补铁粒 ×" + alternativeCount : "";
            materials = iron + " ×1（制作灯笼" + nuggets + "，或直接提供 1 个灯笼）";
        } else if ("minecraft:anvil".equals(itemId) && site.hasSiteChest) {
            materials = "铁锭 ×" + missing + "（制作铁砧，也可直接提供 1 个铁砧）";
        } else if ("minecraft:iron_ingot".equals(itemId) && !site.hasSiteChest) {
            materials = "铁锭或粗铁 ×" + missing + "（制作切石机）";
        }
        String destination = site.hasSiteChest ? "其工地箱或共享仓库" : "共享仓库";
        boolean hallLantern = "minecraft:lantern".equals(itemId) && site.hasSiteChest && town.citizenCount() > 1
                && BuildingType.isKind(site.typeId, "town_hall") && TownStorage.foundationDepot(level, site);
        if (hallLantern) {
            var cell = TownStructures.currentBuildTarget(site);
            if (cell != null && itemId.equals(cell.itemId()))
                materials += "，安装位置 (" + cell.pos().toShortString() + ")";
            destination = "工地箱 (" + site.siteChestX + ", " + site.siteChestY + ", " + site.siteChestZ + ") 或共享仓库";
        }
        if (growing) {
            boolean poppy = "minecraft:poppy".equals(itemId);
            materials = (poppy ? "虞美人" : "蒲公英") + "×" + missing
                    + "（也可只补骨粉×1，工人有树苗，可培育 " + (poppy ? "3 朵" : "2 朵") + "）";
            destination = "工地箱 (" + site.siteChestX + ", " + site.siteChestY + ", " + site.siteChestZ + ")";
        }
        String text = "§e[Civitas] 镇长补给请求：" + site.typeName()
                + " §7(" + site.originX + ", " + site.originY + ", " + site.originZ + ") §e缺 §f"
                + materials + "§e；请补入" + destination + "，补入后会自动续工。";
        msg(player, text);
        if (hallLantern && site.lanternNoticeStep != site.placedSteps) {
            site.lanternNoticeStep = site.placedSteps;
            TownSavedData.get(level.getServer()).setDirty();
        }
        return text;
    }

    public static void hintSiteAt(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null) {
            return;
        }
        Town town = TownSavedData.get(player.server).findNear(player.serverLevel().dimension(),
                pos.getX(), pos.getZ(), 160.0D);
        if (town == null) {
            return;
        }
        BuildingInstance site = SitePlots.findByFenceOrChest(town, player.serverLevel(), pos);
        if (site == null || site.type() == null) {
            return;
        }
        if (site.status == BuildingStatus.COMPLETE || site.status == BuildingStatus.ACTIVE) {
            msg(player, "§a" + site.typeName() + " 已完工。地块边界请留给道路和入口。");
            return;
        }
        Map<String, Integer> missing = missingMaterials(player.serverLevel(), town, site,
                com.civitas.city.ConstructionManager.outstanding(player.serverLevel(), site));
        String progress = com.civitas.city.ConstructionManager.statusLine(town, site, player.serverLevel().getGameTime());
        if (!progress.isEmpty()) {
            msg(player, "§7" + progress);
        }
        town.guiTab = 5;
        openOverview(player, town);
        if (missing.isEmpty()) {
            msg(player, "§a" + site.typeName() + " 工地箱和仓库里的材料已经够当前清单。");
        } else {
            msg(player, "§e" + site.typeName() + " 还缺：" + formatMaterials(trimMissing(missing)));
            msg(player, site.hasSiteChest
                    ? "§7把材料或工具放进工地旁的箱子即可被直接使用。"
                    : "§7市民还在合成工地箱。箱子会出现在围栏入口外侧。");
        }
    }

    private static Map<String, Integer> trimMissing(Map<String, Integer> missing) {
        Map<String, Integer> trimmed = new LinkedHashMap<>();
        int shown = 0;
        for (Map.Entry<String, Integer> entry : missing.entrySet()) {
            if (shown++ >= 8) {
                trimmed.put("…", missing.size() - 8);
                break;
            }
            trimmed.put(entry.getKey(), entry.getValue());
        }
        return trimmed;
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
                        + "，追求更精致的木石居所。");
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

    /** Instantly rebuild the nearest building, or every building, at an authored level. */
    public static int rankBuildings(ServerPlayer player, Town town, int level, boolean all) {
        if (!town.isManager(player.getUUID()) && !player.hasPermissions(2)) {
            msg(player, "§c只有创始人、官员或管理员可以切换建筑等级。");
            return 0;
        }
        int requested = Math.max(1, Math.min(4, level));
        if (all) {
            int applied = 0;
            for (BuildingInstance building : town.buildings.values()) {
                if (building.type() == null) {
                    continue;
                }
                TownStructures.applyAuthoredLevel(player.serverLevel(), building, requested);
                applied++;
            }
            markDirty(player.serverLevel());
            msg(player, "§a已把 " + applied + " 栋建筑换成 " + requested + " 级蓝图。");
            return applied;
        }
        BuildingInstance best = null;
        double bestDistance = 48.0D * 48.0D;
        for (BuildingInstance building : town.buildings.values()) {
            if (building.type() == null) {
                continue;
            }
            double distance = player.distanceToSqr(Vec3.atCenterOf(building.corePos()));
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = building;
            }
        }
        if (best == null) {
            msg(player, "§e附近 48 格内没有建筑。");
            return 0;
        }
        TownStructures.applyAuthoredLevel(player.serverLevel(), best, requested);
        markDirty(player.serverLevel());
        msg(player, "§a" + best.typeName() + " 已换成 " + best.level + " 级蓝图。");
        return 1;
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
        Map<String, Integer> missing = missingMaterials(level, town, best, required);
        if (!missing.isEmpty()) {
            msg(player, "§e升级 " + best.typeName() + " 到 " + target + " 级缺少材料：" + formatMaterials(missing));
            return;
        }
        if (best.historical) {
            msg(player, "§c历史保护建筑不能强制拆除重建，仅允许原地修缮。");
        }
        com.civitas.city.UpgradeMode mode = com.civitas.city.BuildingMigrationEngine.decideMode(
                town, best, best.type());
        if (mode == com.civitas.city.UpgradeMode.REBUILD && !best.historical) {
            com.civitas.city.BuildingMigrationEngine.beginRebuild(level, town, best, best.type());
        } else {
            com.civitas.city.ConstructionManager.startUpgrade(level, town, best, target);
        }
        markDirty(level);
        notifyTown(level, town, "§a开始升级 " + best.typeName() + " 至 " + target
                + " 级（模式 " + mode.name() + "）；建筑工会逐块取料施工。");
    }

    public static void giveSupplies(ServerPlayer player, Town town) {
        ServerLevel level = player.serverLevel();
        addStockToTown(level, town, "minecraft:oak_planks", 192);
        addStockToTown(level, town, "minecraft:oak_log", 128);
        addStockToTown(level, town, "minecraft:dark_oak_log", 64);
        addStockToTown(level, town, "minecraft:dark_oak_planks", 96);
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

    public static void noteTown(ServerLevel level, Town town, String message) {
        notifyTown(level, town, message);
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
        tag.putString("townId", town.id.toString());
        tag.putString("townName", town.name);
        if (town.guiTab >= 0) {
            tag.putInt("openTab", Math.min(7, town.guiTab));
        }
        town.guiTab = -1;
        boolean canView = TownRoles.canView(town, player.getUUID());
        tag.putBoolean("member", canView);
        tag.putString("role", TownRoles.display(TownRoles.of(town, player.getUUID())));
        boolean canAssign = canView && TownRoles.isMayor(town, player.getUUID());
        tag.putBoolean("canAssign", canAssign);
        tag.putBoolean("canManage", TownRoles.isManager(town, player.getUUID()));
        if (canView) {
            CompoundTag decrees = new CompoundTag();
            for (String key : TownDecrees.names()) {
                decrees.putString(key, TownDecrees.currentValue(town, key));
            }
            tag.put("decrees", decrees);
            PlayerHousing.describe(town, member, tag);
        }
        tag.putInt("population", town.citizenCount());
        tag.putInt("memberCount", town.members.size());
        tag.putInt("housingCapacity", town.housingCapacity());
        tag.putInt("bedsUsed", town.bedsUsed());
        tag.putInt("innNightlyRate", town.innNightlyRate);
        tag.putInt("food", foodCount(level, town));
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        tag.putInt("stockTotal", TownStorage.total(warehouse));
        tag.putInt("warehouseBarrels", warehouse.size());
        if (canView) tag.putLong("wagesPaid", town.wagesPaid);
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
        if (canView) tag.putInt("treasuryYuan", Math.max(0, town.treasuryYuan));
        tag.putString("cityEra", com.civitas.city.EraManager.getEra(town).saveId());
        if (canView) {
            var next = com.civitas.city.EraManager.goal(town);
            if (next != null) {
                tag.putString("nextEra", next.era().display());
                tag.putInt("eraPopulation", next.population());
                tag.putInt("eraTreasury", next.treasury());
            }
            tag.putInt("migrationBeds", CitizenMigration.spareBeds(town));
            tag.putString("migrationHint", CitizenMigration.guidance(CitizenMigration.citizenBeds(town),
                    town.citizenCount(), tag.getInt("food"), tag.getInt("averageSatisfaction")));
            tag.putInt("migrationFood", CitizenMigration.foodNeed(town.citizenCount()));
            tag.putInt("migrationMood", CitizenMigration.IMMIGRATION_SATISFACTION);
            tag.putBoolean("migrationEnabled", town.immigrationEnabled);
            tag.putBoolean("migrationToday", town.lastImmigrationDay == CitizenMigration.minecraftDay(level.getDayTime()));
            tag.putBoolean("migrationFull", town.citizenCount() >= CitizenMigration.MAX_CITIZENS);
            tag.putBoolean("hallReady", town.firstCompletedKind("town_hall") != null);
            if (town.foundingGrant < 0 && !tag.getBoolean("hallReady"))
                tag.putInt("pendingGrant", CivitasData.rules().starterTreasury());
        }
        tag.putInt("districtCount", town.districts.size());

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
            var proposedType = proposal.type();
            if (canView && proposedType != null && proposedType.effectiveHousing(1) > 0 && !proposedType.lodging()) {
                int price = TownEconomy.landCost(proposedType);
                entry.putInt("landPrice", price);
                entry.putInt("landArea", proposedType.footprintArea());
                entry.putBoolean("landBuyer", !TownEconomy.pickLandBuyers(town, price).isEmpty());
                entry.putBoolean("landVaultFull", town.treasuryYuan > Integer.MAX_VALUE - price);
            }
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
        ListTag siteList = new ListTag();
        for (BuildingInstance building : town.buildingList()) {
            if (building.type() == null) {
                continue;
            }
            if ((building.status == BuildingStatus.COMPLETE || building.status == BuildingStatus.ACTIVE)
                    && !building.ramp.active()) continue;
            CompoundTag site = new CompoundTag();
            site.putInt("placed", building.status == BuildingStatus.UPGRADING ? building.upgradePlaced : building.placedSteps);
            site.putInt("total", building.status == BuildingStatus.UPGRADING ? building.upgradeTotal : building.totalSteps);
            site.putInt("stores", TownStorage.siteSlots(level, building).size());
            if (canView) PlayerSiteSupply.describe(site, building);
            if (canView && !building.hasSiteChest && building.status.underWorks()) {
                var current = TownStructures.currentBuildTarget(building);
                if (current != null && "minecraft:stonecutter".equals(current.itemId())) {
                    var boxes = TownStorage.warehouseContainers(level, town);
                    String notice = "可交切石机，或铁锭 / 粗铁 ×1、石头 ×3";
                    for (var person : town.aliveCitizens()) {
                        if (person.entityId != null && level.getEntity(person.entityId) instanceof com.civitas.entity.CitizenEntity worker
                                && worker.countItem("minecraft:stone") >= 3) {
                            notice = worker.countItem("minecraft:iron_ingot") + worker.countItem("minecraft:raw_iron")
                                    + TownStorage.count(boxes, "minecraft:iron_ingot") + TownStorage.count(boxes, "minecraft:raw_iron") > 0
                                    ? "切石机材料已备" : "切石机缺铁锭或粗铁 ×1";
                            break;
                        }
                    }
                    site.putString("cutterNotice", TownStorage.count(boxes, "minecraft:stonecutter") > 0
                            ? "切石机已入库" : notice);
                    for (var box : boxes) {
                        if (box instanceof net.minecraft.world.level.block.entity.BlockEntity be) {
                            site.putString("cutterBox", be.getBlockPos().toShortString());
                            break;
                        }
                    }
                }
            }
            WorkRamp ramp = building.ramp;
            if (ramp.active()) {
                site.putInt("stairs", ramp.size());
                site.putInt("laid", ramp.built());
                site.putString("access", ramp.retiring() ? "回收中" : ramp.ready() ? "可通行" : "搭建中");
                site.putString("issue", ramp.issue().label);
                site.putString("entry", ramp.entry().toShortString());
                site.putInt("boards", TownStorage.countSite(level, building, WorkRamp.MATERIAL));
            }
            ListTag phases = new ListTag();
            for (String key : List.of("foundation", "walls", "roof", "interior", "decor")) {
                CompoundTag phase = new CompoundTag();
                int remaining = 0;
                int delayed = 0;
                for (var task : building.buildTasks) {
                    if (!key.equals(task.phase) || task.done) continue;
                    remaining += task.steps.size();
                    if (task.retryAfter > level.getGameTime()) delayed++;
                }
                phase.putInt("left", remaining);
                phase.putInt("delayed", delayed);
                phases.add(phase);
            }
            if (!building.buildTasks.isEmpty()) site.put("phases", phases);
            site.putString("name", building.typeName());
            site.putInt("level", building.level);
            site.putInt("progress", (int) Math.round(building.progress() * 100));
            site.putString("status", building.status.display());
            site.putString("owner", TownEconomy.ownerLabel(town, building));
            site.putString("phase", com.civitas.city.ConstructionManager.statusLine(town, building, level.getGameTime()));
            ListTag workers = new ListTag();
            for (CitizenRecord record : town.aliveCitizens()) {
                if (record.entityId == null) continue;
                String liveActivity = building.status.underWorks()
                        ? com.civitas.ai.mc.NewTownLive.siteActivity(level, building.id, record.entityId) : null;
                if (liveActivity == null && !ramp.assigned(record.entityId, level.getGameTime()) && building.buildTasks.stream().noneMatch(task ->
                        !task.done && record.entityId.equals(task.claim) && task.claimUntil > level.getGameTime())) {
                    continue;
                }
                CompoundTag worker = new CompoundTag();
                worker.putString("name", record.name == null ? "市民" : record.name);
                worker.putString("job", town.jobDisplayName(record.jobId));
                worker.putString("activity", liveActivity != null ? liveActivity : record.activity == null ? "" : record.activity);
                workers.add(worker);
            }
            site.put("workers", workers);
            Map<String, Integer> bill = com.civitas.city.ConstructionManager.outstanding(level, building);
            ListTag mats = new ListTag();
            Map<String, Integer> missing = missingMaterials(level, town, building, bill);
            for (Map.Entry<String, Integer> material : bill.entrySet()) {
                CompoundTag mat = new CompoundTag();
                mat.putString("item", material.getKey());
                mat.putInt("need", material.getValue());
                int have = material.getValue() - missing.getOrDefault(material.getKey(), 0);
                mat.putInt("have", Math.max(0, have));
                mat.putInt("lack", missing.getOrDefault(material.getKey(), 0));
                mats.add(mat);
            }
            site.put("materials", mats);
            siteList.add(site);
        }
        tag.put("sites", siteList);

        ListTag citizenList = new ListTag();
        for (CitizenRecord record : canView ? town.citizenList() : List.<CitizenRecord>of()) {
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
        if (canView) tag.put("citizens", citizenList);

        ListTag memberList = new ListTag();
        for (Member m : canView ? town.members.values() : List.<Member>of()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("name", m.name);
            TownRoles.Kind kind = TownRoles.of(town, m.playerId);
            entry.putString("role", TownRoles.display(kind));
            if (canAssign && kind != TownRoles.Kind.MAYOR && m.role != Member.Role.FOUNDER) {
                entry.putString("playerId", m.playerId.toString());
                entry.putBoolean("officer", kind == TownRoles.Kind.OFFICER);
            }
            entry.putString("job", town.jobDisplayName(m.jobId));
            entry.putString("home", town.buildingName(m.homeId));
            entry.putLong("contribution", m.contribution);
            memberList.add(entry);
        }
        if (canView) tag.put("members", memberList);

        ListTag jobList = new ListTag();
        for (JobType job : CivitasData.allJobs()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("id", job.id().toString());
            entry.putString("name", job.name());
            entry.putString("description", job.description());
            entry.putString("action", job.action().name());
            entry.putInt("slots", town.jobSlots(job.id()));
            entry.putBoolean("canHelp", PlayerWork.canHelp(town, member, job));
            entry.putInt("workers", town.workers(job.id().toString()));
            jobList.add(entry);
        }
        tag.put("jobs", jobList);
        tag.putString("playerJobId", member == null ? "" : member.jobId);

        ListTag marketList = new ListTag();
        BlockPos deliveryDestination = player.blockPosition();
        boolean deliveryInRange = MarketDelivery.quote(level, town, deliveryDestination, 1).inRange();
        double deliveryDistance = MarketDelivery.quote(level, town, deliveryDestination, 1).distance();
        tag.putBoolean("deliveryInRange", deliveryInRange);
        tag.putDouble("deliveryDistance", deliveryDistance);
        tag.putInt("deliveryDistanceFee", MarketDelivery.distanceFeeFor(deliveryDistance));
        tag.putInt("deliveryX", deliveryDestination.getX());
        tag.putInt("deliveryY", deliveryDestination.getY());
        tag.putInt("deliveryZ", deliveryDestination.getZ());
        tag.putInt("deliveryRange", town.radius);
        for (String item : MarketManager.goods()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("item", item);
            entry.putInt("stock", MarketManager.stock(level, town, item));
            int unitPrice = MarketManager.price(level, town, item);
            MarketDelivery.Quote quote = MarketDelivery.quote(level, town, deliveryDestination, unitPrice);
            entry.putInt("price", unitPrice);
            entry.putInt("baseFee", quote.baseFee());
            entry.putInt("deliveryFee", quote.fee());
            entry.putInt("deliveryTotal", unitPrice + quote.fee());
            marketList.add(entry);
        }
        tag.put("market", marketList);
        tag.putBoolean("marketOpen", town.market() != null && town.market().status == BuildingStatus.COMPLETE);
        if (canView) tag.put("marketOrders", MarketDelivery.snapshot(level, town));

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
