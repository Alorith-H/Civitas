package com.civitas.ai.mc.build;

import com.civitas.ai.build.TargetKeyLockTable;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasWorldModule;
import com.civitas.ai.mc.nav.McNavControl;
import com.civitas.ai.mc.nav.McNavModule;
import com.civitas.entity.CitizenEntity;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Module 5. Construction progress lives in {@link AiModuleSlot#BUILD}. Blocks
 * are placed only after {@code McSettleSession} debits the material. Walking
 * goes through {@link McNavModule#requestMove}. This class does not edit
 * chests and does not call {@code moveTo}.
 *
 * <p>Module 6 should pause an open build by taking the cell through
 * {@code TargetKeyLockTable.tryPlayerTakeover} before a player edits it, and
 * should not debit or place while that player hold exists.</p>
 */
public final class McBuildModule implements CivitasWorldModule {
    private static final Map<ServerLevel, LevelBuild> LEVELS = new IdentityHashMap<>();

    private McBuildModule() {
    }

    public static void install() {
        if (CivitasAiRuntime.isModuleReady(AiModuleSlot.BUILD)) {
            return;
        }
        CivitasAiRuntime.registerModule(new McBuildModule());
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

    public static boolean playerTakeover(ServerLevel level, com.civitas.ai.core.TargetKey cell, String playerId) {
        if (level == null || cell == null || playerId == null || playerId.isBlank()) {
            return false;
        }
        LevelBuild build = LEVELS.computeIfAbsent(level, ignored -> new LevelBuild());
        build.ensureLoaded(CivitasAiRuntime.get(level));
        long now = Math.max(0L, level.getGameTime());
        if (!build.ledger.locks().tryPlayerTakeover(cell, playerId, now)) {
            return false;
        }
        build.dirty = true;
        return true;
    }

    public static int playerHolds(ServerLevel level) {
        LevelBuild build = level == null ? null : LEVELS.get(level);
        return build == null ? 0 : build.ledger.locks().count(TargetKeyLockTable.Kind.PLAYER);
    }

    public static boolean playerLocked(ServerLevel level, int x, int y, int z) {
        LevelBuild build = level == null ? null : LEVELS.get(level);
        if (build == null) {
            return false;
        }
        TargetKey key = new TargetKey(level.dimension().location().toString(), x, y, z);
        TargetKeyLockTable.Hold hold = build.ledger.locks().holder(key);
        return hold != null && hold.kind() == TargetKeyLockTable.Kind.PLAYER;
    }

    /** Drops a player hold once the cell already matches the blueprint. */
    public static void releasePlayerLock(ServerLevel level, int x, int y, int z) {
        LevelBuild build = level == null ? null : LEVELS.get(level);
        if (build == null) {
            return;
        }
        TargetKey key = new TargetKey(level.dimension().location().toString(), x, y, z);
        TargetKeyLockTable.Hold hold = build.ledger.locks().holder(key);
        if (hold != null && hold.kind() == TargetKeyLockTable.Kind.PLAYER && build.ledger.locks().release(key)) {
            build.dirty = true;
        }
    }

    /** Copies one live site's missing material onto the build board. */
    public static void noteSite(ServerLevel level, String siteId, String itemId) {
        if (level == null) {
            return;
        }
        LevelBuild build = LEVELS.computeIfAbsent(level, ignored -> new LevelBuild());
        build.ensureLoaded(CivitasAiRuntime.get(level));
        if (build.ledger.noteSite(siteId, itemId)) {
            build.dirty = true;
        }
    }

    public static McNavControl.Drive requestWalk(
            ServerLevel level,
            CivitasAiRuntime runtime,
            CitizenEntity citizen,
            com.civitas.ai.core.ClaimToken token,
            com.civitas.ai.nav.StandPoint stand) {
        return McNavModule.requestMove(level, runtime, citizen, token, stand);
    }

    public static boolean placeBlock(ServerLevel level, BlockPos pos, BlockState state) {
        if (level == null || pos == null || state == null || !level.hasChunkAt(pos)) {
            return false;
        }
        return level.setBlock(pos, state, 3);
    }

    private static void flush(ServerLevel level) {
        LevelBuild build = LEVELS.remove(level);
        if (build == null || level.getServer() == null) {
            return;
        }
        build.flush(CivitasAiRuntime.get(level));
    }

    @Override
    public String id() {
        return "build";
    }

    @Override
    public int index() {
        return 5;
    }

    @Override
    public String displayName() {
        return "施工协议";
    }

    @Override
    public void tick(ServerLevel level, CivitasAiRuntime runtime) {
        LevelBuild build = LEVELS.computeIfAbsent(level, ignored -> new LevelBuild());
        build.ensureLoaded(runtime);
        if (build.ledger.locks().releaseExpired(Math.max(0L, level.getGameTime()),
                TargetKeyLockTable.PLAYER_LEASE_TICKS) > 0) {
            build.dirty = true;
        }
        build.flush(runtime);
    }

    static final class LevelBuild {
        private final McBuildLedger ledger = new McBuildLedger();
        private boolean loaded;
        private boolean dirty;

        void ensureLoaded(CivitasAiRuntime runtime) {
            if (loaded) {
                return;
            }
            ledger.load(runtime.moduleSlot(AiModuleSlot.BUILD));
            loaded = true;
        }

        void flush(CivitasAiRuntime runtime) {
            if (!loaded || !dirty) {
                return;
            }
            runtime.putModuleSlot(AiModuleSlot.BUILD, ledger.save());
            dirty = false;
        }
    }
}
