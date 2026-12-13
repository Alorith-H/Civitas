package com.civitas.ai.mc.supply;

import com.civitas.ai.mc.settle.McSettleWorld;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.world.Container;

/**
 * Read-only stock projection. Supply never inserts or extracts here; item
 * movement stays on {@code McSettleSession}.
 */
public final class McSupplyWorld {
    private McSupplyWorld() {
    }

    public static Map<String, Integer> project(Container container, String... itemIds) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (itemIds == null) {
            return Map.copyOf(counts);
        }
        for (String itemId : itemIds) {
            if (itemId == null || itemId.isBlank()) {
                continue;
            }
            counts.put(itemId, McSettleWorld.count(container, itemId));
        }
        return Map.copyOf(counts);
    }
}
