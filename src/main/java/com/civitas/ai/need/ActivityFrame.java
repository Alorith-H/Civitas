package com.civitas.ai.need;

import com.civitas.ai.core.ActivityMode;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.TaskStatus;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One recovery-context entry on the {@link ActivityStack}.
 *
 * <p>A production frame carries the suspended task, its exact revision/epoch
 * and lease deadline. Auxiliary frames (EAT/SLEEP/SHELTER) carry no production
 * lease. The retained-materials map is a snapshot for verification only; the
 * interrupt code never mutates the authoritative backpack.</p>
 */
public record ActivityFrame(
        String frameId,
        ActivityMode mode,
        NeedKind need,
        NeedPriority priority,
        String taskId,
        TargetKey targetKey,
        long taskRevision,
        long claimEpoch,
        long leaseExpireTick,
        TaskStatus resumeStatus,
        long suspendedAtTick,
        long suspensionExpireTick,
        Map<String, Integer> retainedMaterials) {

    public ActivityFrame {
        if (frameId == null || frameId.isBlank()) {
            throw new IllegalArgumentException("frameId must not be blank");
        }
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(need, "need");
        Objects.requireNonNull(priority, "priority");
        if (priority != need.priority()) {
            throw new IllegalArgumentException("frame priority must match its need kind");
        }
        if (mode != need.mode()) {
            throw new IllegalArgumentException("frame activity mode must match its need kind");
        }
        if (taskRevision < 0L || claimEpoch < 0L || leaseExpireTick < 0L) {
            throw new IllegalArgumentException("frame version fields must not be negative");
        }
        if (suspendedAtTick < 0L || suspensionExpireTick < suspendedAtTick) {
            throw new IllegalArgumentException("invalid suspension tick window");
        }
        if (need == NeedKind.WORK) {
            if (taskId == null || taskId.isBlank()) {
                throw new IllegalArgumentException("a WORK frame requires a taskId");
            }
            if (claimEpoch < 1L || leaseExpireTick < 1L) {
                throw new IllegalArgumentException("a WORK frame requires an active lease");
            }
            if (resumeStatus != TaskStatus.RUNNING && resumeStatus != TaskStatus.WAITING) {
                throw new IllegalArgumentException(
                        "a WORK frame must resume to RUNNING or WAITING");
            }
        } else if (resumeStatus != null) {
            throw new IllegalArgumentException("an auxiliary frame cannot carry a resume status");
        }
        Objects.requireNonNull(retainedMaterials, "retainedMaterials");
        LinkedHashMap<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : retainedMaterials.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                throw new IllegalArgumentException("retained material id must not be blank");
            }
            if (entry.getValue() == null || entry.getValue() <= 0) {
                throw new IllegalArgumentException("retained material count must be positive");
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        retainedMaterials = Map.copyOf(copy);
    }

    public boolean productionFrame() {
        return need == NeedKind.WORK;
    }

    public boolean auxiliaryFrame() {
        return need.auxiliary();
    }
}
