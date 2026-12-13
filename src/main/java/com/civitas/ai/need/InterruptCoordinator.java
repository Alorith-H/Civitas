package com.civitas.ai.need;

import com.civitas.ai.core.ClaimTable;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.ItemInventory;
import com.civitas.ai.core.TaskRecord;
import com.civitas.ai.core.TaskStateMachine;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.supply.ControlRouter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Coordinates need-driven suspension of a production task with the frozen
 * {@link TaskStateMachine}.
 *
 * <p>Only NEW ownership may use this pipeline. In the default LEGACY mode every
 * request is refused before any reservation, lease, or navigation change. A
 * higher-priority need moves RUNNING/WAITING to SUSPENDED, stops the old
 * navigation intent, releases box and spatial reservations, and leaves the
 * backpack untouched. Suspended leases expire through a safe handover to
 * BLOCKED, which releases the executor.</p>
 */
public final class InterruptCoordinator {
    public enum Outcome {
        STARTED,
        NO_NEED,
        REFUSED_LEGACY,
        REFUSED_STALE,
        REFUSED_STATE,
        REFUSED_PRIORITY,
        REFUSED_DUPLICATE,
        REFUSED_DEPTH,
        BLOCKED_NO_FOOD
    }

    public record InterruptResult(
            Outcome outcome,
            String reason,
            ActivityFrame frame,
            ClaimToken suspendedToken,
            int releasedBoxReservations,
            int releasedSpatialLocks,
            Map<String, Integer> retainedBackpack) {

        public InterruptResult {
            Objects.requireNonNull(outcome, "outcome");
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("reason must not be blank");
            }
            Objects.requireNonNull(retainedBackpack, "retainedBackpack");
            retainedBackpack = Map.copyOf(retainedBackpack);
        }

