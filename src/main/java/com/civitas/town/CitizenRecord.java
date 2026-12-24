package com.civitas.town;

import net.minecraft.nbt.CompoundTag;

import java.util.UUID;

/** A persisted, lightweight copy of an NPC's state, independent of chunk loading. */
public final class CitizenRecord {
    public UUID entityId;
    public String name;
    public String jobId = "";
    public UUID homeId;
    public int hunger = 80;
    public int energy = 80;
    /** R99 happiness 0–100. Persisted under the existing satisfaction NBT key. */
    public int satisfaction = 60;
    public String activity = "刚迁入";
    public long contribution;
    public boolean alive = true;
    public int variant;
    /** Personal savings, counted in yuan notes. Not carried inventory. */
    public int savings;
    /** R90 unpaid wages still owed by the town. Never negative. */
    public int wageArrears;
    /** R92 game time of the last successful relief grant; -1 if never relieved. */
    public long lastReliefTick = -1L;
    /** True after opening funds were rolled. Missing on saves that were zeroed at founding. */
    public boolean openingGranted;
    /** OWN = bought land home, RENT = inn lodging, empty = undecided. */
    public String tenure = "";
    /** Linked citizen (relative / friend / colleague). */
    public UUID relatedTo;
    /** relative | friend | colleague */
    public String relation = "";
    /** Desire to upgrade living standards (0-100), raised by nearby fine homes. */
    public int aspiration;
    public long lastRentDay = -1;
    /** R85 police post: the police station building this officer is bound to. */
    public UUID policeStationId;
    /** R85/R87/R88 police duty: patrol | standby | response | retreat | suspended | empty. */
    public String policeDuty = "";
    /** R85 reason while suspended. */
    public String policeNote = "";
    /** R85 game time when the current duty started. */
    public long policeSince = -1L;
    /** R85 current patrol waypoint index. */
    public int policePatrolIndex;
    /** R87 hostile entity this officer is intercepting; null when not responding. */
    public UUID policeTargetId;
    /** R87 duty to restore after a response ends: patrol | standby. */
    public String policeResumeDuty = "";
    /** R100 day-time when satisfaction first stayed at or below 25; -1 if recovered. */
    public long lowSatisfactionSince = -1L;
    /** R104 current leisure gathering place; null when not gathering. */
    public UUID gatherPlaceId;
    public long giftUntil;

    public CitizenRecord(UUID entityId, String name, int variant) {
        this.entityId = entityId;
        this.name = name;
        this.variant = variant;
    }

    public boolean rents() {
        return "RENT".equals(tenure);
    }

    public boolean owns() {
        return "OWN".equals(tenure);
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("entity", entityId);
        tag.putString("name", name);
        tag.putString("job", jobId == null ? "" : jobId);
        if (homeId != null) {
            tag.putUUID("home", homeId);
        }
        tag.putInt("hunger", hunger);
        tag.putInt("energy", energy);
        tag.putInt("satisfaction", satisfaction);
        tag.putString("activity", activity == null ? "" : activity);
        tag.putLong("contribution", contribution);
        tag.putBoolean("alive", alive);
        tag.putInt("variant", variant);
        tag.putInt("savings", Math.max(0, savings));
        tag.putInt("wageArrears", Math.max(0, wageArrears));
        tag.putLong("lastReliefTick", lastReliefTick);
        tag.putBoolean("openingGranted", openingGranted);
        tag.putString("tenure", tenure == null ? "" : tenure);
        if (relatedTo != null) {
            tag.putUUID("relatedTo", relatedTo);
        }
        tag.putString("relation", relation == null ? "" : relation);
        tag.putInt("aspiration", Math.max(0, Math.min(100, aspiration)));
        tag.putLong("lastRentDay", lastRentDay);
        if (policeStationId != null) {
            tag.putUUID("policeStation", policeStationId);
        }
        if (policeDuty != null && !policeDuty.isEmpty()) {
            tag.putString("policeDuty", policeDuty);
        }
        if (policeNote != null && !policeNote.isEmpty()) {
            tag.putString("policeNote", policeNote);
        }
        tag.putLong("policeSince", policeSince);
        tag.putInt("policePatrolIndex", Math.max(0, policePatrolIndex));
        if (policeTargetId != null) {
            tag.putUUID("policeTarget", policeTargetId);
        }
        if (policeResumeDuty != null && !policeResumeDuty.isEmpty()) {
            tag.putString("policeResumeDuty", policeResumeDuty);
        }
        tag.putLong("lowSatisfactionSince", lowSatisfactionSince);
        if (gatherPlaceId != null) {
            tag.putUUID("gatherPlace", gatherPlaceId);
        }
        if (giftUntil > 0) tag.putLong("giftUntil", giftUntil);
        return tag;
    }

