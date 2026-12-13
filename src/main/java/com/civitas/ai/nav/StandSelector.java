package com.civitas.ai.nav;

import com.civitas.ai.core.TargetKey;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Frozen stand selection order:
 * <ol>
 *   <li>the current stand when it can already interact;</li>
 *   <li>a reachable, standable nearby candidate around the target;</li>
 *   <li>if climbing is required, PREPARE_ACCESS and retry after AVAILABLE;</li>
 *   <li>no stand: record inaccessible and cool down the target.</li>
 * </ol>
 * A stand is never placed in an active BUILD_BLOCK.targetPos, and every chosen
 * stand has to win an all-or-nothing short-lived spatial reservation.
 */
public final class StandSelector {

    public record Candidate(
            StandPoint stand,
            boolean standable,
            boolean reachable,
            boolean canInteract,
            boolean sightClear,
            boolean requiresAccess) {
        public Candidate {
            Objects.requireNonNull(stand, "stand");
        }
    }

    public record Context(
            StandPoint currentStand,
            boolean currentCanInteract,
            boolean currentSightClear,
            List<Candidate> candidates,
            ArrivalEvaluator.InteractionTarget target,
            String ownerTask,
            boolean accessAvailable,
            long nowTick,
            long reservationTtlTicks) {
        public Context {
            Objects.requireNonNull(candidates, "candidates");
            Objects.requireNonNull(target, "target");
            if (ownerTask == null || ownerTask.isBlank()) {
                throw new IllegalArgumentException("ownerTask must not be blank");
            }
            candidates = List.copyOf(candidates);
        }
    }

    public enum Status {
        SELECTED,
        NEED_ACCESS,
        NO_STAND
    }

    public record Result(Status status, StandPoint stand, boolean current, String detail) {
        public Result {
            Objects.requireNonNull(status, "status");
            detail = detail == null ? "" : detail;
        }

        public boolean selected() {
            return status == Status.SELECTED;
        }
    }

    private final BuildTargetRegistry buildTargets;
    private final SpatialReservationManager reservations;

    public StandSelector(BuildTargetRegistry buildTargets, SpatialReservationManager reservations) {
        this.buildTargets = Objects.requireNonNull(buildTargets, "buildTargets");
        this.reservations = Objects.requireNonNull(reservations, "reservations");
    }

    public Result select(Context context) {
        Objects.requireNonNull(context, "context");
        if (context.reservationTtlTicks() <= 0L || context.nowTick() < 0L) {
            throw new IllegalArgumentException("nowTick >= 0 and ttlTicks > 0 are required");
        }

        if (context.currentStand() != null) {
            String problem = unusableReason(context.currentStand(), context.target(),
                    context.currentCanInteract(), context.currentSightClear(), context.ownerTask());
            if (problem == null && reserve(context, context.currentStand())) {
                return new Result(Status.SELECTED, context.currentStand(), true,
                        "current stand already interacts");
            }
        }

        boolean accessNeeded = false;
        for (Candidate candidate : context.candidates()) {
            if (candidate.requiresAccess() && !context.accessAvailable()) {
                accessNeeded = true;
                continue;
            }
            String problem = unusableReason(candidate.stand(), context.target(),
                    candidate.canInteract(), candidate.sightClear(), context.ownerTask());
            if (problem != null || !candidate.standable() || !candidate.reachable()) {
                continue;
            }
            if (reserve(context, candidate.stand())) {
                return new Result(Status.SELECTED, candidate.stand(), false,
                        "nearby interaction stand selected");
            }
        }

        if (accessNeeded) {
            return new Result(Status.NEED_ACCESS, null, false,
                    "a high stand is required before interaction; publish PREPARE_ACCESS");
        }
        return new Result(Status.NO_STAND, null, false,
                "no standable, reachable, interactable and unreserved stand");
    }

    private String unusableReason(
            StandPoint stand,
            ArrivalEvaluator.InteractionTarget target,
            boolean canInteract,
            boolean sightClear,
            String ownerTask) {
        if (!stand.dimensionId().equals(target.target().dimensionId())) {
            return "dimension mismatch";
        }
        TargetKey cell = stand.targetKey();
        if (buildTargets.isActive(cell)) {
            return "stand occupies an active BUILD_BLOCK target " + cell;
        }
        if (!canInteract) {
            return "interaction is not valid";
        }
        if (target.requiresLineOfSight() && !sightClear) {
            return "line of sight is blocked";
        }
        return null;
    }

    private boolean reserve(Context context, StandPoint stand) {
        Set<SpatialReservationManager.Key> keys = Set.of(new SpatialReservationManager.Key(
                stand.targetKey(), SpatialReservationManager.Kind.STAND));
        return reservations.tryAcquire(keys, context.ownerTask(),
                context.nowTick(), context.reservationTtlTicks());
    }
}
