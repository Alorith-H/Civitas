package com.civitas.ai.mc;

import com.civitas.Civitas;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.need.McNeedModule;
import com.civitas.ai.supply.ControlRouter;
import com.civitas.ai.supply.OwnerRegistry;
import java.util.ArrayList;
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
 * Per-{@link ServerLevel} coordinator for the new AI bridge.
 *
 * <p>The default mode stays {@link ControlMode#LEGACY}. {@link #tick()} returns
 * before any registered world module when this dimension has no NEW town and
 * the global default is not NEW, so the legacy goal, ramp, supply, and
 * construction paths are not driven from here.</p>
 *
 * <p>Module 2 mounts by calling {@link #registerModule(CivitasWorldModule)} with
 * index {@code 2} and id {@code nav}, then reading and writing
 * {@link AiModuleSlot#NAV}. The same slots exist for settle, supply, build, and
 * need. Each module must consult {@link #isNewAiEnabled(UUID)} per town.</p>
 */
public final class CivitasAiRuntime {
    static final String SWITCH_REASON = "civitas ai mode";

    private static final Map<ServerLevel, CivitasAiRuntime> RUNTIMES = new IdentityHashMap<>();
    private static final List<CivitasWorldModule> MODULES = new CopyOnWriteArrayList<>();

    private final ServerLevel level;
    private final ControlRouter router = new ControlRouter();
    private int seenRevision = -1;

    private CivitasAiRuntime(ServerLevel level) {
        this.level = level;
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

    public boolean isNewAiEnabled(UUID townId) {
        ensureSynced();
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(level.getServer());
        ControlMode mode;
        if (townId == null) {
            mode = data == null ? router.defaultMode() : data.defaultMode();
        } else if (data != null) {
            mode = data.townMode(townId);
        } else {
            mode = router.townMode(townId.toString());
        }
        return mode == ControlMode.NEW;
    }

    /**
     * Drives registered real-world modules only. LEGACY dimensions return
     * immediately and do not touch citizens, blocks, containers, or the legacy
     * managers.
     */
    public void tick() {
        ensureSynced();
        if (!drivesThisLevel()) {
            return;
        }
        NewTownLive.tick(level, this);
        for (CivitasWorldModule module : MODULES) {
            module.tick(level, this);
        }
    }

    public boolean drivesThisLevel() {
        ensureSynced();
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(level.getServer());
        ControlMode fallback = data == null ? ControlMode.LEGACY : data.defaultMode();
        List<CivitasAiSavedData.TownControl> towns = data == null ? List.of() : data.towns();
        String dimension = level.dimension().location().toString();
        return shouldDrive(fallback, dimension, towns);
    }

    public String persistSnapshot() {
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(level.getServer());
        return data == null ? "" : data.persistSnapshot();
    }

    public boolean setPersistSnapshot(String snapshot) {
        CivitasAiSavedData data = CivitasAiSavedData.getOrCreate(level.getServer());
        return data.setPersistSnapshot(snapshot);
    }

    public CompoundTag moduleSlot(AiModuleSlot slot) {
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(level.getServer());
        return data == null ? new CompoundTag() : data.moduleSlot(slot);
    }

    public void putModuleSlot(AiModuleSlot slot, CompoundTag tag) {
        CivitasAiSavedData data = CivitasAiSavedData.getOrCreate(level.getServer());
        data.putModuleSlot(slot, tag);
    }

    public static ModeSwitch switchTownMode(ServerLevel level, UUID townId, String dimensionId,
                                            ControlMode mode, String actor) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(townId, "townId");
        Objects.requireNonNull(mode, "mode");
        if (mode != ControlMode.LEGACY && mode != ControlMode.NEW) {
            throw new IllegalArgumentException("town control mode must be LEGACY or NEW");
        }
        String safeActor = actor == null || actor.isBlank() ? "civitas" : actor;
        String safeDimension = dimensionId == null ? "" : dimensionId;
        get(level);
        CivitasAiSavedData existing = CivitasAiSavedData.getIfPresent(level.getServer());
        ControlMode from = existing == null ? ControlMode.LEGACY : existing.townMode(townId);
        boolean explicit = existing != null && existing.hasTown(townId);
        if (from == mode && (explicit || mode == ControlMode.LEGACY)) {
            return new ModeSwitch(townId, from, mode, 0, false);
        }
        List<CivitasAiRuntime> runtimes = new ArrayList<>(RUNTIMES.values());
        int released = 0;
        for (CivitasAiRuntime runtime : runtimes) {
            released += releaseForeignOwners(runtime.router, mode);
        }
        CivitasAiSavedData data = CivitasAiSavedData.getOrCreate(level.getServer());
        long tick = Math.max(0L, level.getGameTime());
        data.recordTownMode(townId, safeDimension, mode, safeActor, tick, SWITCH_REASON);
        for (CivitasAiRuntime runtime : runtimes) {
            adoptTownMode(runtime, data, townId, mode, safeActor, tick);
        }
        flush(level.getServer(), "mode");
        if (mode == ControlMode.LEGACY) {
            McNeedModule.reset(level);
        }
        return new ModeSwitch(townId, from, mode, released, true);
    }

    static boolean shouldDrive(ControlMode defaultMode, String levelDimension,
                               Iterable<CivitasAiSavedData.TownControl> towns) {
        if (defaultMode == ControlMode.NEW) {
            return true;
        }
        if (levelDimension == null || levelDimension.isBlank() || towns == null) {
            return false;
        }
        for (CivitasAiSavedData.TownControl town : towns) {
            if (town.mode() == ControlMode.NEW && levelDimension.equals(town.dimensionId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Drops ownership records whose system is not {@code mode}, so a switch
     * cannot leave the previous route holding a citizen or target.
     */
    static int releaseForeignOwners(ControlRouter router, ControlMode mode) {
        Objects.requireNonNull(router, "router");
        Objects.requireNonNull(mode, "mode");
        List<OwnerRegistry.Holder> foreign = new ArrayList<>();
        for (OwnerRegistry.Holder holder : router.owners().holders()) {
            if (holder.ownerSystem() != mode) {
                foreign.add(holder);
            }
        }
        for (OwnerRegistry.Holder holder : foreign) {
            router.owners().release(holder);
        }
        return foreign.size();
    }

    private static void adoptTownMode(CivitasAiRuntime runtime, CivitasAiSavedData data,
                                      UUID townId, ControlMode mode, String actor, long tick) {
        if (runtime.router.owners().holders().isEmpty()) {
            runtime.router.importState(data.routerState());
            runtime.seenRevision = data.revision();
            return;
        }
        try {
            runtime.router.setTownMode(townId.toString(), mode, actor, tick, SWITCH_REASON);
            runtime.seenRevision = data.revision();
        } catch (RuntimeException failure) {
            Civitas.LOGGER.warn("Civitas AI kept saved mode {} for {} but a live router rejected it",
                    mode, townId, failure);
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
