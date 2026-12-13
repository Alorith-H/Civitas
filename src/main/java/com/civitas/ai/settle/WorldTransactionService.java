package com.civitas.ai.settle;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.ItemInventory;
import com.civitas.ai.core.LedgerEntry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Pure-JDK world/inventory settlement prototype.
 *
 * <p>Task executors submit {@link SettlementIntent}s; they never mutate a
 * container or backpack directly. The service runs the frozen
 * VALIDATE -> PREPARE -> COMMIT -> VERIFY -> SETTLE pipeline, enters RECOVER on
 * partial failure, and treats a simulated crash as INDETERMINATE (isolated, no
 * automatic resend).</p>
 */
public final class WorldTransactionService {
    public static final long DEFAULT_UNLOAD_GRACE_TICKS = 400L;

    private final FakeClock clock;
    private final long unloadGraceTicks;
    private final DropTracker drops = new DropTracker();
    private final FaultInjector faults = new FaultInjector();
    private SettlementLedger ledger;

    private final Map<String, ContainerPort> containers = new LinkedHashMap<>();
    private final Map<String, BackpackPort> backpacks = new LinkedHashMap<>();
    private ItemInventory custody = new ItemInventory("custody");

    private final Map<String, ClaimToken> activeLeases = new LinkedHashMap<>();
    private final Set<String> loadedCitizens = new LinkedHashSet<>();
    private final Map<String, TaskSummary> tasks = new LinkedHashMap<>();

    private final Map<String, Reservation> reservations = new LinkedHashMap<>();
    private final Map<String, DepositObligation> obligations = new LinkedHashMap<>();
    private final Map<String, UnsettledIntent> unsettled = new LinkedHashMap<>();
    private final Map<String, RecoveryRecord> recoveries = new LinkedHashMap<>();
    private final Map<String, FailureCooldownRecord> cooldowns = new LinkedHashMap<>();
    private final Map<String, Provenance> provenances = new LinkedHashMap<>();
    private final Set<String> consumedProvenance = new LinkedHashSet<>();
    private final Map<String, Recipe> recipes = new LinkedHashMap<>();

    private final Map<String, TransactionResult> completed = new LinkedHashMap<>();
    private final Map<String, OperationRecord> operations = new LinkedHashMap<>();
    private final Map<String, Unload> unloads = new LinkedHashMap<>();

    private final Set<String> needsReplan = new LinkedHashSet<>();
    private final Set<String> isolatedTasks = new LinkedHashSet<>();
    private final Set<String> isolatedOperations = new LinkedHashSet<>();

    private long worldVersion;
    private int recoverySequence;
    private int depositSequence;
    private int unloadSequence;

    public WorldTransactionService(FakeClock clock) {
        this(clock, 64, DEFAULT_UNLOAD_GRACE_TICKS);
    }

    public WorldTransactionService(FakeClock clock, int ledgerCapacity) {
        this(clock, ledgerCapacity, DEFAULT_UNLOAD_GRACE_TICKS);
    }

    public WorldTransactionService(FakeClock clock, int ledgerCapacity, long unloadGraceTicks) {
        this.clock = Objects.requireNonNull(clock, "clock");
        if (unloadGraceTicks < 0L) {
            throw new IllegalArgumentException("unloadGraceTicks must not be negative");
        }
        this.unloadGraceTicks = unloadGraceTicks;
        this.ledger = new SettlementLedger(ledgerCapacity);
    }

    // ------------------------------------------------------------------
    // Registration and read-only accessors
    // ------------------------------------------------------------------

    public FakeClock clock() {
        return clock;
    }

    public long unloadGraceTicks() {
        return unloadGraceTicks;
    }

    public FaultInjector faults() {
        return faults;
    }

    public DropTracker drops() {
        return drops;
    }

    public void registerContainer(ContainerPort container) {
        Objects.requireNonNull(container, "container");
        if (containers.putIfAbsent(container.id(), container) != null) {
            throw new IllegalArgumentException("container already registered: " + container.id());
        }
    }

    public void registerBackpack(BackpackPort backpack) {
        Objects.requireNonNull(backpack, "backpack");
        if (backpacks.putIfAbsent(backpack.id(), backpack) != null) {
            throw new IllegalArgumentException("backpack already registered: " + backpack.id());
        }
    }

    public void registerRecipe(Recipe recipe) {
        Objects.requireNonNull(recipe, "recipe");
        if (recipes.putIfAbsent(recipe.id(), recipe) != null) {
            throw new IllegalArgumentException("recipe already registered: " + recipe.id());
        }
    }

    public void registerProvenance(Provenance provenance) {
        Objects.requireNonNull(provenance, "provenance");
        if (provenances.containsKey(provenance.sourceId())) {
            throw new IllegalArgumentException("provenance already registered: " + provenance.sourceId());
        }
        provenances.put(provenance.sourceId(), provenance);
    }

    /** Registers (or replaces) the current lease and its active task summary. */
    public void registerLease(ClaimToken token) {
        Objects.requireNonNull(token, "token");
        activeLeases.put(token.taskId(), token);
        loadedCitizens.add(token.citizenId());
        unloads.remove(token.taskId());
        tasks.put(token.taskId(), new TaskSummary(token.taskId(), token.citizenId(),
                TaskSummary.Status.ACTIVE, token.claimEpoch(), token.taskRevision(),
                token.leaseExpireTick(), "lease registered"));
    }

    public void revokeLease(String taskId, String reason) {
        activeLeases.remove(taskId);
        TaskSummary current = tasks.get(taskId);
        if (current != null) {
            tasks.put(taskId, current.with(TaskSummary.Status.CANCELLED,
                    reason == null ? "lease revoked" : reason));
        }
    }

    public ContainerPort container(String id) {
        ContainerPort container = containers.get(id);
        if (container == null) {
            throw new IllegalArgumentException("unknown container: " + id);
        }
        return container;
    }

    public BackpackPort backpack(String id) {
        BackpackPort backpack = backpacks.get(id);
        if (backpack == null) {
            throw new IllegalArgumentException("unknown backpack: " + id);
        }
        return backpack;
    }

    public int custodyQuantity(String itemId) {
        return custody.quantity(itemId);
    }

    public Map<String, Integer> custodyContents() {
        return custody.snapshot();
    }

    public long worldVersion() {
        return worldVersion;
    }

    public void setWorldVersion(long version) {
        if (version < 0L) {
            throw new IllegalArgumentException("worldVersion must not be negative");
        }
        worldVersion = version;
        cooldowns.entrySet().removeIf(entry -> entry.getValue().worldVersion() != version);
    }

    public void bumpWorldVersion() {
        setWorldVersion(worldVersion + 1L);
    }

    public List<LedgerEntry> ledgerEntries() {
        return ledger.entries();
    }

    public int ledgerCapacity() {
        return ledger.capacity();
    }

    public List<TaskSummary> activeTasks() {
        return List.copyOf(tasks.values());
    }

    public TaskSummary task(String taskId) {
        return tasks.get(taskId);
    }

    public List<Reservation> reservations() {
        return List.copyOf(reservations.values());
    }

    public Reservation reservation(String reservationId) {
        return reservations.get(reservationId);
    }

    public List<DepositObligation> depositObligations() {
        return List.copyOf(obligations.values());
    }

    public DepositObligation depositObligation(String obligationId) {
        return obligations.get(obligationId);
    }

    public List<UnsettledIntent> unsettledIntents() {
        return List.copyOf(unsettled.values());
    }

    public List<RecoveryRecord> recoveryRecords() {
        return List.copyOf(recoveries.values());
    }

    public List<OperationRecord> operations() {
        return List.copyOf(operations.values());
    }

    public OperationRecord operation(String operationId) {
        return operations.get(operationId);
    }

    public Set<String> needsReplan() {
        return Set.copyOf(needsReplan);
    }

    public Set<String> isolatedTasks() {
        return Set.copyOf(isolatedTasks);
    }

    public Set<String> isolatedOperations() {
        return Set.copyOf(isolatedOperations);
    }

    public List<FailureCooldownRecord> cooldownSummary() {
        return List.copyOf(cooldowns.values());
    }

    public List<ClaimToken> activeLeases() {
        return List.copyOf(activeLeases.values());
    }

    public boolean citizenLoaded(String citizenId) {
        return loadedCitizens.contains(citizenId);
    }

    // ------------------------------------------------------------------
    // Intents
    // ------------------------------------------------------------------

