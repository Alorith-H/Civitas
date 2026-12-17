package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.mc.nav.McNavPassage;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Small real-client fixture for the r47 roof-supply failure.
 * All blueprint blocks except two adjacent upper roof cells are preplaced as
 * fixture state; the two remaining cells are real runtime work.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class RoofScaffoldSupplySmoke {
    private static final int TICK_RATE = 200;
    private static final int SECOND_WAIT_LIMIT = 600;
    private static final String SCAFFOLD = "minecraft:scaffolding";
    private static final String SLAB = "minecraft:spruce_slab";

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "Construction-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private final Map<String, Integer> supplied = new LinkedHashMap<>();
    private final Map<String, Integer> baseline = new LinkedHashMap<>();
    private final Map<String, Integer> placedByRuntime = new LinkedHashMap<>();
    private final List<TownStructures.BuildTarget> deferredFixture = new ArrayList<>();
    private final Set<BlockPos> fixtureCells = new HashSet<>();
    private boolean started;
    private volatile boolean finished;
    private long deadline;
    private int ticks;
    private int lastPlaced = -1;
    private int firstIndex = -1;
    private int secondIndex = -1;
    private int secondRequestTick = -1;
    private boolean secondRequested;
    private boolean secondPlacedLogged;
    private Town town;
    private BuildingInstance site;
    private BlockPos siteChest;
    private BlockPos firstPos;
    private BlockPos secondPos;
    private BlockState firstState;
    private BlockState secondState;

    public RoofScaffoldSupplySmoke() {
        if (run == null || !"roof-scaffold-supply".equals(scenario)) return;
        if (!UUID.fromString(run).toString().equals(run)) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
        deadline = System.nanoTime() + 600_000_000_000L;
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (finished || System.nanoTime() > deadline) {
            mc.stop();
            return;
        }
        if (resume != null || mc.getOverlay() != null) return;
        if (!started && mc.screen instanceof TitleScreen title) {
            started = true;
            mc.options.pauseOnLostFocus = false;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                            .createWorldDimensions(), title);
        }
    }

    private void server(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        ServerLevel level = server.overworld();
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        try {
            ticks++;
            if (resume != null) {
                if (ticks < 30) return;
                verifyRestart(level);
                return;
            }
            if (ticks < 20) return;
            if (ticks == 20) {
                setup(level, server, player);
                return;
            }
            if (ticks == 30 && !deferredFixture.isEmpty()) {
                for (TownStructures.BuildTarget target : deferredFixture) placeBlueprintFixture(level, target);
                note("ROOF fixture deferred doors/beds placed=" + deferredFixture.size());
                deferredFixture.clear();
            }
            monitor(level);
        } catch (Throwable failure) {
            Civitas.LOGGER.error("Roof scaffold supply smoke failed", failure);
            finish("FAIL " + failure);
        }
    }
    private void setup(ServerLevel level, MinecraftServer server, ServerPlayer player) {
        BlockPos center = foundingCenter(level, player.blockPosition());
        check(center != null, "no flat founding site");
        Direction facing = player.getDirection();
        BlockPos click = center.relative(facing.getOpposite(), 8);
        player.teleportTo(click.getX() + 0.5D, TownStructures.terrainTop(level, click.getX(), click.getZ()) + 1.0D,
                click.getZ() + 0.5D);
        boolean founded = TownManager.foundTown(player, player.blockPosition(), "RoofSupplySmoke", "medieval_oak");
        check(founded, "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        site = town.buildingList().stream()
                .filter(b -> b.typeId != null && BuildingType.isKind(b.typeId, "town_hall"))
                .findFirst().orElse(null);
        check(site != null && site.type() != null, "hall site missing");
        List<BuildingType.BuildStep> steps = site.type().buildSteps(site.level);
        check(steps.size() == 1115, "town hall blueprint denominator changed: " + steps.size());
        for (int i = 0; i < steps.size(); i++) {
            BuildingType.BuildStep step = steps.get(i);
            if (step.x() == 14 && step.y() == 7 && step.z() == 2) firstIndex = i;
            if (step.x() == 14 && step.y() == 7 && step.z() == 3) secondIndex = i;
        }
        check(firstIndex >= 0 && secondIndex > firstIndex, "roof target steps missing");
        for (int i = 0; i < steps.size(); i++) {
            if (i == firstIndex || i == secondIndex) continue;
            TownStructures.BuildTarget target = TownStructures.targetFor(site, steps.get(i));
            check(target != null, "missing fixture blueprint target " + i);
            BlockState state = target.state();
            if (state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock
                    || state.getBlock() instanceof net.minecraft.world.level.block.BedBlock) {
                deferredFixture.add(target);
                fixtureCells.add(target.pos().immutable());
                if (state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock) {
                    fixtureCells.add(target.pos().above().immutable());
                } else if (state.getBlock() instanceof net.minecraft.world.level.block.BedBlock
                        && state.getValue(net.minecraft.world.level.block.BedBlock.PART)
                                == net.minecraft.world.level.block.state.properties.BedPart.FOOT) {
                    fixtureCells.add(target.pos().relative(
                            state.getValue(net.minecraft.world.level.block.BedBlock.FACING)).immutable());
                }
                continue;
            }
            placeBlueprintFixture(level, target);
            fixtureCells.add(target.pos().immutable());
        }
        int[] footprint = site.footprint();
        int height = site.type().sizeY();
        for (int x = site.originX; x < site.originX + footprint[0]; x++) {
            for (int z = site.originZ; z < site.originZ + footprint[1]; z++) {
                for (int y = site.originY; y < site.originY + height; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (fixtureCells.contains(pos)) continue;
                    BlockState state = level.getBlockState(pos);
                    if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
                            || state.is(net.minecraft.world.level.block.Blocks.SHORT_GRASS)
                            || state.is(net.minecraft.tags.BlockTags.FLOWERS)) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                    }
                }
            }
        }
        note("ROOF fixture deferred=" + deferredFixture.size());
        site.placedSteps = firstIndex;
        site.totalSteps = steps.size();
        site.status = BuildingStatus.CONSTRUCTION;
        TownStructures.BuildTarget first = TownStructures.targetFor(site, steps.get(firstIndex));
        TownStructures.BuildTarget second = TownStructures.targetFor(site, steps.get(secondIndex));
        check(first != null && second != null, "roof target mapping missing");
        firstPos = first.pos().immutable();
        secondPos = second.pos().immutable();
        firstState = first.state();
        secondState = second.state();
        check(SLAB.equals(first.itemId()) && SLAB.equals(second.itemId()),
                "unexpected roof target items first=" + first.itemId() + " second=" + second.itemId());
        check(!TownStructures.equivalent(level.getBlockState(firstPos), firstState), "first fixture target already built");
        check(!TownStructures.equivalent(level.getBlockState(secondPos), secondState), "second fixture target already built");
        placedByRuntime.put(SLAB, 2);
        siteChest = placePlayerSiteChest(level);
        Map<String, Integer> before = residualItems(level);
        for (String item : List.of(SCAFFOLD, SLAB)) {
            baseline.put(item, before.getOrDefault(item, 0));
        }
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(server);
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.hasTown(town.id)
                && ai.townMode(town.id) == ControlMode.NEW, "new world did not default to NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "NEW runtime is not active");
        note("ROOF setup world=" + world + " default=NEW town=NEW drives=true executor=NEW preset=FLAT"
                + " totalSteps=" + site.totalSteps + " prebuilt=" + (steps.size() - 2)
                + " firstStep=" + firstIndex + " secondStep=" + secondIndex
                + " first=" + firstPos.toShortString() + " second=" + secondPos.toShortString()
                + " origin=" + site.originX + "," + site.originY + "," + site.originZ
                + " chest=" + siteChest.toShortString() + " baseline=" + baseline + " tickRate=" + TICK_RATE);
        note("ROOF REQUEST #0 kind=high-access-support item=" + SCAFFOLD + " qty=6 target=" + firstPos.toShortString());
        int scaffoldAdded = deliver(level, SCAFFOLD, 6);
        check(scaffoldAdded == 6, "scaffolding did not enter real chest: " + scaffoldAdded);
        supplied.merge(SCAFFOLD, scaffoldAdded, Integer::sum);
        note("ROOF SUPPLY #0 item=" + SCAFFOLD + " inserted=" + scaffoldAdded + " allSupplied=" + suppliedTotal());
        note("ROOF REQUEST #1 kind=roof-batch item=" + SLAB + " qty=1 target=" + firstPos.toShortString());
        int firstAdded = deliver(level, SLAB, 1);
        check(firstAdded == 1, "first roof slab did not enter real chest: " + firstAdded);
        supplied.merge(SLAB, firstAdded, Integer::sum);
        note("ROOF SUPPLY #1 item=" + SLAB + " inserted=" + firstAdded + " allSupplied=" + suppliedTotal());
        server.tickRateManager().setTickRate(TICK_RATE);
        lastPlaced = site.placedSteps;
        verifyNewOnlyBoundary(level, "setup", true);
        note("ROOF citizens " + people(level));
    }

    private void verifyNewOnlyBoundary(ServerLevel level, String point, boolean expectCitizens) {
        CivitasAiRuntime runtime = CivitasAiRuntime.get(level);
        CivitasAiSavedData before = CivitasAiSavedData.getIfPresent(level.getServer());
        check(before != null && before.defaultMode() == ControlMode.NEW && before.townMode(town.id) == ControlMode.NEW,
                "NEW-only boundary failed before retired switch at " + point);
        int ownersBefore = runtime.owners().holders().size();
        CivitasAiRuntime.ModeSwitch switched = CivitasAiRuntime.switchTownMode(level, town.id,
                level.dimension().location().toString(), ControlMode.LEGACY, "RoofScaffoldSupplySmoke");
        check(!switched.changed() && switched.from() == ControlMode.NEW && switched.to() == ControlMode.NEW
                        && switched.releasedOwners() == 0,
                "retired LEGACY switch changed state at " + point + ": " + switched);
        CivitasAiSavedData after = CivitasAiSavedData.getIfPresent(level.getServer());
        check(after != null && after.defaultMode() == ControlMode.NEW && after.townMode(town.id) == ControlMode.NEW,
                "retired LEGACY switch mutated saved mode at " + point);
        check(runtime.drivesThisLevel() && runtime.isNewAiEnabled(town.id),
                "retired LEGACY switch disabled NEW runtime at " + point);
        check(runtime.owners().holders().size() == ownersBefore,
                "retired LEGACY switch changed live owners at " + point);
        List<CitizenEntity> people = citizens(level);
        if (expectCitizens) {
            check(!people.isEmpty(), "no citizens for legacy-goal check at " + point);
        }
        for (CitizenEntity citizen : people) {
            check(citizen.civitasNavSuppressing(), "legacy suppression flag false at " + point);
            check(!citizen.civitasLegacyGoalScheduled(),
                    "retired CitizenGoal remained scheduled at " + point + " for " + citizen.citizenName());
        }
        note("ROOF NEW-only boundary " + point + " default=NEW town=NEW drives=true switchChanged=false"
                + " owners=" + runtime.owners().holders().size()
                + " legacyGoalsAttached=0 citizens=" + people.size());
    }

    private static void placeBlueprintFixture(ServerLevel level, TownStructures.BuildTarget target) {
        BlockPos pos = target.pos();
        BlockState state = target.state();
        if (target.doorLower() && state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock) {
            BlockState upper = state
                    .setValue(net.minecraft.world.level.block.DoorBlock.HALF,
                            net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER)
                    .setValue(net.minecraft.world.level.block.DoorBlock.OPEN, false)
                    .setValue(net.minecraft.world.level.block.DoorBlock.POWERED, false);
            level.setBlock(pos.above(), upper, 2);
            level.setBlock(pos, state, 2);
            return;
        }
        if (state.getBlock() instanceof net.minecraft.world.level.block.BedBlock
                && state.getValue(net.minecraft.world.level.block.BedBlock.PART)
                        == net.minecraft.world.level.block.state.properties.BedPart.FOOT) {
            net.minecraft.core.Direction head = state.getValue(net.minecraft.world.level.block.BedBlock.FACING);
            BlockState headState = state.setValue(net.minecraft.world.level.block.BedBlock.PART,
                    net.minecraft.world.level.block.state.properties.BedPart.HEAD);
            level.setBlock(pos.relative(head), headState, 2);
            level.setBlock(pos, state, 2);
            return;
        }
        TownStructures.applyPlacedTarget(level, target);
    }
    private void monitor(ServerLevel level) {
        int placed = site.placedSteps;
        if (placed != lastPlaced) {
            if (placed > firstIndex && !secondRequested) {
                note("ROOF first-target placed=" + placed + "/" + site.totalSteps
                        + " pos=" + firstPos.toShortString() + " state=" + level.getBlockState(firstPos)
                        + " slabCount=" + allTracked(level, SLAB));
            }
            if (placed > secondIndex && !secondPlacedLogged) {
                secondPlacedLogged = true;
                note("ROOF second-target placed=" + placed + "/" + site.totalSteps
                        + " pos=" + secondPos.toShortString() + " state=" + level.getBlockState(secondPos)
                        + " scaffoldBlocks=" + scaffoldBlocks(level) + " slabCount=" + allTracked(level, SLAB));
            }
            lastPlaced = placed;
        }
        if (placed == secondIndex && !secondRequested) {
            check(TownStructures.equivalent(level.getBlockState(firstPos), firstState),
                    "first roof target is not placed at the next request");
            check(!TownStructures.equivalent(level.getBlockState(secondPos), secondState),
                    "second roof target was skipped");
            secondRequested = true;
            secondRequestTick = ticks;
            note("ROOF REQUEST #2 kind=roof-next-batch item=" + SLAB + " qty=1 target="
                    + secondPos.toShortString() + " firstPlaced=true carried=" + citizensCount(level, SLAB)
                    + " chest=" + chest(level));
            int added = deliver(level, SLAB, 1);
            check(added == 1, "second roof slab did not enter real chest: " + added);
            supplied.merge(SLAB, added, Integer::sum);
            note("ROOF SUPPLY #2 item=" + SLAB + " inserted=" + added + " allSupplied=" + suppliedTotal()
                    + " chest=" + chest(level));
        }
        if (ticks % 100 == 0) {
            note("ROOF state tick=" + ticks + " status=" + site.status + " placed=" + placed + "/" + site.totalSteps
                    + " target=" + target() + " scaffoldBlocks=" + scaffoldBlocks(level)
                    + " carried=" + citizensCount(level, SCAFFOLD) + " chest=" + chest(level)
                    + " people=" + people(level));
        }
        if (site.status == BuildingStatus.COMPLETE) {
            int remaining = scaffoldBlocks(level);
            if (remaining > 0) {
                if (ticks % 100 == 0) {
                    note("ROOF cleanup-wait placed=" + placed + "/" + site.totalSteps
                            + " scaffoldBlocks=" + remaining + " chest=" + chest(level) + " people=" + people(level));
                }
                return;
            }
            verifyCompletion(level, "completion");
            verifyBlueprint(level);
            Properties marker = new Properties();
            marker.setProperty("town", town.id.toString());
            marker.setProperty("site", site.id.toString());
            marker.setProperty("scaffoldingSupplied", Integer.toString(supplied.getOrDefault(SCAFFOLD, 0)));
            marker.setProperty("slabSupplied", Integer.toString(supplied.getOrDefault(SLAB, 0)));
            marker.setProperty("baselineScaffolding", Integer.toString(baseline.getOrDefault(SCAFFOLD, 0)));
            marker.setProperty("baselineSlab", Integer.toString(baseline.getOrDefault(SLAB, 0)));
            marker.setProperty("first", Long.toString(firstPos.asLong()));
            marker.setProperty("second", Long.toString(secondPos.asLong()));
            storeMarker(marker);
            note("ROOF COMPLETE placed=" + placed + "/" + site.totalSteps + " history=" + completions()
                    + " scaffoldBlocks=0 ladderBlocks=0 chest=" + chest(level) + " people=" + people(level));
            note("ROOF restart fixture ready " + run);
            finish("PASS");
            return;
        }
        if (secondRequested && placed <= secondIndex && ticks - secondRequestTick > SECOND_WAIT_LIMIT) {
            note("ROOF STALL second roof target not placed after " + (ticks - secondRequestTick)
                    + " ticks placed=" + placed + "/" + site.totalSteps + " target=" + target()
                    + " chest=" + chest(level) + " carried=" + allTracked(level, SCAFFOLD) + " people=" + people(level));
            finish("FAIL STALL placed=" + placed + "/" + site.totalSteps + " target=" + target());
        }
    }

    private void verifyCompletion(ServerLevel level, String point) {
        check(site.status == BuildingStatus.COMPLETE, "building is not complete at " + point);
        check(site.placedSteps == site.totalSteps && site.totalSteps == 1115, "completion numerator mismatch");
        check(completions() == 1, "completion settlement count is " + completions());
        check(TownStructures.equivalent(level.getBlockState(firstPos), firstState), "first roof target missing");
        check(TownStructures.equivalent(level.getBlockState(secondPos), secondState), "second roof target missing");
        check(scaffoldBlocks(level) == 0, "scaffolding blocks remain: " + scaffoldBlocks(level));
        check(ladderBlocks(level) == 0, "ladder blocks remain: " + ladderBlocks(level));
        verifyTrackedConservation(level, point);
    }

    private void verifyRestart(ServerLevel level) {
        Properties marker = loadMarker();
        town = TownSavedData.get(level.getServer()).byId(UUID.fromString(marker.getProperty("town")));
        check(town != null, "town missing after restart");
        site = town.buildings.get(UUID.fromString(marker.getProperty("site")));
        check(site != null, "hall site missing after restart");
        firstPos = BlockPos.of(Long.parseLong(marker.getProperty("first")));
        secondPos = BlockPos.of(Long.parseLong(marker.getProperty("second")));
        supplied.put(SCAFFOLD, Integer.parseInt(marker.getProperty("scaffoldingSupplied", "0")));
        supplied.put(SLAB, Integer.parseInt(marker.getProperty("slabSupplied", "0")));
        baseline.put(SCAFFOLD, Integer.parseInt(marker.getProperty("baselineScaffolding", "0")));
        baseline.put(SLAB, Integer.parseInt(marker.getProperty("baselineSlab", "0")));
        placedByRuntime.put(SLAB, 2);
        List<BuildingType.BuildStep> steps = site.type().buildSteps(site.level);
        firstState = TownStructures.targetFor(site, steps.get(firstIndexFor(steps, 14, 7, 2))).state();
        secondState = TownStructures.targetFor(site, steps.get(firstIndexFor(steps, 14, 7, 3))).state();
        CivitasAiSavedData ai = CivitasAiSavedData.getIfPresent(level.getServer());
        check(ai != null && ai.defaultMode() == ControlMode.NEW && ai.townMode(town.id) == ControlMode.NEW,
                "restart lost default NEW");
        check(CivitasAiRuntime.get(level).drivesThisLevel(), "restart did not reattach NEW runtime");
        verifyNewOnlyBoundary(level, "restart-" + ticks, true);
        verifyCompletion(level, "restart-" + ticks);
        verifyBlueprint(level);
        if (ticks < 70) {
            if (ticks == 30) {
                note("ROOF restart readback COMPLETE placed=" + site.placedSteps + "/" + site.totalSteps
                        + " history=" + completions() + " scaffoldBlocks=0 chest=" + chest(level));
            }
            return;
        }
        check(completions() == 1 && site.placedSteps == site.totalSteps, "duplicate settlement after restart");
        note("ROOF restart duplicate check PASS after 40 ticks");
        finish("PASS");
    }

    private int firstIndexFor(List<BuildingType.BuildStep> steps, int x, int y, int z) {
        for (int i = 0; i < steps.size(); i++) {
            BuildingType.BuildStep s = steps.get(i);
            if (s.x() == x && s.y() == y && s.z() == z) return i;
        }
        throw new AssertionError("missing step " + x + "," + y + "," + z);
    }
    private BlockPos placePlayerSiteChest(ServerLevel level) {
        if (site.hasSiteChest) {
            Container existing = TownStorage.siteContainer(level, site);
            if (existing != null) return new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
        }
        Direction out = TownStructures.doorFacing(site.facing);
        Direction side = out.getClockWise();
        BlockPos base = SitePlots.outsideEntrance(site);
        List<BlockPos> candidates = new ArrayList<>();
        candidates.add(base.relative(side));
        candidates.add(base.relative(side.getOpposite()));
        candidates.add(base.relative(out).relative(side));
        candidates.add(base.relative(out).relative(side.getOpposite()));
        candidates.add(base.relative(out));
        candidates.add(base.relative(side, 2));
        candidates.add(base.relative(side.getOpposite(), 2));
        BlockPos chosen = null;
        for (BlockPos candidate : candidates) {
            int ground = TownStructures.terrainTop(level, candidate.getX(), candidate.getZ());
            BlockPos at = new BlockPos(candidate.getX(), ground + 1, candidate.getZ());
            if (site.contains(at) || site.contains(at.below())) continue;
            BlockState floor = level.getBlockState(at.below());
            BlockState state = level.getBlockState(at);
            if (!floor.getFluidState().isEmpty() || floor.isAir()
                    || !(state.isAir() || state.canBeReplaced())) continue;
            boolean hasStand = false;
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                if (McNavPassage.canStand(level, at.relative(dir))) {
                    hasStand = true;
                    break;
                }
            }
            if (!hasStand) continue;
            chosen = at;
            break;
        }
        check(chosen != null, "no reachable outside site-chest position");
        SitePlots.placeChestBlock(level, chosen, out);
        SitePlots.rememberChest(site, chosen);
        TownSavedData.get(level.getServer()).setDirty();
        check(TownStorage.siteContainer(level, site) != null, "player site chest was not created");
        return chosen;
    }

    private int deliver(ServerLevel level, String itemId, int count) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        check(item != null && item != Items.AIR, "unknown supply item " + itemId);
        List<Container> containers = TownStorage.siteContainers(level, site);
        int remaining = count;
        int inserted = 0;
        while (remaining > 0) {
            int batch = Math.min(remaining, Math.max(1, new ItemStack(item).getMaxStackSize()));
            int left = TownStorage.insert(containers, new ItemStack(item, batch));
            int moved = batch - left;
            if (moved <= 0) break;
            inserted += moved;
            remaining -= moved;
        }
        return inserted;
    }

    private void verifyTrackedConservation(ServerLevel level, String point) {
        Map<String, Integer> residual = residualItems(level);
        int scaffoldExpected = baseline.getOrDefault(SCAFFOLD, 0) + supplied.getOrDefault(SCAFFOLD, 0);
        int scaffoldResidual = residual.getOrDefault(SCAFFOLD, 0);
        check(scaffoldResidual == scaffoldExpected, "scaffolding conservation failed: residual="
                + scaffoldResidual + " expected=" + scaffoldExpected + " residualAll=" + residual);
        int slabExpected = baseline.getOrDefault(SLAB, 0) + supplied.getOrDefault(SLAB, 0)
                - placedByRuntime.getOrDefault(SLAB, 0);
        int slabResidual = residual.getOrDefault(SLAB, 0);
        check(slabResidual == slabExpected, "spruce slab conservation failed: residual="
                + slabResidual + " expected=" + slabExpected + " residualAll=" + residual);
        int scaffolds = scaffoldBlocks(level);
        int ladders = ladderBlocks(level);
        check(scaffolds == 0, "scaffolding blocks were not cleaned: " + scaffolds);
        check(ladders == 0, "temporary ladder blocks were not cleaned: " + ladders);
        note("ROOF CONSERVATION point=" + point + " externalSupplied=" + supplied
                + " baseline=" + baseline + " placedByRuntime=" + placedByRuntime
                + " residual=" + residual + " scaffoldBlocks=" + scaffolds + " ladderBlocks=" + ladders
                + " placedSteps=" + site.placedSteps + " history=" + completions());
    }

    private void verifyBlueprint(ServerLevel level) {
        BuildingType type = site.type();
        check(type != null, "building type missing");
        List<BuildingType.BuildStep> steps = type.buildSteps(site.level);
        check(steps.size() == site.totalSteps && steps.size() == 1115, "blueprint denominator changed");
        for (BuildingType.BuildStep step : steps) {
            TownStructures.BuildTarget target = TownStructures.targetFor(site, step);
            check(target != null, "missing blueprint target " + step);
            check(TownStructures.equivalent(level.getBlockState(target.pos()), target.state()),
                    "blueprint block missing at " + target.pos() + " wanted=" + target.state()
                            + " actual=" + level.getBlockState(target.pos()));
        }
    }

    private Map<String, Integer> residualItems(ServerLevel level) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Container container : TownStorage.siteContainers(level, site)) {
            addResidual(out, container);
        }
        for (Container container : TownStorage.warehouseContainers(level, town)) {
            addResidual(out, container);
        }
        for (CitizenEntity citizen : citizens(level)) {
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (!stack.isEmpty()) out.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        stack.getCount(), Integer::sum);
            }
            ItemStack hand = citizen.getMainHandItem();
            if (!hand.isEmpty()) out.merge(BuiltInRegistries.ITEM.getKey(hand.getItem()).toString(),
                    hand.getCount(), Integer::sum);
        }
        AABB area = new AABB(town.center).inflate(160.0D, 48.0D, 160.0D);
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, area)) {
            ItemStack stack = drop.getItem();
            if (!stack.isEmpty()) out.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                    stack.getCount(), Integer::sum);
        }
        return out;
    }

    private static void addResidual(Map<String, Integer> out, Container container) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty()) out.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                    stack.getCount(), Integer::sum);
        }
    }
    private int scaffoldBlocks(ServerLevel level) {
        return countBlocks(level, Blocks.SCAFFOLDING);
    }

    private int ladderBlocks(ServerLevel level) {
        return countBlocks(level, Blocks.LADDER);
    }

    private int countBlocks(ServerLevel level, net.minecraft.world.level.block.Block block) {
        BuildingType type = site.type();
        if (type == null) return -1;
        int[] size = site.footprint();
        int count = 0;
        for (int x = site.originX - 5; x < site.originX + size[0] + 5; x++) {
            for (int z = site.originZ - 5; z < site.originZ + size[1] + 5; z++) {
                for (int y = site.originY - 4; y <= site.originY + type.sizeY() + 10; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (level.hasChunkAt(pos) && level.getBlockState(pos).is(block)) count++;
                }
            }
        }
        return count;
    }

    private int completions() {
        return (int) site.history.stream().filter(h -> "completed".equals(h.event)).count();
    }

    private int citizensCount(ServerLevel level, String itemId) {
        int count = 0;
        for (CitizenEntity citizen : citizens(level)) count += citizen.countItem(itemId);
        return count;
    }

    private int allTracked(ServerLevel level, String itemId) {
        return residualItems(level).getOrDefault(itemId, 0);
    }

    private String chest(ServerLevel level) {
        Container container = TownStorage.siteContainer(level, site);
        if (container == null) return "none";
        List<String> stacks = new ArrayList<>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) continue;
            stacks.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath() + ":" + stack.getCount());
        }
        return stacks.isEmpty() ? "empty" : String.join(",", stacks);
    }

    private String target() {
        TownStructures.BuildTarget current = TownStructures.currentBuildTarget(site);
        return current == null ? "null" : current.itemId() + "@" + current.pos().toShortString();
    }

    private List<CitizenEntity> citizens(ServerLevel level) {
        List<CitizenEntity> out = new ArrayList<>();
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class), e -> true)) {
            if (citizen.townId() != null && citizen.townId().equals(town.id)) out.add(citizen);
        }
        return out;
    }

    private String people(ServerLevel level) {
        List<String> out = new ArrayList<>();
        for (CitizenEntity citizen : citizens(level)) {
            List<String> items = new ArrayList<>();
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (!stack.isEmpty()) {
                    items.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath() + ":" + stack.getCount());
                }
            }
            String nav = citizen.getNavigation().isDone() ? "-"
                    : citizen.getNavigation().getTargetPos() == null ? "?" : citizen.getNavigation().getTargetPos().toShortString();
            out.add(citizen.citizenName() + "[" + citizen.activity() + "@" + citizen.blockPosition().toShortString()
                    + String.format(java.util.Locale.ROOT, " pos=%.2f,%.2f,%.2f", citizen.getX(), citizen.getY(), citizen.getZ())
                    + " col=" + citizen.horizontalCollision + " ground=" + citizen.onGround()
                    + " nav=" + nav + " {" + String.join(",", items) + "}]");
        }
        return String.join(" | ", out);
    }

    private static BlockPos foundingCenter(ServerLevel level, BlockPos around) {
        BuildingType hall = CivitasData.resolveBuilding("medieval_oak", "town_hall");
        if (hall == null) return null;
        int[] size = hall.rotateSize(0);
        int[] occ = TownStructures.occupiedLocal(hall, 1);
        for (int radius = 0; radius <= 256; radius += 8) {
            for (int dx = -radius; dx <= radius; dx += 8) {
                for (int dz = -radius; dz <= radius; dz += 8) {
                    if (radius > 0 && Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int cx = around.getX() + dx;
                    int cz = around.getZ() + dz;
                    int hallX = cx - size[0] / 2;
                    int hallZ = cz - size[1] / 2;
                    int x0 = hallX + occ[0];
                    int z0 = hallZ + occ[1];
                    int x1 = hallX + occ[2];
                    int z1 = hallZ + occ[3];
                    if (TownStructures.terrainSpan(level, x0, z0, x1, z1) > 4
                            || TownStructures.footprintWet(level, x0, z0, x1, z1)) continue;
                    return new BlockPos(cx, TownStructures.terrainTop(level, cx, cz) + 1, cz);
                }
            }
        }
        return null;
    }

    private void storeMarker(Properties marker) {
        try (Writer writer = Files.newBufferedWriter(Path.of("roofai-" + run + ".txt"), StandardCharsets.UTF_8)) {
            marker.store(writer, "roof scaffold supply acceptance fixture");
        } catch (Exception failure) {
            throw new AssertionError("could not write roof fixture marker", failure);
        }
    }

    private Properties loadMarker() {
        Properties marker = new Properties();
        Path path = Path.of("roofai-" + resume + ".txt");
        check(Files.isRegularFile(path), "roof fixture marker missing: " + path);
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            marker.load(reader);
        } catch (Exception failure) {
            throw new AssertionError("could not read roof fixture marker", failure);
        }
        return marker;
    }

    private int suppliedTotal() {
        return supplied.values().stream().mapToInt(Integer::intValue).sum();
    }

    private void note(String message) {
        trace.append(ticks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("ROOFSUPPLY {}", message);
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write roof fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
