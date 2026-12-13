package com.civitas.ai.build;

import com.civitas.ai.core.BlockOperation;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.LedgerEntry;
import com.civitas.ai.core.SchemaVersion;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.WorkPackage;
import com.civitas.ai.nav.AccessPlanner;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.StandPoint;
import com.civitas.ai.nav.TemporaryAccess;
import com.civitas.ai.settle.BackpackPort;
import com.civitas.ai.settle.PortRef;
import com.civitas.ai.settle.WorldTransactionService;
import com.civitas.ai.supply.ControlRouter;
import com.civitas.ai.supply.OwnershipDeniedException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Standalone pure-JDK tests for the step-6 construction protocol. No JUnit,
 * Minecraft, NeoForge, game client, real navigation adapter or real world is
 * used. All NEW modes are limited to in-memory fixtures.
 */
public final class ConstructionPrototypeTests {
    private static final String DIM = "minecraft:overworld";
    private static final String TOWN = "town";
    private static final String BUILDING = "house-1";
    private static final String PHASE = "FOUNDATION";
    private static final String STONE = "minecraft:stone";
    private static final String DIRT = "minecraft:dirt";
    private static final String SCAFFOLD = "minecraft:scaffolding";
    private static final String LADDER = "minecraft:ladder";
    private static final String COBBLE = "minecraft:cobblestone";
    private static final String PLANKS = "minecraft:oak_planks";

    private static int checks;
    private static int passedGroups;
    private static int failedGroups;

    private ConstructionPrototypeTests() {
    }

