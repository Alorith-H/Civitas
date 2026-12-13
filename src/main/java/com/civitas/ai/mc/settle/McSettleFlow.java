package com.civitas.ai.mc.settle;

import com.civitas.ai.mc.nav.McNavMaterials;
import java.util.ArrayList;
import java.util.List;

/**
 * Conservation rules for backpack overflow and corridor refunds. Every input
 * item is either stored or listed as a drop. Nothing is created or discarded.
 */
public final class McSettleFlow {
    public record Placement(List<String> stored, List<String> dropped) {
        public Placement {
            stored = List.copyOf(stored);
            dropped = List.copyOf(dropped);
        }

        public int total() {
            return stored.size() + dropped.size();
        }
    }

    private McSettleFlow() {
    }

    public static Placement placeRefunds(int freeSlots, List<String> refunds) {
        List<String> stored = new ArrayList<>();
        List<String> dropped = new ArrayList<>();
        int room = Math.max(0, freeSlots);
        if (refunds != null) {
            for (String item : refunds) {
                if (!McNavMaterials.allowedCorridorItem(item)) {
                    continue;
                }
                if (stored.size() < room) {
                    stored.add(item);
                } else {
                    dropped.add(item);
                }
            }
        }
        return new Placement(stored, dropped);
    }

    /** How many model items must be removed so the model does not exceed the real container. */
    public static int pullDown(int modelCount, int realCount) {
        return Math.max(0, modelCount - Math.max(0, realCount));
    }

    /** How many real items are not yet in the model. They are player deposits, not AI credits. */
    public static int playerDeposit(int modelCount, int realCount) {
        return Math.max(0, realCount - Math.max(0, modelCount));
    }
}
