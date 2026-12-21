package com.civitas.town;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Physical town money: 1, 5, 10, 20 and 100 yuan notes.
 * Savings are an integer yuan balance. Every payment removes or returns real notes
 * so the yuan total is unchanged. Legacy {@code civitas:coin} counts as 1 yuan.
 */
public final class Banknotes {
    public record Note(String id, int yuan) {
    }

    public static final List<Note> NOTES = List.of(
            new Note("civitas:note_100", 100),
            new Note("civitas:note_20", 20),
            new Note("civitas:note_10", 10),
            new Note("civitas:note_5", 5),
            new Note("civitas:note_1", 1)
    );
    public static final String LEGACY_COIN = "civitas:coin";

    /** Notes removed from a container, plus any change that did not fit back in. */
    public record Cash(List<ItemStack> paid, List<ItemStack> looseChange) {
        public int paidYuan() {
            return valueOf(paid);
        }
    }

    private Banknotes() {
    }

    public static int unitOf(String itemId) {
        if (itemId == null) {
            return 0;
        }
        if (LEGACY_COIN.equals(itemId)) {
            return 1;
        }
        for (Note note : NOTES) {
            if (note.id.equals(itemId)) {
                return note.yuan;
            }
        }
        return 0;
    }

    public static int unitOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id == null ? 0 : unitOf(id.toString());
    }

    public static boolean isMoney(ItemStack stack) {
        return unitOf(stack) > 0;
    }

    public static int valueOf(ItemStack stack) {
        return unitOf(stack) * (stack == null || stack.isEmpty() ? 0 : stack.getCount());
    }

    public static int valueOf(List<ItemStack> stacks) {
        int total = 0;
        for (ItemStack stack : stacks) {
            total += valueOf(stack);
        }
        return total;
    }

    public static int valueIn(Container container) {
        int total = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            total += valueOf(container.getItem(i));
        }
        return total;
    }

    public static int valueIn(List<Container> containers) {
        int total = 0;
        for (Container container : containers) {
            total += valueIn(container);
        }
        return total;
    }

    /** Yuan that ordinary market/treasury automation may actually remove. */
    public static int unreservedValueIn(List<Container> containers) {
        int total = 0;
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && !TownStorage.isReserved(stack)) {
                    total += valueOf(stack);
                }
            }
        }
        return total;
    }

    /** Replace leftover civitas:coin stacks with 1 yuan notes of the same count. */
    public static void migrate(Container container) {
        Item one = item("civitas:note_1");
        Item coin = item(LEGACY_COIN);
        if (one == null || coin == null) {
            return;
        }
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.is(coin)) {
                container.setItem(i, new ItemStack(one, stack.getCount()));
                container.setChanged();
            }
        }
    }

    public static void migrateAll(List<Container> containers) {
        for (Container container : containers) {
            migrate(container);
        }
    }

    /** Break {@code yuan} into the fewest notes. */
    public static List<ItemStack> compose(int yuan) {
        List<ItemStack> result = new ArrayList<>();
        int left = Math.max(0, yuan);
        for (Note note : NOTES) {
            if (left < note.yuan) {
                continue;
            }
            Item paper = item(note.id);
            if (paper == null) {
                continue;
            }
            int count = left / note.yuan;
            left -= count * note.yuan;
            while (count > 0) {
                int stack = Math.min(64, count);
                result.add(new ItemStack(paper, stack));
                count -= stack;
            }
        }
        return result;
    }

    /**
     * Remove exactly {@code yuan} of notes. Larger notes are split by putting
     * change back into the same containers. Change that does not fit is returned
     * in {@link Cash#looseChange()} and must be given to the payer or dropped.
     * Returns null when the containers do not hold enough yuan.
     */
    public static Cash take(List<Container> containers, int yuan) {
        if (yuan <= 0 || containers.isEmpty()) {
            return null;
        }
        migrateAll(containers);
        if (unreservedValueIn(containers) < yuan) {
            return null;
        }
        List<ItemStack> removed = new ArrayList<>();
        int got = 0;
        for (Note note : NOTES) {
            while (got < yuan) {
                ItemStack one = TownStorage.extract(containers, note.id, 1);
                if (one.isEmpty()) {
                    break;
                }
                removed.add(one);
                got += note.yuan * one.getCount();
            }
        }
        while (got < yuan) {
            ItemStack one = TownStorage.extract(containers, LEGACY_COIN, 1);
            if (one.isEmpty()) {
                break;
            }
            removed.add(one);
            got += one.getCount();
        }
        if (got < yuan) {
            put(containers, removed);
            return null;
        }
        int excess = got - yuan;
        List<ItemStack> loose = new ArrayList<>();
        for (ItemStack change : compose(excess)) {
            int left = TownStorage.insert(containers, change.copy());
            if (left > 0) {
                loose.add(change.copyWithCount(left));
            }
        }
        return new Cash(compose(yuan), loose);
    }

    /** Insert notes. Returns stacks that did not fit. */
    public static List<ItemStack> put(List<Container> containers, List<ItemStack> stacks) {
        List<ItemStack> leftover = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            int left = TownStorage.insert(containers, stack.copy());
            if (left > 0) {
                leftover.add(stack.copyWithCount(left));
            }
        }
        return leftover;
    }

    /** Wage periods are 100 times shorter than a Minecraft day while testing. */
    public static long wageSlot(long dayTime) {
        long period = Math.max(20L, 24000L / com.civitas.Civitas.DEV_SPEED);
        return dayTime / period;
    }

    public static int pour(List<Container> containers, int yuan) {
        List<ItemStack> leftover = put(containers, compose(yuan));
        return yuan - valueOf(leftover);
    }

    /** Move up to {@code maxStacks} money stacks from one container list to another. Returns yuan moved. */
    public static int moveStacks(List<Container> from, List<Container> dest, int maxStacks) {
        migrateAll(from);
        int moved = 0;
        int stacks = 0;
        for (Container container : from) {
            for (int i = 0; i < container.getContainerSize() && stacks < maxStacks; i++) {
                ItemStack stack = container.getItem(i);
                if (!isMoney(stack) || TownStorage.isReserved(stack)) {
                    continue;
                }
                ItemStack removed = container.removeItem(i, stack.getCount());
                container.setChanged();
                int left = TownStorage.insert(dest, removed);
                int kept = removed.getCount() - left;
                moved += unitOf(removed) * kept;
                if (left > 0) {
                    TownStorage.insert(List.of(container), removed.copyWithCount(left));
                }
                if (kept > 0) {
                    stacks++;
                }
            }
        }
        return moved;
    }

    private static Item item(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null) {
            return null;
        }
        Item item = BuiltInRegistries.ITEM.get(key);
        return item == null || item == net.minecraft.world.item.Items.AIR ? null : item;
    }
}
