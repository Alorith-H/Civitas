package com.civitas.ai.need;

import com.civitas.ai.core.ItemInventory;
import java.util.Objects;

/**
 * Read/consume side of a real food stock. Implementations must only report and
 * consume items that physically exist in a container or in a production
 * record; they must never synthesize food for the need system.
 */
public interface FoodStockPort {
    String sourceId();

    String itemId();

    int availableMeals();

    /** Consumes exactly one real meal; false when the stock is insufficient. */
    boolean consumeMeal();

    /** Adapter over the pure-logic inventory used by tests and prototypes. */
    final class InventoryFoodStock implements FoodStockPort {
        private final ItemInventory inventory;
        private final String itemId;
        private final int unitsPerMeal;

        public InventoryFoodStock(ItemInventory inventory, String itemId, int unitsPerMeal) {
            this.inventory = Objects.requireNonNull(inventory, "inventory");
            if (itemId == null || itemId.isBlank()) {
                throw new IllegalArgumentException("itemId must not be blank");
            }
            if (unitsPerMeal <= 0) {
                throw new IllegalArgumentException("unitsPerMeal must be positive");
            }
            this.itemId = itemId;
            this.unitsPerMeal = unitsPerMeal;
        }

        @Override
        public String sourceId() {
            return inventory.name();
        }

        @Override
        public String itemId() {
            return itemId;
        }

        @Override
        public int availableMeals() {
            return inventory.quantity(itemId) / unitsPerMeal;
        }

        @Override
        public boolean consumeMeal() {
            if (availableMeals() <= 0) {
                return false;
            }
            return inventory.remove(itemId, unitsPerMeal);
        }
    }
}
