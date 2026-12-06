package com.civitas.city;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A claimed slice of one building. Persisted so a reload keeps the same queue. */
public final class BuildTask {
    public String phase = "walls";
    public final List<Integer> steps = new ArrayList<>();
    public UUID claim;
    public long claimUntil;
    public boolean done;

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putString("phase", phase == null ? "walls" : phase);
        tag.putBoolean("done", done);
        tag.putLong("until", claimUntil);
        if (claim != null) {
            tag.putUUID("claim", claim);
        }
        ListTag list = new ListTag();
        for (int step : steps) {
            CompoundTag one = new CompoundTag();
            one.putInt("i", step);
            list.add(one);
        }
        tag.put("steps", list);
        return tag;
    }

    public static BuildTask load(CompoundTag tag) {
        BuildTask task = new BuildTask();
        task.phase = tag.getString("phase");
        task.done = tag.getBoolean("done");
        task.claimUntil = tag.getLong("until");
        if (tag.contains("claim")) {
            task.claim = tag.getUUID("claim");
        }
        for (var element : tag.getList("steps", 10)) {
            task.steps.add(((CompoundTag) element).getInt("i"));
        }
        return task;
    }
}
