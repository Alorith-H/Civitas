package com.civitas.data;

import com.civitas.Civitas;
import com.civitas.city.Era;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.GrindstoneBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.WallBlock;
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
 * door sealed outside, functional blocks on the doorstep, glass pane whose
 * wall-neighbors are not a pane or a full cube.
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
        checkPaneFrames(type, errors);
        checkHeadroom(type, errors);
        checkFenceLinks(type, warnings);
        checkSupports(type, warnings);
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
            // An open yard uses the same local +Z street center as SitePlots.gapCell.
            int x = type.sizeX() / 2;
            int z = type.sizeZ() - 1;
            if (!type.openPlot()) {
                errors.add("no door");
            } else if (!isSolidFloor(type, x, 0, z) || !isClearAir(type, x, 1, z)
                    || !isClearAir(type, x, 2, z)) {
                errors.add("blocked open street entrance");
            }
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

    /**
     * A glass pane connects only to a full cube, another pane, or iron bars.
     * Along the wall, both neighbors have to be one of those. A door, trapdoor,
     * stair, or slab on that side leaves a broken window. Air on the opening
     * axis is the view through the window and is not a wall neighbor.
     */
    private static void checkPaneFrames(BuildingType type, List<String> errors) {
        boolean[][] doorColumn = doorColumns(type);
        int reported = 0;
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    if (!isPane(stateAt(type, x, y, z))) {
                        continue;
                    }
                    int[][] axes = wallAxes(type, doorColumn, x, y, z);
                    if (axes.length == 0) {
                        if (reported < 8) {
                            errors.add("glass pane has no wall frame at " + x + "," + y + "," + z);
                            reported++;
                        }
                        continue;
                    }
                    for (int[] axis : axes) {
                        for (int sign = -1; sign <= 1; sign += 2) {
                            int nx = x + axis[0] * sign;
                            int nz = z + axis[1] * sign;
                            if (softOpen(type, doorColumn, nx, y, nz)) {
                                continue;
                            }
                            BlockState neighbor = stateAt(type, nx, y, nz);
                            if (!isPane(neighbor) && !isFullCube(neighbor)) {
                                if (reported < 8) {
                                    errors.add("glass pane at " + x + "," + y + "," + z
                                            + " meets " + blockName(neighbor) + " along the wall");
                                    reported++;
                                }
                            }
                        }
                    }
                    if (y + 1 < type.sizeY()) {
                        BlockState above = stateAt(type, x, y + 1, z);
                        if (!above.isAir() && !isPane(above) && !isFullCube(above) && reported < 8) {
                            errors.add("glass pane at " + x + "," + y + "," + z
                                    + " meets " + blockName(above) + " above");
                            reported++;
                        }
                    }
                    if (y > 0) {
                        BlockState below = stateAt(type, x, y - 1, z);
                        if (!below.isAir() && !isPane(below) && !isFullCube(below) && reported < 8) {
                            errors.add("glass pane at " + x + "," + y + "," + z
                                    + " meets " + blockName(below) + " below");
                            reported++;
                        }
                    }
                }
            }
        }
    }

    /** Fences connect like panes. A lone post is fine; a bad neighbor is a warning. */
    private static void checkFenceLinks(BuildingType type, List<String> warnings) {
        int reported = 0;
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    BlockState state = stateAt(type, x, y, z);
                    if (!(state.getBlock() instanceof FenceBlock)) {
                        continue;
                    }
                    int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                    for (int[] dir : dirs) {
                        int nx = x + dir[0];
                        int nz = z + dir[1];
                        if (nx < 0 || nz < 0 || nx >= type.sizeX() || nz >= type.sizeZ()) {
                            continue;
                        }
                        BlockState neighbor = stateAt(type, nx, y, nz);
                        if (neighbor.isAir() || neighbor.getBlock() instanceof CarpetBlock) {
                            continue;
                        }
                        Block block = neighbor.getBlock();
                        boolean links = block instanceof FenceBlock || block instanceof FenceGateBlock
                                || block instanceof WallBlock || isFullCube(neighbor);
                        if (!links && reported < 6) {
                            warnings.add("fence at " + x + "," + y + "," + z
                                    + " does not connect to " + blockName(neighbor));
                            reported++;
                        }
                    }
                }
            }
        }
    }

    private static boolean[][] doorColumns(BuildingType type) {
        boolean[][] columns = new boolean[type.sizeX()][type.sizeZ()];
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    if (stateAt(type, x, y, z).getBlock() instanceof DoorBlock) {
                        columns[x][z] = true;
                    }
                }
            }
        }
        return columns;
    }

    /** Axes that run along a wall. An axis whose both sides are the window opening is skipped. */
    private static int[][] wallAxes(BuildingType type, boolean[][] doorColumn, int x, int y, int z) {
        boolean xOpen = softOpen(type, doorColumn, x - 1, y, z) && softOpen(type, doorColumn, x + 1, y, z);
        boolean zOpen = softOpen(type, doorColumn, x, y, z - 1) && softOpen(type, doorColumn, x, y, z + 1);
        if (xOpen && zOpen) {
            return new int[0][];
        }
        if (xOpen) {
            return new int[][]{{0, 1}};
        }
        if (zOpen) {
            return new int[][]{{1, 0}};
        }
        return new int[][]{{1, 0}, {0, 1}};
    }

    /** Air or carpet you can see through. A door column is wall, not an opening. */
    private static boolean softOpen(BuildingType type, boolean[][] doorColumn, int x, int y, int z) {
        if (x < 0 || z < 0 || x >= type.sizeX() || z >= type.sizeZ()) {
            return true;
        }
        if (doorColumn[x][z]) {
            return false;
        }
        BlockState state = stateAt(type, x, y, z);
        return state.isAir() || state.getBlock() instanceof CarpetBlock;
    }

    private static boolean isPane(BlockState state) {
        return state.getBlock() instanceof IronBarsBlock;
    }

    /** Full cube a pane or fence will connect to. Stairs, slabs, doors, and trapdoors are not. */
    private static boolean isFullCube(BlockState state) {
        if (state.isAir() || state.canBeReplaced() || !state.blocksMotion()) {
            return false;
        }
        Block block = state.getBlock();
        if (block instanceof SlabBlock || block instanceof StairBlock || block instanceof FenceBlock
                || block instanceof WallBlock || block instanceof DoorBlock || block instanceof TrapDoorBlock
                || block instanceof FenceGateBlock || block instanceof LanternBlock || block instanceof TorchBlock
                || block instanceof FlowerPotBlock || block instanceof CarpetBlock || block instanceof CampfireBlock
                || block instanceof LadderBlock || block instanceof BedBlock || block instanceof IronBarsBlock
                || block instanceof ChestBlock || block instanceof BarrelBlock || block instanceof AnvilBlock
                || block instanceof GrindstoneBlock || block instanceof StonecutterBlock) {
            return false;
        }
        return true;
    }

    private static String blockName(BlockState state) {
        if (state.isAir()) {
            return "air";
        }
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private static void checkSupports(BuildingType type, List<String> warnings) {
        int reported = 0;
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    BlockState st = stateAt(type, x, y, z);
                    Block block = st.getBlock();
                    BlockState below = stateAt(type, x, y - 1, z);
                    BlockState above = stateAt(type, x, y + 1, z);
                    String problem = null;
                    if (block instanceof FlowerPotBlock) {
                        if (!potSupport(below)) {
                            problem = "flower pot has no solid/slab support";
                        }
                    } else if (block instanceof LanternBlock || block instanceof TorchBlock
                            || block instanceof CampfireBlock || block instanceof CarpetBlock) {
                        boolean sitting = decorSupport(below);
                        boolean hanging = block instanceof LanternBlock && below.isAir() && decorSupport(above);
                        if (!sitting && !hanging) {
                            problem = "decoration is floating";
                        }
                    }
                    if (problem != null && reported < 6) {
                        warnings.add(problem + " at " + x + "," + y + "," + z);
                        reported++;
                    }
                }
            }
        }
    }

    /**
     * Night light inside enclosed rooms. A lantern is 15; each orthogonal step
     * through air, glass or carpet drops 1. Interior floor cells must stay at
     * least 8 so mobs do not spawn. The porch is outside because it reaches
     * the footprint edge without passing a door.
     */
    private static void checkLighting(BuildingType type, List<String> warnings) {
        int[][][] light = new int[type.sizeX()][type.sizeY()][type.sizeZ()];
        ArrayList<int[]> queue = new ArrayList<>();
        for (int y = 0; y < type.sizeY(); y++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    int emission = emission(stateAt(type, x, y, z));
                    if (emission <= 0) {
                        continue;
                    }
                    light[x][y][z] = emission;
                    queue.add(new int[]{x, y, z, emission});
                }
            }
        }
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int i = 0; i < queue.size(); i++) {
            int[] cur = queue.get(i);
            if (light[cur[0]][cur[1]][cur[2]] != cur[3]) {
                continue;
            }
            for (int[] d : dirs) {
                int nx = cur[0] + d[0];
                int ny = cur[1] + d[1];
                int nz = cur[2] + d[2];
                if (nx < 0 || ny < 0 || nz < 0 || nx >= type.sizeX() || ny >= type.sizeY() || nz >= type.sizeZ()) {
                    continue;
                }
                if (!lightPasses(stateAt(type, nx, ny, nz)) && emission(stateAt(type, nx, ny, nz)) <= 0) {
                    continue;
                }
                int next = cur[3] - 1;
                if (next >= 8 && next > light[nx][ny][nz]) {
                    light[nx][ny][nz] = next;
                    queue.add(new int[]{nx, ny, nz, next});
                }
            }
        }
        int dark = 0;
        String sample = null;
        for (int y = 1; y < type.sizeY(); y++) {
            boolean[][] outside = outsideFloor(type, y);
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    if (outside[x][z] || !isInteriorFloor(type, x, y, z)) {
                        continue;
                    }
                    if (light[x][y][z] < 8) {
                        dark++;
                        if (sample == null) {
                            sample = x + "," + y + "," + z + " light=" + light[x][y][z];
                        }
                    }
                }
            }
        }
        if (dark > 0) {
            warnings.add("interior floor below light 8 (" + dark + " cells, e.g. " + sample + ")");
        }
    }

    private static boolean[][] outsideFloor(BuildingType type, int y) {
        boolean[][] outside = new boolean[type.sizeX()][type.sizeZ()];
        ArrayList<int[]> queue = new ArrayList<>();
        for (int x = 0; x < type.sizeX(); x++) {
            for (int z = 0; z < type.sizeZ(); z++) {
                if (x != 0 && z != 0 && x != type.sizeX() - 1 && z != type.sizeZ() - 1) {
                    continue;
                }
                if (walksOpen(stateAt(type, x, y, z))) {
                    queue.add(new int[]{x, z});
                }
            }
        }
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int i = 0; i < queue.size(); i++) {
            int x = queue.get(i)[0];
            int z = queue.get(i)[1];
            if (outside[x][z]) {
                continue;
            }
            if (!walksOpen(stateAt(type, x, y, z))) {
                continue;
            }
            outside[x][z] = true;
            for (int[] d : dirs) {
                int nx = x + d[0];
                int nz = z + d[1];
                if (nx >= 0 && nz >= 0 && nx < type.sizeX() && nz < type.sizeZ() && !outside[nx][nz]) {
                    queue.add(new int[]{nx, nz});
                }
            }
        }
        return outside;
    }

    private static boolean isInteriorFloor(BuildingType type, int x, int y, int z) {
        if (!walksOpen(stateAt(type, x, y, z))) {
            return false;
        }
        BlockState below = stateAt(type, x, y - 1, z);
        return potSupport(below) || (below.blocksMotion() && !(below.getBlock() instanceof CarpetBlock));
    }

    private static boolean walksOpen(BlockState state) {
        return state.isAir() || state.getBlock() instanceof CarpetBlock;
    }

    private static boolean lightPasses(BlockState state) {
        if (state.isAir() || state.getBlock() instanceof CarpetBlock || isGlass(state)) {
            return true;
        }
        Block block = state.getBlock();
        return block instanceof FenceBlock || block instanceof LanternBlock || block instanceof TorchBlock
                || block instanceof FlowerPotBlock || block instanceof WallBlock;
    }

    private static int emission(BlockState state) {
        Block block = state.getBlock();
        if (block == Blocks.LANTERN || block == Blocks.CAMPFIRE || block == Blocks.GLOWSTONE
                || block == Blocks.SEA_LANTERN || block == Blocks.SHROOMLIGHT) {
            return 15;
        }
        if (block == Blocks.TORCH || block == Blocks.WALL_TORCH) {
            return 14;
        }
        if (block == Blocks.SOUL_LANTERN || block == Blocks.SOUL_CAMPFIRE || block == Blocks.SOUL_TORCH) {
            return 10;
        }
        return 0;
    }

    private static boolean potSupport(BlockState below) {
        if (below.isAir() || below.canBeReplaced()) {
            return false;
        }
        Block block = below.getBlock();
        if (block instanceof SlabBlock) {
            return true;
        }
        if (block instanceof StairBlock || block instanceof FenceBlock || block instanceof WallBlock
                || block instanceof FlowerPotBlock || block instanceof LanternBlock || block instanceof TorchBlock
                || block instanceof CarpetBlock || block instanceof DoorBlock || isGlass(below)) {
            return false;
        }
        return below.blocksMotion();
    }

    private static boolean decorSupport(BlockState below) {
        if (potSupport(below)) {
            return true;
        }
        Block block = below.getBlock();
        return block instanceof FenceBlock || block instanceof WallBlock || block instanceof StairBlock;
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
        // The palette is shared by all four levels. Only the visible cells belong to this era.
        Set<Character> inUse = new HashSet<>();
        for (String[] layer : type.layers()) {
            for (String row : layer) {
                for (int x = 0; x < row.length(); x++) inUse.add(row.charAt(x));
            }
        }
        for (Map.Entry<Character, BlockState> entry : type.palette().entrySet()) {
            if (!inUse.contains(entry.getKey())) continue;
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

    /**
     * Every enclosed room is at least three blocks from floor to ceiling.
     * A hanging lantern still leaves two walkable blocks. A one-block notch
     * directly under a stair is the step itself, not a room.
     */
    private static void checkHeadroom(BuildingType type, List<String> errors) {
        int reported = 0;
        for (int y = 1; y < type.sizeY(); y++) {
            boolean[][] outside = outsideAt(type, y);
            for (int z = 0; z < type.sizeZ(); z++) {
                for (int x = 0; x < type.sizeX(); x++) {
                    if (outside[x][z] || !isClearAir(type, x, y, z) || !isRoomFloor(type, x, y - 1, z)) {
                        continue;
                    }
                    int span = 0;
                    int walk = 0;
                    for (int cy = y; cy < type.sizeY(); cy++) {
                        BlockState state = stateAt(type, x, cy, z);
                        Block block = state.getBlock();
                        if (block instanceof LanternBlock) {
                            if (walk < 2 && reported < 12) {
                                errors.add("lantern leaves " + walk + " walkable at " + x + "," + cy + "," + z);
                                reported++;
                            }
                            span++;
                            continue;
                        }
                        if (state.isAir() || block instanceof CarpetBlock) {
                            span++;
                            walk++;
                            continue;
                        }
                        if (block instanceof IronBarsBlock || block instanceof FlowerPotBlock
                                || block instanceof FenceBlock) {
                            span++;
                            continue;
                        }
                        if (span < 3 && !(span <= 1 && block instanceof StairBlock) && reported < 12) {
                            errors.add("headroom " + span + " at " + x + "," + y + "," + z);
                            reported++;
                        }
                        break;
                    }
                }
            }
        }
    }

    /** Air and carpet connected to the edge of this layer. Enclosed rooms are not outside. */
    private static boolean[][] outsideAt(BuildingType type, int y) {
        int sx = type.sizeX();
        int sz = type.sizeZ();
        boolean[][] seen = new boolean[sx][sz];
        int[] qx = new int[Math.max(1, sx * sz)];
        int[] qz = new int[Math.max(1, sx * sz)];
        int head = 0;
        int count = 0;
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                if ((x == 0 || z == 0 || x == sx - 1 || z == sz - 1) && isOutsidePassable(type, x, y, z)) {
                    seen[x][z] = true;
                    qx[count] = x;
                    qz[count] = z;
                    count++;
                }
            }
        }
        while (head < count) {
            int x = qx[head];
            int z = qz[head];
            head++;
            for (int[] step : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int nx = x + step[0];
                int nz = z + step[1];
                if (nx < 0 || nz < 0 || nx >= sx || nz >= sz || seen[nx][nz]) {
                    continue;
                }
                if (!isOutsidePassable(type, nx, y, nz) || count >= qx.length) {
                    continue;
                }
                seen[nx][nz] = true;
                qx[count] = nx;
                qz[count] = nz;
                count++;
            }
        }
        return seen;
    }

    private static boolean isOutsidePassable(BuildingType type, int x, int y, int z) {
        BlockState state = stateAt(type, x, y, z);
        return state.isAir() || state.getBlock() instanceof CarpetBlock;
    }

    private static boolean isClearAir(BuildingType type, int x, int y, int z) {
        return stateAt(type, x, y, z).isAir();
    }

    /** A block you can stand on. Water, doors, panes, lanterns and carpets are not floors. */
    private static boolean isRoomFloor(BuildingType type, int x, int y, int z) {
        BlockState state = stateAt(type, x, y, z);
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        Block block = state.getBlock();
        return !(block instanceof DoorBlock)
                && !(block instanceof CarpetBlock)
                && !(block instanceof IronBarsBlock)
                && !(block instanceof FenceBlock)
                && !(block instanceof LanternBlock)
                && !(block instanceof TorchBlock)
                && !(block instanceof FlowerPotBlock);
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
                || b instanceof CarpetBlock
                || st.is(Blocks.OAK_FENCE_GATE) || st.is(Blocks.SPRUCE_FENCE_GATE)
                || st.is(Blocks.BIRCH_FENCE_GATE) || st.is(Blocks.ACACIA_FENCE_GATE)
                || st.is(Blocks.JUNGLE_FENCE_GATE) || st.is(Blocks.DARK_OAK_FENCE_GATE)
                || b instanceof LanternBlock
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
                || b == Blocks.BELL || b == Blocks.BOOKSHELF
                || b instanceof com.civitas.block.StationBlock;
    }
}
