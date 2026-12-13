package com.civitas.ai.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure task record carrying the frozen 3.1 semantics.
 *
 * <p>The {@link TaskStatus} field is intentionally not writable by callers.
 * Only {@link TaskStateMachine} may apply a lifecycle transition. The other
 * mutators bump {@link #taskRevision()} whenever they change execution-relevant
 * data, so callbacks from an older context can be rejected.</p>
 */
public final class TaskRecord {
    private final String taskId;
    private final String townId;
    private final String type;

    private String parentTaskId;
    private String buildingId;
    private String dimensionId;
    private TargetKey targetKey;
    private String itemId;
    private int count;
    private int priority;
    private TaskSource source = TaskSource.PLANNING;
    private long createdTick;
    private long updatedTick;
    private long deadlineTick = -1L;

    private TaskStatus status = TaskStatus.OPEN;
    private String phase = "";
    private String assigneeId;
    private String blockedReason;
    private int failCount;
    private String lastFailReason;
    private long cooldownUntil = -1L;
    private String lastTransitionReason = "";
    private String verificationEvidence = "";

    private Set<String> dependencyIds = new LinkedHashSet<>();
    private long claimEpoch;
    private long taskRevision;
    private long leaseExpireTick = -1L;
    private ControlMode ownerSystem = ControlMode.DEFAULT;

    private List<TaskReservation> reserved = new ArrayList<>();
    private int workPackageCursor;
    private String operationId;
    private SchemaVersion schemaVersion = SchemaVersion.CURRENT;
    private long terminalAtTick = -1L;

    public TaskRecord(String taskId, String townId, String type) {
        this(taskId, townId, type, 0L);
    }

    public TaskRecord(String taskId, String townId, String type, long createdTick) {
        this.taskId = requireText(taskId, "taskId");
        this.townId = requireText(townId, "townId");
        this.type = requireText(type, "type");
        if (createdTick < 0L) {
            throw new IllegalArgumentException("createdTick must not be negative");
        }
        this.createdTick = createdTick;
        this.updatedTick = createdTick;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    public String taskId() {
        return taskId;
    }

    public String townId() {
        return townId;
    }

    public String type() {
        return type;
    }

    public String parentTaskId() {
        return parentTaskId;
    }

    public void setParentTaskId(String parentTaskId) {
        this.parentTaskId = parentTaskId;
    }

    public String buildingId() {
        return buildingId;
    }

    public void setBuildingId(String buildingId) {
        this.buildingId = buildingId;
    }

    public String dimensionId() {
        return dimensionId;
    }

    public void setDimensionId(String dimensionId) {
        if (Objects.equals(this.dimensionId, dimensionId)) {
            return;
        }
        this.dimensionId = dimensionId;
        bumpRevision();
    }

    public TargetKey targetKey() {
        return targetKey;
    }

    public void setTarget(TargetKey targetKey) {
        if (Objects.equals(this.targetKey, targetKey)) {
            return;
        }
        this.targetKey = targetKey;
        this.dimensionId = targetKey == null ? dimensionId : targetKey.dimensionId();
        bumpRevision();
    }

    public void setTarget(String dimensionId, int x, int y, int z) {
        setTarget(new TargetKey(dimensionId, x, y, z));
    }

    public String itemId() {
        return itemId;
    }

    public int count() {
        return count;
    }

    public void setItem(String itemId, int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative");
        }
        if (Objects.equals(this.itemId, itemId) && this.count == count) {
            return;
        }
        this.itemId = itemId;
        this.count = count;
        bumpRevision();
    }

    public int priority() {
        return priority;
    }

    public void setPriority(int priority) {
        this.priority = priority;
    }

    public TaskSource source() {
        return source;
    }

    public void setSource(TaskSource source) {
        this.source = Objects.requireNonNull(source, "source");
    }

    public long createdTick() {
        return createdTick;
    }

    public long updatedTick() {
        return updatedTick;
    }

    public long deadlineTick() {
        return deadlineTick;
    }

    public void setDeadlineTick(long deadlineTick) {
        if (deadlineTick < -1L) {
            throw new IllegalArgumentException("deadlineTick must be -1 or non-negative");
        }
        this.deadlineTick = deadlineTick;
    }

    public TaskStatus status() {
        return status;
    }

    /** Package-private on purpose: all lifecycle changes go through the state machine. */
    void applyStatus(TaskStatus newStatus, long tick, String reason) {
        this.status = Objects.requireNonNull(newStatus, "newStatus");
        this.updatedTick = tick;
        this.lastTransitionReason = reason == null ? "" : reason;
        if (newStatus.isTerminal()) {
            this.terminalAtTick = tick;
        }
    }

    public boolean isTerminal() {
        return status.isTerminal();
    }

    public boolean hasAssignee() {
        return assigneeId != null;
    }

    public String phase() {
        return phase;
    }

    public void setPhase(String phase) {
        String normalized = phase == null ? "" : phase;
        if (Objects.equals(this.phase, normalized)) {
            return;
        }
        this.phase = normalized;
        bumpRevision();
    }

    public String assigneeId() {
        return assigneeId;
    }

    /** Package-private: claim ownership is changed by {@link ClaimTable}. */
    void setAssigneeForClaim(String assigneeId) {
        this.assigneeId = assigneeId;
    }

    public String blockedReason() {
        return blockedReason;
    }

    /** Package-private: state machine owns task lifecycle metadata. */
    void setBlockedReason(String blockedReason) {
        this.blockedReason = blockedReason;
    }

    public int failCount() {
        return failCount;
    }

    public String lastFailReason() {
        return lastFailReason;
    }

    void recordFailure(String reason) {
        failCount++;
        lastFailReason = reason;
    }

    public long cooldownUntil() {
        return cooldownUntil;
    }

    public void setCooldownUntil(long cooldownUntil) {
        if (cooldownUntil < -1L) {
            throw new IllegalArgumentException("cooldownUntil must be -1 or non-negative");
        }
        this.cooldownUntil = cooldownUntil;
    }

    public String lastTransitionReason() {
        return lastTransitionReason;
    }

    public String verificationEvidence() {
        return verificationEvidence;
    }

    void recordVerificationEvidence(String evidence) {
        this.verificationEvidence = evidence;
    }

    public Set<String> dependencyIds() {
        return Collections.unmodifiableSet(dependencyIds);
    }

    public void setDependencyIds(Collection<String> dependencyIds) {
        Objects.requireNonNull(dependencyIds, "dependencyIds");
        Set<String> replacement = new LinkedHashSet<>();
        for (String dependencyId : dependencyIds) {
            replacement.add(requireText(dependencyId, "dependencyId"));
        }
        if (replacement.contains(taskId)) {
            throw new IllegalArgumentException("a task cannot depend on itself");
        }
        if (!replacement.equals(this.dependencyIds)) {
            this.dependencyIds = replacement;
            bumpRevision();
        }
    }

    public boolean addDependencyId(String dependencyId) {
        requireText(dependencyId, "dependencyId");
        if (taskId.equals(dependencyId)) {
            throw new IllegalArgumentException("a task cannot depend on itself");
        }
        if (dependencyIds.add(dependencyId)) {
            bumpRevision();
            return true;
        }
        return false;
    }

    public boolean removeDependencyId(String dependencyId) {
        if (dependencyIds.remove(dependencyId)) {
            bumpRevision();
            return true;
        }
        return false;
    }

    public long claimEpoch() {
        return claimEpoch;
    }

    /** Package-private: each grant/reassignment increments the epoch. */
    void incrementClaimEpoch() {
        if (claimEpoch == Long.MAX_VALUE) {
            throw new IllegalStateException("claimEpoch overflow");
        }
        claimEpoch++;
    }

    public long taskRevision() {
        return taskRevision;
    }

    public long bumpRevision() {
        if (taskRevision == Long.MAX_VALUE) {
            throw new IllegalStateException("taskRevision overflow");
        }
        taskRevision++;
        return taskRevision;
    }

    public long leaseExpireTick() {
        return leaseExpireTick;
    }

    void setLeaseExpireTick(long leaseExpireTick) {
        if (leaseExpireTick < 0L) {
            throw new IllegalArgumentException("leaseExpireTick must not be negative");
        }
        this.leaseExpireTick = leaseExpireTick;
    }

    void clearClaimMetadata() {
        this.assigneeId = null;
        this.leaseExpireTick = -1L;
    }

    public ControlMode ownerSystem() {
        return ownerSystem;
    }

    public void setOwnerSystem(ControlMode ownerSystem) {
        Objects.requireNonNull(ownerSystem, "ownerSystem");
        if (this.ownerSystem != ownerSystem) {
            this.ownerSystem = ownerSystem;
            bumpRevision();
        }
    }

    public List<TaskReservation> reserved() {
        return List.copyOf(reserved);
    }

    public void setReserved(Collection<TaskReservation> reserved) {
        Objects.requireNonNull(reserved, "reserved");
        List<TaskReservation> replacement = List.copyOf(reserved);
        if (!replacement.equals(this.reserved)) {
            this.reserved = new ArrayList<>(replacement);
            bumpRevision();
        }
    }

    void clearReservations() {
        if (!reserved.isEmpty()) {
            reserved = new ArrayList<>();
            bumpRevision();
        }
    }

    public int workPackageCursor() {
        return workPackageCursor;
    }

    public void setWorkPackageCursor(int workPackageCursor) {
        if (workPackageCursor < 0) {
            throw new IllegalArgumentException("workPackageCursor must not be negative");
        }
        if (this.workPackageCursor != workPackageCursor) {
            this.workPackageCursor = workPackageCursor;
            bumpRevision();
        }
    }

    public String operationId() {
        return operationId;
    }

    public void setOperationId(String operationId) {
        this.operationId = operationId;
    }

    void clearOperation() {
        this.operationId = null;
    }

    public SchemaVersion schemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(SchemaVersion schemaVersion) {
        this.schemaVersion = Objects.requireNonNull(schemaVersion, "schemaVersion");
    }

    public long terminalAtTick() {
        return terminalAtTick;
    }

    /** Validates the exact token contract; returns a machine-readable code. */
    public ClaimTable.TokenCode validateAgainst(ClaimToken token, long nowTick) {
        if (token == null || !taskId.equals(token.taskId())) {
            return ClaimTable.TokenCode.STALE_TOKEN;
        }
        if (assigneeId == null || !assigneeId.equals(token.citizenId())) {
            return ClaimTable.TokenCode.STALE_TOKEN;
        }
        if (claimEpoch != token.claimEpoch()) {
            return ClaimTable.TokenCode.STALE_TOKEN;
        }
        if (taskRevision != token.taskRevision()) {
            return ClaimTable.TokenCode.STALE_TOKEN;
        }
        if (leaseExpireTick != token.leaseExpireTick()) {
            return ClaimTable.TokenCode.STALE_TOKEN;
        }
        if (status.isTerminal()) {
            return ClaimTable.TokenCode.STALE_TOKEN;
        }
        if (nowTick >= leaseExpireTick) {
            return ClaimTable.TokenCode.LEASE_EXPIRED;
        }
        return ClaimTable.TokenCode.VALID;
    }

    @Override
    public String toString() {
        return "TaskRecord{" + taskId + ", " + type + ", status=" + status
                + ", assignee=" + assigneeId + ", epoch=" + claimEpoch
                + ", revision=" + taskRevision + '}';
    }
}
