package com.civitas.ai.core;

import java.util.Objects;

/** Immutable record of one applied inventory/world movement. */
public record LedgerEntry(
        long tick,
        String taskId,
        String operationId,
        Action action,
        String source,
        String destination,
        String itemId,
        int count,
        String reason) {

    public enum Action {
        DEBIT,
        CREDIT,
        TRANSFER
    }

    public LedgerEntry {
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must not be negative");
        }
        taskId = requireText(taskId, "taskId");
        operationId = requireText(operationId, "operationId");
        Objects.requireNonNull(action, "action");
        source = requireText(source, "source");
        destination = requireText(destination, "destination");
        itemId = requireText(itemId, "itemId");
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        reason = requireText(reason, "reason");
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
