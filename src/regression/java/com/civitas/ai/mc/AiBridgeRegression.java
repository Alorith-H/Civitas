package com.civitas.ai.mc;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.VersionedDocument;
import com.civitas.ai.supply.ControlRouter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/** SavedData round-trip, damaged-file fallback, and the LEGACY drive gate. */
public final class AiBridgeRegression {
    private AiBridgeRegression() {
    }

    public static void run() {
        assert "civitas_ai".equals(CivitasAiSavedData.DATA_NAME);
        emptyFile();
        newWorldDefault();
        roundTrip();
        damagedFile();
        reloadDropsDamage();
        driveGate();
        releaseOwnersBeforeSwitch();
        rejectUnknownModule();
        System.out.println("ai bridge regression passed");
    }

    private static void emptyFile() {
        CivitasAiSavedData loaded = CivitasAiSavedData.load(new CompoundTag(), null);
        assert !loaded.recovered();
        assert loaded.defaultMode() == ControlMode.LEGACY;
        assert loaded.towns().isEmpty();
        assert loaded.persistSnapshot().isEmpty();
        for (AiModuleSlot slot : AiModuleSlot.values()) {
            assert loaded.moduleSlot(slot).isEmpty();
        }
        CompoundTag saved = loaded.save(new CompoundTag(), null);
        assert saved.getInt("schema") == CivitasAiSavedData.SCHEMA;
        assert saved.getCompound("slots").contains("nav");
        assert saved.getCompound("slots").contains("settle");
        assert saved.getCompound("slots").contains("supply");
        assert saved.getCompound("slots").contains("build");
        assert saved.getCompound("slots").contains("need");
    }

    private static void newWorldDefault() {
        assert CivitasAiRuntime.initialDefault(false) == ControlMode.NEW;
        assert CivitasAiRuntime.initialDefault(true) == ControlMode.LEGACY;
        UUID townId = UUID.fromString("22222222-3333-4444-5555-666666666666");
        CivitasAiSavedData data = new CivitasAiSavedData(ControlMode.NEW);
        data.recordTownMode(townId, "minecraft:overworld", ControlMode.NEW,
                "civitas", 1L, CivitasAiRuntime.NEW_TOWN_REASON);
        assert data.defaultMode() == ControlMode.NEW && data.hasTown(townId);
        CivitasAiSavedData loaded = CivitasAiSavedData.load(data.save(new CompoundTag(), null), null);
        assert !loaded.recovered();
        assert loaded.defaultMode() == ControlMode.NEW;
        assert loaded.hasTown(townId) && loaded.townMode(townId) == ControlMode.NEW;
        assert "minecraft:overworld".equals(loaded.townDimension(townId));
        // An explicit per-town downgrade survives a new-world default of NEW.
        loaded.recordTownMode(townId, "minecraft:overworld", ControlMode.LEGACY,
                "tester", 2L, "explicit legacy");
        CivitasAiSavedData downgraded = CivitasAiSavedData.load(loaded.save(new CompoundTag(), null), null);
        assert downgraded.defaultMode() == ControlMode.NEW;
        assert downgraded.hasTown(townId) && downgraded.townMode(townId) == ControlMode.LEGACY;
    }

