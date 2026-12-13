package com.civitas.ai.mc.settle;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.settle.Provenance;
import com.civitas.ai.settle.Reservation;
import com.civitas.ai.settle.SettlementIntent;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.supply.OwnerRegistry;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Items;

/** Settlement bridge: gates, conservation, snapshot replay. */
public final class McSettleRegression {
    private McSettleRegression() {
    }

    public static void run() {
        registration();
        legacyLeavesStock();
        playerTakeDoesNotFabricate();
        refundsAndOverflowConserve();
        containerPortConserves();
        replayAndCrashAreIdempotent();
        snapshotRoundTrip();
        unloadDefersReservation();
        assert !mentionsMoveTo(McSettleWorld.class);
        assert !mentionsMoveTo(McSettleModule.class);
        assert !mentionsMoveTo(McSettleSession.class);
        System.out.println("settle bridge regression passed");
    }

    private static void registration() {
        int before = CivitasAiRuntime.readyModuleCount();
        McSettleModule.install();
        McSettleModule.install();
        assert CivitasAiRuntime.isModuleReady(AiModuleSlot.SETTLE);
        assert CivitasAiRuntime.readyModuleCount() == before + 1;
        boolean found = false;
        for (var module : CivitasAiRuntime.modules()) {
            if ("settle".equals(module.id()) && module.index() == 3) {
                found = true;
            }
        }
        assert found;
    }

    private static void legacyLeavesStock() {
        McSettleSession session = stocked();
        ClaimToken token = token();
        session.lease(token);
        int before = session.service().container("chest").quantity("minecraft:cobblestone");
        TransactionResult refused = session.reserve(false, true, token, "chest",
                "minecraft:cobblestone", 2, "legacy-reserve");
        assert refused.status() == TransactionResult.Status.REJECTED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == before;
        OwnerRegistry owners = new OwnerRegistry();
        assert !McSettleGate.ownerFree(owners, "citizen", "settle-task", ControlMode.LEGACY);
        assert owners.holders().isEmpty();
        assert McSettleGate.ownerFree(owners, "citizen", "nav-task", ControlMode.NEW);
        assert !McSettleGate.ownerFree(owners, "citizen", "settle-task", ControlMode.NEW);
        assert !McSettleGate.allows(true, false);
    }

    private static void playerTakeDoesNotFabricate() {
        McSettleSession session = stocked();
        ClaimToken token = token();
        session.lease(token);
        TransactionResult reserved = session.reserve(true, true, token, "chest",
                "minecraft:cobblestone", 4, "reserve-4");
        assert reserved.status() == TransactionResult.Status.COMMITTED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 5;
        assert session.service().reservation("reserve-4").status() == Reservation.Status.ACTIVE;
        var taken = session.service().playerTake("chest", "minecraft:cobblestone", 4);
        assert taken.removed() == 4;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 1;
        assert session.service().reservation("reserve-4").status() == Reservation.Status.INVALIDATED;
        TransactionResult again = session.reserve(true, true, token, "chest",
                "minecraft:cobblestone", 4, "reserve-again");
        assert again.status() == TransactionResult.Status.REJECTED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 1;
        assert McSettleFlow.pullDown(5, 1) == 4;
        assert McSettleFlow.playerDeposit(1, 1) == 0;
    }

    private static void refundsAndOverflowConserve() {
        List<String> refunds = List.of(
                "minecraft:scaffolding", "minecraft:ladder", "minecraft:dirt", "minecraft:oak_planks");
        McSettleFlow.Placement placement = McSettleFlow.placeRefunds(1, refunds);
        assert placement.total() == 3;
        assert placement.stored().size() == 1;
        assert placement.dropped().size() == 2;
        assert placement.stored().get(0).equals("minecraft:scaffolding");
        assert placement.dropped().equals(List.of("minecraft:ladder", "minecraft:dirt"));

        McSettleSession session = new McSettleSession();
        session.bindBackpack("citizen", 1, Map.of("minecraft:cobblestone", 1));
        ClaimToken token = token();
        session.lease(token);
        Provenance provenance = new Provenance("salvage-1", Provenance.SourceKind.SALVAGE,
                token.taskId(), "minecraft:cobblestone", 2, 0L, "overflow");
        TransactionResult credit = session.credit(true, true, token, provenance, "credit-full");
        assert credit.status() == TransactionResult.Status.COMMITTED;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 1;
        assert session.service().custodyQuantity("minecraft:cobblestone") == 2;
        assert session.service().depositObligations().size() == 1;
        assert session.service().backpack("citizen").used()
                + session.service().custodyQuantity("minecraft:cobblestone") == 3;
        TransactionResult replay = session.service().execute(new SettlementIntent.Credit(
                "credit-full", token,
                com.civitas.ai.settle.PortRef.backpack("citizen"),
                "salvage-1", "minecraft:cobblestone", 2, "replay"));
        assert replay.status() == TransactionResult.Status.COMMITTED;
        assert session.service().custodyQuantity("minecraft:cobblestone") == 2;
    }

