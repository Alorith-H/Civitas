package com.civitas.ai.mc.build;

import com.civitas.ai.build.ConstructionJob;
import com.civitas.ai.build.TargetKeyLockTable;
import com.civitas.ai.build.WorkPackageScheduler;
import com.civitas.ai.core.BlockOperation;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.SchemaVersion;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.nav.McNavAccess;
import com.civitas.ai.mc.nav.McNavControl;
import com.civitas.ai.nav.AccessRegistry;
import com.civitas.ai.nav.BuildTargetRegistry;
import com.civitas.ai.nav.TemporaryAccess;
import com.civitas.ai.supply.SupplyTaskType;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;

/** Construction bridge: locks, debit-before-place, and the BUILD slot. */
public final class McBuildRegression {
    private McBuildRegression() {
    }

    public static void run() {
        registration();
        phasesAndStations();
        legacyDoesNotPlace();
        debitThenPlace();
        alreadyCorrectSkipsDebit();
        missingMaterialDoesNotPlace();
        workersCannotShareACell();
        accessDoesNotCoverBlueprint();
        buildSlotRoundTrip();
        assert McBuildModule.requestWalk(null, null, null, null, null)
                == McNavControl.Drive.SKIPPED_LEGACY;
        assert !mentionsMoveTo(McBuildModule.class);
        assert !mentionsMoveTo(McBuildLedger.class);
        System.out.println("build bridge regression passed");
    }

    private static void registration() {
        int before = CivitasAiRuntime.readyModuleCount();
        McBuildModule.install();
        McBuildModule.install();
        assert CivitasAiRuntime.isModuleReady(AiModuleSlot.BUILD);
        assert CivitasAiRuntime.readyModuleCount() == before + 1;
        boolean found = false;
        for (var module : CivitasAiRuntime.modules()) {
            if ("build".equals(module.id()) && module.index() == 5) {
                found = true;
            }
        }
        assert found;
    }

    private static void phasesAndStations() {
        assert McBuildPhases.STATION_KINDS.size() == 57;
        assert McBuildPhases.STATION_KINDS.stream().distinct().count() == McBuildPhases.STATION_KINDS.size();
        assert McBuildPhases.ORDER.equals(List.of("foundation", "structure", "roof", "interior"));
        assert McBuildPhases.withPrepare().equals(
                List.of("prepare", "foundation", "structure", "roof", "interior"));
        for (String kind : McBuildPhases.STATION_KINDS) {
            String id = "civitas:" + kind + "_station";
            assert McBuildPhases.isStation(id);
            assert McBuildPhases.phaseOf(id, 0, 6).equals("interior");
            assert McBuildPhases.phaseOf(id, 5, 6).equals("interior");
            assert McBuildPhases.withFacing(id, "east").equals(id + "[facing=east]");
        }
        assert McBuildPhases.phaseOf("minecraft:cobblestone", 0, 6).equals("foundation");
        assert McBuildPhases.phaseOf("minecraft:oak_planks", 2, 6).equals("structure");
        assert McBuildPhases.phaseOf("minecraft:oak_stairs", 5, 6).equals("roof");
        assert !McBuildPhases.isStation("minecraft:oak_planks");
    }

