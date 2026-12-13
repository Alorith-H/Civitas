package com.civitas.ai.mc.nav;

import com.civitas.ai.core.TargetKey;
import com.civitas.ai.nav.AccessPlanner;
import com.civitas.ai.nav.AccessRegistry;
import com.civitas.ai.nav.BuildTargetRegistry;
import com.civitas.ai.nav.FailureCooldown;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.TemporaryAccess;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/**
 * Plans, dismantles and persists temporary corridors without placing plank
 * stairs. Persistence replays the pure-logic lifecycle so a chunk reload
 * restores the same shared corridor.
 */
public final class McNavAccess {
    private McNavAccess() {
    }

    public static AccessPlanner.Result plan(
            AccessRegistry registry,
            String buildingId,
            String dimensionId,
            int targetY,
            Map<String, Integer> stock) {
        Map<String, Integer> safe = new LinkedHashMap<>();
        boolean forbidden = false;
        if (stock != null) {
            for (Map.Entry<String, Integer> entry : stock.entrySet()) {
                if (McNavMaterials.forbiddenWoodItem(entry.getKey())) {
                    forbidden = true;
                    continue;
                }
                safe.put(entry.getKey(), entry.getValue());
            }
        }
        AccessPlanner.Result result = new AccessPlanner(registry).plan(
                buildingId, dimensionId, targetY, safe);
        if (forbidden && result.decision() == AccessPlanner.Decision.BLOCKED) {
            return new AccessPlanner.Result(AccessPlanner.Decision.REJECTED, null, null,
                    "plank stairs, slabs and ramps cannot be used for a new corridor");
        }
        return result;
    }

    public static boolean allowPlace(
            BuildTargetRegistry targets,
            String dimensionId,
            GridPos pos,
            String taskId,
            TemporaryAccess.Material material) {
        if (material == null || !material.allowedForNewAccess()) {
            return false;
        }
        if (McNavMaterials.forbiddenWoodItem(material.itemId())) {
            return false;
        }
        if (targets != null && pos != null && dimensionId != null
                && targets.isActive(new TargetKey(dimensionId, pos.x(), pos.y(), pos.z()))) {
            return false;
        }
        return true;
    }

    public static List<String> dismantleAll(TemporaryAccess access, TemporaryAccess.Occupancy occupancy) {
        List<String> refunds = new ArrayList<>();
        if (access == null || occupancy == null) {
            return refunds;
        }
        while (true) {
            TemporaryAccess.DismantleStep step = access.dismantleNext(occupancy);
            if (step.outcome() == TemporaryAccess.DismantleOutcome.REMOVED_CELL) {
                refunds.add(access.material().itemId());
                continue;
            }
            return refunds;
        }
    }

    public static CompoundTag writeBundle(List<TemporaryAccess> corridors, List<String> refunds,
                                          List<TargetKey> activeTargets, List<String> targetTasks,
                                          FailureCooldown cooldowns) {
        CompoundTag tag = new CompoundTag();
        ListTag list = new ListTag();
        if (corridors != null) {
            for (TemporaryAccess access : corridors) {
                list.add(writeCorridor(access));
            }
        }
        tag.put("corridors", list);
        tag.put("refunds", writeRefunds(refunds));
        ListTag targets = new ListTag();
        if (activeTargets != null) {
            for (int i = 0; i < activeTargets.size(); i++) {
                TargetKey key = activeTargets.get(i);
                CompoundTag row = new CompoundTag();
                row.putString("dim", key.dimensionId());
                row.putInt("x", key.x());
                row.putInt("y", key.y());
                row.putInt("z", key.z());
                row.putString("task", targetTasks.get(i));
                targets.add(row);
            }
        }
        tag.put("targets", targets);
        tag.put("cooldowns", writeCooldowns(cooldowns));
        return tag;
    }

