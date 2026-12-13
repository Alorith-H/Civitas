package com.civitas.ai.core;

/** Raised when an old epoch, revision, lease, or target token tries to act. */
public class StaleTokenException extends IllegalStateException {
    private final ClaimTable.TokenCode code;

    public StaleTokenException(ClaimTable.TokenCode code, String detail) {
        super(code + ": " + detail);
        this.code = code;
    }

    public ClaimTable.TokenCode code() {
        return code;
    }
}
