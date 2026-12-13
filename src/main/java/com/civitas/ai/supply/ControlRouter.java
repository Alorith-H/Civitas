package com.civitas.ai.supply;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Three-level feature switch plus the exclusive {@link OwnerRegistry}.
 *
 * <p>Resolution order is target &gt; citizen &gt; town &gt; default. The default
 * is always {@link ControlMode#LEGACY}. The router never changes the legacy
 * {@code SupplyBoard}; it only decides whether the new supply pipeline is
 * allowed to claim, reserve, or write.</p>
 *
 * <p>Switch changes are recorded with actor, tick, and reason. The registry is
 * in-memory in this step; persistence of the switch value is a later integration
 * concern and is explicitly listed as unverified in the step report.</p>
 */
public final class ControlRouter {
    public enum Scope {
        TOWN,
        CITIZEN,
        TARGET,
        DEFAULT
    }

    public record SwitchRecord(Scope scope, String ownerId, ControlMode from, ControlMode to,
                               String actor, long tick, String reason) {
        public SwitchRecord {
            Objects.requireNonNull(scope, "scope");
            requireText(ownerId, "ownerId");
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            requireText(actor, "actor");
            if (tick < 0L) {
                throw new IllegalArgumentException("tick must not be negative");
            }
            requireText(reason, "reason");
        }
    }

    /**
     * Pure-logic persistence payload. A future NBT/file adapter can serialize
     * this record; the prototype itself does not write a real save file.
     */
    public record State(ControlMode defaultMode, Map<String, ControlMode> towns,
                        Map<String, ControlMode> citizens, Map<String, ControlMode> targets,
                        List<SwitchRecord> audit) {
        public State {
            Objects.requireNonNull(defaultMode, "defaultMode");
            towns = Map.copyOf(Objects.requireNonNull(towns, "towns"));
            citizens = Map.copyOf(Objects.requireNonNull(citizens, "citizens"));
            targets = Map.copyOf(Objects.requireNonNull(targets, "targets"));
            audit = List.copyOf(Objects.requireNonNull(audit, "audit"));
        }
    }

    private final OwnerRegistry owners = new OwnerRegistry();
    private final Map<String, ControlMode> towns = new LinkedHashMap<>();
    private final Map<String, ControlMode> citizens = new LinkedHashMap<>();
    private final Map<String, ControlMode> targets = new LinkedHashMap<>();
    private final List<SwitchRecord> audit = new ArrayList<>();
    private ControlMode defaultMode = ControlMode.LEGACY;

    public OwnerRegistry owners() {
        return owners;
    }

    public ControlMode defaultMode() {
        return defaultMode;
    }

    public synchronized void setDefaultMode(ControlMode mode, String actor, long tick, String reason) {
        Objects.requireNonNull(mode, "mode");
        requireText(actor, "actor");
        requireText(reason, "reason");
        assertNoForeignOwner(owners.holders(), mode);
        ControlMode from = defaultMode;
        if (from != mode) {
            defaultMode = mode;
            audit.add(new SwitchRecord(Scope.DEFAULT, "default", from, mode, actor, tick, reason));
        }
    }

    public synchronized void setTownMode(String townId, ControlMode mode, String actor,
                                         long tick, String reason) {
        requireText(townId, "townId");
        Objects.requireNonNull(mode, "mode");
        requireText(actor, "actor");
        requireText(reason, "reason");
        assertNoForeignOwner(owners.holders(), mode);
        change(towns, Scope.TOWN, townId, mode, actor, tick, reason, null);
    }

    public synchronized void setCitizenMode(String citizenId, ControlMode mode, String actor,
                                            long tick, String reason) {
        requireText(citizenId, "citizenId");
        Objects.requireNonNull(mode, "mode");
        requireText(actor, "actor");
        requireText(reason, "reason");
        OwnerRegistry.Holder holder = owners.holderOfCitizen(citizenId);
        if (holder != null && holder.ownerSystem() != mode) {
            throw new OwnershipDeniedException(OwnerRegistry.Scope.CITIZEN, citizenId,
                    holder.ownerSystem(), mode,
                    "cannot switch mode while an ownership record is active");
        }
        change(citizens, Scope.CITIZEN, citizenId, mode, actor, tick, reason, null);
    }

    public synchronized void setTargetMode(TargetKey target, ControlMode mode, String actor,
                                           long tick, String reason) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(mode, "mode");
        requireText(actor, "actor");
        requireText(reason, "reason");
        OwnerRegistry.Holder holder = owners.holderOfTarget(target);
        if (holder != null && holder.ownerSystem() != mode) {
            throw new OwnershipDeniedException(OwnerRegistry.Scope.TARGET, target.display(),
                    holder.ownerSystem(), mode,
                    "cannot switch mode while an ownership record is active");
        }
        change(targets, Scope.TARGET, target.display(), mode, actor, tick, reason, null);
    }

    public synchronized ControlMode townMode(String townId) {
        if (townId == null || townId.isBlank()) {
            return defaultMode;
        }
        return towns.getOrDefault(townId, defaultMode);
    }

    public synchronized ControlMode citizenMode(String citizenId) {
        if (citizenId == null || citizenId.isBlank()) {
            return defaultMode;
        }
        return citizens.getOrDefault(citizenId, defaultMode);
    }

    public synchronized ControlMode targetMode(TargetKey target) {
        if (target == null) {
            return defaultMode;
        }
        return targets.getOrDefault(target.display(), defaultMode);
    }

    /**
     * Effective mode for one action. Target overrides win over citizen, which
     * wins over town; anything not overridden is LEGACY.
     */
    public synchronized ControlMode effectiveMode(String townId, String citizenId, TargetKey target) {
        if (target != null) {
            ControlMode mode = targets.get(target.display());
            if (mode != null) {
                return mode;
            }
        }
        if (citizenId != null && !citizenId.isBlank()) {
            ControlMode mode = citizens.get(citizenId);
            if (mode != null) {
                return mode;
            }
        }
        if (townId != null && !townId.isBlank()) {
            ControlMode mode = towns.get(townId);
            if (mode != null) {
                return mode;
            }
        }
        return defaultMode;
    }

    public synchronized boolean isNew(String townId, String citizenId, TargetKey target) {
        return effectiveMode(townId, citizenId, target) == ControlMode.NEW;
    }

    public synchronized List<SwitchRecord> switchLog() {
        return List.copyOf(audit);
    }

    public synchronized State exportState() {
        return new State(defaultMode, towns, citizens, targets, audit);
    }

    /**
     * Restores a persisted switch state at a safe boundary. Import is refused
     * while any ownership record is active so a switch cannot silently orphan a
     * live lease.
     */
    public synchronized void importState(State state) {
        Objects.requireNonNull(state, "state");
        if (!owners.holders().isEmpty()) {
            throw new IllegalStateException("cannot import control state while owners are active");
        }
        defaultMode = state.defaultMode();
        towns.clear();
        towns.putAll(state.towns());
        citizens.clear();
        citizens.putAll(state.citizens());
        targets.clear();
        targets.putAll(state.targets());
        audit.clear();
        audit.addAll(state.audit());
    }

    private void change(Map<String, ControlMode> modes, Scope scope, String ownerId,
                        ControlMode mode, String actor, long tick, String reason,
                        OwnerRegistry.Holder active) {
        if (active != null && active.ownerSystem() != mode) {
            throw new OwnershipDeniedException(scope == Scope.TOWN
                    ? OwnerRegistry.Scope.CITIZEN : OwnerRegistry.Scope.TARGET,
                    ownerId, active.ownerSystem(), mode,
                    "cannot switch mode while an ownership record is active");
        }
        ControlMode from = modes.getOrDefault(ownerId, defaultMode);
        if (from == mode) {
            return;
        }
        modes.put(ownerId, mode);
        audit.add(new SwitchRecord(scope, ownerId, from, mode, actor, tick, reason));
    }

    private static void assertNoForeignOwner(List<OwnerRegistry.Holder> holders, ControlMode mode) {
        for (OwnerRegistry.Holder holder : holders) {
            if (holder.ownerSystem() != mode) {
                throw new OwnershipDeniedException(holder.scope(), holder.ownerId(),
                        holder.ownerSystem(), mode,
                        "cannot switch mode while another system owns " + holder.taskId());
            }
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
