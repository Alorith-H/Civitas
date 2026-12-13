package com.civitas.ai.mc.supply;

import com.civitas.ai.supply.SupplyTaskType;

/** Which NEW-town job may carry a supply task. LEGACY never receives one. */
public final class McSupplyJobs {
    private McSupplyJobs() {
    }

    public static String jobFor(SupplyTaskType type) {
        if (type == null) {
            return "";
        }
        return switch (type) {
            case HAUL_ITEM, FETCH_MATERIAL, DEPOSIT_ITEM -> "porter";
            case CHOP_TREE -> "lumberjack";
            case GATHER_RESOURCE -> "miner";
            case SMELT_ITEM -> "smelter";
            case CRAFT_ITEM -> "crafter";
        };
    }

    public static String assign(boolean newAiEnabled, boolean ownerFree, SupplyTaskType type) {
        if (!newAiEnabled || !ownerFree || type == null) {
            return "";
        }
        return jobFor(type);
    }
}
