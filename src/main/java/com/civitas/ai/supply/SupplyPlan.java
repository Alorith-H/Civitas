package com.civitas.ai.supply;

import com.civitas.ai.core.ControlMode;
import java.util.List;
import java.util.Objects;

/** Read-only planning/scoring result. Nothing in this record mutates the world. */
public record SupplyPlan(String taskId, String townId, ControlMode mode,
                         boolean executable, int score, List<String> blockers) {
    public SupplyPlan {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (townId == null || townId.isBlank()) {
            throw new IllegalArgumentException("townId must not be blank");
        }
        Objects.requireNonNull(mode, "mode");
        blockers = List.copyOf(Objects.requireNonNull(blockers, "blockers"));
    }
}
