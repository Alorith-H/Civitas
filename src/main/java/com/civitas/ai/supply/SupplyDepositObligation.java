package com.civitas.ai.supply;

import com.civitas.ai.settle.PortRef;
import java.util.Objects;

/**
 * Pure-logic deposit obligation used when a destination cannot accept the full
 * load. The unmatched material stays in its current backpack/container; it is
 * never deleted and never treated as freely available stock until the
 * obligation is fulfilled.
 */
public final class SupplyDepositObligation {
    public enum Status {
        OPEN,
        COMPLETED,
        CANCELLED
    }

    private final String obligationId;
    private final String taskId;
    private final PortRef source;
    private final PortRef destination;
    private final String itemId;
    private final int count;
    private final long createdTick;
    private Status status;
    private String note;

    public SupplyDepositObligation(String obligationId, String taskId, PortRef source,
                                   PortRef destination, String itemId, int count,
                                   long createdTick, String note) {
        if (obligationId == null || obligationId.isBlank()) {
            throw new IllegalArgumentException("obligationId must not be blank");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(destination, "destination");
        if (itemId == null || itemId.isBlank()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        if (createdTick < 0L) {
            throw new IllegalArgumentException("createdTick must not be negative");
        }
        this.obligationId = obligationId;
        this.taskId = taskId;
        this.source = source;
        this.destination = destination;
        this.itemId = itemId;
        this.count = count;
        this.createdTick = createdTick;
        this.status = Status.OPEN;
        this.note = note == null ? "" : note;
    }

    public String obligationId() {
        return obligationId;
    }

    public String taskId() {
        return taskId;
    }

    public PortRef source() {
        return source;
    }

    public PortRef destination() {
        return destination;
    }

    public String itemId() {
        return itemId;
    }

    public int count() {
        return count;
    }

    public long createdTick() {
        return createdTick;
    }

    public Status status() {
        return status;
    }

    public String note() {
        return note;
    }

    public boolean open() {
        return status == Status.OPEN;
    }

    void mark(Status next, String nextNote) {
        status = Objects.requireNonNull(next, "next");
        note = nextNote == null ? "" : nextNote;
    }
}
