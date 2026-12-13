package com.civitas.town;

import com.civitas.city.ConstructionManager;
import com.civitas.town.TownStorage.ContainerSlot;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/** Per-worker routing. A blocked route is not a shortage of materials. */
public final class FetchPlanner {
    public record Pickup(ContainerSlot source, BlockPos stand, boolean stocked) {}
    private final Map<Container, Long> retryAfter = new WeakHashMap<>();

    public void defer(ContainerSlot slot, long now) {
        retryAfter.put(slot.container(), now + 200L);
    }

    public static boolean stillNeeded(BuildingInstance site, UUID worker, String item, long now, ContainerSlot source) {
        return source != null && ConstructionManager.fetchCount(site, worker, item, now) > 0
                && stocked(source, item);
    }

    private static boolean stocked(ContainerSlot slot, String item) {
        return slot != null && TownStorage.count(List.of(slot.container()), item) > 0;
    }

    public Pickup choose(ServerLevel level, Town town, BuildingInstance site, String item, BlockPos from,
                         Function<BlockPos, BlockPos> standFor) {
        return chooseSources(TownStorage.siteSlots(level, site), () -> TownStorage.warehouseSlots(level, town),
                item, from, level.getGameTime(), standFor);
    }

    Pickup choose(ContainerSlot site, Supplier<List<ContainerSlot>> warehouses, String item, BlockPos from,
                  long now, Function<BlockPos, BlockPos> standFor) {
        return chooseSources(site == null ? List.of() : List.of(site), warehouses, item, from, now, standFor);
    }

    private Pickup chooseSources(List<ContainerSlot> sites, Supplier<List<ContainerSlot>> warehouses,
                                 String item, BlockPos from, long now, Function<BlockPos, BlockPos> standFor) {
        retryAfter.values().removeIf(until -> until <= now);
        boolean siteStock = false;
        for (ContainerSlot slot : sites) {
            if (!stocked(slot, item)) continue;
            siteStock = true;
            Pickup pickup = route(slot, now, standFor);
            if (pickup != null) return pickup;
        }
        var candidates = warehouses.get().stream()
                .filter(slot -> sites.stream().noneMatch(site -> site.matches(slot.container())) && stocked(slot, item))
                .sorted(Comparator.comparingDouble(slot -> from.distSqr(slot.pos())))
                .toList();
        for (ContainerSlot slot : candidates) {
            Pickup pickup = route(slot, now, standFor);
            if (pickup != null) return pickup;
        }
        return new Pickup(null, null, siteStock || !candidates.isEmpty());
    }

    private Pickup route(ContainerSlot slot, long now, Function<BlockPos, BlockPos> standFor) {
        if (retryAfter.containsKey(slot.container())) return null;
        BlockPos stand = standFor.apply(slot.pos());
        if (stand == null) {
            defer(slot, now);
            return null;
        }
        return new Pickup(slot, stand, true);
    }
}
