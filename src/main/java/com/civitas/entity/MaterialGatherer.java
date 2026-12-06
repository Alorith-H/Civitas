package com.civitas.entity;

import com.civitas.town.BuildingInstance;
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

import java.util.List;
import java.util.Locale;

/**
 * Maps blueprint item needs to wilderness blocks so builders/haulers can forage
 * when the warehouse is short.
 */
public final class MaterialGatherer {
    public enum ToolNeed {
        NONE,
        AXE,
        PICKAXE,
        SHOVEL
    }

    public record Spec(String itemId, ToolNeed tool, boolean logToPlanks) {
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
                || path.endsWith("_trapdoor") || path.endsWith("_sign")) {
            String wood = woodPrefix(path);
            return new Spec("minecraft:" + wood + "_log", ToolNeed.AXE, true);
        }
        if (path.equals("stick")) {
            return new Spec("minecraft:oak_log", ToolNeed.AXE, true);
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
                || path.equals("clay")) {
            return new Spec(itemId, ToolNeed.SHOVEL, false);
        }
        if (path.equals("coal") || path.equals("raw_iron") || path.equals("raw_copper")
                || path.equals("raw_gold") || path.equals("iron_ingot") || path.equals("copper_ingot")
                || path.equals("gold_ingot") || path.equals("redstone") || path.equals("lapis_lazuli")
                || path.equals("diamond")) {
            return new Spec(itemId, ToolNeed.PICKAXE, false);
        }
        if (path.equals("glass") || path.equals("glass_pane")) {
            return new Spec("minecraft:sand", ToolNeed.SHOVEL, false);
        }
        // Last resort: try to mine/break the placed form of the item itself.
        return new Spec(itemId, ToolNeed.PICKAXE, false);
    }

    public static BlockPos findTarget(ServerLevel level, Town town, String itemId, BlockPos origin, int radius) {
        Spec spec = resolve(itemId);
        if (spec == null || level == null || origin == null) {
            return null;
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
                int surface = TownStructures.surfaceY(level, x, z);
                for (int y = surface + 6; y >= surface - 24 && y >= level.getMinBuildHeight(); y--) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (TownStructures.containsWorldPosAny(town, pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (!matchesGatherBlock(state, spec, itemId)) {
                        continue;
                    }
                    double dist = pos.distSqr(origin);
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = pos;
                    }
                    break;
                }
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
            return blockPath.startsWith(wood) || gather.equals("minecraft:oak_log");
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
        if (wanted.equals("cobblestone") || gather.equals("cobblestone")) {
            return block == Blocks.STONE || block == Blocks.COBBLESTONE || block == Blocks.DEEPSLATE
                    || block == Blocks.COBBLED_DEEPSLATE;
        }
        if (wanted.startsWith("stone_brick") || gather.equals("stone") || gather.equals("smooth_stone")) {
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
        ResourceLocation blockItem = BuiltInRegistries.ITEM.getKey(block.asItem());
        return blockItem != null && blockItem.toString().equals(spec.itemId());
    }

    /**
     * Convert raw gather drops into the blueprint item when possible (log → planks, stone → cobble).
     */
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
        if (spec != null && spec.logToPlanks() && got.endsWith("_log")) {
            String wood = woodPrefix(need.endsWith("_log") ? need : need);
            if (need.equals("stick")) {
                return new ItemStack(Items.STICK, Math.min(64, raw.getCount() * 8));
            }
            if (need.endsWith("_planks") || need.endsWith("_stairs") || need.endsWith("_slab")
                    || need.endsWith("_fence") || need.endsWith("_door") || need.endsWith("_trapdoor")
                    || need.endsWith("_fence_gate")) {
                String plankWood = woodPrefix(need);
                Item planks = BuiltInRegistries.ITEM.get(
                        ResourceLocation.fromNamespaceAndPath("minecraft", plankWood + "_planks"));
                if (planks != Items.AIR) {
                    // Field-saw: 1 log → 4 planks. Stairs/doors still need a crafting step later.
                    return new ItemStack(planks, Math.min(64, raw.getCount() * 4));
                }
            }
        }
        if ((need.equals("cobblestone") || need.startsWith("stone_brick") || need.equals("smooth_stone"))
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
        if (need.endsWith("_stairs")) {
            String wood = woodPrefix(need);
            return craftFromPlanks(citizen, wood + "_planks", neededItemId, 6, 4);
        }
        if (need.endsWith("_slab")) {
            String wood = woodPrefix(need);
            return craftFromPlanks(citizen, wood + "_planks", neededItemId, 3, 6);
        }
        if (need.endsWith("_fence")) {
            String wood = woodPrefix(need);
            return craftFromPlanks(citizen, wood + "_planks", neededItemId, 4, 3);
        }
        if (need.equals("stick")) {
            int planks = citizen.countItem("minecraft:oak_planks");
            if (planks < 2) {
                return false;
            }
            citizen.removeItem("minecraft:oak_planks", 2);
            citizen.addItem(new ItemStack(Items.STICK, 4));
            return true;
        }
        if (need.startsWith("stone_brick")) {
            int cobble = citizen.countItem("minecraft:cobblestone");
            if (cobble < 4) {
                return false;
            }
            citizen.removeItem("minecraft:cobblestone", 4);
            citizen.addItem(new ItemStack(Items.STONE_BRICKS, 4));
            return need.equals("stone_bricks") || citizen.countItem(neededItemId) > 0;
        }
        return false;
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
        int cut = path.indexOf('_');
        if (cut <= 0) {
            return "oak";
        }
        String prefix = path.substring(0, cut);
        return switch (prefix) {
            case "oak", "spruce", "birch", "jungle", "acacia", "dark", "mangrove", "cherry", "crimson",
                    "warped", "pale" -> {
                if (prefix.equals("dark")) {
                    yield "dark_oak";
                }
                if (prefix.equals("pale")) {
                    yield "pale_oak";
                }
                yield prefix;
            }
            default -> "oak";
        };
    }
}
