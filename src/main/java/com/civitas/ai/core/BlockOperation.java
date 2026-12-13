package com.civitas.ai.core;

import java.util.Objects;

/**
 * One independently verifiable block operation. A failure or skip never marks
 * the operation successful; only VERIFY plus SETTLE can do that.
 */
public final class BlockOperation {
    public enum Type {
        PLACE,
        BREAK,
        CLEAR,
        VERIFY
    }

    /** Frozen execution order, with PREPARE_ACCESS optional. */
    public enum Phase {
        CHECK,
        ENSURE_ITEM,
        RESOLVE_STAND,
        PREPARE_ACCESS,
        MOVE,
        ACT,
        VERIFY,
        SETTLE,
        COMPLETE,
        FAILED
    }

    public enum Status {
        PENDING,
        RUNNING,
        SUCCESS,
        FAILED,
        SKIPPED;

        public boolean isTerminal() {
            return this == SUCCESS || this == FAILED || this == SKIPPED;
        }
    }

    private final String operationId;
    private final String taskId;
    private final String packageId;
    private final TargetKey targetKey;
    private final Type type;
    private final String expectedState;
    private final String requiredItemId;
    private final int count;
    private final String stand;
    private final String accessRef;
    private final long claimEpoch;
    private final long taskRevision;
    private int retryBudget;

    private Status status = Status.PENDING;
    private Phase phase = Phase.CHECK;
    private boolean verified;
    private String failReason;

    public BlockOperation(String operationId, String taskId, String packageId,
                          TargetKey targetKey, Type type, String expectedState,
                          String requiredItemId, int count, String stand,
                          String accessRef, long claimEpoch, long taskRevision,
                          int retryBudget) {
        this.operationId = requireText(operationId, "operationId");
        this.taskId = requireText(taskId, "taskId");
        this.packageId = requireText(packageId, "packageId");
        this.targetKey = Objects.requireNonNull(targetKey, "targetKey");
        this.type = Objects.requireNonNull(type, "type");
        this.expectedState = requireText(expectedState, "expectedState");
        this.requiredItemId = requiredItemId == null || requiredItemId.isBlank() ? null : requiredItemId;
        if (this.requiredItemId != null && count <= 0) {
            throw new IllegalArgumentException("item-consuming operations need a positive count");
        }
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative");
        }
        this.count = count;
        this.stand = stand;
        this.accessRef = accessRef;
        if (claimEpoch < 0L || taskRevision < 0L) {
            throw new IllegalArgumentException("claim epoch/revision must not be negative");
        }
        this.claimEpoch = claimEpoch;
        this.taskRevision = taskRevision;
        if (retryBudget < 0) {
            throw new IllegalArgumentException("retryBudget must not be negative");
        }
        this.retryBudget = retryBudget;
    }

    public BlockOperation(String operationId, String taskId, String packageId,
                          TargetKey targetKey, Type type, String expectedState,
                          String requiredItemId, int count, int retryBudget) {
        this(operationId, taskId, packageId, targetKey, type, expectedState,
                requiredItemId, count, null, null, 0L, 0L, retryBudget);
    }

    public String operationId() {
        return operationId;
    }

    public String taskId() {
        return taskId;
    }

    public String packageId() {
        return packageId;
    }

    public TargetKey targetKey() {
        return targetKey;
    }

    public Type type() {
        return type;
    }

    public String expectedState() {
        return expectedState;
    }

    public String requiredItemId() {
        return requiredItemId;
    }

    public int count() {
        return count;
    }

    public String stand() {
        return stand;
    }

    public String accessRef() {
        return accessRef;
    }

    public long claimEpoch() {
        return claimEpoch;
    }

    public long taskRevision() {
        return taskRevision;
    }

    public int retryBudget() {
        return retryBudget;
    }

    public Status status() {
        return status;
    }

    public Phase phase() {
        return phase;
    }

    public boolean verified() {
        return verified;
    }

    public String failReason() {
        return failReason;
    }

    public void start() {
        if (status != Status.PENDING) {
            throw new IllegalStateException("operation is not pending: " + status);
        }
        status = Status.RUNNING;
        phase = Phase.CHECK;
    }

    /**
     * Advances one phase. PREPARE_ACCESS can be skipped from RESOLVE_STAND when
     * no climb is required. VERIFY and SETTLE have dedicated guarded methods.
     */
    public void advance(Phase next) {
        Objects.requireNonNull(next, "next");
        if (status != Status.RUNNING) {
            throw new IllegalStateException("operation is not running: " + status);
        }
        boolean legal = switch (phase) {
            case CHECK -> next == Phase.ENSURE_ITEM;
            case ENSURE_ITEM -> next == Phase.RESOLVE_STAND;
            case RESOLVE_STAND -> next == Phase.PREPARE_ACCESS || next == Phase.MOVE;
            case PREPARE_ACCESS -> next == Phase.MOVE;
            case MOVE -> next == Phase.ACT;
            case ACT -> next == Phase.VERIFY;
            default -> false;
        };
        if (!legal) {
            throw new IllegalStateException("illegal operation phase " + phase + " -> " + next);
        }
        phase = next;
    }

    /**
     * VERIFY must compare the actual world/inventory result. A failed compare
     * moves the operation to FAILED and can never be settled.
     */
    public void verify(boolean actualMatchesExpected) {
        if (status != Status.RUNNING || phase != Phase.VERIFY) {
            throw new IllegalStateException("verify requires RUNNING + VERIFY");
        }
        if (!actualMatchesExpected) {
            fail("verification did not match expected state " + expectedState);
            return;
        }
        verified = true;
        phase = Phase.SETTLE;
    }

    /** Commits a verified operation. This is the only path to SUCCESS. */
    public void settle() {
        if (status != Status.RUNNING || phase != Phase.SETTLE || !verified) {
            throw new IllegalStateException("settle requires a verified SETTLE phase");
        }
        status = Status.SUCCESS;
        phase = Phase.COMPLETE;
    }

    /**
     * CHECK found the target already satisfied. No item is consumed; the
     * operation still records an explicit verification result.
     */
    public void completeAlreadySatisfied() {
        if (status != Status.PENDING && status != Status.RUNNING) {
            throw new IllegalStateException("operation cannot be completed from " + status);
        }
        status = Status.SUCCESS;
        phase = Phase.COMPLETE;
        verified = true;
        failReason = null;
    }

    public void fail(String reason) {
        if (status.isTerminal()) {
            throw new IllegalStateException("terminal operation cannot fail again: " + status);
        }
        status = Status.FAILED;
        phase = Phase.FAILED;
        verified = false;
        failReason = requireText(reason, "reason");
    }

    /** Marks a failed operation skipped so the package can record and move on. */
    public void skip(String reason) {
        if (status != Status.FAILED) {
            throw new IllegalStateException("only a failed operation can be skipped");
        }
        status = Status.SKIPPED;
        failReason = reason == null || reason.isBlank() ? failReason : reason;
    }

    /** Retries this single operation from CHECK without touching package progress. */
    public boolean retry() {
        if (status != Status.FAILED || retryBudget <= 0) {
            return false;
        }
        retryBudget--;
        status = Status.RUNNING;
        phase = Phase.CHECK;
        verified = false;
        failReason = null;
        return true;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
