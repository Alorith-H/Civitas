package com.civitas;

import com.civitas.client.TownScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.data.CivitasData;
import com.civitas.town.*;

@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class PlayerHousingSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "PlayerHousingAi-" + (resume == null ? run : resume);
    private boolean started;
    private volatile boolean finished;
    private int shutdownDelay;
    private int ticks;
    private volatile Throwable guiFailure;
    private volatile boolean ready;
    private volatile boolean done;
    private int phase;
    private CompoundTag previous;
    private Town town;

    public PlayerHousingSmoke() {
        if (run == null || !"player-housing".equals(System.getProperty("civitas.smokeScenario"))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) {
            // Allow pending chunk loads after the last teleport to settle before disconnect.
            if (++shutdownDelay >= 80) mc.stop();
            return;
        }
        if (ready && !done && mc.screen instanceof TownScreen screen) {
            try {
                var field = TownScreen.class.getDeclaredField("snapshot");
                field.setAccessible(true);
                var snap = (CompoundTag) field.get(screen);
                if (snap != previous && snap.contains("homes")) {
                    previous = snap;
                    drive(screen, snap);
                }
            } catch (Throwable error) {
                guiFailure = error;
            }
        }
        if (resume == null && !started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.SURVIVAL, false, Difficulty.PEACEFUL,
                    false, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
        }
    }

    private Button button(TownScreen screen, String text) {
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.active && text.equals(b.getMessage().getString())).findFirst().orElse(null);
    }

    private void drive(TownScreen screen, CompoundTag snap) {
        var rows = snap.getList("homes", 10);
        check(rows.size() == 8, "house count " + rows.size());
        String id = snap.getString("homeId");
        boolean auto = snap.getBoolean("autoHousing");
        switch (phase++) {
            case 0 -> {
                check(id.isEmpty() && !auto, "manual housing");
                button(screen, "我的住所").onPress();
                button(screen, "下一页").onPress();
                button(screen, "入住").onPress();
            }
            case 1 -> {
                check(rows.getCompound(7).getString("id").equals(id), "last page move");
                button(screen, "上一页").onPress();
                button(screen, "换住").onPress();
            }
            case 2 -> {
                check(rows.getCompound(0).getString("id").equals(id) && rows.getCompound(7).getInt("used") == 0,
                        "old bed not freed");
                button(screen, "退住").onPress();
            }
            case 3 -> {
                check(id.isBlank() && !auto, "leave");
                button(screen, "自动分配").onPress();
            }
            case 4 -> {
                check(auto && !id.isBlank(), "automatic allocation");
                if (resume == null) button(screen, "退住").onPress();
                else done = true;
            }
            case 5 -> {
                check(!auto && id.isBlank(), "manual after second leave");
                done = true;
            }
            default -> throw new AssertionError("extra screen update");
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty() || ++ticks < 24) return;
        var player = server.getPlayerList().getPlayers().getFirst();
        var level = server.overworld();
        try {
            check(!player.hasPermissions(2), "not a regular player");
            var data = TownSavedData.get(server);
            town = data.findTownOfPlayer(player.getUUID());
            if (resume == null && ticks == 24) {
                level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
                town = new Town(UUID.randomUUID(), "Work", UUID.randomUUID(), level.dimension(), player.blockPosition());
                town.immigrationEnabled = false;
                town.members.put(player.getUUID(), new Member(player.getUUID(), "Dev", Member.Role.CITIZEN));
                CivitasAiRuntime.registerNewTown(level, town.id, level.dimension().location().toString(), "Dev");
                data.add(town);
                var member = town.members.get(player.getUUID());
                member.autoHousing = false;
                for (int i = 0; i < 8; i++) place(level, i);
            }
            check(town != null && CivitasAiSavedData.getIfPresent(server).townMode(town.id) == ControlMode.NEW,
                    "NEW town missing");
            var member = town.members.get(player.getUUID());
            if (!ready) {
                check(!member.autoHousing && member.homeId == null, "preference lost");
                if (resume == null) negative(player, member);
                TownManager.openNearest(player, 0);
                ready = true;
                return;
            }
            if (guiFailure != null) throw guiFailure;
            check(ticks < 300, "GUI timeout " + phase);
            if (!done) return;
            check(town.bedsUsed() == (resume == null ? 1 : 2), "bed accounting " + town.bedsUsed());
            TownSavedData.saveNow(server);
            finish("PASS PLAYER-HOUSING " + (resume == null ? "STOP restart fixture ready " + run : "RESTART " + resume)
                    + " tick=" + ticks + " occupied=" + town.bedsUsed() + " auto=" + member.autoHousing);
        } catch (Throwable t) {
            Civitas.LOGGER.error("Housing smoke failed", t);
            finish("FAIL PLAYER-HOUSING phase=" + phase + " " + t);
        }
    }

    private void negative(ServerPlayer player, Member member) {
        var homes = List.copyOf(town.buildings.values());
        var occupied = homes.get(1);
        var other = new Member(UUID.randomUUID(), "Tenant", Member.Role.CITIZEN);
        other.homeId = occupied.id;
        town.members.put(other.playerId, other);
        member.homeId = homes.getFirst().id;
        CompoundTag packet = new CompoundTag();
        packet.putString("action", "housing");
        packet.putString("arg", "move");
        packet.putString("townId", town.id.toString());
        packet.putString("from", member.homeId.toString());
        packet.putString("target", occupied.id.toString());
        TownManager.handleAction(player, packet);
        check(homes.getFirst().id.equals(member.homeId) && town.occupants(occupied.id) == 1, "overbooking");
        var next = homes.get(2);
        packet.putString("target", next.id.toString());
        next.status = BuildingStatus.ABANDONED;
        TownManager.handleAction(player, packet);
        next.status = BuildingStatus.COMPLETE;
        packet.putString("from", "");
        TownManager.handleAction(player, packet);
        packet.putString("from", homes.getFirst().id.toString());
        packet.putString("townId", UUID.randomUUID().toString());
        TownManager.handleAction(player, packet);
        check(homes.getFirst().id.equals(member.homeId), "stale or inactive move");
        member.homeId = null;
        town.members.remove(member.playerId);
        try {
            check(!TownManager.createSnapshot(player, town).contains("homes"), "visitor housing leak");
            packet.putString("townId", town.id.toString());
            packet.putString("from", "");
            TownManager.handleAction(player, packet);
            check(town.bedsUsed() == 1, "visitor moved");
        } finally {
            town.members.put(member.playerId, member);
        }
    }

    private void place(ServerLevel level, int i) {
        var type = CivitasData.resolveBuilding(town, "house");
        var b = new BuildingInstance(UUID.randomUUID(), type.id(), town.center.getX() - 34 + 18 * (i % 4),
                town.center.getY(), town.center.getZ() - 18 + 23 * (i / 4), 0, BuildingStatus.COMPLETE);
        b.totalSteps = type.buildSteps(1).size();
        TownStructures.placeInstant(level, b);
        b.status = BuildingStatus.COMPLETE;
        town.buildings.put(b.id, b);
    }

    private void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }

    private void finish(String result) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), result + "\n");
        } catch (Exception ignored) {
        }
        finished = true;
    }
}
