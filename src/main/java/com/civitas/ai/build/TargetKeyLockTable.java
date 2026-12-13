package com.civitas.ai.build;

import com.civitas.ai.core.TargetKey;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Exclusive cell locks for build, break and player-takeover operations.
 *
 * <p>A package acquires all of its target cells atomically. If one cell is
 * already owned by another task or by a player, no cell in that attempt is
 * retained. A blocked package must release the cells before waiting.</p>
 */
public final class TargetKeyLockTable {
    public enum Kind {
        BUILD,
        BREAK,
        PLAYER
    }

    public record Hold(String ownerId, Kind kind, long acquiredTick) {
        public Hold {
            requireText(ownerId, "ownerId");
            Objects.requireNonNull(kind, "kind");
            if (acquiredTick < 0L) {
                throw new IllegalArgumentException("acquiredTick must not be negative");
            }
        }
    }

    private final Map<TargetKey, Hold> held = new LinkedHashMap<>();

    public synchronized boolean tryAcquireAll(
            Collection<TargetKey> keys, String ownerId, Kind kind, long nowTick) {
        Objects.requireNonNull(keys, "keys");
        requireText(ownerId, "ownerId");
        Objects.requireNonNull(kind, "kind");
        if (nowTick < 0L) {
            throw new IllegalArgumentException("nowTick must not be negative");
        }
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("at least one target key is required");
        }
        for (TargetKey key : keys) {
            Objects.requireNonNull(key, "key");
            Hold hold = held.get(key);
            if (hold != null && (!hold.ownerId().equals(ownerId) || hold.kind() != kind)) {
                return false;
            }
        }
        for (TargetKey key : keys) {
            held.put(key, new Hold(ownerId, kind, nowTick));
        }
        return true;
    }

    /** Player takeover uses the same mutex as construction and break operations. */
    public synchronized boolean tryPlayerTakeover(TargetKey target, String playerId, long nowTick) {
        Objects.requireNonNull(target, "target");
        requireText(playerId, "playerId");
        return tryAcquireAll(java.util.List.of(target), "player:" + playerId,
                Kind.PLAYER, nowTick);
    }

    public synchronized Hold holder(TargetKey target) {
        return target == null ? null : held.get(target);
    }

    public synchronized boolean isLocked(TargetKey target) {
        return target != null && held.containsKey(target);
    }

    public synchronized int releaseAll(String ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int before = held.size();
        held.entrySet().removeIf(entry -> entry.getValue().ownerId().equals(ownerId));
        return before - held.size();
    }

    public synchronized int lockedCount() {
        return held.size();
    }

    /** How long a player cell stays reserved after the last break or place. */
    public static final long PLAYER_LEASE_TICKS = 600L;

    public synchronized int count(Kind kind) {
        if (kind == null) {
            return 0;
        }
        int total = 0;
        for (Hold hold : held.values()) {
            if (hold.kind() == kind) {
                total++;
            }
        }
        return total;
    }

    public synchronized boolean release(TargetKey target) {
        return target != null && held.remove(target) != null;
    }

    /** Drops player holds whose lease has elapsed. Other kinds stay. */
    public synchronized int releaseExpired(long nowTick, long leaseTicks) {
        if (nowTick < 0L || leaseTicks < 0L) {
            return 0;
        }
        int removed = 0;
        var iterator = held.entrySet().iterator();
        while (iterator.hasNext()) {
            Hold hold = iterator.next().getValue();
            if (hold.kind() == Kind.PLAYER && nowTick - hold.acquiredTick() >= leaseTicks) {
                iterator.remove();
                removed++;
            }
        }
        return removed;
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
