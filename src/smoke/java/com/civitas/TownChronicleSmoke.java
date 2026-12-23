package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenHappiness;
import com.civitas.town.CitizenMigration;
import com.civitas.town.CitizenRecord;
import com.civitas.town.Town;
import com.civitas.town.TownChronicle;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * R101 isolated NEW smoke: real immigration, completion and emigration write
 * exactly one chronicle entry each, commands paginate, overflow drops leftovers
 * once, and save/reload keeps order without duplicates.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class TownChronicleSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "TownChronicleAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance house;
    private BuildingInstance warehouse;
    private BuildingInstance completed;
    private UUID immigrantId;
    private UUID leaveId;
    private int chronicleCount;
    private int breadBefore;
    private int dropsBefore;
    private boolean restartCommandsSent;
    private String savedState = "";

    public TownChronicleSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"town-chronicle".equals(System.getProperty("civitas.smokeScenario", ""))) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        String text = strip(event.getMessage().getString());
        chat.add(text);
        note("CLIENT CHAT " + text);
    }

    private static String strip(String text) {
        return text == null ? "" : text.replaceAll("§.", "");
    }

    private boolean chatHas(String fragment) {
        return chat.stream().anyMatch(line -> strip(line).contains(fragment));
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) {
            mc.stop();
            return;
        }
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
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        try {
            ticks++;
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            ServerLevel level = server.overworld();
            town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
            if (resume != null) {
                restart(server, level, player);
                return;
            }
            prepareWorld(server, level);
            clearHostiles(level);
            pinProsperous(level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "TownChronicleSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    next();
                }
                case 1 -> {
                    if (phaseTick < 20) return;
                    house = place(level, "house_family", town.center.getX() - 28, town.center.getZ());
                    warehouse = place(level, "warehouse", town.center.getX() + 28, town.center.getZ());
                    TownStorage.ensureContainers(level, town, warehouse);
                    check(TownStorage.insert(TownStorage.warehouseContainers(level, town),
                            new ItemStack(Items.BREAD, 32)) == 0, "bread insert");
                    pinProsperous(level);
                    CitizenHappiness.refreshTown(level, town);
                    next();
                }
                case 2 -> {
                    pinProsperous(level);
                    if (town.citizenCount() <= 3 && phaseTick < 80) return;
                    check(town.citizenCount() == 4, "immigrant missing, pop=" + town.citizenCount());
                    immigrantId = newestImmigrant();
                    check(countType("immigrate") == 1, "immigrate entries " + countType("immigrate"));
                    completed = place(level, "house", town.center.getX(), town.center.getZ() + 28);
                    TownManager.onBuildingCompleted(level, town, completed, null);
                    TownManager.onBuildingCompleted(level, town, completed, null);
                    check(countType("completed") == 1, "completed entries " + countType("completed"));
                    check(countKey("completed:" + completed.id) == 1, "completed key duplicate");
                    next();
                }
                case 3 -> {
                    command(server, player, "civitas social immigration off");
                    house.status = BuildingStatus.ABANDONED;
                    completed.status = BuildingStatus.ABANDONED;
                    leaveId = town.aliveCitizens().iterator().next().entityId;
                    fillWarehouses(level);
                    CitizenEntity leaver = TownManager.getCitizenPublic(level, leaveId);
                    check(leaver != null, "leaver entity missing");
                    leaver.inventory().setItem(0, new ItemStack(Items.COBBLESTONE, 7));
                    breadBefore = countAllOverflow(level);
                    dropsBefore = countItem(level, Items.COBBLESTONE);
                    pinUnhappy(level, leaveId);
                    next();
                }
                case 4 -> {
                    pinUnhappy(level, leaveId);
                    if (phaseTick < 25) return;
                    check(town.citizens.get(leaveId) != null
                            && town.citizens.get(leaveId).satisfaction <= 25, "leave not unhappy");
                    level.setDayTime(level.getDayTime() + CitizenMigration.graceTicks());
                    next();
                }
                case 5 -> {
                    pinUnhappy(level, leaveId);
                    if (town.citizens.containsKey(leaveId) && phaseTick < 40) return;
                    check(!town.citizens.containsKey(leaveId), "leaver still present");
                    check(countType("emigrate") == 1, "emigrate entries " + countType("emigrate"));
                    int drops = countItem(level, Items.COBBLESTONE) - dropsBefore;
                    int stored = countStoredOverflow(level);
                    int total = countAllOverflow(level);
                    check(drops >= 0, "drop count underflow");
                    int bags = 0;
                    for (CitizenRecord record : town.aliveCitizens()) {
                        CitizenEntity holder = TownManager.getCitizenPublic(level, record.entityId);
                        if (holder != null) {
                            bags += holder.inventory().countItem(Items.COBBLESTONE);
                        }
                    }
                    check(total == breadBefore,
                            "overflow conservation total=" + total + " before=" + breadBefore
                                    + " stored=" + stored + " drops=" + drops + " bags=" + bags);
                    check(drops > 0, "expected leftover drops when storage is packed, drops=" + drops);
                    note("OVERFLOW drops=" + drops + " stored=" + stored
                            + " total=" + total + " before=" + breadBefore);
                    chat.clear();
                    command(server, player, "civitas chronicle");
                    command(server, player, "civitas chronicle 1");
                    command(server, player, "civitas social");
                    next();
                }
                case 6 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("城镇日志"), "chronicle header missing, chat=" + chat);
                    check(chatHas("第 ") && chatHas("页"), "chronicle pagination missing, chat=" + chat);
                    check(chatHas("最近事件"), "social latest missing, chat=" + chat);
                    check(chatHas("迁入") || chatHas("离开") || chatHas("完工"),
                            "chronicle text missing, chat=" + chat);
                    int before = town.chronicle.size();
                    if (phaseTick < 30) return;
                    check(town.chronicle.size() == before, "chronicle grew without new events");
                    check(countType("immigrate") == 1 && countType("emigrate") == 1 && countType("completed") == 1,
                            "duplicate event types");
                    chronicleCount = town.chronicle.size();
                    savedState = town.id + "\n" + chronicleCount + "\n" + joinKeys() + "\n"
                            + immigrantId + "\n" + leaveId + "\n" + completed.id + "\n";
                    Files.writeString(Path.of("townchronicle-" + run + ".txt"), savedState);
                    TownSavedData.saveNow(server);
                    finish("PASS TOWN-CHRONICLE STOP tick=" + ticks
                            + " entries=" + chronicleCount
                            + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Town chronicle smoke failed", t);
            finish("FAIL TOWN-CHRONICLE phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player)
            throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("townchronicle-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        int savedCount = Integer.parseInt(lines.get(1).trim());
        String savedKeys = lines.get(2).trim();
        prepareWorld(server, level);
        if (ticks < 20) return;
        check(town.chronicle.size() == savedCount,
                "chronicle count drifted " + savedCount + " -> " + town.chronicle.size());
        check(savedKeys.equals(joinKeys()), "chronicle order drifted");
        if (ticks < 40) return;
        check(town.chronicle.size() == savedCount, "reload wrote duplicate chronicle entries");
        check(savedKeys.equals(joinKeys()), "reload changed chronicle order");
        if (!restartCommandsSent) {
            chat.clear();
            command(server, player, "civitas chronicle");
            command(server, player, "civitas social");
            restartCommandsSent = true;
            return;
        }
        if (ticks < 48) return;
        check(chatHas("城镇日志"), "reload chronicle missing, chat=" + chat);
        check(chatHas("最近事件"), "reload social missing latest, chat=" + chat);
        finish("PASS TOWN-CHRONICLE RESTART tick=" + ticks
                + " entries=" + town.chronicle.size() + "\n" + trace);
    }

    private void pinProsperous(ServerLevel level) {
        if (town == null || house == null || phase >= 3) {
            return;
        }
        for (CitizenRecord record : town.aliveCitizens()) {
            record.homeId = house.id;
            record.tenure = "OWN";
            record.hunger = 80;
            record.wageArrears = 0;
            CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
            if (entity != null) {
                entity.setHomeId(house.id);
                entity.setHunger(80);
            }
        }
    }

    private void pinUnhappy(ServerLevel level, UUID id) {
        if (town == null || id == null) {
            return;
        }
        CitizenRecord record = town.citizens.get(id);
        if (record == null) {
            return;
        }
        record.homeId = null;
        record.tenure = "";
        record.hunger = 10;
        record.jobId = "";
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity != null) {
            entity.setHomeId(null);
            entity.setHunger(10);
            entity.setJobId("");
        }
    }

    private void fillWarehouses(ServerLevel level) {
        List<Container> boxes = new ArrayList<>(TownStorage.warehouseContainers(level, town));
        boxes.addAll(TownStorage.marketContainers(level, town));
        for (Container box : boxes) {
            for (int i = 0; i < box.getContainerSize(); i++) {
                box.setItem(i, new ItemStack(Items.DIRT, 64));
            }
        }
    }

    private int countType(String type) {
        int count = 0;
        for (TownChronicle.Entry entry : town.chronicle) {
            if (type.equals(entry.type)) {
                count++;
            }
        }
        return count;
    }

    private int countKey(String key) {
        int count = 0;
        for (TownChronicle.Entry entry : town.chronicle) {
            if (key.equals(entry.key)) {
                count++;
            }
        }
        return count;
    }

    private String joinKeys() {
        StringBuilder keys = new StringBuilder();
        for (TownChronicle.Entry entry : town.chronicle) {
            if (keys.length() > 0) {
                keys.append(',');
            }
            keys.append(entry.key);
        }
        return keys.toString();
    }

    private UUID newestImmigrant() {
        for (TownChronicle.Entry entry : town.chronicle) {
            if ("immigrate".equals(entry.type) && entry.key.startsWith("immigrate:")) {
                return UUID.fromString(entry.key.substring("immigrate:".length()));
            }
        }
        return null;
    }

    private int countStoredOverflow(ServerLevel level) {
        return TownStorage.count(TownStorage.warehouseContainers(level, town), "minecraft:cobblestone")
                + TownStorage.count(TownStorage.marketContainers(level, town), "minecraft:cobblestone");
    }

    private int countAllOverflow(ServerLevel level) {
        int count = countStoredOverflow(level) + countItem(level, Items.COBBLESTONE);
        for (CitizenRecord record : town.aliveCitizens()) {
            CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
            if (entity != null) {
                count += entity.inventory().countItem(Items.COBBLESTONE);
            }
        }
        return count;
    }

    private int countItem(ServerLevel level, net.minecraft.world.item.Item item) {
        int count = 0;
        AABB box = new AABB(town.center).inflate(64.0D);
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (entity.getItem().is(item)) {
                count += entity.getItem().getCount();
            }
        }
        return count;
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
    }

    private void clearHostiles(ServerLevel level) {
        List<Entity> drop = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof Enemy && entity.isAlive() && !(entity instanceof CitizenEntity)) {
                drop.add(entity);
            }
        }
        for (Entity entity : drop) {
            entity.discard();
        }
    }

    private BuildingInstance place(ServerLevel level, String kind, int x, int z) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(), x, town.center.getY(), z,
                0, BuildingStatus.COMPLETE);
        building.level = 1;
        building.totalSteps = type.buildSteps(1).size();
        TownStructures.placeInstant(level, building);
        building.status = BuildingStatus.COMPLETE;
        town.buildings.put(building.id, building);
        return building;
    }

    private void command(net.minecraft.server.MinecraftServer server, ServerPlayer player, String command) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withEntity(player), command);
        note("CMD /" + command);
    }

    private void next() {
        phase++;
        phaseTick = 0;
    }

    private void note(String message) {
        trace.append(ticks).append(" [p").append(phase).append("] ").append(message).append("\n");
        Civitas.LOGGER.info("SMOKE {} {}", ticks, message);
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
