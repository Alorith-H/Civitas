package com.civitas.ai.mc;

import com.civitas.Civitas;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.supply.ControlRouter;
import com.civitas.ai.supply.OwnerRegistry;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * Per-{@link ServerLevel} coordinator for the NEW-only AI bridge.
 *
 * <p>The current development version supports only {@link ControlMode#NEW}.
 * Current-version saves use a NEW default, damaged mode entries are normalized
 * to NEW, and there is no mode switch or legacy fallback. Every tick drives the
 * NEW live executor and registered world modules; modules still filter their
 * own towns by dimension and town id.</p>
 *
 * <p>Module 2 mounts by calling {@link #registerModule(CivitasWorldModule)} with
 * index {@code 2} and id {@code nav}, then reading and writing
 * {@link AiModuleSlot#NAV}. The same slots exist for settle, supply, build, and
 * need. Each module must consult {@link #isNewAiEnabled(UUID)} per town.</p>
 */
public final class CivitasAiRuntime {
    static final String NEW_TOWN_REASON = "new town default";

    private static final Map<ServerLevel, CivitasAiRuntime> RUNTIMES = new IdentityHashMap<>();
    private static final List<CivitasWorldModule> MODULES = new CopyOnWriteArrayList<>();
    private static final ControlRouter.State NEW_ROUTER_STATE = new ControlRouter.State(
            ControlMode.NEW, Map.of(), Map.of(), Map.of(), List.of());

    private final ServerLevel level;
    private final ControlRouter router = new ControlRouter();
    private int seenRevision = -1;

    private CivitasAiRuntime(ServerLevel level) {
        this.level = level;
        router.importState(NEW_ROUTER_STATE);
    }

    public static CivitasAiRuntime get(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        CivitasAiRuntime runtime = RUNTIMES.get(level);
        if (runtime == null) {
            runtime = new CivitasAiRuntime(level);
            RUNTIMES.put(level, runtime);
        }
        runtime.ensureSynced();
        return runtime;
    }

    public static void onLevelUnloaded(ServerLevel level) {
        if (level == null) {
            return;
        }
        RUNTIMES.remove(level);
        MinecraftServer server = level.getServer();
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(server);
        if (data != null && data.isDirty()) {
            flush(server, "unload");
        }
    }

    public static void onServerStopping(MinecraftServer server) {
        RUNTIMES.clear();
        if (server == null) {
            return;
        }
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(server);
        if (data != null && data.isDirty()) {
            flush(server, "stop");
        }
    }

    public static void registerModule(CivitasWorldModule module) {
        Objects.requireNonNull(module, "module");
        AiModuleSlot slot = AiModuleSlot.byIndex(module.index());
        if (slot == null || !slot.id().equals(module.id())) {
            throw new IllegalArgumentException(
                    "world module must be one of nav/settle/supply/build/need, got "
                            + module.index() + ":" + module.id());
        }
        if (module.displayName() == null || module.displayName().isBlank()) {
            throw new IllegalArgumentException("world module display name must not be blank");
        }
        for (CivitasWorldModule existing : MODULES) {
            if (existing.index() == module.index() || existing.id().equals(module.id())) {
                throw new IllegalStateException("world module already registered: " + module.id());
            }
        }
        MODULES.add(module);
    }

    public static int readyModuleCount() {
        return 1 + MODULES.size();
    }

    public static boolean isModuleReady(AiModuleSlot slot) {
        if (slot == null) {
            return false;
        }
        for (CivitasWorldModule module : MODULES) {
            if (module.index() == slot.index()) {
                return true;
            }
        }
        return false;
    }

    public static List<CivitasWorldModule> modules() {
        return List.copyOf(MODULES);
    }

    public ServerLevel level() {
        return level;
    }

    public ControlRouter router() {
        ensureSynced();
        return router;
    }

    public OwnerRegistry owners() {
        return router().owners();
    }

    /** NEW-only runtime: every non-null current-version town id is eligible. */
    public boolean isNewAiEnabled(UUID townId) {
        ensureSynced();
        return townId != null;
    }

    /** All worlds use NEW; retained as a query for regressions and diagnostics. */
    static ControlMode initialDefault(boolean hasExistingTowns) {
        return ControlMode.NEW;
    }

    /** Effective default without creating SavedData. */
    public static ControlMode defaultMode(MinecraftServer server) {
        return ControlMode.NEW;
    }

    /**
     * Records a newly founded town as NEW without requiring a command.
     * No legacy town scan, migration, or fallback is performed.
     */
    public static void registerNewTown(ServerLevel level, UUID townId, String dimensionId, String actor) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(townId, "townId");
        MinecraftServer server = level.getServer();
        Objects.requireNonNull(server, "server");
        String safeActor = actor == null || actor.isBlank() ? "civitas" : actor;
        String safeDimension = dimensionId == null ? "" : dimensionId;
        long tick = Math.max(0L, level.getGameTime());
        CivitasAiSavedData data = CivitasAiSavedData.getOrCreate(server, ControlMode.NEW);
        data.recordTownMode(townId, safeDimension, ControlMode.NEW, safeActor, tick, NEW_TOWN_REASON);
        for (CivitasAiRuntime runtime : List.copyOf(RUNTIMES.values())) {
            adoptNewState(runtime, data);
        }
        flush(server, "new-town");
    }

    /** Drives registered NEW modules only. */
    public void tick() {
        ensureSynced();
        NewTownLive.tick(level, this);
        for (CivitasWorldModule module : MODULES) {
            module.tick(level, this);
        }
    }

    /** Compatibility diagnostic: the NEW-only runtime is active on every loaded level. */
    public boolean drivesThisLevel() {
        ensureSynced();
        return true;
    }

    public String persistSnapshot() {
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(level.getServer());
        return data == null ? "" : data.persistSnapshot();
    }

    public boolean setPersistSnapshot(String snapshot) {
        CivitasAiSavedData data = CivitasAiSavedData.getOrCreate(level.getServer(), ControlMode.NEW);
        return data.setPersistSnapshot(snapshot);
    }

    public CompoundTag moduleSlot(AiModuleSlot slot) {
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(level.getServer());
        return data == null ? new CompoundTag() : data.moduleSlot(slot);
    }

    public void putModuleSlot(AiModuleSlot slot, CompoundTag tag) {
        CivitasAiSavedData data = CivitasAiSavedData.getOrCreate(level.getServer(), ControlMode.NEW);
        data.putModuleSlot(slot, tag);
    }

    /**
     * Retired mode-switch compatibility shim. Commands no longer expose mode
     * switching; this method cannot change saved data or live ownership.
     */
    @Deprecated
    public static ModeSwitch switchTownMode(ServerLevel level, UUID townId, String dimensionId,
                                             ControlMode mode, String actor) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(townId, "townId");
        Objects.requireNonNull(mode, "mode");
        return new ModeSwitch(townId, ControlMode.NEW, ControlMode.NEW, 0, false);
    }

    private static void adoptNewState(CivitasAiRuntime runtime, CivitasAiSavedData data) {
        if (runtime.router.owners().holders().isEmpty()) {
            runtime.router.importState(data.routerState());
            runtime.seenRevision = data.revision();
        }
    }

    private void ensureSynced() {
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(level.getServer());
        if (data == null || seenRevision == data.revision()) {
            return;
        }
        if (!router.owners().holders().isEmpty()) {
            return;
        }
        router.importState(data.routerState());
        seenRevision = data.revision();
    }

    private static void flush(MinecraftServer server, String reason) {
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(server);
        if (data == null || server.overworld() == null) {
            return;
        }
        long tick = 0L;
        try {
            tick = server.overworld().getGameTime();
        } catch (RuntimeException failure) {
            tick = 0L;
        }
        data.noteSave(tick, reason);
        server.overworld().getDataStorage().save();
    }

    public record ModeSwitch(UUID townId, ControlMode from, ControlMode to,
                             int releasedOwners, boolean changed) {
    }
}
