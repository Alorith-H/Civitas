package com.civitas.ai.supply;

import com.civitas.ai.core.ControlMode;

/**
 * Raised when a citizen, target, or town cannot be handed to the requesting
 * control system without creating a second owner.
 */
public final class OwnershipDeniedException extends IllegalStateException {
    private final OwnerRegistry.Scope scope;
    private final String ownerId;
    private final ControlMode current;
    private final ControlMode requested;

    public OwnershipDeniedException(OwnerRegistry.Scope scope, String ownerId,
                                    ControlMode current, ControlMode requested,
                                    String detail) {
        super("ownership denied for " + scope + ":" + ownerId
                + " (current=" + current + ", requested=" + requested + "): " + detail);
        this.scope = scope;
        this.ownerId = ownerId;
        this.current = current;
        this.requested = requested;
    }

    public OwnerRegistry.Scope scope() {
        return scope;
    }

    public String ownerId() {
        return ownerId;
    }

    public ControlMode current() {
        return current;
    }

    public ControlMode requested() {
        return requested;
    }
}
