package com.civitas.ai.mc.settle;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasWorldModule;
import com.civitas.ai.mc.nav.McNavModule;
import com.civitas.ai.settle.WorldTransactionService;
import com.civitas.entity.CitizenEntity;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;

/**
 * Module 3. Settlement state lives in {@link AiModuleSlot#SETTLE} and the
 * {@code PersistStore} snapshot. It never writes the nav slot and never calls
 * {@code moveTo}.
 *
 * <p>Module 4 should submit hauls through {@link McSettleSession} intents
 * ({@code Reserve}, {@code Transfer}, {@code Deposit}) after
 * {@link CivitasAiRuntime#isNewAiEnabled(UUID)} and {@link CivitasAiRuntime#owners()}
 * succeed. Supply must not extract a container itself.</p>
 */
public final class McSettleModule implements CivitasWorldModule {
    private static final Map<ServerLevel, LevelSettle> LEVELS = new IdentityHashMap<>();

    private McSettleModule() {
    }

    public static void install() {
        if (CivitasAiRuntime.isModuleReady(AiModuleSlot.SETTLE)) {
            return;
        }
        CivitasAiRuntime.registerModule(new McSettleModule());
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

    public static int openObligations(ServerLevel level) {
        LevelSettle settle = LEVELS.get(level);
        if (settle == null) {
            return 0;
        }
        return settle.service().depositObligations().size();
    }

    public static McSettleSession session(ServerLevel level) {
        return LEVELS.computeIfAbsent(level, ignored -> new LevelSettle()).session;
    }

    private static void flush(ServerLevel level) {
        LevelSettle settle = LEVELS.remove(level);
        if (settle == null || level.getServer() == null) {
            return;
        }
        settle.flush(CivitasAiRuntime.get(level));
    }

    @Override
    public String id() {
        return "settle";
    }

    @Override
    public int index() {
        return 3;
    }

    @Override
    public String displayName() {
        return "容器与事务落盘";
    }

    @Override
    public void tick(ServerLevel level, CivitasAiRuntime runtime) {
        LevelSettle settle = LEVELS.computeIfAbsent(level, ignored -> new LevelSettle());
        settle.ensureLoaded(runtime);
        List<String> refunds = new ArrayList<>(McNavModule.drainPendingRefunds(level));
        refunds.addAll(settle.held);
        settle.held.clear();
        if (!refunds.isEmpty()) {
            deliver(level, runtime, settle, refunds);
            settle.dirty = true;
        }
        settle.flush(runtime);
    }

    private static void deliver(ServerLevel level, CivitasAiRuntime runtime, LevelSettle settle,
                               List<String> refunds) {
        CitizenEntity target = null;
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class),
                entity -> true)) {
            UUID townId = citizen.townId();
            if (townId == null || !runtime.isNewAiEnabled(townId)) {
                continue;
            }
            if (!McSettleGate.ownerFree(runtime.owners(), citizen.getStringUUID(),
                    "settle:" + citizen.getStringUUID(), ControlMode.NEW)) {
                continue;
            }
            target = citizen;
            break;
        }
        Container backpack = target == null ? null : target.inventory();
        int room = McSettleWorld.freeSlots(backpack);
        McSettleFlow.Placement placement = McSettleFlow.placeRefunds(room, refunds);
        BlockPos pos = target == null ? null : target.blockPosition();
        for (String item : placement.stored()) {
            int kept = backpack == null ? 0 : McSettleWorld.insert(backpack, item, 1);
            if (kept != 1) {
                settle.held.add(item);
            }
        }
        for (String item : placement.dropped()) {
            String dropId = McSettleWorld.spawnDrop(level, pos, item, 1);
            if (dropId.isEmpty()) {
                settle.held.add(item);
            } else {
                settle.dropIds.add(dropId);
            }
        }
    }

    static final class LevelSettle {
        private final McSettleSession session = new McSettleSession();
        private final List<String> held = new ArrayList<>();
        private final List<String> dropIds = new ArrayList<>();
        private boolean loaded;
        private boolean dirty;

        void ensureLoaded(CivitasAiRuntime runtime) {
            if (loaded) {
                return;
            }
            String snapshot = runtime.persistSnapshot();
            if (snapshot != null && !snapshot.isEmpty()) {
                try {
                    session.restore(snapshot);
                } catch (RuntimeException ignored) {
                    // A damaged snapshot leaves the fresh service in place.
                }
            }
            CompoundTag slot = runtime.moduleSlot(AiModuleSlot.SETTLE);
            ListTag heldTag = slot.getList("held", Tag.TAG_STRING);
            for (int i = 0; i < heldTag.size(); i++) {
                held.add(heldTag.getString(i));
            }
            ListTag drops = slot.getList("drops", Tag.TAG_STRING);
            for (int i = 0; i < drops.size(); i++) {
                dropIds.add(drops.getString(i));
            }
            loaded = true;
        }

        void flush(CivitasAiRuntime runtime) {
            if (!loaded || !dirty) {
                return;
            }
            String snapshot = session.snapshot();
            if (!runtime.setPersistSnapshot(snapshot)) {
                return;
            }
            CompoundTag slot = new CompoundTag();
            ListTag heldTag = new ListTag();
            for (String item : held) {
                heldTag.add(StringTag.valueOf(item));
            }
            slot.put("held", heldTag);
            ListTag drops = new ListTag();
            for (String dropId : dropIds) {
                drops.add(StringTag.valueOf(dropId));
            }
            slot.put("drops", drops);
            slot.putInt("obligations", session.service().depositObligations().size());
            runtime.putModuleSlot(AiModuleSlot.SETTLE, slot);
            dirty = false;
        }

        WorldTransactionService service() {
            return session.service();
        }
    }
}
