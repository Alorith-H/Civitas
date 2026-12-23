package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.block.StationBlock;
import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * R85/R86 police career loop. A police post only exists while a real police station
 * building is complete/operational, not abandoned or destroyed, and its real
 * {@code civitas:police_station} anchor block is still in the world. Only then
 * are real registered citizens assigned the {@code civitas:police} job, bound to
 * that station and put on standby (inside, next to the station desk) or patrol
 * (walking the real station front). Otherwise every police officer is suspended
 * and no police activity is produced.
 *
 * <p>R86: a station with capacity &gt; 1 can bind several officers at once. Each
 * officer keeps a distinct patrol/standby slot so they do not all walk to the
 * same waypoint. Upgrading an operational station expands capacity without
 * resetting officers already on duty. Removing, disabling or demolishing the
 * station suspends its officers; a later operational station can take them back.</p>
 *
 * <p>R87: an on-duty officer detects a nearby hostile {@link Enemy} inside a
 * bounded radius around the station and town, switches to an explicit response
 * duty, walks to the threat and deals real melee damage until the threat is
 * dead or leaves the leash. Suspended officers never intercept. After a reload
 * a missing or dead target returns the officer to patrol/standby.</p>
 *
 * <p>R88: several officers at one station prefer distinct unclaimed threats and
 * only assist when every nearby threat is already claimed. A threat that leaves
 * the leash ends the intercept. Low health makes the officer retreat to the
 * station and recover gradually before re-engaging. A dead officer releases the
 * station slot so reconcile can hire a replacement. A living in-leash target
 * survives save/reload and the intercept continues.</p>
 *
 * <p>The job, station binding, duty state and patrol index live on the persisted
 * {@link CitizenRecord}; {@link #reconcile} re-derives them from the real world
 * after a reload, so a stale saved duty can never outlive its station.</p>
 */
public final class PoliceDuty {
    public static final String POLICE_JOB = "civitas:police";
    public static final String DUTY_PATROL = "patrol";
    public static final String DUTY_STANDBY = "standby";
    public static final String DUTY_RESPONSE = "response";
    public static final String DUTY_RETREAT = "retreat";
    public static final String DUTY_SUSPENDED = "suspended";
    /** Detection radius around the station anchor, in blocks. */
    public static final double DETECT_RADIUS = 20.0D;
    /** Chase leash around the station anchor; officers do not pursue beyond this. */
    public static final double LEASH_RADIUS = 28.0D;
    /** Combat health at or below this value starts a retreat. */
    public static final float LOW_HP = 8.0F;
    /** Retreat ends and intercept may resume at or above this health. */
    public static final float REENGAGE_HP = 14.0F;
    private static final double MELEE_REACH_SQR = 9.0D;
    private static final long ATTACK_COOLDOWN_TICKS = 20L;
    private static final long RECOVER_INTERVAL_TICKS = 20L;
    private static final float RECOVER_AMOUNT = 1.0F;

    /** Local blueprint cells: standby spots inside next to the desk, patrol loop in front of the doors. */
    private static final int[][] STANDBY_CELLS = {{10, 1, 5}, {9, 1, 5}, {11, 1, 5}, {10, 1, 6}};
    private static final int[][] PATROL_CELLS = {{4, 1, 8}, {16, 1, 8}, {16, 1, 9}, {4, 1, 9}};
    private static final long STANDBY_TICKS = 160L;
    private static final long PATROL_TICKS = 600L;
    private static final long PATROL_STEP_TICKS = 30L;
    private static final double ARRIVE_DISTANCE_SQR = 2.25D;

    private static final Map<UUID, Long> LAST_MOVE = new HashMap<>();
    private static final Map<UUID, Long> LAST_ATTACK = new HashMap<>();

    private PoliceDuty() {
    }

    public static boolean isPolice(CitizenRecord record) {
        return record != null && POLICE_JOB.equals(record.jobId);
    }

    /** Why a police station does not provide posts; {@code null} when it is enabled. */
    public static String disabledReason(ServerLevel level, BuildingInstance building) {
        if (building == null || !BuildingType.isKind(building.typeId, "police_station")) {
            return "不是警察局";
        }
        if (building.status == BuildingStatus.ABANDONED || building.status == BuildingStatus.DESTROYED) {
            return "警察局已停用";
        }
        if (!building.isOperational()) {
            return "警察局未完工";
        }
        BlockPos anchor = building.anchorPos();
        if (!level.isLoaded(anchor)) {
            return null; // Not observable right now; keep the saved state instead of guessing.
        }
        BlockState state = level.getBlockState(anchor);
        if (!(state.getBlock() instanceof StationBlock station) || !"police".equals(station.kind())) {
            return "警察局值班台缺失";
        }
        return null;
    }

    public static boolean isEnabled(ServerLevel level, BuildingInstance building) {
        return building != null && BuildingType.isKind(building.typeId, "police_station")
                && disabledReason(level, building) == null;
    }

    public static int capacity(BuildingInstance building) {
        BuildingType type = building == null ? null : building.type();
        if (type == null) {
            return 1;
        }
        var jobs = type.effectiveJobs(building.level);
        for (var entry : jobs.entrySet()) {
            if (POLICE_JOB.equals(entry.getKey().toString())) {
                return Math.max(0, entry.getValue());
            }
        }
        return 1;
    }

    public static BlockPos standbyPos(BuildingInstance station) {
        return standbyPos(station, 0);
    }

    public static BlockPos standbyPos(BuildingInstance station, int slot) {
        int[] cell = STANDBY_CELLS[Math.floorMod(slot, STANDBY_CELLS.length)];
        return TownStructures.worldPos(station, cell[0], cell[1], cell[2]);
    }

    public static int standbyPointCount() {
        return STANDBY_CELLS.length;
    }

    public static BlockPos patrolPos(BuildingInstance station, int index) {
        int[] cell = PATROL_CELLS[Math.floorMod(index, PATROL_CELLS.length)];
        return TownStructures.worldPos(station, cell[0], cell[1], cell[2]);
    }

    public static int patrolPointCount() {
        return PATROL_CELLS.length;
    }

    private static List<BuildingInstance> stations(Town town) {
        List<BuildingInstance> result = new ArrayList<>();
        for (BuildingInstance building : town.buildings.values()) {
            if (building != null && BuildingType.isKind(building.typeId, "police_station")) {
                result.add(building);
            }
        }
        result.sort(Comparator.comparing(b -> b.id.toString()));
        return result;
    }

    private static void suspend(CitizenRecord record, String reason) {
        if (!DUTY_SUSPENDED.equals(record.policeDuty) || !reason.equals(record.policeNote)) {
            record.policeDuty = DUTY_SUSPENDED;
            record.policeNote = reason;
        }
        record.policeSince = -1L;
        clearResponse(record);
        record.activity = "警察停职：" + reason;
    }

    private static void setDuty(CitizenRecord record, String duty, long now) {
        record.policeDuty = duty;
        record.policeSince = now;
        record.policeNote = "";
        if (!DUTY_RESPONSE.equals(duty) && !DUTY_RETREAT.equals(duty)) {
            clearResponse(record);
        }
    }

    private static void clearResponse(CitizenRecord record) {
        record.policeTargetId = null;
        record.policeResumeDuty = "";
    }

    private static boolean activeDuty(String duty) {
        return DUTY_PATROL.equals(duty) || DUTY_STANDBY.equals(duty)
                || DUTY_RESPONSE.equals(duty) || DUTY_RETREAT.equals(duty);
    }

    /**
     * Re-derives assignments and duty states from real buildings, anchor blocks
     * and citizen records. Safe to call every tick and right after loading.
     */
    public static void reconcile(ServerLevel level, Town town, long now) {
        if (level == null || town == null) {
            return;
        }
        boolean changed = releaseDeadOfficerSlots(town);
        List<BuildingInstance> stations = stations(town);
        Map<UUID, BuildingInstance> enabled = new LinkedHashMap<>();
        for (BuildingInstance station : stations) {
            if (isEnabled(level, station)) {
                enabled.put(station.id, station);
            }
        }

        List<CitizenRecord> officers = new ArrayList<>();
        for (CitizenRecord record : town.aliveCitizens()) {
            if (isPolice(record)) {
                officers.add(record);
            }
        }
        officers.sort(Comparator.comparing(r -> r.entityId.toString()));

        // 1. Validate existing officers against their real station.
        Map<UUID, Integer> assigned = new HashMap<>();
        List<CitizenRecord> unbound = new ArrayList<>();
        for (CitizenRecord record : officers) {
            BuildingInstance station = record.policeStationId == null ? null : town.buildings.get(record.policeStationId);
            String reason;
            if (enabled.isEmpty()) {
                reason = stations.isEmpty() ? "城镇没有警察局" : disabledReasonOfAny(level, stations);
            } else if (station == null || !BuildingType.isKind(station.typeId, "police_station")) {
                reason = null; // rebind below
                unbound.add(record);
                continue;
            } else if (!enabled.containsKey(station.id)) {
                unbound.add(record); // own station disabled: move to another enabled station if any
                continue;
            } else {
                int used = assigned.getOrDefault(station.id, 0);
                if (used < capacity(station)) {
                    assigned.put(station.id, used + 1);
                    if (!activeDuty(record.policeDuty)) {
                        setDuty(record, DUTY_STANDBY, now);
                        changed = true;
                    } else if ((DUTY_RESPONSE.equals(record.policeDuty) || DUTY_RETREAT.equals(record.policeDuty))
                            && (record.policeResumeDuty == null || record.policeResumeDuty.isBlank())) {
                        record.policeResumeDuty = DUTY_STANDBY;
                        changed = true;
                    }
                    continue;
                }
                unbound.add(record); // over capacity: try another enabled station
                continue;
            }
            if (!DUTY_SUSPENDED.equals(record.policeDuty) || !reason.equals(record.policeNote)) {
                changed = true;
            }
            suspend(record, reason);
        }

        // 2. Bind unbound officers to an enabled station with a free post.
        for (CitizenRecord record : unbound) {
            BuildingInstance target = freeStation(enabled, assigned);
            if (target == null) {
                String reason = enabled.isEmpty() ? disabledReasonOfAny(level, stations) : "警察局岗位已满";
                if (!DUTY_SUSPENDED.equals(record.policeDuty) || !reason.equals(record.policeNote)) {
                    changed = true;
                }
                suspend(record, reason);
                continue;
            }
            record.policeStationId = target.id;
            assigned.put(target.id, assigned.getOrDefault(target.id, 0) + 1);
            setDuty(record, DUTY_STANDBY, now);
            record.policePatrolIndex = staggeredIndex(town, target, record);
            changed = true;
            Civitas.LOGGER.info("POLICE bind officer={} station={} slot={}",
                    record.name, target.id, record.policePatrolIndex);
        }

        // 3. Hire real unemployed citizens only while an enabled station has a free post.
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.jobId != null && !record.jobId.isBlank()) {
                continue;
            }
            BuildingInstance target = freeStation(enabled, assigned);
            if (target == null) {
                break;
            }
            record.jobId = POLICE_JOB;
            record.policeStationId = target.id;
            setDuty(record, DUTY_STANDBY, now);
            record.policePatrolIndex = staggeredIndex(town, target, record);
            record.activity = "接取工作：警察";
            assigned.put(target.id, assigned.getOrDefault(target.id, 0) + 1);
            CitizenEntity entity = entity(level, record);
            if (entity != null) {
                entity.setJobId(POLICE_JOB);
                entity.setActivity(record.activity);
            }
            changed = true;
            Civitas.LOGGER.info("POLICE assign officer={} station={} capacity={} slot={}",
                    record.name, target.id, capacity(target), record.policePatrolIndex);
        }

        // 4. Keep the loaded entity job in sync with the persisted record.
        for (CitizenRecord record : town.aliveCitizens()) {
            if (!isPolice(record)) {
                if (record.policeStationId != null || (record.policeDuty != null && !record.policeDuty.isEmpty())
                        || record.policeTargetId != null) {
                    record.policeStationId = null;
                    record.policeDuty = "";
                    record.policeNote = "";
                    record.policeSince = -1L;
                    clearResponse(record);
                    changed = true;
                }
                continue;
            }
            CitizenEntity entity = entity(level, record);
            if (entity != null && !POLICE_JOB.equals(entity.jobId())) {
                entity.setJobId(POLICE_JOB);
            }
        }
        if (changed) {
            TownManager.markDirty(level);
        }
    }

    private static String disabledReasonOfAny(ServerLevel level, List<BuildingInstance> stations) {
        String reason = "城镇没有警察局";
        for (BuildingInstance station : stations) {
            String r = disabledReason(level, station);
            if (r != null) {
                reason = r;
            }
        }
        return reason;
    }

    private static BuildingInstance freeStation(Map<UUID, BuildingInstance> enabled, Map<UUID, Integer> assigned) {
        for (BuildingInstance station : enabled.values()) {
            if (assigned.getOrDefault(station.id, 0) < capacity(station)) {
                return station;
            }
        }
        return null;
    }

    private static CitizenEntity entity(ServerLevel level, CitizenRecord record) {
        return level.getEntity(record.entityId) instanceof CitizenEntity citizen ? citizen : null;
    }

    public static boolean onDuty(CitizenRecord record) {
        return isPolice(record) && activeDuty(record.policeDuty);
    }

    /** On-duty officers at an enabled station are paid; suspended officers are not. */
    public static boolean eligibleForWage(ServerLevel level, Town town, CitizenRecord record) {
        if (!onDuty(record) || town == null) {
            return false;
        }
        BuildingInstance station = record.policeStationId == null ? null : town.buildings.get(record.policeStationId);
        return station != null && isEnabled(level, station);
    }

    /**
     * Drives one police officer for this tick: standby officers stay inside next
     * to the station desk, patrol officers walk the station front loop. Duty
     * alternates on persisted game-time stamps so a reload keeps the same duty.
     */
    public static void drive(ServerLevel level, Town town, CitizenEntity citizen, long now) {
        CitizenRecord record = town.citizens.get(citizen.getUUID());
        if (record == null || !isPolice(record)) {
            return;
        }
        if (!onDuty(record)) {
            String note = record.policeNote == null || record.policeNote.isBlank() ? "没有启用的警察局" : record.policeNote;
            citizen.setActivity("警察停职：" + note);
            record.activity = citizen.activity();
            citizen.getNavigation().stop();
            return;
        }
        BuildingInstance station = record.policeStationId == null ? null : town.buildings.get(record.policeStationId);
        if (station == null || !isEnabled(level, station)) {
            return; // reconcile will suspend on its next pass
        }
        if (record.policeSince < 0L || record.policeSince > now) {
            record.policeSince = now;
        }
        recoverResponse(level, town, record, station, now);
        if (citizen.getHealth() <= LOW_HP && (DUTY_RESPONSE.equals(record.policeDuty)
                || DUTY_PATROL.equals(record.policeDuty) || DUTY_STANDBY.equals(record.policeDuty)
                || DUTY_RETREAT.equals(record.policeDuty))) {
            beginRetreat(record, now);
        }
        if (DUTY_RETREAT.equals(record.policeDuty)) {
            retreat(level, town, citizen, record, station, now);
            if (DUTY_RETREAT.equals(record.policeDuty)) {
                return;
            }
        }
        // After a fight an officer can sit between 8 and 14 HP: not low enough
        // to retreat, but not ready to pick a new threat. Recover at the station first.
        if (!DUTY_RESPONSE.equals(record.policeDuty) && citizen.getHealth() < REENGAGE_HP) {
            int recoverSlot = officerSlot(town, station, record);
            BlockPos recoverSpot = standbyPos(station, recoverSlot);
            walk(citizen, recoverSpot, now, false);
            recoverAtStation(citizen, record, station, recoverSlot, now);
            if (citizen.getHealth() < REENGAGE_HP) {
                return;
            }
        }
        if (!DUTY_RESPONSE.equals(record.policeDuty) && citizen.getHealth() >= REENGAGE_HP) {
            LivingEntity threat = findThreat(level, town, station, citizen);
            if (threat != null) {
                beginResponse(record, threat, now);
                TownManager.markDirty(level);
                Civitas.LOGGER.info("POLICE response officer={} station={} target={} {}",
                        record.name, station.id, threat.getType().toShortString(), threat.getUUID());
            }
        }
        if (DUTY_RESPONSE.equals(record.policeDuty)) {
            if (citizen.getHealth() <= LOW_HP) {
                beginRetreat(record, now);
                retreat(level, town, citizen, record, station, now);
                return;
            }
            intercept(level, town, citizen, record, station, now);
            if (DUTY_RESPONSE.equals(record.policeDuty)) {
                return;
            }
        }
        long elapsed = now - record.policeSince;
        int slot = officerSlot(town, station, record);
        if (DUTY_STANDBY.equals(record.policeDuty) && elapsed >= STANDBY_TICKS) {
            setDuty(record, DUTY_PATROL, now);
            record.policePatrolIndex = Math.floorMod(slot, PATROL_CELLS.length);
            TownManager.markDirty(level);
            Civitas.LOGGER.info("POLICE duty officer={} standby->patrol station={} slot={}",
                    record.name, station.id, record.policePatrolIndex);
        } else if (DUTY_PATROL.equals(record.policeDuty) && elapsed >= PATROL_TICKS) {
            setDuty(record, DUTY_STANDBY, now);
            TownManager.markDirty(level);
            Civitas.LOGGER.info("POLICE duty officer={} patrol->standby station={}", record.name, station.id);
        }
        String stationName = stationLabel(station);
        if (DUTY_STANDBY.equals(record.policeDuty)) {
            BlockPos spot = standbyPos(station, slot);
            citizen.setActivity("警察局待命（" + stationName + "）");
            record.activity = citizen.activity();
            walk(citizen, spot, now, false);
        } else {
            BlockPos point = patrolPos(station, record.policePatrolIndex);
            citizen.setActivity("巡逻中（" + stationName + "）");
            record.activity = citizen.activity();
            boolean arrived = citizen.distanceToSqr(point.getX() + 0.5D, point.getY(), point.getZ() + 0.5D)
                    <= ARRIVE_DISTANCE_SQR;
            if (arrived) {
                record.policePatrolIndex = Math.floorMod(record.policePatrolIndex + 1, PATROL_CELLS.length);
                point = patrolPos(station, record.policePatrolIndex);
                TownManager.markDirty(level);
                Civitas.LOGGER.info("POLICE patrol officer={} reached point -> next {} {}",
                        record.name, record.policePatrolIndex, point.toShortString());
            }
            walk(citizen, point, now, true);
        }
    }

    private static void walk(CitizenEntity citizen, BlockPos target, long now, boolean patrol) {
        double dist = citizen.distanceToSqr(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D);
        if (dist <= ARRIVE_DISTANCE_SQR) {
            if (!patrol) {
                citizen.getNavigation().stop();
            }
            return;
        }
        long last = LAST_MOVE.getOrDefault(citizen.getUUID(), Long.MIN_VALUE);
        if (last != Long.MIN_VALUE && now - last < (patrol ? 5L : 20L) && !citizen.getNavigation().isDone()) {
            return;
        }
        LAST_MOVE.put(citizen.getUUID(), now);
        citizen.getNavigation().moveTo(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D, 0.6D);
    }

    public static String stationLabel(BuildingInstance station) {
        String name = station.customName != null && !station.customName.isBlank()
                ? station.customName : station.typeName();
        return name + " Lv." + station.level + " @" + station.anchorPos().toShortString();
    }

    /** Player-facing line for {@code /civitas citizens}; empty for non-police citizens. */
    public static String overviewLine(ServerLevel level, Town town, CitizenRecord record) {
        if (!isPolice(record)) {
            return "";
        }
        BuildingInstance station = record.policeStationId == null ? null : town.buildings.get(record.policeStationId);
        String duty = switch (record.policeDuty == null ? "" : record.policeDuty) {
            case DUTY_PATROL -> "巡逻";
            case DUTY_STANDBY -> "待命";
            case DUTY_RESPONSE -> "拦截";
            case DUTY_RETREAT -> "撤退休整";
            case DUTY_SUSPENDED -> "停职";
            default -> "待分配";
        };
        String stationText;
        if (station == null) {
            stationText = "无";
        } else {
            String reason = level == null ? null : disabledReason(level, station);
            stationText = stationLabel(station) + (reason == null ? "" : "（" + reason + "）");
        }
        String line = "§9警察岗位=" + duty + " §9所属警察局=" + stationText;
        if (DUTY_PATROL.equals(record.policeDuty)) {
            line += " §9巡逻点=" + record.policePatrolIndex;
        }
        if ((DUTY_RESPONSE.equals(record.policeDuty) || DUTY_RETREAT.equals(record.policeDuty))
                && record.policeTargetId != null) {
            line += " §9目标=" + record.policeTargetId.toString().substring(0, 8);
        }
        if (DUTY_SUSPENDED.equals(record.policeDuty) && record.policeNote != null && !record.policeNote.isBlank()) {
            line += " §9原因=" + record.policeNote;
        }
        return line;
    }

    /** Station block right-click summary. */
    public static String stationStatus(ServerLevel level, Town town, BuildingInstance station) {
        String reason = disabledReason(level, station);
        int officers = 0;
        int patrol = 0;
        int standby = 0;
        int response = 0;
        int retreat = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (isPolice(record) && station.id.equals(record.policeStationId)) {
                officers++;
                if (DUTY_PATROL.equals(record.policeDuty)) patrol++;
                if (DUTY_STANDBY.equals(record.policeDuty)) standby++;
                if (DUTY_RESPONSE.equals(record.policeDuty)) response++;
                if (DUTY_RETREAT.equals(record.policeDuty)) retreat++;
            }
        }
        if (reason != null) {
            return "§7警察局：未启用（" + reason + "），不提供警察岗位";
        }
        return "§9警察局：运营中，岗位 " + officers + "/" + capacity(station)
                + "，巡逻 " + patrol + "，待命 " + standby + "，拦截 " + response
                + "，撤退 " + retreat;
    }

    /** Dead officers must not keep a station slot; reconcile can then hire a replacement. */
    private static boolean releaseDeadOfficerSlots(Town town) {
        boolean changed = false;
        for (CitizenRecord record : town.citizens.values()) {
            if (record == null || record.alive) {
                continue;
            }
            if (record.policeStationId != null || (record.policeDuty != null && !record.policeDuty.isEmpty())
                    || record.policeTargetId != null) {
                record.policeStationId = null;
                record.policeDuty = "";
                record.policeNote = "";
                record.policeSince = -1L;
                clearResponse(record);
                changed = true;
                Civitas.LOGGER.info("POLICE death-release officer={}", record.name);
            }
        }
        return changed;
    }

    /**
     * After a reload, a saved response is kept only while the original threat is
     * still alive and inside the station/town leash. Otherwise the officer
     * returns to the duty they held before intercepting.
     */
    private static void recoverResponse(ServerLevel level, Town town, CitizenRecord record,
                                        BuildingInstance station, long now) {
        if (!DUTY_RESPONSE.equals(record.policeDuty) && !DUTY_RETREAT.equals(record.policeDuty)) {
            return;
        }
        LivingEntity target = resolveTarget(level, record);
        if (target != null && stillThreatening(level, town, station, target)) {
            return;
        }
        if (DUTY_RETREAT.equals(record.policeDuty)) {
            record.policeTargetId = null;
            TownManager.markDirty(level);
            return;
        }
        endResponse(record, now);
        TownManager.markDirty(level);
        Civitas.LOGGER.info("POLICE response-end officer={} reason=target-gone resume={}",
                record.name, record.policeDuty);
    }

    private static void beginRetreat(CitizenRecord record, long now) {
        if (DUTY_RETREAT.equals(record.policeDuty)) {
            return;
        }
        String resume = DUTY_PATROL.equals(record.policeDuty) ? DUTY_PATROL
                : DUTY_RESPONSE.equals(record.policeDuty) && DUTY_PATROL.equals(record.policeResumeDuty)
                ? DUTY_PATROL : (record.policeResumeDuty == null || record.policeResumeDuty.isBlank()
                ? DUTY_STANDBY : record.policeResumeDuty);
        UUID target = record.policeTargetId;
        record.policeResumeDuty = DUTY_PATROL.equals(resume) ? DUTY_PATROL : DUTY_STANDBY;
        setDuty(record, DUTY_RETREAT, now);
        record.policeTargetId = target;
        record.policeResumeDuty = DUTY_PATROL.equals(resume) ? DUTY_PATROL : DUTY_STANDBY;
        Civitas.LOGGER.info("POLICE retreat officer={} hp-low resume={} target={}",
                record.name, record.policeResumeDuty, target);
    }

    private static void retreat(ServerLevel level, Town town, CitizenEntity citizen,
                                CitizenRecord record, BuildingInstance station, long now) {
        String stationName = stationLabel(station);
        citizen.setActivity("撤退休整（" + stationName + "）");
        record.activity = citizen.activity();
        int slot = officerSlot(town, station, record);
        BlockPos spot = standbyPos(station, slot);
        walk(citizen, spot, now, false);
        recoverAtStation(citizen, record, station, slot, now);
        if (citizen.getHealth() < REENGAGE_HP) {
            return;
        }
        LivingEntity target = resolveTarget(level, record);
        if (target != null && stillThreatening(level, town, station, target)) {
            beginResponse(record, target, now);
            TownManager.markDirty(level);
            Civitas.LOGGER.info("POLICE reengage officer={} target={} health={}",
                    record.name, target.getUUID(), citizen.getHealth());
            return;
        }
        endResponse(record, now);
        TownManager.markDirty(level);
        Civitas.LOGGER.info("POLICE retreat-end officer={} resume={} health={}",
                record.name, record.policeDuty, citizen.getHealth());
    }

    private static void recoverAtStation(CitizenEntity citizen, CitizenRecord record,
                                         BuildingInstance station, int slot, long now) {
        BlockPos spot = standbyPos(station, slot);
        boolean atStation = citizen.distanceToSqr(spot.getX() + 0.5D, spot.getY(), spot.getZ() + 0.5D) <= 9.0D
                || citizen.distanceToSqr(station.anchorPos().getX() + 0.5D, citizen.getY(),
                station.anchorPos().getZ() + 0.5D) <= 16.0D;
        if (atStation && citizen.getHealth() < citizen.getMaxHealth()
                && now % RECOVER_INTERVAL_TICKS == 0L) {
            float before = citizen.getHealth();
            citizen.heal(RECOVER_AMOUNT);
            Civitas.LOGGER.info("POLICE recover officer={} health {} -> {}",
                    record.name, before, citizen.getHealth());
        }
    }

    private static void beginResponse(CitizenRecord record, LivingEntity threat, long now) {
        String resume = DUTY_PATROL.equals(record.policeDuty) ? DUTY_PATROL : DUTY_STANDBY;
        record.policeResumeDuty = resume;
        record.policeTargetId = threat.getUUID();
        setDuty(record, DUTY_RESPONSE, now);
        record.policeTargetId = threat.getUUID();
        record.policeResumeDuty = resume;
    }

    private static void endResponse(CitizenRecord record, long now) {
        String resume = DUTY_PATROL.equals(record.policeResumeDuty) ? DUTY_PATROL : DUTY_STANDBY;
        clearResponse(record);
        setDuty(record, resume, now);
    }

    private static void intercept(ServerLevel level, Town town, CitizenEntity citizen,
                                  CitizenRecord record, BuildingInstance station, long now) {
        LivingEntity target = resolveTarget(level, record);
        if (target == null || !stillThreatening(level, town, station, target)) {
            UUID resolved = record.policeTargetId;
            endResponse(record, now);
            TownManager.markDirty(level);
            if (resolved != null) {
                TownChronicle.record(level, town, "police",
                        "police:" + record.entityId + ":" + resolved,
                        "警察 " + record.name + " 结束拦截");
            }
            Civitas.LOGGER.info("POLICE response-end officer={} reason=cleared-or-left resume={}",
                    record.name, record.policeDuty);
            return;
        }
        String stationName = stationLabel(station);
        citizen.setActivity("拦截威胁（" + stationName + "）");
        record.activity = citizen.activity();
        citizen.getLookControl().setLookAt(target, 30.0F, 30.0F);
        BlockPos stationPos = station.anchorPos();
        double officerLeash = citizen.distanceToSqr(stationPos.getX() + 0.5D, citizen.getY(), stationPos.getZ() + 0.5D);
        if (officerLeash > LEASH_RADIUS * LEASH_RADIUS) {
            walk(citizen, stationPos, now, true);
            return;
        }
        if (citizen.distanceToSqr(target) <= MELEE_REACH_SQR && citizen.hasLineOfSight(target)) {
            citizen.getNavigation().stop();
            long last = LAST_ATTACK.getOrDefault(citizen.getUUID(), Long.MIN_VALUE);
            if (last == Long.MIN_VALUE || now - last >= ATTACK_COOLDOWN_TICKS) {
                LAST_ATTACK.put(citizen.getUUID(), now);
                boolean hit = citizen.doHurtTarget(target);
                citizen.swing(InteractionHand.MAIN_HAND);
                Civitas.LOGGER.info("POLICE melee officer={} target={} hit={} health={}",
                        record.name, target.getUUID(), hit, target.getHealth());
            }
            return;
        }
        walkToward(citizen, target, now);
    }

    private static LivingEntity resolveTarget(ServerLevel level, CitizenRecord record) {
        if (record.policeTargetId == null) {
            return null;
        }
        return level.getEntity(record.policeTargetId) instanceof LivingEntity living ? living : null;
    }

    private static LivingEntity findThreat(ServerLevel level, Town town, BuildingInstance station, CitizenEntity officer) {
        BlockPos anchor = station.anchorPos();
        AABB box = new AABB(anchor).inflate(DETECT_RADIUS);
        java.util.Set<UUID> claimed = claimedThreats(town, station, officer.getUUID());
        LivingEntity bestUnclaimed = null;
        LivingEntity bestAny = null;
        double bestUnclaimedDist = Double.MAX_VALUE;
        double bestAnyDist = Double.MAX_VALUE;
        for (LivingEntity candidate : level.getEntitiesOfClass(LivingEntity.class, box, e -> isHostileThreat(e))) {
            if (!inDetectRange(town, station, candidate)) {
                continue;
            }
            double dist = officer.distanceToSqr(candidate);
            if (dist < bestAnyDist) {
                bestAnyDist = dist;
                bestAny = candidate;
            }
            if (!claimed.contains(candidate.getUUID()) && dist < bestUnclaimedDist) {
                bestUnclaimedDist = dist;
                bestUnclaimed = candidate;
            }
        }
        return bestUnclaimed != null ? bestUnclaimed : bestAny;
    }

    private static java.util.Set<UUID> claimedThreats(Town town, BuildingInstance station, UUID self) {
        java.util.Set<UUID> claimed = new java.util.HashSet<>();
        if (town == null || station == null) {
            return claimed;
        }
        for (CitizenRecord other : town.aliveCitizens()) {
            if (!isPolice(other) || !station.id.equals(other.policeStationId) || other.entityId.equals(self)) {
                continue;
            }
            if ((DUTY_RESPONSE.equals(other.policeDuty) || DUTY_RETREAT.equals(other.policeDuty))
                    && other.policeTargetId != null) {
                claimed.add(other.policeTargetId);
            }
        }
        return claimed;
    }

    public static boolean isHostileThreat(LivingEntity entity) {
        return entity != null && entity.isAlive() && !entity.isRemoved()
                && entity instanceof Enemy
                && !(entity instanceof CitizenEntity);
    }

    public static boolean inDetectRange(Town town, BuildingInstance station, LivingEntity threat) {
        if (town == null || station == null || threat == null) {
            return false;
        }
        BlockPos anchor = station.anchorPos();
        double stationDist = threat.distanceToSqr(anchor.getX() + 0.5D, threat.getY(), anchor.getZ() + 0.5D);
        if (stationDist > DETECT_RADIUS * DETECT_RADIUS) {
            return false;
        }
        if (town.center != null) {
            double townDist = threat.distanceToSqr(town.center.getX() + 0.5D, threat.getY(), town.center.getZ() + 0.5D);
            double radius = Math.max(town.radius, DETECT_RADIUS);
            if (townDist > radius * radius) {
                return false;
            }
        }
        return true;
    }

    public static boolean stillThreatening(ServerLevel level, Town town, BuildingInstance station, LivingEntity threat) {
        if (!isHostileThreat(threat) || station == null) {
            return false;
        }
        if (level != null && threat.level() != level) {
            return false;
        }
        BlockPos anchor = station.anchorPos();
        double stationDist = threat.distanceToSqr(anchor.getX() + 0.5D, threat.getY(), anchor.getZ() + 0.5D);
        if (stationDist > LEASH_RADIUS * LEASH_RADIUS) {
            return false;
        }
        if (town != null && town.center != null) {
            double townDist = threat.distanceToSqr(town.center.getX() + 0.5D, threat.getY(), town.center.getZ() + 0.5D);
            double radius = Math.max(town.radius, LEASH_RADIUS);
            if (townDist > radius * radius) {
                return false;
            }
        }
        return true;
    }

    private static void walkToward(CitizenEntity citizen, LivingEntity target, long now) {
        long last = LAST_MOVE.getOrDefault(citizen.getUUID(), Long.MIN_VALUE);
        if (last != Long.MIN_VALUE && now - last < 5L && !citizen.getNavigation().isDone()) {
            return;
        }
        LAST_MOVE.put(citizen.getUUID(), now);
        citizen.getNavigation().moveTo(target, 1.0D);
    }

    /**
     * Stable slot of this officer among living police bound to the same station.
     * UUID order keeps the slot the same across save/reload.
     */
    public static int officerSlot(Town town, BuildingInstance station, CitizenRecord record) {
        if (town == null || station == null || record == null) {
            return 0;
        }
        List<CitizenRecord> bound = new ArrayList<>();
        for (CitizenRecord other : town.aliveCitizens()) {
            if (isPolice(other) && station.id.equals(other.policeStationId)) {
                bound.add(other);
            }
        }
        bound.sort(Comparator.comparing(r -> r.entityId.toString()));
        for (int i = 0; i < bound.size(); i++) {
            if (record.entityId.equals(bound.get(i).entityId)) {
                return i;
            }
        }
        return 0;
    }

    private static int staggeredIndex(Town town, BuildingInstance station, CitizenRecord record) {
        return Math.floorMod(officerSlot(town, station, record), PATROL_CELLS.length);
    }
}
