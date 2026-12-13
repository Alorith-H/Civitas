package com.civitas.ai.need;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;

/**
 * A player's exclusive target ownership after the NPC lease was revoked.
 * The player is not an NPC claimant and does not appear in {@code ClaimTable}.
 */
public record PlayerWorkClaim(
        String taskId,
        String playerId,
        String targetLockOwner,
        TargetKey targetKey,
        long revokedClaimEpoch,
        long taskRevisionAtTakeover,
        long takenAtTick) {

    public PlayerWorkClaim {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (playerId == null || playerId.isBlank()) {
            throw new IllegalArgumentException("playerId must not be blank");
        }
        if (targetLockOwner == null || targetLockOwner.isBlank()) {
            throw new IllegalArgumentException("targetLockOwner must not be blank");
        }
        if (targetKey == null) {
            throw new IllegalArgumentException("targetKey must not be null");
        }
        if (revokedClaimEpoch < 1L) {
            throw new IllegalArgumentException("revokedClaimEpoch must be at least 1");
        }
        if (taskRevisionAtTakeover < 0L || takenAtTick < 0L) {
            throw new IllegalArgumentException("takeover tick/revision must not be negative");
        }
    }

    public ControlMode ownerSystem() {
        return ControlMode.NEW;
    }

    public String display() {
        return "player:" + playerId + "@" + targetKey.display();
    }
}
