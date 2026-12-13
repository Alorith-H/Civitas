package com.civitas.ai.build;

import com.civitas.ai.core.TargetKey;
import com.civitas.ai.nav.StandPoint;
import java.util.Objects;

/**
 * Record-only MOVE output. The prototype does not call a real
 * {@code NavigationAdapter}; a later adapter may consume this intent, but this
 * step makes no in-game movement claim.
 */
public record NavigationIntent(
        String taskId,
        String packageId,
        String operationId,
        TargetKey target,
        StandPoint stand,
        String accessRef,
        long sequence,
        long requestedTick,
        String detail) {

    public NavigationIntent {
        requireText(taskId, "taskId");
        requireText(packageId, "packageId");
        requireText(operationId, "operationId");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(stand, "stand");
        if (sequence < 0L || requestedTick < 0L) {
            throw new IllegalArgumentException("sequence/requestedTick must not be negative");
        }
        detail = detail == null ? "" : detail;
    }

    public boolean usesAccess() {
        return accessRef != null && !accessRef.isBlank();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
