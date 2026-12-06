package com.civitas.city;

import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Colony building lifecycle transitions.
 * <p>
 * {@link BuildingStatus} will be expanded with PLANNED, ACTIVE, UNDER_CONSTRUCTION,
 * UNDER_RENOVATION, RELOCATION_PENDING, etc. Until then, logical phases map to the legacy enum:
 * <ul>
 *   <li>PLANNED ↔ AWAITING_MATERIALS</li>
 *   <li>UNDER_CONSTRUCTION ↔ CONSTRUCTION</li>
 *   <li>UNDER_RENOVATION ↔ UPGRADING</li>
 *   <li>ACTIVE ↔ COMPLETE (COMPLETE is treated as ACTIVE)</li>
 * </ul>
 */
public final class BuildingLifecycleManager {
    private static final Map<UUID, List<BuildingHistoryEntry>> HISTORIES = new LinkedHashMap<>();
    /** Logical RELOCATION_PENDING until BuildingStatus gains the value. */
    private static final Map<UUID, String> RELOCATION_PENDING = new LinkedHashMap<>();

    private BuildingLifecycleManager() {
    }

    public enum LogicalPhase {
        PLANNED,
        UNDER_CONSTRUCTION,
        UNDER_RENOVATION,
        ACTIVE,
        RELOCATION_PENDING
    }

    public static LogicalPhase toLogical(BuildingStatus status) {
        if (status == null) {
            return LogicalPhase.PLANNED;
        }
        return switch (status) {
            case AWAITING_MATERIALS -> LogicalPhase.PLANNED;
            case CONSTRUCTION -> LogicalPhase.UNDER_CONSTRUCTION;
            case UPGRADING -> LogicalPhase.UNDER_RENOVATION;
            case COMPLETE -> LogicalPhase.ACTIVE;
        };
    }

    public static BuildingStatus fromLogical(LogicalPhase phase) {
        return switch (phase) {
            case PLANNED -> BuildingStatus.AWAITING_MATERIALS;
            case UNDER_CONSTRUCTION -> BuildingStatus.CONSTRUCTION;
            case UNDER_RENOVATION -> BuildingStatus.UPGRADING;
            case ACTIVE, RELOCATION_PENDING -> BuildingStatus.COMPLETE;
        };
    }

    public static boolean canTransition(BuildingStatus from, BuildingStatus to) {
        if (from == null || to == null || from == to) {
            return from != to;
        }
        LogicalPhase start = toLogical(from);
        LogicalPhase end = toLogical(to);
        return canTransition(start, end);
    }

    public static boolean canTransition(LogicalPhase from, LogicalPhase to) {
        if (from == null || to == null || from == to) {
            return from != to;
        }
        return switch (from) {
            case PLANNED -> to == LogicalPhase.UNDER_CONSTRUCTION || to == LogicalPhase.ACTIVE;
            case UNDER_CONSTRUCTION -> to == LogicalPhase.ACTIVE || to == LogicalPhase.PLANNED;
            case ACTIVE -> to == LogicalPhase.UNDER_RENOVATION || to == LogicalPhase.PLANNED
                    || to == LogicalPhase.RELOCATION_PENDING;
            case UNDER_RENOVATION -> to == LogicalPhase.ACTIVE || to == LogicalPhase.PLANNED;
            case RELOCATION_PENDING -> to == LogicalPhase.PLANNED || to == LogicalPhase.UNDER_CONSTRUCTION
                    || to == LogicalPhase.ACTIVE;
        };
    }

    public static boolean transition(BuildingInstance building, BuildingStatus target) {
        if (building == null || target == null) {
            return false;
        }
        BuildingStatus current = building.status;
        LogicalPhase logicalTarget = toLogical(target);
        if (logicalTarget == LogicalPhase.RELOCATION_PENDING) {
            return markRelocationPending(building, "awaiting new site");
        }
        if (!canTransition(current, target)) {
            return false;
        }
        building.status = target;
        if (logicalTarget != LogicalPhase.RELOCATION_PENDING) {
            RELOCATION_PENDING.remove(building.id);
        }
        recordHistory(building, "status", current.name() + " -> " + target.name());
        return true;
    }

    public static boolean markRelocationPending(BuildingInstance building, String detail) {
        if (building == null) {
            return false;
        }
        LogicalPhase current = toLogical(building.status);
        if (!canTransition(current, LogicalPhase.RELOCATION_PENDING)) {
            return false;
        }
        RELOCATION_PENDING.put(building.id, "pending");
        recordHistory(building, "relocation_pending", detail == null ? "" : detail);
        return true;
    }

    public static boolean isRelocationPending(BuildingInstance building) {
        return building != null && RELOCATION_PENDING.containsKey(building.id);
    }

    public static void clearRelocationPending(BuildingInstance building) {
        if (building != null) {
            RELOCATION_PENDING.remove(building.id);
        }
    }

    public static List<BuildingHistoryEntry> historyOf(BuildingInstance building) {
        if (building == null) {
            return List.of();
        }
        return HISTORIES.computeIfAbsent(building.id, id -> new ArrayList<>());
    }

    public static void recordHistory(BuildingInstance building, String event, String detail) {
        if (building == null) {
            return;
        }
        List<BuildingHistoryEntry> list = historyOf(building);
        long tick = building.workTicks > 0 ? building.workTicks : building.createdTick;
        list.add(new BuildingHistoryEntry(tick, event, detail));
    }

    public static Map<UUID, List<BuildingHistoryEntry>> historiesView() {
        return HISTORIES;
    }
}