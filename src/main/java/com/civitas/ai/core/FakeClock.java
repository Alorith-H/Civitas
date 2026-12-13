package com.civitas.ai.core;

/** A single, explicit server tick source for deterministic logic tests. */
public final class FakeClock {
    private long tick;

    public FakeClock() {
        this(0L);
    }

    public FakeClock(long initialTick) {
        if (initialTick < 0L) {
            throw new IllegalArgumentException("tick must not be negative");
        }
        this.tick = initialTick;
    }

    public long now() {
        return tick;
    }

    public long tick() {
        return tick;
    }

    public void advance(long delta) {
        if (delta < 0L) {
            throw new IllegalArgumentException("delta must not be negative");
        }
        advanceTo(tick + delta);
    }

    public void advanceTo(long target) {
        if (target < tick) {
            throw new IllegalArgumentException("clock cannot move backwards");
        }
        tick = target;
    }

    public void set(long target) {
        if (target < 0L) {
            throw new IllegalArgumentException("tick must not be negative");
        }
        tick = target;
    }
}
