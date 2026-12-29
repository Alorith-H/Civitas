package com.civitas.data;

import com.civitas.city.BuildTask;
import com.civitas.city.ConstructionManager;
import com.civitas.ai.mc.LumberCampReplant;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenHappiness;
import com.civitas.town.CitizenMigration;
import com.civitas.town.CitizenRecord;
import com.civitas.town.Member;
import com.civitas.town.FetchPlanner;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import com.civitas.town.TownStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class ConstructionRegression {
    public static void run() {
        var id = ResourceLocation.parse("civitas:house");
        try (var stream = ConstructionRegression.class.getResourceAsStream("/data/civitas/buildings/house.json")) {
            var json = com.google.gson.JsonParser.parseString(new String(stream.readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            CivitasData.setBuildings(Map.of(id, BuildingType.decodeLayerSet(id, json)));
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
        var site = new BuildingInstance(UUID.randomUUID(), id, 0, 70, 0, 1, BuildingStatus.CONSTRUCTION);
        playerBed(site);
        assert TownStructures.stationTerrain(BuildingStatus.CONSTRUCTION, Blocks.STONE.defaultBlockState());
        assert TownStructures.stationTerrain(BuildingStatus.AWAITING_MATERIALS, Blocks.DIRT.defaultBlockState());
        for (var block : List.of(Blocks.BEDROCK, Blocks.CHEST, Blocks.OAK_PLANKS, Blocks.COBBLESTONE,
                Blocks.LECTERN, Blocks.BARREL, Blocks.FURNACE, Blocks.WATER, Blocks.AIR))
            assert !TownStructures.stationTerrain(BuildingStatus.CONSTRUCTION, block.defaultBlockState());
        assert !TownStructures.stationTerrain(BuildingStatus.UPGRADING, Blocks.STONE.defaultBlockState());
        assert !TownStructures.stationTerrain(BuildingStatus.COMPLETE, Blocks.STONE.defaultBlockState());
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var task = ConstructionManager.claim(site, first, 0);
        assert task != null;
        var target = ConstructionManager.nextOpen(site, task, pos -> Blocks.AIR.defaultBlockState());
        assert target.equals(TownStructures.currentBuildTarget(site));
        assert ConstructionManager.ownsTarget(site, target, first, 399);
        assert !ConstructionManager.ownsTarget(site, target, first, 400);
        assert ConstructionManager.claim(site, second, 400) == task;
        ConstructionManager.noteUnreachable(site, target.pos(), first, 401);
        assert task.claim.equals(second);
        int originalSize = task.steps.size();
        int index = task.steps.getFirst();
        ConstructionManager.noteUnreachable(site, target.pos(), second, 402);
        assert task.claim == null && task.steps.getLast() == index && task.steps.size() == originalSize;
        var restored = BuildTask.load(task.save());
        assert restored.retryAfter == 802 && restored.steps.equals(task.steps);

        site.buildTasks.clear();
        restored.steps.clear();
        restored.steps.add(index);
        site.buildTasks.add(restored);
        for (long now : new long[]{802, 1202, 1602}) {
            // When every slice in the open phase is deferred, claim reopens the
            // soonest one early so builders do not idle on future material runs.
            assert ConstructionManager.claim(site, first, now - 1) == restored;
            assert restored.retryAfter == 0;
            ConstructionManager.noteUnreachable(site, target.pos(), first, now);
            assert site.placedSteps == 0 && !restored.done;
        }
        assert ConstructionManager.claim(site, first, 2002) == restored;
        assert ConstructionManager.nextOpen(site, restored, pos -> target.state()) == null;
        assert ConstructionManager.exhausted(site) && site.placedSteps == 1;
        assert ConstructionManager.claim(site, second, 2003) == null;
        assert TownStructures.currentBuildTarget(site) == null && site.placedSteps == 1;

        // --- Queue-aware material batching ---
        assert ConstructionManager.upcomingSameMaterialCount(null, first, "minecraft:oak_log", 0) == 1;
        assert ConstructionManager.upcomingSameMaterialCount(site, null, "minecraft:oak_log", 0) == 1;
        assert ConstructionManager.upcomingSameMaterialCount(site, first, null, 0) == 1;
        assert ConstructionManager.upcomingSameMaterialCount(site, first, " ", 0) == 1;
        assert ConstructionManager.fetchCount(null, first, "minecraft:oak_log", 0) == 0;
        assert ConstructionManager.fetchCount(site, null, "minecraft:oak_log", 0) == 0;
        assert ConstructionManager.fetchCount(site, first, null, 0) == 0;
        assert ConstructionManager.fetchCount(site, first, " ", 0) == 0;

        var queueSite = new BuildingInstance(UUID.randomUUID(), id, 0, 70, 0, 1, BuildingStatus.CONSTRUCTION);
        List<BuildingType.BuildStep> plan = queueSite.type().buildSteps(1);
        int runStart = -1;
        for (int i = 1; i + 2 < plan.size(); i++) {
            String head = plan.get(i).requiredItem();
            if (head != null && head.equals(plan.get(i + 1).requiredItem())
                    && !head.equals(plan.get(0).requiredItem())
                    && !head.equals(plan.get(i + 2).requiredItem())) {
                runStart = i;
                break;
            }
        }
        assert runStart > 0;
        String queuedItem = plan.get(runStart).requiredItem();
        var owned = new BuildTask();
        owned.phase = "foundation";
        owned.claim = first;
        owned.claimUntil = 1001;
        owned.steps.add(runStart);
        owned.steps.add(runStart + 1);
        owned.steps.add(runStart + 2);
        queueSite.buildTasks.add(owned);
        assert ConstructionManager.upcomingSameMaterialCount(queueSite, first, queuedItem, 1000) == 2;
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 2;
        assert ConstructionManager.fetchCount(queueSite, first, "minecraft:bedrock", 1000) == 0;
        assert legacyCount(plan, 0, queuedItem) == 1;
        assert ConstructionManager.upcomingSameMaterialCount(queueSite, second, queuedItem, 1000) == 1;
        assert ConstructionManager.fetchCount(queueSite, second, queuedItem, 1000) == 0;
        owned.claim = null;
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 0;
        owned.claim = first;
        assert ConstructionManager.upcomingSameMaterialCount(queueSite, first, queuedItem, 1001) == 1;
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1001) == 0;
        owned.claimUntil = 1002;
        owned.retryAfter = 1001;
        assert ConstructionManager.upcomingSameMaterialCount(queueSite, first, queuedItem, 1000) == 1;
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 0;
        owned.retryAfter = 0;
        owned.done = true;
        assert ConstructionManager.upcomingSameMaterialCount(queueSite, first, queuedItem, 1000) == 1;
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 0;
        owned.done = false;
        owned.steps.set(1, -1);
        assert ConstructionManager.upcomingSameMaterialCount(queueSite, first, queuedItem, 1000) == 1;
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 1;
        owned.steps.set(1, plan.size() + 10);
        assert ConstructionManager.upcomingSameMaterialCount(queueSite, first, queuedItem, 1000) == 1;
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 1;
        owned.steps.set(0, -1);
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 0;
        owned.steps.set(0, plan.size() + 10);
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 0;
        owned.steps.set(0, runStart);
        owned.steps.set(1, runStart + 1);

        // Counting must not continue into another task, even for the same worker.
        queueSite.buildTasks.clear();
        var firstTask = new BuildTask();
        firstTask.phase = "foundation";
        firstTask.claim = first;
        firstTask.claimUntil = 1001;
        firstTask.steps.add(runStart);
        var secondTask = new BuildTask();
        secondTask.phase = "foundation";
        secondTask.claim = first;
        secondTask.claimUntil = 1001;
        secondTask.steps.add(runStart + 1);
        queueSite.buildTasks.add(firstTask);
        queueSite.buildTasks.add(secondTask);
        assert ConstructionManager.upcomingSameMaterialCount(queueSite, first, queuedItem, 1000) == 1;
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 1;
        queueSite.buildTasks.clear();
        var currentPhase = new BuildTask();
        currentPhase.phase = "foundation";
        currentPhase.claim = second;
        currentPhase.claimUntil = 1001;
        currentPhase.steps.add(runStart + 1);
        var otherPhase = new BuildTask();
        otherPhase.phase = "walls";
        otherPhase.claim = first;
        otherPhase.claimUntil = 1001;
        otherPhase.steps.add(runStart);
        otherPhase.steps.add(runStart + 1);
        queueSite.buildTasks.add(currentPhase);
        queueSite.buildTasks.add(otherPhase);
        assert ConstructionManager.upcomingSameMaterialCount(queueSite, first, queuedItem, 1000) == 1;
        assert ConstructionManager.fetchCount(queueSite, first, queuedItem, 1000) == 0;

        var fallback = new BuildingInstance(UUID.randomUUID(), id, 0, 70, 0, 1, BuildingStatus.CONSTRUCTION);
        fallback.placedSteps = runStart;
        assert ConstructionManager.upcomingSameMaterialCount(fallback, null, queuedItem, 0) == 2;
        assert ConstructionManager.fetchCount(fallback, first, queuedItem, 0) == 2;
        assert ConstructionManager.fetchCount(fallback, first, "minecraft:bedrock", 0) == 0;
        fallback.status = BuildingStatus.UNDER_CONSTRUCTION;
        assert ConstructionManager.fetchCount(fallback, first, queuedItem, 0) == 2;
        fallback.status = BuildingStatus.UNDER_RENOVATION;
        assert ConstructionManager.fetchCount(fallback, first, queuedItem, 0) == 2;
        fallback.status = BuildingStatus.COMPLETE;
        assert ConstructionManager.fetchCount(fallback, first, queuedItem, 0) == 0;
        fallback.status = BuildingStatus.CONSTRUCTION;

        // New oak at indices 2, 3, 4. The diff starts at index 2 of the full plan.
        var levels = com.google.gson.JsonParser.parseString("""
                {"palette":{"a":"minecraft:oak_planks","b":"minecraft:stone"},
                 "origin":{"x":0,"y":0,"z":0},"anchor":{"x":0,"y":0,"z":0},
                 "level_layers":[[["aaabbbbaa"]],[["aaaaaaabb"]]]}
                """).getAsJsonObject();
        var upgradeId = ResourceLocation.parse("civitas:upgrade_fixture");
        var staged = BuildingType.decodeLevels(upgradeId, levels, BuildingType::decodeLayerSet);
        var saved = CivitasData.buildingMap();
        CivitasData.setBuildings(Map.of(upgradeId, staged));
        try {
            var upgrade = new BuildingInstance(UUID.randomUUID(), upgradeId, 0, 70, 0, 1, BuildingStatus.UPGRADING);
            upgrade.upgradeTarget = 2;
            upgrade.upgradePlaced = 1;
            String oak = "minecraft:oak_planks";
            assert ConstructionManager.upcomingSameMaterialCount(upgrade, first, oak, 0) == 3;
            assert ConstructionManager.fetchCount(upgrade, first, oak, 0) == 3;
            var batch = new BuildTask();
            batch.claim = first;
            batch.claimUntil = 10;
            batch.steps.addAll(List.of(0, 1, 2, 7));
            upgrade.buildTasks.add(batch);
            var before = batch.save();
            assert ConstructionManager.upcomingSameMaterialCount(upgrade, first, oak, 0) == 3;
            assert ConstructionManager.fetchCount(upgrade, first, oak, 0) == 3;
            var chest = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 3));
            var source = new TownStorage.ContainerSlot(upgrade.corePos(), chest, true);
            assert FetchPlanner.stillNeeded(upgrade, first, oak, 9, source);
            assert !FetchPlanner.stillNeeded(upgrade, second, oak, 9, source);
            assert !FetchPlanner.stillNeeded(upgrade, first, oak, 10, source);
            assert chest.countItem(Items.OAK_PLANKS) == 3;
            chest.removeItem(0, 3);
            assert !FetchPlanner.stillNeeded(upgrade, first, oak, 9, source);
            assert before.equals(batch.save()) && upgrade.upgradePlaced == 1;
        } finally {
            CivitasData.setBuildings(saved);
        }
        lumberCampReplantPlotsStayScoped();
        townHallLightsFollowBeams();
    }

    private static void townHallLightsFollowBeams() {
        ResourceLocation id = ResourceLocation.parse("civitas:town_hall");
        BuildingType hall;
        try (var stream = ConstructionRegression.class.getResourceAsStream(
                "/data/civitas/buildings/town_hall.json")) {
            var json = com.google.gson.JsonParser.parseString(new String(stream.readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            hall = BuildingType.decodeLevels(id, json, BuildingType::decodeLayerSet);
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
        // The standalone regression only bootstraps vanilla blocks. The live
        // hall-frame case requires all 1,153 steps and the registered desk.
        boolean desk = net.minecraft.core.registries.BuiltInRegistries.BLOCK.containsKey(
                ResourceLocation.parse("civitas:town_hall_station"));
        assert hall.authoredLevels() == 4;
        assert hall.buildSteps(1).size() == (desk ? 1153 : 1152) : hall.buildSteps(1).size();
        for (int level = 1; level <= hall.authoredLevels(); level++) {
            int hanging = 0, lights = 0;
            Set<BlockPos> built = new HashSet<>();
            for (var step : hall.buildSteps(level)) {
                var pos = new BlockPos(step.x(), step.y(), step.z());
                assert built.add(pos) : pos;
                assert step.state().getBlock() == hall.stateAt(level, step.x(), step.y(), step.z()).getBlock();
                if (!step.state().is(Blocks.LANTERN)) continue;
                lights++;
                assert "minecraft:lantern".equals(step.requiredItem());
                if (!step.state().getValue(net.minecraft.world.level.block.LanternBlock.HANGING)) continue;
                assert built.contains(pos.above()) : "missing beam at " + pos.above();
                assert !TownStructures.equivalent(Blocks.LANTERN.defaultBlockState(), step.state());
                hanging++;
            }
            assert hanging == 4 && lights == 11 : "hall level " + level + " lanterns " + hanging + "/" + lights;
        }
        var before = CivitasData.buildingMap();
        try {
            CivitasData.setBuildings(Map.of(id, hall));
            for (int level = 1; level <= 4; level++) hallOrderRoundTrip(hall, id, level);
        } finally {
            CivitasData.setBuildings(before);
        }
    }

    private static void hallOrderRoundTrip(BuildingType hall, ResourceLocation id, int level) {
        var site = new BuildingInstance(java.util.UUID.randomUUID(), id, 0, 64, 0, 0, BuildingStatus.CONSTRUCTION);
        site.level = level;
        var plan = hall.buildSteps(level);
        var old = new java.util.ArrayList<>(plan);
        old.sort(java.util.Comparator.comparingInt(BuildingType.BuildStep::y)
                .thenComparingInt(BuildingType.BuildStep::z).thenComparingInt(BuildingType.BuildStep::x));
        site.totalSteps = plan.size();
        // Independently compare the sets on both sides of every saved cut.
        var installed = new java.util.HashSet<BuildingType.BuildStep>();
        int cursor = 0;
        for (int count = 0; count <= plan.size(); count++) {
            site.placedSteps = count;
            int expected = cursor == count ? -1 : cursor;
            assert ConstructionManager.restoreHallOrder(site, plan) == expected : "level " + level + ", cut " + count;
            if (count < plan.size()) installed.add(old.get(count));
            while (cursor < plan.size() && installed.contains(plan.get(cursor))) cursor++;
        }
        site.placedSteps = 0;
        ConstructionManager.ensureTasks(site);
        var current = site.buildTasks.stream().map(t -> java.util.List.copyOf(t.steps)).toList();
        var claim = java.util.UUID.randomUUID();
        site.buildTasks.getFirst().claim = claim;
        var recent = site.save();
        assert recent.getInt("hallStepOrder") == 2;
        recent.remove("hallStepOrder");
        var aligned = BuildingInstance.load(recent);
        assert aligned.buildTasks.stream().map(t -> t.steps).toList().equals(current);
        for (var task : site.buildTasks) task.steps.replaceAll(i -> old.indexOf(plan.get(i)));
        var historic = site.save();
        historic.remove("hallStepOrder");
        var restored = BuildingInstance.load(historic);
        assert restored.buildTasks.getFirst().claim.equals(claim);
        assert restored.buildTasks.stream().map(t -> t.steps).toList().equals(current);
        assert BuildingInstance.load(restored.save()).buildTasks.stream().map(t -> t.steps).toList().equals(current);
        historic.putString("status", "COMPLETE");
        assert BuildingInstance.load(historic).buildTasks.stream().map(t -> t.steps).toList()
                .equals(site.buildTasks.stream().map(t -> t.steps).toList());
    }

    private static void lumberCampReplantPlotsStayScoped() {
        ResourceLocation campId = ResourceLocation.parse("civitas:lumber_camp");
        BuildingType campType;
        try (var stream = ConstructionRegression.class.getResourceAsStream(
                "/data/civitas/buildings/lumber_camp.json")) {
            var json = com.google.gson.JsonParser.parseString(new String(stream.readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            campType = BuildingType.decodeLayerSet(campId, json);
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
        var saved = CivitasData.buildingMap();
        CivitasData.setBuildings(Map.of(campId, campType));
        try {
            UUID founder = UUID.randomUUID();
            var town = new Town(UUID.randomUUID(), "replant-regression", founder, Level.OVERWORLD,
                    new BlockPos(0, -60, 0));
            var camp = new BuildingInstance(UUID.randomUUID(), campId, 0, -60, 0, 0, BuildingStatus.COMPLETE);
            town.buildings.put(camp.id, camp);
            assert town.lumberCamp() == camp;

            Set<BlockPos> authored = new HashSet<>();
            for (BuildingType.BuildStep step : campType.buildSteps(1)) {
                if (step.state().is(Blocks.OAK_SAPLING)) {
                    authored.add(TownStructures.worldPos(camp, step.x(), step.y(), step.z()));
                }
            }
            List<LumberCampReplant.Plot> plots = LumberCampReplant.plots(town, camp);
            assert authored.size() == 12 && campType.buildSteps(1).size() > 12;
            assert campType.buildMaterials().getOrDefault("minecraft:oak_log", 0) > 0
                    : "camp blueprint should still include real log building material outside replant plots";
            assert plots.size() == 12 : "lumber camp must expose exactly its authored sapling plots";
            Set<BlockPos> exposed = new HashSet<>();
            for (LumberCampReplant.Plot plot : plots) {
                assert authored.contains(plot.pos()) : "arbitrary or non-sapling cell exposed as replant plot";
                assert camp.contains(plot.pos()) : "replant plot escaped its lumber camp footprint";
                assert plot.state().is(Blocks.OAK_SAPLING);
                assert exposed.add(plot.pos()) : "duplicate replant plot";
            }
            assert exposed.equals(authored) : "replant plots must match authored oak sapling cells only";
            for (int i = 0; i + 1 < plots.size(); i++) {
                BlockPos left = plots.get(i).pos();
                BlockPos right = plots.get(i + 1).pos();
                assert left.getX() < right.getX()
                        || (left.getX() == right.getX() && left.getY() < right.getY())
                        || (left.getX() == right.getX() && left.getY() == right.getY()
                        && left.getZ() < right.getZ()) : "plots must be deterministic";
            }

            var rotatedTown = new Town(UUID.randomUUID(), "replant-rotated", founder, Level.OVERWORLD,
                    new BlockPos(0, -60, 0));
            var rotatedCamp = new BuildingInstance(UUID.randomUUID(), campId, 0, -60, 0, 1,
                    BuildingStatus.COMPLETE);
            rotatedTown.buildings.put(rotatedCamp.id, rotatedCamp);
            List<LumberCampReplant.Plot> rotated = LumberCampReplant.plots(rotatedTown, rotatedCamp);
            assert rotated.size() == 12;
            Set<BlockPos> rotatedSeen = new HashSet<>();
            for (LumberCampReplant.Plot plot : rotated) {
                assert rotatedCamp.contains(plot.pos()) : "rotated camp plot escaped its footprint";
                assert rotatedSeen.add(plot.pos()) : "rotated camp plot duplicated";
            }

            var siteTown = new Town(UUID.randomUUID(), "replant-unfinished", founder, Level.OVERWORLD,
                    new BlockPos(0, -60, 0));
            var unfinished = new BuildingInstance(UUID.randomUUID(), campId, 0, -60, 0, 0,
                    BuildingStatus.CONSTRUCTION);
            siteTown.buildings.put(unfinished.id, unfinished);
            assert LumberCampReplant.plots(siteTown, unfinished).isEmpty()
                    : "unfinished lumber camp exposed replant plots";

            var other = new BuildingInstance(UUID.randomUUID(), campId, 0, -60, 0, 0,
                    BuildingStatus.PLANNED);
            town.buildings.put(other.id, other);
            assert LumberCampReplant.plots(town, camp).isEmpty()
                    : "a cell claimed by another town building was exposed as a camp replant plot";
            town.buildings.remove(other.id);
            assert LumberCampReplant.plots(town, camp).size() == 12;
        } finally {
            CivitasData.setBuildings(saved);
        }
    }

    private static void playerBed(BuildingInstance site) {
        var mayor = UUID.randomUUID();
        var town = new Town(UUID.randomUUID(), "住宅", mayor, Level.OVERWORLD, BlockPos.ZERO);
        var player = new Member(mayor, "镇长", Member.Role.FOUNDER);
        town.members.put(mayor, player);
        town.buildings.put(site.id, site);
        assert CitizenMigration.spareBeds(town) == 0;
        var home = new BuildingInstance(UUID.randomUUID(), site.typeId, 20, 70, 0, 0, BuildingStatus.COMPLETE);
        town.buildings.put(home.id, home);
        assert CitizenMigration.spareBeds(town) == 1;
        player.homeId = site.id;
        assert CitizenMigration.spareBeds(town) == 1;
        player.homeId = home.id;
        assert CitizenMigration.spareBeds(town) == 0;
        var citizen = new CitizenRecord(UUID.randomUUID(), "居民", 0);
        town.citizens.put(citizen.entityId, citizen);
        assert !CitizenHappiness.housed(town, citizen);
        player.homeId = null;
        assert CitizenHappiness.housed(town, citizen);
        assert CitizenMigration.spareBeds(town) == 0;
    }

    private static int legacyCount(List<BuildingType.BuildStep> plan, int start, String itemId) {
        int count = 0;
        for (int i = Math.max(0, start); i < plan.size(); i++) {
            String need = plan.get(i).requiredItem();
            if (need == null || !itemId.equals(need)) {
                break;
            }
            count++;
        }
        return Math.max(1, count);
    }

}
