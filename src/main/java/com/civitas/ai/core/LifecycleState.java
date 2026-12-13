package com.civitas.ai.core;

/** Orthogonal entity lifecycle axis from the frozen protocol. */
public enum LifecycleState {
    LOADED,
    UNLOADED,
    DEAD,
    REMOVED;

    public boolean canAdvanceActions() {
        return this == LOADED;
    }
}
