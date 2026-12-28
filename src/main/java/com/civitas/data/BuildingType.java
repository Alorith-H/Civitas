package com.civitas.data;

import com.civitas.Civitas;
import com.civitas.city.Era;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A data-pack defined building type. Everything except the generic voxel
 * construction logic is data driven: size, palette, ASCII layers, material
 * bill, housing, job slots and planning priority.
 */
public final class BuildingType {
    private final ResourceLocation id;
    /** Logical building kind (town_hall, builder_hut, …), shared across style packs. */
    private final String kind;
    private final String name;
    private final String description;
    private final String category;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final int coreX;
    private final int coreY;
    private final int coreZ;
    private final int anchorX;
    private final int anchorY;
    private final int anchorZ;
    private final String[][] layers;
    private final Map<Character, BlockState> palette;
    private final Map<String, Integer> materials;
    private final Map<ResourceLocation, Integer> jobs;
    private final int housing;
    private final int priority;
    private final boolean openPlot;
    private final boolean storage;
    private final boolean foodSource;
    private final int maxLevel;
    private final Map<ResourceLocation, Integer> jobBonus;
    private final int housingPerLevel;
    private final boolean lodging;
    private final Era era;
    private final int blueprintVersion;
    private final int historicalValue;
    private final List<BlockPos> containerPositions;
    private final Map<String, Integer> buildMaterials;
    private final List<BuildStep> buildSteps;
    /** Index 0 is level 1. Empty means the primary layers are the only level. */
    private List<String[][]> levelLayers = List.of();
    private List<List<BuildStep>> levelSteps = List.of();

    private BuildingType(ResourceLocation id, String kind, String name, String description, String category,
                         int sizeX, int sizeY, int sizeZ, int coreX, int coreY, int coreZ,
                         int anchorX, int anchorY, int anchorZ,
                         String[][] layers, Map<Character, BlockState> palette,
                         Map<String, Integer> materials, Map<ResourceLocation, Integer> jobs,
                         int housing, int priority, boolean storage, boolean foodSource,
                         int maxLevel, Map<ResourceLocation, Integer> jobBonus, int housingPerLevel,
                         boolean lodging, boolean openPlot, Era era, int blueprintVersion, int historicalValue) {
        this.id = id;
        this.kind = kind == null || kind.isBlank() ? kindOf(id) : kind;
        this.name = name;
        this.description = description;
        this.category = category;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.coreX = coreX;
        this.coreY = coreY;
        this.coreZ = coreZ;
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.layers = layers;
        this.palette = palette;
        this.materials = materials;
        this.jobs = jobs;
        this.housing = housing;
        this.priority = priority;
        this.storage = storage;
        this.foodSource = foodSource;
        this.maxLevel = maxLevel;
        this.jobBonus = jobBonus;
        this.housingPerLevel = housingPerLevel;
        this.lodging = lodging;
        this.openPlot = openPlot;
        this.era = era == null ? Era.PRIMITIVE : era;
        this.blueprintVersion = Math.max(1, blueprintVersion);
        this.historicalValue = Math.max(0, Math.min(100, historicalValue));
        this.containerPositions = findContainerPositions();
        this.buildSteps = createBuildSteps();
        this.buildMaterials = collectBuildMaterials();
    }

