package com.civitas.ai.nav;

import com.civitas.ai.core.TargetKey;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Prototype of the short-lived spatial reservation manager. All requested
 * locks are acquired atomically. A failed attempt immediately releases every
 * lock acquired during that attempt: callers may retry later, but must never
 * hold a partial set while waiting for the rest.
 */
public final class SpatialReservationManager {

    public enum Kind {
        STAND,
        BED,
        WORKSTATION,
        CHEST,
        ACCESS_ENTRY,
        ACCESS_EXIT,
        BUILD_TARGET
    }

    public record Key(TargetKey cell, Kind kind) {
        public Key {
            Objects.requireNonNull(cell, "cell");
            Objects.requireNonNull(kind, "kind");
        }
    }

    private record Hold(String ownerTask, long expiresAtTick) {
    }

    private final Map<Key, Hold> held = new LinkedHashMap<>();

    public synchronized boolean tryAcquire(
            Collection<Key> keys, String ownerTask, long nowTick, long ttlTicks) {
        if (keys == null || keys.isEmpty()) {
            throw new IllegalArgumentException("at least one reservation key is required");
        }
        if (ownerTask == null || ownerTask.isBlank()) {
            throw new IllegalArgumentException("ownerTask must not be blank");
        }
        if (nowTick < 0L || ttlTicks <= 0L) {
            throw new IllegalArgumentException("nowTick >= 0 and ttlTicks > 0 are required");
        }
        pruneExpired(nowTick);

        Set<Key> requested = new LinkedHashSet<>(keys);
        for (Key key : requested) {
            if (key == null) {
                throw new IllegalArgumentException("reservation key must not be null");
            }
            Hold hold = held.get(key);
            if (hold != null && !hold.ownerTask().equals(ownerTask)) {
                return false;
            }
        }

        long expiresAt = safeAdd(nowTick, ttlTicks);
        for (Key key : requested) {
            held.put(key, new Hold(ownerTask, expiresAt));
        }
        return true;
    }

    /**
     * Convenience for callers that retry immediately after a failed atomic
     * acquisition. Each failed attempt is fully rolled back and the loop never
     * sleeps while holding a partial set.
     */
    public boolean tryAcquireWithRetry(
            Collection<Key> keys, String ownerTask, long nowTick, long ttlTicks, int attempts) {
        if (attempts <= 0) {
            throw new IllegalArgumentException("attempts must be positive");
        }
        for (int i = 0; i < attempts; i++) {
            if (tryAcquire(keys, ownerTask, nowTick, ttlTicks)) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean isHeldByOther(Key key, String ownerTask, long nowTick) {
        if (key == null) {
            return false;
        }
        pruneExpired(nowTick);
        Hold hold = held.get(key);
        return hold != null && !hold.ownerTask().equals(ownerTask);
    }

    public synchronized boolean release(Key key, String ownerTask) {
        if (key == null || ownerTask == null) {
            return false;
        }
        Hold hold = held.get(key);
        if (hold == null || !hold.ownerTask().equals(ownerTask)) {
            return false;
        }
        held.remove(key);
        return true;
    }

    public synchronized int releaseAll(String ownerTask) {
        if (ownerTask == null) {
            return 0;
        }
        int before = held.size();
        held.entrySet().removeIf(entry -> entry.getValue().ownerTask().equals(ownerTask));
        return before - held.size();
    }

    public synchronized int heldBy(String ownerTask) {
        if (ownerTask == null) {
            return 0;
        }
        int count = 0;
        for (Hold hold : held.values()) {
            if (hold.ownerTask().equals(ownerTask)) {
                count++;
            }
        }
        return count;
    }

    public synchronized int totalHeld() {
        return held.size();
    }

    public synchronized int pruneExpired(long nowTick) {
        int before = held.size();
        held.entrySet().removeIf(entry -> nowTick >= entry.getValue().expiresAtTick());
        return before - held.size();
    }

    private static long safeAdd(long left, long right) {
        if (left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }
}
