package com.civitas.ai.need;

import com.civitas.ai.build.TargetKeyLockTable;
import com.civitas.ai.core.ClaimRejectedException;
import com.civitas.ai.core.ClaimTable;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.ItemInventory;
import com.civitas.ai.core.Ledger;
import com.civitas.ai.core.LedgerEntry;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.TaskRecord;
import com.civitas.ai.core.TaskStateMachine;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.supply.ControlRouter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Protocol-level player participation. It does not touch a GUI or a real
 * world. Every operation is gated by the shared {@link ControlRouter}; the
 * default is LEGACY, where this NEW pipeline refuses to claim, lock, deposit,
 * or mark progress.
 */
public final class PlayerParticipation {
    public record TakeoverResult(boolean accepted, String reason, PlayerWorkClaim claim,
                                 ClaimToken revokedNpcToken) {
        public TakeoverResult {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("reason must not be blank");
            }
        }
    }

    public record ContributionResult(boolean recorded, String reason,
                                     ContributionBoard.Contribution contribution) {
        public ContributionResult {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("reason must not be blank");
            }
        }
    }

    public record DepositResult(boolean deposited, boolean unblocked, int quantity,
                                String reason, LedgerEntry ledgerEntry) {
        public DepositResult {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("reason must not be blank");
            }
            if (quantity < 0) {
                throw new IllegalArgumentException("quantity must not be negative");
            }
        }
    }

    private final FakeClock clock;
    private final ClaimTable claims;
    private final TaskStateMachine stateMachine;
    private final ControlRouter router;
    private final TargetKeyLockTable targetLocks;
    private final ContributionBoard contributions;
    private final Ledger ledger = new Ledger();
    private final Map<String, PlayerWorkClaim> active = new LinkedHashMap<>();

    public PlayerParticipation(FakeClock clock, ClaimTable claims,
                               TaskStateMachine stateMachine, ControlRouter router,
                               TargetKeyLockTable targetLocks) {
        this(clock, claims, stateMachine, router, targetLocks, new ContributionBoard());
    }

    public PlayerParticipation(FakeClock clock, ClaimTable claims,
                               TaskStateMachine stateMachine, ControlRouter router,
                               TargetKeyLockTable targetLocks,
                               ContributionBoard contributions) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.stateMachine = Objects.requireNonNull(stateMachine, "stateMachine");
        this.router = Objects.requireNonNull(router, "router");
        this.targetLocks = Objects.requireNonNull(targetLocks, "targetLocks");
        this.contributions = Objects.requireNonNull(contributions, "contributions");
    }

    public ContributionBoard contributions() {
        return contributions;
    }

    public Ledger ledger() {
        return ledger;
    }

    public List<PlayerWorkClaim> activeClaims() {
        return List.copyOf(active.values());
    }

    public Optional<PlayerWorkClaim> activeClaim(String taskId) {
        return Optional.ofNullable(active.get(taskId));
    }

    public boolean isPlayerHeld(TargetKey targetKey) {
        TargetKeyLockTable.Hold hold = targetLocks.holder(targetKey);
        return hold != null && hold.kind() == TargetKeyLockTable.Kind.PLAYER;
    }

    /** A raw NPC claim on this task/target must be refused while a player owns it. */
    public boolean canNpcClaim(TaskRecord task) {
        Objects.requireNonNull(task, "task");
        return task.status() == TaskStatus.OPEN
                && !isPlayerHeld(task.targetKey())
                && !active.containsKey(task.taskId());
    }

    /**
     * Guarded NPC claim entry for the NEW participation pipeline. It applies the
     * player target lock before delegating to {@link TaskStateMachine#claim}.
     * Real NPC schedulers must use this entry (or an equivalent guard) instead
     * of bypassing the player lock with a raw claim.
     */
    public ClaimToken claimAsNpc(TaskRecord task, String citizenId, long leaseTicks) {
        Objects.requireNonNull(task, "task");
        String citizen = requireText(citizenId, "citizenId");
        if (isPlayerHeld(task.targetKey()) || active.containsKey(task.taskId())) {
            throw new ClaimRejectedException(ClaimRejectedException.Reason.TARGET_LOCKED,
                    task.taskId(), "player holds target " + task.targetKey());
        }
        return stateMachine.claim(task, citizen, leaseTicks);
    }

    /**
     * Revokes the NPC lease and grants the player the exclusive target lock.
     * The task is left BLOCKED (no executor, not claimable) while the player
     * works, so a raw NPC {@code claim()} cannot obtain the same target.
     */
    public TakeoverResult takeover(TaskRecord task, String playerId) {
        Objects.requireNonNull(task, "task");
        String player = requireText(playerId, "playerId");
        ControlMode mode = mode(task);
        if (mode != ControlMode.NEW) {
            return new TakeoverResult(false,
                    "NEW player participation is disabled; effective mode is " + mode,
                    null, null);
        }
        if (task.targetKey() == null) {
            return new TakeoverResult(false, "task has no targetKey to take over", null, null);
        }
        if (task.isTerminal()) {
            return new TakeoverResult(false, "terminal task cannot be taken over", null, null);
        }
        ClaimToken npcToken = claims.claimOf(task.taskId());
        if (npcToken == null || task.assigneeId() == null) {
            return new TakeoverResult(false,
                    "task has no active NPC claim to revoke", null, null);
        }
        if (active.containsKey(task.taskId())) {
            return new TakeoverResult(false,
                    "a player already owns task " + task.taskId(), null, null);
        }
        TargetKey target = task.targetKey();
        if (targetLocks.isLocked(target)) {
            return new TakeoverResult(false,
                    "targetKey " + target.display() + " is already locked", null, null);
        }

        String lockOwner = "player:" + player + ":" + task.taskId();
        if (!targetLocks.tryAcquireAll(List.of(target), lockOwner,
                TargetKeyLockTable.Kind.PLAYER, clock.now())) {
            return new TakeoverResult(false,
                    "targetKey " + target.display() + " is already locked", null, null);
        }
        try {
            stateMachine.transition(task, TaskStatus.BLOCKED,
                    "player " + player + " took over target " + target.display());
        } catch (RuntimeException failure) {
            targetLocks.releaseAll(lockOwner);
            return new TakeoverResult(false,
                    "NPC lease revocation failed: " + failure.getMessage(), null, null);
        }

        PlayerWorkClaim claim = new PlayerWorkClaim(task.taskId(), player, lockOwner, target,
                npcToken.claimEpoch(), task.taskRevision(), clock.now());
        active.put(task.taskId(), claim);
        return new TakeoverResult(true,
                "player " + player + " owns " + target.display()
                        + "; NPC lease revoked", claim, npcToken);
    }

    /**
     * Records the player's placed-block contribution exactly once. It refuses
     * when an NPC lease exists, preventing NPC/player double progress writes.
     */
    public ContributionResult recordContribution(PlayerWorkClaim claim, TaskRecord task) {
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(task, "task");
        if (active.get(task.taskId()) != claim) {
            return new ContributionResult(false,
                    "player does not hold an active takeover for this task", null);
        }
        ControlMode mode = mode(task);
        if (mode != ControlMode.NEW) {
            return new ContributionResult(false,
                    "NEW player participation is disabled; effective mode is " + mode, null);
        }
        if (claims.claimOf(task.taskId()) != null || task.assigneeId() != null) {
            return new ContributionResult(false,
                    "an NPC lease still owns this task; refusing a double write", null);
        }
        if (!Objects.equals(task.targetKey(), claim.targetKey())) {
            return new ContributionResult(false,
                    "task target changed since takeover", null);
        }
        if (task.taskRevision() != claim.taskRevisionAtTakeover()) {
            return new ContributionResult(false,
                    "task version changed since takeover (was "
                            + claim.taskRevisionAtTakeover() + ", now "
                            + task.taskRevision() + ")", null);
        }
        boolean recorded = contributions.markOnce(task.taskId(), claim.targetKey(),
                claim.playerId(), clock.now());
        if (!recorded) {
            return new ContributionResult(false, "contribution already recorded once",
                    contributions.contribution(claim.targetKey()).orElse(null));
        }
        return new ContributionResult(true, "contribution recorded once",
                contributions.contribution(claim.targetKey()).orElse(null));
    }

    /**
     * Deposits a player-held stack into a real inventory port. The ledger
     * operation is idempotent; replaying the same operationId never duplicates
     * items. A blocked task is reopened only when real stock now covers its
     * requested item/count and no player target lock would be exposed to NPCs.
     */
    public DepositResult depositMaterial(TaskRecord task, ItemInventory destination,
                                         String playerId, String operationId,
                                         String itemId, int count) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(destination, "destination");
        String player = requireText(playerId, "playerId");
        String operation = requireText(operationId, "operationId");
        String item = requireText(itemId, "itemId");
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        ControlMode mode = mode(task);
        if (mode != ControlMode.NEW) {
            return new DepositResult(false, false, destination.quantity(item),
                    "NEW player participation is disabled; effective mode is " + mode, null);
        }

        Ledger.PostResult posted = ledger.credit(operation, task.taskId(),
                "player:" + player, destination, item, count, clock.now(),
                "player supplied material for " + task.taskId());
        if (!posted.applied()) {
            return new DepositResult(false, false, destination.quantity(item),
                    "duplicate operationId; stock unchanged", posted.entry());
        }

        boolean unblocked = false;
        if (task.status() == TaskStatus.BLOCKED
                && item.equals(task.itemId())
                && !isPlayerHeld(task.targetKey())
                && !active.containsKey(task.taskId())
                && destination.quantity(item) >= task.count()) {
            stateMachine.open(task, "player supplied " + destination.quantity(item)
                    + " x " + item + "; material block cleared");
            unblocked = true;
        }
        return new DepositResult(true, unblocked, destination.quantity(item),
                unblocked ? "deposit verified; task reopened" : "deposit verified", posted.entry());
    }

    /** Releases the player's target lock and reopens the task for NPC claims. */
    public boolean releaseTakeover(PlayerWorkClaim claim, TaskRecord task) {
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(task, "task");
        if (active.get(task.taskId()) != claim) {
            return false;
        }
        targetLocks.releaseAll(claim.targetLockOwner());
        active.remove(task.taskId());
        if (task.status() == TaskStatus.BLOCKED) {
            stateMachine.open(task, "player released target " + claim.targetKey().display());
        }
        return true;
    }

    private ControlMode mode(TaskRecord task) {
        return router.effectiveMode(task.townId(), null, task.targetKey());
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
