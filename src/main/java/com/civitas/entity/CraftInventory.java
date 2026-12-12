package com.civitas.entity;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** One synchronous recipe, including any intermediate crafts, on a private backpack copy. */
final class CraftInventory {
    private final SimpleContainer original;
    private final SimpleContainer staged;

    CraftInventory(SimpleContainer inventory) {
        original = inventory;
        staged = new SimpleContainer(inventory.getContainerSize());
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            staged.setItem(i, inventory.getItem(i).copy());
        }
    }

    private static Item resolve(String id) {
        var key = ResourceLocation.tryParse(id);
        return key == null ? Items.AIR : BuiltInRegistries.ITEM.get(key);
    }

    int countItem(String id) {
        Item item = resolve(id);
        return item == null || item == Items.AIR ? 0 : staged.countItem(item);
    }

    boolean take(String id, int count) {
        Item item = resolve(id);
        return item != null && item != Items.AIR && count > 0 && staged.countItem(item) >= count
                && staged.removeItemType(item, count).getCount() == count;
    }

    boolean put(ItemStack result) {
        return !result.isEmpty() && staged.addItem(result).isEmpty();
    }

    boolean finish(boolean success) {
        if (!success) {
            return false;
        }
        for (int i = 0; i < original.getContainerSize(); i++) {
            if (!ItemStack.matches(original.getItem(i), staged.getItem(i))) {
                original.setItem(i, staged.getItem(i));
            }
        }
        return true;
    }
}
