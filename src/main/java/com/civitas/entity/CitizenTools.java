package com.civitas.entity;

import com.civitas.Civitas;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.data.JobType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

/** Real tool recipes and durability for citizen professions. */
public final class CitizenTools {
    public enum Kind {
        HOE,
        PICKAXE,
        AXE
    }

    public record Recipe(String material, int materialCount, String output, Kind kind) {
    }

    private CitizenTools() {
    }

    public static Kind neededTool(String jobId) {
        JobType job = CivitasData.jobOrNull(jobId);
        if (job == null) {
            return null;
        }
        return switch (job.action()) {
            case FARM -> Kind.HOE;
            case MINE -> Kind.PICKAXE;
            case LUMBER -> Kind.AXE;
            default -> null;
        };
    }

    public static boolean holdingTool(CitizenEntity citizen, Kind kind) {
        ItemStack stack = citizen.getMainHandItem();
        if (stack.isEmpty()) {
            return false;
        }
        return switch (kind) {
            case HOE -> stack.getItem() instanceof HoeItem;
            case PICKAXE -> stack.getItem() instanceof PickaxeItem;
            case AXE -> stack.getItem() instanceof AxeItem;
        };
    }

    public static boolean hasAnyTool(CitizenEntity citizen, Kind kind) {
        if (holdingTool(citizen, kind)) {
            return true;
        }
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            ItemStack stack = citizen.inventory().getItem(i);
            if (matches(stack, kind)) {
                return true;
            }
        }
        return false;
    }

    public static boolean equipFromInventory(CitizenEntity citizen, Kind kind) {
        if (holdingTool(citizen, kind)) {
            return true;
        }
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            ItemStack stack = citizen.inventory().getItem(i);
            if (matches(stack, kind)) {
                ItemStack tool = citizen.inventory().removeItem(i, 1);
                citizen.setMainHandItem(tool);
                return true;
            }
        }
        return false;
    }

    private static boolean matches(ItemStack stack, Kind kind) {
        if (stack.isEmpty()) {
            return false;
        }
        return switch (kind) {
            case HOE -> stack.getItem() instanceof HoeItem;
            case PICKAXE -> stack.getItem() instanceof PickaxeItem;
            case AXE -> stack.getItem() instanceof AxeItem;
        };
    }

    /** Prefer iron, then stone, then wood, exactly like a player crafting a progression tool. */
    public static Recipe chooseRecipe(CitizenEntity citizen, ServerLevel level, Town town, Kind kind) {
        int material = kind == Kind.HOE ? 2 : 3;
        String[] tiers = {"minecraft:iron_ingot", "minecraft:cobblestone", "minecraft:oak_planks"};
        String[] outputs = switch (kind) {
            case HOE -> new String[]{"minecraft:iron_hoe", "minecraft:stone_hoe", "minecraft:wooden_hoe"};
            case PICKAXE -> new String[]{"minecraft:iron_pickaxe", "minecraft:stone_pickaxe", "minecraft:wooden_pickaxe"};
            case AXE -> new String[]{"minecraft:iron_axe", "minecraft:stone_axe", "minecraft:wooden_axe"};
        };
        for (int i = 0; i < tiers.length; i++) {
            int have = citizen.countItem(tiers[i]) + TownStorage.countWarehouse(level, town, tiers[i]);
            int sticks = citizen.countItem("minecraft:stick")
                    + TownStorage.countWarehouse(level, town, "minecraft:stick");
            // If sticks are missing, allow planks as raw material for a future table step.
            if (have >= material && (sticks >= 2 || citizen.countItem("minecraft:oak_planks")
                    + TownStorage.countWarehouse(level, town, "minecraft:oak_planks") >= 2)) {
                return new Recipe(tiers[i], material, outputs[i], kind);
            }
        }
        return null;
    }

    public static String missingReason(CitizenEntity citizen, ServerLevel level, Town town, Kind kind) {
        int material = kind == Kind.HOE ? 2 : 3;
        return "缺少工具材料（需要 " + material + " 个铁/圆石/木板 + 2 根木棍）";
    }

    public static BlockPos findCraftingTable(ServerLevel level, Town town, CitizenEntity citizen) {
        return findCraftingTable(level, town, citizen, pos -> false);
    }

    public static BlockPos findCraftingTable(ServerLevel level, Town town, CitizenEntity citizen,
                                         java.util.function.Predicate<BlockPos> excluded) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        BlockPos origin = citizen.blockPosition();
        for (int dx = -8; dx <= 8; dx++) {
            for (int dy = -2; dy <= 3; dy++) {
                for (int dz = -8; dz <= 8; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (level.isLoaded(pos) && level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
                        double distance = pos.distSqr(origin);
                        if (distance < bestDistance && !excluded.test(pos)) {
                            bestDistance = distance;
                            best = pos;
                        }
                    }
                }
            }
        }
        if (best != null) {
            return best;
        }
        for (BuildingInstance building : town.buildings.values()) {
            BuildingType type = building.type();
            if (building.status != BuildingStatus.COMPLETE || type == null) {
                continue;
            }
            int[] size = type.rotateSize(building.facing);
            for (int x = 0; x < size[0]; x++) {
                for (int z = 0; z < size[1]; z++) {
                    for (int y = 0; y < type.sizeY(); y++) {
                        BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                        if (!level.isLoaded(pos)) {
                            continue;
                        }
                        if (level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
                            double distance = pos.distSqr(citizen.blockPosition());
                            if (distance < bestDistance && !excluded.test(pos)) {
                                bestDistance = distance;
                                best = pos;
                            }
                        }
                    }
                }
            }
        }
        return best;
    }

    public static boolean withdrawIngredients(ServerLevel level, Town town, CitizenEntity citizen, Recipe recipe) {
        int needMaterial = recipe.materialCount() - citizen.countItem(recipe.material());
        if (needMaterial > 0
                && TownStorage.withdrawToInventory(level, town, citizen.inventory(), recipe.material(), needMaterial)
                < needMaterial) {
            return false;
        }
        int needSticks = 2 - citizen.countItem("minecraft:stick");
        if (needSticks > 0) {
            int withdrawn = TownStorage.withdrawToInventory(level, town, citizen.inventory(),
                    "minecraft:stick", needSticks);
            if (withdrawn < needSticks) {
                // Craft sticks from real planks if the warehouse has planks instead.
                int planksNeeded = 2;
                int havePlanks = citizen.countItem("minecraft:oak_planks")
                        + TownStorage.countWarehouse(level, town, "minecraft:oak_planks");
                if (citizen.countItem("minecraft:oak_planks") < planksNeeded) {
                    int missing = planksNeeded - citizen.countItem("minecraft:oak_planks");
                    TownStorage.withdrawToInventory(level, town, citizen.inventory(),
                            "minecraft:oak_planks", missing);
                }
                if (citizen.countItem("minecraft:oak_planks") < planksNeeded) {
                    return false;
                }
                citizen.removeItem("minecraft:oak_planks", planksNeeded);
                citizen.addItem(new ItemStack(BuiltInRegistries.ITEM.get(
                        ResourceLocation.fromNamespaceAndPath("minecraft", "stick")), 4));
            }
        }
        return citizen.countItem(recipe.material()) >= recipe.materialCount()
                && citizen.countItem("minecraft:stick") >= 2;
    }

    public static boolean craft(CitizenEntity citizen, Recipe recipe) {
        if (citizen.countItem(recipe.material()) < recipe.materialCount()
                || citizen.countItem("minecraft:stick") < 2) {
            return false;
        }
        // Resolve the output before touching the ingredients: a bad recipe must not swallow materials.
        ResourceLocation id = ResourceLocation.tryParse(recipe.output());
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null || item == Blocks.AIR.asItem()) {
            return false;
        }
        citizen.removeItem(recipe.material(), recipe.materialCount());
        citizen.removeItem("minecraft:stick", 2);
        ItemStack tool = new ItemStack(item);
        // Never destroy what the worker was already holding: stash it, or drop it at their feet.
        ItemStack previous = citizen.getMainHandItem().copy();
        if (!previous.isEmpty()) {
            citizen.setMainHandItem(ItemStack.EMPTY);
            ItemStack leftover = citizen.addItem(previous);
            if (!leftover.isEmpty()) {
                if (citizen.level() instanceof ServerLevel serverLevel) {
                    net.minecraft.world.level.block.Block.popResource(serverLevel, citizen.blockPosition(), leftover);
                } else {
                    citizen.setMainHandItem(leftover);
                }
            }
        }
        citizen.setMainHandItem(tool);
        citizen.setActivity("在工作台合成了 " + tool.getHoverName().getString());
        Civitas.LOGGER.info("Citizen {} crafted {}", citizen.citizenName(), recipe.output());
        return true;
    }

    public static void damageTool(CitizenEntity citizen, int amount) {
        ItemStack stack = citizen.getMainHandItem();
        if (stack.isEmpty() || !stack.isDamageableItem()) {
            return;
        }
        stack.hurtAndBreak(amount, citizen, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
        if (citizen.getMainHandItem().isEmpty()) {
            citizen.setActivity("工具损坏，需要重新合成");
        }
    }

    public static int countItems(CitizenEntity citizen, Town town, ServerLevel level, String itemId) {
        return citizen.countItem(itemId) + TownStorage.countWarehouse(level, town, itemId);
    }

    public static List<String> toolNames() {
        return List.of("锄", "镐", "斧");
    }
}
