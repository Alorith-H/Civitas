package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.registry.CivitasRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.SmokerBlock;
import net.minecraft.world.level.block.GrindstoneBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.LoomBlock;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.util.RandomSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Generic, original voxel construction and site inspection. No third-party structure assets. */
public final class TownStructures {
    private TownStructures() {
    }

    public static int surfaceY(ServerLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    /**
     * The block a person would stand on: skips leaves, grass, flowers and logs
     * so a tree does not count as the ground. Does not climb toward distant grass.
     */
    public static int terrainTop(ServerLevel level, int x, int z) {
        int hint = surfaceY(level, x, z);
        int y = Math.min(level.getMaxBuildHeight() - 1, hint + 1);
        int bottom = level.getMinBuildHeight();
        for (; y >= bottom; y--) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = level.getBlockState(pos);
            if (isCover(state) || isPost(state) || state.is(net.minecraft.tags.BlockTags.LOGS)
                    || state.is(net.minecraft.tags.BlockTags.LEAVES)) {
                continue;
            }
            if (!state.getFluidState().isEmpty()) {
                return y;
            }
            if (state.blocksMotion() || !state.canBeReplaced()) {
                return y;
            }
        }
        return Math.max(bottom, hint - 1);
    }

    /** Fences and walls are not the ground. Counting them makes the next post stack on top. */
    private static boolean isPost(BlockState state) {
        return state.is(CivitasRegistry.SITE_FENCE.get())
                || state.is(Blocks.OAK_FENCE) || state.is(Blocks.SPRUCE_FENCE) || state.is(Blocks.BIRCH_FENCE)
                || state.is(Blocks.COBBLESTONE_WALL);
    }

    private static boolean isCover(BlockState state) {
        return state.isAir() || state.canBeReplaced()
                || state.is(net.minecraft.tags.BlockTags.FLOWERS)
                || state.is(net.minecraft.tags.BlockTags.SAPLINGS)
                || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
                || state.is(Blocks.FERN) || state.is(Blocks.LARGE_FERN)
                || state.is(Blocks.SNOW) || state.is(Blocks.VINE) || state.is(Blocks.DEAD_BUSH);
    }

