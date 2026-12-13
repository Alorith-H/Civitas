package com.civitas.ai.supply;

import com.civitas.ai.core.ClaimTable;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.DemandAggregator;
import com.civitas.ai.core.DemandKey;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.StaleTokenException;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.TaskRecord;
import com.civitas.ai.core.TaskStateMachine;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.settle.PortRef;
import com.civitas.ai.settle.Recipe;
import com.civitas.ai.settle.WorldTransactionService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * NEW-supply orchestration. It combines the frozen task lifecycle, the claim
 * table, the three-level control router, the resource board, dependency
 * aggregation, and the settlement port.
 *
 * <p>Default behavior is LEGACY: publishing a plan is harmless, but
 * {@link #claim(String, String)} and {@link #execute(String, ClaimToken)} refuse
 * to act until the town/citizen/target is explicitly switched to NEW. This class
 * is not wired to {@code CitizenGoal}, real containers, or the construction
 * system.</p>
 */
public final class SupplyPipeline {
    public static final long DEFAULT_LEASE_TICKS = 400L;

    private final FakeClock clock;
    private final ControlRouter router;
    private final ClaimTable claims;
    private final TaskStateMachine states;
    private final WorldTransactionService world;
    private final SupplyRuntime runtime;
    private final SupplyExecutor executor = new SupplyExecutor();
    private final ResourceBoard board = new ResourceBoard();
    private final SupplyDependencyManager dependencies = new SupplyDependencyManager();
    private final Map<String, SupplyTask> tasks = new LinkedHashMap<>();
    private final Map<DemandKey, SupplyTask> demandTasks = new LinkedHashMap<>();
    private final Map<String, Set<DemandKey>> consumerDemands = new LinkedHashMap<>();
    private final DemandAggregator demandAggregator = new DemandAggregator();
    private final long leaseTicks;

    public SupplyPipeline(FakeClock clock, ControlRouter router, WorldTransactionService world,
                          WorldResourcePort resources, SupplyEnvironment environment) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.router = Objects.requireNonNull(router, "router");
        this.world = Objects.requireNonNull(world, "world");
        if (world.clock() != clock) {
            throw new IllegalArgumentException("supply pipeline and settlement must share one clock");
        }
        this.claims = new ClaimTable(clock);
        this.states = new TaskStateMachine(claims, clock);
        this.runtime = new SupplyRuntime(world, resources, environment);
        this.leaseTicks = DEFAULT_LEASE_TICKS;
    }

    public SupplyPipeline(FakeClock clock, ControlRouter router, ClaimTable claims,
                          TaskStateMachine states, WorldTransactionService world,
                          WorldResourcePort resources, SupplyEnvironment environment,
                          long leaseTicks) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.router = Objects.requireNonNull(router, "router");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.states = Objects.requireNonNull(states, "states");
        this.world = Objects.requireNonNull(world, "world");
        if (world.clock() != clock) {
            throw new IllegalArgumentException("supply pipeline and settlement must share one clock");
        }
        this.runtime = new SupplyRuntime(world, resources, environment);
        if (leaseTicks <= 0L) {
            throw new IllegalArgumentException("leaseTicks must be positive");
        }
        this.leaseTicks = leaseTicks;
    }

    public FakeClock clock() {
        return clock;
    }

    public ControlRouter router() {
        return router;
    }

    public ClaimTable claims() {
        return claims;
    }

    public TaskStateMachine stateMachine() {
        return states;
    }

    public WorldTransactionService world() {
        return world;
    }

    public ResourceBoard board() {
        return board;
    }

    public SupplyDependencyManager dependencies() {
        return dependencies;
    }

    public List<SupplyTask> tasks() {
        return List.copyOf(tasks.values());
    }

    public SupplyTask task(String taskId) {
        return tasks.get(taskId);
    }

    public List<SupplyDepositObligation> depositObligations() {
        return runtime.depositObligations();
    }

    public void registerRecipe(Recipe recipe) {
        runtime.registerRecipe(recipe);
    }

    public void setContainerCapacity(String containerId, int capacity) {
        runtime.setContainerCapacity(containerId, capacity);
    }

    /** Adds an independently published task to the board. */
    public SupplyTask publish(SupplyTask task) {
        Objects.requireNonNull(task, "task");
        task.validateForPublish();
        String taskId = task.taskId();
        if (tasks.containsKey(taskId)) {
            SupplyTask existing = tasks.get(taskId);
            if (existing == task) {
                return existing;
            }
            throw new IllegalStateException("supply task already published: " + taskId);
        }
        if (task.record().status() != TaskStatus.OPEN) {
            throw new IllegalStateException("only OPEN tasks can be published: " + taskId);
        }
        DemandKey key = task.demandKey();
        if (key != null) {
            SupplyTask active = demandTasks.get(key);
            if (active != null && active != task) {
                if (!active.record().status().isTerminal()) {
                    throw new IllegalStateException("demand key " + key
                            + " already has active task " + active.taskId());
                }
                demandTasks.remove(key, active);
            }
        }
        tasks.put(taskId, task);
        board.publish(task);
        if (key != null) {
            demandTasks.put(key, task);
        }
        if (task.record().parentTaskId() != null) {
            linkDependency(task.record().parentTaskId(), taskId, "CHILD",
                    "parent waits for supply child " + taskId);
        }
        return task;
    }

    /**
     * Publishes a shared supply/fetch task for a demand key. Repeated requests
     * for the same key reuse the existing task and add a consumer instead of
     * creating a duplicate order.
     */
    public SupplyTask requestSupply(SupplyTask candidate, String consumerTaskId) {
        Objects.requireNonNull(candidate, "candidate");
        requireText(consumerTaskId, "consumerTaskId");
        DemandKey key = candidate.demandKey();
        if (key == null) {
            throw new IllegalArgumentException("requestSupply needs a DemandKey");
        }
        SupplyTask existing = demandTasks.get(key);
        if (existing != null && existing.record().status().isTerminal()) {
            demandTasks.remove(key, existing);
            forgetDemandKey(key);
            existing = null;
        }
        if (existing != null) {
            if (existing.type() != candidate.type()) {
                throw new IllegalArgumentException("demand key " + key
                        + " is already supplied by " + existing.type()
                        + ", not " + candidate.type());
            }
            existing.markShared();
            existing.addConsumer(consumerTaskId);
            demandAggregator.setConsumerDemand(key, consumerTaskId, candidate.count());
            consumerDemands.computeIfAbsent(consumerTaskId, ignored -> new LinkedHashSet<>()).add(key);
            linkDependency(consumerTaskId, existing.taskId(), "SUPPLY",
                    "consumer " + consumerTaskId + " shares " + key);
            refreshSharedCount(existing, key);
            return existing;
        }

        candidate.markShared();
        candidate.addConsumer(consumerTaskId);
        publish(candidate);
        demandAggregator.setConsumerDemand(key, consumerTaskId, candidate.count());
        consumerDemands.computeIfAbsent(consumerTaskId, ignored -> new LinkedHashSet<>()).add(key);
        linkDependency(consumerTaskId, candidate.taskId(), "SUPPLY",
                "consumer " + consumerTaskId + " requested " + key);
        return candidate;
    }

    private void refreshSharedCount(SupplyTask task, DemandKey key) {
        if (task.record().status().isTerminal() || claims.claimOf(task.taskId()) != null) {
            return;
        }
        int gross = demandAggregator.grossDemand(key);
        if (gross > 0 && task.record().itemId() != null
                && gross != task.record().count()) {
            task.record().setItem(task.record().itemId(), gross);
        }
    }

    /** Claims a task for the NEW pipeline. LEGACY and SHADOW are refused. */
    public ClaimToken claim(String taskId, String citizenId) {
        return claim(taskId, citizenId, leaseTicks);
    }

    public ClaimToken claim(String taskId, String citizenId, long requestedLeaseTicks) {
        SupplyTask task = requireTask(taskId);
        requireText(citizenId, "citizenId");
        TargetKey target = task.record().targetKey();
        ControlMode mode = router.effectiveMode(task.townId(), citizenId, target);
        if (mode != ControlMode.NEW) {
            throw new OwnershipDeniedException(OwnerRegistry.Scope.CITIZEN, citizenId,
                    mode, ControlMode.NEW,
                    "supply pipeline may only claim under NEW; active mode is " + mode);
        }
        if (task.record().status() != TaskStatus.OPEN) {
            throw new IllegalStateException("supply task " + taskId + " is "
                    + task.record().status() + ", not OPEN");
        }
        task.record().setOwnerSystem(ControlMode.NEW);
        router.owners().acquireForTask(taskId, citizenId, target, ControlMode.NEW,
                clock.now(), "supply claim");
        try {
            ClaimToken token = states.claim(task.record(), citizenId, requestedLeaseTicks);
            world.registerLease(token);
            board.claim(taskId, token);
            return token;
        } catch (RuntimeException failure) {
            router.owners().releaseTask(taskId, "claim rollback");
            world.revokeLease(taskId, "claim rollback");
            throw failure;
        }
    }

    /** Runs one handler pass. The caller must still hold the current NEW lease. */
    public SupplyRunResult execute(String taskId, ClaimToken token) {
        SupplyTask task = requireTask(taskId);
        Objects.requireNonNull(token, "token");
        TargetKey target = task.record().targetKey();
        ControlMode mode = router.effectiveMode(task.townId(), token.citizenId(), target);
        if (mode != ControlMode.NEW) {
            throw new OwnershipDeniedException(OwnerRegistry.Scope.CITIZEN, token.citizenId(),
                    mode, ControlMode.NEW,
                    "supply execution refused outside NEW control");
        }
        if (!router.owners().holdsTask(taskId)) {
            throw new OwnershipDeniedException(OwnerRegistry.Scope.CITIZEN, token.citizenId(),
                    null, ControlMode.NEW, "no NEW ownership record for " + taskId);
        }
        ClaimTable.TokenValidation validation = claims.validate(token);
        if (!validation.valid()) {
            throw new StaleTokenException(validation.code(), validation.detail());
        }
        if (token.ownerSystem() != ControlMode.NEW) {
            throw new OwnershipDeniedException(OwnerRegistry.Scope.CITIZEN, token.citizenId(),
                    token.ownerSystem(), ControlMode.NEW, "stale owner system on token");
        }
        TaskStatus before = task.record().status();
        if (before != TaskStatus.CLAIMED && before != TaskStatus.WAITING) {
            throw new IllegalStateException("supply task " + taskId + " is " + before
                    + "; expected CLAIMED or WAITING");
        }
        states.transition(task.record(), TaskStatus.RUNNING,
                "supply " + task.type() + " running");
        ClaimToken active = claims.claimOf(taskId);
        world.registerLease(active);
        try {
            SupplyExecution execution = executor.execute(task, active, runtime);
            return finish(task, active, execution);
        } catch (RuntimeException failure) {
            runtime.releaseReservations(taskId, active, "handler failure");
            if (task.record().status() == TaskStatus.RUNNING) {
                try {
                    states.block(task.record(), "handler failure: " + failure.getMessage());
                } catch (RuntimeException transitionFailure) {
                    failure.addSuppressed(transitionFailure);
                }
                router.owners().releaseTask(taskId, "handler failure");
                world.revokeLease(taskId, "handler failure");
                board.sync(taskId, "handler failure: " + failure.getMessage());
            }
            throw failure;
        }
    }

    private SupplyRunResult finish(SupplyTask task, ClaimToken active,
                                   SupplyExecution execution) {
        String taskId = task.taskId();
        switch (execution.outcome()) {
            case SUCCESS -> {
                runtime.releaseReservations(taskId, active, "success cleanup");
                String evidence = execution.evidence().isBlank()
                        ? execution.detail() : execution.evidence();
                states.succeed(task.record(), evidence);
                router.owners().releaseTask(taskId, "success");
                world.revokeLease(taskId, "success");
                board.completed(taskId, evidence);
                satisfySupply(task);
            }
            case BLOCKED -> {
                runtime.releaseReservations(taskId, active, "blocked cleanup");
                states.block(task.record(), execution.detail());
                if (execution.hasDependency()) {
                    linkDependency(taskId, execution.dependencyId(),
                            execution.dependencyKind(), execution.detail());
                }
                ensureParentEdge(task);
                router.owners().releaseTask(taskId, "blocked");
                world.revokeLease(taskId, "blocked");
                board.blocked(taskId, execution.detail());
            }
            case FAILED -> {
                runtime.releaseReservations(taskId, active, "failed cleanup");
                states.fail(task.record(), execution.detail());
                router.owners().releaseTask(taskId, "failed");
                world.revokeLease(taskId, "failed");
                board.failed(taskId, execution.detail());
                detachDemand(task, "failed");
            }
            case WAITING -> {
                states.transition(task.record(), TaskStatus.WAITING, execution.detail());
                board.sync(taskId, execution.detail());
            }
            default -> throw new IllegalStateException("unsupported outcome " + execution.outcome());
        }
        return new SupplyRunResult(taskId, active.citizenId(), task.record().status(),
                execution, active);
    }

    /** Reassigns a live supply task, invalidating the previous epoch. */
    public ClaimToken reassign(String taskId, String newCitizenId, long requestedLeaseTicks) {
        SupplyTask task = requireTask(taskId);
        requireText(newCitizenId, "newCitizenId");
        ClaimToken old = claims.claimOf(taskId);
        if (old == null) {
            throw new IllegalStateException("supply task has no current claim: " + taskId);
        }
        ClaimTable.TokenValidation validation = claims.validate(old);
        if (!validation.valid()) {
            throw new StaleTokenException(validation.code(), validation.detail());
        }
        TargetKey target = task.record().targetKey();
        ControlMode mode = router.effectiveMode(task.townId(), newCitizenId, target);
        if (mode != ControlMode.NEW) {
            throw new OwnershipDeniedException(OwnerRegistry.Scope.CITIZEN, newCitizenId,
                    mode, ControlMode.NEW,
                    "reassign target is not under NEW control");
        }
        runtime.releaseReservations(taskId, old, "reassign");
        router.owners().releaseTask(taskId, "reassign to " + newCitizenId);
        world.revokeLease(taskId, "reassign to " + newCitizenId);
        // A task whose endpoint is the old citizen's backpack follows the
        // executor. Container/station endpoints are left untouched.
        if (task.destination() != null
                && task.destination().equals(PortRef.backpack(old.citizenId()))) {
            task.destination(PortRef.backpack(newCitizenId));
        }
        if (task.source() != null
                && task.source().equals(PortRef.backpack(old.citizenId()))) {
            task.source(PortRef.backpack(newCitizenId));
        }
        boolean acquired = false;
        try {
            router.owners().acquireForTask(taskId, newCitizenId, target, ControlMode.NEW,
                    clock.now(), "reassign to " + newCitizenId);
            acquired = true;
            ClaimToken fresh = states.reassign(task.record(), newCitizenId, requestedLeaseTicks);
            world.registerLease(fresh);
            board.claim(taskId, fresh);
            return fresh;
        } catch (RuntimeException failure) {
            if (acquired) {
                router.owners().releaseTask(taskId, "reassign failed");
            }
            world.revokeLease(taskId, "reassign failed");
            if (claims.claimOf(taskId) == old) {
                // Nothing moved in the claim table; restore the old ownership
                // record so the original lease remains coherent.
                try {
                    router.owners().acquireForTask(taskId, old.citizenId(), target,
                            old.ownerSystem(), clock.now(), "reassign rollback");
                } catch (RuntimeException ignored) {
                    // Best effort only; the caller still sees the original error.
                }
            } else if (!task.record().status().isTerminal()
                    && task.record().status() != TaskStatus.BLOCKED) {
                try {
                    states.block(task.record(), "reassign failed: " + failure.getMessage());
                } catch (RuntimeException ignored) {
                    // Surface the original failure.
                }
                board.sync(taskId, "reassign failed: " + failure.getMessage());
            }
            throw failure;
        }
    }

    /**
     * Cancels one consumer's demand. A shared supply task is only cancelled when
     * its last consumer is removed.
     */
    public List<String> cancelConsumer(String consumerTaskId) {
        requireText(consumerTaskId, "consumerTaskId");
        Set<String> cancelled = new LinkedHashSet<>();
        Set<DemandKey> keys = consumerDemands.remove(consumerTaskId);
        if (keys != null) {
            for (DemandKey key : List.copyOf(keys)) {
                demandAggregator.removeConsumerDemand(key, consumerTaskId);
                SupplyTask shared = demandTasks.get(key);
                if (shared == null) {
                    continue;
                }
                shared.removeConsumer(consumerTaskId);
                resolveDependency(consumerTaskId, shared.taskId());
                if (shared.isShared() && shared.consumers().isEmpty()
                        && !shared.record().status().isTerminal()) {
                    if (cancelTask(shared.taskId(), "last consumer cancelled")) {
                        cancelled.add(shared.taskId());
                    }
                } else if (!shared.record().status().isTerminal()) {
                    refreshSharedCount(shared, key);
                }
            }
        }
        List<String> orphans = dependencies.removeConsumer(consumerTaskId);
        SupplyTask consumerTask = tasks.get(consumerTaskId);
        if (consumerTask != null) {
            consumerTask.clearConsumers();
        }
        for (String orphan : orphans) {
            SupplyTask dependency = tasks.get(orphan);
            if (dependency != null && dependency.isShared()
                    && dependency.consumers().isEmpty()
                    && !dependency.record().status().isTerminal()) {
                if (cancelTask(orphan, "last consumer cancelled")) {
                    cancelled.add(orphan);
                }
            }
        }
        if (consumerTask != null && !consumerTask.record().status().isTerminal()) {
            if (cancelTask(consumerTaskId, "consumer cancelled")) {
                cancelled.add(consumerTaskId);
            }
        }
        return List.copyOf(cancelled);
    }

    public boolean cancelTask(String taskId, String reason) {
        SupplyTask task = tasks.get(taskId);
        if (task == null || task.record().status().isTerminal()) {
            return false;
        }
        requireText(reason, "reason");
        ClaimToken token = claims.claimOf(taskId);
        if (token != null) {
            runtime.releaseReservations(taskId, token, reason);
        }
        states.cancel(task.record(), reason);
        router.owners().releaseTask(taskId, reason);
        world.revokeLease(taskId, reason);
        board.cancelled(taskId, reason);
        detachDemand(task, reason);
        return true;
    }

    /** Pure read-only planning/scoring. Safe under LEGACY and SHADOW. */
    public SupplyPlan plan(String taskId) {
        return plan(taskId, null);
    }

    public SupplyPlan plan(String taskId, String citizenId) {
        SupplyTask task = requireTask(taskId);
        String effectiveCitizen = citizenId != null
                ? citizenId : task.record().assigneeId();
        ControlMode mode = router.effectiveMode(task.townId(), effectiveCitizen,
                task.record().targetKey());
        List<String> blockers = new ArrayList<>();
        if (mode != ControlMode.NEW) {
            blockers.add("control mode " + mode + " does not allow NEW execution");
        }
        if (task.record().status().isTerminal()) {
            blockers.add("task is terminal " + task.record().status());
        }
        if (task.type().isTransfer()) {
            if (task.source() == null || task.destination() == null) {
                blockers.add("source/destination missing");
            } else {
                try {
                    int available = runtime.usable(task.source(), task.itemId());
                    if (available < task.count()) {
                        blockers.add("source has " + available + "/" + task.count()
                                + " x " + task.itemId());
                    }
                    if (task.type() == SupplyTaskType.DEPOSIT_ITEM
                            && runtime.destinationFree(task.destination()) <= 0) {
                        blockers.add("destination " + task.destination() + " is full");
                    }
                } catch (RuntimeException failure) {
                    blockers.add("port unresolved: " + failure.getMessage());
                }
            }
        } else if (task.type().usesWorldResource()) {
            WorldResourcePort.ResourceProbe probe = runtime.resources()
                    .probe(task.itemId(), task.resourceNodeId());
            if (probe.obstructed()) {
                blockers.add("soft obstruction " + probe.obstructionId()
                        + " requires CLEAR dependency");
            }
            if (probe.available() < task.count()) {
                blockers.add("world resource has " + probe.available() + "/"
                        + task.count() + " x " + task.itemId());
            }
        } else if (task.type().usesRecipe()) {
            String station = task.stationId() == null || task.stationId().isBlank()
                    ? (task.type() == SupplyTaskType.SMELT_ITEM ? "furnace" : "workbench")
                    : task.stationId();
            if (!runtime.hasStation(station)) {
                blockers.add("missing station " + station);
            }
            if (task.toolId() != null && !task.toolId().isBlank()
                    && !runtime.hasTool(task.toolId())) {
                blockers.add("missing tool " + task.toolId());
            }
            Recipe recipe = runtime.recipe(task.recipeId());
            if (recipe == null) {
                blockers.add("unknown recipe " + task.recipeId());
            } else {
                if (task.type() == SupplyTaskType.SMELT_ITEM && recipe.fuel().isEmpty()) {
                    blockers.add("recipe has no fuel entry");
                }
                PortRef input = task.source() != null ? task.source()
                        : PortRef.backpack("planner");
                if (task.source() != null) {
                    try {
                        for (Map.Entry<String, Integer> entry : recipe.inputs().entrySet()) {
                            long need = (long) entry.getValue() * task.batches();
                            int available = runtime.usable(input, entry.getKey());
                            if (available < need) {
                                blockers.add("missing input " + entry.getKey()
                                        + " " + available + "/" + need);
                            }
                        }
                        for (Map.Entry<String, Integer> entry : recipe.fuel().entrySet()) {
                            long need = (long) entry.getValue() * task.batches();
                            int available = runtime.usable(input, entry.getKey());
                            if (available < need) {
                                blockers.add("missing fuel " + entry.getKey()
                                        + " " + available + "/" + need);
                            }
                        }
                    } catch (RuntimeException failure) {
                        blockers.add("input port unresolved: " + failure.getMessage());
                    }
                }
            }
        }
        int score = task.record().priority() * 100
                + Math.min(task.count(), 100) - blockers.size();
        return new SupplyPlan(taskId, task.townId(), mode, blockers.isEmpty(),
                score, blockers);
    }

    private void satisfySupply(SupplyTask task) {
        String taskId = task.taskId();
        for (String dependencyId : List.copyOf(dependencies.dependenciesOf(taskId))) {
            resolveDependency(taskId, dependencyId);
        }
        DemandKey key = task.demandKey();
        for (String consumer : List.copyOf(task.consumers())) {
            resolveDependency(consumer, taskId);
            if (key != null) {
                demandAggregator.removeConsumerDemand(key, consumer);
                removeConsumerDemand(consumer, key);
            }
        }
        if (task.record().parentTaskId() != null) {
            resolveDependency(task.record().parentTaskId(), taskId);
        }
        task.clearConsumers();
        if (key != null) {
            demandTasks.remove(key, task);
        }
    }

    private void detachDemand(SupplyTask task, String reason) {
        String taskId = task.taskId();
        DemandKey key = task.demandKey();
        for (String consumer : List.copyOf(task.consumers())) {
            resolveDependency(consumer, taskId);
            if (key != null) {
                demandAggregator.removeConsumerDemand(key, consumer);
                removeConsumerDemand(consumer, key);
            }
        }
        task.clearConsumers();
        for (String dependencyId : List.copyOf(dependencies.dependenciesOf(taskId))) {
            resolveDependency(taskId, dependencyId);
        }
        List<String> orphaned = dependencies.removeConsumer(taskId);
        for (String orphan : orphaned) {
            SupplyTask dependency = tasks.get(orphan);
            if (dependency != null && dependency.isShared()
                    && dependency.consumers().isEmpty()
                    && !dependency.record().status().isTerminal()) {
                cancelTask(orphan, "last consumer cancelled");
            }
        }
        if (task.record().parentTaskId() != null) {
            resolveDependency(task.record().parentTaskId(), taskId);
        }
        if (key != null) {
            demandTasks.remove(key, task);
        }
    }

    private void ensureParentEdge(SupplyTask task) {
        String parent = task.record().parentTaskId();
        if (parent != null && !dependencies.dependenciesOf(parent).contains(task.taskId())) {
            linkDependency(parent, task.taskId(), "CHILD",
                    "parent waits for blocked supply child");
        }
    }

    private void removeConsumerDemand(String consumerTaskId, DemandKey key) {
        Set<DemandKey> keys = consumerDemands.get(consumerTaskId);
        if (keys != null) {
            keys.remove(key);
            if (keys.isEmpty()) {
                consumerDemands.remove(consumerTaskId);
            }
        }
    }

    private void forgetDemandKey(DemandKey key) {
        demandAggregator.clearDemand(key);
        for (String consumer : List.copyOf(consumerDemands.keySet())) {
            removeConsumerDemand(consumer, key);
        }
    }

    private void linkDependency(String consumerTaskId, String dependencyTaskId,
                                String kind, String detail) {
        if (consumerTaskId == null || consumerTaskId.isBlank()
                || dependencyTaskId == null || dependencyTaskId.isBlank()
                || consumerTaskId.equals(dependencyTaskId)) {
            return;
        }
        dependencies.add(consumerTaskId, dependencyTaskId, kind, detail, clock.now());
        SupplyTask consumer = tasks.get(consumerTaskId);
        if (consumer != null && !consumer.record().dependencyIds().contains(dependencyTaskId)) {
            consumer.record().addDependencyId(dependencyTaskId);
        }
    }

    private void resolveDependency(String consumerTaskId, String dependencyTaskId) {
        if (dependencies.remove(consumerTaskId, dependencyTaskId)) {
            SupplyTask consumer = tasks.get(consumerTaskId);
            if (consumer != null) {
                consumer.record().removeDependencyId(dependencyTaskId);
            }
        }
    }

    private SupplyTask requireTask(String taskId) {
        Objects.requireNonNull(taskId, "taskId");
        SupplyTask task = tasks.get(taskId);
        if (task == null) {
            throw new IllegalArgumentException("unknown supply task: " + taskId);
        }
        return task;
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
