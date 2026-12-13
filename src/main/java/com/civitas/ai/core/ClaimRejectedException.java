package com.civitas.ai.core;

/** Raised when a claim cannot be granted, with an explicit machine-readable reason. */
public class ClaimRejectedException extends IllegalStateException {
    public enum Reason {
        NOT_OPEN,
        TASK_ALREADY_CLAIMED,
        CITIZEN_BUSY,
        TARGET_LOCKED,
        SHADOW_MODE,
        INVALID_LEASE,
        NOT_CLAIM_HOLDER
    }

    private final Reason reason;

    public ClaimRejectedException(Reason reason, String taskId, String detail) {
        super("claim rejected for task " + taskId + " (" + reason + "): " + detail);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
