package com.civitas.ai.nav;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Site-scoped registry of temporary access corridors available for sharing. */
public final class AccessRegistry {
    private final Map<String, TemporaryAccess> byId = new LinkedHashMap<>();

    public void register(TemporaryAccess access) {
        Objects.requireNonNull(access, "access");
        TemporaryAccess existing = byId.putIfAbsent(access.accessId(), access);
        if (existing != null && existing != access) {
            throw new IllegalStateException("access id already registered: " + access.accessId());
        }
    }

    public Optional<TemporaryAccess> get(String accessId) {
        return Optional.ofNullable(accessId == null ? null : byId.get(accessId));
    }

    /**
     * Finds the first shared, {@code AVAILABLE} corridor for the building that
     * covers the requested target height. Existing access always wins over
     * planning a new one.
     */
    public Optional<TemporaryAccess> findAvailable(
            String buildingId, String dimensionId, int targetY) {
        if (buildingId == null || dimensionId == null) {
            return Optional.empty();
        }
        for (TemporaryAccess access : byId.values()) {
            if (access.isAvailable()
                    && access.buildingId().equals(buildingId)
                    && access.dimensionId().equals(dimensionId)
                    && access.coversY(targetY)) {
                return Optional.of(access);
            }
        }
        return Optional.empty();
    }

    public int size() {
        return byId.size();
    }
}
