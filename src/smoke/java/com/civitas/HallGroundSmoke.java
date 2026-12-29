package com.civitas;

import com.civitas.ai.mc.NewTownAccessSavedData;
import com.civitas.block.StationBlock;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;

/** Track deliveries after the initial run of planks, including mixed layers and the desk. */
final class HallGroundSmoke {
    private static final String STONE = "minecraft:cobblestone", WOOD = "minecraft:oak_planks";
    private static final Pattern ASK = Pattern.compile("缺 ([a-z_]+)×([1-9][0-9]?)；请补入其工地箱或共享仓库，补入后会自动续工。");
    private static final Path LOG = Path.of("ground-supply.txt");
    private static final String SCAFFOLD = "minecraft:scaffolding";
    private final Map<String, Integer> sent = new LinkedHashMap<>(), totals = new LinkedHashMap<>();
    private final int layer;
    private int start, end, checked = -1;
    private List<BlockPos> temporary = List.of();
    private String temporaryItem = "";
    private int recycled;
    private int scaffolds, standing, peaks, completionTick = -1;

    HallGroundSmoke(int layer) { this.layer = layer; }

    void begin(BuildingInstance hall, String resume) throws IOException {
        var plan = hall.type().buildSteps(1);
        start = (int) plan.stream().takeWhile(step -> WOOD.equals(step.requiredItem())).count();
        end = (int) plan.stream().takeWhile(step -> step.y() <= layer).count();
        check(start == 155 && end == switch (layer) {
            case 0 -> 318;
            case 1 -> 466;
            case 4 -> 730;
            case 8 -> 1153;
            default -> throw new AssertionError("unsupported layer " + layer);
        }, "unexpected layer");
        for (int i = start; i < end; i++) {
            var step = plan.get(i);
            if (!TownStructures.isSoil(step.state())) totals.merge(step.requiredItem(), 1, Integer::sum);
        }
        if (resume == null) return;
        for (String line : Files.readAllLines(LOG)) {
            String[] parts = line.split(" ", 5);
            check(hall.id.toString().equals(parts[0]), "foreign supply log");
            record(parts[2], Integer.parseInt(parts[3]));
        }
        check(sent.equals(totals), "incomplete receipt " + sent);
    }

    private void record(String item, int count) {
        if (SCAFFOLD.equals(item)) scaffolds += count;
        else sent.merge(item, count, Integer::sum);
    }

