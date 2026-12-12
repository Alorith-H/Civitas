package com.civitas.town;

import com.civitas.Civitas;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.fml.loading.FMLPaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** One-shot street photography used to check a relayout. Triggered by a flag file. */
public final class CivitasShots {
    private static final List<Shot> SHOTS = new ArrayList<>();
    private static int cursor = -1;
    private static int wait;
    private static ServerPlayer player;

    private CivitasShots() {
    }

    public static void tick(MinecraftServer server) {
        Path flag = FMLPaths.GAMEDIR.get().resolve("civitas-capture.flag");
        Path go = FMLPaths.GAMEDIR.get().resolve("civitas-shot-go.txt");
        Path done = FMLPaths.GAMEDIR.get().resolve("civitas-shot-done.txt");
        if (cursor < 0) {
            if (!Files.exists(flag) || server.getPlayerList().getPlayers().isEmpty()) {
                return;
            }
            player = server.getPlayerList().getPlayers().get(0);
            if (!(player.level() instanceof ServerLevel level)) {
                return;
            }
            try {
                Files.deleteIfExists(flag);
            } catch (Exception ignored) {
            }
            TownSavedData data = TownSavedData.get(server);
            Town town = data.findTownOfPlayer(player.getUUID());
            if (town == null) {
                town = data.findNear(level.dimension(), player.getX(), player.getZ(), 256.0D);
            }
            if (town == null) {
                TownManager.foundTown(player, player.blockPosition(), "试玩镇", "medieval_oak");
                town = data.findTownOfPlayer(player.getUUID());
            } else {
                TownManager.relayoutTown(player, town);
            }
            if (town == null) {
                Civitas.LOGGER.warn("Capture found no town to photograph");
                return;
            }
            level.setDayTime(6000);
            level.setWeatherParameters(0, 0, false, false);
            queue(level, town);
            cursor = 0;
            wait = 40;
            return;
        }
        if (player == null || cursor >= SHOTS.size()) {
            return;
        }
        if (wait > 0) {
            wait--;
            if (wait == 0) {
                Shot shot = SHOTS.get(cursor);
                player.teleportTo(player.serverLevel(), shot.x, shot.y, shot.z, java.util.Set.of(), shot.yaw, shot.pitch);
                try {
                    Files.writeString(go, shot.name);
                } catch (Exception ex) {
                    Civitas.LOGGER.warn("Could not request screenshot {}", shot.name);
                }
            }
            return;
        }
        if (Files.exists(done)) {
            try {
                Files.deleteIfExists(done);
                Files.deleteIfExists(go);
            } catch (Exception ignored) {
            }
            cursor++;
            if (cursor >= SHOTS.size()) {
                Civitas.LOGGER.info("Civitas street photos finished");
                cursor = SHOTS.size();
                try {
                    Files.writeString(FMLPaths.GAMEDIR.get().resolve("civitas-shot-finished.txt"), "ok");
                } catch (Exception ignored) {
                }
                return;
            }
            wait = 20;
        }
    }

    private static void queue(ServerLevel level, Town town) {
        SHOTS.clear();
        int[] street = TownStructures.mainStreet(town);
        add(level, "overview", street[0], street[1] + 18, 24, 180, 28);
        BuildingInstance hall = town.townHall();
        if (hall != null) {
            addDoor(level, "town_hall", hall);
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.type() == null) {
                continue;
            }
            String kind = building.type().kind();
            if ("house".equals(kind)) {
                addDoor(level, "house", building);
            } else if ("warehouse".equals(kind)) {
                addDoor(level, "warehouse", building);
            }
        }
        add(level, "street", street[0] + 8, street[1], 0, 90, 8);
    }

    private static void addDoor(ServerLevel level, String name, BuildingInstance building) {
        BlockPos door = TownStructures.firstDoor(building);
        if (door == null) {
            return;
        }
        var out = TownStructures.doorFacing(building.facing);
        int x = door.getX() + out.getStepX() * 8;
        int z = door.getZ() + out.getStepZ() * 8;
        float yaw = yawToward(x, z, door.getX(), door.getZ());
        add(level, name, x, z, 0, yaw, 12);
    }

    private static void add(ServerLevel level, String name, int x, int z, int extraY, float yaw, float pitch) {
        int surface = TownStructures.surfaceY(level, x, z);
        SHOTS.add(new Shot(name, x + 0.5D, surface + extraY, z + 0.5D, yaw, pitch));
    }

    private static float yawToward(int fromX, int fromZ, int toX, int toZ) {
        double dx = toX - fromX;
        double dz = toZ - fromZ;
        return (float) (Math.toDegrees(Math.atan2(-dx, dz)));
    }

    private record Shot(String name, double x, double y, double z, float yaw, float pitch) {
    }
}
