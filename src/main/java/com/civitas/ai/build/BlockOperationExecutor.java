package com.civitas.ai.build;

import com.civitas.ai.core.BlockOperation;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.WorkPackage;
import com.civitas.ai.nav.ArrivalEvaluator;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.SpatialReservationManager;
import com.civitas.ai.nav.StandPoint;
import com.civitas.ai.nav.StandSelector;
import com.civitas.ai.nav.TemporaryAccess;
import com.civitas.ai.settle.TransactionResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Executes exactly one block operation through the frozen phase machine:
 *
 * <pre>
 * CHECK -> ENSURE_ITEM -> RESOLVE_STAND -> PREPARE_ACCESS? -> MOVE
 *       -> ACT -> VERIFY -> SETTLE
 * </pre>
 *
 * <p>MOVE only produces a {@link NavigationIntent}; no game navigation is
 * invoked. ACT and SETTLE use a memory world and the settlement port. A failed
 * VERIFY never advances the package cursor, and a CHECK hit consumes no item.</p>
 */
public final class BlockOperationExecutor {
    private static final long RESERVATION_TTL_TICKS = 60L;

    private final BuildWorldPort world;
    private final ConstructionSettlementPort settlement;
    private final SpatialReservationManager reservations;
    private final StandSelector standSelector;
    private final SiteAccessManager accessManager;
    private final com.civitas.ai.core.FakeClock clock;

    private final Map<String, StandPoint> selectedStands = new LinkedHashMap<>();
    private final Map<String, String> selectedAccesses = new LinkedHashMap<>();
    private final Map<String, String> selectedAccessDisplays = new LinkedHashMap<>();
    private long navigationSequence;

    public record Context(
            String buildingId,
            ClaimToken token,
            BuildStepOptions options) {
        public Context {
            requireText(buildingId, "buildingId");
            Objects.requireNonNull(token, "token");
            Objects.requireNonNull(options, "options");
        }
    }

    public record Result(
            boolean success,
            boolean alreadySatisfied,
            boolean blocked,
            String reason,
            List<BlockOperation.Phase> phases,
            NavigationIntent navigationIntent,
            String accessId,
            String accessDisplay) {
        public Result {
            reason = reason == null ? "" : reason;
            phases = List.copyOf(Objects.requireNonNull(phases, "phases"));
            accessId = accessId == null || accessId.isBlank() ? null : accessId;
            accessDisplay = accessDisplay == null ? "" : accessDisplay;
        }
    }

