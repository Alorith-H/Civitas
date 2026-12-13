package com.civitas.ai.nav;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.TargetKey;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Standalone pure-JDK tests for the step-3 navigation/climb prototype. They do
 * not use JUnit, Minecraft, NeoForge or a game client.
 */
public final class NavClimbPrototypeTests {

    private static final String DIM = "minecraft:overworld";

    private static int checks;
    private static int passedGroups;
    private static int failedGroups;

    private NavClimbPrototypeTests() {
    }

    public static void main(String[] args) {
        System.out.println("Civitas pure-logic navigation & climb prototype tests (step 3)");
        run("1. unique navigation entry, stale token/sequence, idempotent stop",
                NavClimbPrototypeTests::testNavigationEntry);
        run("2. control arbitration and no collision-toggle API",
                NavClimbPrototypeTests::testControlArbitration);
        run("3. arrival requires stand + interaction; active build target stands rejected",
                NavClimbPrototypeTests::testArrivalAndStands);
        run("4. windowed stall recovery order and bounded budget",
                NavClimbPrototypeTests::testStallDetector);
        run("5. climb up/down explicit phase sequences",
                NavClimbPrototypeTests::testClimbSequences);
        run("6. invalid channel safe exit and borrow-not-own",
                NavClimbPrototypeTests::testClimbInvalidChannel);
        run("7. access material order and OAK_PLANKS rejection",
                NavClimbPrototypeTests::testAccessMaterials);
        run("8. temporary access lifecycle, refs, top-down dismantle",
                NavClimbPrototypeTests::testAccessLifecycle);
        run("9. multi-task shared access references",
                NavClimbPrototypeTests::testSharedAccess);
        run("10. failure cooldown key and early world-version release",
                NavClimbPrototypeTests::testFailureCooldown);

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
            System.out.printf("[PASS] %-62s (%d checks)%n", name, checks - start);
        } catch (Throwable failure) {
            failedGroups++;
            System.out.printf("[FAIL] %-62s (%d checks)%n", name, checks - start);
            failure.printStackTrace(System.out);
        }
    }

    private static void testNavigationEntry() {
        FakeClock clock = new FakeClock(0L);
        ClaimToken first = token("task-1", "builder-1", 1L, 4L, 5_000L);
        ClaimToken second = token("task-1", "builder-1", 2L, 4L, 5_000L);
        ClaimToken[] current = {first};
        ControlArbiter control = new ControlArbiter();
        NavigationAdapter nav = new NavigationAdapter(
                "builder-1", token -> token.equals(current[0]), control, clock::now);

        expectNavReason(NavigationAdapter.RejectReason.NO_TOKEN,
                () -> nav.requestPath(null), "null request/token rejected");

        NavigationAdapter.Request firstRequest = request(
                first, new StandPoint(DIM, new GridPos(10, 64, 10)),
                NavigationAdapter.MoveKind.PATH, 1L);
        NavigationAdapter.Result accepted = nav.requestPath(firstRequest);
        checkEquals(NavigationAdapter.Outcome.ACCEPTED, accepted.outcome(), "first path accepted");
        checkEquals(NavigationAdapter.Status.PATHING, nav.status(), "pathing status");
        checkEquals(1, nav.pathComputeCount(), "first path computed");

        current[0] = second;
        expectNavReason(NavigationAdapter.RejectReason.STALE_TOKEN,
                () -> nav.requestPath(request(first,
                        new StandPoint(DIM, new GridPos(11, 64, 10)),
                        NavigationAdapter.MoveKind.PATH, 2L)),
                "old epoch rejected even with newer sequence");
        checkEquals(1L, nav.activeRequest().sequence(), "stale token cannot cancel current path");
        checkEquals(0, nav.stopCount(), "stale token must not stop current path");

        current[0] = first;
        expectNavReason(NavigationAdapter.RejectReason.STALE_SEQUENCE,
                () -> nav.requestPath(request(first,
                        new StandPoint(DIM, new GridPos(12, 64, 10)),
                        NavigationAdapter.MoveKind.PATH, 1L)),
                "old sequence rejected");
        checkEquals(1L, nav.activeRequest().sequence(), "old sequence does not overwrite");
        checkEquals(0, nav.stopCount(), "old sequence does not stop current path");

        NavigationAdapter.Request replacement = request(first,
                new StandPoint(DIM, new GridPos(12, 64, 10)),
                NavigationAdapter.MoveKind.PATH, 2L);
        NavigationAdapter.Result replaced = nav.requestPath(replacement);
        checkEquals(NavigationAdapter.Outcome.ACCEPTED, replaced.outcome(), "newer sequence accepted");
        checkEquals(2L, nav.activeRequest().sequence(), "new request is active");
        checkEquals(1, nav.stopCount(), "changing target stops the old path first");
        List<String> events = nav.events();
        int stopIndex = lastIndexStartingWith(events, "STOP seq=1");
        int acceptIndex = lastIndexStartingWith(events, "ACCEPT PATH seq=2");
        check(stopIndex >= 0 && acceptIndex > stopIndex,
                "events show STOP before ACCEPT for target change");

        NavigationAdapter.Result stopped = nav.stop(first, 2L, "manual cancel");
        checkEquals(NavigationAdapter.Outcome.STOPPED, stopped.outcome(), "stop accepted");
        int stopsAfterFirst = nav.stopCount();
        NavigationAdapter.Result stoppedAgain = nav.stop(first, 2L, "manual cancel");
        checkEquals(NavigationAdapter.Outcome.NOOP, stoppedAgain.outcome(), "second stop is no-op");
        checkEquals(stopsAfterFirst, nav.stopCount(), "idempotent stop does not increment");
        check(control.isIdle(), "stop releases all control channels");

        // A valid path to the same target is reused instead of recomputed.
        NavigationAdapter.Request p1 = request(first,
                new StandPoint(DIM, new GridPos(20, 64, 20)),
                NavigationAdapter.MoveKind.PATH, 3L);
        nav.requestPath(p1);
        nav.markProgress();
        NavigationAdapter.Result reuse = nav.requestPath(request(first,
                new StandPoint(DIM, new GridPos(20, 64, 20)),
                NavigationAdapter.MoveKind.PATH, 4L));
        checkEquals(NavigationAdapter.Outcome.EXISTING_PATH, reuse.outcome(),
                "same target while progressing reuses path");
        checkEquals(3, nav.pathComputeCount(), "reused path is not recomputed");
    }

    private static void testControlArbitration() {
        ClaimToken token = token("task-2", "builder-2", 1L, 1L, 5_000L);
        ControlArbiter control = new ControlArbiter();
        ControlArbiter.RejectedException noToken = expect(
                ControlArbiter.RejectedException.class,
                () -> control.acquire(null, Set.of(ControlArbiter.Kind.MOVE)),
                "arbiter rejects no-token control");
        checkEquals(ControlArbiter.RejectReason.NO_TOKEN, noToken.reason(),
                "no-token control reason");

        FakeClock clock = new FakeClock(0L);
        ClaimToken[] current = {token};
        NavigationAdapter nav = new NavigationAdapter(
                "builder-2", value -> value.equals(current[0]), control, clock::now);
        nav.requestPath(request(token, new StandPoint(DIM, new GridPos(1, 64, 1)),
                NavigationAdapter.MoveKind.PATH, 1L));
        checkEquals(token, control.ownerOf(ControlArbiter.Kind.MOVE), "MOVE acquired");
        checkEquals(token, control.ownerOf(ControlArbiter.Kind.LOOK), "LOOK acquired");

        NavigationAdapter.RejectedException jumpConflict = expectNavReason(
                NavigationAdapter.RejectReason.JUMP_WHILE_MOVING,
                () -> nav.requestJump(request(token, new StandPoint(DIM, new GridPos(2, 64, 1)),
                        NavigationAdapter.MoveKind.JUMP, 2L)),
                "jump while MOVE is active rejected");
        checkEquals(1L, nav.activeRequest().sequence(), "rejected jump leaves path active");

        ClaimToken other = token("task-3", "builder-2", 3L, 1L, 5_000L);
        ControlArbiter.RejectedException conflict = expect(
                ControlArbiter.RejectedException.class,
                () -> control.acquire(other, Set.of(ControlArbiter.Kind.JUMP)),
                "separate MOVE/JUMP owners conflict");
        checkEquals(ControlArbiter.RejectReason.CONFLICT, conflict.reason(),
                "conflict reason");
        control.release(token);
        control.acquire(other, Set.of(ControlArbiter.Kind.MOVE, ControlArbiter.Kind.JUMP));
        checkEquals(other, control.ownerOf(ControlArbiter.Kind.MOVE), "new owner after release");
        checkEquals(other, control.ownerOf(ControlArbiter.Kind.JUMP), "jump owner after release");

        assertNoCollisionToggleApi(NavigationAdapter.class);
        assertNoCollisionToggleApi(ControlArbiter.class);
        check(jumpConflict != null, "jump conflict was observed");

        ClaimToken isolated = token("task-jump", "builder-2", 4L, 1L, 5_000L);
        NavigationAdapter jumpNav = new NavigationAdapter(
                "builder-2", value -> value.equals(isolated), new ControlArbiter(), clock::now);
        NavigationAdapter.Result jump = jumpNav.requestJump(
                request(isolated, new StandPoint(DIM, new GridPos(3, 64, 1)),
                        NavigationAdapter.MoveKind.JUMP, 1L));
        checkEquals(NavigationAdapter.Outcome.ACCEPTED, jump.outcome(), "jump request accepted");
        checkEquals(NavigationAdapter.Status.JUMPING, jumpNav.status(), "jump status");

        NavigationAdapter driveNav = new NavigationAdapter(
                "builder-2", value -> value.equals(isolated), new ControlArbiter(), clock::now);
        NavigationAdapter.Result drive = driveNav.directDrive(
                request(isolated, new StandPoint(DIM, new GridPos(4, 64, 1)),
                        NavigationAdapter.MoveKind.DIRECT_DRIVE, 1L));
        checkEquals(NavigationAdapter.Outcome.ACCEPTED, drive.outcome(), "direct drive accepted");
        checkEquals(NavigationAdapter.Status.DIRECT_DRIVING, driveNav.status(), "direct drive status");
    }

    private static void testArrivalAndStands() {
        StandPoint selected = new StandPoint(DIM, new GridPos(10, 64, 10));
        TargetKey targetBlock = new TargetKey(DIM, 9, 64, 10);
        ArrivalEvaluator evaluator = new ArrivalEvaluator();
        ArrivalEvaluator.InteractionTarget noSight =
                new ArrivalEvaluator.InteractionTarget(targetBlock, false);
        ArrivalEvaluator.InteractionTarget sight =
                new ArrivalEvaluator.InteractionTarget(targetBlock, true);

        ArrivalEvaluator.Result tooFar = evaluator.evaluate(selected,
                new NavVec(12.0D, 64.0D, 10.5D), 0.75D, noSight,
                probe(false, true));
        checkEquals(ArrivalEvaluator.Status.TOO_FAR_FROM_STAND, tooFar.status(),
                "mere proximity is not arrival");

        ArrivalEvaluator.Result cannotInteract = evaluator.evaluate(selected,
                new NavVec(10.55D, 64.0D, 10.5D), 0.75D, noSight,
                probe(false, true));
        checkEquals(ArrivalEvaluator.Status.CANNOT_INTERACT, cannotInteract.status(),
                "stand without interaction is not arrival");

        ArrivalEvaluator.Result arrived = evaluator.evaluate(selected,
                new NavVec(10.55D, 64.0D, 10.5D), 0.75D, noSight,
                probe(true, true));
        check(arrived.arrived(), "stand + interaction is arrival");

        ArrivalEvaluator.Result blockedSight = evaluator.evaluate(selected,
                new NavVec(10.55D, 64.0D, 10.5D), 0.75D, sight,
                probe(true, false));
        checkEquals(ArrivalEvaluator.Status.NO_LINE_OF_SIGHT, blockedSight.status(),
                "required line of sight is enforced");

        BuildTargetRegistry buildTargets = new BuildTargetRegistry();
        SpatialReservationManager reservations = new SpatialReservationManager();
        StandSelector selector = new StandSelector(buildTargets, reservations);
        StandPoint candidate = new StandPoint(DIM, new GridPos(8, 64, 10));
        buildTargets.activate(candidate.targetKey(), "other-task");
        StandSelector.Context blockedContext = new StandSelector.Context(
                null, false, false,
                List.of(new StandSelector.Candidate(candidate, true, true, true, true, false)),
                noSight, "builder-1", false, 0L, 100L);
        StandSelector.Result blocked = selector.select(blockedContext);
        checkEquals(StandSelector.Status.NO_STAND, blocked.status(),
                "stand on active BUILD_BLOCK target rejected");

        buildTargets.release(candidate.targetKey(), "other-task");
        StandSelector.Result chosen = selector.select(blockedContext);
        checkEquals(StandSelector.Status.SELECTED, chosen.status(),
                "free reachable candidate selected");
        checkEquals(candidate, chosen.stand(), "chosen candidate is the stand");
        checkEquals(1, reservations.heldBy("builder-1"), "stand gets a short-lived reservation");

        TargetKey targetA = new TargetKey(DIM, 40, 64, 40);
        TargetKey targetB = new TargetKey(DIM, 41, 64, 40);
        SpatialReservationManager.Key keyA = new SpatialReservationManager.Key(
                targetA, SpatialReservationManager.Kind.STAND);
        SpatialReservationManager.Key keyB = new SpatialReservationManager.Key(
                targetB, SpatialReservationManager.Kind.CHEST);
        check(reservations.tryAcquire(List.of(keyA), "owner-A", 0L, 100L),
                "owner-A acquires first lock");
        check(!reservations.tryAcquire(List.of(keyB, keyA), "owner-B", 0L, 100L),
                "all-or-nothing acquisition fails on conflict");
        checkEquals(0, reservations.heldBy("owner-B"), "failed attempt releases partial locks");
        reservations.release(keyA, "owner-A");
        check(reservations.tryAcquire(List.of(keyB, keyA), "owner-B", 0L, 100L),
                "released conflict can be retried without holding a lock");
        checkEquals(2, reservations.heldBy("owner-B"), "retry acquires all keys");
    }

    private static void testStallDetector() {
        StallDetector detector = new StallDetector(20, 3, 0.25D, 0.25D);
        NavVec start = new NavVec(0.5D, 64.0D, 0.5D);
        detector.reset(0L, start, 10.0D);

        StallDetector.Decision early = detector.observe(
                19L, start, 10.0D, StallDetector.PathState.PROGRESSING);
        check(!early.stalled(), "single/short sample is not a stall");

        StallDetector.Decision first = detector.observe(
                20L, start, 10.0D, StallDetector.PathState.PROGRESSING);
        checkEquals(StallDetector.RecoveryAction.RESELECT_STAND, first.action(),
                "first recovery reselects stand");
        checkEquals(1, detector.recoveryCount(), "first recovery counted");

        StallDetector.Decision second = detector.observe(
                40L, start, 10.0D, StallDetector.PathState.BLOCKED);
        checkEquals(StallDetector.RecoveryAction.SIDESTEP_OR_YIELD, second.action(),
                "second recovery is bounded sidestep/yield");

        StallDetector.Decision third = detector.observe(
                60L, start, 10.0D, StallDetector.PathState.BLOCKED);
        checkEquals(StallDetector.RecoveryAction.CLEAR_SOFT_OBSTACLE, third.action(),
                "third recovery clears soft obstacle");

        StallDetector.Decision exhausted = detector.observe(
                80L, start, 10.0D, StallDetector.PathState.BLOCKED);
        checkEquals(StallDetector.RecoveryAction.STAND_FAILED, exhausted.action(),
                "recovery budget ends in stand failure");
        check(detector.failed(), "detector records failed stand");
        checkEquals(List.of(StallDetector.RecoveryAction.RESELECT_STAND,
                        StallDetector.RecoveryAction.SIDESTEP_OR_YIELD,
                        StallDetector.RecoveryAction.CLEAR_SOFT_OBSTACLE,
                        StallDetector.RecoveryAction.STAND_FAILED),
                detector.history(), "recovery order is fixed and bounded");

        StallDetector moving = new StallDetector(20, 3, 0.25D, 0.25D);
        moving.reset(0L, start, 10.0D);
        StallDetector.Decision progress = moving.observe(
                20L, new NavVec(1.5D, 64.0D, 0.5D), 9.0D,
                StallDetector.PathState.PROGRESSING);
        check(!progress.stalled(), "displacement/net approach prevents false stall");

        for (StallDetector.RecoveryAction action : StallDetector.RecoveryAction.values()) {
            check(!action.name().contains("STUCK"), "no long-lived STUCK action");
        }
        for (StallDetector.PathState state : StallDetector.PathState.values()) {
            check(!state.name().contains("STUCK"), "no long-lived STUCK path state");
        }
        boolean hasIsStuck = false;
        for (Method method : StallDetector.class.getDeclaredMethods()) {
            if (method.getName().toLowerCase(Locale.ROOT).contains("stuck")) {
                hasIsStuck = true;
            }
        }
        check(!hasIsStuck, "no public long-lived isStuck style API");
    }

    private static void testClimbSequences() {
        TemporaryAccess access = availableAccess("access-updown", "site-1", 64);
        ClaimToken token = token("task-climb", "builder-climb", 1L, 1L, 5_000L);
        ClaimToken[] current = {token};
        FakeClock clock = new FakeClock(0L);
        NavigationAdapter nav = new NavigationAdapter(
                "builder-climb", value -> value.equals(current[0]), new ControlArbiter(), clock::now);

        ClimbController.Plan upPlan = new ClimbController.Plan(
                DIM,
                new GridPos(-1, 64, 0),
                new GridPos(0, 64, 0),
                new GridPos(0, 64, 0),
                new GridPos(0, 66, 0),
                new GridPos(1, 66, 0),
                new GridPos(1, 66, 1));
        NavigationAdapter.Request upRequest = requestAt(token,
                new StandPoint(DIM, new GridPos(1, 66, 1)),
                NavigationAdapter.MoveKind.CLIMB, 1L, access.accessId());
        ClimbController.Session up = nav.beginClimb(upRequest, access, upPlan,
                ClimbController.Direction.ASCEND, clearProbe());
        checkEquals(ClimbController.Phase.ENTRY, up.phase(), "climb starts at ENTRY");
        check(nav.control().isOwner(token, ControlArbiter.Kind.MOVE),
                "climb borrows MOVE control through adapter");

        List<ClimbController.Phase> upPhases = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            upPhases.add(nav.stepClimb().phase());
        }
        checkEquals(List.of(ClimbController.Phase.ALIGN, ClimbController.Phase.ASCEND,
                        ClimbController.Phase.EXIT, ClimbController.Phase.INTERACT_STAND,
                        ClimbController.Phase.COMPLETE),
                upPhases, "ascending phase sequence");
        check(up.isComplete(), "ascending climb complete");
        checkEquals(NavigationAdapter.Status.COMPLETED, nav.status(), "adapter complete");
        check(nav.control().isIdle(), "climb completion releases control");
        checkEquals(TemporaryAccess.State.AVAILABLE, access.state(), "borrowed access still available");
        checkEquals(0, access.referenceCount(), "climb controller does not own a reference");

        ClimbController.Plan downPlan = new ClimbController.Plan(
                DIM,
                new GridPos(1, 66, 0),
                new GridPos(0, 66, 0),
                new GridPos(0, 64, 0),
                new GridPos(0, 66, 0),
                new GridPos(-1, 64, 0),
                new GridPos(-1, 64, 1));
        NavigationAdapter.Request downRequest = requestAt(token,
                new StandPoint(DIM, new GridPos(-1, 64, 1)),
                NavigationAdapter.MoveKind.CLIMB, 2L, access.accessId());
        ClimbController.Session down = nav.beginClimb(downRequest, access, downPlan,
                ClimbController.Direction.DESCEND, clearProbe());
        List<ClimbController.Phase> downPhases = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            downPhases.add(nav.stepClimb().phase());
        }
        checkEquals(List.of(ClimbController.Phase.ALIGN, ClimbController.Phase.DESCEND,
                        ClimbController.Phase.EXIT, ClimbController.Phase.INTERACT_STAND,
                        ClimbController.Phase.COMPLETE),
                downPhases, "descending phase sequence");
        check(down.isComplete(), "descending climb complete");
        check(nav.control().isIdle(), "descending completion releases control");
    }

    private static void testClimbInvalidChannel() {
        TemporaryAccess access = availableAccess("access-invalid", "site-2", 64);
        ClaimToken token = token("task-invalid", "builder-invalid", 1L, 1L, 5_000L);
        ClaimToken[] current = {token};
        FakeClock clock = new FakeClock(0L);
        NavigationAdapter nav = new NavigationAdapter(
                "builder-invalid", value -> value.equals(current[0]),
                new ControlArbiter(), clock::now);
        ClimbController.Plan plan = new ClimbController.Plan(
                DIM,
                new GridPos(-1, 64, 0),
                new GridPos(0, 64, 0),
                new GridPos(0, 64, 0),
                new GridPos(0, 66, 0),
                new GridPos(1, 66, 0),
                new GridPos(1, 66, 1));
        ClimbController.Session session = nav.beginClimb(
                requestAt(token, new StandPoint(DIM, new GridPos(1, 66, 1)),
                        NavigationAdapter.MoveKind.CLIMB, 1L, access.accessId()),
                access, plan, ClimbController.Direction.ASCEND, clearProbe());

        nav.stepClimb();
        ClimbController.Step align = nav.stepClimb();
        checkEquals(ClimbController.Phase.ASCEND, align.phase(), "climb reached ascending phase");

        List<String> notified = access.markInvalid("player removed scaffolding");
        checkEquals(List.of(), notified, "no task references needed notification here");
        checkEquals(TemporaryAccess.State.INVALID, access.state(), "channel is INVALID");
        ClimbController.Step safe = nav.stepClimb();
        checkEquals(ClimbController.Outcome.SAFE_EXITED, safe.outcome(), "invalid channel safe exits");
        checkEquals(ClimbController.Phase.SAFE_EXIT, session.phase(), "safe exit phase");
        check(session.isSafeExited(), "session terminal via safe exit");
        check(session.safePosition().distanceTo(NavVec.centerOf(new GridPos(-1, 64, 0))) < 1.0E-9D,
                "safe exit returns to nearest safe entry stand");
        checkEquals(1, session.safeExitCount(), "safe exit counted");
        checkEquals(NavigationAdapter.Status.FAILED, nav.status(), "adapter records climb failure");
        check(nav.control().isIdle(), "safe exit releases control");
        checkEquals(0, access.referenceCount(), "controller never owned the corridor");
        checkEquals(0, access.pendingRemoval().size(), "controller never dismantled the corridor");

        TemporaryAccess collisionAccess = availableAccess("access-collision", "site-3", 64);
        ClaimToken collisionToken = token("task-collision", "builder-invalid", 2L, 1L, 5_000L);
        current[0] = collisionToken;
        ClimbController.Session collision = nav.beginClimb(
                requestAt(collisionToken, new StandPoint(DIM, new GridPos(1, 66, 1)),
                        NavigationAdapter.MoveKind.CLIMB, 2L, collisionAccess.accessId()),
                collisionAccess, plan, ClimbController.Direction.ASCEND,
                new ClimbController.Probe() {
                    @Override
                    public boolean isStandClear(GridPos cell) {
                        return false;
                    }

                    @Override
                    public boolean isOccupiedByOther(String accessId, GridPos cell) {
                        return false;
                    }
                });
        ClimbController.Step blocked = nav.stepClimb();
        checkEquals(ClimbController.Outcome.SAFE_EXITED, blocked.outcome(),
                "entry collision safe exits instead of trapping entity");

        ClimbController.Session secondCollision = nav.beginClimb(
                requestAt(collisionToken, new StandPoint(DIM, new GridPos(1, 66, 1)),
                        NavigationAdapter.MoveKind.CLIMB, 3L, collisionAccess.accessId()),
                collisionAccess, plan, ClimbController.Direction.ASCEND,
                new ClimbController.Probe() {
                    @Override
                    public boolean isStandClear(GridPos cell) {
                        return false;
                    }

                    @Override
                    public boolean isOccupiedByOther(String accessId, GridPos cell) {
                        return false;
                    }
                });
        nav.stepClimb();
        checkEquals(2, secondCollision.safeExitCount(), "second safe exit consumes budget");
        ClimbController.RejectedException exhausted = expect(
                ClimbController.RejectedException.class,
                () -> nav.beginClimb(
                        requestAt(collisionToken, new StandPoint(DIM, new GridPos(1, 66, 1)),
                                NavigationAdapter.MoveKind.CLIMB, 4L,
                                collisionAccess.accessId()),
                        collisionAccess, plan, ClimbController.Direction.ASCEND,
                        clearProbe()),
                "third climb attempt rejected after recovery budget");
        checkEquals(ClimbController.RejectReason.RECOVERY_BUDGET_EXHAUSTED,
                exhausted.reason(), "recovery budget reason");
        check(nav.control().isIdle(), "failed climb start does not leak control");
    }

    private static void testAccessMaterials() {
        AccessRegistry registry = new AccessRegistry();
        AccessPlanner planner = new AccessPlanner(registry);

        AccessPlanner.Result all = planner.plan("site-1", DIM, 66,
                Map.of("minecraft:scaffolding", 3,
                        "minecraft:ladder", 3,
                        "minecraft:dirt", 3,
                        "minecraft:cobblestone", 3));
        checkEquals(AccessPlanner.Decision.BUILD_NEW, all.decision(), "new access selected");
        checkEquals(TemporaryAccess.Material.SCAFFOLD, all.material(), "scaffold wins over ladder/dirt");

        AccessPlanner.Result ladder = planner.plan("site-1", DIM, 66,
                Map.of("minecraft:ladder", 2, "minecraft:dirt", 2));
        checkEquals(TemporaryAccess.Material.LADDER, ladder.material(), "ladder before fallback");

        AccessPlanner.Result dirt = planner.plan("site-1", DIM, 66,
                Map.of("minecraft:dirt", 1, "minecraft:cobblestone", 4));
        checkEquals(TemporaryAccess.Material.DIRT, dirt.material(), "dirt fallback before cobble");

        AccessPlanner.Result cobble = planner.plan("site-1", DIM, 66,
                Map.of("minecraft:cobblestone", 4));
        checkEquals(TemporaryAccess.Material.COBBLESTONE, cobble.material(), "cobble last fallback");

        AccessPlanner.Result blocked = planner.plan("site-1", DIM, 66, Map.of());
        checkEquals(AccessPlanner.Decision.BLOCKED, blocked.decision(), "empty stock blocks access");

        AccessPlanner.Result planks = planner.plan("site-1", DIM, 66,
                Map.of("minecraft:oak_planks", 64));
        checkEquals(AccessPlanner.Decision.REJECTED, planks.decision(), "oak planks staircase rejected");
        check(!planks.hasMaterial(), "rejected plan has no new material");

        TemporaryAccess existing = availableAccess("access-existing", "site-1", 64);
        registry.register(existing);
        AccessPlanner.Result reused = planner.plan("site-1", DIM, 65,
                Map.of("minecraft:scaffolding", 64));
        checkEquals(AccessPlanner.Decision.USE_EXISTING, reused.decision(),
                "existing available shared access wins");
        checkEquals(existing, reused.existing(), "existing corridor returned");

        expect(TemporaryAccess.StateException.class,
                () -> TemporaryAccess.plan("bad-planks", "site-1", DIM,
                        TemporaryAccess.Material.OAK_PLANKS, 1L, 0L,
                        List.of(new TemporaryAccess.Cell(new GridPos(0, 64, 0),
                                "minecraft:oak_planks"))),
                "direct OAK_PLANKS corridor creation rejected");
        expect(TemporaryAccess.StateException.class,
                () -> TemporaryAccess.plan("bad-wood", "site-1", DIM,
                        TemporaryAccess.Material.OAK_PLANKS, 1L, 0L,
                        List.of(new TemporaryAccess.Cell(new GridPos(0, 64, 0),
                                "minecraft:oak_planks"))),
                "repeated wooden staircase rejection remains deterministic");

        checkEquals("脚手架", existing.displayType(), "scaffold display type");
        checkEquals("沿脚手架上行", existing.displayAlong(true), "ascending scaffold text");
        checkEquals("沿脚手架下行", existing.displayAlong(false), "descending scaffold text");
        check(!existing.displayType().contains("施工楼梯"), "display never says construction stairs");

        TemporaryAccess ladderAccess = availableAccessWithMaterial(
                "access-ladder", "site-2", 64, TemporaryAccess.Material.LADDER);
        checkEquals("梯子", ladderAccess.displayType(), "ladder display type");
        TemporaryAccess fallback = availableAccessWithMaterial(
                "access-fallback", "site-3", 64, TemporaryAccess.Material.DIRT);
        checkEquals("兜底垫块", fallback.displayType(), "fallback display type");
    }

    private static void testAccessLifecycle() {
        TemporaryAccess access = plannedAccess("access-life", "site-4", 64);
        checkEquals(TemporaryAccess.State.PLANNED, access.state(), "starts PLANNED");
        expect(TemporaryAccess.StateException.class, access::markAvailable,
                "cannot skip BUILDING");
        access.startBuilding();
        checkEquals(TemporaryAccess.State.BUILDING, access.state(), "building state");
        checkEquals(List.of(64, 65, 66),
                access.buildingOrder().stream().map(cell -> cell.pos().y()).toList(),
                "building order is bottom-up");
        access.markAvailable();
        checkEquals(TemporaryAccess.State.AVAILABLE, access.state(), "available state");
        checkEquals(1, access.addReference("task-a"), "first reference");
        checkEquals(1, access.addReference("task-a"), "duplicate reference is idempotent");
        access.requestDrain();
        checkEquals(TemporaryAccess.State.DRAINING, access.state(), "draining state");
        expect(TemporaryAccess.StateException.class, () -> access.addReference("task-b"),
                "DRAINING rejects new entrants");
        expect(TemporaryAccess.StateException.class, access::requestClear,
                "CLEAR rejected while one reference remains");
        check(!access.canClear(), "cannot clear with a reference");
        checkEquals(0, access.releaseReference("task-a"), "last reference released");
        check(access.canClear(), "clear allowed only at zero references");
        access.requestClear();
        checkEquals(TemporaryAccess.State.DISMANTLING, access.state(), "dismantling state");
        checkEquals(List.of(66, 65, 64),
                access.dismantleOrder().stream().map(GridPos::y).toList(),
                "dismantle order is top-down");

        Set<GridPos> occupied = new HashSet<>();
        occupied.add(new GridPos(0, 66, 0));
        TemporaryAccess.DismantleStep blocked = access.dismantleNext(occupied::contains);
        checkEquals(TemporaryAccess.DismantleOutcome.BLOCKED_OCCUPIED, blocked.outcome(),
                "occupied top cell blocks dismantle");
        checkEquals(TemporaryAccess.State.DISMANTLING, access.state(), "blocked dismantle stays active");
        checkEquals(3, access.pendingRemoval().size(), "blocked cell is not removed");

        occupied.clear();
        List<Integer> removedY = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            TemporaryAccess.DismantleStep step = access.dismantleNext(cell -> false);
            checkEquals(TemporaryAccess.DismantleOutcome.REMOVED_CELL, step.outcome(),
                    "registered cell removed");
            removedY.add(step.cell().y());
        }
        checkEquals(List.of(66, 65, 64), removedY, "actual removals are top-down");
        checkEquals(TemporaryAccess.State.REMOVED, access.state(), "last cell removes corridor");
        checkEquals(TemporaryAccess.DismantleOutcome.COMPLETE,
                access.dismantleNext(cell -> false).outcome(), "removed corridor reports complete");

        TemporaryAccess invalid = availableAccess("access-invalid-life", "site-5", 64);
        invalid.markInvalid("ownership rejected");
        checkEquals(TemporaryAccess.State.INVALID, invalid.state(), "markInvalid enters INVALID");
    }

    private static void testSharedAccess() {
        TemporaryAccess access = availableAccess("access-shared", "site-6", 64);
        checkEquals(1, access.addReference("task-A"), "first sharer reference");
        checkEquals(2, access.addReference("task-B"), "second sharer reference");
        checkEquals(2, access.addReference("task-A"), "duplicate sharer does not double count");
        checkEquals(List.of("task-A", "task-B"), access.referencedTasks(), "shared task set");

        access.requestDrain();
        expect(TemporaryAccess.StateException.class, () -> access.addReference("task-C"),
                "third_task cannot enter during DRAINING");
        checkEquals(1, access.releaseReference("task-A"), "one remaining reference");
        check(!access.canClear(), "last remaining reference prevents CLEAR");
        expect(TemporaryAccess.StateException.class, access::requestClear,
                "CLEAR still rejected with task-B reference");
        checkEquals(0, access.releaseReference("task-B"), "all shared references released");
        check(access.canClear(), "sharing completion allows CLEAR");
        access.requestClear();
        checkEquals(TemporaryAccess.State.DISMANTLING, access.state(), "shared access dismantles only now");
        while (access.state() == TemporaryAccess.State.DISMANTLING) {
            access.dismantleNext(cell -> false);
        }
        checkEquals(TemporaryAccess.State.REMOVED, access.state(), "shared access fully removed");

        TemporaryAccess invalidShared = availableAccess("access-shared-invalid", "site-7", 64);
        invalidShared.addReference("task-X");
        invalidShared.addReference("task-Y");
        List<String> notified = invalidShared.markInvalid("player changed block");
        checkEquals(List.of("task-X", "task-Y"), notified, "invalidation notifies all sharers");
        checkEquals(TemporaryAccess.State.INVALID, invalidShared.state(), "shared access invalid");
        check(!invalidShared.canClear(), "invalid shared access waits for references");
        invalidShared.releaseReference("task-X");
        invalidShared.releaseReference("task-Y");
        check(invalidShared.canClear(), "invalid access can be cleared after refs reach zero");
        invalidShared.requestClear();
        checkEquals(TemporaryAccess.State.DISMANTLING, invalidShared.state(),
                "invalid corridor participates in safe teardown");
    }

    private static void testFailureCooldown() {
        TargetKey target = new TargetKey(DIM, 70, 64, 70);
        FailureCooldown cooldown = new FailureCooldown(40L, 160L);
        check(!cooldown.isCoolingDown(target, FailureCooldown.Reason.NO_STAND, 7L, 100L),
                "unknown target is not cooling down");

        FailureCooldown.Entry first = cooldown.recordFailure(
                target, FailureCooldown.Reason.NO_STAND, 7L, 100L);
        checkEquals(1, first.failures(), "first failure count");
        checkEquals(140L, first.expiresTick(), "base cooldown duration");
        check(cooldown.isCoolingDown(target, FailureCooldown.Reason.NO_STAND, 7L, 120L),
                "target blocked during cooldown");
        check(!cooldown.isCoolingDown(target, FailureCooldown.Reason.UNREACHABLE, 7L, 120L),
                "different reason is a different cooldown key");

        FailureCooldown.Entry second = cooldown.recordFailure(
                target, FailureCooldown.Reason.NO_STAND, 7L, 110L);
        checkEquals(2, second.failures(), "failure count increments");
        checkEquals(190L, second.expiresTick(), "cooldown duration grows");
        check(cooldown.isCoolingDown(target, FailureCooldown.Reason.NO_STAND, 7L, 150L),
                "extended cooldown still active");
        check(!cooldown.isCoolingDown(target, FailureCooldown.Reason.NO_STAND, 7L, 190L),
                "extended cooldown expires");

        FailureCooldown capped = new FailureCooldown(40L, 100L);
        FailureCooldown.Entry cappedEntry = null;
        for (int i = 0; i < 5; i++) {
            cappedEntry = capped.recordFailure(
                    target, FailureCooldown.Reason.SOFT_BLOCKED, 8L, 0L);
        }
        check(cappedEntry != null, "capped fixture records failures");
        checkEquals(100L, cappedEntry.expiresTick(), "cooldown duration is capped");

        FailureCooldown early = new FailureCooldown(40L, 160L);
        early.recordFailure(target, FailureCooldown.Reason.UNREACHABLE, 3L, 0L);
        check(early.isCoolingDown(target, FailureCooldown.Reason.UNREACHABLE, 3L, 10L),
                "early release fixture starts cooling down");
        checkEquals(1, early.notifyWorldChanged(target, 4L), "world change releases old version");
        check(!early.isCoolingDown(target, FailureCooldown.Reason.UNREACHABLE, 3L, 10L),
                "advanced worldVersion removes cooldown immediately");
        checkEquals(0, early.size(), "released cooldown removed from table");

        FailureCooldown.Entry cleared = early.recordFailure(
                target, FailureCooldown.Reason.CLIMB_INVALID, 4L, 20L);
        check(early.clear(target, FailureCooldown.Reason.CLIMB_INVALID, 4L),
                "explicit clear releases matching key");
        checkEquals(20L, cleared.startTick(), "entry records start tick");
        check(!early.isCoolingDown(target, FailureCooldown.Reason.CLIMB_INVALID, 4L, 21L),
                "explicitly cleared cooldown is inactive");
    }

    private static NavigationAdapter.Request request(
            ClaimToken token, StandPoint stand, NavigationAdapter.MoveKind kind, long sequence) {
        return requestAt(token, stand, kind, sequence, null);
    }

    private static NavigationAdapter.Request requestAt(
            ClaimToken token,
            StandPoint stand,
            NavigationAdapter.MoveKind kind,
            long sequence,
            String accessRef) {
        return new NavigationAdapter.Request(token, stand, NavigationAdapter.Speed.WALK,
                new NavigationAdapter.ArrivalCondition(true, false, 0.75D),
                accessRef, sequence, 500L, 0L, kind);
    }

    private static ClaimToken token(
            String taskId, String citizenId, long epoch, long revision, long expiry) {
        return new ClaimToken(taskId, citizenId, epoch, revision, expiry, ControlMode.NEW);
    }

    private static TemporaryAccess plannedAccess(String id, String building, int baseY) {
        return plannedAccessWithMaterial(id, building, baseY, TemporaryAccess.Material.SCAFFOLD);
    }

    private static TemporaryAccess plannedAccessWithMaterial(
            String id, String building, int baseY, TemporaryAccess.Material material) {
        List<TemporaryAccess.Cell> cells = List.of(
                new TemporaryAccess.Cell(new GridPos(0, baseY, 0), material.itemId()),
                new TemporaryAccess.Cell(new GridPos(0, baseY + 1, 0), material.itemId()),
                new TemporaryAccess.Cell(new GridPos(0, baseY + 2, 0), material.itemId()));
        return TemporaryAccess.plan(id, building, DIM, material, 1L, 0L, cells);
    }

    private static TemporaryAccess availableAccess(String id, String building, int baseY) {
        return availableAccessWithMaterial(id, building, baseY, TemporaryAccess.Material.SCAFFOLD);
    }

    private static TemporaryAccess availableAccessWithMaterial(
            String id, String building, int baseY, TemporaryAccess.Material material) {
        TemporaryAccess access = plannedAccessWithMaterial(id, building, baseY, material);
        access.startBuilding();
        access.markAvailable();
        return access;
    }

    private static ArrivalEvaluator.InteractionProbe probe(
            boolean canInteract, boolean lineOfSight) {
        return new ArrivalEvaluator.InteractionProbe() {
            @Override
            public boolean canInteract(
                    ArrivalEvaluator.InteractionTarget target, NavVec actual) {
                return canInteract;
            }

            @Override
            public boolean hasLineOfSight(
                    ArrivalEvaluator.InteractionTarget target, NavVec actual) {
                return lineOfSight;
            }
        };
    }

    private static ClimbController.Probe clearProbe() {
        return new ClimbController.Probe() {
            @Override
            public boolean isStandClear(GridPos cell) {
                return true;
            }

            @Override
            public boolean isOccupiedByOther(String accessId, GridPos cell) {
                return false;
            }
        };
    }

    private static void assertNoCollisionToggleApi(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            String name = method.getName().toLowerCase(Locale.ROOT);
            check(!name.contains("collision")
                            && !name.contains("boundingbox")
                            && !name.contains("hitbox")
                            && !name.contains("noclip")
                            && !name.contains("togglephysics"),
                    type.getSimpleName() + " exposes no collision-toggle API: " + method.getName());
        }
    }

    private static int lastIndexStartingWith(List<String> values, String prefix) {
        for (int i = values.size() - 1; i >= 0; i--) {
            if (values.get(i).startsWith(prefix)) {
                return i;
            }
        }
        return -1;
    }

    private static NavigationAdapter.RejectedException expectNavReason(
            NavigationAdapter.RejectReason expected, Runnable action, String label) {
        NavigationAdapter.RejectedException failure = expect(
                NavigationAdapter.RejectedException.class, action, label);
        checkEquals(expected, failure.reason(), label + " reason");
        return failure;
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