    public static Bundle readBundle(CompoundTag tag) {
        List<TemporaryAccess> corridors = new ArrayList<>();
        List<String> refunds = new ArrayList<>();
        BuildTargetRegistry targets = new BuildTargetRegistry();
        FailureCooldown cooldowns = new FailureCooldown(20L, 200L);
        if (tag == null) {
            return new Bundle(corridors, refunds, targets, cooldowns);
        }
        if (tag.getTagType("corridors") == Tag.TAG_LIST) {
            ListTag list = tag.getList("corridors", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                TemporaryAccess access = readCorridor(list.getCompound(i));
                if (access != null) {
                    corridors.add(access);
                }
            }
        }
        if (tag.getTagType("refunds") == Tag.TAG_LIST) {
            ListTag list = tag.getList("refunds", Tag.TAG_STRING);
            for (int i = 0; i < list.size(); i++) {
                String item = list.getString(i);
                if (McNavMaterials.allowedCorridorItem(item)) {
                    refunds.add(item);
                }
            }
        }
        if (tag.getTagType("targets") == Tag.TAG_LIST) {
            ListTag list = tag.getList("targets", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag row = list.getCompound(i);
                String task = row.getString("task");
                String dim = row.getString("dim");
                if (task.isBlank() || dim.isBlank()) {
                    continue;
                }
                targets.activate(new TargetKey(dim, row.getInt("x"), row.getInt("y"), row.getInt("z")), task);
            }
        }
        if (tag.getTagType("cooldowns") == Tag.TAG_LIST) {
            ListTag list = tag.getList("cooldowns", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag row = list.getCompound(i);
                try {
                    TargetKey key = new TargetKey(row.getString("dim"),
                            row.getInt("x"), row.getInt("y"), row.getInt("z"));
                    FailureCooldown.Reason reason = FailureCooldown.Reason.valueOf(row.getString("reason"));
                    int failures = Math.max(1, row.getInt("failures"));
                    long tick = Math.max(0L, row.getLong("tick"));
                    for (int n = 0; n < failures; n++) {
                        cooldowns.recordFailure(key, reason, Math.max(0L, row.getLong("world")), tick);
                    }
                } catch (RuntimeException ignored) {
                    // A damaged cooldown row is dropped. Corridors still load.
                }
            }
        }
        return new Bundle(corridors, refunds, targets, cooldowns);
    }

    private static ListTag writeRefunds(List<String> refunds) {
        ListTag list = new ListTag();
        if (refunds != null) {
            for (String item : refunds) {
                if (McNavMaterials.allowedCorridorItem(item)) {
                    list.add(net.minecraft.nbt.StringTag.valueOf(item));
                }
            }
        }
        return list;
    }

    private static ListTag writeCooldowns(FailureCooldown cooldowns) {
        ListTag list = new ListTag();
        if (cooldowns == null) {
            return list;
        }
        for (FailureCooldown.Entry entry : cooldowns.entries()) {
            CompoundTag row = new CompoundTag();
            row.putString("dim", entry.key().target().dimensionId());
            row.putInt("x", entry.key().target().x());
            row.putInt("y", entry.key().target().y());
            row.putInt("z", entry.key().target().z());
            row.putString("reason", entry.key().reason().name());
            row.putLong("world", entry.key().worldVersion());
            row.putInt("failures", entry.failures());
            row.putLong("tick", entry.startTick());
            list.add(row);
        }
        return list;
    }

