package com.civitas.ai.core;

import java.util.Objects;

/**
 * Immutable lease token carried by navigation, reservations, callbacks, and
 * settlement. Any mismatch with current state must be rejected as stale.
 */
public record ClaimToken(
        String taskId,
        String citizenId,
        long claimEpoch,
        long taskRevision,
        long leaseExpireTick,
        ControlMode ownerSystem) {

    public ClaimToken {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (citizenId == null || citizenId.isBlank()) {
            throw new IllegalArgumentException("citizenId must not be blank");
        }
        if (claimEpoch < 1L) {
            throw new IllegalArgumentException("claimEpoch must be at least 1");
        }
        if (taskRevision < 0L) {
            throw new IllegalArgumentException("taskRevision must not be negative");
        }
        if (leaseExpireTick < 0L) {
            throw new IllegalArgumentException("leaseExpireTick must not be negative");
        }
        Objects.requireNonNull(ownerSystem, "ownerSystem");
    }
}
