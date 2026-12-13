package com.civitas.ai.core;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The only supported entry point for task lifecycle changes.
 *
 * <p>It enforces the frozen transition table, requires verification evidence
 * for SUCCESS, invalidates old revisions, and releases the executor whenever a
 * task enters OPEN, BLOCKED, or a terminal state.</p>
 */
public final class TaskStateMachine {
    private static final Map<TaskStatus, Set<TaskStatus>> ALLOWED = buildAllowed();

    private final ClaimTable claims;
    private final FakeClock clock;

    public TaskStateMachine(ClaimTable claims, FakeClock clock) {
        this.claims = Objects.requireNonNull(claims, "claims");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public record TransitionResult(
            TaskStatus from,
            TaskStatus to,
            String reason,
            String evidence,
            ClaimToken releasedToken) {
    }

    public static Set<TaskStatus> allowedTargets(TaskStatus from) {
        Objects.requireNonNull(from, "from");
        return Collections.unmodifiableSet(ALLOWED.get(from));
    }

    public static boolean isAllowed(TaskStatus from, TaskStatus to) {
        return from != null && to != null && ALLOWED.get(from).contains(to);
    }

    /** Claims a task and moves it to CLAIMED as one logical operation. */
    public ClaimToken claim(TaskRecord task, String citizenId, long leaseTicks) {
        Objects.requireNonNull(task, "task");
        ClaimToken provisional = claims.claim(task, citizenId, clock.now(), leaseTicks,
                task.ownerSystem());
        try {
            transition(task, TaskStatus.CLAIMED, "claimed by " + citizenId);
        } catch (RuntimeException failure) {
            claims.release(task.taskId(), provisional.citizenId(), provisional.claimEpoch(),
                    "claim transition rollback");
            throw failure;
        }
        return Objects.requireNonNull(claims.claimOf(task.taskId()), "claim disappeared");
    }

    public ClaimToken renewLease(ClaimToken token, long leaseTicks) {
        return claims.renew(token, leaseTicks);
    }

    public ClaimTable.TokenValidation checkLease(ClaimToken token) {
        return claims.validate(token);
    }

    /**
     * Expires a lease and releases its citizen exactly once. The task returns to
     * OPEN; dependency/planner layers may immediately transition it to BLOCKED
     * if the cause is still present.
     */
    public boolean expireLease(TaskRecord task) {
        Objects.requireNonNull(task, "task");
        ClaimToken token = claims.claimOf(task.taskId());
        if (token == null) {
            return false;
        }
        if (clock.now() < token.leaseExpireTick()) {
            return false;
        }
        transition(task, TaskStatus.OPEN, "lease expired");
        return true;
    }

    /** Releases the old epoch and grants a fresh claim to a new citizen. */
    public ClaimToken reassign(TaskRecord task, String newCitizenId, long leaseTicks) {
        Objects.requireNonNull(task, "task");
        if (claims.claimOf(task.taskId()) == null) {
            throw new ClaimRejectedException(ClaimRejectedException.Reason.NOT_CLAIM_HOLDER,
                    task.taskId(), "task has no lease to reassign");
        }
        transition(task, TaskStatus.OPEN, "reassigned to " + newCitizenId);
        return claim(task, newCitizenId, leaseTicks);
    }

    /**
     * Applies a lifecycle transition.
     *
     * @param evidence non-blank verification evidence is mandatory for SUCCESS
     */
    public TransitionResult transition(TaskRecord task, TaskStatus to,
                                       String reason, String evidence) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(to, "to");
        TaskStatus from = task.status();
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("every transition needs an explanatory reason");
        }
        if (from.isTerminal()) {
            throw new IllegalTransitionException(from, to, "terminal state cannot be revived");
        }
        if (!isAllowed(from, to)) {
            throw new IllegalTransitionException(from, to, "not present in frozen transition table");
        }
        if (to == TaskStatus.SUCCESS && (evidence == null || evidence.isBlank())) {
            throw new IllegalTransitionException(from, to,
                    "SUCCESS requires result verification evidence");
        }

        ClaimToken claim = claims.claimOf(task.taskId());
        if (to.holdsClaim()) {
            if (claim == null || task.assigneeId() == null) {
                throw new IllegalTransitionException(from, to,
                        "target state requires an active lease");
            }
            ClaimTable.TokenValidation validation = claims.validate(claim);
            if (!validation.valid()) {
                throw new StaleTokenException(validation.code(), validation.detail());
            }
        }

