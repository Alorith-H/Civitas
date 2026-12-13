package com.civitas.ai.nav;

import com.civitas.ai.core.TargetKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Cooldown indexed by {@code targetKey + reason + worldVersion}. Durations grow
 * per failure but are capped. A world-version change for the target, or an
 * explicit clear, releases the cooldown immediately.
 */
public final class FailureCooldown {

    public enum Reason {
        NO_STAND("无可用交互站位"),
        UNREACHABLE("不可达"),
        CLIMB_INVALID("攀爬通道失效"),
        SOFT_BLOCKED("软阻挡"),
        TIMEOUT("导航超时");

        private final String displayName;

        Reason(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public record Key(TargetKey target, Reason reason, long worldVersion) {
        public Key {
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(reason, "reason");
            if (worldVersion < 0L) {
                throw new IllegalArgumentException("worldVersion must not be negative");
            }
        }
    }

    public record Entry(
            Key key, int failures, long startTick, long expiresTick, String explanation) {
        public Entry {
            Objects.requireNonNull(key, "key");
            if (failures < 1) {
                throw new IllegalArgumentException("failures must be positive");
            }
            if (startTick < 0L || expiresTick < startTick) {
                throw new IllegalArgumentException("invalid cooldown ticks");
            }
            explanation = explanation == null ? "" : explanation;
        }

        public boolean activeAt(long nowTick) {
            return nowTick >= startTick && nowTick < expiresTick;
        }
    }

    private final long baseTicks;
    private final long maxTicks;
    private final Map<Key, Entry> entries = new LinkedHashMap<>();

    public FailureCooldown(long baseTicks, long maxTicks) {
        if (baseTicks <= 0L) {
            throw new IllegalArgumentException("baseTicks must be positive");
        }
        if (maxTicks < baseTicks) {
            throw new IllegalArgumentException("maxTicks must be >= baseTicks");
        }
        this.baseTicks = baseTicks;
        this.maxTicks = maxTicks;
    }

    public Entry recordFailure(
            TargetKey target, Reason reason, long worldVersion, long nowTick) {
        Key key = new Key(target, reason, worldVersion);
        if (nowTick < 0L) {
            throw new IllegalArgumentException("nowTick must not be negative");
        }
        Entry previous = entries.get(key);
        int failures = previous == null ? 1 : previous.failures() + 1;
        int exponent = Math.min(failures - 1, 30);
        long multiplier = 1L << Math.min(exponent, 6);
        long duration = Math.min(maxTicks, safeMultiply(baseTicks, multiplier));
        long expiresAt = safeAdd(nowTick, duration);
        String explanation = reason.displayName() + " at " + target.display()
                + " (worldVersion=" + worldVersion + ", failures=" + failures + ")";
        Entry entry = new Entry(key, failures, nowTick, expiresAt, explanation);
        entries.put(key, entry);
        return entry;
    }

    public boolean isCoolingDown(
            TargetKey target, Reason reason, long worldVersion, long nowTick) {
        Entry entry = entries.get(new Key(target, reason, worldVersion));
        if (entry == null) {
            return false;
        }
        if (!entry.activeAt(nowTick)) {
            entries.remove(entry.key());
            return false;
        }
        return true;
    }

    /**
     * World changed for this target (block removed, access became available,
     * player edit). All old-version cooldown records are released immediately.
     *
     * @return number of released records
     */
    public int notifyWorldChanged(TargetKey target, long newWorldVersion) {
        Objects.requireNonNull(target, "target");
        if (newWorldVersion < 0L) {
            throw new IllegalArgumentException("newWorldVersion must not be negative");
        }
        int before = entries.size();
        entries.entrySet().removeIf(entry ->
                entry.getKey().target().equals(target)
                        && entry.getKey().worldVersion() != newWorldVersion);
        return before - entries.size();
    }

    public boolean clear(TargetKey target, Reason reason, long worldVersion) {
        return entries.remove(new Key(target, reason, worldVersion)) != null;
    }

    public int pruneExpired(long nowTick) {
        int before = entries.size();
        entries.entrySet().removeIf(entry -> !entry.getValue().activeAt(nowTick));
        return before - entries.size();
    }

    public List<Entry> entries() {
        return new ArrayList<>(entries.values());
    }

    public int size() {
        return entries.size();
    }

    private static long safeMultiply(long left, long right) {
        if (left > Long.MAX_VALUE / right) {
            return Long.MAX_VALUE;
        }
        return left * right;
    }

    private static long safeAdd(long left, long right) {
        if (left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }
}
