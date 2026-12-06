package com.civitas.data;

import com.civitas.Civitas;
import com.civitas.city.Era;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Automatic checks for every building blueprint loaded from datapacks.
 * <p>
 * Hard errors (reject load): layer/size match, palette chars, missing door,
 * door sealed outside, functional blocks on the doorstep.
 * Soft warnings (load + log): missing/sealed windows, weak lighting, weak
 * interior path, missing stairs to upper floor, thin roof, era-inappropriate
 * materials, missing upgrade-plot fence.
 * <p>
 * Invoked from {@link BuildingType#parse} so every datapack blueprint —
 * including future ones — is checked automatically on load.
 */
public final class BlueprintValidator {
    public record Report(List<String> errors, List<String> warnings) {
        public boolean ok() {
            return errors.isEmpty();
        }
    }

    private BlueprintValidator() {
    }

    public static Report validate(ResourceLocation id, BuildingType type) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (type == null) {
            errors.add("type is null");
            return new Report(errors, warnings);
        }

        checkDimensions(type, errors);
        checkPaletteChars(type, errors);
        checkDoorAndEntrance(type, errors, warnings);
        checkWindows(type, warnings);
        checkLighting(type, warnings);
        checkInteriorPath(type, warnings);
        checkStairs(type, warnings);
        checkRoof(type, warnings);
        checkFunctionalBlocks(type, errors, warnings);
        checkEraMaterials(type, warnings);
        checkUpgradePlot(type, warnings);

        if (!errors.isEmpty()) {
            Civitas.LOGGER.error("Blueprint {} failed validation: {}", id, errors);
        }
        for (String warning : warnings) {
            Civitas.LOGGER.warn("Blueprint {}: {}", id, warning);
        }
        return new Report(errors, warnings);
    }

    private static void checkDimensions(BuildingType type, List<String> errors) {
        String[][] layers = type.layers();
        if (layers.length != type.sizeY()) {
            errors.add("layer count " + layers.length + " != sizeY " + type.sizeY());
        }
        for (int y = 0; y < layers.length; y++) {
            if (layers[y].length != type.sizeZ()) {
                errors.add("y=" + y + " row count " + layers[y].length + " != sizeZ " + type.sizeZ());
            }
            for (int z = 0; z < layers[y].length; z++) {
                if (layers[y][z].length() != type.sizeX()) {
                    errors.add("y=" + y + " z=" + z + " width " + layers[y][z].length()
                            + " != sizeX " + type.sizeX());
                }
            }
        }
    }

    private static void checkPaletteChars(BuildingType type, List<String> errors) {
        Set<Character> known = new HashSet<>(type.palette().keySet());
        String[][] layers = type.layers();
        for (int y = 0; y < layers.length; y++) {
            for (int z = 0; z < layers[y].length; z++) {
                String row = layers[y][z];
                for (int x = 0; x < row.length(); x++) {
                    char ch = row.charAt(x);
                    if (BuildingType.isAirChar(ch) || ch == 'C') {
                        continue;
                    }
                    if (!known.contains(ch)) {
                        errors.add("unknown char '" + ch + "' at " + x + "," + y + "," + z);
                    }
                }
            }
        }
    }

    private static void checkDoorAndEntrance(BuildingType type, List<String> errors, List<String> warnings) {
        List<int[]> doors = new ArrayList<>();
        String[][] layers = type.layers();
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    BlockState state = stateAt(type, x, y, z);
                    if (state.getBlock() instanceof DoorBlock) {
                        doors.add(new int[]{x, y, z});
                    }
                }
            }
        }
        if (doors.isEmpty()) {
            errors.add("no door");
            return;
        }
        for (int[] door : doors) {
            int x = door[0];
            int y = door[1];
            int z = door[2];
            // Exterior: prefer +Z (blueprint front). Accept any cardinal air/open.
            boolean openOut = isPassable(type, x, y, z + 1) || isPassable(type, x, y, z - 1)
                    || isPassable(type, x + 1, y, z) || isPassable(type, x - 1, y, z);
            boolean openIn = false;
            int[][] dirs = {{0, 1}, {0, -1}, {1, 0}, {-1, 0}};
            for (int[] d : dirs) {
                int nx = x + d[0];
                int nz = z + d[1];
                if (isPassable(type, nx, y, nz) && insideFootprint(type, nx, nz)
                        && !isExteriorShell(type, nx, nz)) {
                    openIn = true;
                    break;
                }
            }
            if (!openOut) {
                errors.add("door at " + x + "," + y + "," + z + " sealed outside");
            }
            if (!openIn) {
                warnings.add("door at " + x + "," + y + "," + z + " may lack interior clearance");
            }
        }
    }

    private static void checkWindows(BuildingType type, List<String> warnings) {
        int glass = 0;
        int sealed = 0;
        for (int y = 1; y < Math.min(type.sizeY(), 5); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    BlockState st = stateAt(type, x, y, z);
                    if (!isGlass(st)) {
                        continue;
                    }
                    glass++;
                    boolean sideOpen = isPassable(type, x + 1, y, z) || isPassable(type, x - 1, y, z)
                            || isPassable(type, x, y, z + 1) || isPassable(type, x, y, z - 1);
                    if (!sideOpen) {
                        sealed++;
                        if (sealed <= 4) {
                            warnings.add("window sealed at " + x + "," + y + "," + z);
                        }
                    }
                }
            }
        }
        if (glass == 0 && type.sizeX() >= 5 && type.sizeZ() >= 5 && type.sizeY() >= 3) {
            warnings.add("no windows (glass/pane) on enclosed building");
        }
    }

    private static void checkLighting(BuildingType type, List<String> warnings) {
        int lights = 0;
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    BlockState st = stateAt(type, x, y, z);
                    Block b = st.getBlock();
                    if (b == Blocks.TORCH || b == Blocks.WALL_TORCH || b == Blocks.LANTERN
                            || b == Blocks.SOUL_LANTERN || b == Blocks.CAMPFIRE
                            || b == Blocks.SOUL_CAMPFIRE || b == Blocks.GLOWSTONE
                            || b == Blocks.SHROOMLIGHT || b == Blocks.SEA_LANTERN) {
                        lights++;
                    }
                }
            }
        }
        if (lights == 0 && type.sizeX() * type.sizeZ() >= 16 && type.sizeY() >= 3) {
            warnings.add("no interior lighting (torch/lantern/campfire)");
        }
    }

    private static void checkInteriorPath(BuildingType type, List<String> warnings) {
        int[] door = firstDoor(type);
        if (door == null) {
            return;
        }
        int startX = door[0];
        int startY = door[1];
        int startZ = door[2];
        // Step one cell inward (toward lower Z if front door at high Z).
        int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
        int sx = startX;
        int sz = startZ;
        for (int[] d : dirs) {
            int nx = startX + d[0];
            int nz = startZ + d[1];
            if (isPassable(type, nx, startY, nz) && insideFootprint(type, nx, nz)) {
                sx = nx;
                sz = nz;
                break;
            }
        }
        boolean[][] seen = new boolean[type.sizeX()][type.sizeZ()];
        ArrayList<int[]> queue = new ArrayList<>();
        queue.add(new int[]{sx, sz});
        seen[sx][sz] = true;
        int reachable = 0;
        for (int i = 0; i < queue.size(); i++) {
            int[] cur = queue.get(i);
            reachable++;
            for (int[] d : dirs) {
                int nx = cur[0] + d[0];
                int nz = cur[1] + d[1];
                if (!insideFootprint(type, nx, nz) || seen[nx][nz]) {
                    continue;
                }
                if (!isPassable(type, nx, startY, nz)) {
                    continue;
                }
                seen[nx][nz] = true;
                queue.add(new int[]{nx, nz});
            }
        }
        int interiorAir = 0;
        for (int z = 1; z < type.sizeZ() - 1; z++) {
            for (int x = 1; x < type.sizeX() - 1; x++) {
                if (isPassable(type, x, startY, z)) {
                    interiorAir++;
                }
            }
        }
        if (interiorAir > 8 && reachable < Math.max(4, interiorAir / 3)) {
            warnings.add("interior path weak: reachable=" + reachable + " air=" + interiorAir);
        }
    }

    private static void checkStairs(BuildingType type, List<String> warnings) {
        boolean upperWalk = false;
        for (int y = 2; y < type.sizeY() - 1; y++) {
            for (int z = 1; z < type.sizeZ() - 1; z++) {
                for (int x = 1; x < type.sizeX() - 1; x++) {
                    if (isPassable(type, x, y, z) && isSolidFloor(type, x, y - 1, z)) {
                        upperWalk = true;
                        break;
                    }
                }
            }
        }
        if (!upperWalk) {
            return;
        }
        boolean connector = false;
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    BlockState st = stateAt(type, x, y, z);
                    if (st.getBlock() instanceof StairBlock || st.getBlock() instanceof LadderBlock
                            || st.is(Blocks.LADDER)) {
                        connector = true;
                    }
                }
            }
        }
        if (!connector) {
            warnings.add("upper floor walkable but no stairs/ladder connector");
        }
    }

    private static void checkRoof(BuildingType type, List<String> warnings) {
        int covered = 0;
        int cells = 0;
        for (int z = 1; z < type.sizeZ() - 1; z++) {
            for (int x = 1; x < type.sizeX() - 1; x++) {
                if (!isPassable(type, x, 1, z) && !isSolidFloor(type, x, 0, z)) {
                    continue;
                }
                cells++;
                boolean has = false;
                for (int y = 2; y < type.sizeY(); y++) {
                    if (isSolidFloor(type, x, y, z)) {
                        has = true;
                        break;
                    }
                }
                if (has) {
                    covered++;
                }
            }
        }
        if (cells > 0 && covered * 100 / cells < 70) {
            warnings.add("roof coverage low: " + covered + "/" + cells);
        }
    }

    private static void checkFunctionalBlocks(BuildingType type, List<String> errors, List<String> warnings) {
        int[] door = firstDoor(type);
        if (door == null) {
            return;
        }
        int dx = door[0];
        int dy = door[1];
        int dz = door[2];
        // Cells immediately inside the door must not be crafting tables / chests / furnaces.
        int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
        for (int[] d : dirs) {
            int x = dx + d[0];
            int z = dz + d[1];
            if (!insideFootprint(type, x, z)) {
                continue;
            }
            BlockState st = stateAt(type, x, dy, z);
            if (isBlockingFunctional(st)) {
                errors.add("functional block blocks entrance at " + x + "," + dy + "," + z
                        + " (" + BuiltInRegistries.BLOCK.getKey(st.getBlock()) + ")");
            }
        }
        // Two steps inward aisle.
        for (int[] d : dirs) {
            int x = dx + d[0] * 2;
            int z = dz + d[1] * 2;
            if (!insideFootprint(type, x, z)) {
                continue;
            }
            BlockState st = stateAt(type, x, dy, z);
            if (isBlockingFunctional(st)) {
                warnings.add("functional block near entrance aisle at " + x + "," + dy + "," + z);
            }
        }
    }

    private static void checkEraMaterials(BuildingType type, List<String> warnings) {
        Era era = type.era() == null ? Era.PRIMITIVE : type.era();
        for (Map.Entry<Character, BlockState> entry : type.palette().entrySet()) {
            ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(entry.getValue().getBlock());
            if (blockId == null) {
                continue;
            }
            String path = blockId.getPath();
            if (era.rank() <= Era.PRIMITIVE.rank()) {
                if (path.contains("quartz") || path.contains("concrete") || path.contains("sea_lantern")
                        || path.contains("copper_block") || path.contains("iron_block")
                        || path.contains("glass") && !path.contains("pane")) {
                    warnings.add("era " + era.saveId() + " unusual material: " + blockId);
                }
            }
            if (era.rank() <= Era.TRADITIONAL.rank() && (path.contains("concrete")
                    || path.contains("sea_lantern"))) {
                warnings.add("era " + era.saveId() + " modern material: " + blockId);
            }
        }
    }

    private static void checkUpgradePlot(BuildingType type, List<String> warnings) {
        if (type.maxLevel() <= 1) {
            return;
        }
        // Perimeter on y=1 should leave reserved air/path/fence so later upgrades fit.
        int fence = 0;
        int edgeAir = 0;
        int edge = 0;
        int y = Math.min(1, type.sizeY() - 1);
        for (int z = 0; z < type.sizeZ(); z++) {
            for (int x = 0; x < type.sizeX(); x++) {
                boolean onEdge = x == 0 || z == 0 || x == type.sizeX() - 1 || z == type.sizeZ() - 1;
                if (!onEdge) {
                    continue;
                }
                edge++;
                BlockState st = stateAt(type, x, y, z);
                if (st.is(Blocks.OAK_FENCE) || st.is(Blocks.SPRUCE_FENCE) || st.is(Blocks.BIRCH_FENCE)
                        || st.is(Blocks.DARK_OAK_FENCE) || st.is(Blocks.ACACIA_FENCE)
                        || st.is(Blocks.JUNGLE_FENCE) || st.is(Blocks.COBBLESTONE_WALL)
                        || st.is(Blocks.STONE_BRICK_WALL)) {
                    fence++;
                }
                if (BuildingType.isAirChar(type.layers()[y][z].charAt(x)) || st.is(Blocks.DIRT_PATH)
                        || st.is(Blocks.GRASS_BLOCK)) {
                    edgeAir++;
                }
            }
        }
        if (fence < Math.max(4, edge / 8) && edgeAir < edge / 3) {
            warnings.add("max_level>1 but plot edge lacks fence/reserved open space for upgrades");
        }
    }

    private static int[] firstDoor(BuildingType type) {
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    if (stateAt(type, x, y, z).getBlock() instanceof DoorBlock) {
                        return new int[]{x, y, z};
                    }
                }
            }
        }
        return null;
    }

    private static BlockState stateAt(BuildingType type, int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= type.sizeX() || y >= type.sizeY() || z >= type.sizeZ()) {
            return Blocks.AIR.defaultBlockState();
        }
        return type.stateAt(x, y, z);
    }

    private static boolean insideFootprint(BuildingType type, int x, int z) {
        return x >= 0 && z >= 0 && x < type.sizeX() && z < type.sizeZ();
    }

    private static boolean isExteriorShell(BuildingType type, int x, int z) {
        return x <= 0 || z <= 0 || x >= type.sizeX() - 1 || z >= type.sizeZ() - 1;
    }

    private static boolean isPassable(BuildingType type, int x, int y, int z) {
        BlockState st = stateAt(type, x, y, z);
        if (st.isAir()) {
            return true;
        }
        Block b = st.getBlock();
        return b instanceof DoorBlock
                || st.is(Blocks.OAK_FENCE_GATE) || st.is(Blocks.SPRUCE_FENCE_GATE)
                || st.is(Blocks.BIRCH_FENCE_GATE) || st.is(Blocks.ACACIA_FENCE_GATE)
                || st.is(Blocks.JUNGLE_FENCE_GATE) || st.is(Blocks.DARK_OAK_FENCE_GATE)
                || st.is(Blocks.LIGHT_GRAY_CARPET) || st.is(Blocks.WHITE_CARPET)
                || st.is(Blocks.BROWN_CARPET) || st.is(Blocks.RED_CARPET)
                || st.is(Blocks.LANTERN) || st.is(Blocks.FLOWER_POT)
                || isGlass(st);
    }

    private static boolean isSolidFloor(BuildingType type, int x, int y, int z) {
        BlockState st = stateAt(type, x, y, z);
        return !st.isAir() && !(st.getBlock() instanceof DoorBlock) && !isGlass(st)
                && st.getBlock() != Blocks.LADDER && !(st.getBlock() instanceof LadderBlock);
    }

    private static boolean isGlass(BlockState st) {
        Block b = st.getBlock();
        return b == Blocks.GLASS || b == Blocks.GLASS_PANE || b == Blocks.WHITE_STAINED_GLASS_PANE
                || BuiltInRegistries.BLOCK.getKey(b).getPath().contains("glass");
    }

    private static boolean isBlockingFunctional(BlockState st) {
        Block b = st.getBlock();
        return b == Blocks.CRAFTING_TABLE || b == Blocks.CHEST || b == Blocks.BARREL
                || b == Blocks.FURNACE || b == Blocks.BLAST_FURNACE || b == Blocks.SMOKER
                || b == Blocks.LECTERN || b == Blocks.ANVIL || b == Blocks.CHIPPED_ANVIL
                || b == Blocks.DAMAGED_ANVIL || b == Blocks.STONECUTTER || b == Blocks.GRINDSTONE
                || b == Blocks.LOOM || b == Blocks.CARTOGRAPHY_TABLE || b == Blocks.SMITHING_TABLE
                || b == Blocks.BELL || b == Blocks.BOOKSHELF;
    }
}
