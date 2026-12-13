package com.civitas.ai.build;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.LedgerEntry;
import com.civitas.ai.settle.PortRef;
import com.civitas.ai.settle.SettlementIntent;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.settle.WorldTransactionService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Read/debit facade over the frozen settlement service. Construction gets
 * stock and item consumption only from the real port-backed inventory; it
 * cannot mint a missing item, and every debit is visible in the settlement
 * ledger.
 */
public final class ConstructionSettlementPort {
    private final WorldTransactionService settlement;
    private final PortRef source;

    public ConstructionSettlementPort(WorldTransactionService settlement, PortRef source) {
        this.settlement = Objects.requireNonNull(settlement, "settlement");
        this.source = Objects.requireNonNull(source, "source");
        if (source.isCustody()) {
            throw new IllegalArgumentException("custody is not usable construction stock");
        }
    }

    public WorldTransactionService settlement() {
        return settlement;
    }

    public PortRef source() {
        return source;
    }

    public int available(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return 0;
        }
        if (source.kind() == PortRef.Kind.CONTAINER) {
            return settlement.container(source.id()).available(itemId);
        }
        return settlement.backpack(source.id()).quantity(itemId);
    }

    /** Real, currently allocatable stock. Never synthesized. */
    public Map<String, Integer> stockSnapshot() {
        Map<String, Integer> stock = new LinkedHashMap<>();
        if (source.kind() == PortRef.Kind.CONTAINER) {
            for (Map.Entry<String, Integer> entry
                    : settlement.container(source.id()).contents().entrySet()) {
                int available = settlement.container(source.id()).available(entry.getKey());
                if (available > 0) {
                    stock.put(entry.getKey(), available);
                }
            }
        } else {
            for (Map.Entry<String, Integer> entry
                    : settlement.backpack(source.id()).contents().entrySet()) {
                if (entry.getValue() > 0) {
                    stock.put(entry.getKey(), entry.getValue());
                }
            }
        }
        return Map.copyOf(stock);
    }

    public TransactionResult debit(
            ClaimToken token,
            String operationId,
            String itemId,
            int count,
            String reason) {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(operationId, "operationId");
        if (itemId == null || itemId.isBlank()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        return settlement.execute(new SettlementIntent.Debit(operationId, token, source,
                "construction:consumed", itemId, count, reason));
    }

    /** Registers the current lease before any debit. */
    public void registerLease(ClaimToken token) {
        settlement.registerLease(Objects.requireNonNull(token, "token"));
    }

    public void revokeLease(String taskId, String reason) {
        settlement.revokeLease(taskId, reason);
    }

    public List<LedgerEntry> ledgerEntries() {
        return settlement.ledgerEntries();
    }
}
