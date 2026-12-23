package com.civitas;

import com.civitas.city.BuildTask;
import com.civitas.city.ConstructionManager;
import com.civitas.city.DistrictManager;
import com.civitas.city.DistrictType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import com.civitas.entity.CitizenTools;
import com.civitas.town.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Opt-in integrated server test. Never attach to an existing world. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class ConstructionSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "Construction-" + (resume == null ? run : resume);
    private final boolean financeScenario = "finance".equals(System.getProperty("civitas.smokeScenario", "legacy"));
    private boolean started;
    private volatile boolean finished;
    private final StringBuilder trace = new StringBuilder();
    private long deadline;
    private Town town;
    private BuildingInstance site;
    private CitizenEntity a, b;
    private BlockPos box, origin;
    private Container chest, reserve;
    private final List<BlockPos> cells = new ArrayList<>();
    private int ticks, phase, completedAt;

    /** Second site used by the chunk-reload and blocked-source checks (acceptance 05 and 03). */
    private BuildingInstance site2;
    private final List<BlockPos> cells2 = new ArrayList<>();
    private Container chest2;
    private TownStorage.ContainerSlot oldExtra;
    private BlockPos box2;
    private CitizenEntity c;
    private BlockPos origin2;
    private BlockPos reservePos;
    private int placed2, awayAt, returnedAt, reserveBefore;

    public ConstructionSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)) return;
        if (!"legacy".equals(System.getProperty("civitas.smokeScenario", "legacy")) && !financeScenario) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
        deadline = System.nanoTime() + 420_000_000_000L;
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (finished || System.nanoTime() > deadline) {
            mc.stop();
            return;
        }
        if (mc.getOverlay() != null) return;
        if (resume == null && !started && mc.screen instanceof TitleScreen title) {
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
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName()) ||
                server.getPlayerList().getPlayers().isEmpty()) return;
        var level = server.overworld();
        var player = server.getPlayerList().getPlayers().getFirst();
        try {
            ticks++;
            if (financeScenario) {
                if (ticks == 20 && resume == null) {
                    TownManager.foundTown(player, player.blockPosition(), "FinanceSmoke");
                }
                if (ticks == 40) {
                    Town current = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    check(current != null, "finance town missing");
                    server.getCommands().performPrefixedCommand(
                            server.createCommandSourceStack().withEntity(player), "civitas finance");
                    server.getCommands().performPrefixedCommand(
                            server.createCommandSourceStack().withEntity(player), "civitas citizens");
                    server.getCommands().performPrefixedCommand(
                            server.createCommandSourceStack().withEntity(player), "civitas citizens 2");
                    check(current.marketTaxPercent == 5, "finance tax rate");
                    check(current.treasuryYuan >= 0 && current.taxCollected >= 0 && current.wageExpense >= 0,
                            "finance non-negative ledger");
                    trace.append("FINANCE PASS tick=").append(ticks).append(" taxRate=")
                            .append(current.marketTaxPercent).append(" treasury=").append(current.treasuryYuan)
                            .append(" taxCollected=").append(current.taxCollected).append(" wages=")
                            .append(current.wagesPaid).append(" wageExpense=").append(current.wageExpense).append('\n');
                    finish("PASS FINANCE " + (resume == null ? "STOP" : "RESTART") + " tick=" + ticks
                            + " taxRate=" + current.marketTaxPercent + " treasury=" + current.treasuryYuan
                            + " taxCollected=" + current.taxCollected + " wages=" + current.wagesPaid
                            + " wageExpense=" + current.wageExpense
                            + (resume == null ? " restart fixture ready " + run : ""));
                }
                return;
            }
            if (resume != null) {
                if (ticks < 20) return;
                var marker = Files.readString(Path.of("restart-" + resume + ".txt")).trim().split(" ");
                Town restored = TownSavedData.get(server).byId(UUID.fromString(marker[0]));
                check(restored != null, "town missing after restart");
                var savedSite = restored.buildings.get(UUID.fromString(marker[1]));
                check(savedSite != null && savedSite.hasSiteChest, "site or chest lost after restart");
                BlockPos extra = BlockPos.of(Long.parseLong(marker[2]));
                if (!level.isLoaded(extra) && ticks < 200) return;
                check(TownStorage.siteSlots(level, savedSite).stream().anyMatch(slot -> extra.equals(slot.pos())
                        && slot.container().countItem(Items.AMETHYST_SHARD) == 13), "overflow owner or stock lost after restart");
                check(savedSite.placedSteps >= Integer.parseInt(marker[3]), "progress lost after restart");
                note("full client restart: site, progress, overflow UUID and 13 shards PASS");
                finish("PASS");
                return;
            }
            if (ticks == 20) setup(level, player);
            if (ticks <= 20) return;
            if (ticks % 20 == 0) note("phase=" + phase
                    + " hasChest=" + site.hasSiteChest
                    + " chest=" + site.siteChestX + "," + site.siteChestY + "," + site.siteChestZ
                    + " tasks=" + site.buildTasks.size()
                    + " placed=" + site.placedSteps
                    + " claim0=" + (site.buildTasks.isEmpty() || site.buildTasks.getFirst().claim == null ? "-" : "yes")
                    + " " + (a == null ? "A=null" : a.civitasGoal.debugDetail() + " " + a.activity()));
            if (ticks % 20 == 0 && phase >= 11 && a != null) {
                note("diag a=" + a.blockPosition().toShortString()
                        + " res=" + (reservePos == null ? "-" : reservePos.toShortString())
                        + " inReach=" + (reservePos != null && CitizenBlocks.inReach(a, reservePos))
                        + " count=" + (reserve != null ? TownStorage.count(List.of(reserve), "minecraft:dirt") : -1)
                        + " box2=" + (box2 == null ? "-" : box2.toShortString())
                        + " site2Placed=" + (site2 == null ? -1 : site2.placedSteps)
                        + "/" + (site2 == null ? -1 : site2.totalSteps)
                        + " feet=" + level.getBlockState(a.blockPosition())
                        + " head=" + level.getBlockState(a.blockPosition().above())
                        + " tgtBlock=" + (a.civitasGoal.debugTarget() == null ? "-" : level.getBlockState(a.civitasGoal.debugTarget()).toString())
                        + " tgtAbove=" + (a.civitasGoal.debugTarget() == null ? "-" : level.getBlockState(a.civitasGoal.debugTarget().above()).toString())
                        + " dm=" + a.getDeltaMovement().toString()
                        + " ground=" + a.onGround()
                        + " hCol=" + a.horizontalCollision
                        + " path=" + (a.getNavigation().getPath() == null ? "-" : a.getNavigation().getPath().getNodeCount()));
            }
            if (ticks > 40 && phase >= 7) probeReach(level);
            if (ticks > 40 && phase >= 6) {
                logChange("A", a);
                if (b != null) logChange("B", b);
            }
            check(ticks < 2600, "timeout phase " + phase);
            step(level, player);
        } catch (Throwable ex) {
            Civitas.LOGGER.error("Construction smoke failed", ex);
            finish("FAIL " + ex);
        }
    }

    private void note(String message) {
        trace.append(ticks).append(" ").append(message).append("\n");
        Civitas.LOGGER.info("SMOKE {} {}", ticks, message);
    }

    private String lastA = "";
    private String lastB = "";

    private void logChange(String who, CitizenEntity worker) {
        if (worker == null) return;
        String now = worker.civitasGoal.debugStateName() + "|" + worker.activity();
        if (who.equals("A")) {
            if (now.equals(lastA)) return;
            lastA = now;
        } else {
            if (now.equals(lastB)) return;
            lastB = now;
        }
        note("W" + who + " " + now.replace('|', ' '));
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace);
        } catch (Exception ex) {
            Civitas.LOGGER.error("Could not save test report", ex);
        }
        finished = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private CitizenEntity spawn(ServerLevel level, String name, int dz) {
        var worker = CitizenEntity.create(level, town.id, name, 0, "civitas:builder", null);
        worker.moveTo(origin.getX() - 9.5, origin.getY(), origin.getZ() + dz + 0.5, 0, 0);
        var record = new CitizenRecord(worker.getUUID(), name, 0);
        record.jobId = worker.jobId();
        town.citizens.put(record.entityId, record);
        check(level.addFreshEntity(worker), "spawn");
        return worker;
    }

    private Container stock(ServerLevel level, BlockPos pos, int count) {
        return stock(level, pos, count, Blocks.BARREL);
    }

    private Container stock(ServerLevel level, BlockPos pos, int count, net.minecraft.world.level.block.Block block) {
        level.setBlockAndUpdate(pos, block.defaultBlockState());
        var container = TownStorage.containerAt(level, pos);
        container.setItem(0, new ItemStack(Items.DIRT, count));
        return container;
    }

    private void checkHutPlanning(ServerLevel level, ServerPlayer player) {
        BlockPos center = player.blockPosition();
        var sample = new Town(UUID.randomUUID(), "Planning", player.getUUID(), level.dimension(), center);
        var hall = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:town_hall"),
                center.getX() - 13, center.getY() - 1, center.getZ() - 12, 0, BuildingStatus.COMPLETE);
        sample.buildings.put(hall.id, hall);
        var hut = CivitasData.building(ResourceLocation.parse("civitas:styles/medieval_oak/builder_hut")).orElseThrow();
        var proposal = Planner.propose(level, sample, hut, "test");
        check(proposal != null, "hut must fit outside the occupied civic core");
        int[] size = hut.rotateSize(proposal.facing);
        var district = DistrictManager.findDistrict(sample,
                proposal.originX + size[0] / 2, proposal.originZ + size[1] / 2);
        check(district != null && district.type == DistrictType.RESIDENTIAL
                && DistrictManager.policyAllows(sample, hut, district), "hut district");
        check(TownStructures.siteUsable(level, sample, hut, proposal.originX, proposal.originY,
                proposal.originZ, proposal.facing), "hut footprint");
        district.allowedCategories.remove("lodging");
        check(!DistrictManager.policyAllows(sample, hut, district), "respect custom zoning");
        note("builder hut planning PASS");
    }

    private void setup(ServerLevel level, ServerPlayer player) {
        PerimeterSmoke.run(level, player.blockPosition().above(6));
        note("recessed perimeter exits PASS");
        checkHutPlanning(level, player);
        origin = player.blockPosition().above(4);
        for (BlockPos floor : BlockPos.betweenClosed(origin.offset(-15,-1,-10),origin.offset(42,-1,25))) {
            level.setBlock(floor, Blocks.STONE.defaultBlockState(), 2);
        }
        player.teleportTo(origin.getX(), origin.getY(), origin.getZ());
        town = new Town(UUID.randomUUID(), "Test", player.getUUID(), level.dimension(), origin);
        com.civitas.entity.ForestrySmoke.run(level, town, origin.offset(26, 0, 12));
        note("nearest resource, high wall sight and replant NBT PASS");
        var member = new Member(player.getUUID(), "Tester", Member.Role.FOUNDER);
        member.jobId = "civitas:builder";
        town.members.put(member.playerId, member);
        TownSavedData.get(level.getServer()).add(town);
        com.civitas.entity.RampSmoke.run(level, town, player, origin.above(16));
        note("shared ramp supply + handover + dashboard + recovery PASS");
        // Builder hut keeps four oak-plank steps in its lowest two layers, so the
        // player can stand on the ground and assist them. Taller blueprints start
        // their planks above y=4 and would need a flying player.
        site = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:builder_hut"),
                origin.getX(), origin.getY(), origin.getZ(), 0, BuildingStatus.CONSTRUCTION);
        town.buildings.put(site.id, site);
        var warehouse = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:warehouse"),
                origin.getX()+25, origin.getY(), origin.getZ()-34, 0, BuildingStatus.COMPLETE);
        town.buildings.put(warehouse.id, warehouse);
        // North of the test area: the completed first plot grows a real border fence,
        // so a remote source east of it would be walled off from the second site.
        reserve = stock(level, origin.offset(26,0,-33), 12);
        box = origin.offset(10,0,-4);
        // Site chest must be a real CHEST block: SitePlots.adoptChest/siteStillThere
        // only recognises ChestBlockEntity, so a barrel would be dropped on tick 40.
        chest = stock(level, box, 8, Blocks.CHEST);
        SitePlots.rememberChest(site, box);
        var plan = site.type().buildSteps(1);
        // Use dirt cells of the bottom blueprint layer that have an open horizontal
        // neighbour in the blueprint: walls and fences higher up block line of sight,
        // so citizens would repeatedly give up on those cells. Bottom-layer cells sit
        // on the platform floor and stay reachable from the side.
        var type = site.type();
        for (int i = 0; i < plan.size() && cells.size() < 4; i++) {
            var step = plan.get(i);
            if (!step.state().is(Blocks.DIRT) || step.y() != 0) continue;
            boolean open = false;
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                var near = type.stateAt(step.x() + dir.getStepX(), 0, step.z() + dir.getStepZ());
                if (near == null || near.isAir()) {
                    open = true;
                    break;
                }
            }
            if (!open) continue;
            var task = new BuildTask();
            task.steps.add(i);
            site.buildTasks.add(task);
            cells.add(TownStructures.targetFor(site, step).pos());
        }
        check(cells.size()==4, "fixture requires four open dirt cells");
        site.totalSteps = cells.size();
        a = spawn(level, "A", -4);
        com.civitas.entity.FenceEdgeSmoke.run(level, town.id, origin.offset(-12, 0, 5));
        note("fence edge PASS");
        com.civitas.entity.BuildReachSmoke.run(level, town.id, origin.offset(-11, 0, 4));
        note("upper wall reach PASS");
        com.civitas.entity.SiteEntranceSmoke.run(level, town.id, origin.offset(-11, 0, 12));
        note("site entrance + walls bottom-up PASS");
        com.civitas.city.WallRetrySmoke.run(level);
        note("wall retry reopen PASS");
        com.civitas.entity.ClimbAidSmoke.run(level, town.id, origin.offset(-14, 0, 16));
        note("ladder climb aid PASS");
        checkStationSearch(level);
        checkPlanter(level);
        com.civitas.entity.CraftRoomSmoke.run(level, site, a, box, chest);
        note("full inventory craft PASS");
        com.civitas.entity.OverflowSmoke.run(level, town, site, a, box, chest);
        note("overflow isolation + pickup PASS");
        note("ready " + cells);
    }

    private void checkPlanter(ServerLevel level) {
        var house = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:builder_hut"),
                origin.getX() + 12, origin.getY(), origin.getZ(), 0, BuildingStatus.CONSTRUCTION);
        var steps = house.type().buildSteps(1);
        var step = steps.stream().filter(it -> it.state().is(Blocks.POTTED_POPPY)).findFirst().orElseThrow();
        var task = new BuildTask();
        task.steps.add(steps.indexOf(step));
        task.steps.add(0); // Keep the fixture from finishing the entire house.
        task.claim = a.getUUID();
        task.claimUntil = level.getGameTime() + 200;
        house.buildTasks.add(task);
        ConstructionManager.ensureTasks(house);
        ConstructionManager.ensureTasks(house);
        check(house.buildTasks.size() == 2 && task.steps.size() == 1 && task.claim == null
                && house.placedSteps == 0, "legacy planter split once");
        task.done = true;
        task.steps.clear();
        task = house.buildTasks.getLast();
        check("decor".equals(task.phase) && task.steps.size() == 1, "planter deferred until decor");
        task.steps.add(0);
        task.claim = a.getUUID();
        task.claimUntil = level.getGameTime() + 200;
        var pot = TownStructures.targetFor(house, step);
        var pos = pot.pos();
        var bill = ConstructionManager.outstanding(level, house);
        check(bill.getOrDefault("minecraft:poppy", 0) == 1 && bill.getOrDefault("minecraft:flower_pot", 0) == 1
                && bill.values().stream().mapToInt(Integer::intValue).sum() <= 3, "remaining materials only");
        check(level.isEmptyBlock(pos) && level.isEmptyBlock(pos.below()), "planter fixture");
        check(house.type().buildMaterials().getOrDefault("minecraft:poppy", 0) > 0
                && "minecraft:flower_pot".equals(pot.itemId()), "planter bill");
        check(!TownStructures.placeTarget(level, house, pot).consumed(), "no floating planter");
        level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        check(TownStructures.placeTarget(level, house, pot).consumed()
                && level.getBlockState(pos).is(Blocks.FLOWER_POT) && house.placedSteps == 0, "pot only");
        check(!TownStructures.placeTarget(level, house, pot).consumed(), "no duplicate pot");
        var flower = ConstructionManager.nextOpen(house, task, level::getBlockState)
                .forExisting(level.getBlockState(pos));
        check("minecraft:poppy".equals(flower.itemId()) && !flower.obstructedBy(level.getBlockState(pos))
                && ConstructionManager.fetchCount(house, a.getUUID(), flower.itemId(), level.getGameTime()) == 1,
                "resume with flower");
        check(ConstructionManager.ownsTarget(house, flower, a.getUUID(), level.getGameTime(), level.getBlockState(pos))
                && !ConstructionManager.ownsTarget(house, pot, a.getUUID(), level.getGameTime(), level.getBlockState(pos)),
                "only the flower delivery matches an empty pot");
        level.removeBlock(pos, false);
        check(!ConstructionManager.ownsTarget(house, flower, a.getUUID(), level.getGameTime(), level.getBlockState(pos)),
                "stale flower delivery");
        check(!TownStructures.placeTarget(level, house, flower).consumed(), "pot removed during delivery");
        level.setBlockAndUpdate(pos, Blocks.FLOWER_POT.defaultBlockState());
        check(TownStructures.placeTarget(level, house, flower).consumed()
                && level.getBlockState(pos).is(Blocks.POTTED_POPPY) && house.placedSteps == 1, "finish planter");
        check(!TownStructures.placeTarget(level, house, flower).consumed() && house.placedSteps == 1,
                "no duplicate flower or progress");
        level.removeBlock(pos, false);
        level.removeBlock(pos.below(), false);
        check(!ConstructionManager.outstanding(level, house).containsKey("minecraft:poppy"), "completed flower billed");
        note("remaining bill and two-stage planter PASS");
    }

    private void checkStationSearch(ServerLevel level) {
        BlockPos near = a.blockPosition().west();
        BlockPos far = near.west(2);
        BlockPos first = box.east(4);
        BlockPos second = first.east();
        for (var pos : java.util.List.of(near, far, first, second)) {
            level.setBlockAndUpdate(pos, Blocks.CRAFTING_TABLE.defaultBlockState());
        }
        check(near.equals(CitizenTools.findCraftingTable(level, town, a)), "nearest table");
        check(far.equals(CitizenTools.findCraftingTable(level, town, a, near::equals)), "alternate table");
        check(CitizenTools.findCraftingTable(level, town, a, pos -> true) == null, "no available table");
        check(first.equals(SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 12)), "first site table");
        check(second.equals(SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 12, first::equals)),
                "alternate site table");
        for (var pos : java.util.List.of(near, far, first, second)) {
            level.removeBlock(pos, false);
        }
        note("station search PASS");
    }


    private boolean probeDone;

    private void probeReach(ServerLevel level) {
        if (probeDone) return;
        probeDone = true;
        var cell0 = cells.get(1);
        for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            var stand = cell0.relative(dir);
            if (!level.getBlockState(stand).isAir() || !level.getBlockState(stand.below()).isSolid()) continue;
            a.teleportTo(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5);
            note("INREACH stand=" + stand + " block=" + cell0 + " -> " + CitizenBlocks.inReach(a, cell0) + " eye=" + a.getEyePosition());
        }
        for (var cell : cells) {
            StringBuilder sb = new StringBuilder("REACH " + cell + " state=" + level.getBlockState(cell));
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                for (int dy = -1; dy <= 1; dy++) {
                    var stand = cell.relative(dir).offset(0, dy, 0);
                    boolean air = level.getBlockState(stand).isAir() && level.getBlockState(stand.above()).isAir();
                    boolean floor = level.getBlockState(stand.below()).isSolid();
                    sb.append(" | ").append(dir).append('@').append(dy)
                      .append(" air=").append(air)
                      .append(" floor=").append(floor)
                      .append(" could=").append(CitizenBlocks.couldReach(stand, cell))
                      .append(" sight=").append(CitizenBlocks.clearSight(level, stand, cell, a))
                      .append(" pos=").append(stand.getX()).append(',').append(stand.getY()).append(',').append(stand.getZ());
                }
            }
            note(sb.toString());
        }
    }
    private static boolean fetching(CitizenEntity worker) {
        return "MOVING_BUILD_FETCH".equals(worker.civitasGoal.debugStateName());
    }

    private Container overflow;
    private CitizenEntity expiredCarrier;
    private boolean carrierStopped;

    private void step(ServerLevel level, ServerPlayer player) {
        if (phase < 6) {
            check(reserve.countItem(Items.DIRT) == 12, "remote withdrawal");
            check(a.getMainHandItem().isEmpty() && a.countItem("minecraft:dirt") == 0, "stale withdrawal");
        }
        switch (phase) {
            case 0 -> {
                if (!fetching(a)) return;
                chest.clearContent();
                phase++;
            }
            case 1 -> {
                if (fetching(a)) return;
                check(a.activity().contains("库存"), "empty source not noticed in transit");
                note("empty source cancelled");
                chest.setItem(0, new ItemStack(Items.DIRT, 8));
                phase++;
            }
            case 2 -> {
                if (!fetching(a)) return;
                chest.clearContent();
                level.setBlockAndUpdate(box, Blocks.AIR.defaultBlockState());
                chest = stock(level, box, 8, Blocks.CHEST);
                phase++;
            }
            case 3 -> {
                if (fetching(a)) return;
                check(chest.countItem(Items.DIRT) == 8, "replacement looted");
                note("replaced source cancelled");
                phase++;
            }
            case 4 -> {
                if (!fetching(a)) return;
                b = spawn(level, "B", -6);
                var task = site.buildTasks.getFirst();
                check(a.getUUID().equals(task.claim), "first claim");
                task.claim = b.getUUID();
                phase++;
            }
            case 5 -> {
                if (fetching(a)) return;
                check(chest.countItem(Items.DIRT) == 8, "old owner withdrew");
                note("handoff cancelled; remote stock intact");
                // The only local supply now lives in a registered overflow chest.
                var extra = box.north();
                overflow = stock(level, extra, 0, Blocks.CHEST);
                TownStorage.markOverflow(level, site, extra);
                overflow.setItem(0, chest.removeItem(0, 8));
                phase++;
            }
            case 6 -> {
                if (!fetching(a) || !fetching(b)) return;
                check(site.buildTasks.get(1).claim.equals(a.getUUID()), "duplicate assignment");
                assist(player, 0);
                note("player placed first claimed cell");
                phase++;
            }
            case 7 -> {
                if (expiredCarrier == null) {
                    for (var worker : List.of(a, b)) {
                        if (!"MOVING_BUILD_STEP".equals(worker.civitasGoal.debugStateName())
                                || !worker.getMainHandItem().is(Items.DIRT)) continue;
                        var task = site.buildTasks.stream().filter(t -> !t.done && worker.getUUID().equals(t.claim))
                                .findFirst().orElseThrow();
                        task.claimUntil = level.getGameTime();
                        expiredCarrier = worker;
                        break;
                    }
                } else if (!carrierStopped && expiredCarrier.activity().contains("施工任务已变化")) {
                    check(expiredCarrier.getNavigation().isDone(), "stale delivery still walking");
                    check(expiredCarrier.countItem("minecraft:dirt") == 1, "lost or remotely deposited cargo");
                    carrierStopped = true;
                    note("expired carrier stopped with cargo PASS");
                }
                if (site.placedSteps < 3) return;
                check(carrierStopped, "missed expired delivery");
                check(site.placedSteps == 3, "skipped a cell");
                assist(player, 3);
                completedAt = ticks;
                phase++;
            }
            case 8 -> {
                if (ticks - completedAt < 50) return;
                check(site.status == BuildingStatus.COMPLETE && site.placedSteps == 4, "completion state");
                check(site.history.stream().filter(h -> "completed".equals(h.event)).count() == 1, "completion count");
                for (var pos : cells) check(level.getBlockState(pos).is(Blocks.DIRT), "missing cell " + pos);
                check(player.getMainHandItem().getCount() == 2, "player material count");
                check(overflow.countItem(Items.DIRT) == 6 && chest.countItem(Items.DIRT) == 0,
                        "builders did not withdraw exactly two from overflow");
                note("two builders supplied from overflow PASS");
                int left = chest.countItem(Items.DIRT) + overflow.countItem(Items.DIRT);
                for (var worker : List.of(a,b)) {
                    left += worker.countItem("minecraft:dirt");
                    if (worker.getMainHandItem().is(Items.DIRT)) left += worker.getMainHandItem().getCount();
                }
                check(left == 6, "worker stock " + left);
                check(reserve.countItem(Items.DIRT) == 12, "warehouse changed");
                note("two builders + player: 4 cells, player spent 2, workers spent 2, completed once");
                var marks = level.getEntitiesOfClass(com.civitas.entity.SiteFenceEntity.class, siteBox());
                check(marks.isEmpty(), "site fence left behind after completion");
                check(site.ringPosts.isEmpty() || marks.isEmpty(), "hoarding marks not discarded");
                note("fences cleared after completion");
                setupSecondSite(level, player);
                phase++;
            }
            case 9 -> {
                if (site2.placedSteps < 1) return;
                placed2 = site2.placedSteps;
                note("site2 first placement " + placed2 + " of 4");
                // Step away far enough that the second site's chunks must unload:
                // acceptance 05 checks tasks, chest and progress survive a chunk reload.
                player.teleportTo(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
                awayAt = ticks;
                phase++;
            }
            case 10 -> {
                if (ticks - awayAt < 100) return;
                returnedAt = ticks;
                boolean loaded = level.isLoaded(site2.corePos());
                note("away for " + (ticks - awayAt) + " ticks, site2 loaded=" + loaded);
                check(!loaded, "second site chunk stayed loaded, reload not exercised");
                player.teleportTo(origin2.getX() - 20.5, origin2.getY() + 1, origin2.getZ() + 0.5);
                phase++;
            }
            case 11 -> {
                if (ticks - returnedAt < 55) return;
                check(level.isLoaded(site2.corePos()), "second site chunk did not come back");
                check(site2.placedSteps >= placed2, "construction progress lost after chunk reload");
                check(site2.buildTasks.size() == cells2.size(), "build tasks lost after chunk reload");
                check(site2.hasSiteChest, "site chest forgotten after chunk reload");
                check(level.getBlockState(box2).is(Blocks.CHEST), "site chest block vanished after chunk reload");
                check(site.history.stream().filter(h -> "completed".equals(h.event)).count() == 1,
                        "completion history duplicated after chunk reload");
                check(!TownStorage.currentSiteSlot(level, site2, oldExtra), "stale overflow handle survived reload");
                var restored = TownStorage.siteSlots(level, site2).stream()
                        .filter(slot -> slot.pos().equals(oldExtra.pos())).findFirst().orElseThrow();
                check(TownStorage.currentSiteSlot(level, site2, restored)
                        && TownStorage.countSite(level, site2, "minecraft:amethyst_shard") == 7,
                        "overflow owner or stock lost across reload");
                restored.container().clearContent();
                level.removeBlock(restored.pos(), false);
                note("chunk reload kept tasks, chest and progress");
                note("overflow reload PASS");
                // Chunks of the second site unloaded in phase 10: citizen entities and
                // block entities there were saved and recreated, so rebind every handle
                // by identity before checking that work continues.
                refreshHandles(level);
                // Baseline for the reroute check: progress may have advanced while the
                // player was away, so refresh it right before boxing the chest.
                placed2 = site2.placedSteps;
                // Acceptance 03: keep the site chest block but make it unreachable,
                // stock the remote warehouse and expect the worker to switch source.
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    level.setBlockAndUpdate(box2.relative(dir), Blocks.STONE.defaultBlockState());
                }
                level.setBlockAndUpdate(box2.above(), Blocks.STONE.defaultBlockState());
                reserve.setItem(0, new ItemStack(Items.DIRT, 32));
                reserveBefore = TownStorage.count(List.of(reserve), "minecraft:dirt");
                if (site2.placedSteps >= site2.totalSteps) {
                    // The crew finished every fixture cell before the chest could be boxed:
                    // queue one more floor cell so the blocked-source reroute has work to do.
                    var extra = site2.type().buildSteps(1);
                    for (int i = 0; i < extra.size(); i++) {
                        var st = extra.get(i);
                        if (!st.state().is(Blocks.DIRT) || st.y() != 0) continue;
                        boolean used = false;
                        for (var task : site2.buildTasks) {
                            used |= task.steps.contains(i);
                        }
                        if (used) continue;
                        var extraTask = new BuildTask();
                        extraTask.steps.add(i);
                        site2.buildTasks.add(extraTask);
                        site2.totalSteps++;
                        cells2.add(TownStructures.targetFor(site2, st).pos());
                        note("queued one more cell for the blocked-source check");
                        break;
                    }
                    placed2 = site2.placedSteps;
                }
                note("site chest boxed in; remote reserve restocked");
                phase++;
            }
            case 12 -> {
                int reserveDirt = TownStorage.count(List.of(reserve), "minecraft:dirt");
                if (site2.placedSteps <= placed2 || reserveDirt >= reserveBefore) {
                    check(ticks - returnedAt < 800, "blocked site chest did not reroute to warehouse");
                    return;
                }
                note("blocked site chest: worker rerouted to remote stock (reserve "
                        + reserveBefore + " -> " + reserveDirt + ")");
                prepareRestart(level);
                finish("PASS");
            }
        }
    }

    private void prepareRestart(ServerLevel level) {
        BlockPos extra = box2.north();
        check(level.getBlockState(extra).is(Blocks.STONE), "restart fixture must replace test wall only");
        level.setBlockAndUpdate(extra, Blocks.CHEST.defaultBlockState());
        TownStorage.markOverflow(level, site2, extra);
        var container = TownStorage.containerAt(level, extra);
        container.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 13));
        container.setChanged();
        TownManager.markDirty(level);
        try {
            Files.writeString(Path.of("restart-" + run + ".txt"),
                    town.id + " " + site2.id + " " + extra.asLong() + " " + site2.placedSteps);
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
        note("restart fixture ready " + run);
    }

    private net.minecraft.world.phys.AABB siteBox() {
        return new net.minecraft.world.phys.AABB(
                origin.getX() - 3, origin.getY() - 2, origin.getZ() - 3,
                origin.getX() + 22, origin.getY() + 20, origin.getZ() + 19);
    }

    /** A second builder hut far from spawn (so its chunks can unload): reload + blocked-source phases. */
    private void setupSecondSite(ServerLevel level, ServerPlayer player) {
        origin2 = origin.offset(320, 0, 0);
        BlockPos o = origin2;
        for (BlockPos floor : BlockPos.betweenClosed(o.offset(-15, -1, -10), o.offset(28, -1, 20))) {
            level.setBlock(floor, Blocks.STONE.defaultBlockState(), 2);
        }
        site2 = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:builder_hut"),
                o.getX(), o.getY(), o.getZ(), 0, BuildingStatus.CONSTRUCTION);
        town.buildings.put(site2.id, site2);
        box2 = o.offset(10, 0, -4);
        chest2 = stock(level, box2, 16, Blocks.CHEST);
        SitePlots.rememberChest(site2, box2);
        BlockPos extra = box2.north();
        level.setBlockAndUpdate(extra, Blocks.CHEST.defaultBlockState());
        TownStorage.markOverflow(level, site2, extra);
        oldExtra = TownStorage.siteSlots(level, site2).stream()
                .filter(slot -> slot.pos().equals(extra)).findFirst().orElseThrow();
        oldExtra.container().setItem(0, new ItemStack(Items.AMETHYST_SHARD, 7));
        oldExtra.container().setChanged();
        // Leaving simulation distance does not guarantee the chunk cache has
        // evicted this chest. Force a separate disk round-trip before travel.
        try {
            Path file = Files.createTempFile("civitas-overflow-", ".nbt");
            try {
                BlockEntity entity = (BlockEntity) oldExtra.container();
                NbtIo.write(entity.saveWithFullMetadata(level.registryAccess()), file);
                var saved = java.util.Objects.requireNonNull(NbtIo.read(file));
                var fresh = BlockEntity.loadStatic(extra, level.getBlockState(extra), saved, level.registryAccess());
                check(fresh != null, "failed to deserialize overflow chest");
                level.removeBlockEntity(extra);
                level.setBlockEntity(fresh);
                check(!TownStorage.currentSiteSlot(level, site2, oldExtra), "old disk handle still usable");
                check(TownStorage.countSite(level, site2, "minecraft:amethyst_shard") == 7, "disk stock or owner lost");
                note("overflow NBT disk round-trip PASS");
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (java.io.IOException ex) {
            throw new AssertionError("overflow disk round-trip", ex);
        }
        var store = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:warehouse"),
                o.getX() + 12, o.getY(), o.getZ() + 8, 0, BuildingStatus.COMPLETE);
        town.buildings.put(store.id, store);
        // Remote barrel inside the warehouse footprint; phase 12 boxes in the site
        // chest and expects the worker to route here instead.
        reserve = stock(level, o.offset(13, 0, 9), 16);
        reservePos = o.offset(13, 0, 9);
        var plan = site2.type().buildSteps(1);
        var type = site2.type();
        for (int i = 0; i < plan.size() && cells2.size() < 12; i++) {
            var step = plan.get(i);
            if (!step.state().is(Blocks.DIRT) || step.y() != 0) continue;
            boolean open = false;
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                var near = type.stateAt(step.x() + dir.getStepX(), 0, step.z() + dir.getStepZ());
                if (near == null || near.isAir()) {
                    open = true;
                    break;
                }
            }
            if (!open) continue;
            var task = new BuildTask();
            task.steps.add(i);
            site2.buildTasks.add(task);
            cells2.add(TownStructures.targetFor(site2, step).pos());
        }
        check(cells2.size() >= 4, "second fixture requires at least four open dirt cells");
        site2.totalSteps = cells2.size();
        c = spawn(level, "C", -8);
        c.teleportTo(o.getX() - 9.5, o.getY(), o.getZ() + 0.5);
        // Bring the two original builders over: site1 is complete and a 320 block walk
        // would let them claim site2 tasks they cannot reach in time.
        a.teleportTo(o.getX() - 7.5, o.getY(), o.getZ() + 0.5);
        b.teleportTo(o.getX() - 7.5, o.getY(), o.getZ() + 2.5);
        // Stand at the far site so its chunks load and the worker can build there.
        player.teleportTo(o.getX() - 20.5, o.getY() + 1, o.getZ() + 0.5);
        note("second site ready " + cells2);
    }

    /**
     * The second site's chunks unload in phase 10 and reload in phase 11. Entities and
     * block entities are saved and rebuilt across that, so the smoke has to look them up
     * again instead of holding pre-unload instances (a stale entity never ticks, and a
     * stale container reads the wrong inventory).
     */
    private void refreshHandles(ServerLevel level) {
        a = refetch(level, a);
        b = refetch(level, b);
        c = refetch(level, c);
        var liveChest = TownStorage.containerAt(level, box2);
        if (liveChest != null) chest2 = liveChest;
        var liveReserve = TownStorage.containerAt(level, reservePos);
        if (liveReserve != null) reserve = liveReserve;
        note("rebound handles a=" + (a != null) + " b=" + (b != null) + " c=" + (c != null)
                + " reserve=" + (reserve != null) + " sites=" + town.buildings.size());
        lastA = "";
        lastB = "";
    }

    private static CitizenEntity refetch(ServerLevel level, CitizenEntity old) {
        if (old == null) return null;
        var live = level.getEntity(old.getUUID());
        return live instanceof CitizenEntity citizen ? citizen : null;
    }

    private void assist(ServerPlayer player, int index) {
        var pos = cells.get(index);
        player.teleportTo(pos.getX()+0.5, origin.getY(), pos.getZ()-2.5);
        if (index == 0) player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT,4));
        TownManager.commandWork(player);
        check(site.placedSteps == index + 1, "assist " + index);
    }
}

