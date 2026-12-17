package com.civitas.ai.mc;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.VersionedDocument;
import com.civitas.ai.supply.ControlRouter;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/** NEW-only SavedData round-trip, damage normalization, and command-surface checks. */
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
        newOnlyCommandAndStorage();
        rejectUnknownModule();
        System.out.println("ai bridge regression passed");
    }

    private static void emptyFile() {
        CivitasAiSavedData loaded = CivitasAiSavedData.load(new CompoundTag(), null);
        assert !loaded.recovered();
        assert loaded.defaultMode() == ControlMode.NEW;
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
        assert CivitasAiRuntime.initialDefault(true) == ControlMode.NEW;
        CivitasAiSavedData retiredDefault = new CivitasAiSavedData(ControlMode.LEGACY);
        assert retiredDefault.defaultMode() == ControlMode.NEW && retiredDefault.recovered();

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

        boolean rejected = false;
        try {
            loaded.recordTownMode(townId, "minecraft:overworld", ControlMode.LEGACY,
                    "tester", 2L, "retired legacy downgrade");
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        assert rejected;
        assert loaded.townMode(townId) == ControlMode.NEW;
        CivitasAiSavedData after = CivitasAiSavedData.load(loaded.save(new CompoundTag(), null), null);
        assert after.defaultMode() == ControlMode.NEW && after.townMode(townId) == ControlMode.NEW;
    }

    private static void roundTrip() {
        UUID townId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        ControlRouter router = new ControlRouter();
        router.setTownMode(townId.toString(), ControlMode.NEW, "tester", 4L, "round-trip");
        router.setCitizenMode("citizen-1", ControlMode.SHADOW, "tester", 5L, "retired shadow");
        router.setTargetMode(new TargetKey("minecraft:overworld", 1, 2, 3),
                ControlMode.NEW, "tester", 6L, "lock");

        CivitasAiSavedData data = new CivitasAiSavedData();
        data.replaceControlState(router.exportState());
        assert data.defaultMode() == ControlMode.NEW;
        assert data.routerState().defaultMode() == ControlMode.NEW;
        assert data.routerState().citizens().get("citizen-1") == ControlMode.NEW;
        assert data.recovered();

        data.recordTownMode(townId, "minecraft:overworld", ControlMode.NEW, "tester", 9L, "new town");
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
        assert loaded.defaultMode() == ControlMode.NEW;
        assert loaded.townMode(townId) == ControlMode.NEW;
        assert "minecraft:overworld".equals(loaded.townDimension(townId));
        assert loaded.routerState().defaultMode() == ControlMode.NEW;
        assert loaded.routerState().towns().get(townId.toString()) == ControlMode.NEW;
        assert loaded.routerState().citizens().get("citizen-1") == ControlMode.NEW;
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
        assert again.routerState().defaultMode() == ControlMode.NEW;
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
        assert loaded.defaultMode() == ControlMode.NEW;
        assert loaded.hasTown(townId);
        assert loaded.townMode(townId) == ControlMode.NEW;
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
        assert rejected.defaultMode() == ControlMode.NEW;
    }

    private static void reloadDropsDamage() {
        CompoundTag tag = new CompoundTag();
        tag.putString("defaultMode", "LATER");
        tag.putByteArray("snapshot", "not-a-document".getBytes(StandardCharsets.UTF_8));
        CivitasAiSavedData loaded = CivitasAiSavedData.load(tag, null);
        assert loaded.recovered();
        assert loaded.defaultMode() == ControlMode.NEW;
        CivitasAiSavedData again = CivitasAiSavedData.load(loaded.save(new CompoundTag(), null), null);
        assert !again.recovered();
        assert again.defaultMode() == ControlMode.NEW;
        assert again.persistSnapshot().isEmpty();
    }

    private static void newOnlyCommandAndStorage() {
        var names = CivitasAiCommands.branch().build().getChildren().stream()
                .map(node -> node.getName()).toList();
        assert names.contains("status") && names.contains("diag");
        assert !names.contains("mode") && names.size() == 2;

        UUID townId = UUID.fromString("33333333-4444-5555-6666-777777777777");
        CompoundTag legacy = new CompoundTag();
        legacy.putString("defaultMode", "LEGACY");
        ListTag towns = new ListTag();
        CompoundTag town = new CompoundTag();
        town.putUUID("id", townId);
        town.putString("mode", "SHADOW");
        town.putString("dimension", "minecraft:overworld");
        towns.add(town);
        legacy.put("towns", towns);
        CivitasAiSavedData loaded = CivitasAiSavedData.load(legacy, null);
        assert loaded.recovered();
        assert loaded.defaultMode() == ControlMode.NEW;
        assert loaded.townMode(townId) == ControlMode.NEW;
        assert loaded.routerState().defaultMode() == ControlMode.NEW;
        assert loaded.routerState().towns().get(townId.toString()) == ControlMode.NEW;
        CivitasAiSavedData rewritten = CivitasAiSavedData.load(loaded.save(new CompoundTag(), null), null);
        assert !rewritten.recovered();
        assert rewritten.defaultMode() == ControlMode.NEW && rewritten.townMode(townId) == ControlMode.NEW;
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
