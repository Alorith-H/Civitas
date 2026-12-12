package com.civitas;

import com.civitas.city.BuildTask;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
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
    private final String world = "Construction-" + run;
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

    public ConstructionSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
        deadline = System.nanoTime() + 150_000_000_000L;
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (finished || System.nanoTime() > deadline) {
            mc.stop();
            return;
        }
        if (mc.getOverlay() != null) return;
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
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName()) ||
                server.getPlayerList().getPlayers().isEmpty()) return;
        var level = server.overworld();
        var player = server.getPlayerList().getPlayers().getFirst();
        try {
            ticks++;
            if (ticks == 20) setup(level, player);
            if (ticks <= 20) return;
            if (ticks % 20 == 0) note("phase=" + phase
                    + " hasChest=" + site.hasSiteChest
                    + " chest=" + site.siteChestX + "," + site.siteChestY + "," + site.siteChestZ
                    + " tasks=" + site.buildTasks.size()
                    + " placed=" + site.placedSteps
                    + " claim0=" + (site.buildTasks.isEmpty() || site.buildTasks.getFirst().claim == null ? "-" : "yes")
                    + " " + a.civitasGoal.debugDetail() + " " + a.activity());
            if (ticks > 40 && phase >= 7) probeReach(level);
            if (ticks > 40 && phase >= 6) {
                logChange("A", a);
                if (b != null) logChange("B", b);
            }
            check(ticks < 1000, "timeout phase " + phase);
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

    private void setup(ServerLevel level, ServerPlayer player) {
        origin = player.blockPosition().above(4);
        for (BlockPos floor : BlockPos.betweenClosed(origin.offset(-15,-1,-10),origin.offset(42,-1,25))) {
            level.setBlock(floor, Blocks.STONE.defaultBlockState(), 2);
        }
        player.teleportTo(origin.getX(), origin.getY(), origin.getZ());
        town = new Town(UUID.randomUUID(), "Test", player.getUUID(), level.dimension(), origin);
        var member = new Member(player.getUUID(), "Tester", Member.Role.FOUNDER);
        member.jobId = "civitas:builder";
        town.members.put(member.playerId, member);
        TownSavedData.get(level.getServer()).add(town);
        // Builder hut keeps four oak-plank steps in its lowest two layers, so the
        // player can stand on the ground and assist them. Taller blueprints start
        // their planks above y=4 and would need a flying player.
        site = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:builder_hut"),
                origin.getX(), origin.getY(), origin.getZ(), 0, BuildingStatus.CONSTRUCTION);
        town.buildings.put(site.id, site);
        var warehouse = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:warehouse"),
                origin.getX()+25, origin.getY(), origin.getZ(), 0, BuildingStatus.COMPLETE);
        town.buildings.put(warehouse.id, warehouse);
        reserve = stock(level, origin.offset(26,0,1), 12);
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
        note("ready " + cells);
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
                if (site.placedSteps < 3) return;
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
                int left = chest.countItem(Items.DIRT);
                for (var worker : List.of(a,b)) {
                    left += worker.countItem("minecraft:dirt");
                    if (worker.getMainHandItem().is(Items.DIRT)) left += worker.getMainHandItem().getCount();
                }
                check(left == 6, "worker stock " + left);
                check(reserve.countItem(Items.DIRT) == 12, "warehouse changed");
                note("two builders + player: 4 cells, player spent 2, workers spent 2, completed once");
                finish("PASS");
            }
        }
    }

    private void assist(ServerPlayer player, int index) {
        var pos = cells.get(index);
        player.teleportTo(pos.getX()+0.5, origin.getY(), pos.getZ()-2.5);
        if (index == 0) player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT,4));
        TownManager.commandWork(player);
        check(site.placedSteps == index + 1, "assist " + index);
    }
}
