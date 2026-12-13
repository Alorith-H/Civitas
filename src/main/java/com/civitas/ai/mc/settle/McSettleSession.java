package com.civitas.ai.mc.settle;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.settle.BackpackPort;
import com.civitas.ai.settle.ContainerPort;
import com.civitas.ai.settle.PersistStore;
import com.civitas.ai.settle.Provenance;
import com.civitas.ai.settle.SettlementIntent;
import com.civitas.ai.settle.TransactionPhase;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.settle.WorldTransactionService;
import java.util.List;
import java.util.Map;

/**
 * One dimension's settlement service. Callers submit intents; they do not edit
 * inventories except through this session, and nothing here asks an entity to
 * path.
 */
public final class McSettleSession {
    private final FakeClock clock = new FakeClock();
    private final WorldTransactionService service = new WorldTransactionService(clock);
    private final PersistStore store = new PersistStore();

    public FakeClock clock() {
        return clock;
    }

    public WorldTransactionService service() {
        return service;
    }

    public void bindContainer(String id, Map<String, Integer> contents) {
        service.registerContainer(new ContainerPort(id, contents));
    }

    public void bindBackpack(String citizenId, int capacity, Map<String, Integer> contents) {
        service.registerBackpack(new BackpackPort(citizenId, capacity, contents));
    }

    public void lease(ClaimToken token) {
        service.registerLease(token);
    }

    public TransactionResult reserve(boolean newAiEnabled, boolean ownerFree, ClaimToken token,
                                    String containerId, String itemId, int count, String operationId) {
        if (!McSettleGate.allows(newAiEnabled, ownerFree)) {
            return refused(operationId, token, "LEGACY or foreign owner; container unchanged");
        }
        return service.execute(new SettlementIntent.Reserve(
                operationId, token, containerId, itemId, count, "settle reserve"));
    }

    public TransactionResult transfer(boolean newAiEnabled, boolean ownerFree, ClaimToken token,
                                     String operationId, String sourceId, String destinationId,
                                     String itemId, int count) {
        if (!McSettleGate.allows(newAiEnabled, ownerFree)) {
            return refused(operationId, token, "LEGACY or foreign owner; no transfer");
        }
        return service.execute(new SettlementIntent.Transfer(
                operationId, token,
                com.civitas.ai.settle.PortRef.container(sourceId),
                com.civitas.ai.settle.PortRef.backpack(destinationId),
                itemId, count, "settle transfer"));
    }

    public TransactionResult debit(boolean newAiEnabled, boolean ownerFree, ClaimToken token,
                                  String operationId, String itemId, int count) {
        if (!McSettleGate.allows(newAiEnabled, ownerFree)) {
            return refused(operationId, token, "LEGACY or foreign owner; no debit");
        }
        return service.execute(new SettlementIntent.Debit(
                operationId, token,
                com.civitas.ai.settle.PortRef.backpack(token.citizenId()),
                "build", itemId, count, "build place"));
    }

    public TransactionResult deposit(boolean newAiEnabled, boolean ownerFree, ClaimToken token,
                                    String operationId, String obligationId, String containerId) {
        return depositTo(newAiEnabled, ownerFree, token, operationId, obligationId,
                com.civitas.ai.settle.PortRef.container(containerId));
    }

    public TransactionResult depositTo(boolean newAiEnabled, boolean ownerFree, ClaimToken token,
                                      String operationId, String obligationId,
                                      com.civitas.ai.settle.PortRef destination) {
        if (!McSettleGate.allows(newAiEnabled, ownerFree)) {
            return refused(operationId, token, "LEGACY or foreign owner; no deposit");
        }
        return service.execute(new SettlementIntent.Deposit(
                operationId, token, obligationId, destination, "settle deposit"));
    }

    public TransactionResult credit(boolean newAiEnabled, boolean ownerFree, ClaimToken token,
                                   Provenance provenance, String operationId) {
        if (!McSettleGate.allows(newAiEnabled, ownerFree)) {
            return refused(operationId, token, "LEGACY or foreign owner; no credit");
        }
        service.registerProvenance(provenance);
        return service.execute(new SettlementIntent.Credit(
                operationId, token,
                com.civitas.ai.settle.PortRef.backpack(token.citizenId()),
                provenance.sourceId(), provenance.itemId(), provenance.count(),
                "settle credit"));
    }

    public String snapshot() {
        return store.save(service);
    }

    public WorldTransactionService.LoadReport restore(String snapshot) {
        return store.load(service, snapshot);
    }

    private static TransactionResult refused(String operationId, ClaimToken token, String detail) {
        return new TransactionResult(operationId, token.taskId(), TransactionResult.Status.REJECTED,
                TransactionPhase.VALIDATE, detail, List.of(), "");
    }
}
