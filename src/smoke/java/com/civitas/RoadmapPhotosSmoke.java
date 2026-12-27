package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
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
import java.util.List;
import java.util.UUID;

import static com.civitas.town.TownStructures.worldPos;

/** Optional contact sheet source. A separate scenario keeps image timing out of assertions. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class RoadmapPhotosSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "RoadmapPhotos-" + run;
    private boolean started;
    private volatile boolean finished;
    private volatile String photo;
    private volatile boolean saving;
    // Four exteriors, a workstation close-up and a clearly labelled modern roof cutaway.
    private static final int VIEWS = 6;
    private int ticks, frame, delay, rendered;
    private List<BuildingType> designs;
    private BuildingInstance plot;

    public RoadmapPhotosSmoke() {
        if (run == null || !(scenario.equals("roadmap-photos") || scenario.startsWith("roadmap-photos-"))) return;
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
        if (photo != null && !saving && mc.screen == null && ++rendered >= 4) {
            rendered = 0;
            saving = true;
            Screenshot.grab(mc.gameDirectory, photo, mc.getMainRenderTarget(), message -> {
                photo = null;
                saving = false;
            });
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty() || ++ticks < 45) return;
        try {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            ServerLevel level = server.overworld();
            if (designs == null) {
                player.setGameMode(GameType.SPECTATOR);
                level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
                level.getGameRules().getRule(GameRules.RULE_DOBLOCKDROPS).set(false, server);
                level.getGameRules().getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
                level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
                level.setDayTime(3600);
                designs = RoadmapAssetsSmoke.designs();
                if (scenario.startsWith("roadmap-photos-")) {
                    var requested = java.util.Set.of(scenario.substring("roadmap-photos-".length()).split(","));
                    designs = designs.stream().filter(t -> requested.contains(t.kind())).toList();
                    if (designs.size() != requested.size()) throw new AssertionError("Unknown kind in " + requested);
                }
            }
            if (ticks > 300 + designs.size() * 500) throw new AssertionError("timeout frame " + frame);
            if (photo != null || saving) return;
            if (frame == designs.size()*VIEWS) {
                for (BuildingType t : designs) for (int i=1; i<=VIEWS; i++) {
                    String path = name(t, i);
                    if (Files.size(Path.of("screenshots", path)) < 2048) throw new AssertionError(path);
                }
                finish("PASS roadmap-photos shots=" + frame);
                return;
            }
            var t = designs.get(frame / VIEWS);
            int view = frame % VIEWS + 1;
            if (delay++ == 0) {
                if (view == 1) {
                    if (plot != null) {
                        TownStructures.clearSite(level, plot, false);
                        for (int x=0; x<plot.type().sizeX(); x++) for (int z=0; z<plot.type().sizeZ(); z++) {
                            level.setBlock(worldPos(plot,x,0,z), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                            for (int y=1; y<plot.type().sizeY(); y++) {
                                var old = worldPos(plot,x,y,z);
                                if (!level.isEmptyBlock(old)) level.setBlock(old, Blocks.AIR.defaultBlockState(), 2);
                            }
                        }
                    }
                    plot = new BuildingInstance(UUID.randomUUID(), t.id(), -t.sizeX()/2, -61,
                            -t.sizeZ()/2, 0, BuildingStatus.COMPLETE);
                    TownStructures.placeInstant(level, plot);
                } else if (view < 5) {
                    TownStructures.applyAuthoredLevel(level, plot, view);
                }
                if (view == 5) {
                    var desk = plot.anchorPos();
                    boolean fromRight = t.kind().equals("city_gate") || t.kind().equals("barracks");
                    player.teleportTo(level, desk.getX()+(fromRight ? .88 : .12), desk.getY()+.06,
                            desk.getZ()-.63, fromRight ? 18f : -18f, 45f);
                } else if (view == 6) {
                    // Last view only. Only the disposable photo world has its roof removed.
                    for (var step : t.buildSteps(4)) {
                        if (step.y() >= 3) level.setBlock(worldPos(plot, step.x(), step.y(), step.z()),
                                Blocks.AIR.defaultBlockState(), 2);
                    }
                    double distance = Math.max(t.sizeX()*.55, t.sizeZ()*.89);
                    player.teleportTo(level, plot.originX+t.sizeX()*.5, plot.originY+.65+distance,
                            plot.originZ+t.sizeZ()*.5, 180f, 90f);
                } else {
                    exterior(player, level, t, view);
                }
            }
            // Let the initial terrain around the camera stream in before the first shot.
            if (delay >= (frame == 0 ? 120 : view == 5 ? 12 : 20)) {
                photo = name(t, view);
                delay = 0;
                frame++;
            }
        } catch (Throwable error) {
            Civitas.LOGGER.error("Roadmap photographs", error);
            finish("FAIL " + error);
        }
    }

    /** Fit the projected corners of occupied cells, including eaves and narrow towers. */
    private void exterior(ServerPlayer player, ServerLevel level, BuildingType t, int view) {
        boolean rear = switch (t.kind()) {
            case "apiary", "orchard", "fishery", "dock" -> true;
            default -> false;
        };
        double tilt = rear ? .83 : switch (t.kind()) {
            case "watchtower", "city_wall", "church", "city_gate", "outpost" -> .32;
            case "plaza", "well", "ranch", "tannery", "quarry", "bridge" -> .61;
            default -> .36;
        };
        int angle = switch (t.kind()) {
            case "bridge" -> 61;
            case "mill" -> view == 1 ? -56 : 19;
            case "quarry", "blacksmith", "brewery" -> -26;
            default -> 24;
        };
        double a = Math.sin(Math.toRadians(angle)), c = Math.cos(Math.toRadians(angle)) * (rear ? -1 : 1);
        double up = -100, down = -100, side = -100;
        double norm = Math.sqrt(1 + tilt * tilt);
        // Camera coordinates. Leave a margin on each side at the default vertical FOV.
        for (var step : t.buildSteps(view)) {
            for (int u=0; u<=1; u++) for (int v=0; v<=1; v++) for (int k=0; k<=1; k++) {
                double x = step.x()+u - t.sizeX()*.5, z = step.z()+v - t.sizeZ()*.5, y = step.y()+k;
                double along = a*x+c*z, depth = along+tilt*y, rise = y-tilt*along;
                up = Math.max(up, depth+rise/.58);
                down = Math.max(down, depth-rise/.58);
                side = Math.max(side, depth+Math.abs(c*x-a*z)*norm/1.02);
            }
        }
        double height = (up-down)*.29;
        double range = (Math.max(side,(up+down)*.5)-tilt*height)/(1+tilt*tilt);
        player.teleportTo(level, plot.originX+t.sizeX()*.5+range*a,
                plot.originY-1.62+height+range*tilt, plot.originZ+t.sizeZ()*.5+range*c,
                rear ? angle : 180f-angle, (float)Math.toDegrees(Math.atan(tilt)));
    }

    private static String name(BuildingType t, int view) {
        return t.kind() + "-" + (view == 5 ? "desk" : view == 6 ? "cutaway" : "lv" + view) + ".png";
    }

    private void finish(String result) {
        try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n"); }
        catch (Exception e) { Civitas.LOGGER.error("Photo audit write", e); }
        finished = true;
    }
}