    public TransactionResult execute(SettlementIntent intent) {
        Objects.requireNonNull(intent, "intent");
        String operationId = intent.operationId();
        TransactionResult existing = completed.get(operationId);
        if (existing != null) {
            return existing;
        }
        Tx tx = new Tx(intent);
        tx.phase(TransactionPhase.VALIDATE);

        String leaseProblem = leaseProblem(intent.token());
        if (leaseProblem != null) {
            boolean temporary = leaseProblem.startsWith("citizen unloaded")
                    || leaseProblem.startsWith("task isolated")
                    || leaseProblem.startsWith("task suspended");
            return finish(tx, temporary ? TransactionResult.Status.BLOCKED
                            : TransactionResult.Status.STALE_TOKEN,
                    TransactionPhase.VALIDATE, leaseProblem, "");
        }

        String invalid;
        try {
            invalid = validate(intent);
        } catch (RuntimeException failure) {
            invalid = "VALIDATE failed: " + failure.getMessage();
        }
        if (invalid != null) {
            return finish(tx, TransactionResult.Status.REJECTED,
                    TransactionPhase.VALIDATE, invalid, "");
        }

        tx.phase(TransactionPhase.PREPARE);
        unsettled.put(operationId, describe(intent));
        try {
            tx.phase(TransactionPhase.COMMIT);
            faults.check(0);
            commit(tx);
            tx.phase(TransactionPhase.VERIFY);
            String verifyProblem = verify(tx);
            if (verifyProblem != null) {
                return recover(tx, "VERIFY failed: " + verifyProblem);
            }
            tx.phase(TransactionPhase.SETTLE);
            settle(tx);
            return finish(tx, TransactionResult.Status.COMMITTED,
                    TransactionPhase.SETTLE, "settled", "");
        } catch (FaultInjector.SimulatedCrash crash) {
            return indeterminate(tx, "simulated crash: " + crash.getMessage());
        } catch (FaultInjector.SimulatedPartialFailure partial) {
            return recover(tx, "partial COMMIT failure: " + partial.getMessage());
        } catch (RuntimeException failure) {
            return recover(tx, "COMMIT failure: " + failure.getMessage());
        }
    }

    private String leaseProblem(ClaimToken token) {
        ClaimToken current = activeLeases.get(token.taskId());
        if (current == null) {
            return "no active lease for task " + token.taskId();
        }
        if (!current.equals(token)) {
            return "stale token for task " + token.taskId()
                    + " (epoch/revision/lease mismatch)";
        }
        if (clock.now() >= token.leaseExpireTick()) {
            return "lease expired at " + token.leaseExpireTick() + ", now=" + clock.now();
        }
        if (!loadedCitizens.contains(token.citizenId())) {
            return "citizen unloaded: " + token.citizenId();
        }
        if (isolatedTasks.contains(token.taskId())) {
            return "task isolated after indeterminate outcome: " + token.taskId();
        }
        TaskSummary summary = tasks.get(token.taskId());
        if (summary != null && summary.status() == TaskSummary.Status.SUSPENDED) {
            return "task suspended: " + token.taskId();
        }
        return null;
    }

    private String validate(SettlementIntent intent) {
        if (intent instanceof SettlementIntent.Transfer transfer) {
            return validateTransfer(transfer);
        }
        if (intent instanceof SettlementIntent.Reserve reserve) {
            return validateReserve(reserve);
        }
        if (intent instanceof SettlementIntent.ReleaseReserve release) {
            return validateRelease(release);
        }
        if (intent instanceof SettlementIntent.Debit debit) {
            return validateDebit(debit);
        }
        if (intent instanceof SettlementIntent.Credit credit) {
            return validateCredit(credit);
        }
        if (intent instanceof SettlementIntent.Craft craft) {
            return validateCraft(craft);
        }
        if (intent instanceof SettlementIntent.Deposit deposit) {
            return validateDeposit(deposit);
        }
        return "unsupported intent";
    }

    private String validateTransfer(SettlementIntent.Transfer transfer) {
        if (transfer.source().isCustody() || transfer.destination().isCustody()) {
            return "custody movement must use a DEPOSIT_ITEM intent";
        }
        String problem = portProblem(transfer.source());
        if (problem != null) {
            return problem;
        }
        problem = portProblem(transfer.destination());
        if (problem != null) {
            return problem;
        }
        int usable = usableQuantity(transfer.source(), transfer.itemId(), transfer.taskId());
        if (usable < transfer.count()) {
            return "insufficient usable " + transfer.itemId() + " in " + transfer.source()
                    + ": have " + usable + ", need " + transfer.count();
        }
        if (transfer.destination().kind() == PortRef.Kind.BACKPACK) {
            BackpackPort destination = backpack(transfer.destination().id());
            if (!destination.canAccept(transfer.count())) {
                return "destination backpack full: " + destination.id();
            }
        }
        if (transfer.source().kind() == PortRef.Kind.BACKPACK) {
            BackpackPort source = backpack(transfer.source().id());
            if (source.quantity(transfer.itemId()) < transfer.count()) {
                return "backpack " + source.id() + " lacks " + transfer.itemId();
            }
        }
        return null;
    }

    private String validateReserve(SettlementIntent.Reserve reserve) {
        ContainerPort container = containers.get(reserve.containerId());
        if (container == null) {
            return "unknown container: " + reserve.containerId();
        }
        if (!container.isLoaded()) {
            return "container not loaded; reservation deferred: " + container.id();
        }
        if (container.available(reserve.itemId()) < reserve.count()) {
            return "container " + container.id() + " has only "
                    + container.available(reserve.itemId()) + " unreserved " + reserve.itemId()
                    + ", cannot reserve " + reserve.count();
        }
        return null;
    }

    private String validateRelease(SettlementIntent.ReleaseReserve release) {
        Reservation reservation = reservations.get(release.reservationId());
        if (reservation == null) {
            return "unknown reservation: " + release.reservationId();
        }
        if (!reservation.taskId().equals(release.taskId())) {
            return "reservation " + release.reservationId() + " belongs to task "
                    + reservation.taskId();
        }
        return null;
    }

    private String validateDebit(SettlementIntent.Debit debit) {
        if (debit.source().isCustody()) {
            return "custody material must be released through a DEPOSIT_ITEM intent";
        }
        String problem = portProblem(debit.source());
        if (problem != null) {
            return problem;
        }
        int usable = usableQuantity(debit.source(), debit.itemId(), debit.taskId());
        if (usable < debit.count()) {
            return "insufficient usable " + debit.itemId() + " in " + debit.source()
                    + ": have " + usable + ", need " + debit.count();
        }
        return null;
    }

    private String validateCredit(SettlementIntent.Credit credit) {
        if (credit.destination().isCustody()) {
            return "explicit custody credit rejected; a full backpack produces a DEPOSIT_ITEM obligation";
        }
        String problem = portProblem(credit.destination());
        if (problem != null) {
            return problem;
        }
        Provenance provenance = provenances.get(credit.sourceRecordId());
        if (provenance == null) {
            return "credit rejected: no source record " + credit.sourceRecordId();
        }
        if (consumedProvenance.contains(credit.sourceRecordId())) {
            return "credit rejected: source record already consumed "
                    + credit.sourceRecordId();
        }
        if (!provenance.itemId().equals(credit.itemId())) {
            return "credit rejected: source record item " + provenance.itemId()
                    + " does not match " + credit.itemId();
        }
        if (provenance.count() != credit.count()) {
            return "credit rejected: source record count " + provenance.count()
                    + " does not match " + credit.count();
        }
        if (!provenance.taskId().equals(credit.taskId())) {
            return "credit rejected: source record belongs to task " + provenance.taskId();
        }
        return null;
    }

    private String validateCraft(SettlementIntent.Craft craft) {
        if (craft.input().isCustody() || craft.output().isCustody()) {
            return "custody craft movement must use a DEPOSIT_ITEM intent";
        }
        Recipe recipe = recipes.get(craft.recipeId());
        if (recipe == null) {
            return "unknown recipe: " + craft.recipeId();
        }
        String problem = portProblem(craft.input());
        if (problem != null) {
            return problem;
        }
        problem = portProblem(craft.output());
        if (problem != null) {
            return problem;
        }
        Map<String, Integer> inputs = scaled(recipe.inputs(), craft.batches());
        Map<String, Integer> fuel = scaled(recipe.fuel(), craft.batches());
        for (Map.Entry<String, Integer> entry : inputs.entrySet()) {
            int usable = usableQuantity(craft.input(), entry.getKey(), craft.taskId());
            if (usable < entry.getValue()) {
                return "craft rejected: insufficient " + entry.getKey() + " (have "
                        + usable + ", need " + entry.getValue() + ")";
            }
        }
        for (Map.Entry<String, Integer> entry : fuel.entrySet()) {
            int usable = usableQuantity(craft.input(), entry.getKey(), craft.taskId());
            if (usable < entry.getValue()) {
                return "craft rejected: insufficient fuel " + entry.getKey() + " (have "
                        + usable + ", need " + entry.getValue() + ")";
            }
        }
        scaled(recipe.outputs(), craft.batches());
        scaled(recipe.remainders(), craft.batches());
        return null;
    }

