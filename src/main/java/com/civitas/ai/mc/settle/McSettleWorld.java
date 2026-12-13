package com.civitas.ai.mc.settle;

import com.civitas.entity.CitizenEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

/**
 * Reads and edits real containers and backpacks. Extraction never returns more
 * than the stack holds, and insertion never invents an unknown item.
 */
public final class McSettleWorld {
    private McSettleWorld() {
    }

    public static boolean isTrackedContainer(BlockEntity entity) {
        return entity instanceof ChestBlockEntity || entity instanceof BarrelBlockEntity;
    }

    public static Container containerAt(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.hasChunkAt(pos)) {
            return null;
        }
        BlockEntity entity = level.getBlockEntity(pos);
        if (entity instanceof Container container && isTrackedContainer(entity)) {
            return container;
        }
        return null;
    }

    public static int count(Container container, String itemId) {
        if (container == null || itemId == null) {
            return 0;
        }
        int total = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.isEmpty() && itemId.equals(itemId(stack))) {
                total += stack.getCount();
            }
        }
        return total;
    }

    public static int freeSlots(Container container) {
        if (container == null) {
            return 0;
        }
        int free = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            if (container.getItem(slot).isEmpty()) {
                free++;
            }
        }
        return free;
    }

    /** Removes up to {@code count} and returns how many actually left the container. */
    public static int extract(Container container, String itemId, int count) {
        if (container == null || itemId == null || count <= 0) {
            return 0;
        }
        int left = count;
        for (int slot = 0; slot < container.getContainerSize() && left > 0; slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.isEmpty() || !itemId.equals(itemId(stack))) {
                continue;
            }
            int take = Math.min(left, stack.getCount());
            stack.shrink(take);
            if (stack.isEmpty()) {
                container.setItem(slot, ItemStack.EMPTY);
            }
            left -= take;
        }
        return count - left;
    }

    /** Inserts up to {@code count} and returns how many the container actually kept. */
    public static int insert(Container container, String itemId, int count) {
        Item item = item(itemId);
        if (container == null || item == null || item == Items.AIR || count <= 0) {
            return 0;
        }
        int left = count;
        int limit = Math.max(1, Math.min(item.getDefaultMaxStackSize(), container.getMaxStackSize()));
        for (int slot = 0; slot < container.getContainerSize() && left > 0; slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.isEmpty() || !stack.is(item) || stack.getCount() >= limit) {
                continue;
            }
            int room = limit - stack.getCount();
            int add = Math.min(room, left);
            stack.grow(add);
            left -= add;
        }
        for (int slot = 0; slot < container.getContainerSize() && left > 0; slot++) {
            if (!container.getItem(slot).isEmpty()) {
                continue;
            }
            int add = Math.min(limit, left);
            container.setItem(slot, new ItemStack(item, add));
            left -= add;
        }
        return count - left;
    }

    public static int insertBackpack(CitizenEntity citizen, String itemId, int count) {
        if (citizen == null) {
            return 0;
        }
        return insert(citizen.inventory(), itemId, count);
    }

    /**
     * Spawns one tracked overflow stack. Unknown items are refused so a bad id
     * cannot become a ghost pickup.
     */
    public static String spawnDrop(ServerLevel level, BlockPos pos, String itemId, int count) {
        Item item = item(itemId);
        if (level == null || pos == null || item == null || item == Items.AIR || count <= 0) {
            return "";
        }
        if (!level.hasChunkAt(pos)) {
            return "";
        }
        ItemEntity entity = new ItemEntity(level,
                pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                new ItemStack(item, count));
        entity.setPickUpDelay(10);
        if (!level.addFreshEntity(entity)) {
            return "";
        }
        return entity.getStringUUID();
    }

    public static Container backpackView(CitizenEntity citizen) {
        return citizen == null ? new SimpleContainer(0) : citizen.inventory();
    }

    private static Item item(String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return null;
        }
        Item resolved = BuiltInRegistries.ITEM.get(id);
        return resolved == Items.AIR ? null : resolved;
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
