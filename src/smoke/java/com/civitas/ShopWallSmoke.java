package com.civitas;

import com.civitas.ai.mc.NewTownAccessSavedData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/** A verified floor copy, then one course through the regular supply and builder paths. */
final class ShopWallSmoke {
    private final String kind;
    private final int floor, end;
    private final Map<String, Integer> bill = new LinkedHashMap<>();
    private final Map<String, Integer> supplied = new LinkedHashMap<>();
    private final Path receipt = Path.of("shop-wall-proof.txt");
    private int saved;

    ShopWallSmoke(String kind, int floor) {
        this.kind = kind;
        this.floor = floor;
        end = floor + ("market".equals(kind) ? 112 : 53);
    }

    int begin(ServerLevel level, Town town, BuildingInstance site, String resume) throws IOException {
        var steps = site.type().buildSteps(site.level);
        if (steps.get(end).y() != 2) throw new AssertionError("unexpected wall boundary");
        for (int i = floor; i < end; i++) {
            var step = steps.get(i);
            if (step.y() != 1 || step.requiredItem() == null) throw new AssertionError("bad wall " + i);
            bill.merge(step.requiredItem(), 1, Integer::sum);
        }
        if (resume == null) {
            if (site.placedSteps != floor || stock(level, town, site) != 0)
                throw new AssertionError("expected an empty, completed floor " + site.placedSteps);
            verify(level, site, floor);
            return floor;
        }
        var lines = Files.readAllLines(receipt);
        if (!lines.getFirst().equals(resume + " " + town.id + " " + site.id + " " + kind))
            throw new AssertionError("wrong shop wall receipt");
        saved = Integer.parseInt(lines.get(1));
        for (var line : lines.subList(2, lines.size())) {
            var pair = line.split(" ");
            supplied.put(pair[0], Integer.parseInt(pair[1]));
        }
        if (!supplied.equals(bill) || saved < end - 4 || saved >= end || site.placedSteps < saved)
            throw new AssertionError("bad wall checkpoint");
        return saved;
    }

    boolean requested(BuildingInstance site, String item) {
        var target = TownStructures.currentBuildTarget(site);
        return target != null && item.equals(target.itemId()) && bill.containsKey(item);
    }

    void delivered(String id, int count) {
        if (supplied.merge(id, count, Integer::sum) > bill.getOrDefault(id, 0))
            throw new AssertionError("wall overdelivery " + id + " " + supplied + " vs " + bill);
    }

    private int stock(ServerLevel level, Town town, BuildingInstance site) {
        var boxes = TownStorage.siteAndWarehouse(level, town, site);
        return bill.keySet().stream().mapToInt(id -> TownStorage.count(boxes, id)).sum();
    }

    private void verify(ServerLevel level, BuildingInstance site, int placed) {
        var steps = site.type().buildSteps(site.level);
        int stations = 0, doors = 0;
        for (int i = 0; i < placed; i++) {
            var target = TownStructures.targetFor(site, steps.get(i));
            var actual = level.getBlockState(target.pos());
            if (TownStructures.isSoil(target.state()) ? !TownStructures.isSoil(actual)
                    : !TownStructures.equivalent(actual, target.state()))
                throw new AssertionError("wall missing " + i + " " + target + " actual=" + actual);
            if (target.doorLower()) {
                var upper = level.getBlockState(target.pos().above());
                if (!upper.is(actual.getBlock()) || actual.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER
                        || upper.getValue(DoorBlock.HALF) != DoubleBlockHalf.UPPER
                        || upper.getValue(DoorBlock.FACING) != actual.getValue(DoorBlock.FACING))
                    throw new AssertionError("incomplete door " + target.pos());
                doors++;
            }
            if (BuiltInRegistries.BLOCK.getKey(actual.getBlock()).toString().equals("civitas:" + kind + "_station"))
                stations++;
        }
        if (placed == end && (stations != 1 || doors != ("market".equals(kind) ? 2 : 1)))
            throw new AssertionError("station/doors " + stations + "/" + doors);
    }

    String check(ServerLevel level, Town town, BuildingInstance site, String run, String resume,
                 int tick, int lastWork, int restartEnd) throws IOException {
        int placed = site.placedSteps;
        if (tick - lastWork > 3600 || placed > end)
            throw new AssertionError("wall stalled or overran at " + placed + " " + TownStructures.currentBuildTarget(site)
                    + " supplied=" + supplied);
        if (resume == null && placed == end) throw new AssertionError("missed wall save");
        if (resume == null ? placed < end - 4 || !supplied.equals(bill) : tick < restartEnd) return null;
        int stored = stock(level, town, site);
        if (resume == null && stored != 0) return null;
        var counts = new LinkedHashMap<String, Integer>();
        var steps = site.type().buildSteps(site.level);
        for (int i = floor; i < placed; i++) counts.merge(steps.get(i).requiredItem(), 1, Integer::sum);
        int held = 0;
        for (var c : town.aliveCitizens()) {
            if (!(level.getEntity(c.entityId) instanceof CitizenEntity worker)) throw new AssertionError("lost worker");
            for (String id : bill.keySet()) {
                int n = worker.countItem(id);
                held += n;
                if (n > 0) counts.merge(id, n, Integer::sum);
            }
        }
        if (!bill.equals(counts) || stored != 0 || held != end - placed
                || NewTownAccessSavedData.get(level.getServer()).find(site.id) != null)
            throw new AssertionError("wall balance " + counts + " vs " + bill + " stored=" + stored + " held=" + held);
        verify(level, site, placed);
        if (resume == null) {
            StringBuilder out = new StringBuilder(run + " " + town.id + " " + site.id + " " + kind + "\n" + placed + "\n");
            supplied.forEach((id, amount) -> out.append(id).append(' ').append(amount).append('\n'));
            Files.writeString(receipt, out);
        } else if (placed != end || placed <= saved) throw new AssertionError("unfinished wall " + placed);
        Civitas.LOGGER.info("WALL {} installed={} held={} stored={} deliveries={}", kind, placed - floor, held, stored, supplied);
        return "PASS SHOP-WALLS " + (resume == null ? "STOP restart fixture ready " + run : "RESTART " + resume)
                + " " + kind + "-walls steps=" + placed + "/" + site.totalSteps + " held=" + held + " stored=" + stored
                + " treasury=" + town.treasuryYuan + " wages=" + town.wageExpense;
    }
}
