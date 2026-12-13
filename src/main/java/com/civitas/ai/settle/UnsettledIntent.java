package com.civitas.ai.settle;

import java.util.Objects;

/**
 * Durable description of an intent written during PREPARE and cleared at
 * SETTLE. If a snapshot still contains one it is treated as INDETERMINATE after
 * load: never replayed, never re-debited.
 */
public record UnsettledIntent(
        String operationId,
        String taskId,
        String type,
        String source,
        String destination,
        String itemId,
        int count,
        long tick,
        String reason,
        String expected,
        TransactionPhase phase) {

    public UnsettledIntent {
        if (operationId == null || operationId.isBlank()) {
            throw new IllegalArgumentException("operationId must not be blank");
        }
        taskId = taskId == null ? "" : taskId;
        type = type == null ? "" : type;
        source = source == null ? "" : source;
        destination = destination == null ? "" : destination;
        itemId = itemId == null ? "" : itemId;
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative");
        }
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must not be negative");
        }
        reason = reason == null ? "" : reason;
        expected = expected == null ? "" : expected;
        Objects.requireNonNull(phase, "phase");
    }
}
