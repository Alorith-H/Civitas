package com.civitas.entity;

import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Maps blueprint needs to a MineColonies-like supply chain: craft from
 * ingredients, smelt ores/sand, or forage the wild — recursively.
 */
public final class MaterialGatherer {
    public enum ToolNeed {
        NONE,
        AXE,
        PICKAXE,
        SHOVEL
    }

    public enum SupplyStep {
        HAVE,
        CRAFT,
        SMELT,
        GATHER
    }

    public record Spec(String itemId, ToolNeed tool, boolean logToPlanks) {
    }

    /**
     * Next action toward {@code neededItemId}.
     * {@code actionItemId} is what to gather/smelt/craft into.
     */
    public record SupplyPlan(SupplyStep step, String neededItemId, String actionItemId, ToolNeed tool) {
    }

    public record Ingredient(String itemId, int count) {
    }

    private MaterialGatherer() {
    }

    public static Spec resolve(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return null;
        }
        String path = pathOf(itemId);
        if (path.endsWith("_log") || path.endsWith("_stem") || path.equals("bamboo_block")) {
            return new Spec(itemId, ToolNeed.AXE, false);
        }
        if (path.endsWith("_planks") || path.endsWith("_stairs") || path.endsWith("_slab")
                || path.endsWith("_fence") || path.endsWith("_fence_gate") || path.endsWith("_door")
                || path.endsWith("_trapdoor") || path.endsWith("_sign") || path.equals("stick")) {
            String wood = path.equals("stick") ? "oak" : woodPrefix(path);
            return new Spec("minecraft:" + wood + "_log", ToolNeed.AXE, true);
        }
        if (path.equals("cobblestone") || path.equals("stone") || path.equals("andesite")
                || path.equals("diorite") || path.equals("granite") || path.equals("deepslate")
                || path.equals("cobbled_deepslate") || path.startsWith("stone_brick")
                || path.startsWith("deepslate_") || path.equals("smooth_stone")) {
            return new Spec(itemId, ToolNeed.PICKAXE, false);
        }
        if (path.equals("dirt") || path.equals("grass_block") || path.equals("coarse_dirt")
                || path.equals("rooted_dirt") || path.equals("mud")) {
            return new Spec("minecraft:dirt", ToolNeed.SHOVEL, false);
        }
        if (path.equals("sand") || path.equals("red_sand") || path.equals("gravel")
                || path.equals("clay") || path.equals("glass") || path.equals("glass_pane")) {
            return new Spec(path.equals("glass") || path.equals("glass_pane") ? "minecraft:sand" : itemId,
                    ToolNeed.SHOVEL, false);
        }
        if (path.equals("coal") || path.equals("raw_iron") || path.equals("raw_copper")
                || path.equals("raw_gold") || path.equals("iron_ingot") || path.equals("copper_ingot")
                || path.equals("gold_ingot") || path.equals("redstone") || path.equals("lapis_lazuli")
                || path.equals("diamond")) {
            return new Spec(itemId, ToolNeed.PICKAXE, false);
        }
        return new Spec(itemId, ToolNeed.PICKAXE, false);
    }

    /** Craft bill for one craft operation producing the needed item. Empty = gather/smelt leaf. */
    public static List<Ingredient> craftIngredients(String itemId) {
        List<Ingredient> list = new ArrayList<>();
        if (itemId == null || itemId.isBlank()) {
            return list;
        }
        String need = pathOf(itemId);
        String wood = woodPrefix(need);
        String planks = "minecraft:" + wood + "_planks";
        String sticks = "minecraft:stick";
        if (need.endsWith("_planks")) {
            list.add(new Ingredient("minecraft:" + wood + "_log", 1));
            return list;
        }
        if (need.equals("stick")) {
            list.add(new Ingredient("minecraft:oak_planks", 2));
            return list;
        }
        if (need.equals("crafting_table")) {
            list.add(new Ingredient(planks, 4));
            return list;
        }
        if (need.equals("chest")) {
            list.add(new Ingredient(planks, 8));
            return list;
        }
        if (need.equals("furnace")) {
            list.add(new Ingredient("minecraft:cobblestone", 8));
            return list;
        }
        if (need.endsWith("_fence")) {
            list.add(new Ingredient(planks, 4));
            list.add(new Ingredient(sticks, 2));
            return list;
        }
        if (need.endsWith("_fence_gate")) {
            list.add(new Ingredient(planks, 4));
            list.add(new Ingredient(sticks, 2));
            return list;
        }
        if (need.endsWith("_stairs")) {
            list.add(new Ingredient(planks, 6));
            return list;
        }
        if (need.endsWith("_slab")) {
            list.add(new Ingredient(planks, 3));
            return list;
        }
        if (need.endsWith("_door")) {
            list.add(new Ingredient(planks, 6));
            return list;
        }
        if (need.endsWith("_trapdoor")) {
            list.add(new Ingredient(planks, 6));
            return list;
        }
        if (need.endsWith("_sign")) {
            list.add(new Ingredient(planks, 6));
            list.add(new Ingredient(sticks, 1));
            return list;
        }
        if (need.equals("glass_pane")) {
            list.add(new Ingredient("minecraft:glass", 6));
            return list;
        }
        if (need.equals("stone_bricks") || need.startsWith("stone_brick")) {
            list.add(new Ingredient("minecraft:cobblestone", 4));
            return list;
        }
        return list;
    }

    /** Smelt input for items that need a furnace/campfire step. */
    public static String smeltInputOf(String itemId) {
        if (itemId == null) {
            return null;
        }
        return switch (pathOf(itemId)) {
            case "iron_ingot" -> "minecraft:raw_iron";
            case "copper_ingot" -> "minecraft:raw_copper";
            case "gold_ingot" -> "minecraft:raw_gold";
            case "glass" -> "minecraft:sand";
            case "smooth_stone" -> "minecraft:cobblestone";
            case "stone" -> "minecraft:cobblestone";
            case "charcoal" -> "minecraft:oak_log";
            default -> null;
        };
    }

    /**
     * Walk the craft/smelt tree and return the next concrete action.
     * Depth-limited to avoid cycles.
     */
    public static SupplyPlan planSupply(CitizenEntity citizen, String neededItemId) {
        return planSupply(citizen, neededItemId, 0, new LinkedHashMap<>());
    }

    private static SupplyPlan planSupply(CitizenEntity citizen, String neededItemId, int depth,
                                        Map<String, Boolean> visiting) {
        if (neededItemId == null || neededItemId.isBlank() || depth > 8) {
            return new SupplyPlan(SupplyStep.GATHER, neededItemId, neededItemId, ToolNeed.NONE);
        }
        if (Boolean.TRUE.equals(visiting.get(neededItemId))) {
            Spec spec = resolve(neededItemId);
            return new SupplyPlan(SupplyStep.GATHER, neededItemId,
                    spec == null ? neededItemId : spec.itemId(),
                    spec == null ? ToolNeed.NONE : spec.tool());
        }
        visiting.put(neededItemId, true);
        if (citizen.countItem(neededItemId) > 0) {
            return new SupplyPlan(SupplyStep.HAVE, neededItemId, neededItemId, ToolNeed.NONE);
        }

        // Already holding craftable ingredients? Prefer craft.
        List<Ingredient> recipe = craftIngredients(neededItemId);
        if (!recipe.isEmpty()) {
            boolean allHave = true;
            for (Ingredient ing : recipe) {
                if (citizen.countItem(ing.itemId()) < ing.count()) {
                    allHave = false;
                    SupplyPlan child = planSupply(citizen, ing.itemId(), depth + 1, visiting);
                    if (child.step() != SupplyStep.HAVE) {
                        return child;
                    }
                }
            }
            if (allHave) {
                return new SupplyPlan(SupplyStep.CRAFT, neededItemId, neededItemId, ToolNeed.NONE);
            }
            // Missing ingredient already returned above when not HAVE.
            for (Ingredient ing : recipe) {
                if (citizen.countItem(ing.itemId()) < ing.count()) {
                    return planSupply(citizen, ing.itemId(), depth + 1, visiting);
                }
            }
        }

        String smeltIn = smeltInputOf(neededItemId);
        if (smeltIn != null) {
            if (citizen.countItem(smeltIn) > 0) {
                return new SupplyPlan(SupplyStep.SMELT, neededItemId, smeltIn, ToolNeed.NONE);
            }
            return planSupply(citizen, smeltIn, depth + 1, visiting);
        }

        Spec spec = resolve(neededItemId);
        String gatherId = spec == null ? neededItemId : spec.itemId();
        ToolNeed tool = spec == null ? ToolNeed.NONE : spec.tool();
        // If resolve redirects (e.g. fence → log) but we still need the crafted item, gather the leaf.
        if (!gatherId.equals(neededItemId) && !craftIngredients(neededItemId).isEmpty()) {
            return planSupply(citizen, gatherId, depth + 1, visiting);
        }
        return new SupplyPlan(SupplyStep.GATHER, neededItemId, gatherId, tool);
    }

    /** 0 = no progress, 1 = crafted, 2 = one smelt (caller should wait). */
    public static int advanceInventorySteps(CitizenEntity citizen, String neededItemId) {
        int result = 0;
        for (int i = 0; i < 12; i++) {
            if (citizen.countItem(neededItemId) > 0) {
                return result;
            }
            SupplyPlan plan = planSupply(citizen, neededItemId);
            if (plan.step() == SupplyStep.CRAFT) {
                if (tryFieldCraft(citizen, neededItemId)) {
                    result = 1;
                    continue;
                }
                break;
            }
            if (plan.step() == SupplyStep.SMELT) {
                if (tryFieldSmelt(citizen, neededItemId)) {
                    return 2;
                }
                break;
            }
            break;
        }
        return result;
    }

    /** Craft/smelt repeatedly from inventory toward the need. Returns true if any progress. */
    public static boolean advanceInventory(CitizenEntity citizen, String neededItemId) {
        return advanceInventorySteps(citizen, neededItemId) > 0;
    }

    public static boolean hasFuel(CitizenEntity citizen) {
        return citizen.countItem("minecraft:coal") > 0
                || citizen.countItem("minecraft:charcoal") > 0
                || citizen.countItem("minecraft:oak_planks") > 0
                || citizen.countItem("minecraft:spruce_planks") > 0
                || citizen.countItem("minecraft:birch_planks") > 0
                || citizen.countItem("minecraft:stick") > 0
                || citizen.countItem("minecraft:oak_log") > 0;
    }

    public static boolean needsCraftingTable(String itemId) {
        String need = pathOf(itemId);
        if (need.endsWith("_planks") || need.equals("stick") || need.equals("crafting_table")) {
            return false;
        }
        return !craftIngredients(itemId).isEmpty();
    }

    public static boolean nearBlock(CitizenEntity citizen, net.minecraft.world.level.block.Block block, int radius) {
        if (citizen == null || !(citizen.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return false;
        }
        BlockPos origin = citizen.blockPosition();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -2; dy <= 3; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (level.getBlockState(origin.offset(dx, dy, dz)).is(block)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static boolean tryFieldSmelt(CitizenEntity citizen, String neededItemId) {
        String input = smeltInputOf(neededItemId);
        if (input == null || citizen.countItem(input) <= 0) {
            return false;
        }
        if (!nearBlock(citizen, Blocks.FURNACE, 8)) {
            return false;
        }
        if (!consumeOneFuel(citizen)) {
            return false;
        }
        Item out = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(neededItemId));
        if (out == null || out == Items.AIR) {
            return false;
        }
        citizen.removeItem(input, 1);
        citizen.addItem(new ItemStack(out, 1));
        return true;
    }

    private static boolean consumeOneFuel(CitizenEntity citizen) {
        for (String fuel : java.util.List.of("minecraft:coal", "minecraft:charcoal",
                "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks",
                "minecraft:stick", "minecraft:oak_log", "minecraft:spruce_log", "minecraft:birch_log")) {
            if (citizen.countItem(fuel) > 0) {
                citizen.removeItem(fuel, 1);
                return true;
            }
        }
        return false;
    }

    public static BlockPos findTarget(ServerLevel level, Town town, String itemId, BlockPos origin, int radius) {
        Spec spec = resolve(itemId);
        if (spec == null || level == null || origin == null) {
            return null;
        }
        // Gather the leaf resource (logs for planks, ore for ingots, sand for glass…).
        String gatherId = spec.itemId();
        String smeltIn = smeltInputOf(itemId);
        if (smeltIn != null) {
            gatherId = smeltIn;
            spec = resolve(smeltIn);
            if (spec == null) {
                return null;
            }
        }
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        int r = Math.max(8, Math.min(48, radius));
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                if (dx * dx + dz * dz > r * r) {
                    continue;
                }
                int x = origin.getX() + dx;
                int z = origin.getZ() + dz;
                if (!level.hasChunkAt(new BlockPos(x, origin.getY(), z))) {
                    continue;
                }
                BlockPos column = closestMatch(level, town, spec, gatherId, x, z, origin);
                if (column != null) {
                    double dist = column.distSqr(origin);
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = column;
                    }
                }
            }
        }
        return best;
    }

    /** One column, used while a citizen walks the search ring a few cells per tick. */
    public static BlockPos columnTarget(ServerLevel level, Town town, String itemId, int x, int z) {
        Spec spec = resolve(itemId);
        if (spec == null || level == null) {
            return null;
        }
        String gatherId = spec.itemId();
        String smeltIn = smeltInputOf(itemId);
        if (smeltIn != null) {
            gatherId = smeltIn;
            spec = resolve(smeltIn);
            if (spec == null) {
                return null;
            }
        }
        if (!level.hasChunkAt(new BlockPos(x, 64, z))) {
            return null;
        }
        return closestMatch(level, town, spec, gatherId, x, z, new BlockPos(x, surfaceY(level, x, z), z));
    }

    private static int surfaceY(ServerLevel level, int x, int z) {
        return TownStructures.surfaceY(level, x, z);
    }

    /** Nearest matching block in the column, not the highest one hidden in the canopy. */
    private static BlockPos closestMatch(ServerLevel level, Town town, Spec spec, String gatherId,
                                         int x, int z, BlockPos origin) {
        if (!level.hasChunkAt(new BlockPos(x, 64, z))) {
            return null;
        }
        int surface = TownStructures.surfaceY(level, x, z);
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int y = surface + 6; y >= surface - 24 && y >= level.getMinBuildHeight(); y--) {
            BlockPos pos = new BlockPos(x, y, z);
            if (TownStructures.gatherForbidden(level, town, pos)) {
                continue;
            }
            if (!matchesGatherBlock(level.getBlockState(pos), spec, gatherId)) {
                continue;
            }
            double dist = pos.distSqr(origin);
            if (dist < bestDist) {
                bestDist = dist;
                best = pos;
            }
        }
        return best;
    }

    public static boolean matchesGatherBlock(BlockState state, Spec spec, String wantedItemId) {
        if (state == null || state.isAir() || spec == null) {
            return false;
        }
        Block block = state.getBlock();
        String wanted = pathOf(wantedItemId);
        String gather = pathOf(spec.itemId());

        if (spec.tool() == ToolNeed.AXE || gather.endsWith("_log") || gather.endsWith("_stem")) {
            if (!state.is(BlockTags.LOGS)) {
                return false;
            }
            String blockPath = BuiltInRegistries.BLOCK.getKey(block).getPath();
            String wood = woodPrefix(gather);
            return blockPath.startsWith(wood) || wood.equals("oak");
        }
        if (gather.equals("dirt")) {
            return block == Blocks.DIRT || block == Blocks.GRASS_BLOCK || block == Blocks.COARSE_DIRT
                    || block == Blocks.ROOTED_DIRT || block == Blocks.PODZOL || block == Blocks.MUD;
        }
        if (gather.equals("sand")) {
            return block == Blocks.SAND || block == Blocks.RED_SAND;
        }
        if (gather.equals("gravel")) {
            return block == Blocks.GRAVEL;
        }
        if (gather.equals("clay")) {
            return block == Blocks.CLAY;
        }
        if (wanted.equals("cobblestone") || gather.equals("cobblestone") || gather.equals("stone")
                || gather.equals("smooth_stone")) {
            return block == Blocks.STONE || block == Blocks.COBBLESTONE || block == Blocks.DEEPSLATE
                    || block == Blocks.COBBLED_DEEPSLATE || block == Blocks.ANDESITE;
        }
        if (wanted.startsWith("stone_brick")) {
            return block == Blocks.STONE || block == Blocks.COBBLESTONE || block == Blocks.STONE_BRICKS
                    || block == Blocks.SMOOTH_STONE || block == Blocks.ANDESITE;
        }
        if (gather.equals("andesite")) {
            return block == Blocks.ANDESITE || block == Blocks.STONE;
        }
        if (wanted.equals("coal") || gather.equals("coal")) {
            return block == Blocks.COAL_ORE || block == Blocks.DEEPSLATE_COAL_ORE;
        }
        if (wanted.contains("iron") || gather.contains("iron")) {
            return block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE;
        }
        if (wanted.contains("copper") || gather.contains("copper")) {
            return block == Blocks.COPPER_ORE || block == Blocks.DEEPSLATE_COPPER_ORE;
        }
        if (wanted.contains("gold") || gather.contains("gold")) {
            return block == Blocks.GOLD_ORE || block == Blocks.DEEPSLATE_GOLD_ORE;
        }
        if (wanted.equals("redstone")) {
            return block == Blocks.REDSTONE_ORE || block == Blocks.DEEPSLATE_REDSTONE_ORE;
        }
        if (wanted.equals("lapis_lazuli")) {
            return block == Blocks.LAPIS_ORE || block == Blocks.DEEPSLATE_LAPIS_ORE;
        }
        if (wanted.equals("diamond")) {
            return block == Blocks.DIAMOND_ORE || block == Blocks.DEEPSLATE_DIAMOND_ORE;
        }
        if (wanted.equals("raw_iron") || gather.equals("raw_iron")) {
            return block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE;
        }
        ResourceLocation blockItem = BuiltInRegistries.ITEM.getKey(block.asItem());
        return blockItem != null && blockItem.toString().equals(spec.itemId());
    }

    public static ItemStack convertTowardNeed(String neededItemId, ItemStack raw) {
        if (raw.isEmpty() || neededItemId == null) {
            return raw;
        }
        Spec spec = resolve(neededItemId);
        String need = pathOf(neededItemId);
        String got = BuiltInRegistries.ITEM.getKey(raw.getItem()).getPath();
        if (need.equals(got)) {
            return raw;
        }
        // Ore drops → raw metals when needing ingots.
        if (need.equals("iron_ingot") || need.equals("raw_iron")) {
            if (got.equals("raw_iron") || got.equals("iron_ore") || got.equals("deepslate_iron_ore")) {
                return new ItemStack(Items.RAW_IRON, Math.max(1, raw.getCount()));
            }
        }
        if (need.equals("copper_ingot") || need.equals("raw_copper")) {
            if (got.contains("copper")) {
                return new ItemStack(Items.RAW_COPPER, Math.max(1, raw.getCount()));
            }
        }
        if (need.equals("gold_ingot") || need.equals("raw_gold")) {
            if (got.contains("gold") && !got.contains("nugget")) {
                return new ItemStack(Items.RAW_GOLD, Math.max(1, raw.getCount()));
            }
        }
        if ((need.equals("glass") || need.equals("glass_pane") || need.equals("sand"))
                && (got.equals("sand") || got.equals("red_sand"))) {
            return new ItemStack(Items.SAND, raw.getCount());
        }
        if (got.endsWith("_log") || got.endsWith("_stem")) {
            return raw;
        }
        if ((need.equals("cobblestone") || need.startsWith("stone_brick") || need.equals("smooth_stone")
                || need.equals("stone"))
                && (got.equals("stone") || got.equals("cobblestone") || got.equals("deepslate")
                || got.equals("cobbled_deepslate"))) {
            return new ItemStack(Items.COBBLESTONE, raw.getCount());
        }
        if (need.equals("dirt") && (got.equals("dirt") || got.equals("grass_block"))) {
            return new ItemStack(Items.DIRT, raw.getCount());
        }
        return raw;
    }

    public static boolean tryFieldCraft(CitizenEntity citizen, String neededItemId) {
        if (neededItemId == null) {
            return false;
        }
        String need = pathOf(neededItemId);
        String wood = woodPrefix(need);
        String planks = "minecraft:" + wood + "_planks";
        if (needsCraftingTable(neededItemId) && !nearBlock(citizen, Blocks.CRAFTING_TABLE, 6)) {
            return false;
        }
        if (need.equals("crafting_table")) {
            String plankId = firstPlanksHeld(citizen);
            if (plankId == null || citizen.countItem(plankId) < 4) {
                return false;
            }
            citizen.removeItem(plankId, 4);
            citizen.addItem(new ItemStack(Items.CRAFTING_TABLE, 1));
            return true;
        }
        if (need.equals("chest")) {
            String plankId = firstPlanksHeld(citizen);
            if (plankId == null || citizen.countItem(plankId) < 8) {
                return false;
            }
            citizen.removeItem(plankId, 8);
            citizen.addItem(new ItemStack(Items.CHEST, 1));
            return true;
        }
        if (need.equals("furnace")) {
            if (citizen.countItem("minecraft:cobblestone") < 8) {
                return false;
            }
            citizen.removeItem("minecraft:cobblestone", 8);
            citizen.addItem(new ItemStack(Items.FURNACE, 1));
            return true;
        }

        if (need.endsWith("_planks")) {
            String logId = "minecraft:" + wood + "_log";
            if (citizen.countItem(logId) < 1) {
                // Accept any matching log already converted naming.
                for (String alt : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
                        "mangrove", "cherry")) {
                    if (citizen.countItem("minecraft:" + alt + "_log") > 0) {
                        logId = "minecraft:" + alt + "_log";
                        wood = alt;
                        planks = "minecraft:" + alt + "_planks";
                        break;
                    }
                }
            }
            if (citizen.countItem(logId) < 1) {
                return false;
            }
            citizen.removeItem(logId, 1);
            Item out = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("minecraft", wood + "_planks"));
            citizen.addItem(new ItemStack(out == Items.AIR ? Items.OAK_PLANKS : out, 4));
            return true;
        }
        if (need.equals("stick")) {
            // Prefer any wood planks.
            String plankId = firstPlanksHeld(citizen);
            if (plankId == null || citizen.countItem(plankId) < 2) {
                return false;
            }
            citizen.removeItem(plankId, 2);
            citizen.addItem(new ItemStack(Items.STICK, 4));
            return true;
        }
        if (need.endsWith("_fence")) {
            return craftWithSticks(citizen, planks, neededItemId, 4, 2, 3);
        }
        if (need.endsWith("_fence_gate")) {
            return craftWithSticks(citizen, planks, neededItemId, 4, 2, 1);
        }
        if (need.endsWith("_stairs")) {
            return craftFromPlanks(citizen, wood + "_planks", neededItemId, 6, 4);
        }
        if (need.endsWith("_slab")) {
            return craftFromPlanks(citizen, wood + "_planks", neededItemId, 3, 6);
        }
        if (need.endsWith("_door")) {
            return craftFromPlanks(citizen, wood + "_planks", neededItemId, 6, 3);
        }
        if (need.endsWith("_trapdoor")) {
            return craftFromPlanks(citizen, wood + "_planks", neededItemId, 6, 2);
        }
        if (need.endsWith("_sign")) {
            return craftWithSticks(citizen, planks, neededItemId, 6, 1, 3);
        }
        if (need.equals("glass_pane")) {
            if (citizen.countItem("minecraft:glass") < 6) {
                return false;
            }
            citizen.removeItem("minecraft:glass", 6);
            citizen.addItem(new ItemStack(Items.GLASS_PANE, 16));
            return true;
        }
        if (need.equals("stone_bricks") || need.startsWith("stone_brick")) {
            if (citizen.countItem("minecraft:cobblestone") < 4) {
                return false;
            }
            citizen.removeItem("minecraft:cobblestone", 4);
            citizen.addItem(new ItemStack(Items.STONE_BRICKS, 4));
            return need.equals("stone_bricks") || citizen.countItem(neededItemId) > 0
                    || tryShapeStoneBrick(citizen, neededItemId);
        }
        return false;
    }

    private static boolean tryShapeStoneBrick(CitizenEntity citizen, String neededItemId) {
        if (citizen.countItem("minecraft:stone_bricks") <= 0) {
            return false;
        }
        // Stairs/slabs from stone bricks — approximate with 1:1 reshape for colony pace.
        if (pathOf(neededItemId).contains("stairs") && citizen.countItem("minecraft:stone_bricks") >= 1) {
            Item out = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(neededItemId));
            if (out != null && out != Items.AIR) {
                citizen.removeItem("minecraft:stone_bricks", 1);
                citizen.addItem(new ItemStack(out, 1));
                return true;
            }
        }
        return false;
    }

    private static String firstPlanksHeld(CitizenEntity citizen) {
        for (String wood : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
                "mangrove", "cherry")) {
            String id = "minecraft:" + wood + "_planks";
            if (citizen.countItem(id) > 0) {
                return id;
            }
        }
        return null;
    }

    private static boolean craftWithSticks(CitizenEntity citizen, String plankId, String outputId,
                                          int plankCost, int stickCost, int outputCount) {
        if (citizen.countItem(plankId) < plankCost) {
            return false;
        }
        if (citizen.countItem("minecraft:stick") < stickCost) {
            // Auto-make sticks from leftover planks if possible.
            while (citizen.countItem("minecraft:stick") < stickCost) {
                if (!tryFieldCraft(citizen, "minecraft:stick")) {
                    break;
                }
            }
        }
        if (citizen.countItem("minecraft:stick") < stickCost) {
            return false;
        }
        Item out = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(outputId));
        if (out == null || out == Items.AIR) {
            return false;
        }
        citizen.removeItem(plankId, plankCost);
        citizen.removeItem("minecraft:stick", stickCost);
        citizen.addItem(new ItemStack(out, outputCount));
        return true;
    }

    private static boolean craftFromPlanks(CitizenEntity citizen, String plankPath, String outputId,
                                          int plankCost, int outputCount) {
        String plankId = "minecraft:" + plankPath;
        if (citizen.countItem(plankId) < plankCost) {
            return false;
        }
        Item out = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(outputId));
        if (out == null || out == Items.AIR) {
            return false;
        }
        citizen.removeItem(plankId, plankCost);
        citizen.addItem(new ItemStack(out, outputCount));
        return true;
    }

    private static String pathOf(String id) {
        ResourceLocation loc = ResourceLocation.tryParse(id);
        return loc == null ? id.toLowerCase(Locale.ROOT) : loc.getPath();
    }

    private static String woodPrefix(String path) {
        if (path.startsWith("dark_oak")) {
            return "dark_oak";
        }
        if (path.startsWith("pale_oak")) {
            return "pale_oak";
        }
        int cut = path.indexOf('_');
        if (cut <= 0) {
            return "oak";
        }
        String prefix = path.substring(0, cut);
        return switch (prefix) {
            case "oak", "spruce", "birch", "jungle", "acacia", "mangrove", "cherry", "crimson",
                    "warped" -> prefix;
            default -> "oak";
        };
    }
}
