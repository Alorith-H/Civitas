package com.civitas.ai.core;

/**
 * Which system owns a task, citizen, or target.
 *
 * <p>Step 2 deliberately never leaves {@link #LEGACY} in production code. The
 * enum exists so later migration work can persist ownership explicitly instead
 * of inferring it from a feature flag.</p>
 */
public enum ControlMode {
    /** Only the old path may act; the new core may not claim or write. */
    LEGACY,
    /** The new core may compute read-only suggestions but may not claim/write. */
    SHADOW,
    /** Only the new core may act. */
    NEW;

    /** The safe default for the whole step-2 implementation. */
    public static final ControlMode DEFAULT = LEGACY;

    public boolean canClaim() {
        return this != SHADOW;
    }
}
