package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.data.BuildingType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every logistics operation goes through real block containers. There is deliberately no
 * numeric town stock: a missing chest means a missing item. Town money lives on
 * {@link Town#treasuryYuan}, not as note items in these chests.
 */
public final class TownStorage {
    private TownStorage() {
    }

    /**
     * Convert physical notes left in the shared warehouse into the abstract
     * treasury ledger. Market containers are deliberately excluded: cash held
     * there is the market's trading float and must stay available for buyers
     * and sellers.
     */
    public static int absorbNotesIntoTreasury(ServerLevel level, Town town) {
        int absorbed = 0;
        List<Container> containers = new ArrayList<>(warehouseContainers(level, town));
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                int yuan = Banknotes.valueOf(stack);
                if (yuan <= 0) {
                    continue;
                }
                absorbed += yuan;
                container.setItem(i, ItemStack.EMPTY);
                container.setChanged();
            }
        }
        if (absorbed > 0) {
            town.creditTreasury(absorbed);
            Civitas.LOGGER.info("Absorbed {} yuan of physical notes into town {} treasury",
                    absorbed, town.name);
        }
        return absorbed;
    }

    /** A real container plus the block position the citizen must stand near. */
    public record ContainerSlot(BlockPos pos, Container container, boolean siteChest) {
        public ContainerSlot(BlockPos pos, Container container) {
            this(pos, container, false);
        }

        public boolean matches(Container current) {
            return current != null && current == container;
        }
    }

    public static Container containerAt(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) {
            return null;
        }
        return level.getBlockEntity(pos) instanceof Container container ? container : null;
    }

    public static List<Container> containersOf(ServerLevel level, BuildingInstance building) {
        BuildingType type = building.type();
        List<Container> result = new ArrayList<>();
        if (type == null) {
            return result;
        }
        int[] size = type.rotateSize(building.facing);
        for (int x = 0; x < size[0]; x++) {
            for (int z = 0; z < size[1]; z++) {
                for (int y = 0; y < type.sizeY(); y++) {
                    BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockEntity blockEntity = level.getBlockEntity(pos);
                    // In-process inputs, fuel and unclaimed output belong to the furnace.
                    // Bulk inventory scans must never expose those slots to haulers or trade.
                    if (blockEntity instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) continue;
                    if (blockEntity instanceof Container container) {
                        result.add(container);
                    }
                }
            }
        }
        return result;
    }

    public static List<Container> warehouseContainers(ServerLevel level, Town town) {
        List<Container> result = new ArrayList<>();
        for (BuildingInstance building : town.buildings.values()) {
            BuildingType type = building.type();
            if (!building.isOperational() || type == null || !type.storage()) {
                continue;
            }
            result.addAll(containersOf(level, building));
        }
        return result;
    }

    public static List<ContainerSlot> siteSlots(ServerLevel level, BuildingInstance site) {
        List<ContainerSlot> slots = new ArrayList<>();
        for (Container chest : siteContainers(level, site)) {
            if (chest instanceof BlockEntity block) {
                slots.add(new ContainerSlot(block.getBlockPos(), chest, true));
            }
        }
        return slots;
    }

    public static boolean currentSiteSlot(ServerLevel level, BuildingInstance site, ContainerSlot slot) {
        return slot != null && slot.matches(containerAt(level, slot.pos()))
                && siteContainers(level, site).stream().anyMatch(slot::matches);
    }

    static List<ContainerSlot> warehouseSlots(ServerLevel level, Town town) {
        List<ContainerSlot> slots = new ArrayList<>();
        for (Container container : warehouseContainers(level, town)) {
            if (container instanceof BlockEntity block) {
                slots.add(new ContainerSlot(block.getBlockPos(), container));
            }
        }
        return slots;
    }

    /** Player-renamed stacks are reserved: town automation must never count or consume them. */
    public static boolean isReserved(ItemStack stack) {
        return !stack.isEmpty() && stack.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
    }

    /**
     * Take only from the one validated container. Never falls through to another chest.
     * Reserved (custom-named) stacks are skipped so named materials are never consumed by work.
     */
    public static ItemStack fetchFrom(Container source, String itemId, int requested) {
        if (source == null || itemId == null || requested <= 0) return ItemStack.EMPTY;
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null) return ItemStack.EMPTY;
        // A single returned stack cannot represent multiple custom names or components.
        ItemStack result = ItemStack.EMPTY;
        for (int i = 0; i < source.getContainerSize(); i++) {
            ItemStack stack = source.getItem(i);
            if (stack.isEmpty() || !stack.is(item) || isReserved(stack)) continue;
            if (!result.isEmpty() && !ItemStack.isSameItemSameComponents(result, stack)) continue;
            int remaining = Math.min(requested, stack.getMaxStackSize()) - result.getCount();
            if (remaining <= 0) break;
            ItemStack removed = source.removeItem(i, Math.min(remaining, stack.getCount()));
            if (removed.isEmpty()) continue;
            if (result.isEmpty()) result = removed;
            else result.grow(removed.getCount());
            if (result.getCount() >= requested) break;
        }
        if (!result.isEmpty()) source.setChanged();
        return result;
    }

    public static List<Container> marketContainers(ServerLevel level, Town town) {
        BuildingInstance market = town.market();
        return market == null ? List.of() : containersOf(level, market);
    }

    public static List<Container> containersFor(ServerLevel level, BuildingInstance building) {
        if (building == null) {
            return List.of();
        }
        List<Container> result = new ArrayList<>(containersOf(level, building));
        // Unfinished plots keep the site chest (and overflow neighbors) outside the footprint.
        if (building.hasSiteChest) {
            for (Container chest : siteContainers(level, building)) {
                if (!result.contains(chest)) {
                    result.add(chest);
                }
            }
        }
        return result;
    }

    /** Create the real chests for a building. Existing containers are never replaced. */
    public static void ensureContainers(ServerLevel level, Town town, BuildingInstance building) {
        BuildingType type = building.type();
        if (type == null || type.containerPositions().isEmpty()) {
            building.containersReady = true;
            return;
        }
        for (BlockPos local : type.containerPositions()) {
            int[] rotated = type.rotate(local.getX(), local.getZ(), building.facing);
            BlockPos pos = new BlockPos(building.originX + rotated[0],
                    building.originY + local.getY(), building.originZ + rotated[1]);
            if (!level.isLoaded(pos)) {
                continue;
            }
            BlockState state = level.getBlockState(pos);
            if (level.getBlockEntity(pos) instanceof Container) {
                continue;
            }
            if (state.isAir() || state.canBeReplaced() || state.is(Blocks.BARREL)) {
                level.setBlockAndUpdate(pos, Blocks.CHEST.defaultBlockState());
            }
        }
        if (containersOf(level, building).isEmpty()) {
            // Legacy saves may have crops or other blocks where the new blueprint puts a chest.
            // Find any accessible interior air cell and make one real chest there.
            int[] size = type.rotateSize(building.facing);
            outer:
            for (int y = 1; y < type.sizeY(); y++) {
                for (int x = 1; x < size[0] - 1; x++) {
                    for (int z = 1; z < size[1] - 1; z++) {
                        BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                        if (!level.isLoaded(pos)) {
                            continue;
                        }
                        BlockState state = level.getBlockState(pos);
                        if ((state.isAir() || state.is(Blocks.BARREL))
                                && !level.getBlockState(pos.below()).isAir()) {
                            level.setBlockAndUpdate(pos, Blocks.CHEST.defaultBlockState());
                            break outer;
                        }
                    }
                }
            }
        }
        building.containersReady = true;
        if (town != null) {
            migrateLegacyStock(level, town);
            absorbNotesIntoTreasury(level, town);
        }
    }

    public static void ensureTownContainers(ServerLevel level, Town town) {
        for (BuildingInstance building : town.buildings.values()) {
            if (building.isOperational() && !building.containersReady) {
                ensureContainers(level, town, building);
            }
        }
        migrateLegacyStock(level, town);
    }

    /** One-way migration from the old numeric stock. It is inserted as real items and then erased. */
    public static void migrateLegacyStock(ServerLevel level, Town town) {
        if (town.stock.isEmpty()) {
            return;
        }
        List<Container> containers = warehouseContainers(level, town);
        if (containers.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Integer> entry : new ArrayList<>(town.stock.entrySet())) {
            ResourceLocation id = ResourceLocation.tryParse(entry.getKey());
            Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
            if (item == null || item == Blocks.AIR.asItem() || entry.getValue() <= 0) {
                town.stock.remove(entry.getKey());
                continue;
            }
            int remaining = insert(containers, new ItemStack(item, entry.getValue()));
            if (remaining > 0) {
                // Never silently delete real items. Spill the remainder in front of the warehouse.
                BuildingInstance warehouse = town.warehouse();
                BlockPos drop = warehouse == null ? town.center.above(2) : warehouse.corePos().above(2);
                int left = remaining;
                while (left > 0) {
                    int part = Math.min(64, left);
                    net.minecraft.world.level.block.Block.popResource(level, drop, new ItemStack(item, part));
                    left -= part;
                }
                Civitas.LOGGER.warn("Legacy stock {} remainder {} dropped at {}", item, remaining, drop);
            }
            town.stock.remove(entry.getKey());
        }
        town.stockMigrated = true;
        TownManager.markDirty(level);
        Civitas.LOGGER.info("Migrated legacy numeric stock into real warehouse chests for town {}", town.name);
    }

    /** Grain is a bakery input. Count only real, unreserved food a resident can eat. */
    public static boolean readyMeal(ItemStack stack) {
        return com.civitas.entity.CitizenBlocks.edible(stack) && !isReserved(stack)
                && com.civitas.data.CivitasData.rules().isFood(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
    }

    public static int mealSlot(Container box) {
        for (int i = 0; i < box.getContainerSize(); i++) {
            if (readyMeal(box.getItem(i))) return i;
        }
        return -1;
    }

    public static ItemStack takeMeal(Container box) {
        int slot = mealSlot(box);
        if (slot < 0) return ItemStack.EMPTY;
        ItemStack meal = box.removeItem(slot, 1);
        if (!meal.isEmpty()) box.setChanged();
        return meal;
    }

    public static int count(List<Container> containers, String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null) {
            return 0;
        }
        int count = 0;
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && stack.is(item) && !isReserved(stack)) {
                    count += stack.getCount();
                }
            }
        }
        return count;
    }

    public static int countWarehouse(ServerLevel level, Town town, String itemId) {
        return count(warehouseContainers(level, town), itemId);
    }

    public static int countBuilding(ServerLevel level, BuildingInstance building, String itemId) {
        return count(containersFor(level, building), itemId);
    }

    /** The citizen-placed chest beside an unfinished plot. Null if it was broken. */
    public static Container siteContainer(ServerLevel level, BuildingInstance building) {
        if (building == null || level == null || !building.hasSiteChest) {
            return null;
        }
        BlockPos pos = new BlockPos(building.siteChestX, building.siteChestY, building.siteChestZ);
        if (!level.isLoaded(pos)) {
            return null;
        }
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity instanceof Container container) {
            return container;
        }
        building.hasSiteChest = false;
        return null;
    }

    private static final String OVERFLOW_SITE = "civitas:overflow_site";
    private static final String FOUNDATION = "civitas:foundation_site";

    public static void registerFoundation(BuildingInstance site, net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
        overflowData(chest).putUUID(FOUNDATION, site.id);
        chest.setChanged();
        SitePlots.rememberChest(site, chest.getBlockPos());
    }

    public static boolean foundationDepot(ServerLevel level, BuildingInstance site) {
        return siteContainer(level, site) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest
                && overflowData(chest).hasUUID(FOUNDATION) && site.id.equals(overflowData(chest).getUUID(FOUNDATION));
    }

    // The offline compiler sees vanilla BlockEntity; NeoForge adds this interface at runtime.
    private static net.minecraft.nbt.CompoundTag overflowData(BlockEntity chest) {
        return ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) chest).getPersistentData();
    }

    /** Only called after our own successful placement. A replacement block loses the tag. */
    public static void markOverflow(ServerLevel level, BuildingInstance site, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
            overflowData(chest).putUUID(OVERFLOW_SITE, site.id);
            chest.setChanged();
        }
    }

    /** Never adopt unmarked neighbors, including old chests of unknown ownership. */
    public static List<Container> siteContainers(ServerLevel level, BuildingInstance building) {
        List<Container> result = new ArrayList<>();
        Container primary = siteContainer(level, building);
        if (primary == null) {
            return result;
        }
        result.add(primary);
        BlockPos pos = new BlockPos(building.siteChestX, building.siteChestY, building.siteChestZ);
        for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos neighbor = pos.relative(dir);
            if (!level.isLoaded(neighbor)) {
                continue;
            }
            BlockEntity blockEntity = level.getBlockEntity(neighbor);
            if (blockEntity instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest
                    && overflowData(chest).hasUUID(OVERFLOW_SITE)
                    && building.id.equals(overflowData(chest).getUUID(OVERFLOW_SITE))) {
                result.add(chest);
            }
        }
        return result;
    }

    public static int countSite(ServerLevel level, BuildingInstance building, String itemId) {
        List<Container> containers = siteContainers(level, building);
        return containers.isEmpty() ? 0 : count(containers, itemId);
    }

    public static java.util.List<Container> siteAndWarehouse(ServerLevel level, Town town, BuildingInstance site) {
        java.util.List<Container> result = new java.util.ArrayList<>();
        result.addAll(siteContainers(level, site));
        result.addAll(warehouseContainers(level, town));
        return result;
    }

    /** Insert as much of the stack as possible. Returns the number that did not fit. */
    public static boolean fitsStack(Container container, ItemStack input) {
        int remaining = input.getCount();
        int max = Math.min(64, input.getMaxStackSize());
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack slot = container.getItem(i);
            if (slot.isEmpty()) remaining -= max;
            else if (ItemStack.isSameItemSameComponents(slot, input)) {
                remaining -= Math.max(0, max - slot.getCount());
            }
            if (remaining <= 0) return true;
        }
        return false;
    }

    public static int insert(List<Container> containers, ItemStack input) {
        if (input.isEmpty()) {
            return 0;
        }
        int remaining = input.getCount();
        int max = Math.min(64, input.getMaxStackSize());
        // First merge into existing matching stacks.
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
                ItemStack slot = container.getItem(i);
                if (slot.isEmpty() || !ItemStack.isSameItemSameComponents(slot, input)) {
                    continue;
                }
                int room = Math.min(max, slot.getMaxStackSize()) - slot.getCount();
                if (room <= 0) {
                    continue;
                }
                int moved = Math.min(room, remaining);
                slot.grow(moved);
                container.setItem(i, slot);
                container.setChanged();
                remaining -= moved;
            }
            if (remaining <= 0) {
                break;
            }
        }
        // Then fill empty slots.
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
                if (!container.getItem(i).isEmpty()) {
                    continue;
                }
                int moved = Math.min(max, remaining);
                container.setItem(i, input.copyWithCount(moved));
                container.setChanged();
                remaining -= moved;
            }
            if (remaining <= 0) {
                break;
            }
        }
        return remaining;
    }

    /**
     * Bakery and other production outputs must never merge into a player-renamed
     * stack. This is deliberately a separate helper so existing logistics keep
     * their established behaviour.
     */
    public static boolean fitsUnreserved(Container container, ItemStack input) {
        if (container == null || input == null || input.isEmpty()) {
            return false;
        }
        int remaining = input.getCount();
        int max = Math.min(64, input.getMaxStackSize());
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack slot = container.getItem(i);
            if (slot.isEmpty()) {
                remaining -= max;
            } else if (!isReserved(slot) && ItemStack.isSameItemSameComponents(slot, input)) {
                remaining -= Math.max(0, max - slot.getCount());
            }
            if (remaining <= 0) {
                return true;
            }
        }
        return false;
    }

    /** Insert without touching reserved custom-named stacks. Returns the leftover count. */
    public static int insertUnreserved(List<Container> containers, ItemStack input) {
        if (input == null || input.isEmpty()) {
            return 0;
        }
        int remaining = input.getCount();
        int max = Math.min(64, input.getMaxStackSize());
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
                ItemStack slot = container.getItem(i);
                if (slot.isEmpty() || isReserved(slot)
                        || !ItemStack.isSameItemSameComponents(slot, input)) {
                    continue;
                }
                int room = Math.min(max, slot.getMaxStackSize()) - slot.getCount();
                if (room <= 0) {
                    continue;
                }
                int moved = Math.min(room, remaining);
                slot.grow(moved);
                container.setItem(i, slot);
                container.setChanged();
                remaining -= moved;
            }
            if (remaining <= 0) {
                break;
            }
        }
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
                if (!container.getItem(i).isEmpty()) {
                    continue;
                }
                int moved = Math.min(max, remaining);
                container.setItem(i, input.copyWithCount(moved));
                container.setChanged();
                remaining -= moved;
            }
            if (remaining <= 0) {
                break;
            }
        }
        return remaining;
    }

    public static ItemStack extract(List<Container> containers, String itemId, int requested) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null || requested <= 0) {
            return ItemStack.EMPTY;
        }
        int remaining = requested;
        ItemStack prototype = new ItemStack(item);
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
                ItemStack slot = container.getItem(i);
                if (slot.isEmpty() || !slot.is(item) || isReserved(slot)) {
                    continue;
                }
                int take = Math.min(remaining, slot.getCount());
                ItemStack removed = container.removeItem(i, take);
                if (!removed.isEmpty()) {
                    prototype = removed.copy();
                    remaining -= removed.getCount();
                }
                container.setChanged();
            }
            if (remaining <= 0) {
                break;
            }
        }
        if (remaining == requested) {
            return ItemStack.EMPTY;
        }
        ItemStack result = prototype.copyWithCount(requested - remaining);
        return result;
    }

    public static int withdrawToInventory(ServerLevel level, Town town, net.minecraft.world.Container inventory,
                                          String itemId, int count) {
        ItemStack extracted = extract(warehouseContainers(level, town), itemId, count);
        if (extracted.isEmpty()) {
            return 0;
        }
        int leftover = insertIntoInventory(inventory, extracted);
        if (leftover > 0) {
            insert(warehouseContainers(level, town), extracted.copyWithCount(leftover));
        }
        return extracted.getCount() - leftover;
    }

    public static int insertIntoInventory(net.minecraft.world.Container inventory, ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }
        List<Container> singleton = List.of(inventory);
        return insert(singleton, stack);
    }

    public static Map<String, Integer> aggregate(List<Container> containers) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (stack.isEmpty()) {
                    continue;
                }
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                if (id != null) {
                    result.merge(id.toString(), stack.getCount(), Integer::sum);
                }
            }
        }
        return result;
    }

    public static List<Map.Entry<String, Integer>> sorted(Map<String, Integer> items) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(items.entrySet());
        list.sort(Map.Entry.<String, Integer>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey()));
        return list;
    }

    public static int total(List<Container> containers) {
        int total = 0;
        for (int value : aggregate(containers).values()) {
            total += value;
        }
        return total;
    }
}
