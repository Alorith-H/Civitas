package com.civitas.ai.core;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Standalone pure-JDK test entry point for the step-2 logic core. It has no
 * Minecraft/NeoForge imports and no JUnit dependency; failures exit non-zero.
 */
public final class LogicCoreTests {
    private static int checks;
    private static int passedGroups;
    private static int failedGroups;

    private LogicCoreTests() {
    }

    public static void main(String[] args) {
        System.out.println("Civitas pure logic core tests (step 2)");
        run("1. all legal and illegal task transitions", LogicCoreTests::testAllTransitions);
        run("2. claimEpoch/taskRevision stale-token rejection", LogicCoreTests::testStaleTokens);
        run("3. one citizen, one production lease / target lock", LogicCoreTests::testExclusiveClaims);
        run("4. lease expiry, reassignment, terminal release", LogicCoreTests::testLeaseLifecycle);
        run("5. BLOCKED releases the executor", LogicCoreTests::testBlockedRelease);
        run("6. dependency cycles, shared deps, last consumer", LogicCoreTests::testDependencies);
        run("7. demand dedupe and in-transit deduction", LogicCoreTests::testDemandAggregation);
        run("8. work-package cursor and cell failure", LogicCoreTests::testWorkPackage);
        run("9. ledger operationId idempotency", LogicCoreTests::testLedgerIdempotency);
        run("10. schema round-trip and unknown-version rejection", LogicCoreTests::testSchemaVersion);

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
            System.out.printf("[PASS] %-56s (%d checks)%n", name, checks - start);
        } catch (Throwable failure) {
            failedGroups++;
            System.out.printf("[FAIL] %-56s (%d checks)%n", name, checks - start);
            failure.printStackTrace(System.out);
        }
    }

    private static void testAllTransitions() {
        TaskRecord defaults = new TaskRecord("default-task", "town", "BUILD_BLOCK");
        checkEquals(ControlMode.LEGACY, defaults.ownerSystem(), "default owner is LEGACY");
        checkEquals(TaskStatus.OPEN, defaults.status(), "new task is OPEN");
        checkEquals(SchemaVersion.CURRENT, defaults.schemaVersion(), "new task has current schema");

        for (TaskStatus from : TaskStatus.values()) {
            for (TaskStatus to : TaskStatus.values()) {
                String id = "matrix-" + from + "-" + to;
                Fixture fixture = buildInStatus(from, id);
                TaskRecord task = fixture.task;
                TaskStatus before = task.status();
                String label = from + "->" + to;

                if (from == TaskStatus.OPEN && to == TaskStatus.CLAIMED) {
                    ClaimToken token = fixture.sm.claim(task, "citizen-" + id, 5_000L);
                    checkEquals(TaskStatus.CLAIMED, task.status(), label + " legal claim status");
                    check(token.claimEpoch() == 1L, label + " first claim epoch");
                    continue;
                }

                if (TaskStateMachine.isAllowed(from, to)) {
                    fixture.sm.transition(task, to, "matrix transition " + label,
                            "verified world state");
                    checkEquals(to, task.status(), label + " legal status");
                    if (to.holdsClaim()) {
                        check(fixture.claims.claimOf(task.taskId()) != null,
                                label + " claim must survive");
                    }
                    if (to.mustReleaseExecutor()) {
                        check(task.assigneeId() == null, label + " assignee released");
                        check(fixture.claims.claimOf(task.taskId()) == null,
                                label + " lease released");
                    }
                    if (to == TaskStatus.SUCCESS) {
                        check(!task.verificationEvidence().isBlank(),
                                label + " success evidence recorded");
                    }
                } else {
                    expectThrows(IllegalTransitionException.class,
                            () -> fixture.sm.transition(task, to, "must be illegal",
                                    "verified world state"),
                            label);
                    checkEquals(before, task.status(), label + " illegal status unchanged");
                }
            }
        }

        // SUCCESS without evidence is rejected even when the edge is legal.
        Fixture noEvidence = new Fixture("no-evidence");
        expectThrows(IllegalTransitionException.class,
                () -> noEvidence.sm.transition(noEvidence.task, TaskStatus.SUCCESS,
                        "claiming success", null),
                "SUCCESS without evidence");
        checkEquals(TaskStatus.OPEN, noEvidence.task.status(), "no-evidence task stays OPEN");
    }

    private static void testStaleTokens() {
        Fixture fixture = new Fixture("stale");
        TaskRecord task = fixture.task;
        ClaimToken first = fixture.sm.claim(task, "builder-1", 500L);
        check(fixture.sm.checkLease(first).valid(), "fresh claim token is valid");

        fixture.sm.transition(task, TaskStatus.RUNNING, "start work");
        checkEquals(ClaimTable.TokenCode.STALE_TOKEN,
                fixture.sm.checkLease(first).code(),
                "old revision rejected after state move");

        ClaimToken afterMove = fixture.claims.claimOf(task.taskId());
        check(afterMove != null, "current lease exists after RUNNING");
        check(fixture.sm.checkLease(afterMove).valid(), "current token remains valid");

        task.setTarget(new TargetKey("overworld", 4, 65, -9));
        checkEquals(ClaimTable.TokenCode.STALE_TOKEN,
                fixture.sm.checkLease(afterMove).code(),
                "old revision rejected after target change");

        long oldEpoch = afterMove.claimEpoch();
        ClaimToken reassigned = fixture.sm.reassign(task, "builder-2", 500L);
        check(reassigned.claimEpoch() > oldEpoch, "reassignment increments claimEpoch");
        checkEquals(ClaimTable.TokenCode.STALE_TOKEN,
                fixture.sm.checkLease(afterMove).code(),
                "old citizen/epoch token rejected after reassignment");
        check(fixture.sm.checkLease(reassigned).valid(), "reassigned token is valid");
    }

    private static void testExclusiveClaims() {
        Fixture fixture = new Fixture("exclusive");
        TaskRecord first = taskWithTarget("exclusive-a", "overworld", 0, 64, 0);
        TaskRecord sameTarget = taskWithTarget("exclusive-b", "overworld", 0, 64, 0);
        TaskRecord otherTarget = taskWithTarget("exclusive-c", "overworld", 1, 64, 0);

        ClaimToken firstToken = fixture.sm.claim(first, "builder-a", 500L);
        checkEquals("builder-a", firstToken.citizenId(), "first claimant");

        ClaimRejectedException targetLocked = expectThrows(ClaimRejectedException.class,
                () -> fixture.sm.claim(sameTarget, "builder-b", 500L),
                "same target must be locked");
        checkEquals(ClaimRejectedException.Reason.TARGET_LOCKED, targetLocked.reason(),
                "target lock reason");

        ClaimRejectedException citizenBusy = expectThrows(ClaimRejectedException.class,
                () -> fixture.sm.claim(otherTarget, "builder-a", 500L),
                "one production lease per citizen");
        checkEquals(ClaimRejectedException.Reason.CITIZEN_BUSY, citizenBusy.reason(),
                "citizen busy reason");

        ClaimRejectedException alreadyClaimed = expectThrows(ClaimRejectedException.class,
                () -> fixture.sm.claim(first, "builder-b", 500L),
                "a task has at most one claimant");
        checkEquals(ClaimRejectedException.Reason.NOT_OPEN, alreadyClaimed.reason(),
                "claimed task is no longer OPEN");

        ClaimToken otherToken = fixture.sm.claim(otherTarget, "builder-b", 500L);
        checkEquals("builder-b", otherToken.citizenId(), "second citizen gets another task");
        checkEquals(first.taskId(), fixture.claims.claimOfCitizen("builder-a").taskId(),
                "byCitizen index points at first task");
        checkEquals(otherTarget.taskId(), fixture.claims.claimOfCitizen("builder-b").taskId(),
                "byCitizen index points at second task");
        checkEquals(2, fixture.claims.snapshot().size(), "exactly two production leases");
        checkEquals(TaskStatus.CLAIMED, first.status(), "first task claimed");
        checkEquals(TaskStatus.CLAIMED, otherTarget.status(), "other task claimed");
    }

    private static void testLeaseLifecycle() {
        Fixture fixture = new Fixture("lease");
        TaskRecord task = fixture.task;
        ClaimToken first = fixture.sm.claim(task, "builder-expire", 10L);
        checkEquals(1L, first.claimEpoch(), "first epoch");

        fixture.clock.advance(9L);
        check(!fixture.sm.expireLease(task), "lease still active one tick before expiry");
        checkEquals(ClaimTable.TokenCode.VALID, fixture.sm.checkLease(first).code(),
                "token valid before expiry");
        fixture.clock.advance(1L);
        check(fixture.sm.expireLease(task), "lease expires at leaseExpireTick");
        checkEquals(TaskStatus.OPEN, task.status(), "expired task returns to OPEN");
        check(task.assigneeId() == null, "expired lease clears assignee");
        check(fixture.claims.claimOf(task.taskId()) == null, "expired lease removed from table");
        checkEquals(ClaimTable.TokenCode.NOT_CLAIMED,
                fixture.sm.checkLease(first).code(),
                "expired token can never validate again");

        ClaimToken second = fixture.sm.claim(task, "builder-second", 50L);
        checkEquals(2L, second.claimEpoch(), "reclaim increments epoch");
        fixture.sm.transition(task, TaskStatus.RUNNING, "run before reassign");
        ClaimToken third = fixture.sm.reassign(task, "builder-third", 50L);
        checkEquals(3L, third.claimEpoch(), "reassignment increments epoch again");
        checkEquals(TaskStatus.CLAIMED, task.status(), "reassigned task is CLAIMED");
        checkEquals(ClaimTable.TokenCode.STALE_TOKEN,
                fixture.sm.checkLease(second).code(),
                "old lease token is stale after reassignment");
        check(fixture.sm.checkLease(third).valid(), "new lease token is valid");

        task.setOperationId("operation-before-terminal");
        task.setReserved(List.of(new TaskReservation("site-crate", "minecraft:stone", 3, "stock")));
        fixture.sm.succeed(task, "target block state matches blueprint");
        checkEquals(TaskStatus.SUCCESS, task.status(), "terminal SUCCESS");
        checkEquals("target block state matches blueprint", task.verificationEvidence(),
                "success evidence preserved");
        check(task.assigneeId() == null, "terminal success clears assignee");
        check(fixture.claims.claimOf(task.taskId()) == null, "terminal success clears lease");
        check(task.operationId() == null, "terminal success invalidates operationId");
        check(task.reserved().isEmpty(), "terminal success releases reservations");
        check(!fixture.claims.isCitizenBusy("builder-third"), "terminal success releases citizen");

        ClaimRejectedException terminalClaim = expectThrows(ClaimRejectedException.class,
                () -> fixture.sm.claim(task, "builder-late", 50L),
                "terminal task cannot be claimed");
        checkEquals(ClaimRejectedException.Reason.NOT_OPEN, terminalClaim.reason(),
                "terminal claim rejection");
        expectThrows(IllegalTransitionException.class,
                () -> fixture.sm.transition(task, TaskStatus.OPEN, "revive terminal"),
                "terminal cannot be revived");
        checkEquals(TaskStatus.SUCCESS, task.status(), "terminal state remains unchanged");
    }

    private static void testBlockedRelease() {
        Fixture fixture = new Fixture("blocked");
        TaskRecord task = fixture.task;
        ClaimToken token = fixture.sm.claim(task, "builder-blocked", 500L);
        fixture.sm.transition(task, TaskStatus.RUNNING, "start work");
        task.setOperationId("operation-in-flight");
        task.setReserved(List.of(new TaskReservation("crate", "minecraft:oak_planks", 4, "site")));

        fixture.sm.block(task, "missing required material");
        checkEquals(TaskStatus.BLOCKED, task.status(), "task is BLOCKED");
        checkEquals("missing required material", task.blockedReason(), "blocked reason preserved");
        check(task.assigneeId() == null, "BLOCKED clears assignee");
        check(fixture.claims.claimOf(task.taskId()) == null, "BLOCKED clears lease");
        check(!fixture.claims.isCitizenBusy("builder-blocked"), "BLOCKED frees the citizen");
        check(task.operationId() == null, "BLOCKED invalidates operationId");
        check(task.reserved().isEmpty(), "BLOCKED releases box reservations");
        checkEquals(ClaimTable.TokenCode.NOT_CLAIMED,
                fixture.sm.checkLease(token).code(),
                "blocked task has no valid token");

        fixture.sm.open(task, "material delivered");
        checkEquals(TaskStatus.OPEN, task.status(), "BLOCKED can reopen");
        check(task.blockedReason() == null, "OPEN clears blocked reason");
        ClaimToken second = fixture.sm.claim(task, "builder-next", 500L);
        check(second.claimEpoch() > token.claimEpoch(), "reclaim after BLOCKED increments epoch");
        checkEquals(TaskStatus.CLAIMED, task.status(), "reopened task can be claimed");
    }

    private static void testDependencies() {
        DependencyGraph graph = new DependencyGraph();
        check(graph.addDependency("A", "C"), "A depends on shared C");
        check(!graph.addDependency("A", "C"), "duplicate edge is idempotent");
        check(graph.addDependency("B", "C"), "B depends on shared C");
        check(graph.addDependency("C", "D"), "C depends on D");
        checkEquals(2, graph.refCount("C"), "shared C has two consumers");
        checkEquals(1, graph.dependenciesOf("A").size(), "A has exactly one dependency");

        expectThrows(IllegalArgumentException.class,
                () -> graph.addDependency("A", "A"),
                "self dependency");
        DependencyCycleException cycle = expectThrows(DependencyCycleException.class,
                () -> graph.addDependency("D", "A"),
                "cycle A-C-D-A");
        check(cycle.cyclePath().contains("A") && cycle.cyclePath().contains("D"),
                "cycle path is reported");
        checkEquals(2, graph.refCount("C"), "cycle rejection leaves graph unchanged");
        checkEquals(1, graph.refCount("D"), "cycle rejection leaves D consumers unchanged");

        DependencyGraph.RemovalResult removeA = graph.removeConsumer("A");
        checkEquals(1, removeA.removedEdges(), "A removed one edge");
        check(removeA.orphanedDependencies().isEmpty(), "C still has consumer B");
        checkEquals(1, graph.refCount("C"), "C reference count decreases");

        DependencyGraph.RemovalResult removeB = graph.removeConsumer("B");
        check(removeB.orphanedDependencies().contains("C"),
                "last consumer removal orphans C");
        checkEquals(0, graph.refCount("C"), "C has no consumers");
        checkEquals(1, graph.refCount("D"), "C still consumes D");
        check(!graph.isOrphan("D"), "D is not orphaned while C exists");

        DependencyGraph.RemovalResult removeC = graph.removeConsumer("C");
        check(removeC.orphanedDependencies().contains("D"), "cancelling C orphans D");

        DependencyGraph shallow = new DependencyGraph(3);
        check(shallow.addDependency("one", "two"), "depth 1");
        check(shallow.addDependency("two", "three"), "depth 2");
        check(shallow.addDependency("three", "four"), "depth 3");
        expectThrows(DependencyDepthException.class,
                () -> shallow.addDependency("four", "five"),
                "depth limit rejects longer chain");
        check(!shallow.dependenciesOf("four").contains("five"),
                "depth rejection rolls back the edge");
    }

    private static void testDemandAggregation() {
        DemandAggregator aggregator = new DemandAggregator();
        DemandKey stone = new DemandKey("town-1", "minecraft:stone", "site-A", 5);
        DemandKey wood = new DemandKey("town-1", "minecraft:oak_log", "site-A", 5);

        aggregator.setConsumerDemand(stone, "builder-1", 10);
        aggregator.setConsumerDemand(stone, "builder-2", 5);
        aggregator.setConsumerDemand(stone, "builder-1", 8);
        checkEquals(13, aggregator.grossDemand(stone),
                "same consumer replaces, different consumers aggregate");
        aggregator.setConsumerDemand(stone, "builder-1", 10);
        checkEquals(15, aggregator.grossDemand(stone), "deduplicated gross demand");
        aggregator.setConsumerDemand(wood, "builder-3", 5);

        check(aggregator.recordInTransit("prod-1", stone, 3), "new in-transit commitment");
        check(!aggregator.recordInTransit("prod-1", stone, 3),
                "replayed in-transit commitment ignored");
        check(!aggregator.recordInTransit("prod-1", wood, 99),
                "commitment id cannot be reused for another key");
        check(aggregator.recordInTransit("prod-2", wood, 8), "second in-transit commitment");
        check(aggregator.recordReservation("res-1", stone, 2), "new reservation");
        check(!aggregator.recordReservation("res-1", stone, 2),
                "replayed reservation ignored");

        List<DemandAggregator.NetDemand> aggregate = aggregator.aggregate(Map.of(stone, 4));
        checkEquals(2, aggregate.size(), "one net demand per key, not per consumer");
        DemandAggregator.NetDemand stoneNet = find(aggregate, stone);
        DemandAggregator.NetDemand woodNet = find(aggregate, wood);
        checkEquals(15, stoneNet.gross(), "stone gross");
        checkEquals(4, stoneNet.stockApplied(), "stock is deducted once for the key");
        checkEquals(3, stoneNet.inTransit(), "in-transit counted once");
        checkEquals(2, stoneNet.reserved(), "reservation counted once");
        checkEquals(6, stoneNet.net(), "stone net demand");
        checkEquals(5, woodNet.gross(), "wood gross");
        checkEquals(8, woodNet.inTransit(), "wood in-transit");
        checkEquals(0, woodNet.net(), "in-transit covers wood demand");
        checkEquals(1, aggregator.publishable(Map.of(stone, 4)).size(),
                "only positive net demand is publishable");
    }

    private static void testWorkPackage() {
        WorkPackage workPackage = new WorkPackage("pkg-1", "job-1", "overworld",
                "foundation", 10);
        workPackage.applyClaimToken(new ClaimToken("task-wp", "builder-wp", 1L, 0L,
                10_000L, ControlMode.LEGACY));

        BlockOperation first = operation("op-1", "pkg-1", 0);
        BlockOperation second = operation("op-2", "pkg-1", 1);
        BlockOperation third = operation("op-3", "pkg-1", 2);
        workPackage.addOperation(first);
        workPackage.addOperation(second);
        workPackage.addOperation(third);
        checkEquals(3, workPackage.operations().size(), "three block operations");
        expectThrows(IllegalArgumentException.class,
                () -> workPackage.addOperation(operation("op-duplicate", "pkg-1", 0)),
                "duplicate target cell rejected");

        expectThrows(IllegalStateException.class,
                () -> workPackage.completeCurrent("op-1"),
                "pending cell cannot be marked complete");
        checkEquals(0, workPackage.workPackageCursor(), "cursor did not move on rejected completion");

        finish(first);
        workPackage.completeCurrent("op-1");
        checkEquals(1, workPackage.workPackageCursor(), "cursor advances after settled success");
        checkEquals(BlockOperation.Status.SUCCESS, first.status(), "first cell remains successful");

        second.start();
        expectThrows(IllegalStateException.class,
                () -> workPackage.completeCurrent("op-2"),
                "unsettled cell cannot be completed");
        checkEquals(1, workPackage.workPackageCursor(), "failed completion attempt does not rewind");
        second.fail("no reachable stand");
        workPackage.failCurrentAndSkip("op-2", "no reachable stand");
        checkEquals(2, workPackage.workPackageCursor(), "failed cell is skipped forward");
        checkEquals(BlockOperation.Status.SUCCESS, first.status(),
                "earlier completed cell is never rolled back");
        checkEquals(BlockOperation.Status.SKIPPED, second.status(), "failed cell is skipped");
        check(!workPackage.isComplete(), "skipped failure cannot report completion");

        finish(third);
        workPackage.completeCurrent("op-3");
        checkEquals(3, workPackage.workPackageCursor(), "cursor reaches end");
        checkEquals(2, workPackage.completedOperations(), "two operations succeeded");
        checkEquals(1, workPackage.failedOrSkippedOperations(), "one operation failed");
        check(!workPackage.isComplete(), "package with a failed cell is not complete");
        check(workPackage.workPackageCursor() >= 3, "cursor never moved backwards");
        check(workPackage.taskRevision() > 0L, "cursor changes bump work-package revision");

        WorkPackage clean = new WorkPackage("pkg-2", "job-2", "overworld", "walls", 5);
        BlockOperation only = operation("op-clean", "pkg-2", 0);
        clean.addOperation(only);
        finish(only);
        clean.completeCurrent("op-clean");
        check(clean.isComplete(), "all-success package is complete");
    }

    private static void testLedgerIdempotency() {
        ItemInventory warehouse = new ItemInventory("warehouse");
        ItemInventory site = new ItemInventory("site-crate");
        warehouse.add("minecraft:stone", 10);
        Ledger ledger = new Ledger();

        Ledger.PostResult first = ledger.transfer("op-transfer-1", "task-1",
                warehouse, site, "minecraft:stone", 3, 20L, "deliver material");
        check(first.applied(), "first transfer applied");
        checkEquals(7, warehouse.quantity("minecraft:stone"), "source debited once");
        checkEquals(3, site.quantity("minecraft:stone"), "destination credited once");
        checkEquals(1, ledger.size(), "one ledger entry");

        Ledger.PostResult replay = ledger.transfer("op-transfer-1", "task-1",
                warehouse, site, "minecraft:stone", 3, 21L, "replayed callback");
        check(!replay.applied(), "replayed operationId is not applied");
        checkEquals(7, warehouse.quantity("minecraft:stone"), "source unchanged on replay");
        checkEquals(3, site.quantity("minecraft:stone"), "destination unchanged on replay");
        checkEquals(1, ledger.size(), "replay does not append a second entry");
        checkEquals(first.entry(), replay.entry(), "replay returns the original entry");

        expectThrows(IllegalStateException.class,
                () -> ledger.transfer("op-transfer-2", "task-1",
                        warehouse, site, "minecraft:stone", 8, 22L, "too much"),
                "insufficient source rejected");
        checkEquals(7, warehouse.quantity("minecraft:stone"), "failed transfer does not debit");
        checkEquals(1, ledger.size(), "failed transfer is not ledgered");

        Ledger.PostResult debit = ledger.debit("op-debit-1", "task-2", warehouse,
                "builder", "minecraft:stone", 2, 23L, "hand to builder");
        check(debit.applied(), "debit applied");
        checkEquals(5, warehouse.quantity("minecraft:stone"), "debit quantity");
        Ledger.PostResult debitReplay = ledger.debit("op-debit-1", "task-2", warehouse,
                "builder", "minecraft:stone", 2, 24L, "duplicate debit");
        check(!debitReplay.applied(), "duplicate debit rejected");
        checkEquals(5, warehouse.quantity("minecraft:stone"), "duplicate debit does not remove items");

        Ledger.PostResult credit = ledger.credit("op-credit-1", "task-2", "builder",
                site, "minecraft:stone", 4, 25L, "return to site");
        check(credit.applied(), "credit applied");
        checkEquals(7, site.quantity("minecraft:stone"), "credit quantity");
        Ledger.PostResult creditReplay = ledger.credit("op-credit-1", "task-2", "builder",
                site, "minecraft:stone", 4, 26L, "duplicate credit");
        check(!creditReplay.applied(), "duplicate credit rejected");
        checkEquals(7, site.quantity("minecraft:stone"), "duplicate credit does not add items");
        checkEquals(3, ledger.size(), "ledger contains three unique operations");
        check(ledger.find("op-transfer-1").isPresent(), "operation lookup by operationId");
    }

    private static void testSchemaVersion() {
        checkEquals("1.0", SchemaVersion.CURRENT.toToken(), "current schema token");
        checkEquals(SchemaVersion.CURRENT, SchemaVersion.parse("1.0"), "schema parse round-trip");
        check(SchemaVersion.CURRENT.isSupported(), "current schema supported");
        checkEquals(SchemaVersion.CURRENT, SchemaVersion.parseSupported("1.0"),
                "supported parse");

        expectThrows(UnsupportedSchemaVersionException.class,
                () -> SchemaVersion.parseSupported("2.0"),
                "unknown newer schema rejected");
        expectThrows(UnsupportedSchemaVersionException.class,
                () -> SchemaVersion.parseSupported("0.9"),
                "unknown older schema rejected");
        expectThrows(IllegalArgumentException.class,
                () -> SchemaVersion.parse("1.0.0"),
                "malformed schema rejected");

        String payload = "任务状态\nschema payload ✓\nline-2";
        VersionedDocument document = VersionedDocument.ofCurrent(payload);
        String written = document.write();
        VersionedDocument read = VersionedDocument.read(written);
        checkEquals(SchemaVersion.CURRENT, read.version(), "document version round-trip");
        checkEquals(payload, read.payload(), "document payload round-trip");

        String unknownDocument = written.replaceFirst("^1\\.0", "99.0");
        expectThrows(UnsupportedSchemaVersionException.class,
                () -> VersionedDocument.read(unknownDocument),
                "unknown document version rejected");
        checkEquals(written, document.write(), "rejected read did not overwrite existing document");
    }

    private static void finish(BlockOperation operation) {
        operation.start();
        operation.advance(BlockOperation.Phase.ENSURE_ITEM);
        operation.advance(BlockOperation.Phase.RESOLVE_STAND);
        operation.advance(BlockOperation.Phase.MOVE);
        operation.advance(BlockOperation.Phase.ACT);
        operation.advance(BlockOperation.Phase.VERIFY);
        operation.verify(true);
        operation.settle();
    }

    private static BlockOperation operation(String operationId, String packageId, int x) {
        return new BlockOperation(operationId, "task-wp", packageId,
                new TargetKey("overworld", x, 64, 0), BlockOperation.Type.PLACE,
                "minecraft:stone", "minecraft:stone", 1, 2);
    }

    private static TaskRecord taskWithTarget(String id, String dimension,
                                             int x, int y, int z) {
        TaskRecord task = new TaskRecord(id, "town-1", "BUILD_WORK_PACKAGE");
        task.setTarget(new TargetKey(dimension, x, y, z));
        task.setItem("minecraft:stone", 1);
        return task;
    }

    private static Fixture buildInStatus(TaskStatus status, String id) {
        Fixture fixture = new Fixture(id);
        TaskRecord task = fixture.task;
        switch (status) {
            case OPEN -> {
            }
            case CLAIMED -> fixture.sm.claim(task, "matrix-citizen", 5_000L);
            case RUNNING -> {
                fixture.sm.claim(task, "matrix-citizen", 5_000L);
                fixture.sm.transition(task, TaskStatus.RUNNING, "matrix prep");
            }
            case WAITING -> {
                fixture.sm.claim(task, "matrix-citizen", 5_000L);
                fixture.sm.transition(task, TaskStatus.RUNNING, "matrix prep");
                fixture.sm.transition(task, TaskStatus.WAITING, "matrix prep");
            }
            case BLOCKED -> fixture.sm.transition(task, TaskStatus.BLOCKED, "matrix prep");
            case SUSPENDED -> {
                fixture.sm.claim(task, "matrix-citizen", 5_000L);
                fixture.sm.transition(task, TaskStatus.RUNNING, "matrix prep");
                fixture.sm.transition(task, TaskStatus.SUSPENDED, "matrix prep");
            }
            case SUCCESS -> fixture.sm.transition(task, TaskStatus.SUCCESS,
                    "matrix prep", "verified fixture");
            case FAILED -> fixture.sm.transition(task, TaskStatus.FAILED, "matrix prep");
            case CANCELLED -> fixture.sm.transition(task, TaskStatus.CANCELLED, "matrix prep");
        }
        checkEquals(status, task.status(), "fixture status " + id);
        return fixture;
    }

    private static DemandAggregator.NetDemand find(
            List<DemandAggregator.NetDemand> demands, DemandKey key) {
        for (DemandAggregator.NetDemand demand : demands) {
            if (demand.key().equals(key)) {
                return demand;
            }
        }
        throw new AssertionError("missing demand key " + key);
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
        } catch (Throwable thrown) {
            if (expectedType.isInstance(thrown)) {
                return expectedType.cast(thrown);
            }
            throw new AssertionError(label + " threw " + thrown.getClass().getName()
                    + " instead of " + expectedType.getName(), thrown);
        }
        throw new AssertionError(label + " did not throw " + expectedType.getName());
    }

    private static final class Fixture {
        private final FakeClock clock = new FakeClock();
        private final ClaimTable claims = new ClaimTable(clock);
        private final TaskStateMachine sm = new TaskStateMachine(claims, clock);
        private final TaskRecord task;

        private Fixture(String id) {
            this.task = new TaskRecord(id, "town-1", "BUILD_WORK_PACKAGE");
        }
    }
}
