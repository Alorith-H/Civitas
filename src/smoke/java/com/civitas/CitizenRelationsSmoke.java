package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenHappiness;
import com.civitas.town.CitizenMigration;
import com.civitas.town.CitizenRecord;
import com.civitas.town.CitizenRelations;
import com.civitas.town.Town;
import com.civitas.town.TownChronicle;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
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
 * R102 isolated NEW smoke: two real citizens sharing housing and workplace
 * become friends, commands show the pair, emigration removes dangling pairs,
 * and save/reload keeps scores without duplication.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class CitizenRelationsSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "CitizenRelationsAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance house;
    private BuildingInstance spareHouse;
    private BuildingInstance warehouse;
    private UUID leftId;
    private UUID rightId;
    private UUID otherId;
    private UUID leaveId;
    private int savedScore;
    private int savedFriends;
    private int savedRivals;
    private boolean restartCommandsSent;
    private String savedState = "";

    public CitizenRelationsSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"citizen-relations".equals(System.getProperty("civitas.smokeScenario", ""))) {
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
            pinPair(level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "CitizenRelationsSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    town.immigrationEnabled = false;
                    next();
                }
                case 1 -> {
                    if (phaseTick < 20) return;
                    house = place(level, "house_family", town.center.getX() - 28, town.center.getZ());
                    spareHouse = place(level, "house", town.center.getX() - 28, town.center.getZ() + 20);
                    warehouse = place(level, "warehouse", town.center.getX() + 28, town.center.getZ());
                    TownStorage.ensureContainers(level, town, warehouse);
                    check(TownStorage.insert(TownStorage.warehouseContainers(level, town),
                            new ItemStack(Items.BREAD, 32)) == 0, "bread insert");
                    pickCitizens();
                    assignPair(level);
                    next();
                }
                case 2 -> {
                    assignPair(level);
                    if (phaseTick % 50 == 0) {
                        level.setDayTime(level.getDayTime() + CitizenMigration.DAY_TICKS);
                        note("DAY " + CitizenMigration.minecraftDay(level.getDayTime())
                                + " score=" + CitizenRelations.score(town, leftId, rightId));
                    }
                    int score = CitizenRelations.score(town, leftId, rightId);
                    if (score < CitizenRelations.FRIEND_THRESHOLD && phaseTick < 500) return;
                    check(score >= CitizenRelations.FRIEND_THRESHOLD,
                            "pair did not become friends, score=" + score);
                    check("朋友".equals(CitizenRelations.classify(score)), "classification " + score);
                    check(CitizenRelations.friendPairCount(town) >= 1, "friend pairs missing");
                    check(countType("friend") == 1, "friend chronicle " + countType("friend"));
                    next();
                }
                case 3 -> {
                    assignPair(level);
                    chat.clear();
                    command(server, player, "civitas citizens");
                    command(server, player, "civitas social");
                    next();
                }
                case 4 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("朋友 "), "citizens friend count missing, chat=" + chat);
                    check(chatHas("挚友 "), "citizens top friend missing, chat=" + chat);
                    check(chatHas("朋友对 "), "social friend pairs missing, chat=" + chat);
                    check(chatHas("对立对 "), "social rival pairs missing, chat=" + chat);
                    leaveId = leftId;
                    house.status = BuildingStatus.ABANDONED;
                    spareHouse.status = BuildingStatus.ABANDONED;
                    fillWarehouses(level);
                    pinUnhappy(level, leaveId);
                    next();
                }
                case 5 -> {
                    pinUnhappy(level, leaveId);
                    CitizenHappiness.refreshTown(level, town);
                    if (phaseTick < 25) return;
                    CitizenRecord leaving = town.citizens.get(leaveId);
                    check(leaving != null && leaving.satisfaction <= 25,
                            "leave not unhappy sat=" + (leaving == null ? -1 : leaving.satisfaction)
                                    + " hunger=" + (leaving == null ? -1 : leaving.hunger)
                                    + " home=" + (leaving == null ? "?" : leaving.homeId)
                                    + " job=" + (leaving == null ? "?" : leaving.jobId));
                    check(leaving.lowSatisfactionSince >= 0L, "leave grace not started");
                    level.setDayTime(level.getDayTime() + CitizenMigration.graceTicks());
                    next();
                }
                case 6 -> {
                    pinUnhappy(level, leaveId);
                    if (town.citizens.containsKey(leaveId) && phaseTick < 80) return;
                    CitizenRecord stuck = town.citizens.get(leaveId);
                    check(!town.citizens.containsKey(leaveId),
                            "leaver still present sat=" + (stuck == null ? -1 : stuck.satisfaction)
                                    + " hunger=" + (stuck == null ? -1 : stuck.hunger)
                                    + " grace=" + (stuck == null ? -1 : stuck.lowSatisfactionSince)
                                    + " dayTime=" + level.getDayTime());
                    check(CitizenRelations.pair(town, leaveId, rightId) == null, "dangling pair after leave");
                    check(CitizenRelations.friendCount(town, rightId) == 0
                                    || CitizenRelations.pair(town, rightId, otherId) != null,
                            "leaver still counted as friend");
                    for (CitizenRelations.Pair pair : town.relations.values()) {
                        check(!pair.involves(leaveId), "relation still involves leaver");
                    }
                    savedScore = CitizenRelations.score(town, rightId, otherId);
                    savedFriends = CitizenRelations.friendPairCount(town);
                    savedRivals = CitizenRelations.rivalPairCount(town);
                    savedState = town.id + "\n" + rightId + "\n" + otherId + "\n" + leaveId + "\n"
                            + savedScore + "\n" + savedFriends + "\n" + savedRivals + "\n"
                            + joinRelationKeys() + "\n";
                    Files.writeString(Path.of("citizenrelations-" + run + ".txt"), savedState);
                    TownSavedData.saveNow(server);
                    finish("PASS CITIZEN-RELATIONS STOP tick=" + ticks
                            + " friends=" + savedFriends + " rivals=" + savedRivals
                            + " remainScore=" + savedScore
                            + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Citizen relations smoke failed", t);
            finish("FAIL CITIZEN-RELATIONS phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player)
            throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("citizenrelations-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        rightId = UUID.fromString(lines.get(1).trim());
        otherId = UUID.fromString(lines.get(2).trim());
        leaveId = UUID.fromString(lines.get(3).trim());
        int score = Integer.parseInt(lines.get(4).trim());
        int friends = Integer.parseInt(lines.get(5).trim());
        int rivals = Integer.parseInt(lines.get(6).trim());
        String keys = lines.get(7).trim();
        prepareWorld(server, level);
        if (ticks < 20) return;
        check(!town.citizens.containsKey(leaveId), "leaver returned after reload");
        check(CitizenRelations.score(town, rightId, otherId) == score,
                "score drifted " + score + " -> " + CitizenRelations.score(town, rightId, otherId));
        check(CitizenRelations.friendPairCount(town) == friends, "friend pair count drifted");
        check(CitizenRelations.rivalPairCount(town) == rivals, "rival pair count drifted");
        check(keys.equals(joinRelationKeys()), "relation keys drifted");
        if (ticks < 40) return;
        check(CitizenRelations.score(town, rightId, otherId) == score, "reload changed score");
        check(keys.equals(joinRelationKeys()), "reload duplicated or dropped pairs");
        check(countType("friend") <= 1, "reload duplicated friend chronicle");
        if (!restartCommandsSent) {
            chat.clear();
            command(server, player, "civitas citizens");
            command(server, player, "civitas social");
            restartCommandsSent = true;
            return;
        }
        if (ticks < 48) return;
        check(chatHas("朋友 "), "reload citizens missing friends, chat=" + chat);
        check(chatHas("朋友对 "), "reload social missing friend pairs, chat=" + chat);
        finish("PASS CITIZEN-RELATIONS RESTART tick=" + ticks
                + " friends=" + town.relations.size()
                + " remainScore=" + CitizenRelations.score(town, rightId, otherId) + "\n" + trace);
    }

    private void pickCitizens() {
        List<CitizenRecord> list = town.citizenList();
        check(list.size() >= 3, "need 3 citizens, got " + list.size());
        leftId = list.get(0).entityId;
        rightId = list.get(1).entityId;
        otherId = list.get(2).entityId;
    }

    private void assignPair(ServerLevel level) {
        if (town == null || house == null || warehouse == null || leftId == null) {
            return;
        }
        town.immigrationEnabled = false;
        bind(level, leftId, house.id, "civitas:hauler", true);
        bind(level, rightId, house.id, "civitas:hauler", true);
        bind(level, otherId, spareHouse.id, "civitas:builder", false);
        CitizenHappiness.refreshTown(level, town);
    }

    private void pinPair(ServerLevel level) {
        if (phase >= 4) {
            return;
        }
        assignPair(level);
        pinIdle(level, leftId, 0);
        pinIdle(level, rightId, 1);
    }

    private void bind(ServerLevel level, UUID id, UUID homeId, String job, boolean social) {
        CitizenRecord record = town.citizens.get(id);
        if (record == null) {
            return;
        }
        record.homeId = homeId;
        record.tenure = "OWN";
        record.jobId = job;
        record.hunger = 80;
        record.wageArrears = 0;
        if (social) {
            record.activity = "在城镇内闲逛";
        }
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity != null) {
            entity.setHomeId(homeId);
            entity.setJobId(job);
            entity.setHunger(80);
            if (social) {
                entity.setActivity("在城镇内闲逛");
            }
        }
    }

    private void pinIdle(ServerLevel level, UUID id, int dx) {
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity == null || town == null) {
            return;
        }
        BlockPos stand = town.center.offset(dx, 1, 0);
        entity.moveTo(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5, 0, 0);
        entity.setActivity("在城镇内闲逛");
        CitizenRecord record = town.citizens.get(id);
        if (record != null) {
            record.activity = "在城镇内闲逛";
        }
    }

    private void fillWarehouses(ServerLevel level) {
        java.util.List<net.minecraft.world.Container> boxes =
                new ArrayList<>(TownStorage.warehouseContainers(level, town));
        boxes.addAll(TownStorage.marketContainers(level, town));
        for (net.minecraft.world.Container box : boxes) {
            for (int i = 0; i < box.getContainerSize(); i++) {
                box.setItem(i, new ItemStack(Items.DIRT, 64));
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
        record.wageArrears = Math.max(record.wageArrears, 40);
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity != null) {
            entity.setHomeId(null);
            entity.setHunger(10);
            entity.setJobId("");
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

    private String joinRelationKeys() {
        List<String> keys = new ArrayList<>(town.relations.keySet());
        keys.sort(String::compareTo);
        return String.join(",", keys);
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
