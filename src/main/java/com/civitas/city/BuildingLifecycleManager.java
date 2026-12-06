package com.civitas.city;

import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;

/**
 * Building lifecycle state machine. Uses the full {@link BuildingStatus} enum from the plan,
 * while accepting legacy synonyms.
 */
public final class BuildingLifecycleManager {
    private BuildingLifecycleManager() {
    }

    public static BuildingStatus canonical(BuildingStatus status) {
        return status == null ? BuildingStatus.PLANNED : status.canonical();
    }

    public static boolean canTransition(BuildingStatus from, BuildingStatus to) {
        if (from == null || to == null || from == to) {
            return false;
        }
        BuildingStatus a = canonical(from);
        BuildingStatus b = canonical(to);
        if (a == b) {
            return false;
        }
        return switch (a) {
            case PLANNED -> b == BuildingStatus.UNDER_CONSTRUCTION || b == BuildingStatus.ACTIVE
                    || b == BuildingStatus.DESTROYED || b == BuildingStatus.ABANDONED;
            case UNDER_CONSTRUCTION -> b == BuildingStatus.ACTIVE || b == BuildingStatus.PLANNED
                    || b == BuildingStatus.ABANDONED || b == BuildingStatus.DESTROYED;
            case ACTIVE -> b == BuildingStatus.UPGRADE_PENDING || b == BuildingStatus.UNDER_RENOVATION
                    || b == BuildingStatus.RELOCATION_PENDING || b == BuildingStatus.DEMOLITION_PENDING
                    || b == BuildingStatus.ABANDONED || b == BuildingStatus.HISTORICAL
                    || b == BuildingStatus.DESTROYED;
            case UPGRADE_PENDING -> b == BuildingStatus.UNDER_RENOVATION || b == BuildingStatus.ACTIVE
                    || b == BuildingStatus.RELOCATION_PENDING;
            case UNDER_RENOVATION -> b == BuildingStatus.ACTIVE || b == BuildingStatus.PLANNED
                    || b == BuildingStatus.ABANDONED;
            case RELOCATION_PENDING -> b == BuildingStatus.PLANNED || b == BuildingStatus.UNDER_CONSTRUCTION
                    || b == BuildingStatus.ACTIVE || b == BuildingStatus.DESTROYED;
            case DEMOLITION_PENDING -> b == BuildingStatus.DESTROYED || b == BuildingStatus.ACTIVE
                    || b == BuildingStatus.ABANDONED;
            case ABANDONED -> b == BuildingStatus.ACTIVE || b == BuildingStatus.DEMOLITION_PENDING
                    || b == BuildingStatus.HISTORICAL || b == BuildingStatus.DESTROYED;
            case HISTORICAL -> b == BuildingStatus.UNDER_RENOVATION || b == BuildingStatus.ACTIVE;
            case DESTROYED -> false;
            default -> false;
        };
    }

    public static boolean transition(BuildingInstance building, BuildingStatus target) {
        if (building == null || target == null) {
            return false;
        }
        if (building.historical && (target == BuildingStatus.DEMOLITION_PENDING
                || target == BuildingStatus.DESTROYED)) {
            return false;
        }
        if (!canTransition(building.status, target)) {
            return false;
        }
        BuildingStatus previous = building.status;
        building.status = target;
        recordHistory(building, "status", previous.name() + " -> " + target.name());
        return true;
    }

    public static boolean markRelocationPending(BuildingInstance building, String detail) {
        if (building == null) {
            return false;
        }
        if (!canTransition(building.status, BuildingStatus.RELOCATION_PENDING)
                && canonical(building.status) != BuildingStatus.RELOCATION_PENDING) {
            // Allow from ACTIVE/COMPLETE even if synonym mismatch.
            if (!building.isOperational()) {
                return false;
            }
        }
        building.status = BuildingStatus.RELOCATION_PENDING;
        recordHistory(building, "relocate_pending", detail);
        return true;
    }

    public static boolean protectHistorical(BuildingInstance building) {
        if (building == null || !building.isOperational()) {
            return false;
        }
        building.historical = true;
        building.status = BuildingStatus.HISTORICAL;
        recordHistory(building, "historical_protect", "marked as historical");
        return true;
    }

    public static void clearRelocationPending(BuildingInstance building) {
        if (building == null) {
            return;
        }
        building.relocateTypeId = null;
        building.relocateFacing = -1;
        if (canonical(building.status) == BuildingStatus.RELOCATION_PENDING) {
            building.status = BuildingStatus.ACTIVE;
            recordHistory(building, "relocate_cleared", "returned to active");
        }
    }

    public static void recordHistory(BuildingInstance building, String event, String detail) {
        if (building == null) {
            return;
        }
        building.recordHistory(building.createdTick + building.workTicks, event, detail);
    }
}
