package com.civitas.ai.settle;

import java.util.List;
import java.util.Objects;

/** Observable phase history for one operation id. */
public record OperationRecord(
        String operationId,
        String taskId,
        String type,
        List<TransactionPhase> phases,
        TransactionResult.Status status,
        String detail) {

    public OperationRecord {
        if (operationId == null || operationId.isBlank()) {
            throw new IllegalArgumentException("operationId must not be blank");
        }
        taskId = taskId == null ? "" : taskId;
        type = type == null ? "" : type;
        phases = List.copyOf(Objects.requireNonNull(phases, "phases"));
        Objects.requireNonNull(status, "status");
        detail = detail == null ? "" : detail;
    }

    public boolean visited(TransactionPhase phase) {
        return phases.contains(phase);
    }
}