    public BlockOperationExecutor(
            BuildWorldPort world,
            ConstructionSettlementPort settlement,
            SpatialReservationManager reservations,
            StandSelector standSelector,
            SiteAccessManager accessManager,
            com.civitas.ai.core.FakeClock clock) {
        this.world = Objects.requireNonNull(world, "world");
        this.settlement = Objects.requireNonNull(settlement, "settlement");
        this.reservations = Objects.requireNonNull(reservations, "reservations");
        this.standSelector = Objects.requireNonNull(standSelector, "standSelector");
        this.accessManager = Objects.requireNonNull(accessManager, "accessManager");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Result execute(WorkPackage workPackage, BlockOperation operation, Context context) {
        Objects.requireNonNull(workPackage, "workPackage");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(context, "context");
        String key = key(workPackage.packageId(), operation.operationId());
        List<BlockOperation.Phase> trace = new ArrayList<>();
        NavigationIntent navigationIntent = null;

        if (operation.status().isTerminal()) {
            return new Result(operation.status() == BlockOperation.Status.SUCCESS, false, false,
                    "operation is already terminal: " + operation.status(), trace, null,
                    selectedAccesses.get(key), selectedAccessDisplays.get(key));
        }
        if (operation.status() == BlockOperation.Status.PENDING) {
            operation.start();
        }
        if (operation.status() != BlockOperation.Status.RUNNING) {
            return blocked(trace, "operation is not runnable: " + operation.status(), key);
        }

        while (true) {
            BlockOperation.Phase phase = operation.phase();
            switch (phase) {
                case CHECK -> {
                    trace.add(BlockOperation.Phase.CHECK);
                    if (world.matches(operation.targetKey(), operation.expectedState())) {
                        operation.completeAlreadySatisfied();
                        String accessId = selectedAccesses.get(key);
                        String display = selectedAccessDisplays.get(key);
                        forget(key);
                        return new Result(true, true, false,
                                "target already in expected state; no item consumed",
                                trace, null, accessId, display);
                    }
                    operation.advance(BlockOperation.Phase.ENSURE_ITEM);
                }
                case ENSURE_ITEM -> {
                    trace.add(BlockOperation.Phase.ENSURE_ITEM);
                    if (operation.requiredItemId() != null) {
                        int available = settlement.available(operation.requiredItemId());
                        if (available < operation.count()) {
                            reservations.releaseAll(workPackage.packageId());
                            return blocked(trace, "missing " + operation.requiredItemId()
                                    + ": need " + operation.count() + ", real stock " + available,
                                    key);
                        }
                    }
                    operation.advance(BlockOperation.Phase.RESOLVE_STAND);
                }
                case RESOLVE_STAND -> {
                    trace.add(BlockOperation.Phase.RESOLVE_STAND);
                    boolean reserved = reservations.tryAcquire(Set.of(
                                    new SpatialReservationManager.Key(
                                            operation.targetKey(),
                                            SpatialReservationManager.Kind.BUILD_TARGET)),
                            workPackage.packageId(), clock.now(), RESERVATION_TTL_TICKS);
                    if (!reserved) {
                        reservations.releaseAll(workPackage.packageId());
                        return blocked(trace, "target cell is reserved by another task: "
                                + operation.targetKey().display(), key);
                    }
                    boolean accessAvailable = accessManager.hasAvailable(
                            context.buildingId(), operation.targetKey().dimensionId(),
                            operation.targetKey().y());
                    StandSelector.Result selection = selectStand(operation, context.options(),
                            accessAvailable);
                    if (selection.status() == StandSelector.Status.SELECTED) {
                        selectedStands.put(key, selection.stand());
                        operation.advance(BlockOperation.Phase.MOVE);
                        continue;
                    }
                    if (selection.status() == StandSelector.Status.NEED_ACCESS) {
                        if (!context.options().allowNewAccess()) {
                            reservations.releaseAll(workPackage.packageId());
                            return blocked(trace,
                                    "access is required but new access is disabled", key);
                        }
                        operation.advance(BlockOperation.Phase.PREPARE_ACCESS);
                        continue;
                    }
                    reservations.releaseAll(workPackage.packageId());
                    return failed(trace, selection.detail(), key);
                }
                case PREPARE_ACCESS -> {
                    trace.add(BlockOperation.Phase.PREPARE_ACCESS);
                    SiteAccessManager.Handle handle = ensureAccess(workPackage, operation, context, key);
                    if (handle.access() == null
                            || handle.accessId() == null || handle.accessId().isBlank()) {
                        reservations.releaseAll(workPackage.packageId());
                        return blocked(trace, "temporary access unavailable: "
                                + handle.display(), key);
                    }
                    selectedAccesses.put(key, handle.accessId());
                    selectedAccessDisplays.put(key, handle.display());
                    if (!reserveAccessEnds(workPackage.packageId(), handle.access())) {
                        reservations.releaseAll(workPackage.packageId());
                        return blocked(trace, "access entry/exit reservation conflict", key);
                    }
                    StandSelector.Result selection = selectStand(operation, context.options(), true);
                    if (selection.status() != StandSelector.Status.SELECTED) {
                        reservations.releaseAll(workPackage.packageId());
                        return selection.status() == StandSelector.Status.NEED_ACCESS
                                ? blocked(trace, selection.detail(), key)
                                : failed(trace, selection.detail(), key);
                    }
                    selectedStands.put(key, selection.stand());
                    operation.advance(BlockOperation.Phase.MOVE);
                }
                case MOVE -> {
                    trace.add(BlockOperation.Phase.MOVE);
                    StandPoint stand = selectedStands.get(key);
                    if (stand == null) {
                        reservations.releaseAll(workPackage.packageId());
                        return failed(trace, "no selected stand for MOVE", key);
                    }
                    String accessId = selectedAccesses.get(key);
                    navigationIntent = new NavigationIntent(operation.taskId(),
                            workPackage.packageId(), operation.operationId(),
                            operation.targetKey(), stand, accessId,
                            ++navigationSequence, clock.now(),
                            "record-only navigation request intent; no real NavigationAdapter");
                    operation.advance(BlockOperation.Phase.ACT);
                }
                case ACT -> {
                    trace.add(BlockOperation.Phase.ACT);
                    boolean applied;
                    if (operation.type() == BlockOperation.Type.PLACE) {
                        applied = world.placeBuildBlock(operation.targetKey(),
                                operation.expectedState());
                    } else {
                        applied = world.removeBuildBlock(operation.targetKey());
                    }
                    if (!applied) {
                        operation.fail("world refused " + operation.type().name().toLowerCase()
                                + " at " + operation.targetKey().display());
                        reservations.releaseAll(workPackage.packageId());
                        return failed(trace, operation.failReason(), key);
                    }
                    operation.advance(BlockOperation.Phase.VERIFY);
                }
                case VERIFY -> {
                    trace.add(BlockOperation.Phase.VERIFY);
                    if (!world.matches(operation.targetKey(), operation.expectedState())) {
                        operation.verify(false);
                        reservations.releaseAll(workPackage.packageId());
                        return failed(trace, operation.failReason(), key);
                    }
                    operation.verify(true);
                }
                case SETTLE -> {
                    trace.add(BlockOperation.Phase.SETTLE);
                    if (operation.requiredItemId() != null) {
                        TransactionResult debit = settlement.debit(context.token(),
                                operation.operationId() + ":settle",
                                operation.requiredItemId(), operation.count(),
                                "consume material for " + operation.targetKey().display());
                        if (!debit.committed()) {
                            if (operation.type() == BlockOperation.Type.PLACE) {
                                world.removeBuildBlock(operation.targetKey());
                            }
                            operation.fail("settlement " + debit.status() + ": " + debit.detail());
                            reservations.releaseAll(workPackage.packageId());
                            return failed(trace, operation.failReason(), key);
                        }
                    }
                    operation.settle();
                    reservations.releaseAll(workPackage.packageId());
                    String accessId = selectedAccesses.get(key);
                    String display = selectedAccessDisplays.get(key);
                    forget(key);
                    return new Result(true, false, false, "verified and settled",
                            trace, navigationIntent, accessId, display);
                }
                case COMPLETE -> {
                    return new Result(true, false, false, "operation complete", trace,
                            navigationIntent, selectedAccesses.get(key),
                            selectedAccessDisplays.get(key));
                }
                case FAILED -> {
                    return failed(trace, operation.failReason(), key);
                }
                default -> {
                    return failed(trace, "unsupported operation phase " + phase, key);
                }
            }
        }
    }

    public void discardPackage(String packageId) {
        selectedStands.keySet().removeIf(key -> key.startsWith(packageId + "|"));
        selectedAccesses.keySet().removeIf(key -> key.startsWith(packageId + "|"));
        selectedAccessDisplays.keySet().removeIf(key -> key.startsWith(packageId + "|"));
    }

    private StandSelector.Result selectStand(
            BlockOperation operation, BuildStepOptions options, boolean accessAvailable) {
        List<StandSelector.Candidate> candidates = new ArrayList<>();
        List<StandPoint> configured = options.candidateStands().isEmpty()
                ? BuildStepOptions.defaults(operation.targetKey(), options.accessBaseY())
                        .candidateStands()
                : options.candidateStands();
        for (StandPoint stand : configured) {
            boolean high = stand.cell().y() > operation.targetKey().y();
            candidates.add(new StandSelector.Candidate(stand,
                    world.isStandable(stand), true, true, true, high));
        }
        StandPoint current = options.currentStand();
        boolean currentCanInteract = current != null
                && (current.cell().y() <= operation.targetKey().y() || accessAvailable);
        StandSelector.Context context = new StandSelector.Context(
                current, currentCanInteract, true, candidates,
                new ArrivalEvaluator.InteractionTarget(operation.targetKey(), false),
                operation.taskId(), accessAvailable, clock.now(), RESERVATION_TTL_TICKS);
        return standSelector.select(context);
    }

    private SiteAccessManager.Handle ensureAccess(
            WorkPackage workPackage,
            BlockOperation operation,
            Context context,
            String key) {
        String remembered = selectedAccesses.get(key);
        if (remembered != null) {
            TemporaryAccess access = accessManager.access(remembered);
            if (access != null && access.isAvailable()) {
                accessManager.acquire(remembered, workPackage.packageId());
                return new SiteAccessManager.Handle(remembered, access, true, 0,
                        selectedAccessDisplays.getOrDefault(key, access.displayType()));
            }
            selectedAccesses.remove(key);
            selectedAccessDisplays.remove(key);
        }
        int requestedCells = Math.max(1,
                operation.targetKey().y() - context.options().accessBaseY() + 1);
        SiteAccessManager.Handle handle = accessManager.ensureAccess(
                context.buildingId(), operation.targetKey().dimensionId(),
                operation.targetKey(), context.options().accessBaseY(), requestedCells,
                settlement.stockSnapshot(), workPackage.packageId(), context.token(),
                operation.operationId());
        if (handle.access() != null && handle.accessId() != null
                && !handle.accessId().isBlank()) {
            selectedAccesses.put(key, handle.accessId());
            selectedAccessDisplays.put(key, handle.display());
        }
        return handle;
    }

    private boolean reserveAccessEnds(String ownerTask, TemporaryAccess access) {
        if (access == null || access.cells().isEmpty()) {
            return false;
        }
        TemporaryAccess.Cell entry = access.cells().get(0);
        TemporaryAccess.Cell exit = access.cells().get(access.cells().size() - 1);
        Set<SpatialReservationManager.Key> keys = Set.of(
                new SpatialReservationManager.Key(
                        new TargetKey(access.dimensionId(), entry.pos().x(), entry.pos().y(),
                                entry.pos().z()),
                        SpatialReservationManager.Kind.ACCESS_ENTRY),
                new SpatialReservationManager.Key(
                        new TargetKey(access.dimensionId(), exit.pos().x(), exit.pos().y(),
                                exit.pos().z()),
                        SpatialReservationManager.Kind.ACCESS_EXIT));
        return reservations.tryAcquire(keys, ownerTask, clock.now(), RESERVATION_TTL_TICKS);
    }

    private static String key(String packageId, String operationId) {
        return packageId + "|" + operationId;
    }

    private void forget(String key) {
        selectedStands.remove(key);
        selectedAccesses.remove(key);
        selectedAccessDisplays.remove(key);
    }

    private Result blocked(List<BlockOperation.Phase> trace, String reason, String key) {
        return new Result(false, false, true, reason, trace, null,
                selectedAccesses.get(key), selectedAccessDisplays.get(key));
    }

    private Result failed(List<BlockOperation.Phase> trace, String reason, String key) {
        return new Result(false, false, false, reason, trace, null,
                selectedAccesses.get(key), selectedAccessDisplays.get(key));
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
