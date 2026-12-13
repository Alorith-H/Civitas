package com.civitas.ai.core;

/**
 * A concrete item reservation owned by a task. The pure core stores the
 * reservation identity, not a Minecraft ItemStack.
 */
public record TaskReservation(String containerKey, String itemId, int count, String source) {
    public TaskReservation {
        if (containerKey == null || containerKey.isBlank()) {
            throw new IllegalArgumentException("containerKey must not be blank");
        }
        if (itemId == null || itemId.isBlank()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
    }
}
