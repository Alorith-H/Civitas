package com.civitas.ai.build;

import com.civitas.ai.core.TargetKey;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.StandPoint;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * In-memory world port for the construction prototype. It records the origin
 * of every cell so teardown can prove that only registered temporary access
 * cells are removed, never a player block or a blueprint stair/ladder/scaffold.
 */
public final class InMemoryBuildWorld implements BuildWorldPort {
    public enum Origin {
        PLAYER,
        BLUEPRINT,
        CONSTRUCTION,
        TEMPORARY_ACCESS
    }

    private record State(String blockState, Origin origin, String ownerId) {
    }

    private final Map<TargetKey, State> blocks = new LinkedHashMap<>();
    private final Set<GridPos> occupied = new LinkedHashSet<>();
    private final List<String> events = new ArrayList<>();
    private final List<GridPos> temporaryRemovedOrder = new ArrayList<>();
    private long version;

    public void setPlayerBlock(TargetKey key, String blockState) {
        set(key, blockState, Origin.PLAYER, "player");
    }

    public void setBlueprintBlock(TargetKey key, String blockState) {
        set(key, blockState, Origin.BLUEPRINT, "blueprint");
    }

    public void setOccupied(GridPos cell, boolean busy) {
        Objects.requireNonNull(cell, "cell");
        if (busy) {
            occupied.add(cell);
        } else {
            occupied.remove(cell);
        }
    }

    public Origin originOf(TargetKey key) {
        State state = blocks.get(key);
        return state == null ? null : state.origin();
    }

    public String ownerOf(TargetKey key) {
        State state = blocks.get(key);
        return state == null ? null : state.ownerId();
    }

    public Map<TargetKey, String> blockSnapshot() {
        Map<TargetKey, String> snapshot = new LinkedHashMap<>();
        for (Map.Entry<TargetKey, State> entry : blocks.entrySet()) {
            snapshot.put(entry.getKey(), entry.getValue().blockState());
        }
        return Map.copyOf(snapshot);
    }

    public List<String> events() {
        return List.copyOf(events);
    }

    public List<GridPos> temporaryRemovedOrder() {
        return List.copyOf(temporaryRemovedOrder);
    }

    @Override
    public String blockAt(TargetKey key) {
        Objects.requireNonNull(key, "key");
        State state = blocks.get(key);
        return state == null ? AIR : state.blockState();
    }

    @Override
    public long worldVersion() {
        return version;
    }

    @Override
    public boolean placeBuildBlock(TargetKey key, String expectedState) {
        Objects.requireNonNull(key, "key");
        requireText(expectedState, "expectedState");
        State existing = blocks.get(key);
        if (existing != null) {
            if (existing.blockState().equals(expectedState)
                    && existing.origin() == Origin.CONSTRUCTION) {
                return true;
            }
            events.add("PLACE_REFUSED " + key.display() + " occupied by " + existing.origin());
            return false;
        }
        blocks.put(key, new State(expectedState, Origin.CONSTRUCTION, "construction"));
        version++;
        events.add("PLACE " + key.display() + " " + expectedState);
        return true;
    }

    @Override
    public boolean removeBuildBlock(TargetKey key) {
        Objects.requireNonNull(key, "key");
        State existing = blocks.get(key);
        if (existing == null) {
            return true;
        }
        if (existing.origin() != Origin.CONSTRUCTION) {
            events.add("REMOVE_REFUSED " + key.display() + " owned by " + existing.origin());
            return false;
        }
        blocks.remove(key);
        version++;
        events.add("REMOVE " + key.display() + " " + existing.blockState());
        return true;
    }

    @Override
    public boolean placeTemporaryCell(String accessId, TargetKey key, String expectedState) {
        requireText(accessId, "accessId");
        Objects.requireNonNull(key, "key");
        requireText(expectedState, "expectedState");
        if (blocks.containsKey(key)) {
            events.add("TEMP_REFUSED " + key.display() + " already occupied");
            return false;
        }
        blocks.put(key, new State(expectedState, Origin.TEMPORARY_ACCESS, accessId));
        version++;
        events.add("TEMP_PLACE " + key.display() + " " + accessId);
        return true;
    }

    @Override
    public boolean removeTemporaryCell(String accessId, TargetKey key) {
        requireText(accessId, "accessId");
        Objects.requireNonNull(key, "key");
        State existing = blocks.get(key);
        if (existing == null) {
            return true;
        }
        if (existing.origin() != Origin.TEMPORARY_ACCESS
                || !accessId.equals(existing.ownerId())) {
            events.add("TEMP_REMOVE_REFUSED " + key.display() + " owned by "
                    + existing.origin() + ":" + existing.ownerId());
            return false;
        }
        blocks.remove(key);
        version++;
        temporaryRemovedOrder.add(new GridPos(key.x(), key.y(), key.z()));
        events.add("TEMP_REMOVE " + key.display() + " " + accessId);
        return true;
    }

    @Override
    public boolean isStandable(StandPoint stand) {
        return stand != null && !occupied.contains(stand.cell());
    }

    @Override
    public boolean isOccupied(GridPos cell) {
        return cell != null && occupied.contains(cell);
    }

    private void set(TargetKey key, String state, Origin origin, String owner) {
        Objects.requireNonNull(key, "key");
        requireText(state, "state");
        blocks.put(key, new State(state, origin, owner));
        version++;
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
