package com.civitas.ai.nav;

import com.civitas.ai.core.TargetKey;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only view of active {@code BUILD_BLOCK} target cells. A stand may never
 * occupy one of these cells; that is the direct defence against a builder
 * standing in a teammate's pending block.
 */
public final class BuildTargetRegistry {
    private final Map<TargetKey, String> activeByTarget = new LinkedHashMap<>();

    public void activate(TargetKey target, String taskId) {
        Objects.requireNonNull(target, "target");
        requireText(taskId, "taskId");
        String existing = activeByTarget.putIfAbsent(target, taskId);
        if (existing != null && !existing.equals(taskId)) {
            throw new IllegalStateException("build target " + target
                    + " already active for task " + existing);
        }
    }

    public void release(TargetKey target, String taskId) {
        Objects.requireNonNull(target, "target");
        requireText(taskId, "taskId");
        activeByTarget.remove(target, taskId);
    }

    public boolean isActive(TargetKey target) {
        return target != null && activeByTarget.containsKey(target);
    }

    public boolean isActiveForOther(TargetKey target, String taskId) {
        if (target == null) {
            return false;
        }
        String owner = activeByTarget.get(target);
        return owner != null && !owner.equals(taskId);
    }

    public Optional<String> activeTask(TargetKey target) {
        return Optional.ofNullable(activeByTarget.get(target));
    }

    public int activeCount() {
        return activeByTarget.size();
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
