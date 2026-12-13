package com.civitas.ai.settle;

import java.util.Objects;

/**
 * One container reservation. A reservation is a promise, not an item movement;
 * it is released, consumed by the owning task, or invalidated when the real
 * container stock no longer covers it (for example after a player takes items).
 */
public final class Reservation {
    public enum Status {
        ACTIVE,
        RELEASED,
        INVALIDATED
    }

    private final String reservationId;
    private final String taskId;
    private final String containerId;
    private final String itemId;
    private final long claimEpoch;
    private final long taskRevision;
    private final long leaseExpireTick;
    private final long createdTick;
    private int count;
    private Status status;
    private String note;

    public Reservation(String reservationId, String taskId, String containerId, String itemId,
                       int count, long claimEpoch, long taskRevision, long leaseExpireTick,
                       long createdTick, Status status, String note) {
        if (reservationId == null || reservationId.isBlank()) {
            throw new IllegalArgumentException("reservationId must not be blank");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (containerId == null || containerId.isBlank()) {
            throw new IllegalArgumentException("containerId must not be blank");
        }
        if (itemId == null || itemId.isBlank()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
        if (count < 0) {
            throw new IllegalArgumentException("reservation count must not be negative");
        }
        if (claimEpoch < 1L || taskRevision < 0L || leaseExpireTick < 0L || createdTick < 0L) {
            throw new IllegalArgumentException("invalid reservation lease metadata");
        }
        this.reservationId = reservationId;
        this.taskId = taskId;
        this.containerId = containerId;
        this.itemId = itemId;
        this.count = count;
        this.claimEpoch = claimEpoch;
        this.taskRevision = taskRevision;
        this.leaseExpireTick = leaseExpireTick;
        this.createdTick = createdTick;
        this.status = Objects.requireNonNull(status, "status");
        this.note = note == null ? "" : note;
    }

    public String reservationId() {
        return reservationId;
    }

    public String taskId() {
        return taskId;
    }

    public String containerId() {
        return containerId;
    }

    public String itemId() {
        return itemId;
    }

    public int count() {
        return count;
    }

    public long claimEpoch() {
        return claimEpoch;
    }

    public long taskRevision() {
        return taskRevision;
    }

    public long leaseExpireTick() {
        return leaseExpireTick;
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

    public boolean active() {
        return status == Status.ACTIVE && count > 0;
    }

    void reduce(int amount) {
        if (amount < 0 || amount > count) {
            throw new IllegalArgumentException("invalid reservation reduction");
        }
        count -= amount;
    }

    void restore(int previousCount, Status previousStatus) {
        count = previousCount;
        status = previousStatus;
    }

    void mark(Status next, String nextNote) {
        status = Objects.requireNonNull(next, "next");
        note = nextNote == null ? "" : nextNote;
    }
}
