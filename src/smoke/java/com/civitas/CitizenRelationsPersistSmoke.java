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
 * R103 isolated NEW smoke: two living friends keep the same persisted score
 * across a normal save/reload, with command, chronicle and +5 happiness checks.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class CitizenRelationsPersistSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "CitizenRelationsPersistAi-" + (resume == null ? run : resume);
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
    private boolean restartCommandsSent;

    public CitizenRelationsPersistSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"citizen-relations-persist".equals(System.getProperty("civitas.smokeScenario", ""))) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        chat.add(strip(event.getMessage().getString()));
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
                        TownManager.foundTown(player, player.blockPosition(), "CitizenRelationsPersistSmoke");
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
                    check(score >= CitizenRelations.FRIEND_THRESHOLD, "not friends, score=" + score);
                    check("朋友".equals(CitizenRelations.classify(score)), "classification " + score);
                    check(CitizenRelations.friendPairCount(town) == 1, "friend pairs "
                            + CitizenRelations.friendPairCount(town));
                    check(countType("friend") == 1, "friend chronicle " + countType("friend"));
                    checkAliveFriends();
                    assertFriendHappiness(level);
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
                    check(chatHas("朋友 1"), "citizens friend count missing, chat=" + chat);
                    check(chatHas("挚友 "), "citizens top friend missing, chat=" + chat);
                    check(chatHas("朋友对 1"), "social friend pairs missing, chat=" + chat);
                    checkAliveFriends();
                    int score = CitizenRelations.score(town, leftId, rightId);
                    String saved = town.id + "\n" + leftId + "\n" + rightId + "\n" + otherId + "\n"
                            + score + "\n" + CitizenRelations.pairKey(leftId, rightId) + "\n"
                            + town.citizens.get(leftId).satisfaction + "\n"
                            + town.citizens.get(rightId).satisfaction + "\n";
                    Files.writeString(Path.of("citizenrelationspersist-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    finish("PASS CITIZEN-RELATIONS-PERSIST STOP tick=" + ticks
                            + " score=" + score
                            + " friends=1"
                            + " leftHappy=" + town.citizens.get(leftId).satisfaction
                            + " rightHappy=" + town.citizens.get(rightId).satisfaction
                            + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Citizen relations persist smoke failed", t);
            finish("FAIL CITIZEN-RELATIONS-PERSIST phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player)
            throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("citizenrelationspersist-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        leftId = UUID.fromString(lines.get(1).trim());
        rightId = UUID.fromString(lines.get(2).trim());
        otherId = UUID.fromString(lines.get(3).trim());
        int savedScore = Integer.parseInt(lines.get(4).trim());
        String savedKey = lines.get(5).trim();
        prepareWorld(server, level);
        town.immigrationEnabled = false;
        if (ticks < 20) return;
        checkAliveFriends();
        int score = CitizenRelations.score(town, leftId, rightId);
        check(CitizenRelations.pair(town, leftId, rightId) != null, "pair missing after reload");
        check(savedKey.equals(CitizenRelations.pairKey(leftId, rightId)), "pair key drifted");
        check(score >= CitizenRelations.FRIEND_THRESHOLD, "reload lost friendship, score=" + score);
        check("朋友".equals(CitizenRelations.classify(score)), "reload classification " + score);
        check(Math.abs(score - savedScore) <= CitizenRelations.DAILY_GAIN_CAP,
                "reload score jumped " + savedScore + " -> " + score);
        check(CitizenRelations.friendPairCount(town) == 1, "reload friend pairs "
                + CitizenRelations.friendPairCount(town));
        check(countType("friend") == 1, "reload duplicated friend chronicle " + countType("friend"));
        if (ticks < 40) return;
        check(countType("friend") == 1, "later tick duplicated friend chronicle");
        checkAliveFriends();
        if (!restartCommandsSent) {
            chat.clear();
            command(server, player, "civitas citizens");
            command(server, player, "civitas social");
            restartCommandsSent = true;
            return;
        }
        if (ticks < 48) return;
        check(chatHas("朋友 1"), "reload citizens missing friends, chat=" + chat);
        check(chatHas("朋友对 1"), "reload social missing friend pairs, chat=" + chat);
        int after = CitizenRelations.score(town, leftId, rightId);
        finish("PASS CITIZEN-RELATIONS-PERSIST RESTART tick=" + ticks
                + " savedScore=" + savedScore + " score=" + after
                + " friends=1\n" + trace);
    }

    private void assertFriendHappiness(ServerLevel level) {
        CitizenHappiness.refreshTown(level, town);
        boolean safety = CitizenHappiness.policeSafetyActive(level, town);
        CitizenRecord left = town.citizens.get(leftId);
        CitizenRecord right = town.citizens.get(rightId);
        CitizenRecord other = town.citizens.get(otherId);
        int leftBase = CitizenHappiness.compute(town, left, safety);
        int rightBase = CitizenHappiness.compute(town, right, safety);
        check(CitizenRelations.hasFriend(town, leftId) && CitizenRelations.hasFriend(town, rightId),
                "friend bonus subjects missing");
        check(left.satisfaction == CitizenHappiness.clamp(leftBase + CitizenRelations.FRIEND_HAPPINESS),
                "left happiness " + left.satisfaction + " base " + leftBase);
        check(right.satisfaction == CitizenHappiness.clamp(rightBase + CitizenRelations.FRIEND_HAPPINESS),
                "right happiness " + right.satisfaction + " base " + rightBase);
        if (!CitizenRelations.hasFriend(town, otherId)) {
            int otherBase = CitizenHappiness.compute(town, other, safety);
            check(other.satisfaction == otherBase, "other happiness " + other.satisfaction + " base " + otherBase);
        }
        note("HAPPINESS left=" + left.satisfaction + "/" + leftBase
                + " right=" + right.satisfaction + "/" + rightBase
                + " other=" + other.satisfaction);
    }

    private void checkAliveFriends() {
        check(town.citizens.get(leftId) != null && town.citizens.get(leftId).alive, "left not alive");
        check(town.citizens.get(rightId) != null && town.citizens.get(rightId).alive, "right not alive");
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

    private int countType(String type) {
        int count = 0;
        for (TownChronicle.Entry entry : town.chronicle) {
            if (type.equals(entry.type)) {
                count++;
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
