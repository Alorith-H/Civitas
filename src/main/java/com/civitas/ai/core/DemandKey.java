package com.civitas.ai.core;

/**
 * Aggregation identity: town + item/component + destination + priority.
 * Two consumers with the same key share one net supply requirement.
 */
public record DemandKey(String townId, String itemId, String destination, int priority) {
    public DemandKey {
        if (townId == null || townId.isBlank()) {
            throw new IllegalArgumentException("townId must not be blank");
        }
        if (itemId == null || itemId.isBlank()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
        if (destination == null || destination.isBlank()) {
            throw new IllegalArgumentException("destination must not be blank");
        }
    }
}
