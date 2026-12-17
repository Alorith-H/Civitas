package com.civitas.ai.mc.nav;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.nav.ArrivalEvaluator;
import com.civitas.ai.nav.ControlArbiter;
import com.civitas.ai.nav.NavVec;
import com.civitas.ai.nav.StandPoint;
import com.civitas.ai.supply.OwnerRegistry;
import com.civitas.ai.supply.OwnershipDeniedException;
import java.util.Objects;

/**
 * Ownership and arrival gates for NEW movement. The legacy goal is never
 * scheduled; proximity alone cannot arrive when no path or interaction face is
 * actually reachable.
 */
public final class McNavControl {
    public enum Drive {
        /** Runtime eligibility flag was false. NEW-only callers pass true. */
        SKIPPED_LEGACY,
        /** Another system already owns this citizen or the control channels. */
        SKIPPED_OTHER_OWNER,
        /** Close enough is not arrival: no path or no interaction face. */
        ARRIVAL_REJECTED,
        ACCEPTED
    }

    private McNavControl() {
    }

    public static boolean tryOwn(OwnerRegistry owners, String citizenId, String taskId,
                                 ControlMode mode, long tick) {
        if (owners == null || mode != ControlMode.NEW) {
            return false;
        }
        try {
            owners.acquireCitizen(citizenId, taskId, ControlMode.NEW, tick, "nav");
            return true;
        } catch (OwnershipDeniedException denied) {
            return false;
        }
    }

    public static Drive decide(boolean newEnabled, boolean ownerFree, boolean controlsOwned,
                               boolean pathExists, boolean faceOpen) {
        if (!newEnabled) {
            return Drive.SKIPPED_LEGACY;
        }
        if (!ownerFree || !controlsOwned) {
            return Drive.SKIPPED_OTHER_OWNER;
        }
        if (!pathExists || !faceOpen) {
            return Drive.ARRIVAL_REJECTED;
        }
        return Drive.ACCEPTED;
    }

    /**
     * Proximity alone cannot arrive. A missing path or a blocked face fails the
     * interaction probe, so {@link ArrivalEvaluator} stays off {@code ARRIVED}.
     */
    public static ArrivalEvaluator.Result arrive(
            StandPoint stand,
            NavVec actual,
            double tolerance,
            TargetKey block,
            boolean requireLineOfSight,
            boolean pathExists,
            boolean faceOpen) {
        Objects.requireNonNull(stand, "stand");
        ArrivalEvaluator.InteractionProbe probe = new ArrivalEvaluator.InteractionProbe() {
            @Override
            public boolean canInteract(ArrivalEvaluator.InteractionTarget target, NavVec position) {
                return pathExists && faceOpen;
            }

            @Override
            public boolean hasLineOfSight(ArrivalEvaluator.InteractionTarget target, NavVec position) {
                return faceOpen;
            }
        };
        return new ArrivalEvaluator().evaluate(
                stand,
                actual,
                tolerance,
                new ArrivalEvaluator.InteractionTarget(block, requireLineOfSight),
                probe);
    }

    public static boolean controlsOwned(ControlArbiter arbiter, ClaimToken token) {
        return arbiter != null && token != null
                && arbiter.isOwner(token, ControlArbiter.Kind.MOVE)
                && arbiter.isOwner(token, ControlArbiter.Kind.LOOK);
    }
}
