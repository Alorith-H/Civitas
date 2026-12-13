package com.civitas.ai.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Simple in-memory ledger with operationId idempotency.
 *
 * <p>The operation id is checked before any inventory mutation. Replaying an
 * already-applied operation returns the original entry and changes nothing.</p>
 */
public final class Ledger {
    public record PostResult(LedgerEntry entry, boolean applied) {
        public PostResult {
            Objects.requireNonNull(entry, "entry");
        }
    }

    private final Map<String, LedgerEntry> byOperationId = new LinkedHashMap<>();

    public PostResult transfer(String operationId, String taskId,
                               ItemInventory sourceInventory, ItemInventory destinationInventory,
                               String itemId, int count, long tick, String reason) {
        requireOperation(operationId);
        Objects.requireNonNull(sourceInventory, "sourceInventory");
        Objects.requireNonNull(destinationInventory, "destinationInventory");
        if (sourceInventory == destinationInventory) {
            throw new IllegalArgumentException("transfer source and destination must differ");
        }
        LedgerEntry existing = byOperationId.get(operationId);
        if (existing != null) {
            return new PostResult(existing, false);
        }
        requirePositive(count);
        int available = sourceInventory.quantity(itemId);
        if (available < count) {
            throw new IllegalStateException("source inventory " + sourceInventory.name()
                    + " has " + available + " x " + itemId + ", needs " + count);
        }
        sourceInventory.consume(itemId, count);
        try {
            destinationInventory.add(itemId, count);
        } catch (RuntimeException failure) {
            sourceInventory.add(itemId, count);
            throw failure;
        }
        LedgerEntry entry = new LedgerEntry(tick, taskId, operationId,
                LedgerEntry.Action.TRANSFER, sourceInventory.name(),
                destinationInventory.name(), itemId, count, reason);
        byOperationId.put(operationId, entry);
        return new PostResult(entry, true);
    }

    public PostResult debit(String operationId, String taskId, ItemInventory sourceInventory,
                            String destinationAccount, String itemId, int count,
                            long tick, String reason) {
        requireOperation(operationId);
        Objects.requireNonNull(sourceInventory, "sourceInventory");
        LedgerEntry existing = byOperationId.get(operationId);
        if (existing != null) {
            return new PostResult(existing, false);
        }
        requirePositive(count);
        sourceInventory.consume(itemId, count);
        LedgerEntry entry = new LedgerEntry(tick, taskId, operationId,
                LedgerEntry.Action.DEBIT, sourceInventory.name(), destinationAccount,
                itemId, count, reason);
        byOperationId.put(operationId, entry);
        return new PostResult(entry, true);
    }

    public PostResult credit(String operationId, String taskId, String sourceAccount,
                             ItemInventory destinationInventory, String itemId, int count,
                             long tick, String reason) {
        requireOperation(operationId);
        Objects.requireNonNull(destinationInventory, "destinationInventory");
        LedgerEntry existing = byOperationId.get(operationId);
        if (existing != null) {
            return new PostResult(existing, false);
        }
        requirePositive(count);
        destinationInventory.add(itemId, count);
        LedgerEntry entry = new LedgerEntry(tick, taskId, operationId,
                LedgerEntry.Action.CREDIT, sourceAccount, destinationInventory.name(),
                itemId, count, reason);
        byOperationId.put(operationId, entry);
        return new PostResult(entry, true);
    }

    public Optional<LedgerEntry> find(String operationId) {
        return Optional.ofNullable(byOperationId.get(operationId));
    }

    public int size() {
        return byOperationId.size();
    }

    public List<LedgerEntry> entries() {
        return List.copyOf(byOperationId.values());
    }

    private static void requireOperation(String operationId) {
        if (operationId == null || operationId.isBlank()) {
            throw new IllegalArgumentException("operationId must not be blank");
        }
    }

    private static void requirePositive(int count) {
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
    }
}
