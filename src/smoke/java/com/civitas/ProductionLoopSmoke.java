package com.civitas;

import com.civitas.client.TownScreen;
import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;

/** Approves only a real planner offer through the town UI in an isolated continuation. */
final class ProductionLoopSmoke {
    private final Path receipt = Path.of("farm-site.txt");
    private final boolean requestedSupplies = Files.exists(Path.of("farm-mayor-fixture.txt"));
    private final Path supplyLog = Path.of("farm-supply.txt");
    private volatile UUID pending;
    private volatile int stage;
    private final java.util.concurrent.atomic.AtomicReference<Supply> request = new java.util.concurrent.atomic.AtomicReference<>();
    private int supplied;
    private int previousWarehouse = -1, previousBarrels, previousFarmer, previousCarrier;
    private int deposited, collected;
    private final java.util.Set<net.minecraft.core.BlockPos> mature = new java.util.HashSet<>();
    private boolean harvested;
    private boolean hauled;
    private final Path productionReceipt = Path.of("farm-production.txt");
    private String restartIdentity;

    private record Supply(String path, int amount) {}

    void chat(String text) {
        if (!requestedSupplies || text == null || !text.contains("镇长补给请求")) return;
        if (!text.contains("农场")) return;
        var match = java.util.regex.Pattern.compile("([a-z0-9_]+)×([1-9][0-9]*)").matcher(text.replaceAll("§.", ""));
        if (match.find()) request.set(new Supply(match.group(1), Integer.parseInt(match.group(2))));
    }

