package com.civitas.town;

import com.civitas.city.Era;
import com.civitas.city.EraManager;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.registry.CivitasRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

/**
 * Visible plot rings. Unfinished sites use the original yellow-black hoarding.
 * Finished plots swap that for a low fence or cobble wall plus a paving strip.
 * The ring sits one block outside the blueprint footprint and keeps a door-side gap.
 */
public final class SitePlots {
    private SitePlots() {
    }

    public static String scanStyle(ServerLevel level, int cx, int cz) {
        int oak = 0;
        int spruce = 0;
        int birch = 0;
        int other = 0;
        for (int dx = -24; dx <= 24; dx += 2) {
            for (int dz = -24; dz <= 24; dz += 2) {
                if (dx * dx + dz * dz > 24 * 24) {
                    continue;
                }
                int x = cx + dx;
                int z = cz + dz;
                if (!level.hasChunkAt(new BlockPos(x, 64, z))) {
                    continue;
                }
                int surface = TownStructures.surfaceY(level, x, z);
                for (int y = surface + 8; y >= surface - 6 && y > level.getMinBuildHeight(); y--) {
                    BlockState state = level.getBlockState(new BlockPos(x, y, z));
                    if (!state.is(net.minecraft.tags.BlockTags.LOGS)) {
                        continue;
                    }
                    String path = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                            .getKey(state.getBlock()).getPath();
                    if (path.startsWith("spruce")) {
                        spruce++;
                    } else if (path.startsWith("birch")) {
                        birch++;
                    } else if (path.startsWith("oak")) {
                        oak++;
                    } else {
                        other++;
                    }
                    break;
                }
            }
        }
        String id;
        if (spruce >= 4 && spruce >= oak && spruce >= birch) {
            id = "nordic";
        } else if (birch >= 4 && birch >= oak && birch >= spruce) {
            id = "colonial";
        } else if (oak + spruce + birch + other > 0) {
            id = "medieval_oak";
        } else {
            id = CivitasData.defaultStyleId();
        }
        if (CivitasData.styleOrNull(id) == null && CivitasData.resolveBuilding(id, "town_hall") == null) {
            return CivitasData.defaultStyleId();
        }
        return id == null ? "" : id;
    }

    public static String preferredLog(Town town) {
        if (town == null || town.colonyStyle == null) {
            return "minecraft:oak_log";
        }
        return switch (town.colonyStyle) {
            case "nordic" -> "minecraft:spruce_log";
            case "colonial" -> "minecraft:birch_log";
            default -> "minecraft:oak_log";
        };
    }

    public static String preferredPlanks(Town town) {
        if (town == null || town.colonyStyle == null) {
            return "minecraft:oak_planks";
        }
        return switch (town.colonyStyle) {
            case "nordic" -> "minecraft:spruce_planks";
            case "colonial" -> "minecraft:birch_planks";
            default -> "minecraft:oak_planks";
        };
    }

    /** Ground cell one block outside the footprint, including the ring itself. */
    public static boolean marginContains(BuildingInstance building, int x, int z) {
        if (building == null || building.type() == null) {
            return false;
        }
        int[] size = building.footprint();
        return x >= building.originX - 1 && x <= building.originX + size[0]
                && z >= building.originZ - 1 && z <= building.originZ + size[1];
    }

