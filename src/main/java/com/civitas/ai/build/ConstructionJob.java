package com.civitas.ai.build;

import com.civitas.ai.core.BlockOperation;
import com.civitas.ai.core.SchemaVersion;
import com.civitas.ai.core.TargetKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Construction-domain job. It owns the blueprint version, phase order,
 * material list and the ordered per-cell specifications.
 *
 * <p>This class only describes and verifies work. It never moves a citizen,
 * claims an executor, places a block or changes an inventory. Completion is
 * always decided by reading every target cell back from {@link BuildWorldPort};
 * the counter is a derived view, never the authority.</p>
 */
public final class ConstructionJob {
    public enum Status {
        OPEN,
        RUNNING,
        BLOCKED,
        COMPLETE,
        FAILED,
        CANCELLED;

        public boolean terminal() {
            return this == COMPLETE || this == FAILED || this == CANCELLED;
        }
    }

    private final String jobId;
    private final String townId;
    private final String buildingId;
    private final String dimensionId;
    private final String blueprintVersion;
    private final SchemaVersion schemaVersion;
    private final List<String> phaseOrder;
    private final List<BuildOperationSpec> operations = new ArrayList<>();

    private Status status = Status.OPEN;
    private String statusReason = "";
    private String currentPhase;
    private int sequence;

    public ConstructionJob(
            String jobId,
            String townId,
            String buildingId,
            String dimensionId,
            String blueprintVersion,
            SchemaVersion schemaVersion,
            List<String> phaseOrder) {
        this.jobId = requireText(jobId, "jobId");
        this.townId = requireText(townId, "townId");
        this.buildingId = requireText(buildingId, "buildingId");
        this.dimensionId = requireText(dimensionId, "dimensionId");
        this.blueprintVersion = requireText(blueprintVersion, "blueprintVersion");
        this.schemaVersion = Objects.requireNonNull(schemaVersion, "schemaVersion");
        schemaVersion.requireSupported();
        Objects.requireNonNull(phaseOrder, "phaseOrder");
        if (phaseOrder.isEmpty()) {
            throw new IllegalArgumentException("phaseOrder must not be empty");
        }
        LinkedHashSet<String> phases = new LinkedHashSet<>();
        for (String phase : phaseOrder) {
            phases.add(requireText(phase, "phase"));
        }
        this.phaseOrder = List.copyOf(phases);
        this.currentPhase = this.phaseOrder.get(0);
    }

    public String jobId() {
        return jobId;
    }

    public String townId() {
        return townId;
    }

    public String buildingId() {
        return buildingId;
    }

    public String dimensionId() {
        return dimensionId;
    }

    public String blueprintVersion() {
        return blueprintVersion;
    }

    public SchemaVersion schemaVersion() {
        return schemaVersion;
    }

    public List<String> phaseOrder() {
        return phaseOrder;
    }

    /** Current construction phase; advanced by the pipeline when it claims work. */
    public String phase() {
        return currentPhase;
    }

    public void enterPhase(String phase) {
        String normalized = requireKnownPhase(phase);
        if (phaseOrder.indexOf(normalized) >= phaseOrder.indexOf(currentPhase)) {
            currentPhase = normalized;
        }
    }

    public Status status() {
        return status;
    }

    public String statusReason() {
        return statusReason;
    }

    public List<BuildOperationSpec> operations() {
        return List.copyOf(operations);
    }

    public int totalOperations() {
        return operations.size();
    }

    /**
     * Derived, verified completion count. A stale counter or a block that a
     * player changed is never trusted.
     */
    public int completedOperations(BuildWorldPort world) {
        Objects.requireNonNull(world, "world");
        int completed = 0;
        for (BuildOperationSpec operation : operations) {
            if (world.matches(operation.targetKey(), operation.expectedState())) {
                completed++;
            }
        }
        return completed;
    }

    /** Per-cell completion check; true only when every target matches. */
    public boolean isComplete(BuildWorldPort world) {
        return !operations.isEmpty() && completedOperations(world) == operations.size();
    }

    /** True only when every cell declared in the phase is already expected. */
    public boolean isPhaseComplete(String phase, BuildWorldPort world) {
        Objects.requireNonNull(world, "world");
        String normalized = requireKnownPhase(phase);
        boolean found = false;
        for (BuildOperationSpec operation : operations) {
            if (!operation.phase().equals(normalized)) {
                continue;
            }
            found = true;
            if (!world.matches(operation.targetKey(), operation.expectedState())) {
                return false;
            }
        }
        return found;
    }

