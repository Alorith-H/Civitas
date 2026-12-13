package com.civitas.ai.supply;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Exclusive ownership records for citizens and targets.
 *
 * <p>The registry is deliberately independent from the task lifecycle table:
 * the lifecycle table protects a task, while this registry protects a
 * <em>citizen</em> or a <em>target key</em> from being driven by both LEGACY and
 * NEW. A single citizen may hold at most one ownership record, and a single
 * target may hold at most one ownership record. SHADOW can never own either.</p>
 */
public final class OwnerRegistry {
    public enum Scope {
        CITIZEN,
        TARGET
    }

    public record Holder(Scope scope, String ownerId, ControlMode ownerSystem,
                         String taskId, long acquiredTick, String reason) {
        public Holder {
            Objects.requireNonNull(scope, "scope");
            requireText(ownerId, "ownerId");
            Objects.requireNonNull(ownerSystem, "ownerSystem");
            requireText(taskId, "taskId");
            if (acquiredTick < 0L) {
                throw new IllegalArgumentException("acquiredTick must not be negative");
            }
            reason = reason == null ? "" : reason;
        }
    }

    private record Key(Scope scope, String ownerId) {
    }

    private final Map<Key, Holder> holders = new LinkedHashMap<>();

    public synchronized Holder acquireForTask(String taskId, String citizenId, TargetKey target,
                                              ControlMode ownerSystem, long tick, String reason) {
        requireText(taskId, "taskId");
        requireText(citizenId, "citizenId");
        Objects.requireNonNull(ownerSystem, "ownerSystem");
        Holder previousCitizen = holderOfCitizen(citizenId);
        Holder citizen = acquire(Scope.CITIZEN, citizenId, taskId, ownerSystem, tick, reason);
        try {
            if (target != null) {
                acquire(Scope.TARGET, targetIdentifier(target), taskId, ownerSystem, tick, reason);
            }
        } catch (RuntimeException failure) {
            // Only remove the record this call created. A pre-existing record for
            // the same task is idempotent and must survive the failed target lock.
            if (previousCitizen == null) {
                release(citizen);
            }
            throw failure;
        }
        return citizen;
    }

    public synchronized Holder acquireCitizen(String citizenId, String taskId,
                                              ControlMode ownerSystem, long tick, String reason) {
        return acquire(Scope.CITIZEN, citizenId, taskId, ownerSystem, tick, reason);
    }

    public synchronized Holder acquireTarget(TargetKey target, String taskId,
                                             ControlMode ownerSystem, long tick, String reason) {
        Objects.requireNonNull(target, "target");
        return acquire(Scope.TARGET, targetIdentifier(target), taskId,
                ownerSystem, tick, reason);
    }

    public synchronized Holder holderOfCitizen(String citizenId) {
        return holders.get(new Key(Scope.CITIZEN, requireText(citizenId, "citizenId")));
    }

    public synchronized Holder holderOfTarget(TargetKey target) {
        if (target == null) {
            return null;
        }
        return holders.get(new Key(Scope.TARGET, targetIdentifier(target)));
    }

    public synchronized boolean holdsTask(String taskId) {
        for (Holder holder : holders.values()) {
            if (holder.taskId().equals(taskId)) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean isCitizenOwnedByOther(String citizenId, ControlMode system) {
        Holder holder = holderOfCitizen(citizenId);
        return holder != null && holder.ownerSystem() != system;
    }

    public synchronized List<Holder> holders() {
        return List.copyOf(holders.values());
    }

    public synchronized List<Holder> releaseTask(String taskId, String reason) {
        requireText(taskId, "taskId");
        List<Holder> released = new ArrayList<>();
        for (Holder holder : List.copyOf(holders.values())) {
            if (holder.taskId().equals(taskId)) {
                holders.remove(new Key(holder.scope(), holder.ownerId()), holder);
                released.add(holder);
            }
        }
        return List.copyOf(released);
    }

    public synchronized void release(Holder holder) {
        Objects.requireNonNull(holder, "holder");
        holders.remove(new Key(holder.scope(), holder.ownerId()), holder);
    }

    private Holder acquire(Scope scope, String ownerId, String taskId,
                           ControlMode ownerSystem, long tick, String reason) {
        requireText(ownerId, "ownerId");
        requireText(taskId, "taskId");
        Objects.requireNonNull(ownerSystem, "ownerSystem");
        if (ownerSystem == ControlMode.SHADOW) {
            throw new OwnershipDeniedException(scope, ownerId, ownerSystem, ownerSystem,
                    "SHADOW may plan but may not hold a production lease");
        }
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must not be negative");
        }
        Key key = new Key(scope, ownerId);
        Holder existing = holders.get(key);
        if (existing != null) {
            if (existing.taskId().equals(taskId) && existing.ownerSystem() == ownerSystem) {
                return existing;
            }
            throw new OwnershipDeniedException(scope, ownerId, existing.ownerSystem(),
                    ownerSystem, "already owned by task " + existing.taskId());
        }
        Holder holder = new Holder(scope, ownerId, ownerSystem, taskId, tick, reason);
        holders.put(key, holder);
        return holder;
    }

    private static String targetIdentifier(TargetKey target) {
        return target.dimensionId() + "@" + target.x() + "," + target.y() + "," + target.z();
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