    static CompoundTag writeCorridor(TemporaryAccess access) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", access.accessId());
        tag.putString("building", access.buildingId());
        tag.putString("dim", access.dimensionId());
        tag.putString("material", access.material().name());
        tag.putLong("version", access.ownershipVersion());
        tag.putLong("created", access.createdTick());
        tag.putString("state", access.state().name());
        tag.putString("invalid", access.invalidReason());
        tag.putBoolean("cancelled", access.state() == TemporaryAccess.State.REMOVED
                && access.removedCells().isEmpty());
        tag.putInt("removed", access.removedCells().size());
        ListTag cells = new ListTag();
        for (TemporaryAccess.Cell cell : access.cells()) {
            CompoundTag row = new CompoundTag();
            row.putInt("x", cell.pos().x());
            row.putInt("y", cell.pos().y());
            row.putInt("z", cell.pos().z());
            cells.add(row);
        }
        tag.put("cells", cells);
        ListTag refs = new ListTag();
        for (String ref : access.referencedTasks()) {
            refs.add(net.minecraft.nbt.StringTag.valueOf(ref));
        }
        tag.put("refs", refs);
        return tag;
    }

    static TemporaryAccess readCorridor(CompoundTag tag) {
        try {
            TemporaryAccess.Material material = TemporaryAccess.Material.valueOf(tag.getString("material"));
            if (!material.allowedForNewAccess() || McNavMaterials.forbiddenWoodItem(material.itemId())) {
                return null;
            }
            List<TemporaryAccess.Cell> cells = new ArrayList<>();
            ListTag rawCells = tag.getList("cells", Tag.TAG_COMPOUND);
            for (int i = 0; i < rawCells.size(); i++) {
                CompoundTag row = rawCells.getCompound(i);
                cells.add(new TemporaryAccess.Cell(
                        new GridPos(row.getInt("x"), row.getInt("y"), row.getInt("z")),
                        material.itemId()));
            }
            if (cells.isEmpty()) {
                return null;
            }
            TemporaryAccess access = TemporaryAccess.plan(
                    tag.getString("id"),
                    tag.getString("building"),
                    tag.getString("dim"),
                    material,
                    Math.max(0L, tag.getLong("version")),
                    Math.max(0L, tag.getLong("created")),
                    cells);
            TemporaryAccess.State target = TemporaryAccess.State.valueOf(tag.getString("state"));
            List<String> refs = new ArrayList<>();
            ListTag rawRefs = tag.getList("refs", Tag.TAG_STRING);
            for (int i = 0; i < rawRefs.size(); i++) {
                refs.add(rawRefs.getString(i));
            }
            replay(access, target, refs, tag.getInt("removed"), tag.getBoolean("cancelled"),
                    tag.getString("invalid"));
            return access;
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static void replay(
            TemporaryAccess access,
            TemporaryAccess.State target,
            List<String> refs,
            int removed,
            boolean cancelled,
            String invalidReason) {
        if (target == TemporaryAccess.State.REMOVED && cancelled) {
            access.cancelPlanned();
            return;
        }
        for (String ref : refs) {
            if (ref != null && !ref.isBlank() && access.state().acceptsNewReference()) {
                access.addReference(ref);
            }
        }
        if (target == TemporaryAccess.State.PLANNED) {
            return;
        }
        access.startBuilding();
        if (target == TemporaryAccess.State.BUILDING) {
            return;
        }
        if (target == TemporaryAccess.State.INVALID && (invalidReason == null || invalidReason.isBlank())) {
            invalidReason = "reloaded";
        }
        access.markAvailable();
        if (target == TemporaryAccess.State.AVAILABLE) {
            return;
        }
        if (target == TemporaryAccess.State.INVALID) {
            access.markInvalid(invalidReason);
            return;
        }
        access.requestDrain();
        if (target == TemporaryAccess.State.DRAINING) {
            return;
        }
        for (String ref : List.copyOf(access.referencedTasks())) {
            access.releaseReference(ref);
        }
        access.requestClear();
        int steps = Math.max(0, Math.min(removed, access.cellCount()));
        if (target == TemporaryAccess.State.REMOVED) {
            steps = access.cellCount();
        }
        for (int i = 0; i < steps; i++) {
            access.dismantleNext(cell -> false);
        }
    }

    public record Bundle(
            List<TemporaryAccess> corridors,
            List<String> refunds,
            BuildTargetRegistry targets,
            FailureCooldown cooldowns) {
    }
}
