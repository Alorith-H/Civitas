package com.civitas.ai.core;

/** Frozen task lifecycle states. */
public enum TaskStatus {
    OPEN,
    CLAIMED,
    RUNNING,
    WAITING,
    BLOCKED,
    SUSPENDED,
    SUCCESS,
    FAILED,
    CANCELLED;

    public boolean isTerminal() {
        return this == SUCCESS || this == FAILED || this == CANCELLED;
    }

    /** Whether the frozen table says a valid, time-limited lease may exist. */
    public boolean holdsClaim() {
        return this == CLAIMED || this == RUNNING || this == WAITING || this == SUSPENDED;
    }

    /** States that must never retain an executor lease. */
    public boolean mustReleaseExecutor() {
        return this == OPEN || this == BLOCKED || isTerminal();
    }
}
