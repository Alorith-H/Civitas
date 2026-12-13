package com.civitas.ai.supply;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.TaskStatus;
import java.util.Objects;

/** Snapshot of one supply-pipeline execution. */
public record SupplyRunResult(String taskId, String citizenId, TaskStatus status,
                              SupplyExecution execution, ClaimToken token) {
    public SupplyRunResult {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (citizenId == null || citizenId.isBlank()) {
            throw new IllegalArgumentException("citizenId must not be blank");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(execution, "execution");
    }

    public SupplyExecution.Outcome outcome() {
        return execution.outcome();
    }

    public boolean successful() {
        return status == TaskStatus.SUCCESS;
    }
}
