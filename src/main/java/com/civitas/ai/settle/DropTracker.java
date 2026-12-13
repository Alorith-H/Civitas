package com.civitas.ai.settle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Tracks every drop that the settlement system creates. A tracked drop remains
 * visible in this registry until explicitly marked recovered; it never
 * silently disappears.
 */
public final class DropTracker {
    public enum State {
        TRACKED,
        RECOVERED
    }

    public record TrackedDrop(
            String dropId,
            String taskId,
            String itemId,
            int count,
            long tick,
            String reason,
            State state) {

        public TrackedDrop {
            if (dropId == null || dropId.isBlank()) {
                throw new IllegalArgumentException("dropId must not be blank");
            }
            if (taskId == null || taskId.isBlank()) {
                throw new IllegalArgumentException("taskId must not be blank");
            }
            if (itemId == null || itemId.isBlank()) {
                throw new IllegalArgumentException("itemId must not be blank");
            }
            if (count <= 0) {
                throw new IllegalArgumentException("count must be positive");
            }
            if (tick < 0L) {
                throw new IllegalArgumentException("tick must not be negative");
            }
            reason = reason == null ? "" : reason;
            Objects.requireNonNull(state, "state");
        }

        public TrackedDrop withState(State next) {
            return new TrackedDrop(dropId, taskId, itemId, count, tick, reason, next);
        }
    }

    private final Map<String, TrackedDrop> drops = new LinkedHashMap<>();
    private int nextId;

    String track(String taskId, String itemId, int count, long tick, String reason) {
        String dropId = "drop-" + (++nextId);
        TrackedDrop drop = new TrackedDrop(dropId, taskId, itemId, count, tick, reason, State.TRACKED);
        drops.put(dropId, drop);
        return dropId;
    }

    boolean markRecovered(String dropId) {
        TrackedDrop current = drops.get(dropId);
        if (current == null || current.state() == State.RECOVERED) {
            return false;
        }
        drops.put(dropId, current.withState(State.RECOVERED));
        return true;
    }

    public List<TrackedDrop> drops() {
        return List.copyOf(new ArrayList<>(drops.values()));
    }

    public int trackedCount(String itemId) {
        int total = 0;
        for (TrackedDrop drop : drops.values()) {
            if (drop.state() == State.TRACKED && drop.itemId().equals(itemId)) {
                total += drop.count();
            }
        }
        return total;
    }

    public int size() {
        return drops.size();
    }
}
