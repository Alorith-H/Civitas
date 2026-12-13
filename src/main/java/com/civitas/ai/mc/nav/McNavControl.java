package com.civitas.ai.mc.nav;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.nav.ArrivalEvaluator;
import com.civitas.ai.nav.ControlArbiter;
import com.civitas.ai.nav.NavVec;
import com.civitas.ai.nav.StandPoint;
import com.civitas.ai.supply.OwnerRegistry;
import com.civitas.ai.supply.OwnershipDeniedException;
import com.civitas.entity.CitizenEntity;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;

/**
 * Gates that keep LEGACY movement on {@code CitizenGoal} and stop the new
 * navigator from declaring arrival when the path cannot actually reach.
 */
public final class McNavControl {
    public enum Drive {
        /** Town is not NEW. The legacy goal keeps the entity. */
        SKIPPED_LEGACY,
        /** Another system already owns this citizen or the control channels. */
        SKIPPED_OTHER_OWNER,
        /** Close enough is not arrival: no path or no interaction face. */
        ARRIVAL_REJECTED,
        ACCEPTED
    }

    private McNavControl() {
    }

    public static boolean suppressLegacy(ServerLevel level, UUID townId) {
        if (level == null) {
            return false;
        }
        return suppressTown(CivitasAiSavedData.getIfPresent(level.getServer()), townId);
    }

    static boolean suppressTown(CivitasAiSavedData data, UUID townId) {
        return data != null && townId != null && data.townMode(townId) == ControlMode.NEW;
    }

    /**
     * Detaches {@code CitizenGoal} only while this citizen's town is NEW, and
     * puts it back when the town returns to LEGACY. The goal object itself is
     * kept, so its saved pads and replants are not discarded.
     */
    public static void syncLegacyGoal(CitizenEntity citizen, ServerLevel level) {
        if (citizen == null || level == null) {
            return;
        }
        boolean suppressed = suppressLegacy(level, citizen.townId());
        citizen.civitasSetNavSuppressed(suppressed);
        if (!suppressed) {
            var follow = citizen.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE);
            if (follow != null && follow.getBaseValue() > 48.0D) {
                follow.setBaseValue(48.0D);
            }
        }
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