    private String validateDeposit(SettlementIntent.Deposit deposit) {
        if (deposit.destination().isCustody()) {
            return "deposit destination must be a real backpack or container, not custody";
        }
        DepositObligation obligation = obligations.get(deposit.obligationId());
        if (obligation == null) {
            return "unknown deposit obligation: " + deposit.obligationId();
        }
        if (!obligation.open()) {
            return "deposit obligation is not open: " + deposit.obligationId();
        }
        if (!obligation.taskId().equals(deposit.taskId())) {
            return "deposit obligation belongs to task " + obligation.taskId();
        }
        String problem = portProblem(deposit.destination());
        if (problem != null) {
            return problem;
        }
        if (custody.quantity(obligation.itemId()) < obligation.count()) {
            return "custody lacks " + obligation.count() + " x " + obligation.itemId()
                    + " for obligation " + obligation.obligationId();
        }
        if (deposit.destination().kind() == PortRef.Kind.BACKPACK) {
            BackpackPort destination = backpack(deposit.destination().id());
            if (!destination.canAccept(obligation.count())) {
                return "destination backpack full: " + destination.id();
            }
        }
        return null;
    }

    private String portProblem(PortRef ref) {
        return switch (ref.kind()) {
            case CONTAINER -> {
                ContainerPort container = containers.get(ref.id());
                if (container == null) {
                    yield "unknown container: " + ref.id();
                }
                if (!container.isLoaded()) {
                    yield "container not loaded: " + ref.id();
                }
                yield null;
            }
            case BACKPACK -> backpacks.containsKey(ref.id())
                    ? null : "unknown backpack: " + ref.id();
            case CUSTODY -> null;
        };
    }

    private int usableQuantity(PortRef ref, String itemId, String taskId) {
        if (ref.kind() == PortRef.Kind.CONTAINER) {
            ContainerPort container = containers.get(ref.id());
            if (container == null) {
                return 0;
            }
            int own = ownReserved(ref.id(), taskId, itemId);
            int protectedForOthers = Math.max(0, container.reserved(itemId) - own);
            return Math.max(0, container.quantity(itemId) - protectedForOthers);
        }
        return quantity(ref, itemId);
    }

    private int ownReserved(String containerId, String taskId, String itemId) {
        int total = 0;
        for (Reservation reservation : reservations.values()) {
            if (reservation.active()
                    && reservation.containerId().equals(containerId)
                    && reservation.taskId().equals(taskId)
                    && reservation.itemId().equals(itemId)) {
                total += reservation.count();
            }
        }
        return total;
    }

    // ------------------------------------------------------------------
    // Commit
    // ------------------------------------------------------------------

    private void commit(Tx tx) {
        SettlementIntent intent = tx.intent;
        if (intent instanceof SettlementIntent.Transfer transfer) {
            commitTransfer(tx, transfer);
        } else if (intent instanceof SettlementIntent.Reserve reserve) {
            commitReserve(tx, reserve);
        } else if (intent instanceof SettlementIntent.ReleaseReserve release) {
            commitRelease(tx, release);
        } else if (intent instanceof SettlementIntent.Debit debit) {
            commitDebit(tx, debit);
        } else if (intent instanceof SettlementIntent.Credit credit) {
            commitCredit(tx, credit);
        } else if (intent instanceof SettlementIntent.Craft craft) {
            commitCraft(tx, craft);
        } else if (intent instanceof SettlementIntent.Deposit deposit) {
            commitDeposit(tx, deposit);
        } else {
            throw new IllegalStateException("unsupported intent " + intent.type());
        }
    }

    private void commitTransfer(Tx tx, SettlementIntent.Transfer transfer) {
        remember(tx, transfer.source(), transfer.itemId());
        remember(tx, transfer.destination(), transfer.itemId());
        if (transfer.source().kind() == PortRef.Kind.CONTAINER) {
            consumeOwnReservation(tx, transfer.source().id(), transfer.itemId(),
                    transfer.count());
        }
        LedgerEntry entry = ledger.transfer(lineOperationId(tx), tx.intent.taskId(),
                inventory(transfer.source()), inventory(transfer.destination()),
                transfer.itemId(), transfer.count(), clock.now(), transfer.reason());
        tx.entries.add(entry);
        tx.applied.add(new Applied(entry, transfer.source(), transfer.destination(),
                transfer.itemId(), transfer.count()));
        tx.expect(transfer.source(), transfer.itemId(), -transfer.count());
        tx.expect(transfer.destination(), transfer.itemId(), transfer.count());
        bump(tx);
    }

    private void commitReserve(Tx tx, SettlementIntent.Reserve reserve) {
        ContainerPort container = container(reserve.containerId());
        container.reserve(reserve.itemId(), reserve.count());
        Reservation reservation = new Reservation(tx.intent.operationId(), tx.intent.taskId(),
                reserve.containerId(), reserve.itemId(), reserve.count(),
                reserve.token().claimEpoch(), reserve.token().taskRevision(),
                reserve.token().leaseExpireTick(), clock.now(), Reservation.Status.ACTIVE,
                reserve.reason());
        reservations.put(reservation.reservationId(), reservation);
        tx.createdReservations.add(reservation.reservationId());
        bump(tx);
    }

    private void commitRelease(Tx tx, SettlementIntent.ReleaseReserve release) {
        Reservation reservation = reservations.get(release.reservationId());
        if (reservation == null || !reservation.active()) {
            return;
        }
        ContainerPort container = containers.get(reservation.containerId());
        if (container != null && container.isLoaded()) {
            container.release(reservation.itemId(), reservation.count());
        }
        reservation.mark(Reservation.Status.RELEASED, release.reason());
        bump(tx);
    }

    private void commitDebit(Tx tx, SettlementIntent.Debit debit) {
        remember(tx, debit.source(), debit.itemId());
        if (debit.source().kind() == PortRef.Kind.CONTAINER) {
            consumeOwnReservation(tx, debit.source().id(), debit.itemId(), debit.count());
        }
        LedgerEntry entry = ledger.debit(lineOperationId(tx), tx.intent.taskId(),
                inventory(debit.source()), debit.destinationAccount(), debit.itemId(),
                debit.count(), clock.now(), debit.reason());
        tx.entries.add(entry);
        tx.applied.add(new Applied(entry, debit.source(), null, debit.itemId(), debit.count()));
        tx.expect(debit.source(), debit.itemId(), -debit.count());
        bump(tx);
    }

    private void commitCredit(Tx tx, SettlementIntent.Credit credit) {
        PortRef destination = credit.destination();
        boolean overflow = false;
        if (destination.kind() == PortRef.Kind.BACKPACK) {
            BackpackPort backpack = backpack(destination.id());
            if (!backpack.canAccept(credit.count())) {
                destination = PortRef.custody();
                overflow = true;
            }
        }
        remember(tx, destination, credit.itemId());
        LedgerEntry entry = ledger.credit(lineOperationId(tx), tx.intent.taskId(),
                "source:" + credit.sourceRecordId(), inventory(destination),
                credit.itemId(), credit.count(), clock.now(), credit.reason());
        tx.entries.add(entry);
        tx.applied.add(new Applied(entry, null, destination, credit.itemId(), credit.count()));
        tx.expect(destination, credit.itemId(), credit.count());
        consumedProvenance.add(credit.sourceRecordId());
        tx.consumedProvenance.add(credit.sourceRecordId());
        if (overflow) {
            DepositObligation obligation = createDepositObligation(tx.intent.taskId(),
                    credit.itemId(), credit.count(), credit.destination().toString(),
                    "backpack full; DEPOSIT_ITEM required");
            tx.createdObligations.add(obligation.obligationId());
        }
        bump(tx);
    }

