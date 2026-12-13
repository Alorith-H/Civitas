package com.civitas.ai.need;

/**
 * Re-validation performed before a suspended production context may resume.
 * The coordinator itself additionally checks the exact task revision, target
 * identity and lease token.
 */
public record RestoreCheck(
        boolean needStillActive,
        boolean inventoryAvailable,
        boolean stanceValid,
        boolean targetStillValid) {

    public static RestoreCheck allValid() {
        return new RestoreCheck(true, true, true, true);
    }
}
