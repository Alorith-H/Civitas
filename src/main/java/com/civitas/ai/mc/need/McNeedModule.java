package com.civitas.ai.mc.need;

import com.civitas.ai.core.TargetKey;
import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasWorldModule;
import com.civitas.ai.mc.build.McBuildModule;
import com.civitas.ai.mc.nav.McNavControl;
import com.civitas.ai.mc.nav.McNavModule;
import com.civitas.ai.need.NeedKind;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.Town;
import com.civitas.town.TownSavedData;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.level.BlockEvent;

/**
 * Module 6. Need and player-takeover state live in {@link AiModuleSlot#NEED}.
 * Walking uses {@link McNavModule#requestMove}. This class does not call
 * {@code moveTo} and does not edit chests.
 *
 * <p>A player break or place inside a NEW town takes the cell lock first, so
 * construction will not debit or place that cell until the player hold is gone.</p>
 */
public final class McNeedModule implements CivitasWorldModule {
    private static final Map<ServerLevel, LevelNeed> LEVELS = new IdentityHashMap<>();

    private McNeedModule() {
    }

    public static void install() {
        if (CivitasAiRuntime.isModuleReady(AiModuleSlot.NEED)) {
            return;
        }
        CivitasAiRuntime.registerModule(new McNeedModule());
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

    public static void onBreak(BlockEvent.BreakEvent event) {
        notePlayerCell(event.getLevel(), event.getPlayer(), event.getPos());
    }

    public static void onPlace(BlockEvent.EntityPlaceEvent event) {
        notePlayerCell(event.getLevel(), event.getEntity(), event.getPos());
    }

    public static int depth(ServerLevel level) {
        LevelNeed need = LEVELS.get(level);
        if (need == null) {
            return 0;
        }
        return Math.max(need.ledger.stack().depth(), need.ledger.activeWorkers());
    }

    public static McNeedLedger ledger(ServerLevel level) {
        LevelNeed need = LEVELS.computeIfAbsent(level, ignored -> new LevelNeed());
        need.ensureLoaded(CivitasAiRuntime.get(level));
        return need.ledger;
    }

    public static void note(ServerLevel level) {
        LevelNeed need = level == null ? null : LEVELS.get(level);
        if (need != null) {
            need.dirty = true;
        }
    }

    public static void reset(ServerLevel level) {
        if (level == null) {
            return;
        }
        LevelNeed need = LEVELS.computeIfAbsent(level, ignored -> new LevelNeed());
        need.ensureLoaded(CivitasAiRuntime.get(level));
        need.ledger.stack().clear();
        need.playerCells = 0;
        need.dirty = true;
        need.flush(CivitasAiRuntime.get(level));
    }

    public static int playerHolds(ServerLevel level) {
        return McBuildModule.playerHolds(level);
    }

    public static McNavControl.Drive requestWalk(
            ServerLevel level,
            CivitasAiRuntime runtime,
            CitizenEntity citizen,
            com.civitas.ai.core.ClaimToken token,
            com.civitas.ai.nav.StandPoint stand) {
        return McNavModule.requestMove(level, runtime, citizen, token, stand);
    }

    private static void notePlayerCell(net.minecraft.world.level.LevelAccessor accessor,
                                      net.minecraft.world.entity.Entity actor,
                                      net.minecraft.core.BlockPos pos) {
        if (!(accessor instanceof ServerLevel level) || !(actor instanceof ServerPlayer player) || pos == null) {
            return;
        }
        com.civitas.ai.mc.NewTownLive.playerEditedAccess(level, pos);
        Town town = TownSavedData.get(level.getServer()).findTownAt(level.dimension(), pos, 3.0D);
        if (town == null || !CivitasAiRuntime.get(level).isNewAiEnabled(town.id)) {
            return;
        }
        TargetKey cell = new TargetKey(level.dimension().location().toString(),
                pos.getX(), pos.getY(), pos.getZ());
        McBuildModule.playerTakeover(level, cell, player.getStringUUID());
        LevelNeed need = LEVELS.computeIfAbsent(level, ignored -> new LevelNeed());
        need.ensureLoaded(CivitasAiRuntime.get(level));
        need.playerCells++;
        need.dirty = true;
    }

    private static void flush(ServerLevel level) {
        LevelNeed need = LEVELS.remove(level);
        if (need == null || level.getServer() == null) {
            return;
        }
        need.flush(CivitasAiRuntime.get(level));
    }

    @Override
    public String id() {
        return "need";
    }

    @Override
    public int index() {
        return 6;
    }

    @Override
    public String displayName() {
        return "需求活动栈";
    }

    @Override
    public void tick(ServerLevel level, CivitasAiRuntime runtime) {
        LevelNeed need = LEVELS.computeIfAbsent(level, ignored -> new LevelNeed());
        need.ensureLoaded(runtime);
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class),
                entity -> true)) {
            if (citizen.townId() == null || !runtime.isNewAiEnabled(citizen.townId())) {
                continue;
            }
            NeedKind kind = need.ledger.decide(McNeedWorld.sample(level, citizen));
            if ((kind == NeedKind.EAT || kind == NeedKind.SLEEP || kind == NeedKind.SHELTER
                    || kind == NeedKind.DANGER)
                    && need.ledger.interrupt(true, true, "", null, Map.of(), kind)) {
                need.dirty = true;
            }
        }
        need.flush(runtime);
    }

    static final class LevelNeed {
        private final McNeedLedger ledger = new McNeedLedger();
        private int playerCells;
        private boolean loaded;
        private boolean dirty;

        void ensureLoaded(CivitasAiRuntime runtime) {
            if (loaded) {
                return;
            }
            net.minecraft.nbt.CompoundTag slot = runtime.moduleSlot(AiModuleSlot.NEED);
            ledger.load(slot);
            playerCells = slot.getInt("playerCells");
            loaded = true;
        }

        void flush(CivitasAiRuntime runtime) {
            if (!loaded || !dirty) {
                return;
            }
            net.minecraft.nbt.CompoundTag tag = ledger.save();
            tag.putInt("playerCells", playerCells);
            runtime.putModuleSlot(AiModuleSlot.NEED, tag);
            dirty = false;
        }
    }
}