    private static void roundTrip() {
        UUID townId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        ControlRouter router = new ControlRouter();
        router.setTownMode(townId.toString(), ControlMode.NEW, "tester", 4L, "round-trip");
        router.setCitizenMode("citizen-1", ControlMode.SHADOW, "tester", 5L, "watch");
        router.setTargetMode(new TargetKey("minecraft:overworld", 1, 2, 3),
                ControlMode.NEW, "tester", 6L, "lock");

        CivitasAiSavedData data = new CivitasAiSavedData();
        data.replaceControlState(router.exportState());
        data.recordTownMode(townId, "minecraft:overworld", ControlMode.NEW, "tester", 9L, "civitas ai mode");
        assert data.setPersistSnapshot(snapshot("FORMAT|settle-snapshot-v1\nWORLD|1\n"));
        assert !data.setPersistSnapshot("not-a-snapshot");
        assert VersionedDocument.read(data.persistSnapshot()).payload().contains("WORLD|1");
        CompoundTag nav = new CompoundTag();
        nav.putString("anchor", "scaffold");
        data.putModuleSlot(AiModuleSlot.NAV, nav);
        nav.putString("anchor", "changed-after");
        assert "scaffold".equals(data.moduleSlot(AiModuleSlot.NAV).getString("anchor"));
        data.noteSave(9L, "mode");

        CivitasAiSavedData loaded = CivitasAiSavedData.load(data.save(new CompoundTag(), null), null);
        assert !loaded.recovered();
        assert loaded.defaultMode() == ControlMode.LEGACY;
        assert loaded.townMode(townId) == ControlMode.NEW;
        assert "minecraft:overworld".equals(loaded.townDimension(townId));
        assert loaded.routerState().citizens().get("citizen-1") == ControlMode.SHADOW;
        assert loaded.routerState().targets().get("minecraft:overworld@1,2,3") == ControlMode.NEW;
        assert loaded.routerState().audit().size() >= 3;
        assert loaded.persistSnapshotBytes() == loaded.persistSnapshot().getBytes(StandardCharsets.UTF_8).length;
        assert "scaffold".equals(loaded.moduleSlot(AiModuleSlot.NAV).getString("anchor"));
        CompoundTag view = loaded.moduleSlot(AiModuleSlot.NAV);
        view.putString("anchor", "mutated");
        assert "scaffold".equals(loaded.moduleSlot(AiModuleSlot.NAV).getString("anchor"));
        assert loaded.lastSaveTick() == 9L;
        assert "mode".equals(loaded.lastSaveReason());

        CivitasAiSavedData again = CivitasAiSavedData.load(loaded.save(new CompoundTag(), null), null);
        assert again.townMode(townId) == ControlMode.NEW;
        assert "scaffold".equals(again.moduleSlot(AiModuleSlot.NAV).getString("anchor"));
        assert !again.recovered();
    }

    private static void damagedFile() {
        UUID townId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        CompoundTag tag = new CompoundTag();
        tag.putInt("schema", 99);
        tag.putString("defaultMode", "NOPE");
        ListTag towns = new ListTag();
        CompoundTag missingId = new CompoundTag();
        missingId.putString("mode", "NEW");
        towns.add(missingId);
        CompoundTag badMode = new CompoundTag();
        badMode.putUUID("id", townId);
        badMode.putString("mode", "BANANA");
        badMode.putString("dimension", "minecraft:overworld");
        towns.add(badMode);
        tag.put("towns", towns);
        tag.putString("citizens", "nope");
        tag.putByteArray("snapshot", new byte[] {(byte) 0xFF, (byte) 0xFE});
        CompoundTag slots = new CompoundTag();
        slots.putString("nav", "not-a-compound");
        tag.put("slots", slots);

        CivitasAiSavedData loaded = CivitasAiSavedData.load(tag, null);
        assert loaded.recovered();
        assert loaded.defaultMode() == ControlMode.LEGACY;
        assert loaded.hasTown(townId);
        assert loaded.townMode(townId) == ControlMode.LEGACY;
        assert loaded.persistSnapshot().isEmpty();
        assert loaded.moduleSlot(AiModuleSlot.NAV).isEmpty();
        assert loaded.routerState().citizens().isEmpty();

        CompoundTag wrongList = new CompoundTag();
        wrongList.putString("towns", "nope");
        wrongList.putByteArray("snapshot", "hello".getBytes(StandardCharsets.UTF_8));
        CivitasAiSavedData rejected = CivitasAiSavedData.load(wrongList, null);
        assert rejected.recovered();
        assert rejected.towns().isEmpty();
        assert rejected.persistSnapshot().isEmpty();
        assert rejected.defaultMode() == ControlMode.LEGACY;
    }

