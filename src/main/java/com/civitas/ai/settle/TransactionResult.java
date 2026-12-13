package com.civitas.ai.settle;

import com.civitas.ai.core.LedgerEntry;
import java.util.List;
import java.util.Objects;

/**
 * Immutable result of one settlement operation. Replaying the same
 * operationId returns this exact result instance from the service cache.
 */
public record TransactionResult(
        String operationId,
        String taskId,
        Status status,
        TransactionPhase phase,
        String detail,
        List<LedgerEntry> ledgerEntries,
        String recoveryId) {

    public enum Status {
        /** Fully settled; all expected changes verified. */
        COMMITTED,
        /** Refused before any mutation (bad input, missing recipe, no provenance...). */
        REJECTED,
        /** Old epoch/revision/lease; no world mutation. */
        STALE_TOKEN,
        /** Temporarily unable to act (unloaded citizen, isolated task...). */
        BLOCKED,
        /** Partial commit was detected and handled by RECOVER; never blindly replayed. */
        RECOVER,
        /** Crash left the outcome unknown; task/operation isolated, no auto resend. */
        INDETERMINATE
    }

    public TransactionResult {
        if (operationId == null || operationId.isBlank()) {
            throw new IllegalArgumentException("operationId must not be blank");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(phase, "phase");
        detail = detail == null ? "" : detail;
        ledgerEntries = List.copyOf(Objects.requireNonNull(ledgerEntries, "ledgerEntries"));
        recoveryId = recoveryId == null ? "" : recoveryId;
    }

    public boolean committed() {
        return status == Status.COMMITTED;
    }

    public boolean hasRecovery() {
        return !recoveryId.isEmpty();
    }
}
