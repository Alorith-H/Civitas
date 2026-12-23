package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import java.util.UUID;

/**
 * Offline R101 chronicle cap, dedupe and pagination checks.
 */
public final class TownChronicleRegression {
    private TownChronicleRegression() {
    }

    public static void run() {
        Town town = new Town(UUID.fromString("00000000-0000-4000-8000-000000000101"),
                "ChronicleTown", UUID.fromString("00000000-0000-4000-8000-000000000001"),
                Level.OVERWORLD, BlockPos.ZERO);
        assert TownChronicle.record(town, 1L, 10L, "immigrate", "immigrate:a", "新市民 甲 迁入");
        assert !TownChronicle.record(town, 1L, 11L, "immigrate", "immigrate:a", "重复迁入");
        assert town.chronicle.size() == 1;
        assert TownChronicle.record(town, 1L, 12L, "emigrate", "emigrate:b", "市民 乙 离开");
        assert TownChronicle.record(town, 2L, 20L, "completed", "completed:c", "建筑完工：住宅");
        assert town.chronicle.size() == 3;
        assert TownChronicle.pageCount(town) == 1;
        assert TownChronicle.page(town, 1).size() == 3;
        assert "建筑完工：住宅".equals(TownChronicle.page(town, 1).get(0).text);
        assert TownChronicle.latest(town, 3).size() == 3;
        assert "建筑完工：住宅".equals(TownChronicle.latest(town, 3).get(0).text);

        for (int i = 0; i < 120; i++) {
            TownChronicle.record(town, 3L, 100L + i, "relief", "relief:" + i, "救济 " + i);
        }
        assert town.chronicle.size() == TownChronicle.CAP;
        assert town.chronicleKeys.contains("relief:0");
        assert !TownChronicle.record(town, 4L, 999L, "relief", "relief:0", "不应重写已淘汰键");
        assert town.chronicle.size() == TownChronicle.CAP;
        assert TownChronicle.pageCount(town) == 20;
        assert TownChronicle.page(town, 1).size() == 5;
        assert TownChronicle.page(town, 20).size() == 5;
        assert "救济 119".equals(TownChronicle.page(town, 1).get(0).text);
        assert TownChronicle.page(town, 99).size() == 5;
    }
}
