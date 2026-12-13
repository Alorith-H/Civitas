package com.civitas.ai.core;

import java.util.Objects;

/** Immutable dimension + block coordinate key used for exclusive target locks. */
public record TargetKey(String dimensionId, int x, int y, int z) {
    public TargetKey {
        if (dimensionId == null || dimensionId.isBlank()) {
            throw new IllegalArgumentException("dimensionId must not be blank");
        }
    }

    public String display() {
        return dimensionId + "@" + x + "," + y + "," + z;
    }

    @Override
    public String toString() {
        return display();
    }

    public static TargetKey parse(String dimensionId, String csv) {
        Objects.requireNonNull(csv, "csv");
        String[] parts = csv.split(",");
        if (parts.length != 3) {
            throw new IllegalArgumentException("expected x,y,z but got: " + csv);
        }
        return new TargetKey(dimensionId,
                Integer.parseInt(parts[0].trim()),
                Integer.parseInt(parts[1].trim()),
                Integer.parseInt(parts[2].trim()));
    }
}
