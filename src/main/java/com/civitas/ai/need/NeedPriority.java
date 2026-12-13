package com.civitas.ai.need;

import java.util.Objects;

/**
 * Frozen priority order for need-driven interrupts:
 * immediate danger &gt; urgent physiology &gt; sleep/weather &gt; work &gt; social &gt; idle.
 *
 * <p>Only a strictly higher priority may interrupt an active activity. Equal
 * priorities must use an explicit hand-off instead of a second push.</p>
 */
public enum NeedPriority {
    IMMEDIATE_DANGER(60, "immediate danger"),
    URGENT_PHYSIOLOGICAL(50, "urgent physiological"),
    SLEEP_AND_WEATHER(40, "sleep and weather"),
    WORK(30, "work"),
    SOCIAL(20, "social"),
    IDLE(10, "idle");

    private final int rank;
    private final String label;

    NeedPriority(int rank, String label) {
        this.rank = rank;
        this.label = label;
    }

    public int rank() {
        return rank;
    }

    public String label() {
        return label;
    }

    public boolean outranks(NeedPriority other) {
        Objects.requireNonNull(other, "other");
        return rank > other.rank;
    }
}
