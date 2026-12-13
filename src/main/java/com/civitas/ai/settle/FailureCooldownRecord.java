package com.civitas.ai.settle;

/** Persisted cooldown summary keyed by target + reason + world version. */
public record FailureCooldownRecord(
        String key,
        String targetKey,
        String reason,
        long worldVersion,
        int failures,
        long untilTick) {

    public FailureCooldownRecord {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("key must not be blank");
        }
        if (targetKey == null || targetKey.isBlank()) {
            throw new IllegalArgumentException("targetKey must not be blank");
        }
        reason = reason == null ? "" : reason;
        if (worldVersion < 0L || untilTick < 0L) {
            throw new IllegalArgumentException("cooldown times must not be negative");
        }
        if (failures <= 0) {
            throw new IllegalArgumentException("failures must be positive");
        }
    }
}
