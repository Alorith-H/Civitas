package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * R102 persisted pairwise citizen relationships. Reuses the existing
 * {@link CitizenRecord#relatedTo}/{@link CitizenRecord#relation} kinship
 * link for housing only; scores live on the town so every pair can be stored.
 *
 * <p>Deterministic sources, evaluated on the town tick:</p>
 * <ul>
 *   <li>shared assigned house {@code +2}</li>
 *   <li>same workplace building, or the same job when neither has a workplace yet {@code +2}</li>
 *   <li>both idle/social within {@link #IDLE_RADIUS} {@code +1}</li>
 *   <li>overcrowded shared house {@code -2} instead of the housing gain (rival source)</li>
 *   <li>overstaffed shared workplace {@code -2} instead of the workplace gain (rival source)</li>
 * </ul>
 * Daily gain/loss caps keep scores from exploding. Pairs with no interaction
 * decay 1 toward 0 each evaluation.
 */
public final class CitizenRelations {
    public static final int MIN = -100;
    public static final int MAX = 100;
    public static final int FRIEND_THRESHOLD = 40;
    public static final int RIVAL_THRESHOLD = -40;
    public static final int DAILY_GAIN_CAP = 8;
    public static final int DAILY_LOSS_CAP = 8;
    public static final int HOUSE_GAIN = 2;
    public static final int WORK_GAIN = 2;
    public static final int IDLE_GAIN = 1;
    public static final int CROWD_LOSS = 2;
    public static final int OVERSTAFF_LOSS = 2;
    public static final int DECAY = 1;
    public static final double IDLE_RADIUS = 8.0D;
    public static final int FRIEND_HAPPINESS = 5;
    static final int NO_INTERACTION = Integer.MIN_VALUE;

    private CitizenRelations() {
    }

    public static int clamp(int value) {
        return Math.max(MIN, Math.min(MAX, value));
    }

    public static String pairKey(UUID a, UUID b) {
        if (a == null || b == null || a.equals(b)) {
            return "";
        }
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }

    public static String classify(int score) {
        int value = clamp(score);
        if (value >= FRIEND_THRESHOLD) {
            return "朋友";
        }
        if (value <= RIVAL_THRESHOLD) {
            return "对立";
        }
        if (value > 0) {
            return "熟人";
        }
        return "陌生";
    }

    public static boolean idleSocial(String activity) {
        if (activity == null || activity.isBlank()) {
            return true;
        }
        return activity.contains("闲逛") || activity.contains("休息") || activity.contains("睡觉")
                || activity.contains("躲雨") || activity.contains("刚迁入")
                || activity.contains("聚会") || activity.contains("集会");
    }

    public static int score(Town town, UUID a, UUID b) {
        Pair pair = pair(town, a, b);
        return pair == null ? 0 : clamp(pair.score);
    }

    public static Pair pair(Town town, UUID a, UUID b) {
        if (town == null) {
            return null;
        }
        String key = pairKey(a, b);
        return key.isEmpty() ? null : town.relations.get(key);
    }

    public static boolean hasFriend(Town town, UUID citizenId) {
        return friendCount(town, citizenId) > 0;
    }

    public static int friendCount(Town town, UUID citizenId) {
        return countClass(town, citizenId, "朋友");
    }

    public static int rivalCount(Town town, UUID citizenId) {
        return countClass(town, citizenId, "对立");
    }

    public static int friendPairCount(Town town) {
        return countPairs(town, "朋友");
    }

    public static int rivalPairCount(Town town) {
        return countPairs(town, "对立");
    }

    public static String topFriendName(Town town, UUID citizenId) {
        CitizenRecord best = null;
        int bestScore = FRIEND_THRESHOLD - 1;
        if (town == null || citizenId == null) {
            return "";
        }
        for (Pair pair : town.relations.values()) {
            if (pair == null || clamp(pair.score) < FRIEND_THRESHOLD) {
                continue;
            }
            UUID other = pair.other(citizenId);
            if (other == null) {
                continue;
            }
            CitizenRecord record = town.citizens.get(other);
            if (record == null || !record.alive) {
                continue;
            }
            int value = clamp(pair.score);
            if (best == null || value > bestScore
                    || (value == bestScore && nameOf(record).compareTo(nameOf(best)) < 0)
                    || (value == bestScore && nameOf(record).equals(nameOf(best))
                    && other.compareTo(best.entityId) < 0)) {
                best = record;
                bestScore = value;
            }
        }
        return best == null ? "" : nameOf(best);
    }

    public static int applyDelta(Town town, UUID a, UUID b, int delta, long day) {
        if (town == null || delta == 0) {
            return score(town, a, b);
        }
        Pair pair = ensure(town, a, b);
        if (pair == null) {
            return 0;
        }
        resetDay(pair, day);
        int applied = delta;
        if (applied > 0) {
            int room = Math.max(0, DAILY_GAIN_CAP - pair.gainedToday);
            applied = Math.min(applied, room);
            pair.gainedToday += applied;
        } else {
            int room = Math.max(0, DAILY_LOSS_CAP - pair.lostToday);
            applied = -Math.min(-applied, room);
            pair.lostToday += -applied;
        }
        int before = pair.score;
        pair.score = clamp(pair.score + applied);
        if (pair.score != before) {
            pair.lastInteractDay = day;
        }
        if (pair.score == 0 && pair.gainedToday == 0 && pair.lostToday == 0) {
            town.relations.remove(pair.key());
            return 0;
        }
        return pair.score;
    }

    public static int decayTowardZero(Town town, UUID a, UUID b) {
        Pair pair = pair(town, a, b);
        if (pair == null) {
            return 0;
        }
        if (pair.score > 0) {
            pair.score = Math.max(0, pair.score - DECAY);
        } else if (pair.score < 0) {
            pair.score = Math.min(0, pair.score + DECAY);
        }
        if (pair.score == 0) {
            town.relations.remove(pair.key());
            return 0;
        }
        return pair.score;
    }

    public static void removeCitizen(Town town, UUID citizenId) {
        if (town == null || citizenId == null) {
            return;
        }
        town.relations.entrySet().removeIf(entry -> entry.getValue() != null && entry.getValue().involves(citizenId));
        for (CitizenRecord record : town.citizens.values()) {
            if (record != null && citizenId.equals(record.relatedTo)) {
                record.relatedTo = null;
                record.relation = "";
            }
        }
        CitizenRecord gone = town.citizens.get(citizenId);
        if (gone != null) {
            gone.relatedTo = null;
            gone.relation = "";
        }
    }

    public static void dropDangling(Town town) {
        if (town == null) {
            return;
        }
        town.relations.entrySet().removeIf(entry -> {
            Pair pair = entry.getValue();
            if (pair == null || pair.a == null || pair.b == null || pair.a.equals(pair.b)) {
                return true;
            }
            CitizenRecord left = town.citizens.get(pair.a);
            CitizenRecord right = town.citizens.get(pair.b);
            return left == null || right == null || !left.alive || !right.alive;
        });
    }

    public static void tick(ServerLevel level, Town town) {
        if (town == null) {
            return;
        }
        dropDangling(town);
        List<CitizenRecord> alive = new ArrayList<>(town.aliveCitizens());
        alive.sort(Comparator.comparing(record -> record.entityId));
        long day = level == null ? 0L : CitizenMigration.minecraftDay(level.getDayTime());
        boolean changed = false;
        for (int i = 0; i < alive.size(); i++) {
            for (int j = i + 1; j < alive.size(); j++) {
                if (evaluatePair(level, town, alive.get(i), alive.get(j), day)) {
                    changed = true;
                }
            }
        }
        dropDangling(town);
        if (changed && level != null) {
            TownManager.markDirty(level);
        }
    }

    public static void save(Town town, CompoundTag tag) {
        ListTag list = new ListTag();
        if (town != null) {
            List<Pair> pairs = new ArrayList<>(town.relations.values());
            pairs.sort(Comparator.comparing(Pair::key));
            for (Pair pair : pairs) {
                if (pair != null && pair.a != null && pair.b != null) {
                    list.add(pair.save());
                }
            }
        }
        tag.put("relations", list);
    }

    public static void load(Town town, CompoundTag tag) {
        town.relations.clear();
        if (tag != null && tag.contains("relations")) {
            for (var element : tag.getList("relations", 10)) {
                Pair pair = Pair.load((CompoundTag) element);
                if (pair != null) {
                    town.relations.put(pair.key(), pair);
                }
            }
        }
        dropDangling(town);
    }

    static boolean evaluatePair(ServerLevel level, Town town, CitizenRecord left, CitizenRecord right, long day) {
        if (left == null || right == null || !left.alive || !right.alive) {
            return false;
        }
        int before = score(town, left.entityId, right.entityId);
        int delta = interactionDelta(level, town, left, right);
        int after;
        if (delta != NO_INTERACTION) {
            after = delta == 0 ? before : applyDelta(town, left.entityId, right.entityId, delta, day);
        } else if (before != 0) {
            after = decayTowardZero(town, left.entityId, right.entityId);
        } else {
            after = 0;
        }
        if (before < FRIEND_THRESHOLD && after >= FRIEND_THRESHOLD && level != null) {
            String key = pairKey(left.entityId, right.entityId);
            TownChronicle.record(level, town, "friend", "friend:" + key,
                    nameOf(left) + " 与 " + nameOf(right) + " 成为朋友");
        }
        return before != after;
    }

    static int interactionDelta(ServerLevel level, Town town, CitizenRecord left, CitizenRecord right) {
        int delta = 0;
        boolean interacted = false;
        if (sharedHouse(left, right)) {
            interacted = true;
            if (overcrowded(town, left.homeId)) {
                delta -= CROWD_LOSS;
            } else {
                delta += HOUSE_GAIN;
            }
        }
        if (sharedWorkplace(town, left, right)) {
            interacted = true;
            if (overstaffed(town, left, right)) {
                delta -= OVERSTAFF_LOSS;
            } else {
                delta += WORK_GAIN;
            }
        }
        if (idleNearby(level, left, right)) {
            delta += IDLE_GAIN;
            interacted = true;
        }
        if (CitizenGathering.sameGathering(level, town, left, right)) {
            delta += CitizenGathering.GATHER_GAIN;
            interacted = true;
        }
        return interacted ? delta : NO_INTERACTION;
    }

    static boolean sharedHouse(CitizenRecord left, CitizenRecord right) {
        return left.homeId != null && left.homeId.equals(right.homeId);
    }

    static boolean sharedWorkplace(Town town, CitizenRecord left, CitizenRecord right) {
        UUID leftWork = workplaceId(town, left);
        UUID rightWork = workplaceId(town, right);
        if (leftWork != null && leftWork.equals(rightWork)) {
            return true;
        }
        return leftWork == null && rightWork == null
                && left.jobId != null && !left.jobId.isBlank()
                && left.jobId.equals(right.jobId);
    }

    static UUID workplaceId(Town town, CitizenRecord record) {
        if (town == null || record == null || record.jobId == null || record.jobId.isBlank()) {
            return null;
        }
        for (BuildingInstance building : town.completedWithJob(record.jobId)) {
            if (building != null && building.isOperational()) {
                return building.id;
            }
        }
        return null;
    }

    static boolean overcrowded(Town town, UUID homeId) {
        if (town == null || homeId == null) {
            return false;
        }
        BuildingInstance home = town.findBuilding(homeId);
        BuildingType type = home == null ? null : home.type();
        if (home == null || type == null) {
            return false;
        }
        return town.occupants(homeId) > type.effectiveHousing(home.level);
    }

    static boolean overstaffed(Town town, CitizenRecord left, CitizenRecord right) {
        if (town == null || left.jobId == null || left.jobId.isBlank() || !left.jobId.equals(right.jobId)) {
            return false;
        }
        return town.workers(left.jobId) > town.jobSlots(left.jobId);
    }

    static boolean idleNearby(ServerLevel level, CitizenRecord left, CitizenRecord right) {
        if (level == null || !idleSocial(left.activity) || !idleSocial(right.activity)) {
            return false;
        }
        CitizenEntity a = TownManager.getCitizenPublic(level, left.entityId);
        CitizenEntity b = TownManager.getCitizenPublic(level, right.entityId);
        if (a == null || b == null) {
            return false;
        }
        return a.distanceToSqr(b) <= IDLE_RADIUS * IDLE_RADIUS;
    }

    private static Pair ensure(Town town, UUID a, UUID b) {
        String key = pairKey(a, b);
        if (key.isEmpty()) {
            return null;
        }
        Pair pair = town.relations.get(key);
        if (pair == null) {
            UUID first = a.compareTo(b) <= 0 ? a : b;
            UUID second = first.equals(a) ? b : a;
            pair = new Pair(first, second);
            town.relations.put(key, pair);
        }
        return pair;
    }

    private static void resetDay(Pair pair, long day) {
        if (pair.capDay != day) {
            pair.capDay = day;
            pair.gainedToday = 0;
            pair.lostToday = 0;
        }
    }

    private static int countClass(Town town, UUID citizenId, String label) {
        int count = 0;
        if (town == null || citizenId == null) {
            return 0;
        }
        for (Pair pair : town.relations.values()) {
            if (pair != null && pair.involves(citizenId) && label.equals(classify(pair.score))) {
                UUID other = pair.other(citizenId);
                CitizenRecord record = other == null ? null : town.citizens.get(other);
                if (record != null && record.alive) {
                    count++;
                }
            }
        }
        return count;
    }

    private static int countPairs(Town town, String label) {
        int count = 0;
        if (town == null) {
            return 0;
        }
        for (Pair pair : town.relations.values()) {
            if (pair == null || !label.equals(classify(pair.score))) {
                continue;
            }
            CitizenRecord left = town.citizens.get(pair.a);
            CitizenRecord right = town.citizens.get(pair.b);
            if (left != null && right != null && left.alive && right.alive) {
                count++;
            }
        }
        return count;
    }

    private static String nameOf(CitizenRecord record) {
        return record == null || record.name == null || record.name.isBlank() ? "?" : record.name;
    }

    public static final class Pair {
        public final UUID a;
        public final UUID b;
        public int score;
        public long lastInteractDay = -1L;
        public long capDay = -1L;
        public int gainedToday;
        public int lostToday;

        public Pair(UUID a, UUID b) {
            this.a = a;
            this.b = b;
        }

        public String key() {
            return pairKey(a, b);
        }

        public boolean involves(UUID id) {
            return id != null && (id.equals(a) || id.equals(b));
        }

        public UUID other(UUID id) {
            if (id == null) {
                return null;
            }
            if (id.equals(a)) {
                return b;
            }
            if (id.equals(b)) {
                return a;
            }
            return null;
        }

        public CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("a", a);
            tag.putUUID("b", b);
            tag.putInt("score", clamp(score));
            tag.putLong("lastInteractDay", lastInteractDay);
            tag.putLong("capDay", capDay);
            tag.putInt("gainedToday", Math.max(0, gainedToday));
            tag.putInt("lostToday", Math.max(0, lostToday));
            return tag;
        }

        public static Pair load(CompoundTag tag) {
            if (tag == null || !tag.hasUUID("a") || !tag.hasUUID("b")) {
                return null;
            }
            UUID left = tag.getUUID("a");
            UUID right = tag.getUUID("b");
            String key = pairKey(left, right);
            if (key.isEmpty()) {
                return null;
            }
            UUID first = left.compareTo(right) <= 0 ? left : right;
            UUID second = first.equals(left) ? right : left;
            Pair pair = new Pair(first, second);
            pair.score = clamp(tag.getInt("score"));
            pair.lastInteractDay = tag.contains("lastInteractDay") ? tag.getLong("lastInteractDay") : -1L;
            pair.capDay = tag.contains("capDay") ? tag.getLong("capDay") : -1L;
            pair.gainedToday = Math.max(0, tag.getInt("gainedToday"));
            pair.lostToday = Math.max(0, tag.getInt("lostToday"));
            return pair;
        }
    }
}
