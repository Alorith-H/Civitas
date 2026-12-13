package com.civitas.ai.build;

import com.civitas.ai.core.BlockOperation;
import com.civitas.ai.core.TargetKey;
import java.util.Objects;

/**
 * Immutable blueprint-side description of one build/break cell.
 *
 * <p>It intentionally lives outside {@link BlockOperation}; a work package
 * converts the specification into a per-cell operation only when the package
 * is cut. This keeps construction-domain data independent from a citizen's
 * execution lease.</p>
 */
public record BuildOperationSpec(
        String operationId,
        String phase,
        TargetKey targetKey,
        BlockOperation.Type type,
        String expectedState,
        String requiredItemId,
        int count,
        boolean requiresAccess) {

    public BuildOperationSpec {
        requireText(operationId, "operationId");
        requireText(phase, "phase");
        Objects.requireNonNull(targetKey, "targetKey");
        Objects.requireNonNull(type, "type");
        requireText(expectedState, "expectedState");
        requiredItemId = requiredItemId == null || requiredItemId.isBlank()
                ? null : requiredItemId;
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative");
        }
        if (requiredItemId != null && count <= 0) {
            throw new IllegalArgumentException("an item-consuming operation needs a positive count");
        }
        if (requiredItemId == null && count != 0) {
            throw new IllegalArgumentException("an operation without an item must use count 0");
        }
        if (type == BlockOperation.Type.BREAK || type == BlockOperation.Type.CLEAR) {
            if (requiredItemId != null) {
                throw new IllegalArgumentException(type + " must not require a place item");
            }
        }
    }

    public boolean consumesItem() {
        return requiredItemId != null;
    }

    public BlockOperation toOperation(String taskId, String packageId, int retryBudget) {
        return new BlockOperation(operationId, taskId, packageId, targetKey, type,
                expectedState, requiredItemId, count, null, null, 0L, 0L, retryBudget);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