    public static boolean reservedGround(Town town, int x, int z) {
        if (town == null) {
            return false;
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (marginContains(building, x, z) && !isEntrance(building, x, z)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isEntrance(BuildingInstance building, int x, int z) {
        if (building == null || building.type() == null) {
            return false;
        }
        BlockPos gap = perimeterEntrance(building);
        BlockPos side = gap.relative(TownStructures.doorFacing(building.facing).getClockWise());
        return (gap.getX() == x && gap.getZ() == z) || (side.getX() == x && side.getZ() == z);
    }

    // Keep saved pre-v23 rings on their original opening. Their old posts are not safe to remove.
    static boolean hasLumberLane(BuildingInstance building) {
        return building != null && building.blueprintVersion >= 23 && BuildingType.isKind(building.typeId, "lumber_camp");
    }

    /** Project a recessed doorway onto the plot edge unless the yard has a separate freight lane. */
    public static BlockPos perimeterEntrance(BuildingInstance building) {
        if (hasLumberLane(building)) {
            // The shed door faces the log pile. The center lane runs through local X=10.
            BuildingType type = building.type();
            return TownStructures.worldPos(building, type.sizeX() / 2, 0, type.sizeZ());
        }
        BlockPos door = gapCell(building);
        int[] size = building.footprint();
        return switch (TownStructures.doorFacing(building.facing)) {
            case NORTH -> new BlockPos(door.getX(), door.getY(), building.originZ - 1);
            case SOUTH -> new BlockPos(door.getX(), door.getY(), building.originZ + size[1]);
            case WEST -> new BlockPos(building.originX - 1, door.getY(), door.getZ());
            case EAST -> new BlockPos(building.originX + size[0], door.getY(), door.getZ());
            default -> door;
        };
    }

    /** One step outside the perimeter exit, used as a site-entry waypoint. */
    public static BlockPos outsideEntrance(BuildingInstance building) {
        BlockPos gap = perimeterEntrance(building);
        return gap.relative(TownStructures.doorFacing(building.facing));
    }

    /** Doorstep anchor for the chest and workstations, independent of the perimeter. */
    public static BlockPos gapCell(BuildingInstance building) {
        int[] size = building.footprint();
        int doorX = building.originX + size[0] / 2;
        int doorZ = building.originZ + size[1] - 1;
        BuildingType type = building.type();
        if (type != null) {
            if (type.openPlot()) {
                // An open shed or square has no door block. Project its local +Z entry
                // before rotating, otherwise three facings get a supply box on the wrong edge.
                BlockPos front = TownStructures.worldPos(building, type.sizeX() / 2, 0, type.sizeZ() - 1);
                doorX = front.getX();
                doorZ = front.getZ();
            }
            for (BuildingType.BuildStep step : type.buildSteps(Math.max(1, building.level))) {
                if (!step.door()) {
                    continue;
                }
                BlockPos world = TownStructures.worldPos(building, step.x(), step.y(), step.z());
                doorX = world.getX();
                doorZ = world.getZ();
                break;
            }
        }
        Direction out = TownStructures.doorFacing(building.facing);
        return new BlockPos(doorX, building.originY, doorZ).relative(out);
    }

    public static BlockPos chestAnchor(ServerLevel level, BuildingInstance building) {
        Direction out = TownStructures.doorFacing(building.facing);
        BlockPos outside = gapCell(building).relative(out);
        int ground = TownStructures.terrainTop(level, outside.getX(), outside.getZ());
        BlockPos at = new BlockPos(outside.getX(), ground, outside.getZ());
        if (level.getBlockState(at).is(Blocks.CHEST)) {
            return at;
        }
        return at.above();
    }

    public static BlockPos stationAnchor(ServerLevel level, BuildingInstance building) {
        Direction out = TownStructures.doorFacing(building.facing);
        BlockPos beside = gapCell(building).relative(out).relative(out.getClockWise());
        int ground = TownStructures.terrainTop(level, beside.getX(), beside.getZ());
        BlockPos at = new BlockPos(beside.getX(), ground, beside.getZ());
        BlockState state = level.getBlockState(at);
        if (state.is(Blocks.CRAFTING_TABLE) || state.is(Blocks.FURNACE)) {
            return at;
        }
        return at.above();
    }

    public static void placeSiteFence(ServerLevel level, BuildingInstance building) {
        if (building == null || building.type() == null || !level.isLoaded(building.corePos())) {
            return;
        }
        maintainHoarding(level, building);
    }

    public static void forgetRing(BuildingInstance building) {
        if (building != null) {
            building.ringPosts.clear();
        }
    }

    public static void removeSiteFence(ServerLevel level, BuildingInstance building) {
        if (building == null || building.type() == null) {
            return;
        }
        int[] size = building.footprint();
        int minX = building.originX - 1;
        int maxX = building.originX + size[0];
        int minZ = building.originZ - 1;
        int maxZ = building.originZ + size[1];
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (x != minX && x != maxX && z != minZ && z != maxZ) {
                    continue;
                }
                int top = Math.max(TownStructures.surfaceY(level, x, z) + 4, building.originY + 48);
                int bottom = Math.max(level.getMinBuildHeight(), Math.min(building.originY - 8, top - 80));
                for (int y = top; y >= bottom; y--) {
                    BlockPos post = new BlockPos(x, y, z);
                    if (level.getBlockState(post).is(CivitasRegistry.SITE_FENCE.get())) {
                        level.setBlock(post, Blocks.AIR.defaultBlockState(), 2);
                    }
                }
            }
        }
        discardHoarding(level, building);
    }

    /** Swap hoarding for the permanent plot edge. Safe on already-complete old towns. */
    public static void finishPlot(ServerLevel level, BuildingInstance building) {
        if (building == null || building.type() == null) {
            return;
        }
        removeSiteFence(level, building);
        placeSavedBorder(level, building, false);
    }

    /** Fill missing posts and repair recorded legacy rings with no entrance. */
    public static void gentleBorder(ServerLevel level, BuildingInstance building) {
        if (building == null || building.type() == null || !building.isOperational()) {
            return;
        }
        placeSavedBorder(level, building, true);
    }

    /** One post per column, at the positions saved the first time the ring was marked. */
    private static void maintainHoarding(ServerLevel level, BuildingInstance building) {
        trimFenceColumns(level, building);
        boolean created = ensureRingPosts(level, building);
        for (BlockPos pos : building.ringPosts) {
            if (!level.hasChunkAt(pos)) {
                continue;
            }
            if (level.getBlockState(pos).is(CivitasRegistry.SITE_FENCE.get())) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            }
            if (isEntrance(building, pos.getX(), pos.getZ())) {
                discardMark(level, pos);
                continue;
            }
            boolean north = hasPost(building, pos.north());
            boolean east = hasPost(building, pos.east());
            boolean south = hasPost(building, pos.south());
            boolean west = hasPost(building, pos.west());
            ensureMark(level, pos, north, east, south, west);
        }
        if (created) {
            TownManager.markDirty(level);
        }
    }

