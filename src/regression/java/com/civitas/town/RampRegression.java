package com.civitas.town;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

public final class RampRegression {
    private static final BlockPos ENTRY = new BlockPos(-10, 65, 32);
    private static final BlockPos[] PATH = {ENTRY.east(), ENTRY.east(2), ENTRY.east(2).above(),
            ENTRY.east(2).above().south(), ENTRY.east(2).above().south(2)};

    private static CompoundTag fixture(int built) {
        CompoundTag parent = new CompoundTag();
        CompoundTag data = new CompoundTag();
        data.putLong("Entry", ENTRY.asLong());
        data.putLong("Landing", PATH[4].above().east().asLong());
        data.putLongArray("Cells", java.util.Arrays.stream(PATH).mapToLong(BlockPos::asLong).toArray());
        data.putInt("Built", built);
        parent.put("WorkRamp", data);
        return parent;
    }

    public static void run() {
        WorkRamp ramp = new WorkRamp();
        ramp.load(new CompoundTag(), ENTRY);
        assert !ramp.active();
        ramp.load(fixture(0), ENTRY);
        assert ramp.size() == 5 && ramp.workStand().equals(ENTRY);
        UUID one = UUID.randomUUID(), two = UUID.randomUUID();
        assert ramp.acquire(one, 0) && !ramp.acquire(two, 179);
        assert ramp.acquire(two, 180) && !ramp.acquire(one, 181);
        ramp.pause(182, WorkRamp.Issue.STOCK);
        assert !ramp.acquire(one, 201) && ramp.acquire(one, 202);
        ramp.placed();
        ramp.placed();
        assert ramp.next().equals(PATH[2]) && ramp.workStand().equals(PATH[0].above());
        assert ramp.owns(PATH[0]) && !ramp.owns(PATH[2]);
        CompoundTag save = new CompoundTag();
        ramp.save(save);
        ramp.load(save, ENTRY);
        assert ramp.built() == 2 && ramp.acquire(two, 203);
        for (int i = 2; i < PATH.length; i++) ramp.placed();
        assert ramp.ready() && ramp.next() == null;
        ramp.invalidate(PATH[2]);
        assert ramp.retiring() && !ramp.owns(PATH[2]);
        ramp.save(save);
        ramp.load(save, ENTRY);
        assert ramp.retiring() && !ramp.owns(PATH[2]);
        for (int i = 4; i >= 0; i--) {
            assert ramp.next().equals(PATH[i]);
            ramp.removed();
        }
        assert !ramp.active() && !ramp.retiring();
        for (long[] bad : new long[][]{{}, {1}, new long[41],
                {PATH[0].asLong(), PATH[1].asLong(), PATH[0].asLong()},
                {PATH[0].asLong(), PATH[1].asLong(), PATH[4].asLong()}}) {
            CompoundTag invalid = fixture(2);
            invalid.getCompound("WorkRamp").putLongArray("Cells", bad);
            ramp.load(invalid, ENTRY);
            assert !ramp.active();
        }
        ramp.load(fixture(5), ENTRY.east(120));
        assert !ramp.active();
    }
}
