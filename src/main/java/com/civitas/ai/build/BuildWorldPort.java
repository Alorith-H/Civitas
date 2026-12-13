package com.civitas.ai.build;

import com.civitas.ai.core.TargetKey;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.StandPoint;

/**
 * Narrow pure-JDK world port used by the construction prototype. The real
 * adapter must eventually validate permissions, block states, block entities
 * and loaded chunks; none of that is claimed here.
 */
public interface BuildWorldPort {
    String AIR = "minecraft:air";

    String blockAt(TargetKey key);

    long worldVersion();

    /** Places a construction-owned block. Refuses player, blueprint and access cells. */
    boolean placeBuildBlock(TargetKey key, String expectedState);

    /** Removes a construction-owned block. Refuses player and blueprint cells. */
    boolean removeBuildBlock(TargetKey key);

    /** Records a temporary access cell, owned by the given access id. */
    boolean placeTemporaryCell(String accessId, TargetKey key, String expectedState);

    /** Removes only a cell still owned by the same temporary access id. */
    boolean removeTemporaryCell(String accessId, TargetKey key);

    default boolean matches(TargetKey key, String expectedState) {
        return expectedState != null && expectedState.equals(blockAt(key));
    }

    /** This prototype only needs a conservative stand probe. */
    default boolean isStandable(StandPoint stand) {
        return stand != null && !isOccupied(stand.cell());
    }

    default boolean isOccupied(GridPos cell) {
        return false;
    }
}