    void client(Minecraft mc) {
        if (stage == 1 && mc.player != null && mc.screen == null) {
            mc.player.connection.sendCommand("civitas gui");
            stage = 2;
        } else if (mc.screen instanceof TownScreen screen) {
            if (stage == 5) {
                screen.onClose();
                stage = 6;
            } else if (stage == 2) {
                if (press(screen,"提案",0)) stage = 3;
            } else if (stage == 3) {
                try {
                    var field = TownScreen.class.getDeclaredField("snapshot");
                    field.setAccessible(true);
                    var list = ((CompoundTag)field.get(screen)).getList("proposals",10);
                    var page = TownScreen.class.getDeclaredField("proposalPage");
                    page.setAccessible(true);
                    int index = 0;
                    while (index < list.size() && !pending.equals(list.getCompound(index).getUUID("id"))) index++;
                    if (index == list.size()) return;
                    int current = page.getInt(screen);
                    if (current != index / 2) {
                        press(screen, current < index / 2 ? "下一页" : "上一页", 0);
                        return;
                    }
                    var offer = list.getCompound(index);
                    Civitas.LOGGER.info("Farm GUI offer {} {} at {} {} {}",pending,offer.getString("type"),
                            offer.getInt("x"),offer.getInt("y"),offer.getInt("z"));
                    stage = 4;
                    if (!press(screen,"§a批准",index % 2)) stage = 3;
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    private static boolean press(TownScreen screen, String label, int index) {
        for (var child : screen.children()) {
            if (child instanceof Button b && b.getMessage().getString().equals(label) && index-- == 0 && b.active) {
                b.onPress();
                return true;
            }
        }
        return false;
    }

    void server(ServerLevel level, Town town, int ticks, int duration) throws java.io.IOException {
        var farms = town.buildingList().stream().filter(b -> BuildingType.isKind(b.typeId,"farm")).toList();
        long offers = town.proposalList().stream().filter(p -> BuildingType.isKind(p.typeId,"farm")).count();
        if (farms.size() + offers > 1) throw new AssertionError("duplicate farm or proposal");
        var farm = farms.isEmpty() ? null : farms.getFirst();
        if (ticks == 20 || ticks % 200 == 0 || ticks > duration) snapshotForeignLogs(level, town);
        assertForeignBuildingsIntact(level);
        if (ticks == 20 && Files.exists(receipt)) {
            if (farm == null || !farm.id.toString().equals(Files.readString(receipt)))
                throw new AssertionError("farm identity changed");
            if (Files.exists(productionReceipt)) {
                restartIdentity = Files.readString(productionReceipt);
                if (!farm.isOperational() || !restartIdentity.equals(productionIdentity(town, farm.id)))
                    throw new AssertionError("farm or farmer changed after restart");
                Civitas.LOGGER.info("Farm production reload {} wheat={}", restartIdentity,
                        TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:wheat"));
            }
            stage = 6;
        }
        if (stage == 0 && farm == null && ticks >= 30) {
            for (var p : town.proposalList()) if (BuildingType.isKind(p.typeId,"farm")) {
                // Check the actual offer, before sending approval or changing the site.
                int[] size = p.type().rotateSize(p.facing);
                for (int x = p.originX; x < p.originX + size[0]; x++)
                    for (int z = p.originZ; z < p.originZ + size[1]; z++) {
                        int top = TownStructures.terrainTop(level, x, z);
                        var ground = new net.minecraft.core.BlockPos(x, top, z);
                        if (Math.abs(top - p.originY) > TownStructures.MAX_FARM_GRADE
                                || !level.getFluidState(ground.above()).isEmpty()
                                || !level.getFluidState(ground).isEmpty()) throw new AssertionError("unsafe farm " + ground);
                    }
                pending = p.id;
                stage = 1;
                break;
            }
        }
        if (stage == 4 && !town.proposals.containsKey(pending)) {
            if (farm == null) {
                stage = 0;
            } else {
                Files.writeString(receipt, farm.id.toString());
                stage = 5;
            }
        }
        Supply pendingSupply = request.getAndSet(null);
        if (pendingSupply != null && farm != null) supply(level, town, farm, pendingSupply);
        if (farm != null && farm.isOperational()) {
            observeProduction(level, town, farm, ticks);
        }
        if (ticks == 20 || ticks % 500 == 0 || ticks > duration) {
            Civitas.LOGGER.info("Farm check {} gui={} pending={} planner={} food={} ledger={} site={} next={} supplied={}",ticks,stage,
                    town.proposalList().stream().map(p -> p.typeId).toList(),town.plannerStatus,
                    TownManager.foodCount(level,town),town.foodCount(),farm == null ? "-" :
                    farm.id + " " + farm.status + " " + farm.placedSteps + "/" + farm.totalSteps + " chest=" + farm.hasSiteChest,
                    farm == null ? null : TownStructures.currentBuildTarget(farm), supplied);
            if (farm != null) {
                var stock = TownStorage.siteAndWarehouse(level, town, farm);
                Civitas.LOGGER.info("Farm timber oak={} planks={} spruce={}", TownStorage.count(stock,"minecraft:oak_log"),
                        TownStorage.count(stock,"minecraft:oak_planks"), TownStorage.count(stock,"minecraft:spruce_log"));
                Civitas.LOGGER.info("Farm masonry bricks={} stone={} cobble={}", TownStorage.count(stock,"minecraft:stone_bricks"),
                        TownStorage.count(stock,"minecraft:stone"), TownStorage.count(stock,"minecraft:cobblestone"));
                int above = 0, gaps = 0;
                int[] size = farm.footprint();
                for (int x = 0; x < size[0]; x++) for (int z = 0; z < size[1]; z++) {
                    var p = new net.minecraft.core.BlockPos(farm.originX+x, farm.originY, farm.originZ+z);
                    if (level.getBlockState(p.below()).canBeReplaced()) gaps++;
                    for (int h = 1; h < farm.type().sizeY(); h++)
                        if (!level.getBlockState(p.above(h)).canBeReplaced()) above++;
                }
                Civitas.LOGGER.info("Farm grade solids={} gaps={} entrance={}",above,gaps,
                        com.civitas.town.SitePlots.outsideEntrance(farm));
                for (var c : town.aliveCitizens()) if (level.getEntity(c.entityId) instanceof CitizenEntity worker)
                    Civitas.LOGGER.info("Farm worker {} {} at {} action={}",c.entityId,c.jobId,worker.position(),worker.activity() + " enclosed=" + worker.caughtBetweenFences() + " step=" + worker.maxUpStep() + " path=" + worker.getNavigation().getTargetPos()
                            + " done=" + worker.getNavigation().isDone());
            }
        }
        if (ticks > duration && (stage != 6 || farm == null || !Files.exists(receipt)))
            throw new AssertionError("farm offer or approval " + stage + " " + town.plannerStatus);
        if (ticks > duration && farm != null) {
            int gaps = 0;
            int[] size = farm.footprint();
            for (int x = 0; x < size[0]; x++) for (int z = 0; z < size[1]; z++) {
                var p = new net.minecraft.core.BlockPos(farm.originX + x, farm.originY, farm.originZ + z);
                if (level.getBlockState(p.below()).canBeReplaced()) gaps++;
            }
            if (gaps > 0) throw new AssertionError("farm gaps remain " + gaps);
            if (!farm.isOperational())
                throw new AssertionError("farm not operational " + farm.status + " " + farm.placedSteps + "/" + farm.totalSteps);
            if (farm.placedSteps != farm.totalSteps) throw new AssertionError("farm progress");
            verifyHuts(level, town);
            // A seven-block trench is fed by one bucket. Follow flowing cells
            // upstream to a real source and verify the planted soil stays wet.
            int sources = 0, channels = 0, wet = 0;
            for (var step : farm.type().buildSteps(farm.level)) {
                var pos = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
                if (step.state().is(Blocks.WHEAT)) {
                    var soil = level.getBlockState(pos.below());
                    if (!soil.is(Blocks.FARMLAND) || soil.getValue(net.minecraft.world.level.block.FarmBlock.MOISTURE) == 0)
                        throw new AssertionError("dry crop " + pos);
                    wet++;
                }
                if (!step.state().is(Blocks.WATER)) continue;
                channels++;
                if (level.getFluidState(pos).isSource()) sources++;
                var cursor = pos;
                while (true) {
                    if (!level.getBlockState(cursor).is(Blocks.WATER))
                        throw new AssertionError("missing channel " + cursor);
                    var fluid = level.getFluidState(cursor);
                    if (fluid.isSource()) break;
                    var next = cursor;
                    for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                        var candidate = cursor.relative(dir);
                        if (level.getBlockState(candidate).is(Blocks.WATER)
                                && level.getFluidState(candidate).getAmount() > fluid.getAmount()) {
                            next = candidate;
                            break;
                        }
                    }
                    if (next.equals(cursor)) throw new AssertionError("unfed channel " + pos);
                    cursor = next;
                }
            }
            if (wet == 0) throw new AssertionError("no irrigated crops");
            Civitas.LOGGER.info("Farm water channels={} wet crop beds={}", channels, wet);
            if (sources == 0 || farm.hasSiteChest
                    || com.civitas.ai.mc.NewTownAccessSavedData.get(level.getServer()).find(farm.id) != null)
                throw new AssertionError("farm handover sources=" + sources + " chest=" + farm.hasSiteChest);
            Civitas.LOGGER.info("Farm handover sources={} gaps={} no site chest or temporary access", sources, gaps);
            String identity = productionIdentity(town, farm.id);
            if (restartIdentity != null) {
                if (!identity.equals(restartIdentity)) throw new AssertionError("farmer reassigned during reload");
            } else {
                if (!harvested || !hauled) throw new AssertionError("farm production harvest=" + harvested + " hauled=" + hauled);
                Files.writeString(productionReceipt, identity);
            }
        }
    }

    private static void verifyHuts(ServerLevel level, Town town) {
        var huts = town.buildingList().stream().filter(b -> BuildingType.isKind(b.typeId, "builder_hut")).toList();
        if (huts.size() != 1) throw new AssertionError("hut count " + huts.size());
        var hut = huts.getFirst();
        if (!hut.isOperational() || hut.blueprintVersion != 17 || hut.placedSteps != 246
                || TownStorage.siteContainer(level, hut) == null
                || hut.history.stream().filter(h -> "completed".equals(h.event)).count() != 1
                || town.aliveCitizens().stream().noneMatch(c -> "civitas:builder".equals(c.jobId)))
            throw new AssertionError("legacy worksite changed");
        // Detached probes validate lookup only. Never place them in the town.
        for (String style : java.util.List.of("", "styles/medieval_oak/", "styles/colonial/", "styles/nordic/")) {
            for (String era : java.util.List.of("", "eras/traditional/")) {
                var id = ResourceLocation.fromNamespaceAndPath("civitas", style + era + "builder_hut");
                var probe = new com.civitas.town.BuildingInstance(UUID.randomUUID(), id, 0, 0, 0, 0, hut.status);
                if (probe.blueprintVersion < 25 || probe.type().buildSteps(1).stream().noneMatch(step ->
                        BuiltInRegistries.BLOCK.getKey(step.state().getBlock()).toString().equals("civitas:builder_hut_station")))
                    throw new AssertionError("missing current station " + id);
                probe.blueprintVersion = 17;
                if (probe.type().blueprintVersion() != 17 || probe.type().buildSteps(1).stream()
                        .noneMatch(step -> step.state().is(Blocks.CRAFTING_TABLE)))
                    throw new AssertionError("missing legacy table " + id);
            }
        }
        Civitas.LOGGER.info("Verified legacy worksite and eight old/current hut lookups");
    }

    private static String productionIdentity(Town town, UUID id) {
        var farmers = town.aliveCitizens().stream().filter(c -> "civitas:farmer".equals(c.jobId))
                .map(c -> c.entityId.toString()).sorted().toList();
        if (farmers.isEmpty() || farmers.size() > town.jobSlots("civitas:farmer"))
            throw new AssertionError("farm staffing " + farmers);
        return id + " " + farmers;
    }

    private final java.util.Map<net.minecraft.core.BlockPos, String> foreignLogs = new LinkedHashMap<>();

    private void snapshotForeignLogs(ServerLevel level, Town town) throws java.io.IOException {
        for (var building : town.buildingList()) {
            if (BuildingType.isKind(building.typeId, "farm") || building.type() == null) continue;
            int[] size = building.footprint();
            for (int x = 0; x < size[0]; x++) for (int z = 0; z < size[1]; z++)
                for (int y = 0; y < building.type().sizeY(); y++) {
                    var pos = new net.minecraft.core.BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (!level.hasChunkAt(pos)) continue;
                    var state = level.getBlockState(pos);
                    if (!state.is(net.minecraft.tags.BlockTags.LOGS)) continue;
                    String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    String previous = foreignLogs.putIfAbsent(pos.immutable(), id);
                    if (previous != null && !previous.equals(id))
                        throw new AssertionError("existing building log changed " + pos + " " + previous + " -> " + id);
                }
        }
        var baseline = Path.of("farm-protected-logs.txt");
        var records = foreignLogs.entrySet().stream().map(e -> e.getKey().asLong() + " " + e.getValue()).sorted().toList();
        if (!Files.exists(baseline)) {
            if (!records.isEmpty()) Files.write(baseline, records);
        } else if (!records.containsAll(Files.readAllLines(baseline))) {
            throw new AssertionError("foreign building logs changed across restart");
        }
    }

    private void assertForeignBuildingsIntact(ServerLevel level) {
        for (var entry : foreignLogs.entrySet()) {
            var state = level.getBlockState(entry.getKey());
            String id = state.isAir() ? "minecraft:air" : BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            if (!entry.getValue().equals(id))
                throw new AssertionError("existing building log removed " + entry.getKey() + " " + entry.getValue() + " -> " + id);
        }
    }

    private void supply(ServerLevel level, Town town, com.civitas.town.BuildingInstance farm, Supply supply)
            throws java.io.IOException {
        ResourceLocation id = ResourceLocation.tryParse("minecraft:" + supply.path());
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null || item == Items.AIR) return;
        var stock = TownStorage.siteAndWarehouse(level, town, farm);
        // Top up when the next blueprint cell still lacks a workable stack.
        if (TownStorage.count(stock, id.toString()) >= Math.max(1, Math.min(supply.amount(), 8))) return;
        int amount = Math.min(supply.amount(), 16);
        if (TownStorage.insert(TownStorage.warehouseContainers(level, town), new ItemStack(item, amount)) != 0)
            throw new AssertionError("farm supply overflow " + id);
        supplied += amount;
        Files.writeString(supplyLog, (Files.exists(supplyLog) ? Files.readString(supplyLog) : "")
                + id + "x" + amount + "\n");
        Civitas.LOGGER.info("Mayor delivered {} x{} farm={} supplied={}", id, amount, farm.placedSteps, supplied);
    }

    private void observeProduction(ServerLevel level, Town town, com.civitas.town.BuildingInstance farm, int ticks) {
        var crop = (CropBlock) Blocks.WHEAT;
        int ripe = 0, planted = 0, farmland = 0;
        for (var step : farm.type().buildSteps(farm.level)) {
            if (!step.state().is(Blocks.WHEAT)) continue;
            var pos = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
            var state = level.getBlockState(pos);
            if (level.getBlockState(pos.below()).is(Blocks.FARMLAND)) farmland++;
            if (state.is(crop)) {
                planted++;
                if (crop.isMaxAge(state)) {
                    ripe++;
                    mature.add(pos.immutable());
                } else if (mature.remove(pos) && crop.getAge(state) == 0) {
                    for (var c : town.aliveCitizens()) {
                        if ("civitas:farmer".equals(c.jobId) && level.getEntity(c.entityId) instanceof CitizenEntity worker
                                && worker.blockPosition().distSqr(pos) <= 36 && worker.inventory().countItem(Items.WHEAT) > 0)
                            harvested = true;
                    }
                }
            }
        }
        int warehouseWheat = TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:wheat");
        int barrels = 0, farmerWheat = 0, carrierWheat = 0;
        for (var step : farm.type().buildSteps(farm.level)) {
            if (!step.state().is(Blocks.BARREL)) continue;
            var p = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
            if (level.getBlockEntity(p) instanceof net.minecraft.world.Container box)
                barrels += box.countItem(Items.WHEAT);
        }
        for (var c : town.aliveCitizens()) {
            if (!(level.getEntity(c.entityId) instanceof CitizenEntity worker)) continue;
            if ("civitas:farmer".equals(c.jobId)) farmerWheat += worker.countItem("minecraft:wheat");
            if ("civitas:hauler".equals(c.jobId)) carrierWheat += worker.countItem("minecraft:wheat");
        }
        // A hauler may arrive with wheat from a seed nursery. Require both
        // sides of each transfer after a witnessed harvest and replant.
        if (previousWarehouse >= 0 && harvested) {
            deposited += Math.max(0, Math.min(previousFarmer - farmerWheat, barrels - previousBarrels));
            int pickup = Math.max(0, Math.min(deposited,
                    Math.min(previousBarrels - barrels, carrierWheat - previousCarrier)));
            deposited -= pickup;
            collected += pickup;
            int delivered = Math.min(collected,
                    Math.min(previousCarrier - carrierWheat, warehouseWheat - previousWarehouse));
            if (delivered > 0) {
                collected -= delivered;
                hauled = true;
                Civitas.LOGGER.info("Farm verified wheat delivery {} warehouse {} -> {}", delivered,
                        previousWarehouse, warehouseWheat);
            }
        }
        previousWarehouse = warehouseWheat;
        previousFarmer = farmerWheat;
        previousBarrels = barrels;
        previousCarrier = carrierWheat;
        boolean farmerSeen = town.aliveCitizens().stream().anyMatch(c -> "civitas:farmer".equals(c.jobId));

        if (ticks % 500 == 0) {
            Civitas.LOGGER.info("Farm produce farmer={} farmland={} planted={} ripe={} wheatWarehouse={} harvested={} hauled={} farmerBag={} barrels={} haulerBag={}",
                    farmerSeen, farmland, planted, ripe, warehouseWheat, harvested, hauled, farmerWheat, barrels, carrierWheat);
        }
    }
}
