package com.civitas.ai.nav;

import java.util.Map;
import java.util.Objects;

/**
 * Pure material-choice policy for a new climb. It reads only supplied stock
 * counts; it cannot create materials. Order is fixed:
 * existing AVAILABLE corridor, scaffold, ladder, dirt/cobblestone fallback.
 */
public final class AccessPlanner {

    public enum Decision {
        USE_EXISTING,
        BUILD_NEW,
        BLOCKED,
        REJECTED
    }

    public record Result(
            Decision decision,
            TemporaryAccess existing,
            TemporaryAccess.Material material,
            String reason) {
        public Result {
            Objects.requireNonNull(decision, "decision");
            reason = reason == null ? "" : reason;
        }

        public boolean hasMaterial() {
            return material != null;
        }
    }

    private static final TemporaryAccess.Material[] NEW_BUILD_ORDER = {
            TemporaryAccess.Material.SCAFFOLD,
            TemporaryAccess.Material.LADDER,
            TemporaryAccess.Material.DIRT,
            TemporaryAccess.Material.COBBLESTONE
    };

    private final AccessRegistry registry;

    public AccessPlanner(AccessRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    public Result plan(
            String buildingId,
            String dimensionId,
            int targetY,
            Map<String, Integer> stockByItemId) {
        if (buildingId == null || buildingId.isBlank()
                || dimensionId == null || dimensionId.isBlank()) {
            throw new IllegalArgumentException("buildingId and dimensionId must not be blank");
        }
        Map<String, Integer> stock = stockByItemId == null ? Map.of() : stockByItemId;

        var existing = registry.findAvailable(buildingId, dimensionId, targetY);
        if (existing.isPresent()) {
            return new Result(Decision.USE_EXISTING, existing.get(), null,
                    "shared AVAILABLE access already covers target height");
        }

        for (TemporaryAccess.Material material : NEW_BUILD_ORDER) {
            int count = stock.getOrDefault(material.itemId(), 0);
            if (count > 0 && material.allowedForNewAccess()) {
                return new Result(Decision.BUILD_NEW, null, material,
                        "selected " + material.itemId() + " from real stock count " + count);
            }
        }

        int planks = stock.getOrDefault(TemporaryAccess.Material.OAK_PLANKS.itemId(), 0);
        if (planks > 0) {
            return new Result(Decision.REJECTED, null, null,
                    "OAK_PLANKS may not be used to plan a new construction staircase; "
                            + "no scaffold/ladder/fallback stock");
        }
        return new Result(Decision.BLOCKED, null, null,
                "no existing access and no real scaffold/ladder/dirt/cobble stock; "
                        + "task must remain BLOCKED");
    }
}