    /**
     * Returns the first verified mismatch, or {@code null} when every cell is
     * currently in its expected state.
     */
    public String verificationFailure(BuildWorldPort world) {
        Objects.requireNonNull(world, "world");
        if (operations.isEmpty()) {
            return "job has no operations";
        }
        for (BuildOperationSpec operation : operations) {
            if (!world.matches(operation.targetKey(), operation.expectedState())) {
                return "cell " + operation.targetKey().display() + " expected "
                        + operation.expectedState() + " but found "
                        + world.blockAt(operation.targetKey());
            }
        }
        return null;
    }

    public Map<String, Integer> materialRequirements() {
        Map<String, Integer> materials = new LinkedHashMap<>();
        for (BuildOperationSpec operation : operations) {
            if (operation.requiredItemId() != null) {
                materials.merge(operation.requiredItemId(), operation.count(), ConstructionJob::safeAdd);
            }
        }
        return Collections.unmodifiableMap(materials);
    }

    public Map<String, List<BuildOperationSpec>> operationsByPhase() {
        Map<String, List<BuildOperationSpec>> result = new LinkedHashMap<>();
        for (String phase : phaseOrder) {
            result.put(phase, new ArrayList<>());
        }
        for (BuildOperationSpec operation : operations) {
            result.get(operation.phase()).add(operation);
        }
        Map<String, List<BuildOperationSpec>> immutable = new LinkedHashMap<>();
        for (Map.Entry<String, List<BuildOperationSpec>> entry : result.entrySet()) {
            immutable.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableMap(immutable);
    }

    public Set<TargetKey> targetKeys() {
        LinkedHashSet<TargetKey> keys = new LinkedHashSet<>();
        for (BuildOperationSpec operation : operations) {
            keys.add(operation.targetKey());
        }
        return Collections.unmodifiableSet(keys);
    }

    public BuildOperationSpec addPlace(
            String phase,
            TargetKey targetKey,
            String blockState,
            String itemId,
            int count,
            boolean requiresAccess) {
        return add(new BuildOperationSpec(nextOperationId(), requireKnownPhase(phase),
                targetKey, BlockOperation.Type.PLACE, blockState, itemId, count,
                requiresAccess));
    }

    public BuildOperationSpec addBreak(
            String phase,
            TargetKey targetKey,
            boolean requiresAccess) {
        return add(new BuildOperationSpec(nextOperationId(), requireKnownPhase(phase),
                targetKey, BlockOperation.Type.BREAK, BuildWorldPort.AIR, null, 0,
                requiresAccess));
    }

    /** Adds a fully prepared specification. All additions must precede package cutting. */
    public BuildOperationSpec add(BuildOperationSpec operation) {
        Objects.requireNonNull(operation, "operation");
        if (status != Status.OPEN) {
            throw new IllegalStateException("cannot add operations after job status " + status);
        }
        requireKnownPhase(operation.phase());
        for (BuildOperationSpec existing : operations) {
            if (existing.operationId().equals(operation.operationId())) {
                throw new IllegalArgumentException("duplicate operationId: " + operation.operationId());
            }
            if (existing.targetKey().equals(operation.targetKey())) {
                throw new IllegalArgumentException("duplicate target cell in job: "
                        + operation.targetKey().display());
            }
        }
        operations.add(operation);
        return operation;
    }

    public void markRunning() {
        if (status == Status.OPEN || status == Status.BLOCKED) {
            status = Status.RUNNING;
            statusReason = "";
        }
    }

    public void block(String reason) {
        if (!status.terminal()) {
            status = Status.BLOCKED;
            statusReason = requireText(reason, "reason");
        }
    }

    public void fail(String reason) {
        if (!status.terminal()) {
            status = Status.FAILED;
            statusReason = requireText(reason, "reason");
        }
    }

    public void cancel(String reason) {
        if (!status.terminal()) {
            status = Status.CANCELLED;
            statusReason = requireText(reason, "reason");
        }
    }

    /**
     * Completes only after a fresh per-cell read. Returns false and records a
     * FAILED reason when any target does not match.
     */
    public boolean markCompleteIfVerified(BuildWorldPort world) {
        String failure = verificationFailure(world);
        if (failure != null) {
            fail("job completion verification failed: " + failure);
            return false;
        }
        status = Status.COMPLETE;
        statusReason = "all " + operations.size() + " cells verified";
        return true;
    }

    private String requireKnownPhase(String phase) {
        String normalized = requireText(phase, "phase");
        if (!phaseOrder.contains(normalized)) {
            throw new IllegalArgumentException("phase '" + normalized
                    + "' is not present in phaseOrder " + phaseOrder);
        }
        return normalized;
    }

    private String nextOperationId() {
        return jobId + ":op:" + (++sequence);
    }

    private static int safeAdd(int left, int right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException overflow) {
            return Integer.MAX_VALUE;
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
