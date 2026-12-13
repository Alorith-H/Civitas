package com.civitas.ai.settle;

import com.civitas.ai.core.ItemInventory;
import com.civitas.ai.core.Ledger;
import com.civitas.ai.core.LedgerEntry;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Reuses the core {@link Ledger} for applied movement idempotency and keeps a
 * bounded ring buffer for diagnostics/UI. The ring is not persisted; snapshots
 * only carry active settlement records.
 */
final class SettlementLedger {
    private Ledger core = new Ledger();
    private final Deque<LedgerEntry> ring = new ArrayDeque<>();
    private final int capacity;

    SettlementLedger(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("ledger capacity must be positive");
        }
        this.capacity = capacity;
    }

    int capacity() {
        return capacity;
    }

    LedgerEntry transfer(String operationId, String taskId, ItemInventory source,
                         ItemInventory destination, String itemId, int count,
                         long tick, String reason) {
        Ledger.PostResult result = core.transfer(operationId, taskId, source, destination,
                itemId, count, tick, reason);
        return accept(operationId, result);
    }

    LedgerEntry debit(String operationId, String taskId, ItemInventory source,
                      String destinationAccount, String itemId, int count,
                      long tick, String reason) {
        Ledger.PostResult result = core.debit(operationId, taskId, source,
                destinationAccount, itemId, count, tick, reason);
        return accept(operationId, result);
    }

    LedgerEntry credit(String operationId, String taskId, String sourceAccount,
                       ItemInventory destination, String itemId, int count,
                       long tick, String reason) {
        Ledger.PostResult result = core.credit(operationId, taskId, sourceAccount,
                destination, itemId, count, tick, reason);
        return accept(operationId, result);
    }

    List<LedgerEntry> entries() {
        return List.copyOf(new ArrayList<>(ring));
    }

    void reset() {
        core = new Ledger();
        ring.clear();
    }

    private LedgerEntry accept(String operationId, Ledger.PostResult result) {
        if (!result.applied()) {
            throw new IllegalStateException("ledger rejected duplicate operation " + operationId);
        }
        ring.addLast(result.entry());
        while (ring.size() > capacity) {
            ring.removeFirst();
        }
        return result.entry();
    }
}
