package com.civitas.ai.build;

import com.civitas.ai.core.TargetKey;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.StandPoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure-logic choices supplied to one operation. {@code currentStand} may be
 * null. Candidates at a higher Y than the target are marked as needing access
 * by the executor; all candidates still have to pass {@code StandSelector} and
 * the spatial reservation manager.
 */
public record BuildStepOptions(
        StandPoint currentStand,
        List<StandPoint> candidateStands,
        int accessBaseY,
        boolean allowNewAccess) {

    public BuildStepOptions {
        Objects.requireNonNull(candidateStands, "candidateStands");
        candidateStands = List.copyOf(candidateStands);
    }

    public static BuildStepOptions defaults(TargetKey target, int accessBaseY) {
        Objects.requireNonNull(target, "target");
        String dimension = target.dimensionId();
        List<StandPoint> stands = new ArrayList<>();
        stands.add(new StandPoint(dimension, new GridPos(target.x() + 1, target.y(), target.z())));
        stands.add(new StandPoint(dimension, new GridPos(target.x() - 1, target.y(), target.z())));
        stands.add(new StandPoint(dimension, new GridPos(target.x(), target.y(), target.z() + 1)));
        stands.add(new StandPoint(dimension, new GridPos(target.x(), target.y(), target.z() - 1)));
        return new BuildStepOptions(null, stands, accessBaseY, true);
    }
}
