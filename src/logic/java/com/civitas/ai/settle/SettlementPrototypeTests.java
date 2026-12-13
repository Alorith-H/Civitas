package com.civitas.ai.settle;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.LedgerEntry;
import com.civitas.ai.core.SchemaVersion;
import com.civitas.ai.core.UnsupportedSchemaVersionException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Standalone pure-JDK tests for the step-4 settlement, persistence and
 * fault-injection prototype. No JUnit, Minecraft, NeoForge or game client is
 * used.
 */
public final class SettlementPrototypeTests {

    private static final String STONE = "minecraft:stone";
    private static final String LOG = "minecraft:oak_log";
    private static final String COAL = "minecraft:coal";
    private static final String PLANKS = "minecraft:oak_planks";
    private static final String SCRAP = "minecraft:wood_scrap";

    private static int checks;
    private static int passedGroups;
    private static int failedGroups;

    private SettlementPrototypeTests() {
    }

    public static void main(String[] args) {
        System.out.println("Civitas pure-logic settlement/persistence/fault tests (step 4)");
        run("1. partial COMMIT -> RECOVER, compensated, no blind replay",
                SettlementPrototypeTests::testPartialCommitRecovery);
        run("2. same operationId replay is idempotent and returns prior result",
                SettlementPrototypeTests::testIdempotentReplay);
        run("3. player removes reserved stock -> reservation invalidated, replan",
                SettlementPrototypeTests::testPlayerTakesReserved);
        run("4. stale/expired lease rejected with no inventory or ledger change",
                SettlementPrototypeTests::testStaleLease);
        run("5. unknown/older SchemaVersion rejected without overwrite",
                SettlementPrototypeTests::testUnknownSchema);
        run("6. unload grace expiry releases lease and registers custody",
                SettlementPrototypeTests::testUnloadGrace);
        run("7. crash uncertainty is isolated as INDETERMINATE, never auto-resend",
                SettlementPrototypeTests::testCrashIsolation);
        run("8. craft preflight failure consumes nothing; success is ledgered",
                SettlementPrototypeTests::testCraftPreflightAndSuccess);
        run("9. full backpack -> DEPOSIT_ITEM obligation, no item loss",
                SettlementPrototypeTests::testBackpackFullDeposit);
        run("10. bounded ledger ring; records and unsettled intent round-trip",
                SettlementPrototypeTests::testRingAndPersistence);
        run("11. suspend keeps backpack materials and releases container reserve",
                SettlementPrototypeTests::testSuspend);
        run("12. CREDIT without a legal provenance is rejected",
                SettlementPrototypeTests::testCreditRequiresProvenance);
        run("13. death leaves tracked drops, not silent item deletion",
                SettlementPrototypeTests::testDeathDrops);
        run("14. unloaded container defers reservation validation until load",
                SettlementPrototypeTests::testDeferredContainerLoad);

        System.out.printf("RESULT: %d groups passed, %d failed, %d assertions%n",
                passedGroups, failedGroups, checks);
        if (failedGroups > 0) {
            System.exit(1);
        }
    }

    private static void run(String name, Runnable body) {
        int start = checks;
        try {
            body.run();
            passedGroups++;
            System.out.printf("[PASS] %-72s (%d checks)%n", name, checks - start);
        } catch (Throwable failure) {
            failedGroups++;
            System.out.printf("[FAIL] %-72s (%d checks)%n", name, checks - start);
            failure.printStackTrace(System.out);
        }
    }

