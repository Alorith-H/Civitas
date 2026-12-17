package com.civitas.ai.mc.nav;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.nav.AccessRegistry;
import com.civitas.ai.nav.ArrivalEvaluator;
import com.civitas.ai.nav.BuildTargetRegistry;
import com.civitas.ai.nav.ControlArbiter;
import com.civitas.ai.nav.FailureCooldown;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.NavVec;
import com.civitas.ai.nav.SpatialReservationManager;
import com.civitas.ai.nav.StandPoint;
import com.civitas.ai.nav.StandSelector;
import com.civitas.ai.nav.TemporaryAccess;
import com.civitas.ai.supply.OwnerRegistry;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Blocks;

/** Real-world nav gate, corridor materials, and NAV-slot reload. */
public final class McNavRegression {
    private McNavRegression() {
    }

    public static void run() {
        registration();
        newOnlyOwnershipGate();
        passage();
        materialsAndDismantle();
        navSlotRoundTrip();
        noDualControl();
        System.out.println("nav bridge regression passed");
    }

    private static void registration() {
        int before = CivitasAiRuntime.readyModuleCount();
        McNavModule.install();
        McNavModule.install();
        assert CivitasAiRuntime.isModuleReady(AiModuleSlot.NAV);
        assert CivitasAiRuntime.readyModuleCount() == before + 1;
        assert CivitasAiRuntime.modules().get(0).id().equals("nav");
        assert CivitasAiRuntime.modules().get(0).index() == 2;
    }

