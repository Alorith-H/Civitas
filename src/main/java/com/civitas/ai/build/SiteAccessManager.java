package com.civitas.ai.build;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.nav.AccessPlanner;
import com.civitas.ai.nav.AccessRegistry;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.TemporaryAccess;
import com.civitas.ai.settle.TransactionResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Site-owned temporary access coordinator.
 *
 * <p>All corridors are registered as shared site resources. Tasks hold
 * references; only the last release may request CLEAR. Teardown is top-down and
 * goes through {@link BuildWorldPort#removeTemporaryCell}, which refuses player,
 * blueprint and construction cells. No API can plan a wooden construction
 * staircase: the reused planner rejects {@code OAK_PLANKS} and
 * {@link TemporaryAccess} rejects it again at construction time.</p>
 */
public final class SiteAccessManager {
    private final AccessRegistry registry = new AccessRegistry();
    private final AccessPlanner planner = new AccessPlanner(registry);
    private final BuildWorldPort world;
    private final ConstructionSettlementPort settlement;
    private final com.civitas.ai.core.FakeClock clock;
    private int sequence;

    public record Handle(
            String accessId,
            TemporaryAccess access,
            boolean existing,
            int cellsCreated,
            String display) {
        public Handle {
            Objects.requireNonNull(accessId, "accessId");
            Objects.requireNonNull(access, "access");
            display = display == null ? "" : display;
        }
    }

    public record DismantleReport(
            String accessId,
            List<GridPos> removed,
            boolean complete,
            String reason) {
        public DismantleReport {
            accessId = accessId == null ? "" : accessId;
            removed = List.copyOf(Objects.requireNonNull(removed, "removed"));
            reason = reason == null ? "" : reason;
        }
    }

    public SiteAccessManager(
            BuildWorldPort world,
            ConstructionSettlementPort settlement,
            com.civitas.ai.core.FakeClock clock) {
        this.world = Objects.requireNonNull(world, "world");
        this.settlement = Objects.requireNonNull(settlement, "settlement");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public AccessRegistry registry() {
        return registry;
    }

    public AccessPlanner.Result planChoice(
            String buildingId, String dimensionId, int targetY, Map<String, Integer> stock) {
        return planner.plan(buildingId, dimensionId, targetY, stock);
    }

    public boolean hasAvailable(String buildingId, String dimensionId, int targetY) {
        return registry.findAvailable(buildingId, dimensionId, targetY).isPresent();
    }

    /** Load/recovery hook: an already validated AVAILABLE corridor joins the site. */
    public void registerAvailable(TemporaryAccess access) {
        Objects.requireNonNull(access, "access");
        if (access.state() != TemporaryAccess.State.AVAILABLE) {
            throw new IllegalArgumentException("only AVAILABLE access may be registered as ready");
        }
        registry.register(access);
    }

    /**
     * Reuses an existing shared corridor or builds one from real stock. The
     * first failing material is dropped from the candidate map so the next
     * permitted material may be tried, preserving the frozen order.
     */
    public Handle ensureAccess(
            String buildingId,
            String dimensionId,
            TargetKey target,
            int baseY,
            int requestedCells,
            Map<String, Integer> stockByItemId,
            String taskId,
            ClaimToken token,
            String operationId) {
        Objects.requireNonNull(target, "target");
        requireText(taskId, "taskId");
        Objects.requireNonNull(token, "token");
        requireText(operationId, "operationId");
        Map<String, Integer> stock = new LinkedHashMap<>(
                stockByItemId == null ? Map.of() : stockByItemId);
        int cellsNeeded = Math.max(1, requestedCells);
        if (target.y() >= baseY) {
            cellsNeeded = Math.max(cellsNeeded, target.y() - baseY + 1);
        }

        for (int attempt = 0; attempt < 8; attempt++) {
            AccessPlanner.Result choice = planner.plan(buildingId, dimensionId,
                    target.y(), stock);
            if (choice.decision() == AccessPlanner.Decision.USE_EXISTING) {
                TemporaryAccess existing = choice.existing();
                int references = existing.addReference(taskId);
                return new Handle(existing.accessId(), existing, true, 0,
                        existing.displayType() + " (refs=" + references + ")");
            }
            if (choice.decision() == AccessPlanner.Decision.BUILD_NEW) {
                TemporaryAccess.Material material = choice.material();
                int available = stock.getOrDefault(material.itemId(), 0);
                if (available < cellsNeeded) {
                    stock.remove(material.itemId());
                    continue;
                }
                return buildNew(buildingId, dimensionId, target, baseY, cellsNeeded,
                        material, taskId, token, operationId);
            }
            String reason = choice.reason();
            return new Handle("", null, false, 0, reason);
        }
        return new Handle("", null, false, 0,
                "no permitted access material has enough real stock for "
                        + cellsNeeded + " cells");
    }

    private Handle buildNew(
            String buildingId,
            String dimensionId,
            TargetKey target,
            int baseY,
            int cellsNeeded,
            TemporaryAccess.Material material,
            String taskId,
            ClaimToken token,
            String operationId) {
        String accessId = buildingId + ":access:" + (++sequence);
        TransactionResult debit = settlement.debit(token, operationId + ":access:" + sequence,
                material.itemId(), cellsNeeded,
                "build site temporary access " + accessId);
        if (!debit.committed()) {
            return new Handle("", null, false, 0,
                    "temporary access debit was not committed: " + debit.status()
                            + " " + debit.detail());
        }

        List<TemporaryAccess.Cell> cells = new ArrayList<>();
        for (int index = 0; index < cellsNeeded; index++) {
            int y = baseY + index;
            cells.add(new TemporaryAccess.Cell(
                    new GridPos(target.x() + 1, y, target.z()), material.itemId()));
        }
        TemporaryAccess access = TemporaryAccess.plan(accessId, buildingId, dimensionId,
                material, clock.now(), clock.now(), cells);
        registry.register(access);
        access.startBuilding();
        List<GridPos> placed = new ArrayList<>();
        for (TemporaryAccess.Cell cell : access.buildingOrder()) {
            TargetKey key = new TargetKey(dimensionId, cell.pos().x(), cell.pos().y(),
                    cell.pos().z());
            if (!world.placeTemporaryCell(accessId, key, cell.itemId())) {
                for (GridPos undo : placed) {
                    world.removeTemporaryCell(accessId,
                            new TargetKey(dimensionId, undo.x(), undo.y(), undo.z()));
                }
                access.markInvalid("temporary cell placement refused at " + key.display());
                return new Handle("", access, false, 0,
                        "temporary access placement refused at " + key.display());
            }
            placed.add(cell.pos());
        }
        access.markAvailable();
        int references = access.addReference(taskId);
        return new Handle(accessId, access, false, cellsNeeded,
                access.displayType() + " (refs=" + references + ")");
    }

    public int acquire(String accessId, String taskId) {
        TemporaryAccess access = requireAccess(accessId);
        return access.addReference(taskId);
    }

    /**
     * Releases one task's reference. CLEAR is requested only when the count
     * reaches zero; DRAINING rejects further references in between.
     */
    public int release(String accessId, String taskId) {
        TemporaryAccess access = registry.get(accessId).orElse(null);
        if (access == null) {
            return 0;
        }
        int remaining = access.releaseReference(taskId);
        if (remaining == 0) {
            if (access.state() == TemporaryAccess.State.AVAILABLE) {
                access.requestDrain();
            }
            if (access.canClear()) {
                access.requestClear();
            }
        }
        return remaining;
    }

    public void beginDrain(String accessId) {
        requireAccess(accessId).requestDrain();
    }

    public DismantleReport dismantleAll(String accessId) {
        return dismantleAll(accessId, world::isOccupied);
    }

    public DismantleReport dismantleAll(
            String accessId, TemporaryAccess.Occupancy occupancy) {
        TemporaryAccess access = registry.get(accessId).orElse(null);
        if (access == null) {
            return new DismantleReport(accessId, List.of(), false, "unknown access");
        }
        if (access.state() == TemporaryAccess.State.AVAILABLE) {
            if (access.referenceCount() > 0) {
                return new DismantleReport(accessId, List.of(), false,
                        "references still active: " + access.referencedTasks());
            }
            access.requestDrain();
        }
        if (access.state() == TemporaryAccess.State.DRAINING
                || access.state() == TemporaryAccess.State.INVALID) {
            if (!access.canClear()) {
                return new DismantleReport(accessId, List.of(), false,
                        "clear is blocked by references " + access.referencedTasks());
            }
            access.requestClear();
        }
        if (access.state() != TemporaryAccess.State.DISMANTLING) {
            return new DismantleReport(accessId, List.of(),
                    access.state() == TemporaryAccess.State.REMOVED,
                    "access is " + access.state());
        }

        List<GridPos> removed = new ArrayList<>();
        while (access.state() == TemporaryAccess.State.DISMANTLING) {
            TemporaryAccess.DismantleStep step = access.dismantleNext(occupancy);
            if (step.outcome() == TemporaryAccess.DismantleOutcome.BLOCKED_OCCUPIED) {
                return new DismantleReport(accessId, removed, false, step.detail());
            }
            if (step.outcome() == TemporaryAccess.DismantleOutcome.COMPLETE) {
                break;
            }
            if (step.outcome() == TemporaryAccess.DismantleOutcome.REMOVED_CELL) {
                TargetKey key = new TargetKey(access.dimensionId(),
                        step.cell().x(), step.cell().y(), step.cell().z());
                if (!world.removeTemporaryCell(accessId, key)) {
                    return new DismantleReport(accessId, removed, false,
                            "world refused to remove registered temporary cell "
                                    + key.display());
                }
                removed.add(step.cell());
            } else {
                return new DismantleReport(accessId, removed, false, step.detail());
            }
        }
        return new DismantleReport(accessId, removed,
                access.state() == TemporaryAccess.State.REMOVED,
                "temporary access removed top-down");
    }

    public TemporaryAccess access(String accessId) {
        return registry.get(accessId).orElse(null);
    }

    private TemporaryAccess requireAccess(String accessId) {
        return registry.get(accessId).orElseThrow(
                () -> new IllegalArgumentException("unknown access: " + accessId));
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
