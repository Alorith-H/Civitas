package com.civitas.ai.mc.settle;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.supply.OwnerRegistry;
import com.civitas.ai.supply.OwnershipDeniedException;

/**
 * Town and owner checks for one settlement action. LEGACY never proceeds, and
 * a citizen already leased to another task is left untouched.
 */
public final class McSettleGate {
    private McSettleGate() {
    }

    public static boolean allows(boolean newAiEnabled, boolean ownerFree) {
        return newAiEnabled && ownerFree;
    }

    public static boolean ownerFree(OwnerRegistry owners, String citizenId, String taskId, ControlMode mode) {
        if (owners == null || mode != ControlMode.NEW || citizenId == null || citizenId.isBlank()
                || taskId == null || taskId.isBlank()) {
            return false;
        }
        OwnerRegistry.Holder holder = owners.holderOfCitizen(citizenId);
        if (holder != null) {
            return holder.ownerSystem() == ControlMode.NEW && holder.taskId().equals(taskId);
        }
        try {
            owners.acquireCitizen(citizenId, taskId, ControlMode.NEW, 0L, "settle");
            return true;
        } catch (OwnershipDeniedException denied) {
            return false;
        }
    }
}
