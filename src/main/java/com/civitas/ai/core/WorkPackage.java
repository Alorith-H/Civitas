package com.civitas.ai.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A work package is the claim and cursor unit for a set of compatible block
 * operations. A failed operation may be skipped forward, but the package can
 * never report complete while any cell failed or remains unsettled.
 */
public final class WorkPackage {
    private final String packageId;
    private final String jobId;
    private final String dimensionId;
    private final String phase;
    private final int priority;
    private final Set<String> dependencyIds;
    private final SchemaVersion schemaVersion;
    private final List<BlockOperation> operations = new ArrayList<>();

    private long claimEpoch;
    private long taskRevision;
    private long leaseExpireTick = -1L;
    private int workPackageCursor;
    private String blockedReason;
    private int retryBudget;

    public WorkPackage(String packageId, String jobId, String dimensionId,
                       String phase, int priority) {
        this(packageId, jobId, dimensionId, phase, priority, Set.of(),
                SchemaVersion.CURRENT, 3);
    }

    public WorkPackage(String packageId, String jobId, String dimensionId,
                       String phase, int priority, Collection<String> dependencyIds,
                       SchemaVersion schemaVersion, int retryBudget) {
        this.packageId = requireText(packageId, "packageId");
        this.jobId = requireText(jobId, "jobId");
        this.dimensionId = requireText(dimensionId, "dimensionId");
        this.phase = requireText(phase, "phase");
        this.priority = priority;
        Objects.requireNonNull(dependencyIds, "dependencyIds");
        Set<String> dependencies = new LinkedHashSet<>();
        for (String dependencyId : dependencyIds) {
            dependencies.add(requireText(dependencyId, "dependencyId"));
        }
        this.dependencyIds = Collections.unmodifiableSet(dependencies);
        this.schemaVersion = Objects.requireNonNull(schemaVersion, "schemaVersion");
        if (retryBudget < 0) {
            throw new IllegalArgumentException("retryBudget must not be negative");
        }
        this.retryBudget = retryBudget;
    }

    public String packageId() {
        return packageId;
    }

    public String jobId() {
        return jobId;
    }

    public String dimensionId() {
        return dimensionId;
    }

    public String phase() {
        return phase;
    }

    public int priority() {
        return priority;
    }

    public Set<String> dependencyIds() {
        return dependencyIds;
    }

    public SchemaVersion schemaVersion() {
        return schemaVersion;
    }

    public long claimEpoch() {
        return claimEpoch;
    }

    public long taskRevision() {
        return taskRevision;
    }

    public long leaseExpireTick() {
        return leaseExpireTick;
    }

    public int workPackageCursor() {
        return workPackageCursor;
    }

    public String blockedReason() {
        return blockedReason;
    }

    public int retryBudget() {
        return retryBudget;
    }

    public List<BlockOperation> operations() {
        return List.copyOf(operations);
    }

    public List<TargetKey> targetKeys() {
        List<TargetKey> keys = new ArrayList<>(operations.size());
        for (BlockOperation operation : operations) {
            keys.add(operation.targetKey());
        }
        return List.copyOf(keys);
    }

    public void applyClaimToken(ClaimToken token) {
        Objects.requireNonNull(token, "token");
        this.claimEpoch = token.claimEpoch();
        this.taskRevision = token.taskRevision();
        this.leaseExpireTick = token.leaseExpireTick();
    }

    /**
     * Adds an operation before execution starts. Duplicate target cells are
     * rejected so two package operations cannot write the same block.
     */
    public void addOperation(BlockOperation operation) {
        Objects.requireNonNull(operation, "operation");
        if (workPackageCursor != 0 || operations.stream().anyMatch(
                existing -> existing.status() != BlockOperation.Status.PENDING)) {
            throw new IllegalStateException("cannot add operations after package execution started");
        }
        if (!packageId.equals(operation.packageId())) {
            throw new IllegalArgumentException("operation belongs to another package: "
                    + operation.packageId());
        }
        for (BlockOperation existing : operations) {
            if (existing.targetKey().equals(operation.targetKey())) {
                throw new IllegalArgumentException("duplicate target cell in package: "
                        + operation.targetKey());
            }
            if (existing.operationId().equals(operation.operationId())) {
                throw new IllegalArgumentException("duplicate operationId in package: "
                        + operation.operationId());
            }
        }
        operations.add(operation);
    }

