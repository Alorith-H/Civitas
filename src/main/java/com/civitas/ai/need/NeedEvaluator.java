package com.civitas.ai.need;

import java.util.List;

/**
 * Stateful pure-logic evaluator for ordinary needs.
 *
 * <p>Hunger and sleep use hysteresis so a need does not flicker around one
 * threshold. The evaluator never consumes, creates or reserves an item; it
 * only proposes a need. The interrupt layer decides whether the proposal can
 * safely suspend production, and the food port decides whether EAT is
 * actually possible.</p>
 */
public final class NeedEvaluator {
    public static final int DEFAULT_HUNGER_ENTER = 6;
    public static final int DEFAULT_HUNGER_EXIT = 14;
    public static final int DEFAULT_SLEEP_ENTER = 70;
    public static final int DEFAULT_SLEEP_EXIT = 30;
    public static final int DEFAULT_SOCIAL_THRESHOLD = 60;

    private final int hungerEnter;
    private final int hungerExit;
    private final int sleepEnter;
    private final int sleepExit;
    private final int socialThreshold;

    private boolean eatLatched;
    private boolean sleepLatched;

    public NeedEvaluator() {
        this(DEFAULT_HUNGER_ENTER, DEFAULT_HUNGER_EXIT, DEFAULT_SLEEP_ENTER,
                DEFAULT_SLEEP_EXIT, DEFAULT_SOCIAL_THRESHOLD);
    }

    public NeedEvaluator(int hungerEnter, int hungerExit, int sleepEnter,
                         int sleepExit, int socialThreshold) {
        if (hungerEnter < 0 || hungerEnter > 20 || hungerExit < 0 || hungerExit > 20
                || hungerEnter > hungerExit) {
            throw new IllegalArgumentException(
                    "hunger thresholds require 0 <= enter <= exit <= 20");
        }
        if (sleepEnter < 0 || sleepEnter > 100 || sleepExit < 0 || sleepExit > 100
                || sleepExit > sleepEnter) {
            throw new IllegalArgumentException(
                    "sleep thresholds require 0 <= exit <= enter <= 100");
        }
        if (socialThreshold < 0 || socialThreshold > 100) {
            throw new IllegalArgumentException("social threshold must be within 0..100");
        }
        this.hungerEnter = hungerEnter;
        this.hungerExit = hungerExit;
        this.sleepEnter = sleepEnter;
        this.sleepExit = sleepExit;
        this.socialThreshold = socialThreshold;
    }

    /**
     * Evaluates one citizen snapshot. The latches persist between calls and can
     * be reset when the citizen unloads or a new evaluation session starts.
     */
    public NeedDecision evaluate(NeedSignals signals) {
        if (signals == null) {
            throw new IllegalArgumentException("signals must not be null");
        }
        updateLatches(signals);
        List<String> dependencies = signals.missingTools().stream().sorted().toList();

        if (signals.immediateDanger()) {
            return NeedDecision.of(NeedKind.DANGER,
                    "immediate danger outranks every ordinary need", dependencies);
        }
        if (eatLatched) {
            return NeedDecision.of(NeedKind.EAT,
                    "hunger " + signals.hunger() + " crossed the enter threshold "
                            + hungerEnter, dependencies);
        }
        if (signals.weatherExposure()) {
            return NeedDecision.of(NeedKind.SHELTER,
                    "weather exposure is unsafe", dependencies);
        }
        if (sleepLatched) {
            return NeedDecision.of(NeedKind.SLEEP,
                    "sleepiness " + signals.sleepiness() + " crossed the enter threshold "
                            + sleepEnter, dependencies);
        }
        if (signals.workPending()) {
            return NeedDecision.of(NeedKind.WORK,
                    "eligible production work is pending", dependencies);
        }
        if (signals.social() >= socialThreshold) {
            return NeedDecision.of(NeedKind.SOCIAL,
                    "social deficit " + signals.social() + " reached " + socialThreshold,
                    dependencies);
        }
        if (signals.idle()) {
            return NeedDecision.of(NeedKind.WANDER, "citizen is idle", dependencies);
        }
        return NeedDecision.none("no active need and no pending work", dependencies);
    }

    public boolean eatLatched() {
        return eatLatched;
    }

    public boolean sleepLatched() {
        return sleepLatched;
    }

    public void reset() {
        eatLatched = false;
        sleepLatched = false;
    }

    private void updateLatches(NeedSignals signals) {
        if (signals.hunger() <= hungerEnter) {
            eatLatched = true;
        } else if (signals.hunger() >= hungerExit) {
            eatLatched = false;
        }
        if (signals.sleepiness() >= sleepEnter) {
            sleepLatched = true;
        } else if (signals.sleepiness() <= sleepExit) {
            sleepLatched = false;
        }
    }
}
