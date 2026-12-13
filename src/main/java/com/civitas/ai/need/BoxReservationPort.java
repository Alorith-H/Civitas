package com.civitas.ai.need;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Release hook for container reservations held by a production task. The
 * interrupt path calls it at the safe boundary before the task is suspended.
 */
public interface BoxReservationPort {
    void reserve(String taskId, String containerKey, String itemId, int count);

    int activeForTask(String taskId);

    int releaseForTask(String taskId);

    /** In-memory prototype used by the pure-logic tests. */
    final class InMemoryBoxReservations implements BoxReservationPort {
        public record Hold(String taskId, String containerKey, String itemId, int count) {
            public Hold {
                requireText(taskId, "taskId");
                requireText(containerKey, "containerKey");
                requireText(itemId, "itemId");
                if (count <= 0) {
                    throw new IllegalArgumentException("reservation count must be positive");
                }
            }
        }

        private final List<Hold> holds = new ArrayList<>();

        @Override
        public synchronized void reserve(String taskId, String containerKey, String itemId,
                                         int count) {
            holds.add(new Hold(taskId, containerKey, itemId, count));
        }

        @Override
        public synchronized int activeForTask(String taskId) {
            if (taskId == null) {
                return 0;
            }
            int total = 0;
            for (Hold hold : holds) {
                if (hold.taskId().equals(taskId)) {
                    total++;
                }
            }
            return total;
        }

        public synchronized int reservedQuantity(String taskId) {
            if (taskId == null) {
                return 0;
            }
            int total = 0;
            for (Hold hold : holds) {
                if (hold.taskId().equals(taskId)) {
                    total += hold.count();
                }
            }
            return total;
        }

        @Override
        public synchronized int releaseForTask(String taskId) {
            if (taskId == null) {
                return 0;
            }
            int before = holds.size();
            holds.removeIf(hold -> hold.taskId().equals(taskId));
            return before - holds.size();
        }

        public synchronized int totalHolds() {
            return holds.size();
        }

        private static void requireText(String value, String name) {
            Objects.requireNonNull(value, name);
            if (value.isBlank()) {
                throw new IllegalArgumentException(name + " must not be blank");
            }
        }
    }
}
