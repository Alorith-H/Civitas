package com.civitas.entity;

/** Movement samples arrive every 20 ticks. Repathing must preserve the next sample. */
final class TravelProgress {
    enum Action { CONTINUE, SIDESTEP, REPATH, RETRY_TARGET }
    private int stuckTicks;

    void reset() {
        stuckTicks = 0;
    }

    int stuckTicks() {
        return stuckTicks;
    }

    Action sample(boolean stalled, boolean retryTarget) {
        if (!stalled) {
            stuckTicks = Math.max(0, stuckTicks - 20);
            return Action.CONTINUE;
        }
        stuckTicks += 20;
        if (stuckTicks == 40) {
            return Action.SIDESTEP;
        }
        if (stuckTicks >= 100 && retryTarget) {
            reset();
            return Action.RETRY_TARGET;
        }
        if (stuckTicks >= 80) {
            if (!retryTarget) {
                stuckTicks = 20;
            }
            return Action.REPATH;
        }
        return Action.CONTINUE;
    }
}