    private static void newOnlyOwnershipGate() {
        UUID town = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000002");
        CivitasAiSavedData data = new CivitasAiSavedData();
        assert data.defaultMode() == ControlMode.NEW;
        assert data.townMode(town) == ControlMode.NEW;
        boolean rejected = false;
        try {
            data.recordTownMode(town, "minecraft:overworld", ControlMode.LEGACY, "tester", 1L, "retired mode");
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        assert rejected;
        assert data.townMode(town) == ControlMode.NEW;
        assert McNavControl.decide(false, true, true, true, true) == McNavControl.Drive.SKIPPED_LEGACY;
        OwnerRegistry owners = new OwnerRegistry();
        assert !McNavControl.tryOwn(owners, "citizen", "task", ControlMode.LEGACY, 1L);
        assert owners.holders().isEmpty();
    }

    private static void passage() {
        assert McNavPassage.classify(Blocks.SCAFFOLDING.defaultBlockState()) == McNavPassage.Kind.CLIMB;
        assert McNavPassage.classify(Blocks.LADDER.defaultBlockState()) == McNavPassage.Kind.CLIMB;
        assert McNavPassage.classify(Blocks.OAK_DOOR.defaultBlockState()) == McNavPassage.Kind.DOOR;
        assert McNavPassage.classify(Blocks.WATER.defaultBlockState()) == McNavPassage.Kind.FLUID;
        assert McNavPassage.classify(Blocks.DIRT.defaultBlockState()) == McNavPassage.Kind.SOLID;
        assert McNavPassage.classify(Blocks.COBBLESTONE.defaultBlockState()) == McNavPassage.Kind.SOLID;
        assert McNavPassage.forbiddenWood(Blocks.OAK_PLANKS.defaultBlockState());
        assert McNavPassage.forbiddenWood(Blocks.OAK_STAIRS.defaultBlockState());
        assert McNavPassage.forbiddenWood(Blocks.OAK_SLAB.defaultBlockState());
        assert McNavPassage.forbiddenWood(Blocks.SPRUCE_STAIRS.defaultBlockState());
        assert !McNavPassage.forbiddenWood(Blocks.SCAFFOLDING.defaultBlockState());
        assert !McNavPassage.forbiddenWood(Blocks.LADDER.defaultBlockState());
        assert !McNavPassage.forbiddenWood(Blocks.DIRT.defaultBlockState());
        assert McNavPassage.canStand(true, Blocks.DIRT.defaultBlockState(),
                Blocks.AIR.defaultBlockState(), Blocks.AIR.defaultBlockState());
        assert McNavPassage.canStand(true, Blocks.DIRT.defaultBlockState(),
                Blocks.LADDER.defaultBlockState(), Blocks.AIR.defaultBlockState());
        assert !McNavPassage.canStand(false, Blocks.DIRT.defaultBlockState(),
                Blocks.AIR.defaultBlockState(), Blocks.AIR.defaultBlockState());
        assert !McNavPassage.canStand(true, Blocks.DIRT.defaultBlockState(),
                Blocks.WATER.defaultBlockState(), Blocks.AIR.defaultBlockState());
        assert !McNavPassage.canStand(true, Blocks.DIRT.defaultBlockState(),
                Blocks.AIR.defaultBlockState(), Blocks.COBBLESTONE.defaultBlockState());
        assert !McNavPassage.canStand(true, Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(), Blocks.AIR.defaultBlockState());
    }

    private static void materialsAndDismantle() {
        AccessRegistry registry = new AccessRegistry();
        var wood = McNavAccess.plan(registry, "hall", "minecraft:overworld", 4,
                Map.of("minecraft:oak_stairs", 6, "minecraft:oak_planks", 8, "minecraft:oak_slab", 4));
        assert wood.decision() == com.civitas.ai.nav.AccessPlanner.Decision.REJECTED;
        assert wood.material() == null;

        var scaffold = McNavAccess.plan(registry, "hall", "minecraft:overworld", 4,
                Map.of("minecraft:scaffolding", 3, "minecraft:oak_stairs", 6));
        assert scaffold.decision() == com.civitas.ai.nav.AccessPlanner.Decision.BUILD_NEW;
        assert scaffold.material() == TemporaryAccess.Material.SCAFFOLD;

        boolean rejected = false;
        try {
            TemporaryAccess.plan("bad", "hall", "minecraft:overworld",
                    TemporaryAccess.Material.OAK_PLANKS, 1L, 1L,
                    List.of(new TemporaryAccess.Cell(new GridPos(0, 1, 0), "minecraft:oak_planks")));
        } catch (TemporaryAccess.StateException expected) {
            rejected = true;
        }
        assert rejected;

        TemporaryAccess shared = corridor();
        shared.startBuilding();
        shared.markAvailable();
        shared.addReference("task-a");
        registry.register(shared);
        var reused = McNavAccess.plan(registry, "hall", "minecraft:overworld", 4,
                Map.of("minecraft:ladder", 4));
        assert reused.decision() == com.civitas.ai.nav.AccessPlanner.Decision.USE_EXISTING;
        assert reused.existing() == shared;

        TemporaryAccess teardown = corridor();
        teardown.startBuilding();
        teardown.markAvailable();
        teardown.addReference("task-b");
        teardown.releaseReference("task-b");
        teardown.requestDrain();
        teardown.requestClear();
        assert McNavAccess.dismantleAll(teardown, cell -> true).isEmpty();
        assert teardown.state() == TemporaryAccess.State.DISMANTLING;

        TemporaryAccess open = corridor();
        open.startBuilding();
        open.markAvailable();
        open.requestDrain();
        open.requestClear();
        List<String> refunds = McNavAccess.dismantleAll(open, cell -> false);
        assert refunds.size() == 2;
        assert refunds.get(0).equals("minecraft:scaffolding");
        assert open.removedCells().get(0).y() == 4;
        assert open.removedCells().get(1).y() == 1;
        assert open.state() == TemporaryAccess.State.REMOVED;

        BuildTargetRegistry targets = new BuildTargetRegistry();
        GridPos blueprint = new GridPos(1, 2, 3);
        targets.activate(new TargetKey("minecraft:overworld", 1, 2, 3), "build-task");
        assert !McNavAccess.allowPlace(targets, "minecraft:overworld", blueprint,
                "nav-task", TemporaryAccess.Material.SCAFFOLD);
        assert !McNavAccess.allowPlace(targets, "minecraft:overworld", new GridPos(8, 1, 8),
                "nav-task", TemporaryAccess.Material.OAK_PLANKS);
        StandPoint blocked = new StandPoint("minecraft:overworld", blueprint);
        StandSelector selector = new StandSelector(targets, new SpatialReservationManager());
        StandSelector.Result selected = selector.select(new StandSelector.Context(
                null, false, false,
                List.of(new StandSelector.Candidate(blocked, true, true, true, true, false)),
                new ArrivalEvaluator.InteractionTarget(
                        new TargetKey("minecraft:overworld", 2, 2, 3), false),
                "nav-task", true, 0L, 20L));
        assert !selected.selected();
        assert selected.status() == StandSelector.Status.NO_STAND;
    }

    private static void navSlotRoundTrip() {
        TemporaryAccess access = corridor();
        access.startBuilding();
        access.markAvailable();
        access.addReference("task-a");
        CompoundTag slot = McNavAccess.writeBundle(
                List.of(access),
                List.of("minecraft:scaffolding", "minecraft:oak_planks"),
                List.of(new TargetKey("minecraft:overworld", 9, 2, 9)),
                List.of("build-task"),
                new FailureCooldown(20L, 200L));
        CivitasAiSavedData data = new CivitasAiSavedData();
        data.putModuleSlot(AiModuleSlot.NAV, slot);
        CivitasAiSavedData loaded = CivitasAiSavedData.load(data.save(new CompoundTag(), null), null);
        McNavAccess.Bundle bundle = McNavAccess.readBundle(loaded.moduleSlot(AiModuleSlot.NAV));
        assert bundle.corridors().size() == 1;
        TemporaryAccess restored = bundle.corridors().get(0);
        assert restored.state() == TemporaryAccess.State.AVAILABLE;
        assert restored.material() == TemporaryAccess.Material.SCAFFOLD;
        assert restored.referenceCount() == 1;
        assert restored.coversY(4);
        assert bundle.refunds().equals(List.of("minecraft:scaffolding"));
        assert bundle.targets().isActive(new TargetKey("minecraft:overworld", 9, 2, 9));

        access.releaseReference("task-a");
        access.requestDrain();
        access.requestClear();
        assert access.dismantleNext(cell -> false).cell().y() == 4;
        CompoundTag partial = McNavAccess.writeBundle(List.of(access), List.of(), List.of(), List.of(),
                new FailureCooldown(20L, 200L));
        TemporaryAccess mid = McNavAccess.readBundle(partial).corridors().get(0);
        assert mid.state() == TemporaryAccess.State.DISMANTLING;
        assert mid.removedCells().size() == 1;
        assert mid.removedCells().get(0).y() == 4;
        assert mid.pendingRemoval().get(0).y() == 1;
    }

    private static void noDualControl() {
        UUID town = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
        CivitasAiSavedData data = new CivitasAiSavedData();
        data.recordTownMode(town, "minecraft:overworld", ControlMode.NEW, "tester", 2L, "new town");
        assert data.townMode(town) == ControlMode.NEW;
        assert data.townMode(UUID.randomUUID()) == ControlMode.NEW;

        OwnerRegistry owners = new OwnerRegistry();
        assert McNavControl.tryOwn(owners, "citizen", "nav-task", ControlMode.NEW, 2L);
        assert !McNavControl.tryOwn(owners, "citizen", "legacy-task", ControlMode.NEW, 2L);
        assert owners.holderOfCitizen("citizen").ownerSystem() == ControlMode.NEW;

        ClaimToken token = new ClaimToken("nav-task", "citizen", 1L, 0L, 80L, ControlMode.NEW);
        ClaimToken other = new ClaimToken("legacy-task", "citizen", 1L, 0L, 80L, ControlMode.LEGACY);
        ControlArbiter arbiter = new ControlArbiter();
        arbiter.acquire(token, EnumSet.of(ControlArbiter.Kind.MOVE, ControlArbiter.Kind.LOOK));
        boolean conflict = false;
        try {
            arbiter.acquire(other, EnumSet.of(ControlArbiter.Kind.MOVE));
        } catch (ControlArbiter.RejectedException expected) {
            conflict = true;
        }
        assert conflict;
        assert McNavControl.controlsOwned(arbiter, token);
        assert !McNavControl.controlsOwned(arbiter, other);

        StandPoint stand = new StandPoint("minecraft:overworld", new GridPos(2, 3, 4));
        NavVec at = stand.center();
        TargetKey face = new TargetKey("minecraft:overworld", 3, 3, 4);
        assert !McNavControl.arrive(stand, at, 0.75D, face, false, false, true).arrived();
        assert McNavControl.arrive(stand, at, 0.75D, face, false, true, true).arrived();
        assert McNavControl.decide(true, true, true, false, true) == McNavControl.Drive.ARRIVAL_REJECTED;
        assert McNavControl.decide(true, false, true, true, true) == McNavControl.Drive.SKIPPED_OTHER_OWNER;
        assert McNavControl.decide(true, true, true, true, true) == McNavControl.Drive.ACCEPTED;
    }

    private static TemporaryAccess corridor() {
        return TemporaryAccess.plan(
                "corridor-" + UUID.randomUUID(),
                "hall",
                "minecraft:overworld",
                TemporaryAccess.Material.SCAFFOLD,
                1L,
                3L,
                List.of(
                        new TemporaryAccess.Cell(new GridPos(0, 1, 0), "minecraft:scaffolding"),
                        new TemporaryAccess.Cell(new GridPos(0, 4, 0), "minecraft:scaffolding")));
    }
}
