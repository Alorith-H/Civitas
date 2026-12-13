package com.civitas.ai.mc.build;

import java.util.List;

/**
 * Blueprint phase order for the four-era buildings. Station blocks always stay
 * in the interior phase, and their horizontal facing is part of the block state.
 */
public final class McBuildPhases {
    public static final List<String> ORDER = List.of("foundation", "structure", "roof", "interior");

    /** Ground is cleared and filled before the first foundation cell. */
    public static final String PREPARE = "prepare";

    public static List<String> withPrepare() {
        return List.of(PREPARE, "foundation", "structure", "roof", "interior");
    }

    /** The 14 workstation kinds registered as {@code civitas:<kind>_station}. */
    public static final List<String> STATION_KINDS = List.of(
            "town_hall", "house", "house_double", "house_family", "house_birch",
            "house_spruce", "house_stone", "inn", "mine", "warehouse", "farm",
            "lumber_camp", "market", "builder_hut");

    private McBuildPhases() {
    }

    public static boolean isStation(String blockId) {
        if (blockId == null) {
            return false;
        }
        String path = blockId;
        int colon = blockId.indexOf(':');
        if (colon >= 0) {
            path = blockId.substring(colon + 1);
        }
        int bracket = path.indexOf('[');
        if (bracket >= 0) {
            path = path.substring(0, bracket);
        }
        return path.endsWith("_station");
    }

    public static String phaseOf(String blockId, int y, int height) {
        if (isStation(blockId)) {
            return "interior";
        }
        int top = Math.max(1, height) - 1;
        if (y <= 0) {
            return "foundation";
        }
        if (y >= top) {
            return "roof";
        }
        return "structure";
    }

    /** Stations keep a horizontal facing. Other blocks are returned unchanged. */
    public static String withFacing(String blockId, String facing) {
        if (!isStation(blockId)) {
            return blockId == null ? "" : blockId;
        }
        String base = blockId;
        int bracket = blockId.indexOf('[');
        if (bracket >= 0) {
            base = blockId.substring(0, bracket);
        }
        String safe = facing == null || facing.isBlank() ? "north" : facing;
        return base + "[facing=" + safe + "]";
    }
}