    private void commitCraft(Tx tx, SettlementIntent.Craft craft) {
        Recipe recipe = recipes.get(craft.recipeId());
        Map<String, Integer> inputs = scaled(recipe.inputs(), craft.batches());
        Map<String, Integer> fuel = scaled(recipe.fuel(), craft.batches());
        List<Allocation> allocations = planAllocations(craft, recipe);

        for (String item : inputs.keySet()) {
            remember(tx, craft.input(), item);
        }
        for (String item : fuel.keySet()) {
            remember(tx, craft.input(), item);
        }
        for (Allocation allocation : allocations) {
            remember(tx, allocation.destination(), allocation.itemId());
        }

        for (Map.Entry<String, Integer> entry : inputs.entrySet()) {
            if (craft.input().kind() == PortRef.Kind.CONTAINER) {
                consumeOwnReservation(tx, craft.input().id(), entry.getKey(), entry.getValue());
            }
            LedgerEntry ledgerEntry = ledger.debit(lineOperationId(tx), tx.intent.taskId(),
                    inventory(craft.input()), "recipe:" + recipe.id(), entry.getKey(),
                    entry.getValue(), clock.now(), craft.reason());
            tx.entries.add(ledgerEntry);
            tx.applied.add(new Applied(ledgerEntry, craft.input(), null,
                    entry.getKey(), entry.getValue()));
            tx.expect(craft.input(), entry.getKey(), -entry.getValue());
            bump(tx);
        }
        for (Map.Entry<String, Integer> entry : fuel.entrySet()) {
            if (craft.input().kind() == PortRef.Kind.CONTAINER) {
                consumeOwnReservation(tx, craft.input().id(), entry.getKey(), entry.getValue());
            }
            LedgerEntry ledgerEntry = ledger.debit(lineOperationId(tx), tx.intent.taskId(),
                    inventory(craft.input()), "recipe:" + recipe.id() + ":fuel", entry.getKey(),
                    entry.getValue(), clock.now(), craft.reason());
            tx.entries.add(ledgerEntry);
            tx.applied.add(new Applied(ledgerEntry, craft.input(), null,
                    entry.getKey(), entry.getValue()));
            tx.expect(craft.input(), entry.getKey(), -entry.getValue());
            bump(tx);
        }
        for (Allocation allocation : allocations) {
            LedgerEntry ledgerEntry = ledger.credit(lineOperationId(tx), tx.intent.taskId(),
                    "recipe:" + recipe.id(), inventory(allocation.destination()),
                    allocation.itemId(), allocation.count(), clock.now(), craft.reason());
            tx.entries.add(ledgerEntry);
            tx.applied.add(new Applied(ledgerEntry, null, allocation.destination(),
                    allocation.itemId(), allocation.count()));
            tx.expect(allocation.destination(), allocation.itemId(), allocation.count());
            if (allocation.destination().isCustody()) {
                DepositObligation obligation = createDepositObligation(tx.intent.taskId(),
                        allocation.itemId(), allocation.count(), craft.output().toString(),
                        "output/remainder did not fit; DEPOSIT_ITEM required");
                tx.createdObligations.add(obligation.obligationId());
            }
            bump(tx);
        }
    }

    private void commitDeposit(Tx tx, SettlementIntent.Deposit deposit) {
        DepositObligation obligation = obligations.get(deposit.obligationId());
        remember(tx, PortRef.custody(), obligation.itemId());
        remember(tx, deposit.destination(), obligation.itemId());
        LedgerEntry entry = ledger.transfer(lineOperationId(tx), tx.intent.taskId(),
                custody, inventory(deposit.destination()), obligation.itemId(),
                obligation.count(), clock.now(), deposit.reason());
        tx.entries.add(entry);
        tx.applied.add(new Applied(entry, PortRef.custody(), deposit.destination(),
                obligation.itemId(), obligation.count()));
        tx.expect(PortRef.custody(), obligation.itemId(), -obligation.count());
        tx.expect(deposit.destination(), obligation.itemId(), obligation.count());
        obligation.mark(DepositObligation.Status.COMPLETED, "deposited by " + tx.intent.operationId());
        tx.completedObligations.add(obligation.obligationId());
        bump(tx);
    }

    private void bump(Tx tx) {
        tx.mutations++;
        faults.check(tx.mutations);
    }

    private String lineOperationId(Tx tx) {
        int index = tx.lineSequence++;
        return index == 0
                ? tx.intent.operationId()
                : tx.intent.operationId() + "#" + index;
    }

    private void consumeOwnReservation(Tx tx, String containerId, String itemId, int count) {
        int remaining = count;
        for (Reservation reservation : new ArrayList<>(reservations.values())) {
            if (remaining <= 0) {
                break;
            }
            if (!reservation.active()
                    || !reservation.containerId().equals(containerId)
                    || !reservation.taskId().equals(tx.intent.taskId())
                    || !reservation.itemId().equals(itemId)) {
                continue;
            }
            ContainerPort container = containers.get(containerId);
            if (container == null || !container.isLoaded()) {
                continue;
            }
            int take = Math.min(reservation.count(), remaining);
            if (take <= 0) {
                continue;
            }
            int previousCount = reservation.count();
            Reservation.Status previousStatus = reservation.status();
            container.consumeReservation(itemId, take);
            reservation.reduce(take);
            tx.reservationAdjustments.add(new ReservationAdjustment(
                    reservation.reservationId(), take, previousCount, previousStatus,
                    reservation.containerId(), reservation.itemId()));
            if (reservation.count() == 0) {
                reservation.mark(Reservation.Status.RELEASED,
                        "consumed by " + tx.intent.operationId());
            }
            remaining -= take;
        }
    }

    private DepositObligation createDepositObligation(String taskId, String itemId, int count,
                                                       String targetId, String note) {
        String obligationId;
        do {
            obligationId = "deposit-" + (++depositSequence);
        } while (obligations.containsKey(obligationId));
        DepositObligation obligation = new DepositObligation(obligationId, taskId, itemId,
                count, targetId, clock.now(), DepositObligation.Status.OPEN, note);
        obligations.put(obligationId, obligation);
        return obligation;
    }

    private List<Allocation> planAllocations(SettlementIntent.Craft craft, Recipe recipe) {
        Map<String, Integer> outputs = scaled(recipe.outputs(), craft.batches());
        Map<String, Integer> remainders = scaled(recipe.remainders(), craft.batches());
        List<Allocation> allocations = new ArrayList<>();
        if (craft.output().kind() != PortRef.Kind.BACKPACK) {
            for (Map.Entry<String, Integer> entry : outputs.entrySet()) {
                allocations.add(new Allocation(craft.output(), entry.getKey(), entry.getValue()));
            }
            for (Map.Entry<String, Integer> entry : remainders.entrySet()) {
                allocations.add(new Allocation(craft.output(), entry.getKey(), entry.getValue()));
            }
            return allocations;
        }
        BackpackPort output = backpack(craft.output().id());
        int free = output.free();
        if (craft.input().equals(craft.output())) {
            free += total(recipe.inputs()) * craft.batches();
            free += total(recipe.fuel()) * craft.batches();
        }
        free = Math.max(0, free);
        for (Map.Entry<String, Integer> entry : outputs.entrySet()) {
            int toBackpack = Math.min(entry.getValue(), free);
            if (toBackpack > 0) {
                allocations.add(new Allocation(craft.output(), entry.getKey(), toBackpack));
                free -= toBackpack;
            }
            int rest = entry.getValue() - toBackpack;
            if (rest > 0) {
                allocations.add(new Allocation(PortRef.custody(), entry.getKey(), rest));
            }
        }
        for (Map.Entry<String, Integer> entry : remainders.entrySet()) {
            int toBackpack = Math.min(entry.getValue(), free);
            if (toBackpack > 0) {
                allocations.add(new Allocation(craft.output(), entry.getKey(), toBackpack));
                free -= toBackpack;
            }
            int rest = entry.getValue() - toBackpack;
            if (rest > 0) {
                allocations.add(new Allocation(PortRef.custody(), entry.getKey(), rest));
            }
        }
        return allocations;
    }

