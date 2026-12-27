package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import java.util.UUID;

/**
 * Offline R104 public-place choice determinism and gathering gain caps.
 */
public final class CitizenGatheringRegression {
    private CitizenGatheringRegression() {
    }

    public static void run() {
        Town town = new Town(UUID.fromString("00000000-0000-4000-8000-000000000104"),
                "GatherTown", UUID.fromString("00000000-0000-4000-8000-000000000001"),
                Level.OVERWORLD, BlockPos.ZERO);
        var marketId = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("civitas", "market");
        var innId = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("civitas", "inn");
        var houseId = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("civitas", "house");

        BuildingInstance near = place(UUID.fromString("00000000-0000-4000-8000-0000000000a1"),
                marketId, 4, 0);
        BuildingInstance far = place(UUID.fromString("00000000-0000-4000-8000-0000000000b2"),
                innId, 40, 0);
        BuildingInstance house = place(UUID.fromString("00000000-0000-4000-8000-0000000000c3"),
                houseId, 1, 0);
        town.buildings.put(near.id, near);
        town.buildings.put(far.id, far);
        town.buildings.put(house.id, house);

        assert CitizenGathering.isPublicPlace(near);
        assert CitizenGathering.isPublicPlace(far);
        assert !CitizenGathering.isPublicPlace(house);
        assert CitizenGathering.publicPlaces(town).size() == 2;

        BuildingInstance chosen = CitizenGathering.choosePlace(town, BlockPos.ZERO);
        assert chosen != null && chosen.id.equals(near.id) : "nearest market expected";

        BuildingInstance tieA = place(UUID.fromString("00000000-0000-4000-8000-0000000000d4"),
                marketId, 10, 0);
        BuildingInstance tieB = place(UUID.fromString("00000000-0000-4000-8000-0000000000e5"),
                innId, 10, 0);
        Town tieTown = new Town(UUID.fromString("00000000-0000-4000-8000-000000000105"),
                "TieTown", UUID.fromString("00000000-0000-4000-8000-000000000001"),
                Level.OVERWORLD, BlockPos.ZERO);
        tieTown.buildings.put(tieA.id, tieA);
        tieTown.buildings.put(tieB.id, tieB);
        BuildingInstance tie = CitizenGathering.choosePlace(tieTown, BlockPos.ZERO);
        UUID expected = tieA.id.compareTo(tieB.id) < 0 ? tieA.id : tieB.id;
        assert tie != null && tie.id.equals(expected) : "tie-break by building id";
        assert CitizenGathering.choosePlace(tieTown, BlockPos.ZERO).id.equals(tie.id);

        UUID leftId = UUID.fromString("00000000-0000-4000-8000-0000000000f1");
        UUID rightId = UUID.fromString("00000000-0000-4000-8000-0000000000f2");
        CitizenRecord left = alive(leftId, "甲");
        CitizenRecord right = alive(rightId, "乙");
        left.gatherPlaceId = near.id;
        right.gatherPlaceId = near.id;
        town.citizens.put(leftId, left);
        town.citizens.put(rightId, right);
        assert CitizenGathering.sameGathering(null, town, left, right);
        int delta = CitizenRelations.interactionDelta(null, town, left, right);
        assert delta == CitizenGathering.GATHER_GAIN : "gather gain " + delta;
        int first = CitizenRelations.applyDelta(town, leftId, rightId, delta, 1L);
        int second = CitizenRelations.applyDelta(town, leftId, rightId, delta, 1L);
        int third = CitizenRelations.applyDelta(town, leftId, rightId, delta, 1L);
        int fourth = CitizenRelations.applyDelta(town, leftId, rightId, delta, 1L);
        int fifth = CitizenRelations.applyDelta(town, leftId, rightId, delta, 1L);
        assert first == 2 && second == 4 && third == 6 && fourth == 8 : "gather gains";
        assert fifth == CitizenRelations.DAILY_GAIN_CAP : "daily cap " + fifth;
        assert CitizenRelations.score(town, leftId, rightId) == 8;

        CitizenRecord sleeper = alive(UUID.fromString("00000000-0000-4000-8000-0000000000f3"), "丙");
        sleeper.activity = "睡觉中";
        assert CitizenGathering.busy(town, sleeper, null);
        CitizenRecord worker = alive(UUID.fromString("00000000-0000-4000-8000-0000000000f4"), "丁");
        worker.activity = "前往工地施工";
        assert CitizenGathering.busy(town, worker, null);
        for (String task : java.util.List.of("收割成熟小麦", "经农场大门取粮", "取农场小麦", "经农场大门送粮",
                "交存收成", "领取种子", "领取木锄", "去收繁种小麦")) {
            assert CitizenGathering.working(task) : task;
        }
        assert !CitizenGathering.working("等待小麦成熟");
        CitizenRecord idle = alive(UUID.fromString("00000000-0000-4000-8000-0000000000f5"), "戊");
        idle.activity = "在城镇内闲逛";
        idle.hunger = 80;
        assert !CitizenGathering.busy(town, idle, null);
        CitizenRecord hungry = alive(UUID.fromString("00000000-0000-4000-8000-0000000000f6"), "己");
        hungry.hunger = 10;
        hungry.activity = "在城镇内闲逛";
        assert CitizenGathering.busy(town, hungry, null);
    }

    private static BuildingInstance place(UUID id, net.minecraft.resources.ResourceLocation typeId, int x, int z) {
        BuildingInstance building = new BuildingInstance(id, typeId, x, 0, z, 0, BuildingStatus.COMPLETE);
        building.level = 1;
        return building;
    }

    private static CitizenRecord alive(UUID id, String name) {
        CitizenRecord record = new CitizenRecord(id, name, 1);
        record.alive = true;
        record.hunger = 80;
        return record;
    }
}
