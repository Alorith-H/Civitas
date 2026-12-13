package com.civitas.ai.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Atomic in-memory claim table with the three frozen indexes:
 * {@code byTask}, {@code byCitizen}, and {@code byTargetKey}.
 *
 * <p>The table enforces one production lease per citizen and one claimant per
 * task. It intentionally only manages the lease and its indexes; lifecycle
 * transitions belong to {@link TaskStateMachine}, which is the supported
 * public entry point.</p>
 */
public final class ClaimTable {
    public enum TokenCode {
        VALID,
        STALE_TOKEN,
        LEASE_EXPIRED,
        NOT_CLAIMED
    }

    public record TokenValidation(TokenCode code, String detail) {
        public TokenValidation {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(detail, "detail");
        }

        public boolean valid() {
            return code == TokenCode.VALID;
        }
    }

    private static final class Claim {
        private final TaskRecord task;
        private final String citizenId;
        private final long claimEpoch;
        private final ControlMode ownerSystem;
        private final String type;
        private final TargetKey targetKey;
        private final int priority;
        private final long createdTick;
        private long taskRevision;
        private long leaseExpireTick;
        private long updatedTick;

        private Claim(TaskRecord task, String citizenId, long claimEpoch,
                      long taskRevision, long leaseExpireTick, ControlMode ownerSystem,
                      long createdTick) {
            this.task = task;
            this.citizenId = citizenId;
            this.claimEpoch = claimEpoch;
            this.taskRevision = taskRevision;
            this.leaseExpireTick = leaseExpireTick;
            this.ownerSystem = ownerSystem;
            this.type = task.type();
            this.targetKey = task.targetKey();
            this.priority = task.priority();
            this.createdTick = createdTick;
            this.updatedTick = createdTick;
        }

        private ClaimToken token() {
            return new ClaimToken(task.taskId(), citizenId, claimEpoch,
                    taskRevision, leaseExpireTick, ownerSystem);
        }
    }

    private final FakeClock clock;
    private final Map<String, Claim> byTask = new LinkedHashMap<>();
    private final Map<String, Claim> byCitizen = new LinkedHashMap<>();
    private final Map<TargetKey, Claim> byTargetKey = new LinkedHashMap<>();
    private final List<String> consistencyIssues = new ArrayList<>();

