package com.civitas.ai.nav;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Time-windowed stall detector. A single tick without movement is not a stall.
 * Recovery is strictly ordered and bounded; there is no long-lived STUCK
 * state, only a finite decision stream ending in {@code STAND_FAILED}.
 */
public final class StallDetector {

    public enum PathState {
        PROGRESSING,
        BLOCKED,
        FAILED,
        ARRIVED,
        IDLE
    }

    public enum RecoveryAction {
        RESELECT_STAND,
        SIDESTEP_OR_YIELD,
        CLEAR_SOFT_OBSTACLE,
        STAND_FAILED
    }

    public record Decision(
            boolean stalled,
            boolean failed,
            RecoveryAction action,
            int recoveryCount,
            double movement,
            double netApproach,
            String detail) {
        public Decision {
            action = Objects.requireNonNull(action, "action");
            detail = detail == null ? "" : detail;
        }

        static Decision none(double movement, double netApproach, String detail) {
            return new Decision(false, false, RecoveryAction.RESELECT_STAND,
                    0, movement, netApproach, detail);
        }
    }

    private final int windowTicks;
    private final int maxRecoveries;
    private final double minMovement;
    private final double minNetApproach;
    private final List<RecoveryAction> history = new ArrayList<>();

    private long windowStartTick;
    private NavVec windowStartPos;
    private double windowStartDistance;
    private int recoveryCount;
    private boolean failed;
    private boolean started;

    public StallDetector(int windowTicks, int maxRecoveries, double minMovement, double minNetApproach) {
        if (windowTicks <= 0) {
            throw new IllegalArgumentException("windowTicks must be positive");
        }
        if (maxRecoveries < 0) {
            throw new IllegalArgumentException("maxRecoveries must not be negative");
        }
        if (!Double.isFinite(minMovement) || minMovement < 0.0D
                || !Double.isFinite(minNetApproach) || minNetApproach < 0.0D) {
            throw new IllegalArgumentException("movement/approach thresholds must be finite and >= 0");
        }
        this.windowTicks = windowTicks;
        this.maxRecoveries = maxRecoveries;
        this.minMovement = minMovement;
        this.minNetApproach = minNetApproach;
    }

    public void reset(long nowTick, NavVec position, double distanceToTarget) {
        requireSample(nowTick, position, distanceToTarget);
        this.windowStartTick = nowTick;
        this.windowStartPos = position;
        this.windowStartDistance = distanceToTarget;
        this.recoveryCount = 0;
        this.failed = false;
        this.started = true;
        this.history.clear();
    }

    public void restartWindow(long nowTick, NavVec position, double distanceToTarget) {
        requireSample(nowTick, position, distanceToTarget);
        if (!started) {
            reset(nowTick, position, distanceToTarget);
            return;
        }
        this.windowStartTick = nowTick;
        this.windowStartPos = position;
        this.windowStartDistance = distanceToTarget;
    }

    public Decision observe(
            long nowTick, NavVec position, double distanceToTarget, PathState pathState) {
        if (!started) {
            throw new IllegalStateException("reset must be called before observe");
        }
        requireSample(nowTick, position, distanceToTarget);
        Objects.requireNonNull(pathState, "pathState");
        if (nowTick < windowStartTick) {
            throw new IllegalArgumentException("sample tick cannot move backwards");
        }
        if (pathState == PathState.ARRIVED) {
            restartWindow(nowTick, position, distanceToTarget);
            return Decision.none(0.0D, windowStartDistance - distanceToTarget, "arrived");
        }
        if (failed) {
            return new Decision(true, true, RecoveryAction.STAND_FAILED,
                    recoveryCount, 0.0D, 0.0D, "stand already failed");
        }
        if (nowTick - windowStartTick < windowTicks) {
            return Decision.none(0.0D, 0.0D, "sampling window still open");
        }

        double movement = windowStartPos.distanceTo(position);
        double netApproach = windowStartDistance - distanceToTarget;
        boolean noProgress = movement < minMovement && netApproach < minNetApproach;
        boolean stalled = pathState == PathState.FAILED
                || noProgress
                || (pathState == PathState.BLOCKED && netApproach < minNetApproach);
        if (!stalled) {
            restartWindow(nowTick, position, distanceToTarget);
            return Decision.none(movement, netApproach, "displacement or net approach observed");
        }

        if (recoveryCount >= maxRecoveries) {
            failed = true;
            history.add(RecoveryAction.STAND_FAILED);
            return new Decision(true, true, RecoveryAction.STAND_FAILED,
                    recoveryCount, movement, netApproach,
                    "recovery budget exhausted; fail this stand");
        }

        RecoveryAction action = switch (recoveryCount) {
            case 0 -> RecoveryAction.RESELECT_STAND;
            case 1 -> RecoveryAction.SIDESTEP_OR_YIELD;
            default -> RecoveryAction.CLEAR_SOFT_OBSTACLE;
        };
        recoveryCount++;
        history.add(action);
        restartWindow(nowTick, position, distanceToTarget);
        return new Decision(true, false, action, recoveryCount, movement, netApproach,
                "stalled for " + windowTicks + " ticks; recovery " + recoveryCount
                        + "/" + maxRecoveries);
    }

    public boolean failed() {
        return failed;
    }

    public int recoveryCount() {
        return recoveryCount;
    }

    public int maxRecoveries() {
        return maxRecoveries;
    }

    public List<RecoveryAction> history() {
        return List.copyOf(history);
    }

    private static void requireSample(long nowTick, NavVec position, double distanceToTarget) {
        if (nowTick < 0L) {
            throw new IllegalArgumentException("nowTick must not be negative");
        }
        Objects.requireNonNull(position, "position");
        if (!Double.isFinite(distanceToTarget) || distanceToTarget < 0.0D) {
            throw new IllegalArgumentException("distanceToTarget must be finite and >= 0");
        }
    }
}
