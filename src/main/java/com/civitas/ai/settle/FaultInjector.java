package com.civitas.ai.settle;

/**
 * One-shot fault injection for deterministic failure tests. The service checks
 * it before the first COMMIT mutation and after every applied mutation.
 */
public final class FaultInjector {
    static final class SimulatedPartialFailure extends RuntimeException {
        SimulatedPartialFailure(String message) {
            super(message);
        }
    }

    static final class SimulatedCrash extends RuntimeException {
        SimulatedCrash(String message) {
            super(message);
        }
    }

    private int failAfter = -1;
    private int crashAfter = -1;
    private int triggerCount;

    /** Fail (and recover) once at least this many commit mutations were applied. */
    public synchronized void failCommitAfter(int mutations) {
        if (mutations < 0) {
            throw new IllegalArgumentException("mutations must not be negative");
        }
        failAfter = mutations;
        crashAfter = -1;
    }

    /** Simulate a crash once at least this many commit mutations were applied. */
    public synchronized void crashCommitAfter(int mutations) {
        if (mutations < 0) {
            throw new IllegalArgumentException("mutations must not be negative");
        }
        crashAfter = mutations;
        failAfter = -1;
    }

    public synchronized void clear() {
        failAfter = -1;
        crashAfter = -1;
    }

    public synchronized boolean armed() {
        return failAfter >= 0 || crashAfter >= 0;
    }

    public synchronized int triggerCount() {
        return triggerCount;
    }

    synchronized void check(int appliedMutations) {
        if (crashAfter >= 0 && appliedMutations >= crashAfter) {
            crashAfter = -1;
            triggerCount++;
            throw new SimulatedCrash("crash after " + appliedMutations + " commit mutations");
        }
        if (failAfter >= 0 && appliedMutations >= failAfter) {
            failAfter = -1;
            triggerCount++;
            throw new SimulatedPartialFailure(
                    "partial commit after " + appliedMutations + " mutations");
        }
    }
}