    public static void main(String[] args) {
        System.out.println("Civitas pure-logic construction protocol tests (step 6, default LEGACY)");
        run("1. default LEGACY refuses NEW drive; no dual execution",
                ConstructionPrototypeTests::testDefaultLegacyAndDualExecution);
        run("2. work-package cutting, adjacency and exclusive claims",
                ConstructionPrototypeTests::testPackageCuttingAndClaims);
        run("3. CHECK already satisfied -> SUCCESS with no material debit",
                ConstructionPrototypeTests::testCheckAlreadySatisfied);
        run("4. missing item -> BLOCKED, executor released, demand recorded",
                ConstructionPrototypeTests::testMissingItemBlocked);
        run("5. stand never occupies another active BUILD_BLOCK target",
                ConstructionPrototypeTests::testStandDoesNotOccupyBuildTarget);
        run("6. access order, OAK_PLANKS rejection, full phase trace",
                ConstructionPrototypeTests::testAccessOrderAndPhaseTrace);
        run("7. access references, DRAINING, top-down teardown, origin safety",
                ConstructionPrototypeTests::testAccessLifecycleAndTeardown);
        run("8. failed cell skipped, cursor never rewinds, no false completion",
                ConstructionPrototypeTests::testCursorSkipNoFalseCompletion);
        run("9. final cell failure -> FAILED/BLOCKED with reason",
                ConstructionPrototypeTests::testFinalCellFailure);
        run("10. settlement ledger trace, no fabricated material",
                ConstructionPrototypeTests::testSettlementLedgerAndNoFabrication);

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
            System.out.printf("[PASS] %-80s (%d checks)%n", name, checks - start);
        } catch (Throwable failure) {
            failedGroups++;
            System.out.printf("[FAIL] %-80s (%d checks)%n", name, checks - start);
            failure.printStackTrace(System.out);
        }
    }

    private static void testDefaultLegacyAndDualExecution() {
        Fixture f = new Fixture(Map.of(STONE, 1), 64, 1);
        TargetKey target = new TargetKey(DIM, 0, 64, 0);
        ConstructionJob job = singleCellJob(f, "legacy-job", target);
        List<WorkPackage> packages = f.pipeline.publish(job);
        checkEquals(1, packages.size(), "one package cut");
        WorkPackage first = packages.get(0);

        OwnershipDeniedException denied = expect(OwnershipDeniedException.class,
                () -> f.pipeline.claim(first.packageId(), "builder-1"),
                "default LEGACY refuses the NEW claim");
        checkEquals(ControlMode.LEGACY, denied.current(), "refusal reports LEGACY");
        checkEquals(0, f.pipeline.claims().snapshot().size(), "no lease under LEGACY");
        checkEquals(0, f.pipeline.router().owners().holders().size(),
                "no owner record under LEGACY");
        checkEquals(0, f.pipeline.targetLocks().lockedCount(), "no target lock under LEGACY");
        checkEquals(0, f.settlement.ledgerEntries().size(), "no settlement under LEGACY");
        checkEquals(BuildWorldPort.AIR, f.world.blockAt(target), "world untouched under LEGACY");

        f.enableNew();
        ClaimToken token = f.pipeline.claim(first.packageId(), "builder-1");
        checkEquals(ControlMode.NEW, token.ownerSystem(), "test claim carries NEW owner");
        checkEquals(1, f.pipeline.claims().snapshot().size(), "one production lease");
        checkEquals(1, f.pipeline.router().owners().holders().size(), "citizen owner recorded");
        checkEquals(1, f.pipeline.targetLocks().lockedCount(), "package cell locked");

        ConstructionJob overlap = singleCellJob(f, "overlap-job", target);
        f.pipeline.publish(overlap);
        WorkPackage overlapPackage = f.pipeline.packages().stream()
                .filter(value -> value.jobId().equals("overlap-job"))
                .findFirst().orElseThrow();
        BuildRejectedException locked = expect(BuildRejectedException.class,
                () -> f.pipeline.claim(overlapPackage.packageId(), "builder-2"),
                "same targetKey cannot be claimed twice");
        checkEquals(BuildRejectedException.Reason.TARGET_LOCKED, locked.reason(),
                "second claim reports target lock");
        check(!f.pipeline.targetLocks().tryPlayerTakeover(target, "player-1", 0L),
                "player takeover uses the same targetKey mutex");

        BuildStepResult result = f.pipeline.runPackage(first.packageId(), "builder-1",
                BuildStepOptions.defaults(target, 62));
        checkEquals(BuildStepResult.Outcome.JOB_COMPLETE, result.outcome(),
                "claimed NEW package completes");
        checkEquals(1, f.settlement.ledgerEntries().size(), "one real material debit");
        checkEquals(STONE, f.world.blockAt(target), "one construction placement");
        checkEquals(1L, f.world.events().stream().filter(event -> event.startsWith("PLACE "))
                .count(), "world mutation happened exactly once");
    }

    private static void testPackageCuttingAndClaims() {
        Fixture f = new Fixture(Map.of(), 64, 2);
        f.enableNew();
        ConstructionJob job = new ConstructionJob("cut-job", TOWN, BUILDING, DIM,
                "blueprint-1", SchemaVersion.CURRENT, List.of(PHASE, "WALL"));
        for (int x = 0; x < 5; x++) {
            job.addPlace(PHASE, new TargetKey(DIM, x, 64, 0), STONE, STONE, 1, false);
        }
        job.addPlace(PHASE, new TargetKey(DIM, 10, 64, 0), STONE, STONE, 1, false);
        job.addPlace("WALL", new TargetKey(DIM, 1, 65, 0), STONE, STONE, 1, false);
        List<WorkPackage> packages = f.pipeline.publish(job);

        checkEquals(7, job.totalOperations(), "job exposes total operations");
        checkEquals(Map.of(STONE, 7), job.materialRequirements(),
                "job material list is aggregated from operations");
        checkEquals(PHASE, job.phase(), "job starts in its first declared phase");
        checkEquals(5, packages.size(), "two-cell line and isolated/wall groups cut");
        for (WorkPackage workPackage : packages) {
            check(workPackage.operations().size() <= 2,
                    "configured package size respected: " + workPackage.packageId());
        }
        Set<TargetKey> allTargets = new HashSet<>();
        int operationCount = 0;
        for (WorkPackage workPackage : packages) {
            operationCount += workPackage.operations().size();
            allTargets.addAll(workPackage.targetKeys());
        }
        checkEquals(7, operationCount, "all operations scheduled exactly once");
        checkEquals(7, allTargets.size(), "no duplicate target scheduled");
        List<Integer> sizes = packages.stream().map(value -> value.operations().size()).toList();
        checkEquals(List.of(2, 2, 1, 1, 1), sizes, "deterministic package chunk sizes");

        f.pipeline.claim(packages.get(0).packageId(), "builder-1");
        expect(OwnershipDeniedException.class,
                () -> f.pipeline.claim(packages.get(1).packageId(), "builder-1"),
                "one citizen cannot hold two production leases");
        f.pipeline.claim(packages.get(1).packageId(), "builder-2");
        checkEquals(2, f.pipeline.claims().snapshot().size(), "two citizens hold two packages");
        WorkPackage wallPackage = packages.stream()
                .filter(value -> value.phase().equals("WALL"))
                .findFirst().orElseThrow();
        BuildRejectedException phaseGate = expect(BuildRejectedException.class,
                () -> f.pipeline.claim(wallPackage.packageId(), "builder-4"),
                "later phase cannot start before the foundation is verified");
        checkEquals(BuildRejectedException.Reason.INVALID_STATE, phaseGate.reason(),
                "phase gate has an explicit reason");

        ConstructionJob overlap = singleCellJob(f, "overlap-cut", packages.get(0).targetKeys().get(0));
        f.pipeline.publish(overlap);
        WorkPackage overlapPackage = f.pipeline.packages().stream()
                .filter(value -> value.jobId().equals("overlap-cut"))
                .findFirst().orElseThrow();
        BuildRejectedException locked = expect(BuildRejectedException.class,
                () -> f.pipeline.claim(overlapPackage.packageId(), "builder-3"),
                "overlapping package rejected");
        checkEquals(BuildRejectedException.Reason.TARGET_LOCKED, locked.reason(),
                "overlap reports target lock");
    }

    private static void testCheckAlreadySatisfied() {
        Fixture f = new Fixture(Map.of(STONE, 2), 64, 1);
        f.enableNew();
        TargetKey target = new TargetKey(DIM, 20, 64, 20);
        f.world.placeBuildBlock(target, STONE);
        ConstructionJob job = singleCellJob(f, "done-job", target);
        WorkPackage workPackage = f.pipeline.publish(job).get(0);
        f.pipeline.claim(workPackage.packageId(), "builder-1");

        BuildStepResult result = f.pipeline.runPackage(workPackage.packageId(), "builder-1",
                BuildStepOptions.defaults(target, 62));
        checkEquals(BuildStepResult.Outcome.JOB_COMPLETE, result.outcome(),
                "already complete job succeeds");
        check(result.alreadySatisfied(), "result marks already satisfied");
        checkEquals(List.of(BlockOperation.Phase.CHECK), result.phases(),
                "CHECK stops the phase machine immediately");
        checkEquals(BlockOperation.Status.SUCCESS,
                workPackage.operations().get(0).status(), "operation status SUCCESS");
        checkEquals(BlockOperation.Phase.COMPLETE,
                workPackage.operations().get(0).phase(), "operation phase COMPLETE");
        checkEquals(0, f.settlement.ledgerEntries().size(), "no ledger line on CHECK hit");
        checkEquals(2, f.backpack.quantity(STONE), "no material consumed on CHECK hit");
    }

    private static void testMissingItemBlocked() {
        Fixture f = new Fixture(Map.of(), 64, 2);
        f.enableNew();
        TargetKey target = new TargetKey(DIM, 30, 64, 30);
        ConstructionJob job = singleCellJob(f, "missing-job", target);
        WorkPackage workPackage = f.pipeline.publish(job).get(0);
        f.pipeline.claim(workPackage.packageId(), "builder-1");

        BuildStepResult result = f.pipeline.step(workPackage.packageId(), "builder-1",
                BuildStepOptions.defaults(target, 62));
        checkEquals(BuildStepResult.Outcome.BLOCKED, result.outcome(), "missing item blocks");
        check(result.reason().contains(STONE), "blocked reason names the real missing item");
        checkEquals(List.of(BlockOperation.Phase.CHECK, BlockOperation.Phase.ENSURE_ITEM),
                result.phases(), "block occurs at ENSURE_ITEM, before stand/access");
        checkEquals(ConstructionJob.Status.BLOCKED, job.status(), "job becomes BLOCKED");
        checkEquals(0, f.pipeline.claims().snapshot().size(), "executor lease released");
        checkEquals(0, f.pipeline.router().owners().holders().size(), "owner released");
        checkEquals(0, f.pipeline.targetLocks().lockedCount(), "target cells released");
        checkEquals(0, f.pipeline.buildTargets().activeCount(), "BUILD_BLOCK targets released");
        checkEquals(0, f.pipeline.reservations().heldBy(workPackage.packageId()),
                "spatial reservations released while blocked");
        checkEquals(1, f.pipeline.pendingDemands().size(), "supply demand recorded");
        checkEquals(STONE, f.pipeline.pendingDemands().get(0).itemId(),
                "demand is for the missing material");
        checkEquals(0, f.settlement.ledgerEntries().size(), "no fake settlement");
        checkEquals(0, f.backpack.quantity(STONE), "no fabricated material");
        checkEquals(BuildWorldPort.AIR, f.world.blockAt(target), "no fabricated block");
    }

    private static void testStandDoesNotOccupyBuildTarget() {
        Fixture f = new Fixture(Map.of(STONE, 2), 64, 1);
        f.enableNew();
        TargetKey targetA = new TargetKey(DIM, 40, 64, 40);
        TargetKey targetB = new TargetKey(DIM, 41, 64, 40);
        ConstructionJob jobA = singleCellJob(f, "stand-a", targetA);
        ConstructionJob jobB = singleCellJob(f, "stand-b", targetB);
        WorkPackage packageA = f.pipeline.publish(jobA).get(0);
        WorkPackage packageB = f.pipeline.publish(jobB).get(0);
        f.pipeline.claim(packageA.packageId(), "builder-1");
        f.pipeline.claim(packageB.packageId(), "builder-2");

        StandPoint otherBuildCell = new StandPoint(DIM, new GridPos(41, 64, 40));
        StandPoint free = new StandPoint(DIM, new GridPos(39, 64, 40));
        BuildStepOptions options = new BuildStepOptions(null,
                List.of(otherBuildCell, free), 62, true);
        BuildStepResult result = f.pipeline.step(packageA.packageId(), "builder-1", options);
        checkEquals(BuildStepResult.Outcome.JOB_COMPLETE, result.outcome(),
                "package A completes with a safe stand");
        check(result.navigationIntent() != null, "MOVE produced a navigation intent");
        checkEquals(free, result.navigationIntent().stand(),
                "stand is not the teammate's active BUILD_BLOCK target");
        check(!result.navigationIntent().stand().targetKey().equals(targetB),
                "navigation stand is not the other package target");
        checkEquals(0, f.pipeline.reservations().heldBy(packageA.packageId()),
                "short-lived spatial locks are released after the step");
        checkEquals(STONE, f.world.blockAt(targetA), "package A placed its specified cell");
        checkEquals(BuildWorldPort.AIR, f.world.blockAt(targetB), "package B cell untouched");
    }

    private static void testAccessOrderAndPhaseTrace() {
        Fixture f = new Fixture(Map.of(SCAFFOLD, 3, STONE, 1), 64, 1);
        f.enableNew();
        AccessPlanner.Result all = f.pipeline.accessManager().planChoice(BUILDING, DIM, 66,
                Map.of(SCAFFOLD, 3, LADDER, 3, DIRT, 3, COBBLE, 3));
        checkEquals(AccessPlanner.Decision.BUILD_NEW, all.decision(), "new access selected");
        checkEquals(TemporaryAccess.Material.SCAFFOLD, all.material(),
                "scaffold wins over ladder/dirt/cobble");
        checkEquals(TemporaryAccess.Material.LADDER,
                f.pipeline.accessManager().planChoice(BUILDING, DIM, 66,
                        Map.of(LADDER, 2, DIRT, 2)).material(), "ladder before fallback");
        checkEquals(TemporaryAccess.Material.DIRT,
                f.pipeline.accessManager().planChoice(BUILDING, DIM, 66,
                        Map.of(DIRT, 1, COBBLE, 4)).material(), "dirt before cobble");
        checkEquals(TemporaryAccess.Material.COBBLESTONE,
                f.pipeline.accessManager().planChoice(BUILDING, DIM, 66,
                        Map.of(COBBLE, 4)).material(), "cobble is the last fallback");
        TemporaryAccess existingAccess = TemporaryAccess.plan("existing-access", "existing-site",
                DIM, TemporaryAccess.Material.SCAFFOLD, 1L, 0L,
                List.of(new TemporaryAccess.Cell(new GridPos(1, 64, 0), SCAFFOLD),
                        new TemporaryAccess.Cell(new GridPos(1, 65, 0), SCAFFOLD),
                        new TemporaryAccess.Cell(new GridPos(1, 66, 0), SCAFFOLD)));
        existingAccess.startBuilding();
        existingAccess.markAvailable();
        f.pipeline.accessRegistry().register(existingAccess);
        AccessPlanner.Result reuse = f.pipeline.accessManager().planChoice("existing-site", DIM, 66,
                Map.of(SCAFFOLD, 64));
        checkEquals(AccessPlanner.Decision.USE_EXISTING, reuse.decision(),
                "already available shared access wins");
        checkEquals(existingAccess, reuse.existing(), "existing access is returned");
        AccessPlanner.Result planks = f.pipeline.accessManager().planChoice(BUILDING, DIM, 66,
                Map.of(PLANKS, 64));
        checkEquals(AccessPlanner.Decision.REJECTED, planks.decision(), "oak planks rejected");
        check(!planks.hasMaterial(), "oak planks cannot become a corridor material");
        expect(TemporaryAccess.StateException.class,
                () -> TemporaryAccess.plan("plank-access", BUILDING, DIM,
                        TemporaryAccess.Material.OAK_PLANKS, 1L, 0L,
                        List.of(new TemporaryAccess.Cell(new GridPos(0, 64, 0), PLANKS))),
                "direct wooden staircase creation rejected");

        TargetKey highTarget = new TargetKey(DIM, 50, 66, 50);
        ConstructionJob job = new ConstructionJob("access-job", TOWN, BUILDING, DIM,
                "blueprint-access", SchemaVersion.CURRENT, List.of(PHASE));
        job.addPlace(PHASE, highTarget, STONE, STONE, 1, true);
        WorkPackage workPackage = f.pipeline.publish(job).get(0);
        f.pipeline.claim(workPackage.packageId(), "builder-1");
        StandPoint highStand = new StandPoint(DIM, new GridPos(51, 67, 50));
        BuildStepOptions options = new BuildStepOptions(null, List.of(highStand), 64, true);
        BuildStepResult result = f.pipeline.runPackage(workPackage.packageId(), "builder-1",
                options);

        checkEquals(BuildStepResult.Outcome.JOB_COMPLETE, result.outcome(),
                "high target completed through prepared access");
        checkEquals(List.of(BlockOperation.Phase.CHECK, BlockOperation.Phase.ENSURE_ITEM,
                        BlockOperation.Phase.RESOLVE_STAND, BlockOperation.Phase.PREPARE_ACCESS,
                        BlockOperation.Phase.MOVE, BlockOperation.Phase.ACT,
                        BlockOperation.Phase.VERIFY, BlockOperation.Phase.SETTLE),
                result.phases(), "frozen phase order including PREPARE_ACCESS");
        check(result.accessId() != null, "result carries the temporary access id");
        check(result.accessDisplay().contains("脚手架"), "display uses real access type");
        check(!result.accessDisplay().contains("施工楼梯"), "display never says construction stairs");
        checkEquals(2, f.settlement.ledgerEntries().size(),
                "access cells plus target block settled");
        checkEquals(0, f.backpack.quantity(SCAFFOLD), "real scaffold stock consumed");
        checkEquals(0, f.backpack.quantity(STONE), "real target stock consumed");
        checkEquals(STONE, f.world.blockAt(highTarget), "high target placed");
        checkEquals(BuildWorldPort.AIR, f.world.blockAt(new TargetKey(DIM, 51, 66, 50)),
                "temporary access was reclaimed after the last reference");
    }

    private static void testAccessLifecycleAndTeardown() {
        Fixture f = new Fixture(Map.of(), 64, 1);
        SiteAccessManager manager = f.pipeline.accessManager();
        String accessId = "teardown-access";
        List<TemporaryAccess.Cell> cells = List.of(
                new TemporaryAccess.Cell(new GridPos(20, 64, 20), SCAFFOLD),
                new TemporaryAccess.Cell(new GridPos(20, 65, 20), SCAFFOLD),
                new TemporaryAccess.Cell(new GridPos(20, 66, 20), SCAFFOLD));
        TemporaryAccess access = TemporaryAccess.plan(accessId, BUILDING, DIM,
                TemporaryAccess.Material.SCAFFOLD, 1L, 0L, cells);
        for (TemporaryAccess.Cell cell : access.cells()) {
            check(f.world.placeTemporaryCell(accessId,
                    new TargetKey(DIM, cell.pos().x(), cell.pos().y(), cell.pos().z()),
                    cell.itemId()), "registered temporary cell placed");
        }
        access.startBuilding();
        access.markAvailable();
        manager.registerAvailable(access);
        TargetKey playerBlock = new TargetKey(DIM, 21, 64, 20);
        TargetKey blueprintBlock = new TargetKey(DIM, 22, 64, 20);
        f.world.setPlayerBlock(playerBlock, STONE);
        f.world.setBlueprintBlock(blueprintBlock, "minecraft:oak_stairs");
        check(!f.world.removeTemporaryCell(accessId, playerBlock),
                "player block is never removed as temporary access");
        check(!f.world.removeTemporaryCell(accessId, blueprintBlock),
                "blueprint stair is never removed as temporary access");

        checkEquals(1, manager.acquire(accessId, "task-A"), "first task reference");
        checkEquals(2, manager.acquire(accessId, "task-B"), "second task reference");
        manager.beginDrain(accessId);
        checkEquals(TemporaryAccess.State.DRAINING, access.state(), "DRAINING state");
        expect(TemporaryAccess.StateException.class,
                () -> manager.acquire(accessId, "task-C"),
                "DRAINING rejects a new entrant");
        checkEquals(1, manager.release(accessId, "task-A"),
                "one shared reference remains");
        check(!access.canClear(), "CLEAR blocked while a reference remains");
        checkEquals(0, manager.release(accessId, "task-B"),
                "last reference released");
        checkEquals(TemporaryAccess.State.DISMANTLING, access.state(),
                "CLEAR issued only at zero references");

        GridPos top = new GridPos(20, 66, 20);
        f.world.setOccupied(top, true);
        SiteAccessManager.DismantleReport blocked = manager.dismantleAll(accessId);
        check(!blocked.complete(), "occupied corridor blocks teardown");
        checkEquals(0, blocked.removed().size(), "nothing removed while occupied");
        f.world.setOccupied(top, false);
        SiteAccessManager.DismantleReport report = manager.dismantleAll(accessId);
        check(report.complete(), "unoccupied corridor dismantles completely");
        checkEquals(List.of(66, 65, 64),
                report.removed().stream().map(GridPos::y).toList(),
                "teardown is top-down");
        checkEquals(List.of(new GridPos(20, 66, 20), new GridPos(20, 65, 20),
                        new GridPos(20, 64, 20)), f.world.temporaryRemovedOrder(),
                "world records only registered temporary cells in top-down order");
        checkEquals(STONE, f.world.blockAt(playerBlock), "player block survives");
        checkEquals("minecraft:oak_stairs", f.world.blockAt(blueprintBlock),
                "blueprint stair survives");
        checkEquals("脚手架", access.displayType(), "real access display type");
        check(!access.displayType().contains("施工楼梯"), "no construction-stair display text");
    }

    private static void testCursorSkipNoFalseCompletion() {
        Fixture f = new Fixture(Map.of(STONE, 3), 64, 3);
        f.enableNew();
        TargetKey first = new TargetKey(DIM, 60, 64, 0);
        TargetKey blocked = new TargetKey(DIM, 61, 64, 0);
        TargetKey third = new TargetKey(DIM, 62, 64, 0);
        f.world.setPlayerBlock(blocked, DIRT);
        ConstructionJob job = new ConstructionJob("skip-job", TOWN, BUILDING, DIM,
                "blueprint-skip", SchemaVersion.CURRENT, List.of(PHASE));
        job.addPlace(PHASE, first, STONE, STONE, 1, false);
        job.addPlace(PHASE, blocked, STONE, STONE, 1, false);
        job.addPlace(PHASE, third, STONE, STONE, 1, false);
        WorkPackage workPackage = f.pipeline.publish(job).get(0);
        checkEquals(3, workPackage.operations().size(), "one three-cell package");
        f.pipeline.claim(workPackage.packageId(), "builder-1");

        BuildStepResult firstResult = f.pipeline.step(workPackage.packageId(), "builder-1",
                BuildStepOptions.defaults(first, 62));
        checkEquals(BuildStepResult.Outcome.OPERATION_SUCCESS, firstResult.outcome(),
                "first cell succeeds");
        checkEquals(1, workPackage.workPackageCursor(), "cursor advances after first success");
        BuildStepResult failedResult = f.pipeline.step(workPackage.packageId(), "builder-1",
                BuildStepOptions.defaults(blocked, 62));
        checkEquals(BuildStepResult.Outcome.FAILED_SKIPPED, failedResult.outcome(),
                "middle cell failure is recorded as skipped");
        checkEquals(2, workPackage.workPackageCursor(), "cursor advances past the failed cell");
        checkEquals(BlockOperation.Status.SKIPPED,
                workPackage.operations().get(1).status(), "failed cell recorded as skipped");
        BuildStepResult result = f.pipeline.step(workPackage.packageId(), "builder-1",
                BuildStepOptions.defaults(third, 62));
        checkEquals(BuildStepResult.Outcome.FAILED, result.outcome(),
                "package with a skipped cell ends with an explicit failure");
        checkEquals(3, workPackage.workPackageCursor(), "cursor advanced past the failed cell");
        checkEquals(BlockOperation.Status.SUCCESS,
                workPackage.operations().get(0).status(), "first cell remains successful");
        checkEquals(BlockOperation.Status.SKIPPED,
                workPackage.operations().get(1).status(), "failed cell recorded as skipped");
        checkEquals(BlockOperation.Status.SUCCESS,
                workPackage.operations().get(2).status(), "third cell still completed");
        checkEquals(2, job.completedOperations(f.world), "verified completion count is two");
        check(!workPackage.isComplete(), "package never claims false completion");
        checkEquals(ConstructionJob.Status.FAILED, job.status(),
                "job records a final failure reason");
        check(!job.statusReason().isBlank(), "failure reason is present");
        checkEquals(STONE, f.world.blockAt(first), "completed cell A preserved");
        checkEquals(DIRT, f.world.blockAt(blocked), "player obstruction preserved");
        checkEquals(STONE, f.world.blockAt(third), "completed cell C preserved");
        checkEquals(2, f.settlement.ledgerEntries().size(),
                "only two successful cells were settled");
        checkEquals(1, f.backpack.quantity(STONE), "exactly two materials consumed");
    }

    private static void testFinalCellFailure() {
        Fixture f = new Fixture(Map.of(STONE, 1), 64, 1);
        f.enableNew();
        TargetKey target = new TargetKey(DIM, 70, 64, 0);
        f.world.setPlayerBlock(target, DIRT);
        ConstructionJob job = singleCellJob(f, "last-fail", target);
        WorkPackage workPackage = f.pipeline.publish(job).get(0);
        f.pipeline.claim(workPackage.packageId(), "builder-1");
        BuildStepResult result = f.pipeline.runPackage(workPackage.packageId(), "builder-1",
                BuildStepOptions.defaults(target, 62));
        checkEquals(BuildStepResult.Outcome.FAILED, result.outcome(),
                "last cell failure is FAILED");
        check(result.reason().contains("last construction cell"),
                "last-cell reason is explicit");
        checkEquals(ConstructionJob.Status.FAILED, job.status(), "job is FAILED");
        check(!workPackage.blockedReason().isBlank(), "package carries a blocked reason");
        checkEquals(0, f.pipeline.claims().snapshot().size(), "executor released");
        checkEquals(0, f.settlement.ledgerEntries().size(), "no settlement on failure");
        checkEquals(1, f.backpack.quantity(STONE), "no material consumed on failure");
        checkEquals(DIRT, f.world.blockAt(target), "player block not overwritten");

        Fixture blocked = new Fixture(Map.of(), 64, 1);
        blocked.enableNew();
        TargetKey emptyTarget = new TargetKey(DIM, 71, 64, 0);
        ConstructionJob blockedJob = singleCellJob(blocked, "last-blocked", emptyTarget);
        WorkPackage blockedPackage = blocked.pipeline.publish(blockedJob).get(0);
        blocked.pipeline.claim(blockedPackage.packageId(), "builder-1");
        BuildStepResult blockedResult = blocked.pipeline.runPackage(blockedPackage.packageId(),
                "builder-1", BuildStepOptions.defaults(emptyTarget, 62));
        checkEquals(BuildStepResult.Outcome.BLOCKED, blockedResult.outcome(),
                "missing last-cell material is BLOCKED");
        checkEquals(ConstructionJob.Status.BLOCKED, blockedJob.status(), "job is BLOCKED");
        check(blockedResult.reason().contains(STONE), "blocked last-cell reason names material");
        checkEquals(0, blocked.pipeline.claims().snapshot().size(), "blocked executor released");
    }

    private static void testSettlementLedgerAndNoFabrication() {
        Fixture f = new Fixture(Map.of(STONE, 2), 64, 2);
        f.enableNew();
        TargetKey first = new TargetKey(DIM, 80, 64, 0);
        TargetKey second = new TargetKey(DIM, 81, 64, 0);
        ConstructionJob job = new ConstructionJob("ledger-job", TOWN, BUILDING, DIM,
                "blueprint-ledger", SchemaVersion.CURRENT, List.of(PHASE));
        job.addPlace(PHASE, first, STONE, STONE, 1, false);
        job.addPlace(PHASE, second, STONE, STONE, 1, false);
        WorkPackage workPackage = f.pipeline.publish(job).get(0);
        f.pipeline.claim(workPackage.packageId(), "builder-1");

        BuildStepResult firstStep = f.pipeline.step(workPackage.packageId(), "builder-1",
                BuildStepOptions.defaults(first, 62));
        checkEquals(BuildStepResult.Outcome.OPERATION_SUCCESS, firstStep.outcome(),
                "first cell succeeds");
        checkEquals(1, f.settlement.ledgerEntries().size(), "one ledger line after first cell");
        LedgerEntry entry = f.settlement.ledgerEntries().get(0);
        checkEquals(LedgerEntry.Action.DEBIT, entry.action(), "construction material is debited");
        checkEquals(STONE, entry.itemId(), "ledger names the material");
        checkEquals(1, entry.count(), "ledger names the exact quantity");
        checkEquals(workPackage.packageId(), entry.taskId(), "ledger is tied to the package task");
        checkEquals(1, f.backpack.quantity(STONE), "backpack really decreased");

        BuildStepResult secondStep = f.pipeline.step(workPackage.packageId(), "builder-1",
                BuildStepOptions.defaults(second, 62));
        checkEquals(BuildStepResult.Outcome.JOB_COMPLETE, secondStep.outcome(),
                "second cell completes the job");
        checkEquals(2, f.settlement.ledgerEntries().size(), "two real debits total");
        checkEquals(0, f.backpack.quantity(STONE), "no stock remains");
        check(f.settlement.ledgerEntries().stream()
                        .noneMatch(line -> line.action() == LedgerEntry.Action.CREDIT),
                "construction never credits itself materials");
        checkEquals(STONE, f.world.blockAt(first), "first cell verified");
        checkEquals(STONE, f.world.blockAt(second), "second cell verified");

        Fixture empty = new Fixture(Map.of(), 64, 1);
        empty.enableNew();
        TargetKey target = new TargetKey(DIM, 90, 64, 0);
        ConstructionJob emptyJob = singleCellJob(empty, "empty-job", target);
        WorkPackage emptyPackage = empty.pipeline.publish(emptyJob).get(0);
        empty.pipeline.claim(emptyPackage.packageId(), "builder-1");
        BuildStepResult blocked = empty.pipeline.step(emptyPackage.packageId(), "builder-1",
                BuildStepOptions.defaults(target, 62));
        checkEquals(BuildStepResult.Outcome.BLOCKED, blocked.outcome(), "empty stock blocks");
        checkEquals(0, empty.settlement.ledgerEntries().size(), "empty stock writes no ledger");
        checkEquals(0, empty.backpack.quantity(STONE), "empty stock fabricates nothing");
        checkEquals(BuildWorldPort.AIR, empty.world.blockAt(target), "empty stock places nothing");
    }

    private static ConstructionJob singleCellJob(Fixture fixture, String jobId, TargetKey target) {
        ConstructionJob job = new ConstructionJob(jobId, TOWN, BUILDING, DIM,
                "blueprint-" + jobId, SchemaVersion.CURRENT, List.of(PHASE));
        job.addPlace(PHASE, target, STONE, STONE, 1, false);
        return job;
    }

    private static final class Fixture {
        private final FakeClock clock = new FakeClock(0L);
        private final WorldTransactionService settlement;
        private final BackpackPort backpack;
        private final InMemoryBuildWorld world = new InMemoryBuildWorld();
        private final ControlRouter router = new ControlRouter();
        private final ConstructionPipeline pipeline;

        private Fixture(Map<String, Integer> stock, int capacity, int packageSize) {
            settlement = new WorldTransactionService(clock, 128);
            backpack = new BackpackPort("builder-stock", capacity, stock);
            settlement.registerBackpack(backpack);
            ConstructionSettlementPort port = new ConstructionSettlementPort(
                    settlement, PortRef.backpack("builder-stock"));
            pipeline = new ConstructionPipeline(clock, router, settlement, port, world,
                    packageSize);
        }

        private void enableNew() {
            router.setTownMode(TOWN, ControlMode.NEW, "test", clock.now(),
                    "step-6 in-memory construction test");
        }
    }

    private static <T extends Throwable> T expect(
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
}
