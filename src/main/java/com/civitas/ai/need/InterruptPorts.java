package com.civitas.ai.need;

import com.civitas.ai.nav.SpatialReservationManager;
import java.util.Objects;

/**
 * External resources touched at an interrupt safe boundary. All four are pure
 * JDK ports; none of them reaches a Minecraft world.
 */
public record InterruptPorts(
        FoodStockPort food,
        BoxReservationPort boxReservations,
        NavigationIntentPort navigation,
        SpatialReservationManager spatialLocks) {

    public InterruptPorts {
        Objects.requireNonNull(food, "food");
        Objects.requireNonNull(boxReservations, "boxReservations");
        Objects.requireNonNull(navigation, "navigation");
        Objects.requireNonNull(spatialLocks, "spatialLocks");
    }
}
