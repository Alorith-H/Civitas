package com.civitas.city;

import net.minecraft.nbt.CompoundTag;

public final class BuildingHistoryEntry {
    public long tick;
    public String event;
    public String detail;

    public BuildingHistoryEntry(long tick, String event, String detail) {
        this.tick = tick;
        this.event = event == null ? "" : event;
        this.detail = detail == null ? "" : detail;
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putLong("tick", tick);
        tag.putString("event", event);
        tag.putString("detail", detail);
        return tag;
    }

    public static BuildingHistoryEntry load(CompoundTag tag) {
        return new BuildingHistoryEntry(tag.getLong("tick"),
                tag.getString("event"), tag.getString("detail"));
    }
}