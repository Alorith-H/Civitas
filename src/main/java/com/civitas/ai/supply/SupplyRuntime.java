package com.civitas.ai.supply;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.settle.PortRef;
import com.civitas.ai.settle.Recipe;
import com.civitas.ai.settle.Reservation;
import com.civitas.ai.settle.SettlementIntent;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.settle.WorldTransactionService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-runtime services shared by supply handlers: the settlement port, the
 * resource port, environment probes, recipes, destination capacities, and
 * deposit obligations.
 *
 * <p>Every item movement goes through {@link WorldTransactionService}. The only
 * local state is planning metadata (recipes and container capacities) and
 * obligations/operation ids.</p>
 */
public final class SupplyRuntime {
    private final WorldTransactionService world;
    private final WorldResourcePort resources;
    private final SupplyEnvironment environment;
    private final Map<String, Recipe> recipes = new LinkedHashMap<>();
    private final Map<String, Integer> containerCapacities = new LinkedHashMap<>();
    private final List<SupplyDepositObligation> obligations = new ArrayList<>();
    private long operationSequence;
    private long obligationSequence;

    public SupplyRuntime(WorldTransactionService world, WorldResourcePort resources,
                         SupplyEnvironment environment) {
        this.world = Objects.requireNonNull(world, "world");
        this.resources = Objects.requireNonNull(resources, "resources");
        this.environment = Objects.requireNonNull(environment, "environment");
    }

    public WorldTransactionService world() {
        return world;
    }

    public WorldResourcePort resources() {
        return resources;
    }

    public SupplyEnvironment environment() {
        return environment;
    }

    public FakeClock clock() {
        return world.clock();
    }

    public void registerRecipe(Recipe recipe) {
        Objects.requireNonNull(recipe, "recipe");
        Recipe existing = recipes.get(recipe.id());
        if (existing != null) {
            if (!existing.equals(recipe)) {
                throw new IllegalArgumentException("conflicting recipe " + recipe.id());
            }
            return;
        }
        world.registerRecipe(recipe);
        recipes.put(recipe.id(), recipe);
    }

    public Recipe recipe(String recipeId) {
        return recipeId == null ? null : recipes.get(recipeId);
    }

    public Map<String, Recipe> recipes() {
        return Map.copyOf(recipes);
    }

    public void setContainerCapacity(String containerId, int capacity) {
        if (containerId == null || containerId.isBlank()) {
            throw new IllegalArgumentException("containerId must not be blank");
        }
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        containerCapacities.put(containerId, capacity);
    }

    public int destinationFree(PortRef destination) {
        Objects.requireNonNull(destination, "destination");
        return switch (destination.kind()) {
            case BACKPACK -> world.backpack(destination.id()).free();
            case CONTAINER -> {
                int used = 0;
                for (int quantity : world.container(destination.id()).contents().values()) {
                    used += quantity;
                }
                Integer capacity = containerCapacities.get(destination.id());
                if (capacity == null) {
                    yield Integer.MAX_VALUE;
                }
                yield Math.max(0, capacity - used);
            }
            case CUSTODY -> 0;
        };
    }

    public int usable(PortRef port, String itemId) {
        Objects.requireNonNull(port, "port");
        return switch (port.kind()) {
            case CONTAINER -> world.container(port.id()).available(itemId);
            case BACKPACK -> world.backpack(port.id()).quantity(itemId);
            case CUSTODY -> world.custodyQuantity(itemId);
        };
    }

    public boolean hasStation(String stationId) {
        return environment.hasStation(stationId);
    }

    public boolean hasTool(String toolId) {
        return environment.hasTool(toolId);
    }

    public String nextOperationId(String taskId, String phase) {
        return "supply-" + taskId + "-" + phase + "-" + (++operationSequence);
    }

    public SupplyDepositObligation recordDepositObligation(String taskId, PortRef source,
                                                           PortRef destination, String itemId,
                                                           int count, String note) {
        SupplyDepositObligation obligation = new SupplyDepositObligation(
                "supply-deposit-" + (++obligationSequence), taskId, source, destination,
                itemId, count, clock().now(), note);
        obligations.add(obligation);
        return obligation;
    }

    public List<SupplyDepositObligation> depositObligations() {
        return List.copyOf(obligations);
    }

    public List<SupplyDepositObligation> openObligationsForTask(String taskId) {
        List<SupplyDepositObligation> result = new ArrayList<>();
        for (SupplyDepositObligation obligation : obligations) {
            if (obligation.open() && obligation.taskId().equals(taskId)) {
                result.add(obligation);
            }
        }
        return List.copyOf(result);
    }

    public SupplyDepositObligation depositObligation(String obligationId) {
        for (SupplyDepositObligation obligation : obligations) {
            if (obligation.obligationId().equals(obligationId)) {
                return obligation;
            }
        }
        return null;
    }

    public void completeObligation(String obligationId, String note) {
        SupplyDepositObligation obligation = depositObligation(obligationId);
        if (obligation == null) {
            throw new IllegalArgumentException("unknown deposit obligation: " + obligationId);
        }
        obligation.mark(SupplyDepositObligation.Status.COMPLETED, note);
    }

    public void cancelObligation(String obligationId, String note) {
        SupplyDepositObligation obligation = depositObligation(obligationId);
        if (obligation != null && obligation.open()) {
            obligation.mark(SupplyDepositObligation.Status.CANCELLED, note);
        }
    }

    /**
     * Releases every active settlement reservation owned by a task before the
     * task is blocked, cancelled, or completed. Cleanup never throws; a failure
     * is left visible through the settlement ledger/operation records.
     */
    public void releaseReservations(String taskId, ClaimToken token, String reason) {
        if (taskId == null || taskId.isBlank() || token == null) {
            return;
        }
        for (Reservation reservation : world.reservations()) {
            if (!reservation.active() || !reservation.taskId().equals(taskId)) {
                continue;
            }
            try {
                world.execute(new SettlementIntent.ReleaseReserve(
                        nextOperationId(taskId, "release"), token,
                        reservation.reservationId(), reason));
            } catch (RuntimeException ignored) {
                // The settlement service records the failure; cleanup must not
                // turn a blocked task into an exception storm.
            }
        }
    }
}