    /** Return additional planks to include in the opening facilities and floor ledger. */
    int offer(ServerLevel level, BuildingInstance hall, CitizenEntity worker, String detail, int tick) throws IOException {
        var m = ASK.matcher(detail);
        if (!m.matches() || hall.placedSteps >= end) return 0;
        String item = "minecraft:" + m.group(1);
        int amount = Integer.parseInt(m.group(2));
        var depot = TownStorage.siteContainer(level, hall);
        var steps = hall.type().buildSteps(1);
        int needed = 0;
        for (int i = hall.placedSteps; i < end && steps.get(i).y() == steps.get(hall.placedSteps).y(); i++) {
            if (item.equals(steps.get(i).requiredItem())) needed++;
        }
        check(depot != null && TownStorage.foundationDepot(level, hall), "unavailable depot");
        if (SCAFFOLD.equals(item)) {
            var target = TownStructures.currentBuildTarget(hall);
            check(layer == 8 && target.pos().getY() >= hall.originY + 5 && worker.countItem(target.itemId()) > 0
                    && worker.countItem(item) + TownStorage.count(List.of(depot), item) == scaffolds
                    && amount + scaffolds <= 6, "unexpected scaffold order " + detail);
        } else check(TownStructures.currentBuildTarget(hall).itemId().equals(item) && totals.containsKey(item)
                && amount == Math.min(32, needed)
                && TownStorage.count(List.of(depot), item) == 0 && worker.countItem(item) == 0,
                "bad delivery " + detail + " need=" + needed + " step=" + hall.placedSteps);
        var stack = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(item)), amount);
        check(!stack.isEmpty() && TownStorage.insertUnreserved(List.of(depot), stack) == 0, "deposit");
        record(item, amount);
        Files.writeString(LOG, hall.id + " " + tick + " " + item + " " + amount + " " + detail + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        Civitas.LOGGER.info("HALL delivery {} at {} total={}", detail, hall.placedSteps,
                SCAFFOLD.equals(item) ? scaffolds : sent.get(item));
        checked = -1;
        return WOOD.equals(item) ? amount : 0;
    }

    void checkAccess(ServerLevel level, BuildingInstance hall, UUID worker) {
        var entry = NewTownAccessSavedData.get(level.getServer()).find(hall.id);
        var cells = entry == null ? List.<BlockPos>of() : entry.owned();
        for (BlockPos old : temporary) {
            if (cells.contains(old)) continue;
            check(level.isEmptyBlock(old), "abandoned step " + old);
            recycled++;
        }
        if (!temporary.equals(cells)) checked = -1;
        temporary = cells;
        temporaryItem = entry == null ? "" : entry.itemId();
        if (entry == null) return;
        check(entry.builderId().equals(worker) && entry.planned().containsAll(cells)
                && cells.stream().distinct().count() == cells.size() && totals.containsKey(temporaryItem),
                "invalid stair ownership " + entry);
        for (var pos : cells) {
            var block = level.getBlockState(pos).getBlock();
            check(BuiltInRegistries.ITEM.getKey(block.asItem()).toString().equals(temporaryItem), "missing step " + pos);
        }
    }

    int borrowed(String item) {
        return item.equals(temporaryItem) ? temporary.size() : 0;
    }

    private void checkScaffolds(ServerLevel level, BuildingInstance hall, CitizenEntity worker, int tick) {
        if (scaffolds == 0) return;
        int held = worker.countItem(SCAFFOLD);
        int stored = TownStorage.count(TownStorage.containersFor(level, hall), SCAFFOLD);
        if (held + stored + standing == scaffolds && tick % 200 != 0 && !hall.isOperational()) return;
        int count = 0;
        var size = hall.type().rotateSize(hall.facing);
        for (var pos : BlockPos.betweenClosed(hall.originX - 4, hall.originY - 5, hall.originZ - 4,
                hall.originX + size[0] + 4, hall.originY + 10, hall.originZ + size[1] + 4)) {
            if (level.getBlockState(pos).is(Blocks.SCAFFOLDING)) count++;
        }
        standing = count;
        peaks = Math.max(peaks, standing);
        check(scaffolds == held + stored + standing,
                "scaffold balance " + scaffolds + " vs " + held + "+" + stored + "+" + standing);
    }

    boolean ready(ServerLevel level, BuildingInstance hall, CitizenEntity worker, boolean restart, int tick) {
        var depot = TownStorage.siteContainer(level, hall);
        check(worker != null && depot != null && hall.placedSteps <= end, "lost worker, chest or boundary");
        if (checked == hall.placedSteps && tick % 100 != 0 && hall.placedSteps < end - 6) return false;
        checked = hall.placedSteps;
        checkScaffolds(level, hall, worker, tick);
        var installed = new LinkedHashMap<String, Integer>();
        int soil = 0, desks = 0, lamps = 0, hanging = 0;
        var steps = hall.type().buildSteps(1);
        for (int i = start; i < hall.placedSteps; i++) {
            var target = TownStructures.targetFor(hall, steps.get(i));
            var actual = level.getBlockState(target.pos());
            check(TownStructures.equivalent(actual, target.state()), "missing block " + target.pos() + " " + target.itemId());
            if (TownStructures.isSoil(target.state())) {
                check(actual.is(Blocks.GRASS_BLOCK) || actual.is(Blocks.DIRT), "altered ground " + target.pos());
                soil++;
            } else installed.merge(target.itemId(), 1, Integer::sum);
            if (actual.getBlock() instanceof StationBlock) {
                check("minecraft:lectern".equals(target.itemId()), "station cost");
                desks++;
            }
            if (actual.is(Blocks.LANTERN)) {
                check(actual.canSurvive(level, target.pos()), "unsupported lantern " + target.pos());
                if (actual.getValue(LanternBlock.HANGING)) hanging++;
                lamps++;
            }
        }
        for (String item : totals.keySet()) {
            int held = worker.countItem(item), stock = TownStorage.count(List.of(depot), item);
            check(sent.getOrDefault(item, 0) == installed.getOrDefault(item, 0) + held + stock + borrowed(item),
                    "imbalance " + item + " sent=" + sent + " installed=" + installed + " held=" + held
                            + " stock=" + stock + " borrowed=" + borrowed(item));
        }
        if (restart || layer == 8) {
            if (restart && tick < 800) return false;
            if (layer == 8) {
                if (!hall.isOperational()) return false;
                if (completionTick < 0) completionTick = tick;
                if (tick - completionTick < 120 || !temporary.isEmpty() || standing > 0) {
                    check(tick - completionTick < 1600, "temporary access not cleared");
                    return false;
                }
                check(restart || scaffolds == 0 || peaks > 0, "scaffolds never used");
                Civitas.LOGGER.info("HALL scaffold supplied={} peak={} standing={} held={} stored={}",
                        scaffolds, peaks, standing, worker.countItem(SCAFFOLD),
                        TownStorage.count(TownStorage.containersFor(level, hall), SCAFFOLD));
            }
            check(hall.placedSteps == end && soil == 56 && installed.equals(totals) && temporary.isEmpty()
                    && desks == (layer == 0 ? 0 : 1), "unfinished layer " + installed);
            if (layer >= 4) check(lamps == 11 && hanging == 4, "wrong lighting " + lamps + " " + hanging);
        } else if (!sent.equals(totals) || !temporary.isEmpty() || (layer == 0 ? worker.countItem(STONE) == 0
                : hall.placedSteps < end - 6 || hall.placedSteps >= end
                || worker.countItem(steps.get(hall.placedSteps).requiredItem()) == 0)) return false;
        Civitas.LOGGER.info("HALL layer {} {} step={} installed={} soil={} desks={} lamps={} hanging={} recycled={} sent={}",
                layer, restart ? "restart" : "save", hall.placedSteps, installed, soil, desks, lamps, hanging, recycled, sent);
        return true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
