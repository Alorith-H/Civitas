package com.civitas.ai.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Tiny pure inventory used by the in-memory ledger tests. */
public final class ItemInventory {
    private final String name;
    private final Map<String, Integer> items = new LinkedHashMap<>();

    public ItemInventory(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        this.name = name;
    }

    public String name() {
        return name;
    }

    public int quantity(String itemId) {
        return items.getOrDefault(requireItem(itemId), 0);
    }

    public void add(String itemId, int count) {
        requireItem(itemId);
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        int current = quantity(itemId);
        int updated;
        try {
            updated = Math.addExact(current, count);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("inventory quantity overflow", overflow);
        }
        items.put(itemId, updated);
    }

    public boolean remove(String itemId, int count) {
        requireItem(itemId);
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        int current = quantity(itemId);
        if (current < count) {
            return false;
        }
        int updated = current - count;
        if (updated == 0) {
            items.remove(itemId);
        } else {
            items.put(itemId, updated);
        }
        return true;
    }

    /** Attempts to consume items, throwing when the inventory is insufficient. */
    public void consume(String itemId, int count) {
        if (!remove(itemId, count)) {
            throw new IllegalStateException("inventory " + name + " lacks " + count + " x " + itemId);
        }
    }

    public Map<String, Integer> snapshot() {
        return Map.copyOf(items);
    }

    private static String requireItem(String itemId) {
        Objects.requireNonNull(itemId, "itemId");
        if (itemId.isBlank()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
        return itemId;
    }
}
