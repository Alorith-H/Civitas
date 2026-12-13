package com.civitas.ai.build;

import com.civitas.ai.core.BlockOperation;
import com.civitas.ai.core.ClaimTable;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.DemandAggregator;
import com.civitas.ai.core.DemandKey;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.TaskRecord;
import com.civitas.ai.core.TaskSource;
import com.civitas.ai.core.TaskStateMachine;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.core.WorkPackage;
import com.civitas.ai.nav.AccessRegistry;
import com.civitas.ai.nav.BuildTargetRegistry;
import com.civitas.ai.nav.SpatialReservationManager;
import com.civitas.ai.nav.StandSelector;
import com.civitas.ai.nav.TemporaryAccess;
import com.civitas.ai.settle.WorldTransactionService;
import com.civitas.ai.supply.ControlRouter;
import com.civitas.ai.supply.OwnerRegistry;
import com.civitas.ai.supply.OwnershipDeniedException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * NEW construction pipeline over the frozen task/claim/navigation/settlement
 * protocols.
 *
 * <p>The default control mode is LEGACY and {@link #claim(String, String)}
 * refuses to drive anything in that mode. Tests may switch a purely in-memory
 * town to NEW. This class is not wired to {@code CitizenGoal},
 * {@code TownManager}, the old construction manager, a real navigation adapter,
 * a real world or a game client.</p>
 */
public final class ConstructionPipeline {
    public static final long DEFAULT_LEASE_TICKS = 400L;
    public static final String TASK_TYPE = "BUILD_WORK_PACKAGE";

    private final FakeClock clock;
    private final ControlRouter router;
    private final WorldTransactionService settlement;
    private final ConstructionSettlementPort stock;
    private final BuildWorldPort world;
    private final ClaimTable claims;
    private final TaskStateMachine states;
    private final WorkPackageScheduler scheduler;
    private final TargetKeyLockTable targetLocks = new TargetKeyLockTable();
    private final BuildTargetRegistry buildTargets = new BuildTargetRegistry();
    private final SpatialReservationManager reservations = new SpatialReservationManager();
    private final SiteAccessManager accessManager;
    private final BlockOperationExecutor executor;
    private final DemandAggregator demands = new DemandAggregator();

    private final Map<String, ConstructionJob> jobs = new LinkedHashMap<>();
    private final Map<String, WorkPackage> packages = new LinkedHashMap<>();
    private final Map<String, TaskRecord> tasks = new LinkedHashMap<>();
    private final Map<String, Set<String>> packageAccessRefs = new LinkedHashMap<>();
    private final Map<String, DemandKey> demandByTask = new LinkedHashMap<>();
    private final long leaseTicks;

    public ConstructionPipeline(
            FakeClock clock,
            ControlRouter router,
            WorldTransactionService settlement,
            ConstructionSettlementPort stock,
            BuildWorldPort world,
            int maxPackageSize) {
        this(clock, router, settlement, stock, world, maxPackageSize,
                DEFAULT_LEASE_TICKS);
    }

    public ConstructionPipeline(
            FakeClock clock,
            ControlRouter router,
            WorldTransactionService settlement,
            ConstructionSettlementPort stock,
            BuildWorldPort world,
            int maxPackageSize,
            long leaseTicks) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.router = Objects.requireNonNull(router, "router");
        this.settlement = Objects.requireNonNull(settlement, "settlement");
        this.stock = Objects.requireNonNull(stock, "stock");
        this.world = Objects.requireNonNull(world, "world");
        if (settlement.clock() != clock) {
            throw new IllegalArgumentException("pipeline and settlement must share one clock");
        }
        if (stock.settlement() != settlement) {
            throw new IllegalArgumentException("stock facade must use the pipeline settlement service");
        }
        if (leaseTicks <= 0L) {
            throw new IllegalArgumentException("leaseTicks must be positive");
        }
        this.leaseTicks = leaseTicks;
        this.claims = new ClaimTable(clock);
        this.states = new TaskStateMachine(claims, clock);
        this.scheduler = new WorkPackageScheduler(maxPackageSize);
        this.accessManager = new SiteAccessManager(world, stock, clock);
        this.executor = new BlockOperationExecutor(world, stock, reservations,
                new StandSelector(buildTargets, reservations), accessManager, clock);
    }

    public ConstructionPipeline(
            FakeClock clock,
            ControlRouter router,
            WorldTransactionService settlement,
            ConstructionSettlementPort stock,
            BuildWorldPort world) {
        this(clock, router, settlement, stock, world,
                WorkPackageScheduler.DEFAULT_PACKAGE_SIZE);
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

    public WorldTransactionService worldSettlement() {
        return settlement;
    }

    public BuildWorldPort world() {
        return world;
    }

    public BuildTargetRegistry buildTargets() {
        return buildTargets;
    }

    public SpatialReservationManager reservations() {
        return reservations;
    }

    public TargetKeyLockTable targetLocks() {
        return targetLocks;
    }

    public SiteAccessManager accessManager() {
        return accessManager;
    }

    public AccessRegistry accessRegistry() {
        return accessManager.registry();
    }

    public List<ConstructionJob> jobs() {
        return List.copyOf(jobs.values());
    }

    public ConstructionJob job(String jobId) {
        return jobs.get(jobId);
    }

    public List<WorkPackage> packages() {
        return List.copyOf(packages.values());
    }

    public WorkPackage workPackage(String packageId) {
        return packages.get(packageId);
    }

    public TaskRecord task(String packageId) {
        return tasks.get(packageId);
    }

    public List<DemandKey> pendingDemands() {
        return List.copyOf(demandByTask.values());
    }

    /** Publishes the job and cuts its initial work packages. */
    public List<WorkPackage> publish(ConstructionJob job) {
        Objects.requireNonNull(job, "job");
        if (jobs.containsKey(job.jobId())) {
            throw new IllegalArgumentException("job already published: " + job.jobId());
        }
        jobs.put(job.jobId(), job);
        List<WorkPackage> cut = scheduler.cut(job);
        for (WorkPackage workPackage : cut) {
            packages.put(workPackage.packageId(), workPackage);
            TaskRecord task = new TaskRecord(workPackage.packageId(), job.townId(),
                    TASK_TYPE, clock.now());
            task.setBuildingId(job.buildingId());
            task.setDimensionId(job.dimensionId());
            task.setSource(TaskSource.CONSTRUCTION);
            task.setPhase(workPackage.phase());
            task.setPriority(workPackage.priority());
            task.setSchemaVersion(job.schemaVersion());
            task.setWorkPackageCursor(0);
            tasks.put(workPackage.packageId(), task);
        }
        return List.copyOf(cut);
    }

    /** Cuts newly added cells of an already published job. */
    public List<WorkPackage> schedule(String jobId) {
        ConstructionJob job = requireJob(jobId);
        List<WorkPackage> cut = scheduler.cut(job);
        for (WorkPackage workPackage : cut) {
            packages.put(workPackage.packageId(), workPackage);
            TaskRecord task = new TaskRecord(workPackage.packageId(), job.townId(),
                    TASK_TYPE, clock.now());
            task.setBuildingId(job.buildingId());
            task.setDimensionId(job.dimensionId());
            task.setSource(TaskSource.CONSTRUCTION);
            task.setPhase(workPackage.phase());
            task.setPriority(workPackage.priority());
            task.setSchemaVersion(job.schemaVersion());
            task.setWorkPackageCursor(0);
            tasks.put(workPackage.packageId(), task);
        }
        return List.copyOf(cut);
    }

    /**
     * Claims one package only in NEW mode. It atomically reserves every cell,
     * the citizen owner record and the one-production-lease claim.
     */
    public ClaimToken claim(String packageId, String citizenId) {
        WorkPackage workPackage = requirePackage(packageId);
        TaskRecord task = requireTask(packageId);
        ConstructionJob job = requireJob(workPackage.jobId());
        if (workPackage.isComplete()) {
            throw new BuildRejectedException(BuildRejectedException.Reason.PACKAGE_ALREADY_COMPLETE,
                    packageId);
        }
        if (job.status().terminal()) {
            throw new BuildRejectedException(BuildRejectedException.Reason.INVALID_STATE,
                    "job " + job.jobId() + " is " + job.status());
        }
        if (claims.claimOf(packageId) != null) {
            throw new BuildRejectedException(BuildRejectedException.Reason.ALREADY_CLAIMED,
                    "package " + packageId + " already has a production lease");
        }
        int phaseIndex = job.phaseOrder().indexOf(workPackage.phase());
        for (int earlier = 0; earlier < phaseIndex; earlier++) {
            String precedingPhase = job.phaseOrder().get(earlier);
            if (!job.isPhaseComplete(precedingPhase, world)) {
                throw new BuildRejectedException(BuildRejectedException.Reason.INVALID_STATE,
                        "phase " + workPackage.phase() + " cannot start before "
                                + precedingPhase + " is verified complete");
            }
        }
        ControlMode mode = router.effectiveMode(job.townId(), citizenId, null);
        if (mode != ControlMode.NEW) {
            throw new OwnershipDeniedException(OwnerRegistry.Scope.CITIZEN, citizenId,
                    mode, ControlMode.NEW,
                    "construction pipeline default/override is not NEW");
        }
        for (TargetKey target : workPackage.targetKeys()) {
            if (buildTargets.isActive(target)) {
                throw new BuildRejectedException(BuildRejectedException.Reason.TARGET_LOCKED,
                        "target " + target.display() + " is active for "
                                + buildTargets.activeTask(target).orElse("unknown"));
            }
        }
        if (!targetLocks.tryAcquireAll(workPackage.targetKeys(), packageId,
                TargetKeyLockTable.Kind.BUILD, clock.now())) {
            throw new BuildRejectedException(BuildRejectedException.Reason.TARGET_LOCKED,
                    "one or more package cells are locked by another construction/player owner");
        }

        boolean targetsActivated = false;
        try {
            for (TargetKey target : workPackage.targetKeys()) {
                buildTargets.activate(target, packageId);
            }
            targetsActivated = true;
            router.owners().acquireForTask(packageId, citizenId, null,
                    ControlMode.NEW, clock.now(), "claim construction package " + packageId);
            task.setOwnerSystem(ControlMode.NEW);
            if (task.status() == TaskStatus.BLOCKED) {
                states.open(task, "retry package after block");
            }
            if (task.status() != TaskStatus.OPEN) {
                throw new BuildRejectedException(BuildRejectedException.Reason.INVALID_STATE,
                        "task status is " + task.status());
            }
            states.claim(task, citizenId, leaseTicks);
            states.transition(task, TaskStatus.RUNNING, "run work package " + packageId);
            task.setPhase(workPackage.phase());
            task.setWorkPackageCursor(workPackage.workPackageCursor());
            job.enterPhase(workPackage.phase());
            claims.syncRevision(packageId, task.taskRevision());
            ClaimToken token = claims.claimOf(packageId);
            if (token == null) {
                throw new BuildRejectedException(BuildRejectedException.Reason.NOT_CLAIMED,
                        "claim table lost the new lease for " + packageId);
            }
            workPackage.clearBlocked();
            workPackage.applyClaimToken(token);
            stock.registerLease(token);
            packageAccessRefs.putIfAbsent(packageId, new LinkedHashSet<>());
            job.markRunning();
            return token;
        } catch (RuntimeException failure) {
            if (claims.claimOf(packageId) != null) {
                claims.releaseForTask(packageId, "claim rollback: " + failure.getMessage());
            }
            if (targetsActivated) {
                for (TargetKey target : workPackage.targetKeys()) {
                    buildTargets.release(target, packageId);
                }
            }
            targetLocks.releaseAll(packageId);
            router.owners().releaseTask(packageId, "claim rollback: " + failure.getMessage());
            throw failure;
        }
    }

    /** Executes the package's current cell once. */
    public BuildStepResult step(
            String packageId, String citizenId, BuildStepOptions options) {
        WorkPackage workPackage = requirePackage(packageId);
        TaskRecord task = requireTask(packageId);
        ConstructionJob job = requireJob(workPackage.jobId());
        ClaimToken current = claims.claimOf(packageId);
        if (current == null || !current.citizenId().equals(citizenId)) {
            throw new BuildRejectedException(BuildRejectedException.Reason.NOT_CLAIMED,
                    "package " + packageId + " is not claimed by " + citizenId);
        }
        if (task.status() != TaskStatus.RUNNING) {
            throw new BuildRejectedException(BuildRejectedException.Reason.INVALID_STATE,
                    "task is " + task.status() + "; only RUNNING packages can step");
        }
        BlockOperation operation = workPackage.currentOperation().orElseThrow(
                () -> new BuildRejectedException(
                        BuildRejectedException.Reason.PACKAGE_ALREADY_COMPLETE, packageId));
        ClaimToken token = refreshLease(task, workPackage);
        BuildStepOptions effective = options == null
                ? BuildStepOptions.defaults(operation.targetKey(),
                        Math.max(operation.targetKey().y() - 2, -64))
                : options;
        BlockOperationExecutor.Result result = executor.execute(workPackage, operation,
                new BlockOperationExecutor.Context(job.buildingId(), token, effective));
        if (result.accessId() != null) {
            packageAccessRefs.computeIfAbsent(packageId, ignored -> new LinkedHashSet<>())
                    .add(result.accessId());
        }

        if (result.success()) {
            if (operation.status() != BlockOperation.Status.SUCCESS) {
                throw new IllegalStateException("executor success without a settled operation: "
                        + operation.status());
            }
            workPackage.completeCurrent(operation.operationId());
            task.setWorkPackageCursor(workPackage.workPackageCursor());
            claims.syncRevision(packageId, task.taskRevision());
            if (workPackage.workPackageCursor() >= workPackage.operations().size()) {
                if (!workPackage.isComplete()) {
                    String reason = "work package ended with "
                            + workPackage.failedOrSkippedOperations()
                            + " failed/skipped cell(s); completion is not reported";
                    workPackage.block(reason);
                    job.fail(reason);
                    states.fail(task, reason);
                    releaseRuntime(packageId, false, reason);
                    return result(result, BuildStepResult.Outcome.FAILED, reason,
                            workPackage, job, result.alreadySatisfied());
                }
                if (job.markCompleteIfVerified(world)) {
                    states.succeed(task, "verified " + job.totalOperations()
                            + " construction cells in " + job.jobId());
                    releaseRuntime(packageId, false, "job verified complete");
                    return result(result, BuildStepResult.Outcome.JOB_COMPLETE,
                            result.reason(), workPackage, job, result.alreadySatisfied());
                }
                String reason = job.statusReason();
                workPackage.block(reason);
                states.fail(task, reason);
                releaseRuntime(packageId, false, reason);
                return result(result, BuildStepResult.Outcome.FAILED, reason,
                        workPackage, job, result.alreadySatisfied());
            }
            refreshLease(task, workPackage);
            return result(result, BuildStepResult.Outcome.OPERATION_SUCCESS,
                    result.reason(), workPackage, job, result.alreadySatisfied());
        }

        if (result.blocked()) {
            recordDemand(workPackage, job, operation, result.reason());
            workPackage.block(result.reason());
            job.block(result.reason());
            states.block(task, "construction blocked: " + result.reason());
            releaseRuntime(packageId, true, result.reason());
            return result(result, BuildStepResult.Outcome.BLOCKED, result.reason(),
                    workPackage, job, false);
        }

        workPackage.failCurrentAndSkip(operation.operationId(), result.reason());
        task.setWorkPackageCursor(workPackage.workPackageCursor());
        claims.syncRevision(packageId, task.taskRevision());
        if (workPackage.workPackageCursor() >= workPackage.operations().size()) {
            String reason = "last construction cell could not be completed: " + result.reason();
            workPackage.block(reason);
            job.fail(reason);
            states.fail(task, reason);
            releaseRuntime(packageId, false, reason);
            return result(result, BuildStepResult.Outcome.FAILED, reason,
                    workPackage, job, false);
        }
        refreshLease(task, workPackage);
        return result(result, BuildStepResult.Outcome.FAILED_SKIPPED, result.reason(),
                workPackage, job, false);
    }

    /**
     * Drives every cell of one claimed package until it completes, blocks or
     * fails. It never revives a blocked claim; callers must claim again.
     */
    public BuildStepResult runPackage(
            String packageId, String citizenId, BuildStepOptions options) {
        WorkPackage workPackage = requirePackage(packageId);
        BuildStepResult last = null;
        int guard = workPackage.operations().size() * 2 + 8;
        for (int index = 0; index < guard; index++) {
            ClaimToken token = claims.claimOf(packageId);
            if (token == null || !token.citizenId().equals(citizenId)) {
                break;
            }
            last = step(packageId, citizenId, options);
            if (last.outcome().terminalForPackage()
                    || last.outcome() == BuildStepResult.Outcome.BLOCKED
                    || last.outcome() == BuildStepResult.Outcome.FAILED) {
                return last;
            }
            if (last.outcome() == BuildStepResult.Outcome.OPERATION_SUCCESS
                    || last.outcome() == BuildStepResult.Outcome.FAILED_SKIPPED) {
                continue;
            }
            return last;
        }
        if (last == null) {
            throw new IllegalStateException("package did not execute a cell: " + packageId);
        }
        return last;
    }

    private ClaimToken refreshLease(TaskRecord task, WorkPackage workPackage) {
        task.setWorkPackageCursor(workPackage.workPackageCursor());
        claims.syncRevision(task.taskId(), task.taskRevision());
        ClaimToken token = claims.claimOf(task.taskId());
        if (token == null) {
            throw new BuildRejectedException(BuildRejectedException.Reason.NOT_CLAIMED,
                    "no active lease for " + task.taskId());
        }
        workPackage.applyClaimToken(token);
        stock.registerLease(token);
        return token;
    }

    private void recordDemand(
            WorkPackage workPackage,
            ConstructionJob job,
            BlockOperation operation,
            String reason) {
        if (operation.requiredItemId() == null) {
            return;
        }
        DemandKey key = new DemandKey(job.townId(), operation.requiredItemId(),
                job.buildingId(), workPackage.priority());
        int missing = Math.max(1, operation.count()
                - stock.available(operation.requiredItemId()));
        demands.setConsumerDemand(key, workPackage.packageId(), missing);
        demandByTask.put(workPackage.packageId(), key);
    }

    private void releaseRuntime(String packageId, boolean keepDemand, String reason) {
        WorkPackage workPackage = packages.get(packageId);
        if (workPackage != null) {
            for (TargetKey target : workPackage.targetKeys()) {
                buildTargets.release(target, packageId);
            }
        }
        targetLocks.releaseAll(packageId);
        reservations.releaseAll(packageId);

        Set<String> accessRefs = packageAccessRefs.remove(packageId);
        if (accessRefs != null) {
            for (String accessId : accessRefs) {
                accessManager.release(accessId, packageId);
                TemporaryAccess access = accessManager.access(accessId);
                if (access != null && access.state() == TemporaryAccess.State.DISMANTLING) {
                    accessManager.dismantleAll(accessId);
                }
            }
        }
        router.owners().releaseTask(packageId, reason);
        stock.revokeLease(packageId, reason);
        if (!keepDemand) {
            DemandKey demand = demandByTask.remove(packageId);
            if (demand != null) {
                demands.setConsumerDemand(demand, packageId, 0);
            }
        }
        executor.discardPackage(packageId);
    }

    private BuildStepResult result(
            BlockOperationExecutor.Result execution,
            BuildStepResult.Outcome outcome,
            String reason,
            WorkPackage workPackage,
            ConstructionJob job,
            boolean alreadySatisfied) {
        return new BuildStepResult(outcome, workPackage.packageId(),
                workPackage.operations().isEmpty() ? ""
                        : workPackage.operations().get(Math.min(
                                workPackage.workPackageCursor(),
                                workPackage.operations().size() - 1)).operationId(),
                reason, execution.phases(), execution.navigationIntent(),
                alreadySatisfied, workPackage.workPackageCursor(),
                workPackage.isComplete(), job.status() == ConstructionJob.Status.COMPLETE,
                execution.accessId(), execution.accessDisplay());
    }

    private ConstructionJob requireJob(String jobId) {
        ConstructionJob job = jobs.get(jobId);
        if (job == null) {
            throw new BuildRejectedException(BuildRejectedException.Reason.UNKNOWN_JOB, jobId);
        }
        return job;
    }

    private WorkPackage requirePackage(String packageId) {
        WorkPackage workPackage = packages.get(packageId);
        if (workPackage == null) {
            throw new BuildRejectedException(BuildRejectedException.Reason.UNKNOWN_PACKAGE,
                    packageId);
        }
        return workPackage;
    }

    private TaskRecord requireTask(String packageId) {
        TaskRecord task = tasks.get(packageId);
        if (task == null) {
            throw new BuildRejectedException(BuildRejectedException.Reason.UNKNOWN_PACKAGE,
                    "no task for package " + packageId);
        }
        return task;
    }
}
