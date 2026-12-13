package com.civitas.ai.build;

import com.civitas.ai.core.BlockOperation;
import java.util.List;
import java.util.Objects;

/**
 * Result of one scheduler step. {@code phases} is the concrete phase trace of
 * the current operation and is used by tests to assert the frozen order.
 */
public record BuildStepResult(
        Outcome outcome,
        String packageId,
        String operationId,
        String reason,
        List<BlockOperation.Phase> phases,
        NavigationIntent navigationIntent,
        boolean alreadySatisfied,
        int packageCursor,
        boolean packageComplete,
        boolean jobComplete,
        String accessId,
        String accessDisplay) {

    public enum Outcome {
        OPERATION_SUCCESS,
        FAILED_SKIPPED,
        PACKAGE_COMPLETE,
        JOB_COMPLETE,
        BLOCKED,
        FAILED;

        public boolean terminalForPackage() {
            return this == PACKAGE_COMPLETE || this == JOB_COMPLETE
                    || this == BLOCKED || this == FAILED;
        }
    }

    public BuildStepResult {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(packageId, "packageId");
        reason = reason == null ? "" : reason;
        phases = List.copyOf(Objects.requireNonNull(phases, "phases"));
        if (packageCursor < 0) {
            throw new IllegalArgumentException("packageCursor must not be negative");
        }
        accessId = accessId == null || accessId.isBlank() ? null : accessId;
        accessDisplay = accessDisplay == null ? "" : accessDisplay;
    }

    public boolean success() {
        return outcome == Outcome.OPERATION_SUCCESS
                || outcome == Outcome.PACKAGE_COMPLETE
                || outcome == Outcome.JOB_COMPLETE;
    }

    public boolean blocked() {
        return outcome == Outcome.BLOCKED;
    }
}
