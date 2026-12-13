package com.civitas.ai.need;

import java.util.List;
import java.util.Objects;

/**
 * One evaluation result.
 *
 * <p>A decision with {@code need == null} means "no need-driven interrupt"; the
 * dependency list may still be non-empty, in which case the production task is
 * blocked by a task dependency (tool, station, material) and not by a need.</p>
 */
public record NeedDecision(
        NeedKind need,
        NeedPriority priority,
        String reason,
        List<String> taskDependencies) {

    public NeedDecision {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
        Objects.requireNonNull(taskDependencies, "taskDependencies");
        for (String dependency : taskDependencies) {
            if (dependency == null || dependency.isBlank()) {
                throw new IllegalArgumentException("task dependency must not be blank");
            }
        }
        taskDependencies = List.copyOf(taskDependencies);
        if (need != null && priority != need.priority()) {
            throw new IllegalArgumentException("priority must match the need kind");
        }
        if (need == null && priority != null) {
            throw new IllegalArgumentException("a no-need decision cannot carry a priority");
        }
    }

    public static NeedDecision none(String reason, List<String> taskDependencies) {
        return new NeedDecision(null, null, reason, taskDependencies);
    }

    public static NeedDecision of(NeedKind need, String reason) {
        Objects.requireNonNull(need, "need");
        return new NeedDecision(need, need.priority(), reason, List.of());
    }

    public static NeedDecision of(NeedKind need, String reason, List<String> taskDependencies) {
        Objects.requireNonNull(need, "need");
        return new NeedDecision(need, need.priority(), reason, taskDependencies);
    }

    public boolean hasNeed() {
        return need != null;
    }

    public boolean hasTaskDependencies() {
        return !taskDependencies.isEmpty();
    }
}
