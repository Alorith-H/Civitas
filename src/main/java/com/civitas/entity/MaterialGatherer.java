package com.civitas.entity;

import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.SimpleContainer;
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
        if (path.equals("poppy")) return new Spec(itemId, ToolNeed.NONE, false);
        if (path.equals("clay_ball")) return new Spec(itemId, ToolNeed.SHOVEL, false);
        if (path.endsWith("_log") || path.endsWith("_stem") || path.equals("bamboo_block")) {
            return new Spec(itemId, ToolNeed.AXE, false);
        }
        if (path.endsWith("_planks") || path.endsWith("_stairs") || path.endsWith("_slab")
                || path.endsWith("_fence") || path.endsWith("_fence_gate") || path.endsWith("_door")
                || path.endsWith("_trapdoor") || path.endsWith("_sign") || path.equals("stick")) {
            // Only wooden shapes come from logs: cobblestone_stairs is mined, not chopped.
            String wood = path.equals("stick") ? "oak" : woodShapeOf(path);
            if (wood != null) {
                return new Spec("minecraft:" + wood + "_log", ToolNeed.AXE, true);
            }
            String shapeBase = shapeBaseOf(path);
            if (shapeBase != null) {
                Spec baseSpec = resolve(shapeBase);
                if (baseSpec != null) {
                    return baseSpec;
                }
            }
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
        if (need.equals("flower_pot")) return List.of(new Ingredient("minecraft:brick", 3));
        if (need.endsWith("_planks")) {
            list.add(new Ingredient("minecraft:" + wood + "_log", 1));
            return list;
        }
        if (need.equals("stick")) {
            list.add(new Ingredient("minecraft:oak_planks", 2));
            return list;
        }
        if (need.equals("ladder")) {
            // Vanilla ladder: 7 sticks.
            list.add(new Ingredient(sticks, 7));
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
        if (need.endsWith("_stairs") || need.endsWith("_slab")) {
            // Oak stairs are planks; cobblestone stairs are cobblestone. Treating every
            // *_stairs as 6 planks stalled houses that needed cobblestone stairs.
            boolean slab = need.endsWith("_slab");
            String woodShape = woodShapeOf(need);
            String base = woodShape != null ? "minecraft:" + woodShape + "_planks" : shapeBaseOf(need);
            if (base != null) {
                list.add(new Ingredient(base, slab ? 3 : 6));
            }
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
        if (need.equals("barrel")) {
            // Vanilla barrel: 6 planks + 2 slabs. Towns that ran out of starting stock can
            // rebuild them from lumber instead of stalling a construction site forever.
            list.add(new Ingredient(planks, 6));
            list.add(new Ingredient("minecraft:oak_slab", 2));
            return list;
        }
        if (need.equals("torch")) {
            list.add(new Ingredient(sticks, 1));
            list.add(new Ingredient("minecraft:coal", 1));
            return list;
        }
        if (need.equals("iron_nugget")) {
            list.add(new Ingredient("minecraft:iron_ingot", 1));
            return list;
        }
        if (need.equals("lantern")) {
            // Vanilla lantern: 8 iron nuggets + 1 torch.
            list.add(new Ingredient("minecraft:iron_nugget", 8));
            list.add(new Ingredient("minecraft:torch", 1));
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
            case "brick" -> "minecraft:clay_ball";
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

        // A partially filled brick stack still needs more smelting for a pot.
        if ("minecraft:flower_pot".equals(neededItemId) && citizen.countItem("minecraft:brick") < 3) {
            if (citizen.countItem("minecraft:clay_ball") > 0) {
                return new SupplyPlan(SupplyStep.SMELT, "minecraft:brick", "minecraft:clay_ball", ToolNeed.NONE);
            }
            return planSupply(citizen, "minecraft:clay_ball", depth + 1, visiting);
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
                if (tryFieldSmelt(citizen, plan.neededItemId())) {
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
        return smelt(citizen.inventory(), input, neededItemId);
    }

    static boolean smelt(SimpleContainer inventory, String input, String neededItemId) {
        var id = ResourceLocation.tryParse(neededItemId);
        Item out = id == null ? Items.AIR : BuiltInRegistries.ITEM.get(id);
        if (out == null || out == Items.AIR) {
            return false;
        }
        CraftInventory bag = new CraftInventory(inventory);
        if (!bag.take(input, 1)) {
            return false;
        }
        for (String fuel : List.of("minecraft:coal", "minecraft:charcoal",
                "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks",
                "minecraft:stick", "minecraft:oak_log", "minecraft:spruce_log", "minecraft:birch_log")) {
            if (bag.take(fuel, 1)) {
                return bag.finish(bag.put(new ItemStack(out)));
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
        int r = Math.max(4, Math.min(64, radius));
        // Spiral by Chebyshev rings so the nearest hit is returned without a full-disk scan.
        for (int ring = 0; ring <= r; ring++) {
            BlockPos best = null;
            double bestDist = Double.MAX_VALUE;
            if (ring == 0) {
                BlockPos column = closestMatch(level, town, spec, gatherId, origin.getX(), origin.getZ(), origin);
                if (column != null) {
                    return column;
                }
                continue;
            }
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                        continue;
                    }
                    int x = origin.getX() + dx;
                    int z = origin.getZ() + dz;
                    if (!level.hasChunkAt(new BlockPos(x, origin.getY(), z))) {
                        continue;
                    }
                    BlockPos column = closestMatch(level, town, spec, gatherId, x, z, origin);
                    if (column == null) {
                        continue;
                    }
                    double dist = column.distSqr(origin);
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = column;
                    }
                }
            }
            if (best != null) {
                return best;
            }
        }
        return null;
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
        if (gather.equals("clay") || gather.equals("clay_ball")) {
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
        if (needsCraftingTable(neededItemId) && !nearBlock(citizen, Blocks.CRAFTING_TABLE, 6)) {
            return false;
        }
        return craft(citizen.inventory(), neededItemId);
    }

    static boolean craft(SimpleContainer inventory, String neededItemId) {
        CraftInventory bag = new CraftInventory(inventory);
        return bag.finish(craft(bag, neededItemId));
    }

    private static boolean craft(CraftInventory bag, String neededItemId) {
        String need = pathOf(neededItemId);
        String wood = woodPrefix(need);
        String planks = "minecraft:" + wood + "_planks";
        if (need.equals("flower_pot")) {
            return bag.take("minecraft:brick", 3) && bag.put(new ItemStack(Items.FLOWER_POT));
        }
        if (need.equals("crafting_table")) {
            String plankId = firstPlanksHeld(bag);
            if (plankId == null || bag.countItem(plankId) < 4) {
                return false;
            }
            return bag.take(plankId, 4) && bag.put(new ItemStack(Items.CRAFTING_TABLE, 1));
        }
        if (need.equals("chest")) {
            String plankId = firstPlanksHeld(bag);
            if (plankId == null || bag.countItem(plankId) < 8) {
                return false;
            }
            return bag.take(plankId, 8) && bag.put(new ItemStack(Items.CHEST, 1));
        }
        if (need.equals("furnace")) {
            if (bag.countItem("minecraft:cobblestone") < 8) {
                return false;
            }
            return bag.take("minecraft:cobblestone", 8) && bag.put(new ItemStack(Items.FURNACE, 1));
        }

        if (need.endsWith("_planks")) {
            String logId = "minecraft:" + wood + "_log";
            if (bag.countItem(logId) < 1) {
                // Accept any matching log already converted naming.
                for (String alt : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
                        "mangrove", "cherry")) {
                    if (bag.countItem("minecraft:" + alt + "_log") > 0) {
                        logId = "minecraft:" + alt + "_log";
                        wood = alt;
                        planks = "minecraft:" + alt + "_planks";
                        break;
                    }
                }
            }
            if (bag.countItem(logId) < 1) {
                return false;
            }
            Item out = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("minecraft", wood + "_planks"));
            ItemStack result = new ItemStack(out == Items.AIR ? Items.OAK_PLANKS : out, 4);
            return bag.take(logId, 1) && bag.put(result);
        }
        if (need.equals("stick")) {
            // Prefer any wood planks.
            String plankId = firstPlanksHeld(bag);
            if (plankId == null || bag.countItem(plankId) < 2) {
                return false;
            }
            return bag.take(plankId, 2) && bag.put(new ItemStack(Items.STICK, 4));
        }
        if (need.equals("ladder")) {
            while (bag.countItem("minecraft:stick") < 7) {
                if (!craft(bag, "minecraft:stick")) {
                    break;
                }
            }
            if (bag.countItem("minecraft:stick") < 7) {
                return false;
            }
            return bag.take("minecraft:stick", 7) && bag.put(new ItemStack(Items.LADDER, 3));
        }
        if (need.endsWith("_fence")) {
            return craftWithSticks(bag, planks, neededItemId, 4, 2, 3);
        }
        if (need.endsWith("_fence_gate")) {
            return craftWithSticks(bag, planks, neededItemId, 4, 2, 1);
        }
        if (need.endsWith("_stairs") || need.endsWith("_slab")) {
            boolean slab = need.endsWith("_slab");
            String woodShape = woodShapeOf(need);
            String base = woodShape != null ? "minecraft:" + woodShape + "_planks" : shapeBaseOf(need);
            if (base == null) {
                return false;
            }
            return craftFromPlanks(bag, base.substring("minecraft:".length()), neededItemId,
                    slab ? 3 : 6, slab ? 6 : 4);
        }
        if (need.endsWith("_door")) {
            return craftFromPlanks(bag, wood + "_planks", neededItemId, 6, 3);
        }
        if (need.endsWith("_trapdoor")) {
            return craftFromPlanks(bag, wood + "_planks", neededItemId, 6, 2);
        }
        if (need.endsWith("_sign")) {
            return craftWithSticks(bag, planks, neededItemId, 6, 1, 3);
        }
        if (need.equals("glass_pane")) {
            if (bag.countItem("minecraft:glass") < 6) {
                return false;
            }
            return bag.take("minecraft:glass", 6) && bag.put(new ItemStack(Items.GLASS_PANE, 16));
        }
        if (need.equals("barrel")) {
            String plankId = firstPlanksHeld(bag);
            String slabId = firstSlabHeld(bag);
            if (plankId == null || slabId == null) {
                return false;
            }
            if (bag.countItem(plankId) < 6 || bag.countItem(slabId) < 2) {
                return false;
            }
            return bag.take(plankId, 6) && bag.take(slabId, 2)
                    && bag.put(new ItemStack(Items.BARREL, 1));
        }
        if (need.equals("torch")) {
            if (bag.countItem("minecraft:stick") < 1 || bag.countItem("minecraft:coal") < 1) {
                return false;
            }
            return bag.take("minecraft:stick", 1) && bag.take("minecraft:coal", 1)
                    && bag.put(new ItemStack(Items.TORCH, 4));
        }
        if (need.equals("iron_nugget")) {
            if (bag.countItem("minecraft:iron_ingot") < 1) {
                return false;
            }
            return bag.take("minecraft:iron_ingot", 1) && bag.put(new ItemStack(Items.IRON_NUGGET, 9));
        }
        if (need.equals("lantern")) {
            if (bag.countItem("minecraft:iron_nugget") < 8 || bag.countItem("minecraft:torch") < 1) {
                return false;
            }
            return bag.take("minecraft:iron_nugget", 8) && bag.take("minecraft:torch", 1)
                    && bag.put(new ItemStack(Items.LANTERN, 1));
        }
        if (need.equals("stone_bricks") || need.startsWith("stone_brick")) {
            if (bag.countItem("minecraft:cobblestone") < 4) {
                return false;
            }
            if (!bag.take("minecraft:cobblestone", 4) || !bag.put(new ItemStack(Items.STONE_BRICKS, 4))) {
                return false;
            }
            return need.equals("stone_bricks") || bag.countItem(neededItemId) > 0
                    || tryShapeStoneBrick(bag, neededItemId);
        }
        return false;
    }

    private static boolean tryShapeStoneBrick(CraftInventory bag, String neededItemId) {
        if (bag.countItem("minecraft:stone_bricks") <= 0) {
            return false;
        }
        // Stairs/slabs from stone bricks — approximate with 1:1 reshape for colony pace.
        if (pathOf(neededItemId).contains("stairs") && bag.countItem("minecraft:stone_bricks") >= 1) {
            Item out = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(neededItemId));
            if (out != null && out != Items.AIR) {
                return bag.take("minecraft:stone_bricks", 1) && bag.put(new ItemStack(out, 1));
            }
        }
        return false;
    }

    private static String firstPlanksHeld(CraftInventory bag) {
        for (String wood : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
                "mangrove", "cherry")) {
            String id = "minecraft:" + wood + "_planks";
            if (bag.countItem(id) > 0) {
                return id;
            }
        }
        return null;
    }

    private static String firstSlabHeld(CraftInventory bag) {
        for (String wood : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
                "mangrove", "cherry")) {
            String id = "minecraft:" + wood + "_slab";
            if (bag.countItem(id) > 0) {
                return id;
            }
        }
        return null;
    }

    private static boolean craftWithSticks(CraftInventory bag, String plankId, String outputId,
                                          int plankCost, int stickCost, int outputCount) {
        if (bag.countItem(plankId) < plankCost) {
            return false;
        }
        if (bag.countItem("minecraft:stick") < stickCost) {
            // Auto-make sticks from leftover planks if possible.
            while (bag.countItem("minecraft:stick") < stickCost) {
                if (!craft(bag, "minecraft:stick")) {
                    break;
                }
            }
        }
        if (bag.countItem("minecraft:stick") < stickCost) {
            return false;
        }
        Item out = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(outputId));
        if (out == null || out == Items.AIR) {
            return false;
        }
        if (!bag.take(plankId, plankCost)) {
            return false;
        }
        return bag.take("minecraft:stick", stickCost) && bag.put(new ItemStack(out, outputCount));
    }

    private static boolean craftFromPlanks(CraftInventory bag, String plankPath, String outputId,
                                          int plankCost, int outputCount) {
        String plankId = "minecraft:" + plankPath;
        if (bag.countItem(plankId) < plankCost) {
            return false;
        }
        Item out = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(outputId));
        if (out == null || out == Items.AIR) {
            return false;
        }
        return bag.take(plankId, plankCost) && bag.put(new ItemStack(out, outputCount));
    }

    private static final List<String> WOOD_SHAPES = List.of("_planks", "_stairs", "_slab", "_fence_gate",
            "_fence", "_trapdoor", "_door", "_sign");

    /** Wood name when the id is a wooden shape (oak_stairs / spruce_planks / stick), else null. */
    public static String woodShapeOf(String path) {
        if (path == null) {
            return null;
        }
        String base = null;
        for (String suffix : WOOD_SHAPES) {
            if (path.endsWith(suffix)) {
                base = path.substring(0, path.length() - suffix.length());
                break;
            }
        }
        if (base == null) {
            return null;
        }
        return switch (base) {
            case "oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry",
                    "crimson", "warped", "pale_oak", "bamboo" -> base;
            default -> null;
        };
    }

    /**
     * Base item a stone/cobble/brick stair or slab is shaped from, e.g.
     * cobblestone_stairs -> minecraft:cobblestone, stone_brick_slab -> minecraft:stone_bricks.
     * Wooden shapes return null (they come from planks).
     */
    public static String shapeBaseOf(String path) {
        if (path == null) {
            return null;
        }
        String base;
        if (path.endsWith("_stairs")) {
            base = path.substring(0, path.length() - "_stairs".length());
        } else if (path.endsWith("_slab")) {
            base = path.substring(0, path.length() - "_slab".length());
        } else {
            return null;
        }
        return switch (base) {
            case "cobblestone", "mossy_cobblestone" -> "minecraft:cobblestone";
            case "stone_brick", "mossy_stone_brick", "smooth_stone_brick" -> "minecraft:stone_bricks";
            case "granite", "polished_granite" -> "minecraft:granite";
            case "diorite", "polished_diorite" -> "minecraft:diorite";
            case "andesite", "polished_andesite" -> "minecraft:andesite";
            case "sandstone", "smooth_sandstone" -> "minecraft:sandstone";
            case "red_sandstone", "smooth_red_sandstone" -> "minecraft:red_sandstone";
            case "brick" -> "minecraft:brick";
            case "quartz", "smooth_quartz" -> "minecraft:quartz_block";
            case "nether_brick" -> "minecraft:nether_brick";
            case "purpur" -> "minecraft:purpur_block";
            case "end_stone_brick" -> "minecraft:end_stone_bricks";
            case "deepslate_brick" -> "minecraft:deepslate_bricks";
            case "deepslate_tile" -> "minecraft:deepslate_tiles";
            case "blackstone", "polished_blackstone", "polished_blackstone_brick" ->
                    "minecraft:blackstone";
            case "tuff", "polished_tuff", "tuff_brick" -> "minecraft:tuff";
            default -> "minecraft:" + base;
        };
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
