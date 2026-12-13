package com.civitas.ai.nav;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A site-owned temporary access corridor (scaffold, ladder, or dirt/cobble
 * fallback). It is shared by reference and never owned by a citizen or climb
 * controller.
 *
 * <p>Only the cells registered in this object may ever be dismantled. The
 * prototype therefore has no API to remove a blueprint or player block. A
 * wooden construction staircase cannot be planned: {@link Material#OAK_PLANKS}
 * is rejected at construction time.</p>
 */
public final class TemporaryAccess {

    public enum State {
        PLANNED,
        BUILDING,
        AVAILABLE,
        DRAINING,
        DISMANTLING,
        REMOVED,
        INVALID;

        public boolean acceptsNewReference() {
            return this == PLANNED || this == BUILDING || this == AVAILABLE;
        }

        public boolean terminal() {
            return this == REMOVED;
        }
    }

    public enum Type {
        SCAFFOLD("脚手架"),
        LADDER("梯子"),
        FALLBACK("兜底垫块"),
        FORBIDDEN("拒绝材料");

        private final String displayName;

        Type(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public enum Material {
        SCAFFOLD("minecraft:scaffolding", Type.SCAFFOLD),
        LADDER("minecraft:ladder", Type.LADDER),
        DIRT("minecraft:dirt", Type.FALLBACK),
        COBBLESTONE("minecraft:cobblestone", Type.FALLBACK),
        OAK_PLANKS("minecraft:oak_planks", Type.FORBIDDEN);

        private final String itemId;
        private final Type type;

        Material(String itemId, Type type) {
            this.itemId = itemId;
            this.type = type;
        }

        public String itemId() {
            return itemId;
        }

        public Type type() {
            return type;
        }

        public boolean allowedForNewAccess() {
            return type != Type.FORBIDDEN;
        }

        public static Optional<Material> byItemId(String itemId) {
            if (itemId == null) {
                return Optional.empty();
            }
            for (Material material : values()) {
                if (material.itemId.equals(itemId)) {
                    return Optional.of(material);
                }
            }
            return Optional.empty();
        }
    }

    public record Cell(GridPos pos, String itemId) {
        public Cell {
            Objects.requireNonNull(pos, "pos");
            if (itemId == null || itemId.isBlank()) {
                throw new IllegalArgumentException("itemId must not be blank");
            }
        }
    }

    public interface Occupancy {
        boolean isOccupied(GridPos cell);
    }

    public enum DismantleOutcome {
        REMOVED_CELL,
        BLOCKED_OCCUPIED,
        COMPLETE,
        NOT_READY
    }

    public record DismantleStep(
            DismantleOutcome outcome, GridPos cell, State state, String detail) {
        public DismantleStep {
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(state, "state");
            detail = detail == null ? "" : detail;
        }
    }

    public static final class StateException extends IllegalStateException {
        public StateException(String message) {
            super(message);
        }
    }

    private final String accessId;
    private final String buildingId;
    private final String dimensionId;
    private final Material material;
    private final long ownershipVersion;
    private final long createdTick;
    private final List<Cell> cells;
    private final LinkedHashSet<String> references = new LinkedHashSet<>();
    private final List<GridPos> pendingRemoval = new ArrayList<>();
    private final List<GridPos> removedCells = new ArrayList<>();

    private State state = State.PLANNED;
    private String invalidReason = "";

    private TemporaryAccess(
            String accessId,
            String buildingId,
            String dimensionId,
            Material material,
            long ownershipVersion,
            long createdTick,
            List<Cell> cells) {
        this.accessId = accessId;
        this.buildingId = buildingId;
        this.dimensionId = dimensionId;
        this.material = material;
        this.ownershipVersion = ownershipVersion;
        this.createdTick = createdTick;
        this.cells = List.copyOf(cells);
    }

    public static TemporaryAccess plan(
            String accessId,
            String buildingId,
            String dimensionId,
            Material material,
            long ownershipVersion,
            long createdTick,
            List<Cell> cells) {
        requireText(accessId, "accessId");
        requireText(buildingId, "buildingId");
        requireText(dimensionId, "dimensionId");
        Objects.requireNonNull(material, "material");
        if (!material.allowedForNewAccess()) {
            throw new StateException("material " + material.itemId()
                    + " is forbidden for a new temporary access corridor");
        }
        if (ownershipVersion < 0L || createdTick < 0L) {
            throw new IllegalArgumentException("ownershipVersion and createdTick must be >= 0");
        }
        if (cells == null || cells.isEmpty()) {
            throw new IllegalArgumentException("a temporary access corridor needs at least one cell");
        }
        Set<GridPos> unique = new HashSet<>();
        List<Cell> copy = new ArrayList<>();
        for (Cell cell : cells) {
            Objects.requireNonNull(cell, "cell");
            if (!unique.add(cell.pos())) {
                throw new IllegalArgumentException("duplicate access cell " + cell.pos());
            }
            if (!cell.itemId().equals(material.itemId())) {
                throw new IllegalArgumentException("cell " + cell.pos() + " item "
                        + cell.itemId() + " does not match corridor material " + material.itemId());
            }
            copy.add(cell);
        }
        copy.sort(Comparator.comparingInt((Cell cell) -> cell.pos().y())
                .thenComparingInt(cell -> cell.pos().x())
                .thenComparingInt(cell -> cell.pos().z()));
        return new TemporaryAccess(accessId, buildingId, dimensionId, material,
                ownershipVersion, createdTick, copy);
    }

    public String accessId() {
        return accessId;
    }

    public String buildingId() {
        return buildingId;
    }

    public String dimensionId() {
        return dimensionId;
    }

    public Material material() {
        return material;
    }

    public Type type() {
        return material.type();
    }

    public String expectedBlockState() {
        return material.itemId();
    }

    public long ownershipVersion() {
        return ownershipVersion;
    }

    public long createdTick() {
        return createdTick;
    }

    public State state() {
        return state;
    }

    public boolean isAvailable() {
        return state == State.AVAILABLE;
    }

    public String invalidReason() {
        return invalidReason;
    }

    public List<Cell> cells() {
        return cells;
    }

    public int cellCount() {
        return cells.size();
    }

    public boolean coversY(int y) {
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (Cell cell : cells) {
            min = Math.min(min, cell.pos().y());
            max = Math.max(max, cell.pos().y());
        }
        return y >= min && y <= max;
    }

    /** Bottom-up order for scaffolding/ladder placement. */
    public List<Cell> buildingOrder() {
        return cells.stream()
                .sorted(Comparator.comparingInt((Cell cell) -> cell.pos().y())
                        .thenComparingInt(cell -> cell.pos().x())
                        .thenComparingInt(cell -> cell.pos().z()))
                .toList();
    }

    /** Top-down order: the only order this prototype will dismantle. */
    public List<GridPos> dismantleOrder() {
        return cells.stream()
                .map(Cell::pos)
                .sorted(Comparator.comparingInt(GridPos::y).reversed()
                        .thenComparingInt(GridPos::x)
                        .thenComparingInt(GridPos::z))
                .toList();
    }

    public int referenceCount() {
        return references.size();
    }

    public List<String> referencedTasks() {
        return List.copyOf(references);
    }

    public int addReference(String taskId) {
        requireText(taskId, "taskId");
        if (!state.acceptsNewReference()) {
            throw new StateException("cannot add a reference while access " + accessId
                    + " is " + state);
        }
        references.add(taskId);
        return references.size();
    }

    public int releaseReference(String taskId) {
        requireText(taskId, "taskId");
        references.remove(taskId);
        return references.size();
    }

    public void startBuilding() {
        requireState(State.PLANNED, "startBuilding");
        state = State.BUILDING;
    }

    public void markAvailable() {
        requireState(State.BUILDING, "markAvailable");
        state = State.AVAILABLE;
    }

    public void requestDrain() {
        if (state == State.DRAINING) {
            return;
        }
        requireState(State.AVAILABLE, "requestDrain");
        state = State.DRAINING;
    }

    public boolean canClear() {
        return (state == State.DRAINING || state == State.INVALID)
                && references.isEmpty();
    }

    /**
     * Issues CLEAR_ACCESS only when the reference count is zero. The corridor
     * then remains alive until every registered cell is safely removed from the
     * top down.
     */
    public void requestClear() {
        if (state == State.DISMANTLING) {
            return;
        }
        if (state != State.DRAINING && state != State.INVALID) {
            throw new StateException("clear requires DRAINING or INVALID, was " + state);
        }
        if (!references.isEmpty()) {
            throw new StateException("clear requires zero references, still held by "
                    + references);
        }
        state = State.DISMANTLING;
        // Preserve any cells already removed if the corridor was invalidated
        // and then re-approved for teardown mid-way.
        pendingRemoval.clear();
        for (GridPos cell : dismantleOrder()) {
            if (!removedCells.contains(cell)) {
                pendingRemoval.add(cell);
            }
        }
    }

    /**
     * Marks the corridor invalid and returns the tasks that must be notified.
     * The controller never rebuilds a wooden staircase in response.
     */
    public List<String> markInvalid(String reason) {
        requireText(reason, "reason");
        if (state == State.INVALID) {
            return List.copyOf(references);
        }
        if (state != State.BUILDING && state != State.AVAILABLE
                && state != State.DRAINING && state != State.DISMANTLING) {
            throw new StateException("cannot invalidate access " + accessId + " from " + state);
        }
        state = State.INVALID;
        invalidReason = reason;
        return List.copyOf(references);
    }

    public void cancelPlanned() {
        requireState(State.PLANNED, "cancelPlanned");
        state = State.REMOVED;
    }

    public DismantleStep dismantleNext(Occupancy occupancy) {
        Objects.requireNonNull(occupancy, "occupancy");
        if (state == State.REMOVED) {
            return new DismantleStep(DismantleOutcome.COMPLETE, null, state,
                    "corridor already removed");
        }
        if (state != State.DISMANTLING) {
            return new DismantleStep(DismantleOutcome.NOT_READY, null, state,
                    "not in DISMANTLING");
        }
        if (pendingRemoval.isEmpty()) {
            state = State.REMOVED;
            return new DismantleStep(DismantleOutcome.COMPLETE, null, state,
                    "all registered temporary cells removed");
        }
        // Frozen rule: before dismantling, nobody may stand on or traverse any
        // remaining registered corridor coordinate. Removing only the top cell
        // while a lower cell is occupied is still rejected.
        for (GridPos pending : pendingRemoval) {
            if (occupancy.isOccupied(pending)) {
                return new DismantleStep(DismantleOutcome.BLOCKED_OCCUPIED, pending, state,
                        "corridor cell occupied by a citizen; teardown must wait");
            }
        }
        GridPos next = pendingRemoval.get(0);
        pendingRemoval.remove(0);
        removedCells.add(next);
        if (pendingRemoval.isEmpty()) {
            state = State.REMOVED;
        }
        return new DismantleStep(DismantleOutcome.REMOVED_CELL, next, state,
                "removed top-down; remaining=" + pendingRemoval.size());
    }

    public List<GridPos> pendingRemoval() {
        return List.copyOf(pendingRemoval);
    }

    public List<GridPos> removedCells() {
        return List.copyOf(removedCells);
    }

    public String displayType() {
        return type().displayName();
    }

    public String displayAlong(boolean ascending) {
        if (type() == Type.FORBIDDEN) {
            throw new StateException("forbidden access type has no work display text");
        }
        return "沿" + displayType() + (ascending ? "上行" : "下行");
    }

    private void requireState(State expected, String action) {
        if (state != expected) {
            throw new StateException(action + " requires " + expected + ", was " + state);
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    @Override
    public String toString() {
        return "TemporaryAccess[" + accessId + ", " + type().displayName()
                + ", " + state + ", refs=" + references.size() + "]";
    }
}