        ClaimToken released = null;
        if (to.mustReleaseExecutor()) {
            if (claim != null) {
                released = claim;
                claims.releaseForTask(task.taskId(), reason);
            }
            task.clearClaimMetadata();
            task.clearOperation();
            if (to == TaskStatus.BLOCKED || to.isTerminal()) {
                task.clearReservations();
            }
        } else if (to == TaskStatus.SUSPENDED) {
            // The lease survives a suspension, but box reservations, space
            // locks, and the in-flight operation identifier do not.
            task.clearReservations();
            task.clearOperation();
        }

        if (to == TaskStatus.BLOCKED) {
            task.setBlockedReason(reason);
        } else if (to == TaskStatus.OPEN || to == TaskStatus.RUNNING || to == TaskStatus.WAITING) {
            task.setBlockedReason(null);
        }
        if (to == TaskStatus.FAILED) {
            task.recordFailure(reason);
        }
        if (to == TaskStatus.SUCCESS) {
            task.recordVerificationEvidence(evidence);
        }
        task.applyStatus(to, clock.now(), reason);

        // Any lifecycle move invalidates callbacks from the previous context.
        long revision = task.bumpRevision();
        if (to.holdsClaim()) {
            claims.syncRevision(task.taskId(), revision);
        }
        return new TransitionResult(from, to, reason, evidence, released);
    }

    public TransitionResult transition(TaskRecord task, TaskStatus to, String reason) {
        return transition(task, to, reason, null);
    }

    public TransitionResult block(TaskRecord task, String reason) {
        return transition(task, TaskStatus.BLOCKED, reason);
    }

    public TransitionResult succeed(TaskRecord task, String evidence) {
        return transition(task, TaskStatus.SUCCESS, "verified completion", evidence);
    }

    public TransitionResult fail(TaskRecord task, String reason) {
        return transition(task, TaskStatus.FAILED, reason);
    }

    public TransitionResult cancel(TaskRecord task, String reason) {
        return transition(task, TaskStatus.CANCELLED, reason);
    }

    public TransitionResult open(TaskRecord task, String reason) {
        return transition(task, TaskStatus.OPEN, reason);
    }

    private static Map<TaskStatus, Set<TaskStatus>> buildAllowed() {
        Map<TaskStatus, Set<TaskStatus>> map = new EnumMap<>(TaskStatus.class);
        map.put(TaskStatus.OPEN, EnumSet.of(TaskStatus.CLAIMED, TaskStatus.BLOCKED,
                TaskStatus.SUCCESS, TaskStatus.CANCELLED, TaskStatus.FAILED));
        map.put(TaskStatus.CLAIMED, EnumSet.of(TaskStatus.RUNNING, TaskStatus.OPEN,
                TaskStatus.BLOCKED, TaskStatus.SUSPENDED, TaskStatus.SUCCESS,
                TaskStatus.FAILED, TaskStatus.CANCELLED));
        map.put(TaskStatus.RUNNING, EnumSet.of(TaskStatus.WAITING, TaskStatus.BLOCKED,
                TaskStatus.SUSPENDED, TaskStatus.OPEN, TaskStatus.SUCCESS,
                TaskStatus.FAILED, TaskStatus.CANCELLED));
        map.put(TaskStatus.WAITING, EnumSet.of(TaskStatus.RUNNING, TaskStatus.BLOCKED,
                TaskStatus.SUSPENDED, TaskStatus.OPEN, TaskStatus.SUCCESS,
                TaskStatus.FAILED, TaskStatus.CANCELLED));
        map.put(TaskStatus.BLOCKED, EnumSet.of(TaskStatus.OPEN, TaskStatus.SUCCESS,
                TaskStatus.FAILED, TaskStatus.CANCELLED));
        map.put(TaskStatus.SUSPENDED, EnumSet.of(TaskStatus.RUNNING, TaskStatus.WAITING,
                TaskStatus.BLOCKED, TaskStatus.OPEN, TaskStatus.SUCCESS,
                TaskStatus.FAILED, TaskStatus.CANCELLED));
        map.put(TaskStatus.SUCCESS, EnumSet.noneOf(TaskStatus.class));
        map.put(TaskStatus.FAILED, EnumSet.noneOf(TaskStatus.class));
        map.put(TaskStatus.CANCELLED, EnumSet.noneOf(TaskStatus.class));
        return map;
    }
}
