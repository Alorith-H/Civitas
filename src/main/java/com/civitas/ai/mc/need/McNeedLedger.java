package com.civitas.ai.mc.need;

import com.civitas.ai.build.TargetKeyLockTable;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.need.ActivityFrame;
import com.civitas.ai.need.ActivityStack;
import com.civitas.ai.need.NeedEvaluator;
import com.civitas.ai.need.NeedKind;
import com.civitas.ai.need.NeedSignals;
import com.civitas.ai.settle.TransactionResult;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/**
 * Interrupts work for a need, eats only through settlement, and records a
 * player cell takeover. Materials stored on the work frame are not spent here.
 */
public final class McNeedLedger {
    private final ActivityStack stack = new ActivityStack();
    private final NeedEvaluator evaluator = new NeedEvaluator();
    private final Map<String, Integer> carried = new LinkedHashMap<>();
    private final Set<String> workers = new LinkedHashSet<>();

    public ActivityStack stack() {
        return stack;
    }

    /** Drops the previous tick's worker frames before a town pass records the new ones. */
    public void beginFrame() {
        workers.clear();
    }

    public void noteWorker(String citizenId) {
        if (citizenId != null && !citizenId.isBlank()) {
            workers.add(citizenId);
        }
    }

    public int activeWorkers() {
        return workers.size();
    }

    public NeedEvaluator evaluator() {
        return evaluator;
    }

    public boolean interrupt(boolean newAiEnabled, boolean ownerFree, String workTask,
                             TargetKey workCell, Map<String, Integer> materials, NeedKind need) {
        if (!newAiEnabled || !ownerFree || need == null || need == NeedKind.WORK) {
            return false;
        }
        if (stack.isEmpty() && workTask != null && !workTask.isBlank()) {
            ActivityStack.PushResult work = stack.pushWork(workTask, workCell, 0L, 1L, 500L,
                    TaskStatus.RUNNING, 0L, materials == null ? Map.of() : materials);
            if (!work.accepted()) {
                return false;
            }
            if (materials != null) {
                carried.clear();
                carried.putAll(materials);
            }
        }
        return stack.pushNeed(need, workTask, workCell, 1L).accepted();
    }

    public boolean restore(NeedKind need) {
        if (need == null || need == NeedKind.WORK || !stack.removeNeed(need)) {
            return false;
        }
        return stack.peek().map(ActivityFrame::productionFrame).orElse(false);
    }

    public int eat(McSettleSession session, boolean newAiEnabled, boolean ownerFree,
                   ClaimToken token, int hunger, String foodId) {
        int safe = Math.max(0, Math.min(20, hunger));
        if (!newAiEnabled || !ownerFree || session == null || token == null || foodId == null) {
            return safe;
        }
        int before = session.service().backpack(token.citizenId()).quantity(foodId);
        TransactionResult result = session.debit(true, true, token,
                "eat-" + foodId + "-" + before + "-" + safe, foodId, 1);
        int after = session.service().backpack(token.citizenId()).quantity(foodId);
        if (result.status() != TransactionResult.Status.COMMITTED || after >= before) {
            return safe;
        }
        return Math.min(20, safe + 6);
    }

    public boolean playerTakeover(TargetKeyLockTable locks, TargetKey cell, String playerId) {
        if (locks == null || cell == null || playerId == null || playerId.isBlank()) {
            return false;
        }
        return locks.tryPlayerTakeover(cell, playerId, 0L);
    }

    public NeedKind decide(NeedSignals signals) {
        return evaluator.evaluate(signals).need();
    }

    public int carried(String itemId) {
        return carried.getOrDefault(itemId, 0);
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("depth", stack.depth());
        stack.peek().ifPresent(frame -> tag.putString("top", frame.need().name()));
        ListTag frames = new ListTag();
        for (ActivityFrame frame : stack.frames()) {
            CompoundTag row = new CompoundTag();
            row.putString("need", frame.need().name());
            row.putString("task", frame.taskId() == null ? "" : frame.taskId());
            if (frame.targetKey() != null) {
                row.putString("dim", frame.targetKey().dimensionId());
                row.putInt("x", frame.targetKey().x());
                row.putInt("y", frame.targetKey().y());
                row.putInt("z", frame.targetKey().z());
            }
            frames.add(row);
        }
        tag.put("frames", frames);
        CompoundTag held = new CompoundTag();
        for (Map.Entry<String, Integer> entry : carried.entrySet()) {
            held.putInt(entry.getKey(), entry.getValue());
        }
        tag.put("carried", held);
        return tag;
    }

    public void load(CompoundTag tag) {
        stack.clear();
        carried.clear();
        evaluator.reset();
        if (tag == null || tag.getTagType("frames") != Tag.TAG_LIST) {
            return;
        }
        CompoundTag held = tag.getCompound("carried");
        Map<String, Integer> materials = new LinkedHashMap<>();
        for (String key : held.getAllKeys()) {
            int count = held.getInt(key);
            if (count > 0) {
                materials.put(key, count);
                carried.put(key, count);
            }
        }
        ListTag frames = tag.getList("frames", Tag.TAG_COMPOUND);
        for (int i = 0; i < frames.size(); i++) {
            CompoundTag row = frames.getCompound(i);
            NeedKind need;
            try {
                need = NeedKind.valueOf(row.getString("need"));
            } catch (IllegalArgumentException failure) {
                continue;
            }
            TargetKey cell = null;
            if (!row.getString("dim").isBlank()) {
                cell = new TargetKey(row.getString("dim"), row.getInt("x"), row.getInt("y"), row.getInt("z"));
            }
            if (need == NeedKind.WORK) {
                stack.pushWork(row.getString("task"), cell, 0L, 1L, 500L,
                        TaskStatus.RUNNING, 0L, materials);
            } else {
                stack.pushNeed(need, row.getString("task"), cell, 1L);
            }
        }
    }
}
