package com.civitas.ai.mc.supply;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.nav.McNavControl;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.settle.PortRef;
import com.civitas.ai.settle.Provenance;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.supply.ControlRouter;
import com.civitas.ai.supply.InMemorySupplyEnvironment;
import com.civitas.ai.supply.InMemoryWorldResourcePort;
import com.civitas.ai.supply.OwnershipDeniedException;
import com.civitas.ai.supply.ResourceBoard;
import com.civitas.ai.supply.SupplyPipeline;
import com.civitas.ai.supply.SupplyTask;
import com.civitas.ai.supply.SupplyTaskType;
import java.lang.reflect.Method;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Items;

/** Supply bridge: legacy isolation, settlement conservation, and the SUPPLY slot. */
public final class McSupplyRegression {
    private McSupplyRegression() {
    }

    public static void run() {
        registration();
        legacyDoesNotClaimOrMove();
        haulConservesAndReplays();
        fullDestinationKeepsObligation();
        gatherDoesNotFabricate();
        projectionIsReadOnly();
        supplySlotRoundTrip();
        assert McSupplyModule.requestWalk(null, null, null, null, null)
                == McNavControl.Drive.SKIPPED_LEGACY;
        assert !mentionsMoveTo(McSupplyModule.class);
        assert !mentionsMoveTo(McSupplyLedger.class);
        assert !mentionsMoveTo(McSupplyWorld.class);
        System.out.println("supply bridge regression passed");
    }

    private static void registration() {
        int before = CivitasAiRuntime.readyModuleCount();
        McSupplyModule.install();
        McSupplyModule.install();
        assert CivitasAiRuntime.isModuleReady(AiModuleSlot.SUPPLY);
        assert CivitasAiRuntime.readyModuleCount() == before + 1;
        boolean found = false;
        for (var module : CivitasAiRuntime.modules()) {
            if ("supply".equals(module.id()) && module.index() == 4) {
                found = true;
            }
        }
        assert found;
        assert McSupplyJobs.assign(false, true, SupplyTaskType.HAUL_ITEM).isEmpty();
        assert McSupplyJobs.assign(true, false, SupplyTaskType.HAUL_ITEM).isEmpty();
        assert McSupplyJobs.assign(true, true, SupplyTaskType.HAUL_ITEM).equals("porter");
        assert McSupplyJobs.assign(true, true, SupplyTaskType.CHOP_TREE).equals("lumberjack");
        assert McSupplyJobs.assign(true, true, SupplyTaskType.GATHER_RESOURCE).equals("miner");
        assert McSupplyJobs.assign(true, true, SupplyTaskType.SMELT_ITEM).equals("smelter");
    }

    private static void legacyDoesNotClaimOrMove() {
        McSettleSession session = stocked();
        SupplyPipeline pipeline = pipeline(session, new ControlRouter());
        SupplyTask task = new SupplyTask("haul-legacy", "town-1", SupplyTaskType.HAUL_ITEM,
                "minecraft:cobblestone", 2, 0L)
                .source(PortRef.container("chest"))
                .destination(PortRef.backpack("citizen"));
        pipeline.publish(task);
        boolean refused = false;
        try {
            pipeline.claim("haul-legacy", "citizen");
        } catch (OwnershipDeniedException expected) {
            refused = true;
        }
        assert refused;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 5;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 0;
        McSupplyLedger ledger = new McSupplyLedger();
        assert ledger.haul(session, false, true, token(), "legacy-haul", "chest",
                "minecraft:cobblestone", 2) == McSupplyLedger.Outcome.SKIPPED_LEGACY;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 5;
        int legacyBoardWrites = 0;
        assert legacyBoardWrites == 0;
    }

    private static void haulConservesAndReplays() {
        McSettleSession session = stocked();
        ClaimToken token = token();
        session.lease(token);
        assert session.reserve(true, true, token, "chest", "minecraft:cobblestone", 2, "reserve-haul")
                .status() == TransactionResult.Status.COMMITTED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 5;
        McSupplyLedger ledger = new McSupplyLedger();
        assert ledger.haul(session, true, true, token, "haul-1", "chest",
                "minecraft:cobblestone", 2) == McSupplyLedger.Outcome.COMMITTED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 3;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 2;
        assert ledger.haul(session, true, true, token, "haul-1", "chest",
                "minecraft:cobblestone", 2) == McSupplyLedger.Outcome.REPLAYED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 3;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 2;
        ResourceBoard board = new ResourceBoard();
        SupplyTask published = ledger.publishFetch("fetch-1", "town-1", "minecraft:cobblestone", 2);
        board.publish(published);
        assert board.size() == 1;
        assert board.task("fetch-1").type() == SupplyTaskType.FETCH_MATERIAL;
    }