    private static boolean hasPost(BuildingInstance building, BlockPos pos) {
        for (BlockPos saved : building.ringPosts) {
            if (saved.getX() == pos.getX() && saved.getZ() == pos.getZ() && saved.getY() == pos.getY()) {
                return !isEntrance(building, pos.getX(), pos.getZ());
            }
        }
        return false;
    }

    private static void ensureMark(ServerLevel level, BlockPos pos,
                                   boolean north, boolean east, boolean south, boolean west) {
        com.civitas.entity.SiteFenceEntity existing = findMark(level, pos);
        if (existing == null) {
            com.civitas.entity.SiteFenceEntity mark = new com.civitas.entity.SiteFenceEntity(
                    CivitasRegistry.SITE_FENCE_ENTITY.get(), level);
            mark.setPos(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D);
            mark.setConnections(north, east, south, west);
            level.addFreshEntity(mark);
            return;
        }
        existing.setConnections(north, east, south, west);
        existing.setPos(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D);
    }

    private static com.civitas.entity.SiteFenceEntity findMark(ServerLevel level, BlockPos pos) {
        var box = new net.minecraft.world.phys.AABB(pos);
        com.civitas.entity.SiteFenceEntity kept = null;
        for (com.civitas.entity.SiteFenceEntity mark : level.getEntitiesOfClass(
                com.civitas.entity.SiteFenceEntity.class, box)) {
            // Bounding boxes can overlap adjacent posts, especially on slopes.
            if (!mark.blockPosition().equals(pos)) {
                continue;
            }
            if (kept == null) {
                kept = mark;
            } else {
                mark.discard();
            }
        }
        return kept;
    }

    private static void discardMark(ServerLevel level, BlockPos pos) {
        com.civitas.entity.SiteFenceEntity mark = findMark(level, pos);
        if (mark != null) {
            mark.discard();
        }
    }

