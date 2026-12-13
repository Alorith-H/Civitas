package com.civitas.ai.settle;

import java.util.Objects;

/**
 * A DEPOSIT_ITEM obligation. Material backing an OPEN obligation lives in the
 * settlement custody account, not in a usable backpack/container. Completing
 * the obligation moves it to a real destination and closes the record.
 */
public final class DepositObligation {
    public enum Status {
        OPEN,
        COMPLETED,
        CANCELLED
    }

    private final String obligationId;
    private final String taskId;
    private final String itemId;
    private final int count;
    private final String targetId;
    private final long createdTick;
    private Status status;
    private String note;

    public DepositObligation(String obligationId, String taskId, String itemId, int count,
                             String targetId, long createdTick, Status status, String note) {
        if (obligationId == null || obligationId.isBlank()) {
            throw new IllegalArgumentException("obligationId must not be blank");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (itemId == null || itemId.isBlank()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("obligation count must be positive");
        }
        if (createdTick < 0L) {
            throw new IllegalArgumentException("createdTick must not be negative");
        }
        this.obligationId = obligationId;
        this.taskId = taskId;
        this.itemId = itemId;
        this.count = count;
        this.targetId = targetId == null ? "" : targetId;
        this.createdTick = createdTick;
        this.status = Objects.requireNonNull(status, "status");
        this.note = note == null ? "" : note;
    }

    public String obligationId() {
        return obligationId;
    }

    public String taskId() {
        return taskId;
    }

    public String itemId() {
        return itemId;
    }

    public int count() {
        return count;
    }

    public String targetId() {
        return targetId;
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
