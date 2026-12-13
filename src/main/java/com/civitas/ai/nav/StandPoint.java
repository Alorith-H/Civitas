package com.civitas.ai.nav;

import com.civitas.ai.core.TargetKey;
import java.util.Objects;

/**
 * A concrete interaction stand selected by an executor. Navigation requests
 * carry this stand, never the target block itself.
 */
public record StandPoint(String dimensionId, GridPos cell) {

    public StandPoint {
        if (dimensionId == null || dimensionId.isBlank()) {
            throw new IllegalArgumentException("dimensionId must not be blank");
        }
        Objects.requireNonNull(cell, "cell");
    }

    public NavVec center() {
        return NavVec.centerOf(cell);
    }

    public TargetKey targetKey() {
        return new TargetKey(dimensionId, cell.x(), cell.y(), cell.z());
    }

    @Override
    public String toString() {
        return dimensionId + "@" + cell;
    }
}