    private static void containerPortConserves() {
        SimpleContainer chest = new SimpleContainer(1);
        assert McSettleWorld.insert(chest, "minecraft:cobblestone", 70) == 64;
        assert McSettleWorld.count(chest, "minecraft:cobblestone") == 64;
        assert McSettleWorld.extract(chest, "minecraft:cobblestone", 10) == 10;
        assert McSettleWorld.count(chest, "minecraft:cobblestone") == 54;
        assert McSettleWorld.extract(chest, "minecraft:cobblestone", 1000) == 54;
        assert McSettleWorld.count(chest, "minecraft:cobblestone") == 0;
        assert McSettleWorld.insert(chest, "not-an-item", 3) == 0;
        assert McSettleWorld.count(chest, "not-an-item") == 0;
        assert McSettleWorld.insert(chest, "minecraft:scaffolding", 2) == 2;
        assert chest.getItem(0).is(Items.SCAFFOLDING);
        assert McSettleWorld.isTrackedContainer(new net.minecraft.world.level.block.entity.ChestBlockEntity(
                net.minecraft.core.BlockPos.ZERO,
                net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState()));
        assert McSettleWorld.isTrackedContainer(new net.minecraft.world.level.block.entity.BarrelBlockEntity(
                net.minecraft.core.BlockPos.ZERO,
                net.minecraft.world.level.block.Blocks.BARREL.defaultBlockState()));
    }

    private static void replayAndCrashAreIdempotent() {
        McSettleSession session = stocked();
        ClaimToken token = token();
        session.lease(token);
        session.service().faults().crashCommitAfter(0);
        TransactionResult crashed = session.transfer(true, true, token, "move-1",
                "chest", "citizen", "minecraft:cobblestone", 2);
        assert crashed.status() == TransactionResult.Status.INDETERMINATE;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 5;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 0;
        TransactionResult again = session.transfer(true, true, token, "move-1",
                "chest", "citizen", "minecraft:cobblestone", 2);
        assert again.status() == TransactionResult.Status.INDETERMINATE;
        assert again.operationId().equals(crashed.operationId());
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 5;

        String snapshot = session.snapshot();
        McSettleSession restored = stocked();
        restored.restore(snapshot);
        TransactionResult replay = restored.service().execute(new SettlementIntent.Transfer(
                "move-1", token,
                com.civitas.ai.settle.PortRef.container("chest"),
                com.civitas.ai.settle.PortRef.backpack("citizen"),
                "minecraft:cobblestone", 2, "reload replay"));
        assert replay.status() == TransactionResult.Status.INDETERMINATE;
        assert restored.service().container("chest").quantity("minecraft:cobblestone") == 5;
        assert restored.service().backpack("citizen").quantity("minecraft:cobblestone") == 0;
    }

    private static void snapshotRoundTrip() {
        McSettleSession session = stocked();
        ClaimToken token = token();
        session.lease(token);
        assert session.reserve(true, true, token, "chest", "minecraft:cobblestone", 2, "keep")
                .status() == TransactionResult.Status.COMMITTED;
        String snapshot = session.snapshot();
        CivitasAiSavedData data = new CivitasAiSavedData();
        assert data.setPersistSnapshot(snapshot);
        CompoundTag slot = new CompoundTag();
        slot.putInt("obligations", 0);
        data.putModuleSlot(AiModuleSlot.SETTLE, slot);
        CivitasAiSavedData loaded = CivitasAiSavedData.load(data.save(new CompoundTag(), null), null);
        assert loaded.persistSnapshot().equals(snapshot);
        assert loaded.moduleSlot(AiModuleSlot.NAV).isEmpty();
        assert loaded.moduleSlot(AiModuleSlot.SETTLE).getInt("obligations") == 0;
        McSettleSession restored = stocked();
        restored.restore(loaded.persistSnapshot());
        assert restored.service().reservation("keep").status() == Reservation.Status.ACTIVE;
        assert restored.service().container("chest").quantity("minecraft:cobblestone") == 5;
        assert restored.service().container("chest").reserved("minecraft:cobblestone") == 2;
    }

    private static void unloadDefersReservation() {
        McSettleSession session = stocked();
        ClaimToken token = token();
        session.lease(token);
        session.service().markContainerUnloaded("chest");
        TransactionResult deferred = session.reserve(true, true, token, "chest",
                "minecraft:cobblestone", 2, "while-unloaded");
        assert deferred.status() == TransactionResult.Status.REJECTED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 5;
        session.service().onContainerLoaded("chest");
        assert session.reserve(true, true, token, "chest", "minecraft:cobblestone", 2, "after-load")
                .status() == TransactionResult.Status.COMMITTED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 5;
    }

    private static McSettleSession stocked() {
        McSettleSession session = new McSettleSession();
        session.bindContainer("chest", Map.of("minecraft:cobblestone", 5));
        session.bindBackpack("citizen", 27, Map.of());
        return session;
    }

    private static ClaimToken token() {
        return new ClaimToken("settle-task", "citizen", 1L, 0L, 500L, ControlMode.NEW);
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