    public Optional<BlockOperation> currentOperation() {
        if (workPackageCursor >= operations.size()) {
            return Optional.empty();
        }
        return Optional.of(operations.get(workPackageCursor));
    }

    public BlockOperation requireCurrentOperation() {
        return currentOperation().orElseThrow(
                () -> new IllegalStateException("work package has no current operation"));
    }

    public void startCurrentOperation() {
        requireCurrentOperation().start();
    }

    /**
     * Advances the cursor only after the current operation has reached SUCCESS.
     * A pending/failed cell cannot be declared complete by the package.
     */
    public void completeCurrent(String operationId) {
        BlockOperation operation = requireCurrentOperation();
        if (!operation.operationId().equals(operationId)) {
            throw new IllegalArgumentException("operation " + operationId
                    + " is not the current cursor cell " + operation.operationId());
        }
        if (operation.status() != BlockOperation.Status.SUCCESS
                || operation.phase() != BlockOperation.Phase.COMPLETE) {
            throw new IllegalStateException("current operation is not settled successfully: "
                    + operation.status() + "/" + operation.phase());
        }
        workPackageCursor++;
        taskRevision++;
    }

    /**
     * Records a failed/skipped cell and moves the cursor forward. Completed
     * cells before the cursor stay completed; the package remains incomplete.
     */
    public void failCurrentAndSkip(String operationId, String reason) {
        BlockOperation operation = requireCurrentOperation();
        if (!operation.operationId().equals(operationId)) {
            throw new IllegalArgumentException("operation " + operationId
                    + " is not the current cursor cell " + operation.operationId());
        }
        if (operation.status() == BlockOperation.Status.SUCCESS) {
            throw new IllegalStateException("successful operation cannot be failed/skipped");
        }
        if (operation.status() != BlockOperation.Status.FAILED) {
            operation.fail(reason);
        }
        operation.skip(reason);
        blockedReason = reason == null || reason.isBlank() ? operation.failReason() : reason;
        workPackageCursor++;
        taskRevision++;
    }

    public boolean retryCurrent(String operationId) {
        BlockOperation operation = requireCurrentOperation();
        if (!operation.operationId().equals(operationId)) {
            throw new IllegalArgumentException("operation " + operationId
                    + " is not the current cursor cell " + operation.operationId());
        }
        if (retryBudget <= 0) {
            return false;
        }
        boolean retried = operation.retry();
        if (retried) {
            retryBudget--;
        }
        return retried;
    }

    public void block(String reason) {
        this.blockedReason = requireText(reason, "reason");
        taskRevision++;
    }

    public void clearBlocked() {
        if (blockedReason != null) {
            blockedReason = null;
            taskRevision++;
        }
    }

    public int completedOperations() {
        int completed = 0;
        for (BlockOperation operation : operations) {
            if (operation.status() == BlockOperation.Status.SUCCESS) {
                completed++;
            }
        }
        return completed;
    }

    public int failedOrSkippedOperations() {
        int failed = 0;
        for (BlockOperation operation : operations) {
            if (operation.status() == BlockOperation.Status.FAILED
                    || operation.status() == BlockOperation.Status.SKIPPED) {
                failed++;
            }
        }
        return failed;
    }

    /**
     * True only when every operation in the package settled successfully. A
     * cursor at the end plus any skipped cell is deliberately not complete.
     */
    public boolean isComplete() {
        if (operations.isEmpty() || workPackageCursor < operations.size()) {
            return false;
        }
        for (BlockOperation operation : operations) {
            if (operation.status() != BlockOperation.Status.SUCCESS
                    || operation.phase() != BlockOperation.Phase.COMPLETE) {
                return false;
            }
        }
        return true;
    }

    public boolean isFullySettled() {
        return isComplete();
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
