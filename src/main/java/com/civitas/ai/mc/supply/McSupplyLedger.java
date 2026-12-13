package com.civitas.ai.mc.supply;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.settle.Provenance;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.supply.InMemoryWorldResourcePort;
import com.civitas.ai.supply.SupplyTask;
import com.civitas.ai.supply.SupplyTaskType;
import com.civitas.ai.supply.WorldResourcePort;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * One-shot supply actions. A repeated operation id does not move items again.
 * Gather only credits stock that a world node actually reserved.
 */
public final class McSupplyLedger {
    public enum Outcome {
        SKIPPED_LEGACY,
        COMMITTED,
        REJECTED,
        REPLAYED
    }

    private final Set<String> applied = new LinkedHashSet<>();

    public boolean alreadyApplied(String operationId) {
        return operationId != null && applied.contains(operationId);
    }

    public Outcome haul(McSettleSession session, boolean newAiEnabled, boolean ownerFree,
                        ClaimToken token, String operationId, String containerId,
                        String itemId, int count) {
        if (alreadyApplied(operationId)) {
            return Outcome.REPLAYED;
        }
        if (session == null || token == null) {
            return Outcome.SKIPPED_LEGACY;
        }
        TransactionResult result = session.transfer(
                newAiEnabled, ownerFree, token, operationId, containerId, token.citizenId(), itemId, count);
        if (result.status() == TransactionResult.Status.COMMITTED) {
            applied.add(operationId);
            return Outcome.COMMITTED;
        }
        if (!newAiEnabled || !ownerFree) {
            return Outcome.SKIPPED_LEGACY;
        }
        return Outcome.REJECTED;
    }

    public Outcome deposit(McSettleSession session, boolean newAiEnabled, boolean ownerFree,
                           ClaimToken token, String operationId, String obligationId,
                           String containerId) {
        if (alreadyApplied(operationId)) {
            return Outcome.REPLAYED;
        }
        if (session == null || token == null) {
            return Outcome.SKIPPED_LEGACY;
        }
        TransactionResult result = session.deposit(
                newAiEnabled, ownerFree, token, operationId, obligationId, containerId);
        if (result.status() == TransactionResult.Status.COMMITTED) {
            applied.add(operationId);
            return Outcome.COMMITTED;
        }
        if (!newAiEnabled || !ownerFree) {
            return Outcome.SKIPPED_LEGACY;
        }
        return Outcome.REJECTED;
    }

    /**
     * Credits the backpack only after the node reserved real stock. A failed
     * credit rolls the reservation back, so nothing is created or lost.
     */
    public int gather(WorldResourcePort resources, McSettleSession session, boolean newAiEnabled,
                      boolean ownerFree, ClaimToken token, String nodeId, String itemId,
                      int count, String operationId) {
        if (!newAiEnabled || !ownerFree || alreadyApplied(operationId)
                || resources == null || session == null || token == null || count <= 0) {
            return 0;
        }
        WorldResourcePort.ResourceProbe probe = resources.probe(itemId, nodeId);
        if (probe.obstructed() || probe.available() < count) {
            return 0;
        }
        WorldResourcePort.GatherTicket ticket;
        try {
            ticket = resources.reserve(token.taskId(), itemId, count, nodeId);
        } catch (RuntimeException failure) {
            return 0;
        }
        Provenance provenance = new Provenance(ticket.sourceId(), Provenance.SourceKind.GATHER,
                token.taskId(), itemId, count, session.clock().now(), ticket.detail());
        TransactionResult credit;
        try {
            credit = session.credit(true, true, token, provenance, operationId);
        } catch (RuntimeException failure) {
            resources.rollback(ticket);
            return 0;
        }
        if (credit.status() != TransactionResult.Status.COMMITTED) {
            resources.rollback(ticket);
            return 0;
        }
        resources.confirm(ticket);
        applied.add(operationId);
        return count;
    }

    public SupplyTask publishFetch(String taskId, String townId, String itemId, int count) {
        return new SupplyTask(taskId, townId, SupplyTaskType.FETCH_MATERIAL, itemId, count, 0L);
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        ListTag ids = new ListTag();
        for (String operationId : applied) {
            ids.add(StringTag.valueOf(operationId));
        }
        tag.put("applied", ids);
        return tag;
    }

    public void load(CompoundTag tag) {
        applied.clear();
        if (tag == null || tag.getTagType("applied") != Tag.TAG_LIST) {
            return;
        }
        ListTag ids = tag.getList("applied", Tag.TAG_STRING);
        for (int i = 0; i < ids.size(); i++) {
            String operationId = ids.getString(i);
            if (!operationId.isBlank()) {
                applied.add(operationId);
            }
        }
    }

    public List<String> appliedIds() {
        return new ArrayList<>(applied);
    }

    public static InMemoryWorldResourcePort finiteNodes() {
        return new InMemoryWorldResourcePort();
    }
}
