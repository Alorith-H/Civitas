package com.civitas;

import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Town;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;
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

/** Both builds compile this driver. No worker, player save or externally supplied world. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class HallOrderSmoke {
    private static final int[] CUTS = {571, 639, 700, 729};
    private final String token = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "HallOrder-" + (resume == null ? token : resume);
    private boolean started;
    private volatile boolean finished;
    private int ticks;

    public HallOrderSmoke() {
        if (token == null || !"hall-order".equals(System.getProperty("civitas.smokeScenario"))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (finished) { mc.stop(); return; }
        if (started || resume != null || !(mc.screen instanceof TitleScreen title)) return;
        started = true;
        var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                false, new GameRules(), WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                        .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty() || ++ticks < 12) return;
        var level = server.overworld();
        var data = TownSavedData.get(server);
        String result;
        try {
            if (resume == null) {
                check(data.count() == 0, "not a fresh world");
                var town = new Town(UUID.fromString(token), "Order", server.getPlayerList().getPlayers().getFirst().getUUID(),
                        level.dimension(), new BlockPos(0, -61, 0));
                for (int f = 0; f < CUTS.length; f++) {
                    var b = new BuildingInstance(UUID.randomUUID(), ResourceLocation.parse("civitas:town_hall"),
                            -32 + (f % 2)*35, -60, -32 + (f / 2)*35, f, BuildingStatus.CONSTRUCTION);
                    b.totalSteps = b.type().buildSteps(1).size();
                    check(b.totalSteps == 1153 && b.blueprintVersion == 27
                            && b.type().buildSteps(1).get(570).state().is(Blocks.LANTERN), "expected R237 order");
                    town.buildings.put(b.id, b);
                    while (b.placedSteps < CUTS[f]) {
                        var next = TownStructures.currentBuildTarget(b);
                        check(TownStructures.placeTarget(level, b, next) != TownStructures.Placement.BLOCKED,
                                "old placement blocked at " + b.placedSteps);
                    }
                    Civitas.LOGGER.info("ORDER R237 site={} facing={} saved={}", b.id, f, b.placedSteps);
                }
                data.add(town);
                result = "PASS HALL-ORDER STOP restart fixture ready " + token + " R237 cuts=571,639,700,729";
            } else {
                var town = data.byId(UUID.fromString(resume));
                check(town != null && town.buildings.size() == 4, "foreign world");
                int skipped = 0;
                for (var b : town.buildingList()) skipped += inspect(level, b);
                check(skipped == 0, "R237 copy skipped " + skipped + " physical cells");
                result = "PASS HALL-ORDER RESTART " + resume + " R237 copies=4 skipped=0";
            }
        } catch (Throwable e) {
            Civitas.LOGGER.error("ORDER failure", e);
            result = "FAIL HALL-ORDER " + e;
        }
        try { Files.writeString(Path.of("result-" + token + ".txt"), result); }
        catch (Exception e) { throw new IllegalStateException(e); }
        finished = true;
    }

    private static int inspect(ServerLevel level, BuildingInstance b) {
        var steps = b.type().buildSteps(1);
        check(b.blueprintVersion == 27 && steps.size() == 1153 && steps.get(726).state().is(Blocks.LANTERN),
                "expected post-R238 order");
        var saved = CUTS[b.facing];
        for (var step : steps) level.getChunk(TownStructures.worldPos(b, step.x(), step.y(), step.z()));
        TownStructures.reconcileBuiltPrefix(level, b);
        int missing = 0;
        for (int i = 0; i < b.placedSteps; i++) {
            var target = TownStructures.targetFor(b, steps.get(i));
            if (!TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) {
                Civitas.LOGGER.info("ORDER missing f={} i={} pos={} item={}", b.facing, i, target.pos(), target.itemId());
                missing++;
            }
        }
        Civitas.LOGGER.info("ORDER reloaded site={} facing={} saved={} prefix={} missing={}",
                b.id, b.facing, saved, b.placedSteps, missing);
        if (missing != 0) return missing;
        int[] expected = {570, 635, 696, 725};
        check(b.placedSteps == expected[b.facing], "unexpected rewind " + b.placedSteps);
        var checked = b.save();
        check(checked.getInt("hallStepOrder") == 2, "order not recorded after physical check");
        check(BuildingInstance.load(checked).placedSteps == b.placedSteps, "second load rewound work");
        int charged = 0, needed = 0;
        for (int i = 0; i < 730; i++) {
            var target = TownStructures.targetFor(b, steps.get(i));
            if (!TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) needed++;
        }
        while (b.placedSteps < 730) {
            var target = TownStructures.currentBuildTarget(b);
            var placement = TownStructures.placeTarget(level, b, target);
            check(placement != TownStructures.Placement.BLOCKED, "resume blocked " + target);
            if (placement.consumed()) charged++;
        }
        check(needed == charged && b.placedSteps == 730 && b.status == BuildingStatus.CONSTRUCTION,
                "extra charge " + charged + "/" + needed);
        int hanging = 0;
        for (int i = 0; i < 730; i++) {
            var target = TownStructures.targetFor(b, steps.get(i));
            var actual = level.getBlockState(target.pos());
            check(TownStructures.equivalent(actual, target.state()), "missing after resume " + target);
            if (actual.is(Blocks.LANTERN) && actual.getValue(LanternBlock.HANGING)) {
                check(actual.canSurvive(level, target.pos()), "floating lamp");
                hanging++;
            }
        }
        check(hanging == 4, "wrong lamp count " + hanging);
        // An unmarked R238/R239 prefix already in the new order is not an
        // R237 prefix. All 730 matching cells must count without placement.
        var recent = b.save();
        recent.remove("hallStepOrder");
        recent.putInt("placed", saved);
        var aligned = BuildingInstance.load(recent);
        check(!aligned.save().contains("hallStepOrder"), "unverified re-save marked prematurely");
        TownStructures.reconcileBuiltPrefix(level, aligned);
        check(aligned.placedSteps == 730 && aligned.save().getInt("hallStepOrder") == 2,
                "aligned prefix changed");
        Civitas.LOGGER.info("ORDER verified f={} through=730 charged={} hanging={}", b.facing, charged, hanging);
        return 0;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
