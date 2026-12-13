package com.civitas.ai.nav;

import com.civitas.ai.core.TargetKey;
import java.util.Objects;

/**
 * Arrival is not proximity. It requires the selected interaction stand (within
 * tolerance), a successfully probed interaction, and line of sight when the
 * task requires it.
 */
public final class ArrivalEvaluator {

    public enum Status {
        ARRIVED,
        TOO_FAR_FROM_STAND,
        CANNOT_INTERACT,
        NO_LINE_OF_SIGHT,
        DIMENSION_MISMATCH,
        INVALID_INPUT
    }

    public record InteractionTarget(TargetKey target, boolean requiresLineOfSight) {
        public InteractionTarget {
            Objects.requireNonNull(target, "target");
        }
    }

    public interface InteractionProbe {
        boolean canInteract(InteractionTarget target, NavVec actual);

        boolean hasLineOfSight(InteractionTarget target, NavVec actual);
    }

    public record Result(Status status, double standDistance, String detail) {
        public Result {
            Objects.requireNonNull(status, "status");
            detail = detail == null ? "" : detail;
        }

        public boolean arrived() {
            return status == Status.ARRIVED;
        }
    }

    public Result evaluate(
            StandPoint selectedStand,
            NavVec actual,
            double tolerance,
            InteractionTarget target,
            InteractionProbe probe) {
        if (selectedStand == null || actual == null || target == null || probe == null) {
            return new Result(Status.INVALID_INPUT, Double.NaN, "null stand/position/target/probe");
        }
        if (!Double.isFinite(tolerance) || tolerance < 0.0D) {
            return new Result(Status.INVALID_INPUT, Double.NaN, "tolerance must be finite and >= 0");
        }
        if (!selectedStand.dimensionId().equals(target.target().dimensionId())) {
            return new Result(Status.DIMENSION_MISMATCH, Double.NaN,
                    "stand and target are in different dimensions");
        }

        double standDistance = actual.distanceTo(selectedStand.center());
        if (standDistance > tolerance) {
            return new Result(Status.TOO_FAR_FROM_STAND, standDistance,
                    "distance " + standDistance + " exceeds tolerance " + tolerance);
        }
        if (!probe.canInteract(target, actual)) {
            return new Result(Status.CANNOT_INTERACT, standDistance,
                    "no reachable/visible interaction face from this position");
        }
        if (target.requiresLineOfSight() && !probe.hasLineOfSight(target, actual)) {
            return new Result(Status.NO_LINE_OF_SIGHT, standDistance,
                    "line of sight is required and blocked");
        }
        return new Result(Status.ARRIVED, standDistance, "stand + interaction"
                + (target.requiresLineOfSight() ? " + line of sight" : ""));
    }
}
