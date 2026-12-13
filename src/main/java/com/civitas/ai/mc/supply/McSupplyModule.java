package com.civitas.ai.mc.supply;

import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasWorldModule;
import com.civitas.ai.mc.nav.McNavControl;
import com.civitas.ai.mc.nav.McNavModule;
import com.civitas.entity.CitizenEntity;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;

/**
 * Module 4. Supply orders live in {@link AiModuleSlot#SUPPLY}. Item movement
 * goes through {@code McSettleSession}; walking goes through
 * {@link McNavModule#requestMove}. This class does not call {@code moveTo}
 * and does not write the nav or settlement snapshots.
 *
 * <p>Module 5 should read open fetch tasks and deposit obligations as the
 * material demand for a build, then ask this module to haul. Construction
 * places blocks itself only after supply has committed the settlement transfer.</p>
 */
public final class McSupplyModule implements CivitasWorldModule {
    private static final Map<ServerLevel, LevelSupply> LEVELS = new IdentityHashMap<>();

    private McSupplyModule() {
    }

    public static void install() {
        if (CivitasAiRuntime.isModuleReady(AiModuleSlot.SUPPLY)) {
            return;
        }
        CivitasAiRuntime.registerModule(new McSupplyModule());
    }

    public static void onLevelUnloaded(net.neoforged.neoforge.event.level.LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            flush(level);
        }
    }

    public static void onServerStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        for (ServerLevel level : List.copyOf(LEVELS.keySet())) {
            flush(level);
        }
        LEVELS.clear();
    }

    public static McNavControl.Drive requestWalk(
            ServerLevel level,
            CivitasAiRuntime runtime,
            CitizenEntity citizen,
            com.civitas.ai.core.ClaimToken token,
            com.civitas.ai.nav.StandPoint stand) {
        return McNavModule.requestMove(level, runtime, citizen, token, stand);
    }

    private static void flush(ServerLevel level) {
        LevelSupply supply = LEVELS.remove(level);
        if (supply == null || level.getServer() == null) {
            return;
        }
        supply.flush(CivitasAiRuntime.get(level));
    }

    @Override
    public String id() {
        return "supply";
    }

    @Override
    public int index() {
        return 4;
    }

    @Override
    public String displayName() {
        return "供应链";
    }

    @Override
    public void tick(ServerLevel level, CivitasAiRuntime runtime) {
        LevelSupply supply = LEVELS.computeIfAbsent(level, ignored -> new LevelSupply());
        supply.ensureLoaded(runtime);
        supply.flush(runtime);
    }

    static final class LevelSupply {
        private final McSupplyLedger ledger = new McSupplyLedger();
        private boolean loaded;
        private boolean dirty;

        void ensureLoaded(CivitasAiRuntime runtime) {
            if (loaded) {
                return;
            }
            ledger.load(runtime.moduleSlot(AiModuleSlot.SUPPLY));
            loaded = true;
        }

        void flush(CivitasAiRuntime runtime) {
            if (!loaded || !dirty) {
                return;
            }
            runtime.putModuleSlot(AiModuleSlot.SUPPLY, ledger.save());
            dirty = false;
        }

        void markDirty() {
            dirty = true;
        }

        McSupplyLedger ledger() {
            return ledger;
        }
    }
}
