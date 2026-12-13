package com.civitas.ai.settle;

import java.util.Objects;

/** Persisted summary of one active/restorable task claim. */
public record TaskSummary(
        String taskId,
        String citizenId,
        Status status,
        long claimEpoch,
        long taskRevision,
        long leaseExpireTick,
        String note) {

    public enum Status {
        ACTIVE,
        SUSPENDED,
        WAITING_SUPPLY,
        UNLOADED,
        INDETERMINATE,
        CANCELLED,
        COMPLETED
    }

    public TaskSummary {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (citizenId == null || citizenId.isBlank()) {
            throw new IllegalArgumentException("citizenId must not be blank");
        }
        Objects.requireNonNull(status, "status");
        if (claimEpoch < 1L) {
            throw new IllegalArgumentException("claimEpoch must be at least 1");
        }
        if (taskRevision < 0L || leaseExpireTick < 0L) {
            throw new IllegalArgumentException("revision and lease must not be negative");
        }
        note = note == null ? "" : note;
    }

    public TaskSummary with(Status next, String nextNote) {
        return new TaskSummary(taskId, citizenId, next, claimEpoch, taskRevision,
                leaseExpireTick, nextNote);
    }
}
