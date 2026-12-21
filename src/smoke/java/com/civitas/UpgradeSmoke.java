package com.civitas;

import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.ai.core.ControlMode;
import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** R72 real-client in-place housing upgrade smoke. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class UpgradeSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "UpgradeAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean setup;
    private boolean restartChecked;
    private boolean finished;
    private int ticks;
    private Town town;
    private BuildingInstance house;
    private BuildingInstance warehouse;
    private CitizenEntity builder;
    private int initialMaterials;
    private int initialScaffolding;
    private Map<String, Integer> required = Map.of();
    private List<TownStructures.BuildTarget> upgradePlan = List.of();

    public UpgradeSmoke() {
        if (run == null || !"upgrade".equals(scenario)) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) { mc.stop(); return; }
        if (!started && resume == null && mc.screen instanceof TitleScreen title) {
            started = true;
            LevelSettings settings = new LevelSettings(world, GameType.SURVIVAL, false,
                    Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings,
                    new WorldOptions(42L, false, false), access -> access.registryOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
        }
    }

    private void server(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) return;
        try {
            ticks++;
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            if (resume != null && !restartChecked) {
                if (ticks < 30) return;
                verifyRestart(level, server);
                restartChecked = true;
                finish("PASS UPGRADE RESTART tick=" + ticks + " world=" + world
                        + " level=" + house.level + " history=" + historyCount("upgraded")
                        + " noTownCore=" + noTownCore(level));
                return;
            }
            if (!setup) {
                if (ticks < 30) return;
                setup(level, player, server);
                setup = true;
                server.tickRateManager().setTickRate(80);
                return;
            }
            if (house.status == BuildingStatus.COMPLETE && house.level >= 2
                    && historyCount("upgraded") == 1) {
                verifyComplete(level, server);
                return;
            }
            if (setup && (ticks < 260 || ticks % 100 == 0)) {
                var target = TownStructures.currentBuildTarget(house);
                var nav = builder.getNavigation();
                String pathTarget = nav.getPath() == null || nav.getPath().getTarget() == null
                        ? "-" : nav.getPath().getTarget().toShortString();
                com.civitas.Civitas.LOGGER.info("UPGRADE TRACE tick={} placed={}/{} target={} pos={} "
                                + "ground={} navDone={} pathTarget={} activity={} carrying={}",
                        ticks, house.upgradePlaced, house.upgradeTotal,
                        target == null ? "null" : target.pos().toShortString() + ":" + target.itemId(),
                        builder.blockPosition().toShortString(), builder.onGround(),
                        nav.isDone(), pathTarget, builder.activity(),
                        target == null ? "-" : builder.countItem(target.itemId()));
            }
            if (ticks > 20000) throw new AssertionError("upgrade timeout status=" + house.status
                    + " level=" + house.level + " placed=" + house.upgradePlaced + "/" + house.upgradeTotal
                    + " builder=" + builder.activity() + " pos=" + builder.blockPosition()
                    + " scaffolding=" + builder.countItem("minecraft:scaffolding")
                    + " warehouseScaffolding=" + TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:scaffolding")
                    + " warehouse=" + TownStorage.aggregate(TownStorage.warehouseContainers(level, town))
                    + " inventory=" + inventoryDigest()
                    + " drops=" + dropsDigest(level)
                    + " worldScaffolding=" + worldScaffolding(level)
                    + " target=" + (TownStructures.currentBuildTarget(house) == null
                        ? "null" : TownStructures.currentBuildTarget(house).pos()));
        } catch (Throwable failure) {
            finish("FAIL UPGRADE " + failure);
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        var fixtureArea = new net.minecraft.world.phys.AABB(level.getSharedSpawnPos()).inflate(192);
        for (var entity : level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                fixtureArea, entity -> !(entity instanceof ServerPlayer)
                        && !(entity instanceof CitizenEntity))) {
            entity.discard();
        }
        for (var entity : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                fixtureArea, entity -> !entity.isRemoved())) {
            entity.discard();
        }
        check(TownManager.foundTown(player, player.blockPosition(), "UpgradeSmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "default NEW missing");
        builder = null;
        for (CitizenRecord record : new ArrayList<>(town.citizens.values())) {
            var entity = level.getEntity(record.entityId);
            if (builder == null && entity instanceof CitizenEntity citizen
                    && citizen.jobId() != null && citizen.jobId().contains("builder")) {
                builder = citizen;
            } else if (entity != null) {
                entity.discard();
            }
        }
        check(builder != null, "no real builder");
        town.citizens.values().removeIf(record -> !record.entityId.equals(builder.getUUID()));
        for (BuildingInstance old : new ArrayList<>(town.buildings.values())) {
            if (old.type() != null) TownStructures.clearSite(level, old, false);
        }
        town.buildings.clear();
        town.proposals.clear();
        town.stock.clear();
        town.stockMigrated = true;
        int cx = town.center.getX();
        int cz = town.center.getZ();
        warehouse = placeCompleted(level, town, "warehouse", cx - 30, cz);
        house = placeCompleted(level, town, "house", cx + 4, cz);
        // Keep this smoke focused on upgrade navigation. The completed-house
        // border is an independent routing feature and is removed from this
        // isolated fixture before the real worker starts.
        for (BlockPos post : new ArrayList<>(house.ringPosts)) {
            if (level.hasChunkAt(post)) level.setBlock(post, Blocks.AIR.defaultBlockState(), 3);
        }
        house.ringPosts.clear();
        TownStorage.ensureContainers(level, town, warehouse);
        TownStorage.ensureContainers(level, town, house);
        Container houseBox = firstContainer(level, house);
        check(houseBox != null, "house container missing");
        check(TownStorage.insert(List.of(houseBox), new ItemStack(Items.DIAMOND, 1)) == 0,
                "house sentinel insert");
        Map<String, Integer> requiredRaw = TownStructures.upgradeMaterials(house, 2);
        check(!requiredRaw.isEmpty(), "house upgrade plan empty");
        required = Map.copyOf(requiredRaw);
        upgradePlan = List.copyOf(TownStructures.upgradePlan(house, 2));
        for (var entry : required.entrySet()) {
            TownManager.addStockToTown(level, town, entry.getKey(), entry.getValue());
        }
        TownManager.addStockToTown(level, town, "minecraft:scaffolding", 64);
        initialMaterials = required.values().stream().mapToInt(Integer::intValue).sum();
        initialScaffolding = 64;
        // Exercise the real permission/action target and verify missing material rejection first.
        int beforeLevel = house.level;
        int beforeUpgradeHistory = historyCount("upgrade_start");
        String missingItem = required.keySet().iterator().next();
        TownStorage.extract(TownStorage.warehouseContainers(level, town), missingItem, 1);
        TownManager.upgradeNearest(player, town, level);
        check(house.level == beforeLevel && historyCount("upgrade_start") == beforeUpgradeHistory,
                "missing upgrade material must reject upgrade");
        TownManager.addStockToTown(level, town, missingItem, 1);
        TownManager.upgradeNearest(player, town, level);
        check(house.status == BuildingStatus.UPGRADING, "real upgrade action did not start");
        writeTrace("SETUP town=" + town.id + " house=" + house.id + " builder=" + builder.getUUID()
                + " required=" + required + " upgradeTotal=" + house.upgradeTotal
                + " sentinel=diamond noTownCore=" + noTownCore(level));
    }

    private void verifyComplete(ServerLevel level, MinecraftServer server) {
        check(house.level == 2 && house.status == BuildingStatus.COMPLETE, "upgrade state");
        check(historyCount("upgrade_start") == 1 && historyCount("upgraded") == 1
                && historyCount("completed") == 0, "upgrade history duplicated");
        int warehouseScaffold = TownStorage.count(TownStorage.warehouseContainers(level, town),
                "minecraft:scaffolding");
        int heldScaffold = builder.countItem("minecraft:scaffolding");
        String worldScaffold = worldScaffolding(level);
        check(worldScaffold.isEmpty(), "scaffolding left in world: " + worldScaffold);
        check(warehouseScaffold + heldScaffold == initialScaffolding,
                "scaffolding not conserved: warehouse=" + warehouseScaffold
                        + " held=" + heldScaffold + " expected=" + initialScaffolding);
        Map<String, Integer> consumed = new java.util.LinkedHashMap<>();
        for (TownStructures.BuildTarget target : upgradePlan) {
            check(TownStructures.equivalent(level.getBlockState(target.pos()), target.state()),
                    "upgrade target missing: " + target.pos());
            if (target.itemId() != null && !target.itemId().isBlank()) {
                consumed.merge(target.itemId(), 1, Integer::sum);
                if (target.state().is(Blocks.POTTED_POPPY)) consumed.merge("minecraft:poppy", 1, Integer::sum);
            }
        }
        Map<String, Integer> residual = TownStorage.aggregate(TownStorage.warehouseContainers(level, town));
        for (var entry : required.entrySet()) {
            int left = residual.getOrDefault(entry.getKey(), 0)
                    + builder.countItem(entry.getKey());
            int placed = consumed.getOrDefault(entry.getKey(), 0);
            check(left + placed == entry.getValue(), "upgrade material not conserved for " + entry.getKey()
                    + ": stored=" + left + " placed=" + placed + " required=" + entry.getValue());
        }
        check(TownStorage.count(TownStorage.containersOf(level, house), "minecraft:diamond") == 1,
                "house contents lost");
        check(noDrops(level), "upgrade dropped items: " + dropsDigest(level));
        check(noTownCore(level), "town core appeared");
        check(com.civitas.city.BuildingInspector.validateComplete(level, house), "upgraded house invalid");
        int before = historyCount("upgraded");
        TownSavedData.saveNow(server);
        writeTrace("STOP level=2 upgradeTotal=" + house.totalSteps + " history=" + before
                + " warehouseScaffolding=" + warehouseScaffold + " builderScaffolding=" + heldScaffold
                + " worldScaffolding=0 materialsConserved=" + initialMaterials
                + " houseDiamond=1 drops=0 noTownCore=true");
        finish("PASS UPGRADE STOP tick=" + ticks + " world=" + world + " level=2 history=" + before
                + " warehouseScaffolding=" + warehouseScaffold
                + " builderScaffolding=" + heldScaffold + " worldScaffolding=0 materials=" + initialMaterials
                + " houseDiamond=1 drops=0 noTownCore=true restart fixture ready " + run);
    }

    private void verifyRestart(ServerLevel level, MinecraftServer server) {
        town = TownSavedData.get(server).findTownOfPlayer(server.getPlayerList().getPlayers().getFirst().getUUID());
        check(town != null, "town after restart");
        house = town.buildings.values().stream().filter(b -> b.type() != null
                && BuildingType.isKind(b.typeId, "house")).findFirst().orElse(null);
        check(house != null && house.level == 2 && house.status == BuildingStatus.COMPLETE, "house after restart");
        check(historyCount("upgraded") == 1 && historyCount("upgrade_start") == 1, "history after restart");
        builder = null;
        for (CitizenRecord record : town.citizens.values()) {
            var entity = level.getEntity(record.entityId);
            if (entity instanceof CitizenEntity citizen && citizen.jobId() != null
                    && citizen.jobId().contains("builder")) {
                builder = citizen;
                break;
            }
        }
        check(builder != null, "builder after restart");
        check(TownStorage.count(TownStorage.containersOf(level, house), "minecraft:diamond") == 1,
                "sentinel after restart");
        check(noTownCore(level) && noDrops(level), "restart conservation");
        int restartWarehouseScaffold = TownStorage.count(
                TownStorage.warehouseContainers(level, town), "minecraft:scaffolding");
        int restartHeldScaffold = builder.countItem("minecraft:scaffolding");
        String restartWorldScaffold = worldScaffolding(level);
        check(restartWorldScaffold.isEmpty(), "world scaffolding after restart: " + restartWorldScaffold);
        check(restartWarehouseScaffold + restartHeldScaffold == 64,
                "scaffolding changed after restart: warehouse=" + restartWarehouseScaffold
                        + " held=" + restartHeldScaffold);
        check(house.upgradeTarget == 0 && house.upgradePlaced == 0 && house.upgradeTotal == 0,
                "upgrade state not cleared");
    }

    private BuildingInstance placeCompleted(ServerLevel level, Town town, String kind, int x, int z) {
        BuildingType type = com.civitas.data.CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        int y = TownStructures.medianTerrain(level, x, z, x + type.sizeX() - 1, z + type.sizeZ() - 1);
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(), x, y, z, 0,
                BuildingStatus.COMPLETE);
        building.level = 1;
        building.totalSteps = type.buildSteps(1).size();
        building.placedSteps = building.totalSteps;
        building.landPaid = true;
        town.buildings.put(building.id, building);
        TownStructures.placeInstant(level, building);
        return building;
    }

    private Container firstContainer(ServerLevel level, BuildingInstance building) {
        List<Container> containers = TownStorage.containersOf(level, building);
        return containers.isEmpty() ? null : containers.getFirst();
    }

    private int historyCount(String event) {
        return (int) house.history.stream().filter(entry -> event.equals(entry.event)).count();
    }

    private boolean noTownCore(ServerLevel level) {
        for (BuildingInstance building : town.buildings.values()) {
            int[] size = building.footprint();
            for (int x = 0; x < size[0]; x++) for (int z = 0; z < size[1]; z++)
                for (int y = 0; y < building.type().sizeY(); y++) {
                    BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (level.hasChunkAt(pos) && level.getBlockState(pos).getBlock().builtInRegistryHolder()
                            .key().location().toString().equals("civitas:town_core")) return false;
                }
        }
        return true;
    }

    private boolean noDrops(ServerLevel level) {
        return level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(level.getSharedSpawnPos()).inflate(256), e -> !e.isRemoved()).isEmpty();
    }

    private String inventoryDigest() {
        StringBuilder out = new StringBuilder();
        var inventory = builder.inventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty()) {
                out.append(i).append('=').append(stack.getCount()).append('x').append(stack.getItem()).append(';');
            }
        }
        return out.toString();
    }

    private String dropsDigest(ServerLevel level) {
        StringBuilder out = new StringBuilder();
        for (var entity : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(level.getSharedSpawnPos()).inflate(256), e -> !e.isRemoved())) {
            out.append(entity.blockPosition()).append('=').append(entity.getItem().getCount()).append('x')
                    .append(entity.getItem().getItem()).append(';');
        }
        return out.toString();
    }

    private String worldScaffolding(ServerLevel level) {
        StringBuilder out = new StringBuilder();
        BlockPos origin = new BlockPos(house.originX, house.originY, house.originZ);
        for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-8, -8, -8), origin.offset(16, 16, 16))) {
            if (level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.SCAFFOLDING)) {
                out.append(pos.toShortString()).append(';');
            }
        }
        return out.toString();
    }

    private void writeTrace(String line) {
        try { Files.writeString(Path.of("upgrade-" + run + ".txt"), line + "\n", StandardCharsets.UTF_8); }
        catch (Exception failure) { throw new AssertionError(failure); }
    }

    private void finish(String result) {
        try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n", StandardCharsets.UTF_8); }
        catch (Exception ignored) { }
        finished = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