    /** Last path segment: {@code styles/medieval_oak/town_hall} → {@code town_hall}. */
    public static String kindOf(ResourceLocation id) {
        if (id == null) {
            return "";
        }
        String path = id.getPath();
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    public static boolean sameKind(ResourceLocation a, ResourceLocation b) {
        return kindOf(a).equals(kindOf(b));
    }

    public static boolean isKind(ResourceLocation id, String kind) {
        return kind != null && kindOf(id).equals(kind);
    }

    public static BuildingType parse(ResourceLocation id, JsonObject json) {
        return decodeLevels(id, json, BuildingType::parseSingle);
    }

    // Share level assembly with offline fixtures, which have no registered town core.
    static BuildingType decodeLevels(ResourceLocation id, JsonObject json,
            java.util.function.BiFunction<ResourceLocation, JsonObject, BuildingType> decode) {
        JsonArray staged = json.getAsJsonArray("level_layers");
        if (staged == null || staged.size() <= 1) {
            return decode.apply(id, json);
        }
        JsonObject first = json.deepCopy();
        first.remove("level_layers");
        first.add("layers", staged.get(0));
        BuildingType primary = decode.apply(id, first);
        List<String[][]> grids = new ArrayList<>();
        List<List<BuildStep>> steps = new ArrayList<>();
        grids.add(primary.layers);
        steps.add(primary.buildSteps);
        for (int i = 1; i < staged.size(); i++) {
            JsonObject copy = json.deepCopy();
            copy.remove("level_layers");
            copy.add("layers", staged.get(i));
            // Child types are transient validation views. Preserve the primary unlock era.
            var meta = json.get("level_meta");
            if (meta != null && meta.isJsonArray() && i < meta.getAsJsonArray().size()) {
                var entry = meta.getAsJsonArray().get(i);
                var era = entry.isJsonObject() ? entry.getAsJsonObject().get("era") : null;
                if (era != null && era.isJsonPrimitive() && era.getAsJsonPrimitive().isString()) {
                    copy.add("era", era);
                }
            }
            ResourceLocation childId = ResourceLocation.fromNamespaceAndPath(
                    id.getNamespace(), id.getPath() + "_level" + (i + 1));
            BuildingType extra = decode.apply(childId, copy);
            if (extra.sizeX != primary.sizeX || extra.sizeY != primary.sizeY || extra.sizeZ != primary.sizeZ) {
                throw new IllegalArgumentException("level " + (i + 1) + " size differs from level 1");
            }
            if (extra.coreX != primary.coreX || extra.coreY != primary.coreY || extra.coreZ != primary.coreZ
                    || extra.anchorX != primary.anchorX || extra.anchorY != primary.anchorY
                    || extra.anchorZ != primary.anchorZ) {
                throw new IllegalArgumentException("level " + (i + 1) + " moves the building origin or anchor");
            }
            grids.add(extra.layers);
            steps.add(extra.buildSteps);
        }
        primary.levelLayers = List.copyOf(grids);
        primary.levelSteps = List.copyOf(steps);
        return primary;
    }

    private static BuildingType parseSingle(ResourceLocation id, JsonObject json) {
        BuildingType type = decodeLayerSet(id, json);
        // Every blueprint — including future datapack additions — must pass hard checks.
        BlueprintValidator.Report report = BlueprintValidator.validate(id, type);
        if (!report.ok()) {
            // Built-in designs come from the hand-off packs and are authoritative; the legacy
            // hard checks only warn now. Only JSON/layer/size parsing can still reject a blueprint.
            Civitas.LOGGER.warn("Blueprint {} has legacy validator findings (loaded anyway): {}",
                    id, report.errors());
        }
        return type;
    }

    static BuildingType decodeLayerSet(ResourceLocation id, JsonObject json) {
        String name = string(json, "name", id.getPath());
        String description = string(json, "description", "");
        String category = string(json, "category", "misc");
        String kind = string(json, "kind", kindOf(id));
        int housing = integer(json, "housing", 0);
        int priority = integer(json, "priority", 50);
        boolean storage = bool(json, "storage", false);
        boolean foodSource = bool(json, "food_source", false);
        int maxLevel = Math.max(1, integer(json, "max_level", 3));
        int housingPerLevel = Math.max(0, integer(json, "housing_per_level", 0));
        boolean lodging = bool(json, "lodging", false)
                || "lodging".equalsIgnoreCase(category);
        Era era = Era.parse(string(json, "era", "primitive"));
        int blueprintVersion = Math.max(1, integer(json, "blueprint_version", 1));
        int historicalValue = integer(json, "historical_value", 0);

        Map<ResourceLocation, Integer> jobBonus = new LinkedHashMap<>();
        JsonObject bonusJson = json.getAsJsonObject("job_bonus_per_level");
        if (bonusJson != null) {
            for (Map.Entry<String, JsonElement> entry : bonusJson.entrySet()) {
                ResourceLocation jobId = ResourceLocation.tryParse(entry.getKey());
                int bonus = entry.getValue().getAsInt();
                if (jobId != null && bonus > 0) {
                    jobBonus.put(jobId, bonus);
                }
            }
        }

        JsonArray layerArray = json.getAsJsonArray("layers");
        if (layerArray == null || layerArray.isEmpty()) {
            throw new IllegalArgumentException("layers is empty");
        }
        int sizeY = layerArray.size();
        List<String[]> rawLayers = new ArrayList<>();
        int sizeX = -1;
        int sizeZ = -1;
        for (int y = 0; y < sizeY; y++) {
            JsonArray rows = layerArray.get(y).getAsJsonArray();
            if (rows == null || rows.isEmpty()) {
                throw new IllegalArgumentException("layer " + y + " has no rows");
            }
            int depth = rows.size();
            String[] layer = new String[depth];
            for (int z = 0; z < depth; z++) {
                layer[z] = rows.get(z).getAsString();
                if (sizeX < 0) {
                    sizeX = layer[z].length();
                } else if (layer[z].length() != sizeX) {
                    throw new IllegalArgumentException("ragged layer width at y=" + y + " z=" + z);
                }
            }
            if (sizeZ < 0) {
                sizeZ = depth;
            } else if (depth != sizeZ) {
                throw new IllegalArgumentException("ragged layer depth at y=" + y);
            }
            rawLayers.add(layer);
        }

        JsonObject sizeObj = json.has("size") && json.get("size").isJsonArray() ? null : null;
        if (json.has("size")) {
            JsonArray size = json.getAsJsonArray("size");
            if (size != null && size.size() == 3) {
                int declaredX = size.get(0).getAsInt();
                int declaredY = size.get(1).getAsInt();
                int declaredZ = size.get(2).getAsInt();
                if (declaredX != sizeX || declaredY != sizeY || declaredZ != sizeZ) {
                    throw new IllegalArgumentException("size " + size + " does not match layers "
                            + sizeX + "x" + sizeY + "x" + sizeZ);
                }
            }
        }

        JsonObject paletteJson = json.getAsJsonObject("palette");
        if (paletteJson == null) {
            throw new IllegalArgumentException("palette missing");
        }
        Map<Character, BlockState> palette = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : paletteJson.entrySet()) {
            if (entry.getKey().isEmpty()) {
                continue;
            }
            char key = entry.getKey().charAt(0);
            ResourceLocation blockId = ResourceLocation.tryParse(entry.getValue().getAsString());
            Block block = blockId == null ? null : BuiltInRegistries.BLOCK.get(blockId);
            if (block == null) {
                Civitas.LOGGER.warn("Building {}: unknown block {}, using air", id, entry.getValue());
                block = Blocks.AIR;
            }
            palette.put(key, block.defaultBlockState());
        }

        JsonObject origin = json.getAsJsonObject("origin");
        JsonObject anchor = json.getAsJsonObject("anchor");
        if (origin == null || anchor == null) {
            throw new IllegalArgumentException("blueprint requires origin and functional anchor");
        }
        int coreX = origin.get("x").getAsInt();
        int coreY = origin.get("y").getAsInt();
        int coreZ = origin.get("z").getAsInt();
        int anchorX = anchor.get("x").getAsInt();
        int anchorY = anchor.get("y").getAsInt();
        int anchorZ = anchor.get("z").getAsInt();
        if (coreX < 0 || coreX >= sizeX || coreY < 0 || coreY >= sizeY || coreZ < 0 || coreZ >= sizeZ
                || anchorX < 0 || anchorX >= sizeX || anchorY < 0 || anchorY >= sizeY || anchorZ < 0 || anchorZ >= sizeZ) {
            throw new IllegalArgumentException("origin or anchor is outside blueprint bounds");
        }
        char anchorChar = rawLayers.get(anchorY)[anchorZ].charAt(anchorX);
        if (anchorChar == 'C' || isAirChar(anchorChar) || !palette.containsKey(anchorChar)) {
            throw new IllegalArgumentException("anchor does not point to a real block");
        }

        Map<String, Integer> materials = parseCountMap(json.getAsJsonObject("materials"));
        Map<ResourceLocation, Integer> jobs = new LinkedHashMap<>();
        JsonObject jobJson = json.getAsJsonObject("jobs");
        if (jobJson != null) {
            for (Map.Entry<String, JsonElement> entry : jobJson.entrySet()) {
                ResourceLocation jobId = ResourceLocation.tryParse(entry.getKey());
                if (jobId != null && entry.getValue().getAsInt() > 0) {
                    jobs.put(jobId, entry.getValue().getAsInt());
                }
            }
        }

        BuildingType type = new BuildingType(id, kind, name, description, category, sizeX, sizeY, sizeZ,
                coreX, coreY, coreZ, anchorX, anchorY, anchorZ,
                rawLayers.toArray(new String[0][]), palette,
                materials, jobs, housing, priority, storage, foodSource,
                maxLevel, Collections.unmodifiableMap(jobBonus), housingPerLevel, lodging,
                bool(json, "open_plot", false), era, blueprintVersion, historicalValue);
        return type;
    }

