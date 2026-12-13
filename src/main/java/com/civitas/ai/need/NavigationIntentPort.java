package com.civitas.ai.need;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * The only navigation operation the need layer is allowed to perform at a safe
 * boundary: stop the old task's intent. It cannot request a new path here.
 */
public interface NavigationIntentPort {
    boolean stop(String taskId);

    /** In-memory prototype that records the old intent for verification. */
    final class InMemoryNavigationIntents implements NavigationIntentPort {
        private final Set<String> active = new LinkedHashSet<>();

        public synchronized void begin(String taskId) {
            if (taskId == null || taskId.isBlank()) {
                throw new IllegalArgumentException("taskId must not be blank");
            }
            active.add(taskId);
        }

        @Override
        public synchronized boolean stop(String taskId) {
            return taskId != null && active.remove(taskId);
        }

        public synchronized int activeCount() {
            return active.size();
        }

        public synchronized Set<String> activeTasks() {
            return Set.copyOf(active);
        }

        public synchronized boolean isActive(String taskId) {
            return taskId != null && active.contains(taskId);
        }
    }

    static NavigationIntentPort noop() {
        return taskId -> false;
    }

    static NavigationIntentPort require(NavigationIntentPort port) {
        return Objects.requireNonNull(port, "navigation port");
    }
}
