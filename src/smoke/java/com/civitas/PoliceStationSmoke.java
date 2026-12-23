package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.town.BuildingInstance;
import com.civitas.city.BuildingInspector;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.GameRules;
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
import java.util.UUID;

@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class PoliceStationSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "PoliceAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;

    public PoliceStationSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"police-station".equals(System.getProperty("civitas.smokeScenario", ""))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (finished) { mc.stop(); return; }
        if (resume == null && !started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName()) || server.getPlayerList().getPlayers().isEmpty()) return;
        try {
            ticks++;
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            ServerLevel level = server.overworld();
            Town town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
            if (resume == null && ticks == 20) {
                if (town == null) { TownManager.foundTown(player, player.blockPosition(), "PoliceSmoke"); town = TownSavedData.get(server).findTownOfPlayer(player.getUUID()); }
                check(town != null, "town missing");
                BuildingType type = CivitasData.resolveBuilding(town, "police_station");
                check(type != null, "police blueprint missing");
                BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(),
                        town.center.getX() + 30, town.center.getY(), town.center.getZ(), 0, BuildingStatus.COMPLETE);
                building.level = 1;
                building.totalSteps = type.buildSteps(1).size();
                building.placedSteps = building.totalSteps;
                TownStructures.placeInstant(level, building);
                town.buildings.put(building.id, building);
                BlockPos anchor = building.anchorPos();
                String actualAnchor = BuiltInRegistries.BLOCK.getKey(level.getBlockState(anchor).getBlock()).toString();
                String expectedAnchor = BuiltInRegistries.BLOCK.getKey(type.stateAt(1, type.anchorX(), type.anchorY(), type.anchorZ()).getBlock()).toString();
                check(actualAnchor.equals("civitas:police_station"), "police anchor missing type=" + type.id()
                        + " local=" + type.anchorX() + "," + type.anchorY() + "," + type.anchorZ()
                        + " steps=" + type.buildSteps(1).size() + " pos=" + anchor
                        + " actual=" + actualAnchor + " expected=" + expectedAnchor
                        + " state=" + level.getBlockState(anchor));
                check(BuildingInspector.validateComplete(level, building), "police building incomplete");
                TownSavedData.saveNow(server);
                Files.writeString(Path.of("police-" + run + ".txt"), town.id + " " + building.id);
                finish("PASS POLICE STOP tick=" + ticks + " anchor=" + building.anchorPos()
                        + " restart fixture ready " + run);
            } else if (resume != null && ticks == 30) {
                check(town != null, "town missing after restart");
                BuildingInstance building = town.buildingList().stream().filter(b -> BuildingType.isKind(b.typeId, "police_station")).findFirst().orElse(null);
                check(building != null && building.isOperational(), "police missing after restart");
                check(BuildingInspector.validateComplete(level, building), "police invalid after restart");
                finish("PASS POLICE RESTART tick=" + ticks + " anchor=" + building.anchorPos());
            }
        } catch (Throwable t) { finish("FAIL POLICE " + t); }
    }

    private void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private void finish(String result) { try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n"); } catch (Exception ignored) {} finished = true; }
}
