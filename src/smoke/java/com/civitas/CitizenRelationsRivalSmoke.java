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
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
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
 * R103 isolated NEW smoke: two citizens sharing a 1-bed house become rivals
 * through the production overcrowding update.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class CitizenRelationsRivalSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "CitizenRelationsRivalAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance crowdHouse;
    private BuildingInstance spareHouse;
    private BuildingInstance warehouse;
    private UUID leftId;
    private UUID rightId;
    private UUID otherId;
    private boolean restartCommandsSent;

    public CitizenRelationsRivalSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"citizen-relations-rival".equals(System.getProperty("civitas.smokeScenario", ""))) {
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
            pinCrowd(level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "CitizenRelationsRivalSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    town.immigrationEnabled = false;
                    next();
                }
                case 1 -> {
                    if (phaseTick < 20) return;
                    crowdHouse = place(level, "house", town.center.getX() - 28, town.center.getZ());
                    spareHouse = place(level, "house_family", town.center.getX() - 28, town.center.getZ() + 20);
                    warehouse = place(level, "warehouse", town.center.getX() + 28, town.center.getZ());
                    TownStorage.ensureContainers(level, town, warehouse);
                    check(TownStorage.insert(TownStorage.warehouseContainers(level, town),
                            new ItemStack(Items.BREAD, 32)) == 0, "bread insert");
                    check(crowdHouse.type() != null && crowdHouse.type().effectiveHousing(1) == 1,
                            "house is not 1-bed");
                    pickCitizens();
                    assignCrowd(level);
                    check(town.occupants(crowdHouse.id) == 2, "crowd occupancy " + town.occupants(crowdHouse.id));
                    next();
                }
                case 2 -> {
                    assignCrowd(level);
                    if (phaseTick % 50 == 0) {
                        level.setDayTime(level.getDayTime() + CitizenMigration.DAY_TICKS);
                        note("DAY " + CitizenMigration.minecraftDay(level.getDayTime())
                                + " score=" + CitizenRelations.score(town, leftId, rightId));
                    }
                    int score = CitizenRelations.score(town, leftId, rightId);
                    if (score > CitizenRelations.RIVAL_THRESHOLD && phaseTick < 700) return;
                    check(score <= CitizenRelations.RIVAL_THRESHOLD, "not rivals, score=" + score);
                    check("对立".equals(CitizenRelations.classify(score)), "classification " + score);
                    check(CitizenRelations.rivalPairCount(town) == 1, "rival pairs "
                            + CitizenRelations.rivalPairCount(town)
                            + " score=" + score
                            + " otherLeft=" + CitizenRelations.score(town, leftId, otherId)
                            + " otherRight=" + CitizenRelations.score(town, rightId, otherId));
                    next();
                }
                case 3 -> {
                    assignCrowd(level);
                    chat.clear();
                    command(server, player, "civitas social");
                    next();
                }
                case 4 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("对立对 1"), "social rival pairs missing, chat=" + chat);
                    check(CitizenRelations.rivalPairCount(town) == 1,
                            "save rival pairs " + CitizenRelations.rivalPairCount(town)
                                    + " leftRight=" + CitizenRelations.score(town, leftId, rightId)
                                    + " otherLeft=" + CitizenRelations.score(town, leftId, otherId)
                                    + " otherRight=" + CitizenRelations.score(town, rightId, otherId));
                    int score = CitizenRelations.score(town, leftId, rightId);
                    String saved = town.id + "\n" + leftId + "\n" + rightId + "\n" + otherId + "\n" + score + "\n";
                    Files.writeString(Path.of("citizenrelationsrival-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    finish("PASS CITIZEN-RELATIONS-RIVAL STOP tick=" + ticks
                            + " score=" + score + " rivals=1 restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Citizen relations rival smoke failed", t);
            finish("FAIL CITIZEN-RELATIONS-RIVAL phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player)
            throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("citizenrelationsrival-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        leftId = UUID.fromString(lines.get(1).trim());
        rightId = UUID.fromString(lines.get(2).trim());
        int savedScore;
        if (lines.size() >= 5) {
            otherId = UUID.fromString(lines.get(3).trim());
            savedScore = Integer.parseInt(lines.get(4).trim());
        } else {
            savedScore = Integer.parseInt(lines.get(3).trim());
            for (CitizenRecord record : town.aliveCitizens()) {
                if (!record.entityId.equals(leftId) && !record.entityId.equals(rightId)) {
                    otherId = record.entityId;
                    break;
                }
            }
        }
        prepareWorld(server, level);
        town.immigrationEnabled = false;
        pinCrowd(level);
        if (ticks < 20) return;
        int score = CitizenRelations.score(town, leftId, rightId);
        check(score <= CitizenRelations.RIVAL_THRESHOLD, "reload lost rivalry, score=" + score);
        check("对立".equals(CitizenRelations.classify(score)), "reload classification " + score);
        check(Math.abs(score - savedScore) <= CitizenRelations.DAILY_LOSS_CAP,
                "reload rival score jumped " + savedScore + " -> " + score);
        int rivals = CitizenRelations.rivalPairCount(town);
        check(rivals == 1, "reload rival pairs " + rivals
                + " leftAlive=" + alive(leftId) + " rightAlive=" + alive(rightId)
                + " keys=" + town.relations.keySet());
        if (!restartCommandsSent) {
            chat.clear();
            command(server, player, "civitas social");
            restartCommandsSent = true;
            return;
        }
        if (ticks < 40) return;
        check(chatHas("对立对 1"), "reload social missing rival pairs, chat=" + chat);
        finish("PASS CITIZEN-RELATIONS-RIVAL RESTART tick=" + ticks
                + " savedScore=" + savedScore + " score=" + CitizenRelations.score(town, leftId, rightId)
                + " rivals=1\n" + trace);
    }

    private void pickCitizens() {
        List<CitizenRecord> list = town.citizenList();
        check(list.size() >= 3, "need 3 citizens, got " + list.size());
        leftId = list.get(0).entityId;
        rightId = list.get(1).entityId;
        otherId = list.get(2).entityId;
    }

    private boolean alive(UUID id) {
        CitizenRecord record = town == null ? null : town.citizens.get(id);
        return record != null && record.alive;
    }

    private void assignCrowd(ServerLevel level) {
        if (town == null || leftId == null) {
            return;
        }
        if (crowdHouse == null || spareHouse == null) {
            for (BuildingInstance building : town.buildings.values()) {
                if (building == null || building.type() == null || !building.isOperational()) {
                    continue;
                }
                if (crowdHouse == null && building.type().effectiveHousing(building.level) == 1) {
                    crowdHouse = building;
                } else if (spareHouse == null && building.type().effectiveHousing(building.level) > 1) {
                    spareHouse = building;
                }
            }
        }
        if (crowdHouse == null || spareHouse == null) {
            return;
        }
        town.immigrationEnabled = false;
        bind(level, leftId, crowdHouse.id, "civitas:builder");
        bind(level, rightId, crowdHouse.id, "civitas:hauler");
        bind(level, otherId, spareHouse.id, "");
        CitizenHappiness.refreshTown(level, town);
    }

    private void pinCrowd(ServerLevel level) {
        assignCrowd(level);
    }

    private void bind(ServerLevel level, UUID id, UUID homeId, String job) {
        CitizenRecord record = town.citizens.get(id);
        if (record == null) {
            return;
        }
        record.homeId = homeId;
        record.tenure = "OWN";
        record.jobId = job;
        record.hunger = 80;
        record.wageArrears = 0;
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity != null) {
            entity.setHomeId(homeId);
            entity.setJobId(job);
            entity.setHunger(80);
        }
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