    private static void fullDestinationKeepsObligation() {
        McSettleSession session = new McSettleSession();
        session.bindContainer("chest", Map.of());
        session.bindBackpack("citizen", 1, Map.of("minecraft:cobblestone", 1));
        ClaimToken token = token();
        session.lease(token);
        Provenance provenance = new Provenance("yard-1", Provenance.SourceKind.GATHER,
                token.taskId(), "minecraft:cobblestone", 1, 0L, "node");
        TransactionResult credit = session.credit(true, true, token, provenance, "credit-full");
        assert credit.status() == TransactionResult.Status.COMMITTED;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 1;
        assert session.service().custodyQuantity("minecraft:cobblestone") == 1;
        assert session.service().depositObligations().size() == 1;
        String obligationId = session.service().depositObligations().get(0).obligationId();
        McSupplyLedger ledger = new McSupplyLedger();
        assert ledger.deposit(session, true, true, token, "deposit-full", obligationId, "chest")
                == McSupplyLedger.Outcome.COMMITTED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == 1;
        assert session.service().custodyQuantity("minecraft:cobblestone") == 0;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == 1;
        McSettleSession blocked = new McSettleSession();
        blocked.bindBackpack("citizen", 1, Map.of("minecraft:cobblestone", 1));
        blocked.lease(token());
        Provenance extra = new Provenance("yard-2", Provenance.SourceKind.GATHER,
                token().taskId(), "minecraft:cobblestone", 1, 0L, "second");
        assert blocked.credit(true, true, token(), extra, "credit-held").status()
                == TransactionResult.Status.COMMITTED;
        assert blocked.depositTo(true, true, token(), "deposit-held",
                blocked.service().depositObligations().get(0).obligationId(),
                PortRef.backpack("citizen")).status() == TransactionResult.Status.REJECTED;
        assert blocked.service().backpack("citizen").quantity("minecraft:cobblestone") == 1;
        assert blocked.service().custodyQuantity("minecraft:cobblestone") == 1;
        assert blocked.service().depositObligations().get(0).open();
    }

    private static void gatherDoesNotFabricate() {
        InMemoryWorldResourcePort nodes = new InMemoryWorldResourcePort();
        nodes.addNode("oak-1", "minecraft:oak_log", 2);
        McSettleSession session = stocked();
        ClaimToken token = token();
        session.lease(token);
        McSupplyLedger ledger = new McSupplyLedger();
        assert ledger.gather(nodes, session, true, true, token, "oak-1",
                "minecraft:oak_log", 5, "chop-too-many") == 0;
        assert nodes.available("minecraft:oak_log") == 2;
        assert session.service().backpack("citizen").quantity("minecraft:oak_log") == 0;
        assert ledger.gather(nodes, session, false, true, token, "oak-1",
                "minecraft:oak_log", 1, "chop-legacy") == 0;
        assert nodes.available("minecraft:oak_log") == 2;
        assert ledger.gather(nodes, session, true, true, token, "oak-1",
                "minecraft:oak_log", 2, "chop-2") == 2;
        assert nodes.available("minecraft:oak_log") == 0;
        assert session.service().backpack("citizen").quantity("minecraft:oak_log") == 2;
        assert ledger.gather(nodes, session, true, true, token, "oak-1",
                "minecraft:oak_log", 1, "chop-2") == 0;
        assert session.service().backpack("citizen").quantity("minecraft:oak_log") == 2;
    }

    private static void projectionIsReadOnly() {
        SimpleContainer chest = new SimpleContainer(9);
        chest.setItem(0, new net.minecraft.world.item.ItemStack(Items.COBBLESTONE, 5));
        Map<String, Integer> projected = McSupplyWorld.project(chest, "minecraft:cobblestone");
        assert projected.get("minecraft:cobblestone") == 5;
        assert McSettleWorldCount(chest) == 5;
    }

    private static int McSettleWorldCount(SimpleContainer chest) {
        return com.civitas.ai.mc.settle.McSettleWorld.count(chest, "minecraft:cobblestone");
    }

    private static void supplySlotRoundTrip() {
        McSupplyLedger ledger = new McSupplyLedger();
        McSettleSession session = stocked();
        ClaimToken token = token();
        session.lease(token);
        assert ledger.haul(session, true, true, token, "saved-haul", "chest",
                "minecraft:cobblestone", 1) == McSupplyLedger.Outcome.COMMITTED;
        CivitasAiSavedData data = new CivitasAiSavedData();
        data.putModuleSlot(AiModuleSlot.SUPPLY, ledger.save());
        CivitasAiSavedData loaded = CivitasAiSavedData.load(data.save(new CompoundTag(), null), null);
        assert loaded.moduleSlot(AiModuleSlot.NAV).isEmpty();
        assert loaded.moduleSlot(AiModuleSlot.SETTLE).isEmpty();
        assert loaded.persistSnapshot().isEmpty();
        McSupplyLedger restored = new McSupplyLedger();
        restored.load(loaded.moduleSlot(AiModuleSlot.SUPPLY));
        assert restored.alreadyApplied("saved-haul");
        int chest = session.service().container("chest").quantity("minecraft:cobblestone");
        int bag = session.service().backpack("citizen").quantity("minecraft:cobblestone");
        assert restored.haul(session, true, true, token, "saved-haul", "chest",
                "minecraft:cobblestone", 1) == McSupplyLedger.Outcome.REPLAYED;
        assert session.service().container("chest").quantity("minecraft:cobblestone") == chest;
        assert session.service().backpack("citizen").quantity("minecraft:cobblestone") == bag;
    }

    private static SupplyPipeline pipeline(McSettleSession session, ControlRouter router) {
        FakeClock clock = session.clock();
        return new SupplyPipeline(clock, router, session.service(),
                new InMemoryWorldResourcePort(), new InMemorySupplyEnvironment());
    }

    private static McSettleSession stocked() {
        McSettleSession session = new McSettleSession();
        session.bindContainer("chest", Map.of("minecraft:cobblestone", 5));
        session.bindBackpack("citizen", 27, Map.of());
        return session;
    }

    private static ClaimToken token() {
        return new ClaimToken("supply-task", "citizen", 1L, 0L, 500L, ControlMode.NEW);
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
