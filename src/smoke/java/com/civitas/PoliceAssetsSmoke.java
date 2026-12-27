package com.civitas;

import com.civitas.block.StationBlock;
import com.civitas.city.BuildingInspector;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.PoliceDuty;
import com.civitas.town.SitePlots;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static com.civitas.town.TownStructures.worldPos;

/** Isolated flat NEW world. Audit the same footprint through all upgrades, then photograph facing south. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class PoliceAssetsSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String world = "PoliceAssets-" + run;
    private final StringBuilder trace = new StringBuilder();
    private boolean started;
    private volatile boolean finished;
    private volatile String shot;
    private volatile boolean saving;
    private int ticks, frame, delay;
    private BuildingInstance station;

    public PoliceAssetsSmoke() {
        if (run == null || !"police-assets".equals(System.getProperty("civitas.smokeScenario"))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (finished) { mc.stop(); return; }
        if (!started && mc.screen instanceof TitleScreen title) {
            started = true;
            mc.options.pauseOnLostFocus = false;
            mc.options.hideGui = true;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
        }
        if (shot != null && !saving && mc.screen == null) {
            saving = true;
            net.minecraft.client.Screenshot.grab(mc.gameDirectory, shot, mc.getMainRenderTarget(), message -> {
                shot = null;
                saving = false;
            });
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName()) || server.getPlayerList().getPlayers().isEmpty()) return;
        try {
            if (++ticks < 30) return;
            check(ticks < 1600, "timeout");
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            ServerLevel level = server.overworld();
            if (station == null) {
                player.setGameMode(GameType.SPECTATOR);
                level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
                level.setDayTime(3000);
                BuildingType type = CivitasData.resolveBuilding("", "police_station");
                for (int facing = 3; facing >= 0; facing--) {
                    station = new BuildingInstance(UUID.randomUUID(), type.id(), -8, -61, -5, facing, BuildingStatus.COMPLETE);
                    for (int lv = 1; lv <= 4; lv++) {
                        if (lv == 1) TownStructures.placeInstant(level, station);
                        else TownStructures.applyAuthoredLevel(level, station, lv);
                        audit(level, station, true);
                    }
                    TownStructures.clearSite(level, station, true);
                }
            }
            if (shot != null || saving) return;
            if (frame == 8) {
                for (int i = 1; i <= 4; i++) {
                    for (String suffix : new String[]{"-front", "-desk"}) {
                        check(Files.size(Path.of("screenshots", "lv" + i + suffix + ".png")) > 0, "screenshot");
                    }
                }
                finish("PASS police-assets");
                return;
            }
            int lv = frame / 2 + 1;
            boolean inside = frame % 2 == 1;
            int offset = lv * 160;
            if (delay++ == 0) {
                level.setDayTime(3200);
                player.teleportTo(level, offset + (inside ? -.25 : 5.5), inside ? -59.45 : -54.5, inside ? 1.65 : (lv == 1 ? 14 : 17),
                        inside ? -128f : 164f, inside ? 19f : (lv == 1 ? 10f : 4f));
            }
            if (!inside && delay == 15) {
                var photo = new BuildingInstance(UUID.randomUUID(), station.typeId, offset - 8, -61, -5, 0, BuildingStatus.COMPLETE);
                photo.level = lv;
                TownStructures.placeInstant(level, photo);
                audit(level, photo, false);
            }
            if (delay == 60) {
                shot = "lv" + lv + (inside ? "-desk" : "-front") + ".png";
                delay = 0;
                frame++;
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Police asset smoke", t);
            finish("FAIL " + t);
        }
    }

    private void audit(ServerLevel level, BuildingInstance b, boolean record) {
        SitePlots.gentleBorder(level, b);
        check(b.ringPosts.isEmpty(), "unexpected permanent border");
        var steps = b.type().buildSteps(b.level);
        int lights = 0;
        int desks = 0;
        for (var step : steps) {
            var target = TownStructures.targetFor(b, step);
            var actual = level.getBlockState(target.pos());
            if (actual.getBlock() instanceof StationBlock) desks++;
            if (actual.getLightEmission() > 0) lights++;
            check(actual.canSurvive(level, target.pos()), "unsupported " + actual + " at " + target.pos());
            check(TownStructures.equivalent(actual, target.state()), target.pos() + " " + actual + " expected " + target.state());
        }
        check(desks == 1 && lights >= 4, "desk/lighting count");
        var out = TownStructures.doorFacing(b.facing);
        var desk = b.anchorPos();
        check(desk.equals(worldPos(b, 10, 1, 4)) && level.isLoaded(desk)
                && BuiltInRegistries.BLOCK.getKey(level.getBlockState(desk).getBlock()).toString().equals("civitas:police_station")
                && level.getBlockState(desk).getValue(StationBlock.FACING) == out.getOpposite(), "desk");
        check(BuildingInspector.validateComplete(level, b) && PoliceDuty.isEnabled(level, b)
                && PoliceDuty.capacity(b) == b.level, "recognition/capacity");
        var door = worldPos(b, 8, 1, 7);
        for (int i = 0; i < 2; i++) {
            var state = level.getBlockState(door.above(i));
            check(state.is(Blocks.OAK_DOOR) && state.getValue(DoorBlock.FACING) == out
                    && state.getValue(DoorBlock.HALF) == (i == 0 ? DoubleBlockHalf.LOWER : DoubleBlockHalf.UPPER), "door");
        }
        var lower = level.getBlockState(door);
        var oak = (DoorBlock) lower.getBlock();
        oak.setOpen(null, level, lower, door, true);
        check(level.getBlockState(door).getValue(DoorBlock.OPEN) && level.getBlockState(door.above()).getValue(DoorBlock.OPEN), "open");
        Set<BlockPos> clear = new HashSet<>();
        for (int x = 0; x < 17; x++) for (int z = 0; z < 10; z++) {
            var p = worldPos(b, x, 1, z);
            if (level.getBlockState(p.below()).isFaceSturdy(level, p.below(), Direction.UP)
                    && (p.equals(door) || level.isEmptyBlock(p) && level.isEmptyBlock(p.above()))) clear.add(p);
        }
        var queue = new ArrayDeque<BlockPos>();
        var reached = new HashSet<BlockPos>();
        queue.add(worldPos(b, 8, 1, 9));
        while (!queue.isEmpty()) {
            var p = queue.remove();
            if (!clear.contains(p) || !reached.add(p)) continue;
            for (var dir : Direction.Plane.HORIZONTAL) queue.add(p.relative(dir));
        }
        for (int i = 0; i < 4; i++) {
            check(reached.contains(PoliceDuty.standbyPos(b, i)) && reached.contains(PoliceDuty.patrolPos(b, i)), "duty " + i);
        }
        for (int x = 4; x <= 16; x++) for (int z = 8; z <= 9; z++)
            check(reached.contains(worldPos(b, x, 1, z)), "patrol lane " + x + "," + z);
        for (int x : new int[]{8, 12}) {
            var p = worldPos(b, x, 1, 2);
            check(level.getBlockEntity(p) instanceof ChestBlockEntity && level.isEmptyBlock(p.above())
                    && reached.contains(p.relative(out.getOpposite())), "chest " + x);
        }
        for (int x : new int[]{7, 12}) check(reached.contains(worldPos(b, x, 1, 5)), "waiting/registry");
        check(reached.contains(desk.relative(out.getOpposite())), "work");
        oak.setOpen(null, level, level.getBlockState(door), door, false);
        check(!level.getBlockState(door).getValue(DoorBlock.OPEN) && !level.getBlockState(door.above()).getValue(DoorBlock.OPEN), "close");
        if (!record) return;
        trace.append("Lv").append(b.level).append(" facing=").append(b.facing).append(" steps=").append(steps.size())
                .append(" desk=").append(desk.toShortString()).append("/").append(out.getOpposite())
                .append(" lights=").append(lights).append(" enabled=true slots=").append(PoliceDuty.capacity(b)).append(" door=open+close reachable=")
                .append(reached.size()).append(" standby=4 patrol=4 lanes=26 chests=2\n");
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private void finish(String result) {
        try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n" + trace); }
        catch (Exception e) { Civitas.LOGGER.error("Cannot write audit", e); }
        finished = true;
    }
}
