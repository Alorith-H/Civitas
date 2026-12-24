package com.civitas.town;

import net.minecraft.nbt.CompoundTag;

import java.util.UUID;

public final class Member {
    public enum Role {
        FOUNDER,
        OFFICIAL,
        CITIZEN;

        public boolean canManage() {
            return this == FOUNDER || this == OFFICIAL;
        }

        public String display() {
            return switch (this) {
                case FOUNDER -> "镇长";
                case OFFICIAL -> "官员";
                case CITIZEN -> "市民";
            };
        }
    }

    public UUID playerId;
    public String name;
    public Role role;
    public String jobId;
    public UUID homeId;
    public boolean autoHousing = true;
    public long contribution;
    public long joinedAt;
    public long lastGatheringDay = -1L;

    public Member(UUID playerId, String name, Role role) {
        this.playerId = playerId;
        this.name = name;
        this.role = role;
        this.jobId = "";
        this.homeId = null;
        this.contribution = 0L;
        this.joinedAt = 0L;
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("player", playerId);
        tag.putString("name", name);
        tag.putString("role", role.name());
        tag.putString("job", jobId == null ? "" : jobId);
        if (homeId != null) {
            tag.putUUID("home", homeId);
        }
        tag.putLong("contribution", contribution);
        tag.putLong("joined", joinedAt);
        if (!autoHousing) tag.putBoolean("manualHousing", true);
        if (lastGatheringDay >= 0) tag.putLong("lastGatheringDay", lastGatheringDay);
        return tag;
    }

    public static Member load(CompoundTag tag) {
        UUID id = tag.getUUID("player");
        Member.Role role;
        try {
            role = Member.Role.valueOf(tag.getString("role"));
        } catch (IllegalArgumentException ex) {
            role = Member.Role.CITIZEN;
        }
        Member member = new Member(id, tag.getString("name"), role);
        member.jobId = tag.getString("job");
        member.homeId = tag.contains("home") ? tag.getUUID("home") : null;
        member.contribution = tag.getLong("contribution");
        member.joinedAt = tag.getLong("joined");
        member.autoHousing = !tag.getBoolean("manualHousing");
        if (tag.contains("lastGatheringDay")) member.lastGatheringDay = tag.getLong("lastGatheringDay");
        return member;
    }
}
