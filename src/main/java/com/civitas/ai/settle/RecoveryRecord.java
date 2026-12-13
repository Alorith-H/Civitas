package com.civitas.ai.settle;

import java.util.List;
import java.util.Objects;

/** Diagnostic record for a RECOVER or INDETERMINATE outcome. */
public record RecoveryRecord(
        String recoveryId,
        String operationId,
        String taskId,
        long tick,
        TransactionPhase failedPhase,
        String reason,
        boolean compensated,
        boolean isolated,
        List<String> uncertainOperationIds,
        String visibleState) {

    public RecoveryRecord {
        if (recoveryId == null || recoveryId.isBlank()) {
            throw new IllegalArgumentException("recoveryId must not be blank");
        }
        if (operationId == null || operationId.isBlank()) {
            throw new IllegalArgumentException("operationId must not be blank");
        }
        taskId = taskId == null ? "" : taskId;
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must not be negative");
        }
        Objects.requireNonNull(failedPhase, "failedPhase");
        reason = reason == null ? "" : reason;
        uncertainOperationIds = List.copyOf(
                Objects.requireNonNull(uncertainOperationIds, "uncertainOperationIds"));
        visibleState = visibleState == null ? "" : visibleState;
    }
}
