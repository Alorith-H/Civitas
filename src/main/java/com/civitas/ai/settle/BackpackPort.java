package com.civitas.ai.settle;

import com.civitas.ai.core.ItemInventory;
import java.util.Map;
import java.util.Objects;

/**
 * In-memory backpack port with a total-item capacity. Capacity is deliberately
 * coarse (slots are not modelled) but it is enough to prove that a full
 * backpack produces a DEPOSIT_ITEM obligation instead of losing material.
 */
public final class BackpackPort {
    private final String id;
    private final ItemInventory contents;
    private final int capacity;

    public BackpackPort(String id, int capacity) {
        this(id, capacity, Map.of());
    }

    public BackpackPort(String id, int capacity, Map<String, Integer> initialContents) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("backpack id must not be blank");
        }
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.id = id;
        this.capacity = capacity;
        this.contents = new ItemInventory("backpack:" + id);
        Objects.requireNonNull(initialContents, "initialContents");
        for (Map.Entry<String, Integer> entry : initialContents.entrySet()) {
            if (entry.getValue() == null || entry.getValue() < 0) {
                throw new IllegalArgumentException("initial quantity must not be negative");
            }
            if (entry.getValue() > 0) {
                contents.add(entry.getKey(), entry.getValue());
            }
        }
        if (used() > capacity) {
            throw new IllegalArgumentException("initial contents exceed backpack capacity");
        }
    }

    public String id() {
        return id;
    }

    public int capacity() {
        return capacity;
    }

    public int quantity(String itemId) {
        return contents.quantity(itemId);
    }

    public int used() {
        int total = 0;
        for (int count : contents.snapshot().values()) {
            total += count;
        }
        return total;
    }

    public int free() {
        return capacity - used();
    }

    public boolean canAccept(int count) {
        return count > 0 && count <= free();
    }

    public Map<String, Integer> contents() {
        return contents.snapshot();
    }

    ItemInventory inventory() {
        return contents;
    }
}