    private static int total(Map<String, Integer> values) {
        long total = 0L;
        for (int value : values.values()) {
            total += value;
        }
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("quantity total overflow");
        }
        return (int) total;
    }

    private static Map<String, Integer> scaled(Map<String, Integer> values, int batches) {
        Map<String, Integer> result = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : values.entrySet()) {
            long total = (long) entry.getValue() * batches;
            if (total > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("scaled recipe quantity overflow");
            }
            if (total > 0L) {
                result.put(entry.getKey(), (int) total);
            }
        }
        return result;
    }

    private static int nextSequence(String prefix, Iterable<String> ids) {
        int max = 0;
        for (String id : ids) {
            if (!id.startsWith(prefix)) {
                continue;
            }
            try {
                max = Math.max(max, Integer.parseInt(id.substring(prefix.length())));
            } catch (NumberFormatException ignored) {
                // Non-numeric ids do not participate in the sequence.
            }
        }
        return max;
    }

    // ------------------------------------------------------------------
    // Verify and settle
    // ------------------------------------------------------------------

    private String verify(Tx tx) {
        String deltaProblem = verifyDeltas(tx);
        if (deltaProblem != null) {
            return deltaProblem;
        }
        if (tx.intent instanceof SettlementIntent.Reserve reserve) {
            Reservation reservation = reservations.get(tx.intent.operationId());
            ContainerPort container = containers.get(reserve.containerId());
            if (reservation == null || !reservation.active() || container == null) {
                return "reservation was not recorded";
            }
            if (container.reserved(reserve.itemId()) < reservation.count()) {
                return "container reservation is short";
            }
        } else if (tx.intent instanceof SettlementIntent.ReleaseReserve release) {
            Reservation reservation = reservations.get(release.reservationId());
            if (reservation == null) {
                return "reservation disappeared during release";
            }
            if (reservation.active()) {
                return "reservation still active after release";
            }
        } else if (tx.intent instanceof SettlementIntent.Deposit deposit) {
            DepositObligation obligation = obligations.get(deposit.obligationId());
            if (obligation == null || obligation.status() != DepositObligation.Status.COMPLETED) {
                return "deposit obligation was not completed";
            }
        }
        return null;
    }

    private String verifyDeltas(Tx tx) {
        for (Map.Entry<PortItem, Integer> expected : tx.expected.entrySet()) {
            PortItem key = expected.getKey();
            int before = tx.before.getOrDefault(key, quantity(key.ref(), key.item()));
            int want = before + expected.getValue();
            int actual = quantity(key.ref(), key.item());
            if (actual != want) {
                return key.ref() + " " + key.item() + " expected " + want
                        + " but found " + actual;
            }
        }
        return null;
    }

    private void settle(Tx tx) {
        unsettled.remove(tx.intent.operationId());
        needsReplan.remove(tx.intent.taskId());
        TaskSummary current = tasks.get(tx.intent.taskId());
        if (current != null
                && current.status() != TaskSummary.Status.SUSPENDED
                && current.status() != TaskSummary.Status.UNLOADED
                && current.status() != TaskSummary.Status.INDETERMINATE) {
            tasks.put(tx.intent.taskId(), current.with(TaskSummary.Status.ACTIVE,
                    "settled " + tx.intent.type()));
        }
    }

    private TransactionResult recover(Tx tx, String reason) {
        tx.phase(TransactionPhase.RECOVER);
        boolean compensated = false;
        String extra = "";
        try {
            compensate(tx);
            compensated = true;
        } catch (RuntimeException failure) {
            extra = "; compensation failed: " + failure.getMessage();
        }
        if (!compensated) {
            return indeterminate(tx, reason + extra + "; left visible for manual recovery");
        }
        unsettled.remove(tx.intent.operationId());
        needsReplan.remove(tx.intent.taskId());
        TaskSummary current = tasks.get(tx.intent.taskId());
        if (current != null
                && current.status() != TaskSummary.Status.SUSPENDED
                && current.status() != TaskSummary.Status.UNLOADED
                && current.status() != TaskSummary.Status.INDETERMINATE) {
            tasks.put(tx.intent.taskId(), current.with(TaskSummary.Status.ACTIVE,
                    "RECOVER compensated; no blind replay"));
        }
        TransactionPhase failedPhase = tx.phases.contains(TransactionPhase.VERIFY)
                ? TransactionPhase.VERIFY : TransactionPhase.COMMIT;
        String recoveryId = "recovery-" + (++recoverySequence);
        RecoveryRecord record = new RecoveryRecord(recoveryId, tx.intent.operationId(),
                tx.intent.taskId(), clock.now(), failedPhase,
                reason + extra + "; compensated, no blind replay", true, false,
                List.of(), visibleState(tx));
        recoveries.put(recoveryId, record);
        return finish(tx, TransactionResult.Status.RECOVER, TransactionPhase.RECOVER,
                reason + "; compensated; replay blocked", recoveryId);
    }

    private void compensate(Tx tx) {
        int compensationIndex = 0;
        for (int index = tx.applied.size() - 1; index >= 0; index--) {
            Applied applied = tx.applied.get(index);
            String compensationId = tx.intent.operationId()
                    + ":recover:" + (compensationIndex++);
            String reason = "RECOVER compensation for " + tx.intent.operationId();
            LedgerEntry compensationEntry = switch (applied.entry().action()) {
                case TRANSFER -> ledger.transfer(compensationId, tx.intent.taskId(),
                        inventory(applied.destination()), inventory(applied.source()),
                        applied.itemId(), applied.count(), clock.now(), reason);
                case DEBIT -> ledger.credit(compensationId, tx.intent.taskId(), "RECOVER",
                        inventory(applied.source()), applied.itemId(), applied.count(),
                        clock.now(), reason);
                case CREDIT -> ledger.debit(compensationId, tx.intent.taskId(),
                        inventory(applied.destination()), "RECOVER", applied.itemId(),
                        applied.count(), clock.now(), reason);
                default -> throw new IllegalStateException(
                        "unknown ledger action " + applied.entry().action());
            };
            tx.entries.add(compensationEntry);
        }
        for (String obligationId : tx.createdObligations) {
            obligations.remove(obligationId);
        }
        for (String obligationId : tx.completedObligations) {
            DepositObligation obligation = obligations.get(obligationId);
            if (obligation != null) {
                obligation.mark(DepositObligation.Status.OPEN, "reopened after RECOVER");
            }
        }
        for (String reservationId : tx.createdReservations) {
            Reservation reservation = reservations.remove(reservationId);
            if (reservation != null) {
                ContainerPort container = containers.get(reservation.containerId());
                if (container != null && container.isLoaded()) {
                    container.release(reservation.itemId(), reservation.count());
                }
            }
        }
        for (ReservationAdjustment adjustment : tx.reservationAdjustments) {
            Reservation reservation = reservations.get(adjustment.reservationId());
            if (reservation == null) {
                continue;
            }
            ContainerPort container = containers.get(reservation.containerId());
            if (container != null && container.isLoaded() && adjustment.consumed() > 0) {
                container.reserve(reservation.itemId(), adjustment.consumed());
            }
            reservation.restore(adjustment.previousCount(), adjustment.previousStatus());
        }
        for (String provenanceId : tx.consumedProvenance) {
            consumedProvenance.remove(provenanceId);
        }
    }

    private TransactionResult indeterminate(Tx tx, String reason) {
        tx.phase(TransactionPhase.RECOVER);
        isolatedOperations.add(tx.intent.operationId());
        isolatedTasks.add(tx.intent.taskId());
        TaskSummary current = tasks.get(tx.intent.taskId());
        if (current != null) {
            tasks.put(tx.intent.taskId(), current.with(TaskSummary.Status.INDETERMINATE,
                    "crash outcome unknown; task isolated"));
        }
        String recoveryId = "recovery-" + (++recoverySequence);
        RecoveryRecord record = new RecoveryRecord(recoveryId, tx.intent.operationId(),
                tx.intent.taskId(), clock.now(), TransactionPhase.COMMIT,
                reason + "; isolated, no automatic resend", false, true,
                List.of(tx.intent.operationId()), visibleState(tx));
        recoveries.put(recoveryId, record);
        return finish(tx, TransactionResult.Status.INDETERMINATE,
                TransactionPhase.RECOVER, reason + "; isolated, no auto resend", recoveryId);
    }

    /**
     * After a restart, any intent still unsettled is isolated. This method never
     * re-applies an intent, never compensates silently, and never posts a ledger
     * entry.
     */
    public List<RecoveryRecord> recoverFromCrash() {
        List<RecoveryRecord> created = new ArrayList<>();
        for (UnsettledIntent intent : List.copyOf(unsettled.values())) {
            if (isolatedOperations.contains(intent.operationId())) {
                continue;
            }
            created.add(isolate(intent, "unsettled intent after crash; outcome unknown"));
        }
        return created;
    }

    private RecoveryRecord isolate(UnsettledIntent intent, String reason) {
        isolatedOperations.add(intent.operationId());
        isolatedTasks.add(intent.taskId());
        TaskSummary current = tasks.get(intent.taskId());
        if (current != null) {
            tasks.put(intent.taskId(), current.with(TaskSummary.Status.INDETERMINATE,
                    "indeterminate outcome; isolated"));
        }
        String recoveryId = "recovery-" + (++recoverySequence);
        RecoveryRecord record = new RecoveryRecord(recoveryId, intent.operationId(),
                intent.taskId(), clock.now(), TransactionPhase.RECOVER,
                reason + "; no automatic resend, no duplicate debit", false, true,
                List.of(intent.operationId()), visibleState(intent));
        recoveries.put(recoveryId, record);
        TransactionResult result = new TransactionResult(intent.operationId(), intent.taskId(),
                TransactionResult.Status.INDETERMINATE, TransactionPhase.RECOVER,
                reason + "; isolated, no auto resend", List.of(), recoveryId);
        completed.put(intent.operationId(), result);
        operations.put(intent.operationId(), new OperationRecord(intent.operationId(),
                intent.taskId(), intent.type(),
                List.of(TransactionPhase.VALIDATE, TransactionPhase.PREPARE,
                        TransactionPhase.RECOVER),
                TransactionResult.Status.INDETERMINATE, result.detail()));
        return record;
    }

    private String visibleState(Tx tx) {
        return visibleState(tx.before.keySet());
    }

    private String visibleState(UnsettledIntent intent) {
        return "last prepared intent " + intent.type() + " source=" + intent.source()
                + " destination=" + intent.destination() + " item=" + intent.itemId()
                + " count=" + intent.count();
    }

    private String visibleState(Set<PortItem> keys) {
        if (keys.isEmpty()) {
            return "no inventory delta observed";
        }
        StringBuilder builder = new StringBuilder();
        for (PortItem key : keys) {
            builder.append(key.ref()).append('{').append(key.item()).append('=')
                    .append(quantity(key.ref(), key.item())).append("} ");
        }
        return builder.toString().trim();
    }

    private TransactionResult finish(Tx tx, TransactionResult.Status status,
                                     TransactionPhase terminalPhase, String detail,
                                     String recoveryId) {
        tx.phase(terminalPhase);
        TransactionResult result = new TransactionResult(tx.intent.operationId(),
                tx.intent.taskId(), status, terminalPhase, detail, tx.entries, recoveryId);
        completed.put(tx.intent.operationId(), result);
        operations.put(tx.intent.operationId(), new OperationRecord(tx.intent.operationId(),
                tx.intent.taskId(), tx.intent.type(), List.copyOf(tx.phases), status, detail));
        return result;
    }

    private UnsettledIntent describe(SettlementIntent intent) {
        String source = "";
        String destination = "";
        String itemId = "";
        int count = 0;
        String reason = "";
        String expected = "";
        if (intent instanceof SettlementIntent.Transfer transfer) {
            source = transfer.source().toString();
            destination = transfer.destination().toString();
            itemId = transfer.itemId();
            count = transfer.count();
            reason = transfer.reason();
            expected = source + " -" + count + " " + itemId + "; "
                    + destination + " +" + count + " " + itemId;
        } else if (intent instanceof SettlementIntent.Reserve reserve) {
            source = PortRef.container(reserve.containerId()).toString();
            destination = "reserved";
            itemId = reserve.itemId();
            count = reserve.count();
            reason = reserve.reason();
            expected = "reserved +" + count + " " + itemId + " in "
                    + reserve.containerId();
        } else if (intent instanceof SettlementIntent.ReleaseReserve release) {
            Reservation reservation = reservations.get(release.reservationId());
            source = "reservation:" + release.reservationId();
            destination = "available";
            reason = release.reason();
            expected = "reserved -" + (reservation == null ? 0 : reservation.count())
                    + " " + (reservation == null ? "" : reservation.itemId());
        } else if (intent instanceof SettlementIntent.Debit debit) {
            source = debit.source().toString();
            destination = debit.destinationAccount();
            itemId = debit.itemId();
            count = debit.count();
            reason = debit.reason();
            expected = source + " -" + count + " " + itemId + "; account +"
                    + count + " " + debit.destinationAccount();
        } else if (intent instanceof SettlementIntent.Credit credit) {
            source = "source:" + credit.sourceRecordId();
            destination = credit.destination().toString();
            itemId = credit.itemId();
            count = credit.count();
            reason = credit.reason();
            expected = destination + " +" + count + " " + itemId + " from "
                    + credit.sourceRecordId();
        } else if (intent instanceof SettlementIntent.Craft craft) {
            source = craft.input().toString();
            destination = craft.output().toString();
            itemId = craft.recipeId();
            count = craft.batches();
            reason = craft.reason();
            expected = describeCraftExpectation(craft);
        } else if (intent instanceof SettlementIntent.Deposit deposit) {
            DepositObligation obligation = obligations.get(deposit.obligationId());
            source = PortRef.custody().toString();
            destination = deposit.destination().toString();
            if (obligation != null) {
                itemId = obligation.itemId();
                count = obligation.count();
            }
            reason = deposit.reason();
            expected = "custody -" + count + " " + itemId + "; " + destination
                    + " +" + count + " " + itemId;
        }
        return new UnsettledIntent(intent.operationId(), intent.taskId(), intent.type(),
                source, destination, itemId, count, clock.now(), reason, expected,
                TransactionPhase.PREPARE);
    }

    private String describeCraftExpectation(SettlementIntent.Craft craft) {
        Recipe recipe = recipes.get(craft.recipeId());
        if (recipe == null) {
            return "unknown recipe " + craft.recipeId();
        }
        StringBuilder expected = new StringBuilder();
        appendExpected(expected, craft.input(), "-", scaled(recipe.inputs(), craft.batches()));
        appendExpected(expected, craft.input(), "-", scaled(recipe.fuel(), craft.batches()));
        appendExpected(expected, craft.output(), "+", scaled(recipe.outputs(), craft.batches()));
        appendExpected(expected, craft.output(), "+", scaled(recipe.remainders(), craft.batches()));
        return expected.toString().trim();
    }

    private static void appendExpected(StringBuilder expected, PortRef port, String sign,
                                       Map<String, Integer> items) {
        for (Map.Entry<String, Integer> entry : items.entrySet()) {
            expected.append(port).append(' ').append(sign).append(entry.getValue())
                    .append(' ').append(entry.getKey()).append("; ");
        }
    }

    // ------------------------------------------------------------------
    // External change, suspension, unload, death
    // ------------------------------------------------------------------

    public ExternalChangeResult playerTake(String containerId, String itemId, int count) {
        ContainerPort container = container(containerId);
        if (!container.isLoaded()) {
            throw new IllegalStateException("container not loaded: " + containerId);
        }
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        int removed = container.playerTake(itemId, count);
        List<String> invalidated = new ArrayList<>();
        List<String> replan = new ArrayList<>();
        if (container.quantity(itemId) < container.reserved(itemId)) {
            for (Reservation reservation : reservations.values()) {
                if (reservation.active()
                        && reservation.containerId().equals(containerId)
                        && reservation.itemId().equals(itemId)) {
                    reservation.mark(Reservation.Status.INVALIDATED,
                            "player removed reserved stock; reservation invalidated");
                    invalidated.add(reservation.reservationId());
                    needsReplan.add(reservation.taskId());
                    replan.add(reservation.taskId());
                    TaskSummary current = tasks.get(reservation.taskId());
                    if (current != null) {
                        tasks.put(reservation.taskId(), current.with(
                                TaskSummary.Status.WAITING_SUPPLY,
                                "reserved stock removed by player; replan supply"));
                    }
                }
            }
            int remainingReserved = container.reserved(itemId);
            if (remainingReserved > 0) {
                container.release(itemId, remainingReserved);
            }
        }
        return new ExternalChangeResult(containerId, itemId, count, removed,
                List.copyOf(invalidated), List.copyOf(replan));
    }

    public List<String> suspend(String taskId, ClaimToken token) {
        requireCurrentLease(taskId, token);
        List<String> released = new ArrayList<>();
        for (Reservation reservation : reservations.values()) {
            if (reservation.active() && reservation.taskId().equals(taskId)) {
                ContainerPort container = containers.get(reservation.containerId());
                if (container != null && container.isLoaded()) {
                    container.release(reservation.itemId(), reservation.count());
                }
                reservation.mark(Reservation.Status.RELEASED, "task suspended");
                released.add(reservation.reservationId());
            }
        }
        TaskSummary current = tasks.get(taskId);
        if (current != null) {
            tasks.put(taskId, current.with(TaskSummary.Status.SUSPENDED,
                    "suspended; backpack retained, container reservations released"));
        }
        needsReplan.remove(taskId);
        return List.copyOf(released);
    }

    public void resume(String taskId, ClaimToken token) {
        requireCurrentLease(taskId, token);
        TaskSummary current = tasks.get(taskId);
        if (current != null) {
            tasks.put(taskId, current.with(TaskSummary.Status.ACTIVE,
                    "resumed; re-reserve container stock if needed"));
        }
    }

    public void unloadCitizen(ClaimToken token) {
        Objects.requireNonNull(token, "token");
        long now = clock.now();
        unloads.put(token.taskId(), new Unload(token, now,
                now + unloadGraceTicks));
        loadedCitizens.remove(token.citizenId());
    }

    public List<UnloadResult> processUnloadExpiry() {
        List<UnloadResult> results = new ArrayList<>();
        for (Unload unload : List.copyOf(unloads.values())) {
            if (unload.reloaded || clock.now() < unload.deadline) {
                continue;
            }
            unloads.remove(unload.token.taskId());
            activeLeases.remove(unload.token.taskId());
            loadedCitizens.remove(unload.token.citizenId());
            List<String> released = new ArrayList<>();
            for (Reservation reservation : reservations.values()) {
                if (reservation.active() && reservation.taskId().equals(unload.token.taskId())) {
                    ContainerPort container = containers.get(reservation.containerId());
                    if (container != null && container.isLoaded()) {
                        container.release(reservation.itemId(), reservation.count());
                    }
                    reservation.mark(Reservation.Status.RELEASED, "unload grace expired");
                    released.add(reservation.reservationId());
                }
            }
            List<String> createdDeposits = moveBackpackToCustody(unload.token,
                    "unload grace expired");
            TaskSummary current = tasks.get(unload.token.taskId());
            if (current != null) {
                tasks.put(unload.token.taskId(), current.with(TaskSummary.Status.UNLOADED,
                        "lease revoked after " + unloadGraceTicks + "-tick unload grace"));
            }
            results.add(new UnloadResult(unload.token.taskId(), unload.token.citizenId(),
                    clock.now(), List.copyOf(released), List.copyOf(createdDeposits)));
        }
        return results;
    }

    public List<DepositObligation> reloadCitizen(String citizenId) {
        if (citizenId == null || citizenId.isBlank()) {
            throw new IllegalArgumentException("citizenId must not be blank");
        }
        loadedCitizens.add(citizenId);
        for (Unload unload : List.copyOf(unloads.values())) {
            if (unload.token.citizenId().equals(citizenId)) {
                unload.reloaded = true;
                unloads.remove(unload.token.taskId());
            }
        }
        List<DepositObligation> open = new ArrayList<>();
        for (DepositObligation obligation : obligations.values()) {
            if (!obligation.open()) {
                continue;
            }
            TaskSummary summary = tasks.get(obligation.taskId());
            if (summary != null && summary.citizenId().equals(citizenId)) {
                open.add(obligation);
            }
        }
        return List.copyOf(open);
    }

    public List<DepositObligation> abandon(String taskId, ClaimToken token) {
        requireCurrentLease(taskId, token);
        releaseReservations(taskId, "task abandoned");
        List<String> created = moveBackpackToCustody(token, "task abandoned");
        activeLeases.remove(taskId);
        TaskSummary current = tasks.get(taskId);
        if (current != null) {
            tasks.put(taskId, current.with(TaskSummary.Status.CANCELLED,
                    "abandoned; material held as DEPOSIT_ITEM"));
        }
        List<DepositObligation> result = new ArrayList<>();
        for (String id : created) {
            DepositObligation obligation = obligations.get(id);
            if (obligation != null) {
                result.add(obligation);
            }
        }
        return List.copyOf(result);
    }

    public List<String> recordDeathDrops(String taskId, ClaimToken token) {
        requireCurrentLease(taskId, token);
        releaseReservations(taskId, "death");
        BackpackPort backpack = backpacks.get(token.citizenId());
        List<String> dropIds = new ArrayList<>();
        if (backpack != null) {
            for (Map.Entry<String, Integer> entry : backpack.contents().entrySet()) {
                String dropId = drops.track(taskId, entry.getKey(), entry.getValue(),
                        clock.now(), "death drop tracked");
                ledger.debit("death:" + taskId + ":" + (++unloadSequence), taskId,
                        backpack.inventory(), "drop:" + dropId, entry.getKey(),
                        entry.getValue(), clock.now(), "death drop tracked");
                dropIds.add(dropId);
            }
        }
        activeLeases.remove(taskId);
        TaskSummary current = tasks.get(taskId);
        if (current != null) {
            tasks.put(taskId, current.with(TaskSummary.Status.CANCELLED,
                    "death; materials tracked as drops, no auto resend"));
        }
        return List.copyOf(dropIds);
    }

    private void releaseReservations(String taskId, String reason) {
        for (Reservation reservation : reservations.values()) {
            if (reservation.active() && reservation.taskId().equals(taskId)) {
                ContainerPort container = containers.get(reservation.containerId());
                if (container != null && container.isLoaded()) {
                    container.release(reservation.itemId(), reservation.count());
                }
                reservation.mark(Reservation.Status.RELEASED, reason);
            }
        }
    }

    private List<String> moveBackpackToCustody(ClaimToken token, String reason) {
        BackpackPort backpack = backpacks.get(token.citizenId());
        List<String> obligationIds = new ArrayList<>();
        if (backpack == null) {
            return obligationIds;
        }
        Map<String, Integer> contents = backpack.contents();
        for (Map.Entry<String, Integer> entry : contents.entrySet()) {
            String ledgerId = "unload:" + token.taskId() + ":" + (++unloadSequence);
            ledger.transfer(ledgerId, token.taskId(), backpack.inventory(), custody,
                    entry.getKey(), entry.getValue(), clock.now(), reason);
            DepositObligation obligation = createDepositObligation(token.taskId(),
                    entry.getKey(), entry.getValue(), "", reason
                            + ": offline material held in settlement custody");
            obligationIds.add(obligation.obligationId());
        }
        return obligationIds;
    }

    private void requireCurrentLease(String taskId, ClaimToken token) {
        ClaimToken current = activeLeases.get(taskId);
        if (current == null || !current.equals(token)) {
            throw new IllegalStateException("stale token for task " + taskId);
        }
        if (clock.now() >= token.leaseExpireTick()) {
            throw new IllegalStateException("lease expired for task " + taskId);
        }
    }

    public List<String> onContainerLoaded(String containerId) {
        ContainerPort container = container(containerId);
        container.setLoaded(true);
        List<String> invalidated = new ArrayList<>();
        for (Reservation reservation : reservations.values()) {
            if (!reservation.active() || !reservation.containerId().equals(containerId)) {
                continue;
            }
            if (container.available(reservation.itemId()) < reservation.count()) {
                reservation.mark(Reservation.Status.INVALIDATED,
                        "deferred reservation no longer covered after container load");
                needsReplan.add(reservation.taskId());
                TaskSummary current = tasks.get(reservation.taskId());
                if (current != null) {
                    tasks.put(reservation.taskId(), current.with(
                            TaskSummary.Status.WAITING_SUPPLY,
                            "loaded stock cannot cover reservation; replan"));
                }
                invalidated.add(reservation.reservationId());
            } else {
                container.reserve(reservation.itemId(), reservation.count());
            }
        }
        return List.copyOf(invalidated);
    }

    public void markContainerUnloaded(String containerId) {
        container(containerId).setLoaded(false);
    }

    // ------------------------------------------------------------------
    // Cooldown and failure indexing
    // ------------------------------------------------------------------

    public FailureCooldownRecord recordFailure(String targetKey, String reason, long baseTicks) {
        if (targetKey == null || targetKey.isBlank()) {
            throw new IllegalArgumentException("targetKey must not be blank");
        }
        if (baseTicks <= 0L) {
            throw new IllegalArgumentException("baseTicks must be positive");
        }
        String safeReason = reason == null ? "" : reason;
        String key = targetKey + "|" + safeReason + "|" + worldVersion;
        FailureCooldownRecord previous = cooldowns.get(key);
        int failures = previous == null ? 1 : previous.failures() + 1;
        long multiplier = Math.min(failures, 10);
        long duration = baseTicks * multiplier;
        long until = clock.now() + duration;
        FailureCooldownRecord record = new FailureCooldownRecord(key, targetKey, safeReason,
                worldVersion, failures, until);
        cooldowns.put(key, record);
        return record;
    }

    public boolean isCooling(String targetKey, String reason) {
        String safeReason = reason == null ? "" : reason;
        String key = targetKey + "|" + safeReason + "|" + worldVersion;
        FailureCooldownRecord record = cooldowns.get(key);
        return record != null && clock.now() < record.untilTick();
    }

    public void clearCooldown(String targetKey, String reason) {
        String safeReason = reason == null ? "" : reason;
        cooldowns.remove(targetKey + "|" + safeReason + "|" + worldVersion);
    }

    // ------------------------------------------------------------------
    // Inventory helpers
    // ------------------------------------------------------------------

    private ItemInventory inventory(PortRef ref) {
        return switch (ref.kind()) {
            case CONTAINER -> container(ref.id()).inventory();
            case BACKPACK -> backpack(ref.id()).inventory();
            case CUSTODY -> custody;
        };
    }

    private int quantity(PortRef ref, String itemId) {
        return inventory(ref).quantity(itemId);
    }

    private void remember(Tx tx, PortRef ref, String itemId) {
        tx.before.putIfAbsent(new PortItem(ref, itemId), quantity(ref, itemId));
    }

    // ------------------------------------------------------------------
    // Persistence hooks (PersistStore serializes these records)
    // ------------------------------------------------------------------

    PersistedState persistState() {
        List<PendingUnload> pendingUnloads = new ArrayList<>();
        for (Unload unload : unloads.values()) {
            pendingUnloads.add(new PendingUnload(unload.token, unload.unloadedAt,
                    unload.deadline, unload.reloaded));
        }
        List<TransactionResult> allResults = new ArrayList<>(completed.values());
        int tombstoneCapacity = Math.max(8, ledger.capacity());
        int firstRecent = Math.max(0, allResults.size() - tombstoneCapacity);
        List<TransactionResult> recentResults = List.copyOf(
                allResults.subList(firstRecent, allResults.size()));
        return new PersistedState(worldVersion, clock.now(),
                List.copyOf(tasks.values()),
                List.copyOf(activeLeases.values()),
                List.copyOf(loadedCitizens),
                List.copyOf(reservations.values()),
                List.copyOf(obligations.values()),
                List.copyOf(unsettled.values()),
                List.copyOf(cooldowns.values()),
                pendingUnloads,
                recentResults,
                new LinkedHashMap<>(custody.snapshot()));
    }

    LoadReport restoreState(PersistedState state) {
        Objects.requireNonNull(state, "state");
        completed.clear();
        operations.clear();
        recoveries.clear();
        isolatedOperations.clear();
        isolatedTasks.clear();
        needsReplan.clear();
        unloads.clear();
        tasks.clear();
        reservations.clear();
        obligations.clear();
        unsettled.clear();
        cooldowns.clear();
        activeLeases.clear();
        loadedCitizens.clear();
        ledger.reset();

        clock.set(state.clockTick());
        worldVersion = state.worldVersion();
        custody = new ItemInventory("custody");
        for (Map.Entry<String, Integer> entry : state.custody().entrySet()) {
            if (entry.getValue() > 0) {
                custody.add(entry.getKey(), entry.getValue());
            }
        }
        for (TaskSummary task : state.tasks()) {
            tasks.put(task.taskId(), task);
        }
        for (ClaimToken token : state.leases()) {
            activeLeases.put(token.taskId(), token);
        }
        loadedCitizens.addAll(state.loadedCitizens());
        for (Reservation reservation : state.reservations()) {
            reservations.put(reservation.reservationId(), reservation);
        }
        for (DepositObligation obligation : state.obligations()) {
            obligations.put(obligation.obligationId(), obligation);
        }
        depositSequence = nextSequence("deposit-", obligations.keySet());
        for (UnsettledIntent intent : state.unsettledIntents()) {
            unsettled.put(intent.operationId(), intent);
        }
        for (FailureCooldownRecord cooldown : state.cooldowns()) {
            cooldowns.put(cooldown.key(), cooldown);
        }
        for (PendingUnload pending : state.pendingUnloads()) {
            unloads.put(pending.token().taskId(), new Unload(pending.token(),
                    pending.unloadedAt(), pending.deadline(), pending.reloaded()));
            if (pending.reloaded()) {
                loadedCitizens.add(pending.token().citizenId());
            } else {
                loadedCitizens.remove(pending.token().citizenId());
            }
        }
        for (TransactionResult result : state.recentResults()) {
            completed.put(result.operationId(), result);
            operations.put(result.operationId(), new OperationRecord(result.operationId(),
                    result.taskId(), "", List.of(TransactionPhase.VALIDATE, result.phase()),
                    result.status(), result.detail()));
        }
        for (TaskSummary task : tasks.values()) {
            if (task.status() == TaskSummary.Status.WAITING_SUPPLY) {
                needsReplan.add(task.taskId());
            }
        }

        int loadedReservations = 0;
        int deferredReservations = 0;
        int invalidatedReservations = 0;
        for (Reservation reservation : reservations.values()) {
            if (!reservation.active()) {
                continue;
            }
            ContainerPort container = containers.get(reservation.containerId());
            if (container == null || !container.isLoaded()) {
                deferredReservations++;
                continue;
            }
            if (container.available(reservation.itemId()) < reservation.count()) {
                reservation.mark(Reservation.Status.INVALIDATED,
                        "loaded stock no longer covers reservation; replan supply");
                needsReplan.add(reservation.taskId());
                TaskSummary current = tasks.get(reservation.taskId());
                if (current != null) {
                    tasks.put(reservation.taskId(), current.with(
                            TaskSummary.Status.WAITING_SUPPLY,
                            "loaded stock cannot cover reservation; replan"));
                }
                invalidatedReservations++;
            } else {
                container.reserve(reservation.itemId(), reservation.count());
                loadedReservations++;
            }
        }

        int indeterminate = 0;
        for (UnsettledIntent intent : List.copyOf(unsettled.values())) {
            isolate(intent, "snapshot contained unsettled intent; outcome unknown");
            indeterminate++;
        }

        return new LoadReport(tasks.size(), activeLeases.size(), reservations.size(),
                loadedReservations, deferredReservations, invalidatedReservations,
                obligations.size(), unsettled.size(), indeterminate, cooldowns.size(),
                unloads.size(), clock.now(), worldVersion);
    }

    // ------------------------------------------------------------------
    // Internal value types
    // ------------------------------------------------------------------

    public record ExternalChangeResult(
            String containerId,
            String itemId,
            int requested,
            int removed,
            List<String> invalidatedReservations,
            List<String> tasksNeedingReplan) {

        public ExternalChangeResult {
            invalidatedReservations = List.copyOf(invalidatedReservations);
            tasksNeedingReplan = List.copyOf(tasksNeedingReplan);
        }
    }

    public record UnloadResult(
            String taskId,
            String citizenId,
            long tick,
            List<String> releasedReservations,
            List<String> createdDepositObligations) {

        public UnloadResult {
            releasedReservations = List.copyOf(releasedReservations);
            createdDepositObligations = List.copyOf(createdDepositObligations);
        }
    }

    public record LoadReport(
            int tasks,
            int leases,
            int reservations,
            int loadedReservations,
            int deferredReservations,
            int invalidatedReservations,
            int obligations,
            int unsettledIntents,
            int indeterminateOperations,
            int cooldowns,
            int pendingUnloads,
            long clockTick,
            long worldVersion) {
    }

    record PendingUnload(ClaimToken token, long unloadedAt, long deadline, boolean reloaded) {
    }

    record PersistedState(
            long worldVersion,
            long clockTick,
            List<TaskSummary> tasks,
            List<ClaimToken> leases,
            List<String> loadedCitizens,
            List<Reservation> reservations,
            List<DepositObligation> obligations,
            List<UnsettledIntent> unsettledIntents,
            List<FailureCooldownRecord> cooldowns,
            List<PendingUnload> pendingUnloads,
            List<TransactionResult> recentResults,
            Map<String, Integer> custody) {
    }

    private record PortItem(PortRef ref, String item) {
    }

    private record Applied(LedgerEntry entry, PortRef source, PortRef destination,
                           String itemId, int count) {
    }

    private record Allocation(PortRef destination, String itemId, int count) {
    }

    private record ReservationAdjustment(String reservationId, int consumed,
                                         int previousCount, Reservation.Status previousStatus,
                                         String containerId, String itemId) {
    }

    private static final class Unload {
        private final ClaimToken token;
        private final long unloadedAt;
        private final long deadline;
        private boolean reloaded;

        private Unload(ClaimToken token, long unloadedAt, long deadline) {
            this(token, unloadedAt, deadline, false);
        }

        private Unload(ClaimToken token, long unloadedAt, long deadline, boolean reloaded) {
            this.token = token;
            this.unloadedAt = unloadedAt;
            this.deadline = deadline;
            this.reloaded = reloaded;
        }
    }

    private static final class Tx {
        private final SettlementIntent intent;
        private final List<TransactionPhase> phases = new ArrayList<>();
        private final List<LedgerEntry> entries = new ArrayList<>();
        private final List<Applied> applied = new ArrayList<>();
        private final Map<PortItem, Integer> before = new LinkedHashMap<>();
        private final Map<PortItem, Integer> expected = new LinkedHashMap<>();
        private final List<String> createdObligations = new ArrayList<>();
        private final List<String> completedObligations = new ArrayList<>();
        private final List<String> createdReservations = new ArrayList<>();
        private final List<ReservationAdjustment> reservationAdjustments = new ArrayList<>();
        private final List<String> consumedProvenance = new ArrayList<>();
        private int lineSequence;
        private int mutations;

        private Tx(SettlementIntent intent) {
            this.intent = intent;
        }

        private void phase(TransactionPhase phase) {
            if (phases.isEmpty() || phases.get(phases.size() - 1) != phase) {
                phases.add(phase);
            }
        }

        private void expect(PortRef ref, String itemId, int delta) {
            PortItem key = new PortItem(ref, itemId);
            expected.merge(key, delta, Integer::sum);
        }
    }
}
