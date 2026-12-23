package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;

import java.util.UUID;

/**
 * Offline R102 pair-key, clamp, daily cap, decay, classification and cleanup checks.
 */
public final class CitizenRelationsRegression {
    private CitizenRelationsRegression() {
    }

    public static void run() {
        UUID a = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
        UUID b = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
        UUID c = UUID.fromString("00000000-0000-4000-8000-0000000000c3");
        assert CitizenRelations.pairKey(a, b).equals(CitizenRelations.pairKey(b, a));
        assert !CitizenRelations.pairKey(a, b).equals(CitizenRelations.pairKey(a, c));
        assert CitizenRelations.pairKey(a, a).isEmpty();

        assert CitizenRelations.clamp(-140) == -100;
        assert CitizenRelations.clamp(140) == 100;
        assert CitizenRelations.clamp(12) == 12;

        assert "朋友".equals(CitizenRelations.classify(40));
        assert "朋友".equals(CitizenRelations.classify(100));
        assert "对立".equals(CitizenRelations.classify(-40));
        assert "对立".equals(CitizenRelations.classify(-100));
        assert "熟人".equals(CitizenRelations.classify(39));
        assert "熟人".equals(CitizenRelations.classify(1));
        assert "陌生".equals(CitizenRelations.classify(0));
        assert "陌生".equals(CitizenRelations.classify(-39));

        Town town = newTown();
        town.citizens.put(a, alive(a, "甲"));
        town.citizens.put(b, alive(b, "乙"));
        town.citizens.put(c, alive(c, "丙"));

        int first = CitizenRelations.applyDelta(town, a, b, 5, 1L);
        int second = CitizenRelations.applyDelta(town, b, a, 5, 1L);
        assert first == 5 : "first gain " + first;
        assert second == 8 : "daily cap expected 8, got " + second;
        assert CitizenRelations.score(town, a, b) == 8;
        int nextDay = CitizenRelations.applyDelta(town, a, b, 5, 2L);
        assert nextDay == 13 : "next day gain expected 13, got " + nextDay;

        CitizenRelations.applyDelta(town, a, b, 100, 3L);
        assert CitizenRelations.score(town, a, b) == 21 : "cap still applies after large request";
        for (int day = 4; day <= 20; day++) {
            CitizenRelations.applyDelta(town, a, b, 8, day);
        }
        assert CitizenRelations.score(town, a, b) == 100 : "score must clamp at 100";
        assert "朋友".equals(CitizenRelations.classify(CitizenRelations.score(town, a, b)));
        assert CitizenRelations.friendCount(town, a) == 1;
        assert "乙".equals(CitizenRelations.topFriendName(town, a));
        assert CitizenRelations.friendPairCount(town) == 1;

        int beforeDecay = CitizenRelations.score(town, a, b);
        int afterDecay = CitizenRelations.decayTowardZero(town, a, b);
        assert afterDecay == beforeDecay - 1 : "decay " + beforeDecay + " -> " + afterDecay;
        town.relations.get(CitizenRelations.pairKey(a, b)).score = 2;
        assert CitizenRelations.decayTowardZero(town, a, b) == 1;
        assert CitizenRelations.decayTowardZero(town, a, b) == 0;
        assert CitizenRelations.pair(town, a, b) == null;

        CitizenRelations.applyDelta(town, a, c, -8, 1L);
        CitizenRelations.applyDelta(town, a, c, -8, 1L);
        assert CitizenRelations.score(town, a, c) == -8 : "daily loss cap";
        for (int day = 2; day <= 20; day++) {
            CitizenRelations.applyDelta(town, a, c, -8, day);
        }
        assert CitizenRelations.score(town, a, c) == -100;
        assert "对立".equals(CitizenRelations.classify(CitizenRelations.score(town, a, c)));
        assert CitizenRelations.rivalPairCount(town) == 1;
        town.relations.get(CitizenRelations.pairKey(a, c)).score = -2;
        assert CitizenRelations.decayTowardZero(town, a, c) == -1;
        assert CitizenRelations.decayTowardZero(town, a, c) == 0;

        for (int day = 30; day <= 35; day++) {
            CitizenRelations.applyDelta(town, a, b, 8, day);
        }
        CitizenRelations.applyDelta(town, a, c, 8, 30L);
        CitizenRelations.applyDelta(town, b, c, 8, 30L);
        assert CitizenRelations.score(town, a, b) >= CitizenRelations.FRIEND_THRESHOLD;
        assert town.relations.size() == 3;
        CitizenRelations.removeCitizen(town, a);
        town.citizens.get(a).alive = false;
        CitizenRelations.dropDangling(town);
        assert CitizenRelations.pair(town, a, b) == null;
        assert CitizenRelations.pair(town, a, c) == null;
        assert CitizenRelations.pair(town, b, c) != null;
        assert CitizenRelations.friendCount(town, b) == 0;
        assert CitizenRelations.score(town, b, c) == 8;

        CompoundTag empty = new CompoundTag();
        Town loadedEmpty = newTown();
        loadedEmpty.citizens.put(b, alive(b, "乙"));
        loadedEmpty.citizens.put(c, alive(c, "丙"));
        CitizenRelations.load(loadedEmpty, empty);
        assert loadedEmpty.relations.isEmpty();

        Town saved = newTown();
        saved.citizens.put(b, alive(b, "乙"));
        saved.citizens.put(c, alive(c, "丙"));
        for (int day = 4; day <= 8; day++) {
            CitizenRelations.applyDelta(saved, b, c, 8, day);
        }
        CompoundTag tag = saved.save();
        Town restored = Town.load(tag);
        assert CitizenRelations.score(restored, b, c) == CitizenRelations.score(saved, b, c);
        assert "朋友".equals(CitizenRelations.classify(CitizenRelations.score(restored, c, b)));
        assert restored.relations.size() == 1;

        int housed = CitizenHappiness.compute(true, 80, true, 0, false);
        assert housed == 90;
        assert CitizenHappiness.clamp(housed + CitizenRelations.FRIEND_HAPPINESS) == 95;
        assert CitizenHappiness.clamp(100 + CitizenRelations.FRIEND_HAPPINESS) == 100;
        assert CitizenRelations.idleSocial("在城镇内闲逛");
        assert CitizenRelations.idleSocial("回家休息");
        assert !CitizenRelations.idleSocial("去市场买食物");

        Town crowd = newTown();
        crowd.citizens.put(a, alive(a, "甲"));
        crowd.citizens.put(b, alive(b, "乙"));
        com.civitas.data.BuildingType houseType = com.civitas.data.CivitasData.resolveBuilding(crowd, "house");
        assert houseType != null;
        BuildingInstance tiny = new BuildingInstance(UUID.fromString("00000000-0000-4000-8000-0000000000d4"),
                houseType.id(), 0, 0, 0, 0, BuildingStatus.COMPLETE);
        tiny.level = 1;
        crowd.buildings.put(tiny.id, tiny);
        crowd.citizens.get(a).homeId = tiny.id;
        crowd.citizens.get(b).homeId = tiny.id;
        crowd.citizens.get(a).jobId = "";
        crowd.citizens.get(b).jobId = "";
        assert crowd.occupants(tiny.id) == 2;
        assert houseType.effectiveHousing(1) == 1;
        int crowdDelta = CitizenRelations.interactionDelta(null, crowd, crowd.citizens.get(a), crowd.citizens.get(b));
        assert crowdDelta == -CitizenRelations.CROWD_LOSS : "overcrowd delta " + crowdDelta;
        CitizenRelations.evaluatePair(null, crowd, crowd.citizens.get(a), crowd.citizens.get(b), 1L);
        assert CitizenRelations.score(crowd, a, b) == -2;
    }

    private static Town newTown() {
        return new Town(UUID.fromString("00000000-0000-4000-8000-000000000102"),
                "RelationTown", UUID.fromString("00000000-0000-4000-8000-000000000001"),
                Level.OVERWORLD, BlockPos.ZERO);
    }

    private static CitizenRecord alive(UUID id, String name) {
        CitizenRecord record = new CitizenRecord(id, name, 1);
        record.alive = true;
        return record;
    }
}
