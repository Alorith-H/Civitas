package com.civitas.ai.need;

import com.civitas.ai.build.TargetKeyLockTable;
import com.civitas.ai.core.ClaimRejectedException;
import com.civitas.ai.core.ClaimTable;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.ItemInventory;
import com.civitas.ai.core.LedgerEntry;
import com.civitas.ai.core.TaskRecord;
import com.civitas.ai.core.TaskReservation;
import com.civitas.ai.core.TaskStateMachine;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.nav.SpatialReservationManager;
import com.civitas.ai.supply.ControlRouter;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Standalone pure-JDK tests for step 7 (need activity stack + player
 * participation). No JUnit, Minecraft, NeoForge, GUI, or real world is used.
 */
public final class NeedActivityPrototypeTests {
    private static final String TOWN = "town";
    private static final String DIM = "overworld";
    private static final String STONE = "minecraft:stone";
    private static final String BREAD = "minecraft:bread";
    private static final String PICKAXE = "minecraft:wooden_pickaxe";
    private static final String BUILDER = "builder-1";

    private static int checks;
    private static int passedGroups;
    private static int failedGroups;

    private NeedActivityPrototypeTests() {
    }

    public static void main(String[] args) {
        System.out.println("Civitas pure-logic need activity stack / player participation tests (step 7)");
        run("1. default LEGACY refuses NEW need and player pipelines",
                NeedActivityPrototypeTests::testDefaultLegacy);
        run("2. higher priority interrupts; equal/lower priority does not",
                NeedActivityPrototypeTests::testPriority);
        run("3. duplicate need rejected; default depth limit is 3",
                NeedActivityPrototypeTests::testDuplicatesAndDepth);
        run("4. interrupt releases box/spatial locks and keeps backpack",
                NeedActivityPrototypeTests::testSafeBoundary);
        run("5. suspended lease timeout hands over and releases executor",
                NeedActivityPrototypeTests::testSuspensionTimeout);
        run("6. restore re-validates and refuses a stale context",
                NeedActivityPrototypeTests::testRestoreValidation);
        run("7. EAT without real food blocks; real stock is consumed",
                NeedActivityPrototypeTests::testFoodAndToolDependency);
        run("8. auxiliary needs never create a second production lease",
                NeedActivityPrototypeTests::testNoSecondLease);
        run("9. player takeover revokes NPC claim, locks target, contributes once",
                NeedActivityPrototypeTests::testPlayerTakeover);
        run("10. player real-stock supply clears a material block",
                NeedActivityPrototypeTests::testPlayerSupplyUnblocks);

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
            System.out.printf("[PASS] %-78s (%d checks)%n", name, checks - start);
        } catch (Throwable failure) {
            failedGroups++;
            System.out.printf("[FAIL] %-78s (%d checks)%n", name, checks - start);
            failure.printStackTrace(System.out);
        }
    }

    private static void testDefaultLegacy() {
        Fixture f = new Fixture();
        Work work = f.work("work-legacy", target(0));
        InterruptCoordinator.InterruptResult result = f.coordinator.interrupt(
                work.task(), work.token(), NeedKind.EAT);

        checkEquals(InterruptCoordinator.Outcome.REFUSED_LEGACY, result.outcome(),
                "LEGACY refuses the NEW need interrupt");
        check(!result.reason().isBlank(), "LEGACY refusal explains itself");
        checkEquals(TaskStatus.RUNNING, work.task().status(), "task stays RUNNING under LEGACY");
        check(f.claims.claimOf(work.task().taskId()) != null, "NPC claim is untouched");
        check(f.stack.isEmpty(), "no recovery frame under LEGACY");
        checkEquals(0, f.foodInventory.quantity(BREAD), "no food is created");

        PlayerParticipation.TakeoverResult takeover = f.participation.takeover(
                work.task(), "alice");
        check(!takeover.accepted(), "LEGACY refuses NEW player takeover");
        check(work.task().assigneeId() != null, "NPC still owns the task");
        check(f.participation.activeClaims().isEmpty(), "no player ownership record");
        checkEquals(ControlMode.LEGACY, f.router.defaultMode(), "router default stays LEGACY");
    }

    private static void testPriority() {
        Fixture lower = new Fixture();
        lower.newMode();
        Work lowerWork = lower.work("work-social", target(1));
        InterruptCoordinator.InterruptResult social = lower.coordinator.interrupt(
                lowerWork.task(), lowerWork.token(), NeedKind.SOCIAL);
        checkEquals(InterruptCoordinator.Outcome.REFUSED_PRIORITY, social.outcome(),
                "social does not interrupt work");
        checkEquals(TaskStatus.RUNNING, lowerWork.task().status(), "work continues after refusal");
        check(lower.stack.isEmpty(), "no frame for a lower priority need");

        Fixture f = new Fixture();
        f.newMode();
        f.foodInventory.add(BREAD, 4);
        Work work = f.work("work-eat", target(2));
        InterruptCoordinator.InterruptResult eat = f.coordinator.interrupt(
                work.task(), work.token(), NeedKind.EAT);
        check(eat.started(), "EAT interrupts WORK");
        checkEquals(TaskStatus.SUSPENDED, work.task().status(), "WORK is suspended");
        checkEquals(NeedKind.EAT, f.stack.peek().orElseThrow().need(), "EAT is on top");
        checkEquals(3, f.foodInventory.quantity(BREAD), "exactly one real meal consumed");

        ClaimToken suspendedToken = f.claims.claimOf(work.task().taskId());
        InterruptCoordinator.InterruptResult duplicate = f.coordinator.interrupt(
                work.task(), suspendedToken, NeedKind.EAT);
        checkEquals(InterruptCoordinator.Outcome.REFUSED_DUPLICATE, duplicate.outcome(),
                "same need cannot be pushed twice");

        InterruptCoordinator.InterruptResult lowerAgain = f.coordinator.interrupt(
                work.task(), suspendedToken, NeedKind.SOCIAL);
        checkEquals(InterruptCoordinator.Outcome.REFUSED_PRIORITY, lowerAgain.outcome(),
                "lower priority cannot interrupt EAT");

        InterruptCoordinator.InterruptResult sleep = f.coordinator.interrupt(
                work.task(), suspendedToken, NeedKind.SLEEP);
        checkEquals(InterruptCoordinator.Outcome.REFUSED_PRIORITY, sleep.outcome(),
                "sleep priority is below urgent hunger");

        Fixture equal = new Fixture();
        equal.newMode();
        Work equalWork = equal.work("work-shelter", target(3));
        InterruptCoordinator.InterruptResult shelter = equal.coordinator.interrupt(
                equalWork.task(), equalWork.token(), NeedKind.SHELTER);
        check(shelter.started(), "SHELTER interrupts WORK");
        ClaimToken shelterToken = equal.claims.claimOf(equalWork.task().taskId());
        InterruptCoordinator.InterruptResult equalSleep = equal.coordinator.interrupt(
                equalWork.task(), shelterToken, NeedKind.SLEEP);
        checkEquals(InterruptCoordinator.Outcome.REFUSED_PRIORITY, equalSleep.outcome(),
                "equal priority cannot interrupt sleep/weather");

        NeedEvaluator evaluator = new NeedEvaluator();
        NeedDecision danger = evaluator.evaluate(new NeedSignals(
                true, 20, 0, false, 0, true, false, Set.of()));
        checkEquals(NeedKind.DANGER, danger.need(), "immediate danger is highest");
        NeedDecision hungry = new NeedEvaluator().evaluate(new NeedSignals(
                false, 4, 0, false, 0, true, false, Set.of()));
        checkEquals(NeedKind.EAT, hungry.need(), "urgent hunger outranks work");
        NeedDecision normalWork = new NeedEvaluator().evaluate(new NeedSignals(
                false, 20, 0, false, 0, true, false, Set.of()));
        checkEquals(NeedKind.WORK, normalWork.need(), "work outranks idle/social");
    }

    private static void testDuplicatesAndDepth() {
        ActivityStack stack = new ActivityStack();
        checkEquals(3, stack.maxDepth(), "default depth limit is 3");
        check(pushWork(stack, "depth-work", 0L).accepted(), "WORK frame accepted");
        check(stack.pushNeed(NeedKind.EAT, 0L).accepted(), "EAT frame accepted");
        check(stack.pushNeed(NeedKind.DANGER, 0L).accepted(), "DANGER frame accepted");
        checkEquals(3, stack.depth(), "stack reaches the default depth limit");
        checkEquals(ActivityStack.PushStatus.REJECTED_DUPLICATE,
                stack.pushNeed(NeedKind.EAT, 0L).status(),
                "duplicate need is rejected before the full-depth check");

        ActivityStack limited = new ActivityStack(2, 50L);
        check(pushWork(limited, "limited-work", 0L).accepted(), "limited WORK accepted");
        check(limited.pushNeed(NeedKind.EAT, 0L).accepted(), "limited EAT accepted");
        checkEquals(ActivityStack.PushStatus.REJECTED_DEPTH,
                limited.pushNeed(NeedKind.DANGER, 0L).status(),
                "higher priority still cannot exceed depth 2");
        checkEquals(2, limited.depth(), "rejected frame is not stored");

        Fixture f = new Fixture();
        f.newMode();
        f.foodInventory.add(BREAD, 2);
        Work work = f.work("work-stack", target(4));
        check(f.coordinator.interrupt(work.task(), work.token(), NeedKind.EAT).started(),
                "coordinator accepts EAT");
        checkEquals(2, f.stack.depth(), "coordinator stack has WORK + EAT");
        checkEquals(ActivityStack.PushStatus.REJECTED_DUPLICATE,
                f.stack.pushNeed(NeedKind.EAT, f.clock.now()).status(),
                "direct duplicate push rejected");
    }

    private static void testSafeBoundary() {
        Fixture f = new Fixture();
        f.newMode();
        f.foodInventory.add(BREAD, 2);
        Work work = f.work("work-boundary", target(5));
        ClaimToken boundaryToken = f.prepareBoundary(work);

        ItemInventory backpack = new ItemInventory("builder-backpack");
        backpack.add(STONE, 3);
        InterruptCoordinator.InterruptResult result = f.coordinator.interrupt(
                work.task(), boundaryToken, NeedKind.EAT, backpack);

        check(result.started(), "EAT interrupt starts");
        checkEquals(TaskStatus.SUSPENDED, work.task().status(), "task suspended");
        check(work.task().reserved().isEmpty(), "task box reservations cleared");
        checkEquals(0, f.boxes.totalHolds(), "box reservation port released");
        checkEquals(0, f.spatial.heldBy(work.task().taskId()), "spatial locks released");
        check(!f.nav.isActive(work.task().taskId()), "old navigation intent stopped");
        checkEquals(3, backpack.quantity(STONE), "backpack material retained");
        checkEquals(3, result.retainedBackpack().get(STONE), "retained snapshot matches");
        check(result.releasedBoxReservations() > 0, "box release count reported");
        check(result.releasedSpatialLocks() > 0, "spatial release count reported");
    }

    private static void testSuspensionTimeout() {
        Fixture f = new Fixture();
        f.newMode();
        f.foodInventory.add(BREAD, 2);
        Work work = f.work("work-timeout", target(6));
        ClaimToken boundaryToken = f.prepareBoundary(work);

        check(f.coordinator.interrupt(work.task(), boundaryToken, NeedKind.EAT).started(),
                "EAT interrupt starts");
        checkEquals(TaskStatus.SUSPENDED, work.task().status(), "task suspended");
        checkEquals(1, f.coordinator.suspendedLeaseCount(), "one bounded suspended lease");

        f.clock.advance(ActivityStack.DEFAULT_SUSPENSION_LIMIT_TICKS + 1L);
        List<InterruptCoordinator.HandoverResult> handovers = f.coordinator.expireSuspensions();
        checkEquals(1, handovers.size(), "one expired suspension handed over");
        checkEquals(TaskStatus.BLOCKED, work.task().status(), "expired task becomes BLOCKED");
        check(work.task().assigneeId() == null, "executor released");
        check(f.claims.claimOf(work.task().taskId()) == null, "lease released");
        checkEquals(0, f.coordinator.suspendedLeaseCount(), "no suspended bookkeeping left");
        check(f.stack.frames().stream().noneMatch(ActivityFrame::productionFrame),
                "suspended production frame removed");
        checkEquals(0, f.spatial.heldBy(work.task().taskId()), "spatial locks released again");
        checkEquals(TaskStatus.BLOCKED, handovers.get(0).status(), "handover reports BLOCKED");
    }

    private static void testRestoreValidation() {
        Fixture missingNeed = new Fixture();
        missingNeed.newMode();
        missingNeed.foodInventory.add(BREAD, 2);
        Work missingWork = missingNeed.work("work-restore-need", target(7));
        check(missingNeed.coordinator.interrupt(missingWork.task(), missingWork.token(),
                NeedKind.EAT).started(), "EAT interrupt starts");
        check(missingNeed.coordinator.finishNeed(NeedKind.EAT), "EAT need finishes");
        InterruptCoordinator.RestoreResult rejected = missingNeed.coordinator.restore(
                missingWork.task(), new RestoreCheck(false, true, true, true));
        checkEquals(InterruptCoordinator.RestoreOutcome.FAILED_HANDED_OVER,
                rejected.outcome(), "failed need validation refuses restore");
        checkEquals(TaskStatus.BLOCKED, missingWork.task().status(),
                "failed restore hands over to BLOCKED");
        check(missingNeed.claims.claimOf(missingWork.task().taskId()) == null,
                "failed restore releases the lease");
        check(missingNeed.stack.isEmpty(), "failed restore removes the frame");

        Fixture changedTarget = new Fixture();
        changedTarget.newMode();
        changedTarget.foodInventory.add(BREAD, 2);
        Work changedWork = changedTarget.work("work-restore-target", target(8));
        check(changedTarget.coordinator.interrupt(changedWork.task(), changedWork.token(),
                NeedKind.EAT).started(), "EAT interrupt starts");
        check(changedTarget.coordinator.finishNeed(NeedKind.EAT), "EAT need finishes");
        changedWork.task().setTarget(target(80));
        InterruptCoordinator.RestoreResult stale = changedTarget.coordinator.restore(
                changedWork.task(), RestoreCheck.allValid());
        checkEquals(InterruptCoordinator.RestoreOutcome.FAILED_HANDED_OVER,
                stale.outcome(), "changed target/revision refuses restore");
        checkEquals(TaskStatus.BLOCKED, changedWork.task().status(),
                "stale context is not blindly restored");

        Fixture valid = new Fixture();
        valid.newMode();
        valid.foodInventory.add(BREAD, 2);
        Work validWork = valid.work("work-restore-ok", target(9));
        check(valid.coordinator.interrupt(validWork.task(), validWork.token(),
                NeedKind.EAT).started(), "EAT interrupt starts");
        check(valid.coordinator.finishNeed(NeedKind.EAT), "EAT need finishes");
        InterruptCoordinator.RestoreResult restored = valid.coordinator.restore(
                validWork.task(), RestoreCheck.allValid());
        checkEquals(InterruptCoordinator.RestoreOutcome.RESTORED, restored.outcome(),
                "fully re-validated context restores");
        checkEquals(TaskStatus.RUNNING, validWork.task().status(), "task returns to RUNNING");
        check(restored.token() != null && valid.sm.checkLease(restored.token()).valid(),
                "restored lease token is current");
        check(valid.stack.isEmpty(), "restored frame removed");
    }

    private static void testFoodAndToolDependency() {
        Fixture f = new Fixture();
        f.newMode();
        Work work = f.work("work-food", target(10));
        ItemInventory backpack = new ItemInventory("builder-backpack");
        backpack.add(STONE, 2);

        InterruptCoordinator.InterruptResult blocked = f.coordinator.evaluateAndInterrupt(
                work.task(), work.token(), NeedSignals.hungry(2), backpack);
        checkEquals(InterruptCoordinator.Outcome.BLOCKED_NO_FOOD, blocked.outcome(),
                "EAT blocks when no real food exists");
        checkEquals(TaskStatus.RUNNING, work.task().status(),
                "production is not suspended without food");
        check(f.claims.claimOf(work.task().taskId()) != null, "lease stays valid");
        check(f.stack.isEmpty(), "no EAT frame without food");
        checkEquals(0, f.foodInventory.quantity(BREAD), "no bread fabricated");
        check(!f.foodInventory.snapshot().containsKey(BREAD), "food stock remains empty");
        checkEquals(1, f.coordinator.supplyWaits().size(), "supply wait registered");
        checkEquals(2, backpack.quantity(STONE), "backpack untouched by blocked EAT");

        f.foodInventory.add(BREAD, 1);
        InterruptCoordinator.InterruptResult ate = f.coordinator.interrupt(
                work.task(), f.claims.claimOf(work.task().taskId()), NeedKind.EAT, backpack);
        check(ate.started(), "EAT starts once real food exists");
        checkEquals(0, f.foodInventory.quantity(BREAD), "real meal consumed");
        checkEquals(TaskStatus.SUSPENDED, work.task().status(), "task suspended for EAT");

        NeedEvaluator evaluator = new NeedEvaluator();
        NeedDecision dependency = evaluator.evaluate(new NeedSignals(
                false, 20, 0, false, 0, true, false, Set.of(PICKAXE)));
        checkEquals(NeedKind.WORK, dependency.need(),
                "missing tool does not become a physiological need");
        checkEquals(List.of(PICKAXE), dependency.taskDependencies(),
                "missing tool is reported as a task dependency");
    }

    private static void testNoSecondLease() {
        Fixture f = new Fixture();
        f.newMode();
        f.foodInventory.add(BREAD, 3);
        Work work = f.work("work-lease", target(11));
        long epochBefore = work.token().claimEpoch();

        check(f.coordinator.interrupt(work.task(), work.token(), NeedKind.EAT).started(),
                "EAT interrupts work");
        checkEquals(1, f.claims.snapshot().size(), "only the production lease exists");
        ClaimToken suspended = f.claims.claimOf(work.task().taskId());
        checkEquals(epochBefore, suspended.claimEpoch(), "suspension does not create a new epoch");

        InterruptCoordinator.InterruptResult danger = f.coordinator.interrupt(
                work.task(), suspended, NeedKind.DANGER);
        check(danger.started(), "danger stacks above EAT");
        checkEquals(3, f.stack.depth(), "WORK -> EAT -> DANGER");
        checkEquals(1, f.claims.snapshot().size(), "auxiliary needs add no production lease");
        check(f.claims.claimOfCitizen(BUILDER) != null, "the same single lease still exists");
        checkEquals(epochBefore, f.claims.claimOf(work.task().taskId()).claimEpoch(),
                "stacked needs leave the epoch unchanged");
        checkEquals(1, (int) f.stack.frames().stream()
                        .filter(ActivityFrame::productionFrame).count(),
                "exactly one production frame");
        checkEquals(2, (int) f.stack.frames().stream()
                        .filter(frame -> !frame.productionFrame()).count(),
                "EAT and DANGER frames exist without production leases");
    }

    private static void testPlayerTakeover() {
        Fixture f = new Fixture();
        f.newMode();
        Work work = f.work("work-player", target(12));

        PlayerParticipation.TakeoverResult takeover = f.participation.takeover(
                work.task(), "alice");
        check(takeover.accepted(), "player takeover accepted under NEW");
        checkEquals(TaskStatus.BLOCKED, work.task().status(),
                "taken-over task is not claimable");
        check(f.claims.claimOf(work.task().taskId()) == null, "NPC claim revoked");
        check(work.task().assigneeId() == null, "NPC executor cleared");
        check(f.participation.isPlayerHeld(work.task().targetKey()),
                "player holds the target lock");
        checkEquals("player:alice:work-player",
                f.targetLocks.holder(work.task().targetKey()).ownerId(),
                "target lock owner is the player/task pair");

        boolean npcReclaimDenied = false;
        try {
            f.sm.claim(work.task(), "builder-2", 400L);
        } catch (ClaimRejectedException expected) {
            npcReclaimDenied = true;
        }
        check(npcReclaimDenied, "NPC cannot re-claim a player-held task");

        PlayerParticipation.ContributionResult first = f.participation.recordContribution(
                takeover.claim(), work.task());
        check(first.recorded(), "first player contribution recorded");
        checkEquals(1, f.board.contributionCount(work.task().targetKey()),
                "contribution counted once");
        PlayerParticipation.ContributionResult second = f.participation.recordContribution(
                takeover.claim(), work.task());
        check(!second.recorded(), "second player contribution is a duplicate");
        checkEquals(1, f.board.contributionCount(work.task().targetKey()),
                "progress was not written twice");
        checkEquals("alice", f.board.contribution(work.task().targetKey())
                .orElseThrow().playerId(), "contribution keeps its author");

        TaskRecord secondTask = new TaskRecord("work-player-2", TOWN,
                "BUILD_WORK_PACKAGE", f.clock.now());
        secondTask.setTarget(target(12));
        boolean targetLocked = false;
        try {
            f.participation.claimAsNpc(secondTask, "builder-3", 400L);
        } catch (ClaimRejectedException expected) {
            targetLocked = true;
            checkEquals(ClaimRejectedException.Reason.TARGET_LOCKED, expected.reason(),
                    "NPC claim reports the player target lock");
        }
        check(targetLocked, "same targetKey cannot be claimed by an NPC while player holds it");
        checkEquals(TaskStatus.OPEN, secondTask.status(),
                "rejected NPC claim leaves the task untouched");
        check(f.claims.claimOf(secondTask.taskId()) == null,
                "no hidden NPC lease after the target-lock rejection");

        check(f.participation.releaseTakeover(takeover.claim(), work.task()),
                "player releases the target");
        check(!f.participation.isPlayerHeld(work.task().targetKey()), "target lock released");
        checkEquals(TaskStatus.OPEN, work.task().status(), "released task is OPEN");
        ClaimToken npcAgain = f.participation.claimAsNpc(work.task(), "builder-4", 400L);
        check(npcAgain != null, "NPC can claim after the player releases");
    }

    private static void testPlayerSupplyUnblocks() {
        Fixture f = new Fixture();
        f.newMode();
        TaskRecord task = new TaskRecord("work-supply", TOWN, "BUILD_WORK_PACKAGE",
                f.clock.now());
        task.setTarget(target(13));
        task.setItem(STONE, 4);
        f.sm.transition(task, TaskStatus.BLOCKED, "missing stone for construction");
        ItemInventory site = new ItemInventory("site-crate");

        PlayerParticipation.DepositResult first = f.participation.depositMaterial(
                task, site, "alice", "deposit-1", STONE, 2);
        check(first.deposited(), "first real player deposit accepted");
        check(!first.unblocked(), "partial stock does not clear the block");
        checkEquals(TaskStatus.BLOCKED, task.status(), "task still blocked");
        checkEquals(2, site.quantity(STONE), "real stock received first half");

        PlayerParticipation.DepositResult second = f.participation.depositMaterial(
                task, site, "alice", "deposit-2", STONE, 2);
        check(second.deposited(), "second real player deposit accepted");
        check(second.unblocked(), "full real stock clears the block");
        checkEquals(TaskStatus.OPEN, task.status(), "task reopens for scheduling");
        checkEquals(4, site.quantity(STONE), "real stock is exactly the supplied amount");
        checkEquals(2, f.participation.ledger().size(), "each deposit has one ledger entry");
        LedgerEntry entry = second.ledgerEntry();
        checkEquals("player:alice", entry.source(), "ledger names the player source");
        checkEquals("site-crate", entry.destination(), "ledger names the real container");

        PlayerParticipation.DepositResult replay = f.participation.depositMaterial(
                task, site, "alice", "deposit-2", STONE, 2);
        check(!replay.deposited(), "duplicate operationId is idempotent");
        checkEquals(4, site.quantity(STONE), "replay did not duplicate items");
        checkEquals(2, f.participation.ledger().size(), "replay did not add a ledger entry");

        Fixture legacy = new Fixture();
        TaskRecord legacyTask = new TaskRecord("work-supply-legacy", TOWN,
                "BUILD_WORK_PACKAGE", legacy.clock.now());
        legacyTask.setTarget(target(14));
        legacyTask.setItem(STONE, 1);
        legacy.sm.transition(legacyTask, TaskStatus.BLOCKED, "missing stone");
        ItemInventory legacySite = new ItemInventory("legacy-site");
        PlayerParticipation.DepositResult refused = legacy.participation.depositMaterial(
                legacyTask, legacySite, "alice", "legacy-deposit", STONE, 1);
        check(!refused.deposited(), "default LEGACY refuses NEW player supply");
        checkEquals(0, legacySite.quantity(STONE), "nothing was fabricated under LEGACY");
        checkEquals(TaskStatus.BLOCKED, legacyTask.status(), "legacy block remains");
    }

    private static ActivityStack.PushResult pushWork(ActivityStack stack, String taskId,
                                                     long now) {
        return stack.pushWork(taskId, target(0), 1L, 1L, 1_000L,
                TaskStatus.RUNNING, now, Map.of());
    }

    private static TargetKey target(int x) {
        return new TargetKey(DIM, x, 64, 0);
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void checkEquals(Object expected, Object actual, String message) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message + " (expected " + expected + ", actual "
                    + actual + ")");
        }
    }

    private record Work(TaskRecord task, ClaimToken token) {
    }

    private static final class Fixture {
        final FakeClock clock = new FakeClock(100L);
        final ClaimTable claims = new ClaimTable(clock);
        final TaskStateMachine sm = new TaskStateMachine(claims, clock);
        final ControlRouter router = new ControlRouter();
        final ActivityStack stack = new ActivityStack();
        final NeedEvaluator evaluator = new NeedEvaluator();
        final ItemInventory foodInventory = new ItemInventory("food-chest");
        final FoodStockPort food = new FoodStockPort.InventoryFoodStock(
                foodInventory, BREAD, 1);
        final BoxReservationPort.InMemoryBoxReservations boxes =
                new BoxReservationPort.InMemoryBoxReservations();
        final NavigationIntentPort.InMemoryNavigationIntents nav =
                new NavigationIntentPort.InMemoryNavigationIntents();
        final SpatialReservationManager spatial = new SpatialReservationManager();
        final InterruptCoordinator coordinator = new InterruptCoordinator(clock, claims,
                sm, router, stack, evaluator,
                new InterruptPorts(food, boxes, nav, spatial));
        final TargetKeyLockTable targetLocks = new TargetKeyLockTable();
        final ContributionBoard board = new ContributionBoard();
        final PlayerParticipation participation = new PlayerParticipation(clock, claims,
                sm, router, targetLocks, board);

        void newMode() {
            router.setTownMode(TOWN, ControlMode.NEW, "test", clock.now(),
                    "enable NEW need/player pipeline for this fixture");
        }

        Work work(String taskId, TargetKey targetKey) {
            return work(taskId, targetKey, BUILDER);
        }

        Work work(String taskId, TargetKey targetKey, String citizenId) {
            TaskRecord task = new TaskRecord(taskId, TOWN, "BUILD_WORK_PACKAGE",
                    clock.now());
            task.setTarget(targetKey);
            sm.claim(task, citizenId, 400L);
            sm.transition(task, TaskStatus.RUNNING, "start work in fixture");
            ClaimToken current = claims.claimOf(taskId);
            if (current == null) {
                throw new AssertionError("fixture failed to establish a running claim");
            }
            return new Work(task, current);
        }

        ClaimToken prepareBoundary(Work work) {
            String taskId = work.task().taskId();
            boxes.reserve(taskId, "crate", STONE, 2);
            nav.begin(taskId);
            spatial.tryAcquire(List.of(new SpatialReservationManager.Key(
                    work.task().targetKey(), SpatialReservationManager.Kind.STAND)),
                    taskId, clock.now(), 1_000L);
            work.task().setReserved(List.of(new TaskReservation(
                    "crate", STONE, 2, "site-crate")));
            // A real reservation update advances taskRevision; the claim table
            // must be synchronised before navigation/reservation callbacks use
            // the current token.
            claims.syncRevision(taskId, work.task().taskRevision());
            ClaimToken current = claims.claimOf(taskId);
            if (current == null) {
                throw new AssertionError("fixture lost the claim during boundary setup");
            }
            return current;
        }
    }
}
