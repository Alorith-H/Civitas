package com.civitas.entity;

import com.civitas.town.*;
import java.util.List;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Ramp supplies use the normal storage order, without stealing a wall task's lease. */
final class RampSupply {
    record Result(BlockPos walk, int collected, WorkRamp.Issue issue) {}
    private final FetchPlanner planner = new FetchPlanner();

    Result supply(ServerLevel level, Town town, BuildingInstance site, CitizenEntity worker,
                  Function<BlockPos, BlockPos> standFor) {
        var ramp = site.ramp;
        if (town.buildings.get(site.id) != site || !ramp.assigned(worker.getUUID(), level.getGameTime())
                || site.status != BuildingStatus.CONSTRUCTION || ramp.retiring() || ramp.next() == null)
            return new Result(null, 0, WorkRamp.Issue.ACCESS);
        int need = ramp.size() - ramp.built();
        var bag = worker.inventory();
        ItemStack sample = new ItemStack(Items.OAK_PLANKS);
        int capacity = 0;
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack held = bag.getItem(i);
            if (held.isEmpty()) capacity += sample.getMaxStackSize();
            else if (ItemStack.isSameItemSameComponents(sample, held))
                capacity += Math.max(0, held.getMaxStackSize() - held.getCount());
        }
        if (capacity == 0) return new Result(null, 0, WorkRamp.Issue.FULL);
        // Re-select on arrival: a replaced chest or a changed warehouse no longer qualifies.
        var pick = planner.choose(level, town, site, WorkRamp.MATERIAL, worker.blockPosition(),
                p -> CitizenBlocks.inReach(worker, p) ? worker.blockPosition() : standFor.apply(p));
        if (pick.source() == null)
            return new Result(null, 0, pick.stocked() ? WorkRamp.Issue.ROUTE : WorkRamp.Issue.STOCK);
        var source = pick.source();
        if (!CitizenBlocks.inReach(worker, source.pos())) return new Result(pick.stand(), 0, WorkRamp.Issue.NONE);
        if (!source.matches(TownStorage.containerAt(level, source.pos()))
                || source.siteChest() && !TownStorage.currentSiteSlot(level, site, source))
            return new Result(null, 0, WorkRamp.Issue.ROUTE);
        var containers = List.of(source.container());
        ItemStack taken = TownStorage.extract(containers, WorkRamp.MATERIAL, Math.min(capacity, need));
        int count = taken.getCount();
        ItemStack remainder = worker.addItem(taken);
        count -= remainder.getCount();
        if (!remainder.isEmpty()) {
            int remaining = TownStorage.insert(containers, remainder);
            remainder.setCount(remaining);
            if (!remainder.isEmpty()) worker.spawnAtLocation(remainder);
        }
        source.container().setChanged();
        return new Result(null, count, count > 0 ? WorkRamp.Issue.NONE : WorkRamp.Issue.FULL);
    }
}