    public ClaimTable(FakeClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Grants a lease. The caller must immediately transition the task to
     * {@code CLAIMED} through {@link TaskStateMachine#claim(TaskRecord, String, long)}.
     */
    public ClaimToken claim(TaskRecord task, String citizenId, long nowTick,
                            long leaseTicks, ControlMode ownerSystem) {
        Objects.requireNonNull(task, "task");
        requireText(citizenId, "citizenId");
        Objects.requireNonNull(ownerSystem, "ownerSystem");
        if (nowTick < 0L) {
            throw new IllegalArgumentException("nowTick must not be negative");
        }
        if (leaseTicks <= 0L) {
            throw new ClaimRejectedException(ClaimRejectedException.Reason.INVALID_LEASE,
                    task.taskId(), "leaseTicks must be positive");
        }
        if (!ownerSystem.canClaim()) {
            throw new ClaimRejectedException(ClaimRejectedException.Reason.SHADOW_MODE,
                    task.taskId(), "SHADOW mode cannot claim or reserve");
        }
        if (task.status() != TaskStatus.OPEN) {
            throw new ClaimRejectedException(ClaimRejectedException.Reason.NOT_OPEN,
                    task.taskId(), "status is " + task.status());
        }
        Claim existingTask = byTask.get(task.taskId());
        if (existingTask != null || task.hasAssignee()) {
            throw new ClaimRejectedException(ClaimRejectedException.Reason.TASK_ALREADY_CLAIMED,
                    task.taskId(), "task already has a claimant");
        }
        Claim existingCitizen = byCitizen.get(citizenId);
        if (existingCitizen != null) {
            throw new ClaimRejectedException(ClaimRejectedException.Reason.CITIZEN_BUSY,
                    task.taskId(), "citizen already holds task " + existingCitizen.task.taskId());
        }
        TargetKey targetKey = task.targetKey();
        if (targetKey != null) {
            Claim targetHolder = byTargetKey.get(targetKey);
            if (targetHolder != null) {
                throw new ClaimRejectedException(ClaimRejectedException.Reason.TARGET_LOCKED,
                        task.taskId(), "target locked by task " + targetHolder.task.taskId());
            }
        }

        long leaseExpireTick = safeAdd(nowTick, leaseTicks);
        task.setOwnerSystem(ownerSystem);
        task.incrementClaimEpoch();
        task.setAssigneeForClaim(citizenId);
        task.setLeaseExpireTick(leaseExpireTick);

        Claim claim = new Claim(task, citizenId, task.claimEpoch(), task.taskRevision(),
                leaseExpireTick, ownerSystem, nowTick);
        byTask.put(task.taskId(), claim);
        byCitizen.put(citizenId, claim);
        if (targetKey != null) {
            byTargetKey.put(targetKey, claim);
        }
        return claim.token();
    }

    public ClaimToken claim(TaskRecord task, String citizenId, long leaseTicks) {
        return claim(task, citizenId, clock.now(), leaseTicks, task.ownerSystem());
    }

    public boolean isTaskClaimed(String taskId) {
        return byTask.containsKey(taskId);
    }

    public boolean isCitizenBusy(String citizenId) {
        return byCitizen.containsKey(citizenId);
    }

    public boolean isTargetLocked(TargetKey targetKey) {
        return targetKey != null && byTargetKey.containsKey(targetKey);
    }

    public ClaimToken claimOf(String taskId) {
        Claim claim = byTask.get(taskId);
        return claim == null ? null : claim.token();
    }

    public ClaimToken claimOfCitizen(String citizenId) {
        Claim claim = byCitizen.get(citizenId);
        return claim == null ? null : claim.token();
    }

    public List<ClaimToken> snapshot() {
        List<ClaimToken> result = new ArrayList<>(byTask.size());
        for (Claim claim : byTask.values()) {
            result.add(claim.token());
        }
        return List.copyOf(result);
    }

    public List<String> consistencyIssues() {
        return List.copyOf(consistencyIssues);
    }

    public TokenValidation validate(ClaimToken token) {
        return validateAt(token, clock.now());
    }

    public TokenValidation validateAt(ClaimToken token, long nowTick) {
        if (token == null) {
            return new TokenValidation(TokenCode.NOT_CLAIMED, "token is null");
        }
        Claim claim = byTask.get(token.taskId());
        if (claim == null || claim.task.assigneeId() == null) {
            return new TokenValidation(TokenCode.NOT_CLAIMED, "task has no active claim");
        }
        if (!claim.citizenId.equals(token.citizenId())) {
            return new TokenValidation(TokenCode.STALE_TOKEN, "citizen does not match current holder");
        }
        if (claim.claimEpoch != token.claimEpoch()) {
            return new TokenValidation(TokenCode.STALE_TOKEN,
                    "claimEpoch " + token.claimEpoch() + " is not current " + claim.claimEpoch);
        }
        if (claim.taskRevision != token.taskRevision()
                || claim.task.taskRevision() != token.taskRevision()) {
            return new TokenValidation(TokenCode.STALE_TOKEN,
                    "taskRevision " + token.taskRevision() + " is not current "
                            + claim.task.taskRevision());
        }
        if (claim.leaseExpireTick != token.leaseExpireTick()) {
            return new TokenValidation(TokenCode.STALE_TOKEN, "leaseExpireTick is not current");
        }
        if (claim.task.status().isTerminal()) {
            return new TokenValidation(TokenCode.STALE_TOKEN, "task is terminal");
        }
        if (nowTick < 0L) {
            throw new IllegalArgumentException("nowTick must not be negative");
        }
        if (nowTick >= claim.leaseExpireTick) {
            return new TokenValidation(TokenCode.LEASE_EXPIRED,
                    "lease expired at " + claim.leaseExpireTick + ", now=" + nowTick);
        }
        return new TokenValidation(TokenCode.VALID, "lease is current");
    }

    public void requireValid(ClaimToken token) {
        TokenValidation validation = validate(token);
        if (!validation.valid()) {
            throw new StaleTokenException(validation.code(), validation.detail());
        }
    }

    public ClaimToken renew(ClaimToken token, long leaseTicks) {
        requireValid(token);
        if (leaseTicks <= 0L) {
            throw new ClaimRejectedException(ClaimRejectedException.Reason.INVALID_LEASE,
                    token.taskId(), "leaseTicks must be positive");
        }
        Claim claim = byTask.get(token.taskId());
        long now = clock.now();
        claim.leaseExpireTick = safeAdd(now, leaseTicks);
        claim.updatedTick = now;
        claim.task.setLeaseExpireTick(claim.leaseExpireTick);
        return claim.token();
    }

    public boolean release(String taskId, String citizenId, long claimEpoch, String reason) {
        Claim claim = byTask.get(taskId);
        if (claim == null) {
            return false;
        }
        if (!claim.citizenId.equals(citizenId) || claim.claimEpoch != claimEpoch) {
            throw new StaleTokenException(TokenCode.STALE_TOKEN,
                    "release token does not match the current lease for " + taskId);
        }
        releaseInternal(claim, reason);
        return true;
    }

    /** Releases the current lease for a task without requiring the caller to carry a token. */
    public boolean releaseForTask(String taskId, String reason) {
        Claim claim = byTask.get(taskId);
        if (claim == null) {
            return false;
        }
        releaseInternal(claim, reason);
        return true;
    }

    /**
     * Removes expired leases. The task lifecycle is not changed here; the state
     * machine should use {@link TaskStateMachine#expireLease(TaskRecord)} so the
     * task becomes OPEN/BLOCKED exactly once.
     */
    public List<ClaimToken> releaseExpired() {
        List<ClaimToken> expired = new ArrayList<>();
        for (Claim claim : List.copyOf(byTask.values())) {
            if (clock.now() >= claim.leaseExpireTick) {
                expired.add(claim.token());
                releaseInternal(claim, "lease expired");
            }
        }
        return List.copyOf(expired);
    }

    /** Keeps a valid lease aligned after its task transitioned or advanced a cursor. */
    public void syncRevision(String taskId, long newRevision) {
        Claim claim = byTask.get(taskId);
        if (claim == null) {
            return;
        }
        claim.taskRevision = newRevision;
        claim.updatedTick = clock.now();
    }

    private void releaseInternal(Claim claim, String reason) {
        boolean consistent = true;
        if (byCitizen.get(claim.citizenId) != claim) {
            consistencyIssues.add("byCitizen mismatch for task " + claim.task.taskId()
                    + " citizen " + claim.citizenId + " reason=" + reason);
            consistent = false;
        }
        if (claim.targetKey != null && byTargetKey.get(claim.targetKey) != claim) {
            consistencyIssues.add("byTargetKey mismatch for task " + claim.task.taskId()
                    + " target " + claim.targetKey + " reason=" + reason);
            consistent = false;
        }
        if (byTask.get(claim.task.taskId()) != claim) {
            consistencyIssues.add("byTask mismatch for task " + claim.task.taskId()
                    + " reason=" + reason);
            consistent = false;
        }

        byTask.remove(claim.task.taskId(), claim);
        byCitizen.remove(claim.citizenId, claim);
        if (claim.targetKey != null) {
            byTargetKey.remove(claim.targetKey, claim);
        }
        claim.task.clearClaimMetadata();
        if (!consistent) {
            // The indexes were repaired above; the issue remains visible for the
            // coordinator instead of silently discarding an inconsistency.
            System.err.println("[Civitas logic] claim consistency repair: " + consistencyIssues);
        }
    }

    private static long safeAdd(long base, long amount) {
        if (amount > 0L && base > Long.MAX_VALUE - amount) {
            return Long.MAX_VALUE;
        }
        return base + amount;
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