    public static boolean isSoil(BlockState state) {
        return state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.PODZOL) || state.is(Blocks.ROOTED_DIRT);
    }

    /** Only a builder at the current station step may clear terrain left under its position. */
    public static boolean stationTerrain(BuildingStatus status, BlockState state) {
        return (status == BuildingStatus.CONSTRUCTION || status == BuildingStatus.AWAITING_MATERIALS
                || status == BuildingStatus.UNDER_CONSTRUCTION)
                && (isSoil(state) || state.is(Blocks.STONE) || state.is(Blocks.GRANITE) || state.is(Blocks.DIORITE)
                || state.is(Blocks.ANDESITE) || state.is(Blocks.DEEPSLATE) || state.is(Blocks.TUFF)
                || state.is(Blocks.GRAVEL) || state.is(Blocks.SAND) || state.is(Blocks.RED_SAND));
    }

    /** Grass and dirt (and the other soft soils) count as the same block. Facing still matters. */
    public static boolean equivalent(BlockState existing, BlockState wanted) {
        if (existing == null || wanted == null || existing.isAir() || wanted.isAir()) {
            return false;
        }
        if (isSoil(existing) && isSoil(wanted)) {
            return true;
        }
        if (existing.getBlock() != wanted.getBlock()) {
            return false;
        }
        if (wanted.is(Blocks.LANTERN)) {
            var hanging = net.minecraft.world.level.block.LanternBlock.HANGING;
            return existing.getValue(hanging).equals(wanted.getValue(hanging));
        }
        if (existing.getBlock() instanceof StairBlock) {
            return existing.getValue(StairBlock.FACING) == wanted.getValue(StairBlock.FACING)
                    && existing.getValue(StairBlock.HALF) == wanted.getValue(StairBlock.HALF);
        }
        if (existing.getBlock() instanceof DoorBlock) {
            return existing.getValue(DoorBlock.FACING) == wanted.getValue(DoorBlock.FACING);
        }
        if (existing.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)
                && wanted.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)) {
            return existing.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)
                    .equals(wanted.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING));
        }
        return true;
    }

    public static int medianTerrain(ServerLevel level, int x0, int z0, int x1, int z1) {
        java.util.ArrayList<Integer> samples = new java.util.ArrayList<>();
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!level.hasChunkAt(new BlockPos(x, 64, z))) {
                    continue;
                }
                samples.add(terrainTop(level, x, z));
            }
        }
        if (samples.isEmpty()) {
            return 64;
        }
        java.util.Collections.sort(samples);
        return samples.get(samples.size() / 2);
    }

    /** Inclusive local x/z of the blocks this level actually occupies. */
    public static int[] occupiedLocal(BuildingType type, int level) {
        int minX = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        if (type != null) {
            for (BuildingType.BuildStep step : type.buildSteps(Math.max(1, level))) {
                if (step.state().isAir()) {
                    continue;
                }
                minX = Math.min(minX, step.x());
                minZ = Math.min(minZ, step.z());
                maxX = Math.max(maxX, step.x());
                maxZ = Math.max(maxZ, step.z());
            }
        }
        if (minX == Integer.MAX_VALUE) {
            int sx = type == null ? 1 : Math.max(1, type.sizeX());
            int sz = type == null ? 1 : Math.max(1, type.sizeZ());
            return new int[]{0, 0, sx - 1, sz - 1};
        }
        return new int[]{minX, minZ, maxX, maxZ};
    }

    public static boolean footprintWet(ServerLevel level, int x0, int z0, int x1, int z1) {
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!level.hasChunkAt(new BlockPos(x, 64, z))) {
                    return true;
                }
                int y = terrainTop(level, x, z);
                BlockState state = level.getBlockState(new BlockPos(x, y, z));
                if (!state.getFluidState().isEmpty() || state.is(Blocks.WATER) || state.is(Blocks.LAVA)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Buildings, their fence margin, pending proposals, vanilla villages, and road surfaces. */
    public static boolean gatherForbidden(ServerLevel level, Town town, BlockPos pos) {
        if (pos == null) {
            return true;
        }
        if (town != null) {
            if (containsWorldPosAny(town, pos) || nearTownBuilding(town, pos, 1)) {
                return true;
            }
            if (SitePlots.reservedGround(town, pos.getX(), pos.getZ())) {
                return true;
            }
            for (Proposal proposal : town.proposals.values()) {
                BuildingType type = proposal.type();
                if (type == null) {
                    continue;
                }
                int[] size = type.rotateSize(proposal.facing);
                if (pos.getX() >= proposal.originX && pos.getX() < proposal.originX + size[0]
                        && pos.getZ() >= proposal.originZ && pos.getZ() < proposal.originZ + size[1]
                        && pos.getY() >= proposal.originY - 1 && pos.getY() < proposal.originY + type.sizeY() + 2) {
                    return true;
                }
            }
        }
        if (level != null && level.hasChunkAt(pos)) {
            // Never strip vanilla village houses, farms, or their structure pieces.
            if (insideVanillaVillage(level, pos)) {
                return true;
            }
            int ground = terrainTop(level, pos.getX(), pos.getZ());
            BlockState surface = level.getBlockState(new BlockPos(pos.getX(), ground, pos.getZ()));
            if (surface.is(Blocks.DIRT_PATH) || surface.is(Blocks.GRAVEL) || surface.is(Blocks.STONE_BRICKS)) {
                return true;
            }
        }
        return false;
    }

    /** True when the column sits inside a generated village structure piece. */
    public static boolean insideVanillaVillage(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.hasChunkAt(pos)) {
            return false;
        }
        try {
            return level.structureManager().getStructureWithPieceAt(pos, StructureTags.VILLAGE).isValid();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Footprint plus a small margin so we do not harvest against town walls. */
    public static boolean nearTownBuilding(Town town, BlockPos pos, int margin) {
        if (town == null || pos == null) {
            return false;
        }
        int m = Math.max(0, margin);
        for (BuildingInstance building : town.buildings.values()) {
            BuildingType type = building.type();
            if (type == null) {
                continue;
            }
            int[] size = type.rotateSize(building.facing);
            if (pos.getX() >= building.originX - m && pos.getX() <= building.originX + size[0] - 1 + m
                    && pos.getZ() >= building.originZ - m && pos.getZ() <= building.originZ + size[1] - 1 + m
                    && pos.getY() >= building.originY - 1 && pos.getY() <= building.originY + type.sizeY() + 1) {
                return true;
            }
        }
        return false;
    }

    /**
     * Shave soil and site-fence posts that sit above the median of the ring
     * a few blocks outside the footprint. Stops at stone. Used by /civitas resite.
     */
    public static int shaveAboveMedian(ServerLevel level, int x0, int z0, int x1, int z1) {
        java.util.ArrayList<Integer> ring = new java.util.ArrayList<>();
        for (int x = x0 - 6; x <= x1 + 6; x++) {
            for (int z = z0 - 6; z <= z1 + 6; z++) {
                boolean outside = x < x0 - 4 || x > x1 + 4 || z < z0 - 4 || z > z1 + 4;
                if (!outside || !level.hasChunkAt(new BlockPos(x, 64, z))) {
                    continue;
                }
                ring.add(terrainTop(level, x, z));
            }
        }
        if (ring.isEmpty()) {
            return 0;
        }
        java.util.Collections.sort(ring);
        int median = ring.get(ring.size() / 2);
        int changed = 0;
        for (int x = x0 - 1; x <= x1 + 1; x++) {
            for (int z = z0 - 1; z <= z1 + 1; z++) {
                if (!level.hasChunkAt(new BlockPos(x, median, z))) {
                    continue;
                }
                int y = Math.min(level.getMaxBuildHeight() - 1, surfaceY(level, x, z) + 2);
                while (y > median && y > level.getMinBuildHeight()) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = level.getBlockState(pos);
                    boolean fence = state.is(CivitasRegistry.SITE_FENCE.get());
                    if (!fence && !isSoil(state) && !isCover(state) && !state.is(Blocks.DIRT_PATH)) {
                        break;
                    }
                    if (!state.isAir()) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                        changed++;
                    }
                    y--;
                }
            }
        }
        com.civitas.Civitas.LOGGER.info("Shaved {} blocks above median {} at {},{} {},{}",
                changed, median, x0, z0, x1, z1);
        return changed;
    }

    public static int terrainSpan(ServerLevel level, int x0, int z0, int x1, int z1) {
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!level.hasChunkAt(new BlockPos(x, 64, z))) {
                    return 99;
                }
                int y = terrainTop(level, x, z);
                min = Math.min(min, y);
                max = Math.max(max, y);
            }
        }
        return max == Integer.MIN_VALUE ? 99 : max - min;
    }

    /**
     * Y of the solid ground block a floor should sit in, flush with the grass.
     * {@code getHeight} is the feet position on most 1.21 builds and the solid
     * block on some heightmap paths, so the block above and below the hint is
     * checked instead of always subtracting one.
     */
    public static int groundY(ServerLevel level, int x, int z) {
        int hint = surfaceY(level, x, z);
        int top = Math.min(level.getMaxBuildHeight() - 2, hint + 1);
        int bottom = Math.max(level.getMinBuildHeight(), hint - 4);
        for (int y = top; y >= bottom; y--) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState here = level.getBlockState(pos);
            if (!isTerrainTop(here)) {
                continue;
            }
            BlockState above = level.getBlockState(pos.above());
            if (above.isAir() || above.canBeReplaced() || !above.blocksMotion()) {
                return y;
            }
        }
        return Math.max(level.getMinBuildHeight() + 1, hint - 1);
    }

    /**
     * Y of the block whose top is the walking surface. A bare dirt hole left by
     * an earlier grade is raised to the neighboring grass, at most two blocks,
     * so roads and yards are not paved a full block below the field.
     */
    public static int surfaceBlockY(ServerLevel level, int x, int z) {
        int here = groundY(level, x, z);
        BlockState top = level.getBlockState(new BlockPos(x, here, z));
        if (top.is(Blocks.GRASS_BLOCK) || !isBareSurface(top)) {
            return here;
        }
        // A shaved column is bare dirt or path one or two below the field.
        // Climb to the nearest grass at that higher Y, never to a hill beyond.
        for (int rise = 1; rise <= 2; rise++) {
            if (grassNear(level, x, z, here + rise, 32)) {
                return here + rise;
            }
        }
        return here;
    }

    private static boolean grassNear(ServerLevel level, int x, int z, int y, int radius) {
        for (int r = 1; r <= radius; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
                        continue;
                    }
                    BlockPos pos = new BlockPos(x + dx, y, z + dz);
                    if (!level.hasChunkAt(pos)) {
                        continue;
                    }
                    if (level.getBlockState(pos).is(Blocks.GRASS_BLOCK)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Feet position: the air block standing on {@link #surfaceBlockY}. */
    public static int standY(ServerLevel level, int x, int z) {
        return surfaceBlockY(level, x, z) + 1;
    }

    private static boolean isBareSurface(BlockState state) {
        return state.isAir() || state.canBeReplaced()
                || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.ROOTED_DIRT)
                || state.is(Blocks.DIRT_PATH) || state.is(Blocks.GRAVEL) || state.is(Blocks.SAND)
                || state.is(Blocks.STONE_BRICKS) || state.is(Blocks.COBBLESTONE);
    }

    /**
     * Floor Y for a pad. Never below the footprint's typical ground, so a
     * heightmap that reads one block low cannot sink the whole building.
     */
    public static int resolveFloorY(ServerLevel level, BuildingType type,
                                    int originX, int originZ, int facing, int hint) {
        return resolveFloorY(level, type, originX, originZ, facing, hint, null);
    }

    static int resolveFloorY(ServerLevel level, BuildingType type,
                             int originX, int originZ, int facing, int hint, java.util.Map<Long,Integer> heights) {
        if (type == null) {
            return hint;
        }
        int[] size = type.rotateSize(facing);
        java.util.ArrayList<Integer> samples = new java.util.ArrayList<>();
        for (int x = originX; x < originX + size[0]; x++) {
            for (int z = originZ; z < originZ + size[1]; z++) {
                if (!level.hasChunkAt(new BlockPos(x, hint, z))) {
                    continue;
                }
                long column = net.minecraft.world.level.ChunkPos.asLong(x, z);
                Integer y = heights == null ? null : heights.get(column);
                if (y == null) {
                    y = surfaceBlockY(level, x, z);
                    if (heights != null) heights.put(column, y);
                }
                samples.add(y);
            }
        }
        if (samples.isEmpty()) {
            return hint;
        }
        java.util.Collections.sort(samples);
        int median = samples.get(samples.size() / 2);
        return Math.max(hint, median);
    }

    private static boolean isTerrainTop(BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty() || state.canBeReplaced()) {
            return false;
        }
        return state.blocksMotion();
    }

    public static Direction rotateLocal(Direction local, int facing) {
        Direction dir = local;
        for (int i = 0; i < (facing & 3); i++) {
            dir = dir.getClockWise();
        }
        return dir;
    }

    public static int[] rotateSize(BuildingType type, int facing) {
        return type.rotateSize(facing);
    }

    public static BlockPos worldPos(BuildingInstance building, int localX, int localY, int localZ) {
        BuildingType type = building.type();
        if (type == null) {
            return new BlockPos(building.originX, building.originY, building.originZ);
        }
        int[] p = type.rotate(localX, localZ, building.facing);
        return new BlockPos(building.originX + p[0], building.originY + localY, building.originZ + p[1]);
    }

    public static Direction doorFacing(int facing) {
        return switch (facing & 3) {
            case 1 -> Direction.EAST;
            case 2 -> Direction.NORTH;
            case 3 -> Direction.WEST;
            default -> Direction.SOUTH;
        };
    }

    /** A concrete world-space placement the builder must perform by hand. */
    public record BuildTarget(BlockPos pos, BlockState state, String itemId, boolean doorLower) {
        // The empty pot is persistent partial progress, not an extra blueprint index.
        public BuildTarget forExisting(BlockState existing) {
            if (!state.is(Blocks.POTTED_POPPY)) return this;
            String next = existing.is(Blocks.FLOWER_POT) ? "minecraft:poppy" : "minecraft:flower_pot";
            return new BuildTarget(pos, state, next, doorLower);
        }

        public boolean obstructedBy(BlockState existing) {
            return !existing.isAir() && !existing.canBeReplaced() && !equivalent(existing, state)
                    && !(state.is(Blocks.POTTED_POPPY) && existing.is(Blocks.FLOWER_POT));
        }

    }

    public static BuildTarget targetFor(BuildingInstance building, BuildingType.BuildStep step) {
        BlockPos pos = worldPos(building, step.x(), step.y(), step.z());
        BlockState state = step.state();
        if (step.door() && state.getBlock() instanceof DoorBlock door) {
            state = door.defaultBlockState()
                    .setValue(DoorBlock.FACING, doorFacing(building.facing))
                    .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                    .setValue(DoorBlock.HINGE, net.minecraft.world.level.block.state.properties.DoorHingeSide.LEFT)
                    .setValue(DoorBlock.OPEN, false)
                    .setValue(DoorBlock.POWERED, false);
        } else if (state.getBlock() instanceof BedBlock bed) {
            Direction head = bedHeadDirection(building, step);
            state = bed.defaultBlockState()
                    .setValue(BedBlock.FACING, head)
                    .setValue(BedBlock.PART, BedPart.FOOT);
        } else if (state.getBlock() instanceof StairBlock stairs) {
            BuildingType type = building.type();
            int level = blueprintLevel(building);
            Direction local = localStairOutward(type, level, step.x(), step.y(), step.z());
            Half half = localStairHalf(type, level, step.x(), step.y(), step.z());
            // Soffit / eave stairs face inward under the overhang; roof slopes face open air.
            Direction facingDir = half == Half.TOP ? local.getOpposite() : local;
            state = stairs.defaultBlockState()
                    .setValue(StairBlock.FACING, rotateLocal(facingDir, building.facing))
                    .setValue(StairBlock.HALF, half);
        } else if (state.getBlock() instanceof net.minecraft.world.level.block.TrapDoorBlock trap) {
            Direction outward = rotateLocal(com.civitas.util.StairFacing.localOutward(
                    building.type(), step.x(), step.y(), step.z()), building.facing);
            state = trap.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.TrapDoorBlock.FACING, outward)
                    .setValue(net.minecraft.world.level.block.TrapDoorBlock.OPEN, false)
                    .setValue(net.minecraft.world.level.block.TrapDoorBlock.HALF, Half.BOTTOM)
                    .setValue(net.minecraft.world.level.block.TrapDoorBlock.POWERED, false)
                    .setValue(net.minecraft.world.level.block.TrapDoorBlock.WATERLOGGED, false);
        } else if (state.getBlock() instanceof FenceGateBlock gate) {
            state = gate.defaultBlockState()
                    .setValue(FenceGateBlock.FACING, doorFacing(building.facing))
                    .setValue(FenceGateBlock.OPEN, false)
                    .setValue(FenceGateBlock.POWERED, false)
                    .setValue(FenceGateBlock.IN_WALL, false);
        } else if (state.getBlock() instanceof FurnaceBlock furnace) {
            state = furnace.defaultBlockState()
                    .setValue(FurnaceBlock.FACING, doorFacing(building.facing).getOpposite());
        } else if (state.getBlock() instanceof SmokerBlock smoker) {
            state = smoker.defaultBlockState()
                    .setValue(SmokerBlock.FACING, doorFacing(building.facing).getOpposite());
        } else if (state.getBlock() instanceof StonecutterBlock cutter) {
            state = cutter.defaultBlockState()
                    .setValue(StonecutterBlock.FACING, doorFacing(building.facing).getOpposite());
        } else if (state.getBlock() instanceof GrindstoneBlock grindstone) {
            state = grindstone.defaultBlockState()
                    .setValue(GrindstoneBlock.FACING, doorFacing(building.facing).getOpposite())
                    .setValue(GrindstoneBlock.FACE, net.minecraft.world.level.block.state.properties.AttachFace.FLOOR);
        } else if (state.getBlock() instanceof LecternBlock lectern) {
            state = lectern.defaultBlockState()
                    .setValue(LecternBlock.FACING, doorFacing(building.facing).getOpposite())
                    .setValue(LecternBlock.HAS_BOOK, false)
                    .setValue(LecternBlock.POWERED, false);
        } else if (state.getBlock() instanceof com.civitas.block.StationBlock station) {
            state = station.defaultBlockState()
                    .setValue(com.civitas.block.StationBlock.FACING, doorFacing(building.facing).getOpposite());
        } else if (state.getBlock() instanceof LoomBlock loom) {
            state = loom.defaultBlockState()
                    .setValue(LoomBlock.FACING, doorFacing(building.facing).getOpposite());
        } else if (state.getBlock() instanceof AnvilBlock anvil) {
            state = anvil.defaultBlockState()
                    .setValue(AnvilBlock.FACING, doorFacing(building.facing).getOpposite());
        } else if (state.getBlock() instanceof LadderBlock ladder) {
            // Face into the room so the ladder attaches to the back wall behind it.
            state = ladder.defaultBlockState()
                    .setValue(LadderBlock.FACING, doorFacing(building.facing))
                    .setValue(LadderBlock.WATERLOGGED, false);
        } else if (state.getBlock() instanceof net.minecraft.world.level.block.LeavesBlock leaves) {
            // Blueprint foliage is an intentional construction material, not a
            // decaying natural canopy. Keep it persistent so later leaf-ticks
            // cannot erase a completed blueprint cell and drop apples/leaves.
            state = leaves.defaultBlockState().setValue(
                    net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true);
        } else if (state.getBlock() instanceof ChestBlock chest) {
            state = chest.defaultBlockState()
                    .setValue(ChestBlock.FACING, doorFacing(building.facing).getOpposite())
                    .setValue(ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.SINGLE)
                    .setValue(ChestBlock.WATERLOGGED, false);
        } else if (state.getBlock() instanceof BellBlock bell) {
            state = bell.defaultBlockState()
                    .setValue(BellBlock.FACING, doorFacing(building.facing).getOpposite())
                    .setValue(BellBlock.ATTACHMENT, net.minecraft.world.level.block.state.properties.BellAttachType.FLOOR)
                    .setValue(BellBlock.POWERED, false);
        } else if (state.getBlock() instanceof net.minecraft.world.level.block.LanternBlock) {
            BlockState below = blueprintState(building, step.x(), step.y() - 1, step.z());
            BlockState above = blueprintState(building, step.x(), step.y() + 1, step.z());
            boolean hanging = (below == null || below.isAir()) && above != null && !above.isAir();
            state = state.setValue(net.minecraft.world.level.block.LanternBlock.HANGING, hanging);
        }
        return new BuildTarget(pos, state, step.requiredItem(), step.door());
    }

    public static BuildTarget currentBuildTarget(BuildingInstance building) {
        if (!building.buildTasks.isEmpty() && building.type() != null) {
            return com.civitas.city.ConstructionManager.currentTarget(building);
        }
        BuildingType type = building.type();
        if (type == null) {
            return null;
        }
        if (building.status == BuildingStatus.UPGRADING) {
            List<BuildTarget> plan = upgradePlan(building, building.upgradeTarget);
            if (building.upgradePlaced < 0 || building.upgradePlaced >= plan.size()) {
                return null;
            }
            return plan.get(building.upgradePlaced);
        }
        List<BuildingType.BuildStep> steps = type.buildSteps(building.level);
        if (building.placedSteps < 0 || building.placedSteps >= steps.size()) {
            return null;
        }
        return targetFor(building, steps.get(building.placedSteps));
    }

    public static int totalSteps(BuildingInstance building) {
        if (building.status == BuildingStatus.UPGRADING) {
            return upgradePlan(building, building.upgradeTarget).size();
        }
        BuildingType type = building.type();
        return type == null ? 0 : type.buildSteps(building.level).size();
    }

    public static int placedSteps(BuildingInstance building) {
        return building.status == BuildingStatus.UPGRADING ? building.upgradePlaced : building.placedSteps;
    }

    public enum Placement { BLOCKED, EXISTING, EXISTING_LAST, PLACED, PLACED_LAST;
        public boolean consumed() { return this == PLACED || this == PLACED_LAST; }
        public boolean finished() { return this == EXISTING_LAST || this == PLACED_LAST; }
    }

    /** Charge only for a new block verified in the world. */
    public static Placement placeTarget(ServerLevel level, BuildingInstance building, BuildTarget target) {
        BlockPos pos = target.pos();
        BlockState existing = level.getBlockState(pos);
        boolean same = equivalent(existing, target.state());
        if (!same) {
            if (target.obstructedBy(existing) && !isUpgradeReplaceable(building, pos, existing, target.state())) {
                return Placement.BLOCKED;
            }
            if (target.state().is(Blocks.POTTED_POPPY)) {
                // A second worker or player may have changed the pot during transport.
                if (!target.forExisting(existing).itemId().equals(target.itemId())) return Placement.BLOCKED;
                if (!existing.is(Blocks.FLOWER_POT)) {
                    BlockState pot = Blocks.FLOWER_POT.defaultBlockState();
                    if (level.isEmptyBlock(pos.below()) || !pot.canSurvive(level, pos)
                            || !level.setBlockAndUpdate(pos, pot)
                            || !level.getBlockState(pos).is(Blocks.FLOWER_POT)) return Placement.BLOCKED;
                    return Placement.PLACED;
                }
            }
            applyPlacedTarget(level, target);
            if (!equivalent(level.getBlockState(pos), target.state())) {
                return Placement.BLOCKED;
            }
        }
        boolean finished;
        if (!building.buildTasks.isEmpty()) {
            finished = com.civitas.city.ConstructionManager.completeAt(level, building, pos);
        } else if (building.status == BuildingStatus.UPGRADING) {
            finished = ++building.upgradePlaced >= upgradePlan(building, building.upgradeTarget).size();
        } else {
            finished = ++building.placedSteps >= totalSteps(building);
        }
        if (finished) {
            finish(level, building);
            return same ? Placement.EXISTING_LAST : Placement.PLACED_LAST;
        }
        return same ? Placement.EXISTING : Placement.PLACED;
    }

    /**
     * Places a specifically claimed step and advances placedSteps only over
     * the contiguous built prefix. Two crew workers may finish independent
     * steps out of order without skipping an earlier cell or settling twice.
     */
    public static Placement placeTargetAt(ServerLevel level, BuildingInstance building,
                                          int stepIndex, BuildTarget target) {
        if (level == null || building == null || target == null || stepIndex < 0) {
            return Placement.BLOCKED;
        }
        if (building.status == BuildingStatus.COMPLETE) {
            return Placement.EXISTING;
        }
        if (!building.buildTasks.isEmpty() || building.status == BuildingStatus.UPGRADING) {
            return placeTarget(level, building, target);
        }
        BuildingType type = building.type();
        if (type == null) {
            return Placement.BLOCKED;
        }
        List<BuildingType.BuildStep> steps = type.buildSteps(building.level);
        if (stepIndex >= steps.size()) {
            return Placement.BLOCKED;
        }
        BuildTarget expected = targetFor(building, steps.get(stepIndex));
        if (expected == null || !expected.pos().equals(target.pos())) {
            return Placement.BLOCKED;
        }
        BlockPos pos = target.pos();
        BlockState existing = level.getBlockState(pos);
        boolean same = equivalent(existing, target.state());
        boolean placed = false;
        if (!same) {
            if (target.obstructedBy(existing) && !isUpgradeReplaceable(building, pos, existing, target.state())) {
                return Placement.BLOCKED;
            }
            if (target.state().is(Blocks.POTTED_POPPY)) {
                if (!target.forExisting(existing).itemId().equals(target.itemId())) {
                    return Placement.BLOCKED;
                }
                if (!existing.is(Blocks.FLOWER_POT)) {
                    BlockState pot = Blocks.FLOWER_POT.defaultBlockState();
                    if (level.isEmptyBlock(pos.below()) || !pot.canSurvive(level, pos)
                            || !level.setBlockAndUpdate(pos, pot)
                            || !level.getBlockState(pos).is(Blocks.FLOWER_POT)) {
                        return Placement.BLOCKED;
                    }
                    return Placement.PLACED;
                }
            }
            applyPlacedTarget(level, target);
            if (!equivalent(level.getBlockState(pos), target.state())) {
                return Placement.BLOCKED;
            }
            placed = true;
        }
        boolean finished = advanceBuiltPrefix(level, building, steps);
        if (finished) {
            return placed ? Placement.PLACED_LAST : Placement.EXISTING_LAST;
        }
        return placed ? Placement.PLACED : Placement.EXISTING;
    }

    /** Reconciles a construction prefix after an interrupted/out-of-order crew run. */
    public static boolean reconcileBuiltPrefix(ServerLevel level, BuildingInstance building) {
        if (level == null || building == null || building.status != BuildingStatus.CONSTRUCTION
                || !building.buildTasks.isEmpty() || building.type() == null) {
            return false;
        }
        List<BuildingType.BuildStep> steps = building.type().buildSteps(building.level);
        return advanceBuiltPrefix(level, building, steps);
    }

    private static boolean advanceBuiltPrefix(ServerLevel level, BuildingInstance building,
                                              List<BuildingType.BuildStep> steps) {
        if (building.hallRecheckFrom >= 0) {
            // Only the newly exposed tail can differ. Existing cells are
            // credited by the normal idempotent scan, without a second bill.
            building.placedSteps = Math.min(building.placedSteps, building.hallRecheckFrom);
            building.hallRecheckFrom = -1;
        }
        while (building.placedSteps >= 0 && building.placedSteps < steps.size()) {
            BuildTarget next = targetFor(building, steps.get(building.placedSteps));
            if (next == null || !equivalent(level.getBlockState(next.pos()), next.state())) {
                break;
            }
            building.placedSteps++;
        }
        if (building.placedSteps >= steps.size()) {
            finish(level, building);
            return true;
        }
        return false;
    }

    public static boolean flatEnough(ServerLevel level, BuildingType type, int originX, int originY, int originZ,
                                     int facing, int tolerance) {
        return surfaceFits(level, type, originX, originY, originZ, facing, tolerance);
    }

    // With no proposed Y this costs only a few columns and retains every pad
    // that can pass the exact same dry surface and span tests after resolution.
    static boolean surfaceFits(ServerLevel level, BuildingType type, int originX, Integer floor, int originZ,
                               int facing, int tolerance) {
        int originY = floor == null ? 64 : floor;
        int[] size = type.rotateSize(facing);
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        // Sample a grid across the footprint, not only the corners.
        for (int sx = 0; sx < size[0]; sx += Math.max(1, size[0] / 2)) {
            for (int sz = 0; sz < size[1]; sz += Math.max(1, size[1] / 2)) {
                int x = originX + sx;
                int z = originZ + sz;
                if (!level.hasChunkAt(new BlockPos(x, originY, z))) {
                    return false;
                }
                int y = surfaceY(level, x, z);
                min = Math.min(min, y);
                max = Math.max(max, y);
                if (floor != null && Math.abs(y - (originY + 1)) > tolerance + 1) {
                    return false;
                }
                BlockState ground = level.getBlockState(new BlockPos(x, y - 1, z));
                if (ground.isAir() || !ground.getFluidState().isEmpty() || ground.is(Blocks.LAVA)
                        || ground.is(Blocks.WATER)) {
                    return false;
                }
            }
        }
        // Always include far corner.
        int x = originX + size[0] - 1;
        int z = originZ + size[1] - 1;
        if (level.hasChunkAt(new BlockPos(x, originY, z))) {
            int y = surfaceY(level, x, z);
            min = Math.min(min, y);
            max = Math.max(max, y);
            if (floor != null && Math.abs(y - (originY + 1)) > tolerance + 1) {
                return false;
            }
        }
        return max - min <= tolerance;
    }

    /**
     * Flatten a small pad under a proposed building (plus one-block porch margin)
     * so outer-ring sites on gentle slopes become usable without regrading the whole town.
     */
    /**
     * Local pad only. Returns {@code -1} when the footprint is water or the
     * slope is steeper than two blocks, and leaves that ground alone.
     * The outer ring steps at most one block so the edge is not a cliff cut.
     */
    /** True when the footprint is loaded, dry, and no steeper than two blocks. */
    public static boolean padAcceptable(ServerLevel level, BuildingType type,
                                        int originX, int originZ, int facing) {
        int[] size = type.rotateSize(facing);
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int x = originX; x < originX + size[0]; x++) {
            for (int z = originZ; z < originZ + size[1]; z++) {
                BlockPos probe = new BlockPos(x, 64, z);
                if (!level.hasChunkAt(probe)) {
                    return false;
                }
                int motion = surfaceY(level, x, z);
                min = Math.min(min, motion);
                max = Math.max(max, motion);
                if (columnTouchesWater(level, x, z, motion)) {
                    return false;
                }
            }
        }
        // Four blocks across the whole footprint is a slope we can grade locally.
        // Steeper than that is a cliff or a ravine, and the site is refused.
        return max - min <= 4;
    }

    // Farm crews do the earthwork block by block. Limit both cuts and fills to
    // two terrain tolerances (at most four blocks) around a single level field.
    public static final int MAX_FARM_GRADE = 4;
    static int farmFloor(ServerLevel level, BuildingType type, int x, int z, int facing,
                         java.util.Map<Long, Integer> heights) {
        int[] size = type.rotateSize(facing);
        int tolerance = Math.clamp(CivitasData.rules().flatnessTolerance(), 0, MAX_FARM_GRADE / 2) * 2;
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        int[] samples = new int[size[0] * size[1]];
        int index = 0;
        for (int dx = 0; dx < size[0]; dx++) {
            for (int dz = 0; dz < size[1]; dz++) {
                int px = x + dx, pz = z + dz;
                long column = net.minecraft.world.level.ChunkPos.asLong(px, pz);
                Integer y = heights.get(column);
                if (y == null) {
                    if (!level.hasChunk(px >> 4, pz >> 4)) return Integer.MIN_VALUE;
                    y = terrainTop(level, px, pz);
                    BlockPos ground = new BlockPos(px, y, pz);
                    // terrainTop skips replaceable cover, including water over the seabed.
                    if (!level.getFluidState(ground).isEmpty() || !level.getFluidState(ground.above()).isEmpty()
                            || level.getBlockState(ground).hasBlockEntity()) y = Integer.MIN_VALUE;
                    heights.put(column, y);
                }
                if (y == Integer.MIN_VALUE) return Integer.MIN_VALUE;
                lo = Math.min(lo, y);
                hi = Math.max(hi, y);
                if (hi - lo > tolerance * 2) return Integer.MIN_VALUE;
                samples[index++] = y;
            }
        }
        java.util.Arrays.sort(samples);
        int floor = Math.clamp(samples[samples.length / 2], hi - tolerance, lo + tolerance);
        for (int px = x; px < x + size[0]; px++) {
            for (int pz = z; pz < z + size[1]; pz++) {
                int top = heights.get(net.minecraft.world.level.ChunkPos.asLong(px, pz));
                for (int y = Math.min(top, floor); y < floor + type.sizeY(); y++) {
                    var state = level.getBlockState(new BlockPos(px, y, pz));
                    if (state.hasBlockEntity() || !state.getFluidState().isEmpty()
                            || com.civitas.ai.mc.build.McBuildModule.playerLocked(level, px, y, pz)
                            || !isSoil(state) && !isCover(state)
                                && !state.is(Blocks.GRAVEL) && !state.is(Blocks.SAND)
                                && !state.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD)
                                && !state.is(net.minecraft.tags.BlockTags.LOGS)
                                && !state.is(net.minecraft.tags.BlockTags.LEAVES)) return Integer.MIN_VALUE;
                }
            }
        }
        return floor;
    }

    public static boolean gradeable(ServerLevel level, BuildingType type, int originX, int originZ, int facing) {
        int[] size = type.rotateSize(facing);
        if (BuildingType.isKind(type.id(), "farm"))
            return farmFloor(level, type, originX, originZ, facing, new java.util.HashMap<>()) != Integer.MIN_VALUE;
        return terrainSpan(level, originX, originZ, originX + size[0] - 1, originZ + size[1] - 1) <= 4;
    }

    public static int gradeBuildingPad(ServerLevel level, BuildingType type,
                                       int originX, int originY, int originZ, int facing) {
        if (type == null) {
            return -1;
        }
        int[] size = type.rotateSize(facing);
        // A farm crew clears and fills the field through Survey, with real drops
        // and inventory. Do not create a grass pad over the irrigation channels.
        if (BuildingType.isKind(type.id(), "farm")) {
            return originY == farmFloor(level, type, originX, originZ, facing, new java.util.HashMap<>()) ? 0 : -1;
        }
        int span = terrainSpan(level, originX, originZ, originX + size[0] - 1, originZ + size[1] - 1);
        if (span > 4) {
            com.civitas.Civitas.LOGGER.warn("Refuse grade of {} at {},{} — slope {} blocks",
                    type.id(), originX, originZ, span);
            return -1;
        }
        int floor = medianTerrain(level, originX, originZ, originX + size[0] - 1, originZ + size[1] - 1);
        if (Math.abs(floor - originY) > 4) {
            com.civitas.Civitas.LOGGER.warn("Refuse grade of {} — floor {} is {} above the ground {}",
                    type.id(), originY, originY - floor, floor);
            floor = originY > floor ? floor + 4 : floor - 4;
        }
        int budget = Math.max(16, size[0] * size[1] * 2);
        int changed = 0;
        for (int x = originX; x < originX + size[0]; x++) {
            for (int z = originZ; z < originZ + size[1]; z++) {
                if (!level.hasChunkAt(new BlockPos(x, floor, z))) {
                    continue;
                }
                int natural = terrainTop(level, x, z);
                int delta = floor - natural;
                if (Math.abs(delta) > 4) {
                    com.civitas.Civitas.LOGGER.warn("Skip column {},{} — would move ground by {}", x, z, delta);
                    continue;
                }
                BlockState top = level.getBlockState(new BlockPos(x, natural, z));
                if (delta == 0 && (isSoil(top) || top.getBlock() == Blocks.GRASS_BLOCK)) {
                    continue;
                }
                if (changed >= budget) {
                    com.civitas.Civitas.LOGGER.warn("Stop grade of {} — volume cap {}", type.id(), budget);
                    return changed;
                }
                if (delta > 0) {
                    for (int y = natural + 1; y <= floor && changed < budget; y++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        BlockState existing = level.getBlockState(pos);
                        if (!existing.isAir() && !existing.canBeReplaced() && !isCover(existing)) {
                            break;
                        }
                        level.setBlock(pos, y == floor ? Blocks.GRASS_BLOCK.defaultBlockState()
                                : Blocks.DIRT.defaultBlockState(), 2);
                        changed++;
                    }
                } else if (delta < 0) {
                    for (int y = natural; y > floor && changed < budget; y--) {
                        BlockPos pos = new BlockPos(x, y, z);
                        BlockState existing = level.getBlockState(pos);
                        if (!isSoil(existing) && !isCover(existing)) {
                            break;
                        }
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                        changed++;
                    }
                }
            }
        }
        return changed;
    }

    /** Surface water only. A dirt pad over a buried shore is still buildable. */
    private static boolean columnTouchesWater(ServerLevel level, int x, int z, int surface) {
        BlockState at = level.getBlockState(new BlockPos(x, surface, z));
        BlockState ground = level.getBlockState(new BlockPos(x, surface - 1, z));
        return !at.getFluidState().isEmpty() || !ground.getFluidState().isEmpty();
    }

    private static int flattenColumn(ServerLevel level, int x, int z, int standY) {
        int natural = surfaceY(level, x, z);
        if (columnTouchesWater(level, x, z, natural)) {
            return 0;
        }
        int changed = 0;
        int clearTop = Math.max(natural, standY) + 8;
        for (int y = standY; y <= clearTop; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState existing = level.getBlockState(pos);
            if (existing.isAir()
                    || existing.is(Blocks.BARREL) || existing.is(Blocks.CHEST)
                    || existing.getBlock() instanceof DoorBlock
                    || existing.getBlock() instanceof BedBlock) {
                continue;
            }
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            changed++;
        }
        int ground = standY - 1;
        BlockPos top = new BlockPos(x, ground, z);
        BlockState topState = level.getBlockState(top);
        if (topState.isAir() || topState.canBeReplaced() || isSoftTerrain(topState)) {
            if (!topState.is(Blocks.GRASS_BLOCK)) {
                level.setBlock(top, Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                changed++;
            }
            // Fill only a hole under the new grass. Leave intact dirt and stone alone
            // so the cut face is a grass top, not a bare dirt trench.
            for (int y = ground - 1; y >= ground - 4; y--) {
                BlockPos pos = new BlockPos(x, y, z);
                BlockState existing = level.getBlockState(pos);
                if (!existing.isAir() && existing.getFluidState().isEmpty()) {
                    break;
                }
                level.setBlock(pos, y == ground - 4 ? Blocks.STONE.defaultBlockState()
                        : Blocks.DIRT.defaultBlockState(), 2);
                changed++;
            }
        }
        return changed;
    }

    /**
     * Put back the grass layer on bare columns around each building. Roads and
     * the plaza are paved afterwards, so they inherit the same surface Y.
     */
    private static void healAroundBuildings(ServerLevel level, Town town) {
        for (BuildingInstance building : town.buildings.values()) {
            BuildingType type = building.type();
            if (type == null) {
                continue;
            }
            int[] size = type.rotateSize(building.facing);
            for (int x = building.originX - 8; x <= building.originX + size[0] + 7; x++) {
                for (int z = building.originZ - 8; z <= building.originZ + size[1] + 7; z++) {
                    if (!level.hasChunkAt(new BlockPos(x, building.originY, z))) {
                        continue;
                    }
                    if (containsWorldPosAny(town, new BlockPos(x, building.originY + 1, z))) {
                        continue;
                    }
                    raiseBareColumn(level, x, z);
                }
            }
        }
    }

    /** Fill a shaved column up to {@link #surfaceBlockY} and finish it with grass. */
    private static void raiseBareColumn(ServerLevel level, int x, int z) {
        int here = groundY(level, x, z);
        int target = surfaceBlockY(level, x, z);
        if (target <= here || columnTouchesWater(level, x, z, surfaceY(level, x, z))) {
            return;
        }
        for (int y = here + 1; y <= target; y++) {
            BlockState state = level.getBlockState(new BlockPos(x, y, z));
            if (state.getBlock() instanceof DoorBlock
                    || state.getBlock() instanceof BedBlock || state.is(Blocks.CHEST) || state.is(Blocks.BARREL)) {
                return;
            }
            if (!state.isAir() && !state.canBeReplaced() && state.blocksMotion()
                    && !isSoftTerrain(state) && !isBareSurface(state)) {
                return;
            }
        }
        for (int y = here + 1; y < target; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.canBeReplaced() || isSoftTerrain(state)) {
                level.setBlock(pos, Blocks.DIRT.defaultBlockState(), 2);
            }
        }
        BlockPos cap = new BlockPos(x, target, z);
        BlockState capState = level.getBlockState(cap);
        if (capState.isAir() || capState.canBeReplaced() || isSoftTerrain(capState) || isBareSurface(capState)) {
            level.setBlock(cap, Blocks.GRASS_BLOCK.defaultBlockState(), 2);
        }
        BlockPos plant = cap.above();
        BlockState cover = level.getBlockState(plant);
        if (cover.is(Blocks.SHORT_GRASS) || cover.is(Blocks.TALL_GRASS) || cover.is(Blocks.FERN)
                || cover.is(Blocks.DEAD_BUSH)) {
            level.setBlock(plant, Blocks.AIR.defaultBlockState(), 2);
        }
    }

    /** The surface block has to exist before a post, tree, or bench stands on it. */
    private static void ensureGroundBlock(ServerLevel level, int x, int z, int groundY) {
        BlockPos ground = new BlockPos(x, groundY, z);
        BlockState top = level.getBlockState(ground);
        if (!top.getFluidState().isEmpty()
                || top.getBlock() instanceof DoorBlock || top.getBlock() instanceof BedBlock
                || top.is(Blocks.CHEST) || top.is(Blocks.BARREL)) {
            return;
        }
        if (top.blocksMotion() && !top.canBeReplaced()) {
            return;
        }
        BlockPos under = ground.below();
        BlockState support = level.getBlockState(under);
        if (support.isAir() || support.canBeReplaced()) {
            level.setBlock(under, Blocks.DIRT.defaultBlockState(), 2);
        }
        level.setBlock(ground, Blocks.GRASS_BLOCK.defaultBlockState(), 2);
    }

    /** Turn a bare dirt top back into grass without lowering the column. */
    private static int capGrass(ServerLevel level, int x, int z, int ground) {
        BlockPos top = new BlockPos(x, ground, z);
        BlockState state = level.getBlockState(top);
        if (state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.ROOTED_DIRT)) {
            level.setBlock(top, Blocks.GRASS_BLOCK.defaultBlockState(), 2);
            return 1;
        }
        return 0;
    }

    private static boolean isSoftTerrain(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.ROOTED_DIRT) || state.is(Blocks.PODZOL) || state.is(Blocks.SAND)
                || state.is(Blocks.DIRT_PATH) || state.is(Blocks.GRAVEL) || state.is(Blocks.SHORT_GRASS)
                || state.is(Blocks.TALL_GRASS) || state.is(Blocks.FERN);
    }

    /** Foot block of a free bed inside a completed building, or null. */
    public static BlockPos findLectern(ServerLevel level, BuildingInstance building) {
        BuildingType type = building.type();
        if (type == null) {
            return null;
        }
        int[] size = type.rotateSize(building.facing);
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < size[1]; z++) {
                for (int x = 0; x < size[0]; x++) {
                    BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    if (level.getBlockState(pos).getBlock() instanceof LecternBlock
                            || level.getBlockState(pos).getBlock() instanceof com.civitas.block.StationBlock) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    public static BlockPos findFreeBed(ServerLevel level, BuildingInstance building) {
        return findFreeBed(level, building, pos -> false);
    }

    public static BlockPos findFreeBed(ServerLevel level, BuildingInstance building,
                                         java.util.function.Predicate<BlockPos> excluded) {
        BuildingType type = building.type();
        if (type == null) {
            return null;
        }
        int[] size = type.rotateSize(building.facing);
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < size[1]; z++) {
                for (int x = 0; x < size[0]; x++) {
                    BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (!(state.getBlock() instanceof BedBlock)
                            || state.getValue(BedBlock.PART) != BedPart.FOOT) {
                        continue;
                    }
                    Direction head = state.getValue(BedBlock.FACING);
                    BlockPos headPos = pos.relative(head);
                    boolean occupied = !level.getEntitiesOfClass(
                            com.civitas.entity.CitizenEntity.class,
                            new net.minecraft.world.phys.AABB(pos).inflate(1.0D),
                            entity -> entity.isSleeping()
                                    && entity.getSleepingPos().isPresent()
                                    && (entity.getSleepingPos().get().equals(pos)
                                    || entity.getSleepingPos().get().equals(headPos))).isEmpty();
                    if (!occupied && !excluded.test(pos)) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    public static boolean overlaps(Town town, BuildingType type, int originX, int originY, int originZ,
                                   int facing, int padding, UUID ignoredProposal) {
        int[] size = type.rotateSize(facing);
        int minX = originX - padding;
        int maxX = originX + size[0] - 1 + padding;
        int minZ = originZ - padding;
        int maxZ = originZ + size[1] - 1 + padding;
        int minY = originY - 2;
        int maxY = originY + type.sizeY() + 1;
        for (BuildingInstance building : town.buildings.values()) {
            BuildingType other = building.type();
            if (other == null) {
                continue;
            }
            int[] otherSize = other.rotateSize(building.facing);
            int ox2 = building.originX + otherSize[0] - 1;
            int oz2 = building.originZ + otherSize[1] - 1;
            int oy2 = building.originY + other.sizeY() - 1;
            if (maxX >= building.originX - 1 && minX <= ox2 + 1
                    && maxZ >= building.originZ - 1 && minZ <= oz2 + 1
                    && maxY >= building.originY && minY <= oy2) {
                return true;
            }
        }
        for (Proposal proposal : town.proposals.values()) {
            if (ignoredProposal != null && proposal.id.equals(ignoredProposal)) {
                continue;
            }
            BuildingType other = proposal.type();
            if (other == null) {
                continue;
            }
            int[] otherSize = other.rotateSize(proposal.facing);
            int ox2 = proposal.originX + otherSize[0] - 1;
            int oz2 = proposal.originZ + otherSize[1] - 1;
            if (maxX >= proposal.originX - 1 && minX <= ox2 + 1
                    && maxZ >= proposal.originZ - 1 && minZ <= oz2 + 1) {
                return true;
            }
        }
        return false;
    }

    public static boolean insideTerritory(Town town, BuildingType type, int originX, int originZ, int facing) {
        int[] size = type.rotateSize(facing);
        int[][] corners = {{0, 0}, {size[0] - 1, 0}, {0, size[1] - 1}, {size[0] - 1, size[1] - 1}};
        double radius = town.radius;
        for (int[] corner : corners) {
            double dx = town.center.getX() - (originX + corner[0]);
            double dz = town.center.getZ() - (originZ + corner[1]);
            if (dx * dx + dz * dz > radius * radius) {
                return false;
            }
        }
        return true;
    }

    public static boolean siteUsable(ServerLevel level, Town town, BuildingType type,
                                     int originX, int originY, int originZ, int facing) {
        if (!insideTerritory(town, type, originX, originZ, facing)) {
            return false;
        }
        if (BuildingType.isKind(type.id(), "farm")
                ? originY != farmFloor(level, type, originX, originZ, facing, new java.util.HashMap<>())
                : !flatEnough(level, type, originX, originY, originZ, facing, CivitasData.rules().flatnessTolerance())) {
            return false;
        }
        return siteClear(town, type, originX, originY, originZ, facing);
    }

    static boolean siteClear(Town town, BuildingType type, int originX, int originY, int originZ, int facing) {
        int padding = CivitasData.rules().minDistanceBetweenBuildings();
        // Farm leveling searches nearby trunks. Keep that search outside every
        // existing building so a new field cannot be sited against a house wall.
        if (BuildingType.isKind(type.id(), "farm")) {
            padding = Math.max(padding, 6);
        }
        if (overlaps(town, type, originX, originY, originZ, facing, padding, null)) {
            return false;
        }
        if (doorBlocked(town, type, originX, originY, originZ, facing)) {
            return false;
        }
        double minDistance = CivitasData.rules().minDistanceFromHall();
        double dx = originX + type.rotateSize(facing)[0] / 2.0 - town.center.getX();
        double dz = originZ + type.rotateSize(facing)[1] / 2.0 - town.center.getZ();
        return dx * dx + dz * dz >= minDistance * minDistance;
    }


    public static void applyPlacedTarget(ServerLevel level, BuildTarget target) {
        BlockPos pos = target.pos();
        if (target.state().getBlock() instanceof BedBlock && target.state().getValue(BedBlock.PART) == BedPart.FOOT) {
            BlockPos head = pos.relative(target.state().getValue(BedBlock.FACING));
            if (!level.isLoaded(head) || !level.getBlockState(head).canBeReplaced()
                    || !level.getFluidState(head).isEmpty()) return;
        }
        // Farm irrigation water can flow into the next farmland cell before the
        // builder places it. Seat a dirt cushion, then till, so flowing water
        // cannot reclaim the cell and leave construction parked on 结算未扣料.
        if (target.state().is(Blocks.FARMLAND)) {
            BlockPos soil = pos.below();
            if (level.getBlockState(soil).canBeReplaced() || !level.getFluidState(soil).isEmpty()) {
                level.setBlock(soil, Blocks.DIRT.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
            }
            if (!level.getFluidState(pos).isEmpty() || level.getBlockState(pos).canBeReplaced()) {
                level.setBlock(pos, Blocks.DIRT.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
            }
            level.setBlock(pos, Blocks.FARMLAND.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_ALL);
            return;
        }
        level.setBlock(pos, target.state(), net.minecraft.world.level.block.Block.UPDATE_ALL);
        if (target.doorLower() && target.state().getBlock() instanceof DoorBlock) {
            BlockState upper = target.state()
                    .setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER)
                    .setValue(DoorBlock.OPEN, false)
                    .setValue(DoorBlock.POWERED, false);
            level.setBlock(pos.above(), upper, net.minecraft.world.level.block.Block.UPDATE_ALL);
        }
        if (target.state().getBlock() instanceof BedBlock
                && target.state().getValue(BedBlock.PART) == BedPart.FOOT) {
            Direction head = target.state().getValue(BedBlock.FACING);
            level.setBlock(pos.relative(head), target.state().setValue(BedBlock.PART, BedPart.HEAD),
                    net.minecraft.world.level.block.Block.UPDATE_ALL);
        }
        refreshConnections(level, pos);
    }

    /**
     * Panes, fences, walls and stairs keep a default unconnected shape when placed.
     * Neighbor updates fix the older blocks, not the one just set, so refresh it
     * (and the blocks it touches) after the neighbors exist.
     */
    public static void refreshConnections(ServerLevel level, BlockPos pos) {
        connectOne(level, pos);
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            connectOne(level, pos.relative(direction));
        }
    }

    public static void refreshBuildingConnections(ServerLevel level, BuildingInstance building) {
        BuildingType type = building.type();
        if (type == null) {
            return;
        }
        int[] size = type.rotateSize(building.facing);
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = -1; z <= size[1]; z++) {
                for (int x = -1; x <= size[0]; x++) {
                    refreshConnections(level, new BlockPos(
                            building.originX + x, building.originY + y, building.originZ + z));
                }
            }
        }
    }

    private static void connectOne(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        net.minecraft.world.level.block.Block block = state.getBlock();
        if (!(block instanceof net.minecraft.world.level.block.CrossCollisionBlock)
                && !(block instanceof StairBlock)
                && !(block instanceof net.minecraft.world.level.block.WallBlock)) {
            return;
        }
        BlockState updated = net.minecraft.world.level.block.Block.updateFromNeighbourShapes(state, level, pos);
        if (!updated.equals(state)) {
            level.setBlock(pos, updated, net.minecraft.world.level.block.Block.UPDATE_CLIENTS
                    | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
        }
    }

    private static Direction bedHeadDirection(BuildingInstance building, BuildingType.BuildStep step) {
        BuildingType type = building.type();
        if (type == null) {
            return doorFacing(building.facing);
        }
        int x = step.x();
        int y = step.y();
        int z = step.z();
        // Prefer the open room (usually south of a north-wall bed) before sideways gaps,
        // so two beds never claim the same head block.
        int[] dx = {0, 0, 1, -1};
        int[] dz = {1, -1, 0, 0};
        Direction[] local = {Direction.SOUTH, Direction.NORTH, Direction.EAST, Direction.WEST};
        for (int i = 0; i < 4; i++) {
            if (type.stateAt(blueprintLevel(building), x + dx[i], y, z + dz[i]).isAir()) {
                // BuildingType.rotate maps south to east at facing 1 (counterclockwise).
                return rotateLocal(local[i], -building.facing);
            }
        }
        return doorFacing(building.facing);
    }

    private static Direction localStairOutward(BuildingType type, int level, int x, int y, int z) {
        return com.civitas.util.StairFacing.localOutward(type, level, x, y, z);
    }

    /**
     * Upside-down stairs for eaves/soffits (official building tip: invert stairs under
     * the overhang). Detected when a stair sits under another stair or a solid plate
     * at the perimeter.
     */
    private static Half localStairHalf(BuildingType type, int level, int x, int y, int z) {
        if (type == null) {
            return Half.BOTTOM;
        }
        BlockState above = type.stateAt(level, x, y + 1, z);
        if (above != null && above.getBlock() instanceof StairBlock) {
            return Half.TOP;
        }
        if (above != null && !above.isAir()) {
            boolean open = isAirLocal(type, level, x, y, z - 1) || isAirLocal(type, level, x, y, z + 1)
                    || isAirLocal(type, level, x - 1, y, z) || isAirLocal(type, level, x + 1, y, z);
            if (open) {
                return Half.TOP;
            }
        }
        return Half.BOTTOM;
    }

    private static boolean isAirLocal(BuildingType type, int level, int x, int y, int z) {
        BlockState state = type.stateAt(level, x, y, z);
        return state == null || state.isAir();
    }

    /** Level being built: the upgrade target while an upgrade is in progress. */
    private static int blueprintLevel(BuildingInstance building) {
        if (building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0) {
            BuildingType type = building.type();
            int cap = type == null ? building.upgradeTarget : type.maxLevel();
            return Math.max(1, Math.min(building.upgradeTarget, cap));
        }
        return Math.max(1, building.level);
    }

    private static BlockState blueprintState(BuildingInstance building, int x, int y, int z) {
        BuildingType type = building.type();
        if (type == null) {
            return Blocks.AIR.defaultBlockState();
        }
        return type.stateAt(blueprintLevel(building), x, y, z);
    }

    /** True if another building occupies the blocks immediately outside the door. */
    public static boolean doorBlocked(Town town, BuildingType type, int originX, int originY, int originZ, int facing) {
        if (type == null) {
            return false;
        }
        for (BuildingType.BuildStep step : type.buildSteps()) {
            if (!step.door()) {
                continue;
            }
            BuildingInstance temp = new BuildingInstance(java.util.UUID.randomUUID(), type.id(),
                    originX, originY, originZ, facing, BuildingStatus.COMPLETE);
            BlockPos door = worldPos(temp, step.x(), step.y(), step.z());
            Direction out = doorFacing(facing);
            for (int i = 1; i <= 3; i++) {
                BlockPos front = door.relative(out, i);
                for (BuildingInstance other : town.buildings.values()) {
                    if (containsWorldPos(other, front)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static boolean containsWorldPos(BuildingInstance building, BlockPos pos) {
        BuildingType type = building.type();
        if (type == null) {
            return false;
        }
        int[] size = type.rotateSize(building.facing);
        return pos.getX() >= building.originX && pos.getX() <= building.originX + size[0] - 1
                && pos.getZ() >= building.originZ && pos.getZ() <= building.originZ + size[1] - 1
                && pos.getY() >= building.originY && pos.getY() <= building.originY + type.sizeY() - 1;
    }

    /** Keep two blocks of open air outside each door so players and citizens can walk in. */
    public static void clearDoorPorch(ServerLevel level, BuildingInstance building) {
        BuildingType type = building.type();
        if (type == null) {
            return;
        }
        for (BuildingType.BuildStep step : type.buildSteps()) {
            if (!step.door()) {
                continue;
            }
            BlockPos door = worldPos(building, step.x(), step.y(), step.z());
            Direction out = doorFacing(building.facing);
            for (int i = 1; i <= 2; i++) {
                BlockPos front = door.relative(out, i);
                for (int dy = 0; dy <= 1; dy++) {
                    BlockPos pos = front.above(dy);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState existing = level.getBlockState(pos);
                    if (existing.is(Blocks.BARREL)
                            || existing.is(Blocks.CHEST)
                            || existing.getBlock() instanceof DoorBlock
                            || existing.getBlock() instanceof BedBlock) {
                        continue;
                    }
                    if (!existing.isAir()) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                    }
                }
                BlockPos ground = front.below();
                if (level.isLoaded(ground) && level.getBlockState(ground).isAir()) {
                    level.setBlock(ground, Blocks.DIRT_PATH.defaultBlockState(), 2);
                } else if (level.isLoaded(ground)
                        && (level.getBlockState(ground).is(Blocks.GRASS_BLOCK)
                        || level.getBlockState(ground).is(Blocks.DIRT))) {
                    level.setBlock(ground, Blocks.DIRT_PATH.defaultBlockState(), 2);
                }
                // Side flower for a touch of village color.
                if (i == 2) {
                    placePorchFlower(level, front, out);
                }
            }
        }
    }


    private static void placePorchFlower(ServerLevel level, BlockPos front, Direction out) {
        Direction side = out.getClockWise();
        BlockPos spot = front.relative(side);
        if (!level.isLoaded(spot)) {
            return;
        }
        BlockState ground = level.getBlockState(spot.below());
        BlockState air = level.getBlockState(spot);
        if (!(ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.DIRT) || ground.is(Blocks.DIRT_PATH))) {
            return;
        }
        if (!air.isAir()) {
            return;
        }
        int kind = Math.floorMod(spot.asLong(), 3);
        net.minecraft.world.level.block.Block flower = kind == 0 ? Blocks.POPPY
                : (kind == 1 ? Blocks.DANDELION : Blocks.OXEYE_DAISY);
        level.setBlock(spot, flower.defaultBlockState(), 2);
    }

    private static BlockPos roadAnchor(BuildingInstance building) {
        BlockPos door = firstDoor(building);
        if (SitePlots.hasLumberLane(building) || (door == null && building != null
                && building.type() != null && building.type().openPlot())) {
            return SitePlots.perimeterEntrance(building).relative(doorFacing(building.facing).getOpposite());
        }
        return door;
    }

    /** Straight one-block alley from the door to the main street. No gaps, no wander. */
    public static void paveRoadToCenter(ServerLevel level, Town town, BuildingInstance building) {
        BlockPos door = roadAnchor(building);
        if (door == null || town == null) {
            return;
        }
        Direction out = doorFacing(building.facing);
        int[] street = mainStreet(town);
        int x = door.getX() + out.getStepX();
        int z = door.getZ() + out.getStepZ();
        for (int step = 0; step < 24; step++) {
            pavePathCell(level, town, x, z, false);
            if (Math.abs(x - street[0]) + Math.abs(z - street[1]) <= 1) {
                break;
            }
            // Walk toward the street line, preferring the door's outward axis first.
            if (out.getStepX() != 0 && Integer.signum(street[0] - x) == out.getStepX()) {
                x += out.getStepX();
            } else if (out.getStepZ() != 0 && Integer.signum(street[1] - z) == out.getStepZ()) {
                z += out.getStepZ();
            } else if (x != street[0]) {
                x += Integer.signum(street[0] - x);
            } else if (z != street[1]) {
                z += Integer.signum(street[1] - z);
            } else {
                break;
            }
        }
    }

    /** Main street anchor: two blocks in front of the hall door, running across that facing. */
    public static int[] mainStreet(Town town) {
        BuildingInstance hall = town.townHall();
        BlockPos door = hall == null ? null : firstDoor(hall);
        if (door == null) {
            return new int[]{town.center.getX(), town.center.getZ() + 6};
        }
        Direction out = doorFacing(hall.facing);
        return new int[]{
                door.getX() + out.getStepX() * 2,
                door.getZ() + out.getStepZ() * 2
        };
    }

    public static BlockPos firstDoor(BuildingInstance building) {
        BuildingType type = building == null ? null : building.type();
        if (type == null) {
            return null;
        }
        return streetDoor(building, 1);
    }

    /** The +Z facade faces the road. A bedroom door can precede it in build order. */
    static BlockPos streetDoor(BuildingInstance building, int level) {
        BuildingType type = building.type();
        BuildingType.BuildStep street = null;
        for (BuildingType.BuildStep step : type.buildSteps(level)) {
            if (!step.door()) continue;
            if (street == null || step.z() > street.z()) street = step;
            if (type.blueprintVersion() < 27) break; // Saved roads and delivery anchors.
        }
        return street == null ? null : worldPos(building, street.x(), street.y(), street.z());
    }

    private static void placeStreetLamp(ServerLevel level, Town town, int x, int z, boolean eastWest) {
        int lx = x;
        int lz = z;
        BlockPos probe = new BlockPos(lx, town.center.getY(), lz);
        if (!level.hasChunkAt(probe) || containsWorldPosAny(town, probe)) {
            return;
        }
        int groundY = surfaceBlockY(level, lx, lz);
        ensureGroundBlock(level, lx, lz, groundY);
        int surface = groundY + 1;
        BlockPos ground = new BlockPos(lx, groundY, lz);
        BlockPos post = new BlockPos(lx, surface, lz);
        BlockPos lamp = post.above();
        BlockState below = level.getBlockState(ground);
        if (below.isAir() || !below.getFluidState().isEmpty()) {
            return;
        }
        if (!level.getBlockState(post).isAir() && !level.getBlockState(post).canBeReplaced()) {
            return;
        }
        if (!level.getBlockState(lamp).isAir() && !level.getBlockState(lamp).canBeReplaced()) {
            return;
        }
        level.setBlock(post, Blocks.OAK_FENCE.defaultBlockState(), 2);
        level.setBlock(lamp, Blocks.LANTERN.defaultBlockState(), 2);
        // Occasional wildflower at the lamp base for street color.
        if (Math.floorMod(lx * 31L + lz, 3) == 0) {
            Direction side = eastWest ? Direction.EAST : Direction.NORTH;
            BlockPos flower = post.relative(side);
            if ((level.getBlockState(flower).isAir() || level.getBlockState(flower).canBeReplaced())
                    && !containsWorldPosAny(town, flower)) {
                int kind = Math.floorMod(lx + lz, 3);
                net.minecraft.world.level.block.Block bloom = kind == 0 ? Blocks.POPPY
                        : (kind == 1 ? Blocks.DANDELION : Blocks.CORNFLOWER);
                level.setBlock(flower, bloom.defaultBlockState(), 2);
            }
        }
    }

    private static void pavePathCell(ServerLevel level, Town town, int x, int z, boolean mainStreet) {
        BlockPos probe = new BlockPos(x, town.center.getY(), z);
        if (!level.hasChunkAt(probe)) {
            return;
        }
        int groundY = surfaceBlockY(level, x, z);
        BlockPos ground = new BlockPos(x, groundY, z);
        BlockPos stand = ground.above();
        if (containsWorldPosAny(town, stand) || containsWorldPosAny(town, ground)) {
            return;
        }
        if (SitePlots.reservedGround(town, x, z)) {
            return;
        }
        BlockState below = level.getBlockState(ground);
        if (!below.getFluidState().isEmpty() || below.is(Blocks.LAVA)
                || below.is(Blocks.WATER)
                || below.getBlock() instanceof DoorBlock || below.getBlock() instanceof BedBlock
                || below.is(Blocks.BARREL) || below.is(Blocks.CHEST)) {
            return;
        }
        if (!mainStreet && (below.is(Blocks.DIRT_PATH) || below.is(Blocks.GRAVEL) || below.is(Blocks.FARMLAND))) {
            return;
        }
        if (below.isAir() || below.canBeReplaced() || isSoftTerrain(below) || isBareSurface(below)) {
            if (below.isAir() || below.canBeReplaced()) {
                BlockPos under = ground.below();
                BlockState support = level.getBlockState(under);
                if (support.isAir() || support.canBeReplaced()) {
                    level.setBlock(under, Blocks.DIRT.defaultBlockState(), 2);
                }
            }
            level.setBlock(ground, (mainStreet ? Blocks.GRAVEL : Blocks.DIRT_PATH).defaultBlockState(), 2);
        }
        BlockState air = level.getBlockState(stand);
        if (!air.isAir() && (air.is(Blocks.SHORT_GRASS) || air.is(Blocks.TALL_GRASS)
                || air.is(Blocks.FERN) || air.is(Blocks.DEAD_BUSH))) {
            level.setBlock(stand, Blocks.AIR.defaultBlockState(), 2);
        }
    }

    public static boolean containsWorldPosAny(Town town, BlockPos pos) {
        if (town == null || pos == null) {
            return false;
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (containsWorldPos(building, pos)) {
                return true;
            }
        }
        return false;
    }

    /** Compact stone-brick plaza around the town center for a civic look. */


    private static void placePlazaWell(ServerLevel level, Town town, int cx, int cz) {
        if (!level.hasChunkAt(new BlockPos(cx, town.center.getY(), cz))) {
            return;
        }
        int groundY = surfaceBlockY(level, cx, cz);
        ensureGroundBlock(level, cx, cz, groundY);
        int surface = groundY + 1;
        // Cobble rim flush with the plaza pavement; water sits one block lower so walkers stay dry.
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos pavement = new BlockPos(cx + dx, surface - 1, cz + dz);
                if (containsWorldPosAny(town, pavement)) {
                    continue;
                }
                if (dx == 0 && dz == 0) {
                    level.setBlock(pavement, Blocks.COBBLESTONE.defaultBlockState(), 2);
                    BlockPos water = pavement.below();
                    if (level.getBlockState(water.below()).isAir() || level.getBlockState(water.below()).canBeReplaced()) {
                        level.setBlock(water.below(), Blocks.COBBLESTONE.defaultBlockState(), 2);
                    }
                    level.setBlock(water, Blocks.WATER.defaultBlockState(), 2);
                    BlockPos hole = pavement.above();
                    if (!level.getBlockState(hole).isAir()) {
                        level.setBlock(hole, Blocks.AIR.defaultBlockState(), 2);
                    }
                } else {
                    level.setBlock(pavement, Blocks.COBBLESTONE.defaultBlockState(), 2);
                    BlockPos above = pavement.above();
                    if (!level.getBlockState(above).isAir()
                            && (level.getBlockState(above).is(Blocks.SHORT_GRASS)
                            || level.getBlockState(above).is(Blocks.TALL_GRASS)
                            || level.getBlockState(above).is(Blocks.FERN))) {
                        level.setBlock(above, Blocks.AIR.defaultBlockState(), 2);
                    }
                }
            }
        }
        BlockPos post1 = new BlockPos(cx - 1, surface, cz);
        BlockPos post2 = new BlockPos(cx + 1, surface, cz);
        BlockPos beam = new BlockPos(cx, surface + 1, cz);
        // Cross-beam from the two posts with a lantern hung under it.
        if ((level.getBlockState(post1).isAir() || level.getBlockState(post1).canBeReplaced())
                && (level.getBlockState(post2).isAir() || level.getBlockState(post2).canBeReplaced())) {
            level.setBlock(post1, Blocks.OAK_FENCE.defaultBlockState(), 2);
            level.setBlock(post2, Blocks.OAK_FENCE.defaultBlockState(), 2);
            BlockPos mid = new BlockPos(cx, surface, cz);
            if (level.getBlockState(mid).isAir() || level.getBlockState(mid).canBeReplaced()) {
                level.setBlock(mid, Blocks.OAK_FENCE.defaultBlockState(), 2);
            }
            if (level.getBlockState(beam).isAir() || level.getBlockState(beam).canBeReplaced()) {
                level.setBlock(beam, Blocks.LANTERN.defaultBlockState(), 2);
            }
        }
    }


    private static void placePlazaFlower(ServerLevel level, Town town, int x, int z) {
        if (!level.hasChunkAt(new BlockPos(x, town.center.getY(), z))) {
            return;
        }
        int groundY = surfaceBlockY(level, x, z);
        ensureGroundBlock(level, x, z, groundY);
        int surface = groundY + 1;
        BlockPos spot = new BlockPos(x, surface, z);
        if (containsWorldPosAny(town, spot) || containsWorldPosAny(town, spot.below())) {
            return;
        }
        BlockState ground = level.getBlockState(spot.below());
        if (!(ground.is(Blocks.STONE_BRICKS) || ground.is(Blocks.GRASS_BLOCK)
                || ground.is(Blocks.DIRT) || ground.is(Blocks.DIRT_PATH)
                || ground.is(Blocks.COBBLESTONE))) {
            return;
        }
        if (!level.getBlockState(spot).isAir() && !level.getBlockState(spot).canBeReplaced()) {
            return;
        }
        int kind = Math.floorMod(spot.asLong(), 4);
        net.minecraft.world.level.block.Block flower = switch (kind) {
            case 0 -> Blocks.POPPY;
            case 1 -> Blocks.DANDELION;
            case 2 -> Blocks.CORNFLOWER;
            default -> Blocks.AZURE_BLUET;
        };
        level.setBlock(spot, flower.defaultBlockState(), 2);
    }

    private static void placePlazaBench(ServerLevel level, Town town, int cx, int cz,
                                        int dx, int dz, Direction facing) {
        int x = cx + dx;
        int z = cz + dz;
        if (!level.hasChunkAt(new BlockPos(x, town.center.getY(), z))) {
            return;
        }
        int groundY = surfaceBlockY(level, x, z);
        ensureGroundBlock(level, x, z, groundY);
        int surface = groundY + 1;
        BlockPos seat = new BlockPos(x, surface, z);
        if (containsWorldPosAny(town, seat) || containsWorldPosAny(town, seat.below())) {
            return;
        }
        BlockState existing = level.getBlockState(seat);
        if (!existing.isAir() && !existing.canBeReplaced()
                && !(existing.is(Blocks.SHORT_GRASS) || existing.is(Blocks.TALL_GRASS)
                || existing.is(Blocks.FERN) || existing.is(Blocks.DEAD_BUSH))) {
            return;
        }
        BlockState ground = level.getBlockState(seat.below());
        if (ground.isAir() || !ground.getFluidState().isEmpty()) {
            return;
        }
        if (!ground.is(Blocks.STONE_BRICKS) && !ground.is(Blocks.DIRT_PATH)
                && !ground.is(Blocks.GRASS_BLOCK) && !ground.is(Blocks.DIRT)) {
            return;
        }
        level.setBlock(seat, Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, facing)
                .setValue(StairBlock.HALF, Half.BOTTOM), 2);
    }

    public static void paveTownPlaza(ServerLevel level, Town town) {
        if (town == null || town.center == null) {
            return;
        }
        int[] street = mainStreet(town);
        BuildingInstance hall = town.townHall();
        Direction out = hall == null ? Direction.SOUTH : doorFacing(hall.facing);
        Direction along = out.getClockWise();
        int cx = street[0];
        int cz = street[1];
        // Stone plaza on the main street in front of the hall, not a disk on the roof.
        for (int alongStep = -3; alongStep <= 3; alongStep++) {
            for (int side = -1; side <= 1; side++) {
                int x = cx + along.getStepX() * alongStep + out.getStepX() * side;
                int z = cz + along.getStepZ() * alongStep + out.getStepZ() * side;
                pavePlazaCell(level, town, x, z);
            }
        }
        int wellX = cx + along.getStepX() * 5;
        int wellZ = cz + along.getStepZ() * 5;
        placePlazaWell(level, town, wellX, wellZ);

        // Four inward-facing oak stair benches around the plaza ring.
        placePlazaBench(level, town, cx, cz, -2, 0, Direction.EAST);
        placePlazaBench(level, town, cx, cz, 2, 0, Direction.WEST);
        placePlazaBench(level, town, cx, cz, 0, -2, Direction.SOUTH);
        placePlazaBench(level, town, cx, cz, 0, 2, Direction.NORTH);

        placePlazaFlower(level, town, cx - 3, cz);
        placePlazaFlower(level, town, cx + 3, cz);
        placePlazaFlower(level, town, cx, cz - 3);
        placePlazaFlower(level, town, cx, cz + 3);
        placePlazaFlower(level, town, cx - 3, cz - 2);
        placePlazaFlower(level, town, cx + 3, cz + 2);
        placePlazaFlower(level, town, cx - 2, cz + 3);
        placePlazaFlower(level, town, cx + 2, cz - 3);

        // Longer benches: a second seat beside each facing the plaza.
        placePlazaBench(level, town, cx, cz, -2, -1, Direction.EAST);
        placePlazaBench(level, town, cx, cz, 2, 1, Direction.WEST);
        placePlazaBench(level, town, cx, cz, -1, -2, Direction.SOUTH);
        placePlazaBench(level, town, cx, cz, 1, 2, Direction.NORTH);

        int[][] posts = {{-3, -3}, {-3, 3}, {3, -3}, {3, 3}};
        for (int[] post : posts) {
            int x = cx + post[0];
            int z = cz + post[1];
            if (!level.hasChunkAt(new BlockPos(x, town.center.getY(), z))) {
                continue;
            }
            int groundY = surfaceBlockY(level, x, z);
            ensureGroundBlock(level, x, z, groundY);
            int surface = groundY + 1;
            BlockPos base = new BlockPos(x, surface, z);
            BlockPos lamp = base.above();
            if (containsWorldPosAny(town, base) || containsWorldPosAny(town, lamp)) {
                continue;
            }
            if (!level.getBlockState(base).isAir() && !level.getBlockState(base).canBeReplaced()) {
                continue;
            }
            if (!level.getBlockState(lamp).isAir() && !level.getBlockState(lamp).canBeReplaced()) {
                continue;
            }
            level.setBlock(base, Blocks.OAK_FENCE.defaultBlockState(), 2);
            level.setBlock(lamp, Blocks.LANTERN.defaultBlockState(), 2);
        }
    }

    public static void paveTownRoads(ServerLevel level, Town town) {
        if (town == null || town.buildings.isEmpty()) {
            return;
        }
        clearFakeTrees(level, town);
        healAroundBuildings(level, town);
        int[] street = mainStreet(town);
        BuildingInstance hall = town.townHall();
        Direction out = hall == null ? Direction.SOUTH : doorFacing(hall.facing);
        Direction along = out.getClockWise();
        int min = 0;
        int max = 0;
        for (BuildingInstance building : town.buildings.values()) {
            BlockPos door = roadAnchor(building);
            if (door == null) {
                continue;
            }
            int projected = along.getStepX() * (door.getX() - street[0])
                    + along.getStepZ() * (door.getZ() - street[1]);
            min = Math.min(min, projected - 2);
            max = Math.max(max, projected + 2);
        }
        for (int step = min; step <= max; step++) {
            for (int side = -1; side <= 1; side++) {
                int x = street[0] + along.getStepX() * step + out.getStepX() * side;
                int z = street[1] + along.getStepZ() * step + out.getStepZ() * side;
                pavePathCell(level, town, x, z, true);
            }
            if (step % 7 == 0) {
                int lx = street[0] + along.getStepX() * step + out.getOpposite().getStepX() * 3;
                int lz = street[1] + along.getStepZ() * step + out.getOpposite().getStepZ() * 3;
                placeStreetLamp(level, town, lx, lz, along.getStepX() != 0);
                int tx = street[0] + along.getStepX() * step + out.getStepX() * 4;
                int tz = street[1] + along.getStepZ() * step + out.getStepZ() * 4;
                placePlazaFlower(level, town, tx, tz);
            }
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.status == BuildingStatus.COMPLETE) {
                paveRoadToCenter(level, town, building);
            }
        }
    }

    private static void pavePlazaCell(ServerLevel level, Town town, int x, int z) {
        BlockPos probe = new BlockPos(x, town.center.getY(), z);
        if (!level.hasChunkAt(probe)) {
            return;
        }
        int groundY = surfaceBlockY(level, x, z);
        BlockPos ground = new BlockPos(x, groundY, z);
        BlockPos stand = ground.above();
        if (containsWorldPosAny(town, stand) || containsWorldPosAny(town, ground)
                || SitePlots.reservedGround(town, x, z)) {
            return;
        }
        BlockState below = level.getBlockState(ground);
        if (!below.getFluidState().isEmpty() || below.is(Blocks.WATER) || below.is(Blocks.LAVA)) {
            return;
        }
        if (below.isAir() || below.canBeReplaced()) {
            BlockPos under = ground.below();
            if (level.getBlockState(under).isAir() || level.getBlockState(under).canBeReplaced()) {
                level.setBlock(under, Blocks.DIRT.defaultBlockState(), 2);
            }
        }
        level.setBlock(ground, Blocks.STONE_BRICKS.defaultBlockState(), 2);
        BlockState air = level.getBlockState(stand);
        if (!air.isAir() && (air.is(Blocks.SHORT_GRASS) || air.is(Blocks.TALL_GRASS)
                || air.is(Blocks.FERN))) {
            level.setBlock(stand, Blocks.AIR.defaultBlockState(), 2);
        }
    }

    /**
     * Remove the old one- or two-log street trees. A real tree is a taller trunk
     * or a canopy of more than a handful of leaves, and those stay.
     */
    private static void clearFakeTrees(ServerLevel level, Town town) {
        int radius = Math.max(16, town.radius + 8);
        int cx = town.center.getX();
        int cz = town.center.getZ();
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int z = cz - radius; z <= cz + radius; z++) {
                if (!level.hasChunkAt(new BlockPos(x, town.center.getY(), z))) {
                    continue;
                }
                int base = surfaceBlockY(level, x, z) + 1;
                clearFakeTreeAt(level, x, base, z);
            }
        }
    }

    private static void clearFakeTreeAt(ServerLevel level, int x, int y, int z) {
        BlockPos trunk = new BlockPos(x, y, z);
        if (!level.getBlockState(trunk).is(Blocks.OAK_LOG)) {
            return;
        }
        if (level.getBlockState(trunk.below()).is(net.minecraft.tags.BlockTags.LOGS)) {
            return;
        }
        int leafY;
        int logTop;
        if (level.getBlockState(new BlockPos(x, y + 1, z)).is(Blocks.OAK_LOG)) {
            if (!level.getBlockState(new BlockPos(x, y + 2, z)).is(Blocks.OAK_LEAVES)) {
                return;
            }
            if (level.getBlockState(new BlockPos(x, y + 3, z)).is(Blocks.OAK_LOG)) {
                return;
            }
            logTop = y + 1;
            leafY = y + 2;
        } else if (level.getBlockState(new BlockPos(x, y + 1, z)).is(Blocks.OAK_LEAVES)) {
            logTop = y;
            leafY = y + 1;
        } else {
            return;
        }
        if (!level.getBlockState(new BlockPos(x, leafY + 1, z)).isAir()) {
            return;
        }
        int leaves = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (level.getBlockState(new BlockPos(x + dx, leafY + dy, z + dz)).is(Blocks.OAK_LEAVES)) {
                        leaves++;
                    }
                }
            }
        }
        if (leaves > 8) {
            return;
        }
        for (int ly = y; ly <= logTop; ly++) {
            level.setBlock(new BlockPos(x, ly, z), Blocks.AIR.defaultBlockState(), 2);
        }
        level.setBlock(new BlockPos(x, leafY, z), Blocks.AIR.defaultBlockState(), 2);
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos leaf = new BlockPos(x, leafY, z).relative(direction);
            if (level.getBlockState(leaf).is(Blocks.OAK_LEAVES)) {
                level.setBlock(leaf, Blocks.AIR.defaultBlockState(), 2);
            }
        }
    }

    public static void ensureDoor(ServerLevel level, BuildingInstance building) {
        BuildingType type = building.type();
        if (type == null || building.status != BuildingStatus.COMPLETE) {
            return;
        }
        for (BuildingType.BuildStep step : type.buildSteps(building.level)) {
            if (!step.door()) {
                continue;
            }
            BuildTarget target = targetFor(building, step);
            if (level.getBlockState(target.pos()).getBlock() instanceof DoorBlock) {
                continue;
            }
            BlockState existing = level.getBlockState(target.pos());
            if (existing.isAir() || existing.canBeReplaced()) {
                level.setBlock(target.pos(), target.state(), net.minecraft.world.level.block.Block.UPDATE_ALL);
                level.setBlock(target.pos().above(),
                        target.state().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER),
                        net.minecraft.world.level.block.Block.UPDATE_ALL);
            }
        }
    }

    public static void ensureTownDoors(ServerLevel level, Town town) {
        for (BuildingInstance building : town.buildings.values()) {
            if (building.status == BuildingStatus.COMPLETE) {
                ensureDoor(level, building);
            }
        }
    }

    public static void placePreview(ServerLevel level, Proposal proposal) {
        BlockState marker = CivitasRegistry.BLUEPRINT_MARKER.get().defaultBlockState();
        for (BlockPos pos : proposal.previewPositions()) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            BlockState existing = level.getBlockState(pos);
            if (existing.isAir() || existing.canBeReplaced() || existing.is(CivitasRegistry.BLUEPRINT_MARKER.get())) {
                level.setBlockAndUpdate(pos, marker);
            }
        }
    }

    public static void removePreview(ServerLevel level, Proposal proposal) {
        if (level == null) {
            return;
        }
        for (BlockPos pos : proposal.previewPositions()) {
            if (level.isLoaded(pos) && level.getBlockState(pos).is(CivitasRegistry.BLUEPRINT_MARKER.get())) {
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            }
        }
    }

    public static void clearSite(ServerLevel level, BuildingInstance building) {
        clearSite(level, building, false);
    }

    /**
     * @param preserveForeign when true, a column that holds a door, bed, chest or
     *                        other fitting the blueprint does not place is left
     *                        alone, including the columns beside it
     */
    public static void clearSite(ServerLevel level, BuildingInstance building, boolean preserveForeign) {
        BuildingType type = building.type();
        if (type == null) {
            return;
        }
        int[] size = type.rotateSize(building.facing);
        boolean[][] keep = preserveForeign ? foreignMask(level, building, size) : null;
        int view = blueprintLevel(building);
        for (int x = 0; x < size[0]; x++) {
            for (int z = 0; z < size[1]; z++) {
                if (keep != null && keep[x][z]) {
                    continue;
                }
                int[] local = type.unrotate(x, z, building.facing);
                for (int y = 0; y < type.sizeY(); y++) {
                    BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    // Empty floor cells keep natural grass. An old plank floor becomes grass.
                    if (y == 0 && type.stateAt(view, local[0], 0, local[1]).isAir()) {
                        if (isStructureFloor(state)) {
                            level.setBlock(pos, Blocks.GRASS_BLOCK.defaultBlockState(),
                                    net.minecraft.world.level.block.Block.UPDATE_ALL);
                        }
                        continue;
                    }
                    if (!state.isAir()) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_ALL);
                    }
                }
            }
        }
    }

    public static void placeInstant(ServerLevel level, BuildingInstance building) {
        BuildingType type = building.type();
        if (type == null) {
            return;
        }
        clearSite(level, building, true);
        int[] size = type.rotateSize(building.facing);
        boolean[][] keep = foreignMask(level, building, size);
        for (BuildingType.BuildStep step : type.buildSteps(building.level)) {
            int[] rotated = type.rotate(step.x(), step.z(), building.facing);
            if (rotated[0] >= 0 && rotated[1] >= 0 && rotated[0] < size[0] && rotated[1] < size[1]
                    && keep[rotated[0]][rotated[1]]) {
                continue;
            }
            applyPlacedTarget(level, targetFor(building, step));
        }
        clearDoorPorch(level, building);
        refreshBuildingConnections(level, building);
        building.placedSteps = building.totalSteps = type.buildSteps(building.level).size();
        building.status = BuildingStatus.COMPLETE;
        building.containersReady = false;
        TownStorage.ensureContainers(level, null, building);
        SitePlots.finishPlot(level, building);
    }

    /** Replace the structure with one authored level. Player columns are not consulted. */
    public static void applyAuthoredLevel(ServerLevel level, BuildingInstance building, int newLevel) {
        BuildingType type = building.type();
        if (type == null) {
            return;
        }
        building.level = Math.max(1, Math.min(newLevel, type.maxLevel()));
        building.upgradeTarget = 0;
        building.upgradePlaced = 0;
        building.upgradeTotal = 0;
        building.status = BuildingStatus.COMPLETE;
        clearSite(level, building, false);
        for (BuildingType.BuildStep step : type.buildSteps(building.level)) {
            applyPlacedTarget(level, targetFor(building, step));
        }
        clearDoorPorch(level, building);
        refreshBuildingConnections(level, building);
        building.placedSteps = building.totalSteps = type.buildSteps(building.level).size();
        building.containersReady = false;
        TownStorage.ensureContainers(level, null, building);
        SitePlots.finishPlot(level, building);
    }

    public static void startConstruction(ServerLevel level, BuildingInstance building) {
        building.buildTasks.clear();
        BuildingType type = building.type();
        if (type == null) {
            building.status = BuildingStatus.COMPLETE;
            return;
        }
        building.totalSteps = type.buildSteps().size();
        building.placedSteps = 0;
        building.status = BuildingStatus.CONSTRUCTION;
        building.containersReady = false;
        level.setBlockAndUpdate(coreMarkerPos(building), CivitasRegistry.BLUEPRINT_MARKER.get().defaultBlockState());
        SitePlots.placeSiteFence(level, building);
        if (building.totalSteps == 0) {
            finish(level, building);
        }
    }

    public static void startUpgrade(ServerLevel level, BuildingInstance building, int targetLevel) {
        building.buildTasks.clear();
        BuildingType type = building.type();
        if (type == null) {
            return;
        }
        building.upgradeTarget = targetLevel;
        building.upgradePlaced = 0;
        building.upgradeTotal = upgradePlan(building, targetLevel).size();
        building.status = BuildingStatus.UPGRADING;
        BlockPos marker = coreMarkerPos(building);
        if (level.isLoaded(marker) && level.getBlockState(marker).isAir()) {
            level.setBlockAndUpdate(marker, CivitasRegistry.BLUEPRINT_MARKER.get().defaultBlockState());
        }
    }

    public static BlockPos coreMarkerPos(BuildingInstance building) {
        BuildingType type = building.type();
        int[] size = building.footprint();
        return new BlockPos(building.originX + size[0] / 2,
                building.originY + (type == null ? 1 : type.sizeY()),
                building.originZ + size[1] / 2);
    }

    public static void finish(ServerLevel level, BuildingInstance building) {
        if (building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0) {
            BuildingType type = building.type();
            int from = Math.max(1, building.level);
            int cap = type == null ? building.upgradeTarget : type.maxLevel();
            building.level = Math.max(1, Math.min(building.upgradeTarget, cap));
            building.upgradeTarget = 0;
            building.upgradePlaced = 0;
            building.upgradeTotal = 0;
            building.status = BuildingStatus.COMPLETE;
            if (type != null) {
                removeUpgradeOnlyBlocks(level, building, type, from, building.level);
            }
            building.placedSteps = building.totalSteps = type == null ? 0 : type.buildSteps(building.level).size();
            building.containersReady = false;
            removeConstructionMarker(level, building);
            TownStorage.ensureContainers(level, null, building);
            refreshBuildingConnections(level, building);
            return;
        }
        building.status = BuildingStatus.COMPLETE;
        building.placedSteps = building.totalSteps;
        building.containersReady = false;
        BlockPos marker = coreMarkerPos(building);
        if (level.getBlockState(marker).is(CivitasRegistry.BLUEPRINT_MARKER.get())) {
            level.setBlockAndUpdate(marker, Blocks.AIR.defaultBlockState());
        }
        TownStorage.ensureContainers(level, null, building);
        refreshBuildingConnections(level, building);
        SitePlots.finishPlot(level, building);
    }

    public static void removeConstructionMarker(ServerLevel level, BuildingInstance building) {
        BlockPos marker = coreMarkerPos(building);
        if (level.isLoaded(marker) && level.getBlockState(marker).is(CivitasRegistry.BLUEPRINT_MARKER.get())) {
            level.setBlockAndUpdate(marker, Blocks.AIR.defaultBlockState());
        }
    }

    public static List<BlockPos> outlinePreview(Proposal proposal) {
        return new ArrayList<>(proposal.previewPositions());
    }

    /**
     * Blocks the target level adds or changes. finish() then rebuilds that level
     * so the finished building matches the authored blueprint.
     */
    public static List<BuildTarget> upgradePlan(BuildingInstance building, int targetLevel) {
        BuildingType type = building.type();
        List<BuildTarget> result = new ArrayList<>();
        if (type == null) {
            return result;
        }
        int from = Math.max(1, Math.min(building.level, type.maxLevel()));
        int to = Math.max(from, Math.min(targetLevel, type.maxLevel()));
        int saved = building.upgradeTarget;
        BuildingStatus savedStatus = building.status;
        building.upgradeTarget = to;
        building.status = BuildingStatus.UPGRADING;
        try {
            for (BuildingType.BuildStep step : type.buildSteps(to)) {
                BlockState now = type.stateAt(from, step.x(), step.y(), step.z());
                if (now.getBlock() == step.state().getBlock()) {
                    continue;
                }
                result.add(targetFor(building, step));
            }
        } finally {
            building.upgradeTarget = saved;
            building.status = savedStatus;
        }
        return result;
    }

    public static List<BuildTarget> upgradePlanWithItems(BuildingInstance building, int targetLevel) {
        return upgradePlan(building, targetLevel);
    }

    public static java.util.Map<String, Integer> upgradeMaterials(BuildingInstance building, int targetLevel) {
        java.util.Map<String, Integer> result = new java.util.LinkedHashMap<>();
        for (BuildTarget target : upgradePlan(building, targetLevel)) {
            if (target.itemId() != null && !target.itemId().isBlank()) {
                result.merge(target.itemId(), 1, Integer::sum);
                if (target.state().is(Blocks.POTTED_POPPY)) result.merge("minecraft:poppy", 1, Integer::sum);
            }
        }
        return result;
    }

    /** Old authored blocks may be removed only when they are still the old blueprint block. */
    private static void removeUpgradeOnlyBlocks(ServerLevel level, BuildingInstance building,
                                                BuildingType type, int from, int to) {
        int[] size = building.footprint();
        for (int x = 0; x < size[0]; x++) {
            for (int z = 0; z < size[1]; z++) {
                int[] local = type.unrotate(x, z, building.facing);
                for (int y = 0; y < type.sizeY(); y++) {
                    BlockState oldState = type.stateAt(from, local[0], y, local[1]);
                    BlockState newState = type.stateAt(to, local[0], y, local[1]);
                    if (oldState.isAir() || !newState.isAir()) continue;
                    BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (!level.hasChunkAt(pos) || isPlayerFixture(level.getBlockState(pos))) continue;
                    if (equivalent(level.getBlockState(pos), oldState)) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_ALL);
                    }
                }
            }
        }
    }

    /** A target may replace only the old blueprint block during an in-place upgrade. */
    public static boolean isUpgradeReplaceable(BuildingInstance building, BlockPos pos,
                                               BlockState existing, BlockState wanted) {
        if (building == null || building.status != BuildingStatus.UPGRADING || building.type() == null
                || existing == null || wanted == null || existing.isAir() || isPlayerFixture(existing)
                || pos.equals(building.anchorPos()) || (building.hasSiteChest
                    && pos.getX() == building.siteChestX && pos.getY() == building.siteChestY
                    && pos.getZ() == building.siteChestZ)) {
            return false;
        }
        if (!building.contains(pos)) return false;
        BuildingType type = building.type();
        int[] local = type.unrotate(pos.getX() - building.originX, pos.getZ() - building.originZ, building.facing);
        if (local[0] < 0 || local[0] >= type.sizeX() || local[1] < 0 || local[1] >= type.sizeZ()
                || pos.getY() < building.originY || pos.getY() >= building.originY + type.sizeY()) return false;
        BlockState old = type.stateAt(building.level, local[0], pos.getY() - building.originY, local[1]);
        BlockState target = type.stateAt(building.upgradeTarget, local[0], pos.getY() - building.originY, local[1]);
        return !target.isAir() && !equivalent(old, target) && equivalent(existing, old);
    }

    /** Fence-post planter beside the house porch. */
    public static void decorateHouseYard(ServerLevel level, Town town, BuildingInstance house) {
        BuildingType type = house.type();
        if (type == null) {
            return;
        }
        for (BuildingType.BuildStep step : type.buildSteps(house.level)) {
            if (!step.door()) {
                continue;
            }
            BlockPos door = worldPos(house, step.x(), step.y(), step.z());
            Direction out = doorFacing(house.facing);
            Direction side = out.getCounterClockWise();
            BlockPos post = door.relative(out, 2).relative(side);
            if (!level.hasChunkAt(post)) {
                return;
            }
            int surface = standY(level, post.getX(), post.getZ());
            BlockPos base = new BlockPos(post.getX(), surface, post.getZ());
            BlockPos pot = base.above();
            if (containsWorldPosAny(town, base) || containsWorldPosAny(town, pot)) {
                return;
            }
            if ((!level.getBlockState(base).isAir() && !level.getBlockState(base).canBeReplaced())
                    || (!level.getBlockState(pot).isAir() && !level.getBlockState(pot).canBeReplaced())) {
                return;
            }
            level.setBlock(base, Blocks.OAK_FENCE.defaultBlockState(), 2);
            level.setBlock(pot, Blocks.POTTED_POPPY.defaultBlockState(), 2);
            return;
        }
    }

    /** The two decorative stockpile columns lie beyond the normal one-block plot margin. */
    public static BlockPos stoneYardColumn(int x, int y, int z, int facing, int[] size, int column) {
        Direction front = doorFacing(facing);
        Direction side = front.getCounterClockWise();
        return new BlockPos(x + size[0] / 2 + side.getStepX() * (size[0] / 2 + 2), y,
                z + size[1] / 2 + side.getStepZ() * (size[1] / 2 + 2)).relative(front, column);
    }

    public static boolean isStoneYardColumn(BuildingInstance b, int[] size, BlockPos pos) {
        if (!b.isOperational() || !(BuildingType.isKind(b.typeId, "builder_hut")
                || BuildingType.isKind(b.typeId, "mine"))) return false;
        for (int w = 0; w < 2; w++) {
            if (pos.equals(stoneYardColumn(b.originX, pos.getY(), b.originZ, b.facing, size, w))) return true;
        }
        return false;
    }

    /** Cobble and plank scrap pile beside the builder hut. */
    public static void decorateBuilderYard(ServerLevel level, Town town, BuildingInstance hut) {
        BuildingType type = hut.type();
        if (type == null) {
            return;
        }
        int[] size = type.rotateSize(hut.facing);
        BlockState[] stack = {
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.OAK_STAIRS.defaultBlockState()
                        .setValue(StairBlock.FACING, doorFacing(hut.facing))
                        .setValue(StairBlock.HALF, Half.BOTTOM)
        };
        int i = 0;
        for (int w = 0; w < 2; w++) {
            for (int h = 0; h < 2 && i < stack.length; h++) {
                var column = stoneYardColumn(hut.originX, hut.originY, hut.originZ, hut.facing, size, w);
                if (!level.hasChunkAt(column)) continue;
                int x = column.getX(), z = column.getZ();
                int surface = standY(level, x, z);
                BlockPos pos = new BlockPos(x, surface + h, z);
                if (containsWorldPosAny(town, pos) || containsWorldPosAny(town, pos.below())) {
                    continue;
                }
                BlockState existing = level.getBlockState(pos);
                if (!existing.isAir() && !existing.canBeReplaced()
                        && !existing.is(Blocks.SHORT_GRASS) && !existing.is(Blocks.TALL_GRASS)) {
                    continue;
                }
                level.setBlock(pos, stack[i++], 2);
            }
        }
    }

    /** Spruce crate / barrel pile beside the warehouse. */
    public static void decorateWarehouseYard(ServerLevel level, Town town, BuildingInstance warehouse) {
        BuildingType type = warehouse.type();
        if (type == null) {
            return;
        }
        int[] size = type.rotateSize(warehouse.facing);
        Direction side = doorFacing(warehouse.facing).getClockWise();
        int baseX = warehouse.originX + size[0] / 2 + side.getStepX() * (size[0] / 2 + 2);
        int baseZ = warehouse.originZ + size[1] / 2 + side.getStepZ() * (size[1] / 2 + 2);
        BlockState[] stack = {
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.BARREL.defaultBlockState(),
                Blocks.SPRUCE_PLANKS.defaultBlockState(),
                Blocks.BARREL.defaultBlockState()
        };
        int i = 0;
        for (int w = 0; w < 2; w++) {
            for (int h = 0; h < 2 && i < stack.length; h++) {
                int x = baseX + side.getClockWise().getStepX() * w;
                int z = baseZ + side.getClockWise().getStepZ() * w;
                if (!level.hasChunkAt(new BlockPos(x, warehouse.originY, z))) {
                    continue;
                }
                int surface = standY(level, x, z);
                BlockPos pos = new BlockPos(x, surface + h, z);
                if (containsWorldPosAny(town, pos) || containsWorldPosAny(town, pos.below())) {
                    continue;
                }
                BlockState existing = level.getBlockState(pos);
                if (!existing.isAir() && !existing.canBeReplaced()
                        && !existing.is(Blocks.SHORT_GRASS) && !existing.is(Blocks.TALL_GRASS)) {
                    continue;
                }
                level.setBlock(pos, stack[i++], 2);
            }
        }
    }

    /** Hay-bale scarecrow beside the farm shed for a lived-in field look. */
    public static void decorateFarmYard(ServerLevel level, Town town, BuildingInstance farm) {
        BuildingType type = farm.type();
        if (type == null) {
            return;
        }
        int[] size = type.rotateSize(farm.facing);
        Direction side = doorFacing(farm.facing).getClockWise();
        int x = farm.originX + size[0] / 2 + side.getStepX() * (size[0] / 2 + 2);
        int z = farm.originZ + size[1] / 2 + side.getStepZ() * (size[1] / 2 + 2);
        if (!level.hasChunkAt(new BlockPos(x, farm.originY, z))) {
            return;
        }
        int surface = standY(level, x, z);
        BlockPos post = new BlockPos(x, surface, z);
        BlockPos head = post.above();
        if (containsWorldPosAny(town, post) || containsWorldPosAny(town, head)) {
            return;
        }
        if ((!level.getBlockState(post).isAir() && !level.getBlockState(post).canBeReplaced())
                || (!level.getBlockState(head).isAir() && !level.getBlockState(head).canBeReplaced())) {
            return;
        }
        level.setBlock(post, Blocks.OAK_FENCE.defaultBlockState(), 2);
        level.setBlock(head, Blocks.HAY_BLOCK.defaultBlockState(), 2);
        BlockPos pumpkin = head.above();
        if (level.getBlockState(pumpkin).isAir() || level.getBlockState(pumpkin).canBeReplaced()) {
            level.setBlock(pumpkin, Blocks.CARVED_PUMPKIN.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.CarvedPumpkinBlock.FACING,
                            doorFacing(farm.facing)), 2);
        }
    }

    /** Small birch-plank crate stack beside the market. */
    public static void decorateMarketYard(ServerLevel level, Town town, BuildingInstance market) {
        BuildingType type = market.type();
        if (type == null) {
            return;
        }
        int[] size = type.rotateSize(market.facing);
        Direction side = doorFacing(market.facing).getCounterClockWise();
        int baseX = market.originX + size[0] / 2 + side.getStepX() * (size[0] / 2 + 2);
        int baseZ = market.originZ + size[1] / 2 + side.getStepZ() * (size[1] / 2 + 2);
        BlockState[] stack = {
                Blocks.BIRCH_PLANKS.defaultBlockState(),
                Blocks.BARREL.defaultBlockState(),
                Blocks.BIRCH_PLANKS.defaultBlockState()
        };
        int i = 0;
        for (int w = 0; w < 2; w++) {
            for (int h = 0; h < 2 && i < stack.length; h++) {
                int x = baseX + side.getClockWise().getStepX() * w;
                int z = baseZ + side.getClockWise().getStepZ() * w;
                if (!level.hasChunkAt(new BlockPos(x, market.originY, z))) {
                    continue;
                }
                int surface = standY(level, x, z);
                BlockPos pos = new BlockPos(x, surface + h, z);
                if (containsWorldPosAny(town, pos) || containsWorldPosAny(town, pos.below())) {
                    continue;
                }
                BlockState existing = level.getBlockState(pos);
                if (!existing.isAir() && !existing.canBeReplaced()
                        && !existing.is(Blocks.SHORT_GRASS) && !existing.is(Blocks.TALL_GRASS)) {
                    continue;
                }
                level.setBlock(pos, stack[i++], 2);
            }
        }
    }

    /** Build a small original quarry with real ores inside the mine's claimed area. */

    /** Cobble and coal stacks beside the mine for a yard look. */
    public static void decorateMineYard(ServerLevel level, Town town, BuildingInstance mine) {
        BuildingType type = mine.type();
        if (type == null) {
            return;
        }
        int[] size = type.rotateSize(mine.facing);
        BlockState[] stack = {
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.COAL_ORE.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(),
                Blocks.COAL_BLOCK.defaultBlockState()
        };
        int i = 0;
        for (int w = 0; w < 2; w++) {
            for (int h = 0; h < 2; h++) {
                var column = stoneYardColumn(mine.originX, mine.originY, mine.originZ, mine.facing, size, w);
                if (!level.hasChunkAt(column)) continue;
                int x = column.getX(), z = column.getZ();
                int surface = standY(level, x, z);
                BlockPos pos = new BlockPos(x, surface + h, z);
                if (containsWorldPosAny(town, pos) || containsWorldPosAny(town, pos.below())) {
                    continue;
                }
                BlockState existing = level.getBlockState(pos);
                if (!existing.isAir() && !existing.canBeReplaced()
                        && !(existing.is(Blocks.SHORT_GRASS) || existing.is(Blocks.TALL_GRASS))) {
                    continue;
                }
                level.setBlock(pos, stack[i % stack.length], 2);
                i++;
            }
        }
    }

    public static void prepareMine(ServerLevel level, Town town, BuildingInstance mine) {
        if (mine == null) {
            return;
        }
        BuildingType type = mine.type();
        if (type == null) {
            return;
        }
        // The shaft is excavated by the worker. Never clear or refill terrain on completion.
        decorateMineYard(level, town, mine);
    }

    public static boolean isProtectedMineBlock(BlockState state) {
        return state.is(CivitasRegistry.BLUEPRINT_MARKER.get())
                || state.getBlock() instanceof DoorBlock
                || state.is(Blocks.BARREL)
                || state.is(Blocks.CHEST);
    }

    public record MineStep(BlockPos stand, BlockPos target) {}

    // Local 3..7 square of the hoist. Leave the central barrel, its column,
    // and a landing by the entrance intact. Each step has three blocks of
    // clearance so a worker can jump back up. World blocks persist the cursor.
    private static final int[][] SHAFT = {
            {6,7},{6,6},{6,5},{6,4},{6,3},{5,3},{4,3},{3,3},
            {3,4},{3,5},{3,6},{3,7},{4,7},{5,7}
    };

    public static MineStep nextMineStep(ServerLevel level, Town town, BuildingInstance mine) {
        if (mine == null || mine != town.mine() || !mine.isOperational() || mine.type() == null
                || !blueprintState(mine, 6, 1, 8).isAir()) return null;
        BlockPos stand = worldPos(mine, 6, 1, 8);
        for (int d = 0; d < SHAFT.length; d++) {
            int x = SHAFT[d][0], z = SHAFT[d][1];
            if (!blueprintState(mine, x, 0, z).is(Blocks.DEEPSLATE_TILES)) return null;
            // A level landing after every three drops gives room to turn and return.
            BlockPos feet = worldPos(mine, x, -(d - (d + 1) / 4), z);
            if (feet.getY() <= level.getMinBuildHeight() || !level.isLoaded(feet)
                    || !level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP)) return null;
            for (int h = 2; h >= 0; h--) {
                BlockPos pos = feet.above(h);
                BlockState state = level.getBlockState(pos);
                if (state.isAir()) continue;
                if (pos.getY() > mine.originY || state.hasBlockEntity()
                        || (pos.getY() == mine.originY ? !state.is(Blocks.DEEPSLATE_TILES)
                        : !(state.is(Blocks.STONE) || state.is(Blocks.DIRT) || state.is(Blocks.DEEPSLATE)))) return null;
                for (Direction side : Direction.values()) {
                    if (!level.getFluidState(pos.relative(side)).isEmpty()) return null;
                }
                return new MineStep(stand, pos);
            }
            stand = feet;
        }
        return null;
    }

    /** Plant an original small grove only when no natural trees remain nearby. */

    /** A couple of log stacks beside the lumber camp for a yard look. */
    public static void decorateLumberYard(ServerLevel level, Town town, BuildingInstance camp) {
        BuildingType type = camp.type();
        if (type == null) {
            return;
        }
        int[] size = type.rotateSize(camp.facing);
        Direction side = doorFacing(camp.facing).getClockWise();
        int baseX = camp.originX + size[0] / 2 + side.getStepX() * (size[0] / 2 + 2);
        int baseZ = camp.originZ + size[1] / 2 + side.getStepZ() * (size[1] / 2 + 2);
        for (int stack = 0; stack < 2; stack++) {
            int x = baseX + side.getClockWise().getStepX() * stack * 2;
            int z = baseZ + side.getClockWise().getStepZ() * stack * 2;
            if (!level.hasChunkAt(new BlockPos(x, camp.originY, z))) {
                continue;
            }
            int surface = standY(level, x, z);
            for (int h = 0; h < 2; h++) {
                for (int w = 0; w < 2; w++) {
                    BlockPos pos = new BlockPos(
                            x + side.getClockWise().getStepX() * w,
                            surface + h,
                            z + side.getClockWise().getStepZ() * w);
                    if (containsWorldPosAny(town, pos) || containsWorldPosAny(town, pos.below())) {
                        continue;
                    }
                    BlockState existing = level.getBlockState(pos);
                    if (!existing.isAir() && !existing.canBeReplaced()
                            && !(existing.is(Blocks.SHORT_GRASS) || existing.is(Blocks.TALL_GRASS))) {
                        continue;
                    }
                    level.setBlock(pos, Blocks.OAK_LOG.defaultBlockState(), 2);
                }
            }
        }
    }

    public static int ensureLumberGrove(ServerLevel level, Town town, BuildingInstance camp) {
        if (camp == null) {
            return 0;
        }
        decorateLumberYard(level, town, camp);
        BuildingType type = camp.type();
        if (type == null) {
            return 0;
        }
        if (countNearbyLogs(level, camp, 28) >= 8) {
            return 0;
        }
        int[] size = type.rotateSize(camp.facing);
        RandomSource random = level.getRandom();
        int planted = 0;
        for (int attempt = 0; attempt < 80 && planted < 6; attempt++) {
            int dx = random.nextInt(21) - 10;
            int dz = random.nextInt(21) - 10;
            int x = camp.originX + size[0] / 2 + dx;
            int z = camp.originZ + size[1] / 2 + dz;
            if (Math.abs(dx) < size[0] / 2 + 2 && Math.abs(dz) < size[1] / 2 + 2) {
                continue;
            }
            if (!level.hasChunkAt(new BlockPos(x, camp.originY, z))) {
                continue;
            }
            int y = surfaceY(level, x, z);
            BlockPos base = new BlockPos(x, y, z);
            if (!level.getBlockState(base).isAir() || !level.getBlockState(base.above()).isAir()
                    || level.getBlockState(base.below()).isAir()
                    || !level.getBlockState(base.below()).getFluidState().isEmpty()) {
                continue;
            }
            if (town != null && townContainsProtected(town, base)) {
                continue;
            }
            int height = 4 + random.nextInt(3);
            net.minecraft.world.level.block.Block logBlock;
            net.minecraft.world.level.block.Block leafBlock;
            switch (random.nextInt(3)) {
                case 1 -> {
                    logBlock = Blocks.SPRUCE_LOG;
                    leafBlock = Blocks.SPRUCE_LEAVES;
                }
                case 2 -> {
                    logBlock = Blocks.BIRCH_LOG;
                    leafBlock = Blocks.BIRCH_LEAVES;
                }
                default -> {
                    logBlock = Blocks.OAK_LOG;
                    leafBlock = Blocks.OAK_LEAVES;
                }
            }
            for (int i = 0; i < height; i++) {
                level.setBlock(base.above(i), logBlock.defaultBlockState(), 2);
            }
            for (int lx = -2; lx <= 2; lx++) {
                for (int lz = -2; lz <= 2; lz++) {
                    for (int ly = height - 2; ly <= height; ly++) {
                        if (Math.abs(lx) + Math.abs(lz) + Math.abs(ly - height) > 3) {
                            continue;
                        }
                        BlockPos leaf = base.offset(lx, ly, lz);
                        if (level.getBlockState(leaf).isAir()) {
                            level.setBlock(leaf, leafBlock.defaultBlockState(), 2);
                        }
                    }
                }
            }
            planted++;
        }
        return planted;
    }

    private static int countNearbyLogs(ServerLevel level, BuildingInstance camp, int radius) {
        int count = 0;
        int y0 = camp.originY;
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dz = -radius; dz <= radius; dz += 2) {
                if (dx * dx + dz * dz > radius * radius) {
                    continue;
                }
                int x = camp.originX + dx;
                int z = camp.originZ + dz;
                if (!level.hasChunkAt(new BlockPos(x, y0, z))) {
                    continue;
                }
                for (int y = y0 - 2; y <= y0 + 16; y++) {
                    if (level.getBlockState(new BlockPos(x, y, z)).is(net.minecraft.tags.BlockTags.LOGS)) {
                        count++;
                        break;
                    }
                }
            }
        }
        return count;
    }

    private static boolean townContainsProtected(Town town, BlockPos pos) {
        for (BuildingInstance building : town.buildings.values()) {
            if (building.contains(pos) || building.contains(pos.above(2))) {
                return true;
            }
        }
        return false;
    }

    /** Door, bed, chest and the other fittings a player building is made of. */
    private static boolean isPlayerFixture(BlockState state) {
        return state.getBlock() instanceof DoorBlock
                || state.getBlock() instanceof BedBlock
                || state.getBlock() instanceof ChestBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.BarrelBlock
                || state.getBlock() instanceof LecternBlock
                || state.getBlock() instanceof com.civitas.block.StationBlock
                || state.getBlock() instanceof AnvilBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.BrewingStandBlock
                || state.is(Blocks.CRAFTING_TABLE)
                || state.is(Blocks.FURNACE)
                || state.is(Blocks.SMOKER)
                || state.is(Blocks.BLAST_FURNACE)
                || state.is(Blocks.ENCHANTING_TABLE)
                || state.is(net.minecraft.tags.BlockTags.ALL_SIGNS)
                || state.is(net.minecraft.tags.BlockTags.BANNERS);
    }

    private static boolean isStructureFloor(BlockState state) {
        return state.is(net.minecraft.tags.BlockTags.PLANKS)
                || state.is(net.minecraft.tags.BlockTags.WOODEN_SLABS)
                || state.is(net.minecraft.tags.BlockTags.WOODEN_STAIRS)
                || state.is(Blocks.COBBLESTONE)
                || state.is(Blocks.STONE_BRICKS)
                || state.is(Blocks.BRICKS)
                || state.is(Blocks.SMOOTH_STONE)
                || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.OAK_LOG)
                || state.is(Blocks.SPRUCE_LOG)
                || state.is(Blocks.BIRCH_LOG)
                || state.is(Blocks.DARK_OAK_LOG)
                || state.is(Blocks.COBBLESTONE_SLAB)
                || state.is(Blocks.STONE_BRICK_SLAB);
    }

    private static boolean keepPlayerColumn(ServerLevel level, int x, int z, int y0, int height) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int y = y0; y < y0 + height; y++) {
                    BlockPos pos = new BlockPos(x + dx, y, z + dz);
                    if (level.isLoaded(pos) && isPlayerFixture(level.getBlockState(pos))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Columns whose fittings are not the block this blueprint places, plus their neighbors. */
    private static boolean[][] foreignMask(ServerLevel level, BuildingInstance building, int[] size) {
        boolean[][] foreign = new boolean[size[0]][size[1]];
        BuildingType type = building.type();
        int view = blueprintLevel(building);
        for (int x = 0; x < size[0]; x++) {
            for (int z = 0; z < size[1]; z++) {
                int[] local = type.unrotate(x, z, building.facing);
                for (int y = 0; y < type.sizeY(); y++) {
                    BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (!isPlayerFixture(state)) {
                        continue;
                    }
                    if (type.stateAt(view, local[0], y, local[1]).getBlock() != state.getBlock()) {
                        foreign[x][z] = true;
                        break;
                    }
                }
            }
        }
        boolean[][] keep = new boolean[size[0]][size[1]];
        for (int x = 0; x < size[0]; x++) {
            for (int z = 0; z < size[1]; z++) {
                if (!foreign[x][z]) {
                    continue;
                }
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        int nx = x + dx;
                        int nz = z + dz;
                        if (nx >= 0 && nz >= 0 && nx < size[0] && nz < size[1]) {
                            keep[nx][nz] = true;
                        }
                    }
                }
            }
        }
        return keep;
    }
}