    public static CitizenRecord load(CompoundTag tag) {
        CitizenRecord record = new CitizenRecord(tag.getUUID("entity"), tag.getString("name"), tag.getInt("variant"));
        record.jobId = tag.getString("job");
        record.homeId = tag.contains("home") ? tag.getUUID("home") : null;
        record.hunger = tag.getInt("hunger");
        record.energy = tag.getInt("energy");
        record.satisfaction = tag.getInt("satisfaction");
        record.activity = tag.getString("activity");
        record.contribution = tag.getLong("contribution");
        record.alive = !tag.contains("alive") || tag.getBoolean("alive");
        record.savings = tag.getInt("savings");
        record.wageArrears = tag.contains("wageArrears") ? Math.max(0, tag.getInt("wageArrears")) : 0;
        record.lastReliefTick = tag.contains("lastReliefTick") ? tag.getLong("lastReliefTick") : -1L;
        // tenure 必须先读出，下面的补发判断要用它识别"老市民"；否则读档时会误判为新市民并重复补发。
        record.tenure = tag.contains("tenure") ? tag.getString("tenure") : "";
        if (tag.contains("openingGranted")) {
            record.openingGranted = tag.getBoolean("openingGranted");
        } else if (record.savings > 0 || record.contribution > 0 || record.homeId != null
                || (record.tenure != null && !record.tenure.isEmpty())
                || (record.activity != null && record.activity.contains("启动资金"))) {
            // 旧档没有标记：只要有任何"已存在"迹象就视为已发放，不再重复补发。
            record.openingGranted = true;
        } else {
            // 旧档且没有任何发放痕迹：这是唯一一次补发，补发后标记并随 save() 写回 NBT。
            record.savings = TownEconomy.rollOpeningFunds();
            record.openingGranted = true;
            record.activity = "补发启动资金 " + record.savings + " 元";
        }
        record.relatedTo = tag.contains("relatedTo") ? tag.getUUID("relatedTo") : null;
        record.relation = tag.contains("relation") ? tag.getString("relation") : "";
        record.aspiration = tag.contains("aspiration") ? tag.getInt("aspiration") : 0;
        record.lastRentDay = tag.contains("lastRentDay") ? tag.getLong("lastRentDay") : -1L;
        record.policeStationId = tag.contains("policeStation") ? tag.getUUID("policeStation") : null;
        record.policeDuty = tag.contains("policeDuty") ? tag.getString("policeDuty") : "";
        record.policeNote = tag.contains("policeNote") ? tag.getString("policeNote") : "";
        record.policeSince = tag.contains("policeSince") ? tag.getLong("policeSince") : -1L;
        record.policePatrolIndex = tag.contains("policePatrolIndex") ? tag.getInt("policePatrolIndex") : 0;
        record.policeTargetId = tag.contains("policeTarget") ? tag.getUUID("policeTarget") : null;
        record.policeResumeDuty = tag.contains("policeResumeDuty") ? tag.getString("policeResumeDuty") : "";
        record.lowSatisfactionSince = tag.contains("lowSatisfactionSince") ? tag.getLong("lowSatisfactionSince") : -1L;
        record.gatherPlaceId = tag.contains("gatherPlace") ? tag.getUUID("gatherPlace") : null;
        record.giftUntil = tag.getLong("giftUntil");
        return record;
    }
}
