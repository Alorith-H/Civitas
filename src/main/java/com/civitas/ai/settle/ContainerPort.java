package com.civitas.ai.settle;

import com.civitas.ai.core.ItemInventory;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * In-memory container port. The total contents are the authoritative stock;
 * {@code reserved} is a promise held for one or more tasks. Only
 * {@code quantity - reserved} is freely available.
 */
public final class ContainerPort {
    private final String id;
    private final ItemInventory contents;
    private final Map<String, Integer> reserved = new LinkedHashMap<>();
    private boolean loaded = true;

    public ContainerPort(String id) {
        this(id, Map.of());
    }

    public ContainerPort(String id, Map<String, Integer> initialContents) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("container id must not be blank");
        }
        this.id = id;
        this.contents = new ItemInventory("container:" + id);
        Objects.requireNonNull(initialContents, "initialContents");
        for (Map.Entry<String, Integer> entry : initialContents.entrySet()) {
            if (entry.getValue() == null || entry.getValue() < 0) {
                throw new IllegalArgumentException("initial quantity must not be negative");
            }
            if (entry.getValue() > 0) {
                contents.add(entry.getKey(), entry.getValue());
            }
        }
    }

    public String id() {
        return id;
    }

    public int quantity(String itemId) {
        return contents.quantity(itemId);
    }

    public int reserved(String itemId) {
        return reserved.getOrDefault(itemId, 0);
    }

    public int available(String itemId) {
        return Math.max(0, quantity(itemId) - reserved(itemId));
    }

    public boolean isLoaded() {
        return loaded;
    }

    public void setLoaded(boolean loaded) {
        this.loaded = loaded;
    }

    public Map<String, Integer> contents() {
        return contents.snapshot();
    }

    public Map<String, Integer> reservations() {
        return Map.copyOf(reserved);
    }

    ItemInventory inventory() {
        return contents;
    }

    void reserve(String itemId, int count) {
        requirePositive(count);
        if (available(itemId) < count) {
            throw new IllegalStateException("container " + id + " cannot reserve " + count
                    + " x " + itemId + " (available " + available(itemId) + ")");
        }
        reserved.merge(itemId, count, Integer::sum);
    }

    void release(String itemId, int count) {
        requirePositive(count);
        int current = reserved(itemId);
        if (current < count) {
            throw new IllegalStateException("container " + id + " releases " + count
                    + " x " + itemId + " but only " + current + " reserved");
        }
        int remaining = current - count;
        if (remaining == 0) {
            reserved.remove(itemId);
        } else {
            reserved.put(itemId, remaining);
        }
    }

    /** Removes up to {@code count} reserved units, returning the amount removed. */
    int consumeReservation(String itemId, int count) {
        requirePositive(count);
        int current = reserved(itemId);
        int taken = Math.min(current, count);
        if (taken > 0) {
            release(itemId, taken);
        }
        return taken;
    }

    /** Simulates an external player taking items. Reserved units are not protected. */
    int playerTake(String itemId, int count) {
        requirePositive(count);
        int taken = Math.min(count, quantity(itemId));
        if (taken > 0) {
            contents.consume(itemId, taken);
        }
        return taken;
    }

    private static void requirePositive(int count) {
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
    }
}
