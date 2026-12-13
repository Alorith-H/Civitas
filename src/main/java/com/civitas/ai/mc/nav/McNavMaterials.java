package com.civitas.ai.mc.nav;

import com.civitas.ai.nav.TemporaryAccess;

/**
 * Material policy for a new real-world corridor.
 *
 * <p>Order is the pure-logic order: existing corridor, scaffold, ladder, then
 * dirt or cobblestone. Planks, plank stairs and plank slabs are never a legal
 * choice, including oak stairs that the pure planner does not name explicitly.</p>
 */
public final class McNavMaterials {
    private static final String[] WOODS = {
            "oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
            "mangrove", "cherry", "bamboo", "crimson", "warped"
    };

    private McNavMaterials() {
    }

    public static boolean forbiddenWoodItem(String itemId) {
        String path = path(itemId);
        if (path.isEmpty()) {
            return false;
        }
        if (path.endsWith("_planks") || path.equals("planks")) {
            return true;
        }
        if (!path.endsWith("_stairs") && !path.endsWith("_slab")) {
            return false;
        }
        for (String wood : WOODS) {
            if (path.equals(wood + "_stairs") || path.equals(wood + "_slab")
                    || path.startsWith(wood + "_")) {
                return true;
            }
        }
        return false;
    }

    public static boolean allowedCorridorItem(String itemId) {
        if (itemId == null || forbiddenWoodItem(itemId)) {
            return false;
        }
        return TemporaryAccess.Material.byItemId(itemId)
                .map(TemporaryAccess.Material::allowedForNewAccess)
                .orElse(false);
    }

    private static String path(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return "";
        }
        int colon = itemId.indexOf(':');
        return colon >= 0 ? itemId.substring(colon + 1) : itemId;
    }
}
