package com.civitas.ai.mc.build;

import com.civitas.ai.build.TargetKeyLockTable;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.nav.BuildTargetRegistry;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.supply.ResourceBoard;
import com.civitas.ai.supply.SupplyTask;
import com.civitas.ai.supply.SupplyTaskType;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * Places one blueprint cell only after a settlement debit commits. A cell that
 * already matches is not debited again. Two workers cannot hold the same cell.
 */
public final class McBuildLedger {
    public enum Outcome {
        SKIPPED_LEGACY,
        UNLOADED,
        ALREADY_CORRECT,
        LOCKED,
        MISSING_MATERIAL,
        PLACED,
        REPLAYED
    }

    private final Map<String, String> blocks = new LinkedHashMap<>();
    private final Set<String> applied = new LinkedHashSet<>();
    private final TargetKeyLockTable locks = new TargetKeyLockTable();
    private final ResourceBoard supplyBoard = new ResourceBoard();

    public TargetKeyLockTable locks() {
        return locks;
    }

    public ResourceBoard supplyBoard() {
        return supplyBoard;
    }

    public String blockAt(TargetKey key) {
        return blocks.getOrDefault(key.display(), "minecraft:air");
    }

    /** Records a live site's missing material without placing or debiting. */
    public boolean noteSite(String siteId, String itemId) {
        if (siteId == null || siteId.isBlank() || itemId == null || itemId.isBlank()) {
            return false;
        }
        String taskId = "site-" + siteId + "-" + itemId.replace(':', '_');
        if (supplyBoard.task(taskId) != null) {
            return false;
        }
        supplyBoard.publish(new SupplyTask(taskId, "town", SupplyTaskType.FETCH_MATERIAL, itemId, 1, 0L));
        return true;
    }

    public int openOrders() {
        return supplyBoard.tasks().size();
    }

    public Outcome place(McSettleSession session, boolean newAiEnabled, boolean ownerFree,
                         boolean chunkLoaded, ClaimToken token, String workerId,
                         String operationId, TargetKey cell, String expectedState, String itemId) {
        if (applied.contains(operationId)) {
            return Outcome.REPLAYED;
        }
        if (!newAiEnabled || !ownerFree || session == null || token == null) {
            return Outcome.SKIPPED_LEGACY;
        }
        if (!chunkLoaded) {
            return Outcome.UNLOADED;
        }
        if (expectedState.equals(blockAt(cell))) {
            return Outcome.ALREADY_CORRECT;
        }
        if (!locks.tryAcquireAll(java.util.List.of(cell), workerId, TargetKeyLockTable.Kind.BUILD, 0L)) {
            return Outcome.LOCKED;
        }
        TransactionResult debit = session.debit(true, true, token, operationId, itemId, 1);
        if (debit.status() != TransactionResult.Status.COMMITTED) {
            locks.releaseAll(workerId);
            publishFetch(cell, itemId);
            return Outcome.MISSING_MATERIAL;
        }
        blocks.put(cell.display(), expectedState);
        applied.add(operationId);
        return Outcome.PLACED;
    }

    public boolean accessMayCover(BuildTargetRegistry targets, String dimension, TargetKey cell,
                                 com.civitas.ai.nav.TemporaryAccess.Material material) {
        return com.civitas.ai.mc.nav.McNavAccess.allowPlace(
                targets, dimension, new com.civitas.ai.nav.GridPos(cell.x(), cell.y(), cell.z()),
                "build-access", material);
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        ListTag done = new ListTag();
        for (String operationId : applied) {
            done.add(StringTag.valueOf(operationId));
        }
        tag.put("applied", done);
        ListTag world = new ListTag();
        for (Map.Entry<String, String> entry : blocks.entrySet()) {
            CompoundTag row = new CompoundTag();
            row.putString("key", entry.getKey());
            row.putString("block", entry.getValue());
            world.add(row);
        }
        tag.put("blocks", world);
        return tag;
    }

    public void load(CompoundTag tag) {
        applied.clear();
        blocks.clear();
        if (tag == null) {
            return;
        }
        if (tag.getTagType("applied") == Tag.TAG_LIST) {
            ListTag done = tag.getList("applied", Tag.TAG_STRING);
            for (int i = 0; i < done.size(); i++) {
                if (!done.getString(i).isBlank()) {
                    applied.add(done.getString(i));
                }
            }
        }
        if (tag.getTagType("blocks") == Tag.TAG_LIST) {
            ListTag world = tag.getList("blocks", Tag.TAG_COMPOUND);
            for (int i = 0; i < world.size(); i++) {
                CompoundTag row = world.getCompound(i);
                blocks.put(row.getString("key"), row.getString("block"));
            }
        }
    }

    private void publishFetch(TargetKey cell, String itemId) {
        String taskId = "fetch-" + cell.x() + "-" + cell.y() + "-" + cell.z() + "-" + itemId.replace(':', '_');
        if (supplyBoard.task(taskId) != null) {
            return;
        }
        supplyBoard.publish(new SupplyTask(taskId, "town", SupplyTaskType.FETCH_MATERIAL, itemId, 1, 0L));
    }
}