    private static void testPartialCommitRecovery() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 16);
        BackpackPort backpack = new BackpackPort("builder-1", 8,
                Map.of(LOG, 2, COAL, 1));
        service.registerBackpack(backpack);
        service.registerRecipe(planksRecipe());
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);

        SettlementIntent.Craft craft = new SettlementIntent.Craft("craft-recover-1",
                token, "test:planks", PortRef.backpack("builder-1"),
                PortRef.backpack("builder-1"), 1, "craft planks");
        service.faults().failCommitAfter(1);
        TransactionResult result = service.execute(craft);

        checkEquals(TransactionResult.Status.RECOVER, result.status(), "partial commit recovers");
        checkEquals(TransactionPhase.RECOVER, result.phase(), "terminal phase is RECOVER");
        checkEquals(2, result.ledgerEntries().size(), "debit + compensating credit ledgered");
        check(result.ledgerEntries().stream().anyMatch(entry ->
                        entry.reason().contains("RECOVER")),
                "compensation entry is explicit");
        checkEquals(2, backpack.quantity(LOG), "log debit was compensated");
        checkEquals(1, backpack.quantity(COAL), "fuel untouched");
        checkEquals(0, backpack.quantity(PLANKS), "no output after partial failure");
        checkEquals(0, backpack.quantity(SCRAP), "no remainder after partial failure");
        checkEquals(1, service.recoveryRecords().size(), "one recovery record");
        RecoveryRecord recovery = service.recoveryRecords().get(0);
        check(recovery.compensated(), "recovery says compensated");
        check(!recovery.isolated(), "recovery did not isolate");
        checkEquals(List.of(TransactionPhase.VALIDATE, TransactionPhase.PREPARE,
                        TransactionPhase.COMMIT, TransactionPhase.RECOVER),
                service.operation("craft-recover-1").phases(), "phase history");

        int ledgerBeforeReplay = service.ledgerEntries().size();
        TransactionResult replay = service.execute(craft);
        check(replay == result, "replay returns the cached result object");
        checkEquals(TransactionResult.Status.RECOVER, replay.status(), "replay status unchanged");
        checkEquals(ledgerBeforeReplay, service.ledgerEntries().size(),
                "replay adds no ledger lines");
        checkEquals(2, backpack.quantity(LOG), "replay does not re-debit");
        checkEquals(0, backpack.quantity(PLANKS), "replay does not fabricate output");
    }

    private static void testIdempotentReplay() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 16);
        service.registerContainer(new ContainerPort("crate", Map.of(STONE, 5)));
        service.registerBackpack(new BackpackPort("builder-1", 8));
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);

        SettlementIntent.Transfer transfer = new SettlementIntent.Transfer("transfer-1",
                token, PortRef.container("crate"), PortRef.backpack("builder-1"),
                STONE, 3, "deliver stone");
        TransactionResult first = service.execute(transfer);

        checkEquals(TransactionResult.Status.COMMITTED, first.status(), "transfer committed");
        checkEquals(TransactionPhase.SETTLE, first.phase(), "transfer settled");
        checkEquals(2, service.container("crate").quantity(STONE), "source debited once");
        checkEquals(3, service.backpack("builder-1").quantity(STONE), "destination credited once");
        checkEquals(1, service.ledgerEntries().size(), "one ledger entry");
        checkEquals(List.of(TransactionPhase.VALIDATE, TransactionPhase.PREPARE,
                        TransactionPhase.COMMIT, TransactionPhase.VERIFY, TransactionPhase.SETTLE),
                service.operation("transfer-1").phases(), "full phase pipeline");
        check(service.unsettledIntents().isEmpty(), "settled intent cleared");

        TransactionResult replay = service.execute(transfer);
        check(replay == first, "replay returns the existing result");
        checkEquals(2, service.container("crate").quantity(STONE), "replay source unchanged");
        checkEquals(3, service.backpack("builder-1").quantity(STONE), "replay dest unchanged");
        checkEquals(1, service.ledgerEntries().size(), "replay adds no ledger entry");

        SettlementIntent.Transfer changed = new SettlementIntent.Transfer("transfer-1",
                token, PortRef.container("crate"), PortRef.backpack("builder-1"),
                STONE, 1, "different payload, same operation id");
        TransactionResult changedReplay = service.execute(changed);
        check(changedReplay == first, "operationId alone determines idempotency");
        checkEquals(2, service.container("crate").quantity(STONE),
                "different payload replay cannot debit");
        checkEquals(3, service.backpack("builder-1").quantity(STONE),
                "different payload replay cannot credit");
    }

    private static void testPlayerTakesReserved() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 16);
        ContainerPort crate = new ContainerPort("crate", Map.of(STONE, 5));
        service.registerContainer(crate);
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);

        TransactionResult reserveResult = service.execute(new SettlementIntent.Reserve(
                "reserve-1", token, "crate", STONE, 5, "reserve all stone"));
        checkEquals(TransactionResult.Status.COMMITTED, reserveResult.status(), "reserve committed");
        checkEquals(5, crate.reserved(STONE), "all stone reserved");
        checkEquals(0, crate.available(STONE), "available is zero");
        Reservation reservation = service.reservation("reserve-1");
        check(reservation != null && reservation.active(), "reservation active");

        WorldTransactionService.ExternalChangeResult change = service.playerTake("crate", STONE, 3);
        checkEquals(3, change.removed(), "player removed three");
        checkEquals(2, crate.quantity(STONE), "container now has two");
        checkEquals(0, crate.reserved(STONE), "stale reservation released from bucket");
        checkEquals(2, crate.available(STONE), "two freely available after replan");
        checkEquals(Reservation.Status.INVALIDATED, reservation.status(),
                "reservation cleanly invalidated");
        check(change.invalidatedReservations().contains("reserve-1"),
                "invalidation reported");
        check(service.needsReplan().contains("task-1"), "task needs replan");
        checkEquals(TaskSummary.Status.WAITING_SUPPLY, service.task("task-1").status(),
                "task waits for supply, not stuck");

        TransactionResult reserveAgain = service.execute(new SettlementIntent.Reserve(
                "reserve-2", token, "crate", STONE, 2, "reserve remaining stone"));
        checkEquals(TransactionResult.Status.COMMITTED, reserveAgain.status(),
                "replan can reserve remaining stock");
        checkEquals(0, crate.available(STONE), "remaining stock reserved");

        TransactionResult released = service.execute(new SettlementIntent.ReleaseReserve(
                "release-2", token, "reserve-2", "release explicit reservation"));
        checkEquals(TransactionResult.Status.COMMITTED, released.status(),
                "explicit RELEASE_RESERVE committed");
        checkEquals(Reservation.Status.RELEASED, service.reservation("reserve-2").status(),
                "reservation released");
        checkEquals(2, crate.available(STONE), "released stock available again");
        checkEquals(0, service.ledgerEntries().size(),
                "reservation release is not an item movement");
    }

    private static void testStaleLease() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 16);
        ContainerPort crate = new ContainerPort("crate", Map.of(STONE, 5));
        service.registerContainer(crate);
        service.registerBackpack(new BackpackPort("builder-1", 8));
        ClaimToken oldToken = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(oldToken);
        ClaimToken currentToken = token("task-1", "builder-1", 2L, 0L, 10_000L);
        service.registerLease(currentToken);

        SettlementIntent.Transfer stale = new SettlementIntent.Transfer("stale-transfer",
                oldToken, PortRef.container("crate"), PortRef.backpack("builder-1"),
                STONE, 2, "stale callback");
        TransactionResult staleResult = service.execute(stale);
        checkEquals(TransactionResult.Status.STALE_TOKEN, staleResult.status(),
                "old epoch rejected");
        checkEquals(5, crate.quantity(STONE), "stale token does not debit");
        checkEquals(0, service.backpack("builder-1").quantity(STONE),
                "stale token does not credit");
        checkEquals(0, service.ledgerEntries().size(), "stale token writes no ledger");
        checkEquals(List.of(TransactionPhase.VALIDATE),
                service.operation("stale-transfer").phases(), "stale stops at VALIDATE");

        clock.advance(10_000L);
        SettlementIntent expired = new SettlementIntent.Transfer("expired-transfer",
                currentToken, PortRef.container("crate"), PortRef.backpack("builder-1"),
                STONE, 2, "expired lease");
        TransactionResult expiredResult = service.execute(expired);
        checkEquals(TransactionResult.Status.STALE_TOKEN, expiredResult.status(),
                "expired lease rejected");
        checkEquals(5, crate.quantity(STONE), "expired lease does not debit");
        checkEquals(0, service.ledgerEntries().size(), "expired lease writes no ledger");
    }

    private static void testUnknownSchema() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 16);
        service.registerContainer(new ContainerPort("crate", Map.of(STONE, 4)));
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);
        PersistStore store = new PersistStore();
        String saved = store.save(service);
        check(saved.startsWith("1.0\n"), "current schema written");

        WorldTransactionService loaded = new WorldTransactionService(new FakeClock(), 16);
        loaded.registerContainer(new ContainerPort("crate", Map.of(STONE, 4)));
        String unknownNewer = saved.replaceFirst("^1\\.0", "99.0");
        expectThrows(UnsupportedSchemaVersionException.class,
                () -> store.load(loaded, unknownNewer), "newer schema rejected");
        check(loaded.activeTasks().isEmpty(), "rejected load touched no task state");
        checkEquals(4, loaded.container("crate").quantity(STONE),
                "rejected load touched no inventory");

        String unknownOlder = saved.replaceFirst("^1\\.0", "0.9");
        expectThrows(UnsupportedSchemaVersionException.class,
                () -> store.load(loaded, unknownOlder), "older schema rejected");
        check(loaded.activeTasks().isEmpty(), "older schema also left state untouched");
        checkEquals("1.0", SchemaVersion.CURRENT.toToken(), "supported schema remains current");
        check(saved.startsWith("1.0\n"), "rejected reads did not overwrite the saved document");
    }

    private static void testUnloadGrace() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 32);
        ContainerPort crate = new ContainerPort("crate", Map.of(STONE, 5));
        BackpackPort backpack = new BackpackPort("builder-1", 8, Map.of(STONE, 1));
        service.registerContainer(crate);
        service.registerBackpack(backpack);
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);
        service.execute(new SettlementIntent.Reserve("reserve-unload", token, "crate",
                STONE, 2, "reserve for build"));

        service.unloadCitizen(token);
        check(service.processUnloadExpiry().isEmpty(), "no expiry before grace");
        TransactionResult blocked = service.execute(new SettlementIntent.Transfer(
                "blocked-while-unloaded", token, PortRef.container("crate"),
                PortRef.backpack("builder-1"), STONE, 1, "unloaded citizen"));
        checkEquals(TransactionResult.Status.BLOCKED, blocked.status(),
                "unloaded citizen cannot advance");
        checkEquals(5, crate.quantity(STONE), "blocked action did not debit");
        checkEquals(1, backpack.quantity(STONE), "blocked action did not move backpack items");

        clock.advance(399L);
        check(service.processUnloadExpiry().isEmpty(), "still inside 400-tick grace");
        check(service.reservation("reserve-unload").active(), "reservation still active in grace");
        checkEquals(2, crate.reserved(STONE), "reserved bucket unchanged in grace");

        clock.advance(1L);
        List<WorldTransactionService.UnloadResult> expired = service.processUnloadExpiry();
        checkEquals(1, expired.size(), "grace expiry handled once");
        check(expired.get(0).releasedReservations().contains("reserve-unload"),
                "reservation released at expiry");
        checkEquals(0, crate.reserved(STONE), "container reservation bucket cleared");
        checkEquals(5, crate.quantity(STONE), "container stock not deleted");
        checkEquals(0, backpack.quantity(STONE), "offline backpack material moved to custody");
        checkEquals(1, service.custodyQuantity(STONE), "custody holds the exact amount");
        checkEquals(1, service.depositObligations().size(), "DEPOSIT_ITEM obligation registered");
        DepositObligation obligation = service.depositObligations().get(0);
        checkEquals(STONE, obligation.itemId(), "obligation item");
        checkEquals(1, obligation.count(), "obligation count");
        check(obligation.open(), "obligation remains open for deposit");
        checkEquals(TaskSummary.Status.UNLOADED, service.task("task-1").status(),
                "task summary says unloaded");
        checkEquals(6, service.custodyQuantity(STONE) + crate.quantity(STONE)
                + backpack.quantity(STONE), "material conserved (5+1)");
        checkEquals(TransactionResult.Status.STALE_TOKEN,
                service.execute(new SettlementIntent.Transfer("after-unload", token,
                        PortRef.container("crate"), PortRef.backpack("builder-1"),
                        STONE, 1, "old lease")).status(), "expired lease can no longer act");
        check(!service.reloadCitizen("builder-1").isEmpty(),
                "reload returns open custody obligations");
        check(service.citizenLoaded("builder-1"), "reload marks the citizen loaded");
    }

    private static void testCrashIsolation() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 16);
        BackpackPort backpack = new BackpackPort("builder-2", 8, Map.of(LOG, 2, COAL, 1));
        service.registerBackpack(backpack);
        service.registerRecipe(planksRecipe());
        ClaimToken token = token("task-crash", "builder-2", 1L, 0L, 10_000L);
        service.registerLease(token);

        SettlementIntent.Craft craft = new SettlementIntent.Craft("craft-crash",
                token, "test:planks", PortRef.backpack("builder-2"),
                PortRef.backpack("builder-2"), 1, "crash test");
        service.faults().crashCommitAfter(1);
        TransactionResult result = service.execute(craft);
        checkEquals(TransactionResult.Status.INDETERMINATE, result.status(),
                "crash outcome is INDETERMINATE");
        checkEquals(TransactionPhase.RECOVER, result.phase(), "crash result phase");
        checkEquals(0, backpack.quantity(LOG), "already-applied debit remains visible");
        checkEquals(1, backpack.quantity(COAL), "unapplied fuel remains");
        checkEquals(0, backpack.quantity(PLANKS), "no auto output");
        checkEquals(1, service.unsettledIntents().size(), "unsettled intent retained");
        check(service.isolatedTasks().contains("task-crash"), "task isolated");
        check(service.isolatedOperations().contains("craft-crash"), "operation isolated");
        checkEquals(TaskSummary.Status.INDETERMINATE, service.task("task-crash").status(),
                "task summary marks uncertainty");
        RecoveryRecord recovery = service.recoveryRecords().get(0);
        check(recovery.isolated(), "recovery record isolated");
        check(!recovery.compensated(), "crash is not silently compensated");
        check(recovery.uncertainOperationIds().contains("craft-crash"),
                "uncertain operation range reported");
        int ledgerSize = service.ledgerEntries().size();

        check(service.recoverFromCrash().isEmpty(), "already-isolated crash not re-processed");
        checkEquals(ledgerSize, service.ledgerEntries().size(), "recoverFromCrash adds no ledger");
        checkEquals(0, backpack.quantity(LOG), "recoverFromCrash does not restore silently");
        checkEquals(0, backpack.quantity(PLANKS), "recoverFromCrash does not auto-complete");
        checkEquals(1, service.unsettledIntents().size(), "intent stays isolated for manual review");

        TransactionResult replay = service.execute(craft);
        check(replay == result, "replay returns the indeterminate result");
        checkEquals(ledgerSize, service.ledgerEntries().size(), "replay adds no ledger");
        checkEquals(0, backpack.quantity(LOG), "replay does not re-debit");
        checkEquals(0, backpack.quantity(PLANKS), "replay does not fabricate output");
    }

    private static void testCraftPreflightAndSuccess() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 32);
        service.registerBackpack(new BackpackPort("builder-1", 8, Map.of(LOG, 1, COAL, 1)));
        service.registerRecipe(planksRecipe());
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);

        SettlementIntent.Craft invalid = new SettlementIntent.Craft("craft-invalid",
                token, "test:planks", PortRef.backpack("builder-1"),
                PortRef.backpack("builder-1"), 1, "missing logs");
        TransactionResult rejected = service.execute(invalid);
        checkEquals(TransactionResult.Status.REJECTED, rejected.status(),
                "invalid recipe is rejected");
        checkEquals(1, service.backpack("builder-1").quantity(LOG),
                "rejected craft keeps input");
        checkEquals(1, service.backpack("builder-1").quantity(COAL),
                "rejected craft keeps fuel");
        checkEquals(0, service.backpack("builder-1").quantity(PLANKS),
                "rejected craft makes no output");
        checkEquals(0, service.ledgerEntries().size(), "rejected craft writes no ledger");
        checkEquals(List.of(TransactionPhase.VALIDATE),
                service.operation("craft-invalid").phases(), "preflight failure stops at VALIDATE");

        WorldTransactionService success = new WorldTransactionService(new FakeClock(), 32);
        BackpackPort backpack = new BackpackPort("builder-1", 8,
                Map.of(LOG, 2, COAL, 1));
        success.registerBackpack(backpack);
        success.registerRecipe(planksRecipe());
        ClaimToken successToken = token("task-1", "builder-1", 1L, 0L, 10_000L);
        success.registerLease(successToken);
        SettlementIntent.Craft craft = new SettlementIntent.Craft("craft-success",
                successToken, "test:planks", PortRef.backpack("builder-1"),
                PortRef.backpack("builder-1"), 1, "smelt planks");
        TransactionResult committed = success.execute(craft);

        checkEquals(TransactionResult.Status.COMMITTED, committed.status(), "craft committed");
        checkEquals(0, backpack.quantity(LOG), "logs consumed");
        checkEquals(0, backpack.quantity(COAL), "fuel consumed");
        checkEquals(4, backpack.quantity(PLANKS), "recipe output");
        checkEquals(1, backpack.quantity(SCRAP), "recipe remainder");
        checkEquals(4, committed.ledgerEntries().size(), "four ledger lines");
        checkEquals(2, sum(committed.ledgerEntries(), LedgerEntry.Action.DEBIT, LOG),
                "log debit is traceable");
        checkEquals(1, sum(committed.ledgerEntries(), LedgerEntry.Action.DEBIT, COAL),
                "fuel debit is traceable");
        checkEquals(4, sum(committed.ledgerEntries(), LedgerEntry.Action.CREDIT, PLANKS),
                "output credit is traceable");
        checkEquals(1, sum(committed.ledgerEntries(), LedgerEntry.Action.CREDIT, SCRAP),
                "remainder credit is traceable");
        check(committed.ledgerEntries().stream().allMatch(entry ->
                        entry.operationId().equals("craft-success")
                                || entry.operationId().startsWith("craft-success#")),
                "all lines carry the canonical operation prefix");
        check(success.unsettledIntents().isEmpty(), "successful craft clears unsettled intent");
        checkEquals(List.of(TransactionPhase.VALIDATE, TransactionPhase.PREPARE,
                        TransactionPhase.COMMIT, TransactionPhase.VERIFY, TransactionPhase.SETTLE),
                success.operation("craft-success").phases(), "craft full pipeline");

        TransactionResult debit = success.execute(new SettlementIntent.Debit(
                "debit-planks", successToken, PortRef.backpack("builder-1"),
                "crafting-consumption", PLANKS, 1, "consume one plank"));
        checkEquals(TransactionResult.Status.COMMITTED, debit.status(),
                "standalone DEBIT committed");
        checkEquals(3, backpack.quantity(PLANKS), "DEBIT consumed exactly one plank");
        checkEquals(5, success.ledgerEntries().size(), "DEBIT appends one ledger line");
        checkEquals(1, sum(success.ledgerEntries(), LedgerEntry.Action.DEBIT, PLANKS),
                "standalone DEBIT is traceable");
    }

    private static void testBackpackFullDeposit() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 32);
        BackpackPort full = new BackpackPort("builder-1", 2, Map.of(STONE, 2));
        ContainerPort depot = new ContainerPort("depot");
        service.registerBackpack(full);
        service.registerContainer(depot);
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);
        service.registerProvenance(new Provenance("gather-planks-1", Provenance.SourceKind.GATHER,
                "task-1", PLANKS, 3, 0L, "test gather record"));

        TransactionResult credit = service.execute(new SettlementIntent.Credit(
                "credit-full", token, PortRef.backpack("builder-1"), "gather-planks-1",
                PLANKS, 3, "produce planks"));
        checkEquals(TransactionResult.Status.COMMITTED, credit.status(),
                "credit committed into custody");
        checkEquals(2, full.quantity(STONE), "backpack contents unchanged");
        checkEquals(0, full.quantity(PLANKS), "backpack received no planks");
        checkEquals(3, service.custodyQuantity(PLANKS), "planks held in custody");
        checkEquals(1, service.depositObligations().size(), "DEPOSIT_ITEM created");
        DepositObligation obligation = service.depositObligations().get(0);
        check(obligation.open(), "deposit obligation open");
        checkEquals(PLANKS, obligation.itemId(), "obligation item");
        checkEquals(3, obligation.count(), "obligation count");
        checkEquals(1, credit.ledgerEntries().size(), "custody credit ledgered");

        TransactionResult reuse = service.execute(new SettlementIntent.Credit(
                "credit-reuse", token, PortRef.backpack("builder-1"), "gather-planks-1",
                PLANKS, 3, "reuse source"));
        checkEquals(TransactionResult.Status.REJECTED, reuse.status(),
                "consumed provenance cannot be reused");
        checkEquals(3, service.custodyQuantity(PLANKS), "reuse does not duplicate items");

        TransactionResult blockedDeposit = service.execute(new SettlementIntent.Deposit(
                "deposit-still-full", token, obligation.obligationId(),
                PortRef.backpack("builder-1"), "still full"));
        checkEquals(TransactionResult.Status.REJECTED, blockedDeposit.status(),
                "deposit into full backpack rejected");
        check(obligation.open(), "obligation remains open");

        TransactionResult deposit = service.execute(new SettlementIntent.Deposit(
                "deposit-to-depot", token, obligation.obligationId(),
                PortRef.container("depot"), "move to depot"));
        checkEquals(TransactionResult.Status.COMMITTED, deposit.status(), "deposit committed");
        checkEquals(0, service.custodyQuantity(PLANKS), "custody emptied");
        checkEquals(3, depot.quantity(PLANKS), "depot received material");
        checkEquals(DepositObligation.Status.COMPLETED, obligation.status(),
                "obligation completed");
        checkEquals(2, full.quantity(STONE), "backpack still intact");
    }

    private static void testRingAndPersistence() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 3);
        ContainerPort crate = new ContainerPort("crate", Map.of(STONE, 10));
        BackpackPort mainPack = new BackpackPort("builder-1", 10);
        BackpackPort crashPack = new BackpackPort("builder-2", 8, Map.of(LOG, 2, COAL, 1));
        BackpackPort depositPack = new BackpackPort("builder-3", 2, Map.of(STONE, 2));
        service.registerContainer(crate);
        service.registerBackpack(mainPack);
        service.registerBackpack(crashPack);
        service.registerBackpack(depositPack);
        service.registerRecipe(planksRecipe());

        ClaimToken mainToken = token("task-main", "builder-1", 1L, 0L, 10_000L);
        ClaimToken crashToken = token("task-crash", "builder-2", 1L, 0L, 10_000L);
        ClaimToken depositToken = token("task-deposit", "builder-3", 1L, 0L, 10_000L);
        service.registerLease(mainToken);
        service.registerLease(crashToken);
        service.registerLease(depositToken);

        for (int index = 1; index <= 5; index++) {
            TransactionResult transfer = service.execute(new SettlementIntent.Transfer(
                    "ring-transfer-" + index, mainToken, PortRef.container("crate"),
                    PortRef.backpack("builder-1"), STONE, 1, "ring test " + index));
            checkEquals(TransactionResult.Status.COMMITTED, transfer.status(),
                    "ring transfer " + index + " committed");
        }
        checkEquals(3, service.ledgerEntries().size(), "diagnostic ledger ring is bounded");
        checkEquals("ring-transfer-5",
                service.ledgerEntries().get(service.ledgerEntries().size() - 1).operationId(),
                "ring keeps newest entry");
        checkEquals(5, crate.quantity(STONE), "ring test source accounted");
        checkEquals(5, mainPack.quantity(STONE), "ring test destination accounted");

        service.execute(new SettlementIntent.Reserve("reserve-persist", mainToken, "crate",
                STONE, 2, "persist reservation"));
        service.registerProvenance(new Provenance("gather-deposit", Provenance.SourceKind.GATHER,
                "task-deposit", PLANKS, 1, 0L, "persist obligation"));
        service.execute(new SettlementIntent.Credit("credit-persist", depositToken,
                PortRef.backpack("builder-3"), "gather-deposit", PLANKS, 1,
                "fill full backpack"));
        service.faults().crashCommitAfter(1);
        SettlementIntent.Craft crashCraft = new SettlementIntent.Craft("craft-persist-crash",
                crashToken, "test:planks", PortRef.backpack("builder-2"),
                PortRef.backpack("builder-2"), 1, "persist unsettled");
        TransactionResult crashResult = service.execute(crashCraft);
        checkEquals(TransactionResult.Status.INDETERMINATE, crashResult.status(),
                "crash leaves unsettled intent for snapshot");
        service.setWorldVersion(7L);
        service.recordFailure("target-x", "NO_PATH", 100L);
        check(service.isCooling("target-x", "NO_PATH"), "cooldown recorded");
        service.unloadCitizen(depositToken);

        PersistStore store = new PersistStore();
        String saved = store.save(service);
        check(!saved.contains("LEDGER"), "ordinary ledger ring is not persisted");
        check(saved.startsWith("1.0\n"), "snapshot carries schema version");

        FakeClock loadedClock = new FakeClock();
        WorldTransactionService loaded = new WorldTransactionService(loadedClock, 3);
        loaded.registerContainer(new ContainerPort("crate", crate.contents()));
        loaded.registerBackpack(new BackpackPort("builder-1", 10, mainPack.contents()));
        loaded.registerBackpack(new BackpackPort("builder-2", 8, crashPack.contents()));
        loaded.registerBackpack(new BackpackPort("builder-3", 2, depositPack.contents()));
        WorldTransactionService.LoadReport report = store.load(loaded, saved);

        checkEquals(3, report.tasks(), "three task summaries restored");
        checkEquals(3, report.leases(), "three leases restored");
        checkEquals(1, report.reservations(), "reservation restored");
        checkEquals(1, report.loadedReservations(), "loaded container reservation revalidated");
        checkEquals(1, report.obligations(), "custody obligation restored");
        checkEquals(1, report.unsettledIntents(), "unsettled intent restored");
        checkEquals(1, report.indeterminateOperations(), "unsettled intent isolated on load");
        checkEquals(1, report.cooldowns(), "cooldown summary restored");
        checkEquals(1, report.pendingUnloads(), "pending unload grace restored");
        checkEquals(7L, report.worldVersion(), "world version restored");
        checkEquals(0L, report.clockTick(), "clock restored");
        checkEquals(5, loaded.container("crate").quantity(STONE),
                "load did not replay container debits");
        checkEquals(5, loaded.backpack("builder-1").quantity(STONE),
                "load did not replay backpack credits");
        checkEquals(2, loaded.container("crate").reserved(STONE),
                "restored reservation applied to container bucket");
        checkEquals(1, loaded.custodyQuantity(PLANKS), "custody contents restored");
        check(loaded.depositObligation(loaded.depositObligations().get(0).obligationId()).open(),
                "restored obligation still open");
        check(loaded.isolatedTasks().contains("task-crash"), "restored crash task isolated");
        checkEquals(TaskSummary.Status.INDETERMINATE, loaded.task("task-crash").status(),
                "restored crash task summary");
        check(loaded.ledgerEntries().isEmpty(), "load did not replay any ledger line");
        check(loaded.isCooling("target-x", "NO_PATH"), "cooldown survives load");

        int loadedLedgerSize = loaded.ledgerEntries().size();
        TransactionResult replay = loaded.execute(crashCraft);
        checkEquals(TransactionResult.Status.INDETERMINATE, replay.status(),
                "loaded operation stays indeterminate");
        checkEquals(loadedLedgerSize, loaded.ledgerEntries().size(),
                "loaded operation does not resend");
        checkEquals(0, loaded.backpack("builder-2").quantity(LOG),
                "loaded operation does not re-debit");

        SettlementIntent.Transfer committedReplay = new SettlementIntent.Transfer(
                "ring-transfer-5", mainToken, PortRef.container("crate"),
                PortRef.backpack("builder-1"), STONE, 1, "post-load replay");
        TransactionResult replayCommitted = loaded.execute(committedReplay);
        checkEquals(TransactionResult.Status.COMMITTED, replayCommitted.status(),
                "committed operation replay after load returns its result");
        checkEquals(1, replayCommitted.ledgerEntries().size(),
                "committed operation ledger lines survive the snapshot");
        checkEquals(5, loaded.container("crate").quantity(STONE),
                "committed replay after load does not re-debit");
        checkEquals(5, loaded.backpack("builder-1").quantity(STONE),
                "committed replay after load does not re-credit");
        checkEquals(0, loaded.ledgerEntries().size(),
                "committed replay after load adds no ledger line");

        loadedClock.advance(400L);
        List<WorldTransactionService.UnloadResult> expired = loaded.processUnloadExpiry();
        checkEquals(1, expired.size(), "persisted unload grace expires after load");
        check(loaded.activeLeases().stream().noneMatch(token ->
                        token.taskId().equals("task-deposit")),
                "persisted unload revokes the lease");
        checkEquals(0, loaded.backpack("builder-3").quantity(STONE),
                "offline backpack material moved to custody after load");
        checkEquals(2, loaded.custodyQuantity(STONE),
                "offline stone is held in custody exactly once");
        checkEquals(2, loaded.depositObligations().size(),
                "pending unload registered a new DEPOSIT_ITEM obligation");
        checkEquals(TaskSummary.Status.UNLOADED, loaded.task("task-deposit").status(),
                "persisted unload task summary is updated");
    }

    private static void testSuspend() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 16);
        ContainerPort crate = new ContainerPort("crate", Map.of(STONE, 5));
        BackpackPort backpack = new BackpackPort("builder-1", 8, Map.of(PLANKS, 2));
        service.registerContainer(crate);
        service.registerBackpack(backpack);
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);
        service.execute(new SettlementIntent.Reserve("reserve-suspend", token, "crate",
                STONE, 3, "reserve before suspend"));

        List<String> released = service.suspend("task-1", token);
        checkEquals(1, released.size(), "one reservation released");
        check(released.contains("reserve-suspend"), "correct reservation released");
        checkEquals(0, crate.reserved(STONE), "container reservation bucket cleared");
        checkEquals(5, crate.available(STONE), "all container stock available again");
        checkEquals(2, backpack.quantity(PLANKS), "backpack material retained");
        checkEquals(TaskSummary.Status.SUSPENDED, service.task("task-1").status(),
                "task suspended");

        TransactionResult blocked = service.execute(new SettlementIntent.Transfer(
                "suspended-transfer", token, PortRef.container("crate"),
                PortRef.backpack("builder-1"), STONE, 1, "suspended"));
        checkEquals(TransactionResult.Status.BLOCKED, blocked.status(),
                "suspended task cannot act");
        checkEquals(5, crate.quantity(STONE), "suspended task does not debit");
        checkEquals(0, service.ledgerEntries().size(), "suspended task writes no ledger");

        service.resume("task-1", token);
        checkEquals(TaskSummary.Status.ACTIVE, service.task("task-1").status(),
                "explicit resume re-enables the task");
        TransactionResult resumed = service.execute(new SettlementIntent.Transfer(
                "resumed-transfer", token, PortRef.container("crate"),
                PortRef.backpack("builder-1"), STONE, 1, "after resume"));
        checkEquals(TransactionResult.Status.COMMITTED, resumed.status(),
                "resumed task can settle again");
        checkEquals(4, crate.quantity(STONE), "resumed transfer debits container");
        checkEquals(1, service.backpack("builder-1").quantity(STONE),
                "resumed transfer credits backpack");
        checkEquals(1, service.ledgerEntries().size(), "resumed transfer is ledgered");
    }

    private static void testCreditRequiresProvenance() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 16);
        service.registerBackpack(new BackpackPort("builder-1", 8));
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);

        TransactionResult missing = service.execute(new SettlementIntent.Credit(
                "credit-no-source", token, PortRef.backpack("builder-1"),
                "missing-provenance", STONE, 2, "no source"));
        checkEquals(TransactionResult.Status.REJECTED, missing.status(),
                "credit without provenance rejected");
        checkEquals(0, service.backpack("builder-1").quantity(STONE),
                "rejected credit creates no item");
        checkEquals(0, service.ledgerEntries().size(), "rejected credit writes no ledger");

        service.registerProvenance(new Provenance("gather-stone-1",
                Provenance.SourceKind.GATHER, "task-1", STONE, 2, 0L, "gather record"));
        TransactionResult mismatch = service.execute(new SettlementIntent.Credit(
                "credit-count-mismatch", token, PortRef.backpack("builder-1"),
                "gather-stone-1", STONE, 3, "wrong count"));
        checkEquals(TransactionResult.Status.REJECTED, mismatch.status(),
                "provenance count mismatch rejected");
        checkEquals(0, service.backpack("builder-1").quantity(STONE),
                "count mismatch creates no item");

        TransactionResult accepted = service.execute(new SettlementIntent.Credit(
                "credit-valid", token, PortRef.backpack("builder-1"),
                "gather-stone-1", STONE, 2, "legal gather output"));
        checkEquals(TransactionResult.Status.COMMITTED, accepted.status(),
                "matching provenance accepted");
        checkEquals(2, service.backpack("builder-1").quantity(STONE), "legal output credited");
    }

    private static void testDeathDrops() {
        FakeClock clock = new FakeClock();
        WorldTransactionService service = new WorldTransactionService(clock, 16);
        BackpackPort backpack = new BackpackPort("builder-1", 8, Map.of(STONE, 2));
        service.registerBackpack(backpack);
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        service.registerLease(token);

        List<String> dropIds = service.recordDeathDrops("task-1", token);
        checkEquals(1, dropIds.size(), "one tracked drop");
        checkEquals(0, backpack.quantity(STONE), "death removes backpack material");
        checkEquals(2, service.drops().trackedCount(STONE), "drop remains tracked");
        checkEquals(1, service.drops().size(), "drop registry has one entry");
        checkEquals(TaskSummary.Status.CANCELLED, service.task("task-1").status(),
                "death cancels old task");
        checkEquals(0, service.activeLeases().size(), "death revokes lease");
        checkEquals(1, service.ledgerEntries().size(), "death drop debit is ledgered");
        checkEquals("drop:" + dropIds.get(0),
                service.ledgerEntries().get(0).destination(), "drop destination is traceable");
        checkEquals(0, service.custodyQuantity(STONE),
                "death did not copy items into custody");
    }

    private static void testDeferredContainerLoad() {
        FakeClock clock = new FakeClock();
        WorldTransactionService source = new WorldTransactionService(clock, 16);
        source.registerContainer(new ContainerPort("crate", Map.of(STONE, 5)));
        ClaimToken token = token("task-1", "builder-1", 1L, 0L, 10_000L);
        source.registerLease(token);
        source.execute(new SettlementIntent.Reserve("reserve-deferred", token, "crate",
                STONE, 5, "reserve before save"));
        PersistStore store = new PersistStore();
        String saved = store.save(source);

        WorldTransactionService valid = new WorldTransactionService(new FakeClock(), 16);
        ContainerPort validCrate = new ContainerPort("crate", Map.of(STONE, 5));
        validCrate.setLoaded(false);
        valid.registerContainer(validCrate);
        WorldTransactionService.LoadReport validReport = store.load(valid, saved);
        checkEquals(1, validReport.deferredReservations(),
                "unloaded container reservation is deferred");
        checkEquals(0, validReport.loadedReservations(),
                "deferred reservation is not applied early");
        checkEquals(0, validCrate.reserved(STONE),
                "no reservation bucket change before load event");
        check(valid.reservation("reserve-deferred").active(),
                "deferred reservation remains authoritative");
        List<String> invalidated = valid.onContainerLoaded("crate");
        check(invalidated.isEmpty(), "loaded stock covers the deferred reservation");
        checkEquals(5, validCrate.reserved(STONE), "reservation applied on load event");
        checkEquals(0, validCrate.available(STONE), "loaded reservation protects stock");

        WorldTransactionService invalid = new WorldTransactionService(new FakeClock(), 16);
        ContainerPort shortCrate = new ContainerPort("crate", Map.of(STONE, 3));
        shortCrate.setLoaded(false);
        invalid.registerContainer(shortCrate);
        WorldTransactionService.LoadReport invalidReport = store.load(invalid, saved);
        checkEquals(1, invalidReport.deferredReservations(),
                "short container is also deferred");
        List<String> invalidatedOnLoad = invalid.onContainerLoaded("crate");
        checkEquals(1, invalidatedOnLoad.size(),
                "loaded stock that cannot cover the reservation invalidates it");
        checkEquals(Reservation.Status.INVALIDATED,
                invalid.reservation("reserve-deferred").status(),
                "deferred reservation cleanly invalidated");
        checkEquals(0, shortCrate.reserved(STONE), "invalidated reservation frees bucket");
        checkEquals(3, shortCrate.available(STONE), "actual stock remains available");
        check(invalid.needsReplan().contains("task-1"), "task queued for supply replan");
        checkEquals(TaskSummary.Status.WAITING_SUPPLY, invalid.task("task-1").status(),
                "task waits instead of sticking");
    }

    // ------------------------------------------------------------------
    // Fixtures and assertions
    // ------------------------------------------------------------------

    private static Recipe planksRecipe() {
        return new Recipe("test:planks", Map.of(LOG, 2), Map.of(COAL, 1),
                Map.of(PLANKS, 4), Map.of(SCRAP, 1));
    }

    private static ClaimToken token(String taskId, String citizenId,
                                    long epoch, long revision, long expireTick) {
        return new ClaimToken(taskId, citizenId, epoch, revision, expireTick,
                ControlMode.NEW);
    }

    private static int sum(List<LedgerEntry> entries, LedgerEntry.Action action, String itemId) {
        int total = 0;
        for (LedgerEntry entry : entries) {
            if (entry.action() == action && entry.itemId().equals(itemId)) {
                total += entry.count();
            }
        }
        return total;
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void checkEquals(Object expected, Object actual, String message) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " expected=" + expected + " actual=" + actual);
        }
    }

    private static <T extends Throwable> T expectThrows(
            Class<T> expectedType, Runnable action, String label) {
        checks++;
        try {
            action.run();
            throw new AssertionError(label + ": expected " + expectedType.getSimpleName());
        } catch (Throwable failure) {
            if (expectedType.isInstance(failure)) {
                return expectedType.cast(failure);
            }
            throw new AssertionError(label + ": wrong exception " + failure, failure);
        }
    }
}
