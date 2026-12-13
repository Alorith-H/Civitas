package com.civitas.ai.mc.need;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.build.McBuildLedger;
import com.civitas.ai.mc.nav.McNavControl;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.need.ActivityFrame;
import com.civitas.ai.need.NeedEvaluator;
import com.civitas.ai.need.NeedKind;
import com.civitas.ai.need.NeedSignals;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;

/** Need bridge: interrupts, eating, player cell takeover, and the NEED slot. */
public final class McNeedRegression {
    private McNeedRegression() {
    }

    public static void run() {
        registration();
        legacyDoesNothing();
        interruptThenRestore();
        eatUsesSettlement();
        playerTakeoverYieldsTheCell();
        signalsAndSlot();
        assert McNeedModule.requestWalk(null, null, null, null, null)
                == McNavControl.Drive.SKIPPED_LEGACY;
        assert !mentionsMoveTo(McNeedModule.class);
        assert !mentionsMoveTo(McNeedLedger.class);
        System.out.println("need bridge regression passed");
    }

    private static void registration() {
        int before = CivitasAiRuntime.readyModuleCount();
        McNeedModule.install();
        McNeedModule.install();
        assert CivitasAiRuntime.isModuleReady(AiModuleSlot.NEED);
        assert CivitasAiRuntime.readyModuleCount() == before + 1;
        assert CivitasAiRuntime.readyModuleCount() == 6;
        assert CivitasAiRuntime.isModuleReady(AiModuleSlot.NAV);
        assert CivitasAiRuntime.isModuleReady(AiModuleSlot.SETTLE);
        assert CivitasAiRuntime.isModuleReady(AiModuleSlot.SUPPLY);
        assert CivitasAiRuntime.isModuleReady(AiModuleSlot.BUILD);
        boolean found = false;
        for (var module : CivitasAiRuntime.modules()) {
            if ("need".equals(module.id()) && module.index() == 6) {
                found = true;
            }
        }
        assert found;
    }

    private static void legacyDoesNothing() {
        McNeedLedger ledger = new McNeedLedger();
        McSettleSession session = food(1);
        int hunger = ledger.eat(session, false, true, token(), 4, "minecraft:bread");
        assert hunger == 4;
        assert session.service().backpack("citizen").quantity("minecraft:bread") == 1;
        assert !ledger.interrupt(false, true, "haul-1", cell(), Map.of("minecraft:bread", 1), NeedKind.EAT);
        assert ledger.stack().isEmpty();
    }

    private static void interruptThenRestore() {
        McNeedLedger ledger = new McNeedLedger();
        assert ledger.interrupt(true, true, "haul-1", cell(), Map.of("minecraft:cobblestone", 2), NeedKind.EAT);
        assert ledger.stack().depth() == 2;
        assert ledger.stack().peek().orElseThrow().need() == NeedKind.EAT;
        assert ledger.carried("minecraft:cobblestone") == 2;
        ActivityFrame work = ledger.stack().frames().get(0);
        assert work.need() == NeedKind.WORK;
        assert work.retainedMaterials().get("minecraft:cobblestone") == 2;
        assert ledger.restore(NeedKind.EAT);
        assert ledger.stack().depth() == 1;
        assert ledger.stack().peek().orElseThrow().need() == NeedKind.WORK;
        assert ledger.stack().peek().orElseThrow().retainedMaterials().get("minecraft:cobblestone") == 2;
        assert ledger.carried("minecraft:cobblestone") == 2;
    }

    private static void eatUsesSettlement() {
        McSettleSession session = food(1);
        McNeedLedger ledger = new McNeedLedger();
        assert new NeedEvaluator().evaluate(NeedSignals.hungry(4)).need() == NeedKind.EAT;
        int after = ledger.eat(session, true, true, token(), 4, "minecraft:bread");
        assert after == 10;
        assert session.service().backpack("citizen").quantity("minecraft:bread") == 0;
        int still = ledger.eat(session, true, true, token(), after, "minecraft:bread");
        assert still == 10;
        assert session.service().backpack("citizen").quantity("minecraft:bread") == 0;
    }

    private static void playerTakeoverYieldsTheCell() {
        McSettleSession session = new McSettleSession();
        session.bindBackpack("citizen", 27, Map.of("minecraft:cobblestone", 1));
        session.lease(token());
        McBuildLedger build = new McBuildLedger();
        McNeedLedger need = new McNeedLedger();
        TargetKey cell = cell();
        assert need.playerTakeover(build.locks(), cell, "player-1");
        assert build.locks().holder(cell).kind() == com.civitas.ai.build.TargetKeyLockTable.Kind.PLAYER;
        assert build.place(session, true, true, true, token(), "worker-a", "op-yield",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.LOCKED;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 1;
        assert build.blockAt(cell).equals("minecraft:air");
        build.locks().releaseAll("player:player-1");
        assert build.place(session, true, true, true, token(), "worker-a", "op-after",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.PLACED;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 0;
        assert build.place(session, true, true, true, token(), "worker-a", "op-after",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.REPLAYED;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 0;
    }

    private static void signalsAndSlot() {
        assert McNeedWorld.night(18000L);
        assert !McNeedWorld.night(1000L);
        assert McNeedWorld.exposed(true, false);
        assert new NeedEvaluator().evaluate(McNeedWorld.sample(18000L, true, false, 18, 10, false))
                .need() == NeedKind.SHELTER;
        McNeedLedger ledger = new McNeedLedger();
        assert ledger.interrupt(true, true, "haul-1", cell(), Map.of("minecraft:cobblestone", 2), NeedKind.SLEEP);
        CivitasAiSavedData data = new CivitasAiSavedData();
        data.putModuleSlot(AiModuleSlot.NEED, ledger.save());
        CivitasAiSavedData loaded = CivitasAiSavedData.load(data.save(new CompoundTag(), null), null);
        assert loaded.moduleSlot(AiModuleSlot.NAV).isEmpty();
        assert loaded.moduleSlot(AiModuleSlot.SETTLE).isEmpty();
        assert loaded.moduleSlot(AiModuleSlot.SUPPLY).isEmpty();
        assert loaded.moduleSlot(AiModuleSlot.BUILD).isEmpty();
        assert loaded.persistSnapshot().isEmpty();
        McNeedLedger restored = new McNeedLedger();
        restored.load(loaded.moduleSlot(AiModuleSlot.NEED));
        assert restored.stack().depth() == 2;
        assert restored.stack().peek().orElseThrow().need() == NeedKind.SLEEP;
        assert restored.carried("minecraft:cobblestone") == 2;
        assert restored.stack().frames().get(0).retainedMaterials().get("minecraft:cobblestone") == 2;
        assert Set.of(NeedKind.WORK, NeedKind.SLEEP).contains(restored.stack().frames().get(0).need());
    }

    private static McSettleSession food(int bread) {
        McSettleSession session = new McSettleSession();
        session.bindBackpack("citizen", 27, bread == 0 ? Map.of() : Map.of("minecraft:bread", bread));
        session.lease(token());
        return session;
    }

    private static ClaimToken token() {
        return new ClaimToken("need-task", "citizen", 1L, 0L, 500L, ControlMode.NEW);
    }

    private static TargetKey cell() {
        return new TargetKey("minecraft:overworld", 4, 1, 4);
    }

    private static boolean mentionsMoveTo(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().toLowerCase(java.util.Locale.ROOT).contains("moveto")) {
                return true;
            }
        }
        return false;
    }
}