    private static void discardHoarding(ServerLevel level, BuildingInstance building) {
        int[] size = building.footprint();
        var box = new net.minecraft.world.phys.AABB(
                building.originX - 2, building.originY - 8, building.originZ - 2,
                building.originX + size[0] + 2, building.originY + 64, building.originZ + size[1] + 2);
        for (com.civitas.entity.SiteFenceEntity mark : level.getEntitiesOfClass(
                com.civitas.entity.SiteFenceEntity.class, box)) {
            BlockPos pos = mark.blockPosition();
            if (building.ringPosts.contains(pos)) {
                mark.discard();
            }
        }
    }

    // A legacy ring with every column recorded has no doorway. Convert only
    // its two original, matching posts. Never replace a different block or a gate.
    static boolean repairClosedRing(ServerLevel level, BuildingInstance building, BlockState post) {
        int[] size = building.footprint();
        if (building.ringPosts.size() != 2 * (size[0] + size[1]) + 4) return false;
        BlockPos gap = perimeterEntrance(building);
        if (gap.equals(gapCell(building))) return false;
        int minX = building.originX - 1, maxX = building.originX + size[0];
        int minZ = building.originZ - 1, maxZ = building.originZ + size[1];
        var columns = new java.util.HashSet<Long>();
        for (BlockPos pos : building.ringPosts) {
            int x = pos.getX(), z = pos.getZ();
            if (x < minX || x > maxX || z < minZ || z > maxZ
                    || (x != minX && x != maxX && z != minZ && z != maxZ)
                    || !columns.add(net.minecraft.world.level.ChunkPos.asLong(x, z))) return false;
        }
        BlockPos side = gap.relative(TownStructures.doorFacing(building.facing).getClockWise());
        var entrance = building.ringPosts.stream()
                .filter(pos -> (pos.getX() == gap.getX() && pos.getZ() == gap.getZ())
                        || (pos.getX() == side.getX() && pos.getZ() == side.getZ())).toList();
        if (entrance.size() != 2) return false;
        for (BlockPos pos : entrance) {
            if (!level.hasChunkAt(pos) || !level.getBlockState(pos).is(post.getBlock())
                    || !level.getBlockState(pos.above()).isAir()) return false;
        }
        var gate = post.is(Blocks.SPRUCE_FENCE) ? Blocks.SPRUCE_FENCE_GATE
                : post.is(Blocks.BIRCH_FENCE) ? Blocks.BIRCH_FENCE_GATE : Blocks.OAK_FENCE_GATE;
        var open = gate.defaultBlockState().setValue(FenceGateBlock.OPEN, true)
                .setValue(FenceGateBlock.FACING, TownStructures.doorFacing(building.facing));
        for (BlockPos pos : entrance) level.setBlockAndUpdate(pos, open);
        building.ringPosts.removeAll(entrance);
        return true;
    }

    private static void placeSavedBorder(ServerLevel level, BuildingInstance building, boolean gentle) {
        if (building == null || building.type() == null || !level.isLoaded(building.corePos())) {
            return;
        }
        if (building.type().openPlot()) {
            forgetRing(building);
            return;
        }
        // Keep street pickup and the police patrol apron open after hoarding comes down.
        if (BuildingType.isKind(building.typeId, "bakery")
                || BuildingType.isKind(building.typeId, "police_station")) {
            return;
        }
        boolean created = ensureRingPosts(level, building);
        Town town = townOf(level, building);
        boolean traditional = traditionalLook(town, building);
        BlockState post = traditional
                ? Blocks.COBBLESTONE_WALL.defaultBlockState()
                : woodFence(town);
        if (gentle && repairClosedRing(level, building, post)) created = true;
        for (BlockPos pos : building.ringPosts) {
            if (!level.hasChunkAt(pos) || isEntrance(building, pos.getX(), pos.getZ())) {
                continue;
            }
            BlockState state = level.getBlockState(pos);
            if (gentle && !state.isAir() && !state.canBeReplaced() && !state.is(Blocks.SHORT_GRASS)
                    && !state.is(Blocks.TALL_GRASS) && !state.is(CivitasRegistry.SITE_FENCE.get())) {
                continue;
            }
            if (state.getBlock() == post.getBlock()) {
                continue;
            }
            if (state.isAir() || state.canBeReplaced() || state.is(Blocks.SHORT_GRASS)
                    || state.is(Blocks.TALL_GRASS) || state.is(CivitasRegistry.SITE_FENCE.get())
                    || state.is(Blocks.OAK_FENCE) || state.is(Blocks.SPRUCE_FENCE)
                    || state.is(Blocks.BIRCH_FENCE) || state.is(Blocks.COBBLESTONE_WALL)) {
                level.setBlock(pos, post, 2);
            }
        }
        if (created) {
            TownManager.markDirty(level);
        }
    }