    private static void legacyDoesNotPlace() {
        var session = stocked(1);
        McBuildLedger ledger = new McBuildLedger();
        TargetKey cell = cell(1, 0, 1);
        assert ledger.place(session, false, true, true, token(), "worker-a", "op-legacy",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.SKIPPED_LEGACY;
        assert ledger.blockAt(cell).equals("minecraft:air");
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 1;
    }

    private static void debitThenPlace() {
        var session = stocked(1);
        McBuildLedger ledger = new McBuildLedger();
        TargetKey cell = cell(2, 0, 2);
        assert ledger.place(session, true, true, true, token(), "worker-a", "op-place",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.PLACED;
        assert ledger.blockAt(cell).equals("minecraft:cobblestone");
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 0;
        assert ledger.place(session, true, true, true, token(), "worker-a", "op-place",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.REPLAYED;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 0;

        ConstructionJob job = new ConstructionJob("job-1", "town-1", "house", "minecraft:overworld",
                "v1", SchemaVersion.CURRENT, McBuildPhases.ORDER);
        job.addPlace("foundation", cell(0, 0, 0), "minecraft:cobblestone",
                "minecraft:cobblestone", 1, false);
        job.addPlace("foundation", cell(1, 0, 0), "minecraft:cobblestone",
                "minecraft:cobblestone", 1, false);
        var packages = new WorkPackageScheduler(1).cut(job);
        assert packages.size() == 2;
        assert !packages.get(0).packageId().equals(packages.get(1).packageId());
        TargetKey first = packages.get(0).operations().get(0).targetKey();
        TargetKey second = packages.get(1).operations().get(0).targetKey();
        assert !first.equals(second);
        assert packages.get(0).operations().get(0).type() == BlockOperation.Type.PLACE;
    }

    private static void alreadyCorrectSkipsDebit() {
        var session = stocked(2);
        McBuildLedger ledger = new McBuildLedger();
        TargetKey cell = cell(3, 1, 3);
        assert ledger.place(session, true, true, true, token(), "worker-a", "op-first",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.PLACED;
        assert ledger.place(session, true, true, true, token(), "worker-b", "op-second",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.ALREADY_CORRECT;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 1;
    }

    private static void missingMaterialDoesNotPlace() {
        var session = stocked(0);
        McBuildLedger ledger = new McBuildLedger();
        TargetKey cell = cell(4, 0, 4);
        assert ledger.place(session, true, true, false, token(), "worker-a", "op-unloaded",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.UNLOADED;
        assert ledger.place(session, true, true, true, token(), "worker-a", "op-missing",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.MISSING_MATERIAL;
        assert ledger.blockAt(cell).equals("minecraft:air");
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 0;
        assert ledger.supplyBoard().size() == 1;
        assert ledger.supplyBoard().openTasks().get(0).type() == SupplyTaskType.FETCH_MATERIAL;
    }

    private static void workersCannotShareACell() {
        var session = stocked(1);
        McBuildLedger ledger = new McBuildLedger();
        TargetKey cell = cell(5, 0, 5);
        assert ledger.locks().tryAcquireAll(List.of(cell), "worker-a", TargetKeyLockTable.Kind.BUILD, 0L);
        assert ledger.place(session, true, true, true, token(), "worker-b", "op-b",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.LOCKED;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 1;
        assert ledger.blockAt(cell).equals("minecraft:air");
        assert ledger.place(session, true, true, true, token(), "worker-a", "op-a",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.PLACED;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 0;
        assert ledger.locks().holder(cell).ownerId().equals("worker-a");
    }

    private static void accessDoesNotCoverBlueprint() {
        AccessRegistry registry = new AccessRegistry();
        var wood = McNavAccess.plan(registry, "house", "minecraft:overworld", 4,
                Map.of("minecraft:oak_planks", 8, "minecraft:oak_stairs", 6));
        assert wood.decision() == com.civitas.ai.nav.AccessPlanner.Decision.REJECTED;
        BuildTargetRegistry targets = new BuildTargetRegistry();
        TargetKey blueprint = cell(6, 2, 6);
        targets.activate(blueprint, "job-1");
        McBuildLedger ledger = new McBuildLedger();
        assert !ledger.accessMayCover(targets, "minecraft:overworld", blueprint,
                TemporaryAccess.Material.SCAFFOLD);
        assert !ledger.accessMayCover(targets, "minecraft:overworld", blueprint,
                TemporaryAccess.Material.OAK_PLANKS);
        TargetKey beside = cell(7, 2, 6);
        assert ledger.accessMayCover(targets, "minecraft:overworld", beside,
                TemporaryAccess.Material.SCAFFOLD);
        assert ledger.accessMayCover(targets, "minecraft:overworld", beside,
                TemporaryAccess.Material.LADDER);
        assert ledger.accessMayCover(targets, "minecraft:overworld", beside,
                TemporaryAccess.Material.DIRT);
    }

    private static void buildSlotRoundTrip() {
        var session = stocked(1);
        McBuildLedger ledger = new McBuildLedger();
        TargetKey cell = cell(8, 0, 8);
        assert ledger.place(session, true, true, true, token(), "worker-a", "op-saved",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.PLACED;
        CivitasAiSavedData data = new CivitasAiSavedData();
        data.putModuleSlot(AiModuleSlot.BUILD, ledger.save());
        CivitasAiSavedData loaded = CivitasAiSavedData.load(data.save(new CompoundTag(), null), null);
        assert loaded.moduleSlot(AiModuleSlot.NAV).isEmpty();
        assert loaded.moduleSlot(AiModuleSlot.SETTLE).isEmpty();
        assert loaded.moduleSlot(AiModuleSlot.SUPPLY).isEmpty();
        assert loaded.persistSnapshot().isEmpty();
        McBuildLedger restored = new McBuildLedger();
        restored.load(loaded.moduleSlot(AiModuleSlot.BUILD));
        assert restored.blockAt(cell).equals("minecraft:cobblestone");
        int left = session.service().backpack("citizen").quantity("minecraft:cobblestone");
        assert restored.place(session, true, true, true, token(), "worker-a", "op-saved",
                cell, "minecraft:cobblestone", "minecraft:cobblestone")
                == McBuildLedger.Outcome.REPLAYED;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == left;
    }

    private static com.civitas.ai.mc.settle.McSettleSession stocked(int cobble) {
        var session = new com.civitas.ai.mc.settle.McSettleSession();
        session.bindBackpack("citizen", 27, cobble == 0
                ? Map.of() : Map.of("minecraft:cobblestone", cobble));
        session.lease(token());
        return session;
    }

    private static ClaimToken token() {
        return new ClaimToken("build-task", "citizen", 1L, 0L, 500L, ControlMode.NEW);
    }

    private static TargetKey cell(int x, int y, int z) {
        return new TargetKey("minecraft:overworld", x, y, z);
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