    private static void reloadDropsDamage() {
        CompoundTag tag = new CompoundTag();
        tag.putString("defaultMode", "LATER");
        tag.putByteArray("snapshot", "not-a-document".getBytes(StandardCharsets.UTF_8));
        CivitasAiSavedData loaded = CivitasAiSavedData.load(tag, null);
        assert loaded.recovered();
        assert loaded.defaultMode() == ControlMode.LEGACY;
        CivitasAiSavedData again = CivitasAiSavedData.load(loaded.save(new CompoundTag(), null), null);
        assert !again.recovered();
        assert again.defaultMode() == ControlMode.LEGACY;
        assert again.persistSnapshot().isEmpty();
    }

    private static void driveGate() {
        UUID townId = UUID.randomUUID();
        CivitasAiSavedData.TownControl legacy = new CivitasAiSavedData.TownControl(
                townId, ControlMode.LEGACY, "minecraft:overworld");
        CivitasAiSavedData.TownControl newer = new CivitasAiSavedData.TownControl(
                townId, ControlMode.NEW, "minecraft:overworld");
        CivitasAiSavedData.TownControl elsewhere = new CivitasAiSavedData.TownControl(
                townId, ControlMode.NEW, "minecraft:the_nether");
        CivitasAiSavedData.TownControl shadow = new CivitasAiSavedData.TownControl(
                townId, ControlMode.SHADOW, "minecraft:overworld");
        assert !CivitasAiRuntime.shouldDrive(ControlMode.LEGACY, "minecraft:overworld", List.of());
        assert !CivitasAiRuntime.shouldDrive(ControlMode.LEGACY, "minecraft:overworld", List.of(legacy));
        assert !CivitasAiRuntime.shouldDrive(ControlMode.LEGACY, "minecraft:overworld", List.of(shadow));
        assert !CivitasAiRuntime.shouldDrive(ControlMode.LEGACY, "minecraft:overworld", List.of(elsewhere));
        assert CivitasAiRuntime.shouldDrive(ControlMode.LEGACY, "minecraft:overworld", List.of(newer));
        assert CivitasAiRuntime.shouldDrive(ControlMode.NEW, "minecraft:the_end", List.of(legacy));
        assert !CivitasAiRuntime.shouldDrive(ControlMode.NEW, "minecraft:overworld", List.of(legacy));
        assert CivitasAiRuntime.shouldDrive(ControlMode.NEW, "minecraft:overworld", List.of(newer));
        assert CivitasAiRuntime.readyModuleCount() == 1;
        assert !CivitasAiRuntime.isModuleReady(AiModuleSlot.NAV);
    }

    private static void releaseOwnersBeforeSwitch() {
        ControlRouter router = new ControlRouter();
        router.owners().acquireCitizen("keep", "task-keep", ControlMode.NEW, 1L, "stay");
        router.owners().acquireCitizen("drop", "task-drop", ControlMode.LEGACY, 1L, "old");
        router.owners().acquireTarget(new TargetKey("minecraft:overworld", 4, 5, 6),
                "task-drop", ControlMode.LEGACY, 1L, "old-target");
        int released = CivitasAiRuntime.releaseForeignOwners(router, ControlMode.NEW);
        assert released == 2;
        assert router.owners().holderOfCitizen("keep") != null;
        assert router.owners().holderOfCitizen("drop") == null;
        assert router.owners().holderOfTarget(new TargetKey("minecraft:overworld", 4, 5, 6)) == null;
        router.setTownMode("town-1", ControlMode.NEW, "tester", 2L, "switch");
        assert router.townMode("town-1") == ControlMode.NEW;
    }

    private static void rejectUnknownModule() {
        boolean rejected = false;
        try {
            CivitasAiRuntime.registerModule(new CivitasWorldModule() {
                @Override
                public String id() {
                    return "bridge";
                }

                @Override
                public int index() {
                    return 1;
                }

                @Override
                public String displayName() {
                    return "bridge";
                }

                @Override
                public void tick(net.minecraft.server.level.ServerLevel level, CivitasAiRuntime runtime) {
                }
            });
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        assert rejected;
        assert CivitasAiRuntime.readyModuleCount() == 1;
    }

    private static String snapshot(String payload) {
        return VersionedDocument.ofCurrent(payload).write();
    }
}
