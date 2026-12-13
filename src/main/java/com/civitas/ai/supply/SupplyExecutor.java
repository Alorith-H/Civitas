package com.civitas.ai.supply;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.settle.PortRef;
import com.civitas.ai.settle.Provenance;
import com.civitas.ai.settle.Recipe;
import com.civitas.ai.settle.SettlementIntent;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.settle.WorldTransactionService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-logic handlers for the migrated supply task types.
 *
 * <p>Handlers are intentionally stateless. They submit settlement intents and
 * return a {@link SupplyExecution}; lifecycle transitions, dependency
 * registration, and lease release stay in {@link SupplyPipeline}.</p>
 */
public final class SupplyExecutor {
    public SupplyExecution execute(SupplyTask task, ClaimToken token, SupplyRuntime runtime) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(runtime, "runtime");
        return switch (task.type()) {
            case HAUL_ITEM -> haul(task, token, runtime);
            case FETCH_MATERIAL -> fetch(task, token, runtime);
            case DEPOSIT_ITEM -> deposit(task, token, runtime);
            case GATHER_RESOURCE, CHOP_TREE -> gather(task, token, runtime);
            case CRAFT_ITEM -> craft(task, token, runtime, false);
            case SMELT_ITEM -> craft(task, token, runtime, true);
        };
    }

    private SupplyExecution haul(SupplyTask task, ClaimToken token, SupplyRuntime runtime) {
        return transfer(task, token, runtime, false);
    }

    private SupplyExecution fetch(SupplyTask task, ClaimToken token, SupplyRuntime runtime) {
        return transfer(task, token, runtime, true);
    }

    private SupplyExecution transfer(SupplyTask task, ClaimToken token, SupplyRuntime runtime,
                                     boolean fetch) {
        if (task.source() == null || task.destination() == null) {
            return SupplyExecution.blocked(task.type() + " requires source and destination");
        }
        WorldTransactionService world = runtime.world();
        String reason = task.type() + " " + task.count() + " x " + task.itemId();
        if (task.source().kind() == PortRef.Kind.CONTAINER) {
            TransactionResult reserve = world.execute(new SettlementIntent.Reserve(
                    runtime.nextOperationId(task.taskId(), "reserve"), token,
                    task.source().id(), task.itemId(), task.count(), reason + " reserve"));
            if (!reserve.committed()) {
                return SupplyExecution.blocked((fetch ? "fetch source missing: "
                                : "haul source missing: ") + reserve.detail(),
                        "material:" + task.itemId(), "MATERIAL");
            }
        }
        TransactionResult transfer = world.execute(new SettlementIntent.Transfer(
                runtime.nextOperationId(task.taskId(), "transfer"), token,
                task.source(), task.destination(), task.itemId(), task.count(),
                reason + " transfer"));
        if (!transfer.committed()) {
            return SupplyExecution.blocked((fetch ? "fetch transfer failed: "
                            : "haul transfer failed: ") + transfer.detail(),
                    "material:" + task.itemId(), "MATERIAL");
        }
        return SupplyExecution.success(reason + " transferred",
                "ledger entries=" + transfer.ledgerEntries().size()
                        + ", source=" + task.source() + ", destination=" + task.destination());
    }

    private SupplyExecution deposit(SupplyTask task, ClaimToken token, SupplyRuntime runtime) {
        if (task.source() == null || task.destination() == null) {
            return SupplyExecution.blocked("DEPOSIT_ITEM requires source and destination");
        }
        if (task.source().kind() != PortRef.Kind.BACKPACK) {
            return SupplyExecution.blocked("DEPOSIT_ITEM source must be a backpack");
        }
        int available = runtime.usable(task.source(), task.itemId());
        if (available < task.count()) {
            return SupplyExecution.blocked("backpack " + task.source().id() + " has "
                            + available + " x " + task.itemId() + ", needs " + task.count(),
                    "material:" + task.itemId(), "MATERIAL");
        }
        int free = runtime.destinationFree(task.destination());
        if (free <= 0) {
            SupplyDepositObligation obligation = runtime.recordDepositObligation(
                    task.taskId(), task.source(), task.destination(), task.itemId(),
                    task.count(), "destination full; material retained for DEPOSIT_ITEM");
            return SupplyExecution.blocked("destination " + task.destination()
                            + " is full; " + task.count() + " x " + task.itemId()
                            + " retained, obligation " + obligation.obligationId(),
                    "space:" + task.destination(), "CAPACITY",
                    List.of(obligation.obligationId()));
        }
        int moving = Math.min(free, task.count());
        TransactionResult transfer = runtime.world().execute(new SettlementIntent.Transfer(
                runtime.nextOperationId(task.taskId(), "deposit"), token,
                task.source(), task.destination(), task.itemId(), moving,
                "DEPOSIT_ITEM " + moving + " x " + task.itemId()));
        if (!transfer.committed()) {
            return SupplyExecution.blocked("deposit transfer failed: " + transfer.detail());
        }
        if (moving < task.count()) {
            int remaining = task.count() - moving;
            SupplyDepositObligation obligation = runtime.recordDepositObligation(
                    task.taskId(), task.source(), task.destination(), task.itemId(),
                    remaining, "destination partially full; remainder retained");
            return SupplyExecution.blocked("deposited " + moving + ", retained "
                            + remaining + " x " + task.itemId() + ", obligation "
                            + obligation.obligationId(),
                    "space:" + task.destination(), "CAPACITY",
                    List.of(obligation.obligationId()));
        }
        return SupplyExecution.success("deposited " + moving + " x " + task.itemId(),
                "ledger entries=" + transfer.ledgerEntries().size()
                        + ", destination=" + task.destination());
    }

    private SupplyExecution gather(SupplyTask task, ClaimToken token, SupplyRuntime runtime) {
        String itemId = task.itemId();
        WorldResourcePort.ResourceProbe probe = runtime.resources()
                .probe(itemId, task.resourceNodeId());
        if (probe.obstructed()) {
            String dependencyId = "CLEAR:" + probe.obstructionId();
            return SupplyExecution.blocked(task.type() + " blocked by soft obstruction "
                            + probe.obstructionId() + " on " + probe.nodeId()
                            + "; no item fabricated",
                    dependencyId, "CLEAR");
        }
        if (probe.available() < task.count()) {
            return SupplyExecution.blocked("world resource " + itemId + " has only "
                            + probe.available() + ", needs " + task.count()
                            + "; no item fabricated",
                    "RESOURCE:" + itemId, "RESOURCE");
        }
        WorldResourcePort.GatherTicket ticket;
        try {
            ticket = runtime.resources().reserve(task.taskId(), itemId, task.count(),
                    task.resourceNodeId());
        } catch (RuntimeException failure) {
            return SupplyExecution.blocked("resource reserve failed: " + failure.getMessage(),
                    "RESOURCE:" + itemId, "RESOURCE");
        }
        Provenance provenance = new Provenance(ticket.sourceId(),
                Provenance.SourceKind.GATHER, task.taskId(), itemId, task.count(),
                runtime.clock().now(), ticket.detail());
        try {
            runtime.world().registerProvenance(provenance);
        } catch (RuntimeException failure) {
            runtime.resources().rollback(ticket);
            return SupplyExecution.blocked("provenance registration failed: "
                    + failure.getMessage());
        }
        PortRef destination = task.destination() != null
                ? task.destination() : PortRef.backpack(token.citizenId());
        TransactionResult credit = runtime.world().execute(new SettlementIntent.Credit(
                runtime.nextOperationId(task.taskId(), "gather"), token,
                destination, ticket.sourceId(), itemId, task.count(),
                task.type() + " from " + ticket.nodeId()));
        if (!credit.committed()) {
            runtime.resources().rollback(ticket);
            return SupplyExecution.blocked("gather credit failed: " + credit.detail(),
                    "RESOURCE:" + itemId, "RESOURCE");
        }
        runtime.resources().confirm(ticket);
        List<String> obligations = new ArrayList<>();
        for (SupplyDepositObligation obligation : runtime.openObligationsForTask(task.taskId())) {
            obligations.add(obligation.obligationId());
        }
        String evidence = "provenance=" + provenance.sourceId() + " node=" + ticket.nodeId()
                + " ledger entries=" + credit.ledgerEntries().size();
        return SupplyExecution.success("gathered " + task.count() + " x " + itemId,
                evidence + (obligations.isEmpty() ? "" : " obligations=" + obligations));
    }

    private SupplyExecution craft(SupplyTask task, ClaimToken token, SupplyRuntime runtime,
                                  boolean smelt) {
        String stationId = task.stationId() == null || task.stationId().isBlank()
                ? (smelt ? "furnace" : "workbench") : task.stationId();
        if (!runtime.hasStation(stationId)) {
            return SupplyExecution.blocked("missing station " + stationId,
                    "station:" + stationId, "STATION");
        }
        if (task.toolId() != null && !task.toolId().isBlank()
                && !runtime.hasTool(task.toolId())) {
            return SupplyExecution.blocked("missing tool " + task.toolId(),
                    "tool:" + task.toolId(), "TOOL");
        }
        Recipe recipe = runtime.recipe(task.recipeId());
        if (recipe == null) {
            return SupplyExecution.blocked("unknown recipe " + task.recipeId(),
                    "recipe:" + task.recipeId(), "RECIPE");
        }
        if (!recipe.outputs().containsKey(task.itemId())) {
            return SupplyExecution.blocked("recipe " + recipe.id() + " does not produce "
                    + task.itemId(), "recipe:" + recipe.id(), "RECIPE");
        }
        if (smelt && recipe.fuel().isEmpty()) {
            return SupplyExecution.blocked("recipe " + recipe.id()
                            + " has no fuel entry; smelting would fabricate heat",
                    "fuel:" + task.itemId(), "FUEL");
        }
        int batches = Math.max(1, task.batches());
        Map<String, Integer> inputs = scaled(recipe.inputs(), batches);
        Map<String, Integer> fuel = scaled(recipe.fuel(), batches);
        Map<String, Integer> outputs = scaled(recipe.outputs(), batches);
        if (outputs.getOrDefault(task.itemId(), 0) < task.count()) {
            return SupplyExecution.blocked("recipe " + recipe.id() + " with " + batches
                    + " batches produces " + outputs.getOrDefault(task.itemId(), 0)
                    + " x " + task.itemId() + ", task needs " + task.count(),
                    "recipe:" + recipe.id(), "RECIPE");
        }
        PortRef input = task.source() != null
                ? task.source() : PortRef.backpack(token.citizenId());
        PortRef output = task.destination() != null
                ? task.destination() : PortRef.backpack(token.citizenId());
        for (Map.Entry<String, Integer> entry : inputs.entrySet()) {
            int usable = runtime.usable(input, entry.getKey());
            if (usable < entry.getValue()) {
                return SupplyExecution.blocked("missing input " + entry.getKey()
                                + " in " + input + ": have " + usable + ", need "
                                + entry.getValue(),
                        "material:" + entry.getKey(), "MATERIAL");
            }
        }
        for (Map.Entry<String, Integer> entry : fuel.entrySet()) {
            int usable = runtime.usable(input, entry.getKey());
            if (usable < entry.getValue()) {
                return SupplyExecution.blocked("missing fuel " + entry.getKey()
                                + " in " + input + ": have " + usable + ", need "
                                + entry.getValue(),
                        "material:" + entry.getKey(), "FUEL");
            }
        }
        TransactionResult result = runtime.world().execute(new SettlementIntent.Craft(
                runtime.nextOperationId(task.taskId(), smelt ? "smelt" : "craft"), token,
                recipe.id(), input, output, batches,
                (smelt ? "SMELT_ITEM " : "CRAFT_ITEM ") + batches + " x " + recipe.id()));
        if (!result.committed()) {
            return SupplyExecution.blocked((smelt ? "smelt" : "craft")
                    + " rejected without material loss: " + result.detail());
        }
        return SupplyExecution.success((smelt ? "smelted " : "crafted ") + task.itemId(),
                "recipe=" + recipe.id() + " batches=" + batches
                        + " ledger entries=" + result.ledgerEntries().size());
    }

    private static Map<String, Integer> scaled(Map<String, Integer> source, int batches) {
        Map<String, Integer> scaled = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            long value = (long) entry.getValue() * batches;
            if (value > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("recipe count overflow for " + entry.getKey());
            }
            scaled.put(entry.getKey(), (int) value);
        }
        return scaled;
    }
}
