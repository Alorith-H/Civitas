package com.civitas;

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
import java.util.regex.Pattern;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;

/** Follow the mixed stone, gravel and timber after the initial oak floor. */
final class HallGroundSmoke {
    private static final String STONE = "minecraft:cobblestone";
    private static final Map<String, Integer> TOTALS = Map.of(STONE, 73, "minecraft:gravel", 16, "minecraft:oak_log", 18);
    private static final Pattern ASK = Pattern.compile("缺 (gravel|cobblestone|oak_log)×([1-9][0-9]?)；请补入其工地箱或共享仓库，补入后会自动续工。");
    private static final Path LOG = Path.of("ground-supply.txt");
    private final Map<String, Integer> sent = new LinkedHashMap<>();
    private int end;

    void begin(BuildingInstance hall, String resume) throws IOException {
        var plan = hall.type().buildSteps(1);
        end = (int) plan.stream().takeWhile(step -> step.y() == 0).count();
        check(end == 318, "unexpected foundation");
        if (resume == null) return;
        for (String line : Files.readAllLines(LOG)) {
            String[] parts = line.split(" ", 5);
            check(hall.id.toString().equals(parts[0]), "foreign supply log");
            sent.merge(parts[2], Integer.parseInt(parts[3]), Integer::sum);
        }
        check(sent.equals(TOTALS), "incomplete ground receipt " + sent);
    }

    void offer(ServerLevel level, BuildingInstance hall, String detail, int tick) throws IOException {
        var m = ASK.matcher(detail);
        if (!m.matches()) return;
        String item = "minecraft:" + m.group(1);
        int amount = Integer.parseInt(m.group(2));
        int before = sent.getOrDefault(item, 0);
        var depot = TownStorage.siteContainer(level, hall);
        check(hall.placedSteps < end && TownStructures.currentBuildTarget(hall).itemId().equals(item)
                && amount == Math.min(32, TOTALS.get(item) - before) && TownStorage.foundationDepot(level, hall)
                && depot != null && TownStorage.count(List.of(depot), item) == 0, "bad delivery " + detail);
        var stack = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(item)), amount);
        check(TownStorage.insertUnreserved(List.of(depot), stack) == 0, "ground deposit");
        sent.merge(item, amount, Integer::sum);
        Files.writeString(LOG, hall.id + " " + tick + " " + item + " " + amount + " " + detail + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        Civitas.LOGGER.info("HALL ground delivery {} at {} total={}", detail, hall.placedSteps, sent);
    }

    boolean ready(ServerLevel level, BuildingInstance hall, CitizenEntity worker, boolean restart, int tick) {
        var depot = TownStorage.siteContainer(level, hall);
        check(worker != null && depot != null && hall.placedSteps <= end, "lost worker, chest or boundary");
        var installed = new LinkedHashMap<String, Integer>();
        int soil = 0;
        var steps = hall.type().buildSteps(1);
        for (int i = 0; i < hall.placedSteps; i++) {
            var target = TownStructures.targetFor(hall, steps.get(i));
            var actual = level.getBlockState(target.pos());
            check(TownStructures.equivalent(actual, target.state()), "missing block " + target.pos());
            if (TOTALS.containsKey(target.itemId())) installed.merge(target.itemId(), 1, Integer::sum);
            if (TownStructures.isSoil(target.state())) {
                check(actual.is(Blocks.GRASS_BLOCK) || actual.is(Blocks.DIRT), "altered ground " + target.pos());
                soil++;
            }
        }
        for (String item : TOTALS.keySet()) {
            int held = worker.countItem(item), stock = TownStorage.count(List.of(depot), item);
            check(sent.getOrDefault(item, 0) == installed.getOrDefault(item, 0) + held + stock,
                    "ground imbalance " + item + " sent=" + sent + " installed=" + installed + " held=" + held + " stock=" + stock);
        }
        if (restart) {
            if (tick < 800) return false;
            check(hall.placedSteps == end && soil == 56 && installed.equals(TOTALS), "unfinished ground " + installed);
        } else if (!sent.equals(TOTALS) || worker.countItem(STONE) == 0) return false;
        Civitas.LOGGER.info("HALL ground {} step={} installed={} soil={} carrying={}",
                restart ? "restart" : "save", hall.placedSteps, installed, soil, worker.countItem(STONE));
        return true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
