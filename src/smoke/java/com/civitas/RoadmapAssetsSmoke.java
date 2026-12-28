package com.civitas;

import com.civitas.block.StationBlock;
import com.civitas.city.BuildingInspector;
import com.civitas.city.ConstructionManager;
import com.civitas.city.District;
import com.civitas.city.DistrictType;
import com.civitas.city.Era;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.civitas.town.TownStructures.worldPos;

/** Isolated, opt-in flat-world asset test. Never targets a named save or drives worker AI. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class RoadmapAssetsSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final boolean queued = scenario.equals("roadmap-queue");
    private final String world = "RoadmapAssets-" + run;
    private final StringBuilder log = new StringBuilder();
    private final ConcurrentHashMap<String,Integer> messages = new ConcurrentHashMap<>();
    private boolean started;
    private volatile boolean finished;
    private Town pendingTown;
    private BuildingInstance pendingBuilding;
    private int overviews;
    private volatile int expectedTab = -1;
    private volatile int screenTicks;
    private volatile String screenFailure;
    private int ticks, index, errors, waiting, verified;
    private List<BuildingType> designs;

    public RoadmapAssetsSmoke() {
        if (run == null || (!queued && !scenario.equals("roadmap-assets"))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
        NeoForge.EVENT_BUS.addListener(this::chat);
    }

    static List<BuildingType> designs() {
        var result = CivitasData.allBuildings().stream()
                .filter(t -> t.blueprintVersion() == 27)
                .sorted(Comparator.comparing(BuildingType::id)).toList();
        check(result.size() == 64, "incomplete " + result.size());
        return result;
    }

    private static boolean overview(BuildingType t) {
        return Set.of("market", "town_hall").contains(t.kind());
    }

    private void chat(ClientChatReceivedEvent event) {
        String message = event.getMessage().getString().replaceAll("§.", "");
        int end = message.indexOf("/4  已完工");
        if (end > 0 && message.contains("  Lv.")) messages.merge(message.substring(0, end + 2), 1, Integer::sum);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (finished) { mc.stop(); return; }
        if (expectedTab >= 0 && mc.screen instanceof com.civitas.client.TownScreen panel) {
            try {
                var tab = panel.getClass().getDeclaredField("tab");
                tab.setAccessible(true);
                check(tab.getInt(panel) == expectedTab, "station opened incorrect tab");
            } catch (Throwable e) { screenFailure = e.toString(); }
            mc.setScreen(null);
            expectedTab = -1;
        }
        if (!started && mc.screen instanceof TitleScreen title) {
            started = true;
            mc.options.pauseOnLostFocus = false;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty() || ++ticks < 35) return;
        ServerLevel level = server.overworld();
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        try {
            if (screenFailure != null) throw new AssertionError(screenFailure);
            if (expectedTab >= 0) {
                check(++screenTicks < 300, "missing screen " + expectedTab);
                return;
            }
            if (designs == null) {
                level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
                level.getGameRules().getRule(GameRules.RULE_DOBLOCKDROPS).set(false, server);
                designs = designs();
            }
            if (index == designs.size() * 4) {
                // Client chat can trail the integrated server by several frames during chunk uploads.
                if (++waiting < 500 && messages.values().stream().mapToInt(Integer::intValue).sum() + overviews < verified) return;
                for (BuildingType type : designs) {
                    if (overview(type)) continue;
                    for (int lv = 1; lv <= 4; lv++) {
                        String header = type.name() + "  Lv." + lv + "/4";
                        long expected = 4 * designs.stream().filter(d -> d.name().equals(type.name())).count();
                        if (messages.getOrDefault(header, 0) != expected) {
                            log.append("FAIL station responses ").append(messages.getOrDefault(header, 0)).append(" / ").append(expected).append(" ").append(header).append('\n');
                            errors++;
                        }
                    }
                }
                finish((errors == 0 ? "PASS" : "FAIL") + " " + scenario + " kinds=" + designs.size()
                        + " cases=" + verified + " replies=" + messages.values().stream().mapToInt(Integer::intValue).sum()
                        + " overviews=" + overviews + " errors=" + errors);
                return;
            }
            BuildingType t = designs.get(index / 4);
            int face = index++ % 4;
            var data = TownSavedData.get(server);
            boolean resumed = pendingTown != null;
            var town = resumed ? pendingTown : new Town(UUID.randomUUID(), "Assets", player.getUUID(), level.dimension(), new BlockPos(0,-60,0));
            if (!resumed) {
                town.radius = 27;
                town.cityEra = Era.MODERN;
                // A permissive test district exercises the command without modifying town defaults.
                town.districts.add(new District(UUID.randomUUID(), DistrictType.NEW_DEVELOPMENT, "Test", town.center, 32));
                data.add(town);
            }
            var b = resumed ? pendingBuilding : new BuildingInstance(UUID.randomUUID(), t.id(), -t.widthForFacing(face)/2,
                    -61, -t.depthForFacing(face)/2, face, BuildingStatus.COMPLETE);
            pendingTown = null;
            pendingBuilding = null;
            try {
                if (!resumed && face == 0) checkSelection(town, t);
                if (!resumed && face == 0 && t.id().getPath().equals(t.kind())) {
                    server.getCommands().performPrefixedCommand(player.createCommandSourceStack().withPermission(2),
                            "civitas propose " + t.kind());
                    check(town.proposals.size() == 1, "proposal");
                    var proposal = town.proposals.values().iterator().next();
                    check(proposal.typeId.equals(t.id()) && proposal.materials.equals(t.buildMaterials()), "bill");
                    TownStructures.removePreview(level, proposal);
                    town.proposals.clear();
                }
                town.buildings.put(b.id, b);
                var anchor = b.anchorPos();
                for (int lv = resumed ? b.level + 1 : 1; lv <= 4; lv++) {
                    if (queued) construct(level, town, b, lv);
                    else if (lv == 1) TownStructures.placeInstant(level, b);
                    else TownStructures.applyAuthoredLevel(level, b, lv);
                    check(b.anchorPos().equals(anchor) && b.level == lv, "upgrade");
                    inspect(level, b, player);
                    verified++;
                    // A packet updates an existing screen. Consume and close it before
                    // another click so a delayed market snapshot cannot reach the hall.
                    if (overview(t) && lv < 4) {
                        pendingTown = town;
                        pendingBuilding = b;
                        index--;
                        return;
                    }
                }
                if (TownStructures.firstDoor(b) == null) {
                    BlockPos edge = SitePlots.perimeterEntrance(b);
                    check(edge.equals(worldPos(b, t.sizeX()/2, 0, t.sizeZ())), "entrance rotation");
                    level.setBlock(edge, Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                    TownStructures.paveRoadToCenter(level, town, b);
                    check(level.getBlockState(edge).is(Blocks.DIRT_PATH), "open plot road start");
                    level.setBlock(edge, Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                }
            } catch (Throwable e) {
                log.append("FAIL ").append(t.id()).append(" f=").append(face).append(" L").append(b.level)
                        .append(" ").append(e).append('\n');
                Civitas.LOGGER.error("Asset check {} facing {} level {}", t.kind(), face, b.level, e);
                errors++;
            } finally {
                if (pendingTown == null) {
                    data.remove(town.id);
                    player.teleportTo(0.5, -55, 0.5);
                    if (queued && b.status != BuildingStatus.COMPLETE) SitePlots.removeSiteFence(level, b);
                    TownStructures.clearSite(level, b, false);
                    for (int x=0; x<t.sizeX(); x++) for (int z=0; z<t.sizeZ(); z++) {
                        level.setBlock(worldPos(b, x, 0, z), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                        for (int y=1; y<=t.sizeY(); y++) {
                            BlockPos pos = worldPos(b,x,y,z);
                            if (!level.isEmptyBlock(pos)) level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                        }
                    }
                }
            }
        } catch (Throwable e) {
            Civitas.LOGGER.error("Roadmap assets", e);
            finish("FAIL " + e);
        }
    }

    private static void checkSelection(Town town, BuildingType type) {
        var style = town.colonyStyle;
        var era = town.cityEra;
        try {
            check(!CivitasData.allStyles().isEmpty(), "no style packs");
            for (var pack : CivitasData.allStyles()) {
                town.colonyStyle = pack.id();
                for (var period : Era.values()) {
                    town.cityEra = period;
                    var selected = CivitasData.resolveBuilding(town, type.kind());
                    check(selected != null && selected.kind().equals(type.kind()) && selected.authoredLevels() == 4
                            && selected.sizeX() == type.sizeX() && selected.sizeZ() == type.sizeZ()
                            && selected.anchorX() == type.anchorX() && selected.anchorY() == type.anchorY()
                            && selected.anchorZ() == type.anchorZ() && selected.coreX() == type.coreX()
                            && selected.coreY() == type.coreY() && selected.coreZ() == type.coreZ(),
                            "selection " + pack.id() + " " + period);
                }
            }
        } finally {
            town.colonyStyle = style;
            town.cityEra = era;
        }
    }

    /** The worker's construction queue and placement API, with supplied items and a prepared flat plot. */
    private static void construct(ServerLevel level, Town town, BuildingInstance b, int lv) {
        var type = b.type();
        var expected = lv == 1 ? type.buildMaterials() : TownStructures.upgradeMaterials(b, lv);
        var bill = new HashMap<String, Integer>();
        if (lv == 1) ConstructionManager.startConstruction(level, town, b);
        else ConstructionManager.startUpgrade(level, town, b, lv);
        check(!b.buildTasks.isEmpty(), "empty construction queue");
        int limit = type.buildSteps(lv).size() * 2 + 1;
        while (b.status != BuildingStatus.COMPLETE) {
            check(--limit > 0, "stalled queue");
            var step = ConstructionManager.currentTarget(b);
            check(step != null, "no active step");
            var pos = step.pos();
            var existing = level.getBlockState(pos);
            var target = step.forExisting(existing);
            check(target.itemId()!=null && BuiltInRegistries.ITEM.containsKey(
                    net.minecraft.resources.ResourceLocation.parse(target.itemId())), "missing item " + target);
            bill.merge(target.itemId(), 1, Integer::sum);
            // Only prepare natural ground, never clear an earlier authored block or a fixture.
            if (pos.getY() == b.originY && existing.is(Blocks.GRASS_BLOCK)
                    && !TownStructures.equivalent(existing, target.state())) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            }
            var result = TownStructures.placeTarget(level,b,target);
            if (result == TownStructures.Placement.BLOCKED) {
                throw new AssertionError("L" + lv + " at " + pos.subtract(new BlockPos(b.originX,b.originY,b.originZ))
                        + " " + existing + " blocks " + target.state());
            }
        }
        check(b.level == lv && ConstructionManager.exhausted(b), "unfinished tasks at " + lv);
        check(expected.equals(bill), "L" + lv + " queue bill differs from quote");
    }

    private void inspect(ServerLevel level, BuildingInstance b, ServerPlayer player) {
        var type = b.type();
        var out = TownStructures.doorFacing(b.facing);
        SitePlots.gentleBorder(level, b);
        check(b.ringPosts.isEmpty(), "unwanted fence");
        check(BuildingInspector.validateFootprint(level, b) && BuildingInspector.validateComplete(level,b), "inspection");
        var steps = type.buildSteps(b.level);
        Set<BlockPos> occupied = new HashSet<>();
        int stations = 0;
        int lights = 0;
        for (var step : steps) {
            var target = TownStructures.targetFor(b, step);
            var actual = level.getBlockState(target.pos());
            check(occupied.add(target.pos()), "duplicate step");
            if (actual.getBlock() instanceof BedBlock) {
                var head = target.pos().relative(actual.getValue(BedBlock.FACING));
                check(occupied.add(head) && level.getBlockState(head).is(actual.getBlock()), "bed head");
            }
            if (actual.getBlock() instanceof StationBlock) stations++;
            if (actual.getLightEmission() > 0) lights++;
            check(actual.canSurvive(level, target.pos()), "support " + actual + " " + target.pos());
            if (!TownStructures.equivalent(actual, target.state())) {
                throw new AssertionError("at " + step.x() + "," + step.y() + "," + step.z()
                        + " actual=" + actual + " expected=" + target.state());
            }
            if (step.door()) {
                check(occupied.add(target.pos().above()), "door collision");
                var door = (DoorBlock) actual.getBlock();
                door.setOpen(null, level, actual, target.pos(), true);
                check(level.getBlockState(target.pos().above()).getValue(DoorBlock.OPEN), "door");
            }
        }
        var desk = b.anchorPos();
        var state = level.getBlockState(desk);
        check(stations == 1 && lights > 0, "lights=" + lights + " stations=" + stations);
        var stationId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        check(stationId.toString().equals("civitas:" + (type.kind().equals("police_station") ? type.kind() : type.kind() + "_station"))
                && stationId.equals(BuiltInRegistries.ITEM.getKey(state.getBlock().asItem()))
                && state.getBlock() instanceof StationBlock station && station.kind().equals(type.kind().equals("police_station") ? "police" : type.kind())
                && state.getValue(StationBlock.FACING) == out.getOpposite(), "station identity/facing");
        // Instant placement adds exactly one decorative porch flower on natural ground.
        var door = TownStructures.firstDoor(b);
        if (!queued && door != null) {
            var spot = door.relative(out, 2).relative(out.getClockWise());
            var flower = switch (Math.floorMod(spot.asLong(), 3)) {
                case 0 -> Blocks.POPPY;
                case 1 -> Blocks.DANDELION;
                default -> Blocks.OXEYE_DAISY;
            };
            if (level.getBlockState(spot).is(flower)) occupied.add(spot);
        }
        Set<BlockPos> clear = new HashSet<>(), reached = new HashSet<>();
        for (int x=0; x<type.sizeX(); x++) for (int z=0; z<type.sizeZ(); z++) {
            BlockPos p = worldPos(b,x,1,z);
            var foot = level.getBlockState(p);
            for (int y=1; y<=type.sizeY(); y++) {
                var cell = p.above(y-1);
                if (!level.isEmptyBlock(cell) && !occupied.contains(cell)) {
                    throw new AssertionError("residue " + x + "," + y + "," + z + " " + level.getBlockState(cell));
                }
            }
            if (level.getBlockState(p.below()).isFaceSturdy(level,p.below(),Direction.UP)
                    && (foot.getBlock() instanceof DoorBlock && foot.getValue(DoorBlock.OPEN)
                    || (foot.isAir() || foot.getBlock() instanceof CarpetBlock) && level.isEmptyBlock(p.above()))) clear.add(p);
        }
        var gate = SitePlots.perimeterEntrance(b);
        var start = new BlockPos(gate.getX(), b.originY+1, gate.getZ()).relative(out.getOpposite());
        var queue = new ArrayDeque<BlockPos>();
        queue.add(start);
        while (!queue.isEmpty()) {
            var p = queue.remove();
            if (!clear.contains(p) || !reached.add(p)) continue;
            for (Direction dir : Direction.Plane.HORIZONTAL) queue.add(p.relative(dir));
        }
        var stand = desk.relative(out.getOpposite());
        check(reached.contains(stand), "operator unreachable from " + start + " to " + stand);
        player.teleportTo(stand.getX()+.5, stand.getY(), stand.getZ()+.5);
        var hit = new BlockHitResult(Vec3.atCenterOf(desk), out.getOpposite(), desk, false);
        var result = player.gameMode.useItemOn(player, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
        check(result.consumesAction(), "click " + result);
        if (overview(type)) {
            var town = TownSavedData.get(level.getServer()).findTownAt(level.dimension(), desk, 3.0D);
            check(town != null && b.isOperational() && town.guiTab == -1, "snapshot not sent");
            screenTicks = 0;
            expectedTab = type.kind().equals("market") ? 4 : 0;
            overviews++;
        }
        log.append(type.id()).append(" f=").append(b.facing).append(" L").append(b.level)
                .append(" steps=").append(steps.size()).append(" lights=").append(lights)
                .append(" reachable=").append(reached.size()).append(" click=").append(result).append('\n');
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

    private void finish(String result) {
        try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n" + log); }
        catch (Exception e) { Civitas.LOGGER.error("Cannot write audit", e); }
        finished = true;
    }
}
