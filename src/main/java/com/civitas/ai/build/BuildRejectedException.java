package com.civitas.ai.build;

import java.util.Objects;

/**
 * Explicit rejection for the pure-logic construction protocol.
 *
 * <p>This exception never carries a Minecraft object. It is deliberately
 * separate from {@code OwnershipDeniedException} so a caller can distinguish a
 * control-mode rejection from a package/target/lifecycle rejection.</p>
 */
public final class BuildRejectedException extends IllegalStateException {
    public enum Reason {
        WRONG_CONTROL_MODE,
        UNKNOWN_JOB,
        UNKNOWN_PACKAGE,
        PACKAGE_ALREADY_COMPLETE,
        ALREADY_CLAIMED,
        NOT_CLAIMED,
        TARGET_LOCKED,
        CITIZEN_BUSY,
        INVALID_STATE
    }

    private final Reason reason;
    private final String detail;

    public BuildRejectedException(Reason reason, String detail) {
        super("construction rejected (" + Objects.requireNonNull(reason, "reason")
                + "): " + (detail == null ? "" : detail));
        this.reason = reason;
        this.detail = detail == null ? "" : detail;
    }

    public Reason reason() {
        return reason;
    }

    public String detail() {
        return detail;
    }
}
