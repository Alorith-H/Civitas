package com.civitas.ai.supply;

import java.util.List;
import java.util.Objects;

/**
 * Result of running one supply handler. A blocked result may name a dependency
 * so the pipeline can register it before releasing the executor.
 */
public record SupplyExecution(Outcome outcome, String detail, String evidence,
                              String dependencyId, String dependencyKind,
                              List<String> obligationIds) {

    public enum Outcome {
        SUCCESS,
        BLOCKED,
        FAILED,
        WAITING
    }

    public SupplyExecution {
        Objects.requireNonNull(outcome, "outcome");
        detail = detail == null ? "" : detail;
        evidence = evidence == null ? "" : evidence;
        dependencyId = dependencyId == null ? "" : dependencyId;
        dependencyKind = dependencyKind == null ? "" : dependencyKind;
        obligationIds = List.copyOf(Objects.requireNonNull(obligationIds, "obligationIds"));
    }

    public static SupplyExecution success(String detail, String evidence) {
        return new SupplyExecution(Outcome.SUCCESS, detail, evidence, "", "", List.of());
    }

    public static SupplyExecution blocked(String reason) {
        return new SupplyExecution(Outcome.BLOCKED, reason, "", "", "", List.of());
    }

    public static SupplyExecution blocked(String reason, String dependencyId,
                                          String dependencyKind) {
        return new SupplyExecution(Outcome.BLOCKED, reason, "", dependencyId,
                dependencyKind, List.of());
    }

    public static SupplyExecution blocked(String reason, String dependencyId,
                                          String dependencyKind, List<String> obligationIds) {
        return new SupplyExecution(Outcome.BLOCKED, reason, "", dependencyId,
                dependencyKind, obligationIds);
    }

    public static SupplyExecution failed(String reason) {
        return new SupplyExecution(Outcome.FAILED, reason, "", "", "", List.of());
    }

    public static SupplyExecution waiting(String reason) {
        return new SupplyExecution(Outcome.WAITING, reason, "", "", "", List.of());
    }

    public boolean hasDependency() {
        return !dependencyId.isBlank();
    }
}