        public boolean started() {
            return outcome == Outcome.STARTED;
        }
    }

    public record SupplyWait(String taskId, String citizenId, String itemId, String sourceId,
                             long sinceTick, String reason) {
        public SupplyWait {
            if (taskId == null || taskId.isBlank()) {
                throw new IllegalArgumentException("taskId must not be blank");
            }
            if (itemId == null || itemId.isBlank()) {
                throw new IllegalArgumentException("itemId must not be blank");
            }
            if (sourceId == null || sourceId.isBlank()) {
                throw new IllegalArgumentException("sourceId must not be blank");
            }
            if (sinceTick < 0L) {
                throw new IllegalArgumentException("sinceTick must not be negative");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("reason must not be blank");
            }
        }
    }

    public enum RestoreOutcome {
        RESTORED,
        FAILED_HANDED_OVER,
        WAITING_FOR_HIGHER_NEED,
        NOT_SUSPENDED
    }

    public record RestoreResult(RestoreOutcome outcome, String reason, ClaimToken token,
                                TaskStatus status) {
        public RestoreResult {
            Objects.requireNonNull(outcome, "outcome");
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("reason must not be blank");
            }
            Objects.requireNonNull(status, "status");
        }

        public boolean restored() {
            return outcome == RestoreOutcome.RESTORED;
        }
    }

    public record HandoverResult(String taskId, String frameId, String reason,
                                 TaskStatus status, int releasedBoxReservations,
                                 int releasedSpatialLocks) {
        public HandoverResult {
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(status, "status");
        }
    }

    private record SuspendedLease(TaskRecord task, ClaimToken token, ActivityFrame frame,
                                  long deadlineTick) {
    }

    private final FakeClock clock;
    private final ClaimTable claims;
    private final TaskStateMachine stateMachine;
    private final ControlRouter router;
    private final ActivityStack stack;
    private final NeedEvaluator evaluator;
    private final InterruptPorts ports;
    private final Map<String, SuspendedLease> suspended = new LinkedHashMap<>();
    private final List<SupplyWait> supplyWaits = new ArrayList<>();

    public InterruptCoordinator(FakeClock clock, ClaimTable claims,
                                TaskStateMachine stateMachine, ControlRouter router,
                                ActivityStack stack, NeedEvaluator evaluator,
                                InterruptPorts ports) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.stateMachine = Objects.requireNonNull(stateMachine, "stateMachine");
        this.router = Objects.requireNonNull(router, "router");
        this.stack = Objects.requireNonNull(stack, "stack");
        this.evaluator = Objects.requireNonNull(evaluator, "evaluator");
        this.ports = Objects.requireNonNull(ports, "ports");
    }

    public ActivityStack stack() {
        return stack;
    }

    public List<SupplyWait> supplyWaits() {
        return List.copyOf(supplyWaits);
    }

    public int suspendedLeaseCount() {
        return suspended.size();
    }

    public void clearSupplyWait(String taskId) {
        if (taskId != null) {
            supplyWaits.removeIf(wait -> wait.taskId().equals(taskId));
        }
    }

    /**
     * Evaluates the current signals and interrupts only when the evaluator
     * proposes a need. This is the normal entry point; direct
     * {@link #interrupt(TaskRecord, ClaimToken, NeedKind, ItemInventory)}
     * remains available for explicit tests and weather/danger sources.
     */
    public InterruptResult evaluateAndInterrupt(TaskRecord task, ClaimToken token,
                                                NeedSignals signals, ItemInventory backpack) {
        NeedDecision decision = evaluator.evaluate(signals);
        if (!decision.hasNeed()) {
            Map<String, Integer> retained = backpack == null ? Map.of() : backpack.snapshot();
            return refused(Outcome.NO_NEED, decision.reason(), retained);
        }
        if (decision.taskDependencies().isEmpty()) {
            return interrupt(task, token, decision.need(), backpack);
        }
        InterruptResult result = interrupt(task, token, decision.need(), backpack);
        return new InterruptResult(result.outcome(),
                result.reason() + " [task dependencies: "
                        + String.join(",", decision.taskDependencies()) + "]",
                result.frame(), result.suspendedToken(), result.releasedBoxReservations(),
                result.releasedSpatialLocks(), result.retainedBackpack());
    }

    public InterruptResult interrupt(TaskRecord task, ClaimToken token, NeedKind need) {
        return interrupt(task, token, need, null);
    }

    public InterruptResult interrupt(TaskRecord task, ClaimToken token, NeedKind need,
                                     ItemInventory backpack) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(need, "need");
        Map<String, Integer> retained = backpack == null ? Map.of() : backpack.snapshot();

        ControlMode mode = router.effectiveMode(task.townId(), task.assigneeId(),
                task.targetKey());
        if (mode != ControlMode.NEW) {
            return refused(Outcome.REFUSED_LEGACY,
                    "NEW need pipeline is disabled; effective mode is " + mode, retained);
        }
        if (token == null) {
            return refused(Outcome.REFUSED_STALE, "lease token is missing", retained);
        }
        ClaimTable.TokenValidation leaseValidation = stateMachine.checkLease(token);
        if (!leaseValidation.valid()) {
            return refused(Outcome.REFUSED_STALE,
                    "lease token is not current: " + leaseValidation.code() + ": "
                            + leaseValidation.detail(), retained);
        }
        if (need == NeedKind.WORK) {
            return refused(Outcome.REFUSED_STATE,
                    "WORK is already the active production context", retained);
        }
        // Stack checks deliberately run before the task-state check so that a
        // duplicate/lower-priority request is reported as such even while the
        // production task is already SUSPENDED.
        if (stack.containsNeed(need)) {
            return refused(Outcome.REFUSED_DUPLICATE,
                    "need " + need.name().toLowerCase()
                            + " is already on the activity stack", retained);
        }
        if (stack.depth() >= stack.maxDepth()) {
            return refused(Outcome.REFUSED_DEPTH,
                    "activity stack depth limit " + stack.maxDepth() + " reached", retained);
        }
        NeedPriority currentPriority = stack.topPriority().orElse(NeedPriority.WORK);
        if (!need.priority().outranks(currentPriority)) {
            return refused(Outcome.REFUSED_PRIORITY,
                    need.name().toLowerCase() + " (" + need.priority().label()
                            + ") cannot interrupt " + currentPriority.label(), retained);
        }
        if (need == NeedKind.EAT && ports.food().availableMeals() <= 0) {
            registerSupplyWait(task, "EAT requires real " + ports.food().itemId()
                    + " in " + ports.food().sourceId());
            return refused(Outcome.BLOCKED_NO_FOOD,
                    "EAT blocked: no real " + ports.food().itemId() + " in "
                            + ports.food().sourceId() + "; waiting for supply", retained);
        }
        if (task.status() == TaskStatus.SUSPENDED) {
            return stackAuxiliaryOnSuspended(task, need, retained);
        }
        if (task.status() != TaskStatus.RUNNING && task.status() != TaskStatus.WAITING) {
            return refused(Outcome.REFUSED_STATE,
                    "only RUNNING or WAITING can be suspended, current status is "
                            + task.status(), retained);
        }

        ActivityStack.PushStatus preview = stack.preview(need);
        if (preview != ActivityStack.PushStatus.ACCEPTED) {
            return refused(fromPush(preview), pushReason(preview, need), retained);
        }

        TaskStatus resumeStatus = task.status();
        int releasedBoxes = ports.boxReservations().releaseForTask(task.taskId());
        int releasedSpatial = ports.spatialLocks().releaseAll(task.taskId());
        ports.navigation().stop(task.taskId());

        TaskStateMachine.TransitionResult transition = stateMachine.transition(task,
                TaskStatus.SUSPENDED,
                need.name().toLowerCase() + " interrupt: " + currentPriority.label()
                        + " -> " + need.priority().label());
        if (transition.releasedToken() != null) {
            throw new IllegalStateException("SUSPENDED transition must retain the limited lease");
        }
        ClaimToken suspendedToken = claims.claimOf(task.taskId());
        if (suspendedToken == null) {
            throw new IllegalStateException("SUSPENDED task lost its limited lease");
        }

        ActivityStack.PushResult workPush = stack.pushWork(task.taskId(), task.targetKey(),
                suspendedToken.taskRevision(), suspendedToken.claimEpoch(),
                suspendedToken.leaseExpireTick(), resumeStatus, clock.now(), retained);
        if (!workPush.accepted()) {
            stateMachine.transition(task, resumeStatus,
                    "interrupt push rejected; rolling back to " + resumeStatus);
            return refused(fromPush(workPush.status()), workPush.reason(), retained);
        }
        ActivityStack.PushResult needPush = stack.pushNeed(need, task.taskId(),
                task.targetKey(), clock.now());
        if (!needPush.accepted()) {
            stack.removeFrame(workPush.frame().frameId());
            stateMachine.transition(task, resumeStatus,
                    "need frame rejected; rolling back to " + resumeStatus);
            return refused(fromPush(needPush.status()), needPush.reason(), retained);
        }

        ActivityFrame productionFrame = workPush.frame();
        ActivityFrame frame = needPush.frame();
        if (need == NeedKind.EAT && !ports.food().consumeMeal()) {
            registerSupplyWait(task, "EAT meal disappeared before consumption");
            HandoverResult handover = handover(new SuspendedLease(task, suspendedToken,
                    productionFrame, productionFrame.suspensionExpireTick()),
                    "EAT could not consume real food");
            return new InterruptResult(Outcome.BLOCKED_NO_FOOD,
                    "EAT blocked at consumption time; production handed over safely",
                    frame, suspendedToken, handover.releasedBoxReservations(),
                    handover.releasedSpatialLocks(), retained);
        }

        clearSupplyWait(task.taskId());
        SuspendedLease lease = new SuspendedLease(task, suspendedToken, productionFrame,
                productionFrame.suspensionExpireTick());
        suspended.put(task.taskId(), lease);
        return new InterruptResult(Outcome.STARTED,
                "suspended " + task.taskId() + " for " + need.name().toLowerCase(),
                frame, suspendedToken, releasedBoxes, releasedSpatial, retained);
    }

    /**
     * A need stacked above an already-suspended production task. No new lease
     * or task transition is created; this is the WORK -> EAT -> DANGER shape.
     */
    private InterruptResult stackAuxiliaryOnSuspended(TaskRecord task, NeedKind need,
                                                      Map<String, Integer> retained) {
        if (!suspended.containsKey(task.taskId())) {
            return refused(Outcome.REFUSED_STATE,
                    "task is SUSPENDED but this coordinator owns no recovery context",
                    retained);
        }
        ActivityStack.PushResult push = stack.pushNeed(need, task.taskId(),
                task.targetKey(), clock.now());
        if (!push.accepted()) {
            return refused(fromPush(push.status()), push.reason(), retained);
        }
        if (need == NeedKind.EAT && !ports.food().consumeMeal()) {
            stack.removeFrame(push.frame().frameId());
            registerSupplyWait(task, "EAT meal disappeared before consumption");
            return refused(Outcome.BLOCKED_NO_FOOD,
                    "EAT blocked at consumption time; production stays suspended", retained);
        }
        clearSupplyWait(task.taskId());
        return new InterruptResult(Outcome.STARTED,
                "stacked " + need.name().toLowerCase() + " above suspended "
                        + task.taskId(), push.frame(), claims.claimOf(task.taskId()),
                0, 0, retained);
    }

    /**
     * Removes a completed auxiliary need from the top of the stack. The
     * production task stays SUSPENDED until {@link #restore(TaskRecord, RestoreCheck)}.
     */
    public boolean finishNeed(NeedKind need) {
        Objects.requireNonNull(need, "need");
        if (need == NeedKind.WORK) {
            throw new IllegalArgumentException("finishNeed only accepts auxiliary needs");
        }
        Optional<ActivityFrame> top = stack.peek();
        if (top.isEmpty() || top.get().need() != need || top.get().productionFrame()) {
            return false;
        }
        return stack.removeFrame(top.get().frameId());
    }

    /**
     * Re-validates a suspended production context before resuming. Any failed
     * check performs a safe handover to BLOCKED instead of blindly restoring
     * the old path. If a higher-priority need is still on top, restoration
     * waits without changing the task.
     */
    public RestoreResult restore(TaskRecord task, RestoreCheck check) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(check, "check");
        SuspendedLease lease = suspended.get(task.taskId());
        if (lease == null) {
            return new RestoreResult(RestoreOutcome.NOT_SUSPENDED,
                    "task has no suspended production context", claims.claimOf(task.taskId()),
                    task.status());
        }
        if (task.status() != TaskStatus.SUSPENDED) {
            removeBookkeeping(lease);
            return new RestoreResult(RestoreOutcome.NOT_SUSPENDED,
                    "task is no longer SUSPENDED (status " + task.status() + ")",
                    claims.claimOf(task.taskId()), task.status());
        }
        Optional<ActivityFrame> top = stack.peek();
        if (top.isPresent() && !top.get().frameId().equals(lease.frame().frameId())) {
            return new RestoreResult(RestoreOutcome.WAITING_FOR_HIGHER_NEED,
                    "higher-priority activity " + top.get().need().name().toLowerCase()
                            + " must finish first", claims.claimOf(task.taskId()),
                    task.status());
        }

        List<String> failures = new ArrayList<>();
        ClaimTable.TokenValidation validation = claims.validate(lease.token());
        if (!validation.valid()) {
            failures.add("lease " + validation.code() + " (" + validation.detail() + ")");
        }
        if (!check.needStillActive()) {
            failures.add("need is no longer active");
        }
        if (!check.inventoryAvailable()) {
            failures.add("inventory no longer satisfies the task");
        }
        if (!check.stanceValid()) {
            failures.add("standing point is no longer valid");
        }
        if (!check.targetStillValid()) {
            failures.add("target is no longer valid");
        }
        if (task.taskRevision() != lease.frame().taskRevision()) {
            failures.add("task revision changed from " + lease.frame().taskRevision()
                    + " to " + task.taskRevision());
        }
        if (!Objects.equals(task.targetKey(), lease.frame().targetKey())) {
            failures.add("target changed from " + lease.frame().targetKey()
                    + " to " + task.targetKey());
        }

        if (!failures.isEmpty()) {
            String reason = "restore validation failed: " + String.join("; ", failures);
            HandoverResult handover = handover(lease, reason);
            return new RestoreResult(RestoreOutcome.FAILED_HANDED_OVER, reason,
                    claims.claimOf(task.taskId()), handover.status());
        }

        TaskStatus resume = lease.frame().resumeStatus();
        stateMachine.transition(task, resume, "restore re-validated need/task/target/inventory/stance");
        ClaimToken resumedToken = claims.claimOf(task.taskId());
        removeBookkeeping(lease);
        return new RestoreResult(RestoreOutcome.RESTORED,
                "resumed " + task.taskId() + " as " + resume, resumedToken, task.status());
    }

    /** Expires every suspended lease whose bounded window elapsed. */
    public List<HandoverResult> expireSuspensions() {
        long now = clock.now();
        List<HandoverResult> results = new ArrayList<>();
        for (SuspendedLease lease : List.copyOf(suspended.values())) {
            if (now >= lease.deadlineTick()) {
                results.add(handover(lease, "suspended lease expired at tick "
                        + lease.deadlineTick() + "; safe handover"));
            }
        }
        return List.copyOf(results);
    }

    private HandoverResult handover(SuspendedLease lease, String reason) {
        String taskId = lease.task().taskId();
        ports.navigation().stop(taskId);
        int boxes = ports.boxReservations().releaseForTask(taskId);
        int spatial = ports.spatialLocks().releaseAll(taskId);
        TaskStatus status = lease.task().status();
        if (status == TaskStatus.SUSPENDED) {
            stateMachine.transition(lease.task(), TaskStatus.BLOCKED, reason);
            status = lease.task().status();
        }
        removeBookkeeping(lease);
        return new HandoverResult(taskId, lease.frame().frameId(), reason, status, boxes, spatial);
    }

    private void removeBookkeeping(SuspendedLease lease) {
        stack.removeFrame(lease.frame().frameId());
        suspended.remove(lease.task().taskId());
    }

    private void registerSupplyWait(TaskRecord task, String reason) {
        for (SupplyWait wait : supplyWaits) {
            if (wait.taskId().equals(task.taskId())
                    && wait.itemId().equals(ports.food().itemId())) {
                return;
            }
        }
        supplyWaits.add(new SupplyWait(task.taskId(), task.assigneeId(),
                ports.food().itemId(), ports.food().sourceId(), clock.now(), reason));
    }

    private static Outcome fromPush(ActivityStack.PushStatus status) {
        return switch (status) {
            case REJECTED_DUPLICATE -> Outcome.REFUSED_DUPLICATE;
            case REJECTED_DEPTH -> Outcome.REFUSED_DEPTH;
            case REJECTED_PRIORITY -> Outcome.REFUSED_PRIORITY;
            case ACCEPTED -> Outcome.STARTED;
        };
    }

    private static String pushReason(ActivityStack.PushStatus status, NeedKind need) {
        return switch (status) {
            case REJECTED_DUPLICATE -> "need " + need.name().toLowerCase()
                    + " is already on the activity stack";
            case REJECTED_DEPTH -> "activity stack depth limit reached";
            case REJECTED_PRIORITY -> "need priority does not outrank the current activity";
            case ACCEPTED -> "accepted";
        };
    }

    private static InterruptResult refused(Outcome outcome, String reason,
                                           Map<String, Integer> retained) {
        return new InterruptResult(outcome, reason, null, null, 0, 0, retained);
    }
}
