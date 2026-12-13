package com.civitas.ai.settle;

import java.util.Objects;

/**
 * Legal source record for a CREDIT. A credit without a matching, unconsumed
 * provenance record is rejected; this is what prevents "generate items to make
 * the test pass".
 */
public record Provenance(
        String sourceId,
        SourceKind kind,
        String taskId,
        String itemId,
        int count,
        long tick,
        String detail) {

    public enum SourceKind {
        GATHER,
        RECIPE,
        PLAYER_DEPOSIT,
        SALVAGE
    }

    public Provenance {
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
        Objects.requireNonNull(kind, "kind");
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (itemId == null || itemId.isBlank()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must not be negative");
        }
        detail = detail == null ? "" : detail;
    }
}