    private List<BlockPos> findContainerPositions() {
        List<BlockPos> result = new ArrayList<>();
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    char ch = layers[y][z].charAt(x);
                    BlockState state = palette.get(ch);
                    if (state != null && (state.is(Blocks.BARREL) || state.is(Blocks.CHEST)
                            || state.is(Blocks.TRAPPED_CHEST))) {
                        result.add(new BlockPos(x, y, z));
                    }
                }
            }
        }
        return List.copyOf(result);
    }

    private Map<String, Integer> collectBuildMaterials() {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (BuildStep step : buildSteps) {
            if (step.requiredItem() != null && !step.requiredItem().isBlank()) {
                result.merge(step.requiredItem(), 1, Integer::sum);
                if (step.state().is(Blocks.POTTED_POPPY)) result.merge("minecraft:poppy", 1, Integer::sum);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private List<BuildStep> createBuildSteps() {
        List<BuildStep> steps = new ArrayList<>();
        Set<Long> doorColumns = new LinkedHashSet<>();
        List<BuildStep> hanging = List.of();
        for (int y = 0; y < sizeY; y++) {
            List<BuildStep> below = hanging;
            hanging = new ArrayList<>();
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    char ch = layers[y][z].charAt(x);
                    if (isAirChar(ch)) {
                        continue;
                    }
                    BlockState state = palette.get(ch);
                    if (state == null || state.isAir()) {
                        continue;
                    }
                    if (state.getBlock() instanceof DoorBlock) {
                        long column = ((long) x << 32) | (z & 0xffffffffL);
                        if (!doorColumns.add(column)) {
                            continue;
                        }
                        steps.add(new BuildStep(x, y, z, state, doorItem(state), true));
                        continue;
                    }
                    var step = new BuildStep(x, y, z, state, requiredItemFor(state), false);
                    // Lamp positions are authored below their beams. Finish the
                    // supporting course before fitting each hanging lantern.
                    if (state.is(Blocks.LANTERN) && blueprintVersion >= 27 && "town_hall".equals(kind)
                            && stateAt(x, y - 1, z).isAir() && stateAt(x, y + 1, z)
                            .isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, Direction.DOWN, SupportType.CENTER)) {
                        hanging.add(new BuildStep(x, y, z, state.setValue(LanternBlock.HANGING, true),
                                step.requiredItem(), false));
                    } else steps.add(step);
                }
            }
            steps.addAll(below);
        }
        steps.addAll(hanging);
        return List.copyOf(steps);
    }

    private static String doorItem(BlockState state) {
        Item item = state.getBlock().asItem();
        return item == Blocks.AIR.asItem() ? "minecraft:oak_door"
                : BuiltInRegistries.ITEM.getKey(item).toString();
    }

    public static String requiredItemFor(BlockState state) {
        Block block = state.getBlock();
        // Station desks are built from an ordinary lectern, so existing stock and crafting chains still apply.
        if (block instanceof com.civitas.block.StationBlock) return "minecraft:lectern";
        if (block == Blocks.POTTED_POPPY) return "minecraft:flower_pot";
        if (block == Blocks.WATER) {
            return "minecraft:water_bucket";
        }
        if (block == Blocks.FARMLAND) {
            return "minecraft:dirt";
        }
        if (block == Blocks.WHEAT) {
            return "minecraft:wheat_seeds";
        }
        Item item = block.asItem();
        if (item == Blocks.AIR.asItem()) {
            return null;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        return id == null ? null : id.toString();
    }

    public static boolean isAirChar(char ch) {
        return ch == '.' || ch == ' ' || ch == '_';
    }

    private static Map<String, Integer> parseCountMap(JsonObject object) {
        Map<String, Integer> result = new LinkedHashMap<>();
        if (object == null) {
            return result;
        }
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            int count = entry.getValue().getAsInt();
            if (count > 0) {
                result.put(entry.getKey(), count);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static String string(JsonObject json, String key, String fallback) {
        return json.has(key) ? json.get(key).getAsString() : fallback;
    }

    private static int integer(JsonObject json, String key, int fallback) {
        return json.has(key) ? json.get(key).getAsInt() : fallback;
    }

    private static boolean bool(JsonObject json, String key, boolean fallback) {
        return json.has(key) ? json.get(key).getAsBoolean() : fallback;
    }

    public ResourceLocation id() {
        return id;
    }

    public String kind() {
        return kind;
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public String category() {
        return category;
    }

    public int sizeX() {
        return sizeX;
    }

    public int sizeY() {
        return sizeY;
    }

    public int sizeZ() {
        return sizeZ;
    }

    public int coreX() {
        return coreX;
    }

    public int coreY() {
        return coreY;
    }

    public int coreZ() {
        return coreZ;
    }

    public int anchorX() { return anchorX; }
    public int anchorY() { return anchorY; }
    public int anchorZ() { return anchorZ; }

    public Map<String, Integer> materials() {
        return materials;
    }

    public Map<ResourceLocation, Integer> jobs() {
        return jobs;
    }

    public int housing() {
        return housing;
    }

    public int priority() {
        return priority;
    }

    public boolean storage() {
        return storage;
    }

    public boolean foodSource() {
        return foodSource;
    }

    public int maxLevel() {
        return maxLevel;
    }

    public Map<ResourceLocation, Integer> jobBonus() {
        return jobBonus;
    }

    public int housingPerLevel() {
        return housingPerLevel;
    }

    public boolean lodging() {
        return lodging;
    }

    /** Authored street frontage: no permanent perimeter after construction. */
    public boolean openPlot() {
        return openPlot;
    }

    public Era era() {
        return era;
    }

    public int blueprintVersion() {
        return blueprintVersion;
    }

    public int historicalValue() {
        return historicalValue;
    }

    /** Footprint area used for land pricing. */
    public int footprintArea() {
        return sizeX * sizeZ;
    }

    public List<BlockPos> containerPositions() {
        return containerPositions;
    }

    /** Actual item bill derived from the blocks the builder will place, never a magic number. */
    public Map<String, Integer> buildMaterials() {
        return buildMaterials;
    }

    public Map<ResourceLocation, Integer> effectiveJobs(int level) {
        int extra = Math.max(0, level - 1);
        Map<ResourceLocation, Integer> result = new LinkedHashMap<>();
        for (Map.Entry<ResourceLocation, Integer> entry : jobs.entrySet()) {
            int bonus = jobBonus.getOrDefault(entry.getKey(), 0);
            result.put(entry.getKey(), entry.getValue() + extra * bonus);
        }
        return result;
    }

    public int effectiveHousing(int level) {
        return housing + Math.max(0, level - 1) * housingPerLevel;
    }

    public List<BuildStep> buildSteps() {
        return buildSteps(1);
    }

    /** Level is 1-based. Missing higher levels fall back to the top authored level. */
    public List<BuildStep> buildSteps(int level) {
        if (levelSteps.isEmpty()) {
            return buildSteps;
        }
        int index = Math.max(0, Math.min(levelSteps.size() - 1, level - 1));
        return levelSteps.get(index);
    }

    public int authoredLevels() {
        return levelSteps.isEmpty() ? 1 : levelSteps.size();
    }

    public String[][] layers() {
        return layers;
    }

    public Map<Character, BlockState> palette() {
        return palette;
    }

    public BlockState stateAt(int x, int y, int z) {
        return stateAt(1, x, y, z);
    }

    public BlockState stateAt(int level, int x, int y, int z) {
        if (x < 0 || x >= sizeX || y < 0 || y >= sizeY || z < 0 || z >= sizeZ) {
            return Blocks.AIR.defaultBlockState();
        }
        String[][] grid = layers;
        if (!levelLayers.isEmpty()) {
            int index = Math.max(0, Math.min(levelLayers.size() - 1, level - 1));
            grid = levelLayers.get(index);
        }
        if (y >= grid.length || z >= grid[y].length || x >= grid[y][z].length()) {
            return Blocks.AIR.defaultBlockState();
        }
        char ch = grid[y][z].charAt(x);
        BlockState state = palette.get(ch);
        return state == null ? Blocks.AIR.defaultBlockState() : state;
    }

    public boolean isCore(int x, int y, int z) {
        return x == coreX && y == coreY && z == coreZ;
    }

    public boolean isAnchor(int x, int y, int z) {
        return x == anchorX && y == anchorY && z == anchorZ;
    }

    public int widthForFacing(int facing) {
        return (facing & 1) == 0 ? sizeX : sizeZ;
    }

    public int depthForFacing(int facing) {
        return (facing & 1) == 0 ? sizeZ : sizeX;
    }

    /**
     * Rotate local coordinates into world footprint coordinates.
     * facing: 0=south (+Z), 1=east (+X), 2=north (-Z), 3=west (-X)
     */
    public int[] rotate(int localX, int localZ, int facing) {
        return switch (facing & 3) {
            case 1 -> new int[]{localZ, sizeX - 1 - localX};
            case 2 -> new int[]{sizeX - 1 - localX, sizeZ - 1 - localZ};
            case 3 -> new int[]{sizeZ - 1 - localZ, localX};
            default -> new int[]{localX, localZ};
        };
    }

    /** Inverse of {@link #rotate}: world offset from the origin back to blueprint coordinates. */
    public int[] unrotate(int worldX, int worldZ, int facing) {
        return switch (facing & 3) {
            case 1 -> new int[]{sizeX - 1 - worldZ, worldX};
            case 2 -> new int[]{sizeX - 1 - worldX, sizeZ - 1 - worldZ};
            case 3 -> new int[]{worldZ, sizeZ - 1 - worldX};
            default -> new int[]{worldX, worldZ};
        };
    }

    public int[] rotateSize(int facing) {
        return (facing & 1) == 0 ? new int[]{sizeX, sizeZ} : new int[]{sizeZ, sizeX};
    }

    public BlockPos rotateCore(int originX, int originY, int originZ, int facing) {
        int[] p = rotate(coreX, coreZ, facing);
        return new BlockPos(originX + p[0], originY + coreY, originZ + p[1]);
    }

    public BlockPos rotateAnchor(int originX, int originY, int originZ, int facing) {
        int[] p = rotate(anchorX, anchorZ, facing);
        return new BlockPos(originX + p[0], originY + anchorY, originZ + p[1]);
    }

    public record BuildStep(int x, int y, int z, BlockState state, String requiredItem, boolean door) {
    }
}