    private static void trimFenceColumns(ServerLevel level, BuildingInstance building) {
        int[] size = building.footprint();
        int minX = building.originX - 1;
        int maxX = building.originX + size[0];
        int minZ = building.originZ - 1;
        int maxZ = building.originZ + size[1];
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (x != minX && x != maxX && z != minZ && z != maxZ) {
                    continue;
                }
                if (!level.hasChunkAt(new BlockPos(x, building.originY, z))) {
                    continue;
                }
                int top = Math.max(TownStructures.surfaceY(level, x, z) + 4, building.originY + 48);
                int bottom = Math.max(level.getMinBuildHeight(), Math.min(building.originY - 8, top - 80));
                for (int y = top; y >= bottom; y--) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (level.getBlockState(pos).is(CivitasRegistry.SITE_FENCE.get())) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                    }
                }
            }
        }
    }

    private static boolean columnHasFence(ServerLevel level, BuildingInstance building, int x, int z) {
        int top = Math.max(TownStructures.surfaceY(level, x, z) + 4, building.originY + 48);
        int bottom = Math.max(level.getMinBuildHeight(), top - 80);
        for (int y = top; y >= bottom; y--) {
            if (level.getBlockState(new BlockPos(x, y, z)).is(CivitasRegistry.SITE_FENCE.get())) {
                return true;
            }
        }
        return false;
    }

    /** @return true when the saved list was created on this call */
    private static boolean ensureRingPosts(ServerLevel level, BuildingInstance building) {
        // An earlier pass may have seen only part of the footprint loaded.
        var known = new java.util.HashSet<Long>();
        for (BlockPos saved : building.ringPosts) {
            known.add(net.minecraft.world.level.ChunkPos.asLong(saved.getX(), saved.getZ()));
        }
        int before = building.ringPosts.size();
        int[] size = building.footprint();
        int minX = building.originX - 1;
        int maxX = building.originX + size[0];
        int minZ = building.originZ - 1;
        int maxZ = building.originZ + size[1];
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (x != minX && x != maxX && z != minZ && z != maxZ) {
                    continue;
                }
                if (known.contains(net.minecraft.world.level.ChunkPos.asLong(x, z))
                        || !level.hasChunkAt(new BlockPos(x, building.originY, z)) || isEntrance(building, x, z)) {
                    continue;
                }
                int top = Math.max(TownStructures.surfaceY(level, x, z) + 4, building.originY + 48);
                int bottom = Math.max(level.getMinBuildHeight(), top - 80);
                BlockPos kept = null;
                for (int y = bottom; y <= top; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (level.getBlockState(pos).is(CivitasRegistry.SITE_FENCE.get())) {
                        kept = pos;
                        break;
                    }
                }
                if (kept == null) {
                    int ground = TownStructures.terrainTop(level, x, z);
                    kept = new BlockPos(x, ground + 1, z);
                }
                building.ringPosts.add(kept);
            }
        }
        return building.ringPosts.size() > before;
    }

    public static boolean adoptChest(ServerLevel level, BuildingInstance building) {
        if (building == null) {
            return false;
        }
        if (building.hasSiteChest && siteStillThere(level, building)) {
            return true;
        }
        BlockPos anchor = chestAnchor(level, building);
        if (level.getBlockState(anchor).is(Blocks.CHEST)) {
            rememberChest(building, anchor);
            return true;
        }
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos pos = anchor.relative(dir);
            if (level.getBlockState(pos).is(Blocks.CHEST)) {
                rememberChest(building, pos);
                return true;
            }
        }
        return false;
    }

    public static void rememberChest(BuildingInstance building, BlockPos pos) {
        building.hasSiteChest = true;
        building.siteChestX = pos.getX();
        building.siteChestY = pos.getY();
        building.siteChestZ = pos.getZ();
    }

    public static boolean siteStillThere(ServerLevel level, BuildingInstance building) {
        if (!building.hasSiteChest) {
            return false;
        }
        BlockPos pos = new BlockPos(building.siteChestX, building.siteChestY, building.siteChestZ);
        if (!level.isLoaded(pos)) {
            // Not loaded is not the same as broken: keep the remembered chest, otherwise
            // an unloaded site silently forgets its chest after a chunk reload (acceptance 05).
            return true;
        }
        if (!(level.getBlockEntity(pos) instanceof Container)) {
            building.hasSiteChest = false;
            return false;
        }
        return true;
    }

    public static BuildingInstance findByFenceOrChest(Town town, ServerLevel level, BlockPos pos) {
        if (town == null || pos == null) {
            return null;
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.hasSiteChest && building.siteChestX == pos.getX()
                    && building.siteChestY == pos.getY() && building.siteChestZ == pos.getZ()) {
                return building;
            }
            if (marginContains(building, pos.getX(), pos.getZ())
                    && Math.abs(pos.getY() - building.originY) <= 4) {
                return building;
            }
        }
        return null;
    }

    private static Town townOf(ServerLevel level, BuildingInstance building) {
        if (level == null || building == null || building.id == null) {
            return null;
        }
        for (Town town : TownSavedData.get(level.getServer()).towns()) {
            if (town.buildings.containsKey(building.id)) {
                return town;
            }
        }
        return null;
    }

    private static boolean traditionalLook(Town town, BuildingInstance building) {
        Era era = building.builtEra != null ? building.builtEra : Era.PRIMITIVE;
        if (town != null) {
            Era live = EraManager.getEra(town);
            if (live.rank() > era.rank()) {
                era = live;
            }
        }
        return era.rank() >= Era.TRADITIONAL.rank();
    }

    private static void walkRing(ServerLevel level, BuildingInstance building, boolean hoarding) {
        Town town = townOf(level, building);
        walkRing(level, building, hoarding, traditionalLook(town, building), false);
    }

    private static void walkRing(ServerLevel level, BuildingInstance building, boolean hoarding,
                                 boolean traditional, boolean gentle) {
        int[] size = building.footprint();
        int minX = building.originX - 1;
        int maxX = building.originX + size[0];
        int minZ = building.originZ - 1;
        int maxZ = building.originZ + size[1];
        BlockState post = hoarding
                ? CivitasRegistry.SITE_FENCE.get().defaultBlockState()
                : (traditional ? Blocks.COBBLESTONE_WALL.defaultBlockState() : woodFence(townOf(level, building)));
        BlockState paving = traditional
                ? Blocks.STONE_BRICKS.defaultBlockState()
                : Blocks.DIRT_PATH.defaultBlockState();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                boolean edge = x == minX || x == maxX || z == minZ || z == maxZ;
                if (!edge) {
                    continue;
                }
                if (!level.hasChunkAt(new BlockPos(x, building.originY, z))) {
                    continue;
                }
                int groundY = TownStructures.terrainTop(level, x, z);
                BlockPos ground = new BlockPos(x, groundY, z);
                BlockPos stand = ground.above();
                boolean gate = isEntrance(building, x, z);
                if (!hoarding && !gate && canPave(level, ground, gentle)) {
                    level.setBlock(ground, paving, 2);
                }
                if (gate) {
                    if (level.getBlockState(stand).is(CivitasRegistry.SITE_FENCE.get())) {
                        level.setBlock(stand, Blocks.AIR.defaultBlockState(), 2);
                    }
                    continue;
                }
                if (!canPost(level, stand, hoarding, gentle)) {
                    continue;
                }
                level.setBlock(stand, post, 2);
            }
        }
    }

    private static BlockState woodFence(Town town) {
        if (town != null && "nordic".equals(town.colonyStyle)) {
            return Blocks.SPRUCE_FENCE.defaultBlockState();
        }
        if (town != null && "colonial".equals(town.colonyStyle)) {
            return Blocks.BIRCH_FENCE.defaultBlockState();
        }
        return Blocks.OAK_FENCE.defaultBlockState();
    }

    private static boolean canPave(ServerLevel level, BlockPos ground, boolean gentle) {
        BlockState state = level.getBlockState(ground);
        if (state.getBlock() instanceof ChestBlock || state.hasBlockEntity()) {
            return false;
        }
        if (gentle) {
            return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
                    || state.is(Blocks.PODZOL) || state.is(Blocks.DIRT_PATH);
        }
        return state.isAir() || state.canBeReplaced() || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT)
                || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL) || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.STONE) || state.is(Blocks.COBBLESTONE) || state.is(CivitasRegistry.SITE_FENCE.get());
    }

    private static boolean canPost(ServerLevel level, BlockPos stand, boolean hoarding, boolean gentle) {
        BlockState state = level.getBlockState(stand);
        if (state.hasBlockEntity() || state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.BedBlock) {
            return false;
        }
        if (hoarding) {
            return state.isAir() || state.canBeReplaced() || state.is(Blocks.SHORT_GRASS)
                    || state.is(Blocks.TALL_GRASS) || state.is(Blocks.FERN)
                    || state.is(CivitasRegistry.SITE_FENCE.get());
        }
        if (gentle) {
            return state.isAir() || state.canBeReplaced() || state.is(Blocks.SHORT_GRASS)
                    || state.is(Blocks.TALL_GRASS) || state.is(Blocks.FERN)
                    || state.is(CivitasRegistry.SITE_FENCE.get());
        }
        return state.isAir() || state.canBeReplaced() || state.is(Blocks.SHORT_GRASS)
                || state.is(Blocks.TALL_GRASS) || state.is(Blocks.FERN)
                || state.is(CivitasRegistry.SITE_FENCE.get())
                || state.is(Blocks.OAK_FENCE) || state.is(Blocks.SPRUCE_FENCE) || state.is(Blocks.BIRCH_FENCE)
                || state.is(Blocks.COBBLESTONE_WALL);
    }

    /** A crafting table or furnace already standing outside the footprint. */
    public static BlockPos findWorkBlock(ServerLevel level, BuildingInstance site,
                                         net.minecraft.world.level.block.Block block, int radius) {
        return findWorkBlock(level, site, block, radius, pos -> false);
    }

    public static BlockPos findWorkBlock(ServerLevel level, BuildingInstance site,
                                         net.minecraft.world.level.block.Block block, int radius,
                                         java.util.function.Predicate<BlockPos> excluded) {
        if (level == null || site == null || block == null) {
            return null;
        }
        BlockPos origin = site.hasSiteChest
                ? new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ)
                : chestAnchor(level, site);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -2; dy <= 3; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos) || !level.getBlockState(pos).is(block) || excluded.test(pos)) {
                        continue;
                    }
                    if (site.contains(pos) || marginContains(site, pos.getX(), pos.getZ())) {
                        continue;
                    }
                    return pos;
                }
            }
        }
        return null;
    }

    public static int countWorkBlocks(ServerLevel level, BuildingInstance site,
                                      net.minecraft.world.level.block.Block block, int radius) {
        int count = 0;
        BlockPos origin = site == null ? BlockPos.ZERO : (site.hasSiteChest
                ? new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ)
                : chestAnchor(level, site));
        if (level == null || site == null) {
            return 0;
        }
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -2; dy <= 3; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(block) && !site.contains(pos)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    public static boolean claimStation(BuildingInstance site, java.util.UUID citizenId, long now) {
        if (site == null || citizenId == null) {
            return false;
        }
        if (site.stationLock != null && !site.stationLock.equals(citizenId) && site.stationLockUntil > now) {
            return false;
        }
        site.stationLock = citizenId;
        site.stationLockUntil = now + 60L;
        return true;
    }

    /** Single chest, not a double, so the site bill stays in one inventory. */
    public static void placeChestBlock(ServerLevel level, BlockPos pos, Direction facing) {
        BlockState state = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, facing.getOpposite())
                .setValue(ChestBlock.TYPE, ChestType.SINGLE);
        level.setBlock(pos, state, 2);
    }
}
