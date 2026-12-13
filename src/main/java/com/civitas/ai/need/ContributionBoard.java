package com.civitas.ai.need;

import com.civitas.ai.core.TargetKey;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * In-memory construction/task-board marker for player contributions.
 *
 * <p>A target can be contributed exactly once. The board is deliberately
 * keyed by target, so a second player action on the same cell is a duplicate
 * rather than a second progress increment. The pure prototype does not write
 * the real construction progress; a later adapter would mirror this marker
 * into the authoritative building record.</p>
 */
public final class ContributionBoard {
    public record Contribution(String taskId, TargetKey targetKey, String playerId, long tick) {
    }

    private final Map<TargetKey, Contribution> byTarget = new LinkedHashMap<>();

    /** Returns true only for the first contribution to this target. */
    public synchronized boolean markOnce(String taskId, TargetKey targetKey, String playerId,
                                         long tick) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (targetKey == null) {
            throw new IllegalArgumentException("targetKey must not be null");
        }
        if (playerId == null || playerId.isBlank()) {
            throw new IllegalArgumentException("playerId must not be blank");
        }
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must not be negative");
        }
        if (byTarget.containsKey(targetKey)) {
            return false;
        }
        byTarget.put(targetKey, new Contribution(taskId, targetKey, playerId, tick));
        return true;
    }

    public synchronized int contributionCount(TargetKey targetKey) {
        return byTarget.containsKey(targetKey) ? 1 : 0;
    }

    public synchronized boolean contributed(TargetKey targetKey) {
        return byTarget.containsKey(targetKey);
    }

    public synchronized Optional<Contribution> contribution(TargetKey targetKey) {
        return Optional.ofNullable(byTarget.get(targetKey));
    }

    public synchronized int size() {
        return byTarget.size();
    }

    public synchronized void clear() {
        byTarget.clear();
    }
}
