package com.civitas.ai.need;

import com.civitas.ai.core.ActivityMode;

/**
 * Concrete need kinds understood by the pure-logic need layer.
 *
 * <p>Tool or material shortages are deliberately absent: they are task
 * dependencies, not physiological needs. {@link NeedEvaluator} reports them as
 * dependency blockers instead of inventing a need for them.</p>
 */
public enum NeedKind {
    /** Fire, hostile mob, void, drowning, or another immediate safety threat. */
    DANGER(NeedPriority.IMMEDIATE_DANGER, ActivityMode.RECOVERY, false),
    /** Eat from a real food stock. */
    EAT(NeedPriority.URGENT_PHYSIOLOGICAL, ActivityMode.NEED, true),
    /** Sleep at a real bed/workstation-safe context. */
    SLEEP(NeedPriority.SLEEP_AND_WEATHER, ActivityMode.NEED, true),
    /** Take shelter from rain/storms or temporary exposure. */
    SHELTER(NeedPriority.SLEEP_AND_WEATHER, ActivityMode.NEED, true),
    /** The production work context already held by the citizen. */
    WORK(NeedPriority.WORK, ActivityMode.WORK, false),
    /** Social interaction; lower than work. */
    SOCIAL(NeedPriority.SOCIAL, ActivityMode.IDLE, false),
    /** Idle wandering; lowest priority. */
    WANDER(NeedPriority.IDLE, ActivityMode.IDLE, false);

    private final NeedPriority priority;
    private final ActivityMode mode;
    private final boolean auxiliary;

    NeedKind(NeedPriority priority, ActivityMode mode, boolean auxiliary) {
        this.priority = priority;
        this.mode = mode;
        this.auxiliary = auxiliary;
    }

    public NeedPriority priority() {
        return priority;
    }

    public ActivityMode mode() {
        return mode;
    }

    /**
     * Auxiliary tasks (EAT/SLEEP/SHELTER) may suspend a production task but
     * never create a second production lease.
     */
    public boolean auxiliary() {
        return auxiliary;
    }
}
